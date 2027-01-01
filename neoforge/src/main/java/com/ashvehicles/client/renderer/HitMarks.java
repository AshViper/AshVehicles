package com.ashvehicles.client.renderer;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.WeakHashMap;

import com.ashvehicles.vehicle.Hitbox;
import com.ashvehicles.entity.GroundVehicleEntity;
import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.entity.VehiclePart;
import com.ashvehicles.network.HitMarkPayload;
import com.ashvehicles.weapon.ModuleHit;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 機体の表面に残る弾痕。クライアントだけが持ち、機体の受信が切れれば消える。
 *
 * <p>位置は当たった箱の座標で持つので、砲塔や砲の弾痕はそれと一緒に回る。
 */
public final class HitMarks {
    private static final int LIMIT = 48;
    private static final double RANGE = 96.0;
    private static final ResourceLocation WHITE = ResourceLocation.withDefaultNamespace("textures/misc/white.png");
    private static final Map<VehicleEntityBase, Deque<HitMarkPayload>> MARKS = new WeakHashMap<>();

    private HitMarks() {
    }

    public static void add(HitMarkPayload mark) {
        if (Minecraft.getInstance().level == null) {
            return;
        }

        Entity entity = Minecraft.getInstance().level.getEntity(mark.entity());

        if (entity instanceof VehicleEntityBase machine) {
            Deque<HitMarkPayload> marks = MARKS.computeIfAbsent(machine, key -> new ArrayDeque<>());
            marks.add(mark);

            if (marks.size() > LIMIT) {
                marks.remove();
            }
        }
    }

    static void render(VehicleEntityBase machine, float partialTick, PoseStack poseStack, MultiBufferSource buffers,
            int packedLight) {
        if (machine instanceof GroundVehicleEntity ground && ground.isBroken(ModuleHit.TRACK)) {
            thrownTrack(ground, partialTick, poseStack, buffers, packedLight);
        }

        if (machine instanceof GroundVehicleEntity ground && ground.isBroken(ModuleHit.GUN)) {
            splitMuzzle(ground, partialTick, poseStack, buffers, packedLight);
        }

        Deque<HitMarkPayload> marks = MARKS.get(machine);

        if (marks == null || Minecraft.getInstance().gameRenderer.getMainCamera().getPosition()
                .distanceToSqr(machine.position()) > RANGE * RANGE) {
            return;
        }

        // 箱は tick の姿勢で置かれている。tick の姿勢で車体の座標へ直し、描画の姿勢で戻す。
        Quaternionf toHull = new Quaternionf(machine.getAttitude(1.0F)).conjugate();
        Quaternionf drawn = machine.getAttitude(partialTick);
        Vec3 origin = machine.position();
        VertexConsumer quads = buffers.getBuffer(RenderType.entityTranslucent(WHITE));
        PoseStack.Pose pose = poseStack.last();

        for (VehiclePart part : machine.getParts()) {
            Hitbox box = part.hitbox();

            if (part.isPylon() || box == null) {
                continue;
            }

            for (HitMarkPayload mark : marks) {
                if (mark.box() != part.getBox()) {
                    continue;
                }

                float[] local = {mark.x(), mark.y(), mark.z()};
                int face = mark.face();
                Vec3 normal = box.axis(face).scale(Math.signum(local[face]));
                Vec3 at = box.centre();

                for (int axis = 0; axis < 3; axis++) {
                    at = at.add(box.axis(axis).scale(local[axis]));
                }

                Vec3 u = box.axis((face + 1) % 3);
                Vec3 v = box.axis((face + 2) % 3);
                Vector3f centre = turn(at.add(normal.scale(0.03)).subtract(origin), toHull, drawn);
                Vector3f right = turn(u, toHull, drawn);
                Vector3f up = turn(v, toHull, drawn);
                Vector3f out = turn(normal, toHull, drawn);
                float radius = mark.radius();

                // 外側の焦げ（または擦れた地金）と、内側の穴。
                disc(quads, pose, centre, right, up, out, radius, mark.pierced() ? 0xC0303028 : 0xB0A8A8A0,
                        packedLight);
                centre.add(new Vector3f(out).mul(0.005F));
                disc(quads, pose, centre, right, up, out, radius * 0.55F,
                        mark.pierced() ? 0xFF050505 : 0xC0505050, packedLight);
            }
        }
    }

    /** 切れて地面に伸びた履帯。切れた側の車体の脇から後ろへ、板を並べる。 */
    private static void thrownTrack(GroundVehicleEntity vehicle, float partialTick, PoseStack poseStack,
            MultiBufferSource buffers, int light) {
        Quaternionf drawn = vehicle.getAttitude(partialTick);
        float side = (vehicle.isBroken(ModuleHit.RIGHT) ? -1.0F : 1.0F) * vehicle.getBbWidth() * 0.5F;
        float length = vehicle.getBbWidth() * 1.6F;
        VertexConsumer quads = buffers.getBuffer(RenderType.entityTranslucent(WHITE));
        Vector3f right = drawn.transform(new Vector3f(1.0F, 0.0F, 0.0F));
        Vector3f forward = drawn.transform(new Vector3f(0.0F, 0.0F, 1.0F));
        Vector3f up = drawn.transform(new Vector3f(0.0F, 1.0F, 0.0F));
        int link = 0;

        for (float z = length * 0.2F; z > -length; z -= 0.34F, link++) {
            // 端へ行くほど外へ蛇行する。
            float out = side * (1.05F + 0.08F * Mth.sin(link * 0.9F));
            Vector3f centre = drawn.transform(new Vector3f(out, 0.04F + (link & 1) * 0.01F, z));

            plate(quads, poseStack.last(), centre, right, forward, up, 0.28F, 0.14F, 0xFF1C1B19, light);
        }
    }

