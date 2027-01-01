package com.ashvehicles.client.ghost;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import javax.annotation.Nullable;

import com.ashvehicles.client.model.BoneGpu;
import com.ashvehicles.AshVehicles;
import com.ashvehicles.client.ghost.dh.DHFog;
import com.ashvehicles.client.ghost.dh.DHIntegration;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;

import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.lwjgl.opengl.GL11;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import com.ashvehicles.compat.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/**
 * ゴースト描画パス。ゲームのエンティティループ直後に毎フレーム1回走る自前のパスで、tickが「描くべき」と決めた
 * 全ゴーストを描く。
 *
 * <h2>どこで走るか</h2>
 *
 * <p>{@link RenderLevelStageEvent.Stage#AFTER_PARTICLES} であり、この選択には理由がある。その時点でゲームは地形と
 * エンティティを描き終えているので、深度バッファにはゲームが知る「ゴーストが隠れるべき物」が全て入っている。Distant
 * Horizons はずっと前（solid レイヤーの番）に自分の地形を描いているので、ゴーストはその地形の上に合成され、DH が残さ
 * なかった深度の代役は {@link GhostOcclusion} が務める。そして——これが {@code AFTER_ENTITIES} でない理由だ——DH の
 * <em>バニラフェード</em>も既に走り終えている。あれは translucent と tripwire レイヤーの先頭で、ゲームが自分の
 * フェード距離より遠くに描いた全ピクセルを、自前の地形がある所では自前の地形で塗り直す（{@code fade/gl/vanilla_fade.frag}）。
 * そのパスより前に描かれたゴーストは描かれてから塗り潰され、背後が空の場所でしか生き残らない。後に描けば残る。イベント
 * が渡す pose stack はエンティティループ自身の物——単位行列で、カメラの回転はまだモデルビュースタックに載っている——
 * なので、ワールド軸の平行移動はゲームのループとまったく同じに働く。
 *
 * <p>このステージには1つ注意点がある。<em>描画優先（Fabulous）</em>ではゲームがパーティクル用フレームバッファを
 * バインドした状態でディスパッチするので、ゴーストはメインターゲットへ直接描かれるのではなくパーティクル層と合成される。
 * あの層はメイン深度バッファの複製を持つので、隠れる相手も着地位置も変わらない。違うのはブレンドだけだ。処理優先・
 * 均衡では——透過チェーンが存在しない——メインターゲットがバインドされ、ゴーストはそこへ直接入る。
 *
 * <p>以上はゲーム自身のパイプラインについての話で、Iris シェーダーパックの下では1つも当てはまらない。パックはフレーム
 * の組み立てを丸ごと置き換える。各ステージが描いた物はパック自身のバッファへ入りパック自身の合成パスを通るので、
 * {@code AFTER_PARTICLES} で渡したジオメトリ——このパス全体を含む——は、フレームが画面へ届く前に単に塗り潰される。よって
 * パック使用中はパスを {@link RenderLevelStageEvent.Stage#AFTER_LEVEL} へ移す。あちらはフレーム組み立て後にディス
 * パッチされる。ゴーストは完成した画像へ直接描かれ、まさにこの種の遅延描画のためにパイプラインが残すシーン深度に対して
 * 深度テストされる。このステージでは3つが異なり、それぞれ生じる場所で対処している。イベントは pose stack を運ばないし、
 * あの場所では RenderSystem の行列を一切信用できない——フレームの組み立てが残した物が残っているだけだ——ので、パスは
 * レベル自身の投影と自前の pose stack を立て、どちらも見つけた状態に戻す。そしてレベルの霧は既に解除済みなので、近距離
 * フェーズは霧無しで描く——パック自身の空を背にした、より小さな嘘だ。3つめは深度書き込みで、次の項がそれだ。パックが
 * 使用中かは Iris の API へリフレクションで問うので、Iris が無くてもコストも意味も無い。
 *
 * <h2>描画型が言わない2つの状態</h2>
 *
 * <p>{@code RenderType} は自分に必要な GL 状態を全部立てているように見えて、2つだけ立てていない。
 * {@code RenderStateShard} の {@code CULL} と {@code COLOR_DEPTH_WRITE} は<em>何もしない</em>——どちらも
 * 「否定側でだけ動く」作りで、{@code NO_CULL} と {@code COLOR_WRITE} が設定と後片付けをする代わりに、肯定側は
 * 「レベルを描いている間は既にそうなっている」という前提に乗っている。バニラの中では常に真だ。
 * {@code ParticleEngine.render} は最後に {@code depthMask(true)} を戻すので、{@code AFTER_PARTICLES} は必ず
 * その状態で始まる。
 *
 * <p>{@code AFTER_LEVEL} は始まらない。Iris の最終パス（{@code FinalPassRenderer.renderFinalPass}）は
 * {@code depthMask(false)} で始まり、戻さずに返る。そこへ来たゴーストは深度テストこそするが深度を<em>書かない</em>
 * ので、閉じた立体が自分自身に対して決着しなくなる——後から描かれた面が必ず上に乗り、こちら側の胴体の上に反対側の
 * 胴体が塗られる。{@link com.ashvehicles.client.ghost.geo.GhostGeoRenderer#renderType} が
 * {@code entityTranslucentCull} へ移して直したのと<b>同じ</b>裏返りが、シェーダーパックを入れた時だけ戻ってくる。
 * あちらの修正は「裏面を捨て、深度を書く型」を選ぶことだったが、型は後半を頼まない。だからこのパスが自分で言う。
 * 見つけた状態は控えておいて、帰りに戻す——次に描かれる手やパック自身の後処理は、置いていった状態を当てにしている。
 *
 * <h2>誰が何を描くか</h2>
 *
 * <p>ゴーストは各自のアダプタがスナップショットから、近い順に {@link GhostConfig#maxGhosts()} まで描く。ゲーム自身の
 * レンダラーを {@link EntityRenderDispatcher} 経由で使うのは1つの場合だけだ。{@link GhostLOD#FULL} 階層にありながら、
 * ゲーム自身のループが自前の判定で描画を拒否したゴースト——クライアントが構築済みチャンクセクションを持たない場所に立って
 * いるか、投影の遠方面より遠いか。その判定はゲーム自身の物なので二重描画は起きないし、{@code ghostStartDistance} より
 * 遠くではゲームのレンダラーが {@link #claims} を問うて降板する。
 *
 * <h2>遠方面</h2>
 *
 * <p>投影は {@code 描画距離 × 64} ブロックでクリップし、ここでそれを動かすことはしない。代わりに、それより遠いゴースト
 * を同じ比率で手前かつ小さく描く。視点からの線に沿って滑らせ、動かしたのとちょうど同じだけ縮めるので、同じ位置の同じ
 * ピクセルを覆う。この写像はゴーストの順序を保つ——遠いゴーストは今も遠くに描かれる——し、引き寄せられたゴーストも全て
 * ロード範囲の外に留まるので、ゲームの地形に対する深度は影響を受けない。{@link #pull} 参照。
 *
 * <h2>霧と光</h2>
 *
 * <p>このパスは2フェーズで描く。クライアントが構築した世界の中に立てるほど近いゴーストと、その縁の外にいるゴーストは
 * 別物だからだ。
 *
 * <p><b>構築済み世界の内側</b>——引き継ぎが {@code ghostStartDistance} にある以上、プレイヤーの描画距離がそこを超えて
 * いれば {@link GhostLOD#GHOST} 階層の大半がこれにあたる——ではクライアントが光を知っており霧も適用されるので、ゴースト
 * はその位置の実光量で描き、霧はそのままにする。そうすればゲーム自身のループが描いた物と何も変わらない。それが要点だ。
 * 引き継ぎを手前へ動かしたせいで、150ブロック先の機体が暗闇で光ってはならない。
 *
 * <p><b>その外側</b>では光レベルが「不明」ではなく0を返すので、それで照らしたゴーストは黒い染みになる。しかも自動霧は
 * 頂点シェーダーが引き寄せ後の頂点距離で計算する性質なので、遠方面へ引き寄せられたゴーストにそのまま掛けると距離が
 * 偽られる。だから自動霧は動かして押し広げ、最大輝度で描き、まだ動かしているうちにバッチをフラッシュする。さもないと
 * 変更が次に描かれる物へ乗ってしまう。第1フェーズを霧を動かす前にフラッシュするのも同じ理由だ。ただし自動霧を切っても
 * 霧そのものを無視してよいわけではない——DH の霧（{@link DHFog}）とゲーム自身がこのフレームに立てた霧の帯の両方を、
 * 真の距離から自分で計算し直してアルファへ畳み込む。空を背にした点として読める不透明度は保ちつつ、霧や雲の壁の中では
 * その壁と同じだけ薄くなる。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class GhostRenderDispatcher {
    /** 引き寄せたゴーストのうち最も近い物を、遠方面のどれだけ内側に置くか。 */
    private static final double PULL_MARGIN = 0.85;
    /** 最も遠くなりうるゴーストを、それに対する割合でさらにどれだけ先へ置くか。順序を保つための値。 */
    private static final double PULL_SPREAD = 0.15;

    /** プレイヤーのチャンクの物が先、残りは近い順。EntityGhostManager と同じ順序。 */
    private static final Comparator<EntityGhost> NEAREST_FIRST = EntityGhostManager.NEAREST_FIRST;

    /**
     * 2つの作業リスト。毎回作らずフレーム間で保持する。
     *
     * <p>このパスは毎フレーム1回、レンダースレッドでしか走らないので共有相手はいない。しかも毎フレーム数百のゴースト
     * では、このシステム全体が生むゴミはこの2つのリストだけだった。どちらもパスの先頭で空にし、フレーム間では何も保持
     * しない。
     */
    private static final List<EntityGhost> GATHERED = new ArrayList<>();

    /**
     * このパスに相乗りする、エンティティでない遠景の描き手。
     *
     * <p>ゴーストのパスは段（AFTER_PARTICLES か Iris 下の AFTER_LEVEL）と行列の整え方に多くの事情を抱えている
     * （クラスの注記）。遠くに描く物が他にもあるなら、それを別に作り直さずここで同じ段に描く。呼ばれる時、霧は
     * ゲームの物のままで、pose stack はエンティティループと同じ形（カメラの回転は
     * {@code RenderSystem.getModelViewMatrix()} 側）にある。
     */
    @FunctionalInterface
    public interface ExtraPass {
        void render(PoseStack poseStack, Vec3 eye, Frustum frustum, float partialTick, double farPlane);
    }

    private static final List<ExtraPass> EXTRA_PASSES = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** {@link ExtraPass} を足す。クライアントの初期化で1回。 */
    public static void addPass(ExtraPass pass) {
        EXTRA_PASSES.add(pass);
    }
    private static final List<Draw> DRAWS = new ArrayList<>();

    private static int drawnLastFrame;
    private static int culledLastFrame;
    private static double farPlaneLastFrame;

    private GhostRenderDispatcher() {
    }

    // ------------------------------------------------------------------
    // 引き継ぎ
    // ------------------------------------------------------------------

    /**
     * このフレーム、このエンティティを描くのがゲームのエンティティループではなくゴーストパスか。ゲーム自身の
     * レンダラーが {@code shouldRender} から問う。
     *
     * <p>エンティティのtick位置から測る。スナップショットが保持するのも同じ位置なので、レンダラーとパスは同じフレーム
     * で同じ答えに達する。
     *
     * <p>問うのは<em>ゴーストの存在</em>であって「ゴーストを持つ型かどうか」ではない。両者はほぼ常に同じ物だが、そう
     * でない場合こそ、この引き継ぎが決して起こしてはならない唯一の失敗——丸見えの場所に立つ機体を誰も描かない——にあたる。
     * マネージャは参加イベントからしかエンティティを知らずレベルを走査しないので、ゴーストを持たない機体は生涯持たない
     * ままだし、そこでゲームのレンダラーを降板させれば130ブロック先で見えなくなる。ゴースト自体を問い合わせるコストは
     * UUID 検索1回で、それを間違えることはありえない。
     */
    public static boolean claims(Entity entity, double camX, double camY, double camZ) {
        if (!GhostConfig.enabled()) {
            return false;
        }

        if (EntityGhostManager.ghostOf(entity) == null) {
            return false;
        }

        return entity.position().distanceToSqr(camX, camY, camZ) >= GhostConfig.startSq();
    }

    // ------------------------------------------------------------------
    // パス本体
    // ------------------------------------------------------------------

    @SubscribeEvent
    static void onRenderLevel(RenderLevelStageEvent event) {
        // 通常は AFTER_PARTICLES。Iris シェーダーパックがフレームを持っている間は AFTER_LEVEL。クラスの注記参照。
        if (event.getStage() != activeStage()) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;

        if (level == null || minecraft.isPaused() || !GhostConfig.enabled()) {
            return;
        }

        // AFTER_LEVEL は pose stack 無しで、レベルのモデルビューが pop された後にディスパッチされる——そして、
        // 噛み付いてきたのはこの部分だ——フレームの組み立てがたまたま RenderSystem へ残していった行列が何であれ、
        // それが載った状態で来る。Iris パックの下ではそれはレベルの投影ではなく合成器の残りかすだ。パスは走り、判定は
        // DRAWN と言い、そして全頂点が画面のどこにも着地しなかった。バニラもこの時点では何も信用していない——この
        // イベントの次にやることは、手を描く前に投影をリセットすることだ——のでこのパスも信用しない。レベル自身の投影と
        // 単位行列のモデルビューを立て、新しい pose stack の底へカメラの回転を置き（それで全頂点が AFTER_PARTICLES
        // 経路と正確に同じ位置へ着地する）、両方の行列を見つけた状態に戻す。
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            Matrix4f projection = RenderSystem.getProjectionMatrix();
            VertexSorting sorting = RenderSystem.getVertexSorting();
            Matrix4fStack modelView = RenderSystem.getModelViewStack();
            // 描画型が言わない2つ。クラスの注記参照。GL へ直に訊くのは、ここへ至るまでに状態を動かしたのが
            // GlStateManager を通らない経路かもしれないからだ。訊くだけなので何も乱さない。
            boolean depthWrite = GlStateManager._getInteger(GL11.GL_DEPTH_WRITEMASK) != 0;
            boolean culls = GlStateManager._getInteger(GL11.GL_CULL_FACE) != 0;

            RenderSystem.setProjectionMatrix(event.getProjectionMatrix(), VertexSorting.DISTANCE_TO_ORIGIN);
            modelView.pushMatrix();
            modelView.identity();
            RenderSystem.applyModelViewMatrix();
            // 見つけた値を先に控えへ写す。GlStateManager の控えが実状態とずれていれば、次の1行が
            // 「もうそうなっている」と黙ってしまうからだ。
            RenderSystem.depthMask(depthWrite);
            RenderSystem.depthMask(true);

            if (!culls) {
                RenderSystem.disableCull();
            }

            RenderSystem.enableCull();

            PoseStack own = new PoseStack();
            own.mulPose(event.getModelViewMatrix());

            try {
                pass(event, minecraft, own);
            } finally {
                if (!depthWrite) {
                    RenderSystem.depthMask(false);
                }

                if (!culls) {
                    RenderSystem.disableCull();
                }

                modelView.popMatrix();
                RenderSystem.applyModelViewMatrix();
                RenderSystem.setProjectionMatrix(projection, sorting);
            }

            return;
        }

        pass(event, minecraft, event.getPoseStack());
    }

    /** パス本体。行列は呼び出し元が既に整えてある。 */
    private static void pass(RenderLevelStageEvent event, Minecraft minecraft, PoseStack poseStack) {
        Camera camera = event.getCamera();
        Vec3 eye = camera.getPosition();
        Frustum frustum = event.getFrustum();
        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        MultiBufferSource.BufferSource buffers = minecraft.renderBuffers().bufferSource();
        EntityRenderDispatcher dispatcher = minecraft.getEntityRenderDispatcher();
        double farPlane = minecraft.gameRenderer.getDepthFar();
        double ghostBeyond = ghostStyleRadius();
        // DH の霧の1フレーム分の写し。ゴーストはこの分だけ透明へ寄る——DH は自分の地形にしか霧を掛けない
        // ので、これが無いと霧に沈んだ山の上をくっきりした機影が滑る。DHFog 参照。
        DHFog fogCurve = DHIntegration.fog();
        // ゲーム自身がこのフレームに設定した霧の帯。天候・バイオーム・描画距離設定で動くが、DH の管轄では
        // 無いのでDHFogは知らない。第2フェーズでこの値をFloat.MAX_VALUEへ潰す前に読んでおく——潰す理由は
        // 変わらない（引き寄せられた頂点の距離に基づく自動霧は距離を偽るので使えない）が、真の距離から
        // 自分で同じ濃さを計算し、DHの霧と同じやり方でアルファへ畳み込む。これが無いと、霧や雲の壁の中でも
        // ゴーストだけが素の色のまま浮かんで見える。
        float vanillaFogStart = RenderSystem.getShaderFogStart();
        float vanillaFogEnd = RenderSystem.getShaderFogEnd();

        // エンティティでない遠景（Sable の構造物など）。同じ段・同じ行列・同じ引き寄せで描く。ExtraPass 参照。
        for (ExtraPass extra : EXTRA_PASSES) {
            extra.render(poseStack, eye, frustum, partialTick, farPlane);
        }

        // 先に集める。霧を動かすのは、それで描く物が実際にある場合だけにするためだ。
        List<EntityGhost> ghosts = GATHERED;
        ghosts.clear();
        ghosts.addAll(EntityGhostManager.ghosts());
        ghosts.sort(NEAREST_FIRST);

        if (ghosts.isEmpty()) {
            drawnLastFrame = culledLastFrame = 0;
            return;
        }

        int budget = GhostConfig.maxGhosts();
        int culled = 0;

        // 先に算出して後で描く。2つのフェーズは霧の設定が異なるし、位置が分かるまでどのフェーズに振り分けるか決められ
        // ないからだ。
        List<Draw> draws = DRAWS;
        draws.clear();

        for (EntityGhost ghost : ghosts) {
            if (draws.size() >= budget) {
                ghost.record(ghost.lod(), ghost.distanceSq(), GhostVerdict.BUDGET);
                continue;
            }

            // 一人称のカメラ自身は描かない。ゲームのループも同じ条件で飛ばしている（LevelRenderer.renderLevel の
            // entity != camera.getEntity() || camera.isDetached()）。これが無いと、区画が未構築の場所では
            // ゴーストが自分の体を目の位置へ描いた。
            if (!camera.isDetached() && ghost.uuid().equals(camera.getEntity().getUUID())) {
                ghost.record(ghost.lod(), ghost.distanceSq(), GhostVerdict.GAME);
                continue;
            }

            // 階層はtick位置から決める。ゲームのレンダラーが claims() で測るのもそれだ。描画自体は補間後の位置で行う。
            double distanceSq = ghost.current().position().distanceToSqr(eye);
            GhostLOD lod = GhostLOD.of(distanceSq);
            Vec3 position = ghost.position(partialTick);
            // プレイヤーのチャンクの物は遮蔽の答えも視錐台も信じない。乗っている機体の中から撃ったレイは機体の
            // すぐ外の地形に当たりうるし、カメラを包む大きな機体の箱は視錐台の判定と相性が悪い。
            boolean near = EntityGhostManager.nearPlayer(ghost);
            GhostVerdict verdict;

            if (lod == GhostLOD.FULL) {
                // ゲームの階層。ゲーム自身のループが拒否しない限りゲームがエンティティを描く。拒否した場合はここで
                // ゲーム自身のレンダラーを使って描く。
                Entity entity = ghost.entity();

                if (entity == null || gameDraws(entity, minecraft, eye, farPlane)) {
                    verdict = GhostVerdict.GAME;
                } else if (ghost.isOccluded() && !near) {
                    verdict = GhostVerdict.OCCLUDED;
                } else {
                    draws.add(Draw.ofEntity(entity, minecraft, distanceSq, ghostBeyond, partialTick, dispatcher));
                    verdict = GhostVerdict.DRAWN;
                }
            } else if (lod.isGhost()) {
                GhostSnapshot snapshot = ghost.current();
                double pull = pull(Math.sqrt(distanceSq), farPlane);
                // 真の距離で測る。引き寄せ後の頂点距離で測れば、遠方面の向こうのゴーストほど霧が薄くなって
                // しまう。DH の霧の距離は水平——円筒形だ。ゲーム自身の霧は3D距離で測る。
                float dhFog = fogCurve == null ? 0.0F
                        : fogCurve.thickness(position.x - eye.x, position.z - eye.z);
                float vanillaFog = vanillaFogThickness(position.distanceTo(eye), vanillaFogStart, vanillaFogEnd);
                // 2つの霧源のどちらか濃い方ではなく、両方が同時に晴れて初めて素通しになる——合成則。
                float fog = 1.0F - (1.0F - dhFog) * (1.0F - vanillaFog);

                // 構築済み世界の内側では深度バッファが遮蔽を決着させる——ピクセル単位で、実際に遮っている地面に
                // よって——し、線は一切トレースしない（GhostOcclusion 参照）。フラグは機体が世界の外にいた頃の答えを
                // まだ保持しうるし、再問い合わせは数tickごとだ。ここでそれを鵜呑みにすると、ロード範囲の縁を越えて
                // 入ってくる機体がその時間だけ消えてしまう。
                if (fog >= DHFog.OPAQUE) {
                    // 霧に沈み切った。DH の地形であれゲーム自身の天候・描画距離の霧であれ、地形がそこで見えなく
                    // なるのと同じ場所で、ゴーストも見えなくなる。
                    verdict = GhostVerdict.HIDDEN;
                } else if (ghost.isOccluded() && !near && !isBuilt(BlockPos.containing(position))) {
                    verdict = GhostVerdict.OCCLUDED;
                } else if (!near && !inView(frustum, snapshot, position, eye, pull)) {
                    culled++;
                    verdict = GhostVerdict.CULLED;
                } else {
                    draws.add(Draw.ofGhost(ghost, lod, position, minecraft, distanceSq, ghostBeyond, pull, fog));
                    verdict = GhostVerdict.DRAWN;
                }
            } else {
                verdict = GhostVerdict.HIDDEN;
            }

            ghost.record(lod, distanceSq, verdict);
        }

        int drawn = draws.size();

        // 第1フェーズ。クライアントが構築した世界の中に立つ全てを、その世界自身の光と霧で描く。ゲームが描いたのと
        // 正確に同じになるようにするためだ。霧に触れる前にフラッシュする。
        BoneGpu.begin();

        for (Draw draw : draws) {
            if (draw.inWorld()) {
                draw.render(eye, partialTick, poseStack, buffers, camera, dispatcher, farPlane);
            }
        }

        BoneGpu.flush();
        buffers.endBatch();

        // 第2フェーズ。その外の全てを、何にも照らされず自動霧からも外して描く。自動霧を切るのは、それが引き寄せ後の
        // 頂点距離という誤った距離で計算されるからであって、霧そのものを無視してよいからではない——正しい距離での
        // 霧の濃さは既に上で fog として求めてあり、各ゴーストのアルファへ畳み込まれる。
        RenderSystem.setShaderFogStart(Float.MAX_VALUE);
        RenderSystem.setShaderFogEnd(Float.MAX_VALUE);

        try {
            for (Draw draw : draws) {
                if (!draw.inWorld()) {
                    draw.render(eye, partialTick, poseStack, buffers, camera, dispatcher, farPlane);
                }
            }

            // 霧を動かしたままの状態で行う。さもないと、この時点以降に描かれるバッチ済みジオメトリが「霧から出てきた
            // ジオメトリ」になってしまい、それは誤ったジオメトリだ。
            BoneGpu.end();
            buffers.endBatch();
            // 味方の影もここで流す。AFTER_LEVEL ではこの後に行列を戻すので、後の番では別の画面へ落ちる。
            // 輪郭を引く処理そのものは GhostOutline が後で1回だけ走らせる。
            GhostOutline.endBatch(minecraft);
        } finally {
            RenderSystem.setShaderFogStart(vanillaFogStart);
            RenderSystem.setShaderFogEnd(vanillaFogEnd);
        }

        drawnLastFrame = drawn;
        culledLastFrame = culled;
        farPlaneLastFrame = farPlane;

        if (GhostConfig.debugBoxes()) {
            GhostDebug.drawBoxes(ghosts, eye, partialTick, poseStack, buffers, farPlane);
        }

        // フレーム間で何も保持しない。ここで生かし続けたゴーストは、そのエンティティより長生きしてしまう。
        draws.clear();
        ghosts.clear();
    }

    // ------------------------------------------------------------------
    // 描画対象1つ
    // ------------------------------------------------------------------

    /**
     * 算出済みで順番待ちのゴースト1つ、またはエンティティ1つ。どのフェーズに属し、どの光を取り、どれだけ引き寄せるべきか。
     *
     * @param ghost アダプタがスナップショットから描く場合のゴースト
     * @param entity ゲーム自身のレンダラーが描く場合のエンティティ
     * @param inWorld クライアントが構築済みチャンクセクションを持つ場所に立っているか。つまり世界の光と霧がこれに対して
     *        意味を持つか
     */
    private record Draw(@Nullable EntityGhost ghost, @Nullable Entity entity, GhostLOD lod,
            @Nullable Vec3 position, double distanceSq, double pull, int light, boolean ghostStyle,
            float fog, boolean inWorld) {

        static Draw ofGhost(EntityGhost ghost, GhostLOD lod, Vec3 position, Minecraft minecraft,
                double distanceSq, double ghostBeyond, double pull, float fog) {
            boolean inWorld = isBuilt(BlockPos.containing(position));
            // 立っている場所の光で照らす。ただし立つ場所がある場合に限る。構築済み世界の外では、レベルは「分からない」
            // ではなく「光は無い」と答えるからだ。
            int light = inWorld
                    ? LevelRenderer.getLightColor(minecraft.level, BlockPos.containing(ghost.current()
                            .centre().subtract(ghost.current().position()).add(position)))
                    : GhostRenderContext.OPEN_SKY;

            ghost.recordLight(light, inWorld);

            return new Draw(ghost, null, lod, position, distanceSq, pull, light,
                    distanceSq >= ghostBeyond * ghostBeyond, fog, inWorld);
        }

        static Draw ofEntity(Entity entity, Minecraft minecraft, double distanceSq, double ghostBeyond,
                float partialTick, EntityRenderDispatcher dispatcher) {
            boolean inWorld = isBuilt(entity.blockPosition());
            // レンダラー自身の答え。ゲームのループが使ったであろう値だ。
            int light = inWorld
                    ? dispatcher.getPackedLightCoords(entity, partialTick)
                    : GhostRenderContext.OPEN_SKY;

            // FULL 階層は128ブロック以内で、DH の霧がそこまで届く設定は現実には無い。0で正しい。
            return new Draw(null, entity, GhostLOD.FULL, null, distanceSq, 0.0, light,
                    distanceSq >= ghostBeyond * ghostBeyond, 0.0F, inWorld);
        }

        void render(Vec3 eye, float partialTick, PoseStack poseStack, MultiBufferSource buffers,
                Camera camera, EntityRenderDispatcher dispatcher, double farPlane) {
            // 光らせる相手ならアウトラインを添えて描く。ゲームのレンダラーが降板した距離でも発光が切れないように。
            MultiBufferSource outlined = GhostOutline.outlined(Minecraft.getInstance(),
                    this.entity != null ? this.entity : this.ghost.entity());

            if (outlined != null) {
                buffers = outlined;
            }

            if (this.entity != null) {
                drawWithGameRenderer(this.entity, eye, partialTick, poseStack, buffers, dispatcher,
                        farPlane, this.ghostStyle, this.light);
                return;
            }

            EntityGhost drawing = this.ghost;
            Vec3 to = this.position.subtract(eye);
            GhostRenderContext context = new GhostRenderContext(poseStack, buffers, camera, to, partialTick,
                    this.light, this.ghostStyle, this.fog, this.distanceSq);

            poseStack.pushPose();
            poseStack.scale((float) this.pull, (float) this.pull, (float) this.pull);
            poseStack.translate(to.x, to.y, to.z);
            GhostRenderContext.enter(this.ghostStyle, this.fog);

            try {
                drawing.adapter().render(drawing, this.lod, context);
            } finally {
                GhostRenderContext.exit();
                poseStack.popPose();
            }
        }
    }

    // ------------------------------------------------------------------
    // ゲーム自身のレンダラーで描く
    // ------------------------------------------------------------------

    /**
     * 実体を、登録済みレンダラーで描く。必要なら遠方面へ向けて引き寄せる。スケールをオフセットより前に掛けるのが引き寄せ
     * を機能させる鍵だ。レンダラーが行う全て——エンティティへのオフセットも含め——がその内側で起きる。
     */
    private static void drawWithGameRenderer(Entity entity, Vec3 eye, float partialTick, PoseStack poseStack,
            MultiBufferSource buffers, EntityRenderDispatcher dispatcher, double farPlane, boolean ghostStyle,
            int light) {
        Vec3 to = new Vec3(
                Mth.lerp(partialTick, entity.xOld, entity.getX()),
                Mth.lerp(partialTick, entity.yOld, entity.getY()),
                Mth.lerp(partialTick, entity.zOld, entity.getZ())).subtract(eye);
        double away = to.length();

        if (away < 1.0E-4) {
            return;
        }

        float pull = (float) pull(away, farPlane);
        float yaw = Mth.lerp(partialTick, entity.yRotO, entity.getYRot());

        poseStack.pushPose();
        poseStack.scale(pull, pull, pull);
        GhostRenderContext.enter(ghostStyle, 0.0F);

        try {
            // 光は読み込み内と同じ値。理由と経緯は GhostRenderContext.OPEN_SKY 参照。
            dispatcher.render(entity, to.x, to.y, to.z, yaw, partialTick, poseStack, buffers,
                    light);
        } finally {
            GhostRenderContext.exit();
            poseStack.popPose();
        }
    }

    /**
     * クライアントがその地点で世界を構築済みか。つまりこのフレーム、その周りにゲームが地形を描いたか。
     *
     * <p>別々に聞こえて実は同一の2つの問いのために使う。そこに立つ物がどの光を取るか——構築済み世界の内側ではレベルが
     * 知っており、外側では「分からない」ではなく0を返す。そして、それを隠すのに深度バッファを信頼できるか——
     * {@link GhostOcclusion} が存在する／しない理由そのものだ。
     */
    static boolean isBuilt(BlockPos pos) {
        Minecraft minecraft = Minecraft.getInstance();

        return minecraft.level != null && !minecraft.level.isOutsideBuildHeight(pos.getY())
                && minecraft.levelRenderer.isSectionCompiled(pos);
    }

    /**
     * このフレーム、ゲーム自身のエンティティループがこのエンティティを描いたか／描くか——ゲーム自身の判定で問うので、
     * 二重描画も描き漏らしも起きない。
     *
     * <p>ループがエンティティを描くのは、クライアントが構築済みチャンクセクションを持つ場所か、建築高度より上だけ。
     * その後、遠方面より遠ければ投影がクリップする。
     */
    static boolean gameDraws(Entity entity, Minecraft minecraft, Vec3 eye, double farPlane) {
        BlockPos pos = entity.blockPosition();
        boolean loopDraws = minecraft.level.isOutsideBuildHeight(pos.getY())
                || minecraft.levelRenderer.isSectionCompiled(pos);

        return loopDraws && entity.position().distanceToSqr(eye) < farPlane * farPlane;
    }

    // ------------------------------------------------------------------
    // ジオメトリ
    // ------------------------------------------------------------------

    /**
     * その距離にある物を遠方面の内側へ収めるための、拡大率かつ移動係数。
     *
     * <p>{@code PULL_MARGIN × 遠方面} より近い物では1。それより遠いと、真の距離が無限大へ向かうにつれ描画距離が
     * そこから {@code (PULL_MARGIN + PULL_SPREAD) × 遠方面} へ向かって上がる。だから距離の違う2つのゴーストは今も
     * 違う深度に、正しい順序で描かれ、どちらも面そのものには到達しない。
     *
     * <p>この MOD のパーティクルも同じ写像を通る（{@link com.ashvehicles.client.particle.ParticleReach} 参照）。
     * <b>同じでなければならない。</b>機体とその排気は同じ距離にある。片方だけを引き寄せれば煙が機体から離れる。
     */
    public static double pull(double away, double farPlane) {
        double reach = farPlane * PULL_MARGIN;

        if (away <= reach) {
            return 1.0;
        }

        double drawnAt = reach * (1.0 + PULL_SPREAD * (1.0 - reach / away));

        return drawnAt / away;
    }

    /**
     * ゲーム自身の霧が、このフレーム、この真の距離でどれだけ濃いか。0が素通し、1が霧の色そのもの。
     *
     * <p>{@code start}・{@code end} はゲームが this frame 用に立てた値そのものであり、天候・バイオーム・視界内の
     * 液体・描画距離設定の全てを既に織り込んでいる——{@link DHFog} が知らないのはまさにこの帯だ。ゲームのシェーダー
     * 自身と同じ線形補間を、線形フォールオフの {@link DHFog#thickness} と同じ式で行う。
     */
    public static float vanillaFogThickness(double distance, float start, float end) {
        if (end <= start) {
            return 0.0F;
        }

        return Mth.clamp((float) ((distance - start) / (end - start)), 0.0F, 1.0F);
    }

    /** ゴーストの箱が、描かれる形で視錐台内にあるか。 */
    private static boolean inView(Frustum frustum, GhostSnapshot snapshot, Vec3 position, Vec3 eye, double pull) {
        AABB bounds = snapshot.bounds();

        if (pull >= 1.0) {
            return frustum.isVisible(bounds.move(position));
        }

        // 描画時と同様、視点を中心に拡縮する。空の同じ部分が、より近くに来る。
        Vec3 drawnAt = eye.add(position.subtract(eye).scale(pull));
        AABB drawn = new AABB(
                bounds.minX * pull, bounds.minY * pull, bounds.minZ * pull,
                bounds.maxX * pull, bounds.maxY * pull, bounds.maxZ * pull).move(drawnAt);

        return frustum.isVisible(drawn);
    }

    /**
     * 誰かが地面を描いている距離（ブロック）。その9/10を超えるとゴーストは実体ではなくゴースト——半透明の、空を背にした
     * 接触点——として描かれる。内側では背後に地面があるので実体として描かれる。
     *
     * <p><b>引き継ぎ距離より手前には決して来ない。</b>描画距離8チャンク（128ブロック）で DH を使っていないクライアント
     * では、9/10 は115ブロックであり、ゴーストパスが受け取る {@code ghostStartDistance}（既定128）より手前に落ちる。
     * するとゴーストは生まれた瞬間から半透明側にいることになり、上の階層——背後に地面がある間は実体として描く方——が
     * 一度も使われない。目の前の機体が引き継ぎ距離を跨いだ途端に透け始めるのはこれが理由だ。半透明は「背後に何も
     * 無い」ことの表現なのだから、地面がまだ描かれている場所でそれを出してはならない。
     */
    public static double ghostStyleRadius() {
        double vanilla = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0;
        double drawn = Math.max(vanilla, DHIntegration.drawnRadius()) * 0.9;

        return Math.max(drawn, GhostConfig.startDistance());
    }

    // ------------------------------------------------------------------
    // デバッグ用の数値
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // どのステージで描くか
    // ------------------------------------------------------------------

    /**
     * このパスが描くフレーム内ステージ。イベントごとに1回問う。
     *
     * <p>保持せずイベントごとに問うのは、ゲーム稼働中に答えが変わるからだ。シェーダーパックはメニュー1つ先にあり、
     * 飛行中に有効化したユーザーは、さもないと次の再起動まで空っぽの空を飛ぶことになる。問い合わせは boolean への
     * バインド済みメソッドハンドルで、コストは無に等しい。
     */
    public static RenderLevelStageEvent.Stage passStage() {
        return activeStage();
    }

    /** Iris シェーダーパックがフレームを持っているか。コクピットの画面も同じ理由で描く段を移す。 */
    public static boolean shadersInUse() {
        return IrisShaders.inUse();
    }

    private static RenderLevelStageEvent.Stage activeStage() {
        return IrisShaders.inUse()
                ? RenderLevelStageEvent.Stage.AFTER_LEVEL
                : RenderLevelStageEvent.Stage.AFTER_PARTICLES;
    }

    /**
     * 現在 Iris シェーダーパックがフレームを持っているか。Iris 自身へ問う。
     *
     * <p>依存としてではなく {@code IrisApi} へリフレクションで問う。Iris はパックが同梱する物であってこの MOD が必要
     * とする物ではないし、問う唯一の事柄——シェーダーパックが使用中か——は Iris 側で安定した API だ。インストール済み
     * だがパック未選択は「未使用」と数える。それが正しい。その場合ゲームが自分でフレームを組み立てるので、通常のステージ
     * が設計通り機能する。まったく存在しなければハンドルは見つからず、答えは常に no になる。
     */
    private static final class IrisShaders {
        @Nullable
        private static final MethodHandle IN_USE = find();

        static boolean inUse() {
            if (IN_USE == null) {
                return false;
            }

            try {
                return (boolean) IN_USE.invokeExact();
            } catch (Throwable refused) {
                return false;
            }
        }

        @Nullable
        private static MethodHandle find() {
            try {
                Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                Object instance = api.getMethod("getInstance").invoke(null);

                return MethodHandles.publicLookup()
                        .unreflect(api.getMethod("isShaderPackInUse"))
                        .bindTo(instance);
            } catch (Throwable absent) {
                return null;
            }
        }

        private IrisShaders() {
        }
    }

    public static int drawnLastFrame() {
        return drawnLastFrame;
    }

    public static int culledLastFrame() {
        return culledLastFrame;
    }

    /** 前フレームで投影が打ち切られた距離。引き寄せの基準になる値。 */
    public static double farPlaneLastFrame() {
        return farPlaneLastFrame;
    }
}
