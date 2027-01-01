package com.ashvehicles.client.renderer;

import java.nio.IntBuffer;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalInt;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL15;

import com.ashvehicles.client.model.BoneStream;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.opengl.GlBuffer;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.resources.Identifier;

/**
 * Draws what {@link BoneStream} wrote with the game's own entity pipeline, for which Iris puts in the shader pack's
 * program and its longer vertex format.
 */
final class PackBones {
    /** A buffer of our own making that the game can draw from: the stream needs its OpenGL name. */
    private static final class Named extends GlBuffer {
        private final int name;

        private Named(int name, long size) {
            super(() -> "AshVehicles stream", null, GpuBuffer.USAGE_VERTEX, size, name, null);
            this.name = name;
        }
    }

    private static Named stream;
    private static int instances;

    private PackBones() {
    }

    /** @param data the copies' numbers, in the order of {@code copies} */
    static void draw(List<BoneStream.Copies<Identifier>> copies, IntBuffer data) {
        int bound = GL15.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);

        if (stream == null) {
            long size = (long) BoneStream.CAPACITY * BoneStream.OUT_BYTES;
            stream = new Named(GL15.glGenBuffers(), size);
            instances = GL15.glGenBuffers();
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, stream.name);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, size, GL15.GL_STREAM_COPY);
        }

        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instances);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, data, GL15.GL_STREAM_DRAW);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, bound);
        BoneStream.fill(stream.name, instances, copies, PackBones::draw);
    }

    private static void draw(List<BoneStream.Run<Identifier>> runs) {
        int longest = runs.stream().mapToInt(BoneStream.Run::count).max().orElse(0);
        RenderSystem.AutoStorageIndexBuffer order = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
        GpuBuffer indices = order.getBuffer(longest / 4 * 6);
        GpuBufferSlice transform = RenderSystem.getDynamicUniforms().writeTransform(
                new Matrix4f(RenderSystem.getModelViewMatrix()), new Vector4f(1.0F), new Vector3f(), new Matrix4f());
        RenderTarget target = Minecraft.getInstance().getMainRenderTarget();

        // One pass a skin: Iris reads the skin and its normal and specular maps when a pass first draws.
        for (BoneStream.Run<Identifier> run : runs) {
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                    () -> "AshVehicles bones", target.getColorTextureView(), OptionalInt.empty(),
                    target.getDepthTextureView(), OptionalDouble.empty())) {
                pass.setPipeline(RenderPipelines.ENTITY_CUTOUT);
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", transform);
                RenderSetup.builder(RenderPipelines.ENTITY_CUTOUT).withTexture("Sampler0", run.skin()).useLightmap()
                        .useOverlay().createRenderSetup().getTextures()
                        .forEach((name, texture) -> pass.bindTexture(name, texture.textureView(), texture.sampler()));
                pass.setVertexBuffer(0, stream);
                pass.setIndexBuffer(indices, order.type());
                pass.drawIndexed(run.first(), 0, run.count() / 4 * 6, 1);
            }
        }
    }
}
