package com.ashvehicles.compat.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.entity.IEntityAdditionalSpawnData;

/**
 * NeoForge's name and signatures over Forge's spawn data.
 *
 * The entity must also override getAddEntityPacket with NetworkHooks.getEntitySpawningPacket(this),
 * or Forge never calls these.
 */
public interface IEntityWithComplexSpawn extends IEntityAdditionalSpawnData {
    void writeSpawnData(RegistryFriendlyByteBuf buf);

    void readSpawnData(RegistryFriendlyByteBuf buf);

    @Override
    default void writeSpawnData(FriendlyByteBuf buf) {
        writeSpawnData(new RegistryFriendlyByteBuf(buf));
    }

    @Override
    default void readSpawnData(FriendlyByteBuf buf) {
        readSpawnData(new RegistryFriendlyByteBuf(buf));
    }
}
