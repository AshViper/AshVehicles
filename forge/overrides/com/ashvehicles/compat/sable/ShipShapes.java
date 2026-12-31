package com.ashvehicles.compat.sable;

import java.util.List;

import com.ashvehicles.entity.WorldShape;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Sable does not exist on 1.20.1: the only blocks are the level's own. */
public final class ShipShapes {
    private ShipShapes() {
    }

    public static BlockHitResult toWorld(Level level, BlockHitResult hit) {
        return hit;
    }

    public static boolean any(Level level, AABB box) {
        return false;
    }

    public static boolean collides(Level level, AABB box) {
        return false;
    }

    public static List<VoxelShape> collisions(Level level, AABB box) {
        return List.of();
    }

    public static WorldShape.Found blockAt(Level level, BlockPos pos) {
        return null;
    }
}
