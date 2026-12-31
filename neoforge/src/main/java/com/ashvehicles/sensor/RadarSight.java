package com.ashvehicles.sensor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Predicate;

import com.ashvehicles.entity.CountermeasureEntity;
import com.ashvehicles.entity.DesignationEntity;
import com.ashvehicles.entity.LateWorld;
import com.ashvehicles.entity.RocketEntity;
import com.ashvehicles.entity.VehiclePart;
import com.ashvehicles.entity.VehicleProjectile;
import com.ashvehicles.entity.WorldShape;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 実寸のレーダー（探知距離が 100〜200 km）のための、遠くを見る2つの道具。
 *
 * <p><b>視線は地形の高さを通る所だけを歩く。</b> {@code Level.clip} は線が跨ぐブロックを1つずつ訊くので、
 * 200 km の線なら 30 万回近くブロックを引く。その大半はロードされていない chunk（{@link LateWorld} の窓の中では
 * 空気）か、地形の一番上の非空セクションより上を通る空だ。線が跨ぐ chunk を順に歩き、そこが今ロード済みで、
 * しかも線がその chunk の天井より下を通る区間だけを {@code clip} する（{@code VehicleProjectile.groundUnder}
 * と同じ判定を、線の全長に沿って区間ごとに）。払うのは chunk あたり1回の {@code getChunkNow}。
 *
 * <p><b>掃引は箱ではなく名簿で。</b> バニラの {@code getEntities(AABB)} は箱の x の幅にあるセクションの列を
 * 全部歩く。100 km を超える帯の箱ではそれがロード済みの世界のほぼ全部になり、しかも列の数だけ木の検索を払う。
 * それなら世界のエンティティを tick に1回だけ並べておき、各レーダーがそれを読む方が安い
 * （{@code entity-queries-cost-box-size}）。
 */
public final class RadarSight {
    /** 箱の一辺がこれ（ブロック）を超えたら箱の問い合わせをやめて名簿を読む。 */
    public static final double ROSTER_SPAN = 2048.0;
    /** これより短い線は、区間に分けずにそのまま {@code clip} する。 */
    private static final double SHORT_LINE = 256.0;

    private static final Map<ServerLevel, Roster> ROSTERS = new WeakHashMap<>();

    private record Roster(long time, List<Entity> entities) {
    }

    private RadarSight() {
    }

    /**
     * その tick にレーダーへ映り得る物の名簿。どのレーダーにも関係の無い物（機体の部品、指示点、デコイ、
     * 誘導弾以外の弾、誰かに乗っている物）は最初から外してある。残りの判定は呼び出し側が持つ。
     */
    public static List<Entity> roster(ServerLevel level) {
        long now = level.getGameTime();
        Roster roster = ROSTERS.get(level);

        if (roster != null && roster.time() == now) {
            return roster.entities();
        }

        List<Entity> entities = new ArrayList<>();

        for (Entity entity : level.getAllEntities()) {
            if (entity == null || !entity.isAlive() || entity instanceof VehiclePart
                    || entity instanceof DesignationEntity || entity instanceof CountermeasureEntity
                    || entity.isPassenger()) {
                continue;
            }

            if (entity instanceof VehicleProjectile && !(entity instanceof RocketEntity)) {
                continue;
            }

            entities.add(entity);
        }

        ROSTERS.put(level, new Roster(now, entities));

        return entities;
    }

    /** 箱に掛かる物を、箱の問い合わせか名簿のどちらか安い方で集める。 */
    public static List<Entity> within(ServerLevel level, Entity self, AABB box,
            Predicate<Entity> worth) {
        if (box.getXsize() <= ROSTER_SPAN && box.getZsize() <= ROSTER_SPAN) {
            return level.getEntities(self, box, worth);
        }

        List<Entity> found = new ArrayList<>();

        for (Entity entity : roster(level)) {
            if (entity != self && entity.getBoundingBox().intersects(box) && worth.test(entity)) {
                found.add(entity);
            }
        }

        return found;
    }

