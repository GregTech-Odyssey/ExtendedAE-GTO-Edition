package com.glodblock.github.extendedae.common.parts;

import com.glodblock.github.extendedae.ExtendedAE;
import com.glodblock.github.extendedae.api.ThresholdMode;
import com.glodblock.github.extendedae.container.ContainerThresholdExportBus;
import com.glodblock.github.extendedae.util.Ae2Reflect;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;

import appeng.api.config.Actionable;
import appeng.api.config.Settings;
import appeng.api.networking.IGrid;
import appeng.api.parts.IPartItem;
import appeng.api.parts.IPartModel;
import appeng.core.AppEngBase;
import appeng.parts.PartModel;
import appeng.parts.automation.ExportBusPart;
import appeng.parts.automation.StackWorldBehaviors;
import appeng.util.ConfigInventory;
import appeng.util.SettingsFrom;

import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;

public class PartThresholdExportBus extends ExportBusPart {

    public static List<ResourceLocation> MODELS = Arrays.asList(
            new ResourceLocation(ExtendedAE.MODID, "part/threshold_export_bus_base"),
            new ResourceLocation(AppEngBase.MOD_ID, "part/export_bus_on"),
            new ResourceLocation(AppEngBase.MOD_ID, "part/export_bus_off"),
            new ResourceLocation(AppEngBase.MOD_ID, "part/export_bus_has_channel"));

    public static final PartModel MODELS_OFF = new PartModel(MODELS.get(0), MODELS.get(2));
    public static final PartModel MODELS_ON = new PartModel(MODELS.get(0), MODELS.get(1));
    public static final PartModel MODELS_HAS_CHANNEL = new PartModel(MODELS.get(0), MODELS.get(3));
    private ConfigInventory config;
    private ThresholdMode mode = ThresholdMode.GREATER;

    public PartThresholdExportBus(IPartItem<?> partItem) {
        super(partItem);
    }

    public void setMode(ThresholdMode mode) {
        this.mode = mode;
    }

    public ThresholdMode getMode() {
        return this.mode;
    }

    @Override
    public void readFromNBT(CompoundTag extra) {
        super.readFromNBT(extra);
        this.config.readFromChildTag(extra, "config2");
        this.mode = ThresholdMode.values()[extra.getByte("cmod")];
    }

    @Override
    public void writeToNBT(CompoundTag extra) {
        super.writeToNBT(extra);
        this.config.writeToChildTag(extra, "config2");
        extra.putByte("cmod", (byte) this.mode.ordinal());
    }

    @Override
    public ConfigInventory getConfig() {
        if (this.config == null) {
            this.config = ConfigInventory.configStacks(StackWorldBehaviors.hasExportStrategyFilter(), 63, () -> Ae2Reflect.updatePartState(this), true);
        }
        return this.config;
    }

    @Override
    public void importSettings(SettingsFrom mode, CompoundTag input, @Nullable Player player) {
        super.importSettings(mode, input, player);
        this.mode = ThresholdMode.values()[input.getByte("cmod")];
    }

    @Override
    public void exportSettings(SettingsFrom mode, CompoundTag output) {
        super.exportSettings(mode, output);
        output.putByte("cmod", (byte) this.mode.ordinal());
    }

    @SuppressWarnings("UnstableApiUsage")
    @Override
    protected boolean doBusWork(IGrid grid) {
        var storageService = grid.getStorageService();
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
            long threshold = stack.amount();
            long stored = storageService.getCachedInventory().get(what);
            var transferFactor = what.getAmountPerOperation();
            long amount = (long) context.getOperationsRemaining() * transferFactor;
            if (this.mode == ThresholdMode.GREATER) {
                if (stored <= threshold) {
                    continue;
                }
                // 同一刻内其他总线或重复配置槽可能已经取走了部分库存。
                long limit = threshold + Math.min(amount, stored - threshold);
                amount = storageService.getInventory().extract(what, limit, Actionable.SIMULATE, context.getActionSource()) - threshold;
                if (amount <= 0) {
                    continue;
                }
            } else if (stored > threshold) {
                continue;
            }
            amount = getExportStrategy().transfer(context, what, amount);
            if (amount > 0) {
                context.reduceOperationsRemaining(Math.max(1, amount / transferFactor));
            }
        }

        // Round-robin should only advance if something was actually exported
        if (context.hasDoneWork()) {
            this.updateSchedulingMode(schedulingMode, x);
        }

        return context.hasDoneWork();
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
    protected MenuType<?> getMenuType() {
        return ContainerThresholdExportBus.TYPE;
    }
}
