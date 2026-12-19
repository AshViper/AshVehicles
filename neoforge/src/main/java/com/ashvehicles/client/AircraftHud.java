package com.ashvehicles.client;

import java.util.List;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.vehicle.Attitude;
import com.ashvehicles.aircraft.AircraftDefinition;
import com.ashvehicles.data.Definitions;
import com.ashvehicles.entity.AircraftEntity;
import com.ashvehicles.item.HmdItem;
import com.ashvehicles.sensor.Contact;
import com.ashvehicles.sensor.Iff;
import com.ashvehicles.sensor.Threat;
import com.ashvehicles.weapon.GunStations;
import com.ashvehicles.weapon.WeaponDefinition;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import org.joml.Quaternionf;

/**
 * 機体に搭乗している間、世界の上に描かれる計器類。
 *
 * <p>ここにあるのはパイロットが実際に読む物だ。速度、高度、上下の向き、方位、そしてエンジンと可動部の状態。画面中央
 * には2つのマークがあり、区別する価値がある。ボアサイトは機首の指す方向。飛行経路マーカーは機体が実際に進んでいる
 * 方向で、上昇中やきつい旋回中は同じ場所ではない。両者の隙間が可視化された迎角だ。機関砲を選択すると3つ目が加わる。
 * ピッパー、つまり弾が落ちる位置で、三人称カメラからはこれもボアサイトの位置とは違う——{@link GunSight} 参照。
 *
 * <p>右上隅には {@link HitReadout}。直近数発が撃った相手のどこに当たったかを示す。ここの他の全ては「弾を撃ち出す」
 * ことについての物だが、これだけが「着弾したとき何が起きたか」を伝える。1マイル先への連射の結末は、パイロットが自分で
 * 見届けられる物ではない。
 *
 * <p>全て、全クライアントへ届く状態から読む。だから搭乗者にもパイロットと同じ計器が見え、0並びのパネルにはならない。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class AircraftHud implements LayeredDraw.Layer {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "aircraft_hud");

    static final int GREEN = 0xFF3BE86A;
    static final int DIM = 0xB03BE86A;
    static final int WARNING = 0xFFFF5A3B;
    static final int SHADOW = 0x90000000;
    /** 射出ハンドルの目盛りの、まだ引けていない側。 */
    private static final int EJECT_EMPTY = 0x50FF5A3B;
    /** 同じ目盛りの幅（ピクセル）。 */
    private static final int EJECT_BAR = 60;

    /**
     * IFF の色。味方は青、敵は琥珀、判定の付かない相手は計器の地の色そのまま。
     *
     * <p>敵に赤を使わない。赤はこの計器では「今すぐ何かしろ」の色——ロック、被ロック、ミサイル——であり、
     * チーム戦のスコープに載る物の大半は敵になる。そこを赤で埋めれば、本当に赤くなった1件を見つけられ
     * なくなる。琥珀は緑から十分離れていて、しかもまだ警報ではない。
     *
     * <p>{@link com.ashvehicles.sensor.Iff#UNKNOWN} が緑なのも同じ理由の裏返しで、チームを作っていない
     * ワールドでは全接触がこれになる。そこで画が変わらないことが正しい。
     */
    static final int IFF_FRIEND = 0xFF4FC3F7;
    static final int IFF_HOSTILE = 0xFFE8B33B;

    /**
     * 接触1件を描く色。スコープの点も HMD の菱形も、これ1つから取る。
     *
     * <p><b>味方はロックしていても青のまま。</b> 他は従来どおりロックすれば赤になる。ここが IFF の入って
     * いる意味そのものだ——両方を色で表そうとすると、この計器が最も伝えなければならない1件、つまり味方を
     * 捉えてしまっている接触が、敵を捉えている接触と同じ画になる。ロックされていること自体はスコープなら
     * 上下の括弧が、HMD なら菱形の大きさが言う。
     */
    static int contactColour(Iff iff, boolean locked) {
        if (iff == Iff.FRIEND) {
            return IFF_FRIEND;
        }

        return locked ? WARNING : switch (iff) {
            case HOSTILE -> IFF_HOSTILE;
            default -> GREEN;
        };
    }

    /** 同じ色を、計器の地に沈む明るさで。まだ何も起きていない接触のため。 */
    static int dim(int colour) {
        return (colour & 0x00FFFFFF) | (DIM & 0xFF000000);
    }

    /** 表示が琥珀色に変わる、機体残存率の閾値。 */
    private static final float LOW_HEALTH = 0.3F;

    /**
     * 燃料計が琥珀色に変わる残量の割合。
     *
     * <p>実機で BINGO と呼ぶ物——「今引き返せば帰り着ける残量」——にあたる。2割にしてあるのは、この世界の
     * 機体が概ね全開10分を積んでいるからで、残り2分は基地が見える範囲に居るなら足り、居ないなら足りない。
     * その線が引かれていること自体が、燃料を数字から判断に変えている。
     */
    private static final float BINGO_FUEL = 0.2F;

    /**
     * ヘリの表示が緑に変わるローター回転数（%）。
     *
     * <p>100ではない。揚力はその2乗に比例するので最後の数%はほとんど価値が無いし、到達した瞬間にしか目盛りに乗らない
     * 針は誰にも読めない。これは「コレクティブを引けば何かが起きる」点だ。
     */
    private static final int ROTOR_READY = 95;

    /**
     * ピッチ1度あたり水平線が滑る画面ピクセル数。
     *
     * <p>ワールドの見え方に近い値であること。この目盛りが答えるのは「機首が何度上を向いているか」ではなく
     * 「あの尾根の上を越えられるか」であり、それはラダーの段が窓の外の物と同じ場所に乗っているときにしか
     * 答えられない。標準的な視野角で1度はおよそ4〜5pxになる。
     */
    private static final float PIXELS_PER_DEGREE = 5.0F;
    /** ピッチラダーの目盛り間隔（度）。 */
    private static final int LADDER_STEP = 5;
    /** 機首から上下この角度までの段だけを描く。 */
    private static final int LADDER_SPAN = 15;
    /** 段の外端までの幅と、中央の飛行経路マーカーのために空ける幅。 */
    private static final int LADDER_WIDTH = 40;
    private static final int RUNG_GAP = 14;
    /**
     * 水平線の長さ。機体シンボルの翼より長い。
     *
     * <p>短いと水平飛行で翼の下に丸ごと隠れてしまい、「水平線が見えない」のか「水平線がそこに無い」のかが
     * 区別できなくなる。翼の外へ突き出ていれば、重なっている間もそこに在ることが見えている。
     */
    private static final int HORIZON_WIDTH = 100;
    /**
     * 水平線と、その外に置く目盛りとの間に必ず空ける幅（本体の座標系のピクセル）。
     *
     * <p>0でも重なりはしないが、隣り合った2本の縦線は1本の太い線に見える。外を見る帯はここから始まる。
     */
    private static final int TAPE_GAP = 22;
    /** 速度と高度の箱の幅（計器の座標系）。 */
    private static final int BOX_WIDTH = 34;
    /**
     * 爆弾の着弾環の地上での幅（ブロック）。画面上の大きさではなくワールド上の大きさで描くので、乗っている地面と同様に
     * 距離とともに縮むし、意味も持つ——爆弾が到達したときおおよそ何を吹き飛ばすか、である。
     */
    private static final double BOMB_RING_BLOCKS = 6.0;

    @SubscribeEvent
    public static void onRegisterGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAbove(VanillaGuiLayers.CROSSHAIR, ID, new AircraftHud());
    }

    @Override
    public void render(GuiGraphics graphics, DeltaTracker delta) {
        Minecraft minecraft = Minecraft.getInstance();

        if (minecraft.player == null || minecraft.options.hideGui) {
            return;
        }

        if (!(minecraft.player.getVehicle() instanceof AircraftEntity aircraft)) {
            return;
        }

        float partialTick = delta.getGameTimeDeltaPartialTick(false);
        Quaternionf attitude = aircraft.getAttitude(partialTick);
        Vec3 velocity = aircraft.getVelocity();
        double speed = velocity.length();

        int centreX = graphics.guiWidth() / 2;
        int centreY = graphics.guiHeight() / 2;

        // ターゲティングポッドを覗いている間、以下は一切描かない。下の各マークはキャノピー越しのパイロット自身の視線
        // に対して配置されるが、ポッドは8倍のレンズでまったく別の方向を見ている。PodDisplay 参照。
        if (PodDisplay.draw(graphics, minecraft, aircraft, partialTick, centreX, centreY)) {
            HitReadout.draw(graphics, minecraft.font);

            return;
        }

        // 砲座の乗員も同じ。あちらの画面は砲身に固定された箱から来る映像で、以下の各マークはどれも、機首の
        // 向きに対して置かれるか、操縦桿を握っている者にしか意味が無いかのどちらかだ。GunnerDisplay 参照。
        if (GunnerDisplay.draw(graphics, minecraft, aircraft, partialTick, centreX, centreY)) {
            HitReadout.draw(graphics, minecraft.font);

            return;
        }

        // 先に、窓の外に合わせて描かれる印。水平線もラダーも照準も、そこに在る物と同じ場所に乗っている
        // ことに意味があるので、大きさは本体の座標系のまま動かさない。{@link HudScale} 参照。
        //
        // <p>HMD を被っていれば、全部が頭に付いて来る——中央の姿勢・マーク・ロック枠も、B スコープと警戒受信機
        // も、計器も画面いっぱいに出る。被っていなければ、一人称で残るのはコクピットの中のガラス板 1 枚、つまり
        // HUD だけだ。照準・数値・警告・着弾表示は MFD と同じく模型の一部としてその板に描かれ、首を振れば板は
        // 視界の外へ出る。{@link HmdItem}・{@link CockpitDisplays#drawHud} 参照。
        boolean hmd = HmdItem.isWorn(minecraft.player);

        if (hmd) {
            int[] path = speed < 0.05 ? null : project(minecraft, velocity.scale(1.0 / speed),
                    focalLength(minecraft, graphics), centreX, centreY);

            drawAttitude(graphics, attitude, centreX, centreY, path);
            drawMarkers(graphics, minecraft, aircraft, attitude, velocity, speed, centreX, centreY);
            drawGunSight(graphics, minecraft, aircraft, partialTick, centreX, centreY);
            drawLock(graphics, minecraft, aircraft, partialTick, centreX, centreY);
            drawHMDCues(graphics, minecraft, aircraft, partialTick, centreX, centreY);
            drawBombSight(graphics, minecraft, aircraft, centreX, centreY);

            drawInstruments(graphics, minecraft, aircraft, attitude, velocity, speed);
            RadarDisplay.draw(graphics, minecraft.font, aircraft);
        } else if (!minecraft.options.getCameraType().isFirstPerson()) {
            // 三人称にはコクピットが無く、覗き込むガラスも無い。照準と計器は画面に置いたまま描く。
            drawGunSight(graphics, minecraft, aircraft, partialTick, centreX, centreY);
            drawBombSight(graphics, minecraft, aircraft, centreX, centreY);
            drawInstruments(graphics, minecraft, aircraft, attitude, velocity, speed);
        }
        // 一人称で HMD が無ければ、画面には何も描かない。照準・数値・警告・着弾表示はコクピットの中のガラス板へ、
        // MFD と同じく模型の一部として描かれる。{@link CockpitDisplays#drawHud} 参照。

        // 射出ハンドルの目盛りはガラスに載せない。座席を引く者がどちらを向いていても見えなければならない。
        HudScale.push(graphics);
        drawEject(graphics, minecraft.font, HudScale.width(graphics) / 2, HudScale.height(graphics) / 2);
        HudScale.pop(graphics);
    }

    /** 外の何にも対応していない、読むための計器——数値・下の両隅の枠・警告・着弾表示。1段小さく描き、その分だけ画面を空ける。 */
    private static void drawInstruments(GuiGraphics graphics, Minecraft minecraft, AircraftEntity aircraft,
            Quaternionf attitude, Vec3 velocity, double speed) {
        HudScale.push(graphics);

        drawNumbers(graphics, minecraft.font, aircraft, attitude, velocity, speed);
        drawPanels(graphics, minecraft, aircraft, attitude, velocity, speed);
        drawCaution(graphics, minecraft.font, aircraft, attitude, velocity, speed, HudScale.width(graphics) / 2);

        HudScale.pop(graphics);

        // 直近の着弾があれば、その結果。戦車乗員が得るのと同じ計器で、理由も同じだ。空から機関砲を撃つ距離では、
        // 当たった連射と外れた連射は照準の後ろからは見分けが付かない。これは自分で縮む。
        HitReadout.draw(graphics, minecraft.font);
    }

    /**
     * シーカー。選択中のミサイルが見ている物を囲む枠で、ロックが進むにつれ締まり、成立すると実線になる。シーカーを持た
     * ない兵装——全ての機関砲とロケット——では何も描かない。
     *
     * <p>枠は固定位置ではなく目標が実際に画面上にある場所へ描く。だからパイロットがまだ見つけていない目標を発見する
     * 手段にもなる。
     */
    private static void drawLock(GuiGraphics graphics, Minecraft minecraft, AircraftEntity aircraft,
            float partialTick, int centreX, int centreY) {
        WeaponDefinition weapon = aircraft.getWeapons().selectedWeapon();

        if (weapon == null || weapon.guidance().isEmpty()) {
            return;
        }

        // 据える系のシーカーは何も探していない。追うのはターゲティングポッドが捉えている物であり、ポッドはシーカーが
        // 見つけるのではなくパイロットが据える。ポッド内だけでなくここにも描くので、進入はキャノピー越しに飛べる——
        // 指示し、ポッドを仕舞い、機体を飛ばしても、マークは計器面に残っている。
        //
        // <p>レーザーだけを名指ししていた。{@code laid()} の3つ——光点・座標・照準線——はどれも同じ経路で目標を
        // 受け取り、どれも {@code WeaponMounts.seekerOf} が {@code TargetLock} を回さない。名指しから漏れた2つは
        // 下の枠の側へ落ち、シーカーが動いていないので「SEEK」を永久に表示していた。撃てるのに捕捉できない計器面
        // である。据える側は1つの述語で問うこと。
        if (weapon.guidance().get().seeker().laid()) {
            drawDesignation(graphics, minecraft, aircraft, partialTick, centreX, centreY);

            return;
        }

        Entity target = aircraft.getWeapons().lock().target();

        if (target == null) {
            String seeking = "SEEK";
            graphics.drawString(minecraft.font, seeking, centreX - minecraft.font.width(seeking) / 2,
                    centreY + 54, DIM, true);

            return;
        }

        boolean locked = aircraft.getWeapons().lock().isLocked();
        // シーカーは味方を避けない。避けさせずに、代わりに知らせる。判定はここで自分で出す——枠が描ける
        // 相手は手元にいる相手なので、スコープと違ってサーバーに訊く必要が無い。
        boolean friendly = Iff.between(aircraft, target) == Iff.FRIEND;
        Vec3 middle = target.getPosition(partialTick).add(0.0, target.getBbHeight() * 0.5, 0.0);
        Vec3 camera = minecraft.gameRenderer.getMainCamera().getPosition();
        int[] at = project(minecraft, middle.subtract(camera).normalize(), focalLength(minecraft, graphics),
                centreX, centreY);
        // 味方を捉えている間は、ロックの赤より身元の青を優先する。ロックが閉じたことは分かっていて、
        // 分かっていないのは相手が誰かの方だから。
        int colour = friendly ? IFF_FRIEND : locked ? WARNING : GREEN;

        if (at != null) {
            // ロックが閉じるにつれ枠が締まるので、目標から目を離さずに進行度を読める。
            float progress = aircraft.getWeapons().lock().progress(weapon.guidance().get());
            int half = Math.round(Mth.lerp(progress, 26.0F, 11.0F));

            corner(graphics, at[0] - half, at[1] - half, 1, 1, colour);
            corner(graphics, at[0] + half, at[1] - half, -1, 1, colour);
            corner(graphics, at[0] - half, at[1] + half, 1, -1, colour);
            corner(graphics, at[0] + half, at[1] + half, -1, -1, colour);
        }

        String status = friendly ? "FRIENDLY" : locked ? "LOCK" : "SEEK";

        // 画面の外の相手（全方位でロックできる TLS なら後ろにもいる）は、枠の代わりに時計の方位で言う。
        if (at == null) {
            status += " " + clockOf(aircraft, middle.subtract(aircraft.getPosition(partialTick))) + " O'CLOCK";
        }
        graphics.drawString(minecraft.font, status, centreX - minecraft.font.width(status) / 2,
                centreY + 54, colour, true);

        int range = (int) Math.round(aircraft.getPosition(partialTick).distanceTo(target.getPosition(partialTick)));
        String reach = range + " m";
        graphics.drawString(minecraft.font, reach, centreX - minecraft.font.width(reach) / 2,
                centreY + 64, DIM, true);
    }

    /** 機首を12時とした、相手の方位（1〜12）。機体の左右の軸で測るので、背面でも左右は取り違えない。 */
    private static int clockOf(AircraftEntity aircraft, Vec3 gap) {
        Vec3 nose = aircraft.getNoseVector();
        Vec3 right = Attitude.right(aircraft.getAttitude());
        double degrees = Math.toDegrees(Math.atan2(gap.dot(right), gap.dot(nose)));
        int clock = Math.floorMod(Math.round((float) (degrees / 30.0)), 12);

        return clock == 0 ? 12 : clock;
    }

    /**
     * ターゲティングポッドの捕捉位置を、捕捉している地面の上に描く。
     *
     * <p>シーカーが「探す頭」ではなく「光の点」である兵装向けの、{@link #drawLock} の対になる物。枠ではなく菱形にして
     * あるので、パイロットが手で置いたマークが、何かが自力で見つけたロックには見えない。締まるアニメーションも無い。
     * 締まる物が無いからだ——指示は保持されているか、いないかのどちらかである。
     *
     * <p>ポッドを積んでいなければ何も描かない。積んでいる兵装をそもそも使えない機体の計器面を、二度言わずに済ませる
     * ためだ。兵装表示の行が既に NO POD と伝えている。{@link com.ashvehicles.weapon.WeaponMounts#missingPod} 参照。
     */
    private static void drawDesignation(GuiGraphics graphics, Minecraft minecraft, AircraftEntity aircraft,
            float partialTick, int centreX, int centreY) {
        if (aircraft.getWeapons().missingPod(aircraft.getWeapons().selectedWeapon()) != null) {
            return;
        }

        Entity mark = aircraft.getDesignated();

        if (mark == null) {
            String none = "NO DESIG";
            graphics.drawString(minecraft.font, none, centreX - minecraft.font.width(none) / 2,
                    centreY + 54, DIM, true);

            return;
        }

        Vec3 middle = mark.getPosition(partialTick).add(0.0, mark.getBbHeight() * 0.5, 0.0);
        Vec3 camera = minecraft.gameRenderer.getMainCamera().getPosition();
        int[] at = project(minecraft, middle.subtract(camera).normalize(), focalLength(minecraft, graphics),
                centreX, centreY);

        if (at != null) {
            diamond(graphics, at[0], at[1], 7, WARNING);
        }

        String status = "DESIG";
        graphics.drawString(minecraft.font, status, centreX - minecraft.font.width(status) / 2,
                centreY + 54, WARNING, true);

        int range = (int) Math.round(aircraft.getPosition(partialTick).distanceTo(middle));
        String reach = range + " m";
        graphics.drawString(minecraft.font, reach, centreX - minecraft.font.width(reach) / 2,
                centreY + 64, DIM, true);
    }


    /** この機体のキューを最後に組み直した元の走査結果。新しい走査を同一性で検出するため。 */
    private static List<Contact> cuedFrom = List.of();
    /** {@link #cuedFrom} の各要素が立っていると算出された位置。同じ順序。 */
    private static Vec3[] cuedAt = new Vec3[0];

    /**
     * より広い画。レーダーが見つけた<em>対空陣地</em>を、隅のスコープ上だけでなく画面上の実際の位置へ印す。シーカー自身が
     * 捉えた物にだけ存在する {@link #drawLock} の枠と違い、これは機首をそちらへ向けるずっと前に描かれる——だからパイロットは
     * 首を振るべき方向を先に知る。スコープではなくヘルメット装着型キューの見た目にしてある。重要なのはどちらを見るかで
     * あって、スコープが綴る方位と距離ではない。
     *
     * <p><b>印を置くのはレーダーを積んだ地上車両だけ</b>（{@link Contact#emitter()}）。<b>スコープと同じ物を描かない
     * のは意図的だ。</b> 隅のスコープは見つけた物を全部並べる場所で、それでいい——読みに行く計器だから。こちらは風防越し
     * の視界そのものに重なるので、載せる資格の基準が違う。載せてよいのは「首を振ってでも位置を知っておくべき相手」だけで、
     * それはこちらを撃てる場所で電波を出している物だ。レーダーが世界にある物を残らず載せるようになった今
     * （{@code sensor.Sensors.worthLookingAt}）、全接触に印を置けば、視界は羊と落ちたアイテムの菱形で埋まる。
     *
     * <p>スコープ自身が描く元と同じ方位・距離・高度から求める——それがクライアントの持つ全てである理由は {@link Contact}
     * 参照。通知されたことすら無いかもしれないエンティティのワールド位置ではないのだ。再構成は {@code Sensors.sweep} を
     * 正確に鏡写しにする。上昇成分を除いた照準方向からの水平方位と、生の差分として送られた高度差から高さを復元する。
     *
     * <p><b>走査ごとに1度固定し、毎フレーム追いかけない。</b>レーダーは連続的には見ない——{@code Radar.sweepTicks}
     * 参照——ので、この古さの方位が正直でいられるのは「届いた時点でこの機体が立って向いていた位置」に対してだけだ。代わりに
     * <em>現在の</em>位置と方位から毎フレーム再構成すると、その後この機体が飛んだり回ったりした分だけ全キューが空を横切って
     * 引きずられる。使っている最中の戦闘機では、それは走査間隔1回分の運動量の大半にあたる。よってワールド上の点は、
     * {@link #cuedFrom} が {@link RadarReadout} の保持内容と一致しなくなって新しい走査が検出された瞬間に1度求め、
     * そこに保持する——スコープ自身と正確に同じだけ古く、正確に同じだけ正直に。
     */
    private static void drawHMDCues(GuiGraphics graphics, Minecraft minecraft, AircraftEntity aircraft,
            float partialTick, int centreX, int centreY) {
        List<Contact> contacts = RadarReadout.ranged();

        if (contacts.isEmpty()) {
            cuedFrom = List.of();
            cuedAt = new Vec3[0];

            return;
        }

        if (contacts != cuedFrom) {
            Vec3 along = flatAim(aircraft, partialTick);
            Vec3 right = new Vec3(-along.z, 0.0, along.x);
            Vec3 origin = aircraft.getPosition(partialTick);
            Vec3[] rebuilt = new Vec3[contacts.size()];

            for (int i = 0; i < contacts.size(); i++) {
                Contact contact = contacts.get(i);
                double range = contact.range();
                double climb = contact.altitude();
                double horizontal = Math.sqrt(Math.max(0.0, range * range - climb * climb));
                double bearing = Math.toRadians(contact.bearing());

                rebuilt[i] = origin.add(along.scale(Math.cos(bearing)).add(right.scale(Math.sin(bearing)))
                        .scale(horizontal)
                        .add(0.0, climb, 0.0));
            }

            cuedFrom = contacts;
            cuedAt = rebuilt;
        }

        Vec3 camera = minecraft.gameRenderer.getMainCamera().getPosition();
        float focal = focalLength(minecraft, graphics);

        for (int i = 0; i < cuedFrom.size(); i++) {
            Contact contact = cuedFrom.get(i);

            if (!contact.emitter()) {
                continue;
            }

            int[] at = project(minecraft, cuedAt[i].subtract(camera).normalize(), focal, centreX, centreY);

            if (at != null) {
                // まだ何も起きていないキューは沈めるが、身元は保つ。ロックした1件だけが地の明るさから
                // 上がってくる。判定の付かない相手ではこれは従来どおりの DIM と WARNING になる。
                int colour = contactColour(contact.iff(), contact.locked());

                diamond(graphics, at[0], at[1], contact.locked() ? 7 : 5,
                        contact.locked() ? colour : dim(colour));
            }
        }
    }

    /** 上昇成分を除いた照準方向。水平方位をワールド方位へ戻すのに使う。 */
    private static Vec3 flatAim(AircraftEntity aircraft, float partialTick) {
        Vec3 direction = aircraft.getAimDirection(partialTick);
        Vec3 level = new Vec3(direction.x, 0.0, direction.z);

        return level.lengthSqr() < 1.0E-8 ? new Vec3(0.0, 0.0, 1.0) : level.normalize();
    }

    /**
     * 機首上の照準。選択中の兵装によって別の計器になる。
     *
     * <p>兵装ごとに照準方法が違うのだから、表示も違ってしかるべきだ。機関砲やロケットは機体を向けて狙うので、機首上には
     * 機首の位置を示す素の十字だけを置く。弾が<em>落ちる</em>位置を示すピッパーは別の場所の別のマークであり、
     * {@link #drawGunSight} の管轄だ。ミサイルはそもそも狙わない——<em>与えられる</em>——ので重要なのはシーカーがどこを
     * 見られるかであり、描く環はまさにロック可能な円錐だ。爆弾は飛ぶことで狙うので、マークはここではなく落着する地面の
     * 上にある。
     *
     * @param focal 視線から1ラジアン外れると画面上で何ピクセルになるか。シーカーの円錐を正しい大きさの環に変える値
     */
    private static void drawSight(GuiGraphics graphics, AircraftEntity aircraft, int x, int y, float focal) {
        WeaponDefinition weapon = aircraft.getWeapons().selectedWeapon();
        WeaponDefinition.Type type = weapon == null ? null : weapon.type();

        if (type == WeaponDefinition.Type.BOMB) {
            // 機首上には何も描かない。爆弾はそこで狙う物ではないし、着弾環が全てを語る。
            return;
        }

        // 誘導する光線（TLS）。視野は全周なので円は描かず、照射鏡の菱形だけ。ロックすれば赤くなり、照射は相手へ向く。
        if (type == WeaponDefinition.Type.LASER && weapon.guidance().isPresent()) {
            int colour = aircraft.getWeapons().lock().isLocked() ? WARNING : DIM;

            for (int i = 0; i <= 8; i++) {
                graphics.fill(x - 8 + i, y - i, x - 7 + i, y - i + 1, colour);
                graphics.fill(x + i, y - 8 + i, x + i + 1, y - 7 + i, colour);
                graphics.fill(x + 8 - i, y + i, x + 9 - i, y + i + 1, colour);
                graphics.fill(x - i, y + 8 - i, x - i + 1, y + 9 - i, colour);
            }

            graphics.fill(x - 1, y - 1, x + 1, y + 1, colour);

            return;
        }

        if (type == WeaponDefinition.Type.MISSILE && weapon.guidance().isPresent()) {
            WeaponDefinition.Guidance guidance = weapon.guidance().get();

            // この弾が実際に縛られている円錐。自力で見る赤外線誘導なら弾自身の狭いシーカー視野。レーダー誘導なら
            // レールを離れる前にレーダーが指示するので、代わりに描くのはレーダー自身のはるかに広い走査範囲だ——
            // TargetLock#bestCandidate 参照。同じ選択を同じやり方で行っている。
            boolean radarCued = guidance.seeker() == WeaponDefinition.Guidance.Seeker.RADAR
                    && aircraft.radar().fitted();
            float angle = radarCued ? aircraft.radar().arc() : guidance.lockAngle();
            int radius = Math.round((float) Math.tan(Math.toRadians(angle)) * focal);
            boolean locked = aircraft.getWeapons().lock().isLocked();

            circle(graphics, x, y, Mth.clamp(radius, 10, 220), locked ? WARNING : DIM);
            graphics.fill(x - 1, y - 1, x + 1, y + 1, locked ? WARNING : DIM);

            return;
        }

        // 機関砲、ロケット、あるいは何も選択していない場合。計器が昔から持っている素のボアサイトだ。暗くしてある。
        // 機関砲にとってこれは照準ではなく機首だからだ——コックピットからは両者が重なるが、三人称カメラからは重ならないし、
        // 発砲の基準になるのはもう一方である。
        graphics.fill(x - 5, y, x + 5, y + 1, DIM);
        graphics.fill(x, y - 5, x + 1, y + 5, DIM);
    }

    /**
     * 本来のガンサイト。弾が落ちる位置と、動く物に当てるために機首をどこへ置くべきか。両者の求め方は {@link GunSight}
     * 参照。
     *
     * <p>ピッパーはカメラからの方向ではなく、弾が到達するワールド上の点に描く。コックピットからは同じマークだが、
     * 十数ブロック後ろかつ数ブロック上の三人称カメラからは別物であり、その差は「機銃掃射」と「目標手前の耕された溝」の
     * 差になる。残弾があれば緑、無ければ琥珀にするので、撃てるかどうかと向きが一目で分かる。その下に据えた対象までの
     * 距離も出す。パイロットが機銃掃射で目安にする数字だ。
     *
     * <p>見越し点は、今撃った弾が到達する頃に目標がいる位置へ置いた菱形で、弾の落下分だけ持ち上げてある。ピッパーを菱形へ
     * 合わせて撃てばよい。目標が弾の到達距離の外なら暗く、内側なら緑、機首が見越し点に十分近く今撃てば当たる状態では——
     * 文字付きで——琥珀になる。
     */
    private static void drawGunSight(GuiGraphics graphics, Minecraft minecraft, AircraftEntity aircraft,
            float partialTick, int centreX, int centreY) {
        // 砲座を持っている乗員には、機体が向いている方向ではなくその砲の照準を出す。撃つ物が違えば狙う線も
        // 違うのであり、1人で飛ぶパイロットはこの2つを兵装切り替えキーで行き来する。
        GunStations stations = aircraft.getStations();
        int station = stations.liveStationOf(minecraft.player);

        if (station != GunStations.NONE) {
            // 空の旋回パイロンでは何も描かない。引き金はその砲座に繋がっているので、パイロンの兵装の照準を
            // 代わりに出せば「撃てない物への照準」を約束することになる。
            ResourceLocation laidGun = stations.weaponOf(station);
            GunSight.Solution laid = laidGun == null ? null : GunSight.solve(aircraft, station);

            if (laid != null) {
                drawSight(graphics, minecraft, laid, Definitions.weapon(laidGun),
                        stations.rounds(station), partialTick, centreX, centreY);
            }

            return;
        }

        WeaponDefinition weapon = aircraft.getWeapons().selectedWeapon();

        if (weapon == null || !GunSight.aims(weapon)) {
            return;
        }

        GunSight.Solution sight = GunSight.solve(aircraft);

        if (sight == null) {
            return;
        }

        drawSight(graphics, minecraft, sight, weapon, aircraft.getWeapons().selectedAmmo(),
                partialTick, centreX, centreY);
    }

    /**
     * 照準そのものを描く。どの砲の解であっても同じマークだ——ピッパーと見越し点は「弾がどこから、どちらへ、
     * どれだけ落ちながら飛ぶか」だけでできており、それを撃つのがパイロットか砲手かは何も変えない。
     *
     * @param rounds その砲の残弾。ピッパーの色になる
     */
    private static void drawSight(GuiGraphics graphics, Minecraft minecraft, GunSight.Solution sight,
            WeaponDefinition weapon, int rounds, float partialTick, int centreX, int centreY) {
        float focal = focalLength(minecraft, graphics);
        Vec3 camera = minecraft.gameRenderer.getMainCamera().getPosition();
        // 前tickの値を読むのではなく、このフレームの機首方向から組み直す。1tick古いのはピッパーまでの距離だけであり、
        // マーク自体は機首の動きと同じなめらかさで追従する。
        Vec3 muzzle = sight.bore().muzzle(partialTick);
        Vec3 nose = sight.bore().direction(partialTick);
        Vec3 pipper = muzzle.add(nose.scale(sight.pipperRange())).add(sight.pipperDrop());
        int colour = rounds > 0 ? GREEN : WARNING;
        int[] at = project(minecraft, pipper.subtract(camera).normalize(), focal, centreX, centreY);

        if (at != null) {
            int x = at[0];
            int y = at[1];

            if (weapon.type() == WeaponDefinition.Type.GUN || weapon.type() == WeaponDefinition.Type.LASER) {
                // ピッパー。ガンサイトが迷子の点ではなくガンサイトとして読めるように。
                circle(graphics, x, y, 9, colour);
            } else {
                // 上下を開ける。ロケットは機関砲より散布するので、マークは「1発ごとの行き先の閉じた約束」に意図的に
                // していない。
                graphics.fill(x - 9, y, x - 3, y + 1, colour);
                graphics.fill(x + 4, y, x + 10, y + 1, colour);
            }

            graphics.fill(x - 1, y - 1, x + 1, y + 1, colour);

            if (sight.struck()) {
                String reach = Math.round(sight.pipperRange()) + " m";
                graphics.drawString(minecraft.font, reach, x - minecraft.font.width(reach) / 2, y + 12, DIM, true);
            }
        }

        Entity target = sight.target();

        if (target == null || target.isRemoved()) {
            return;
        }

        // 見越しを算出したtickから目標は動いているが、オフセットは動いていない。だからマークは、このフレームで目標が
        // 描かれる位置に乗って一緒に動く。
        Vec3 lead = target.getPosition(partialTick).add(0.0, target.getBbHeight() * 0.5, 0.0).add(sight.leadOffset());
        int[] mark = project(minecraft, lead.subtract(camera).normalize(), focal, centreX, centreY);

        if (mark == null) {
            return;
        }

        int leadColour = !sight.inRange() ? DIM : sight.onTarget() ? WARNING : GREEN;
        diamond(graphics, mark[0], mark[1], 6, leadColour);

        String reach = Math.round(sight.targetRange()) + " m";
        graphics.drawString(minecraft.font, reach, mark[0] - minecraft.font.width(reach) / 2, mark[1] + 10,
                leadColour, true);

        if (sight.inRange() && sight.onTarget()) {
            String cue = "SHOOT";
            graphics.drawString(minecraft.font, cue, mark[0] - minecraft.font.width(cue) / 2, mark[1] + 20,
                    WARNING, true);
        }
    }

    /**
     * 太さ1ピクセルの菱形。角で立てた正方形だ。GUI が描けるのは直立した矩形だけで、4つ並べても菱形ではなく箱にしか
     * ならないので、1ピクセルずつ歩いて描く。
     */
    static void diamond(GuiGraphics graphics, int centreX, int centreY, int radius, int colour) {
        for (int step = 0; step < radius; step++) {
            graphics.fill(centreX + step, centreY - radius + step, centreX + step + 1, centreY - radius + step + 1, colour);
            graphics.fill(centreX + radius - step, centreY + step, centreX + radius - step + 1, centreY + step + 1, colour);
            graphics.fill(centreX - step, centreY + radius - step, centreX - step + 1, centreY + radius - step + 1, colour);
            graphics.fill(centreX - radius + step, centreY - step, centreX - radius + step + 1, centreY - step + 1, colour);
        }
    }

    /**
     * 太さ1ピクセルの円を、中点アルゴリズムで描く。
     *
     * <p>描く手段が無いので自前で書いてある。GUI が提供するのは直立した矩形だけで、それを数個並べて作った環は菱形になる。
     * ここでは円の1/8を歩き、残り7つへ鏡映する。厳密であり、ピクセルごとの三角関数も要らない。
     *
     * <p><b>1ピクセルずつではなく連続区間で描く。</b>GUI が描けるのは矩形だけなので、1ピクセルに矩形1つ分——頂点4つと、
     * それを入れるバッチの検索——のコストがかかる。しかもシーカーの円錐は半径数百ピクセルの環で、誘導兵装を選択中は毎
     * フレーム描き直される。だがアルゴリズムは {@code x} を数ステップ据え置くし、据え置いている間の各ステップは、8つの
     * 八分円のうち4つでは前と同じ行に、残り4つでは同じ列に乗る。だから一続きの区間を矩形1つで置ける。同じピクセルが
     * 1/3の作業量で点灯するわけだ。
     */
    static void circle(GuiGraphics graphics, int centreX, int centreY, int radius, int colour) {
        if (radius < 1) {
            return;
        }

        int x = radius;
        int y = 0;
        int error = 1 - radius;
        // 現在の x を共有するステップの連続区間を、覆う y 値の範囲として持つ。
        int runRow = x;
        int runFrom = 0;

        while (x >= y) {
            y++;

            if (error < 0) {
                error += 2 * y + 1;
            } else {
                x--;
                error += 2 * (y - x) + 1;
            }

            // x が動いたとき——あるいは走査が終わったとき——にだけ、それまでの区間が確定する。
            if (x != runRow || x < y) {
                plotOctants(graphics, centreX, centreY, runRow, runFrom, y - 1, colour);
                runRow = x;
                runFrom = y;
            }
        }
    }

    /**
     * ある {@code x} における点の連続区間（y は {@code from} から {@code to} まで）を、8つの八分円すべてへ反射する。
     * 列 {@code centreX ± x} に縦の区間4つ、行 {@code centreY ± x} に横の区間4つ。
     */
    private static void plotOctants(GuiGraphics graphics, int centreX, int centreY, int x,
            int from, int to, int colour) {
        if (to < from) {
            return;
        }

        graphics.fill(centreX + x, centreY + from, centreX + x + 1, centreY + to + 1, colour);
        graphics.fill(centreX - x, centreY + from, centreX - x + 1, centreY + to + 1, colour);
        graphics.fill(centreX + x, centreY - to, centreX + x + 1, centreY - from + 1, colour);
        graphics.fill(centreX - x, centreY - to, centreX - x + 1, centreY - from + 1, colour);

        graphics.fill(centreX + from, centreY + x, centreX + to + 1, centreY + x + 1, colour);
        graphics.fill(centreX - to, centreY + x, centreX - from + 1, centreY + x + 1, colour);
        graphics.fill(centreX + from, centreY - x, centreX + to + 1, centreY - x + 1, colour);
        graphics.fill(centreX - to, centreY - x, centreX - from + 1, centreY - x + 1, colour);
    }

    /**
     * 今投下した爆弾が落ちる位置を、落着する地面の上に描く。
     *
     * <p>爆弾専用だ。必要とするのが爆弾だけだからである。他は当てたい物へ向けて撃つが、爆弾は手放してから見守る。これが
     * 無いと爆撃は、パイロットが学ぶことすらできない当てずっぽうになる。答えが判断の数秒後に届くからだ。
     *
     * <p>機体が上昇していて爆弾が視聴者の後方へ落ちる場合、マークは画面下から外れる。それが正直な答えだ。ここからでは、
     * 見える範囲のどこにも落ちない。
     *
     * <p>高高度からの爆弾はクライアントが持つチャンクの外へ落ちるので、そこでは {@link BombSight} が実ブロックへの
     * トレースではなく仮定した床に対して落下を求めるしかない。マークは描き続ける——高度こそパイロットがそれを必要とする
     * 場面だ——が暗くし、距離にチルダを付ける。ありのままに読めるようにするためだ。「向こうの地面がここの地面と同じ高さ
     * なら、正しい場所」である。
     */
    private static void drawBombSight(GuiGraphics graphics, Minecraft minecraft, AircraftEntity aircraft,
            int centreX, int centreY) {
        WeaponDefinition weapon = aircraft.getWeapons().selectedWeapon();

        if (weapon == null || !weapon.isDropped() || aircraft.getWeapons().selectedAmmo() <= 0) {
            return;
        }

        BombSight.Solution fall = BombSight.solve(aircraft, weapon);

        if (fall == null) {
            return;
        }

        Vec3 impact = fall.point();
        int colour = fall.estimated() ? DIM : GREEN;
        Vec3 camera = minecraft.gameRenderer.getMainCamera().getPosition();
        int[] at = project(minecraft, impact.subtract(camera).normalize(),
                focalLength(minecraft, graphics), centreX, centreY);

        if (at == null) {
            return;
        }

        // 落着する地面の上に描く環と、その中央の点。環の大きさは着弾までの距離で決めるので、目標が近くても1マイル先でも
        // 画面上で同じ大きさに留まるのではなく、実際のマークのように地面に乗る。
        double away = impact.distanceTo(camera);
        int radius = Mth.clamp((int) Math.round(BOMB_RING_BLOCKS / Math.max(away, 1.0)
                * focalLength(minecraft, graphics)), 4, 60);

        circle(graphics, at[0], at[1], radius, colour);
        graphics.fill(at[0] - 1, at[1] - 1, at[0] + 1, at[1] + 1, colour);

        // どれだけ前方に落ちるか。パイロットが実際に目安にする数字だ。
        int range = (int) Math.round(aircraft.position().distanceTo(impact));
        String reach = (fall.estimated() ? "~" : "") + range + " m";
        graphics.drawString(minecraft.font, reach, at[0] - minecraft.font.width(reach) / 2, at[1] + 10, DIM, true);
    }

    /** 目標枠の隅1つ。直角で交わる2本の短い線。同種の目標を同じ枠で囲む地上車両のシーカーと共有する。 */
    static void corner(GuiGraphics graphics, int x, int y, int alongX, int alongY, int colour) {
        int arm = 6;
        graphics.fill(Math.min(x, x + alongX * arm), y, Math.max(x, x + alongX * arm), y + 1, colour);
        graphics.fill(x, Math.min(y, y + alongY * arm), x + 1, Math.max(y, y + alongY * arm), colour);
    }

    /**
     * 人工水平儀。主翼と共にロールし、機首と共に上下する目盛り。
     *
     * <p>段は5度ごと。水平線より上は実線で、端の爪が下——つまり水平線の側——を向く。下は破線で、爪が上を向く。
     * 逆さまになった機体でも、爪の向きだけで空がどちらかが分かる。これは実機の作法そのままで、そうなっている
     * 理由も同じだ。パイロットが姿勢を見失うのは、姿勢の情報が無いときではなく、あるが読むのに一拍かかるときだ。
     */
    private static void drawAttitude(GuiGraphics graphics, Quaternionf attitude, int centreX, int centreY,
            int[] path) {
        float bank = Attitude.bank(attitude);
        float elevation = -Attitude.elevation(attitude);

        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(centreX, centreY, 0.0F);
        pose.mulPose(Axis.ZP.rotationDegrees(-bank));

        // 梯子は飛行経路マーカーの横に付いて動く。水平線に沿って滑らせるだけなので、段が窓の外の角度に
        // 乗っていることは崩れない。横滑りしても、読むべき梯子は目を置いている輪の上にある。
        if (path != null) {
            double radians = Math.toRadians(-bank);
            float dx = path[0] - centreX;
            float dy = path[1] - centreY;
            float along = (float) (dx * Math.cos(radians) + dy * Math.sin(radians));

            pose.translate(along, 0.0F, 0.0F);
        }

        pose.translate(0.0F, elevation * PIXELS_PER_DEGREE, 0.0F);

        // 水平線本体。中央を空け、飛行経路マーカーを隠さない。
        graphics.fill(-HORIZON_WIDTH, -1, -RUNG_GAP, 0, GREEN);
        graphics.fill(RUNG_GAP, -1, HORIZON_WIDTH, 0, GREEN);

        Font font = Minecraft.getInstance().font;

        // 描くのは今の機首から上下 LADDER_SPAN 度の段だけ。全段を並べると梯子が画面の縦を埋め尽くし、
        // 外を見る窓が無くなっていた。読む段は機首のすぐ近くにしか無い。
        for (int rung = LADDER_STEP; rung <= 85; rung += LADDER_STEP) {
            if (Math.abs(rung - elevation) <= LADDER_SPAN) {
                drawRung(graphics, font, rung);
            }

            if (Math.abs(-rung - elevation) <= LADDER_SPAN) {
                drawRung(graphics, font, -rung);
            }
        }

        pose.popPose();

        waterline(graphics, centreX, centreY);
    }

    /**
     * ラダー1段。左右の棒、内端の爪、外端の度数。
     *
     * <p>棒は角度の半分だけ水平線の側へ折れる。上の段は外へ向かって下がり、下の段は外へ向かって上がる——
     * どの段を見ても、外端が指す側に水平線がある。背面でも縦の急降下でも、1段見えれば空の向きが分かる。
     */
    private static void drawRung(GuiGraphics graphics, Font font, int degrees) {
        float y = -degrees * PIXELS_PER_DEGREE;
        float length = LADDER_WIDTH - RUNG_GAP;
        float drop = (float) Math.tan(Math.toRadians(degrees / 2.0)) * length;
        int colour = degrees > 0 ? GREEN : DIM;
        int claw = degrees > 0 ? 4 : -4;

        for (int side = -1; side <= 1; side += 2) {
            float inner = side * RUNG_GAP;
            float outer = side * LADDER_WIDTH;

            if (degrees > 0) {
                line(graphics, inner, y, outer, y + drop, colour);
            } else {
                // 水平線より下は破線。実物と同じだ。
                for (int dash = 0; dash < 4; dash++) {
                    float from = dash / 4.0F;
                    float to = from + 0.16F;

                    line(graphics, inner + (outer - inner) * from, y + drop * from,
                            inner + (outer - inner) * to, y + drop * to, colour);
                }
            }

            int ix = Math.round(inner);
            int iy = Math.round(y);
            graphics.fill(Math.min(ix, ix + side), Math.min(iy, iy + claw), Math.max(ix, ix + side),
                    Math.max(iy + 1, iy + claw), colour);
        }

        String text = String.valueOf(Math.abs(degrees));
        int labelY = Math.round(y + drop) - 4;

        graphics.drawString(font, text, Math.round(-LADDER_WIDTH) - 3 - font.width(text), labelY, colour, false);
        graphics.drawString(font, text, Math.round(LADDER_WIDTH) + 3, labelY, colour, false);
    }

    /** 機首の基準線（W 字）。画面に固定する。動くのは梯子であってこちらではない。 */
    private static void waterline(GuiGraphics graphics, int x, int y) {
        line(graphics, x - 16, y, x - 8, y, GREEN);
        line(graphics, x - 8, y, x - 4, y + 5, GREEN);
        line(graphics, x - 4, y + 5, x, y, GREEN);
        line(graphics, x, y, x + 4, y + 5, GREEN);
        line(graphics, x + 4, y + 5, x + 8, y, GREEN);
        line(graphics, x + 8, y, x + 16, y, GREEN);
    }

    /** 太さ1の斜めの線。GuiGraphics の fill は軸に沿った四角しか描けないので、回して描く。 */
    static void line(GuiGraphics graphics, float x0, float y0, float x1, float y1, int colour) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float length = (float) Math.sqrt(dx * dx + dy * dy);

        if (length < 0.5F) {
            return;
        }

        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(x0, y0, 0.0F);
        pose.mulPose(Axis.ZP.rotation((float) Math.atan2(dy, dx)));
        graphics.fill(0, 0, Math.round(length), 1, colour);
        pose.popPose();
    }

    /** 機首の指す方向と、機体が実際に進んでいる方向。 */
    private static void drawMarkers(GuiGraphics graphics, Minecraft minecraft, AircraftEntity aircraft,
            Quaternionf attitude, Vec3 velocity, double speed, int centreX, int centreY) {
        float focal = focalLength(minecraft, graphics);
        Vec3 nose = Attitude.nose(attitude);

        int[] boresight = project(minecraft, nose, focal, centreX, centreY);

        if (boresight != null) {
            drawSight(graphics, aircraft, boresight[0], boresight[1], focal);
        }

        if (speed < 0.05) {
            return;
        }

        int[] path = project(minecraft, velocity.scale(1.0 / speed), focal, centreX, centreY);

        if (path != null) {
            flightPath(graphics, path[0], path[1]);
        }
    }

    /**
     * 飛行経路マーカー。輪と、そこから四方へ出る短い爪。
     *
     * <p>機体シンボルとの隙間が迎角そのものだ。数字で読むより先に、機首と進行方向がどれだけ食い違っているかが
     * 見えている。着陸で見るのはこちらであって機首ではない——輪の乗っている場所が、機体が実際に着く場所だ。
     */
    private static void flightPath(GuiGraphics graphics, int x, int y) {
        circle(graphics, x, y, 7, GREEN);

        graphics.fill(x - 14, y, x - 7, y + 1, GREEN);
        graphics.fill(x + 8, y, x + 15, y + 1, GREEN);
        graphics.fill(x, y - 14, x + 1, y - 7, GREEN);
        graphics.fill(x - 1, y - 1, x + 2, y + 2, GREEN);
    }

    /**
     * 梯子の周りの数字。左の箱に対気速度、右の箱に高度、上に方位の目盛り。
     *
     * <p>以前は画面の両端を流れる目盛りだったが、実機の HUD に倣って梯子のすぐ外の小さな箱にした。数字は
     * 箱で読み、変化は梯子と飛行経路マーカーで見る——目を中央から大きく離さずに全部読める。
     */
    private static void drawNumbers(GuiGraphics graphics, Font font, AircraftEntity aircraft,
            Quaternionf attitude, Vec3 velocity, double speed) {
        int centreX = HudScale.width(graphics) / 2;
        int centreY = HudScale.height(graphics) / 2;
        // レーダースコープが左辺を、警戒受信機が右辺を取っている。目盛りはその内側だが、内側のどこでもよい
        // わけではない——人工水平線の外に出ていなければならない。
        //
        // 水平線は縮まないので、避けるのはこちらだ。だから距離を本体の座標系で決めてから、こちらの座標系へ
        // 直す（{@link HudScale#at} 参照）。以前は中心からの距離を直に書いていて、その値は水平線の端より
        // 内側だった——速度計と高度計が水平線の両端に重なり、外を見る帯が計器で埋まっていた。
        //
        // スコープに突き当たったらそこで止める。目盛りが読めなくなるより、狭い画面で水平線に触れる方がまし。
        // スコープを描かない機体では、その分の場所も空けない。空けておくと、何も無い帯を避けるために
        // 目盛りが内側へ寄り、レーダーの無い機体ほど画面が狭くなる。
        int leftEdge = aircraft.radar().fitted() ? RadarDisplay.SCOPE_RIGHT : RadarDisplay.EDGE;
        // 箱は梯子のすぐ外。窓の外を見る帯を計器で埋めず、目を梯子から少し動かすだけで読める所に置く。
        int offset = Math.min(HudScale.at(LADDER_WIDTH + 34) + BOX_WIDTH, centreX - leftEdge - 8);

        // 1ブロック=1m、1秒=20tick。
        int kmh = (int) Math.round(speed * 20.0 * 3.6);
        int climb = (int) Math.round(velocity.y * 20.0);
        int heading = Math.floorMod(Math.round(Attitude.heading(attitude)) + 180, 360);

        int left = centreX - offset;
        int right = centreX + offset - BOX_WIDTH;
        int boxTop = centreY - 6;

        box(graphics, font, left, boxTop, String.valueOf(kmh), GREEN);
        box(graphics, font, right, boxTop, String.valueOf(Math.round(aircraft.getY())), GREEN);

        // 箱の下の数字。左は機体を引いている量（迎角・荷重・推力）と今の構え、右は高さの変化と燃料。
        float alpha = angleOfAttack(attitude, velocity, speed);
        float load = aircraft.getLoadFactor(velocity);
        int thrust = Math.round(aircraft.getThrottle() * 100.0F);
        int y = boxTop + 20;

        graphics.drawString(font, String.format("α %.0f°", alpha), left, y, GREEN, false);
        graphics.drawString(font, String.format("G %.1f", load), left, y + 10,
                Math.abs(load) > 7.0F ? WARNING : GREEN, false);
        graphics.drawString(font, (aircraft.isAfterburning() ? "T AB " : "T ") + thrust + "%", left, y + 20,
                GREEN, false);
        graphics.drawString(font, mode(aircraft), left, y + 36, GREEN, false);

        String vs = String.format("VS %+d", climb);
        String fuel = String.format("F %d%%", Math.round(aircraft.getFuelFraction() * 100.0F));
        int boxRight = right + BOX_WIDTH;

        graphics.drawString(font, vs, boxRight - font.width(vs), y, climb < -15 ? WARNING : GREEN, false);
        graphics.drawString(font, fuel, boxRight - font.width(fuel), y + 10,
                aircraft.getFuelFraction() < BINGO_FUEL ? WARNING : GREEN, false);

        heading(graphics, font, centreX, centreY - HudScale.at(LADDER_WIDTH * 3), heading);
    }

    /** 数字の箱。値は右に寄せる——桁が増えても末尾の位置が動かない。 */
    private static void box(GuiGraphics graphics, Font font, int x, int y, String value, int colour) {
        graphics.fill(x, y, x + BOX_WIDTH, y + 1, colour);
        graphics.fill(x, y + 13, x + BOX_WIDTH, y + 14, colour);
        graphics.fill(x, y, x + 1, y + 14, colour);
        graphics.fill(x + BOX_WIDTH - 1, y, x + BOX_WIDTH, y + 14, colour);
        graphics.drawString(font, value, x + BOX_WIDTH - 4 - font.width(value), y + 3, colour, false);
    }

    /**
     * 方位の目盛り。梯子の上に短く、5度ごとの刻みと30度ごとの数字（10度単位の2桁）。今の方位は上の箱に、
     * その真下に向きの印。
     */
    private static void heading(GuiGraphics graphics, Font font, int centreX, int y, int heading) {
        float perDegree = 2.4F;
        int span = 30;

        for (int mark = heading - span; mark <= heading + span; mark++) {
            if (Math.floorMod(mark, 5) != 0) {
                continue;
            }

            int x = Math.round(centreX + (mark - heading) * perDegree);
            boolean major = Math.floorMod(mark, 10) == 0;

            graphics.fill(x, y - (major ? 5 : 3), x + 1, y, GREEN);

            if (Math.floorMod(mark, 30) == 0) {
                String text = String.format("%02d", Math.floorMod(mark, 360) / 10);
                graphics.drawString(font, text, x - font.width(text) / 2, y - 14, GREEN, false);
            }
        }

        // 向きの印と今の方位。
        graphics.fill(centreX, y + 1, centreX + 1, y + 5, GREEN);
        String now = String.format("%03d", heading);
        int width = font.width(now) + 6;
        int top = y - 30;

        graphics.fill(centreX - width / 2, top, centreX + width / 2, top + 1, GREEN);
        graphics.fill(centreX - width / 2, top + 11, centreX + width / 2, top + 12, GREEN);
        graphics.fill(centreX - width / 2, top, centreX - width / 2 + 1, top + 12, GREEN);
        graphics.fill(centreX + width / 2 - 1, top, centreX + width / 2, top + 12, GREEN);
        graphics.drawString(font, now, centreX - font.width(now) / 2, top + 2, GREEN, false);
    }

    /** 今の構え。選んでいる兵装の種類から。何も選んでいなければ航法。 */
    static String mode(AircraftEntity aircraft) {
        WeaponDefinition weapon = aircraft.getWeapons().selectedWeapon();

        if (weapon == null) {
            return "NAV";
        }

        return switch (weapon.type()) {
            case GUN -> "GUN";
            case LASER -> weapon.isGuided() ? "TLS" : "LSR";
            case MISSILE -> weapon.guidance().map(g -> g.seeker().laid()).orElse(false) ? "A-G" : "A-A";
            case BOMB, ROCKET -> "A-G";
            default -> "NAV";
        };
    }

    /**
     * 下の両隅の計器。
     *
     * <p><b>分け方は「撃つ物」と「飛ぶ物」だ。</b>右下には兵装と機体の残存度——引き金を引くかどうかを決める
     * ときに読む物を全部。左下にはそれ以外、つまり機体を飛ばし続けるために読む物。パイロットが答えを探して
     * 画面を舐める距離は、その2つの問いが2箇所にある限り短い。
     *
     * <p>残存度が兵装の側に居るのは、それが「あと何回撃たれてよいか」の数字だからだ。燃料や後退角と並べて
     * しまうと、飛ぶための数字の列に紛れて、判断のいちばん近くには無くなる。
     *
     * <p>レーダーは両隅のどちらでもない。スコープは左辺、受信機は右辺、どちらも高さ中央のまま——あれは機体の
     * 状態ではなく空にいる他人の話であり、この2枚とは別の問いに答えている。
     */
    private static void drawPanels(GuiGraphics graphics, Minecraft minecraft, AircraftEntity aircraft,
            Quaternionf attitude, Vec3 velocity, double speed) {
        int bottom = HudScale.height(graphics) - 8;

        flight(aircraft, attitude, velocity, speed).bottomLeft(graphics, minecraft.font, 8, bottom);
        arms(minecraft, aircraft).bottomRight(graphics, minecraft.font, HudScale.width(graphics) - 8, bottom);
    }

    /**
     * 左下。機体を飛ばし続けるために読む物——搭乗者、燃料、エンジン、可動部、そして噛み付いてくる2つ、迎角と
     * 荷重。
     *
     * <p>行数の変わる物を上へ、変わらない物を下へ積む。乗員が1人乗り降りするたびに迎角の行が上下すれば、
     * 一番よく読む数字が一番落ち着かない場所に居ることになる。枠は上へ伸びる。
     */
    private static HudPanel flight(AircraftEntity aircraft, Quaternionf attitude, Vec3 velocity, double speed) {
        HudPanel panel = new HudPanel();

        // 搭乗者。パイロットが先頭。
        //
        // 無人機では「乗員」ではなく「回線」だ。操作者は実際には機体に乗っているが、それは世界を描かせる
        // ための実装であって、機体に人が乗っているという意味ではない（{@code RemoteLink} 参照）。計器が
        // それを乗員として読み上げれば、その実装が画面に漏れる。
        List<Entity> aboard = aircraft.getPassengers();
        boolean remote = aircraft.isUnmanned();

        // 1人きりで乗っているなら、その1人は画面の持ち主だ。言うまでもない行は外の景色を1行ぶん塞ぐだけなので出さない。
        boolean alone = aboard.size() == 1 && aboard.get(0) == Minecraft.getInstance().player;

        if (!aboard.isEmpty() && !alone) {
            Entity pilot = aircraft.getControllingPassenger();

            for (Entity rider : aboard) {
                panel.crew((remote ? "R " : rider == pilot ? "P " : "- ") + rider.getName().getString(),
                        remote || rider == pilot ? GREEN : DIM);
            }
        }

        // 残燃料。割合の目盛りと、その数字。
        //
        // 割合で出すのは、パイロットが実際に問うのがそれだからだ。「あと何単位あるか」は機種ごとに意味が
        // 変わるが、「あと何割か」はどの機体でも同じことを意味する。BINGO——帰投を決める残量——を下回れば
        // 琥珀になり、そこから先は「戦闘を続けるか帰るか」の判断が始まる。
        //
        // 燃料を持たない機体では1行も割かない。動かない数字はパイロットが読むことを覚え、それから読むのを
        // やめる物であり、そのとき隣の数字も一緒に読まれなくなる。
        if (aircraft.fuelSetup().fitted()) {
            float fuel = aircraft.getFuelFraction();

            panel.bar("FUEL", fuel, Math.round(fuel * 100.0F) + "%", fuel <= BINGO_FUEL ? WARNING : GREEN);
        }

        // レバー。目盛りにするのは燃料と同じ理由——今どこにあるかより、上限までどれだけ残っているかを問う
        // 物だからだ。アフターバーナーは百分率ではない。ゲートを抜けたか抜けていないかなので、目盛りは
        // 振り切ったまま字だけが変わる。
        boolean reheat = aircraft.isAfterburning();
        float throttle = aircraft.getThrottle();
        String lever = aircraft.isRotorcraft() ? "COLL" : "THR";

        panel.bar(lever, reheat ? 1.0F : throttle, reheat ? "A/B" : Math.round(throttle * 100.0F) + "%",
                reheat ? WARNING : GREEN);

        if (aircraft.isRotorcraft()) {
            // ヘリのパイロットだけが持つ値。回転が上がる前にコレクティブを引いてもまったく何も起きないので、
            // 待ち時間はパイロットが推測するのではなく見られる物である必要がある。到達するまでは琥珀。
            float rotor = aircraft.getRotorSpeed();
            int percent = Math.round(rotor * 100.0F);

            panel.bar("RTR", rotor, percent + "%", percent >= ROTOR_READY ? GREEN : WARNING);
        }

        panel.divider();

        if (!aircraft.isRotorcraft()) {
            // 脚とフラップは1行に並べる。どちらも上か下かの2値で、左右に分けても読み違えようがない。
            boolean gear = aircraft.isGearDown();
            boolean flaps = aircraft.isFlapsDown();

            panel.pair("GEAR " + (gear ? "DN" : "UP"), gear ? GREEN : DIM, "FLAP " + (flaps ? "DN" : "UP"),
                    flaps ? GREEN : DIM);
        }

        // 兵装倉を持つ機体のみ。開いている間だけ倉の中身がレーダーに映るので、これは形態の表示であると
        // 同時に「今どれだけ見えているか」の表示でもある。だから開いている方を琥珀にする——閉じているのが
        // 巡航形態で、開いているのは代償を払っている状態だ。
        if (aircraft.hasBay()) {
            boolean open = aircraft.isBayOpen();

            panel.pair("BAY", DIM, open ? "OPEN" : "SHUT", open ? WARNING : GREEN,
                    open ? HudPanel.Mark.DOWN : HudPanel.Mark.UP);
        }

        // 後部ハッチを持つ機体のみ。倉と違って代償は無いので、開いていること自体は警告ではない——動いて
        // いる間だけ琥珀にする。降りきる前に何かを出そうとしているパイロットが見たいのはそこだ。
        if (aircraft.hasRamp()) {
            boolean open = aircraft.isRampOpen();
            boolean settled = aircraft.isRampSettled();

            panel.pair("RAMP", DIM, open ? "OPEN" : "SHUT", settled ? GREEN : WARNING,
                    open ? HudPanel.Mark.DOWN : HudPanel.Mark.UP);
        }

        // 可変翼を持つ機体のみ。翼はパイロットが動かす物ではないが、だからこそ今どこにあるかは見えている必要が
        // ある——後退角は、この機体が同じ速度で何ができるかを丸ごと決めてしまう。作動中は琥珀。
        if (aircraft.hasSweepWing()) {
            boolean settled = aircraft.getWingSweep(1.0F) == aircraft.getWingSweep(0.0F);

            panel.pair("WING", DIM, Math.round(aircraft.getWingSweep(1.0F)) + "°", settled ? GREEN : WARNING);
        }

        // 転換可能な機体のみ。ノズルが動作中は琥珀にする。転換は、この機体の飛行のうち「エンジンがどこを向いているか」
        // がパネル上で最も重要な数字になる唯一の局面だ。
        if (aircraft.isVtolCapable()) {
            int nozzle = Math.round(aircraft.getNozzleAngle());
            boolean settled = nozzle == 0 || nozzle == Math.round(aircraft.getStats().vtol().get().maxAngle());

            panel.pair("VTOL", DIM, nozzle + "°", settled ? GREEN : WARNING);
        }

        // 増槽の残量。本体の割合とは別に、量そのもので出す。パイロットがこの数字に対して問うのは「あと
        // 何割か」ではなく「まだ落とせないか」だからだ。0 になれば落としてよく、そこからは抗力だけを
        // 払っていることになる——だから空でも表示は残す。吊っていなければ1文字も出さない。
        if (aircraft.getWeapons().hasTank()) {
            int tanks = aircraft.getTankFuel();

            panel.pair("EXT TANK", DIM, String.valueOf(tanks), tanks > 0 ? GREEN : DIM);
        }

        // 探している者に対して機体が返している反射と、それが現時点でどれだけのコストになっているか。1行割く価値がある
        // のは見つかりにくく作られた機体だけで、それ以外では値が動かず、意味を持ったこともない。
        float clean = aircraft.getStats().signature().radar();

        if (clean < 1.0F) {
            float cross = aircraft.radarCrossSection();

            // 断面積そのものと、それが探知距離に換算していくらか。桁は 0.0001 から 1 までまたぐので、
            // 有効数字が消えない書式を選ぶ。読んで判断に使うのは後ろの割合だ——「あと何割まで近づかれ
            // ないと見つからないか」であり、パイロンに1本吊るたびにその数字が動く。
            String area = cross >= 0.1F ? String.format("%.2f", cross)
                    : cross >= 0.01F ? String.format("%.3f", cross)
                            : String.format("%.4f", cross);

            panel.pair("RCS", DIM,
                    area + String.format("  %.0f%%", AircraftDefinition.Signature.reach(cross) * 100.0F),
                    cross > clean ? WARNING : GREEN);
        }

        panel.divider();
        panel.pair(String.format("AOA  %+.0f°", angleOfAttack(attitude, velocity, speed)), GREEN,
                String.format("%+.1f G", aircraft.getLoadFactor(velocity)), GREEN);

        return panel;
    }

    /**
     * 右下。引き金についての物を全部——パイロンの搭載物、砲座、放出できる残量、そして機体の残存度。
     *
     * <p>ここも行数の変わる物が上だ。重量と残存度と対抗手段は常に最下段に居るので、目をやる場所が搭載の内容で
     * 動かない。
     */
    private static HudPanel arms(Minecraft minecraft, AircraftEntity aircraft) {
        HudPanel panel = new HudPanel();

        // 矢印は1つだけ。意味は「今この画面の持ち主が引き金を引いたら出て行く物」で、それ以外の意味を
        // 持たせない。
        //
        // <p>以前はパイロンの選択と自分の砲座がそれぞれ独立に矢印を付けていたので、砲座を持ったまま
        // 飛んでいるパイロット——単独で飛ぶヘリはいつもそれだ——の画面には矢印が2つ並んだ。引き金は1つ
        // しか無く、そのとき効くのは砲座の側だけ（{@code WeaponMounts.tick} の {@code pilotHoldsStation}）
        // なので、パイロンの矢印は撃てない物を指していたことになる。どれが出るのか分からない、の正体。
        int mine = aircraft.getStations().liveStationOf(minecraft.player);
        boolean pylonTrigger = mine == GunStations.NONE
                && aircraft.getAviator() == minecraft.player;

        stores(panel, aircraft, pylonTrigger);
        stations(panel, minecraft, aircraft);
        panel.divider();
        load(panel, aircraft);

        // 機体の残存度。パイロットが戦闘より帰投を考えるべき量まで減ったら警告色にする。
        float health = aircraft.getHealth();

        panel.pair("HP", DIM, String.format("%d / %d", Math.round(health), Math.round(aircraft.getMaxHealth())),
                aircraft.getHealthFraction() <= LOW_HEALTH ? WARNING : GREEN);

        // 放出できる残量。両方の数を1行にまとめ、どちらかが尽きたら琥珀にする。どちらが尽きたかが、次のロックを生き延び
        // られるかを決めるからだ。
        int flares = aircraft.getCountermeasures(true);
        int chaff = aircraft.getCountermeasures(false);

        panel.pair("CM", DIM, String.format("FL %d   CH %d", flares, chaff),
                flares > 0 && chaff > 0 ? GREEN : WARNING);

        return panel;
    }

    /**
     * 砲座の一覧。各砲の名前・残弾・今それを持っているのが誰か。砲座を持たない機体では1行も足さない。
     *
     * <p>この画面の持ち主が撃てる砲には矢印を付ける。1人で飛んでいれば全部が自分の物で、そのうち1つだけに
     * 矢印が付く——兵装切り替えキーが選んでいる砲だ。誰かが砲手席に着いていれば、その砲の行はその人の名前に
     * なり、矢印は消える。他人の砲だからだ。
     */
    private static void stations(HudPanel panel, Minecraft minecraft, AircraftEntity aircraft) {
        GunStations stations = aircraft.getStations();

        if (!stations.exists()) {
            return;
        }

        int mine = stations.liveStationOf(minecraft.player);

        panel.divider();

        for (int index = 0; index < stations.count(); index++) {
            AircraftDefinition.Station station = stations.station(index);
            Entity crew = stations.operatorOf(index);
            ResourceLocation gun = stations.weaponOf(index);
            int rounds = stations.rounds(index);
            boolean own = index == mine;
            int colour = gun == null || rounds <= 0 ? WARNING : own ? GREEN : DIM;
            // 砲座の名前ではなく、そこに今載っている砲の名前を出す。空の旋回パイロンは「積んでいない」と
            // 言うべきであって、砲座の名前だけを出せば「あるのに撃てない」に見える。
            String name = gun == null ? station.label().toUpperCase(java.util.Locale.ROOT) : name(gun);

            panel.pair((own ? "> " : "  ") + name, colour, gun == null ? "--" : String.valueOf(rounds), colour);

            if (gun != null && rounds <= 0) {
                need(panel, aircraft, gun);
            }

            // 誰が撃つか。自分の砲では言うまでもないので、他人が持っている砲についてだけ名前を出す。
            if (crew != null && crew != minecraft.player) {
                panel.crew(crew.getName().getString(), DIM);
            }
        }
    }

    /**
     * パイロンの搭載物。選択中の兵装とその残弾を出し、その下に他の搭載物を暗く列挙するので、切り替えると次に何が来るか
     * が分かる。
     *
     * <p>機体が使う手段を持たない兵装は、トリガーを押して発見させるのではなく明示する。指示装置を積んでいない機体の
     * レーザー誘導爆弾がその例だ。吊られており、一覧にも出るが、投下されない。どれがどれかを地上で知らされる方が、目標
     * 上空で気付くよりはるかに有用だ。{@link com.ashvehicles.weapon.WeaponDefinition#requires} 参照。
     *
     * <p>何も積んでいない機体では1行も足さない。非武装機の計器を従来通りに保つためだ。
     */
    private static void stores(HudPanel panel, AircraftEntity aircraft, boolean pylonTrigger) {
        // 撃てる物だけでなく吊っている物全部。増槽は選択されないが、翼の下にぶら下がっており、パイロットが
        // 搭載一覧に対して問うのは「今この機体は何を持っているか」だ。
        List<ResourceLocation> carried = aircraft.getWeapons().carriedStores();

        if (carried.isEmpty()) {
            return;
        }

        ResourceLocation selected = aircraft.getWeapons().selected();

        for (ResourceLocation weapon : carried) {
            boolean armed = weapon.equals(selected);
            int rounds = armed ? aircraft.getWeapons().selectedAmmo() : ammoOf(aircraft, weapon);
            boolean unusable = aircraft.getWeapons().missingPod(weapon) != null;
            // 倉の中の兵装は、扉が開くまで撃てない。引き金が黙る理由は一覧のその行に出す。
            boolean shut = armed && aircraft.getWeapons().selectedIsShutIn();
            int colour = unusable || shut || rounds <= 0 ? WARNING : (armed ? GREEN : DIM);

            // 選択されている物は緑のまま——切り替えキーがどこにあるかは常に見えているべきだ——が、
            // 矢印は引き金が本当にそこへ繋がっている時だけ付ける。砲座を持っているパイロットにとって、
            // 選択中のパイロンは「次に砲座を降りたら撃つ物」であって「今撃つ物」ではない。
            panel.pair((armed && pylonTrigger ? "> " : "  ") + name(weapon), colour,
                    unusable ? "NO POD" : shut ? "BAY SHUT" : String.valueOf(rounds), colour);

            // 何のベルトが入っているか。同じ機関砲でも弾種で威力も弾道も変わるので、残弾の数だけでは
            // 半分しか言っていない。空の砲では代わりに何を積めばよいかを出す。
            ResourceLocation belt = armed ? aircraft.getWeapons().selectedAmmunition() : null;

            if (belt != null && rounds > 0) {
                panel.pair("  BELT", DIM,
                        Component.translatable("item." + belt.getNamespace() + "." + belt.getPath())
                                .getString(), DIM);
            }

            // 内蔵砲だけ。吊り物を満たすのは同じ物をもう1つ吊ることで、その名前はすぐ上の行に出ている。
            if (!unusable && rounds <= 0 && !Definitions.weapon(weapon).item()) {
                need(panel, aircraft, weapon);
            }
        }
    }

    /**
     * 空になった砲を満たすアイテムの名前。
     *
     * <p>「残弾0」だけでは半分しか言っていない。次にすることは弾を取りに行くことで、そのために要るのは
     * 「何を」だ。地上車両の計器が同じ行を出す。{@link AmmoHint} 参照。
     */
    private static void need(HudPanel panel, AircraftEntity aircraft, ResourceLocation weapon) {
        // 同じ口径の弾でも機体が受け付ける物は限られる。パイロンが並べる弾が先で、並べていなければ口径で引く。
        Component item = aircraft.getStats().hardpoints().stream()
                .filter(point -> point.isFixed() && point.fixed().get().equals(weapon))
                .flatMap(point -> point.ammunition().stream())
                .findFirst()
                .<Component>map(round -> Component.translatable("item." + round.getNamespace() + "." + round.getPath()))
                .orElseGet(() -> AmmoHint.forGun(weapon));

        if (item != null) {
            panel.pair("  NEED", DIM, item.getString(), WARNING);
        }
    }

    /**
     * 吊っている物の総重量。
     *
     * <p>これが無いと搭載可能重量は「あと1発吊ろうとして初めて分かる上限」になる。パイロンが空いていて、
     * ラックも付いていて、それでも次の1発が載らない理由は、目に見える所に無ければ不具合に見える。
     *
     * <p>重さを書いていない機体では1行も足さない。この行が出る機体では、必ず数字に意味がある。
     */
    private static void load(HudPanel panel, AircraftEntity aircraft) {
        float carried = aircraft.getStoreMass();
        float capacity = aircraft.getPayloadCapacity();

        // 搭載重量を問うのは吊る時、つまり地上だけだ。空では満載に近い時だけ残す。
        boolean near = capacity > 0.0F && carried >= capacity * 0.95F;

        if (carried <= 0.0F && capacity <= 0.0F || !aircraft.onGround() && !near) {
            return;
        }

        String text = capacity > 0.0F
                ? String.format(java.util.Locale.ROOT, "%.0f / %.0f KG", carried, capacity)
                : String.format(java.util.Locale.ROOT, "%.0f KG", carried);
        // 満載に近づいたら琥珀。残りが最も軽い兵装1発を切っている、という以上のことは言わない——どの1発が
        // 載るかは兵装ごとの重さの問題であり、地上で吊ろうとすれば分かる。
        int colour = near ? WARNING : DIM;

        panel.pair("LOAD", DIM, text, colour);
    }

    /**
     * 警告灯1つ。今この機体に起きている最悪のことを、方位帯のすぐ下に1行で出す。
     *
     * <p><b>なぜ1つなのか。</b>失速も、燃料切れも、ミサイルも、パイロットに同じことを要求する——今すぐ何か
     * しろ、だ。それを画面の3箇所に散らせば、どれか1つが起きているとき残り2箇所は「何も起きていない」と
     * 言い続ける。1箇所に集めれば、その1行を見るかどうかだけが問題になる。
     *
     * <p><b>何も起きていなければ1枚も描かない。</b>常時点いている警告灯は警告ではなく背景になる。灯が出て
     * いること自体が知らせであり、そこに何と書いてあるかは2番目の問いだ。だから色も1つ——この計器で赤は
     * 「今すぐ何かしろ」の色で、灯はそれ以外のことを言わない。
     */
    private static void drawCaution(GuiGraphics graphics, Font font, AircraftEntity aircraft,
            Quaternionf attitude, Vec3 velocity, double speed, int centreX) {
        String text = caution(aircraft, attitude, velocity, speed);

        if (text == null) {
            return;
        }

        int colour = WARNING;
        int width = font.width(text) + 26;
        int left = centreX - width / 2;
        int top = 46;

        graphics.fill(left, top, left + width, top + 14, 0xB0000000);
        graphics.fill(left, top, left + width, top + 1, colour);
        graphics.fill(left, top + 13, left + width, top + 14, colour);
        graphics.fill(left, top, left + 1, top + 14, colour);
        graphics.fill(left + width - 1, top, left + width, top + 14, colour);

        bang(graphics, left + 7, top + 3, colour);
        graphics.drawString(font, text, left + 20, top + 4, colour, false);
    }

    /**
     * 今出すべき警告の文。無ければ、またはミサイル警報の点滅が消えている瞬間なら null。画面の計器と HUD のガラス板
     * （{@link CockpitDisplays#drawHud}）が同じ1件を出すように、選ぶのはここ1か所。
     */
    static String caution(AircraftEntity aircraft, Quaternionf attitude, Vec3 velocity, double speed) {
        boolean stalled = stalled(aircraft, attitude, velocity, speed);
        Threat.Kind threat = RadarReadout.worst();

        // 深刻な順に1つだけ選ぶ。2件同時に起きていても灯は1つで、上の1件を消してからでないと下の1件は
        // 出てこない——先に手を打つべきなのは常に上の方だからだ。
        String text;

        if (threat == Threat.Kind.MISSILE) {
            text = "MISSILE";
        } else if (stalled) {
            text = "STALL";
        } else if (aircraft.isOutOfFuel()) {
            text = "FUEL OUT";
        } else if (aircraft.isEngineDead()) {
            text = "ENGINE OUT";
        } else if (aircraft.isBurning()) {
            text = "FIRE";
        } else if (threat == Threat.Kind.LOCK) {
            text = "LOCKED";
        } else if (threat == Threat.Kind.SEARCH) {
            text = "SCANNED";
        } else if (aircraft.fuelSetup().fitted() && aircraft.getFuelFraction() <= BINGO_FUEL) {
            text = "BINGO FUEL";
        } else {
            return null;
        }

        // 点滅させるのは撃たれているときだけ。動く物は視野の端でも拾えるが、拾わせる価値があるのは、
        // 読む前に操縦桿を倒すべき1件だけだ。
        if (threat == Threat.Kind.MISSILE && (aircraft.tickCount % 10) < 4) {
            return null;
        }

        return text;
    }

    /** 翼が失速角を超えているか。警告灯と音声警報（{@link VoiceWarnings}）が同じ判定を読む。 */
    static boolean stalled(AircraftEntity aircraft, Quaternionf attitude, Vec3 velocity, double speed) {
        return speed > 0.05 && !aircraft.onGround() && !aircraft.isHovering()
                && Math.abs(angleOfAttack(attitude, velocity, speed)) > aircraft.getStats().wing().stallAngle();
    }

    /** 三角の中に感嘆符。字ではなく形で描くのは、この計器のフォントに在るとは限らないからだ。 */
    private static void bang(GuiGraphics graphics, int x, int y, int colour) {
        for (int step = 0; step < 4; step++) {
            graphics.fill(x + 3 - step, y + step * 2, x + 4 + step, y + step * 2 + 2, colour);
        }

        graphics.fill(x + 3, y + 2, x + 4, y + 5, 0xFF000000);
        graphics.fill(x + 3, y + 6, x + 4, y + 7, 0xFF000000);
    }

    /**
     * 射出座席のハンドル。引いている間だけ、引き具合と一緒に出る。
     *
     * <p>この目盛りが無いと、長押しは「押しているつもりだが何も起きない1秒」になる。ハンドルを引く操作で
     * 一番知る必要があるのは、あとどれだけ引けば座席が動くかだ。
     *
     * <p>失速と燃料切れの警告の下に置く。3つとも同じ列に並び、同じ色を持ち、同じ種類のこと——今すぐ何か
     * しなければならない——を言う。順番もそのままで、ハンドルは最後の手段として一番下に来る。
     */
    private static void drawEject(GuiGraphics graphics, Font font, int centreX, int centreY) {
        float charge = VehicleDismountHandler.ejectCharge();

        if (charge <= 0.0F) {
            return;
        }

        String label = "EJECT";

        graphics.drawString(font, label, centreX - font.width(label) / 2, centreY + 66, WARNING, true);

        int left = centreX - EJECT_BAR / 2;
        int top = centreY + 78;

        graphics.fill(left - 1, top - 1, left + EJECT_BAR + 1, top + 4, SHADOW);
        graphics.fill(left, top, left + EJECT_BAR, top + 3, EJECT_EMPTY);
        graphics.fill(left, top, left + Math.round(EJECT_BAR * charge), top + 3, WARNING);
    }

    /** 特定の兵装を積む全ステーションの残弾合計。 */
    static int ammoOf(AircraftEntity aircraft, ResourceLocation weapon) {
        return aircraft.getWeapons().ammoOf(weapon);
    }

    /** 計器が表示する兵装名。名前空間を除いたパスを大文字にした物。 */
    /**
     * 計器に出す兵装の名前。
     *
     * <p><b>ID ではなく実名を出す。</b>以前はパスを大文字にしただけだったので、AH-64 のパイロンには
     * {@code AGM114} {@code HYDRA-70} {@code M230} が並んでいた。読めはするが、覚えている者にしか
     * 読めない——同じ機体に載る3つが、名前の形の上では区別を持たない。翻訳を通せば
     * 「AGM-114 Hellfire」になり、それは選ぶ前から何であるかを言っている。
     *
     * <p>翻訳が無ければ従来通り ID を大文字で出す。内蔵砲——{@code m230} や {@code gau_13}——は
     * アイテムを持たないので言語ファイルにも無く、そこは今までと1文字も変わらない。
     * {@code GroundVehicleHud.roundName} が弾種に対して同じことをしている。
     */
    static String name(ResourceLocation weapon) {
        String key = "item." + weapon.getNamespace() + "." + weapon.getPath();
        String text = Component.translatable(key).getString();

        return key.equals(text)
                ? weapon.getPath().replace('_', '-').toUpperCase(java.util.Locale.ROOT)
                : text;
    }

    /**
     * 主翼が気流に対して成す角。機体から読まずここで求めるのは、空力を回すのが操縦中のクライアントだけだからだ。搭乗者を
     * 含む他の全クライアントは、姿勢と機体の進行方向からこれに辿り着くしかない。
     */
    static float angleOfAttack(Quaternionf attitude, Vec3 velocity, double speed) {
        if (speed < 1.0E-4) {
            return 0.0F;
        }

        Vec3 flow = velocity.scale(1.0 / speed);

        return (float) Math.toDegrees(Math.asin(Mth.clamp(-flow.dot(Attitude.up(attitude)), -1.0, 1.0)));
    }

    /**
     * ワールド上の方向が画面のどこに落ちるか。透視は単純だ。視線からの外れ量を視線方向の距離で割り、視野角が示す焦点距離
     * で拡大する。視聴者の後方にある物には null を返す。
     */
    /**
     * カメラから出る方向が画面のどこに落ちるか。後方なら null。砲身に対して同じ仕事をする地上車両の計器と共有する。
     */
    static int[] project(Minecraft minecraft, Vec3 direction, float focal, int centreX, int centreY) {
        var camera = minecraft.gameRenderer.getMainCamera();
        Vec3 look = toVec3(camera.getLookVector());
        Vec3 up = toVec3(camera.getUpVector());
        Vec3 right = toVec3(camera.getLeftVector()).scale(-1.0);

        double along = direction.dot(look);

        if (along <= 0.05) {
            return null;
        }

        int x = centreX + (int) Math.round(direction.dot(right) / along * focal);
        int y = centreY - (int) Math.round(direction.dot(up) / along * focal);

        return new int[]{x, y};
    }

    /**
     * 視線から1ラジアン外れると画面上で何ピクセルになるか。このフレームで世界が描かれている視野角に基づく——照準を上げて
     * いる間は設定の値より狭いし、これで配置される物はワールドと一致しなければ誤った位置に置かれる。
     */
    static float focalLength(Minecraft minecraft, GuiGraphics graphics) {
        double fov = minecraft.options.fov().get() / AimZoom.factor();

        return (float) (graphics.guiHeight() / 2.0 / Math.tan(Math.toRadians(fov) / 2.0));
    }

    public static String cardinal(int heading) {
        String[] points = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};

        return points[Math.floorMod((int) Math.round(heading / 45.0), 8)];
    }

    static void label(GuiGraphics graphics, Font font, String text, int x, int y) {
        graphics.drawString(font, text, x, y, DIM, true);
    }

    static void value(GuiGraphics graphics, Font font, String text, int x, int y) {
        value(graphics, font, text, x, y, GREEN);
    }

    /** 同じ物を専用の色で。注意に値する表示のため。 */
    static void value(GuiGraphics graphics, Font font, String text, int x, int y, int colour) {
        graphics.fill(x - 2, y - 2, x + font.width(text) + 2, y + 10, SHADOW);
        graphics.drawString(font, text, x, y, colour, true);
    }

    private static Vec3 toVec3(org.joml.Vector3f vector) {
        return new Vec3(vector.x(), vector.y(), vector.z());
    }
}
