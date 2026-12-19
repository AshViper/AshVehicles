package com.ashvehicles.weapon;

import java.util.Comparator;

import com.ashvehicles.AshVehicles;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

/**
 * 核の波が届く範囲を、誰も見ていなくてもロードしておく（{@link #hold}）。
 *
 * <p>弾が飛んでいく先の地面は、爆弾だけが {@link ProjectileChunkLoader} で頼む（2026-11-11）。ここに残るのは
 * 核だけの仕事——落ちる先ではなく、爆心の周りの広い円。
 *
 * <p>波が打つのは起爆の瞬間に {@code getEntities} で集めた者だけで、それはロード済みのチャンクにいる者だけだ。
 * 到達距離は600ブロック、描画距離の外にいる機体は存在しないのと同じなので、遠くで起爆すると波は誰にも届かない。
 * だから<b>落ちている間に</b>周りをロードさせ、着く頃にはそこの機体がワールドに出ている状態にする。
 *
 * <p>要求は {@link com.ashvehicles.ai.BotChunkLoader} と同じ、自動失効・非保存の region チケット。生成もロードも
 * 生成器のスレッドで進み、tick スレッドの上で地形を建てることはない（{@code forceChunk} は使わない）。置き直す者が
 * いなくなれば——爆弾が消え、波が終われば——数秒で勝手に外れる。
 *
 * <p>水準は FULL（33）までしか要らない。エンティティは FULL のチャンクで {@code getEntities} に見え、波の打撃は
 * tick ではなく {@code hurt} の直呼びなので、tick させる必要は無い。1枚で半径42チャンクを頼むとチケットの水準が
 * 負になるので、半径 {@link #TILE} の小さなチケットを格子に敷く。
 */
public final class BombChunkLoader {
    /** チケットの寿命（tick）。置き直しの間隔 {@link #EVERY} より十分に長く。 */
    private static final int TIMEOUT = 100;

    /** 置き直す間隔（tick）。 */
    public static final int EVERY = 20;

    /** 格子の1枚の半径（チャンク）。1枚で (2×TILE+1) 四方を FULL にする。 */
    private static final int TILE = 8;

    /** 届く距離に足す余白（ブロック）。{@code NuclearBlast.gather} の箱の余白と、落ちる間の横の流れ。 */
    private static final double MARGIN = 96.0;

    private static final TicketType<ChunkPos> NUCLEAR = TicketType.create(
            AshVehicles.MODID + ":nuclear", Comparator.comparingLong(ChunkPos::toLong), TIMEOUT);

    private BombChunkLoader() {
    }

    /** {@code at} を中心に、{@code reach} ブロックまでをロードしたままにする。毎 {@link #EVERY} tick 呼ぶこと。 */
    static void hold(ServerLevel level, Vec3 at, double reach) {
        int centreX = SectionPos.blockToSectionCoord(Mth.floor(at.x));
        int centreZ = SectionPos.blockToSectionCoord(Mth.floor(at.z));
        int radius = Mth.ceil((reach + MARGIN) / 16.0);
        int step = TILE * 2 + 1;
        // 格子の枚数。中心の1枚の外側に、radius を覆うだけ並べる。
        int tiles = Mth.ceil((radius - TILE) / (double) step);

        for (int i = -tiles; i <= tiles; i++) {
            for (int j = -tiles; j <= tiles; j++) {
                ChunkPos pos = new ChunkPos(centreX + i * step, centreZ + j * step);

                level.getChunkSource().addRegionTicket(NUCLEAR, pos, TILE, pos);
            }
        }
    }
}
