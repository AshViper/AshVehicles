package com.ashvehicles.compat;

import com.mojang.serialization.MapCodec;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/** 26.1 saves through ValueInput / ValueOutput; the shared entities keep their CompoundTag code behind this. */
public abstract class TagProjectile extends Projectile {
    private static final MapCodec<CompoundTag> WHOLE = MapCodec.assumeMapUnsafe(CompoundTag.CODEC);

    protected TagProjectile(EntityType<? extends Projectile> type, Level level) {
        super(type, level);
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        readTagData(input.read(WHOLE).orElseGet(CompoundTag::new));
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        CompoundTag tag = new CompoundTag();
        addTagData(tag);
        output.store(WHOLE, tag);
    }

    protected void readTagData(CompoundTag tag) {
    }

    protected void addTagData(CompoundTag tag) {
    }
}
