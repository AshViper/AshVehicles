package com.ashvehicles.compat.item;

import java.util.function.Consumer;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;

/** An immutable view of one compound on the stack's tag, as 1.21.1's component is. */
public final class CustomData {
    public static final CustomData EMPTY = new CustomData(new CompoundTag());

    private final CompoundTag tag;

    private CustomData(CompoundTag tag) {
        this.tag = tag;
    }

    public static CustomData of(CompoundTag tag) {
        return new CustomData(tag.copy());
    }

    public CompoundTag copyTag() {
        return this.tag.copy();
    }

    public boolean isEmpty() {
        return this.tag.isEmpty();
    }

    public boolean contains(String key) {
        return this.tag.contains(key);
    }

    public static void update(DataComponents.Type<CustomData> type, ItemStack stack, Consumer<CompoundTag> change) {
        CustomData now = ItemData.get(stack, type);
        CompoundTag tag = now == null ? new CompoundTag() : now.copyTag();
        change.accept(tag);
        ItemData.set(stack, type, of(tag));
    }
}
