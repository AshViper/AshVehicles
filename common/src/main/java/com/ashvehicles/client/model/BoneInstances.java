package com.ashvehicles.client.model;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import javax.annotation.Nullable;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ARBInstancedArrays;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL33;
import org.slf4j.Logger;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.logging.LogUtils;

import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;

/**
 * 同じボーンをまとめて描く。頂点はボーンの中の座標のまま1回だけ GPU へ送り、フレーム中は行列・色・光だけを
 * 溜めて、{@link #flush} で同じ絵・同じボーンの物を1回の描画呼び出しにする。
 *
 * <p>溜めた分は後から描かれる。深度を書かない物（炎・灯火・計器）を先に描くと機体に塗り潰されるので、
 * それらは {@link #after} へ渡す。
 *
 * <p>シェーダーパック中は {@link PackBones} が描く。それ以外のシェーダーはバニラの {@code rendertype_entity_cutout_no_cull} と同じ計算に、ボーンの行列と GeckoLib の
 * 薄い板の法線直し（{@code fixInvertedFlatCube}）を足した物。
 */
public final class BoneInstances {
    private static final Logger LOG = LogUtils.getLogger();

    /** 位置 float×3、UV float×2、法線 byte×3 と厚さ 0 の軸 byte×1。 */
    private static final int VERTEX_BYTES = 24;
    private static final int INSTANCE_INTS = BoneStream.INSTANCE_INTS;

    private static final String VERTEX = """
            #version 150
            in vec3 Position;
            in vec2 UV0;
            in vec4 Normal;
            in vec4 Row0;
            in vec4 Row1;
            in vec4 Row2;
            in vec4 Color;
            in ivec2 UV2;
            in ivec2 UV1;
            uniform sampler2D Sampler1;
            uniform sampler2D Sampler2;
            uniform mat4 ModelViewMat;
            uniform mat4 ProjMat;
            uniform mat3 ViewRotation;
            uniform int FogShape;
            uniform vec3 Light0;
            uniform vec3 Light1;
            out float vertexDistance;
            out vec4 vertexColor;
            out vec4 lightMapColor;
            out vec4 overlayColor;
            out vec2 texCoord0;
            void main() {
                vec4 local = vec4(Position, 1.0);
                vec3 at = vec3(dot(Row0, local), dot(Row1, local), dot(Row2, local));
                gl_Position = ProjMat * ModelViewMat * vec4(at, 1.0);
                vec3 x = vec3(Row0.x, Row1.x, Row2.x);
                vec3 y = vec3(Row0.y, Row1.y, Row2.y);
                vec3 z = vec3(Row0.z, Row1.z, Row2.z);
                vec3 yz = cross(y, z);
                vec3 n = (yz * Normal.x + cross(z, x) * Normal.y + cross(x, y) * Normal.z) * sign(dot(x, yz));
                float size = length(n);
                n = size > 0.0 ? n / size : vec3(0.0, 1.0, 0.0);
                int axes = int(Normal.w);
                if ((axes & 6) != 0) n.x = abs(n.x);
                if ((axes & 5) != 0) n.y = abs(n.y);
                if ((axes & 3) != 0) n.z = abs(n.z);
                vec3 level = ViewRotation * at;
                vertexDistance = FogShape == 0 ? length(at) : max(length(level.xz), abs(level.y));
                float lit = max(0.0, dot(Light0, n)) + max(0.0, dot(Light1, n));
                vertexColor = vec4(Color.rgb * min(1.0, lit * 0.6 + 0.4), Color.a);
                lightMapColor = texelFetch(Sampler2, UV2 / 16, 0);
                overlayColor = texelFetch(Sampler1, UV1, 0);
                texCoord0 = UV0;
            }
            """;
    private static final String FRAGMENT = """
            #version 150
            uniform sampler2D Sampler0;
            uniform vec4 ColorModulator;
            uniform float FogStart;
            uniform float FogEnd;
            uniform vec4 FogColor;
            in float vertexDistance;
            in vec4 vertexColor;
            in vec4 lightMapColor;
            in vec4 overlayColor;
            in vec2 texCoord0;
            out vec4 fragColor;
            void main() {
                vec4 color = texture(Sampler0, texCoord0);
                if (color.a < 0.1) {
                    discard;
                }
                color *= vertexColor * ColorModulator;
                color.rgb = mix(overlayColor.rgb, color.rgb, overlayColor.a);
                color *= lightMapColor;
                if (vertexDistance > FogStart) {
                    float fog = vertexDistance < FogEnd ? smoothstep(FogStart, FogEnd, vertexDistance) : 1.0;
                    color.rgb = mix(color.rgb, FogColor.rgb, fog * FogColor.a);
                }
                fragColor = color;
            }
            """;
    private static final String[] ATTRIBUTES = {
            "Position", "UV0", "Normal", "Row0", "Row1", "Row2", "Color", "UV2", "UV1"
    };

