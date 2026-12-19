package com.ashvehicles.compat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;

/**
 * A 1.21.1 entity renderer on 26.1: {@link #render} draws as it used to, into buffers that keep what they are given,
 * and that is handed over when 26.1 asks for the frame. For small hand-built shapes, not for whole models.
 */
public abstract class LegacyRenderer<T extends Entity> extends EntityRenderer<T, LegacyRenderer.State<T>> {
    public static class State<T> extends EntityRenderState {
        T entity;
    }

    protected LegacyRenderer(EntityRendererProvider.Context context) {
        super(context);
    }

    public abstract void render(T entity, float yaw, float partialTick, PoseStack poseStack,
            MultiBufferSource buffers, int packedLight);

    @Override
    public State<T> createRenderState() {
        return new State<>();
    }

    @Override
    public void extractRenderState(T entity, State<T> state, float partialTick) {
        super.extractRenderState(entity, state, partialTick);
        state.entity = entity;
    }

    @Override
    public void submit(State<T> state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera) {
        super.submit(state, poseStack, collector, camera);

        draw(collector, buffers -> this.render(state.entity, state.entity.getViewYRot(state.partialTick),
                state.partialTick, poseStack, buffers, state.lightCoords));
    }

    /** Runs code written for buffers and submits what it put into them. */
    public static void draw(SubmitNodeCollector collector, Consumer<MultiBufferSource> code) {
        Map<RenderType, Recorded> drawn = new LinkedHashMap<>();
        code.accept(type -> drawn.computeIfAbsent(type, key -> new Recorded()));
        // The vertices are already where the legacy code's pose put them.
        drawn.forEach((type, recorded) -> collector.submitCustomGeometry(new PoseStack(), type,
                (pose, consumer) -> recorded.replay(consumer)));
    }

    private static final class Recorded implements VertexConsumer {
        private static final class Vertex {
            float x, y, z, u, v, nx, ny, nz;
            int colour = -1, u1, v1, u2, v2;
        }

        private final List<Vertex> vertices = new ArrayList<>();
        private Vertex last;

        void replay(VertexConsumer to) {
            for (Vertex at : this.vertices) {
                to.addVertex(at.x, at.y, at.z).setColor(at.colour).setUv(at.u, at.v).setUv1(at.u1, at.v1)
                        .setUv2(at.u2, at.v2).setNormal(at.nx, at.ny, at.nz);
            }
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            this.last = new Vertex();
            this.last.x = x;
            this.last.y = y;
            this.last.z = z;
            this.vertices.add(this.last);
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            return this.setColor(alpha << 24 | red << 16 | green << 8 | blue);
        }

        @Override
        public VertexConsumer setColor(int colour) {
            this.last.colour = colour;
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            this.last.u = u;
            this.last.v = v;
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            this.last.u1 = u;
            this.last.v1 = v;
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            this.last.u2 = u;
            this.last.v2 = v;
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            this.last.nx = x;
            this.last.ny = y;
            this.last.nz = z;
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            return this;
        }
    }
}
