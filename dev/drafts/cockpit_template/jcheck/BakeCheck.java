import com.ashvehicles.client.model.bbmodel.BbModelFile;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.loading.json.raw.Model;
import software.bernie.geckolib.loading.json.typeadapter.KeyFramesAdapter;
import software.bernie.geckolib.loading.object.BakedModelFactory;
import software.bernie.geckolib.loading.object.GeometryTree;

/** Bakes .bbmodel files the way BbModels.bake does (without the GL texture) and prints what came out. */
public final class BakeCheck {
    public static void main(String[] args) throws Exception {
        int bad = 0;
        for (String arg : args) {
            Path file = Path.of(arg);
            String name = file.getFileName().toString().replace(".bbmodel", "");
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
                BbModelFile project = new BbModelFile(root, arg);
                BbModelFile.Geometry geometry = project.geometry("geometry." + name);
                Model raw = KeyFramesAdapter.GEO_GSON.fromJson(geometry.json(), Model.class);
                BakedGeoModel model = BakedModelFactory.getForNamespace("ashvehicles").constructGeoModel(GeometryTree.fromModel(raw));
                int[] cubes = {0};
                int[] bones = {0};
                for (GeoBone bone : model.topLevelBones()) {
                    count(bone, cubes, bones);
                }
                byte[] png = project.texture();
                java.awt.image.BufferedImage image = png == null ? null : ImageIO.read(new ByteArrayInputStream(png));
                boolean cockpit = model.getBone("cockpit").isPresent();
                System.out.printf("%-10s bones %4d cubes %5d  texture %s  textures used %d  renamed %s  cockpit bone %s  cockpit2 %s%n",
                        name, bones[0], cubes[0], image == null ? "NONE" : image.getWidth() + "x" + image.getHeight(),
                        project.texturesUsed(), project.renamed(), cockpit, model.getBone("cockpit2").isPresent());
            } catch (Exception e) {
                bad++;
                System.out.println(name + " FAILED: " + e);
                e.printStackTrace(System.out);
            }
        }
        System.exit(bad == 0 ? 0 : 1);
    }

    private static void count(GeoBone bone, int[] cubes, int[] bones) {
        bones[0]++;
        cubes[0] += bone.getCubes().size();
        for (GeoBone child : bone.getChildBones()) {
            count(child, cubes, bones);
        }
    }
}
