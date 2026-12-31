package com.ashvehicles.client.model;

import com.ashvehicles.client.renderer.BbModelRenderer;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/** 26.1: the measurements TrackBelt and WheelGround take of a model, over BbModelRenderer's bones. */
public final class BakedGeometry {
    public static final float UNITS = 16.0F;

    private BakedGeometry() {
    }

    public record Bounds(Vector3f min, Vector3f max) {
        public Vector3f centre() {
            return new Vector3f(this.min).add(this.max).mul(0.5F);
        }

        public float sizeY() {
            return this.max.y() - this.min.y();
        }

        public float sizeZ() {
            return this.max.z() - this.min.z();
        }
    }

    public static java.util.Optional<Bounds> reachOf(BbModelRenderer.Bone bone) {
        return java.util.Optional.ofNullable(bounds(bone, toRoot(bone)));
    }

    public static Vector3f pivotOf(BbModelRenderer.Bone bone) {
        return toRoot(bone).transformPosition(new Vector3f(bone.pivot).div(UNITS));
    }

    public static Vector3f centreOf(BbModelRenderer.Bone bone) {
        return reachOf(bone).map(Bounds::centre).orElseGet(() -> pivotOf(bone));
    }

    /** The bone's own cubes (not its children's) through {@code into}, in blocks; null if it has none. */
    public static Bounds bounds(BbModelRenderer.Bone bone, Matrix4f into) {
        Vector3f min = new Vector3f(Float.MAX_VALUE);
        Vector3f max = new Vector3f(-Float.MAX_VALUE);

        for (BbModelRenderer.Quad quad : bone.quads) {
            for (Vector3f at : quad.at()) {
                Vector3f corner = into.transformPosition(new Vector3f(at).div(UNITS));
                min.min(corner);
                max.max(corner);
            }
        }

        return bone.quads.isEmpty() ? null : new Bounds(min, max);
    }

    public static Matrix4f toRoot(BbModelRenderer.Bone bone) {
        return bone == null ? new Matrix4f() : toRoot(bone.parent).mul(restTransform(bone));
    }

    public static Matrix4f restTransform(BbModelRenderer.Bone bone) {
        Vector3f pivot = new Vector3f(bone.pivot).div(UNITS);

        return new Matrix4f().translate(pivot)
                .rotateZ((float) Math.toRadians(bone.rest.z))
                .rotateY((float) Math.toRadians(bone.rest.y))
                .rotateX((float) Math.toRadians(bone.rest.x))
                .translate(-pivot.x, -pivot.y, -pivot.z);
    }
}
