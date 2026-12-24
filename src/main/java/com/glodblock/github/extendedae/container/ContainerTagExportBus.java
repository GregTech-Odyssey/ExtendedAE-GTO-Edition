package com.glodblock.github.extendedae.container;

import com.glodblock.github.extendedae.common.parts.PartTagExportBus;
import com.glodblock.github.extendedae.xmod.LoadList;
import com.glodblock.github.extendedae.xmod.gregtech.TagBusEditor;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;

import appeng.menu.implementations.MenuTypeBuilder;
import appeng.menu.implementations.UpgradeableMenu;

import com.glodblock.github.glodium.network.packet.sync.IActionHolder;
import com.glodblock.github.glodium.network.packet.sync.Paras;
import org.jetbrains.annotations.NotNull;

import java.util.Map;
import java.util.function.Consumer;

public class ContainerTagExportBus extends UpgradeableMenu<PartTagExportBus> implements IActionHolder {

    public final TagSelectionSlots tagSelection;

    private final Map<String, Consumer<Paras>> actions = createHolder();

    public static final MenuType<ContainerTagExportBus> TYPE = MenuTypeBuilder
            .create(ContainerTagExportBus::new, PartTagExportBus.class)
            .withInitialData((host, buf) -> {
                buf.writeUtf(host.getTagFilter(true));
                buf.writeUtf(host.getTagFilter(false));
            }, (host, container, buf) -> {
                container.exp = buf.readUtf();
                container.exp2 = buf.readUtf();
            })
            .build("tag_export_bus");

    public String exp;
    public String exp2;

    public ContainerTagExportBus(int id, Inventory ip, PartTagExportBus host) {
        super(TYPE, id, ip, host);
        this.tagSelection = LoadList.GT ? null : new TagSelectionSlots(this::addSlot);
        this.exp = host.getTagFilter(true);
        this.exp2 = host.getTagFilter(false);
        if (LoadList.GT) registerClientAction("edit_filter", Boolean.class, this::edit);
        else this.actions.put("set", o -> this.setExp(o.get(0), o.get(1)));
    }

    @Override
    protected void setupConfig() {
        // NO-OP
    }

    @Override
    public boolean isSlotEnabled(int idx) {
        return false;
    }

    public void edit(boolean white) {
        if (isClientSide()) sendClientAction("edit_filter", white);
        else if (LoadList.GT) TagBusEditor.open(this, white);
    }

    public void setExp(String exp, boolean isWhite) {
        if (exp.length() > 1024) return;
        if (isWhite) {
            this.exp = exp;
        } else {
            this.exp2 = exp;
        }
    }

    @Override
    public void removed(@NotNull Player player) {
        if (!LoadList.GT && !isClientSide()) getHost().setTagFilters(exp, exp2);
        super.removed(player);
    }

    @NotNull
    @Override
    public Map<String, Consumer<Paras>> getActionMap() {
        return this.actions;
    }
}
