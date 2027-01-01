package com.ashvehicles.client.model;

import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import com.ashvehicles.client.ghost.geo.PlainVertices;
import com.ashvehicles.client.model.obj.MeshBone;
import com.google.common.collect.MapMaker;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.cache.object.GeoCube;
import software.bernie.geckolib.cache.object.GeoQuad;
import software.bernie.geckolib.cache.object.GeoVertex;

/**
 * ボーン1つ分の面を、キューブの回転まで済ませた頂点の配列にした物。
 *
 * <p>GeckoLib は毎フレーム、キューブ1個ごとに行列を積み、回転を三角関数から作り、頂点1つごとに
 * {@code Vector4f} を作る。同梱の模型はキューブの 82% が回っているが、その回転は模型ファイルに書かれた
 * 定数なので、毎フレーム求める必要が無い。最適化 MOD の GeckoBetterFPS（gbf）が省くのも回っていない
 * キューブの分だけ。
 */
public final class BoneMesh {
    /**
     * gbf は通常のエンティティ描画で頂点を生バイトのまま書き、Iris の拡張形式ではそちらが速い。回転は
     * {@link #flatten} が焼き込み済みなので任せてよい。{@link PlainVertices} の覆いの下では gbf は働かない。
     */
    private static final boolean GBF = ModList.get().isLoaded("gbf");

    /** 弱参照の同一性で引く理由は {@code BakedGeometry.REACHES} と同じ。 */
    private static final Map<GeoBone, BoneMesh> MESHES = new MapMaker().weakKeys().makeMap();

    /** 面ごとに4頂点。頂点は x, y, z, u, v。 */
    private static final int STRIDE = 5;

    private final float[] vertices;
    /** 面ごとに1本、{@link #smooth} なら頂点ごとに1本。 */
    private final float[] normals;
    private final boolean smooth;
    /** 面ごとに、厚さ 0 の軸のビット（x=1, y=2, z=4）。 */
    private final byte[] flat;
    private final BoneInstances.Mesh instanced;

    private BoneMesh(GeoBone bone) {
        int quads = bone.getCubes().stream().mapToInt(cube -> present(cube.quads())).sum();

        this.smooth = bone instanceof MeshBone;
        this.vertices = new float[quads * 4 * STRIDE];
        this.normals = bone instanceof MeshBone mesh ? mesh.normals() : new float[quads * 3];
        this.flat = new byte[quads];

        int quadAt = 0;
        int vertexAt = 0;

        for (GeoCube raw : bone.getCubes()) {
            GeoCube cube = flatten(raw);
            Vec3 size = cube.size();
            int axes = (size.x() == 0.0 ? 1 : 0) | (size.y() == 0.0 ? 2 : 0) | (size.z() == 0.0 ? 4 : 0);

            for (GeoQuad quad : cube.quads()) {
                if (quad == null) {
                    continue;
                }

                if (!this.smooth) {
                    put(quad.normal(), this.normals, quadAt * 3);
                    this.flat[quadAt] = (byte) axes;
                }

                quadAt++;

                for (GeoVertex vertex : quad.vertices()) {
                    put(vertex.position(), this.vertices, vertexAt);
                    this.vertices[vertexAt + 3] = vertex.texU();
                    this.vertices[vertexAt + 4] = vertex.texV();
                    vertexAt += STRIDE;
                }
            }
        }

        this.instanced = new BoneInstances.Mesh(this.vertices, this.normals, this.smooth, this.flat);
    }

    private static void put(Vector3f from, float[] into, int at) {
        into[at] = from.x();
        into[at + 1] = from.y();
        into[at + 2] = from.z();
    }

    private static int present(GeoQuad[] quads) {
        int count = 0;

        for (GeoQuad quad : quads) {
            count += quad == null ? 0 : 1;
        }

        return count;
    }

    /** 模型の全ボーンのキューブから回転を焼き込む。読み込みの時に1回だけ呼ぶ。 */
    public static void flatten(List<GeoBone> bones) {
        for (GeoBone bone : bones) {
            bone.getCubes().replaceAll(BoneMesh::flatten);
            flatten(bone.getChildBones());
        }
    }

