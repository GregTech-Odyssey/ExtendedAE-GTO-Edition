package com.glodblock.github.extendedae.common.me.wireless;

import com.glodblock.github.extendedae.ExtendedAE;
import com.glodblock.github.extendedae.config.EPPConfig;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import appeng.api.networking.GridHelper;
import appeng.api.networking.IGridNode;
import appeng.api.networking.security.IActionHost;
import appeng.me.service.helpers.ConnectionWrapper;

import org.jetbrains.annotations.Nullable;

public class WirelessConnect implements IActionHost {

    private final WirelessNode host;
    private WirelessNetwork network;
    private ConnectionWrapper connection;
    private long thisSide;
    private boolean shutdown = true;
    private double dis;

    public WirelessConnect(WirelessNode connector) {
        this.host = connector;
    }

    public void active() {
        if (this.network == null && this.host.getLevel() instanceof ServerLevel level) {
            this.network = WirelessNetwork.get(level);
        }
    }

    public void updateStatus() {
        if (this.network == null) return;

        long frequency = this.host.getFrequency();
        if (this.thisSide != frequency && this.thisSide != -frequency) {
            this.unregister();
            // 0 表示未配对，最小负数取反后仍是自身，二者都不能作为端点。
            if (frequency == 0 || frequency == Long.MIN_VALUE) return;
            if (!this.tryRegister(-frequency) && !this.tryRegister(frequency)) return;
        }

        var other = this.getPeer();
        if (other == null) {
            this.disconnect();
            return;
        }

        this.dis = Math.sqrt(this.host.getBlockPos().distSqr(other.host.getBlockPos()));
        if (this.dis > EPPConfig.wirelessMaxRange) {
            this.disconnect();
            return;
        }

        this.shutdown = false;
        var localNode = this.host.getGridNode();
        var remoteNode = other.host.getGridNode();
        if (this.connection != null && this.connection.getConnection() != null) {
            var link = this.connection.getConnection();
            if ((link.a() == localNode && link.b() == remoteNode) || (link.a() == remoteNode && link.b() == localNode)) {
                return;
            }
        }

        this.releaseConnection();
        other.releaseConnection();
        if (localNode != null && remoteNode != null) {
            try {
                this.connection = other.connection = new ConnectionWrapper(GridHelper.createConnection(localNode, remoteNode));
            } catch (IllegalStateException e) {
                ExtendedAE.LOGGER.debug(e.getMessage());
            }
        }
    }

    @SuppressWarnings("deprecation")
    private boolean tryRegister(long side) {
        var existing = this.network.endpoints.get(side);
        if (existing != null) {
            var level = this.host.getLevel();
            var pos = existing.host.getBlockPos();
            if (level.hasChunkAt(pos) && level.getBlockEntity(pos) == existing.host.getBlockEntity()) return false;
            existing.destroy();
        }
        this.network.endpoints.put(side, this);
        this.thisSide = side;
        return true;
    }

    @Nullable
    private WirelessConnect getPeer() {
        return this.thisSide == 0 ? null : this.network.endpoints.get(-this.thisSide);
    }

    public double getDistance() {
        return this.dis;
    }

    public boolean isConnected() {
        return !this.shutdown;
    }

    @Nullable
    public BlockPos getOtherSide() {
        var other = this.getPeer();
        return other == null ? null : other.host.getBlockPos();
    }

    private void releaseConnection() {
        if (this.connection != null && this.connection.getConnection() != null) {
            var link = this.connection.getConnection();
            this.connection.setConnection(null);
            link.destroy();
        }
        this.connection = null;
    }

    private void disconnect() {
        this.shutdown = true;
        this.dis = 0;
        this.releaseConnection();
    }

    private void unregister() {
        if (this.thisSide == 0) return;
        var other = this.getPeer();
        this.network.endpoints.remove(this.thisSide);
        this.thisSide = 0;
        this.disconnect();
        if (other != null) {
            // 对端继续占用原频率，下一刻刷新位置缓存和功耗，等待重连。
            other.disconnect();
            other.host.onConnectionChanged();
        }
    }

    public void destroy() {
        this.unregister();
        this.network = null;
    }

    void onLevelUnload() {
        this.thisSide = 0;
        this.network = null;
        this.disconnect();
    }

    @Override
    public IGridNode getActionableNode() {
        return this.host.getGridNode();
    }
}
