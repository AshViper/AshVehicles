package com.ashvehicles.compat.item;

import net.minecraft.world.item.ItemStack;

/** stack.get(component) and stack.set(component, value); rewrites.txt turns those calls into these. */
public final class ItemData {
    private ItemData() {
    }

    public static <T> T get(ItemStack stack, DataComponents.Type<T> type) {
        return type.read().apply(stack);
    }

    public static <T> void set(ItemStack stack, DataComponents.Type<T> type, T value) {
        type.write().accept(stack, value);
    }
}
