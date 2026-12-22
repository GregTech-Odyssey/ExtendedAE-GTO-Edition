package com.glodblock.github.extendedae.common.me;

import com.glodblock.github.extendedae.common.tileentities.matrix.TileAssemblerMatrixCrafter;
import com.glodblock.github.extendedae.util.Ae2Reflect;
import com.glodblock.github.extendedae.util.SingleThreadLRU;
import com.glodblock.github.extendedae.util.helper.CraftingRecipePattern;
import com.glodblock.github.extendedae.util.helper.IntruderInventory;

import net.minecraft.core.Direction;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ItemStack;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.security.IActionSource;
import appeng.api.networking.ticking.TickRateModulation;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.AEKeyObjectMap;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.AEBaseBlockEntity;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import appeng.crafting.pattern.AECraftingPattern;
import appeng.items.misc.WrappedGenericStack;

import it.unimi.dsi.fastutil.Pair;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ObjLongConsumer;
import java.util.function.Supplier;

public class CraftingMatrixThread extends CraftingThread {

    private static final SingleThreadLRU<AEItemKey, SearchResult> LRU = new SingleThreadLRU<>(new AEKeyObjectMap<>(100), 100);
    private final ObjLongConsumer<AEKey> pusher;

    public CraftingMatrixThread(@NotNull AEBaseBlockEntity host, @NotNull Supplier<IActionSource> sourceGetter, SignalAccepter accepter) {
        super(host, accepter);
        this.pusher = ((TileAssemblerMatrixCrafter) host)::addToBuffer;
    }

    @Override
    public boolean acceptJob(IPatternDetails patternDetails, KeyCounter[] table, Direction where) {
        if (patternDetails instanceof AECraftingPattern cp && !cp.canSubstitute && !cp.canSubstituteFluids) {
            if (!this.myPattern.isEmpty() || !this.gridInv.isEmpty()) return false;
            var inputs = cp.getInputs();
            if (table.length != inputs.length) return false;
            for (int i = 0; i < inputs.length; i++) {
                var input = inputs[i];
                var primary = input.getPossibleInputs()[0];
                if (table[i].size() > 1) table[i].removeZeros();
                if (table[i].size() != 1 || table[i].get(primary.what()) != Math.multiplyExact(primary.amount(), input.getMultiplier())) return false;
            }
            var cache = LRU.get(cp.getDefinition());
            if (cache != null && cache.isValid()) {
                this.forcePlan = true;
                this.myPlan = cp;
                this.pushDirection = where;
                this.fillGridSilently(table, cp);
                this.updateSleepiness();
                return true;
            }
        }
        return super.acceptJob(patternDetails, table, where);
    }

    @Override
    protected boolean hasMats() {
        if (this.myPlan == null) {
            return false;
        }
        return !this.gridInv.isEmpty();
    }

    @Override
    protected void ejectHeldItems() {
        boolean changed = false;
        for (int x = 0; x < 10; x++) {
            var stack = this.gridInv.getStackInSlot(x);
            if (!stack.isEmpty()) {
                if (stack.getItem() instanceof WrappedGenericStack) {
                    var generic = GenericStack.unwrapItemStack(stack);
                    if (generic != null) {
                        this.pusher.accept(generic.what(), generic.amount());
                    }
                } else {
                    this.pusher.accept(AEItemKey.of(stack), stack.getCount());
                }
                changed = true;
                // The buffer can hold anything
                this.gridInv.setItemDirect(x, ItemStack.EMPTY);
            }
        }
        if (changed) {
            this.saveChanges();
        }
    }

    @Override
    protected TickRateModulation onCraftingDone() {
        if (this.myPlan instanceof AECraftingPattern cp) {
            if (cp.canSubstitute || cp.canSubstituteFluids) {
                return super.onCraftingDone();
            } else {
                var cache = LRU.get(cp.getDefinition());
                if (cache != null && cache.isValid()) {
                    this.progress = 0;
                    ((IntruderInventory) this.gridInv).silentClear();
                    this.output = cache.output;
                    this.pusher.accept(cache.outputKey, cache.amount);
                    for (var stack : cache.remains) {
                        this.pusher.accept(stack.what(), stack.amount());
                    }
                    this.reset();
                    return this.isAwake ? TickRateModulation.IDLE : TickRateModulation.SLEEP;
                } else {
                    return super.onCraftingDone();
                }
            }
        } else {
            return super.onCraftingDone();
        }
    }

    @Override
    protected ItemStack assemblePattern(CraftingContainer input) {
        if (this.myPlan instanceof AECraftingPattern crafting) {
            var recipe = Ae2Reflect.getCraftRecipe(crafting);
            if (crafting.canSubstitute && recipe.isSpecial()) {
                return super.assemblePattern(input);
            }
            return ((CraftingRecipePattern) crafting).getOutput();
        }
        return super.assemblePattern(input);
    }

    @Override
    protected void pushOut(ItemStack output) {
        if (!output.isEmpty()) {
            this.pusher.accept(AEItemKey.of(output), output.getCount());
        }
        if (this.forcePlan) {
            this.forcePlan = false;
            this.recalculatePlan();
        }
        this.gridInv.setItemDirect(9, ItemStack.EMPTY);
    }

    @Override
    public void fillGrid(KeyCounter[] table, IMolecularAssemblerSupportedPattern adapter) {
        super.fillGrid(table, adapter);
        if (adapter instanceof AECraftingPattern cp && !cp.canSubstitute && !cp.canSubstituteFluids && LRU.get(cp.getDefinition()) == null) {
            LRU.put(cp.getDefinition(), this.makeResult(cp));
        }
    }

    private void fillGridSilently(KeyCounter[] table, AECraftingPattern pattern) {
        var inventory = (IntruderInventory) this.gridInv;
        pattern.fillCraftingGrid(table, inventory::setStackSilent);
        for (var list : table) {
            list.removeZeros();
            if (!list.isEmpty()) {
                inventory.silentClear();
                throw new RuntimeException("Could not fill grid with some items, including " + list.iterator().next());
            }
        }
        this.saveChanges();
    }

    private SearchResult makeResult(AECraftingPattern pattern) {
        var outputs = this.getPatternOutput(pattern);
        if (outputs == null) {
            return SearchResult.NULL;
        }
        return new SearchResult(outputs.first(), outputs.second(), AEItemKey.of(outputs.second()), outputs.second().getCount());
    }

    private Pair<List<GenericStack>, ItemStack> getPatternOutput(AECraftingPattern pattern) {
        for (int x = 0; x < this.craftingInv.getContainerSize(); x++) {
            this.craftingInv.setItem(x, this.gridInv.getStackInSlot(x));
        }
        var output = this.assemblePattern(this.craftingInv);
        if (!output.isEmpty()) {
            List<GenericStack> left = new ArrayList<>();
            for (var stack : pattern.getRemainingItems(this.craftingInv)) {
                if (stack != null && !stack.isEmpty()) {
                    var gs = GenericStack.fromItemStack(stack);
                    if (gs != null) {
                        left.add(gs);
                    }
                }
            }
            return Pair.of(left, output);
        }
        return null;
    }

    private record SearchResult(List<GenericStack> remains, ItemStack output, AEItemKey outputKey, int amount) {

        static SearchResult NULL = new SearchResult(null, null, null, 0);

        boolean isValid() {
            return this != NULL;
        }
    }
}
