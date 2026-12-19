package com.glodblock.github.extendedae.common.parts.base;

import net.minecraft.server.level.ServerLevel;

import appeng.api.behaviors.StackExportStrategy;
import appeng.api.behaviors.StackTransferContext;
import appeng.api.networking.IGrid;
import appeng.api.networking.energy.IEnergyService;
import appeng.api.networking.storage.IStorageService;
import appeng.api.parts.IPartCollisionHelper;
import appeng.api.parts.IPartItem;
import appeng.api.stacks.AEKey;
import appeng.core.settings.TickRates;
import appeng.parts.automation.IOBusPart;
import appeng.parts.automation.StackWorldBehaviors;
import appeng.util.prioritylist.IPartitionList;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jetbrains.annotations.Nullable;

@SuppressWarnings("UnstableApiUsage")
public abstract class PartSpecialExportBus extends IOBusPart {

    @Nullable
    protected StackExportStrategy exportStrategy;
    protected IPartitionList filter = null;
    @Nullable
    private ObjectArrayList<AEKey> exportKeys;
    @Nullable
    private LongArrayList exportAmounts;

    public PartSpecialExportBus(IPartItem<?> partItem) {
        super(TickRates.ExportBus, StackWorldBehaviors.hasExportStrategyFilter(), partItem);
    }

    protected StackExportStrategy getExportStrategy() {
        if (exportStrategy == null) {
            var self = this.getHost().getBlockEntity();
            var fromPos = self.getBlockPos().relative(this.getSide());
            var fromSide = getSide().getOpposite();
            exportStrategy = StackWorldBehaviors.createExportFacade((ServerLevel) getLevel(), fromPos, fromSide);
        }
        return exportStrategy;
    }

    @Override
    protected boolean doBusWork(IGrid grid) {
        var storageService = grid.getStorageService();
        var cached = storageService.getCachedInventory();
        if (cached.isEmpty()) {
            return false;
        }
        var filter = this.createFilter();
        var context = createTransferContext(storageService, grid.getEnergyService());
        if (!context.hasOperationsLeft()) {
            return false;
        }
        var keys = this.exportKeys;
        var amounts = this.exportAmounts;
        this.exportKeys = null;
        this.exportAmounts = null;
        if (keys == null) {
            keys = new ObjectArrayList<>();
            amounts = new LongArrayList();
        }
        try {
            var outKeys = keys;
            var outAmounts = amounts;
            cached.fastForEach((what, count) -> {
                if (count > 0 && filter.isListed(what)) {
                    outKeys.add(what);
                    outAmounts.add(count);
                }
            });
            var strategy = getExportStrategy();
            for (int i = 0, n = keys.size(); i < n && context.hasOperationsLeft(); i++) {
                var what = keys.get(i);
                var transferFactory = what.getAmountPerOperation();
                long amount = Math.min(amounts.getLong(i), (long) context.getOperationsRemaining() * transferFactory);
                amount = strategy.transfer(context, what, amount);
                if (amount > 0) {
                    context.reduceOperationsRemaining(Math.max(1, amount / transferFactory));
                }
            }
            return context.hasDoneWork();
        } finally {
            int size = keys.size();
            keys.clear();
            amounts.clear();
            if (size <= 64) {
                this.exportKeys = keys;
                this.exportAmounts = amounts;
            }
        }
    }

    @Override
    public void getBoxes(IPartCollisionHelper bch) {
        bch.addBox(4, 4, 12, 12, 12, 14);
        bch.addBox(5, 5, 14, 11, 11, 15);
        bch.addBox(6, 6, 15, 10, 10, 16);
        bch.addBox(6, 6, 11, 10, 10, 12);
    }

    protected abstract StackTransferContext createTransferContext(IStorageService storageService, IEnergyService energyService);

    protected abstract IPartitionList createFilter();
}
