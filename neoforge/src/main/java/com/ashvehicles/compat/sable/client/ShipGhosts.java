package com.ashvehicles.compat.sable.client;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.ashvehicles.client.ghost.GhostConfig;
import com.ashvehicles.client.ghost.GhostRenderDispatcher;
import com.ashvehicles.client.ghost.dh.DHIntegration;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;

import dev.ryanhcode.sable.companion.SableCompanion;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import dev.ryanhcode.sable.companion.math.Pose3d;
import org.joml.Matrix4d;
import org.joml.Matrix4f;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.common.NeoForge;

/**
 * 描画距離の外へ出た Sable（Create Aeronautics）の構造物を、最後に見えていた姿のまま遠景に描く。
 *
 * <h2>なぜ消えるのか</h2>
 *
 * <p>Sable は構造物の下のワールドの chunk が読み込まれていないと、その構造物をサーバーから下ろす
 * （{@code PhysicsChunkTicketManager}）。シングルプレイではサーバーの視界距離がクライアントの描画距離と同じなので、
 * 構造物は描画される chunk の縁を越えた瞬間に下ろされ、クライアントには理由の無い「追跡をやめる」だけが届いて
 * 消える。下ろされた構造物はサーバーでも動かない。その場に凍って保存されている。
 *
 * <h2>だから最後の姿は正しい</h2>
 *
 * <p>凍った構造物を、凍った場所に、凍った形で描くのは嘘ではない。クライアントは縁に近づいた構造物のブロックを
 * 前もってメッシュへ焼いておき（消えた後ではもうブロックが無い）、縁の外で消えた時はそれを最後の姿勢で描き続ける。
 * 縁の内側で消えた物（壊された、解体された）は本当に無くなったのでゴーストにしない。
 *
 * <p>ゴーストを捨てるのは2つの時。同じ構造物がまた送られてきた時（本物に戻った）と、カメラが縁の内側まで
 * 近づいて暫く経っても戻ってこない時（下ろされている間に誰かが壊した・動かした）。
 *
 * <p>一度も見ていない構造物（再接続した後に遠くにある物）は描けない。ブロックを知らないからだ。
 *
 * <p>描くのはゴーストのパス（{@link GhostRenderDispatcher.ExtraPass}）で、DH の地形が描かれた後の同じ段に、
 * 機体のゴーストと同じ引き寄せ（{@link GhostRenderDispatcher#pull}）で載る。
 *
 * <p><b>Sable が読み込まれている時にしか触ってはならない。</b>
 */
public final class ShipGhosts {
    /** 縁からこれだけ内側に入った構造物は、消える前にメッシュへ焼いておく（ブロック）。 */
    private static final double BAKE_BAND = 64.0;

    /** 縁からこれだけ内側で消えた物は、下ろされたのではなく無くなった（ブロック）。 */
    private static final double VANISH_BAND = 40.0;

    /** カメラがゴーストからこれだけ縁の内側に入ったら、戻ってくるのを待つ（ブロック）。 */
    private static final double RETURN_BAND = 64.0;

    /** 縁の内側で戻ってこないまま待つ長さ（tick）。 */
    private static final int RETURN_WAIT = 60;

    /** 焼き直す間隔（tick）。縁の近くにいる間、形の変化を拾う。 */
    private static final int REBAKE_INTERVAL = 100;

    /** これより大きい構造物は焼かない（ブロック数の上限、包む箱の体積）。 */
    private static final long MAX_VOLUME = 2_000_000L;

    /** Sable の既定の追跡距離。これより先の構造物はそもそも送られてこない。 */
    private static final double TRACKING_RANGE = 320.0;

    private static final Map<UUID, Seen> SEEN = new HashMap<>();
    private static final Map<UUID, Ghost> GHOSTS = new LinkedHashMap<>();

    private static ClientLevel lastLevel;
    private static long ticks;

    private ShipGhosts() {
    }

