package com.ashvehicles.client.ghost.geo;

import com.mojang.blaze3d.vertex.VertexConsumer;

/**
 * Hides what the buffer really is from mods that write GeckoLib's vertices straight into it (see the NeoForge
 * version): only the plain interface is offered.
 */
public final class PlainVertices implements VertexConsumer {
    private final VertexConsumer target;

    public PlainVertices(VertexConsumer target) {
        this.target = target;
    }

    @Override
    public void vertex(float x, float y, float z, float red, float green, float blue, float alpha, float u, float v,
            int packedOverlay, int packedLight, float normalX, float normalY, float normalZ) {
        this.target.vertex(x, y, z, red, green, blue, alpha, u, v, packedOverlay, packedLight, normalX, normalY,
                normalZ);
    }

    @Override
    public VertexConsumer vertex(double x, double y, double z) {
        this.target.vertex(x, y, z);
        return this;
    }

    @Override
    public VertexConsumer color(int red, int green, int blue, int alpha) {
        this.target.color(red, green, blue, alpha);
        return this;
    }

    @Override
    public VertexConsumer uv(float u, float v) {
        this.target.uv(u, v);
        return this;
    }

    @Override
    public VertexConsumer overlayCoords(int u, int v) {
        this.target.overlayCoords(u, v);
        return this;
    }

    @Override
    public VertexConsumer uv2(int u, int v) {
        this.target.uv2(u, v);
        return this;
    }

    @Override
    public VertexConsumer normal(float x, float y, float z) {
        this.target.normal(x, y, z);
        return this;
    }

    @Override
    public void endVertex() {
        this.target.endVertex();
    }

    @Override
    public void defaultColor(int red, int green, int blue, int alpha) {
        this.target.defaultColor(red, green, blue, alpha);
    }

    @Override
    public void unsetDefaultColor() {
        this.target.unsetDefaultColor();
    }
}
