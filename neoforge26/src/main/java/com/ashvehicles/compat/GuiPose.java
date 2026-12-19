package com.ashvehicles.compat;

import org.joml.Matrix3x2fStack;
import org.joml.Quaternionfc;

/** The GUI's pose with 1.21.1's 3D calls; only what turns in the plane of the screen is kept, which is all a HUD uses. */
public record GuiPose(Matrix3x2fStack stack) {
    public void pushPose() {
        this.stack.pushMatrix();
    }

    public void popPose() {
        this.stack.popMatrix();
    }

    public void translate(double x, double y, double z) {
        this.stack.translate((float) x, (float) y);
    }

    public void scale(float x, float y, float z) {
        this.stack.scale(x, y);
    }

    /** A rotation about Z, as {@code Axis.ZP} makes it. */
    public void mulPose(Quaternionfc turn) {
        this.stack.rotate((float) (2.0 * Math.atan2(turn.z(), turn.w())));
    }
}
