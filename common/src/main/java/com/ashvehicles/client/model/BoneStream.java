package com.ashvehicles.client.model;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.joml.Vector3f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ARBInstancedArrays;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL33;
import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

/**
 * シェーダーパック中のまとめ描きの前半。パックは機体を描くプログラムを自分の物に替えるので、行列を1体ずつ受け取る
 * シェーダーは使えない。代わりに、ボーンの行列を掛けた後の頂点を GPU の中で書き出し（transform feedback）、それを
 * パックのプログラムに普通の頂点として渡す。中身は Iris の {@code MixinBufferBuilder} が CPU で作る物と同じ:
 * 法線は面の巻き方向から、接線は UV の向きから、ほかに絵の中心とエンティティの番号。描くのは版ごとの側。
 */
public final class BoneStream {
    private static final Logger LOG = LogUtils.getLogger();

    /** 1体ごとの値: 行列の3行 float×12、色、光、オーバーレイ、エンティティの番号 short×4。 */
    public static final int INSTANCE_INTS = 17;
    /** 書き出す1頂点。Iris の {@code IrisVertexFormats.ENTITY} の並び。 */
    public static final int OUT_BYTES = 56;
    /** 書き出し先の大きさ（頂点の数）。64 MiB。 */
    public static final int CAPACITY = (64 << 20) / OUT_BYTES / 4 * 4;
    /** 位置 3、UV 2、面の法線 3、絵の中心 2、接線 4。全て float。 */
    private static final int VERTEX_FLOATS = 14;

    private static final String VERTEX = """
            #version 150
            in vec3 Position;
            in vec2 UV0;
            in vec3 Face;
            in vec2 Middle;
            in vec4 Tangent;
            in vec4 Row0;
            in vec4 Row1;
            in vec4 Row2;
            in uvec3 Tint;
            in uvec2 Entity;
            out vec3 oPosition;
            flat out uint oColor;
            out vec2 oUV0;
            flat out uint oUV1;
            flat out uint oUV2;
            flat out uint oNormal;
            flat out uvec2 oEntity;
            out vec2 oMiddle;
            flat out uint oTangent;
            vec3 unit(vec3 v) {
                float size = length(v);
                return size > 0.0 ? v / size : vec3(0.0);
            }
            uint pack(vec4 v) {
                ivec4 i = ivec4(v * 127.0) & 255;
                return uint(i.x | i.y << 8 | i.z << 16 | i.w << 24);
            }
            void main() {
                vec4 local = vec4(Position, 1.0);
                vec3 x = vec3(Row0.x, Row1.x, Row2.x);
                vec3 y = vec3(Row0.y, Row1.y, Row2.y);
                vec3 z = vec3(Row0.z, Row1.z, Row2.z);
                oPosition = vec3(dot(Row0, local), dot(Row1, local), dot(Row2, local));
                oColor = Tint.x;
                oUV0 = UV0;
                oUV1 = Tint.z;
                oUV2 = Tint.y;
                oNormal = pack(vec4(unit(cross(y, z) * Face.x + cross(z, x) * Face.y + cross(x, y) * Face.z), 0.0));
                oEntity = Entity;
                oMiddle = Middle;
                oTangent = pack(vec4(unit(x * Tangent.x + y * Tangent.y + z * Tangent.z), Tangent.w));
                gl_Position = vec4(0.0);
            }
            """;
    private static final String[] INPUTS = {
            "Position", "UV0", "Face", "Middle", "Tangent", "Row0", "Row1", "Row2", "Tint", "Entity"
    };
    private static final int[] INPUT_FLOATS = {3, 2, 3, 2, 4};
    private static final String[] OUTPUTS = {
            "oPosition", "oColor", "oUV0", "oUV1", "oUV2", "oNormal", "oEntity", "oMiddle", "oTangent"
    };

    private static boolean usable = true;
    private static int program;
    private static int programBefore;
    private static int arrayBefore;
    private static int bufferBefore;

    /** 同じ絵で描く同じボーン。 */
    public record Copies<K>(Mesh mesh, K skin, int count) {
    }

    /** 書き出した頂点のうち、同じ絵で描く続き。 */
    public record Run<K>(K skin, int first, int count) {
    }

