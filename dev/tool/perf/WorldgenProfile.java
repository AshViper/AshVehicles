import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

/**
 * 飛行の JFR（run/ash.jfr）から、CPU を誰が使い、地形生成のどの段が時間を食っているかを読む。
 *
 * <pre>java dev/tool/perf/WorldgenProfile.java run/ash.jfr [開始秒 終了秒]</pre>
 *
 * 標本は jdk.ExecutionSample（走っている Java スレッドのスタック）。スレッド名から番号を落として組に
 * まとめ、組ごとの標本数を出す。生成の段は、スタックを外側から見て最初に当たった目印の名前で決める。
 * 秒は記録の先頭からの経過で、渡すとその窓だけを数える（起動時の標本を捨てるため）。
 */
public class WorldgenProfile {
    /** 段の目印。スタックのどこかに「クラス名の末尾.メソッド名」が在ればその段。上が優先。 */
    private static final String[][] STAGES = {
        {"light", "LightEngine.", "ThreadedLevelLightEngine.", "SkyLightEngine.", "BlockLightEngine.",
            "ChunkSkyLightSources."},
        {"features", "ChunkGenerator.applyBiomeDecoration", "ChunkStatusTasks.generateFeatures"},
        {"carvers", "NoiseBasedChunkGenerator.applyCarvers", "ChunkStatusTasks.generateCarvers"},
        {"surface", "NoiseBasedChunkGenerator.buildSurface", "ChunkStatusTasks.generateSurface"},
        {"noise", "NoiseBasedChunkGenerator.fillFromNoise", "NoiseBasedChunkGenerator.doFill",
            "ChunkStatusTasks.generateNoise"},
        {"biomes", "NoiseBasedChunkGenerator.createBiomes", "NoiseBasedChunkGenerator.doCreateBiomes",
            "ChunkStatusTasks.generateBiomes"},
        {"structures", "ChunkGenerator.createStructures", "ChunkGenerator.createReferences",
            "ChunkStatusTasks.generateStructureStarts", "ChunkStatusTasks.generateStructureReferences"},
        {"heightmap", "Heightmap.primeHeightmaps"},
        {"save", "ChunkSerializer.write", "NbtIo.write", "RegionFile.write"},
        {"load", "ChunkSerializer.read", "NbtIo.read", "RegionFile.read"},
        {"full", "ChunkStatusTasks.full", "LevelChunk.<init>", "LevelChunk.runPostLoad"},
        {"mesh", "ChunkBuilderMeshingTask.", "SectionCompiler.compile", "LodQuadBuilder.", "ColumnRenderBuffer"},
        {"dh-lod", "LodDataBuilder.", "FullDataSource", "ChunkToLodBuilder."},
    };

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: java WorldgenProfile.java <file.jfr> [fromSec toSec]");
            return;
        }

        double from = args.length >= 3 ? Double.parseDouble(args[1]) : 0;
        double to = args.length >= 3 ? Double.parseDouble(args[2]) : Double.MAX_VALUE;

        List<RecordedEvent> samples = new ArrayList<>();
        Instant first = null;

        try (RecordingFile file = new RecordingFile(Path.of(args[0]))) {
            while (file.hasMoreEvents()) {
                RecordedEvent event = file.readEvent();

                if (first == null || event.getStartTime().isBefore(first)) {
                    first = event.getStartTime();
                }
                if (event.getEventType().getName().equals("jdk.ExecutionSample")) {
                    samples.add(event);
                }
            }
        }

        if (first == null) {
            System.out.println("no events");
            return;
        }

        Map<String, Integer> byGroup = new HashMap<>();
        Map<String, Map<String, Integer>> stageByGroup = new HashMap<>();
        Map<String, Map<String, Integer>> leafByGroupStage = new HashMap<>();
        Map<Long, Map<String, Integer>> perTenSeconds = new TreeMap<>();
        int counted = 0;

        for (RecordedEvent event : samples) {
            double at = Duration.between(first, event.getStartTime()).toMillis() / 1000.0;
            RecordedThread thread = event.getThread("sampledThread");
            RecordedStackTrace trace = event.getStackTrace();

            if (thread == null || trace == null) {
                continue;
            }

            String group = group(thread.getJavaName());

            perTenSeconds.computeIfAbsent((long) (at / 10), k -> new HashMap<>()).merge(group, 1, Integer::sum);

            if (at < from || at > to) {
                continue;
            }

            counted++;
            byGroup.merge(group, 1, Integer::sum);

            String stage = stage(trace);

            stageByGroup.computeIfAbsent(group, k -> new HashMap<>()).merge(stage, 1, Integer::sum);
            leafByGroupStage.computeIfAbsent(group + " / " + stage, k -> new HashMap<>())
                    .merge(leaf(trace), 1, Integer::sum);
        }

        System.out.println("== 10 秒ごとの標本数（上位 4 組）。飛行の窓を選ぶのに使う");
        for (Map.Entry<Long, Map<String, Integer>> slot : perTenSeconds.entrySet()) {
            System.out.printf("%5ds  %s%n", slot.getKey() * 10, top(slot.getValue(), 4, 0));
        }

        System.out.printf("%n== 窓の中の標本 %d 個。組ごと%n", counted);
        for (Map.Entry<String, Integer> group : sorted(byGroup)) {
            if (group.getValue() * 200 < counted) {
                continue;
            }
            System.out.printf("%-28s %6d  %5.1f%%   %s%n", group.getKey(), group.getValue(),
                    100.0 * group.getValue() / counted, top(stageByGroup.get(group.getKey()), 8, group.getValue()));
        }

        System.out.printf("%n== 組と段ごとの末端（上位 12）%n");
        for (Map.Entry<String, Integer> group : sorted(byGroup)) {
            if (group.getValue() * 50 < counted) {
                continue;
            }
            for (Map.Entry<String, Integer> stage : sorted(stageByGroup.get(group.getKey()))) {
                if (stage.getValue() * 20 < group.getValue()) {
                    continue;
                }

                String key = group.getKey() + " / " + stage.getKey();

                System.out.printf("%n-- %s (%d)%n", key, stage.getValue());

                int shown = 0;

                for (Map.Entry<String, Integer> leaf : sorted(leafByGroupStage.get(key))) {
                    System.out.printf("   %5.1f%%  %s%n", 100.0 * leaf.getValue() / stage.getValue(), leaf.getKey());
                    if (++shown == 12) {
                        break;
                    }
                }
            }
        }
    }

    private static String group(String name) {
        if (name == null) {
            return "?";
        }
        return name.replaceAll("[0-9]+", "#").replaceAll("[\\s\\-_]*#.*$", "").trim();
    }

    private static String stage(RecordedStackTrace trace) {
        List<RecordedFrame> frames = trace.getFrames();
        String[] names = new String[frames.size()];

        for (int i = 0; i < names.length; i++) {
            names[i] = name(frames.get(i));
        }

        for (String[] stage : STAGES) {
            for (String frame : names) {
                for (int i = 1; i < stage.length; i++) {
                    if (frame.contains(stage[i])) {
                        return stage[0];
                    }
                }
            }
        }

        return "other";
    }

    private static String leaf(RecordedStackTrace trace) {
        List<RecordedFrame> frames = trace.getFrames();

        return frames.isEmpty() ? "?" : name(frames.get(0));
    }

    private static String name(RecordedFrame frame) {
        String type = frame.getMethod().getType().getName();

        return type.substring(type.lastIndexOf('.') + 1) + "." + frame.getMethod().getName();
    }

    private static List<Map.Entry<String, Integer>> sorted(Map<String, Integer> counts) {
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(counts.entrySet());

        entries.sort((a, b) -> b.getValue() - a.getValue());
        return entries;
    }

    private static String top(Map<String, Integer> counts, int most, int total) {
        StringBuilder out = new StringBuilder();
        int shown = 0;

        for (Map.Entry<String, Integer> entry : sorted(counts)) {
            out.append(entry.getKey()).append(' ');
            if (total > 0) {
                out.append(String.format("%.0f%%", 100.0 * entry.getValue() / total));
            } else {
                out.append(entry.getValue());
            }
            out.append("  ");
            if (++shown == most) {
                break;
            }
        }

        return out.toString();
    }
}
