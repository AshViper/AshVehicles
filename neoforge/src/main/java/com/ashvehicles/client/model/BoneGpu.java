package com.ashvehicles.client.model;

import java.util.IdentityHashMap;
import java.util.Map;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import com.ashvehicles.client.ghost.GhostRenderDispatcher;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;

/**
 * 大きいボーンの面を GPU の頂点バッファに置き、行列だけ替えて描く。
 *
 * <p>頂点はボーンの中の座標のまま1回だけ送る。色・光・オーバーレイは機体ごとに違うので配列を切り、
 * 頂点属性の定数で渡す。法線もボーンの中の向きのままなので、代わりに光の向きをボーンの中へ回す。
 * 霧は頂点の長さから出るので、ボーンまでの距離だけ霧の始点と終点を手前へずらす。
 */
final class BoneGpu {
    /**
     * これより少ない面のボーンは CPU で書く（描画呼び出しの方が高くつく）。32 キューブ分で、同梱の模型は
     * 中央値 4 本のボーンがこれを超え、キューブの 74% を持つ。
     */
    private static final int MIN_QUADS = 32 * 6;

    /** {@code -Dashvehicles.gpuBones=false} で切る。比較の計測用。 */
    private static final boolean ENABLED = !"false".equals(System.getProperty("ashvehicles.gpuBones"));

    private static final Map<BoneMesh, VertexBuffer> BUFFERS = new IdentityHashMap<>();

    private BoneGpu() {
    }

    /**
     * 描いたら true。Iris のシェーダーパックは拡張した頂点形式と自分のシェーダーを使うので、その間は描かない。
     *
     * <p>shortcut: 厚さ 0 の板の法線を視線側へ直す GeckoLib の処理はここに無い。板の陰影が目立って違う
     * なら、板を持つボーンを CPU に残す。
     */
    static boolean draw(BoneMesh mesh, RenderType type, PoseStack.Pose pose, int light, int overlay, int colour) {
        if (!ENABLED || mesh.quads() < MIN_QUADS || GhostRenderDispatcher.shadersInUse()) {
            return false;
        }

        VertexBuffer buffer = BUFFERS.computeIfAbsent(mesh, BoneGpu::upload);

        type.setupRenderState();

        ShaderInstance shader = RenderSystem.getShader();
        float fogStart = RenderSystem.getShaderFogStart();
        float fogEnd = RenderSystem.getShaderFogEnd();
        Matrix4f place = pose.pose();
        float away = (float) Math.sqrt(place.m30() * place.m30() + place.m31() * place.m31()
                + place.m32() * place.m32());

        RenderSystem.setShaderFogStart(fogStart - away);
        RenderSystem.setShaderFogEnd(fogEnd - away);
        shader.setDefaultUniforms(VertexFormat.Mode.QUADS,
                new Matrix4f(RenderSystem.getModelViewMatrix()).mul(place), RenderSystem.getProjectionMatrix(),
                Minecraft.getInstance().getWindow());

        Matrix3f turn = pose.normal();

        if (shader.LIGHT0_DIRECTION != null && shader.LIGHT1_DIRECTION != null) {
            Vector3f first = new Vector3f(shader.LIGHT0_DIRECTION.getFloatBuffer()).mulTranspose(turn);
            Vector3f second = new Vector3f(shader.LIGHT1_DIRECTION.getFloatBuffer()).mulTranspose(turn);

            shader.LIGHT0_DIRECTION.set(first);
            shader.LIGHT1_DIRECTION.set(second);
        }

        shader.apply();
        buffer.bind();
        // 属性の番号は NEW_ENTITY の並び: 位置, 色, UV0, オーバーレイ, 光, 法線
        GL20.glVertexAttrib4f(1, (colour >> 16 & 255) / 255.0F, (colour >> 8 & 255) / 255.0F,
                (colour & 255) / 255.0F, (colour >>> 24) / 255.0F);
        GL30.glVertexAttribI2i(3, overlay & 0xFFFF, overlay >>> 16);
        GL30.glVertexAttribI2i(4, light & 0xFFFF, light >>> 16);
        buffer.draw();
        VertexBuffer.unbind();
        shader.clear();
        RenderSystem.setShaderFogStart(fogStart);
        RenderSystem.setShaderFogEnd(fogEnd);
        type.clearRenderState();

        return true;
    }

    private static VertexBuffer upload(BoneMesh mesh) {
        VertexBuffer buffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
        System.out.println("[autoshot] bonegpu upload " + mesh.quads());

        try (ByteBufferBuilder bytes = new ByteBufferBuilder(
                mesh.quads() * 4 * DefaultVertexFormat.NEW_ENTITY.getVertexSize())) {
            BufferBuilder builder = new BufferBuilder(bytes, VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);

            writeLocal(mesh, builder);
            buffer.bind();
            buffer.upload(builder.buildOrThrow());
            // 配列の有効・無効は VAO が覚えるので、ここで1回切れば足りる
            GL20.glDisableVertexAttribArray(1);
            GL20.glDisableVertexAttribArray(3);
            GL20.glDisableVertexAttribArray(4);
            VertexBuffer.unbind();
        }

        return buffer;
    }

    /** ボーンの中の座標のまま書く。色・光・オーバーレイは描く時に定数で渡すので仮の値。 */
    private static void writeLocal(BoneMesh mesh, VertexConsumer builder) {
        float[] points = mesh.vertices;

        for (int at = 0, corner = 0; at < points.length; at += BoneMesh.STRIDE, corner++) {
            int normalAt = (mesh.smooth ? corner : corner >> 2) * 3;

            builder.addVertex(points[at], points[at + 1], points[at + 2], -1, points[at + 3], points[at + 4],
                    0, 0, mesh.normals[normalAt], mesh.normals[normalAt + 1], mesh.normals[normalAt + 2]);
        }
    }

    /** リソースの再読み込みで模型が作り直される。描画スレッドから。 */
    static void clear() {
        BUFFERS.values().forEach(VertexBuffer::close);
        BUFFERS.clear();
    }
}
