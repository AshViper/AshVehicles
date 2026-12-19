package com.ashvehicles.particle;

import java.util.Locale;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.core.registries.BuiltInRegistries;

/** A particle with its colour and size; the 1.20.1 shape of the same record. */
public record TintedParticleOption(ParticleType<TintedParticleOption> type, int colour, float scale)
        implements ParticleOptions {
    @SuppressWarnings("deprecation")
    static final ParticleOptions.Deserializer<TintedParticleOption> READER = new ParticleOptions.Deserializer<>() {
        @Override
        public TintedParticleOption fromCommand(ParticleType<TintedParticleOption> type, StringReader reader)
                throws CommandSyntaxException {
            reader.expect(' ');
            int colour = reader.readInt();
            reader.expect(' ');
            return new TintedParticleOption(type, colour, reader.readFloat());
        }

        @Override
        public TintedParticleOption fromNetwork(ParticleType<TintedParticleOption> type, FriendlyByteBuf buf) {
            return new TintedParticleOption(type, buf.readInt(), buf.readFloat());
        }
    };

    @Override
    public ParticleType<?> getType() {
        return this.type;
    }

    @Override
    public void writeToNetwork(FriendlyByteBuf buf) {
        buf.writeInt(this.colour);
        buf.writeFloat(this.scale);
    }

    @Override
    public String writeToString() {
        return String.format(Locale.ROOT, "%s %d %.2f", BuiltInRegistries.PARTICLE_TYPE.getKey(this.type),
                this.colour, this.scale);
    }

    public float red() {
        return ((this.colour >> 16) & 0xFF) / 255.0F;
    }

    public float green() {
        return ((this.colour >> 8) & 0xFF) / 255.0F;
    }

    public float blue() {
        return (this.colour & 0xFF) / 255.0F;
    }

    static Codec<TintedParticleOption> codec(ParticleType<TintedParticleOption> type) {
        return RecordCodecBuilder.create(instance -> instance.group(
                Codec.INT.fieldOf("colour").forGetter(TintedParticleOption::colour),
                Codec.FLOAT.fieldOf("scale").forGetter(TintedParticleOption::scale)
        ).apply(instance, (colour, scale) -> new TintedParticleOption(type, colour, scale)));
    }
}
