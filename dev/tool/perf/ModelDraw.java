import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import com.ashvehicles.client.model.BoneMesh;
import com.ashvehicles.client.model.bbmodel.BbModelFile;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.renderer.MultiBufferSource;
import net.neoforged.fml.ModList;
import software.bernie.geckolib.animatable.GeoAnimatable;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.loading.json.raw.Model;
import software.bernie.geckolib.loading.json.typeadapter.KeyFramesAdapter;
import software.bernie.geckolib.loading.object.BakedModelFactory;
import software.bernie.geckolib.loading.object.GeometryTree;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.renderer.GeoRenderer;
import software.bernie.geckolib.util.RenderUtil;

/**
 * BoneMesh が GeckoLib と同じ頂点を書くことを同梱の全模型で確かめ、書く時間を比べる。`gradlew build` の後、
 * ゲームの外で走る（cp は neoforge/build/moddev の clientLegacyClasspath.txt と artifacts の neoforge-*.jar、
 * GeckoLib の jar、neoforge/build/classes/java/main）:
 *
 *   java -cp <cp> dev/tool/perf/ModelDraw.java
 */
public class ModelDraw {
    static final Path MODELS = Path.of("common/src/main/resources/assets/ashvehicles/bbmodel");
    static final int COLOUR = 0xFFC08040, LIGHT = 0xF000F0, OVERLAY = 0xA0000;

    interface Cubes {
        void draw(PoseStack pose, GeoBone bone, VertexConsumer buffer);
    }

    static final Cubes MESH = (pose, bone, buffer) -> BoneMesh.draw(pose, bone, buffer, LIGHT, OVERLAY, COLOUR);

    public static void main(String[] args) throws Exception {
        // BoneMesh が gbf の有無を訊くので、空の MOD 一覧を置く。
        var mods = ModList.class.getDeclaredMethod("setLoadedMods", List.class);
        mods.setAccessible(true);
        mods.invoke(ModList.of(List.of(), List.of()), List.of());

        Cubes gecko = (pose, bone, buffer) -> new Gecko().renderCubesOfBone(pose, bone, buffer, LIGHT, OVERLAY, COLOUR);
        List<BakedGeoModel> raw = new ArrayList<>();
        List<BakedGeoModel> flat = new ArrayList<>();
        int quads = 0;
        float worst = 0.0F;

        List<Path> files;
        try (Stream<Path> found = Files.walk(MODELS)) {
            files = found.filter(path -> path.toString().endsWith(".bbmodel")).sorted().toList();
        }

        for (Path file : files) {
            BakedGeoModel before = bake(file);
            BakedGeoModel after = bake(file);
            BoneMesh.flatten(after.topLevelBones());

            List<float[]> expected = record(before, gecko);
            // 焼き込んでいない模型（geo.json のパック）・焼き込んだ模型・焼き込んだ模型を GeckoLib/gbf が描く場合。
            for (List<float[]> drawn : List.of(record(before, MESH), record(after, MESH), record(after, gecko))) {
                worst = Math.max(worst, difference(file, expected, drawn));
            }

            quads += expected.size() / 4;
            raw.add(before);
            flat.add(after);
        }

        System.out.printf("%d models, %d quads: same vertices (largest difference %.2g)%n", files.size(), quads, worst);

        try (ByteBufferBuilder memory = new ByteBufferBuilder(1 << 26)) {
            for (int round = 0; round < 3; round++) {
                System.out.printf("all models once: GeckoLib %.2f ms, GeckoLib on flattened %.2f ms, BoneMesh %.2f ms%n",
                        time(raw, gecko, memory), time(flat, gecko, memory), time(flat, MESH, memory));
            }
        }
    }

    static BakedGeoModel bake(Path file) throws Exception {
        try (Reader reader = Files.newBufferedReader(file)) {
            BbModelFile project = new BbModelFile(JsonParser.parseReader(reader).getAsJsonObject(), file.toString());
            Model model = KeyFramesAdapter.GEO_GSON.fromJson(project.geometry("geometry.check").json(), Model.class);

            return BakedModelFactory.getForNamespace("ashvehicles").constructGeoModel(GeometryTree.fromModel(model));
        }
    }

