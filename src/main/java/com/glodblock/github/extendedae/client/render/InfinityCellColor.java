package com.glodblock.github.extendedae.client.render;

import com.glodblock.github.extendedae.common.EPPItemAndBlock;

import net.minecraft.client.Minecraft;
import net.minecraft.client.color.item.ItemColor;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.util.FastColor;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions;

import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;

import it.unimi.dsi.fastutil.objects.Object2IntLinkedOpenHashMap;

public final class InfinityCellColor implements ItemColor, ResourceManagerReloadListener {

    private static final int CACHE_LIMIT = 256;
    private static final int WHITE = 0xFFFFFF;
    public static final InfinityCellColor INSTANCE = new InfinityCellColor();

    private final Object2IntLinkedOpenHashMap<CompoundTag> colors = new Object2IntLinkedOpenHashMap<>(CACHE_LIMIT);

    private InfinityCellColor() {
        this.colors.defaultReturnValue(-1);
    }

    @Override
    public int getColor(ItemStack stack, int tintIndex) {
        if (tintIndex != 1) {
            return WHITE;
        }

        var tag = stack.getTagElement("record");
        int cached = this.colors.getAndMoveToLast(tag);
        if (cached != -1) {
            return cached;
        }

        int baseColor = contentColor(EPPItemAndBlock.INFINITY_CELL.getRecord(stack));
        int color = FastColor.ARGB32.lerp(0.30F, baseColor, WHITE);
        if (this.colors.size() == CACHE_LIMIT) {
            this.colors.removeFirstInt();
        }
        // Keep the cache key stable if the stack's record changes in place.
        this.colors.put(tag == null ? null : tag.copy(), color);
        return color;
    }

    @Override
    public void onResourceManagerReload(ResourceManager manager) {
        this.colors.clear();
    }

    private static int contentColor(AEKey content) {
        var minecraft = Minecraft.getInstance();
        if (content instanceof AEItemKey item) {
            var stack = item.getReadOnlyStack();
            int tint = minecraft.getItemColors().getColor(stack, 0) & WHITE;
            if (tint != WHITE) {
                return tint;
            }
            var model = minecraft.getItemRenderer().getModel(stack, null, null, 0);
            return spriteColor(model.getParticleIcon());
        }
        if (content instanceof AEFluidKey fluid) {
            var stack = fluid.getReadOnlyStack();
            var extension = IClientFluidTypeExtensions.of(fluid.getFluid());
            int tint = extension.getTintColor(stack) & WHITE;
            if (tint != WHITE) {
                return tint;
            }
            var texture = extension.getStillTexture(stack);
            if (texture != null) {
                return spriteColor(minecraft.getTextureAtlas(TextureAtlas.LOCATION_BLOCKS).apply(texture));
            }
        }
        return WHITE;
    }

    private static int spriteColor(TextureAtlasSprite sprite) {
        var contents = sprite.contents();
        int step = Math.max(1, Math.max(contents.width(), contents.height()) / 32);
        int red = 0;
        int green = 0;
        int blue = 0;
        int weight = 0;
        for (int y = 0; y < contents.height(); y += step) {
            for (int x = 0; x < contents.width(); x += step) {
                // NativeImage stores pixels in ABGR order.
                int pixel = sprite.getPixelRGBA(0, x, y);
                int alpha = pixel >>> 24;
                red += (pixel & 255) * alpha;
                green += (pixel >>> 8 & 255) * alpha;
                blue += (pixel >>> 16 & 255) * alpha;
                weight += alpha;
            }
        }
        if (weight == 0) {
            return WHITE;
        }
        return (red / weight << 16) | (green / weight << 8) | (blue / weight);
    }
}
