package com.ashvehicles.entity;

import javax.annotation.Nullable;

import com.ashvehicles.weapon.ModuleHit;
import com.ashvehicles.match.Deathmatch;
import com.ashvehicles.particle.Effects;
import com.ashvehicles.registry.ModParticles;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 機体1台の火災と、乗員がそれに対してできること——消火と修理。サーバーのみ。
 *
 * <p><b>火は被弾から起きる。</b> エンジンの箱（{@link VehicleEntityBase#isEngineBox}）への打撃は {@link #ENGINE_RISK}、
 * それ以外の箱は {@link #HULL_RISK} を、打撃の重さ（機体耐久の {@link #RISK_SCALE} で満額）と爆風の倍率で掛けた確率で
 * 火を点ける。航空機はさらにエンジンの健全度が {@code ENGINE_BURNING} を割っている間、当たるたびに確実に燃える。
 * 燃えている間は毎秒 {@link #BURN_PER_SECOND} ずつ耐久を失い、20〜40 秒で自然に消えるか、水に浸かると消える。
 * 焼け死んだ機体の手柄は火を点けた者に付く。
 *
 * <p><b>消火と修理は1つのキー。</b> 燃えていれば消火（{@link #EXTINGUISH_TICKS}）、燃えていなければ修理
 * （{@link VehicleEntityBase#repairTicks}）。修理は止まっている間だけ進み、動けば中断する。終われば耐久とエンジンが
 * 満ちる。もう一度押すと取り消す。消火器の本数は機体が決める（{@link VehicleEntityBase#extinguishers}、-1 は無制限）
 * で、修理で詰め直す。
 *
 * <p>状態のうちクライアントに要る物——燃えているか、作業の残り tick——は機体の同期値に置き、ここは持たない。
 * 火の位置は機体の座標系で持つので、走っても旋回しても火は同じパネルから出る。
 */
public final class DamageControl {
    /** 消火に掛かる時間（tick）。 */
    public static final int EXTINGUISH_TICKS = 100;

    /** 燃えている間に1秒で失う耐久（機体耐久に対する割合）。 */
    static final float BURN_PER_SECOND = 0.02F;

    /** 火が自然に消えるまで（tick）。この間で無作為。 */
    private static final int BURN_MIN = 400;
    private static final int BURN_MAX = 800;

    /** エンジンの箱に当たった打撃が火を点ける確率（満額の打撃のとき）。 */
    private static final float ENGINE_RISK = 0.25F;

    /** それ以外の箱。燃料タンクと配線が詰まっている場所は機体中にある。 */
    private static final float HULL_RISK = 0.04F;

    /** 爆発・炸裂の打撃に掛ける倍率。 */
    private static final float BLAST_RISK = 1.5F;

    /** これだけ（機体耐久に対する割合）の打撃で確率が満額になる。軽い打撃は下限 {@link #MIN_WEIGHT} まで薄まる。 */
    private static final float RISK_SCALE = 0.08F;
    private static final float MIN_WEIGHT = 0.25F;

    /** 耐久を削る間隔（tick）。 */
    private static final int BURN_EVERY = 10;

    /** AI が火に気付いて消火を始めるまで（tick）。 */
    private static final int BOT_REACTION = 30;

    private final VehicleEntityBase machine;

    /** 火が自然に消えるまでの残り（tick）。0 なら燃えていない。 */
    private int fireLeft;

    /** 燃え始めてからの tick。 */
    private int fireAge;

    /** 火の位置。機体の座標系（原点から、姿勢を外した向き）。 */
    private final Vector3f fireAt = new Vector3f();

    /** 火を点けた者。焼け死んだ機体の手柄はここへ付く。 */
    @Nullable
    private Entity igniter;

    /** 使った消火器の数。修理で0に戻る。 */
    private int bottlesUsed;

    DamageControl(VehicleEntityBase machine) {
        this.machine = machine;
    }

    /** 作業の種類。同期値の残り tick と火の有無から決まる（{@link VehicleEntityBase#getDamageControlKind}）。 */
    public enum Kind {
        NONE,
        EXTINGUISH,
        REPAIR
    }

    // ------------------------------------------------------------------
    // 発火
    // ------------------------------------------------------------------

    /**
     * 打撃が通った後。火を点けるかを決める。
     *
     * @param part 当たった箱。爆風のように箱を通らない打撃は null
     */
    void onHit(DamageSource source, float amount, @Nullable VehiclePart part) {
        if (this.machine.isBurning() || amount <= 0.0F) {
            return;
        }

        boolean engine = part != null && this.machine.isEngineBox(part);

        // エンジンが既に燃える所まで傷んでいる航空機は、当たるたびに燃える。
        if (this.machine.engineAblaze()) {
            this.ignite(source, part != null && engine ? part : null);

            return;
        }

        float risk = engine ? ENGINE_RISK : HULL_RISK;

        if (source.is(DamageTypeTags.IS_EXPLOSION)) {
            risk *= BLAST_RISK;
        }

        float weight = Mth.clamp(amount / Math.max(1.0F, this.machine.getMaxHealth() * RISK_SCALE), MIN_WEIGHT, 1.0F);

        if (this.machine.getRandom().nextFloat() < risk * weight) {
            this.ignite(source, part);
        }
    }

    /**
     * 火を点ける。
     *
     * @param part 燃える箱。null ならエンジンの在る辺り
     */
    void ignite(DamageSource source, @Nullable VehiclePart part) {
        if (this.machine.isWrecked() || this.machine.isBurning()) {
            return;
        }

        Vec3 at = part != null ? part.getBoundingBox().getCenter() : this.engineBay();
        Vector3f local = new Vector3f((float) (at.x - this.machine.getX()), (float) (at.y - this.machine.getY()),
                (float) (at.z - this.machine.getZ()));

        new Quaternionf(this.machine.getAttitude()).conjugate().transform(local);
        this.fireAt.set(local);
        this.fireLeft = BURN_MIN + this.machine.getRandom().nextInt(BURN_MAX - BURN_MIN + 1);
        this.fireAge = 0;
        this.igniter = Deathmatch.attackerOf(source);
        this.machine.setBurning(true);
        // 修理の途中で燃えたら、修理は終わり。
        this.machine.setDamageControlTicks(0);
        this.machine.level().playSound(null, at.x, at.y, at.z, SoundEvents.FIRECHARGE_USE, SoundSource.NEUTRAL,
                2.0F, 0.7F + this.machine.getRandom().nextFloat() * 0.2F);
    }

    /** エンジンの箱の中心の平均。エンジンと読める箱が無ければ機体の中心。 */
    Vec3 engineBay() {
        double x = 0.0;
        double y = 0.0;
        double z = 0.0;
        int count = 0;

        for (VehiclePart part : this.machine.getParts()) {
            if (!part.isPylon() && this.machine.isEngineBox(part)) {
                Vec3 centre = part.getBoundingBox().getCenter();
                x += centre.x;
                y += centre.y;
                z += centre.z;
                count++;
            }
        }

        return count == 0 ? this.machine.getBoundingBox().getCenter() : new Vec3(x / count, y / count, z / count);
    }

    /** 火の今の位置（ワールド）。 */
    private Vec3 firePoint() {
        Vector3f world = new Quaternionf(this.machine.getAttitude()).transform(new Vector3f(this.fireAt));

        return this.machine.position().add(world.x, world.y, world.z);
    }

    // ------------------------------------------------------------------
    // 毎 tick
    // ------------------------------------------------------------------

    void tick(ServerLevel level) {
        if (this.machine.isBurning()) {
            this.burn(level);
        }

        int work = this.machine.getDamageControlTicks();

        // AI の乗員は動けなくなったら直す。
        if (work <= 0 && this.machine.isBot() && !this.machine.isBurning()
                && this.machine instanceof GroundVehicleEntity ground && ground.isStationary()
                && ground.isBroken(ModuleHit.ENGINE | ModuleHit.TRACK | ModuleHit.GUN | ModuleHit.TURRET)) {
            this.machine.setDamageControlTicks(this.machine.repairTicks());
        }

        if (work <= 0) {
            return;
        }

        boolean extinguishing = this.machine.isBurning();

        // 修理は止まっている間だけ。直す物が無くなっても終わる（誰かが外から直した場合）。
        if (!extinguishing && (!this.machine.isStationary() || !this.machine.needsRepair())) {
            this.machine.setDamageControlTicks(0);
            this.tell(Component.translatable("message.ashvehicles.repair_interrupted"));

            return;
        }

        work--;
        this.machine.setDamageControlTicks(work);

        if (work > 0) {
            if (!extinguishing && work % 40 == 0) {
                Vec3 at = this.machine.getBoundingBox().getCenter();
                level.playSound(null, at.x, at.y, at.z, SoundEvents.ANVIL_USE, SoundSource.NEUTRAL, 0.4F,
                        1.4F + this.machine.getRandom().nextFloat() * 0.3F);
            }

            return;
        }

        if (extinguishing) {
            if (this.machine.extinguishers() >= 0) {
                this.bottlesUsed++;
            }

            this.putOut(level, true);
            this.tell(Component.translatable("message.ashvehicles.fire_out"));
        } else {
            this.machine.setHealth(this.machine.getMaxHealth());
            this.machine.repaired();
            this.bottlesUsed = 0;
            Vec3 at = this.machine.getBoundingBox().getCenter();
            level.playSound(null, at.x, at.y, at.z, SoundEvents.SMITHING_TABLE_USE, SoundSource.NEUTRAL, 1.0F, 1.0F);
            this.tell(Component.translatable("message.ashvehicles.repaired"));
        }
    }

    private void burn(ServerLevel level) {
        Vec3 at = this.firePoint();
        BlockPos block = BlockPos.containing(at);

        // 水に浸かった火は消える。ロードされていない場所の水は訊かない（訊けば地形を作らせる）。
        if (level.hasChunkAt(block) && level.getFluidState(block).is(FluidTags.WATER)) {
            this.putOut(level, true);

            return;
        }

        this.fireAge++;

        if (--this.fireLeft <= 0) {
            this.putOut(level, false);

            return;
        }

        // AI の乗員は火に気付けば消す。
        if (this.machine.isBot() && this.fireAge >= BOT_REACTION && this.machine.getDamageControlTicks() <= 0
                && this.hasBottle()) {
            this.machine.setDamageControlTicks(EXTINGUISH_TICKS);
        }

        if (this.fireAge % BURN_EVERY == 0) {
            if (this.igniter != null && this.igniter.isRemoved()) {
                this.igniter = null;
            }

            DamageSource source = this.machine.damageSources().source(DamageTypes.ON_FIRE, this.igniter);

            this.machine.burn(this.machine.getMaxHealth() * BURN_PER_SECOND * BURN_EVERY / 20.0F, source);

            if (this.machine.isWrecked()) {
                return;
            }
        }

        double reach = Math.max(this.machine.getBbWidth(), 1.0F);
        float size = (float) Mth.clamp(reach * 0.15, 0.6, 1.4);

        if (this.fireAge % 2 == 0) {
            Effects.send(level, at, ModParticles.FIRE.get().of(FLAME, size), 2, reach * 0.06, 0.03);
            Effects.send(level, at.add(0.0, 0.4, 0.0), ModParticles.BLAST_SMOKE.get().of(SMOKE, size * 1.6F), 1,
                    reach * 0.05, 0.04);
        }

        // 速く動いている機体は後ろへ煙を引く。
        Vec3 velocity = this.machine.getVelocity();

        if (velocity.lengthSqr() > 0.25 && this.fireAge % 2 == 1) {
            Effects.aimed(level, at.subtract(velocity), ModParticles.CONTRAIL.get().of(SMOKE, size * 1.4F),
                    velocity.scale(0.25));
        }

        if (this.fireAge % 30 == 0) {
            level.playSound(null, at.x, at.y, at.z, SoundEvents.FIRE_AMBIENT, SoundSource.NEUTRAL, 2.0F,
                    0.6F + this.machine.getRandom().nextFloat() * 0.3F);
        }
    }

    /** 火を消す。 */
    void putOut(ServerLevel level, boolean hiss) {
        if (!this.machine.isBurning()) {
            return;
        }

        Vec3 at = this.firePoint();

        this.fireLeft = 0;
        this.fireAge = 0;
        this.igniter = null;
        this.machine.setBurning(false);
        this.machine.setDamageControlTicks(0);

        if (hiss) {
            level.playSound(null, at.x, at.y, at.z, SoundEvents.FIRE_EXTINGUISH, SoundSource.NEUTRAL, 1.5F, 1.0F);
            Effects.send(level, at, ModParticles.BLAST_SMOKE.get().of(STEAM, 1.2F), 4, 0.6, 0.05);
        }
    }

    /** 残骸になった。火も作業も残骸の演出に引き継ぐ。 */
    void clear() {
        this.fireLeft = 0;
        this.fireAge = 0;
        this.igniter = null;
        this.machine.setBurning(false);
        this.machine.setDamageControlTicks(0);
    }

    // ------------------------------------------------------------------
    // 乗員の要求
    // ------------------------------------------------------------------

    /**
     * 乗員がダメージコントロールのキーを押した。作業中なら取り消し、燃えていれば消火、傷んでいて止まっていれば修理。
     */
    void request(Player player) {
        if (this.machine.isWrecked()) {
            return;
        }

        if (this.machine.getDamageControlTicks() > 0) {
            this.machine.setDamageControlTicks(0);
            player.displayClientMessage(Component.translatable("message.ashvehicles.damage_control_cancelled"), true);

            return;
        }

        if (this.machine.isBurning()) {
            if (!this.hasBottle()) {
                player.displayClientMessage(Component.translatable("message.ashvehicles.no_extinguisher"), true);

                return;
            }

            this.machine.setDamageControlTicks(EXTINGUISH_TICKS);
            player.displayClientMessage(Component.translatable("message.ashvehicles.extinguishing"), true);

            return;
        }

        if (!this.machine.needsRepair()) {
            player.displayClientMessage(Component.translatable("message.ashvehicles.no_damage"), true);

            return;
        }

        if (!this.machine.isStationary() || !this.machine.canStartRepair()) {
            player.displayClientMessage(Component.translatable("message.ashvehicles.stop_to_repair"), true);

            return;
        }

        this.machine.setDamageControlTicks(this.machine.repairTicks());
        player.displayClientMessage(Component.translatable("message.ashvehicles.repairing"), true);
    }

    private boolean hasBottle() {
        int bottles = this.machine.extinguishers();

        return bottles < 0 || this.bottlesUsed < bottles;
    }

    /** 乗っている全員の画面の下に1行。 */
    private void tell(Component line) {
        for (Entity passenger : this.machine.getPassengers()) {
            if (passenger instanceof Player player) {
                player.displayClientMessage(line, true);
            }
        }
    }

    // ------------------------------------------------------------------
    // 保存
    // ------------------------------------------------------------------

    void save(CompoundTag tag) {
        tag.putInt("FireTicks", this.machine.isBurning() ? Math.max(this.fireLeft, 1) : 0);
        tag.putFloat("FireX", this.fireAt.x);
        tag.putFloat("FireY", this.fireAt.y);
        tag.putFloat("FireZ", this.fireAt.z);
        tag.putInt("ExtinguishersUsed", this.bottlesUsed);
    }

    void load(CompoundTag tag) {
        this.fireLeft = tag.getInt("FireTicks");
        this.fireAt.set(tag.getFloat("FireX"), tag.getFloat("FireY"), tag.getFloat("FireZ"));
        this.bottlesUsed = tag.getInt("ExtinguishersUsed");
        this.machine.setBurning(this.fireLeft > 0 && !this.machine.isWrecked());
    }

    private static final int FLAME = 0xC24A14;
    private static final int SMOKE = 0x1A1816;
    private static final int STEAM = 0xC8C8C8;
}
