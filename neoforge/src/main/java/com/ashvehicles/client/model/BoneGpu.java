package com.ashvehicles.client.model;

import javax.annotation.Nullable;

import org.joml.Matrix3f;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.client.ghost.GhostRenderDispatcher;
import com.ashvehicles.compat.EventBusSubscriber;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/** {@link BoneInstances} をいつ使うか。エンティティの段とゴーストパスの中だけで、Iris のシェーダーパック中は使わない。 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class BoneGpu {
    private BoneGpu() {
    }

    /** エンティティより前の最後の段で溜め始め、エンティティの直後に描く。 */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            begin();
        } else if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_ENTITIES && BoneInstances.isRecording()) {
            BoneInstances.end(viewRotation());
            Minecraft.getInstance().renderBuffers().bufferSource().endLastBatch();
        }
    }

    public static void begin() {
        if (!GhostRenderDispatcher.shadersInUse()) {
            BoneInstances.begin();
        }
    }

    public static void end() {
        BoneInstances.end(viewRotation());
    }

    /** 溜めた分をここで描く。霧を変える前と、深度を書かない物を描く前に呼ぶ。 */
    public static void flush() {
        BoneInstances.flush(viewRotation());
    }

    /** まとめて描いてよいならその描画型。輪郭の写しを取る時は null。 */
    @Nullable
    public static RenderType batchable(@Nullable RenderType type, ResourceLocation texture, MultiBufferSource source) {
        if (!BoneInstances.isRecording() || source instanceof OutlineBufferSource) {
            return null;
        }

        if (type == RenderType.entityTranslucentCull(texture)) {
            return BoneInstances.faded(type);
        }

        return type == RenderType.entityCutoutNoCull(texture) ? type : null;
    }

    /** 1.21.1 の頂点はワールドの向きのまま来る。 */
    private static Matrix3f viewRotation() {
        return new Matrix3f();
    }
}
