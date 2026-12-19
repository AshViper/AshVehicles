package com.ashvehicles.client;

// 26.1 copy of the 1.21.1 class: change both together.
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.client.particle.SparkParticle;
import com.ashvehicles.client.renderer.Litter;
import com.ashvehicles.client.renderer.SmokeCloud;
import com.ashvehicles.entity.CountermeasureEntity;
import com.ashvehicles.vehicle.WreckEffects;
import com.ashvehicles.particle.Effects;
import com.ashvehicles.particle.TintedParticleOption;
import com.ashvehicles.registry.ModParticles;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import com.ashvehicles.compat.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;

/**
 * 地面に当たった弾が地面に残す物。噴き上がる土の欠片、金色の火花、地面を這って長く漂う土煙、黒い焦げ跡。
 * それと、地面の近くで撃った砲が砲口の下から巻き上げる土煙。クライアントだけの飾りで、同期も保存もしない。
 *
 * <p><b>サーバーは何も変えていない。</b> 弾がブロックに当たるとサーバーは当たったブロックの色の
 * {@code debris} 粒を {@code 5 + 2.5×威力} 個まとめて送ってくる（{@code WeaponEffects.debris}）。
 * その受け口（{@link #debrisProvider}）が元の粒を作るついでに位置を書き留め、tick の終わりに近い物を
 * 1回の着弾へまとめる。まとめた粒の数から威力が逆算でき、位置からブロックが引ける。新しいパケットは要らない。
 *
 * <p>参照は機関砲で野原を撃つ動画（2026-11-10）。煙の質感はそこに寄せない（ドット感とブロック状の塊は
 * 2026-11-03 に却下済み）。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class ImpactEffects {
    /** これより遠い着弾は書き留めない（ブロック）。 */
    private static final double FARTHEST = 128.0;
    /** 同じ着弾と見なす粒の距離。 */
    private static final double SAME = 1.6;

    /** 焦げ跡の上限と寿命。 */
    private static final int MAX_SCORCH = 400;
    private static final int SCORCH_LIFE = 20 * 90;
    private static final double SCORCH_LIFT = 0.012;
    private static final int SCORCH_SIDES = 10;

    /** 土煙の基本色。乾いた土の黄土色。 */
    private static final int TAN = 0xB49C78;
    /** 火花の金色。 */
    private static final int GOLD = 0xFFD070;

    /** 土煙を撒かない近さ（ブロック）と間（tick）。 */
    private static final double DUST_NEAR = 2.5;
    private static final long DUST_QUIET = 8;

    private record Seen(double x, double y, double z) {
    }

    private record Raised(Vec3 at, long when) {
    }

    private static final List<Raised> RAISED = new ArrayList<>();

    private record Scorch(Vec3 centre, Direction face, float radius, float[] edge, float spin, float dark,
            long born) {
    }

    private static final List<Seen> SEEN = new ArrayList<>();
    private static final ArrayDeque<Scorch> SCORCHES = new ArrayDeque<>();
    private static ClientLevel seenLevel;

    private ImpactEffects() {
    }

    /** {@code debris} 粒の受け口。元の粒はそのまま作り、位置だけ書き留める。 */
    public static ParticleProvider<TintedParticleOption> debrisProvider(SpriteSet sprites) {
        ParticleProvider<TintedParticleOption> plain = SparkParticle.provider(sprites, false);

        return (options, level, x, y, z, xd, yd, zd, random) -> {
            Vec3 eye = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();

            // 同じ粒は残骸の金属片とチャフにも使われている。色で弾く。
            int colour = options.colour();
            boolean weapon = colour != WreckEffects.SCRAP && colour != CountermeasureEntity.FOIL;

            if (weapon && eye.distanceToSqr(x, y, z) < FARTHEST * FARTHEST && SEEN.size() < 4096) {
                SEEN.add(new Seen(x, y, z));
            }

            return plain.createParticle(options, level, x, y, z, xd, yd, zd);
        };
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;

        if (level != seenLevel) {
            SEEN.clear();
            SCORCHES.clear();
            RAISED.clear();
            seenLevel = level;
        }

        if (level == null) {
            return;
        }

        long now = level.getGameTime();

        while (!SCORCHES.isEmpty()
                && (now - SCORCHES.peekFirst().born() > SCORCH_LIFE || SCORCHES.size() > MAX_SCORCH)) {
            SCORCHES.pollFirst();
        }

        if (SEEN.isEmpty() || minecraft.isPaused()) {
            SEEN.clear();
            return;
        }

        // 近い粒を1つの着弾へまとめる。粒は1パケットぶんずつ続けて並んでいるので、前から貪欲に。
        boolean[] used = new boolean[SEEN.size()];

        for (int i = 0; i < SEEN.size(); i++) {
            if (used[i]) {
                continue;
            }

            Seen first = SEEN.get(i);
            double sx = 0.0;
            double sy = 0.0;
            double sz = 0.0;
            int count = 0;

            for (int j = i; j < SEEN.size(); j++) {
                Seen other = SEEN.get(j);

                if (used[j] || Math.abs(other.x() - first.x()) > SAME || Math.abs(other.y() - first.y()) > SAME
                        || Math.abs(other.z() - first.z()) > SAME) {
                    continue;
                }

                used[j] = true;
                sx += other.x();
                sy += other.y();
                sz += other.z();
                count++;
            }

            // 5 + 2.5×威力 を逆に。炸薬の無い弾は威力1として送られてくる。
            float power = Mth.clamp((count - 5) / 2.5F, 1.0F, Effects.BIGGEST);
            impact(level, new Vec3(sx / count, sy / count, sz / count), power);
        }

        SEEN.clear();
    }

    /** 1回の着弾。 */
    private static void impact(ClientLevel level, Vec3 at, float power) {
        BlockPos pos = struck(level, at);

        if (pos == null) {
            return;
        }

        BlockState state = level.getBlockState(pos);
        RandomSource random = level.random;
        boolean soft = soft(state);
        float scale = (float) Math.sqrt(power);
        Vec3 top = new Vec3(at.x, Math.max(at.y, pos.getY() + 1.0), at.z);
        boolean open = level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty();
        Vec3 from = open ? top : at;

        // 欠片。土の物は高く、石の物は少なく低く。
        var source = Minecraft.getInstance().getBlockColors().getTintSource(state, 0);
        int tint = source == null ? -1 : source.colorInWorld(state, level, pos);
        int chunks = Math.min(soft ? 3 + (int) (power * 3.0F) : 2 + (int) (power * 1.5F), 28);

        for (int i = 0; i < chunks; i++) {
            double up = (soft ? 0.28 : 0.18) * scale * (0.6 + random.nextDouble() * 0.8);
            double out = 0.08 * scale;
            Vec3 thrown = new Vec3(random.nextGaussian() * out, up, random.nextGaussian() * out);
            float size = (0.07F + random.nextFloat() * 0.08F) * Math.min(1.0F + power * 0.15F, 2.2F);

            Litter.chunk(from.add(random.nextGaussian() * 0.15, 0.05, random.nextGaussian() * 0.15), thrown,
                    state, tint == -1 ? 0xFFFFFF : tint, size, 60 + random.nextInt(80), random);
        }

        // 金色の火花。上へ跳ねて、ちらちら光りながら落ちる。
        int sparks = 3 + (int) (power * 2.0F);

        for (int i = 0; i < sparks; i++) {
            level.addParticle(ModParticles.SPARK.get().of(GOLD, 1.2F), from.x, from.y + 0.1, from.z,
                    random.nextGaussian() * 0.12 * scale, (0.18 + random.nextDouble() * 0.25) * scale,
                    random.nextGaussian() * 0.12 * scale);
        }

        // 土煙。地面を這って広がり、ゆっくり薄れる。石や金属では少し。
        if (open) {
            dust(level, top, Vec3.ZERO, dustColour(state, level, pos), (soft ? 1.0F : 0.4F) * scale,
                    soft ? 3 + (int) (power * 2.0F) : 1 + (int) power, random);
        }

        // 焦げ跡。上を向いた面だけ。
        if (open && power >= 1.0F) {
            scorch(new Vec3(at.x, pos.getY() + 1.0 + SCORCH_LIFT, at.z), Direction.UP,
                    Math.min(0.25F + power * 0.18F, 3.0F) * (0.8F + random.nextFloat() * 0.4F),
                    0.45F + Math.min(power * 0.06F, 0.3F), level.getGameTime(), random);
        }
    }

    /**
     * 地面の近くで撃った砲が巻き上げる土煙。砲口の真下の地面から、砲身の向きと左右へ。
     *
     * @param size 砲の大きさ。{@code GunSmoke.size} の 0.2〜1
     */
    public static void muzzleDust(ClientLevel level, Vec3 muzzle, Vec3 bore, float size) {
        if (size < 0.3F) {
            return;
        }

        BlockHitResult hit = level.clip(new ClipContext(muzzle, muzzle.add(0.0, -2.5 - size * 1.5, 0.0),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, CollisionContext.empty()));

        if (hit.getType() != HitResult.Type.BLOCK || !level.getFluidState(hit.getBlockPos()).isEmpty()) {
            return;
        }

        double height = muzzle.y - hit.getLocation().y;
        // 地面から離れるほど弱い。
        float strength = size * (float) Mth.clamp(1.0 - height / (2.5 + size * 1.5), 0.0, 1.0);

        if (strength < 0.15F) {
            return;
        }

        Vec3 flat = new Vec3(bore.x, 0.0, bore.z);
        Vec3 ahead = flat.lengthSqr() < 1.0E-6 ? Vec3.ZERO : flat.normalize();
        Vec3 ground = hit.getLocation().add(ahead.scale(0.8 + size));
        BlockState state = level.getBlockState(hit.getBlockPos());

        dust(level, ground, ahead.scale(0.05 * strength), dustColour(state, level, hit.getBlockPos()),
                strength * 1.4F, 2 + (int) (strength * 5.0F), level.random);
    }

    /**
     * 地面を這う土煙の玉を n 個。
     *
     * <p>土煙は長生きなので、連射の着弾1発ごとに撒くと煙の玉の上限（{@code SmokeCloud.MAX}）を食い潰して
     * 航跡や爆煙が消える。近く（{@link #DUST_NEAR}）で最近（{@link #DUST_QUIET} tick 以内）撒いた所には
     * 撒かない。土煙は既にそこに立っている。
     */
    private static void dust(ClientLevel level, Vec3 at, Vec3 push, int colour, float strength, int count,
            RandomSource random) {
        long now = level.getGameTime();

        for (Iterator<Raised> it = RAISED.iterator(); it.hasNext();) {
            Raised raised = it.next();

            if (now - raised.when() > DUST_QUIET) {
                it.remove();
            } else if (raised.at().distanceToSqr(at) < DUST_NEAR * DUST_NEAR) {
                return;
            }
        }

        RAISED.add(new Raised(at, now));

        for (int i = 0; i < count; i++) {
            double angle = random.nextDouble() * Math.PI * 2.0;
            double speed = (0.04 + random.nextDouble() * 0.06) * Math.max(strength, 0.4);
            Vec3 spread = new Vec3(Math.cos(angle) * speed, 0.008 + random.nextDouble() * 0.01,
                    Math.sin(angle) * speed);
            Vec3 start = at.add(Math.cos(angle) * 0.3, 0.2 + random.nextDouble() * 0.3, Math.sin(angle) * 0.3);

            SmokeCloud.smoke(start, spread.add(push), (0.5F + random.nextFloat() * 0.4F) * Math.max(strength, 0.5F),
                    4.0F + random.nextFloat() * 2.0F, 0.93F, -0.004F, 140 + random.nextInt(120),
                    0.3F + Math.min(strength, 1.5F) * 0.12F, colour);
        }
    }

    /** 土煙の色。ブロックの地図の色を黄土色へ寄せる。草は土の色として読む。 */
    private static int dustColour(BlockState state, ClientLevel level, BlockPos pos) {
        if (state.is(BlockTags.DIRT) || state.is(BlockTags.LEAVES) || state.is(BlockTags.REPLACEABLE)) {
            return TAN;
        }

        int col = state.getMapColor(level, pos).col;

        if (col == 0) {
            return TAN;
        }

        return mix(col, TAN, 0.6F);
    }

    /** 土・砂・草のように欠片が高く上がる物か。 */
    private static boolean soft(BlockState state) {
        SoundType sound = state.getSoundType();

        return state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || sound == SoundType.GRAVEL
                || sound == SoundType.GRASS || sound == SoundType.SAND || sound == SoundType.SNOW
                || sound == SoundType.ROOTED_DIRT || sound == SoundType.MUD;
    }

    /** 粒の位置から当たったブロック。粒は面の上へ散っているので、下と周りも見る。 */
    private static BlockPos struck(ClientLevel level, Vec3 at) {
        BlockPos pos = BlockPos.containing(at);

        if (hard(level, pos)) {
            return pos;
        }

        if (hard(level, pos.below())) {
            return pos.below();
        }

        for (Direction direction : Direction.values()) {
            if (hard(level, pos.relative(direction))) {
                return pos.relative(direction);
            }
        }

        return null;
    }

    private static boolean hard(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);

        return !state.isAir() && level.getFluidState(pos).isEmpty()
                && !state.getCollisionShape(level, pos).isEmpty();
    }

    private static void scorch(Vec3 centre, Direction face, float radius, float dark, long born,
            RandomSource random) {
        float[] edge = new float[SCORCH_SIDES];

        for (int i = 0; i < SCORCH_SIDES; i++) {
            edge[i] = 0.65F + random.nextFloat() * 0.5F;
        }

        if (SCORCHES.size() >= MAX_SCORCH) {
            SCORCHES.pollFirst();
        }

        SCORCHES.addLast(new Scorch(centre, face, radius, edge, random.nextFloat() * Mth.TWO_PI, dark, born));
    }

    @SubscribeEvent
    public static void onRenderLevel(net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent event) {
        Minecraft minecraft = Minecraft.getInstance();

        if (minecraft.level == null
                || SCORCHES.isEmpty()) {
            return;
        }

        Vec3 eye = event.getLevelRenderState().cameraRenderState.pos;
        Matrix4f matrix = event.getPoseStack().last().pose();
        long now = minecraft.level.getGameTime();
        com.ashvehicles.compat.LegacyRenderer.draw(event.getSubmitNodeCollector(), buffers -> {
        VertexConsumer buffer = buffers.getBuffer(RenderType.debugQuads());

        for (Scorch scorch : SCORCHES) {
            if (scorch.centre().distanceToSqr(eye) > 160.0 * 160.0) {
                continue;
            }

            float fade = 1.0F - (float) (now - scorch.born()) / SCORCH_LIFE;
            float alpha = scorch.dark() * Math.min(fade * 4.0F, 1.0F);

            if (alpha <= 0.0F) {
                continue;
            }

            // 中心が濃く、縁へ透明になる不揃いな扇。四角形を三角形として使う（4点目は中心の重ね）。
            float cx = (float) (scorch.centre().x - eye.x);
            float cy = (float) (scorch.centre().y - eye.y);
            float cz = (float) (scorch.centre().z - eye.z);

            for (int i = 0; i < SCORCH_SIDES; i++) {
                int j = (i + 1) % SCORCH_SIDES;
                float a0 = scorch.spin() + i * Mth.TWO_PI / SCORCH_SIDES;
                float a1 = scorch.spin() + j * Mth.TWO_PI / SCORCH_SIDES;
                float r0 = scorch.radius() * scorch.edge()[i];
                float r1 = scorch.radius() * scorch.edge()[j];
                // 内側の環。ここまでは濃い。
                float k = 0.55F;

                ring(matrix, buffer, cx, cy, cz, a0, a1, 0.0F, 0.0F, r0 * k, r1 * k, alpha, alpha);
                ring(matrix, buffer, cx, cy, cz, a0, a1, r0 * k, r1 * k, r0, r1, alpha, 0.0F);
            }
        }
        });
    }

    private static void ring(Matrix4f matrix, VertexConsumer buffer, float cx, float cy, float cz, float a0,
            float a1, float in0, float in1, float out0, float out1, float inner, float outer) {
        vertex(matrix, buffer, cx + Mth.cos(a0) * in0, cy, cz + Mth.sin(a0) * in0, inner);
        vertex(matrix, buffer, cx + Mth.cos(a0) * out0, cy, cz + Mth.sin(a0) * out0, outer);
        vertex(matrix, buffer, cx + Mth.cos(a1) * out1, cy, cz + Mth.sin(a1) * out1, outer);
        vertex(matrix, buffer, cx + Mth.cos(a1) * in1, cy, cz + Mth.sin(a1) * in1, inner);
    }

    private static void vertex(Matrix4f matrix, VertexConsumer buffer, float x, float y, float z, float alpha) {
        buffer.addVertex(matrix, x, y, z).setColor(0.07F, 0.06F, 0.05F, alpha);
    }

    private static int mix(int a, int b, float t) {
        int r = (int) Mth.lerp(t, a >> 16 & 0xFF, b >> 16 & 0xFF);
        int g = (int) Mth.lerp(t, a >> 8 & 0xFF, b >> 8 & 0xFF);
        int bl = (int) Mth.lerp(t, a & 0xFF, b & 0xFF);

        return r << 16 | g << 8 | bl;
    }
}
