package com.ashvehicles.mixin;

import com.ashvehicles.entity.AircraftEntity;
import com.ashvehicles.entity.CountermeasureEntity;
import com.ashvehicles.entity.DesignationEntity;
import com.ashvehicles.entity.TargetDroneEntity;
import com.ashvehicles.entity.VehicleProjectile;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Forge 1.20.1 ships no MixinExtras, and Superb Warfare redirects the getChunk call itself (two redirects on one
 * call stop the game at startup). So this version turns off the check in front of it: isAddedToWorld() in the same
 * line, which setPosRaw calls nowhere else.
 */
@Mixin(Entity.class)
public abstract class RoundChunkLoadMixin {
    @Redirect(method = "setPosRaw",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;isAddedToWorld()Z", remap = false))
    private boolean ashvehicles$leaveTheSkyAlone(Entity entity) {
        if (entity instanceof VehicleProjectile || entity instanceof CountermeasureEntity
                || entity instanceof DesignationEntity || entity instanceof TargetDroneEntity
                || entity.getRootVehicle() instanceof AircraftEntity) {
            return false;
        }

        return entity.isAddedToWorld();
    }
}
