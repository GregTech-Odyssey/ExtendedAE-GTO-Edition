package com.glodblock.github.extendedae.common.parts;

import com.glodblock.github.extendedae.ExtendedAE;
import com.glodblock.github.extendedae.api.BatchMode;
import com.glodblock.github.extendedae.config.EPPConfig;
import com.glodblock.github.extendedae.container.ContainerPreciseExportBus;
import com.glodblock.github.extendedae.util.Ae2Reflect;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;

import appeng.api.behaviors.StackTransferContext;
import appeng.api.config.Actionable;
import appeng.api.config.RedstoneMode;
import appeng.api.config.Settings;
import appeng.api.config.YesNo;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingLink;
import appeng.api.networking.crafting.ICraftingService;
import appeng.api.networking.storage.IStorageService;
import appeng.api.parts.IPartItem;
import appeng.api.parts.IPartModel;
import appeng.api.stacks.AEKey;
import appeng.api.storage.StorageHelper;
import appeng.core.AppEngBase;
import appeng.core.definitions.AEItems;
import appeng.helpers.externalstorage.GenericStackInv;
import appeng.hooks.ticking.TickHandler;
import appeng.parts.PartModel;
import appeng.parts.automation.ExportBusPart;
import appeng.parts.automation.StackWorldBehaviors;
import appeng.util.ConfigInventory;

import java.util.Arrays;
import java.util.List;

public class PartPreciseExportBus extends ExportBusPart {

    public static List<ResourceLocation> MODELS = Arrays.asList(
            new ResourceLocation(ExtendedAE.MODID, "part/precise_export_bus_base"),
            new ResourceLocation(AppEngBase.MOD_ID, "part/export_bus_on"),
            new ResourceLocation(AppEngBase.MOD_ID, "part/export_bus_off"),
            new ResourceLocation(AppEngBase.MOD_ID, "part/export_bus_has_channel"));

    public static final PartModel MODELS_OFF = new PartModel(MODELS.get(0), MODELS.get(2));
    public static final PartModel MODELS_ON = new PartModel(MODELS.get(0), MODELS.get(1));
    public static final PartModel MODELS_HAS_CHANNEL = new PartModel(MODELS.get(0), MODELS.get(3));
    private ConfigInventory config;
    private GenericStackInv pending;
    private BatchMode mode = BatchMode.EXACT;

    public PartPreciseExportBus(IPartItem<?> partItem) {
        super(partItem);
    }

    public void setMode(BatchMode mode) {
        this.mode = mode;
    }

    public BatchMode getMode() {
        return this.mode;
    }

    @Override
    public void readFromNBT(CompoundTag extra) {
        super.readFromNBT(extra);
        this.config.readFromChildTag(extra, "config2");
        if (extra.contains("pendingCrafts")) {
            var inv = ConfigInventory.configStacks(null, this.config.size(), null, true);
            inv.readFromChildTag(extra, "pendingCrafts");
            this.pending = inv.isEmpty() ? null : inv;
        } else {
            this.pending = null;
        }
        this.mode = BatchMode.values()[extra.getByte("mode")];
    }

    @Override
    public void writeToNBT(CompoundTag extra) {
        super.writeToNBT(extra);
        this.config.writeToChildTag(extra, "config2");
        if (this.pending != null) {
            this.pending.writeToChildTag(extra, "pendingCrafts");
        } else {
            extra.remove("pendingCrafts");
        }
        extra.putByte("mode", (byte) this.mode.ordinal());
    }

    @Override
    public ConfigInventory getConfig() {
        if (this.config == null) {
            this.config = new PreciseInventory(this);
        }
        return this.config;
    }

    private boolean craftOnly() {
        return isCraftingEnabled() && this.getConfigManager().getSetting(Settings.CRAFT_ONLY) == YesNo.YES;
    }

    private boolean isCraftingEnabled() {
        return isUpgradedWith(AEItems.CRAFTING_CARD);
    }

