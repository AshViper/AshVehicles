package com.ashvehicles.entity;

import javax.annotation.Nullable;

import com.ashvehicles.sensor.Iff;
import com.ashvehicles.weapon.WeaponDefinition;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 機体の機銃から出る弾1発。
 *
 * <p>速く、真っ直ぐで、短命。砲口で全速度を与えられ、その後は落ちる以外に何もしない。弾がすることはそれが
 * 全部で、必要な残りは {@link VehicleProjectile} にある。
 */
public class BulletEntity extends VehicleProjectile {
    /** 検索の箱に足す、機体の原点から翼端までの長さ。素の当たり判定は翼を含まない。 */
    private static final double WING_REACH = 30.0;

    public BulletEntity(EntityType<? extends BulletEntity> type, Level level) {
        super(type, level);
    }

    /** 弾を誘導する物は無い。重力は他と同じく移動後に適用される。 */
    @Override
    protected void steer() {
    }

    /**
     * 砲弾の近接信管（砲の {@code rounds} の {@code proximity}）。飛んでいる敵味方不明機と敵機にだけ切れる。
     *
     * <p>1tickに45ブロック進むので、端ではなく区間の上で機体に最も近い点を測る。
     */
    @Override
    @Nullable
    protected Vec3 earlyDetonation() {
        ResourceLocation id = this.getAmmunitionId();
        WeaponDefinition.Round round = id == null ? null : this.getWeapon().rounds().get(id);
        float reach = round == null ? 0.0F : round.proximity();

        if (reach <= 0.0F) {
            return null;
        }

        Vec3 from = this.position();
        Vec3 step = this.getDeltaMovement();
        Entity gun = this.firedFrom();
        Vec3 first = null;

        for (AircraftEntity aircraft : this.level().getEntitiesOfClass(AircraftEntity.class,
                new AABB(from, from.add(step)).inflate(reach + WING_REACH))) {
            if (aircraft == gun || aircraft.onGround() || aircraft.isRemoved()
                    || (gun != null && Iff.friendly(gun, aircraft))) {
                continue;
            }

            Vec3 middle = aircraft.position().add(0.0, aircraft.getBbHeight() * 0.5, 0.0);
            double along = Mth.clamp(middle.subtract(from).dot(step) / Math.max(step.lengthSqr(), 1.0E-6), 0.0, 1.0);
            Vec3 nearest = from.add(step.scale(along));

            if (aircraft.distanceToShape(nearest) <= reach
                    && (first == null || nearest.distanceToSqr(from) < first.distanceToSqr(from))) {
                first = nearest;
            }
        }

        return first;
    }

    /**
     * <b>機銃弾にバニラのエンティティ tick は要らない。</b>
     *
     * <p>{@code Entity.baseTick} が数えるのはポータル、流体、火、水しぶき、そして息継ぎで、そのどれもが
     * 弾の箱が覆うブロックを引くところから始まる。0.2ブロックの曳光にはどれも起こらない。捨てるのは
     * 毎tick 3〜10回のブロック・流体読みと、その手前の chunk 参照と、{@code Projectile.tick} が
     * 「まだ撃った本人の中にいるか」を確かめるために撃つ全長53ブロックのエンティティ問い合わせだ。
     *
     * <p>ロケットと爆弾はこれを返さない。あちらは水に落ちれば跳ねるべきだし、寿命も桁違いに長い。
     *
     * <p><b>自機に当たらないという保証は失わない。</b> あれを担保しているのは
     * {@code Projectile.canHitEntity} の {@code leftOwner} ではなく、その手前の
     * {@code WeaponMounts.isPartOf(firedFrom(), target)}——撃った機体そのものと、それに乗っている物と、
     * その箱を全部除く1行——だ。{@link VehicleProjectile#canHitEntity} 参照。
     *
     * <p>失うのは、スカルクセンサーが機銃の発砲を聞くことだけ。毎秒100発で震動を撒く曳光は、そもそも
     * その仕組みが想定している音ではない。着弾の {@code PROJECTILE_LAND} は今まで通り鳴る。
     */
    @Override
    protected boolean usesVanillaTick() {
        return false;
    }
}
