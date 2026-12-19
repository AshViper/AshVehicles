package com.ashvehicles.compat;

import java.util.Optional;
import java.util.UUID;

import org.joml.Quaternionf;
import org.joml.Vector3f;

import io.netty.buffer.ByteBuf;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.syncher.EntityDataSerializer;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

/**
 * The 1.21.1 entity data serializers 26.1 dropped or retyped, with the old value types.
 *
 * <p>shortcut: {@link #TYPES} has to be registered by the 26.1 entry point when the loaders are wired up.
 */
public final class Serializers {
    public static final DeferredRegister<EntityDataSerializer<?>> TYPES =
            DeferredRegister.create(NeoForgeRegistries.Keys.ENTITY_DATA_SERIALIZERS, "ashvehicles");

    public static final EntityDataSerializer<Vector3f> VECTOR3 =
            add("vector3", ByteBufCodecs.VECTOR3F.map(Vector3f::new, vector -> vector));
    public static final EntityDataSerializer<Quaternionf> QUATERNION =
            add("quaternion", ByteBufCodecs.QUATERNIONF.map(Quaternionf::new, rotation -> rotation));
    public static final EntityDataSerializer<CompoundTag> COMPOUND_TAG =
            add("compound_tag", ByteBufCodecs.TRUSTED_COMPOUND_TAG);
    public static final EntityDataSerializer<Optional<UUID>> OPTIONAL_UUID =
            add("optional_uuid", ByteBufCodecs.optional(UUIDUtil.STREAM_CODEC));

    private static <T> EntityDataSerializer<T> add(String name, StreamCodec<? super ByteBuf, T> codec) {
        EntityDataSerializer<T> serializer = EntityDataSerializer.forValueType(codec);
        TYPES.register(name, () -> serializer);
        return serializer;
    }

    private Serializers() {
    }
}
