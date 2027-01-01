package com.ashvehicles.entity;

import com.ashvehicles.vehicle.CarrierLayout;
import com.ashvehicles.vehicle.CarrierLayout.Line;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;

/**
 * 空母のカタパルトと制動索。機体を動かしている側が、飛行モデルの後・移動の前に甲板相対の速度を上書きする
 * （艦の移動は運搬が足すので、ここの速度は甲板に対する物でよい）。位置は {@link CarrierLayout}。
 *
 * <p>カタパルト: 前輪がシャトルに触れたら、スロットルによらず掴んで線の向きへ揃える。全開かアフターバーナーを
 * 保つと射出（ブラスト・ディフレクターはスロットル半分から起きる）。放すのは {@link #release}。
 *
 * <p>制動索: 脚を出して接地し、スロットル半分未満でフックが索を<em>跨いだ</em>時だけ掛かる。4本とも
 * 越えて接地するか全開のままなら、掛からずに抜ける（着艦復行）。
 */
final class CarrierDeck {
    private static final double CAT_ACCELERATION = 0.07;
    /** 射出の到達速度（ブロック/tick）。2.5 = 180 km/h。 */
    private static final double CAT_SPEED = 2.5;
    /** 全開を保ってから放すまで。ディフレクターが起き切る長さ。 */
    private static final int CAT_DELAY = 40;
    /** シャトルが前輪を自分の上へ寄せる割合（毎tick）。 */
    private static final double CAT_CENTRING = 0.2;
    /** 掴んだ機体を線の向きへ回す速さ（度/tick）。45 度でも射出までに揃う。 */
    private static final float CAT_TURN = 1.5F;
    private static final double WIRE_DECELERATION = 0.06;
    /** 索が伸び切るまでの距離。速い機体ほど強く引いて、ここまでに止める。 */
    private static final double WIRE_RUNOUT = 95.0;

    private enum Mode { NONE, HOLD, CATAPULT, WIRE }

    private Mode mode = Mode.NONE;
    private Line catapult = CarrierLayout.CATAPULTS[0];
    private double speed;
    private double pull;
    private int held;
    /** 放したシャトルから前輪が離れるまで掴み直さない。 */
    private boolean released;

    void release() {
        if (this.mode == Mode.HOLD) {
            this.mode = Mode.NONE;
            this.released = true;
        }
    }

    /** この tick の速度。カタパルトも索も掛かっていなければ {@code motion} のまま。 */
    Vec3 apply(AircraftEntity aircraft, Vec3 motion) {
        if (aircraft.isWrecked() || aircraft.isRotorcraft() || !aircraft.onGround() || !aircraft.isGearDown()) {
            this.mode = Mode.NONE;
            return motion;
        }

        GroundVehicleEntity ship = carrierAround(aircraft);
        Vec3 at = ship == null ? Vec3.ZERO : ship.toDeck(aircraft.position());

        if (ship == null || Math.abs(at.y - CarrierLayout.DECK - 0.5) > 2.0) {
            this.mode = Mode.NONE;
            return motion;
        }

        Vec3 nose = ship.toDeck(ship.position().add(aircraft.getNoseVector())).multiply(1.0, 0.0, 1.0).normalize();
        Vec3 wheel = at.add(nose.scale(aircraft.getNoseWheel()));
        float throttle = aircraft.getThrottle();

        if (this.mode == Mode.NONE) {
            int cat = motion.horizontalDistance() < 0.6
                    ? CarrierLayout.shuttleAt(wheel.x, wheel.z, nose.x, nose.z) : -1;
            this.released &= cat >= 0;

            if (cat >= 0 && !this.released) {
                this.mode = Mode.HOLD;
                this.catapult = CarrierLayout.CATAPULTS[cat];
                this.held = 0;

                if (aircraft.getControllingPassenger() instanceof Player player) {
                    player.displayClientMessage(Component.translatable("message.ashvehicles.catapult_hold",
                            Component.keybind("key.ashvehicles.toggle_ramp")), true);
                }
            } else if (throttle < 0.5F && this.catchesWire(ship, at, nose, motion)) {
                this.mode = Mode.WIRE;
                this.speed = motion.horizontalDistance();
                this.pull = Math.max(WIRE_DECELERATION, this.speed * this.speed / (2.0 * WIRE_RUNOUT));
            }
        }

        switch (this.mode) {
            case HOLD -> {
                this.held = throttle >= 0.99F || aircraft.isAfterburning() ? this.held + 1 : 0;

                if (this.held >= CAT_DELAY) {
                    this.mode = Mode.CATAPULT;
                    this.speed = 0.0;
                }

                return this.alongCatapult(aircraft, ship, wheel, nose,
                        -this.catapult.along(wheel.x, wheel.z) * CAT_CENTRING, motion.y);
            }
            case CATAPULT -> {
                if (this.catapult.along(wheel.x, wheel.z) > this.catapult.length()
                        || throttle < 0.5F) {
                    this.mode = Mode.NONE;
                    return motion;
                }

                // 自力がもう速ければ、それを削らない。
                double target = Math.max(aircraft.getLandingSpeed() * 1.2, CAT_SPEED);
                double own = motion.dot(ship.deckVector(this.catapult.dirX(), this.catapult.dirZ()));
                this.speed = Math.max(Math.min(this.speed + CAT_ACCELERATION, target), own);
                return this.alongCatapult(aircraft, ship, wheel, nose, this.speed, motion.y);
            }
            case WIRE -> {
                this.speed = Math.max(this.speed - this.pull, 0.0);

                if (this.speed == 0.0) {
                    this.mode = Mode.NONE;
                }

                Vec3 across = new Vec3(motion.x, 0.0, motion.z).normalize().scale(this.speed);
                return new Vec3(across.x, motion.y, across.z);
            }
            default -> {
                return motion;
            }
        }
    }