    /** {@code -Dashvehicles.gpuBones=false} で切る。見た目と速さの比較用。 */
    private static boolean usable = !"false".equals(System.getProperty("ashvehicles.gpuBones"));
    private static boolean recording;
    /** 描くのはシェーダーパックのプログラム（{@link PackBones}）。 */
    private static boolean packed;
    private static int entity;
    private static int item;

    private static final List<Batch> ACTIVE = new ArrayList<>();
    /** 背景と混ぜる描画型。 */
    private static final Set<RenderType> FADED = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Set<Mesh> UPLOADED = new HashSet<>();
    private static List<Runnable> after = new ArrayList<>();

    private static int program;
    private static int instances;
    private static int indices;
    private static int indexedQuads;
    private static IntBuffer staging = BufferUtils.createIntBuffer(1 << 14);
    private static int modelView, projection, viewRotation, fogShape, light0, light1, modulator, fogStart, fogEnd,
            fogColour;

    private BoneInstances() {
    }

    /** ボーン1つ分の面。4頂点で1面、頂点は x, y, z, u, v。 */
    public static final class Mesh {
        private final float[] vertices;
        private final float[] normals;
        private final boolean smooth;
        private final byte[] flat;
        private final List<Batch> batches = new ArrayList<>(1);
        private int array;
        private int buffer;
        @Nullable
        private BoneStream.Mesh stream;

        public Mesh(float[] vertices, float[] normals, boolean smooth, byte[] flat) {
            this.vertices = vertices;
            this.normals = normals;
            this.smooth = smooth;
            this.flat = flat;
        }

        private BoneStream.Mesh stream() {
            if (this.stream == null) {
                this.stream = new BoneStream.Mesh(this.vertices);
                UPLOADED.add(this);
            }

            return this.stream;
        }

        private Batch batch(RenderType type) {
            for (Batch batch : this.batches) {
                if (batch.type == type) {
                    return batch;
                }
            }

            Batch made = new Batch(this, type);
            this.batches.add(made);

            return made;
        }
    }

    /** 同じ絵で描く同じボーン。 */
    private static final class Batch {
        private final Mesh mesh;
        private final RenderType type;
        private int[] data = new int[INSTANCE_INTS * 4];
        private int count;

        private Batch(Mesh mesh, RenderType type) {
            this.mesh = mesh;
            this.type = type;
        }
    }

    /** これ以降 {@link #add} を受け付ける。前のフレームが途中で落ちて残した分は捨てる。 */
    public static void begin() {
        begin(false);
    }

    /** @param pack シェーダーパックのプログラムで描く段か */
    public static void begin(boolean pack) {
        if (usable && program == 0) {
            usable = build();
        }

        ACTIVE.forEach(batch -> batch.count = 0);
        ACTIVE.clear();
        after.clear();
        recording = usable && (!pack || BoneStream.ready());
        packed = pack;
    }

    public static boolean isPacked() {
        return packed;
    }

    /** これから溜める物の、シェーダーパックが見るエンティティの番号。 */
    public static void identify(int entityId, int blockEntityId, int itemId) {
        entity = entityId & 0xFFFF | blockEntityId << 16;
        item = itemId & 0xFFFF;
    }

    /** この型は背景と混ざる。不透明な物の後に、深度だけを先に置いてから描く。 */
    public static RenderType faded(RenderType type) {
        FADED.add(type);

        return type;
    }

    public static boolean isRecording() {
        return recording;
    }

    /** 残りを描いて受け付けを終える。 */
    public static void end(Matrix3f view) {
        flush(view);
        recording = false;
    }

