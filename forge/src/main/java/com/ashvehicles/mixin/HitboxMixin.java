package com.ashvehicles.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.ashvehicles.entity.AircraftEntity;
import com.ashvehicles.entity.GroundVehicleEntity;
import com.ashvehicles.entity.VehiclePart;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;

/** The 1.20.1 hitbox renderer takes no colour; otherwise the same as the NeoForge mixin. */
@Mixin(EntityRenderDispatcher.class)
public abstract class HitboxMixin {
    @Inject(method = "renderHitbox", at = @At("HEAD"), cancellable = true)
    private static void ashvehicles$skipAircraftHitbox(PoseStack poseStack, VertexConsumer buffer, Entity entity,
            float partialTick, CallbackInfo callback) {
        if (entity instanceof AircraftEntity || entity instanceof GroundVehicleEntity
                || entity instanceof VehiclePart) {
            callback.cancel();
        }
    }
}