    /**
     * 回転を頂点と法線へ移し、回転 0 にしたキューブ。大きさは元のまま——GeckoLib は厚さ 0 の板をそこから
     * 見分けて法線を直す。
     */
    private static GeoCube flatten(GeoCube cube) {
        if (cube.rotation().equals(Vec3.ZERO)) {
            return cube;
        }

        Matrix4f turn = BakedGeometry.cubeTransform(cube, new Matrix4f());
        GeoQuad[] quads = new GeoQuad[cube.quads().length];

        for (int i = 0; i < quads.length; i++) {
            GeoQuad quad = cube.quads()[i];

            if (quad == null) {
                continue;
            }

            GeoVertex[] vertices = new GeoVertex[quad.vertices().length];

            for (int j = 0; j < vertices.length; j++) {
                GeoVertex vertex = quad.vertices()[j];

                vertices[j] = new GeoVertex(turn.transformPosition(new Vector3f(vertex.position())),
                        vertex.texU(), vertex.texV());
            }

            quads[i] = new GeoQuad(vertices, turn.transformDirection(new Vector3f(quad.normal())),
                    quad.direction());
        }

        return new GeoCube(quads, cube.pivot(), Vec3.ZERO, cube.size(), cube.inflate(), cube.mirror());
    }

    /**
     * ボーン自身の面を描いて true。GeckoLib の描き方（とそれを乗っ取る gbf）に任せるべきなら何もせず false。
     * 各レンダラーの {@code renderCubesOfBone} から呼ぶ。
     *
     * @param gpu {@link BoneGpu#batchable} の答え。null でなければ {@link BoneInstances} に溜めて後でまとめて描く
     */
    public static boolean draw(PoseStack poseStack, GeoBone bone, VertexConsumer buffer, int packedLight,
            int packedOverlay, int colour, @Nullable RenderType gpu) {
        if (gpu != null) {
            if (!bone.isHidden() && !bone.getCubes().isEmpty()) {
                BoneInstances.add(MESHES.computeIfAbsent(bone, BoneMesh::new).instanced, gpu, poseStack.last().pose(),
                        packedLight, packedOverlay, colour);
            }

            return true;
        }

        if (GBF && !(bone instanceof MeshBone) && !(buffer instanceof PlainVertices)) {
            return false;
        }

        if (!bone.isHidden() && !bone.getCubes().isEmpty()) {
            MESHES.computeIfAbsent(bone, BoneMesh::new)
                    .write(poseStack.last(), buffer, packedLight, packedOverlay, colour);
        }

        return true;
    }

    private void write(PoseStack.Pose last, VertexConsumer buffer, int packedLight,
            int packedOverlay, int colour) {
        Matrix4f pose = last.pose();
        Matrix3f turn = last.normal();
        Vector3f position = new Vector3f();
        Vector3f normal = new Vector3f();
        float[] points = this.vertices;
        int normalAt = 0;

        for (int at = 0, corner = 0; at < points.length; at += STRIDE, corner++) {
            if (this.smooth || (corner & 3) == 0) {
                turn.transform(this.normals[normalAt], this.normals[normalAt + 1], this.normals[normalAt + 2],
                        normal);
                normalAt += 3;

                int axes = this.flat[corner >> 2];

                if (axes != 0) {
                    faceUp(normal, axes);
                }
            }

            pose.transformPosition(points[at], points[at + 1], points[at + 2], position);
            buffer.addVertex(position.x(), position.y(), position.z(), colour, points[at + 3], points[at + 4],
                    packedOverlay, packedLight, normal.x(), normal.y(), normal.z());
        }
    }

    /** GeckoLib の {@code RenderUtil.fixInvertedFlatCube} と同じ規則。見る向きは回した後の法線。 */
    private static void faceUp(Vector3f normal, int axes) {
        if (normal.x < 0.0F && (axes & 6) != 0) {
            normal.x = -normal.x;
        }

        if (normal.y < 0.0F && (axes & 5) != 0) {
            normal.y = -normal.y;
        }

        if (normal.z < 0.0F && (axes & 3) != 0) {
            normal.z = -normal.z;
        }
    }
}
