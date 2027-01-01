package com.ashvehicles.devtest;

import com.mojang.blaze3d.platform.NativeImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.phys.Vec3;
import com.mojang.logging.LogUtils;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import com.ashvehicles.compat.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/** 開発専用: gameDirectory に autoshot.txt があるときだけ台本を実行して終了する。jar には含めない。 */
@EventBusSubscriber(modid = "ashvehicles", value = Dist.CLIENT)
public final class AutoShot {
    private static final Logger LOG = LogUtils.getLogger();
    private static Deque<String> script;
    private static boolean checked, creating;
    private static int wait = 60;
    private static KeyMapping held;

    private static long frames, since;

    @SubscribeEvent
    public static void onFrame(net.neoforged.neoforge.client.event.RenderFrameEvent.Post event) {
        frames++;
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (!checked) {
            checked = true;
            Path file = mc.gameDirectory.toPath().resolve("autoshot.txt");
            if (Files.exists(file)) {
                try {
                    script = new ArrayDeque<>(Files.readAllLines(file));
                } catch (IOException e) {
                    LOG.error("[autoshot] cannot read {}", file, e);
                }
            }
        }
        if (script == null) return;
        mc.getToasts().clear();
        if (!creating) {
            if (mc.screen instanceof TitleScreen) {
                creating = true;
                // 毎回同じ条件の平らな新規ワールド（runner が前回分を消す）
                mc.createWorldOpenFlows().createFreshLevel("autoshot",
                        new LevelSettings("autoshot", GameType.CREATIVE, false, Difficulty.EASY, true,
                                new GameRules(), WorldDataConfiguration.DEFAULT),
                        new WorldOptions(1L, false, false),
                        access -> access.registryOrThrow(Registries.WORLD_PRESET)
                                .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                        mc.screen);
            }
            return;
        }
        if (mc.player == null || mc.getSingleplayerServer() == null) return;
        if (move != null) aimCamera(mc);
        if (wait > 0) {
            wait--;
            return;
        }
        if (held != null) {
            held.setDown(false);
            held = null;
        }
        String line = script.poll();
        if (line == null) {
            // Loads every mixin target, so an injection that no longer fits fails here and not mid game.
            org.spongepowered.asm.mixin.MixinEnvironment.getCurrentEnvironment().audit();
            LOG.info("[autoshot] mixin audit passed");
            LOG.info("[autoshot] DONE");
            script = null;
            mc.stop();
            return;
        }
        line = line.strip();
        if (line.isEmpty() || line.startsWith("#")) return;
        LOG.info("[autoshot] > {}", line);
        try {
            run(mc, line);
        } catch (RuntimeException e) {
            LOG.error("[autoshot] FAIL {}", line, e);
        }
    }

