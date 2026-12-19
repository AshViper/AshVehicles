package com.ashvehicles.compat;

import com.mojang.serialization.MapCodec;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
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

    @Override
    public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
        return hurtByDamage(source, amount);
    }

    /** 1.21.1's {@code hurt}, which 26.1 made final. */
    public boolean hurtByDamage(DamageSource source, float amount) {
        return false;
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand, Vec3 at) {
        return interactWith(player, hand);
    }

    public InteractionResult interactWith(Player player, InteractionHand hand) {
        return super.interact(player, hand, Vec3.ZERO);
    }
}