    /** クライアントの初期化で1回。Sable が読み込まれている時だけ呼ぶ。 */
    public static void init() {
        NeoForge.EVENT_BUS.addListener(ShipGhosts::onTick);
        GhostRenderDispatcher.addPass(ShipGhosts::render);
    }

    // ------------------------------------------------------------------
    // tick: 見えている物を覚え、消えた物をゴーストへ
    // ------------------------------------------------------------------

    private static void onTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;

        if (level != lastLevel) {
            clear();
            lastLevel = level;
        }

        if (level == null || minecraft.player == null) {
            return;
        }

        ticks++;

        Vec3 eye = minecraft.gameRenderer.getMainCamera().getPosition();
        double edge = minecraft.options.getEffectiveRenderDistance() * 16.0;
        double look = Math.max(edge, TRACKING_RANGE) + 64.0;
        BoundingBox3d around = new BoundingBox3d(eye.x - look, level.getMinBuildHeight() - 512.0, eye.z - look,
                eye.x + look, level.getMaxBuildHeight() + 2048.0, eye.z + look);

        Set<UUID> present = new HashSet<>();
        boolean baked = false;

        for (SubLevelAccess ship : SableCompanion.INSTANCE.getAllIntersecting(level, around)) {
            UUID id = ship.getUniqueId();
            present.add(id);

            Ghost back = GHOSTS.remove(id);

            if (back != null) {
                back.mesh.close();
            }

            Seen seen = SEEN.computeIfAbsent(id, key -> new Seen());
            seen.pose = new Pose3d(ship.logicalPose());
            seen.world = ship.boundingBox().toMojang();

            // 1 tick に焼くのは1隻まで。焼くのはブロックを全部舐める重い仕事だ。
            if (!baked && across(seen.world, eye) > edge - BAKE_BAND
                    && (seen.mesh == null || ticks - seen.bakedAt > REBAKE_INTERVAL)) {
                Mesh mesh = Mesh.bake(level, ship);

                if (mesh != null) {
                    if (seen.mesh != null) {
                        seen.mesh.close();
                    }

                    seen.mesh = mesh;
                    seen.bakedAt = ticks;
                    baked = true;
                }
            }
        }

        for (Iterator<Map.Entry<UUID, Seen>> it = SEEN.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Seen> entry = it.next();

            if (present.contains(entry.getKey())) {
                continue;
            }

            Seen gone = entry.getValue();
            it.remove();

            if (gone.mesh == null) {
                continue;
            }

            if (across(gone.world, eye) > edge - VANISH_BAND) {
                GHOSTS.put(entry.getKey(), new Ghost(gone.pose, gone.world, gone.mesh));
            } else {
                gone.mesh.close();
            }
        }

