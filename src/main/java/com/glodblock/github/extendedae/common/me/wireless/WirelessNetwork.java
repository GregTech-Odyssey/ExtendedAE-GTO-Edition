package com.glodblock.github.extendedae.common.me.wireless;

import com.glodblock.github.extendedae.ExtendedAE;

import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.AutoRegisterCapability;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.CapabilityManager;
import net.minecraftforge.common.capabilities.CapabilityToken;
import net.minecraftforge.common.capabilities.ICapabilityProvider;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.event.level.LevelEvent;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.ThreadLocalRandom;

@AutoRegisterCapability
public final class WirelessNetwork implements ICapabilityProvider {

    private static final Capability<WirelessNetwork> TYPE = CapabilityManager.get(new CapabilityToken<>() {});
    private final LazyOptional<WirelessNetwork> capability = LazyOptional.of(() -> this);
    final Long2ObjectOpenHashMap<WirelessConnect> endpoints = new Long2ObjectOpenHashMap<>();
    private long nextFrequency = ThreadLocalRandom.current().nextLong();

    private WirelessNetwork() {}

    public static void init() {
        MinecraftForge.EVENT_BUS.addGenericListener(Level.class, WirelessNetwork::attach);
        MinecraftForge.EVENT_BUS.addListener(WirelessNetwork::onUnload);
    }

    private static void attach(AttachCapabilitiesEvent<Level> event) {
        if (event.getObject() instanceof ServerLevel) {
            var network = new WirelessNetwork();
            event.addCapability(ExtendedAE.id("wireless_network"), network);
            event.addListener(network.capability::invalidate);
        }
    }

    private static void onUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            level.getCapability(TYPE).ifPresent(network -> {
                for (var endpoint : network.endpoints.values()) {
                    endpoint.onLevelUnload();
                }
                network.endpoints.clear();
            });
        }
    }

    @Override
    public <T> @NotNull LazyOptional<T> getCapability(@NotNull Capability<T> cap, @Nullable Direction side) {
        return TYPE.orEmpty(cap, capability);
    }

    static WirelessNetwork get(Level level) {
        return level.getCapability(TYPE).orElseThrow(() -> new IllegalStateException("Missing wireless network"));
    }

    public static long newFrequency(Level level) {
        var network = get(level);
        // 正负号区分同一频率的两端。随机起点避免重进存档时从头分配，递增避免保存已丢弃的工具绑定。
        long frequency;
        do {
            frequency = ++network.nextFrequency & Long.MAX_VALUE;
        } while (frequency == 0 || network.endpoints.containsKey(frequency) || network.endpoints.containsKey(-frequency));
        return frequency;
    }
}
