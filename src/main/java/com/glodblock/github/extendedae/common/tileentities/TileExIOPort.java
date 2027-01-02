package com.glodblock.github.extendedae.common.tileentities;

import com.glodblock.github.extendedae.common.EPPItemAndBlock;
import com.glodblock.github.extendedae.util.Ae2Reflect;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

import appeng.api.networking.IGridNode;
import appeng.api.networking.ticking.TickRateModulation;
import appeng.api.upgrades.UpgradeInventories;
import appeng.blockentity.storage.IOPortBlockEntity;
import appeng.core.definitions.AEItems;

import com.glodblock.github.glodium.util.GlodUtil;

public class TileExIOPort extends IOPortBlockEntity {

    private long operationsPerTick;

    public TileExIOPort(BlockPos pos, BlockState blockState) {
        super(GlodUtil.getTileType(TileExIOPort.class, TileExIOPort::new, EPPItemAndBlock.EX_IO_PORT), pos, blockState);
        Ae2Reflect.setIOPortUpgrade(this, UpgradeInventories.forMachine(EPPItemAndBlock.EX_IO_PORT, 5, this::saveChanges));
    }

    @Override
    public TickRateModulation tickingRequest(IGridNode node, int ticksSinceLastCall) {
        if (!this.getMainNode().isActive()) {
            return TickRateModulation.IDLE;
        }

        // GTOCore adjusts itemsToMove at the getGrid() call for tiered speed cards.
        long itemsToMove = 2048;

        switch (this.getUpgrades().getInstalledUpgrades(AEItems.SPEED_CARD)) {
            case 1 -> itemsToMove *= 2;
            case 2 -> itemsToMove *= 8;
            case 3 -> itemsToMove *= 32;
            case 4 -> itemsToMove *= 128;
            case 5 -> itemsToMove *= 512;
        }

        var grid = getMainNode().getGrid();
        if (grid == null) {
            return TickRateModulation.IDLE;
        }

        operationsPerTick = itemsToMove;
        return super.tickingRequest(node, ticksSinceLastCall);
    }

    @Override
    protected long getOperationsPerTick() {
        return operationsPerTick;
    }
}