    /**
     * {@code from} から {@code to} まで、当たり判定を持つブロックが挟まっていないか。持っていない地面
     * （ロードされていない chunk）は遮らない。
     */
    public static boolean clear(ServerLevel level, Vec3 from, Vec3 to, Entity source) {
        boolean was = LateWorld.enter();

        try {
            if (from.distanceToSqr(to) <= SHORT_LINE * SHORT_LINE) {
                return clip(level, from, to, source);
            }

            return clearLong(level, from, to, source);
        } finally {
            LateWorld.restore(was);
        }
    }

    private static boolean clip(ServerLevel level, Vec3 from, Vec3 to, Entity source) {
        return WorldShape.clip(level, new ClipContext(from, to, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, source)).getType() == HitResult.Type.MISS;
    }

    /**
     * 線が跨ぐ chunk を通る順に歩き、地形に届く chunk の続きを1本の区間にまとめて {@code clip} する。
     * 区間の両端は線の長さで 1 ブロックぶん広げ、chunk の境目のブロックを取りこぼさない。
     */
    private static boolean clearLong(ServerLevel level, Vec3 from, Vec3 to, Entity source) {
        ChunkSource chunks = level.getChunkSource();
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        double length = from.distanceTo(to);
        double pad = 1.0 / Math.max(length, 1.0);
        int x = SectionPos.blockToSectionCoord(Mth.floor(from.x));
        int z = SectionPos.blockToSectionCoord(Mth.floor(from.z));
        int lastX = SectionPos.blockToSectionCoord(Mth.floor(to.x));
        int lastZ = SectionPos.blockToSectionCoord(Mth.floor(to.z));
        double edgeX = nextEdge(from.x, dx);
        double edgeZ = nextEdge(from.z, dz);
        double perX = dx == 0.0 ? Double.POSITIVE_INFINITY : Math.abs(16.0 / dx);
        double perZ = dz == 0.0 ? Double.POSITIVE_INFINITY : Math.abs(16.0 / dz);
        int stepX = dx < 0.0 ? -1 : 1;
        int stepZ = dz < 0.0 ? -1 : 1;
        int most = Math.abs(lastX - x) + Math.abs(lastZ - z) + 2;
        double enter = 0.0;
        double runStart = -1.0;
        double runEnd = -1.0;

        for (int walked = 0; walked <= most; walked++) {
            boolean last = x == lastX && z == lastZ;
            double exit = last ? 1.0 : Math.min(1.0, Math.min(edgeX, edgeZ));
            double lowest = Math.min(Mth.lerp(enter, from.y, to.y), Mth.lerp(exit, from.y, to.y));
            ChunkAccess chunk = chunks.getChunkNow(x, z);
            boolean reaches = chunk != null && lowest <= ceiling(chunk);

            if (reaches) {
                if (runStart < 0.0) {
                    runStart = enter;
                }

                runEnd = exit;
            } else if (runStart >= 0.0) {
                if (!clipRun(level, from, to, runStart - pad, runEnd + pad, source)) {
                    return false;
                }

                runStart = -1.0;
            }

            if (last || exit >= 1.0) {
                break;
            }

            enter = exit;

            if (edgeX < edgeZ) {
                x += stepX;
                edgeX += perX;
            } else {
                z += stepZ;
                edgeZ += perZ;
            }
        }

        return runStart < 0.0 || clipRun(level, from, to, runStart - pad, runEnd + pad, source);
    }

    private static boolean clipRun(ServerLevel level, Vec3 from, Vec3 to, double start, double end,
            Entity source) {
        Vec3 a = from.lerp(to, Mth.clamp(start, 0.0, 1.0));
        Vec3 b = from.lerp(to, Mth.clamp(end, 0.0, 1.0));

        return clip(level, a, b, source);
    }

    /** その chunk の一番上の非空セクションの上面。そこから上には何も置かれていない。 */
    private static int ceiling(ChunkAccess chunk) {
        int filled = chunk.getHighestFilledSectionIndex();

        return filled < 0 ? chunk.getMinBuildHeight()
                : SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(filled) + 1);
    }

    /** 線分全体を1として、次の chunk の境目までの進み具合。 */
    private static double nextEdge(double at, double delta) {
        if (delta == 0.0) {
            return Double.POSITIVE_INFINITY;
        }

        double base = Math.floor(at / 16.0) * 16.0;
        double edge = delta > 0.0 ? base + 16.0 : base;

        return (edge - at) / delta;
    }
}
