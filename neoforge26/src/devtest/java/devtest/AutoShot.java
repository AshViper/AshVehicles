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

    public AutoShot() {
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, this::tick);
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
