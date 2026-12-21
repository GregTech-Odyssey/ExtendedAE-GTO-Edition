package com.glodblock.github.extendedae.common.me;

import com.glodblock.github.extendedae.ExtendedAE;

import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.Container;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import appeng.api.config.Actionable;
import appeng.api.config.PowerMultiplier;
import appeng.api.crafting.IPatternDetails;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.inventories.InternalInventory;
import appeng.api.networking.ticking.TickRateModulation;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.AEBaseBlockEntity;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import appeng.blockentity.crafting.MolecularAssemblerBlockEntity;
import appeng.core.AELog;
import appeng.me.helpers.IGridConnectedBlockEntity;
import appeng.menu.AutoCraftingMenu;
import appeng.util.inv.AppEngInternalInventory;
import appeng.util.inv.FilteredInternalInventory;
import appeng.util.inv.InternalInventoryHost;
import appeng.util.inv.filter.IAEItemFilter;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class CraftingThread {

    @NotNull
    protected final AEBaseBlockEntity host;
    protected final IGridConnectedBlockEntity girdHost;
    protected final AppEngInternalInventory gridInv;
    protected final InternalInventory gridInvExt;
    protected final CraftingContainer craftingInv;
    protected Direction pushDirection = null;
    protected ItemStack myPattern = ItemStack.EMPTY;
    protected IMolecularAssemblerSupportedPattern myPlan = null;
    protected double progress = 0;
    protected boolean isAwake = false;
    protected boolean forcePlan = false;
    private boolean reboot = true;
    protected ItemStack output = ItemStack.EMPTY;
    private final SignalAccepter accepter;

    public CraftingThread(@NotNull AEBaseBlockEntity host, SignalAccepter accepter) {
        if (!(host instanceof InternalInventoryHost)) {
            throw new IllegalArgumentException("Host isn't InternalInventoryHost.");
        }
        if (!(host instanceof IGridConnectedBlockEntity)) {
            throw new IllegalArgumentException("Host isn't IGridConnectedBlockEntity.");
        }
        this.host = host;
        this.girdHost = (IGridConnectedBlockEntity) host;
        this.gridInv = new AppEngInternalInventory((InternalInventoryHost) this.host, 10, 1);
        this.gridInvExt = new FilteredInternalInventory(this.gridInv, new CraftingGridFilter());
        this.craftingInv = new TransientCraftingContainer(new DummyMenu(), 3, 3);
        this.accepter = accepter;
    }

    public boolean isAwake() {
        return this.isAwake;
    }

    public boolean acceptJob(IPatternDetails patternDetails, KeyCounter[] table, Direction where) {
        if (this.myPattern.isEmpty()) {
            if (this.gridInv.isEmpty() && patternDetails instanceof IMolecularAssemblerSupportedPattern pattern) {
                // Snapshot the pushed ingredients so a rejected push can hand them back untouched.
                var backup = copyTable(table);

                this.forcePlan = true;
                this.myPlan = pattern;
                this.pushDirection = where;
                this.fillGrid(table, pattern);

                // A push the grid cannot assemble must be refused here. Accepting it fills the grid while
                // hasMats() stays false, so the thread sleeps with a stored plan and no later push can get in.
                if (this.hasMats()) {
                    this.updateSleepiness();
                    this.saveChanges();
                    return true;
                }

                clearGrid();
                restoreTable(table, backup);
                this.forcePlan = false;
                this.myPlan = null;
                this.pushDirection = null;
            }
        }
        return false;
    }

    public void stop() {
        this.myPlan = null;
        this.myPattern = ItemStack.EMPTY;
        this.progress = 0;
        this.ejectHeldItems();
        this.updateSleepiness();
    }

    public CompoundTag writeNBT() {
        var data = new CompoundTag();
        var pattern = this.myPlan != null ? this.myPlan.getDefinition().toStack() : this.myPattern;
        if (!pattern.isEmpty()) {
            var compound = new CompoundTag();
            pattern.save(compound);
            data.put("myPlan", compound);
            data.putInt("pushDirection", this.pushDirection.ordinal());
        }
        return data;
    }

    public void readNBT(CompoundTag data) {
        this.forcePlan = false;
        this.myPattern = ItemStack.EMPTY;
        this.myPlan = null;
        if (data.contains("myPlan")) {
            var pattern = ItemStack.of(data.getCompound("myPlan"));
            if (!pattern.isEmpty()) {
                this.forcePlan = true;
                this.myPattern = pattern;
                this.pushDirection = Direction.values()[data.getInt("pushDirection")];
            }
        }
        this.recalculatePlan();
    }

    public InternalInventory getInternalInventory() {
        return this.gridInv;
    }

    public InternalInventory getExposedInventoryForSide() {
        return this.gridInvExt;
    }

    public int getCraftingProgress() {
        return (int) this.progress;
    }

    public TickRateModulation tick(int cards, int ticksSinceLastCall) {
        if (!this.gridInv.getStackInSlot(9).isEmpty()) {
            this.pushOut(this.gridInv.getStackInSlot(9));
            if (this.gridInv.getStackInSlot(9).isEmpty()) {
                this.saveChanges();
            }
            this.ejectHeldItems();
            this.updateSleepiness();
            this.progress = 0;
            return this.isAwake ? TickRateModulation.IDLE : TickRateModulation.SLEEP;
        }
        if (this.myPlan == null) {
            // clear possible jammed stuffs
            this.ejectHeldItems();
            this.updateSleepiness();
            return TickRateModulation.SLEEP;
        }
        if (this.reboot) {
            ticksSinceLastCall = 1;
        }
        if (!this.isAwake) {
            return TickRateModulation.SLEEP;
        }
        this.reboot = false;
        this.progress += this.userPower(ticksSinceLastCall, getProgressPerTick(cards), MolecularAssemblerBlockEntity.getPowerFactor(cards));
        if (this.progress >= 100) {
            return this.onCraftingDone();
        }
        return TickRateModulation.FASTER;
    }

    protected TickRateModulation onCraftingDone() {
        for (int x = 0; x < this.craftingInv.getContainerSize(); x++) {
            this.craftingInv.setItem(x, this.gridInv.getStackInSlot(x));
        }
        this.progress = 0;
        this.output = this.assemblePattern(this.craftingInv);
        if (!this.output.isEmpty()) {
            var craftingRemainders = this.myPlan.getRemainingItems(this.craftingInv);
            this.pushOut(this.output.copy());
            for (int x = 0; x < this.craftingInv.getContainerSize(); x++) {
                this.gridInv.setItemDirect(x, craftingRemainders.get(x));
            }
            this.reset();
            return this.isAwake ? TickRateModulation.IDLE : TickRateModulation.SLEEP;
        } else {
            ExtendedAE.LOGGER.warn("Molecular Assembler failed to craft, the crafting ingredients are returned.");
            this.reset();
            return TickRateModulation.FASTER;
        }
    }

    protected final void reset() {
        this.forcePlan = false;
        this.myPlan = null;
        this.pushDirection = null;
        this.ejectHeldItems();
        this.saveChanges();
        this.updateSleepiness();
    }

    /**
     * Drops a plan that can no longer be assembled. The grid keeps its items: with the plan gone they all count as
     * invalid, so ejectHeldItems() hands one back per tick and none are lost.
     */
    private void abortPlan() {
        this.progress = 0;
        this.reset();
    }

    private void clearGrid() {
        for (int i = 0; i < 9; i++) {
            this.gridInv.setItemDirect(i, ItemStack.EMPTY);
        }
    }

    private static KeyCounter[] copyTable(KeyCounter[] table) {
        var backup = new KeyCounter[table.length];
        for (int i = 0; i < table.length; i++) {
            backup[i] = table[i].copy();
        }
        return backup;
    }

    private static void restoreTable(KeyCounter[] table, KeyCounter[] backup) {
        for (int i = 0; i < table.length; i++) {
            table[i].clear();
            table[i].addAll(backup[i]);
            backup[i].clear();
        }
    }

    protected ItemStack assemblePattern(CraftingContainer input) {
        return this.myPlan.assemble(input, this.host.getLevel());
    }

    public void recalculatePlan() {
        this.reboot = true;
        if (this.forcePlan) {
            if (this.host.getLevel() != null && myPlan == null) {
                if (!myPattern.isEmpty()) {
                    if (PatternDetailsHelper.decodePattern(myPattern, this.host.getLevel()) instanceof IMolecularAssemblerSupportedPattern supportedPlan) {
                        this.myPlan = supportedPlan;
                    }
                }
                this.myPattern = ItemStack.EMPTY;
                if (myPlan == null) {
                    AELog.warn("Unable to restore auto-crafting pattern after load: %s", myPattern);
                    this.forcePlan = false;
                } else if (!this.gridInv.isEmpty() && !this.hasMats()) {
                    // The restored plan no longer matches the restored grid. Nothing would wake the thread again
                    // and acceptJob() refuses new work while the grid is occupied, so drop the plan here.
                    this.abortPlan();
                }
            }
            return;
        }

        this.progress = 0;
        this.myPlan = null;
        this.myPattern = ItemStack.EMPTY;
        this.pushDirection = null;
        this.updateSleepiness();
    }

    @Nullable
    public IMolecularAssemblerSupportedPattern getCurrentPattern() {
        if (this.host.isClientSide()) {
            return null;
        } else {
            return myPlan;
        }
    }

    public static int getProgressPerTick(int speedCards) {
        return 2 * MolecularAssemblerBlockEntity.getProgressPerTick(speedCards);
    }

    private int userPower(int ticksPassed, int bonusValue, double acceleratorTax) {
        var grid = this.girdHost.getMainNode().getGrid();
        if (grid != null) {
            var safePower = Math.min(ticksPassed * bonusValue * acceleratorTax, 5000);
            return (int) (grid.getEnergyService().extractAEPower(safePower, Actionable.MODULATE, PowerMultiplier.CONFIG) / acceleratorTax);
        } else {
            return 0;
        }
    }

    protected void ejectHeldItems() {
        if (this.gridInv.getStackInSlot(9).isEmpty()) {
            for (int x = 0; x < 9; x++) {
                final ItemStack is = this.gridInv.getStackInSlot(x);
                if (!is.isEmpty() && (this.myPlan == null || !this.myPlan.isItemValid(x, AEItemKey.of(is), this.host.getLevel()))) {
                    this.gridInv.setItemDirect(9, is);
                    this.gridInv.setItemDirect(x, ItemStack.EMPTY);
                    this.saveChanges();
                    return;
                }
            }
        }
    }

    protected void pushOut(ItemStack output) {
        if (this.pushDirection == null) {
            for (Direction d : Direction.values()) {
                output = this.pushTo(output, d);
            }
        } else {
            output = this.pushTo(output, this.pushDirection);
        }
        if (output.isEmpty() && this.forcePlan) {
            this.forcePlan = false;
            this.recalculatePlan();
        }
        this.gridInv.setItemDirect(9, output);
    }

    protected final void saveChanges() {
        this.host.saveChanges();
    }

    private ItemStack pushTo(ItemStack output, Direction d) {
        if (output.isEmpty() || this.host.getLevel() == null) {
            return output;
        }
        final BlockEntity te = this.host.getLevel().getBlockEntity(this.host.getBlockPos().relative(d));
        if (te == null) {
            return output;
        }
        var adaptor = InternalInventory.wrapExternal(this.host.getLevel(), te.getBlockPos(), d.getOpposite());
        if (adaptor == null) {
            return output;
        }
        final int size = output.getCount();
        output = adaptor.addItems(output);
        final int newSize = output.isEmpty() ? 0 : output.getCount();
        if (size != newSize) {
            this.saveChanges();
        }
        return output;
    }

    public void fillGrid(KeyCounter[] table, IMolecularAssemblerSupportedPattern adapter) {
        adapter.fillCraftingGrid(table, this.gridInv::setItemDirect);
        // Sanity check
        for (var list : table) {
            list.removeZeros();
            if (!list.isEmpty()) {
                throw new RuntimeException("Could not fill grid with some items, including " + list.iterator().next());
            }
        }
    }

    public void updateSleepiness() {
        final boolean wasEnabled = this.isAwake;
        this.isAwake = this.myPlan != null && this.hasMats() || this.canPush();
        if (wasEnabled != this.isAwake) {
            this.accepter.send(this.isAwake);
        }
    }

    protected boolean hasMats() {
        if (this.myPlan == null) {
            return false;
        }
        for (int x = 0; x < this.craftingInv.getContainerSize(); x++) {
            this.craftingInv.setItem(x, this.gridInv.getStackInSlot(x));
        }
        return !this.myPlan.assemble(this.craftingInv, this.host.getLevel()).isEmpty();
    }

    private boolean canPush() {
        return !this.gridInv.getStackInSlot(9).isEmpty();
    }

    public ItemStack getOutput() {
        return this.output;
    }

    private static class CraftingGridFilter implements IAEItemFilter {

        @Override
        public boolean allowExtract(InternalInventory inv, int slot, int amount) {
            return slot == 9;
        }

        @Override
        public boolean allowInsert(InternalInventory inv, int slot, ItemStack stack) {
            return false;
        }
    }

    private static class DummyMenu extends AutoCraftingMenu {

        @Override
        public void slotsChanged(@NotNull Container container) {
            // NO-OP
        }
    }

    public interface SignalAccepter {

        void send(boolean signal);
    }
}
