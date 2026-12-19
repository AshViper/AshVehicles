package com.ashvehicles.client.renderer;

// 26.1 copy of the 1.21.1 class: change both together.
import java.util.ArrayDeque;
import java.util.Iterator;

import com.ashvehicles.AshVehicles;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import com.ashvehicles.compat.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/**
 * 地面に散らばる小さな固い物。撃った後の薬莢と、着弾が掘り上げた土の欠片。クライアントだけの飾りで、
 * 同期も保存もしない。
 *
 * <p>どちらも「投げられ、回りながら落ち、跳ねて止まる箱」なので1つにまとめてある。パーティクルではなく
 * 自前の一覧なのは、止まった後も長く地面に残すためと、板ではなく立体の箱に見せるため。薬莢は撃ち続けると
 * 銃の足元に積もる（参照の動画の一番目立つところ）。
 *
 * <p>当たり判定は最小限。動いている間だけ、今いるブロックの衝突形状の上面を床として読む。止まった物は
 * ブロックを訊かない。横の壁は「入ったら戻す」だけ。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class Litter {
    /** 薬莢の上限。超えたら古い物から消す。 */
    private static final int MAX_CASINGS = 600;
    /** 欠片の上限。 */
    private static final int MAX_CHUNKS = 500;
    /** 薬莢が地面に残る長さ（tick）。 */
    private static final int CASING_LIFE = 20 * 60;
    /** 最後のこれだけの tick で縮んで消える。 */
    private static final int SHRINK = 30;
    private static final double GRAVITY = 0.045;
    private static final double AIR = 0.985;
    private static final double RANGE_SQR = 96.0 * 96.0;

    private static final ResourceLocation PLAIN = ResourceLocation.withDefaultNamespace("block/white_concrete");

    /** 真鍮。動画の薬莢の黄色寄りの金色。 */
    private static final int BRASS = 0xE0A23C;
    /** 底の縁。少し暗い。 */
    private static final int BRASS_RIM = 0xA8702A;
    /** 口の帯。動画の薬莢の首の赤い帯。 */
    private static final int BAND = 0xB4502C;
    /** 開いた口。 */
    private static final int MOUTH = 0x2A1C10;

    private static final ArrayDeque<Bit> CASINGS = new ArrayDeque<>();
    private static final ArrayDeque<Bit> CHUNKS = new ArrayDeque<>();
    private static ClientLevel seenLevel;

    private Litter() {
    }

    /** 1つの箱。薬莢なら長さ方向が z、欠片なら立方体。 */
    private static final class Bit {
        final boolean casing;
        /** 欠片のテクスチャと色。薬莢は null。 */
        final BlockState block;
        final int tint;
        final float u0;
        final float v0;
        final float length;
        final float width;
        final int life;

        double x;
        double y;
        double z;
        double xo;
        double yo;
        double zo;
        double vx;
        double vy;
        double vz;
        float yaw;
        float pitch;
        float roll;
        float yawO;
        float pitchO;
        float rollO;
        float spinYaw;
        float spinPitch;
        float spinRoll;
        boolean resting;
        int age;

        Bit(boolean casing, BlockState block, int tint, float u0, float v0, float length, float width, int life,
                Vec3 at, Vec3 velocity, RandomSource random) {
            this.casing = casing;
            this.block = block;
            this.tint = tint;
            this.u0 = u0;
            this.v0 = v0;
            this.length = length;
            this.width = width;
            this.life = life;
            this.x = this.xo = at.x;
            this.y = this.yo = at.y;
            this.z = this.zo = at.z;
            this.vx = velocity.x;
            this.vy = velocity.y;
            this.vz = velocity.z;
            this.yaw = this.yawO = random.nextFloat() * 360.0F;
            this.pitch = this.pitchO = random.nextFloat() * 360.0F;
            this.roll = this.rollO = random.nextFloat() * 360.0F;
            this.spinYaw = (random.nextFloat() - 0.5F) * 40.0F;
            this.spinPitch = (random.nextFloat() - 0.5F) * 70.0F;
            this.spinRoll = (random.nextFloat() - 0.5F) * 40.0F;
        }
    }

    /**
     * 薬莢を1つ投げる。
     *
     * @param length 薬莢の長さ（ブロック）
     */
    public static void casing(Vec3 at, Vec3 velocity, float length, RandomSource random) {
        if (CASINGS.size() >= MAX_CASINGS) {
            CASINGS.pollFirst();
        }

        Bit bit = new Bit(true, null, BRASS, 0.0F, 0.0F, length, length * 0.3F,
                CASING_LIFE + random.nextInt(200), at, velocity, random);
        // 薬莢は排莢口から横に回りながら出る。縦の回転を強めに。
        bit.spinPitch = (random.nextBoolean() ? 1.0F : -1.0F) * (25.0F + random.nextFloat() * 30.0F);
        CASINGS.addLast(bit);
    }

    /**
     * 土の欠片を1つ投げる。見た目は当たったブロックのテクスチャの一部。
     *
     * @param size 一辺（ブロック）
     * @param tint ブロックの色付け（草なら緑）。無ければ白
     */
    public static void chunk(Vec3 at, Vec3 velocity, BlockState block, int tint, float size, int life,
            RandomSource random) {
        if (CHUNKS.size() >= MAX_CHUNKS) {
            CHUNKS.pollFirst();
        }

        CHUNKS.addLast(new Bit(false, block, tint, random.nextInt(4) / 4.0F, random.nextInt(4) / 4.0F, size, size,
                life, at, velocity, random));
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;

        if (level != seenLevel) {
            CASINGS.clear();
            CHUNKS.clear();
            seenLevel = level;
        }

        if (level == null || minecraft.isPaused()) {
            return;
        }

        step(level, CASINGS);
        step(level, CHUNKS);
    }

    private static void step(ClientLevel level, ArrayDeque<Bit> bits) {
        for (Iterator<Bit> it = bits.iterator(); it.hasNext();) {
            Bit bit = it.next();

            bit.xo = bit.x;
            bit.yo = bit.y;
            bit.zo = bit.z;
            bit.yawO = bit.yaw;
            bit.pitchO = bit.pitch;
            bit.rollO = bit.roll;

            if (++bit.age > bit.life) {
                it.remove();
                continue;
            }

            if (bit.resting) {
                continue;
            }

            bit.vy -= GRAVITY;
            bit.vx *= AIR;
            bit.vy *= AIR;
            bit.vz *= AIR;

            double nx = bit.x + bit.vx;
            double ny = bit.y + bit.vy;
            double nz = bit.z + bit.vz;

            // 横から壁に入ったら横の動きだけ戻す。
            if (solidTop(level, nx, bit.y, nz) > bit.y + 0.05) {
                nx = bit.x;
                nz = bit.z;
                bit.vx *= -0.3;
                bit.vz *= -0.3;
            }

            double floor = solidTop(level, nx, ny, nz);
            float half = bit.casing ? bit.width * 0.5F : bit.length * 0.5F;

            if (ny - half < floor) {
                ny = floor + half;

                if (bit.vy < -0.08) {
                    // 跳ねる。真鍮は軽く高い音を立てて何度か跳ねる。土は鈍く止まる。
                    bit.vy = -bit.vy * (bit.casing ? 0.35 : 0.2);
                    bit.vx *= 0.6;
                    bit.vz *= 0.6;
                    bit.spinPitch *= 0.6F;
                    bit.spinYaw *= 0.6F;
                    bit.spinRoll *= 0.6F;
                } else {
                    // 止まる。薬莢は横倒しに、欠片は面を下に。
                    bit.vx = bit.vy = bit.vz = 0.0;
                    bit.resting = true;
                    // 胴の向きは z。ピッチ 0 で z が水平になる。
                    bit.pitch = bit.pitchO = bit.casing ? 0.0F : Math.round(bit.pitch / 90.0F) * 90.0F;
                    bit.roll = bit.rollO = bit.casing ? bit.roll : Math.round(bit.roll / 90.0F) * 90.0F;
                }
            }

            bit.x = nx;
            bit.y = ny;
            bit.z = nz;

            if (!bit.resting) {
                bit.yaw += bit.spinYaw;
                bit.pitch += bit.spinPitch;
                bit.roll += bit.spinRoll;
            }
        }
    }

    /** その点の真下で一番高い固い面の高さ。何も無ければ十分下。 */
    private static double solidTop(ClientLevel level, double x, double y, double z) {
        BlockPos pos = BlockPos.containing(x, y, z);

        for (int i = 0; i < 2; i++) {
            BlockPos at = pos.below(i);
            BlockState state = level.getBlockState(at);

            if (!state.isAir()) {
                VoxelShape shape = state.getCollisionShape(level, at);

                if (!shape.isEmpty()) {
                    return at.getY() + shape.max(net.minecraft.core.Direction.Axis.Y);
                }
            }

            if (!level.getFluidState(at).isEmpty()) {
                // 水に落ちた物は沈む場所を探さず、水面より少し下で止める。
                return at.getY() + 0.3;
            }
        }

        return pos.getY() - 2.0;
    }

    @SubscribeEvent
    public static void onRenderLevel(net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent event) {
        Minecraft minecraft = Minecraft.getInstance();

        if (minecraft.level == null
                || (CASINGS.isEmpty() && CHUNKS.isEmpty())) {
            return;
        }

        float partial = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        Vec3 eye = event.getLevelRenderState().cameraRenderState.pos;
        PoseStack poseStack = event.getPoseStack();
        com.ashvehicles.compat.LegacyRenderer.draw(event.getSubmitNodeCollector(), buffers -> {
        RenderType type = net.minecraft.client.renderer.rendertype.RenderTypes
                .entityCutout(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS);
        VertexConsumer buffer = buffers.getBuffer(type);
        TextureAtlasSprite plain = minecraft.getAtlasManager()
                .getAtlasOrThrow(net.minecraft.data.AtlasIds.BLOCKS).getSprite(PLAIN);

        for (Bit bit : CASINGS) {
            draw(minecraft, poseStack, buffer, bit, plain, eye, partial);
        }

        for (Bit bit : CHUNKS) {
            TextureAtlasSprite sprite = minecraft.getModelManager()
                    .getBlockStateModelSet().getParticleMaterial(bit.block).sprite();
            draw(minecraft, poseStack, buffer, bit, sprite, eye, partial);
        }
        });
    }

    private static void draw(Minecraft minecraft, PoseStack poseStack, VertexConsumer buffer, Bit bit,
            TextureAtlasSprite sprite, Vec3 eye, float partial) {
        double x = Mth.lerp(partial, bit.xo, bit.x);
        double y = Mth.lerp(partial, bit.yo, bit.y);
        double z = Mth.lerp(partial, bit.zo, bit.z);
        double dx = x - eye.x;
        double dy = y - eye.y;
        double dz = z - eye.z;

        if (dx * dx + dy * dy + dz * dz > RANGE_SQR) {
            return;
        }

        float left = bit.life - bit.age - partial;
        float scale = left < SHRINK ? Math.max(left / SHRINK, 0.0F) : 1.0F;

        if (scale <= 0.0F) {
            return;
        }

        int light = LevelRenderer.getLightCoords(minecraft.level, BlockPos.containing(x, y + 0.1, z));

        poseStack.pushPose();
        poseStack.translate(dx, dy, dz);
        poseStack.mulPose(Axis.YP.rotationDegrees(Mth.lerp(partial, bit.yawO, bit.yaw)));
        poseStack.mulPose(Axis.XP.rotationDegrees(Mth.lerp(partial, bit.pitchO, bit.pitch)));
        poseStack.mulPose(Axis.ZP.rotationDegrees(Mth.lerp(partial, bit.rollO, bit.roll)));
        poseStack.scale(scale, scale, scale);
        PoseStack.Pose pose = poseStack.last();

        if (bit.casing) {
            float w = bit.width * 0.5F;
            float l = bit.length * 0.5F;
            float rim = bit.length * 0.1F;
            float band = bit.length * 0.12F;

            // 底の縁、胴、首の帯。口は首の帯の端面に暗い色で。
            box(pose, buffer, sprite, -w * 1.08F, -w * 1.08F, -l, w * 1.08F, w * 1.08F, -l + rim,
                    BRASS_RIM, BRASS_RIM, light, 0.0F, 0.0F, 1.0F);
            box(pose, buffer, sprite, -w, -w, -l + rim, w, w, l - band, BRASS, BRASS, light, 0.0F, 0.0F, 1.0F);
            box(pose, buffer, sprite, -w * 0.9F, -w * 0.9F, l - band, w * 0.9F, w * 0.9F, l, BAND, MOUTH, light,
                    0.0F, 0.0F, 1.0F);
        } else {
            float h = bit.length * 0.5F;

            box(pose, buffer, sprite, -h, -h, -h, h, h, h, bit.tint, bit.tint, light, bit.u0, bit.v0, 0.25F);
        }

        poseStack.popPose();
    }

    /**
     * 箱を1つ。{@code end} は +z の端面だけの色（薬莢の口）。UV はスプライトの (u0, v0) から span の窓。
     */
    private static void box(PoseStack.Pose pose, VertexConsumer buffer, TextureAtlasSprite sprite, float x0,
            float y0, float z0, float x1, float y1, float z1, int colour, int end, int light, float u0, float v0,
            float span) {
        float ua = sprite.getU(u0);
        float ub = sprite.getU(u0 + span);
        float va = sprite.getV(v0);
        float vb = sprite.getV(v0 + span);

        // +y
        quad(pose, buffer, colour, light, 0, 1, 0, ua, ub, va, vb,
                x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0);
        // -y
        quad(pose, buffer, colour, light, 0, -1, 0, ua, ub, va, vb,
                x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
        // +x
        quad(pose, buffer, colour, light, 1, 0, 0, ua, ub, va, vb,
                x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1);
        // -x
        quad(pose, buffer, colour, light, -1, 0, 0, ua, ub, va, vb,
                x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0);
        // +z
        quad(pose, buffer, end, light, 0, 0, 1, ua, ub, va, vb,
                x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1);
        // -z
        quad(pose, buffer, colour, light, 0, 0, -1, ua, ub, va, vb,
                x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0);
    }

    private static void quad(PoseStack.Pose pose, VertexConsumer buffer, int colour, int light, float nx, float ny,
            float nz, float ua, float ub, float va, float vb, float ax, float ay, float az, float bx, float by,
            float bz, float cx, float cy, float cz, float dx, float dy, float dz) {
        vertex(pose, buffer, colour, light, nx, ny, nz, ax, ay, az, ua, va);
        vertex(pose, buffer, colour, light, nx, ny, nz, bx, by, bz, ua, vb);
        vertex(pose, buffer, colour, light, nx, ny, nz, cx, cy, cz, ub, vb);
        vertex(pose, buffer, colour, light, nx, ny, nz, dx, dy, dz, ub, va);
    }

    private static void vertex(PoseStack.Pose pose, VertexConsumer buffer, int colour, int light, float nx,
            float ny, float nz, float x, float y, float z, float u, float v) {
        buffer.addVertex(pose, x, y, z)
                .setColor((colour >> 16 & 0xFF) / 255.0F, (colour >> 8 & 0xFF) / 255.0F, (colour & 0xFF) / 255.0F,
                        1.0F)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(light)
                .setNormal(pose, nx, ny, nz);
    }
}
