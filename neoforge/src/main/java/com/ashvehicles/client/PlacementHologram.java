package com.ashvehicles.client;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.client.ghost.GhostOutline;
import com.ashvehicles.client.renderer.VehicleRenderer;
import com.ashvehicles.compat.EventBusSubscriber;
import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.item.VehicleItem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/**
 * 乗り物のアイテムを持って地面（艦は水面）を狙うと、出る場所と向きに模型の外形の輪郭と半透明の面を描く。置けない場所
 * では赤。場所と向きと空きの判定は設置そのものと同じコードが答える。輪郭はバニラの発光エンティティの仕組み。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class PlacementHologram {
    private static final ResourceLocation WHITE = ResourceLocation.withDefaultNamespace("textures/misc/white.png");
    private static VehicleItem<?> item;
    private static VehicleEntityBase ghost;

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;

        if (player == null || minecraft.level == null || minecraft.options.hideGui || player.isPassenger()
                || player.isSpectator()) {
            ghost = null;
            return;
        }

        VehicleItem<?> held = player.getItemInHand(InteractionHand.MAIN_HAND).getItem() instanceof VehicleItem<?> main
                ? main
                : player.getItemInHand(InteractionHand.OFF_HAND).getItem() instanceof VehicleItem<?> off ? off : null;
        Vec3 spot = held == null ? null : held.previewSpot(player);

        if (spot == null) {
            ghost = null;
            return;
        }

        if (ghost == null || item != held || ghost.level() != minecraft.level) {
            item = held;
            ghost = held.ghost(minecraft.level);
        }

        if (ghost == null) {
            return;
        }

        boolean room = held.pose(ghost, spot, player.getYRot());
        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        Vec3 eye = event.getCamera().getPosition();
        int colour = room ? 0x50DCFF : 0xFF3C3C;
        VehicleRenderer.preview = ghost;
        VehicleRenderer.previewColour = colour;

        // 面: 半透明の一色の模型。
        MultiBufferSource.BufferSource buffers = minecraft.renderBuffers().bufferSource();
        draw(minecraft, spot, eye, player.getYRot(), partialTick, event.getPoseStack(), buffers);
        buffers.endBatch();

        // 輪郭: 輪郭用の描画型だけを通すので、画面には模型を重ねて描かない。
        if (minecraft.levelRenderer.shouldShowEntityOutlines()) {
            OutlineBufferSource outline = minecraft.renderBuffers().outlineBufferSource();

            outline.setColor(colour >> 16 & 0xFF, colour >> 8 & 0xFF, colour & 0xFF, 255);
            draw(minecraft, spot, eye, player.getYRot(), partialTick, event.getPoseStack(),
                    type -> type.format() == DefaultVertexFormat.NEW_ENTITY
                            ? outline.getBuffer(type.outline().orElseGet(() -> RenderType.outline(WHITE)))
                            // 航法灯などの光は UV が無く、輪郭バッファへ入れると落ちる。そのまま描く。
                            : buffers.getBuffer(type));
            buffers.endBatch();
            outline.endOutlineBatch();
            GhostOutline.deferVanilla(partialTick);
        }

        VehicleRenderer.preview = null;
    }

    private static void draw(Minecraft minecraft, Vec3 spot, Vec3 eye, float yaw, float partialTick,
            PoseStack poseStack, MultiBufferSource buffers) {
        minecraft.getEntityRenderDispatcher().render(ghost, spot.x - eye.x, spot.y - eye.y, spot.z - eye.z, yaw,
                partialTick, poseStack, buffers, LightTexture.FULL_BRIGHT);
    }

    private PlacementHologram() {
    }
}