    @Override
    public void addAdditionalDrops(List<ItemStack> drops, boolean wrenched) {
        super.addAdditionalDrops(drops, wrenched);
        if (pending != null) {
            for (int i = 0; i < pending.size(); i++) {
                var stack = pending.getStack(i);
                if (stack != null) {
                    stack.what().addDrops(stack.amount(), drops, getLevel(), getBlockEntity().getBlockPos());
                }
            }
        }
    }

    @Override
    public void clearContent() {
        super.clearContent();
        pending = null;
    }

    @SuppressWarnings("UnstableApiUsage")
    @Override
    public long insertCraftedItems(ICraftingLink link, AEKey what, long amount, Actionable mode) {
        if (amount <= 0 || !getMainNode().isActive() || getMainNode().getGrid() == null) {
            return 0;
        }
        int slot = Ae2Reflect.getCraftingSlot(this, link);
        if (slot < 0 || slot >= availableSlots()) {
            return 0;
        }
        var stack = getConfig().getStack(slot);
        if (stack == null || stack.what() != what) {
            return 0;
        }
        var held = pending == null ? null : pending.getStack(slot);
        if (held != null && held.what() != what) {
            return 0;
        }
        long batch = stack.amount();
        long buffered = held == null ? 0 : held.amount();
        long needed = batch - buffered;
        if (needed <= 0) {
            return 0;
        }
        // CPU 可分次回送，拒收的部分会流向网络，不会重试同一次交付。
        if (amount < needed) {
            if (mode == Actionable.MODULATE) {
                if (pending == null) {
                    pending = ConfigInventory.configStacks(null, config.size(), null, true);
                }
                long stored = pending.insert(slot, what, amount, mode);
                if (stored > 0) {
                    getHost().markForSave();
                }
                return stored;
            }
            return amount;
        }
        if (getExportStrategy().push(what, batch, Actionable.SIMULATE) != batch) {
            return 0;
        }
        if (mode == Actionable.SIMULATE) {
            return needed;
        }
        long pushed = getExportStrategy().push(what, batch, mode);
        if (pushed > 0) {
            throughputCounter.remove(what, pushed);
        }
        if (buffered > 0 && pushed > 0) {
            pushed -= pending.extract(slot, what, pushed, mode);
            if (pending.isEmpty()) {
                pending = null;
            }
            getHost().markForSave();
        }
        return pushed;
    }

    @Override
    public void jobStateChange(ICraftingLink link) {
        super.jobStateChange(link);
        if (pending != null) {
            // 合成完成回调可能仍在网络插入过程中，等本次插入结束后再退回，避免依赖下一次红石脉冲。
            TickHandler.INSTANCE.addCallable(null, () -> {
                if (pending != null && getMainNode().isActive()) {
                    flushOrphanedPending(getMainNode().getGrid().getStorageService());
                }
            });
        }
    }

    private void flushOrphanedPending(IStorageService storageService) {
        int activeSlots = availableSlots();
        // 63 个槽位，同一种资源也可能对应多个独立任务。
        long activeJobs = 0;
        for (var link : getRequestedJobs()) {
            if (!link.isDone() && !link.isCanceled()) {
                int slot = Ae2Reflect.getCraftingSlot(this, link);
                if (slot >= 0) activeJobs |= 1L << slot;
            }
        }
        var inv = storageService.getInventory();
        boolean changed = false;
        for (int i = 0; i < pending.size(); i++) {
            var held = pending.getStack(i);
            if (held == null) {
                continue;
            }
            var cfg = i < activeSlots ? getConfig().getStack(i) : null;
            if ((activeJobs & (1L << i)) == 0 || cfg == null || cfg.what() != held.what() || held.amount() >= cfg.amount()) {
                long returned = inv.insert(held.what(), held.amount(), Actionable.MODULATE, this.source);
                if (returned > 0) {
                    pending.extract(i, held.what(), returned, Actionable.MODULATE);
                    changed = true;
                }
            }
        }
        if (changed) {
            if (pending.isEmpty()) {
                pending = null;
            }
            getHost().markForSave();
        }
    }