    public static void add(Mesh mesh, RenderType type, Matrix4f pose, int light, int overlay, int colour) {
        Batch batch = mesh.batch(type);
        int at = batch.count * INSTANCE_INTS;

        if (batch.count++ == 0) {
            ACTIVE.add(batch);
        }

        if (at == batch.data.length) {
            batch.data = Arrays.copyOf(batch.data, at * 2);
        }

        int[] data = batch.data;
        data[at] = Float.floatToRawIntBits(pose.m00());
        data[at + 1] = Float.floatToRawIntBits(pose.m10());
        data[at + 2] = Float.floatToRawIntBits(pose.m20());
        data[at + 3] = Float.floatToRawIntBits(pose.m30());
        data[at + 4] = Float.floatToRawIntBits(pose.m01());
        data[at + 5] = Float.floatToRawIntBits(pose.m11());
        data[at + 6] = Float.floatToRawIntBits(pose.m21());
        data[at + 7] = Float.floatToRawIntBits(pose.m31());
        data[at + 8] = Float.floatToRawIntBits(pose.m02());
        data[at + 9] = Float.floatToRawIntBits(pose.m12());
        data[at + 10] = Float.floatToRawIntBits(pose.m22());
        data[at + 11] = Float.floatToRawIntBits(pose.m32());
        // ARGB をバイト順の RGBA へ
        data[at + 12] = colour & 0xFF00FF00 | colour >> 16 & 0xFF | (colour & 0xFF) << 16;
        data[at + 13] = light;
        data[at + 14] = overlay;
        data[at + 15] = entity;
        data[at + 16] = item;
    }

    /** 溜めた機体の上に重なる物。溜めていない時はその場で描く。 */
    public static void after(PoseStack poseStack, Consumer<PoseStack> draw) {
        if (!recording) {
            draw.accept(poseStack);

            return;
        }

        PoseStack kept = new PoseStack();
        kept.last().pose().set(poseStack.last().pose());
        kept.last().normal().set(poseStack.last().normal());
        after.add(() -> draw.accept(kept));
    }

    /**
     * 溜めた分を今の投影・霧で描く。続けて溜めてよい。
     *
     * @param view 霧の円筒を立てるための、頂点の座標系からワールドの向きへの回転
     */
    public static void flush(Matrix3f view) {
        if (!ACTIVE.isEmpty()) {
            draw(view);
            ACTIVE.forEach(batch -> batch.count = 0);
            ACTIVE.clear();
        }

        if (!after.isEmpty()) {
            List<Runnable> waiting = after;
            after = new ArrayList<>();
            waiting.forEach(Runnable::run);
        }
    }

