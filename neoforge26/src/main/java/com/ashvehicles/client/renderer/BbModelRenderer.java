package com.ashvehicles.client.renderer;

import java.io.ByteArrayInputStream;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

import javax.annotation.Nullable;

import com.ashvehicles.client.model.TrackBelt;
import com.ashvehicles.client.model.WheelGround;
import com.ashvehicles.AshVehicles;
import com.ashvehicles.client.CockpitDisplays;
import com.ashvehicles.compat.LegacyRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import com.ashvehicles.entity.TargetDroneEntity;
import com.ashvehicles.entity.RocketEntity;
import com.ashvehicles.data.Definitions;
import com.ashvehicles.weapon.GunStations;
import com.ashvehicles.weapon.WeaponMounts;
import com.ashvehicles.weapon.WeaponDefinition;
import com.ashvehicles.aircraft.AircraftDefinition;
import net.minecraft.world.phys.Vec3;
import com.ashvehicles.entity.AircraftEntity;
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
 * shortcut: draws a machine's bbmodel without GeckoLib, moving its bones by {@link BonePoser}, with the
 * stores on the pylons. Replace it once the GeckoLib 5 models are ported.
 *
 * <p>Blockbench's own coordinates are what GeckoLib ends up drawing, so the quads are taken straight from the file.
 */