    private static final int PETALS = 5;
    /** 花びらの節ごとの、砲口からの前後・軸からの離れ・半幅（ブロック）。先は後ろへ巻き返す。 */
    private static final float[][] PETAL = {{-0.15F, 0.12F, 0.075F}, {0.15F, 0.19F, 0.07F},
            {0.32F, 0.34F, 0.045F}, {0.27F, 0.48F, 0.008F}};

    /** 裂けてめくれ返った砲口。主砲の砲身の先に描く。 */
    private static void splitMuzzle(GroundVehicleEntity vehicle, float partialTick, PoseStack poseStack,
            MultiBufferSource buffers, int light) {
        // 銃口は tick の位置で測られるので、車両からの相対にして描画の位置に乗せる。
        Vec3 muzzle = vehicle.getMuzzle(partialTick);
        Vector3f along = muzzle.subtract(vehicle.getBreech(0, partialTick)).normalize().toVector3f();
        Vector3f tip = muzzle.subtract(vehicle.position()).toVector3f();
        Vector3f side = along.cross(new Vector3f(0.0F, 1.0F, 0.0F), new Vector3f()).normalize();
        Vector3f other = new Vector3f(along).cross(side);
        VertexConsumer quads = buffers.getBuffer(RenderType.entityTranslucent(WHITE));

        for (int petal = 0; petal < PETALS; petal++) {
            float angle = Mth.TWO_PI * petal / PETALS;
            Vector3f out = new Vector3f(side).mul(Mth.cos(angle)).add(new Vector3f(other).mul(Mth.sin(angle)));
            Vector3f across = new Vector3f(along).cross(out);
            // 裂け方は1枚ずつ違う。
            float reach = 1.0F - 0.25F * (petal % 3) / 2.0F;

            for (int node = 0; node + 1 < PETAL.length; node++) {
                float[] from = PETAL[node];
                float[] to = PETAL[node + 1];
                Vector3f[] corners = {
                        point(tip, along, out, across, from[0], from[1] * reach, -from[2]),
                        point(tip, along, out, across, from[0], from[1] * reach, from[2]),
                        point(tip, along, out, across, to[0] * reach, to[1] * reach, to[2]),
                        point(tip, along, out, across, to[0] * reach, to[1] * reach, -to[2])};
                int colour = node == 0 ? 0xFF34352F : node == 1 ? 0xFF4A4640 : 0xFF7A7168;

                for (int i = 0; i < 8; i++) {
                    Vector3f corner = corners[i < 4 ? i : 7 - i];
                    quads.addVertex(poseStack.last(), corner.x, corner.y, corner.z)
                            .setColor(colour)
                            .setUv(0.5F, 0.5F)
                            .setOverlay(OverlayTexture.NO_OVERLAY)
                            .setLight(light)
                            .setNormal(poseStack.last(), out.x, out.y, out.z);
                }
            }
        }
    }

    private static Vector3f point(Vector3f tip, Vector3f along, Vector3f out, Vector3f across, float forward,
            float away, float width) {
        return new Vector3f(tip).add(new Vector3f(along).mul(forward)).add(new Vector3f(out).mul(away))
                .add(new Vector3f(across).mul(width));
    }

    private static void plate(VertexConsumer quads, PoseStack.Pose pose, Vector3f centre, Vector3f right,
            Vector3f forward, Vector3f out, float halfWidth, float halfLength, int colour, int light) {
        float[][] corners = {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}};

        for (int i = 0; i < 8; i++) {
            float[] corner = corners[i < 4 ? i : 7 - i];
            quads.addVertex(pose, centre.x + right.x * corner[0] * halfWidth + forward.x * corner[1] * halfLength,
                            centre.y + right.y * corner[0] * halfWidth + forward.y * corner[1] * halfLength,
                            centre.z + right.z * corner[0] * halfWidth + forward.z * corner[1] * halfLength)
                    .setColor(colour)
                    .setUv(0.5F, 0.5F)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(light)
                    .setNormal(pose, out.x, out.y, out.z);
        }
    }

    private static Vector3f turn(Vec3 world, Quaternionf toHull, Quaternionf drawn) {
        return drawn.transform(toHull.transform(world.toVector3f()));
    }

    /** 2枚の四角を 45 度ずらして重ねた八角の星。両面。 */
    private static void disc(VertexConsumer quads, PoseStack.Pose pose, Vector3f centre, Vector3f right, Vector3f up,
            Vector3f out, float radius, int colour, int light) {
        for (int turn = 0; turn < 2; turn++) {
            float[][] corners = turn == 0
                    ? new float[][] {{-0.75F, -0.75F}, {0.75F, -0.75F}, {0.75F, 0.75F}, {-0.75F, 0.75F}}
                    : new float[][] {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};

            for (int i = 0; i < 8; i++) {
                float[] corner = corners[i < 4 ? i : 7 - i];
                quads.addVertex(pose, centre.x + (right.x * corner[0] + up.x * corner[1]) * radius,
                                centre.y + (right.y * corner[0] + up.y * corner[1]) * radius,
                                centre.z + (right.z * corner[0] + up.z * corner[1]) * radius)
                        .setColor(colour)
                        .setUv(0.5F, 0.5F)
                        .setOverlay(OverlayTexture.NO_OVERLAY)
                        .setLight(light)
                        .setNormal(pose, out.x, out.y, out.z);
            }
        }
    }
}
