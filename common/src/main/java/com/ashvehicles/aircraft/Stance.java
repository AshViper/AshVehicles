package com.ashvehicles.aircraft;

import java.util.List;

import javax.annotation.Nullable;

import com.ashvehicles.client.model.bbmodel.BbModelFile;

/**
 * 尾輪式が地上で立つ機首上げ角を、模型の車輪の位置から出す。模型は水平飛行の姿勢で作られているので、
 * 尾輪は主輪より高い所にある。3輪が同じ高さに着く角と、その姿勢で主輪が地面に残る支点を返す。
 */
public final class Stance {
    /** 尾輪がこれより低ければ水平とみなす（ブロック）。 */
    private static final double LEVEL = 0.3;

    /** @param degrees {@code ground_stance}、@param pivot {@code stance_pivot}（機体座標の z） */
    public record Result(float degrees, float pivot) {
    }

    /** 尾輪式でなければ（前輪式・水平に立つ・脚のボーンが無い）null。 */
    @Nullable
    public static Result of(BbModelFile model, String tailBone, String leftBone, String rightBone, float scale) {
        List<float[]> tail = model.corners(tailBone);
        List<float[]> left = model.corners(leftBone);
        List<float[]> right = model.corners(rightBone);

        if (tail.isEmpty() || left.isEmpty() || right.isEmpty() || meanZ(tail) <= meanZ(left)
                || gap(tail, left, right, scale, 0.0) < LEVEL) {
            return null;
        }

        double low = 0.0;
        double high = Math.toRadians(20.0);

        for (int i = 0; i < 30; i++) {
            double middle = (low + high) / 2.0;

            if (gap(tail, left, right, scale, middle) > 0.0) {
                low = middle;
            } else {
                high = middle;
            }
        }

        double mains = (lowest(left, scale, low) + lowest(right, scale, low)) / 2.0;

        return new Result((float) Math.toDegrees(low), (float) (mains / Math.sin(low)));
    }

    /** いちばん前の車輪の接地点の機体座標での z（ブロック、前が正）。脚のボーンが1つも無ければ 0。 */
    public static float frontWheel(BbModelFile model, float scale, String... gearBones) {
        double front = Double.NEGATIVE_INFINITY;

        for (String bone : gearBones) {
            List<float[]> points = model.corners(bone);
            double floor = points.stream().mapToDouble(p -> p[1]).min().orElse(0.0) + 0.05;

            front = Math.max(front, points.stream().filter(p -> p[1] <= floor).mapToDouble(p -> -p[2] * scale)
                    .average().orElse(Double.NEGATIVE_INFINITY));
        }

        return Double.isInfinite(front) ? 0.0F : (float) front;
    }

    /** 尾輪の最下点が主輪の最下点より上にある量。 */
    private static double gap(List<float[]> tail, List<float[]> left, List<float[]> right, float scale, double pitch) {
        return lowest(tail, scale, pitch) - (lowest(left, scale, pitch) + lowest(right, scale, pitch)) / 2.0;
    }

    /** 機首を {@code pitch} 上げたときの最下点。模型は -z が前なので機体の z は符号が逆。 */
    private static double lowest(List<float[]> points, float scale, double pitch) {
        double lowest = Double.MAX_VALUE;

        for (float[] p : points) {
            lowest = Math.min(lowest, (p[1] * Math.cos(pitch) - p[2] * Math.sin(pitch)) * scale);
        }

        return lowest;
    }

    private static double meanZ(List<float[]> points) {
        return points.stream().mapToDouble(p -> p[2]).average().orElse(0.0);
    }

    private Stance() {
    }
}
