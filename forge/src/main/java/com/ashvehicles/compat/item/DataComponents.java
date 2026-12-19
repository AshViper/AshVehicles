package com.ashvehicles.compat.item;

import java.util.function.BiConsumer;
import java.util.function.Function;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/** The components the mod uses, each stored where 1.20.1 keeps that thing in the stack's tag. */
public final class DataComponents {
    public record Type<T>(Function<ItemStack, T> read, BiConsumer<ItemStack, T> write) {
    }

    public static final Type<CustomData> CUSTOM_DATA = compound("CustomData");
    public static final Type<CustomData> ENTITY_DATA = compound("EntityTag");
    public static final Type<Component> CUSTOM_NAME = new Type<>(
            stack -> stack.hasCustomHoverName() ? stack.getHoverName() : null,
            (stack, name) -> {
                if (name == null) {
                    stack.resetHoverName();
                } else {
                    stack.setHoverName(name);
                }
            });
    public static final Type<CustomModelData> CUSTOM_MODEL_DATA = new Type<>(
            stack -> stack.hasTag() && stack.getTag().contains("CustomModelData", Tag.TAG_INT)
                    ? new CustomModelData(stack.getTag().getInt("CustomModelData")) : null,
            (stack, data) -> stack.getOrCreateTag().putInt("CustomModelData", data.value()));

    private DataComponents() {
    }

    private static Type<CustomData> compound(String key) {
        return new Type<>(
                stack -> stack.hasTag() && stack.getTag().contains(key, Tag.TAG_COMPOUND)
                        ? CustomData.of(stack.getTag().getCompound(key)) : null,
                (stack, data) -> {
                    CompoundTag tag = data.copyTag();
                    stack.getOrCreateTag().put(key, tag);
                });
    }
}