    private static void run(Minecraft mc, String line) {
        if (line.startsWith("/")) {
            command(mc, line);
            return;
        }
        String[] a = line.split("\\s+");
        switch (a[0]) {
            case "fullscreen" -> {
                mc.getWindow().toggleFullScreen();
                wait = 40;
            }
            // video camera, detached from the player so the turret (which follows the player's look) stays put:
            //   orbit cx cy cz radius height fromDeg toDeg ticks
            //   track x1 y1 z1 x2 y2 z2 ticks   (offsets from the ridden vehicle, watching it)
            //   look yaw pitch                  (aims the player, and so the turret)
            case "orbit", "track" -> {
                move = java.util.Arrays.stream(a, 1, a.length).mapToDouble(Double::parseDouble).toArray();
                orbiting = a[0].equals("orbit");
                moveTick = 0;
                wait = (int) move[move.length - 1];
                aimCamera(mc);
                mc.setCameraEntity(camera);
            }
            // rec <name> / rec off: pipes the rendered frames into rec/<name>.mp4; independent of the screen
            case "rec" -> {
                if (a[1].equals("off")) {
                    stopRecording();
                } else {
                    startRecording(mc, a[1]);
                }
            }
            case "look" -> {
                mc.player.setYRot(Float.parseFloat(a[1]));
                mc.player.setXRot(Float.parseFloat(a[2]));
            }
            case "wait" -> wait = Integer.parseInt(a[1]);
            case "fps" -> {
                mc.options.enableVsync().set(false);
                mc.options.framerateLimit().set(260);
                long now = System.nanoTime();
                LOG.info("[autoshot] FPS {} {} entities={}", a[1], Math.round(frames * 1.0E10 / Math.max(1L, now - since)) / 10.0,
                        mc.level.getEntityCount());
                frames = 0;
                since = now;
            }
            case "distance" -> {
                mc.options.renderDistance().set(Integer.parseInt(a[1]));
                mc.options.simulationDistance().set(Integer.parseInt(a[1]));
            }
            case "parts" -> {
                int wrong = 0;
                int found = 0;
                for (net.minecraft.world.entity.Entity one : mc.level.entitiesForRendering()) {
                    net.minecraft.world.phys.AABB box = one.getBoundingBox().inflate(4.0);
                    java.util.Set<Object> want = new java.util.HashSet<>();
                    for (var part : mc.level.getPartEntities()) if (part.getBoundingBox().intersects(box)) want.add(part);
                    java.util.Set<Object> got = new java.util.HashSet<>(mc.level.getEntities((net.minecraft.world.entity.Entity) null, box,
                            part -> part instanceof net.neoforged.neoforge.entity.PartEntity));
                    found += got.size();
                    if (!got.equals(want)) wrong++;
                }
                LOG.info("[autoshot] FPS parts-{} {}", wrong == 0 && found > 0 ? "OK" : "FAIL", found);
            }
            case "shot" -> {
                Screenshot.grab(mc.gameDirectory, a[1] + ".png", mc.getMainRenderTarget(), c -> {});
                wait = 5;
            }
            case "key" -> {
                held = key(mc, a[1]);
                held.setDown(true);
                KeyMapping.click(held.getKey());
                wait = a.length > 2 ? Integer.parseInt(a[2]) : 2;
            }
            // 押しっぱなしのまま次の手順へ（長押し詠唱の途中を撮る）
            case "down" -> {
                KeyMapping key = key(mc, a[1]);
                key.setDown(true);
                KeyMapping.click(key.getKey());
            }
            case "up" -> key(mc, a[1]).setDown(false);
            case "camera" -> mc.options.setCameraType(switch (a[1]) {
                case "back" -> CameraType.THIRD_PERSON_BACK;
                case "front" -> CameraType.THIRD_PERSON_FRONT;
                default -> CameraType.FIRST_PERSON;
            });
            case "hud" -> mc.options.hideGui = a[1].equals("off");
            // GUI: a left click at a fraction of the screen, and closing whatever is open.
            case "click" -> {
                double x = Double.parseDouble(a[1]) * mc.screen.width;
                double y = Double.parseDouble(a[2]) * mc.screen.height;
                mc.screen.mouseClicked(x, y, 0);
                mc.screen.mouseReleased(x, y, 0);
                wait = 5;
            }
            case "close" -> {
                mc.player.closeContainer();
                mc.setScreen(null);
                wait = 5;
            }
            // The real wheel handler, so that the mod's scroll event runs. Official names only: dev runtime.
            case "scroll" -> {
                try {
                    var onScroll = net.minecraft.client.MouseHandler.class
                            .getDeclaredMethod("onScroll", long.class, double.class, double.class);
                    onScroll.setAccessible(true);
                    onScroll.invoke(mc.mouseHandler, mc.getWindow().getWindow(), 0.0D, Double.parseDouble(a[1]));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
                wait = 5;
            }
            default -> throw new IllegalArgumentException("unknown step " + a[0]);
        }
    }

    private static double[] move;
    private static boolean orbiting;
    private static int moveTick;
    private static Marker camera;

    /** One tick of the camera move. The camera is never ticked by the level, so the old pose is set here. */
    private static void aimCamera(Minecraft mc) {
        boolean first = moveTick == 0;
        if (first) camera = new Marker(EntityType.MARKER, mc.level);
        double ticks = move[move.length - 1];
        double t = moveTick++ / ticks;
        Vec3 at, target;
        if (orbiting) {
            double a = Math.toRadians(Mth.lerp(t, move[5], move[6]));
            target = new Vec3(move[0], move[1], move[2]);
            at = target.add(Math.sin(a) * move[3], move[4], Math.cos(a) * move[3]);
        } else {
            at = new Vec3(Mth.lerp(t, move[0], move[3]), Mth.lerp(t, move[1], move[4]), Mth.lerp(t, move[2], move[5]));
            Vec3 ridden = mc.player.getVehicle().position();
            at = at.add(ridden);
            target = ridden.add(0, 1.5, 0);
        }
        Vec3 d = target.subtract(at);
        float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, d.horizontalDistance()));
        float oldYaw = camera.getYRot(), oldPitch = camera.getXRot();
        Vec3 old = camera.position();
        camera.moveTo(at.x, at.y, at.z, yaw, pitch);
        if (!first) {
            camera.xo = camera.xOld = old.x;
            camera.yo = camera.yOld = old.y;
            camera.zo = camera.zOld = old.z;
            camera.yRotO = yaw - Mth.wrapDegrees(yaw - oldYaw);
            camera.xRotO = oldPitch;
        }
        if (moveTick >= ticks) move = null;
    }

    private static Process encoder;
    private static int recWidth, recHeight;
    private static long lastFrame;

    @SubscribeEvent
    public static void onRecordFrame(RenderFrameEvent.Post event) {
        if (encoder == null) return;
        long now = System.nanoTime();
        if (now - lastFrame < 15_000_000L) return;
        lastFrame = now;
        try (NativeImage image = Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget())) {
            if (image.getWidth() != recWidth || image.getHeight() != recHeight) return;
            ByteBuffer pixels = ByteBuffer.allocate(recWidth * recHeight * 4).order(ByteOrder.LITTLE_ENDIAN);
            pixels.asIntBuffer().put(image.getPixelsRGBA());
            encoder.getOutputStream().write(pixels.array());
        } catch (IOException e) {
            LOG.error("[autoshot] FAIL rec", e);
            stopRecording();
        }
    }

    private static void startRecording(Minecraft mc, String name) {
        recWidth = mc.getMainRenderTarget().width;
        recHeight = mc.getMainRenderTarget().height;
        try {
            Path dir = Files.createDirectories(mc.gameDirectory.toPath().resolve("rec"));
            encoder = new ProcessBuilder(System.getenv().getOrDefault("AUTOSHOT_FFMPEG", "ffmpeg"), "-y",
                    "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgba", "-s", recWidth + "x" + recHeight,
                    "-use_wallclock_as_timestamps", "1", "-i", "-", "-vf", "fps=60,format=yuv420p",
                    "-c:v", "libx264", "-preset", "ultrafast", "-crf", "16", dir.resolve(name + ".mp4").toString())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(dir.resolve(name + ".log").toFile()).start();
        } catch (IOException e) {
            LOG.error("[autoshot] FAIL rec", e);
        }
    }

    private static void stopRecording() {
        if (encoder == null) return;
        Process done = encoder;
        encoder = null;
        try {
            done.getOutputStream().close();
            done.waitFor();
        } catch (IOException | InterruptedException e) {
            LOG.error("[autoshot] FAIL rec", e);
        }
    }

    private static KeyMapping key(Minecraft mc, String name) {
        return List.of(mc.options.keyMappings).stream().filter(k -> k.getName().equals(name))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("no key " + name));
    }

    private static void command(Minecraft mc, String line) {
        var server = mc.getSingleplayerServer();
        var id = mc.player.getUUID();
        server.execute(() -> {
            var player = server.getPlayerList().getPlayer(id);
            // 結果と失敗はチャットでなくログへ（画面に写り込ませない）
            CommandSource log = new CommandSource() {
                public void sendSystemMessage(Component c) { LOG.info("[autoshot]   {}", c.getString()); }
                public boolean acceptsSuccess() { return true; }
                public boolean acceptsFailure() { return true; }
                public boolean shouldInformAdmins() { return false; }
            };
            server.getCommands().performPrefixedCommand(
                    player.createCommandSourceStack().withSource(log).withPermission(4), line);
        });
        wait = 2;
    }
}
