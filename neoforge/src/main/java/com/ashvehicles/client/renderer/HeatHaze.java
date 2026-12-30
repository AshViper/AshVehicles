package com.ashvehicles.client.renderer;

import java.nio.FloatBuffer;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.client.ghost.GhostRenderDispatcher;
import com.ashvehicles.compat.EventBusSubscriber;
import com.ashvehicles.entity.AircraftEntity;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * ジェット排気の陽炎。画面の写しを取り、ノズルから後ろへ伸びる円錐の画素だけをずらして読み直す。
 * 色は足さないので、見えるのは後ろの景色の歪みだけ。クライアントのみ。
 *
 * <p>ノズル位置はアフターバーナーの物、無ければ {@code engine.exhaust}。どちらも無い機体には出ない。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class HeatHaze {
    private static final int SEGMENTS = 14;
    private static final int RINGS = 12;
    /** 輪切りの円板。側面は軸に沿って（真後ろから）見ると歪みが 0 になるので、その向きはこれが受け持つ。 */
    private static final int DISCS = 4;
    /** 1頂点の浮動小数の数。位置(3) 法線(3) 雑音の座標(3) 強さ(1)。 */
    private static final int STRIDE = 10;
    private static final int MAX_NOZZLES = 64;
    private static final int VERTICES_PER_NOZZLE = RINGS * SEGMENTS * 6 + DISCS * SEGMENTS * 3;
    /** shortcut: これより遠い機体は歪みが画素に満たないので描かない（ゴーストにも無い）。 */
    private static final double RANGE = 192.0;

    private static final String VERTEX = """
            #version 150
            in vec3 Position;
            in vec3 Normal;
            in vec3 Local;
            in float Strength;
            uniform mat4 ModelView;
            uniform mat4 Projection;
            out vec3 vPos;
            out vec3 vNormal;
            out vec3 vLocal;
            out float vStrength;
            void main() {
                vec4 p = ModelView * vec4(Position, 1.0);
                vPos = p.xyz;
                vNormal = mat3(ModelView) * Normal;
                vLocal = Local;
                vStrength = Strength;
                gl_Position = Projection * p;
            }
            """;

    private static final String FRAGMENT = """
            #version 150
            uniform sampler2D SceneColour;
            uniform sampler2D SceneDepth;
            uniform vec2 ScreenSize;
            uniform float Scale;
            in vec3 vPos;
            in vec3 vNormal;
            in vec3 vLocal;
            in float vStrength;
            out vec4 fragColor;

            float hash(vec3 p) {
                p = fract(p * 0.3183099 + 0.1);
                p *= 17.0;
                return fract(p.x * p.y * p.z * (p.x + p.y + p.z));
            }

            float noise(vec3 x) {
                vec3 i = floor(x);
                vec3 f = fract(x);
                f = f * f * (3.0 - 2.0 * f);
                return mix(mix(mix(hash(i), hash(i + vec3(1, 0, 0)), f.x),
                               mix(hash(i + vec3(0, 1, 0)), hash(i + vec3(1, 1, 0)), f.x), f.y),
                           mix(mix(hash(i + vec3(0, 0, 1)), hash(i + vec3(1, 0, 1)), f.x),
                               mix(hash(i + vec3(0, 1, 1)), hash(i + vec3(1, 1, 1)), f.x), f.y), f.z);
            }

            void main() {
                if (gl_FragCoord.z >= texture(SceneDepth, gl_FragCoord.xy / ScreenSize).r) discard;
                vec2 uv = gl_FragCoord.xy / ScreenSize;
                // 輪郭へ向かって消す。縁で歪みが 0 なら円錐の形は見えない。
                float facing = abs(dot(normalize(vNormal), normalize(vPos)));
                float amount = vStrength * facing;
                vec2 n = vec2(noise(vLocal), noise(vLocal + vec3(19.3, 7.7, 3.1))) * 2.0 - 1.0;
                if (amount < 0.02) discard;
                vec2 offset = n * amount * min(Scale / length(vPos), 0.04);
                offset.x *= ScreenSize.y / ScreenSize.x;
                // ずらした先がより手前の物（機体自身など）なら、その色を引きずらない。
                if (texture(SceneDepth, uv + offset).r < gl_FragCoord.z) offset = vec2(0.0);
                fragColor = vec4(texture(SceneColour, uv + offset).rgb, 1.0);
            }
            """;

    private static boolean tried;
    private static boolean broken;
    private static int program;
    private static int vao;
    private static int vbo;
    private static int texture;
    private static int width;
    private static int height;
    private static FloatBuffer data;

    private HeatHaze() {
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        Minecraft minecraft = Minecraft.getInstance();

        // 煙と同じステージ。Iris の下でもパックの合成の後に歪ませる。
        if (event.getStage() != GhostRenderDispatcher.passStage() || minecraft.level == null || !available()) {
            return;
        }

        Vec3 eye = event.getCamera().getPosition();
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        float time = (minecraft.level.getGameTime() % 100000L) + partial;
        data.clear();
        int nozzles = 0;

        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof AircraftEntity aircraft) || aircraft.isWrecked()
                    || aircraft.distanceToSqr(eye) > RANGE * RANGE) {
                continue;
            }

            // 乗っていればアイドルでも薄く出る。燃料切れやエンジン全損は getEngineNote が 0。
            float strength = aircraft.getEngineNote() * 0.45F + (aircraft.isVehicle() ? 0.55F : 0.0F);

            if (strength <= 0.01F || aircraft.isOutOfFuel() || aircraft.isEngineDead()) {
                continue;
            }

            float ab = aircraft.getAfterburner();
            Quaternionf attitude = new Quaternionf(aircraft.getAttitude(partial));
            Vector3f origin = aircraft.getPosition(partial).subtract(eye).toVector3f()
                    .sub(0.0F, aircraft.stanceSink(partial), 0.0F);

            for (Vec3 nozzle : aircraft.getExhaustNozzles()) {
                if (nozzles < MAX_NOZZLES) {
                    cone(origin, attitude, nozzle, Math.min(1.0F, strength), ab, time, nozzles++);
                }
            }
        }

        if (nozzles > 0) {
            draw(event.getModelViewMatrix(), event.getProjectionMatrix(), nozzles * VERTICES_PER_NOZZLE);
        }
    }

    private static void cone(Vector3f origin, Quaternionf attitude, Vec3 nozzle, float strength, float ab,
            float time, int index) {
        float length = 5.0F + 4.0F * strength + 6.0F * ab;

        for (int i = 0; i < RINGS; i++) {
            for (int j = 0; j < SEGMENTS; j++) {
                int[][] quad = {{i, j}, {i + 1, j}, {i + 1, j + 1}, {i, j}, {i + 1, j + 1}, {i, j + 1}};

                for (int[] corner : quad) {
                    float s = corner[0] / (float) RINGS;
                    double angle = 2.0 * Math.PI * corner[1] / SEGMENTS;
                    float cos = (float) Math.cos(angle);
                    float sin = (float) Math.sin(angle);
                    float r = 0.4F + 0.8F * s;
                    float along = s * length;
                    // AfterburnerPlume と同じく x を反転し、噴流は −Z へ。
                    Vector3f p = attitude.transform(new Vector3f((float) -nozzle.x + cos * r,
                            (float) nozzle.y + sin * r, (float) nozzle.z - along)).add(origin);
                    Vector3f n = attitude.transform(new Vector3f(cos, sin, 0.0F));
                    float fade = (1.0F - s) * Math.min(1.0F, 0.4F + s * 6.0F);
                    data.put(p.x).put(p.y).put(p.z).put(n.x).put(n.y).put(n.z)
                            .put(cos * r * 3.0F).put(sin * r * 3.0F).put((along - time * 1.3F) * 2.0F + index * 11.0F)
                            .put(strength * fade);
                }
            }
        }

        for (int k = 0; k < DISCS; k++) {
            float s = (k + 0.5F) / DISCS * 0.7F;
            float along = s * length;
            float r = 0.4F + 0.8F * s;
            Vector3f axis = attitude.transform(new Vector3f(0.0F, 0.0F, 1.0F));

            for (int j = 0; j < SEGMENTS; j++) {
                // 中心で最も強く、縁で 0。
                for (int c = 0; c < 3; c++) {
                    float radius = c == 0 ? 0.0F : r;
                    double angle = 2.0 * Math.PI * (j + (c == 2 ? 1 : 0)) / SEGMENTS;
                    float cos = (float) Math.cos(angle) * radius;
                    float sin = (float) Math.sin(angle) * radius;
                    Vector3f p = attitude.transform(new Vector3f((float) -nozzle.x + cos,
                            (float) nozzle.y + sin, (float) nozzle.z - along)).add(origin);
                    data.put(p.x).put(p.y).put(p.z).put(axis.x).put(axis.y).put(axis.z)
                            .put(cos * 3.0F).put(sin * 3.0F).put((along - time * 1.3F) * 2.0F + index * 11.0F)
                            .put(c == 0 ? strength * (1.0F - s) : 0.0F);
                }
            }
        }
    }

    private static void draw(Matrix4f modelView, Matrix4f projection, int vertices) {
        RenderTarget main = Minecraft.getInstance().getMainRenderTarget();

        // いま束ねてある画面の色を写し取る。
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(texture);

        if (width != main.width || height != main.height) {
            width = main.width;
            height = main.height;
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0, GL11.GL_RGBA,
                    GL11.GL_UNSIGNED_BYTE, (java.nio.ByteBuffer) null);
        }

        GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height);

        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.disableBlend();
        GlStateManager._glUseProgram(program);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer matrix = stack.mallocFloat(16);
            GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "ModelView"), false, modelView.get(matrix));
            GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "Projection"), false, projection.get(matrix));
        }

        GL20.glUniform2f(GL20.glGetUniformLocation(program, "ScreenSize"), width, height);
        // ずれの大きさはブロック単位で最大 0.55。画面の高さに対する割合へ直す。
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "Scale"), 0.55F * projection.m11() * 0.5F);
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "SceneColour"), 0);
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "SceneDepth"), 1);
        GlStateManager._activeTexture(GL13.GL_TEXTURE1);
        GlStateManager._bindTexture(main.getDepthTextureId());

        data.flip();
        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, data, GL15.GL_STREAM_DRAW);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, vertices);

        GL30.glBindVertexArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        BufferUploader.reset();
        GlStateManager._glUseProgram(0);
        GlStateManager._bindTexture(0);
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(0);
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
    }

    /** 組めなかった環境では二度と試さず、陽炎を出さない。 */
    private static boolean available() {
        if (!tried) {
            tried = true;

            try {
                setUp();
            } catch (RuntimeException e) {
                AshVehicles.LOGGER.warn("Exhaust heat haze is unavailable", e);
                broken = true;
            }
        }

        return !broken;
    }

    private static void setUp() {
        program = SmokeVolume.program(VERTEX, FRAGMENT, "Position", "Normal", "Local", "Strength");
        data = MemoryUtil.memAllocFloat(MAX_NOZZLES * VERTICES_PER_NOZZLE * STRIDE);
        vao = GL30.glGenVertexArrays();
        vbo = GL15.glGenBuffers();
        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        int bytes = STRIDE * Float.BYTES;
        SmokeVolume.attribute(0, 3, bytes, 0);
        SmokeVolume.attribute(1, 3, bytes, 3);
        SmokeVolume.attribute(2, 3, bytes, 6);
        SmokeVolume.attribute(3, 1, bytes, 9);
        GL30.glBindVertexArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        BufferUploader.reset();

        texture = GlStateManager._genTexture();
        GlStateManager._bindTexture(texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GlStateManager._bindTexture(0);
    }
}
