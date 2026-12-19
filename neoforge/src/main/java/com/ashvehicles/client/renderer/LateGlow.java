package com.ashvehicles.client.renderer;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.client.ghost.GhostRenderContext;
import com.ashvehicles.client.ghost.GhostRenderDispatcher;
import com.ashvehicles.client.ghost.dh.DHIntegration;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;

/**
 * 深度を書かない光り物（バーナーの炎・航法灯）を、エンティティループではなく {@code AFTER_PARTICLES} で描く。
 *
 * <p>Distant Horizons の vanilla フェード（cutout と tripwire の層の頭で走る {@code renderFadeOpaque} /
 * {@code renderFadeTransparent}）は、MC の深度がフェード距離より遠い画素を、DH が地形を描いた所すべてで DH の色に
 * 塗り直す。機体の模型は深度を書くので残るが、加算合成で深度を書かない炎と灯火の画素の深度は空のまま（最遠）なので、
 * DH の地面を背にした部分が丸ごと地形の色に戻されていた。空を背にした部分だけは DH が描いていないので残る。
 * ロード範囲の外を三人称で飛ぶと自機の炎が見えなかったのはこれ（2026-11-22）。
 *
 * <p>ゴーストパスが同じ理由で {@code AFTER_PARTICLES} にいる（[[aircraft-visible-beyond-loaded-world]]）。エンティティ
 * ループの pose stack とこの段の pose stack はどちらも単位行列から始まり、カメラの回転はモデルビュー側にあるので、
 * 描いた時点の行列をそのまま写して後で描けば同じ位置に着く。
 *
 * <p>遅らせるのは DH が地形を描いている間だけ。ゴーストパスの中（既にフェードの後）と、Iris のシェーダーパックが
 * フレームを持っている間（パックが炎を自分の段で合成する）はその場で描く。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class LateGlow {
    private record Entry(Matrix4f pose, BiConsumer<PoseStack, MultiBufferSource> draw) {
    }

    private static final List<Entry> PENDING = new ArrayList<>();
    /** 1フレームに溜める上限。段が来ないフレームが続いても膨らまないように。 */
    private static final int CAP = 512;

    private LateGlow() {
    }

    /**
     * {@code poseStack} の今の位置で {@code draw} を描く。DH のフェードに消される状況なら {@code AFTER_PARTICLES}
     * まで遅らせ、そうでなければ今すぐ {@code buffers} へ描く。
     */
    public static void draw(PoseStack poseStack, MultiBufferSource buffers, BiConsumer<PoseStack, MultiBufferSource> draw) {
        if (!defers()) {
            draw.accept(poseStack, buffers);
            return;
        }

        if (PENDING.size() < CAP) {
            PENDING.add(new Entry(new Matrix4f(poseStack.last().pose()), draw));
        }
    }

    private static boolean defers() {
        return !GhostRenderContext.isDrawingGhost() && DHIntegration.isActive()
                && !GhostRenderDispatcher.shadersInUse();
    }

    /** フレームの頭で前のフレームの残りを捨てる（段が来なかったフレームの分）。 */
    @SubscribeEvent
    static void onFrameStart(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            PENDING.clear();
        }
    }

    /** ゴーストパス（既定優先度）の後。霧はゲームの物に戻っているので、エンティティループで描いたのと同じ霧が掛かる。 */
    @SubscribeEvent(priority = EventPriority.LOW)
    static void onAfterParticles(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || PENDING.isEmpty()) {
            return;
        }

        MultiBufferSource.BufferSource buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        // 先に流しておく。他の誰かが残したバッチを自分の分と一緒に流して、意図しない段で描かせないために。
        buffers.endBatch();

        for (Entry entry : PENDING) {
            PoseStack poseStack = new PoseStack();
            poseStack.last().pose().set(entry.pose());
            entry.draw().accept(poseStack, buffers);
        }

        PENDING.clear();
        buffers.endBatch();
    }
}