    static PoseStack pose() {
        PoseStack pose = new PoseStack();
        pose.translate(3.0F, -2.0F, 9.0F);
        pose.mulPose(new org.joml.Quaternionf().rotationZYX(0.7F, -1.9F, 0.4F));
        return pose;
    }

    static void draw(PoseStack pose, List<GeoBone> bones, Cubes cubes, VertexConsumer buffer) {
        for (GeoBone bone : bones) {
            pose.pushPose();
            RenderUtil.prepMatrixForBone(pose, bone);
            cubes.draw(pose, bone, buffer);
            draw(pose, bone.getChildBones(), cubes, buffer);
            pose.popPose();
        }
    }

    static List<float[]> record(BakedGeoModel model, Cubes cubes) {
        Recorder recorder = new Recorder();
        draw(pose(), model.topLevelBones(), cubes, recorder);
        return recorder.vertices;
    }

    static float difference(Path file, List<float[]> expected, List<float[]> drawn) {
        if (expected.size() != drawn.size()) {
            throw new AssertionError(file + ": " + expected.size() + " vertices, drew " + drawn.size());
        }

        float worst = 0.0F;

        for (int i = 0; i < expected.size(); i++) {
            for (int j = 0; j < expected.get(i).length; j++) {
                float off = Math.abs(expected.get(i)[j] - drawn.get(i)[j]);

                if (!(off < 1.0E-3F)) {
                    throw new AssertionError(file + ": vertex " + i + " value " + j + " is " + drawn.get(i)[j]
                            + ", GeckoLib writes " + expected.get(i)[j]);
                }

                worst = Math.max(worst, off);
            }
        }

        return worst;
    }

    static double time(List<BakedGeoModel> models, Cubes cubes, ByteBufferBuilder memory) {
        long best = Long.MAX_VALUE;

        for (int i = 0; i < 40; i++) {
            long start = System.nanoTime();

            for (BakedGeoModel model : models) {
                BufferBuilder buffer = new BufferBuilder(memory, VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
                draw(pose(), model.topLevelBones(), cubes, buffer);

                try (var mesh = buffer.build()) {
                    // 書いた分を捨てて次へ。
                }
            }

            best = Math.min(best, System.nanoTime() - start);
        }

        return best / 1.0E6;
    }

    static class Recorder implements VertexConsumer {
        final List<float[]> vertices = new ArrayList<>();

        @Override
        public void addVertex(float x, float y, float z, int colour, float u, float v, int overlay, int light,
                float nx, float ny, float nz) {
            this.vertices.add(new float[] {x, y, z, u, v, nx, ny, nz, colour == COLOUR ? 0 : 1,
                    overlay == OVERLAY ? 0 : 1, light == LIGHT ? 0 : 1});
        }

        @Override public VertexConsumer addVertex(float x, float y, float z) { throw new AssertionError(); }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { throw new AssertionError(); }
        @Override public VertexConsumer setUv(float u, float v) { throw new AssertionError(); }
        @Override public VertexConsumer setUv1(int u, int v) { throw new AssertionError(); }
        @Override public VertexConsumer setUv2(int u, int v) { throw new AssertionError(); }
        @Override public VertexConsumer setNormal(float x, float y, float z) { throw new AssertionError(); }
    }

    /** GeckoLib の既定の描き方そのもの。 */
    static class Gecko implements GeoRenderer<GeoAnimatable> {
        @Override public GeoModel<GeoAnimatable> getGeoModel() { return null; }
        @Override public GeoAnimatable getAnimatable() { return null; }
        @Override public void updateAnimatedTextureFrame(GeoAnimatable animatable) { }
        @Override public void fireCompileRenderLayersEvent() { }
        @Override public boolean firePreRenderEvent(PoseStack pose, BakedGeoModel model, MultiBufferSource source,
                float partialTick, int light) { return true; }
        @Override public void firePostRenderEvent(PoseStack pose, BakedGeoModel model, MultiBufferSource source,
                float partialTick, int light) { }
    }
}
