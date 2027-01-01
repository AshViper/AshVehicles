package com.ashvehicles.client.renderer;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalInt;

import javax.annotation.Nullable;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.client.model.BoneStream;
import com.ashvehicles.compat.EventBusSubscriber;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/**
 * 1.21.1's BoneInstances on 26.1: every bone's faces go to the GPU once, a frame only gathers where each copy stands,
 * and copies of one bone in one skin are one draw call.
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class BoneBatches {
    /** As {@link BoneStream} wants them. The shader reads the rows and the light as RGBA8 texels, one per int. */
    private static final int INSTANCE_INTS = BoneStream.INSTANCE_INTS;

    public static final RenderPipeline PIPELINE = RenderPipeline.builder(RenderPipelines.ENTITY_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath(AshVehicles.MODID, "pipeline/bones"))
            .withVertexShader(Identifier.fromNamespaceAndPath(AshVehicles.MODID, "core/bones"))
            .withShaderDefine("ALPHA_CUTOUT", 0.1F)
            .withShaderDefine("PER_FACE_LIGHTING")
            .withShaderDefine("NO_OVERLAY")
            .withUniform("Instances", UniformType.TEXEL_BUFFER, TextureFormat.RGBA8)
            .withCull(false)
            .build();

    private static final class Batch {
        private final BbModelRenderer.Bone bone;
        private int[] data = new int[INSTANCE_INTS * 4];
        private int count;

        private Batch(BbModelRenderer.Bone bone) {
            this.bone = bone;
        }
    }

    private static final Map<Identifier, Map<BbModelRenderer.Bone, Batch>> BATCHES = new HashMap<>();
    private static final Map<BbModelRenderer.Bone, GpuBuffer> MESHES = new IdentityHashMap<>();
    private static final Map<BbModelRenderer.Bone, BoneStream.Mesh> STREAMED = new IdentityHashMap<>();
    private static final Map<Identifier, RenderSetup> SKINS = new HashMap<>();
    /** -Dashvehicles.gpuBones=false compares against the game's own buffers. */
    private static final boolean WANTED = !"false".equals(System.getProperty("ashvehicles.gpuBones"));
    @Nullable
    private static final MethodHandle SHADER_PACK = shaderPack();
    @Nullable
    private static final MethodHandle ENTITY_ID = entityId();
    private static boolean recording;
    /** A shader pack is on: its own program draws the copies, through {@link PackBones}. */
    private static boolean packed;

    private BoneBatches() {
    }

    @SubscribeEvent
    static void begin(RenderLevelStageEvent.AfterOpaqueBlocks event) {
        begin(shaderPackInUse());
    }

    /** Also around the entities of a shader pack's shadow map, where no stage event comes (ShadowPassMixin26). */
    public static void begin(boolean pack) {
        // A frame that died half way leaves its copies behind.
        BATCHES.values().forEach(skin -> skin.values().forEach(batch -> batch.count = 0));
        packed = pack;
        recording = WANTED && (!pack || BoneStream.ready());
    }

    @SubscribeEvent
    static void end(RenderLevelStageEvent.AfterOpaqueFeatures event) {
        end();
    }

    public static void end() {
        if (recording) {
            recording = false;
            draw();
        }
    }

    static boolean isRecording() {
        return recording;
    }

    static void add(BbModelRenderer.Model model, Identifier texture, Matrix4f[] posed, PoseStack.Pose pose,
            int light) {
        for (int index = 0; index < posed.length; index++) {
            add(model.bones().get(index), texture, posed[index], pose, light);
        }
    }

    static void add(BbModelRenderer.Bone bone, Identifier texture, Matrix4f posed, PoseStack.Pose pose, int light) {
        if (bone.quads.isEmpty()) {
            return;
        }

        Batch batch = BATCHES.computeIfAbsent(texture, key -> new IdentityHashMap<>())
                .computeIfAbsent(bone, Batch::new);
        int at = batch.count++ * INSTANCE_INTS;

        if (at == batch.data.length) {
            batch.data = Arrays.copyOf(batch.data, at * 2);
        }

        Matrix4f whole = pose.pose().mul(posed, new Matrix4f());
        int[] data = batch.data;

        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 4; column++) {
                data[at++] = Float.floatToRawIntBits(whole.get(column, row));
            }
        }

        data[at] = -1;
        data[at + 1] = light;
        data[at + 2] = OverlayTexture.NO_OVERLAY;
        data[at + 3] = packed ? shaderEntity() & 0xFFFF : 0;
        data[at + 4] = 0;
    }

    private static void draw() {
        List<Batch> batches = new ArrayList<>();
        List<Identifier> skins = new ArrayList<>();
        List<DynamicUniforms.Transform> transforms = new ArrayList<>();
        Matrix4f view = new Matrix4f(RenderSystem.getModelViewMatrix());
        int copies = 0;
        int quads = 0;

        for (var skin : BATCHES.entrySet()) {
            for (Batch batch : skin.getValue().values()) {
                if (batch.count > 0) {
                    batches.add(batch);
                    skins.add(skin.getKey());
                    transforms.add(new DynamicUniforms.Transform(view, new Vector4f(1.0F), new Vector3f(copies, 0, 0),
                            new Matrix4f()));
                    copies += batch.count;
                    quads = Math.max(quads, batch.bone.quads.size());
                }
            }
        }

        if (batches.isEmpty()) {
            return;
        }

        // shortcut: one texel buffer for the frame, good for 3800 copies on the smallest limit OpenGL allows and
        // millions on real cards; split it if a driver ever reports the former.
        ByteBuffer bytes = ByteBuffer.allocateDirect(copies * INSTANCE_INTS * 4).order(ByteOrder.nativeOrder());

        for (Batch batch : batches) {
            bytes.asIntBuffer().put(batch.data, 0, batch.count * INSTANCE_INTS);
            bytes.position(bytes.position() + batch.count * INSTANCE_INTS * 4);
        }

        bytes.flip();

        if (packed) {
            List<BoneStream.Copies<Identifier>> drawn = new ArrayList<>(batches.size());

            for (int index = 0; index < batches.size(); index++) {
                Batch batch = batches.get(index);
                drawn.add(new BoneStream.Copies<>(STREAMED.computeIfAbsent(batch.bone, BoneBatches::stream),
                        skins.get(index), batch.count));
                batch.count = 0;
            }

            PackBones.draw(drawn, bytes.asIntBuffer());

            return;
        }

        batches.forEach(batch -> MESHES.computeIfAbsent(batch.bone, BoneBatches::upload));

        GpuBufferSlice[] offsets = RenderSystem.getDynamicUniforms()
                .writeTransforms(transforms.toArray(DynamicUniforms.Transform[]::new));
        RenderSystem.AutoStorageIndexBuffer order = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
        GpuBuffer indices = order.getBuffer(quads * 6);
        RenderTarget target = Minecraft.getInstance().getMainRenderTarget();

        try (GpuBuffer instances = RenderSystem.getDevice().createBuffer(() -> "AshVehicles bones",
                GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, bytes);
                RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                        () -> "AshVehicles bones", target.getColorTextureView(), OptionalInt.empty(),
                        target.getDepthTextureView(), OptionalDouble.empty())) {
            pass.setPipeline(PIPELINE);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("Instances", instances);
            pass.setIndexBuffer(indices, order.type());
            Identifier bound = null;

            for (int index = 0; index < batches.size(); index++) {
                Batch batch = batches.get(index);

                if (!skins.get(index).equals(bound)) {
                    bound = skins.get(index);
                    SKINS.computeIfAbsent(bound, skin -> RenderSetup.builder(PIPELINE).withTexture("Sampler0", skin)
                            .useLightmap().createRenderSetup()).getTextures()
                            .forEach((name, texture) -> pass.bindTexture(name, texture.textureView(),
                                    texture.sampler()));
                }

                pass.setUniform("DynamicTransforms", offsets[index]);
                pass.setVertexBuffer(0, MESHES.get(batch.bone));
                pass.drawIndexed(0, 0, batch.bone.quads.size() * 6, batch.count);
                batch.count = 0;
            }
        }
    }

    /** The faces as the file has them, in the bone's own space. */
    private static GpuBuffer upload(BbModelRenderer.Bone bone) {
        try (ByteBufferBuilder memory = new ByteBufferBuilder(bone.quads.size() * 4
                * DefaultVertexFormat.ENTITY.getVertexSize())) {
            BufferBuilder builder = new BufferBuilder(memory, VertexFormat.Mode.QUADS, DefaultVertexFormat.ENTITY);

            for (BbModelRenderer.Quad quad : bone.quads) {
                Vector3f normal = quad.normal();

                for (int corner = 0; corner < 4; corner++) {
                    Vector3f at = quad.at()[corner];
                    builder.addVertex(at.x, at.y, at.z).setColor(-1)
                            .setUv(quad.uv()[corner][0], quad.uv()[corner][1]).setOverlay(OverlayTexture.NO_OVERLAY)
                            .setLight(0).setNormal(normal.x, normal.y, normal.z);
                }
            }

            try (MeshData mesh = builder.buildOrThrow()) {
                return RenderSystem.getDevice().createBuffer(() -> "AshVehicles " + bone.name, GpuBuffer.USAGE_VERTEX,
                        mesh.vertexBuffer());
            }
        }
    }

    private static BoneStream.Mesh stream(BbModelRenderer.Bone bone) {
        float[] corners = new float[bone.quads.size() * 20];
        int to = 0;

        for (BbModelRenderer.Quad quad : bone.quads) {
            for (int corner = 0; corner < 4; corner++) {
                corners[to++] = quad.at()[corner].x;
                corners[to++] = quad.at()[corner].y;
                corners[to++] = quad.at()[corner].z;
                corners[to++] = quad.uv()[corner][0];
                corners[to++] = quad.uv()[corner][1];
            }
        }

        return new BoneStream.Mesh(corners);
    }

    /** The number Iris has given what is being submitted; a pack's entity.properties tells things apart by it. */
    private static int shaderEntity() {
        try {
            return ENTITY_ID == null ? 0 : (int) ENTITY_ID.invokeExact();
        } catch (Throwable refused) {
            return 0;
        }
    }

    @Nullable
    private static MethodHandle entityId() {
        try {
            Class<?> state = Class.forName("net.irisshaders.iris.uniforms.CapturedRenderingState");

            return MethodHandles.publicLookup().unreflect(state.getMethod("getCurrentRenderedEntity"))
                    .bindTo(state.getField("INSTANCE").get(null));
        } catch (Throwable absent) {
            return null;
        }
    }

    /** Iris replaces the entity shaders, so under a pack {@link #PIPELINE} cannot draw. */
    private static boolean shaderPackInUse() {
        try {
            return SHADER_PACK != null && (boolean) SHADER_PACK.invokeExact();
        } catch (Throwable refused) {
            return false;
        }
    }

    @Nullable
    private static MethodHandle shaderPack() {
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");

            return MethodHandles.publicLookup().unreflect(api.getMethod("isShaderPackInUse"))
                    .bindTo(api.getMethod("getInstance").invoke(null));
        } catch (Throwable absent) {
            return null;
        }
    }
}
