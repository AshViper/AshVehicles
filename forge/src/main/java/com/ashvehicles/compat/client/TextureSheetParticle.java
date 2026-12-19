package com.ashvehicles.compat.client;

import org.joml.Quaternionf;
import org.joml.Vector3f;

import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** A sheet particle that may choose which way it faces, as 1.21.1's can. */
public abstract class TextureSheetParticle extends net.minecraft.client.particle.TextureSheetParticle {
    protected TextureSheetParticle(ClientLevel level, double x, double y, double z) {
        super(level, x, y, z);
    }

    protected TextureSheetParticle(ClientLevel level, double x, double y, double z, double xd, double yd,
            double zd) {
        super(level, x, y, z, xd, yd, zd);
    }

    public FacingCameraMode getFacingCameraMode() {
        return FacingCameraMode.LOOKAT_XYZ;
    }

    @Override
    public void render(VertexConsumer buffer, Camera camera, float partialTick) {
        Quaternionf rotation = new Quaternionf();
        this.getFacingCameraMode().setRotation(rotation, camera, partialTick);

        if (this.roll != 0.0F) {
            rotation.rotateZ(Mth.lerp(partialTick, this.oRoll, this.roll));
        }

        this.renderRotatedQuad(buffer, camera, rotation, partialTick);
    }

    protected void renderRotatedQuad(VertexConsumer buffer, Camera camera, Quaternionf rotation,
            float partialTick) {
        Vec3 eye = camera.getPosition();
        float x = (float) (Mth.lerp(partialTick, this.xo, this.x) - eye.x);
        float y = (float) (Mth.lerp(partialTick, this.yo, this.y) - eye.y);
        float z = (float) (Mth.lerp(partialTick, this.zo, this.z) - eye.z);
        float size = this.getQuadSize(partialTick);
        int light = this.getLightColor(partialTick);
        float[][] corners = {{1, -1, this.getU1(), this.getV1()}, {1, 1, this.getU1(), this.getV0()},
                {-1, 1, this.getU0(), this.getV0()}, {-1, -1, this.getU0(), this.getV1()}};

        for (float[] corner : corners) {
            Vector3f at = new Vector3f(corner[0], corner[1], 0.0F).rotate(rotation).mul(size).add(x, y, z);
            buffer.vertex(at.x(), at.y(), at.z()).uv(corner[2], corner[3])
                    .color(this.rCol, this.gCol, this.bCol, this.alpha).uv2(light).endVertex();
        }
    }

    public AABB getRenderBoundingBox(float partialTick) {
        return this.getBoundingBox();
    }

    /** shortcut: 1.20.1 culls on the collision box, which a pulled-in particle is not at, so nothing is culled. */
    @Override
    public boolean shouldCull() {
        return false;
    }
}
