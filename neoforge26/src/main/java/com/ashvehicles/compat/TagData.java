package com.ashvehicles.compat;

import java.util.function.Function;
import java.util.function.Supplier;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/** A 1.21.1 saved data, which reads and writes a CompoundTag, as a 26.1 codec. */
public final class TagData {
    public static <T extends SavedData> SavedDataType<T> type(String name, Supplier<T> fresh,
            Function<CompoundTag, T> load, Function<T, CompoundTag> save) {
        return new SavedDataType<>(Identifier.fromNamespaceAndPath("ashvehicles", name), fresh,
                CompoundTag.CODEC.xmap(load, save));
    }

    private TagData() {
    }
}
