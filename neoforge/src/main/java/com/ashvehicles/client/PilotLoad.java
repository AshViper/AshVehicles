package com.ashvehicles.client;

import com.ashvehicles.AshVehicles;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;

import com.ashvehicles.entity.AircraftEntity;
import com.ashvehicles.item.GSuitItem;

/**
 * パイロットに掛かる荷重。機体ではなく<em>中の人間</em>の側の限界。
 *
 * <p>荷重そのものは前からある。{@code AircraftEntity.checkStructuralLoad} が設計耐Gを超えた機体を歪ませ、
 * 翼端は {@code VORTEX_LOAD} を超えると蒸気を曳く。つまり値は既に毎tick出ている——読んでいなかったのは
 * 座っている人間だけだ。
 *
 * <p><b>これが「引く」を技能にする。</b>今のところ操縦桿は引けば引くほど良い。旋回は荷重を代償に半径を
 * 買う取引なのに、代償を払うのが機体だけなら、パイロットにとっては上限が「壊れる手前」しか無い。視界が
 * 狭まり始めれば、旋回はもう一つの資源——自分自身——を消費する物になる。旋回に入る前に緩める、上りで
 * 稼いで下りで引く、そういう判断が生まれる場所はここしかない。
 *
 * <h2>数値</h2>
 *
 * <p>耐えられる荷重はパイロットが着ている物で決まる（{@link GSuitItem#tolerance}）。素で 9G、耐Gスーツの
 * ズボンで 13G、上下とも着て 15G。高い荷重を続けると体の反射で最大 +1G（{@link #REFLEX_MOST}）。
 *
 * <p><b>網膜は酸素の蓄えで持ちこたえる。</b>限界を越えても 4〜6 秒は見えていて、蓄えが減るにつれ縁から視野が
 * 狭まり、尽きると中心に穴を残して塞がる（ブラックアウト）。緩めれば 4 秒ほどで澄む。
 *
 * <p><b>意識は失わず、操縦桿も抜けない</b>（2026-11-08）。同日に入れた失神（G-LOC）と、その手前で操縦桿が
 * 抜ける作りは「遊びづらい」で外した。荷重が奪うのは視界だけ。限界も素 7G・スーツ 13G から上げてある。
 *
 * <p>負のGは別勘定にする。人間は下向きの荷重に遥かに弱く、限界は数字が小さいだけでなく症状も違う——
 * 血が頭へ抜けるので視界は暗くなるのではなく赤くなる。だから溜める袋も色も分けてある。
 *
 * <p><b>全部このクライアントの中だけで完結する。</b>荷重は操縦しているクライアントが自分の空力から
 * 算出しており（{@code AircraftEntity.getLoadFactor}）、暗転は絵とその人の操縦桿にしか影響しない。
 * サーバーへ送る物も、他人に見える物も無い。撃たれ方も飛び方も変わらないので、これは公平さの問題を
 * 持ち込まずに深さだけを足す種類の変更になる。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class PilotLoad implements LayeredDraw.Layer {
    private static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "pilot_load");

    /**
     * これより下（負側）へ振ると赤い方が溜まり始める。人間は下向きの荷重に遥かに弱い。
     *
     * <p>正側の限界（{@link GSuitItem#tolerance}）と違い、耐Gスーツを着ても変わらない。袋が締めるのは脚と
     * 腹で、血を頭へ押し戻す側の荷重には何もしない。
     *
     * <p><b>これまで一度も成立していなかった。</b>{@code AircraftEntity.getLoadFactor} が絶対値を
     * 返していたので、押し込んでも読みは正のままで、赤化の条件に届く値が存在しなかった。2026-09-06 に
     * 荷重へ符号を戻して初めて生きた条件になっている。
     *
     * <p>−3（−1.5 から）。正側を 10 にした時に（今は素 7・スーツで 13）、負側だけが日常の機動で発火しないように。実機の
     * 赤化（血が頭へ抜けて視界が赤らむ）の始まりは −2 から −3 あたりで、正側との比も人間の実際の
     * 耐性差に近い。宙返りの頂点を越える程度は 0 から −1 なので、ここへ届くのは意図して押し込んだ時だけだ。
     */
    private static final float NEGATIVE_TOLERANCE = -3.0F;

    /**
     * 網膜の酸素の蓄えが、限界を越えた荷重の下で 1 tick に減る量。{@code DRAIN_BASE + DRAIN_PER_G × 超過}。
     *
     * <p>頭へ血が届かなくなっても、組織に残った酸素で 4〜6 秒は働く。だから蓄えが尽きるまでの時間は超過の大きさに
     * あまり依らない——限界の 1G 上で約 6 秒、5G 上でも約 3.5 秒。
     */
    private static final float DRAIN_BASE = 0.0068F;
    private static final float DRAIN_PER_G = 0.0015F;

    /** 限界より下にいる間に蓄えが戻る量（1 tick）。空から約 4 秒で満ちる。 */
    private static final float REFILL = 0.012F;

    /** 網膜の蓄えがここまで減ると視野が狭まり始める。0 で視野は塞がる。 */
    private static final float EYE_SHOWS = 0.6F;

    /**
     * 高い荷重を続けると体が応える分（G）。圧受容器の反射で心拍と血管の張りが上がり、6〜10 秒かけて限界が 1G ほど
     * 上がる。急に引いた時にはまだ無いので、ゆっくり入った旋回の方が長く耐えられる。
     */
    private static final float REFLEX_MOST = 1.0F;
    /** 反射が育つ荷重。これより下では緩む。 */
    private static final float REFLEX_LOAD = 3.0F;
    /** 反射が育つ速さ（1 tick）。8 秒で満ちる。 */
    private static final float REFLEX_GROWTH = REFLEX_MOST / 160.0F;
    /** 反射が緩む速さ（1 tick）。10 秒で抜ける。 */
    private static final float REFLEX_DECAY = REFLEX_MOST / 200.0F;

    /**
     * 負側の溜まる速さ。正側より速い——赤化は暗転より早く来る。
     *
     * <p>正側の蓄えより速く満ちる。−5G を押し続けて約 3 秒で満ちる。
     * 人間が下向きの荷重で参るのは上向きより早い、という差をここで表している。
     */
    private static final float RED_PER_G = 0.035F;

    /** 緩めてから1tickで抜ける量（負の G の側）。約3秒で澄む。 */
    private static final float RELIEF = 0.017F;

    /** 赤化の視界が狭まり始める溜まり具合。 */
    private static final float ONSET = 0.30F;

    /** 視野が絞られる限界。1で塞がるのではなく、隅に穴が残る——完全な黒は不具合に見える。 */
    private static final float TUNNEL_MOST = 0.86F;

    /** 縁から中心へ向けて描く帯の数。多いほど滑らか。 */
    private static final int BANDS = 14;

    private static final int BLACK = 0x000000;
    private static final int BLOOD = 0x8A0F12;

    /** 網膜の酸素の蓄え。1 で満ち、0 で視野が塞がる。 */
    private static float eye = 1.0F;
    /** 体の反射が足している耐性（G）。 */
    private static float reflex;
    /** 視界の塞がり具合（描画用）。0で澄んだ視界、1で暗転。 */
    private static float strain;
    /** 負のGで溜まる方。0で澄んだ視界、1で赤で塞がる。 */
    private static float red;
    /** 描画が補間に使う前tickの値。tickの中で階段状に暗くならないように。 */
    private static float strainO;
    private static float redO;

    private PilotLoad() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        strainO = strain;
        redO = red;

        Minecraft minecraft = Minecraft.getInstance();

        // 操縦しているクライアントだけが荷重を持つ。同乗者も見物人も、自分の内耳で感じる物は無い。
        if (minecraft.isPaused() || minecraft.player == null
                || !(minecraft.player.getVehicle() instanceof AircraftEntity aircraft)
                || !aircraft.isControlledByLocalInstance() || aircraft.isWrecked()) {
            relax();

            return;
        }

        float load = aircraft.getLoadFactor(aircraft.getDeltaMovement());

        // 体の反射。高い荷重を続けている間に育ち、緩めると抜ける。
        reflex = load > REFLEX_LOAD
                ? Math.min(reflex + REFLEX_GROWTH, REFLEX_MOST)
                : Math.max(reflex - REFLEX_DECAY, 0.0F);

        // 着ている物で毎tick読み直す。飛びながら脱ぐことはできないが、乗る前に着替えた分はそのまま効く。
        float tolerance = GSuitItem.tolerance(minecraft.player) + reflex;

        eye = deplete(eye, load - tolerance);

        // 視界: 網膜の蓄えが EYE_SHOWS を割ると縁から狭まり、0 で塞がる。
        strain = Mth.clamp((EYE_SHOWS - eye) / EYE_SHOWS, 0.0F, 1.0F);

        if (load < NEGATIVE_TOLERANCE) {
            red = Math.min(red + (NEGATIVE_TOLERANCE - load) * RED_PER_G, 1.0F);
        } else {
            red = Math.max(red - RELIEF, 0.0F);
        }
    }

    /** 蓄えを1 tick 動かす。{@code excess} が正なら減り（超過に弱く比例）、それ以外は戻る。 */
    private static float deplete(float reserve, float excess) {
        return excess > 0.0F
                ? Math.max(reserve - (DRAIN_BASE + DRAIN_PER_G * excess), 0.0F)
                : Math.min(reserve + REFILL, 1.0F);
    }

    /** 機体から降りた、あるいは落ちた。抱えていた物は持ち歩かない。 */
    private static void relax() {
        eye = Math.min(eye + REFILL, 1.0F);
        reflex = Math.max(reflex - REFLEX_DECAY, 0.0F);
        strain = Mth.clamp((EYE_SHOWS - eye) / EYE_SHOWS, 0.0F, 1.0F);
        red = Math.max(red - RELIEF, 0.0F);
    }

    @SubscribeEvent
    public static void onRegisterGuiLayers(RegisterGuiLayersEvent event) {
        // 計器の上。視界が狭まるのはパイロットの目に起きることであり、目が塞がれば計器も読めない。
        // 閃光（{@link BlastFlash}）が計器の下にいるのと逆の理由だ。
        event.registerAboveAll(ID, new PilotLoad());
    }

    @Override
    public void render(GuiGraphics graphics, DeltaTracker delta) {
        float partial = delta.getGameTimeDeltaPartialTick(false);
        float grey = Mth.lerp(partial, strainO, strain);
        float blood = Mth.lerp(partial, redO, red);

        if (grey > 0.0F) {
            tunnel(graphics, grey, BLACK);
        }

        if (blood > ONSET) {
            tunnel(graphics, (blood - ONSET) / (1.0F - ONSET), BLOOD);
        }
    }

    /**
     * 視野を縁から絞る。
     *
     * <p>画面全体を一様に暗くするのではない。荷重で失われるのは<em>周辺</em>視野が先で、中心は最後まで
     * 残る——だから狭まっていく穴として描く。一様な暗転は「目が見えなくなっていく」ではなく「夜になった」
     * に見えるし、計器も同時に読めなくなって何が起きているのか分からなくなる。
     *
     * @param amount 0で何もせず、1で最も絞られた状態
     */
    private static void tunnel(GuiGraphics graphics, float amount, int colour) {
        float shut = Mth.clamp(amount, 0.0F, 1.0F);

        if (shut <= 0.0F) {
            return;
        }

        VertexConsumer buffer = graphics.bufferSource().getBuffer(RenderType.gui());
        PoseStack.Pose pose = graphics.pose().last();
        float wide = graphics.guiWidth();
        float tall = graphics.guiHeight();
        // 一番内側の帯がどこまで来るか。画面の中心までは決して閉じない。
        float reach = shut * TUNNEL_MOST;

        for (int band = 0; band < BANDS; band++) {
            // 外側の帯ほど濃く、内側ほど薄い。境目を作らずに滲ませるため。
            float outer = (float) band / BANDS;
            float inner = (float) (band + 1) / BANDS;
            int outerTint = tint(shut * fade(outer), colour);
            int innerTint = tint(shut * fade(inner), colour);

            if (shut * fade(outer) <= 0.002F) {
                continue;
            }

            float from = outer * reach;
            float to = inner * reach;

            // 上下左右の4本。角が二重に塗られるが、角は最も濃くあるべき場所なので都合がよい。
            //
            // <p>1本ごとに<b>外縁と内縁で違う濃さを渡す</b>。頂点色は面の上で補間されるので、帯の中が
            // 単色ではなく連続した勾配になる——これがグラデーションの滑らかさの全部だ。単色で塗って
            // いた頃は、どれだけ帯を増やしても縞は縞のまま残った。濃さの曲線が2次なので帯そのものは
            // 今も要るが、各帯は曲線を折れ線で近似する区間であって、段差ではなくなる。
            fadeY(buffer, pose, 0.0F, from * tall, wide, to * tall, outerTint, innerTint);
            fadeY(buffer, pose, 0.0F, tall - to * tall, wide, tall - from * tall, innerTint, outerTint);
            fadeX(buffer, pose, from * wide, 0.0F, to * wide, tall, outerTint, innerTint);
            fadeX(buffer, pose, wide - to * wide, 0.0F, wide - from * wide, tall, innerTint, outerTint);
        }
    }

    /**
     * 縁からの距離に対する濃さ。0（縁）で1、1（内端）で0。
     *
     * <p>2次にしてあるのは、線形だと内端の手前まで一様に濃く見えて「窓枠」になるからだ。周辺視野の
     * 失われ方は縁で急に、中心へ向かって緩やかになる。
     */
    private static float fade(float depth) {
        float left = 1.0F - Mth.clamp(depth, 0.0F, 1.0F);

        return left * left;
    }

    /** 縦に濃さが変わる帯。{@code y0} 側と {@code y1} 側で色を分ける。 */
    private static void fadeY(VertexConsumer buffer, PoseStack.Pose pose,
            float x0, float y0, float x1, float y1, int atY0, int atY1) {
        buffer.addVertex(pose, x0, y0, 0.0F).setColor(atY0);
        buffer.addVertex(pose, x0, y1, 0.0F).setColor(atY1);
        buffer.addVertex(pose, x1, y1, 0.0F).setColor(atY1);
        buffer.addVertex(pose, x1, y0, 0.0F).setColor(atY0);
    }

    /** 横に濃さが変わる帯。{@code x0} 側と {@code x1} 側で色を分ける。 */
    private static void fadeX(VertexConsumer buffer, PoseStack.Pose pose,
            float x0, float y0, float x1, float y1, int atX0, int atX1) {
        buffer.addVertex(pose, x0, y0, 0.0F).setColor(atX0);
        buffer.addVertex(pose, x0, y1, 0.0F).setColor(atX0);
        buffer.addVertex(pose, x1, y1, 0.0F).setColor(atX1);
        buffer.addVertex(pose, x1, y0, 0.0F).setColor(atX1);
    }

    private static int tint(float alpha, int colour) {
        return (Mth.clamp((int) (alpha * 255.0F), 0, 255) << 24) | colour;
    }
}
