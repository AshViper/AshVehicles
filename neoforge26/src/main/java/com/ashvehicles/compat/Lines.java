package com.ashvehicles.compat;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.phys.AABB;

/** The drawing helpers 1.21.1 had on {@code LevelRenderer} and {@code DebugRenderer}, with the same arguments. */
public final class Lines {
    /** Vanilla's default; every line vertex has to carry one on 26.1. */
    public static final float WIDTH = 2.5F;

    public static void renderLineBox(PoseStack poseStack, VertexConsumer lines, AABB box, float red, float green,
            float blue, float alpha) {
        renderLineBox(poseStack, lines, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, red, green, blue,
                alpha);
    }

    public static void renderLineBox(PoseStack poseStack, VertexConsumer lines, double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ, float red, float green, float blue, float alpha) {
        PoseStack.Pose pose = poseStack.last();
        float[] x = {(float) minX, (float) maxX};
        float[] y = {(float) minY, (float) maxY};
        float[] z = {(float) minZ, (float) maxZ};

        // The twelve edges: from every corner, along each axis on which it is at the low end.
        for (int corner = 0; corner < 8; corner++) {
            for (int axis = 0; axis < 3; axis++) {
                if ((corner >> axis & 1) == 1) {
                    continue;
                }

                for (int end : new int[] {corner, corner | 1 << axis}) {
                    lines.addVertex(pose, x[end & 1], y[end >> 1 & 1], z[end >> 2 & 1])
                            .setColor(red, green, blue, alpha)
                            .setNormal(pose, axis == 0 ? 1 : 0, axis == 1 ? 1 : 0, axis == 2 ? 1 : 0)
                            .setLineWidth(WIDTH);
                }
            }
        }
    }

    /** Six faces as quads, for {@code RenderTypes.debugFilledBox()}. */
    public static void addChainedFilledBoxVertices(PoseStack poseStack, VertexConsumer quads, double minX,
            double minY, double minZ, double maxX, double maxY, double maxZ, float red, float green, float blue,
            float alpha) {
        PoseStack.Pose pose = poseStack.last();
        float[] x = {(float) minX, (float) maxX};
        float[] y = {(float) minY, (float) maxY};
        float[] z = {(float) minZ, (float) maxZ};
        // Corner bits are x, y, z; each face wound so that it faces outwards.
        int[] faces = {0, 1, 5, 4, 2, 6, 7, 3, 0, 2, 3, 1, 4, 5, 7, 6, 0, 4, 6, 2, 1, 3, 7, 5};

        for (int corner : faces) {
            quads.addVertex(pose, x[corner & 1], y[corner >> 1 & 1], z[corner >> 2 & 1])
                    .setColor(red, green, blue, alpha);
        }
    }

    public static void renderFloatingText(PoseStack poseStack, MultiBufferSource buffers, String text, double x,
            double y, double z, int colour, float scale, boolean centred, float offset, boolean seeThrough) {
        var camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        var eye = camera.position();
        Font font = Minecraft.getInstance().font;

        poseStack.pushPose();
        poseStack.translate(x - eye.x, y - eye.y + 0.07, z - eye.z);
        poseStack.mulPose(camera.rotation());
        poseStack.scale(scale, -scale, scale);

        float left = (centred ? -font.width(text) / 2.0F : 0.0F) - offset / scale;
        font.drawInBatch(text, left, 0.0F, colour | 0xFF000000, false, poseStack.last().pose(), buffers,
                seeThrough ? Font.DisplayMode.SEE_THROUGH : Font.DisplayMode.NORMAL, 0, LightCoordsUtil.FULL_BRIGHT);
        poseStack.popPose();
    }

    private Lines() {
    }
}
