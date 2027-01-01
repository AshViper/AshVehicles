package com.ashvehicles.client.model;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.renderer.RenderType;

/** 1.20.1 は GPU 描画を持たず、全部 CPU で書く（頂点バッファの API が違う）。 */
final class BoneGpu {
    private BoneGpu() {
    }

    static boolean draw(BoneMesh mesh, RenderType type, PoseStack.Pose pose, int light, int overlay,
            float red, float green, float blue, float alpha) {
        return false;
    }

    static void clear() {
    }
}