    /** ボーン1つの面。GPU に1度だけ置く。 */
    public static final class Mesh {
        private final int vertices;
        private final int array;
        private final int buffer;

        /** @param corners 1頂点につき位置 3 と UV 2、4頂点で1面 */
        public Mesh(float[] corners) {
            this.vertices = corners.length / 5;
            ByteBuffer bytes = BufferUtils.createByteBuffer(this.vertices * VERTEX_FLOATS * 4);

            for (int at = 0; at < corners.length; at += 20) {
                put(corners, at, bytes);
            }

            int before = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            int bound = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
            this.array = GL30.glGenVertexArrays();
            this.buffer = GL15.glGenBuffers();
            GL30.glBindVertexArray(this.array);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, this.buffer);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, bytes.flip(), GL15.GL_STATIC_DRAW);

            for (int i = 0, offset = 0; i < INPUTS.length; i++) {
                GL20.glEnableVertexAttribArray(i);

                if (i < INPUT_FLOATS.length) {
                    GL20.glVertexAttribPointer(i, INPUT_FLOATS[i], GL11.GL_FLOAT, false, VERTEX_FLOATS * 4,
                            offset * 4L);
                    offset += INPUT_FLOATS[i];
                } else if (GL.getCapabilities().OpenGL33) {
                    GL33.glVertexAttribDivisor(i, 1);
                } else {
                    ARBInstancedArrays.glVertexAttribDivisorARB(i, 1);
                }
            }

