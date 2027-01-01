package devtest;

import com.mojang.logging.LogUtils;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;

/** 開発専用: gameDirectory の autoshot.txt を実行して終了する (/command, wait, shot, camera)。 */
@Mod(value = "autoshot", dist = Dist.CLIENT)
public final class AutoShot {
    private static final Logger LOG = LogUtils.getLogger();
    private Deque<String> script;
    private boolean creating;
    private int wait = 60;
    private long frames, since;

    public AutoShot() {
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, this::tick);
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.client.event.RenderFrameEvent.Post.class, event -> frames++);
    }

    private void tick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (script == null) {
            Path file = mc.gameDirectory.toPath().resolve("autoshot.txt");
            try {
                script = new ArrayDeque<>(Files.exists(file) ? Files.readAllLines(file) : java.util.List.of());
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            if (!script.isEmpty()) script.add("quit");
        }
        if (script.isEmpty()) return;
        if (!creating) {
            if (mc.screen instanceof TitleScreen) {
                creating = true;
                mc.createWorldOpenFlows().createFreshLevel("autoshot",
                        new LevelSettings("autoshot", GameType.CREATIVE,
                                new LevelSettings.DifficultySettings(Difficulty.EASY, false, false), true,
                                WorldDataConfiguration.DEFAULT),
                        new WorldOptions(1L, false, false),
                        access -> access.lookupOrThrow(Registries.WORLD_PRESET)
                                .getOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                        mc.screen);
            }
            return;
        }
        if (mc.player == null || mc.getSingleplayerServer() == null) return;
        if (wait > 0) {
            wait--;
            return;
        }
        String line = script.poll().strip();
        if (line.isEmpty() || line.startsWith("#")) return;
        LOG.info("[autoshot] > {}", line);
        String[] a = line.split("\\s+");
        if (line.startsWith("/")) {
            command(mc, line);
        } else if (a[0].equals("wait")) {
            wait = Integer.parseInt(a[1]);
        } else if (a[0].equals("fps")) {
            mc.options.enableVsync().set(false);
            mc.options.framerateLimit().set(260);
            // 26.1 drops to 30 after a minute without input
            mc.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED);
            long now = System.nanoTime();
            LOG.info("[autoshot] FPS {} {} entities={}", a[1], Math.round(frames * 1.0E10 / Math.max(1L, now - since)) / 10.0,
                        mc.level.getEntityCount());
            frames = 0;
            since = now;
        } else if (a[0].equals("distance")) {
            mc.options.renderDistance().set(Integer.parseInt(a[1]));
            mc.options.simulationDistance().set(Integer.parseInt(a[1]));
        } else if (a[0].equals("parts")) {
            int wrong = 0;
            int found = 0;
            for (net.minecraft.world.entity.Entity one : mc.level.entitiesForRendering()) {
                net.minecraft.world.phys.AABB box = one.getBoundingBox().inflate(4.0);
                java.util.Set<Object> want = new java.util.HashSet<>();
                for (var part : mc.level.dragonParts()) if (part.getBoundingBox().intersects(box)) want.add(part);
                java.util.Set<Object> got = new java.util.HashSet<>(mc.level.getEntities((net.minecraft.world.entity.Entity) null, box,
                        part -> part instanceof net.neoforged.neoforge.entity.PartEntity));
                found += got.size();
                if (!got.equals(want)) wrong++;
            }
            LOG.info("[autoshot] FPS parts-{} {}", wrong == 0 && found > 0 ? "OK" : "FAIL", found);
        } else if (a[0].equals("hud")) {
            mc.options.hideGui = a[1].equals("off");
        } else if (a[0].equals("shot")) {
            Screenshot.grab(mc.gameDirectory, a[1] + ".png", mc.getMainRenderTarget(), 1, c -> { });
            wait = 5;
        } else if (a[0].equals("camera")) {
            mc.options.setCameraType(a[1].equals("back") ? CameraType.THIRD_PERSON_BACK : CameraType.FIRST_PERSON);
        } else if (a[0].equals("look")) {
            try { Class.forName("com." + "ashvehicles26.client.CockpitView").getMethod("turn", double.class, double.class).invoke(null, 0.0, Double.parseDouble(a[1])); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        } else if (a[0].equals("quit")) {
            LOG.info("[autoshot] DONE");
            mc.stop();
        } else {
            LOG.error("[autoshot] FAIL {}", line);
        }
    }

    private void command(Minecraft mc, String line) {
        var server = mc.getSingleplayerServer();
        var id = mc.player.getUUID();
        server.execute(() -> {
            var player = server.getPlayerList().getPlayer(id);
            CommandSource log = new CommandSource() {
                public void sendSystemMessage(Component c) { LOG.info("[autoshot]   {}", c.getString()); }
                public boolean acceptsSuccess() { return true; }
                public boolean acceptsFailure() { return true; }
                public boolean shouldInformAdmins() { return false; }
            };
            server.getCommands().performPrefixedCommand(
                    player.createCommandSourceStack().withSource(log).withPermission(PermissionSet.ALL_PERMISSIONS), line);
        });
        wait = 2;
    }
}
