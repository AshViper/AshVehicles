package com.ashvehicles.client.renderer;

import java.io.ByteArrayInputStream;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import javax.annotation.Nullable;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.VehicleEntityBase;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * shortcut: draws a machine's bbmodel as it was saved, without GeckoLib: nothing on it moves (gear, surfaces,
 * turret, wheels), no weapons on the pylons, no liveries. Replace it once the GeckoLib 5 models are ported.
 *
 * <p>Blockbench's own coordinates are what GeckoLib ends up drawing, so the quads are taken straight from the file.
 */
public class StaticModelRenderer<T extends VehicleEntityBase>
        extends EntityRenderer<T, StaticModelRenderer.State> {
    public static class State extends EntityRenderState {
        Model model;
        Quaternionf attitude;
        float sink;
        float scale;
    }

    /** Position, normal and texture coordinate of four corners. */
    private record Quad(Vector3f[] at, float[][] uv, Vector3f normal) {
    }

    private record Model(Identifier texture, List<Quad> quads) {
    }

    private static final Map<Identifier, Model> MODELS = new HashMap<>();
    private final Function<T, Float> scale;
    private final Function<T, Float> sink;

    public StaticModelRenderer(EntityRendererProvider.Context context, Function<T, Float> scale,
            Function<T, Float> sink) {
        super(context);
        this.scale = scale;
        this.sink = sink;
    }

    @Override
    public State createRenderState() {
        return new State();
    }

    @Override
    public boolean shouldRender(T machine, Frustum frustum, double x, double y, double z) {
        // The model reaches far past the entity's box; let the game cull by distance alone.
        return machine.shouldRender(x, y, z);
    }

    @Override
    public void extractRenderState(T machine, State state, float partialTick) {
        super.extractRenderState(machine, state, partialTick);
        state.model = MODELS.computeIfAbsent(state.entityType.builtInRegistryHolder().key().identifier(),
                StaticModelRenderer::load);
        state.attitude = machine.getAttitude(partialTick);
        state.scale = this.scale.apply(machine);
        state.sink = this.sink.apply(machine);
    }

    @Override
    public void submit(State state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera) {
        super.submit(state, poseStack, collector, camera);
        Model model = state.model;

        if (model.quads().isEmpty()) {
            return;
        }

        int light = state.lightCoords;
        poseStack.pushPose();
        poseStack.translate(0.0F, -state.sink, 0.0F);
        poseStack.mulPose(state.attitude);
        poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
        poseStack.scale(state.scale, state.scale, state.scale);
        collector.submitCustomGeometry(poseStack, RenderTypes.entityCutout(model.texture()),
                (pose, consumer) -> draw(model, pose, consumer, light));
        poseStack.popPose();
    }

    private static void draw(Model model, PoseStack.Pose pose, VertexConsumer consumer, int light) {
        for (Quad quad : model.quads()) {
            for (int corner = 0; corner < 4; corner++) {
                Vector3f at = quad.at()[corner];
                consumer.addVertex(pose, at.x, at.y, at.z).setColor(-1)
                        .setUv(quad.uv()[corner][0], quad.uv()[corner][1]).setOverlay(OverlayTexture.NO_OVERLAY)
                        .setLight(light).setNormal(pose, quad.normal().x, quad.normal().y, quad.normal().z);
            }
        }
    }

    private static Model load(Identifier machine) {
        Identifier file = Identifier.fromNamespaceAndPath(machine.getNamespace(),
                "bbmodel/entity/" + machine.getPath() + ".bbmodel");
        Identifier texture = Identifier.fromNamespaceAndPath(machine.getNamespace(),
                "textures/bbmodel_static/" + machine.getPath() + ".png");
        List<Quad> quads = new ArrayList<>();

        try (Reader reader = Minecraft.getInstance().getResourceManager().openAsReader(file)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            // The embedded picture most faces use is the machine's skin.
            int skin = skin(root);
            JsonObject picture = root.getAsJsonArray("textures").get(skin).getAsJsonObject();
            String source = picture.get("source").getAsString();
            NativeImage image = NativeImage.read(new ByteArrayInputStream(
                    Base64.getDecoder().decode(source.substring(source.indexOf(',') + 1))));
            Minecraft.getInstance().getTextureManager().register(texture,
                    new DynamicTexture(texture::toString, image));

            JsonObject resolution = root.getAsJsonObject("resolution");
            float wide = (picture.has("uv_width") ? picture : resolution)
                    .get(picture.has("uv_width") ? "uv_width" : "width").getAsFloat();
            float tall = (picture.has("uv_height") ? picture : resolution)
                    .get(picture.has("uv_height") ? "uv_height" : "height").getAsFloat();

            Map<String, JsonObject> elements = new HashMap<>();
            root.getAsJsonArray("elements").forEach(element -> elements.put(
                    element.getAsJsonObject().get("uuid").getAsString(), element.getAsJsonObject()));
            Map<String, JsonObject> groups = new HashMap<>();

            if (root.has("groups")) {
                root.getAsJsonArray("groups").forEach(group -> groups.put(
                        group.getAsJsonObject().get("uuid").getAsString(), group.getAsJsonObject()));
            }

            walk(root.getAsJsonArray("outliner"), new Matrix4f().scaling(1.0F / 16.0F), elements, groups,
                    skin, wide, tall, quads);
        } catch (Exception exception) {
            AshVehicles.LOGGER.error("Cannot draw {}", file, exception);
            quads.clear();
        }

        return new Model(texture, quads);
    }

    private static int skin(JsonObject root) {
        Map<Integer, Integer> uses = new HashMap<>();

        for (JsonElement element : root.getAsJsonArray("elements")) {
            if (!element.getAsJsonObject().has("faces")) {
                continue;
            }

            for (var face : element.getAsJsonObject().getAsJsonObject("faces").entrySet()) {
                JsonElement used = face.getValue().getAsJsonObject().get("texture");

                if (used != null && !used.isJsonNull()) {
                    uses.merge(used.getAsInt(), 1, Integer::sum);
                }
            }
        }

        return uses.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(0);
    }

    private static void walk(JsonArray nodes, Matrix4f parent, Map<String, JsonObject> elements,
            Map<String, JsonObject> groups, int skin, float wide, float tall, List<Quad> quads) {
        for (JsonElement node : nodes) {
            if (node.isJsonObject()) {
                JsonObject group = node.getAsJsonObject();
                // Blockbench 5 keeps a group's pivot in "groups" and leaves only its id in the outliner.
                JsonObject kept = group.has("uuid") ? groups.get(group.get("uuid").getAsString()) : null;
                JsonObject pivot = kept != null ? kept : group;
                walk(group.getAsJsonArray("children"), turned(parent, pivot), elements, groups, skin, wide, tall,
                        quads);
                continue;
            }

            JsonObject element = elements.get(node.getAsString());

            if (element == null || element.has("visibility") && !element.get("visibility").getAsBoolean()) {
                continue;
            }

            String type = element.has("type") ? element.get("type").getAsString() : "cube";

            if (type.equals("cube")) {
                cube(element, turned(parent, element), skin, wide, tall, quads);
            } else if (type.equals("mesh")) {
                mesh(element, parent, skin, wide, tall, quads);
            }
        }
    }

    /** {@code parent} with the node's own turn about its origin, in Blockbench's Z, Y, X order. */
    private static Matrix4f turned(Matrix4f parent, JsonObject node) {
        Matrix4f matrix = new Matrix4f(parent);

        if (node.has("rotation")) {
            Vector3f turn = vector(node, "rotation");
            Vector3f origin = node.has("origin") ? vector(node, "origin") : new Vector3f();
            matrix.translate(origin)
                    .rotateZ((float) Math.toRadians(turn.z))
                    .rotateY((float) Math.toRadians(turn.y))
                    .rotateX((float) Math.toRadians(turn.x))
                    .translate(origin.negate());
        }

        return matrix;
    }

    private static Vector3f vector(JsonObject object, String key) {
        JsonArray array = object.getAsJsonArray(key);
        return new Vector3f(array.get(0).getAsFloat(), array.get(1).getAsFloat(), array.get(2).getAsFloat());
    }

    /** Corners of each face as top left, bottom left, bottom right, top right seen from outside; 0 = from, 1 = to. */
    private static final Map<String, int[][]> FACES = Map.of(
            "north", new int[][] {{1, 1, 0}, {1, 0, 0}, {0, 0, 0}, {0, 1, 0}},
            "south", new int[][] {{0, 1, 1}, {0, 0, 1}, {1, 0, 1}, {1, 1, 1}},
            "east", new int[][] {{1, 1, 1}, {1, 0, 1}, {1, 0, 0}, {1, 1, 0}},
            "west", new int[][] {{0, 1, 0}, {0, 0, 0}, {0, 0, 1}, {0, 1, 1}},
            "up", new int[][] {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}},
            "down", new int[][] {{0, 0, 1}, {0, 0, 0}, {1, 0, 0}, {1, 0, 1}});

    private static void cube(JsonObject element, Matrix4f matrix, int skin, float wide, float tall,
            List<Quad> quads) {
        float grow = element.has("inflate") ? element.get("inflate").getAsFloat() : 0.0F;
        Vector3f[] ends = {vector(element, "from").sub(grow, grow, grow), vector(element, "to").add(grow, grow, grow)};

        // A box-UV cube keeps only its offset in the sheet; the faces' own uv may be left at zero.
        boolean box = element.has("box_uv") && element.get("box_uv").getAsBoolean();

        for (var entry : element.getAsJsonObject("faces").entrySet()) {
            JsonObject face = entry.getValue().getAsJsonObject();
            int[][] corners = FACES.get(entry.getKey());

            if (corners == null || !usesSkin(face, skin)) {
                continue;
            }

            float[] uv = box ? boxUv(element, entry.getKey()) : floats(face.getAsJsonArray("uv"));
            float u0 = uv[0] / wide;
            float v0 = uv[1] / tall;
            float u1 = uv[2] / wide;
            float v1 = uv[3] / tall;
            float[][] picture = {{u0, v0}, {u0, v1}, {u1, v1}, {u1, v0}};
            int turns = face.has("rotation") ? face.get("rotation").getAsInt() / 90 : 0;
            Vector3f[] at = new Vector3f[4];
            float[][] mapped = new float[4][];

            for (int corner = 0; corner < 4; corner++) {
                int[] pick = corners[corner];
                at[corner] = matrix.transformPosition(new Vector3f(ends[pick[0]].x, ends[pick[1]].y,
                        ends[pick[2]].z));
                mapped[corner] = picture[(corner + turns) % 4];
            }

            add(quads, at, mapped);
        }
    }

    private static float[] floats(JsonArray uv) {
        return new float[] {uv.get(0).getAsFloat(), uv.get(1).getAsFloat(), uv.get(2).getAsFloat(),
                uv.get(3).getAsFloat()};
    }

    /** Blockbench's box unwrap: {u0, v0, u1, v1} of one face, from the cube's whole-pixel size. */
    private static float[] boxUv(JsonObject element, String side) {
        Vector3f size = vector(element, "to").sub(vector(element, "from"));
        float x = (float) Math.floor(size.x + 1.0E-4F);
        float y = (float) Math.floor(size.y + 1.0E-4F);
        float z = (float) Math.floor(size.z + 1.0E-4F);
        boolean mirror = element.has("mirror_uv") && element.get("mirror_uv").getAsBoolean();

        if (mirror) {
            side = side.equals("east") ? "west" : side.equals("west") ? "east" : side;
        }

        // left, top, width, height in the unwrap
        float[] at = switch (side) {
            case "east" -> new float[] {0, z, z, y};
            case "north" -> new float[] {z, z, x, y};
            case "west" -> new float[] {z + x, z, z, y};
            case "south" -> new float[] {2 * z + x, z, x, y};
            case "up" -> new float[] {z + x, z, -x, -z};
            default -> new float[] {z + 2 * x, 0, -x, z};
        };
        JsonArray offset = element.has("uv_offset") ? element.getAsJsonArray("uv_offset") : null;
        float u = at[0] + (offset == null ? 0 : offset.get(0).getAsFloat());
        float v = at[1] + (offset == null ? 0 : offset.get(1).getAsFloat());

        return mirror ? new float[] {u + at[2], v, u, v + at[3]} : new float[] {u, v, u + at[2], v + at[3]};
    }

    private static void mesh(JsonObject element, Matrix4f parent, int skin, float wide, float tall,
            List<Quad> quads) {
        // A mesh's vertices are about its origin, turned by its rotation.
        Matrix4f matrix = new Matrix4f(parent);

        if (element.has("origin")) {
            matrix.translate(vector(element, "origin"));
        }

        if (element.has("rotation")) {
            Vector3f turn = vector(element, "rotation");
            matrix.rotateZ((float) Math.toRadians(turn.z))
                    .rotateY((float) Math.toRadians(turn.y))
                    .rotateX((float) Math.toRadians(turn.x));
        }

        JsonObject vertices = element.getAsJsonObject("vertices");

        for (var entry : element.getAsJsonObject("faces").entrySet()) {
            JsonObject face = entry.getValue().getAsJsonObject();
            JsonArray names = face.getAsJsonArray("vertices");

            if (names.size() < 3 || names.size() > 4 || !usesSkin(face, skin)) {
                continue;
            }

            record Corner(Vector3f at, float[] uv) {
            }

            List<Corner> corners = new ArrayList<>();
            Vector3f middle = new Vector3f();

            for (JsonElement name : names) {
                Vector3f at = matrix.transformPosition(vector(vertices, name.getAsString()));
                JsonArray uv = face.getAsJsonObject("uv").getAsJsonArray(name.getAsString());
                corners.add(new Corner(at,
                        new float[] {uv.get(0).getAsFloat() / wide, uv.get(1).getAsFloat() / tall}));
                middle.add(at);
            }

            // Blockbench does not keep the corners in ring order: sort them round the middle of the face.
            middle.div(corners.size());
            Vector3f first = new Vector3f(corners.get(0).at()).sub(middle);
            Vector3f normal = new Vector3f(first).cross(new Vector3f(corners.get(1).at()).sub(middle)).normalize();
            corners.sort(Comparator.comparingDouble(corner -> {
                Vector3f out = new Vector3f(corner.at()).sub(middle);
                return Math.atan2(new Vector3f(first).cross(out).dot(normal), first.dot(out));
            }));

            Vector3f[] at = new Vector3f[4];
            float[][] mapped = new float[4][];

            for (int corner = 0; corner < 4; corner++) {
                Corner one = corners.get(Math.min(corner, corners.size() - 1));
                at[corner] = one.at();
                mapped[corner] = one.uv();
            }

            add(quads, at, mapped);
        }
    }

    private static boolean usesSkin(JsonObject face, int skin) {
        @Nullable JsonElement texture = face.get("texture");
        return texture != null && !texture.isJsonNull() && texture.getAsInt() == skin;
    }

    private static void add(List<Quad> quads, Vector3f[] at, float[][] uv) {
        Vector3f normal = new Vector3f(at[2]).sub(at[0]).cross(new Vector3f(at[3]).sub(at[1]));

        if (normal.lengthSquared() > 1.0E-12F) {
            quads.add(new Quad(at, uv, normal.normalize()));
        }
    }
}
