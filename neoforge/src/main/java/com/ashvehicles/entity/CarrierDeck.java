package com.ashvehicles.entity;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * 空母のカタパルトと制動索。機体を動かしている側が、飛行モデルの後・移動の前に甲板相対の速度を上書きする
 * （艦の移動は運搬が足すので、ここの速度は甲板に対する物でよい）。
 *
 * <p>カタパルト: 艦首の2本の上で艦首を向いて静止し、スロットル全開。制動索: 艦尾の着艦区画を脚を出して
 * 艦首向きに走り、スロットル半分未満。全開のままならそのまま抜ける（着艦復行）。
 *
 * <p>shortcut: 位置は CVN-73 の模型の甲板に合わせた決め打ち。空母が2隻目になったら定義ファイルへ移す。
 */
final class CarrierDeck {

    // 艦の座標（定義ファイルと同じ。+z が艦首、+x が左舷）。
    private static final double DECK = 19.2;
    private static final double CAT_X = 7.0;
    private static final double CAT_HALF_WIDTH = 4.0;
    private static final double CAT_FROM = 40.0;
    private static final double CAT_START_END = 100.0;
    private static final double CAT_END = 160.0;
    private static final double CAT_ACCELERATION = 0.07;
    /** 射出の到達速度（ブロック/tick）。2.5 = 180 km/h。 */
    private static final double CAT_SPEED = 2.5;
    /** 全開で掴まえてから放すまで。アフターバーナーを焚けば待たない。 */
    private static final int CAT_DELAY = 20;
    private static final double WIRE_FROM = -140.0;
    private static final double WIRE_TO = -50.0;
    private static final double WIRE_DECELERATION = 0.06;

    private enum Mode { NONE, HOLD, CATAPULT, WIRE }

    private Mode mode = Mode.NONE;
    private double speed;
    private int held;

    /** この tick の速度。カタパルトも索も掛かっていなければ {@code motion} のまま。 */
    Vec3 apply(AircraftEntity aircraft, Vec3 motion) {
        if (aircraft.isWrecked() || aircraft.isRotorcraft() || !aircraft.onGround() || !aircraft.isGearDown()) {
            this.mode = Mode.NONE;
            return motion;
        }

        GroundVehicleEntity ship = carrierUnder(aircraft);

        if (ship == null) {
            this.mode = Mode.NONE;
            return motion;
        }

        float yaw = ship.getYRot() * Mth.DEG_TO_RAD;
        Vec3 bow = new Vec3(-Mth.sin(yaw), 0.0, Mth.cos(yaw));
        Vec3 port = new Vec3(bow.z, 0.0, -bow.x);
        Vec3 offset = aircraft.position().subtract(ship.position());
        double x = offset.dot(port);
        double z = offset.dot(bow);
        Vec3 nose = aircraft.getNoseVector();
        double aligned = new Vec3(nose.x, 0.0, nose.z).normalize().dot(bow);
        double along = motion.dot(bow);
        float throttle = aircraft.getThrottle();

        if (this.mode == Mode.NONE) {
            if (throttle >= 0.5F && motion.horizontalDistance() < 0.6 && aligned > 0.96
                    && Math.abs(Math.abs(x) - CAT_X) < CAT_HALF_WIDTH && z > CAT_FROM && z < CAT_START_END) {
                this.mode = Mode.HOLD;
                this.held = 0;
            } else if (throttle < 0.5F && along > 0.3 && aligned > 0.85
                    && Math.abs(x) < 30.0 && z > WIRE_FROM && z < WIRE_TO) {
                this.mode = Mode.WIRE;
                this.speed = motion.horizontalDistance();
            }
        }

        switch (this.mode) {
            case HOLD -> {
                if (throttle < 0.5F) {
                    this.mode = Mode.NONE;
                    return motion;
                }

                this.held = throttle >= 0.99F ? this.held + 1 : 0;

                if (aircraft.isAfterburning() || this.held >= CAT_DELAY) {
                    this.mode = Mode.CATAPULT;
                    this.speed = 0.0;
                }

                return new Vec3(0.0, motion.y, 0.0);
            }
            case CATAPULT -> {
                if (z > CAT_END || throttle < 0.5F) {
                    this.mode = Mode.NONE;
                    return motion;
                }

                // 自力がもう速ければ、それを削らない。
                double target = Math.max(aircraft.getLandingSpeed() * 1.2, CAT_SPEED);
                this.speed = Math.max(Math.min(this.speed + CAT_ACCELERATION, target), along);
                return new Vec3(bow.x * this.speed, motion.y, bow.z * this.speed);
            }
            case WIRE -> {
                this.speed = Math.max(this.speed - WIRE_DECELERATION, 0.0);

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

    private static GroundVehicleEntity carrierUnder(AircraftEntity aircraft) {
        // 艦の素の直方体は中央の 20 ブロックだけなので、艦の全長ぶん広げて探す。
        for (GroundVehicleEntity ship : aircraft.level().getEntitiesOfClass(GroundVehicleEntity.class,
                aircraft.getBoundingBox().inflate(180.0, 40.0, 180.0))) {
            if (!ship.isWrecked() && aircraft.getY() > ship.getY() + DECK - 1.5
                    && aircraft.getY() < ship.getY() + DECK + 2.5
                    && BuiltInRegistries.ENTITY_TYPE.getKey(ship.getType()).getPath().equals("cvn73")) {
                return ship;
            }
        }

        return null;
    }
}
