package com.ashvehicles.client;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.network.LaserBeamPayload;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import org.joml.Matrix4f;

/**
 * 光線兵装の線を描く。サーバーが撃つたびに1本届き（{@link LaserBeamPayload}）、{@code linger} tick のあいだ
 * 薄れながら残る。照射し続ける TLS は毎tick1本ずつ届くので、重なって1本の途切れない光になる。
 *
 * <p><b>根元は機体に、先は当たった物に貼り付ける。</b>撃った瞬間の座標のまま描くと、戦闘機は1tickに10ブロック
 * 進むので光線は機体の後ろに置き去りになる。毎フレーム、補間した姿勢から砲口を置き直す。
 *
 * <p><b>形は曳光弾と同じ、視点を向いた板。</b>{@code RenderType.lightning()}（加算、位置と色だけ）で、太い色の
 * 光と細い白い芯の2枚。数 km ある線は遠い所ほど細く投影されて消えるので、線を区切り、区間ごとに画面上の
 * 最低幅を保つ（{@code renderer.Tracer} と同じ考え）。裏面カリングに負けないよう両回りで張る
 * （[[tracer-quad-faced-the-sky]]）。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class LaserBeams {
    /** 同時に持つ線の上限。照射が何本重なっても描画を食い潰さないため。 */
    private static final int MOST = 256;
    /** 線を区切る数。区間ごとに最低幅を求める。 */
    private static final int PIECES = 24;
    /** どれだけ遠くても保つ幅（画面ピクセル）。 */
    private static final double MIN_PIXELS = 2.0;
    /** 芯の太さ（光の太さに対する比）。 */
    private static final float CORE = 0.3F;
    /** 当たった所の光の玉の大きさ（光の太さに対する倍率）。 */
    private static final float FLARE = 5.0F;

    private static final List<Beam> BEAMS = new ArrayList<>();

    private LaserBeams() {
    }

    private record Beam(LaserBeamPayload line, long born) {
    }

    /** サーバーから届いた1本を足す。 */
    public static void add(LaserBeamPayload payload) {
        ClientLevel level = Minecraft.getInstance().level;

        if (level == null) {
            return;
        }

        if (BEAMS.size() >= MOST) {
            BEAMS.remove(0);
        }

        BEAMS.add(new Beam(payload, level.getGameTime()));
    }

    @SubscribeEvent
    public static void onTick(LevelTickEvent.Post event) {
        if (!event.getLevel().isClientSide() || BEAMS.isEmpty()) {
            return;
        }

        long now = event.getLevel().getGameTime();

        BEAMS.removeIf(beam -> now - beam.born >= Math.max(beam.line.linger(), 1));
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || BEAMS.isEmpty()) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;

        if (level == null) {
            BEAMS.clear();

            return;
        }

        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        long now = level.getGameTime();
        Vec3 eye = event.getCamera().getPosition();
        MultiBufferSource.BufferSource buffers = minecraft.renderBuffers().bufferSource();
        VertexConsumer buffer = buffers.getBuffer(RenderType.lightning());
        PoseStack poseStack = event.getPoseStack();
        Matrix4f pose = poseStack.last().pose();

        for (Iterator<Beam> it = BEAMS.iterator(); it.hasNext();) {
            Beam beam = it.next();
            LaserBeamPayload line = beam.line;
            float age = (now - beam.born + partialTick) / Math.max(line.linger(), 1);

            if (age >= 1.0F) {
                continue;
            }

            // 生まれた瞬間が一番明るく、消えるまで直線で落ちる。
            float bright = 1.0F - age;
            Vec3 from = start(level, line, partialTick);
            Vec3 to = end(level, line, partialTick);

            draw(buffer, pose, eye, from, to, line.width(), line.colour(), bright * 0.55F);
            draw(buffer, pose, eye, from, to, line.width() * CORE, 0xFFFFFF, bright * 0.9F);

            if (line.impact()) {
                flare(buffer, pose, eye, to, line.width() * FLARE, line.colour(), bright * 0.8F);
                flare(buffer, pose, eye, to, line.width() * FLARE * 0.4F, 0xFFFFFF, bright);
            }
        }

        buffers.endBatch(RenderType.lightning());
    }

    /** 根元。撃った機体が見えていればその砲口、見えなければ撃った瞬間の座標。 */
    private static Vec3 start(ClientLevel level, LaserBeamPayload line, float partialTick) {
        Entity shooter = level.getEntity(line.shooter());

        return shooter instanceof VehicleEntityBase machine
                ? machine.toWorld(line.local(), partialTick)
                : line.start();
    }

    /** 先。貼り付けた物が見えていればその補間位置から、見えなければ（届いていなければ）ワールド座標のまま。 */
    private static Vec3 end(ClientLevel level, LaserBeamPayload line, float partialTick) {
        if (line.follow() < 0) {
            return line.end();
        }

        Entity follow = level.getEntity(line.follow());

        if (follow == null) {
            // 貼り付ける相手がこのクライアントに届いていない。差しか無いので先の位置が分からない——長さ0にして描かない。
            return line.start();
        }

        return follow.getPosition(partialTick).add(line.end());
    }

    /** 視点を向いた帯を、区間ごとの最低幅を守って張る。 */
    private static void draw(VertexConsumer buffer, Matrix4f pose, Vec3 eye, Vec3 from, Vec3 to, float width,
            int rgb, float alpha) {
        Vec3 line = to.subtract(from);

        if (line.lengthSqr() < 1.0E-4 || alpha <= 0.0F) {
            return;
        }

        int colour = (Mth.clamp((int) (alpha * 255.0F), 0, 255) << 24) | (rgb & 0xFFFFFF);

        for (int i = 0; i < PIECES; i++) {
            Vec3 a = from.add(line.scale(i / (double) PIECES)).subtract(eye);
            Vec3 b = from.add(line.scale((i + 1) / (double) PIECES)).subtract(eye);
            Vec3 middle = a.add(b).scale(0.5);
            Vec3 across = middle.cross(b.subtract(a));

            if (across.lengthSqr() < 1.0E-10) {
                continue;
            }

            double half = Math.max(width * 0.5, blocksPerPixel(middle.length()) * MIN_PIXELS * 0.5);

            across = across.normalize().scale(half);
            quad(buffer, pose, a.add(across), a.subtract(across), b.subtract(across), b.add(across), colour);
        }
    }

    /** 当たった所の光の玉。視点を向いた正方形。 */
    private static void flare(VertexConsumer buffer, Matrix4f pose, Vec3 eye, Vec3 at, float size, int rgb,
            float alpha) {
        Vec3 centre = at.subtract(eye);
        double distance = centre.length();

        if (distance < 1.0E-3 || alpha <= 0.0F) {
            return;
        }

        Vec3 view = centre.scale(1.0 / distance);
        Vec3 side = view.cross(new Vec3(0.0, 1.0, 0.0));

        if (side.lengthSqr() < 1.0E-6) {
            side = new Vec3(1.0, 0.0, 0.0);
        }

        double half = Math.max(size * 0.5, blocksPerPixel(distance) * MIN_PIXELS * 2.0);
        Vec3 right = side.normalize().scale(half);
        Vec3 up = right.cross(view).normalize().scale(half);
        int colour = (Mth.clamp((int) (alpha * 255.0F), 0, 255) << 24) | (rgb & 0xFFFFFF);

        quad(buffer, pose, centre.add(right).add(up), centre.subtract(right).add(up),
                centre.subtract(right).subtract(up), centre.add(right).subtract(up), colour);
    }

    /** 両回りで1枚。どちらから見ても表がある。 */
    private static void quad(VertexConsumer buffer, Matrix4f pose, Vec3 a, Vec3 b, Vec3 c, Vec3 d, int colour) {
        vertex(buffer, pose, a, colour);
        vertex(buffer, pose, b, colour);
        vertex(buffer, pose, c, colour);
        vertex(buffer, pose, d, colour);
        vertex(buffer, pose, d, colour);
        vertex(buffer, pose, c, colour);
        vertex(buffer, pose, b, colour);
        vertex(buffer, pose, a, colour);
    }

    private static void vertex(VertexConsumer buffer, Matrix4f pose, Vec3 at, int colour) {
        buffer.addVertex(pose, (float) at.x, (float) at.y, (float) at.z).setColor(colour);
    }

    /** その距離で1画面ピクセルが覆うブロック数。{@code renderer.Tracer} と同じ求め方。 */
    private static double blocksPerPixel(double distance) {
        Minecraft minecraft = Minecraft.getInstance();
        int height = minecraft.getWindow().getHeight();

        if (height <= 0) {
            return 0.0;
        }

        double fov = minecraft.options.fov().get();

        return 2.0 * distance * Math.tan(Math.toRadians(fov) * 0.5) / height;
    }
}
