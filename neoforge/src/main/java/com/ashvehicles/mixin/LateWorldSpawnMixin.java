package com.ashvehicles.mixin;

import com.ashvehicles.entity.LateWorld;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 自然スポーンの間、{@link LateWorld} の窓を開ける。
 *
 * <p>スポーンは場所を選ぶたびに構造物の有無を訊き（{@code StructureManager.fillStartsForStructure} が
 * 構造物の始点の chunk を取りに行く）、バイオームも訊く。どちらも無い chunk を待つ。2026-11-20 の飛行で
 * 1 件 572 ms 止めていた。無い chunk には構造物が無いと答えれば、その場所は普通のバイオームのスポーンに
 * なるだけで済む。理由は {@link LateWorldChunkTickMixin} と同じ。
 */
@Mixin(NaturalSpawner.class)
public abstract class LateWorldSpawnMixin {
    @Unique
    private static boolean ashvehicles$was;

    @Inject(method = "spawnForChunk", at = @At("HEAD"))
    private static void ashvehicles$spawnBegins(ServerLevel level, LevelChunk chunk,
            NaturalSpawner.SpawnState spawnState, boolean spawnFriendlies, boolean spawnMonsters,
            boolean forcedDespawn, CallbackInfo callback) {
        ashvehicles$was = LateWorld.enterWorldTick();
    }

    @Inject(method = "spawnForChunk", at = @At("RETURN"))
    private static void ashvehicles$spawnEnds(ServerLevel level, LevelChunk chunk,
            NaturalSpawner.SpawnState spawnState, boolean spawnFriendlies, boolean spawnMonsters,
            boolean forcedDespawn, CallbackInfo callback) {
        LateWorld.leaveWorldTick(ashvehicles$was);
    }
}
