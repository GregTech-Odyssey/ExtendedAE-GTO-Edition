package com.glodblock.github.extendedae.util.helper;

import net.minecraft.world.item.ItemStack;

public interface IntruderInventory {

    void setStackSilent(int slot, ItemStack stack);

    void silentClear();
}
