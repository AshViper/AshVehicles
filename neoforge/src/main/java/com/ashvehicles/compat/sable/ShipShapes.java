package com.ashvehicles.compat.sable;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import com.ashvehicles.entity.WorldShape;

import dev.ryanhcode.sable.companion.SableCompanion;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * {@link WorldShape} の構造物の側。Sable の構造物のブロックを、世界の座標の形にして答える。
 *
 * <p>どれも同じ手順を踏む。問いの範囲を構造物の姿勢で plot の座標へ戻し、そこにある本物のブロックを読み、
 * 答えを姿勢で世界へ出す。
 *
 * <p><b>Sable が読み込まれている時にしか触ってはならない。</b>
 */
public final class ShipShapes {
    private ShipShapes() {
    }

    /** 構造物に当たった clip の結果を、世界の点と面に直す。ブロックの座標は plot のまま残す。 */
    public static BlockHitResult toWorld(Level level, BlockHitResult hit) {
        if (hit.getType() == HitResult.Type.MISS) {
            return hit;
        }

        SubLevelAccess ship = SableCompanion.INSTANCE.getContaining(level, hit.getBlockPos());

        if (ship == null) {
            return hit;
        }

        Pose3dc pose = ship.logicalPose();
        Vec3 at = pose.transformPosition(hit.getLocation());
        Vec3 normal = pose.transformNormal(Vec3.atLowerCornerOf(hit.getDirection().getNormal()));
        Direction face = Direction.getNearest(normal.x, normal.y, normal.z);

        return new BlockHitResult(at, face, hit.getBlockPos(), hit.isInside());
    }

    /** 世界の箱に、どれかの構造物の箱が掛かっているか。 */
    public static boolean any(Level level, AABB box) {
        return SableCompanion.INSTANCE.getAllIntersecting(level, new BoundingBox3d(box)).iterator().hasNext();
    }

    /** 世界の箱に、どれかの構造物のブロックが掛かっているか。 */
    public static boolean collides(Level level, AABB box) {
        for (SubLevelAccess ship : SableCompanion.INSTANCE.getAllIntersecting(level, new BoundingBox3d(box))) {
            Pose3dc pose = ship.logicalPose();

            for (VoxelShape shape : level.getBlockCollisions(null, inPlot(pose, box))) {
                for (AABB part : shape.toAabbs()) {
                    if (inWorld(pose, part).intersects(box)) {
                        return true;
                    }
                }
            }
        }

        return false;
    }

    /** 世界の箱に掛かる構造物のブロックの形を、世界の軸に沿った箱で。 */
    public static List<VoxelShape> collisions(Level level, AABB box) {
        List<VoxelShape> found = null;

        for (SubLevelAccess ship : SableCompanion.INSTANCE.getAllIntersecting(level, new BoundingBox3d(box))) {
            Pose3dc pose = ship.logicalPose();

            for (VoxelShape shape : level.getBlockCollisions(null, inPlot(pose, box))) {
                for (AABB part : shape.toAabbs()) {
                    AABB world = inWorld(pose, part);

                    if (world.intersects(box)) {
                        if (found == null) {
                            found = new ArrayList<>();
                        }

                        found.add(Shapes.create(world));
                    }
                }
            }
        }

        return found == null ? List.of() : found;
    }

    /** 世界のそのマスの中心に立っている構造物のブロック。無ければ null。 */
    @Nullable
    public static WorldShape.Found blockAt(Level level, BlockPos pos) {
        for (SubLevelAccess ship : SableCompanion.INSTANCE.getAllIntersecting(level, new BoundingBox3d(pos))) {
            BlockPos local = BlockPos.containing(ship.logicalPose().transformPositionInverse(Vec3.atCenterOf(pos)));
            BlockState state = level.getBlockState(local);

            if (!state.isAir()) {
                return new WorldShape.Found(local, state);
            }
        }

        return null;
    }

    /** 世界の箱を構造物の座標へ戻した時に、それを包む箱。 */
    private static AABB inPlot(Pose3dc pose, AABB box) {
        return new BoundingBox3d(box).transformInverse(pose, new BoundingBox3d()).toMojang();
    }

    /** 構造物の座標の箱を世界へ出した時に、それを包む箱。 */
    private static AABB inWorld(Pose3dc pose, AABB box) {
        return new BoundingBox3d(box).transform(pose, new BoundingBox3d()).toMojang();
    }
}
