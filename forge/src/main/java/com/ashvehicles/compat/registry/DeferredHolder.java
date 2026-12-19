package com.ashvehicles.compat.registry;

import java.util.function.Supplier;

import net.minecraft.resources.ResourceLocation;

public class DeferredHolder<R, T extends R> implements Supplier<T> {
    private final ResourceLocation id;
    private final Supplier<T> value;

    DeferredHolder(ResourceLocation id, Supplier<T> value) {
        this.id = id;
        this.value = value;
    }

    @Override
    public T get() {
        return this.value.get();
    }

    public T value() {
        return this.get();
    }

    public ResourceLocation getId() {
        return this.id;
    }
}
