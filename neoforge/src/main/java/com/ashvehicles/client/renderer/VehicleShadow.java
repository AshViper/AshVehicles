package com.ashvehicles.client.renderer;

import java.util.ArrayList;
import java.util.List;

import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.entity.VehiclePart;
import com.ashvehicles.vehicle.Hitbox;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * 機体の形の影。当たり判定の箱を真下へ落とした輪郭を升目に塗り、地面の高さに敷く。
 *
 * <p>升目を一度だけ塗るのは、箱ごとに板を描くと重なった所が二重に濃くなるからだ。
 */
final class VehicleShadow {
    private static final ResourceLocation WHITE = ResourceLocation.withDefaultNamespace("textures/misc/white.png");
    private static final double RANGE = 96.0;
    private static final int CELLS = 128;
    private static final int DEPTH = 24;
    private static final int ALPHA = 110;
    private static final float LIFT = 0.015F;
    private static final int[][] EDGES = {
            {0, 1}, {2, 3}, {4, 5}, {6, 7}, {0, 2}, {1, 3}, {4, 6}, {5, 7}, {0, 4}, {1, 5}, {2, 6}, {3, 7}
    };

    private VehicleShadow() {
    }

    static void render(VehicleEntityBase machine, float partialTick, PoseStack poseStack,
            MultiBufferSource buffers, int packedLight) {
        Minecraft minecraft = Minecraft.getInstance();

        if (!minecraft.options.entityShadows().get() || machine.isInvisible()
                || minecraft.gameRenderer.getMainCamera().getPosition().distanceToSqr(machine.position())
                        > RANGE * RANGE) {
            return;
        }

        // 箱は今 tick の位置にあり、描く機体は補間した位置にいる。
        Vec3 origin = machine.getPosition(partialTick);
        Vec3 shift = origin.subtract(machine.position());
        List<Vec3[]> boxes = new ArrayList<>();
        double minX = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;

        for (VehiclePart part : machine.getParts()) {
            if (part.isPylon() || part.hitbox() == null) {
                continue;
            }

            Hitbox box = part.hitbox();
            Vec3[] corners = new Vec3[8];

            for (int i = 0; i < 8; i++) {
                Vec3 corner = box.centre().add(shift);

                for (int axis = 0; axis < 3; axis++) {
                    corner = corner.add(box.axis(axis).scale((i >> axis & 1) == 0 ? -box.half(axis) : box.half(axis)));
                }

                corners[i] = corner;
                minX = Math.min(minX, corner.x);
                minZ = Math.min(minZ, corner.z);
                maxX = Math.max(maxX, corner.x);
                maxZ = Math.max(maxZ, corner.z);
            }

            boxes.add(corners);
        }

        if (boxes.isEmpty()) {
            return;
        }

        // 升の辺はブロックの境目に揃う大きさにする。
        double cell = 0.25;

        while (Math.max(maxX - minX, maxZ - minZ) / cell > CELLS) {
            cell *= 2.0;
        }

        int firstX = Mth.floor(minX / cell);
        int firstZ = Mth.floor(minZ / cell);
        int width = Mth.floor(maxX / cell) - firstX + 1;
        int depth = Mth.floor(maxZ / cell) - firstZ + 1;
        boolean[][] filled = new boolean[depth][width];

        for (Vec3[] corners : boxes) {
            for (int row = 0; row < depth; row++) {
                double z = (firstZ + row + 0.5) * cell;
                double from = Double.MAX_VALUE;
                double to = -Double.MAX_VALUE;

                // 凸な箱の影を横一線で切ると区間は1つ。12本の辺との交点の両端がそれになる。
                for (int[] edge : EDGES) {
                    Vec3 a = corners[edge[0]];
                    Vec3 b = corners[edge[1]];

                    if ((a.z <= z) == (b.z <= z)) {
                        continue;
                    }

                    double x = a.x + (b.x - a.x) * (z - a.z) / (b.z - a.z);
                    from = Math.min(from, x);
                    to = Math.max(to, x);
                }

                int start = Mth.ceil(from / cell - 0.5) - firstX;
                int end = Mth.floor(to / cell - 0.5) - firstX;

                for (int column = Math.max(start, 0); column <= Math.min(end, width - 1); column++) {
                    filled[row][column] = true;
                }
            }
        }

        Level level = machine.level();
        VertexConsumer quads = buffers.getBuffer(RenderType.entityShadow(WHITE));
        PoseStack.Pose pose = poseStack.last();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int row = 0; row < depth; row++) {
            double z = (firstZ + row + 0.5) * cell;
            int run = 0;
            double ground = Double.NaN;

            // 同じ高さが続く升は1枚にまとめる。
            for (int column = 0; column <= width; column++) {
                double here = column < width && filled[row][column]
                        ? ground(level, pos, (firstX + column + 0.5) * cell, origin.y + 1.0, z)
                        : Double.NaN;

                if (Double.doubleToLongBits(here) == Double.doubleToLongBits(ground)) {
                    continue;
                }

                if (!Double.isNaN(ground)) {
                    // 高く上がるほど薄くする。
                    int alpha = (int) (ALPHA * Mth.clamp(1.0 - (origin.y - ground) / DEPTH, 0.0, 1.0));
                    float x0 = (float) ((firstX + run) * cell - origin.x);
                    float x1 = (float) ((firstX + column) * cell - origin.x);
                    float z0 = (float) ((firstZ + row) * cell - origin.z);
                    float z1 = (float) (z0 + cell);
                    float y = (float) (ground - origin.y) + LIFT;

                    vertex(quads, pose, x0, y, z0, alpha, packedLight);
                    vertex(quads, pose, x0, y, z1, alpha, packedLight);
                    vertex(quads, pose, x1, y, z1, alpha, packedLight);
                    vertex(quads, pose, x1, y, z0, alpha, packedLight);
                }

                run = column;
                ground = here;
            }
        }
    }

    /** その点の真下で最初に当たる面の高さ。{@link #DEPTH} まで何も無ければ NaN。 */
    private static double ground(Level level, BlockPos.MutableBlockPos pos, double x, double top, double z) {
        int blockX = Mth.floor(x);
        int blockZ = Mth.floor(z);

        for (int y = Mth.floor(top); y >= Mth.floor(top) - DEPTH; y--) {
            pos.set(blockX, y, blockZ);
            BlockState state = level.getBlockState(pos);

            if (!state.getFluidState().isEmpty()) {
                return y + state.getFluidState().getHeight(level, pos);
            }

            VoxelShape shape = state.getCollisionShape(level, pos);

            if (!shape.isEmpty() && y + shape.max(net.minecraft.core.Direction.Axis.Y) <= top) {
                return y + shape.max(net.minecraft.core.Direction.Axis.Y);
            }
        }

        return Double.NaN;
    }

    private static void vertex(VertexConsumer quads, PoseStack.Pose pose, float x, float y, float z, int alpha,
            int light) {
        quads.addVertex(pose, x, y, z).setColor(0, 0, 0, alpha).setUv(0.5F, 0.5F)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(pose, 0.0F, 1.0F, 0.0F);
    }
}