    @SuppressWarnings("UnstableApiUsage")
    private void attemptCrafting(StackTransferContext context, ICraftingService cg, int slotToExport, AEKey what, long targetAmount) {
        if (pending != null && pending.getStack(slotToExport) != null) {
            return;
        }
        var amount = getExportStrategy().push(what, targetAmount, Actionable.SIMULATE);
        if (amount == targetAmount) {
            requestCrafting(cg, slotToExport, what, amount);
            context.reduceOperationsRemaining(Math.max(1, amount / what.getAmountPerOperation()));
        }
    }

    @SuppressWarnings("UnstableApiUsage")
    @Override
    protected boolean doBusWork(IGrid grid) {
        var storageService = grid.getStorageService();
        if (this.pending != null) {
            flushOrphanedPending(storageService);
        }
        var cg = grid.getCraftingService();
        var schedulingMode = this.getConfigManager().getSetting(Settings.SCHEDULING_MODE);

        var context = Ae2Reflect.getExportContext(this, storageService, grid.getEnergyService());

        int x;
        for (x = 0; x < this.availableSlots() && context.hasOperationsLeft(); x++) {
            final int slotToExport = this.getStartingSlot(schedulingMode, x);
            var stack = getConfig().getStack(slotToExport);

            if (stack == null) {
                continue;
            }
            var what = stack.what();
            var amount = stack.amount();
            if (amount <= 0) {
                continue;
            }
            var transferFactor = what.getAmountPerOperation();

            if (this.craftOnly()) {
                this.attemptCrafting(context, cg, slotToExport, what, amount);
                continue;
            }

            long before = context.getOperationsRemaining();
            if (before < Math.max(1, amount / transferFactor)) {
                continue;
            }

            long fit = (long) before * transferFactor / amount;
            long batches = Math.max(1, Math.min(this.getTickRateCompensation(), fit));
            long ceil = this.useExactAmount() ? simulateExtract(context, what, batches * amount) : (simulateExtract(context, what, (long) before * transferFactor) / amount * amount);
            long canHold = getExportStrategy().push(what, ceil, Actionable.SIMULATE) / amount * amount;
            if (canHold > 0) {
                var realSend = getExportStrategy().transfer(context, what, canHold);
                if (realSend > 0) {
                    context.reduceOperationsRemaining(Math.max(1, canHold / transferFactor));
                }
            }

            if (before == context.getOperationsRemaining() && this.isCraftingEnabled()) {
                this.attemptCrafting(context, cg, slotToExport, what, amount);
            }
        }

        // Round-robin should only advance if something was actually exported
        if (context.hasDoneWork()) {
            this.updateSchedulingMode(schedulingMode, x);
        }

        return context.hasDoneWork();
    }

    private boolean useExactAmount() {
        if (this.getUpgrades().isInstalled(AEItems.REDSTONE_CARD)) {
            return this.getRSMode() == RedstoneMode.SIGNAL_PULSE;
        }
        return this.mode == BatchMode.EXACT;
    }

    @Override
    public IPartModel getStaticModels() {
        if (this.isActive() && this.isPowered()) {
            return MODELS_HAS_CHANNEL;
        } else if (this.isPowered()) {
            return MODELS_ON;
        } else {
            return MODELS_OFF;
        }
    }

    @Override
    protected int getOperationsPerTick() {
        return super.getOperationsPerTick() * EPPConfig.busSpeed;
    }

    @Override
    protected MenuType<?> getMenuType() {
        return ContainerPreciseExportBus.TYPE;
    }

    @SuppressWarnings("UnstableApiUsage")
    private static long simulateExtract(StackTransferContext context, AEKey what, long amount) {
        var inv = context.getInternalStorage();
        return StorageHelper.poweredExtraction(
                context.getEnergySource(),
                inv.getInventory(),
                what,
                amount,
                context.getActionSource(),
                Actionable.SIMULATE);
    }

    static class PreciseInventory extends ConfigInventory {

        protected PreciseInventory(PartPreciseExportBus host) {
            super(StackWorldBehaviors.hasExportStrategyFilter(), Mode.CONFIG_STACKS, 63, () -> Ae2Reflect.updatePartState(host), true);
        }

        @Override
        public long getMaxAmount(AEKey key) {
            return 64L * key.getAmountPerUnit();
        }
    }
}