            GL30.glBindVertexArray(before);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, bound);
        }

        public void delete() {
            GL30.glDeleteVertexArrays(this.array);
            GL15.glDeleteBuffers(this.buffer);
        }
    }

    private BoneStream() {
    }

    public static boolean ready() {
        if (usable && program == 0) {
            usable = GL.getCapabilities().OpenGL33 || GL.getCapabilities().GL_ARB_instanced_arrays;
            usable = usable && build();
        }

        return usable;
    }

    /**
     * {@code into} へ書き出しては {@code draw} に描かせる。{@link #CAPACITY} を超える分は、描いてから同じ場所へ書き直す。
     *
     * @param copies 絵の順。1体ごとの値は {@code instances} に同じ順で入っている
     */
    public static <K> void fill(int into, int instances, List<Copies<K>> copies, Consumer<List<Run<K>>> draw) {
        List<Run<K>> runs = new ArrayList<>();
        long offset = 0L;
        int written = 0;

        for (Copies<K> copy : copies) {
            int vertices = copy.mesh.vertices;

            for (int left = copy.count; left > 0;) {
                // ボーン1つは必ず空の書き出し先に収まる（120万頂点）。
                int fit = Math.min(left, (CAPACITY - written) / vertices);

                if (fit == 0) {
                    close();
                    draw.accept(runs);
                    runs.clear();
                    written = 0;

                    continue;
                }

                if (written == 0) {
                    open(into);
                }

                add(copy.mesh, instances, offset, fit);
                int last = runs.size() - 1;

                if (last >= 0 && runs.get(last).skin.equals(copy.skin)) {
                    Run<K> run = runs.get(last);
                    runs.set(last, new Run<>(run.skin, run.first, run.count + vertices * fit));
                } else {
                    runs.add(new Run<>(copy.skin, written, vertices * fit));
                }

                written += vertices * fit;
                offset += fit * INSTANCE_INTS * 4L;
                left -= fit;
            }
        }

        if (written > 0) {
            close();
            draw.accept(runs);
        }
    }

    private static void open(int into) {
        // ゲームは最後に使ったプログラムを覚えていて、同じなら設定し直さない。触った物は元へ戻す。
        programBefore = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        arrayBefore = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        bufferBefore = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        GL20.glUseProgram(program);
        GL11.glEnable(GL30.GL_RASTERIZER_DISCARD);
        GL30.glBindBufferBase(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, 0, into);
        GL30.glBeginTransformFeedback(GL11.GL_POINTS);
    }

    /** @param offset {@code instances} の中の、最初の1体の位置（バイト） */
    private static void add(Mesh mesh, int instances, long offset, int count) {
        int stride = INSTANCE_INTS * 4;
        GL30.glBindVertexArray(mesh.array);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instances);

        for (int row = 0; row < 3; row++) {
            GL20.glVertexAttribPointer(5 + row, 4, GL11.GL_FLOAT, false, stride, offset + row * 16L);
        }

        GL30.glVertexAttribIPointer(8, 3, GL11.GL_UNSIGNED_INT, stride, offset + 48L);
        GL30.glVertexAttribIPointer(9, 2, GL11.GL_UNSIGNED_INT, stride, offset + 60L);
        GL31.glDrawArraysInstanced(GL11.GL_POINTS, 0, mesh.vertices, count);
    }

    private static void close() {
        GL30.glEndTransformFeedback();
        GL30.glBindBufferBase(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, 0, 0);
        GL11.glDisable(GL30.GL_RASTERIZER_DISCARD);
        GL30.glBindVertexArray(arrayBefore);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, bufferBefore);
        GL20.glUseProgram(programBefore);
    }

    /** 1面。Iris の {@code NormalHelper} が書き込みのたびに求める値を、ボーンの中の座標で先に求めておく。 */
    private static void put(float[] from, int at, ByteBuffer into) {
        Vector3f[] corner = new Vector3f[4];
        float middleU = 0.0F;
        float middleV = 0.0F;

        for (int i = 0; i < 4; i++) {
            corner[i] = new Vector3f(from[at + i * 5], from[at + i * 5 + 1], from[at + i * 5 + 2]);
            middleU += from[at + i * 5 + 3] / 4.0F;
            middleV += from[at + i * 5 + 4] / 4.0F;
        }

        Vector3f face = unit(corner[2].sub(corner[0], new Vector3f())
                .cross(corner[3].sub(corner[1], new Vector3f())));
        Vector3f edge1 = corner[1].sub(corner[0], new Vector3f());
        Vector3f edge2 = corner[2].sub(corner[0], new Vector3f());
        float u1 = from[at + 8] - from[at + 3];
        float v1 = from[at + 9] - from[at + 4];
        float u2 = from[at + 13] - from[at + 3];
        float v2 = from[at + 14] - from[at + 4];
        float side = u1 * v2 - u2 * v1 < 0.0F ? -1.0F : 1.0F;
        Vector3f tangent = unit(edge1.mul(v2, new Vector3f()).sub(edge2.mul(v1, new Vector3f())).mul(side));
        Vector3f across = edge2.mul(u1, new Vector3f()).sub(edge1.mul(u2, new Vector3f())).mul(side);
        float turn = across.dot(tangent.cross(face, new Vector3f())) < 0.0F ? -1.0F : 1.0F;

        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 5; j++) {
                into.putFloat(from[at + i * 5 + j]);
            }

            into.putFloat(face.x).putFloat(face.y).putFloat(face.z).putFloat(middleU).putFloat(middleV)
                    .putFloat(tangent.x).putFloat(tangent.y).putFloat(tangent.z).putFloat(turn);
        }
    }

    private static Vector3f unit(Vector3f vector) {
        return vector.lengthSquared() > 0.0F ? vector.normalize() : vector;
    }

    private static boolean build() {
        int shader = GL20.glCreateShader(GL20.GL_VERTEX_SHADER);
        GL20.glShaderSource(shader, VERTEX);
        GL20.glCompileShader(shader);

        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
            LOG.error("Bone stream did not compile; vehicles are drawn on the CPU under a shader pack: {}",
                    GL20.glGetShaderInfoLog(shader));

            return false;
        }

        int made = GL20.glCreateProgram();
        GL20.glAttachShader(made, shader);
        GL20.glDeleteShader(shader);

        for (int i = 0; i < INPUTS.length; i++) {
            GL20.glBindAttribLocation(made, i, INPUTS[i]);
        }

        GL30.glTransformFeedbackVaryings(made, OUTPUTS, GL30.GL_INTERLEAVED_ATTRIBS);
        GL20.glLinkProgram(made);

        if (GL20.glGetProgrami(made, GL20.GL_LINK_STATUS) == 0) {
            LOG.error("Bone stream did not link; vehicles are drawn on the CPU under a shader pack: {}",
                    GL20.glGetProgramInfoLog(made));

            return false;
        }

        program = made;

        return true;
    }
}
