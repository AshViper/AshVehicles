package com.ashvehicles.client.renderer;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.AircraftEntity;
import com.ashvehicles.entity.GroundVehicleEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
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
 * 空母のカタパルトの蒸気と、制動ワイヤー。見ている側が機体の動きから読むだけで、通信はしない。
 *
 * <p>shortcut: 甲板の寸法は entity/CarrierDeck と同じ CVN-73 決め打ち。2隻目の空母が来たら定義へ移す。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class CarrierEffects {
    private static final double DECK = 19.2;
    private static final double CAT_X = 7.0;
    private static final double[] WIRES = {-130.0, -112.0, -94.0, -76.0};
    private static final double WIRE_HALF = 18.0;
    private static final int STEAM = 0xEEF2F4;

    private static final Map<Integer, Track> TRACKS = new HashMap<>();

    private static final class Track {
        double speed;
        /** 射出中。甲板の先へ抜けるか止まるまで蒸気を出し続ける。 */
        boolean launching;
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
            return;
        }

        if (minecraft.isPaused()) {
            return;
        }

        List<GroundVehicleEntity> carriers = carriers(level);
        TRACKS.keySet().removeIf(id -> level.getEntity(id) == null);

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
        Vec3 offset = aircraft.position().subtract(ship.position());
        double x = offset.dot(port(bow));
        double z = offset.dot(bow);

        if (Math.abs(x) > 40.0 || z < -170.0 || z > 175.0 || offset.y < DECK - 1.5 || offset.y > DECK + 2.5) {
            return;
        }

        Track track = TRACKS.computeIfAbsent(aircraft.getId(), id -> new Track());
        double speed = (aircraft.getX() - aircraft.xo) * bow.x + (aircraft.getZ() - aircraft.zo) * bow.z;
        double gained = speed - track.speed;
        track.speed = speed;

        // 射出: 艦首の線の上で、滑走より急に速くなった。
        if (Math.abs(Math.abs(x) - CAT_X) < 4.0 && z > 40.0 && z < 165.0 && speed > 0.3 && gained > 0.035) {
            if (!track.launching) {
                sound(level, aircraft.position(), SoundEvents.PISTON_EXTEND, 4.0F, 0.5F);
                sound(level, aircraft.position(), SoundEvents.FIREWORK_ROCKET_LAUNCH, 6.0F, 0.5F);
            }

            track.launching = true;
        }

        track.launching &= z < 165.0 && speed > 0.3;

        if (track.launching) {
            steam(level.random, ship, bow, Math.copySign(CAT_X, x), z);
        }

        // 制動: ワイヤーの区画で急に遅くなった。掛かるのは機体のすぐ後ろの1本。
        if (track.wire < 0 && z > -140.0 && z < -50.0 && speed > 0.2 && gained < -0.035) {
            track.wire = 0;

            for (int i = 1; i < WIRES.length; i++) {
                if (WIRES[i] < z) {
                    track.wire = i;
                }
            }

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
    private static void steam(RandomSource random, GroundVehicleEntity ship, Vec3 bow, double x, double z) {
        for (int i = 0; i < 5; i++) {
            double back = random.nextDouble() * 25.0;
            Vec3 at = ship.position().add(port(bow).scale(x + random.nextGaussian() * 1.5))
                    .add(bow.scale(Math.max(z - back, 40.0))).add(0.0, DECK + 0.3, 0.0);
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
            Vec3 bow = bow(ship);
            Vec3 port = port(bow);
            Vec3 origin = ship.getPosition(partialTick).add(0.0, DECK + 0.15, 0.0);

            for (int i = 0; i < WIRES.length; i++) {
                Vec3 middle = origin.add(bow.scale(WIRES[i]));
                Vec3 left = middle.add(port.scale(WIRE_HALF));
                Vec3 right = middle.add(port.scale(-WIRE_HALF));

                for (Map.Entry<Integer, Track> entry : TRACKS.entrySet()) {
                    Track track = entry.getValue();
                    Entity hooked = minecraft.level.getEntity(entry.getKey());

                    if (track.wire == i && track.ship == ship.getId() && hooked != null) {
                        // フックは尾部の下。重心より少し後ろで引っ掛かって見える。
                        middle = hooked.getPosition(partialTick).subtract(bow.scale(4.0)).add(0.0, 0.3, 0.0);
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
            if (entity instanceof GroundVehicleEntity ship && !ship.isWrecked()
                    && BuiltInRegistries.ENTITY_TYPE.getKey(ship.getType()).getPath().equals("cvn73")) {
                found.add(ship);
            }
        }

        return found;
    }

    private static Vec3 bow(Entity ship) {
        float yaw = ship.getYRot() * Mth.DEG_TO_RAD;
        return new Vec3(-Mth.sin(yaw), 0.0, Mth.cos(yaw));
    }

    private static Vec3 port(Vec3 bow) {
        return new Vec3(bow.z, 0.0, -bow.x);
    }

    private static void sound(ClientLevel level, Vec3 at, SoundEvent sound, float volume, float pitch) {
        level.playLocalSound(at.x, at.y, at.z, sound, SoundSource.NEUTRAL, volume, pitch, false);
    }

    private CarrierEffects() {
    }
}
