package com.ashvehicles.entity;

import javax.annotation.Nullable;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * 地面に据えて動かない砲架（定義の {@code "type": "emplacement"}）。牽引砲と据え置きの機関砲。
 *
 * <p>接地・当たり判定・被弾・砲塔は地上車両のまま使い、エンジンを持たない砲架だけで違う所をここで
 * 上書きする。人が車外から操作するかどうかは別の話で、{@code hull.crewed} が決める。
 *
 * <p>航空機に鎖でつながれていれば吊って運べる（{@link TowChain}）。吊られている間は機体の搭乗者で、
 * 位置は鎖の下で振れる1点から決まる。
 */
public class EmplacementEntity extends GroundVehicleEntity {
    /** 鎖を掛ける点の高さ。箱の高さに対する比で、模型の天辺より少し下。 */
    private static final double LUG_HEIGHT = 0.85;

    @Nullable
    private SlingSwing swing;

    // 登録の工場は EntityType<GroundVehicleEntity> を渡してくるので、受ける型は親と同じにする。
    public EmplacementEntity(EntityType<? extends GroundVehicleEntity> type, Level level) {
        super(type, level);
    }

    @Override
    protected boolean hasExhaust() {
        return false;
    }

    private double lugHeight() {
        return this.getBbHeight() * LUG_HEIGHT;
    }

    /** 鎖を掛けている点。 */
    Vec3 lug(float partialTick) {
        return this.getPosition(partialTick).add(0.0, this.lugHeight(), 0.0);
    }

    /** 吊られている間の、足元が居るべき場所。読み込み直後でもその時の位置から始まる。 */
    Vec3 hangingFoot() {
        return this.swing().point().subtract(0.0, this.lugHeight(), 0.0);
    }

    /** 吊られたまま地面に支えられているか。 */
    boolean restsOnGround() {
        return this.swing != null && this.swing.grounded();
    }

    private SlingSwing swing() {
        if (this.swing == null) {
            this.swing = new SlingSwing(this.lug(1.0F));
        }

        return this.swing;
    }

    /**
     * 吊られた物は機体と一緒に傾かない。一点で下がっている物は鉛直に落ち着くし、ヘリのバンクで砲ごと傾けば
     * 鎖の先に貼り付いて見える。ヨーも機体に付き合わない。
     */
    @Override
    protected void matchCarrier(VehicleEntityBase carrier) {
        if (carrier.getTowed() != this) {
            super.matchCarrier(carrier);

            return;
        }

        this.levelHull();
        this.swing().step(TowChain.hook(carrier, 1.0F), TowChain.LENGTH, this::floorUnder);
    }

    private double floorUnder(Vec3 lug) {
        double foot = lug.y - this.lugHeight();
        double ground = this.groundUnder(new Vec3(lug.x, foot, lug.z), foot);

        return Double.isNaN(ground) ? Double.NaN : ground + this.lugHeight();
    }

    @Override
    public void removeVehicle() {
        super.removeVehicle();
        this.swing = null;
    }
}
