package com.ashvehicles.client.renderer;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.AircraftEntity;
import com.ashvehicles.entity.GroundVehicleEntity;
import com.ashvehicles.vehicle.CarrierLayout;
import com.ashvehicles.vehicle.CarrierLayout.Line;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import com.ashvehicles.compat.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 空母のカタパルトの蒸気・シャトル・ブラスト・ディフレクターと、制動ワイヤー。見ている側が機体の動きと
 * スロットルから読むだけで、通信はしない。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class CarrierEffects {
    private static final double DECK = CarrierLayout.DECK;
    /** ディフレクターが起き切る／寝切るまでの tick。 */
    private static final float JBD_TICKS = 30.0F;
    /** 機体が出た後もディフレクターを立てておく tick。 */
    private static final int JBD_LINGER = 40;
    /** シャトルが発進位置へ戻る速さ（ブロック/tick）。 */
    private static final double SHUTTLE_RETURN = 0.8;
    private static final int STEAM = 0xEEF2F4;

    private static final Map<Integer, Track> TRACKS = new HashMap<>();
    private static final Map<Integer, Deck> DECKS = new HashMap<>();

    /** 1隻ぶんの可動部。添字はカタパルトの番号。 */
    private static final class Deck {
        final int[] busy = new int[CarrierLayout.CATAPULTS.length];
        final float[] shield = new float[CarrierLayout.CATAPULTS.length];
        final float[] shieldO = new float[CarrierLayout.CATAPULTS.length];
        final double[] shuttle = new double[CarrierLayout.CATAPULTS.length];
        final double[] shuttleO = new double[CarrierLayout.CATAPULTS.length];
    }

    /** ディフレクターの起き具合（0〜1）。 */
    public static float shield(GroundVehicleEntity ship, int index, float partialTick) {
        Deck deck = DECKS.get(ship.getId());

        return deck == null ? 0.0F : Mth.lerp(partialTick, deck.shieldO[index], deck.shield[index]);
    }

    /** シャトルが発進位置から進んだ距離。 */
    public static double shuttle(GroundVehicleEntity ship, int index, float partialTick) {
        Deck deck = DECKS.get(ship.getId());

        return deck == null ? 0.0 : Mth.lerp(partialTick, deck.shuttleO[index], deck.shuttle[index]);
    }

    private static final class Track {
        double speed;
        /** 射出中。甲板の先へ抜けるか止まるまで蒸気を出し続ける。 */
        boolean launching;
        /** 掴まっているカタパルト。-1 は無し。 */
        int catapult = -1;
        /** 掛かっているワイヤー。-1 は無し。 */
        int wire = -1;
        int ship;
        int rest;
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;

        if (level == null) {
            TRACKS.clear();
            DECKS.clear();
            return;
        }

        if (minecraft.isPaused()) {
            return;
        }

        List<GroundVehicleEntity> carriers = carriers(level);
        TRACKS.keySet().removeIf(id -> level.getEntity(id) == null);
        DECKS.keySet().removeIf(id -> level.getEntity(id) == null);

        for (GroundVehicleEntity ship : carriers) {
            Deck deck = DECKS.computeIfAbsent(ship.getId(), id -> new Deck());

            for (int i = 0; i < deck.busy.length; i++) {
                deck.busy[i] = Math.max(deck.busy[i] - 1, 0);
                deck.shieldO[i] = deck.shield[i];
                deck.shield[i] = Mth.approach(deck.shield[i], deck.busy[i] > 0 ? 1.0F : 0.0F, 1.0F / JBD_TICKS);
                deck.shuttleO[i] = deck.shuttle[i];
                deck.shuttle[i] = Math.max(deck.shuttle[i] - SHUTTLE_RETURN, 0.0);
            }
        }

        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof AircraftEntity aircraft && !aircraft.isRotorcraft()) {
                for (GroundVehicleEntity ship : carriers) {
                    follow(level, ship, aircraft);
                }
            }
        }
    }

    private static void follow(ClientLevel level, GroundVehicleEntity ship, AircraftEntity aircraft) {
        Vec3 bow = bow(ship);
        Vec3 at = ship.toDeck(aircraft.position());
        double x = at.x;
        double z = at.z;

        if (Math.abs(x) > 42.0 || z < -170.0 || z > 175.0 || at.y < DECK - 1.5 || at.y > DECK + 2.5) {
            return;
        }

        Vec3 nose = ship.toDeck(ship.position().add(aircraft.getNoseVector())).multiply(1.0, 0.0, 1.0).normalize();

        Track track = TRACKS.computeIfAbsent(aircraft.getId(), id -> new Track());
        double speed = (aircraft.getX() - aircraft.xo) * bow.x + (aircraft.getZ() - aircraft.zo) * bow.z;
        double gained = speed - track.speed;
        track.speed = speed;

        Vec3 wheel = at.add(nose.scale(aircraft.getNoseWheel()));

        // 前輪がシャトルに触れている機体は掴まっている（CarrierDeck と同じ条件）。射出の走り出しは触れた範囲を出ても保つ。
        if (!track.launching) {
            int touched = aircraft.isGearDown() && Math.abs(speed) < 0.6
                    ? CarrierLayout.shuttleAt(wheel.x, wheel.z, nose.x, nose.z) : -1;

            if (touched >= 0 || aircraft.getThrottle() < 0.5F || track.catapult >= 0
                    && Math.abs(CarrierLayout.CATAPULTS[track.catapult].across(wheel.x, wheel.z)) > 3.0) {
                track.catapult = touched;
            }
        }

        Line line = track.catapult < 0 ? null : CarrierLayout.CATAPULTS[track.catapult];
        double run = line == null ? 0.0 : line.along(wheel.x, wheel.z);

        if (line != null && run > line.length()) {
            line = null;
            track.catapult = -1;
        }

        // 射出: カタパルトの上で、滑走より急に速くなった。
        if (line != null && speed > 0.3 && gained > 0.035) {
            if (!track.launching) {
                sound(level, aircraft.position(), SoundEvents.PISTON_EXTEND, 4.0F, 0.5F);
                sound(level, aircraft.position(), SoundEvents.FIREWORK_ROCKET_LAUNCH, 6.0F, 0.5F);
            }

            track.launching = true;
        }

        track.launching &= line != null && speed > 0.3;

        if (line != null) {
            Deck deck = DECKS.get(ship.getId());
            deck.shuttle[track.catapult] = Math.max(run, 0.0);

            if (aircraft.getThrottle() >= 0.5F) {
                deck.busy[track.catapult] = JBD_LINGER;
            }
        }

        if (track.launching) {
            steam(level.random, ship, line, run);
        }

        // 制動: ワイヤーの区画で急に遅くなった。掛かるのは機体のすぐ後ろの1本。
        int behind = -1;

        if (track.wire < 0 && speed > 0.2 && gained < -0.035 && aircraft.getThrottle() < 0.5F) {
            double hookX = x - nose.x * CarrierLayout.HOOK_BEHIND;
            double hookZ = z - nose.z * CarrierLayout.HOOK_BEHIND;

            for (int i = 0; i < CarrierLayout.WIRES.length; i++) {
                Line wire = CarrierLayout.WIRES[i];
                double past = wire.across(hookX, hookZ);

                // 掛かった tick から減速が見えるまでに進む分だけ余裕を見る。離れた索は、車輪の制動と読む。
                if (past > 0.0 && past < 12.0 + speed * 3.0 && wire.along(hookX, hookZ) > 0.0
                        && wire.along(hookX, hookZ) < wire.length()) {
                    behind = i;
                }
            }
        }

        if (behind >= 0) {
            track.wire = behind;
            track.ship = ship.getId();
            sound(level, aircraft.position(), SoundEvents.CHAIN_PLACE, 6.0F, 0.6F);
            sound(level, aircraft.position(), SoundEvents.TRIDENT_HIT_GROUND, 4.0F, 0.5F);
        }

        // 止まって少ししたら（または走り去ったら）ワイヤーは戻る。
        track.rest = Math.abs(speed) < 0.05 ? track.rest + 1 : 0;

        if (track.rest > 40 || speed > 0.2 && gained > 0.01) {
            track.wire = -1;
        }
    }

    /** 線に沿って甲板から立つ蒸気。機体の後ろほど薄い。 */
    private static void steam(RandomSource random, GroundVehicleEntity ship, Line line, double run) {
        for (int i = 0; i < 5; i++) {
            double back = random.nextDouble() * 25.0;
            double along = Math.max(run - back, 0.0);
            double off = random.nextGaussian() * 1.5;
            Vec3 at = ship.fromDeck(new Vec3(line.x0() + line.dirX() * along + line.dirZ() * off, DECK + 0.3,
                    line.z0() + line.dirZ() * along - line.dirX() * off));
            SmokeCloud.foam(at, new Vec3(random.nextGaussian() * 0.05, 0.05 + random.nextDouble() * 0.08,
                    random.nextGaussian() * 0.05), 1.3F + random.nextFloat() * 0.8F, 2.5F, 0.95F, -0.005F,
                    20 + random.nextInt(20), (float) (0.85 - back * 0.02), STEAM);
        }
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        Minecraft minecraft = Minecraft.getInstance();

        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES || minecraft.level == null) {
            return;
        }

        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        Vec3 eye = event.getCamera().getPosition();
        MultiBufferSource.BufferSource buffers = minecraft.renderBuffers().bufferSource();

        for (GroundVehicleEntity ship : carriers(minecraft.level)) {
            Vec3 origin = ship.getPosition(partialTick).add(0.0, DECK + 0.15, 0.0);

            for (int i = 0; i < CarrierLayout.WIRES.length; i++) {
                Line wire = CarrierLayout.WIRES[i];
                Vec3 left = origin.add(ship.deckVector(wire.x1(), wire.z1()));
                Vec3 right = origin.add(ship.deckVector(wire.x0(), wire.z0()));
                Vec3 middle = left.add(right).scale(0.5);

                for (Map.Entry<Integer, Track> entry : TRACKS.entrySet()) {
                    Track track = entry.getValue();
                    Entity hooked = minecraft.level.getEntity(entry.getKey());

                    if (track.wire == i && track.ship == ship.getId() && hooked != null) {
                        // フックは尾部の下。重心より少し後ろで引っ掛かって見える。
                        middle = hooked.getPosition(partialTick)
                                .subtract(hooked instanceof AircraftEntity aircraft ? aircraft.getNoseVector()
                                        .scale(CarrierLayout.HOOK_BEHIND) : Vec3.ZERO).add(0.0, 0.3, 0.0);
                    }
                }

                cable(event.getPoseStack(), buffers, minecraft, left, middle, eye);
                cable(event.getPoseStack(), buffers, minecraft, middle, right, eye);
            }
        }
    }

    private static void cable(PoseStack poseStack, MultiBufferSource.BufferSource buffers, Minecraft minecraft,
            Vec3 a, Vec3 b, Vec3 eye) {
        Matrix4f matrix = poseStack.last().pose();
        Vec3 span = b.subtract(a);
        Vec3 across = new Vec3(-span.z, 0.0, span.x).normalize().scale(0.07);
        int light = LevelRenderer.getLightColor(minecraft.level,
                BlockPos.containing(a.add(b).scale(0.5).add(0.0, 1.0, 0.0)));

        for (Vec3 width : new Vec3[] {new Vec3(0.0, 0.07, 0.0), across}) {
            VertexConsumer buffer = buffers.getBuffer(RenderType.leash());

            for (int i = 0; i <= 8; i++) {
                Vec3 p = a.add(span.scale(i / 8.0)).subtract(eye);
                vertex(matrix, buffer, p.add(width), light);
                vertex(matrix, buffer, p.subtract(width), light);
            }

            buffers.endBatch(RenderType.leash());
        }
    }

    private static void vertex(Matrix4f matrix, VertexConsumer buffer, Vec3 p, int light) {
        buffer.addVertex(matrix, (float) p.x, (float) p.y, (float) p.z)
                .setColor(0.12F, 0.12F, 0.13F, 1.0F)
                .setLight(light);
    }

    private static List<GroundVehicleEntity> carriers(ClientLevel level) {
        List<GroundVehicleEntity> found = new ArrayList<>(1);

        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof GroundVehicleEntity ship && !ship.isWrecked() && ship.isCarrier()) {
                found.add(ship);
            }
        }

        return found;
    }

    private static Vec3 bow(Entity ship) {
        float yaw = ship.getYRot() * Mth.DEG_TO_RAD;
        return new Vec3(-Mth.sin(yaw), 0.0, Mth.cos(yaw));
    }

    private static void sound(ClientLevel level, Vec3 at, SoundEvent sound, float volume, float pitch) {
        level.playLocalSound(at.x, at.y, at.z, sound, SoundSource.NEUTRAL, volume, pitch, false);
    }

    private CarrierEffects() {
    }
}
