package com.ashvehicles.compat.registry;

import net.minecraft.world.item.Item;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.Block;

public final class DeferredBlock<T extends Block> extends DeferredHolder<Block, T> implements ItemLike {
    DeferredBlock(DeferredHolder<Block, T> holder) {
        super(holder.getId(), holder::get);
    }

    @Override
    public Item asItem() {
        return this.get().asItem();
    }
}
