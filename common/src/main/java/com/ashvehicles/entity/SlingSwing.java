package com.ashvehicles.entity;

import java.util.function.ToDoubleFunction;

import net.minecraft.world.phys.Vec3;

/**
 * 鎖で吊られた物の振れ。鎖の下端の1点だけを解く。
 *
 * <p>位置と1tick前の位置を持つ形（Verlet）で、落として、鎖の長さの球の内側へ戻す。球へ戻した分がそのまま次の
 * tick の速度になるので、鎖の張力を式に書かなくても振り子になる。機体が動けば遅れて付いていき、止まれば振れ
 * ながら真下へ戻り、機体が降りれば鎖は弛む。
 *
 * <p>吊り荷の位置は運んでいる側が搭乗者として毎tick決める（{@link AircraftEntity#positionRider}）ので、
 * サーバーと各クライアントがそれぞれ自分の見ている機体からこれを解く。パケットは無く、遅れも無い。少し違う振れ方を
 * することはあるが、鎖の長さの球の中でしか違わない。
 */
final class SlingSwing {
    /** 実寸の重力（ブロック/tick²）。8 ブロックの鎖で周期およそ 5.7 秒。 */
    private static final double GRAVITY = 0.02453;
    /** 機体に対する振れの減衰。振り子の周期より数倍長く揺れ続けない程度。 */
    private static final double SWING_DAMPING = 0.015;
    /** 空気の抵抗（速さ²に比例）。ヘリの巡航 2.5 ブロック/tick で鎖が 30 度ほど後ろへ流れる。 */
    private static final double AIR_DRAG = 0.0023;
    /** 地面に触れている間、1tick に残る水平の速さ。 */
    private static final double GROUND_GRIP = 0.5;
    /** これより速く動いたことになる tick は、テレポートか読み込み直後。勢いを持ち越さない。 */
    private static final double TELEPORT = 8.0;

    private Vec3 point;
    private Vec3 last;
    private Vec3 hook;
    private boolean grounded;

    SlingSwing(Vec3 point) {
        this.point = point;
        this.last = point;
    }

    /** 鎖の下端の今の位置。 */
    Vec3 point() {
        return this.point;
    }

    /** この tick に地面が下端を支えたか。 */
    boolean grounded() {
        return this.grounded;
    }

    /**
     * 1tick 進める。
     *
     * @param floor その水平位置で下端が下りられる一番低い高さ。何も無ければ NaN
     */
    void step(Vec3 hookNow, double length, ToDoubleFunction<Vec3> floor) {
        Vec3 hookMove = this.hook == null ? Vec3.ZERO : hookNow.subtract(this.hook);
        Vec3 velocity = this.point.subtract(this.last);
        double speed = velocity.length();

        this.hook = hookNow;
        // 機体に対する動きだけを減らす。絶対の速さを減らすと、巡航する機体の下で荷が後ろへ流れ続ける。
        velocity = velocity.add(hookMove.subtract(velocity).scale(SWING_DAMPING))
                .scale(1.0 - Math.min(AIR_DRAG * speed, 0.5))
                .add(0.0, -GRAVITY, 0.0);

        Vec3 next = this.point.add(velocity);
        Vec3 span = next.subtract(hookNow);
        double stretched = span.length();

        if (stretched > length) {
            next = hookNow.add(span.scale(length / stretched));
        }

        double ground = floor.applyAsDouble(next);

        this.grounded = !Double.isNaN(ground) && next.y <= ground;

        if (this.grounded) {
            next = new Vec3(next.x, ground, next.z);
        }

        Vec3 moved = next.subtract(this.point);

        if (moved.length() > TELEPORT) {
            moved = Vec3.ZERO;
        } else if (this.grounded) {
            moved = new Vec3(moved.x * GROUND_GRIP, 0.0, moved.z * GROUND_GRIP);
        }

        this.point = next;
        this.last = next.subtract(moved);
    }
}
