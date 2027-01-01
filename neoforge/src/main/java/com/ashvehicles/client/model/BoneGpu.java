package com.ashvehicles.client.model;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;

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

/**
 * {@link BoneInstances} をいつ使うか。エンティティの段とゴーストパス、それと Iris の影の段
 * （{@code ShadowPassMixin}）の中だけ。Iris のシェーダーパック中、ゴーストパス以外はパックのプログラムで描く。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class BoneGpu {
    private BoneGpu() {
    }

    /** エンティティより前の最後の段で溜め始め、エンティティの直後に描く。 */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            BoneInstances.begin(GhostRenderDispatcher.shadersInUse());
        } else if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_ENTITIES && BoneInstances.isRecording()) {
            BoneInstances.end(viewRotation());
            Minecraft.getInstance().renderBuffers().bufferSource().endLastBatch();
        }
    }

    /** ゴーストパスの頭。シェーダーパックが絵を仕上げた後なので、いつもゲームのシェーダーと同じ描き方でよい。 */
    public static void begin() {
        BoneInstances.begin();
    }

    /** シェーダーパックの影の地図に、エンティティを描き始める。 */
    public static void beginShadows() {
        BoneInstances.begin(true);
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

        boolean packed = BoneInstances.isPacked();

        if (type == RenderType.entityTranslucentCull(texture)) {
            return packed ? null : BoneInstances.faded(type);
        }

        if (type != RenderType.entityCutoutNoCull(texture)) {
            return null;
        }

        if (packed) {
            BoneInstances.identify(ShaderIds.ENTITY.get(), ShaderIds.BLOCK_ENTITY.get(), ShaderIds.ITEM.get());
        }

        return type;
    }

    /** Iris が今描いている物に付けている番号。パックの entity.properties はこれで物を見分ける。 */
    private enum ShaderIds {
        ENTITY("getCurrentRenderedEntity"),
        BLOCK_ENTITY("getCurrentRenderedBlockEntity"),
        ITEM("getCurrentRenderedItem");

        @Nullable
        private final MethodHandle getter;

        ShaderIds(String name) {
            MethodHandle found = null;

            try {
                Class<?> state = Class.forName("net.irisshaders.iris.uniforms.CapturedRenderingState");
                found = MethodHandles.publicLookup().unreflect(state.getMethod(name))
                        .bindTo(state.getField("INSTANCE").get(null));
            } catch (ReflectiveOperationException absent) {
                // 番号の無い Iris では 0 のまま。
            }

            this.getter = found;
        }

        private int get() {
            try {
                return this.getter == null ? 0 : (int) this.getter.invokeExact();
            } catch (Throwable refused) {
                return 0;
            }
        }
    }

    /** 1.21.1 の頂点はワールドの向きのまま来る。 */
    private static Matrix3f viewRotation() {
        return new Matrix3f();
    }
}
