package com.ashvehicles.weapon;

import java.util.Comparator;
import java.util.Map;
import java.util.WeakHashMap;

import com.ashvehicles.AshVehicles;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

/**
 * 弾が飛んでいく先の地面をロードさせる。<b>全兵装</b>——弾・ロケット・誘導弾・爆弾・子弾。
 *
 * <p>2026-09-01 から 2026-11-11 まで、兵装は誰かが既にロードしている地面にしか当たらなかった
 * （{@code weapons-never-load-chunks}）。描画距離の外へ撃った砲弾も、遠くの目標へ飛ぶミサイルも、ロードされていない
 * 地面は「無い」として突き抜けていた。今は弾が自分の行く先を頼む。
 *
 * <p><b>頼むのは予測した弾道の上だけ。</b> 今の速度と重力で {@link #LEAD} tick 先まで（残りの寿命が短ければそこまで）
 * 弾道を進め、{@link #STEP} ブロックごとにその下の chunk を頼む。抗力と誘導は読まないので外れるが、弾自身が
 * {@link #EVERY} tick ごとに頼み直すので、曲がった分はすぐに取り戻す。ワールドの建築上限より上を通る区間は
 * 当たる地面が無いので頼まない——高空を渡るミサイルが、真下の何千 chunk もの地形を建てさせることはしない。
 *
 * <p><b>広さは爆風の半径。</b> 炸薬の無い弾は線の上の chunk だけ（FULL、距離0のチケット）、炸裂する物は爆風が届く
 * chunk まで。chunk が FULL なら地面はブロックとして読め、そこにいるエンティティも {@code getEntities} に見える。
 * tick させる水準（31）までは上げない——弾の tick は {@code WeaponTicker} が運び、当たり判定は「chunk が在るか」で
 * 門番している（{@code VehicleProjectile.simulated}）。
 *
 * <p><b>同じ chunk を何度も頼まない。</b> 機関砲は毎秒100発を同じ線に撃つので、chunk ごとに最後に頼んだ時刻を覚え、
 * {@link #EVERY} tick 以内に同じかより広く頼んであれば飛ばす。チケットは自動失効・非保存の region チケットで、頼み
 * 直す者がいなくなれば {@link #TIMEOUT} tick で外れる。生成もロードも生成器のスレッドで進む（{@code forceChunk} は
 * 同期生成なので使わない。{@code explosions-generate-chunks}）。
 *
 * <p><b>代償。</b> 誰も行ったことのない土地へ撃てば、弾道の下の地形が生成されてセーブに残る。地形の生成は1本の
 * 列で進むので（{@code worldgen-throughput-is-the-speed-limit}）、未踏の土地への連射は機体の回廊と順番を争う。
 * 間に合わなかった弾は {@code VehicleProjectile} がその場で待たせる。
 */
public final class ProjectileChunkLoader {
    /** チケットの寿命（tick）。頼み直しの間隔より十分に長く。 */
    private static final int TIMEOUT = 100;

    /** 弾が頼み直す間隔（tick）。 */
    public static final int EVERY = 20;

    /** 先を読む長さ（tick）。頼み直しの間隔の3倍——生成に2秒かかっても、届く前に間に合う。 */
    private static final int LEAD = 60;

    /** 弾道の刻み（ブロック）。chunk の半分なので、線が跨ぐ chunk を取りこぼさない。 */
    private static final double STEP = 8.0;

    /** 1回で頼む弾道の長さの上限（ブロック）。超高速の弾道弾が1回で何百 chunk も頼まないように。 */
    private static final double FARTHEST = 4096.0;

    /** 爆風の半径から足すチケットの距離の上限（chunk）。核は {@code BombChunkLoader.hold} が別に持つ。 */
    private static final int WIDEST = 3;

    private static final TicketType<ChunkPos> ROUND = TicketType.create(
            AshVehicles.MODID + ":round", Comparator.comparingLong(ChunkPos::toLong), TIMEOUT);

    /** ワールドごとに、chunk → 最後に頼んだ時刻と距離（{@code 時刻 << 4 | 距離}）。 */
    private static final Map<ServerLevel, Long2LongOpenHashMap> ASKED = new WeakHashMap<>();
    /** 覚えを掃除した最後の時刻。 */
    private static final Map<ServerLevel, Long> SWEPT = new WeakHashMap<>();

    private ProjectileChunkLoader() {
    }

    /**
     * 弾の行く先を頼む。弾自身の tick から、生まれた直後と {@link #EVERY} tick ごとに呼ぶこと。
     *
     * @param from 弾の今の位置
     * @param velocity 弾の今の速度（ブロック/tick）
     * @param gravity 1 tick に落ちる速さ
     * @param ticksLeft 残りの寿命（tick）
     * @param blast 爆風の半径（ブロック）。炸薬の無い弾は 0
     */
    public static void ahead(ServerLevel level, Vec3 from, Vec3 velocity, double gravity, int ticksLeft,
            double blast) {
        long now = level.getGameTime();
        Long2LongOpenHashMap asked = ASKED.computeIfAbsent(level, key -> new Long2LongOpenHashMap());
        int distance = Mth.clamp(Mth.ceil(blast / 16.0), 0, WIDEST);
        double ceiling = level.getMaxBuildHeight();
        int ticks = Math.max(0, Math.min(LEAD, ticksLeft));
        double travelled = 0.0;
        Vec3 at = from;
        Vec3 step = velocity;
        long last = Long.MIN_VALUE;

        forget(level, asked, now);

        for (int t = 0; t <= ticks && travelled <= FARTHEST; t++) {
            Vec3 next = at.add(step);
            double length = next.distanceTo(at);
            int pieces = Math.max(1, Mth.ceil(length / STEP));

            for (int i = 0; i <= pieces; i++) {
                Vec3 point = at.lerp(next, i / (double) pieces);

                // 建築上限より上には当たる物が無い。
                if (point.y > ceiling) {
                    continue;
                }

                long pos = ChunkPos.asLong(SectionPos.blockToSectionCoord(Mth.floor(point.x)),
                        SectionPos.blockToSectionCoord(Mth.floor(point.z)));

                if (pos != last) {
                    ask(level, asked, pos, distance, now);
                    last = pos;
                }
            }

            travelled += length;
            at = next;
            step = step.subtract(0.0, gravity, 0.0);
        }
    }

    /** その chunk を頼む。{@link #EVERY} tick 以内に同じかより広く頼んであれば何もしない。 */
    private static void ask(ServerLevel level, Long2LongOpenHashMap asked, long pos, int distance, long now) {
        long before = asked.getOrDefault(pos, Long.MIN_VALUE);

        if (before != Long.MIN_VALUE && now - (before >> 4) < EVERY && (before & 15L) >= distance) {
            return;
        }

        ChunkPos chunk = new ChunkPos(pos);

        level.getChunkSource().addRegionTicket(ROUND, chunk, distance, chunk);
        asked.put(pos, now << 4 | distance);
    }

    /** チケットが切れた後の覚えを捨てる。数秒に1回。 */
    private static void forget(ServerLevel level, Long2LongOpenHashMap asked, long now) {
        Long swept = SWEPT.get(level);

        if (swept != null && now - swept < TIMEOUT) {
            return;
        }

        SWEPT.put(level, now);
        asked.long2LongEntrySet().removeIf(entry -> now - (entry.getLongValue() >> 4) > TIMEOUT);
    }
}
