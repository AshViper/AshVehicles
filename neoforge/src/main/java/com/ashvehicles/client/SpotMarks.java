package com.ashvehicles.client;

import java.util.HashMap;
import java.util.Map;

import javax.annotation.Nullable;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.network.SpotMarksPayload;
import com.ashvehicles.network.SpotPayload;
import com.ashvehicles.sensor.Spotting;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * スポットのキーと、味方がスポットした敵の印。
 *
 * <p><b>何を指したかはクライアントが選ぶ。</b> 照準はカメラ（三人称・砲手照準・マウス操縦のどれでも、画面の中央が
 * 見ている所）にしか無く、サーバーはそれを知らない。カメラの視線から {@link #CONE} の内で一番中央に近い機体を選び、
 * 遠くの小さな相手のために、近い相手には機体の見かけの大きさまで円錐を広げる。敵か・見えているかはサーバーが確かめる
 * （{@link Spotting#spot}）。
 *
 * <p><b>印はエンティティが居ればその補間位置に、居なければ送られた位置に描く。</b> スポットされる敵は追跡範囲の外に
 * いることが多い。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class SpotMarks {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "spot_marks");

    /** 指したと見なす、視線からの角度。 */
    private static final double CONE = Math.toRadians(3.0);

    /** 印の色（RGB）。 */
    private static final int RED = 0xFF3A2E;

    /** 消える前に薄れ始める残り（tick）。 */
    private static final int FADE = 40;

    private record Mark(Vec3 at, long until, String name) {
    }

    private static final Map<Integer, Mark> MARKS = new HashMap<>();
    private static final Map<String, String> NAMES = new HashMap<>();

    private SpotMarks() {
    }

    /** サーバーから自陣のスポットの一覧が届いた。 */
    public static void receive(SpotMarksPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();

        if (minecraft.level == null) {
            return;
        }

        long now = minecraft.level.getGameTime();

        MARKS.clear();

        for (SpotMarksPayload.Mark mark : payload.marks()) {
            MARKS.put(mark.entity(), new Mark(mark.at(), now + mark.ticks(), mark.name()));
        }

        if (payload.fresh() && minecraft.player != null) {
            minecraft.player.playSound(SoundEvents.NOTE_BLOCK_BELL.value(), 0.4F, 1.8F);
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();

        if (minecraft.player == null || minecraft.level == null) {
            ModKeyMappings.SPOT.consumeClick();
            MARKS.clear();

            return;
        }

        long now = minecraft.level.getGameTime();

        MARKS.values().removeIf(mark -> mark.until <= now);

        boolean asked = false;

        while (ModKeyMappings.SPOT.consumeClick()) {
            asked = true;
        }

        if (!asked || minecraft.screen != null) {
            return;
        }

        Entity target = pick(minecraft);

        if (target != null) {
            PacketDistributor.sendToServer(new SpotPayload(target.getId()));
        }
    }

    /** カメラの視線に一番近い、壊れていない機体。自分が乗っている物は除く。 */
    @Nullable
    private static Entity pick(Minecraft minecraft) {
        Camera camera = minecraft.gameRenderer.getMainCamera();
        Vec3 eye = camera.getPosition();
        Vec3 look = new Vec3(camera.getLookVector().x(), camera.getLookVector().y(), camera.getLookVector().z());
        Entity own = minecraft.player.getRootVehicle();
        Entity best = null;
        double bestAngle = Double.MAX_VALUE;

        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof VehicleEntityBase machine) || machine.isWrecked() || machine == own
                    || machine.hasPassenger(minecraft.player)) {
                continue;
            }

            Vec3 towards = entity.getBoundingBox().getCenter().subtract(eye);
            double distance = towards.length();

            if (distance < 1.0 || distance > Spotting.RANGE) {
                continue;
            }

            double angle = Math.acos(Mth.clamp(towards.dot(look) / distance, -1.0, 1.0));
            double size = Math.atan(Math.max(entity.getBbWidth(), entity.getBbHeight()) * 0.5 / distance);

            if (angle <= Math.max(CONE, size) && angle < bestAngle) {
                bestAngle = angle;
                best = entity;
            }
        }

        return best;
    }

    @SubscribeEvent
    public static void onRegisterGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAbove(VanillaGuiLayers.CROSSHAIR, ID, SpotMarks::draw);
    }

    private static void draw(GuiGraphics graphics, DeltaTracker delta) {
        Minecraft minecraft = Minecraft.getInstance();

        if (MARKS.isEmpty() || minecraft.level == null || minecraft.player == null || minecraft.options.hideGui) {
            return;
        }

        float partial = delta.getGameTimeDeltaPartialTick(true);
        long now = minecraft.level.getGameTime();
        Vec3 eye = minecraft.gameRenderer.getMainCamera().getPosition();
        float focal = AircraftHud.focalLength(minecraft, graphics);
        int centreX = graphics.guiWidth() / 2;
        int centreY = graphics.guiHeight() / 2;

        for (Map.Entry<Integer, Mark> entry : MARKS.entrySet()) {
            Mark mark = entry.getValue();
            Entity entity = minecraft.level.getEntity(entry.getKey());
            Vec3 at = entity != null && !entity.isRemoved()
                    ? entity.getPosition(partial).add(0.0, entity.getBbHeight() + 1.0, 0.0)
                    : mark.at.add(0.0, 3.0, 0.0);
            Vec3 towards = at.subtract(eye);
            int[] screen = AircraftHud.project(minecraft, towards, focal, centreX, centreY);

            if (screen == null) {
                continue;
            }

            long left = mark.until - now;
            float alpha = left >= FADE ? 1.0F : Math.max(0.0F, left / (float) FADE);
            int colour = ((int) (alpha * 255.0F) << 24) | RED;
            int x = screen[0];
            int y = screen[1];

            // 下向きの三角。先端が相手の真上。
            for (int row = 0; row < 6; row++) {
                int half = 5 - row;
                graphics.fill(x - half, y - 6 + row, x + half + 1, y - 5 + row, colour);
            }

            if (alpha > 0.1F) {
                String text = name(mark.name) + " " + distance(towards.length());
                int width = minecraft.font.width(text);

                graphics.drawString(minecraft.font, text, x - width / 2, y - 17, colour, true);
            }
        }
    }

    private static String name(String id) {
        if (id.isEmpty()) {
            return "";
        }

        return NAMES.computeIfAbsent(id, key -> {
            ResourceLocation location = ResourceLocation.tryParse(key);

            return location == null ? key : BuiltInRegistries.ITEM.get(location).getDescription().getString();
        });
    }

    private static String distance(double blocks) {
        return blocks >= 1000.0 ? String.format("%.1fkm", blocks / 1000.0) : Math.round(blocks) + "m";
    }
}
