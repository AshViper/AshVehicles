package com.ashvehicles.client;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.compat.EventBusSubscriber;
import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.entity.VehicleProjectile;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;

/**
 * Draws the machines and weapons the game skips because no chunk section is built where they are.
 *
 * <p>shortcut: stands in for 1.21.1's client/ghost. Only entities the server still sends are drawn: no outline, no
 * terrain occlusion of its own, no snapshot of one that stopped being tracked. Port GhostRenderDispatcher for those.
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class FarEntities {
    private FarEntities() {
    }

    @SubscribeEvent
    public static void onSubmit(SubmitCustomGeometryEvent event) {
        Minecraft minecraft = Minecraft.getInstance();

        if (minecraft.level == null) {
            return;
        }

        var camera = event.getLevelRenderState().cameraRenderState;
        EntityRenderDispatcher dispatcher = minecraft.getEntityRenderDispatcher();
        float partialTick = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        double reach = minecraft.options.getEffectiveRenderDistance() * 16.0;
        PoseStack poseStack = event.getPoseStack();

        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof VehicleEntityBase || entity instanceof VehicleProjectile)
                    || minecraft.level.isOutsideBuildHeight(entity.blockPosition().getY())
                    || minecraft.levelRenderer.isSectionCompiledAndVisible(entity.blockPosition())) {
                continue;
            }

            EntityRenderState state = dispatcher.extractEntity(entity, partialTick);
            Vec3 away = new Vec3(state.x, state.y, state.z).subtract(camera.pos);
            // Past the render distance it would be clipped: nearer and smaller by the same factor looks the same.
            double pull = Math.min(1.0, reach / Math.max(away.length(), 1.0));

            poseStack.pushPose();
            poseStack.translate(away.x * pull, away.y * pull, away.z * pull);
            poseStack.scale((float) pull, (float) pull, (float) pull);
            dispatcher.submit(state, camera, 0.0, 0.0, 0.0, poseStack, event.getSubmitNodeCollector());
            poseStack.popPose();
        }
    }
}
