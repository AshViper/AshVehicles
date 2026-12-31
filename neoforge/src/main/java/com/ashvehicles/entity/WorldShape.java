package com.ashvehicles.entity;

import java.util.List;

import javax.annotation.Nullable;

import com.google.common.collect.Iterables;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.fml.ModList;

/**
 * この MOD が「固い世界」に問い合わせる時の唯一の口。地形と、Sable（Create Aeronautics）の動く構造物を、
 * 同じ物として答える。
 *
 * <p>Sable の構造物のブロックは、同じワールドの遠くの区画（plot）に本物のブロックとして置かれ、姿勢で空へ
 * 写して描かれている。世界の座標でブロックを読むと、そこに構造物は無い。Sable は自分のミキシンで
 * {@code BlockGetter.clip} だけは構造物まで広げているが、<b>当たった点とブロックの座標は plot のまま返す</b>
 * （Sable 自身は使う側で {@code projectOutOfSubLevel} を掛けている）。{@code getBlockCollisions} と
 * {@code noCollision} は構造物を見ない。
 *
 * <p>だから地形に問う所は全部ここを通す。ここを通せば、甲板は地面と同じ規則で立たれ、登られ、止め、
 * 壊される。Sable が無ければ、どれもバニラの呼び出しをそのまま返す。
 *
 * <p>構造物の側の処理は {@code compat.sable.ShipShapes} にある。Sable の型はそこにしか出てこない。
 */
public final class WorldShape {
    private static final boolean SABLE = ModList.get().isLoaded("sable");

    private WorldShape() {
    }

    /**
     * {@code level.clip} の、当たった点と面を世界の座標で返す版。
     *
     * <p>構造物に当たった時、{@link BlockHitResult#getBlockPos()} は<em>そのブロックが本当にある場所</em>
     * （plot の座標）のまま。{@code getBlockState} で読む・壊すにはそれが要る。世界のどこに当たったかは
     * {@link BlockHitResult#getLocation()} と {@link BlockHitResult#getDirection()} が答える。
     */
    public static BlockHitResult clip(Level level, ClipContext context) {
        BlockHitResult hit = level.clip(context);

        return SABLE ? com.ashvehicles.compat.sable.ShipShapes.toWorld(level, hit) : hit;
    }

    /**
     * 世界の箱に、どれかの構造物の箱が掛かっているか。ブロックは読まない。
     *
     * <p>地形の高さで問い合わせを省いている所（「最も高い非空セクションより上には何も無い」）のための問い。
     * 構造物は地形より上の空にいるので、その省き方では見落とされる。
     */
    public static boolean anyShip(Level level, AABB box) {
        return SABLE && com.ashvehicles.compat.sable.ShipShapes.any(level, box);
    }

    /** {@code level.noCollision} に、構造物のブロックも数えた版。 */
    public static boolean noCollision(Level level, @Nullable Entity entity, AABB box) {
        if (!level.noCollision(entity, box)) {
            return false;
        }

        return !SABLE || !com.ashvehicles.compat.sable.ShipShapes.collides(level, box);
    }

    /**
     * {@code level.getBlockCollisions} に、構造物のブロックを世界の座標で足した版。
     *
     * <p>構造物のブロックは世界の軸に沿った箱として返る（{@code VoxelShape} は回せない）。構造物が水平に
     * 回っていても上面の高さは正確で、縁が少し太る。傾いた構造物では上面が段になる。
     */
    public static Iterable<VoxelShape> blockCollisions(Level level, @Nullable Entity entity, AABB box) {
        Iterable<VoxelShape> world = level.getBlockCollisions(entity, box);

        if (!SABLE) {
            return world;
        }

        List<VoxelShape> ships = com.ashvehicles.compat.sable.ShipShapes.collisions(level, box);

        return ships.isEmpty() ? world : Iterables.concat(world, ships);
    }

    /**
     * 世界のそのマスに立っているブロック。地形に何も無ければ構造物のブロックを答える。どちらにも無ければ
     * null（空気）。
     *
     * @return ブロックと、それが<em>本当にある場所</em>。地形なら {@code pos} そのもの、構造物なら plot の座標
     */
    @Nullable
    public static Found blockAt(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);

        if (!state.isAir()) {
            return new Found(pos.immutable(), state);
        }

        return SABLE ? com.ashvehicles.compat.sable.ShipShapes.blockAt(level, pos) : null;
    }

    /** 世界のそのマスのブロック。地形が空気なら構造物のブロック。どちらも無ければ空気。 */
    public static BlockState stateAt(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);

        if (!state.isAir() || !SABLE) {
            return state;
        }

        Found ship = com.ashvehicles.compat.sable.ShipShapes.blockAt(level, pos);

        return ship == null ? state : ship.state();
    }

    /** 見つかったブロックと、それが本当にある場所。 */
    public record Found(BlockPos pos, BlockState state) {
    }
}
