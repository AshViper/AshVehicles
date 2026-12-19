package com.ashvehicles.particle;

import com.mojang.serialization.Codec;

import net.minecraft.core.particles.ParticleType;

/** 1.20.1 version: the type carries a deserializer instead of a stream codec. */
public class TintedParticleType extends ParticleType<TintedParticleOption> {
    private final Codec<TintedParticleOption> codec = TintedParticleOption.codec(this);

    public TintedParticleType() {
        super(true, TintedParticleOption.READER);
    }

    public TintedParticleOption of(int colour, float scale) {
        return new TintedParticleOption(this, colour, scale);
    }

    @Override
    public Codec<TintedParticleOption> codec() {
        return this.codec;
    }
}
