package com.ashvehicles.client.model;

import java.nio.IntBuffer;
import java.util.List;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;

/** {@link BoneStream} が書き出した頂点を、シェーダーパックのプログラムで描く。 */
final class PackBones {
    /** パックのプログラムが読む属性。正規化と整数の別はゲームと Iris の頂点形式に合わせる。 */
    private record Attribute(String name, int size, int type, boolean normalized, boolean whole, int offset) {
    }

    private static final List<Attribute> LAYOUT = List.of(
            new Attribute("Position", 3, GL15.GL_FLOAT, false, false, 0),
            new Attribute("Color", 4, GL15.GL_UNSIGNED_BYTE, true, false, 12),
            new Attribute("UV0", 2, GL15.GL_FLOAT, false, false, 16),
            new Attribute("UV1", 2, GL15.GL_SHORT, false, true, 24),
            new Attribute("UV2", 2, GL15.GL_SHORT, false, true, 28),
            new Attribute("Normal", 3, GL15.GL_BYTE, true, false, 32),
            new Attribute("iris_Entity", 3, GL15.GL_UNSIGNED_SHORT, false, true, 36),
            new Attribute("mc_midTexCoord", 2, GL15.GL_FLOAT, false, false, 44),
            new Attribute("at_tangent", 4, GL15.GL_BYTE, false, false, 52));

    private static int stream;
    private static int array;
    private static int indices;
    private static int indexedVertices;
    private static int attributesOf;

    private PackBones() {
    }

    /** 絵の順に並んだ分を描く。1体ごとの値は {@code instances} に同じ順で入っている。 */
    static void draw(List<BoneStream.Copies<RenderType>> copies, int instances) {
        if (stream == 0) {
            stream = GL15.glGenBuffers();
            array = GL30.glGenVertexArrays();
            indices = GL15.glGenBuffers();
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, stream);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, (long) BoneStream.CAPACITY * BoneStream.OUT_BYTES,
                    GL15.GL_STREAM_COPY);
        }

        attributesOf = 0;
        BoneStream.fill(stream, instances, copies, runs -> {
            BoneStream.Run<RenderType> last = runs.get(runs.size() - 1);
            index(last.first() + last.count());
            runs.forEach(run -> draw(run.skin(), run.first(), run.count()));
        });
    }

    private static void draw(RenderType type, int first, int count) {
        type.setupRenderState();
        ShaderInstance shader = RenderSystem.getShader();
        uniforms(shader);
        shader.apply();
        GL30.glBindVertexArray(array);
        attributes(shader.getId());
        // GlStateManager を通す。テッセレーションを使うパックでは Iris がここで描き方を替える。
        GlStateManager._drawElements(GL15.GL_TRIANGLES, count / 4 * 6, GL15.GL_UNSIGNED_INT, first / 4 * 24L);
        shader.clear();
        type.clearRenderState();
    }

    /** {@code VertexBuffer.drawWithShader} が渡す物と同じ。 */
    private static void uniforms(ShaderInstance shader) {
        for (int unit = 0; unit < 12; unit++) {
            shader.setSampler("Sampler" + unit, RenderSystem.getShaderTexture(unit));
        }

        if (shader.MODEL_VIEW_MATRIX != null) {
            shader.MODEL_VIEW_MATRIX.set(RenderSystem.getModelViewMatrix());
        }

        if (shader.PROJECTION_MATRIX != null) {
            shader.PROJECTION_MATRIX.set(RenderSystem.getProjectionMatrix());
        }

        if (shader.COLOR_MODULATOR != null) {
            shader.COLOR_MODULATOR.set(RenderSystem.getShaderColor());
        }

        if (shader.GLINT_ALPHA != null) {
            shader.GLINT_ALPHA.set(RenderSystem.getShaderGlintAlpha());
        }

        if (shader.FOG_START != null) {
            shader.FOG_START.set(RenderSystem.getShaderFogStart());
        }

        if (shader.FOG_END != null) {
            shader.FOG_END.set(RenderSystem.getShaderFogEnd());
        }

        if (shader.FOG_COLOR != null) {
            shader.FOG_COLOR.set(RenderSystem.getShaderFogColor());
        }

        if (shader.FOG_SHAPE != null) {
            shader.FOG_SHAPE.set(RenderSystem.getShaderFogShape().getIndex());
        }

        if (shader.TEXTURE_MATRIX != null) {
            shader.TEXTURE_MATRIX.set(RenderSystem.getTextureMatrix());
        }

        if (shader.GAME_TIME != null) {
            shader.GAME_TIME.set(RenderSystem.getShaderGameTime());
        }

        if (shader.SCREEN_SIZE != null) {
            Window window = Minecraft.getInstance().getWindow();
            shader.SCREEN_SIZE.set((float) window.getWidth(), (float) window.getHeight());
        }

        RenderSystem.setupShaderLights(shader);
    }

    /** 属性の番号はプログラムごとに違う。Iris は名前の頭に iris_ を付けることがある。 */
    private static void attributes(int shader) {
        if (shader == attributesOf) {
            return;
        }

        attributesOf = shader;
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, stream);

        for (int i = 0; i < 16; i++) {
            GL20.glDisableVertexAttribArray(i);
        }

        for (Attribute attribute : LAYOUT) {
            int at = GL20.glGetAttribLocation(shader, attribute.name);
            at = at >= 0 ? at : GL20.glGetAttribLocation(shader, "iris_" + attribute.name);

            if (at < 0) {
                continue;
            }

            GL20.glEnableVertexAttribArray(at);

            if (attribute.whole) {
                GL30.glVertexAttribIPointer(at, attribute.size, attribute.type, BoneStream.OUT_BYTES, attribute.offset);
            } else {
                GL20.glVertexAttribPointer(at, attribute.size, attribute.type, attribute.normalized, BoneStream.OUT_BYTES,
                        attribute.offset);
            }
        }
    }

    private static void index(int vertices) {
        if (indexedVertices >= vertices) {
            return;
        }

        indexedVertices = Math.min(BoneStream.CAPACITY, Math.max(vertices * 2, 1 << 16)) / 4 * 4;
        IntBuffer order = BufferUtils.createIntBuffer(indexedVertices / 4 * 6);

        for (int at = 0; at < indexedVertices; at += 4) {
            order.put(at).put(at + 1).put(at + 2).put(at + 2).put(at + 3).put(at);
        }

        GL30.glBindVertexArray(array);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indices);
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, order.flip(), GL15.GL_STATIC_DRAW);
    }
}
