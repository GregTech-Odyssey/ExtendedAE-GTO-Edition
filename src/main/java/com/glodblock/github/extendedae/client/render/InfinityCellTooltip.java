package com.glodblock.github.extendedae.client.render;

import com.glodblock.github.extendedae.common.items.InfinityCell;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;

import appeng.api.client.AEKeyRendering;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.AmountFormat;
import appeng.client.gui.me.common.StackSizeRenderer;

public final class InfinityCellTooltip implements ClientTooltipComponent {

    private final AEKey content;
    private final String amount;

    public InfinityCellTooltip(InfinityCell.ContentTooltip tooltip) {
        this.content = tooltip.content();
        this.amount = this.content.formatAmount(InfinityCell.getAsIntMax(this.content), AmountFormat.SLOT);
    }

    @Override
    public int getHeight() {
        return 18;
    }

    @Override
    public int getWidth(Font font) {
        return 16;
    }

    @Override
    public void renderImage(Font font, int x, int y, GuiGraphics graphics) {
        AEKeyRendering.drawInGui(Minecraft.getInstance(), graphics, x, y + 1, this.content);
        StackSizeRenderer.renderSizeLabel(graphics, font, x, y + 1, this.amount, false);
    }
}
