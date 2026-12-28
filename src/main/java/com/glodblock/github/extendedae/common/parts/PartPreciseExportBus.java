package com.glodblock.github.extendedae.common.parts;

import com.glodblock.github.extendedae.ExtendedAE;
import com.glodblock.github.extendedae.api.BatchMode;
import com.glodblock.github.extendedae.config.EPPConfig;
import com.glodblock.github.extendedae.container.ContainerPreciseExportBus;
import com.glodblock.github.extendedae.util.Ae2Reflect;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;

import appeng.api.behaviors.StackTransferContext;
import appeng.api.config.Actionable;
import appeng.api.config.RedstoneMode;
import appeng.api.config.Settings;
import appeng.api.config.YesNo;
import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNodeListener;
import appeng.api.networking.crafting.ICraftingLink;
import appeng.api.networking.crafting.ICraftingService;
import appeng.api.networking.storage.IStorageService;
import appeng.api.parts.IPartItem;
import appeng.api.parts.IPartModel;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.storage.StorageHelper;
import appeng.core.AppEngBase;
import appeng.core.definitions.AEItems;
import appeng.helpers.externalstorage.GenericStackInv;
import appeng.hooks.ticking.TickHandler;
import appeng.me.service.CraftingService;
import appeng.parts.PartModel;
import appeng.parts.automation.ExportBusPart;
import appeng.parts.automation.StackWorldBehaviors;
import appeng.util.ConfigInventory;
import appeng.util.SettingsFrom;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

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
    // 从异步计算开始记录请求。已提交的链接由 AE2 跟踪到结束，换配置不能复用旧计划。
    private GenericStack[] requests;
    private GenericStackInv pending;
    // 暂存属于首次回送时的批次。零表示只能返网，不能用来拼新批次。
    private long[] pendingBatches;
    private UUID[] detachedJobs;
    private boolean retryQueued;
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
        requests = null;
        var jobs = getRequestedJobs();
        if (!jobs.isEmpty()) {
            // 旧存档的合成链接不含请求信息，只能沿用读档时的槽位配置。
            var saved = config;
            if (extra.contains("craftRequests")) {
                saved = ConfigInventory.configStacks(null, config.size(), null, true);
                saved.readFromChildTag(extra, "craftRequests");
            }
            requests = new GenericStack[config.size()];
            for (var link : jobs) {
                int slot = Ae2Reflect.getCraftingSlot(this, link);
                requests[slot] = saved.getStack(slot);
            }
        }
        clearPending();
        if (extra.contains("pendingCrafts")) {
            var inv = ConfigInventory.configStacks(null, config.size(), null, true);
            inv.readFromChildTag(extra, "pendingCrafts");
            if (!inv.isEmpty()) {
                pending = inv;
                pendingBatches = Arrays.copyOf(extra.getLongArray("pendingBatches"), config.size());
                readDetachedJobs(extra);
            }
        }
        this.mode = BatchMode.values()[extra.getByte("mode")];
    }

    @Override
    public void writeToNBT(CompoundTag extra) {
        super.writeToNBT(extra);
        this.config.writeToChildTag(extra, "config2");
        var jobs = getRequestedJobs();
        if (requests != null && !jobs.isEmpty()) {
            var saved = ConfigInventory.configStacks(null, config.size(), null, true);
            for (var link : jobs) {
                int slot = Ae2Reflect.getCraftingSlot(this, link);
                saved.setStack(slot, requests[slot]);
            }
            saved.writeToChildTag(extra, "craftRequests");
        } else {
            extra.remove("craftRequests");
        }
        if (this.pending != null) {
            this.pending.writeToChildTag(extra, "pendingCrafts");
            extra.putLongArray("pendingBatches", pendingBatches.clone());
            writeDetachedJobs(extra, pending);
        } else {
            extra.remove("pendingCrafts");
            extra.remove("pendingBatches");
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
    public void exportSettings(SettingsFrom mode, CompoundTag output) {
        super.exportSettings(mode, output);
        if (mode != SettingsFrom.DISMANTLE_ITEM || pending == null) return;
        // 掉落预览也可能调用这里，不修改库存。流体没有实体掉落，随总线物品带走。
        var fluids = ConfigInventory.configStacks(null, config.size(), null, true);
        for (int i = 0; i < pending.size(); i++) {
            var stack = pending.getStack(i);
            if (stack != null && stack.what() instanceof AEFluidKey) fluids.setStack(i, stack);
        }
        fluids.writeToChildTag(output, "pendingCrafts");
        writeDetachedJobs(output, fluids);
        for (var link : getRequestedJobs()) {
            int slot = Ae2Reflect.getCraftingSlot(this, link);
            if (fluids.getStack(slot) != null) output.putUUID("pendingJob" + slot, link.getCraftingID());
        }
    }

    private void writeDetachedJobs(CompoundTag tag, GenericStackInv inventory) {
        if (detachedJobs == null) return;
        for (int i = 0; i < detachedJobs.length; i++) {
            if (detachedJobs[i] != null && inventory.getStack(i) != null) tag.putUUID("pendingJob" + i, detachedJobs[i]);
        }
    }

    private void readDetachedJobs(CompoundTag tag) {
        for (int i = 0; i < pending.size(); i++) {
            if (pending.getStack(i) != null && tag.hasUUID("pendingJob" + i)) {
                if (detachedJobs == null) detachedJobs = new UUID[pending.size()];
                detachedJobs[i] = tag.getUUID("pendingJob" + i);
            }
        }
    }

    @Override
    public void importSettings(SettingsFrom mode, CompoundTag input, @Nullable Player player) {
        super.importSettings(mode, input, player);
        if (mode != SettingsFrom.DISMANTLE_ITEM || !input.contains("pendingCrafts") || isClientSide()) return;
        if (player != null && player.isCreative()) return;
        var fluids = ConfigInventory.configStacks(null, config.size(), null, true);
        fluids.readFromChildTag(input, "pendingCrafts");
        if (fluids.isEmpty()) return;
        pending = fluids;
        pendingBatches = new long[config.size()];
        readDetachedJobs(input);
        getHost().markForSave();
        scheduleReturn();
    }

    @Override
    public void addAdditionalDrops(List<ItemStack> drops, boolean wrenched) {
        super.addAdditionalDrops(drops, wrenched);
        if (pending != null) {
            for (int i = 0; i < pending.size(); i++) {
                var stack = pending.getStack(i);
                if (stack == null || stack.what() instanceof AEFluidKey) continue;
                // AE2 按整个掉落列表限制数量。单槽最多暂存 63 件，逐槽生成避免后面的槽被截断。
                var slotDrops = new ArrayList<ItemStack>();
                stack.what().addDrops(stack.amount(), slotDrops, getLevel(), getBlockEntity().getBlockPos());
                drops.addAll(slotDrops);
            }
        }
    }

    @Override
    public void clearContent() {
        super.clearContent();
        clearPending();
    }

    private void clearPending() {
        pending = null;
        pendingBatches = null;
        detachedJobs = null;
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
        if (stack == null || stack.what() != what || (requests != null && !stack.equals(requests[slot]))) {
            return 0;
        }
        var held = pending == null ? null : pending.getStack(slot);
        if (held != null && (held.what() != what || pendingBatches[slot] != stack.amount())) {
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
                    pendingBatches = new long[config.size()];
                }
                long stored = pending.insert(slot, what, amount, mode);
                if (stored > 0) {
                    pendingBatches[slot] = batch;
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
                clearPending();
            }
            getHost().markForSave();
        }
        return pushed;
    }

    @Override
    public void jobStateChange(ICraftingLink link) {
        if (requests != null) {
            int slot = Ae2Reflect.getCraftingSlot(this, link);
            if (slot >= 0) requests[slot] = null;
        }
        super.jobStateChange(link);
        scheduleReturn();
    }

    @Override
    protected void onMainNodeStateChanged(IGridNodeListener.State reason) {
        super.onMainNodeStateChanged(reason);
        if (pending != null && getMainNode().isActive()) scheduleReturn();
    }

    @Override
    public void upgradesChanged() {
        super.upgradesChanged();
        scheduleReturn();
    }

    private void scheduleReturn() {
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
            if ((activeJobs & (1L << i)) != 0) {
                // 原 CPU 仍可能截获退回的产物，等链接结束再返网。
                if (pendingBatches[i] != 0 && (cfg == null || cfg.what() != held.what() || pendingBatches[i] != cfg.amount() || held.amount() >= cfg.amount())) {
                    pendingBatches[i] = 0;
                    changed = true;
                }
            } else {
                if (detachedJobs != null && detachedJobs[i] != null) {
                    if (isOriginalJobRunning(detachedJobs[i])) {
                        // 拆除后原链接不会立即失效。按世界刻重试，避免在同一次全局队列处理中反复入队。
                        if (!retryQueued) {
                            retryQueued = true;
                            TickHandler.INSTANCE.addCallable(getLevel(), () -> {
                                retryQueued = false;
                                scheduleReturn();
                            });
                        }
                        continue;
                    }
                }
                long returned = inv.insert(held.what(), held.amount(), Actionable.MODULATE, this.source);
                if (returned > 0) {
                    pending.extract(i, held.what(), returned, Actionable.MODULATE);
                    // 只退回一部分时，余量仍可能被带回原网络。
                    if (detachedJobs != null && returned == held.amount()) detachedJobs[i] = null;
                    changed = true;
                }
            }
        }
        if (changed) {
            if (pending.isEmpty()) {
                clearPending();
            }
            getHost().markForSave();
        }
    }

    private boolean isOriginalJobRunning(UUID id) {
        if (getMainNode().getGrid().getCraftingService() instanceof CraftingService service) {
            for (var cpu : service.craftingCPUClusters) {
                var link = cpu.craftingLogic.getLastLink();
                if (link != null && id.equals(link.getCraftingID())) return true;
            }
        }
        return false;
    }

    @SuppressWarnings("UnstableApiUsage")
    private void attemptCrafting(StackTransferContext context, ICraftingService cg, int slotToExport, AEKey what, long targetAmount) {
        if (pending != null && pending.getStack(slotToExport) != null) {
            return;
        }
        var amount = getExportStrategy().push(what, targetAmount, Actionable.SIMULATE);
        if (amount == targetAmount) {
            var stack = getConfig().getStack(slotToExport);
            if (requests == null) requests = new GenericStack[config.size()];
            var request = requests[slotToExport];
            if (request != null && !request.equals(stack)) {
                for (var link : getRequestedJobs()) {
                    if (Ae2Reflect.getCraftingSlot(this, link) == slotToExport) return;
                }
                Ae2Reflect.discardCraftingCalculation(this, slotToExport);
            }
            requests[slotToExport] = stack;
            requestCrafting(cg, slotToExport, what, amount);
            context.reduceOperationsRemaining(Math.ceilDiv(amount, what.getAmountPerOperation()));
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
            long before = context.getOperationsRemaining();
            long budget = before * transferFactor;
            if (amount > budget) continue;

            if (this.craftOnly()) {
                this.attemptCrafting(context, cg, slotToExport, what, amount);
                continue;
            }

            long limit = useExactAmount() ? Math.min(getTickRateCompensation(), budget / amount) * amount : budget;
            long ceil = simulateExtract(context, what, limit) / amount * amount;
            long canHold = getExportStrategy().push(what, ceil, Actionable.SIMULATE) / amount * amount;
            if (canHold > 0) {
                var realSend = getExportStrategy().transfer(context, what, canHold);
                if (realSend > 0) {
                    context.reduceOperationsRemaining(Math.ceilDiv(realSend, transferFactor));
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
            super(StackWorldBehaviors.hasExportStrategyFilter(), Mode.CONFIG_STACKS, 63, () -> {
                Ae2Reflect.updatePartState(host);
                host.scheduleReturn();
            }, true);
        }

        @Override
        public long getMaxAmount(AEKey key) {
            return 64L * key.getAmountPerUnit();
        }
    }
}
