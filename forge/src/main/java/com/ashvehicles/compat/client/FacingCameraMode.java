package com.ashvehicles.compat.client;

import org.joml.Quaternionf;

import net.minecraft.client.Camera;

/** 1.21.1's SingleQuadParticle.FacingCameraMode. */
public interface FacingCameraMode {
    void setRotation(Quaternionf rotation, Camera camera, float partialTick);

    FacingCameraMode LOOKAT_XYZ = (rotation, camera, partialTick) -> rotation.set(camera.rotation());
}
