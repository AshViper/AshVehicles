package com.ashvehicles.compat;

import com.mojang.serialization.MapCodec;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.entity.PartEntity;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/** 26.1 saves through ValueInput / ValueOutput; the shared entities keep their CompoundTag code behind this. */
public abstract class TagPart<T extends Entity> extends PartEntity<T> {
    private static final MapCodec<CompoundTag> WHOLE = MapCodec.assumeMapUnsafe(CompoundTag.CODEC);

    protected TagPart(T parent) {
        super(parent);
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        readTagData(input.read(WHOLE).orElseGet(CompoundTag::new));
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        CompoundTag tag = new CompoundTag();
        addTagData(tag);
        output.store(WHOLE, tag);
    }

    protected void readTagData(CompoundTag tag) {
    }

    protected void addTagData(CompoundTag tag) {
    }
}
