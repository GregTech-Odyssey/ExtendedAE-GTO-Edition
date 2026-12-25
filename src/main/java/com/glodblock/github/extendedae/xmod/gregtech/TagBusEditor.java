package com.glodblock.github.extendedae.xmod.gregtech;

import com.glodblock.github.extendedae.ExtendedAE;
import com.glodblock.github.extendedae.common.me.taglist.TagBus;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.menu.MenuOpener;
import appeng.menu.implementations.UpgradeableMenu;
import appeng.menu.locator.MenuLocators;
import appeng.parts.AEBasePart;

import com.lowdragmc.lowdraglib.gui.factory.UIFactory;
import com.lowdragmc.lowdraglib.gui.modular.IUIHolder;
import com.lowdragmc.lowdraglib.gui.modular.ModularUI;

public final class TagBusEditor extends UIFactory<TagBusEditor.Session> {

    private static final TagBusEditor INSTANCE = new TagBusEditor();

    private TagBusEditor() {
        super(new ResourceLocation(ExtendedAE.MODID, "tag_editor"));
    }

    public static void init() {
        UIFactory.register(INSTANCE);
    }

    public static void open(UpgradeableMenu<?> menu, boolean white) {
        if (!(menu.getPlayer() instanceof ServerPlayer player) || player.containerMenu != menu ||
                !menu.stillValid(player) || !(menu.getHost() instanceof TagBus bus))
            return;
        var session = new Session(menu, player, bus, white);
        if (session.editable()) INSTANCE.openUI(session, player);
    }

    @Override
    protected Session readHolderFromSyncData(FriendlyByteBuf buf) {
        return new Session(null, null, null, buf.readBoolean());
    }

    @Override
    protected void writeHolderToSyncData(FriendlyByteBuf buf, Session holder) {
        buf.writeBoolean(holder.white);
    }

    @Override
    protected ModularUI createUITemplate(Session holder, Player player) {
        return holder.createUI(player);
    }

    record Session(UpgradeableMenu<?> menu, ServerPlayer viewer, TagBus bus, boolean white) implements IUIHolder, TagEditor.Target {

        @Override
        public boolean editable() {
            if (viewer == null || viewer.isSpectator() || !viewer.isAlive()) return false;
            var part = (AEBasePart) bus;
            var host = part.getHost();
            if (host == null || !host.isInWorld() || host.getPart(part.getSide()) != part) return false;
            var be = part.getBlockEntity();
            return !be.isRemoved() && viewer.level() == be.getLevel() && viewer.blockPosition().closerThan(be.getBlockPos(), 9) && viewer.level().mayInteract(viewer, be.getBlockPos());
        }

        @Override
        public String read(boolean whitelist) {
            return bus == null ? "" : bus.getTagFilter(whitelist);
        }

        @Override
        public void write(String allow, String deny) {
            bus.setTagFilters(allow, deny);
        }

        @Override
        public int limit() {
            return 1024;
        }

        @Override
        public TagEditor.Mode mode() {
            return TagEditor.Mode.BUS;
        }

        @Override
        public boolean accepts(AEKey key) {
            return key instanceof AEItemKey || key instanceof AEFluidKey;
        }

        @Override
        public void back() {
            MenuOpener.returnTo(menu.getType(), viewer, MenuLocators.forPart((AEBasePart) bus));
        }

        @Override
        public ModularUI createUI(Player player) {
            return TagEditor.create(this, white, this, player);
        }

        @Override
        public boolean isInvalid() {
            return !isRemote() && !editable();
        }

        @Override
        public boolean isRemote() {
            return viewer == null;
        }

        @Override
        public void markAsDirty() {}
    }
}
