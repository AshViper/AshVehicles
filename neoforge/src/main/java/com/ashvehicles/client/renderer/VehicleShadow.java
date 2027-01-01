package com.ashvehicles.client.renderer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.entity.VehiclePart;
import com.ashvehicles.vehicle.Hitbox;
import com.google.common.collect.MapMaker;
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
 * 機体の形の影。当たり判定の箱を真下へ落とした輪郭を細い帯に分けて地面の高さに敷く。
 *
 * <p>帯ごとに重なりをまとめるのは、箱ごとに板を描くと重なった所が二重に濃くなるからだ。塗るのは箱が動いた tick だけで、
 * 止まっている機体は {@link #RECHECK} tick ごとに地面を見直す。
 */
final class VehicleShadow {
    private static final ResourceLocation WHITE = ResourceLocation.withDefaultNamespace("textures/misc/white.png");
    private static final double RANGE = 96.0;
    private static final int STRIPS = 192;
    private static final int DEPTH = 24;
    private static final int ALPHA = 110;
    private static final float LIFT = 0.015F;
    private static final int RECHECK = 20;
    private static final int[][] EDGES = {
            {0, 1}, {2, 3}, {4, 5}, {6, 7}, {0, 2}, {1, 3}, {4, 6}, {5, 7}, {0, 4}, {1, 5}, {2, 6}, {3, 7}
    };

    /** 機体ごとの影。鍵は同一性で比べる（Entity の等しさは番号だけなので、ワールドを移ると別の機体と重なる）。 */
    private static final Map<VehicleEntityBase, Shadow> SHADOWS = new MapMaker().weakKeys().makeMap();

    /** 板ごとに x0, x1, z0, z1（塗った時の機体の位置から）と地面の高さ。 */
    private static final class Shadow {
        private long checked = Long.MIN_VALUE;
        private long painted;
        private int boxes;
        private double[] quads = new double[0];
    }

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

        // 配置ホログラムの機体はワールドに居ないので影を持たない。
        if (machine.level().getEntity(machine.getId()) != machine) {
            return;
        }

        Shadow shadow = SHADOWS.computeIfAbsent(machine, key -> new Shadow());
        long now = machine.level().getGameTime();

        if (shadow.checked != now) {
            shadow.checked = now;
            paint(machine, shadow, now);
        }

        if (shadow.quads.length == 0) {
            return;
        }

        double height = machine.getPosition(partialTick).y;
        VertexConsumer quads = buffers.getBuffer(RenderType.entityShadow(WHITE));
        PoseStack.Pose pose = poseStack.last();

        for (int at = 0; at < shadow.quads.length; at += 5) {
            float x0 = (float) shadow.quads[at];
            float x1 = (float) shadow.quads[at + 1];
            float z0 = (float) shadow.quads[at + 2];
            float z1 = (float) shadow.quads[at + 3];
            double ground = shadow.quads[at + 4];
            // 高く上がるほど薄くする。
            int alpha = (int) (ALPHA * Mth.clamp(1.0 - (height - ground) / DEPTH, 0.0, 1.0));
            float y = (float) (ground - height) + LIFT;

            vertex(quads, pose, x0, y, z0, alpha, packedLight);
            vertex(quads, pose, x0, y, z1, alpha, packedLight);
            vertex(quads, pose, x1, y, z1, alpha, packedLight);
            vertex(quads, pose, x1, y, z0, alpha, packedLight);
        }
    }

    private static void paint(VehicleEntityBase machine, Shadow shadow, long now) {
        int moved = machine.placement();

        if (moved == shadow.boxes && now - shadow.painted < RECHECK) {
            return;
        }

        Vec3 origin = machine.position();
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
                Vec3 corner = box.centre();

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

        shadow.boxes = moved;
        shadow.painted = now;

        if (boxes.isEmpty()) {
            shadow.quads = new double[0];

            return;
        }

        // 帯の幅はブロックの境目に揃う大きさにする。帯の両端は升目に丸めず輪郭そのままなので、斜めの縁が階段にならない。
        double strip = 0.0625;

        while ((maxZ - minZ) / strip > STRIPS) {
            strip *= 2.0;
        }

        int firstZ = Mth.floor(minZ / strip);
        int depth = Mth.floor(maxZ / strip) - firstZ + 1;
        List<List<double[]>> rows = new ArrayList<>(depth);

        for (int row = 0; row < depth; row++) {
            rows.add(new ArrayList<>());
        }

        for (Vec3[] corners : boxes) {
            double near = Double.MAX_VALUE;
            double far = -Double.MAX_VALUE;

            for (Vec3 corner : corners) {
                near = Math.min(near, corner.z);
                far = Math.max(far, corner.z);
            }

            for (int row = Mth.floor(near / strip) - firstZ; row <= Mth.floor(far / strip) - firstZ; row++) {
                double z = (firstZ + row + 0.5) * strip;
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

                if (from < to) {
                    rows.get(row).add(new double[] {from, to});
                }
            }
        }

        Level level = machine.level();
        double[] quads = new double[320];
        int count = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        Map<Long, Double> grounds = new HashMap<>();

        for (int row = 0; row < depth; row++) {
            List<double[]> spans = rows.get(row);
            spans.sort(Comparator.comparingDouble(span -> span[0]));
            double z = (firstZ + row + 0.5) * strip;

            for (int i = 0; i < spans.size();) {
                // 重なる区間は1本にまとめる。二重に敷くとそこだけ濃くなる。
                double from = spans.get(i)[0];
                double to = spans.get(i)[1];

                while (++i < spans.size() && spans.get(i)[0] <= to) {
                    to = Math.max(to, spans.get(i)[1]);
                }

                // 地面の高さはブロックごとなので境目で切り、同じ高さが続く所は1枚にする。
                double run = from;
                double ground = Double.NaN;

                for (double x = from;;) {
                    int blockX = Mth.floor(x);
                    double here = x < to
                            ? grounds.computeIfAbsent(BlockPos.asLong(blockX, 0, Mth.floor(z)),
                                    key -> ground(level, pos, blockX + 0.5, origin.y + 1.0, z))
                            : Double.NaN;

                    if (Double.doubleToLongBits(here) != Double.doubleToLongBits(ground)) {
                        if (!Double.isNaN(ground)) {
                            if (count == quads.length) {
                                quads = Arrays.copyOf(quads, count * 2);
                            }

                            quads[count++] = run - origin.x;
                            quads[count++] = Math.min(x, to) - origin.x;
                            quads[count++] = (firstZ + row) * strip - origin.z;
                            quads[count++] = (firstZ + row + 1) * strip - origin.z;
                            quads[count++] = ground;
                        }

                        run = x;
                        ground = here;
                    }

                    if (x >= to) {
                        break;
                    }

                    x = Math.min(blockX + 1, to);
                }
            }
        }

        shadow.quads = Arrays.copyOf(quads, count);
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
