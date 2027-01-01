package com.ashvehicles.entity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;

/**
 * 機体1機のパーツを、近い物どうし {@link #GROUP} 個ずつ束ねた索引。
 *
 * <p>戦艦の箱は7000個を超え、甲板の車輪1つ、隣を歩く者1人のために全部を読んでいた。束の囲みで先に落とせば
 * 読むのは数百で済む。
 */
final class PartTree {
    private static final int GROUP = 16;
    private static final int CELL = 8;

    private final VehiclePart[] parts;
    /** 束ごとの囲み。 */
    private final AABB[] groups;
    private final AABB whole;

    /**
     * @param ordered 前に並べた物。機体は形を保って動くので、近い物どうしは次の tick も近い。null なら並べ直す
     */
    PartTree(VehiclePart[] parts, PartTree ordered) {
        if (ordered != null) {
            this.parts = ordered.parts;
        } else {
            this.parts = parts.clone();
            Arrays.sort(this.parts, Comparator
                    .comparingInt((VehiclePart part) -> Mth.floor(part.getBoundingBox().minZ / CELL))
                    .thenComparingInt(part -> Mth.floor(part.getBoundingBox().minX / CELL))
                    .thenComparingDouble(part -> part.getBoundingBox().minY));
        }

        this.groups = new AABB[(this.parts.length + GROUP - 1) / GROUP];

        for (int i = 0; i < this.groups.length; i++) {
            this.groups[i] = around(i * GROUP, Math.min(this.parts.length, (i + 1) * GROUP));
        }

        this.whole = this.parts.length == 0 ? null : around(0, this.parts.length);
    }

    private AABB around(int from, int to) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;

        for (int i = from; i < to; i++) {
            AABB box = this.parts[i].getBoundingBox();
            minX = Math.min(minX, box.minX);
            minY = Math.min(minY, box.minY);
            minZ = Math.min(minZ, box.minZ);
            maxX = Math.max(maxX, box.maxX);
            maxY = Math.max(maxY, box.maxY);
            maxZ = Math.max(maxZ, box.maxZ);
        }

        return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** 直立した箱が {@code box} に触れるパーツの全部。並びはファイルの順ではない。 */
    List<VehiclePart> in(AABB box) {
        if (this.whole == null || !this.whole.intersects(box)) {
            return List.of();
        }

        List<VehiclePart> found = new ArrayList<>();

        for (int i = 0; i < this.groups.length; i++) {
            if (!this.groups[i].intersects(box)) {
                continue;
            }

            for (int at = i * GROUP; at < Math.min(this.parts.length, (i + 1) * GROUP); at++) {
                if (this.parts[at].getBoundingBox().intersects(box)) {
                    found.add(this.parts[at]);
                }
            }
        }

        return found;
    }
}
