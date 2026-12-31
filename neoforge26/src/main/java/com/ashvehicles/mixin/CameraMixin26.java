package com.ashvehicles.mixin;

import com.ashvehicles.client.AircraftCameraHandler;
import com.ashvehicles.client.GroundVehicleCameraHandler;
import com.ashvehicles.client.WeaponCam;

import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 1.21.1's CameraMixin: puts the camera in the seat, behind the machine or on a weapon once the game is done. */
@Mixin(Camera.class)
public abstract class CameraMixin26 {
    @Shadow
    private boolean detached;

    @Shadow
    private Entity entity;

    @Inject(method = "alignWithEntity(F)V", at = @At("TAIL"))
    private void ashvehicles$placeVehicleCamera(float partialTick, CallbackInfo callback) {
        Camera camera = (Camera) (Object) this;

        AircraftCameraHandler.placeCamera(camera, this.entity, this.detached, partialTick);
        GroundVehicleCameraHandler.placeCamera(camera, this.entity, this.detached, partialTick);

        if (WeaponCam.placeCamera(camera, partialTick)) {
            this.detached = true;
        }
    }
}
