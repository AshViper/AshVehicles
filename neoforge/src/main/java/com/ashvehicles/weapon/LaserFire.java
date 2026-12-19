package com.ashvehicles.weapon;

import java.util.function.Predicate;

import javax.annotation.Nullable;

import com.ashvehicles.entity.Hitboxes;
import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.entity.VehiclePart;
import com.ashvehicles.entity.VehicleProjectile;
import com.ashvehicles.network.HitReportPayload;
import com.ashvehicles.network.LaserBeamPayload;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * 光線兵装の1発（1パルス、あるいは照射の1tick）。サーバー側だけで走る。
 *
 * <p><b>弾を作らない。</b>光は撃った tick に着く。砲口から線を1本引き、最初に触れた物——ブロック、機体の箱、
 * 生き物——に威力を渡し、見える者全員へ線の両端を送って終わる（{@link LaserBeamPayload}）。弾道も抗力も
 * 見越しも無く、曳光弾の代わりに光線そのものが描かれる。
 *
 * <p><b>ブロックはロード済みの物にしか訊かない。</b>TLS の線は 6 km あり、{@code level.clip} で引けば
 * 線の下の chunk を tick スレッドで生成させる（[[weapons-never-load-chunks]]）。chunk が今そこに無い区間は
 * 空気として素通しにする——[[late-world-is-air-for-aircraft]] と同じ扱い。
 *
 * <p><b>機体は箱で、生き物は近くだけで探す。</b>機体は {@link Hitboxes#pick} が箱の一覧から線分に当てるので、
 * 線の長さに関係なく安い。生き物を探す箱の問い合わせは箱の大きさで払う（[[entity-queries-cost-box-size]]）ので、
 * {@link #CREATURE_REACH} までを {@link #STEP} 刻みで歩くだけにする。ロックしている相手だけはどこにいても
 * 直に試す。
 */
public final class LaserFire {
    /** 生き物を探す区間の長さ（ブロック）。 */
    private static final double STEP = 48.0;
    /** 生き物を探す距離（ブロック）。その先で当たるのは機体とロックした相手だけ。 */
    private static final double CREATURE_REACH = 384.0;
    /** 当たりの余裕（ブロック）。弾と同じ値。 */
    private static final double MARGIN = 0.3;
    /** ロックした相手の中心を、線がこれだけ越えてから終わる（ブロック）。中心が箱の隙間でも抜けて当たるように。 */
    private static final double PAST_TARGET = 6.0;
    /** 光線が見えるのは、どちらかの端からこの距離（ブロック）まで。 */
    private static final double VIEW = 3072.0;
    /** 射程を書かなかった光線の射程（ブロック）。 */
    private static final double DEFAULT_RANGE = 2000.0;
    /** 機体への命中音を鳴らす間隔（tick）。照射は毎tick当たるので、毎回鳴らすと音の枠が埋まる。 */
    private static final int IMPACT_SOUND_TICKS = 4;

    private LaserFire() {
    }

    /**
     * 光線が出ていく向き。ロックしている相手が射程の中にいればその中心へ、いなければ {@code bore}。
     *
     * <p>引き金の前に味方を確かめる {@code HoldFire} も同じ線を訊く——後ろの敵へ照射する TLS が、前にいる
     * 僚機のせいで黙ってはいけない。
     */
    public static Vec3 aim(WeaponDefinition weapon, Vec3 muzzle, Vec3 bore, @Nullable Entity target) {
        if (target == null || !target.isAlive()) {
            return bore;
        }

        Vec3 gap = centre(target).subtract(muzzle);
        double distance = gap.length();

        return distance < 1.0E-3 || distance > range(weapon) ? bore : gap.scale(1.0 / distance);
    }

    /**
     * 1発を撃つ。
     *
     * @param shooter 撃った機体。自分の箱には当たらない
     * @param crew 引き金を引いた者。いなければ（AI）機体が撃った者になる
     * @param local 砲口の機体座標。クライアントが光線の根元を機体に貼り付けて描くのに使う
     * @param muzzle 砲口のワールド座標
     * @param direction 出ていく向き。{@link #aim} の答え
     * @param target ロックしている相手。いなければ null
     */
    public static void fire(ServerLevel level, VehicleEntityBase shooter, @Nullable LivingEntity crew,
            ResourceLocation weaponId, WeaponDefinition weapon, Vec3 local, Vec3 muzzle, Vec3 direction,
            @Nullable Entity target) {
        double reach = range(weapon);
        Entity aimed = target != null && target.isAlive()
                && centre(target).distanceTo(muzzle) <= reach ? target : null;
        double length = aimed != null ? centre(aimed).distanceTo(muzzle) + PAST_TARGET : reach;
        Vec3 end = muzzle.add(direction.scale(length));

        BlockHitResult wall = clipBlocks(level, muzzle, end, shooter);

        if (wall != null) {
            end = wall.getLocation();
        }

        Predicate<Entity> may = entity -> mayHit(shooter, entity);
        EntityHitResult struck = Hitboxes.pick(level, shooter, muzzle, end, MARGIN, may);
        double nearest = struck == null ? Double.MAX_VALUE : muzzle.distanceToSqr(struck.getLocation());
        EntityHitResult creature = creature(level, shooter, muzzle, end, may);

        if (creature != null && muzzle.distanceToSqr(creature.getLocation()) < nearest) {
            struck = creature;
        }

        // ロックしている相手まで線が通っているのに箱にも何にも触れなかった——中心が翼と胴の隙間だった、あるいは遠すぎて
        // 生き物の探索の外だった——なら、相手そのものに当てる。照射鏡は相手を追っている。
        if (struck == null && wall == null && aimed != null && !(aimed instanceof VehiclePart)) {
            struck = new EntityHitResult(aimed, centre(aimed));
        }

        Entity follow = null;

        if (struck != null) {
            end = struck.getLocation();
            follow = root(struck.getEntity());
            strike(level, shooter, crew, weaponId, weapon, struck, direction);
        }

        show(level, shooter, weapon, local, muzzle, end, follow, struck != null || wall != null);
    }

    /** 光線の届く距離（ブロック）。 */
    public static double range(WeaponDefinition weapon) {
        double range = weapon.projectile().range();

        return range > 0.0 ? range : DEFAULT_RANGE;
    }

    private static Vec3 centre(Entity entity) {
        if (entity instanceof VehicleEntityBase machine) {
            AABB bounds = machine.placedBounds();

            if (bounds != null) {
                return bounds.getCenter();
            }
        }

        return entity.getBoundingBox().getCenter();
    }

    /** 当たった物が属する本体。機体の箱なら機体。クライアントが光線の先をそこへ貼り付ける。 */
    private static Entity root(Entity entity) {
        return entity instanceof VehiclePart part ? part.getParent() : entity;
    }

    /** 撃った機体自身・その乗員・その弾には当たらない。弾の {@code canHitEntity} と同じ線引き。 */
    private static boolean mayHit(VehicleEntityBase shooter, Entity entity) {
        if (entity == shooter || !entity.isAlive() || entity.isSpectator()
                || WeaponMounts.isPartOf(shooter, entity)
                || entity.getRootVehicle() == shooter) {
            return false;
        }

        if (entity instanceof VehicleProjectile shot) {
            return !shot.wasFiredBy(shooter);
        }

        return entity.canBeHitByProjectile();
    }

    /**
     * ロード済みのブロックだけに線を当てる。chunk が今そこに無い区間は空気。
     *
     * <p>{@code Level.clip} と同じ歩き方（{@link BlockGetter#traverseBlocks}）で、ブロックを訊く前に chunk の有無を
     * {@code getChunkNow} で確かめるところだけが違う。チケットの水準ではなく chunk そのもの
     * （[[ticket-level-is-not-chunk-presence]]）。
     */
    @Nullable
    private static BlockHitResult clipBlocks(ServerLevel level, Vec3 from, Vec3 to, Entity shooter) {
        ClipContext context = new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, shooter);

        return BlockGetter.traverseBlocks(from, to, context, (ctx, pos) -> {
            LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);

            if (chunk == null) {
                return null;
            }

            BlockState state = chunk.getBlockState(pos);

            if (state.isAir()) {
                return null;
            }

            VoxelShape shape = ctx.getBlockShape(state, level, pos);

            return level.clipWithInteractionOverride(from, to, pos, shape, state);
        }, ctx -> null);
    }

    /**
     * 機体ではない物（人・モブ・弾）で線に最初に触れる物。砲口から {@link #CREATURE_REACH} までを区切って探す。
     */
    @Nullable
    private static EntityHitResult creature(ServerLevel level, VehicleEntityBase shooter, Vec3 from, Vec3 to,
            Predicate<Entity> may) {
        Vec3 line = to.subtract(from);
        double length = Math.min(line.length(), CREATURE_REACH);

        if (length < 1.0E-3) {
            return null;
        }

        Vec3 unit = line.normalize();

        for (double at = 0.0; at < length; at += STEP) {
            Vec3 a = from.add(unit.scale(at));
            Vec3 b = from.add(unit.scale(Math.min(at + STEP, length)));
            AABB box = new AABB(a, b).inflate(1.0 + MARGIN);
            Entity best = null;
            Vec3 where = null;
            double closest = Double.MAX_VALUE;

            for (Entity entity : level.getEntities(shooter, box,
                    entity -> !(entity instanceof VehiclePart) && !(entity instanceof VehicleEntityBase)
                            && may.test(entity))) {
                Vec3 hit = entity.getBoundingBox().inflate(MARGIN).clip(a, b).orElse(null);

                if (hit != null && a.distanceToSqr(hit) < closest) {
                    closest = a.distanceToSqr(hit);
                    best = entity;
                    where = hit;
                }
            }

            if (best != null) {
                return new EntityHitResult(best, where);
            }
        }

        return null;
    }

    /** 当たった物へ威力を渡し、撃った者へ報告する。装甲の板が厚ければ半分（{@link Penetration}）。 */
    private static void strike(ServerLevel level, VehicleEntityBase shooter, @Nullable LivingEntity crew,
            ResourceLocation weaponId, WeaponDefinition weapon, EntityHitResult hit, Vec3 direction) {
        WeaponDefinition.Projectile round = weapon.projectile();
        Entity struck = hit.getEntity();
        Vec3 at = hit.getLocation();
        float plate = struck instanceof VehiclePart part && part.getParent() instanceof VehicleEntityBase machine
                ? machine.plateAt(part, at, MARGIN) : 0.0F;
        boolean held = !Penetration.pierces(round, plate);
        float damage = round.damage() * (held ? Penetration.HELD : 1.0F);
        boolean standing = !HitReportPayload.isDown(struck);
        DamageSource source = new DamageSource(
                level.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE)
                        .getHolderOrThrow(VehicleProjectile.DAMAGE_TYPE),
                shooter, crew != null ? crew : shooter);

        struck.hurt(source, damage);

        // 生身は焼ける。機体の火災は機体自身の被弾の扱い（DamageControl）に任せる。
        if (struck instanceof LivingEntity living) {
            living.igniteForSeconds(2.0F);
        }

        if (root(struck) instanceof VehicleEntityBase && level.getGameTime() % IMPACT_SOUND_TICKS == 0) {
            level.playSound(null, at.x, at.y, at.z,
                    SoundEvent.createVariableRangeEvent(Impact.soundFor(weaponId)),
                    SoundSource.NEUTRAL, Impact.SOUND_SETUP.packetVolume(), Impact.SOUND_SETUP.pitch());
        }

        HitReportPayload.report(crew, struck, at, direction, damage, false, held,
                standing && HitReportPayload.isDown(struck));
    }

    /** 線を、どちらかの端から {@link #VIEW} 以内にいる者へ送る。 */
    private static void show(ServerLevel level, VehicleEntityBase shooter, WeaponDefinition weapon, Vec3 local,
            Vec3 muzzle, Vec3 end, @Nullable Entity follow, boolean impact) {
        WeaponDefinition.Laser beam = weapon.beam();
        Vec3 offset = follow == null ? end : end.subtract(follow.position());
        LaserBeamPayload payload = new LaserBeamPayload(shooter.getId(), local, muzzle,
                follow == null ? -1 : follow.getId(), offset, weapon.projectile().tracer(), beam.width(),
                beam.linger(), impact);
        double view = VIEW * VIEW;

        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(muzzle) <= view || player.distanceToSqr(end) <= view) {
                PacketDistributor.sendToPlayer(player, payload);
            }
        }
    }
}
