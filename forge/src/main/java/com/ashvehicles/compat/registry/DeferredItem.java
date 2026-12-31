package com.ashvehicles.compat.registry;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;

public final class DeferredItem<T extends Item> extends DeferredHolder<Item, T> implements ItemLike {
    DeferredItem(DeferredHolder<Item, T> holder) {
        super(holder.getId(), holder::get);
    }

    @Override
    public Item asItem() {
        return this.get();
    }

    public ItemStack toStack() {
        return new ItemStack(this.get());
    }

    public ItemStack toStack(int count) {
        return new ItemStack(this.get(), count);
    }
}
