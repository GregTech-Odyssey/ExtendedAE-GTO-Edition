package com.glodblock.github.extendedae.client.gui.pattern;

import com.glodblock.github.extendedae.container.pattern.ContainerCraftingPattern;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;

import appeng.client.gui.style.PaletteColor;
import appeng.client.gui.style.StyleManager;
import appeng.core.AppEng;
import appeng.core.localization.ButtonToolTips;

import org.jetbrains.annotations.NotNull;

public class GuiCraftingPattern extends GuiPattern<ContainerCraftingPattern> {

    private static final ResourceLocation BG = AppEng.makeId("textures/guis/crafting_pattern_recipe.png");

    private final int textColor = StyleManager.loadStyleDoc("/screens/common/palette.json").getColor(PaletteColor.DEFAULT_TEXT_COLOR).toARGB();

    public GuiCraftingPattern(ContainerCraftingPattern container, Inventory inventory, Component title) {
        super(container, inventory, title);
        this.imageHeight = 109;
    }

    @Override
    protected void renderBg(@NotNull GuiGraphics guiGraphics, float f, int x, int y) {
        int i = (this.width - this.imageWidth) / 2;
        int j = (this.height - this.imageHeight) / 2;
        guiGraphics.blit(BG, i, j, 0, 0, this.imageWidth, this.imageHeight);
    }

    @Override
    protected void renderLabels(@NotNull GuiGraphics guiGraphics, int x, int y) {
        guiGraphics.drawString(
                this.font,
                Component.translatable("gui.pattern_view.craft.substitute", this.menu.canSubstitute() ? ButtonToolTips.On.text() : ButtonToolTips.Off.text()),
                8,
                6,
                textColor,
                false);
        guiGraphics.drawString(
                this.font,
                Component.translatable("gui.pattern_view.craft.fluid_substitute", this.menu.canSubstituteFluids() ? ButtonToolTips.On.text() : ButtonToolTips.Off.text()),
                8,
                19,
                textColor,
                false);
    }
}