    /** 線に沿った速度に、前輪を線の真上へ寄せる分を足した物。機首も線の向きへ回す。 */
    private Vec3 alongCatapult(AircraftEntity aircraft, GroundVehicleEntity ship, Vec3 wheel, Vec3 nose, double speed,
            double rise) {
        double x = this.catapult.dirX();
        double z = this.catapult.dirZ();
        double centring = -this.catapult.across(wheel.x, wheel.z) * CAT_CENTRING;
        // 右舷（+x）へ回るのが Minecraft の方位の正。
        float off = (float) Math.toDegrees(Math.atan2(nose.z * x - nose.x * z, nose.x * x + nose.z * z));

        aircraft.turnWithDeck(Mth.clamp(off, -CAT_TURN, CAT_TURN));

        return ship.deckVector(x * speed + z * centring, z * speed - x * centring).add(0.0, rise, 0.0);
    }

    private boolean catchesWire(GroundVehicleEntity ship, Vec3 at, Vec3 nose, Vec3 motion) {
        Line landing = CarrierLayout.LANDING;
        double hookX = at.x - nose.x * CarrierLayout.HOOK_BEHIND;
        double hookZ = at.z - nose.z * CarrierLayout.HOOK_BEHIND;
        Vec3 next = ship.toDeck(ship.position().add(motion));

        return nose.x * landing.dirX() + nose.z * landing.dirZ() > 0.85
                && next.x * landing.dirX() + next.z * landing.dirZ() > 0.3
                && CarrierLayout.wireCrossed(hookX, hookZ, hookX + next.x, hookZ + next.z) >= 0;
    }

    /** サーバー: 車両の載っているエレベーターを動かす。載っていなければ何もしない。 */
    static void toggleElevatorUnder(VehicleEntityBase vehicle) {
        GroundVehicleEntity ship = carrierAround(vehicle);
        int index = ship == null ? -1 : ship.elevatorUnder(vehicle);

        if (index >= 0) {
            ship.toggleElevator(index, vehicle.getControllingPassenger());
        }
    }

    @Nullable
    private static GroundVehicleEntity carrierAround(Entity entity) {
        // 艦の素の直方体は中央の 20 ブロックだけなので、艦の全長ぶん広げて探す。
        for (GroundVehicleEntity ship : entity.level().getEntitiesOfClass(GroundVehicleEntity.class,
                entity.getBoundingBox().inflate(180.0, 40.0, 180.0))) {
            if (!ship.isWrecked() && ship.isCarrier() && ship != entity) {
                Vec3 at = ship.toDeck(entity.position());

                if (Math.abs(at.x) < 45.0 && Math.abs(at.z) < 175.0) {
                    return ship;
                }
            }
        }

        return null;
    }
}
