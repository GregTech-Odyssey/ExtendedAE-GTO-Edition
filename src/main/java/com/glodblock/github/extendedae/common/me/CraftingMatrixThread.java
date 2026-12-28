package com.glodblock.github.extendedae.common.me;

import com.glodblock.github.extendedae.ExtendedAE;
import com.glodblock.github.extendedae.common.tileentities.matrix.TileAssemblerMatrixCrafter;
import com.glodblock.github.extendedae.util.SingleThreadLRU;
import com.glodblock.github.extendedae.util.helper.CraftingRecipePattern;
import com.glodblock.github.extendedae.util.helper.IntruderInventory;

import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.security.IActionSource;
import appeng.api.networking.ticking.TickRateModulation;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.AEKeyObjectMap;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.AEBaseBlockEntity;
import appeng.crafting.pattern.AECraftingPattern;
import appeng.items.misc.WrappedGenericStack;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ObjLongConsumer;
import java.util.function.Supplier;

@Mod.EventBusSubscriber(modid = ExtendedAE.MODID)
public class CraftingMatrixThread extends CraftingThread {

    private static final SingleThreadLRU<AEItemKey, SearchResult> LRU = new SingleThreadLRU<>(new AEKeyObjectMap<>(100), 100);
    private final ObjLongConsumer<AEKey> pusher;

    public CraftingMatrixThread(@NotNull AEBaseBlockEntity host, @NotNull Supplier<IActionSource> sourceGetter, SignalAccepter accepter) {
        super(host, accepter);
        this.pusher = ((TileAssemblerMatrixCrafter) host)::addToBuffer;
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        LRU.clear();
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
            var inventory = (IntruderInventory) this.gridInv;
            cp.fillCraftingGrid(table, inventory::setStackSilent);
            if (!allConsumed(table)) {
                inventory.silentClear();
                for (int i = 0; i < inputs.length; i++) {
                    var primary = inputs[i].getPossibleInputs()[0];
                    table[i].set(primary.what(), primary.amount() * inputs[i].getMultiplier());
                }
                return false;
            }
            this.forcePlan = true;
            this.myPlan = cp;
            this.pushDirection = where;
            this.setAwake(true);
            this.saveChanges();
            return true;
        }
        return super.acceptJob(patternDetails, table, where);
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
        if (!(this.myPlan instanceof AECraftingPattern cp) || cp.canSubstitute || cp.canSubstituteFluids) {
            return super.onCraftingDone();
        }

        // The encoded item can survive a recipe reload. Only reuse remainders from the same recipe.
        var pattern = (CraftingRecipePattern) cp;
        var recipe = pattern.getRecipeHolder();
        var cache = LRU.get(cp.getDefinition());
        if (cache == null || cache.recipe != recipe) {
            for (int i = 0; i < this.craftingInv.getContainerSize(); i++) {
                this.craftingInv.setItem(i, this.gridInv.getStackInSlot(i));
            }
            List<GenericStack> remains = new ArrayList<>();
            for (var stack : cp.getRemainingItems(this.craftingInv)) {
                if (stack == null || stack.isEmpty()) continue;
                var remaining = GenericStack.fromItemStack(stack);
                if (remaining != null) remains.add(remaining);
            }
            cache = new SearchResult(recipe, remains);
            LRU.put(cp.getDefinition(), cache);
        }
        this.progress = 0;
        ((IntruderInventory) this.gridInv).silentClear();
        this.output = pattern.getOutput();
        var result = cp.getPrimaryOutput();
        this.pusher.accept(result.what(), result.amount());
        for (var stack : cache.remains) {
            this.pusher.accept(stack.what(), stack.amount());
        }
        this.reset();
        return this.isAwake ? TickRateModulation.IDLE : TickRateModulation.SLEEP;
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

    private record SearchResult(CraftingRecipe recipe, List<GenericStack> remains) {}
}
