package com.glodblock.github.extendedae.mixins;

import com.glodblock.github.extendedae.util.helper.IntruderInventory;

import net.minecraft.core.NonNullList;
import net.minecraft.world.item.ItemStack;

import appeng.util.inv.AppEngInternalInventory;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@SuppressWarnings("AddedMixinMembersNamePattern")
@Mixin(AppEngInternalInventory.class)
public class MixinAppEngInternalInventory implements IntruderInventory {

    @Final
    @Shadow(remap = false)
    private NonNullList<ItemStack> stacks;

    @Override
    public void setStackSilent(int slot, ItemStack stack) {
        this.stacks.set(slot, stack);
    }

    @Override
    public void silentClear() {
        for (int x = 0; x < this.stacks.size(); ++x) {
            this.stacks.set(x, ItemStack.EMPTY);
        }
    }
}
