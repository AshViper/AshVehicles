package com.ashvehicles.mixin;

import com.ashvehicles.entity.LateWorld;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * chunk のランダム tick と専用スポナーの間、{@link LateWorld} の窓を開ける。
 *
 * <p><b>サーバースレッドが隣の chunk を待って止まっていた。</b> 2026-11-20 の 2 回の飛行で、1 秒を超える
 * 停止 22 回のうち 18 回が {@code ServerLevel.tickChunk} の中——溶岩・草・蔦のランダム tick が
 * {@code level.isLoaded} に「在る」と言われた隣の chunk を {@code getChunk} で取りに行き、生成が終わる
 * まで最大 7 秒待つ形だった。{@code isLoaded} はチケット水準しか見ないので、水準は立っているが中身が
 * まだ無い chunk を「在る」と答える。待っている間サーバーは何も進めない。
 *
 * <p>訊いているのは「隣の 1 ブロックへ火や草が移るか」で、答えを待つ価値が無い。窓の中では
 * {@code LateWorldMixin} が空の chunk を返すので、移らないと判断して先へ進む。書き込みは捨てられる。
 *
 * <p>ブロックエンティティの tick には付けていない。ピストンが無い chunk へブロックを押し出すと、
 * 書き込みが捨てられてブロックが消える。待つ方が正しい。
 */
@Mixin(ServerLevel.class)
public abstract class LateWorldChunkTickMixin {
    @Unique
    private boolean ashvehicles$chunkTickWas;
    @Unique
    private boolean ashvehicles$spawnerWas;

    @Inject(method = "tickChunk", at = @At("HEAD"))
    private void ashvehicles$chunkTickBegins(LevelChunk chunk, int randomTickSpeed, CallbackInfo callback) {
        this.ashvehicles$chunkTickWas = LateWorld.enterWorldTick();
    }

    @Inject(method = "tickChunk", at = @At("RETURN"))
    private void ashvehicles$chunkTickEnds(LevelChunk chunk, int randomTickSpeed, CallbackInfo callback) {
        LateWorld.leaveWorldTick(this.ashvehicles$chunkTickWas);
    }

    @Inject(method = "tickCustomSpawners", at = @At("HEAD"))
    private void ashvehicles$spawnersBegin(boolean spawnEnemies, boolean spawnFriendlies, CallbackInfo callback) {
        this.ashvehicles$spawnerWas = LateWorld.enterWorldTick();
    }

    @Inject(method = "tickCustomSpawners", at = @At("RETURN"))
    private void ashvehicles$spawnersEnd(boolean spawnEnemies, boolean spawnFriendlies, CallbackInfo callback) {
        LateWorld.leaveWorldTick(this.ashvehicles$spawnerWas);
    }
}
