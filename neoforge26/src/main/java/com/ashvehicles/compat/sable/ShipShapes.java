package com.ashvehicles.compat.sable;

import java.util.List;
import com.ashvehicles.entity.WorldShape;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.VoxelShape;

/** shortcut: stands in for the NeoForge 1.21.1 class of this name on 26.1 until that is ported; delete it then. */
public final class ShipShapes {
    public static BlockHitResult toWorld(Level level, BlockHitResult hit) {
        return hit;
    }

    public static boolean any(Level level, AABB box) {
        return false;
    }

    public static boolean collides(Level level, AABB box) {
        return false;
    }

    public static WorldShape.Found blockAt(Level level, BlockPos pos) {
        return null;
    }

    public static List<VoxelShape> collisions(Level level, AABB box) {
        return List.of();
    }
}