        for (Iterator<Ghost> it = GHOSTS.values().iterator(); it.hasNext(); ) {
            Ghost ghost = it.next();

            if (across(ghost.world, eye) < edge - RETURN_BAND) {
                if (++ghost.waited > RETURN_WAIT) {
                    ghost.mesh.close();
                    it.remove();
                }
            } else {
                ghost.waited = 0;
            }
        }
    }

    /** カメラから箱の中心までの水平距離。chunk の読み込みは水平にしか測らない。 */
    private static double across(AABB box, Vec3 eye) {
        Vec3 centre = box.getCenter();
        double dx = centre.x - eye.x;
        double dz = centre.z - eye.z;

        return Math.sqrt(dx * dx + dz * dz);
    }

    private static void clear() {
        for (Seen seen : SEEN.values()) {
            if (seen.mesh != null) {
                seen.mesh.close();
            }
        }

        for (Ghost ghost : GHOSTS.values()) {
            ghost.mesh.close();
        }

        SEEN.clear();
        GHOSTS.clear();
    }

    // ------------------------------------------------------------------
    // 描画
    // ------------------------------------------------------------------

    private static void render(PoseStack poseStack, Vec3 eye, Frustum frustum, float partialTick, double farPlane) {
        if (GHOSTS.isEmpty()) {
            return;
        }

        double reach = Math.max(DHIntegration.drawnRadius(), Math.sqrt(GhostConfig.endSq()));
        Matrix4f view = new Matrix4f(RenderSystem.getModelViewMatrix()).mul(poseStack.last().pose());
        Matrix4f projection = RenderSystem.getProjectionMatrix();
        float fogStart = RenderSystem.getShaderFogStart();
        float fogEnd = RenderSystem.getShaderFogEnd();

        // ゴーストは描画距離の外にしかいないので、ゲームの霧の中では必ず霧の色そのものになる。外す。
        // 機体のゴーストの第2フェーズと同じ扱い（GhostRenderDispatcher.pass）。
        RenderSystem.setShaderFogStart(Float.MAX_VALUE);
        RenderSystem.setShaderFogEnd(Float.MAX_VALUE);

        try {
            for (Ghost ghost : GHOSTS.values()) {
                double away = ghost.world.getCenter().distanceTo(eye);

                if (away > reach) {
                    continue;
                }

                double pull = GhostRenderDispatcher.pull(away, farPlane);
                AABB rel = ghost.world.move(-eye.x, -eye.y, -eye.z);
                AABB drawn = new AABB(rel.minX * pull, rel.minY * pull, rel.minZ * pull,
                        rel.maxX * pull, rel.maxY * pull, rel.maxZ * pull).move(eye);

                if (!frustum.isVisible(drawn)) {
                    continue;
                }

                // 構造物の座標（plot。原点から遠い）から世界へ、世界からカメラへ、そして引き寄せ。倍精度で
                // 組んでから単精度へ落とす。plot の座標は単精度では桁が足りない。
                Matrix4d model = new Matrix4d()
                        .scale(pull)
                        .translate(-eye.x, -eye.y, -eye.z)
                        .mul(ghost.pose.bakeIntoMatrix(new Matrix4d()))
                        .translate(ghost.mesh.origin.getX(), ghost.mesh.origin.getY(), ghost.mesh.origin.getZ());
                Matrix4f modelView = new Matrix4f(view).mul(new Matrix4f(model));

                ghost.mesh.draw(modelView, projection);
            }
        } finally {
            RenderSystem.setShaderFogStart(fogStart);
            RenderSystem.setShaderFogEnd(fogEnd);
        }
    }

    // ------------------------------------------------------------------
    // 状態
    // ------------------------------------------------------------------

    private static final class Seen {
        Pose3d pose;
        AABB world;
        Mesh mesh;
        long bakedAt;
    }

    private static final class Ghost {
        final Pose3d pose;
        final AABB world;
        final Mesh mesh;
        int waited;

        Ghost(Pose3d pose, AABB world, Mesh mesh) {
            this.pose = pose;
            this.world = world;
            this.mesh = mesh;
        }
    }

    /**
     * 構造物のブロックを、描画の層ごとに1つずつの頂点バッファへ焼いた物。頂点は {@link #origin} からの相対で
     * 持つ（plot の座標は大きすぎて単精度に載らない）。
     */
    private static final class Mesh {
        final BlockPos origin;
        final Map<RenderType, VertexBuffer> layers;

        private Mesh(BlockPos origin, Map<RenderType, VertexBuffer> layers) {
            this.origin = origin;
            this.layers = layers;
        }

        /** 構造物のブロックを今のうちに焼く。何も描く物が無ければ null。 */
        static Mesh bake(ClientLevel level, SubLevelAccess ship) {
            BoundingBox3d plot = ship.boundingBox().transformInverse(ship.logicalPose(), new BoundingBox3d());
            int minX = (int) Math.floor(plot.minX()) - 1;
            int minY = (int) Math.floor(plot.minY()) - 1;
            int minZ = (int) Math.floor(plot.minZ()) - 1;
            int maxX = (int) Math.ceil(plot.maxX()) + 1;
            int maxY = (int) Math.ceil(plot.maxY()) + 1;
            int maxZ = (int) Math.ceil(plot.maxZ()) + 1;

            if ((long) (maxX - minX) * (maxY - minY) * (maxZ - minZ) > MAX_VOLUME) {
                return null;
            }

            BlockPos origin = new BlockPos(minX, minY, minZ);
            BlockRenderDispatcher blocks = Minecraft.getInstance().getBlockRenderer();
            RandomSource random = RandomSource.create();
            PoseStack stack = new PoseStack();
            Map<RenderType, ByteBufferBuilder> memory = new HashMap<>();
            Map<RenderType, BufferBuilder> builders = new HashMap<>();
            BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();

            try {
                for (int x = minX; x <= maxX; x++) {
                    for (int y = minY; y <= maxY; y++) {
                        for (int z = minZ; z <= maxZ; z++) {
                            at.set(x, y, z);
                            BlockState state = level.getBlockState(at);

                            if (state.isAir() || state.getRenderShape() != RenderShape.MODEL) {
                                continue;
                            }

                            BakedModel model = blocks.getBlockModel(state);
                            BlockPos pos = at.immutable();

                            random.setSeed(state.getSeed(pos));

                            stack.pushPose();
                            stack.translate(x - minX, y - minY, z - minZ);

                            for (RenderType layer : model.getRenderTypes(state, random, ModelData.EMPTY)) {
                                BufferBuilder builder = builders.computeIfAbsent(layer, key -> {
                                    ByteBufferBuilder bytes = new ByteBufferBuilder(key.bufferSize());
                                    memory.put(key, bytes);

                                    return new BufferBuilder(bytes, VertexFormat.Mode.QUADS,
                                            DefaultVertexFormat.BLOCK);
                                });

                                blocks.renderBatched(state, pos, level, stack, builder, true, random,
                                        ModelData.EMPTY, layer);
                            }

                            stack.popPose();
                        }
                    }
                }

                Map<RenderType, VertexBuffer> layers = new LinkedHashMap<>();

                // ゲームが chunk を描くのと同じ順で並べる。半透明は最後。
                for (RenderType layer : RenderType.chunkBufferLayers()) {
                    BufferBuilder builder = builders.get(layer);

                    if (builder == null) {
                        continue;
                    }

                    MeshData data = builder.build();

                    if (data == null) {
                        continue;
                    }

                    VertexBuffer buffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
                    buffer.bind();
                    buffer.upload(data);
                    VertexBuffer.unbind();
                    layers.put(layer, buffer);
                }

                return layers.isEmpty() ? null : new Mesh(origin, layers);
            } finally {
                for (ByteBufferBuilder bytes : memory.values()) {
                    bytes.close();
                }
            }
        }

        void draw(Matrix4f modelView, Matrix4f projection) {
            for (Map.Entry<RenderType, VertexBuffer> entry : this.layers.entrySet()) {
                RenderType layer = entry.getKey();
                VertexBuffer buffer = entry.getValue();

                layer.setupRenderState();

                try {
                    ShaderInstance shader = RenderSystem.getShader();

                    if (shader == null) {
                        continue;
                    }

                    // chunk の描画が最後に置いた区画の位置が残っている。頂点は既に正しい所にあるので0へ。
                    if (shader.CHUNK_OFFSET != null) {
                        shader.CHUNK_OFFSET.set(0.0F, 0.0F, 0.0F);
                    }

                    buffer.bind();
                    buffer.drawWithShader(modelView, projection, shader);
                    VertexBuffer.unbind();
                } finally {
                    layer.clearRenderState();
                }
            }
        }

        void close() {
            for (VertexBuffer buffer : this.layers.values()) {
                buffer.close();
            }

            this.layers.clear();
        }
    }
}
