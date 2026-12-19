package com.ashvehicles.compat;

import org.joml.Matrix3f;
import org.joml.Matrix4f;

import com.mojang.blaze3d.vertex.PoseStack;

/** 1.21.1 hands vertices either a matrix or a whole pose; 1.20.1 wants the matrix. */
public final class Vertices {
    private Vertices() {
    }

    public static Matrix4f of(Matrix4f matrix) {
        return matrix;
    }

    public static Matrix4f of(PoseStack.Pose pose) {
        return pose.pose();
    }

    public static Matrix3f normal(PoseStack.Pose pose) {
        return pose.normal();
    }
}