public class BbModelRenderer<T extends Entity>
        extends EntityRenderer<T, BbModelRenderer.State> {
    public static class State extends EntityRenderState {
        Model model;
        Matrix4f[] posed;
        Identifier texture;
        final List<Store> stores = new ArrayList<>();
        Quaternionf attitude;
        float sink;
        float scale;
        @Nullable AircraftEntity aircraft;
        float partialTick;
        /** A track link, drawn once at each of {@code links} instead of where it was built. */
        @Nullable Bone link;
        final List<Matrix4f> links = new ArrayList<>();
        /** The hull riding its suspension. */
        @Nullable com.ashvehicles.vehicle.Ride ride;
    }

    /** Position, normal and texture coordinate of four corners. */
    public record Quad(Vector3f[] at, float[][] uv, Vector3f normal) {
    }

    /** A rack, weapon or pod hanging on the machine; {@code at} is the definition's machine coordinate. */
    private record Store(Model model, Matrix4f[] posed, Vec3 at, float yaw, float pitch) {
    }

    private static final Map<Identifier, Boolean> LIVERIES = new HashMap<>();

    /** A group of the file, in Blockbench's units: its own cubes, turning about {@code pivot}. */
    public static final class Bone {
        public final String name;
        public final Vector3f pivot;
        public final Vector3f rest;
        @Nullable public final Bone parent;
        public final List<Quad> quads = new ArrayList<>();
        final List<Bone> children = new ArrayList<>();
        /** From the pivot to the middle of everything it carries; BonePoser fills it in when first asked. */
        @Nullable Vector3f bore;

        Bone(String name, Vector3f pivot, Vector3f rest, @Nullable Bone parent) {
            this.name = name;
            this.pivot = pivot;
            this.rest = rest;
            this.parent = parent;

            if (parent != null) {
                parent.children.add(this);
            }
        }
    }

    /** {@code bones} lists every parent before its children. */
    public record Model(Identifier texture, List<Bone> bones, Map<String, Bone> named,
            Map<String, JsonObject> animations) {
    }

    private static final Map<Identifier, Model> MODELS = new HashMap<>();
    /** Stores hang still, so one pose serves every copy. */
    private static final Map<Model, Matrix4f[]> RESTING = new IdentityHashMap<>();

    /** What one kind of entity puts in the state: model, texture, pose, attitude, scale and sink. */
    private interface Read<T> {
        void read(T entity, State state, float partialTick);
    }

    private final Read<T> read;

    private BbModelRenderer(EntityRendererProvider.Context context, Read<T> read) {
        super(context);
        this.read = read;
    }

    public static <T extends VehicleEntityBase> BbModelRenderer<T> machine(EntityRendererProvider.Context context,
            Function<T, Float> scale, BiFunction<T, Float, Float> sink, BonePoser.Posing<T> posing) {
        return new BbModelRenderer<>(context, (machine, state, partialTick) -> {
            state.model = model("entity", state.entityType.builtInRegistryHolder().key().identifier());
            state.texture = state.model.texture();
            state.attitude = machine.getAttitude(partialTick);
            state.scale = scale.apply(machine);
            state.sink = sink.apply(machine, partialTick);

            BonePoser poser = new BonePoser(state.model);
            posing.pose(poser, machine, partialTick);
            state.posed = poser.matrices();

            if (machine instanceof AircraftEntity aircraft) {
                state.aircraft = aircraft;
                state.partialTick = partialTick;
                livery(aircraft, state);
                stores(aircraft, state);
            }

            if (machine instanceof com.ashvehicles.entity.GroundVehicleEntity vehicle) {
                tracks(vehicle, state, partialTick);
            }
        });
    }

    /** A rocket, missile or bomb: the weapon's own model, nose along its path. */
    public static BbModelRenderer<RocketEntity> rocket(EntityRendererProvider.Context context) {
        return new BbModelRenderer<>(context, (rocket, state, partialTick) -> {
            loose(state, rocket.getWeaponId(), rocket.travel(partialTick));

            if (rocket.isDud()) {
                state.attitude.rotateZ(rocket.spin(partialTick));
            }

            BonePoser poser = new BonePoser(state.model);
            BonePoser.wings(poser, rocket.flightTime(partialTick));
            state.posed = poser.matrices();
        });
    }

    public static BbModelRenderer<TargetDroneEntity> drone(EntityRendererProvider.Context context) {
        return new BbModelRenderer<>(context, (drone, state, partialTick) -> {
            loose(state, Identifier.fromNamespaceAndPath(AshVehicles.MODID, "target_drone"),
                    drone.travel(partialTick));
            state.attitude.rotateZ(drone.roll(partialTick) * Mth.DEG_TO_RAD);
            state.posed = new BonePoser(state.model).matrices();
        });
    }

    private static void loose(State state, Identifier weapon, Vec3 travel) {
        state.model = weaponModel("weapon", weapon);
        state.texture = state.model.texture();
        state.scale = 1.0F;
        state.sink = 0.0F;
        state.attitude = new Quaternionf();

        if (travel.lengthSqr() > 1.0E-8) {
            state.attitude.rotateY((float) Math.atan2(travel.x, travel.z))
                    .rotateX((float) -Math.atan2(travel.y, Math.sqrt(travel.x * travel.x + travel.z * travel.z)));
        }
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
    public void extractRenderState(T entity, State state, float partialTick) {
        super.extractRenderState(entity, state, partialTick);
        state.stores.clear();
        state.aircraft = null;
        state.link = null;
        state.links.clear();
        state.ride = null;
        this.read.read(entity, state, partialTick);
    }

    static Model model(String folder, Identifier id) {
        return MODELS.computeIfAbsent(Identifier.fromNamespaceAndPath(id.getNamespace(),
                "bbmodel/" + folder + "/" + id.getPath() + ".bbmodel"), BbModelRenderer::load);
    }

    /** A hand-drawn sheet at textures/entity/&lt;machine&gt;/&lt;livery&gt;.png stands in for the model's own. */
    private static void livery(AircraftEntity aircraft, State state) {
        if (aircraft.getLivery().isEmpty()) {
            return;
        }

        Identifier id = state.entityType.builtInRegistryHolder().key().identifier();
        Identifier painted = Identifier.fromNamespaceAndPath(id.getNamespace(),
                "textures/entity/" + id.getPath() + "/" + aircraft.getLivery() + ".png");

        if (LIVERIES.computeIfAbsent(painted,
                file -> Minecraft.getInstance().getResourceManager().getResource(file).isPresent())) {
            state.texture = painted;
        }
    }

    private static void stores(AircraftEntity aircraft, State state) {
        List<AircraftDefinition.Hardpoint> hardpoints = aircraft.getStats().hardpoints();
        WeaponMounts weapons = aircraft.getWeapons();
        GunStations stations = aircraft.getStations();

        for (int slot = 0; slot < Math.min(hardpoints.size(), weapons.mounts().size()); slot++) {
            AircraftDefinition.Hardpoint hardpoint = hardpoints.get(slot);
            WeaponMounts.Mount mount = weapons.mounts().get(slot);

            if (hardpoint.isFixed()) {
                continue;
            }

            if (mount.equipment() != null) {
                state.stores.add(store("equipment", mount.equipment(), hardpoint.pos(), 0.0F, 0.0F));
                continue;
            }

            // A shut bay hides what is inside it.
            if (mount.rack() == null || hardpoint.internal() && aircraft.hasBay() && !aircraft.isBayOpen()
                    && aircraft.isBaySettled()) {
                continue;
            }

            state.stores.add(store("rack", mount.rack(), hardpoint.pos(), 0.0F, 0.0F));

            for (int place = 0; place < mount.loads().size(); place++) {
                WeaponMounts.Load load = mount.loads().get(place);

                if (load.isEmpty() || load.ammo() <= 0 && Definitions.weapon(load.weapon()).leavesRail()) {
                    continue;
                }

                int station = stations.stationForSlot(slot);
                boolean laid = station != GunStations.NONE
                        && Definitions.weapon(load.weapon()).type() == WeaponDefinition.Type.GUN;

                state.stores.add(store("weapon", load.weapon(), weapons.placeOf(slot, place),
                        laid ? stations.yawOf(station) : 0.0F, laid ? stations.pitchOf(station) : 0.0F));
            }
        }
    }

    /** A store's model, or the plain stand-in of its kind when it has no bbmodel. */
    static Model weaponModel(String folder, Identifier id) {
        Model model = model(folder, id);

        return model.bones().isEmpty()
                ? model(folder, Identifier.fromNamespaceAndPath(AshVehicles.MODID, "default")) : model;
    }

    private static Store store(String folder, Identifier id, Vec3 at, float yaw, float pitch) {
        Model model = weaponModel(folder, id);

        return new Store(model, RESTING.computeIfAbsent(model, rest -> new BonePoser(rest).matrices()), at, yaw, pitch);
    }

    @Override
    public void submit(State state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera) {
        super.submit(state, poseStack, collector, camera);
        AircraftEntity aircraft = state.aircraft;

        if (aircraft != null) {
            LegacyRenderer.draw(collector, buffers -> {
                AfterburnerPlume.draw(aircraft, state.partialTick, poseStack, buffers);
                NavLights.draw(aircraft, state.partialTick, poseStack, buffers);
                CockpitDisplays.draw(aircraft, state.partialTick, poseStack, buffers);
                CockpitDisplays.drawHud(aircraft, state.partialTick, poseStack, buffers);
            });
        }

        Model model = state.model;

        if (model.bones().isEmpty()) {
            return;
        }

        int light = state.lightCoords;
        Matrix4f[] posed = state.posed;
        // An outlined machine is drawn a second time by the game, which needs its vertices.
        boolean batched = BoneBatches.isRecording() && !state.appearsGlowing();

        for (Store store : state.stores) {
            Model hung = store.model();

            poseStack.pushPose();
            poseStack.mulPose(state.attitude);
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
            poseStack.translate(store.at().x, store.at().y, -store.at().z);
            poseStack.mulPose(Axis.YP.rotationDegrees(-store.yaw()));
            poseStack.mulPose(Axis.XP.rotationDegrees(store.pitch()));

            if (batched) {
                BoneBatches.add(hung, hung.texture(), store.posed(), poseStack.last(), light);
            } else {
                collector.submitCustomGeometry(poseStack, RenderTypes.entityCutout(hung.texture()),
                        (pose, consumer) -> draw(hung, store.posed(), pose, consumer, light));
            }

            poseStack.popPose();
        }
        poseStack.pushPose();
        poseStack.translate(0.0F, -state.sink, 0.0F);
        poseStack.mulPose(state.attitude);
        if (state.ride != null) {
            poseStack.translate(0.0F, state.ride.heave(), 0.0F);
            poseStack.mulPose(Axis.XP.rotationDegrees(-state.ride.pitch()));
            poseStack.mulPose(Axis.ZP.rotationDegrees(state.ride.lean()));
        }
        poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
        poseStack.scale(state.scale, state.scale, state.scale);

        if (batched) {
            BoneBatches.add(model, state.texture, posed, poseStack.last(), light);

            for (Matrix4f at : state.links) {
                BoneBatches.add(state.link, state.texture, at, poseStack.last(), light);
            }

            poseStack.popPose();

            return;
        }

        collector.submitCustomGeometry(poseStack, RenderTypes.entityCutout(state.texture),
                (pose, consumer) -> draw(model, posed, pose, consumer, light));
        if (state.link != null) {
            Bone link = state.link;
            List<Matrix4f> links = List.copyOf(state.links);

            collector.submitCustomGeometry(poseStack, RenderTypes.entityCutout(state.texture), (pose, consumer) -> {
                for (Matrix4f at : links) {
                    emit(link, at, pose, consumer, light);
                }
            });
        }
        poseStack.popPose();
    }

    private static void tracks(com.ashvehicles.entity.GroundVehicleEntity vehicle, State state, float partialTick) {
        com.ashvehicles.vehicle.Ride ride = vehicle.getRide(partialTick);
        state.ride = ride.isLevel() ? null : ride;
        com.ashvehicles.vehicle.VehicleChassis.Model setup = vehicle.getStats().model();

        for (int index = 0; index < state.model.bones().size(); index++) {
            Bone bone = state.model.bones().get(index);

            if (!TrackBelt.isLink(setup, bone)) {
                continue;
            }

            Matrix4f parent = bone.parent == null ? new Matrix4f().scaling(1.0F / 16.0F)
                    : new Matrix4f(state.posed[state.model.bones().indexOf(bone.parent)]);

            if (TrackBelt.draw(state.model, setup, bone, vehicle.getWheelAngle(partialTick, false),
                    vehicle.getWheelAngle(partialTick, true), ride,
                    vehicle.getStats().suspension().travel(), WheelGround.of(vehicle), partialTick,
                    local -> state.links.add(new Matrix4f(parent).mul(local)))) {
                state.link = bone;
                // Nothing left to draw where the one link was built.
                state.posed[index] = new Matrix4f().scaling(0.0F);
            }
        }
    }

    static void draw(Model model, Matrix4f[] posed, PoseStack.Pose pose, VertexConsumer consumer,
            int light) {
        for (int index = 0; index < posed.length; index++) {
            emit(model.bones().get(index), posed[index], pose, consumer, light);
        }
    }

    private static void emit(Bone bone, Matrix4f posed, PoseStack.Pose pose, VertexConsumer consumer, int light) {
        Vector3f at = new Vector3f();
        Vector3f normal = new Vector3f();

        for (Quad quad : bone.quads) {
            posed.transformDirection(quad.normal(), normal).normalize();

            for (int corner = 0; corner < 4; corner++) {
                posed.transformPosition(quad.at()[corner], at);
                consumer.addVertex(pose, at.x, at.y, at.z).setColor(-1)
                        .setUv(quad.uv()[corner][0], quad.uv()[corner][1]).setOverlay(OverlayTexture.NO_OVERLAY)
                        .setLight(light).setNormal(pose, normal.x, normal.y, normal.z);
            }
        }
    }

    private static Model load(Identifier file) {
        Identifier texture = Identifier.fromNamespaceAndPath(file.getNamespace(),
                "textures/bbmodel_static/" + file.getPath().replace(".bbmodel", ".png"));
        List<Bone> bones = new ArrayList<>();
        Map<String, Bone> named = new HashMap<>();
        Map<String, JsonObject> animations = new HashMap<>();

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

            Bone loose = new Bone("", new Vector3f(), new Vector3f(), null);
            bones.add(loose);
            walk(root.getAsJsonArray("outliner"), loose, elements, groups, skin, wide, tall, bones, named);

            if (root.has("animations")) {
                root.getAsJsonArray("animations").forEach(animation -> animations.put(
                        animation.getAsJsonObject().get("name").getAsString(), animation.getAsJsonObject()));
            }
        } catch (Exception exception) {
            AshVehicles.LOGGER.error("Cannot draw {}", file, exception);
            bones.clear();
        }

        return new Model(texture, bones, named, animations);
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

    private static void walk(JsonArray nodes, Bone parent, Map<String, JsonObject> elements,
            Map<String, JsonObject> groups, int skin, float wide, float tall, List<Bone> bones,
            Map<String, Bone> named) {
        for (JsonElement node : nodes) {
            if (node.isJsonObject()) {
                JsonObject group = node.getAsJsonObject();
                // Blockbench 5 keeps a group's name and pivot in "groups" and leaves only its id in the outliner.
                JsonObject kept = group.has("uuid") ? groups.get(group.get("uuid").getAsString()) : null;
                JsonObject own = kept != null ? kept : group;
                String name = own.has("name") ? own.get("name").getAsString() : "bone";

                // The same renaming as BbModelFile: later groups of one name get _2, _3.
                String unique = name;

                for (int next = 2; named.containsKey(unique); next++) {
                    unique = name + "_" + next;
                }

                Bone bone = new Bone(unique, own.has("origin") ? vector(own, "origin") : new Vector3f(),
                        own.has("rotation") ? vector(own, "rotation") : new Vector3f(), parent);
                bones.add(bone);
                named.put(unique, bone);
                walk(group.getAsJsonArray("children"), bone, elements, groups, skin, wide, tall, bones, named);
                continue;
            }

            JsonObject element = elements.get(node.getAsString());

            if (element == null || element.has("visibility") && !element.get("visibility").getAsBoolean()) {
                continue;
            }

            String type = element.has("type") ? element.get("type").getAsString() : "cube";

            if (type.equals("cube")) {
                cube(element, turned(new Matrix4f(), element), skin, wide, tall, parent.quads);
            } else if (type.equals("mesh")) {
                mesh(element, new Matrix4f(), skin, wide, tall, parent.quads);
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