    private static void draw(Matrix3f view) {
        ACTIVE.sort(Comparator.<Batch, Boolean>comparing(batch -> FADED.contains(batch.type))
                .thenComparingInt(batch -> System.identityHashCode(batch.type)));

        int size = 0;

        for (Batch batch : ACTIVE) {
            if (!packed) {
                upload(batch.mesh);
            }

            size += batch.count * INSTANCE_INTS;
        }

        if (staging.capacity() < size) {
            staging = BufferUtils.createIntBuffer(size * 2);
        }

        staging.clear();

        for (Batch batch : ACTIVE) {
            staging.put(batch.data, 0, batch.count * INSTANCE_INTS);
        }

        staging.flip();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instances);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, staging, GL15.GL_STREAM_DRAW);

        if (packed) {
            List<BoneStream.Copies<RenderType>> copies = new ArrayList<>(ACTIVE.size());
            ACTIVE.forEach(batch -> copies.add(new BoneStream.Copies<>(batch.mesh.stream(), batch.type, batch.count)));
            PackBones.draw(copies, instances);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            VertexBuffer.unbind();

            return;
        }

        int solid = 0;
        long solidBytes = 0L;

        while (solid < ACTIVE.size() && !FADED.contains(ACTIVE.get(solid).type)) {
            solidBytes += ACTIVE.get(solid++).count * INSTANCE_INTS * 4L;
        }

        draw(ACTIVE.subList(0, solid), 0L, view);

        if (solid < ACTIVE.size()) {
            // 混ざるのは一番手前の面だけ。面を奥から並べ替えなくても、描く順で見た目が変わらない。
            List<Batch> faded = ACTIVE.subList(solid, ACTIVE.size());
            RenderSystem.colorMask(false, false, false, false);
            draw(faded, solidBytes, view);
            RenderSystem.colorMask(true, true, true, true);
            draw(faded, solidBytes, view);
        }

        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        VertexBuffer.unbind();
    }

    private static void draw(List<Batch> batches, long offset, Matrix3f view) {
        RenderType type = null;

        for (Batch batch : batches) {
            if (batch.type != type) {
                finish(type);
                type = batch.type;
                start(type, view);
            }

            GL30.glBindVertexArray(batch.mesh.array);

            for (int row = 0; row < 3; row++) {
                GL20.glVertexAttribPointer(3 + row, 4, GL15.GL_FLOAT, false, INSTANCE_INTS * 4, offset + row * 16L);
            }

            GL20.glVertexAttribPointer(6, 4, GL15.GL_UNSIGNED_BYTE, true, INSTANCE_INTS * 4, offset + 48L);
            GL30.glVertexAttribIPointer(7, 2, GL15.GL_SHORT, INSTANCE_INTS * 4, offset + 52L);
            GL30.glVertexAttribIPointer(8, 2, GL15.GL_SHORT, INSTANCE_INTS * 4, offset + 56L);
            GL31.glDrawElementsInstanced(GL15.GL_TRIANGLES, batch.mesh.flat.length * 6, GL15.GL_UNSIGNED_INT, 0L,
                    batch.count);
            offset += batch.count * INSTANCE_INTS * 4L;
        }

        finish(type);
    }

    private static void start(RenderType type, Matrix3f view) {
        type.setupRenderState();

        // 光の向きはゲームのシェーダーへ渡される値をそこから読む。RenderSystem は見せてくれない。
        ShaderInstance shader = RenderSystem.getShader();
        RenderSystem.setupShaderLights(shader);
        GlStateManager._glUseProgram(program);
        GL20.glUniform3fv(light0, shader.LIGHT0_DIRECTION.getFloatBuffer());
        GL20.glUniform3fv(light1, shader.LIGHT1_DIRECTION.getFloatBuffer());

        float[] matrix = new float[16];
        GL20.glUniformMatrix4fv(modelView, false, RenderSystem.getModelViewMatrix().get(matrix));
        GL20.glUniformMatrix4fv(projection, false, RenderSystem.getProjectionMatrix().get(matrix));
        GL20.glUniformMatrix3fv(viewRotation, false, view.get(new float[9]));
        GL20.glUniform1i(fogShape, RenderSystem.getShaderFogShape().getIndex());
        GL20.glUniform4fv(modulator, RenderSystem.getShaderColor());
        GL20.glUniform1f(fogStart, RenderSystem.getShaderFogStart());
        GL20.glUniform1f(fogEnd, RenderSystem.getShaderFogEnd());
        GL20.glUniform4fv(fogColour, RenderSystem.getShaderFogColor());

        for (int unit = 2; unit >= 0; unit--) {
            RenderSystem.activeTexture(GL20.GL_TEXTURE0 + unit);
            RenderSystem.bindTexture(RenderSystem.getShaderTexture(unit));
        }
    }

    /** ゲームは最後に使ったプログラムを覚えていて、{@code clear} がそれを忘れさせる。 */
    private static void finish(RenderType type) {
        if (type != null) {
            RenderSystem.getShader().clear();
            type.clearRenderState();
        }
    }

    private static void upload(Mesh mesh) {
        if (mesh.array != 0) {
            return;
        }

        int quads = mesh.flat.length;
        ByteBuffer bytes = BufferUtils.createByteBuffer(quads * 4 * VERTEX_BYTES);

        for (int corner = 0; corner < quads * 4; corner++) {
            int normal = (mesh.smooth ? corner : corner >> 2) * 3;

            for (int i = 0; i < 5; i++) {
                bytes.putFloat(mesh.vertices[corner * 5 + i]);
            }

            for (int i = 0; i < 3; i++) {
                bytes.put((byte) Math.round(mesh.normals[normal + i] * 127.0F));
            }

            bytes.put(mesh.flat[corner >> 2]);
        }

        bytes.flip();
        mesh.array = GL30.glGenVertexArrays();
        mesh.buffer = GL15.glGenBuffers();
        UPLOADED.add(mesh);
        GL30.glBindVertexArray(mesh.array);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, mesh.buffer);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, bytes, GL15.GL_STATIC_DRAW);
        GL20.glVertexAttribPointer(0, 3, GL15.GL_FLOAT, false, VERTEX_BYTES, 0L);
        GL20.glVertexAttribPointer(1, 2, GL15.GL_FLOAT, false, VERTEX_BYTES, 12L);
        GL20.glVertexAttribPointer(2, 4, GL15.GL_BYTE, false, VERTEX_BYTES, 20L);

        for (int i = 0; i < ATTRIBUTES.length; i++) {
            GL20.glEnableVertexAttribArray(i);

            if (i >= 3) {
                if (GL.getCapabilities().OpenGL33) {
                    GL33.glVertexAttribDivisor(i, 1);
                } else {
                    ARBInstancedArrays.glVertexAttribDivisorARB(i, 1);
                }
            }
        }

        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indices);

        if (indexedQuads < quads) {
            indexedQuads = Math.max(quads, 1024);
            IntBuffer order = BufferUtils.createIntBuffer(indexedQuads * 6);

            for (int at = 0; at < indexedQuads * 4; at += 4) {
                order.put(at).put(at + 1).put(at + 2).put(at + 2).put(at + 3).put(at);
            }

            GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, order.flip(), GL15.GL_STATIC_DRAW);
        }

        GL30.glBindVertexArray(0);
    }

    private static boolean build() {
        var can = GL.getCapabilities();

        if (!can.OpenGL33 && !(can.OpenGL31 && can.GL_ARB_instanced_arrays)) {
            return false;
        }

        int made = GL20.glCreateProgram();

        for (int kind : new int[] {GL20.GL_VERTEX_SHADER, GL20.GL_FRAGMENT_SHADER}) {
            int shader = GL20.glCreateShader(kind);
            GL20.glShaderSource(shader, kind == GL20.GL_VERTEX_SHADER ? VERTEX : FRAGMENT);
            GL20.glCompileShader(shader);

            if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
                LOG.error("Bone shader did not compile; vehicles are drawn on the CPU: {}",
                        GL20.glGetShaderInfoLog(shader));

                return false;
            }

            GL20.glAttachShader(made, shader);
            GL20.glDeleteShader(shader);
        }

        for (int i = 0; i < ATTRIBUTES.length; i++) {
            GL20.glBindAttribLocation(made, i, ATTRIBUTES[i]);
        }

        GL20.glLinkProgram(made);

        if (GL20.glGetProgrami(made, GL20.GL_LINK_STATUS) == 0) {
            LOG.error("Bone shader did not link; vehicles are drawn on the CPU: {}", GL20.glGetProgramInfoLog(made));

            return false;
        }

        program = made;
        modelView = GL20.glGetUniformLocation(made, "ModelViewMat");
        projection = GL20.glGetUniformLocation(made, "ProjMat");
        viewRotation = GL20.glGetUniformLocation(made, "ViewRotation");
        fogShape = GL20.glGetUniformLocation(made, "FogShape");
        light0 = GL20.glGetUniformLocation(made, "Light0");
        light1 = GL20.glGetUniformLocation(made, "Light1");
        modulator = GL20.glGetUniformLocation(made, "ColorModulator");
        fogStart = GL20.glGetUniformLocation(made, "FogStart");
        fogEnd = GL20.glGetUniformLocation(made, "FogEnd");
        fogColour = GL20.glGetUniformLocation(made, "FogColor");
        GlStateManager._glUseProgram(made);

        for (int unit = 0; unit < 3; unit++) {
            GL20.glUniform1i(GL20.glGetUniformLocation(made, "Sampler" + unit), unit);
        }

        GlStateManager._glUseProgram(0);
        instances = GL15.glGenBuffers();
        indices = GL15.glGenBuffers();

        return true;
    }

    /** リソースの再読み込みで模型が作り直される。描画スレッドから。 */
    public static void clear() {
        for (Mesh mesh : UPLOADED) {
            GL30.glDeleteVertexArrays(mesh.array);
            GL15.glDeleteBuffers(mesh.buffer);
            mesh.array = 0;

            if (mesh.stream != null) {
                mesh.stream.delete();
                mesh.stream = null;
            }
        }

        UPLOADED.clear();
    }
}
