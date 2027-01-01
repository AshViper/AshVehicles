package com.ashvehicles.entity;

import java.util.Optional;

import javax.annotation.Nullable;

import com.ashvehicles.network.HitReportPayload;
import com.ashvehicles.registry.ModEntities;
import com.ashvehicles.sensor.Emitters;
import com.ashvehicles.sensor.RadarPhysics;
import com.ashvehicles.sensor.Sensors;
import com.ashvehicles.weapon.Penetration;
import com.ashvehicles.weapon.WeaponDefinition;
import com.ashvehicles.weapon.WeaponMounts;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.util.GeckoLibUtil;

/**
 * ロケット。そして——兵装ファイルが誘導を与え、発射時にパイロットが何かをロックしていた場合——ミサイル。
 *
 * <p>2つが同じオブジェクトなのは、ほぼ同じ物だから。どちらもゆっくりレールを離れ、数秒間モーターに押され
 * る。だから機体は発射直後の一瞬自分のロケットを追い越すし、静止状態から撃っても加速していく。どちらも
 * その後は惰性で飛び、着弾点で炸裂する。どちらもモーターが燃えている間は発射時の線を保ち
 * （{@link #axis} 参照）、モーターが切れて機首を支える物が無くなれば弧を描き始める。違いは、ミサイルは
 * モーターが燃えている間その線を何かの方へ曲げる、それだけ。
 *
 * <p>モーターはレールから点いているが、推力の全部を一度に出す必要は無い。兵装ファイルは1秒程度かけて
 * 立ち上げさせられるので、ミサイルは3tickで最高速へ飛びつくのではなく速度を積み上げる。そういう立ち上がり
 * を指定しないファイルは最初の tick から全推力を得る。
 *
 * <p>ミサイルにできることは意図的に制限されている。旋回は1tickあたり固定の角度なので、それより強く曲がる
 * 目標には外れる。そして前方に見えている物しか追わないので、背後へ回った目標は失探する。失探したミサイルは
 * しばらく視野内を探し直し（{@link #searchAgain} 参照）、取り戻せなければ自爆する。無条件に命中する物は
 * 1つも無く、それが要点だ。ミサイルは破られるべき物である。
 *
 * <p>そして何もロックせずに撃った物はレールを離れた時点でロケットだ。シーカーがそもそも動かないので、飛行
 * 中に自分で目標を探しに行くこともなければ、フレアが騙す相手も存在しない。それが最も効くのは撃った本人で、
 * ロックなしの射撃に最も近い対抗手段はたいてい自機が今放出した物だから。
 */
public class RocketEntity extends VehicleProjectile implements GeoEntity {
    private final AnimatableInstanceCache animatableCache = GeckoLibUtil.createInstanceCache(this);

    /**
     * 追っている相手。クライアントが「発射時の向き」ではなく「本当に向かっている方向」へミサイルを描ける
     * よう同期する。
     */
    /** デコイがミサイルを誘い得る最大距離（ブロック）。 */
    /**
     * これ以内をかすめた弾頭は直撃扱い（ブロック）。信管の効く距離がこれより短い弾では
     * {@link #CONTACT_SHARE} の方が効く。
     */
    private static final double CONTACT = 1.5;

    /** 信管の効く距離のうち、直撃扱いになる割合。近接信管の短い弾で {@link #CONTACT} の代わりに使う。 */
    private static final double CONTACT_SHARE = 0.4;

    private static final double DECOY_REACH = 40.0;

    /**
     * 撃った機体の支えを失ったセミアクティブ弾・指令誘導弾が、それを待つ最短の時間（tick）。ファイルの
     * {@code reacquire_ticks} の方が長ければそちら。照射が戻れば誘導も戻る。
     */
    private static final int DARK_TICKS = 20;

    /** 目標がノッチに入ってから、アクティブ弾のシーカーが見失うまでの時間（tick）。 */
    private static final int NOTCH_TICKS = 10;

    /** 撃った機体のレーダーに頼って飛ぶ区間の、狙う点とその点の速度。 */
    private record Cue(Vec3 at, Vec3 velocity) {
    }

    /** 支えを失って何も見えない。舵を当てずに針路を保つ。 */
    private static final Cue DARK = new Cue(Vec3.ZERO, Vec3.ZERO);

    /**
     * 失探後の捜索でシーカーが手を伸ばす最大距離（ブロック）。ファイルの {@code lock_range} がこれより
     * 短ければそちらに従う。
     *
     * <p>上限があるのは、この捜索が毎tick走る箱の問い合わせだから。箱の問い合わせのコストは中身ではなく
     * 箱の大きさで決まり（{@link com.ashvehicles.weapon.TargetLock} の掃引参照）、空対空ミサイルの
     * {@code lock_range} は km 単位だ。失探は終末機動の至近距離で起きる物なので、捜索がその距離まで
     * 届く必要はそもそも無い。
     */
    private static final double SEARCH_REACH = 160.0;

    /**
     * 目標の熱量／反射がどれだけ小さくても、デコイの魅力をこれ以上は増やさない下限。
     * {@link #checkDecoys} 参照。
     */
    private static final float FAINTEST_TARGET = 0.25F;

    /**
     * 視線誘導が残差のどれだけを1tickで詰めようとするか。
     *
     * <p>1にすると残差をその tick で消しに行く——舵一杯で突っ込み、線に乗った瞬間に行き過ぎる。小さいほど
     * 滑らかで、遅い。0.2 は残差が5tickで概ね1/3になる速さで、照準の振りには十分付いてくる。
     */
    private static final double BEAM_GAIN = 0.2;

    /**
     * 弾道弾が残差のどれだけを1tickで詰めようとするか。{@link #BEAM_GAIN} より大きい。
     *
     * <p>照準線に乗せる弾と違い、こちらが追っているのは<em>誰も振らない一本の経路</em>だ。命令が跳ねること
     * が無いので、残差を速く詰めても軌跡は荒れない。そして遅い追従はそのまま外れになる——毎tick 88ブロック
     * 進む弾では、終末の10tickで詰め切れなかった分がそのまま着弾のずれになる。0.2 のままだと着弾は 15
     * ブロック手前で、0.8 では 3 ブロック以内に収まった。
     */
    private static final double POINT_GAIN = 0.8;

    /**
     * 旋回速度が命令に追い付く速さ（1tickあたりの割合）。フィンの効きの立ち上がりで、軌跡の角を落とす。
     */
    private static final double BEAM_SMOOTH = 0.25;

    /**
     * 狙っている点がこれより後ろにあれば、もう追わない（ラジアン）。
     *
     * <p>誘導を手放された弾が点を追い越したときの振る舞いを決める。振り返らせると点の周りを回り続けるので、
     * そのまま飛ばす。90度より少し広く取ってあるのは、照準を大きく振った瞬間の一時的な大角度で誘導を
     * 捨てないため。
     */
    private static final double BEAM_ABANDON = Math.toRadians(110.0);

    /**
     * 弾道弾が指示点へ降りてくる経路角（度）。{@link #ballistic} 参照。
     *
     * <p>これが終末の全部を決める。<b>浅く降りる弾は当たらない。</b>信管は指示点からの高さで切れるので、
     * 経路角 20 度で入ってきた弾は目標の 120 ブロック手前で開き、子弾はそこへ落ちる。55 度なら同じ高さが
     * 目標のほぼ真上になり、しかも旋回半径 1268ブロック（88.5 ÷ 4°）の弾でも作れる角度に収まっている。
     * 実物の弾道弾の再突入角そのものでもある。
     */
    private static final double DIVE_ANGLE = 55.0;

    /**
     * 弾道弾が指示点より上に取る巡航高度（ブロック）。
     *
     * <p>これが弧の高さだ。射程に比例させると 60km の射撃で 13000ブロック上がり、飛翔は5分になる——
     * 弾道弾ではなく衛星だ。上限を置けば弧は「上がる・渡る・降りる」の3つに分かれ、渡る区間だけが射程で
     * 伸びる。2000 は{@link #airDensity 空気がほぼ無くなる}高さで、そこまで上がった弾は減速せずに渡る。
     */
    private static final double APEX_HEIGHT = 2000.0;

    /**
     * 基準高度からのずれを直すために経路角へ足せる最大の角（度）。
     *
     * <p>上がる区間の登り角でもある。基準高度より遥かに下にいる発射直後は、これが丸ごと効いて弾を上へ
     * 向ける。小さくすると弾は基準高度へ着く前に目標へ着いてしまい、弧が潰れて経路角が浅くなる。
     */
    private static final double PROFILE_TRIM = 60.0;

    /**
     * その補正が振り切れる高度差（ブロック）。これより近ければ比例して緩む。
     *
     * <p>ここが1tickの歩（最高速で 88ブロック）より十分大きいこと。同程度にすると、基準高度を跨ぐたびに
     * 補正の符号が反転して弾が波打つ。
     */
    private static final double PROFILE_SPAN = 400.0;

    /**
     * 発射直後、舵を当てずに発射方向を保つ時間（tick）。
     *
     * <p>1.5秒。弾道弾は真上へ上がってから倒し込むもので、レールを離れた瞬間に目標へ向かって傾き始める物は
     * 弾道弾に見えない。ここを0にすると、垂直に立った発射機から出た弾がその場で倒れ込む——「撃った感じ」が
     * 一番出るはずの1秒を丸ごと捨てることになる。
     *
     * <p><b>数えるのは {@link #age} であって {@code tickCount} ではない。</b> あちらが進むのは
     * {@code super.tick()} を通った tick だけで、ロード済みの chunk の外を飛ぶ弾はそこを通らない
     * （{@code VehicleProjectile.flightTick} の {@code overTheWorld}）。つまり描画距離の外へ出た
     * クライアントと、entity ticking 範囲の外へ出たサーバーでは、同じ弾の {@code tickCount} が別々の
     * 速さで止まる。{@code age} は両側とも毎tick必ず1つ進む。
     */
    private static final int BOOST_TICKS = 30;

    private static final EntityDataAccessor<Integer> DATA_TARGET =
            SynchedEntityData.defineId(RocketEntity.class, EntityDataSerializers.INT);

    /**
     * 人が据えた目標の座標。据えていない弾では空。
     *
     * <p><b>なぜ ID と別に座標を持つのか。</b>据える目標はエンティティ（{@link DesignationEntity}）として
     * 存在するが、そのマーカーがクライアントへ届くのは登録距離の 2304ブロックまでで、弾道弾が狙う点は
     * その何十倍も先にある。ところが飛行は<em>両側で</em>回る（{@code VehicleProjectile.steer} に側の
     * 判定は無く、{@code simulated()} はクライアントで常に真）。だから ID しか無い弾は、サーバーでは誘導
     * され、クライアントでは {@code getTarget()} が null を返して<em>まったく誘導されない</em>。同じ弾が
     * 2つの別の軌跡を飛び、5tickごとの位置更新がそれを毎回引き戻す——最高速では1回の更新の間に442ブロック
     * 進むので、見えるのは滑らかな飛翔ではなく秒4回の瞬間移動になる。しかも一番目立つのが、真上へ上がった
     * 直後の倒し込み、つまり撃った本人が見ている場所だ。
     *
     * <p>座標は同期データなので距離に関係なく両側にある。追う先が<em>点</em>である弾にとって、追うべき物は
     * 元からこの3つの数であって、それを運ぶ入れ物ではない。マーカー自体は今まで通り置かれ、
     * {@link #holdMark} が生かし続ける——爆風の位置合わせや計器はあちらを見る——が、飛び方はこちらで決まる。
     */
    private static final EntityDataAccessor<Optional<BlockPos>> DATA_AIM =
            SynchedEntityData.defineId(RocketEntity.class, EntityDataSerializers.OPTIONAL_BLOCK_POS);

    /**
     * 誘導中の弾の速度（ブロック/tick）。サーバーが {@link #STEER_SYNC_TICKS} ごとに書く。
     *
     * <p>飛行は両側で回るが、<b>何を追うかを決めるのはサーバーだけ</b>だ。フレアへの乗り換え、失探からの
     * 捉え直し、クライアントに居ない相手（追跡範囲の外）への比例航法——どれもクライアントの複製は知らずに
     * 前の針路を飛び続ける。位置の補正（{@code VehicleProjectile.lerpTo}）は届くが速度の補正は無い
     * （速度パケットは切ってある）ので、複製は間違った向きのまま毎回引き戻され、横滑りと跳びとして見えて
     * いた。向きが食い違ったときだけこれを採る。{@link #onSyncedDataUpdated} 参照。
     */
    private static final EntityDataAccessor<Vector3f> DATA_STEERED =
            SynchedEntityData.defineId(RocketEntity.class, EntityDataSerializers.VECTOR3);
    /** {@link #DATA_STEERED} を書く間隔。位置更新（ROCKET の updateInterval）と同じ。 */
    private static final int STEER_SYNC_TICKS = 5;
    /** クライアントの向きがこれ（ラジアン、約1.5度）より外れていたらサーバーの速度を採る。 */
    private static final double STEER_DISAGREE = 0.026;

    @Nullable
    private Entity target;
    /**
     * シーカーが追っていた相手を見失ったら true。以後しばらくは捜索モードで、ファイルの
     * {@code reacquire_ticks} の間に視野へ戻ってきた物を捉え直せなければ自爆する。サーバー専用。
     * {@link #searchAgain} 参照。
     */
    private boolean lost;
    /** 見失った相手。捜索中、視野内の他の何かより優先して取り戻しに行く。 */
    private int lostId = -1;
    /** 失探してからの tick 数。{@code reacquire_ticks} と比べる。 */
    private int searching;

    /**
     * 自前のシーカーを点けたか（アクティブ弾のピットブル）。点けるまでは撃った機体のレーダーの航跡で飛び、
     * 相手の受信機には聞こえない。サーバー専用。{@link #directed} 参照。
     */
    private boolean seeking;
    /** 点けたシーカーが目標を捉えたか。捉えるまでは推定位置へ飛びながら探す。 */
    private boolean acquired;
    /** シーカーを点けた時の齢。捉えられないまま {@code reacquire_ticks} 経てば諦める。 */
    private int pitbullAge;
    /** データリンクが最後に伝えた目標の位置と速度、その時の齢。航跡が切れた後はここから先を読む。 */
    @Nullable
    private Vec3 knownAt;
    private Vec3 knownVelocity = Vec3.ZERO;
    private int knownAge;
    /** セミアクティブ弾・指令誘導弾が、撃った機体の支えを失ってからの tick 数。 */
    private int dark;
    /** シーカーから見て目標がノッチに入ってからの tick 数。 */
    private int notchTicks;

    /**
     * 機首の向き。進行方向とは別物。
     *
     * <p>毎tick計算し直すのではなく保持する。その差が「ロケットが真っ直ぐ飛ぶかどうか」の全部だ。モーター
     * はロケットを自分の軸方向へ押し、フィンはその軸をその場に保つ。以前のように軸を速度から取ると、ロケッ
     * トはそれまでに受けた擾乱を全部返される。1tick分の重力が速度をわずかに下へ曲げ、次の tick はその曲がっ
     * た線を「ロケットの向き」と呼び、モーターは燃焼時間の全部をそちらへ押すのに使う。訂正する物が無いので
     * 誤差は平均されず累積し、モーターが強いほどロケットは間違った線に強く commit する。独立した値として
     * 保持すれば、軸は意図的にしか変わらない——シーカーが、ファイルの許す速度で回す時だけ——ので、シーカーの
     * 無いロケットはモーターが切れるまで発射時の線を保つ。
     *
     * <p>発射速度が分かるまでは0。{@link #launched} と {@link #axis()} 参照。
     */
    private Vec3 axis = Vec3.ZERO;

    /**
     * 視線誘導の弾が今出している旋回速度（1tickあたりラジアン）。{@link #follow} 参照。
     *
     * <p>命令ではなく<em>効き</em>を持つ。フィンは命令の跳ねをそのまま出さないので、ここが1次遅れで命令を
     * 追い、軌跡が折れるのを防ぐ。同期しない——両側が同じ命令から同じ値へ収束するし、ずれても絵の話だ。
     */
    private double beamRate;

    /**
     * 放してから点火するまでの tick 数。0 ならレールから即座に点火する（ドロップ・ローンチでない）。
     * {@link #dropLaunch} が発射前に置き、生成データでクライアントへ渡る。
     */
    private int dropTicks;
    /** 放す瞬間に射出ラックが与える速度（ブロック/tick）。{@link #launched} が一度だけ足す。 */
    private Vec3 eject = Vec3.ZERO;

    public RocketEntity(EntityType<? extends RocketEntity> type, Level level) {
        super(type, level);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_TARGET, -1);
        builder.define(DATA_AIM, Optional.empty());
        builder.define(DATA_STEERED, new Vector3f());
    }

    /**
     * 据えた目標の今の座標。据える目標を持たない弾では null。
     *
     * <p>マーカーを解決できる側ではマーカーから、できない側では同期された値から——どちらでも同じ点になる。
     * {@link #DATA_AIM} 参照。
     */
    @Nullable
    private Vec3 aimPoint() {
        return this.entityData.get(DATA_AIM).map(Vec3::atCenterOf).orElse(null);
    }

    /**
     * 据えた点を書き写す。サーバー専用で、変わった時だけ実際に送られる。
     *
     * <p>照準線に付いていく点（BEAM）は毎tick動くので毎tick書き、置いたら動かない点（POINT・LASER の地面）
     * は最初の1回で終わる——同期データは値が変わらなければ何も送らないので、そこは無料になる。
     */
    private void recordAim(@Nullable Entity chasing) {
        if (this.level().isClientSide) {
            return;
        }

        Optional<BlockPos> aim = chasing instanceof DesignationEntity mark
                ? Optional.of(BlockPos.containing(mark.position()))
                : Optional.empty();

        if (!aim.equals(this.entityData.get(DATA_AIM))) {
            this.entityData.set(DATA_AIM, aim);
        }
    }

    /**
     * 発射時の軸を取る。両側とも発射速度を伝えられており、まだどちらもそれを乱していないので同じ値になる。
     */
    @Override
    protected void launched(Vec3 velocity) {
        super.launched(velocity);
        this.axis = velocity.lengthSqr() < 1.0E-8 ? Vec3.ZERO : velocity.normalize();

        // ドロップ・ローンチ。軸は上で発射速度（レールの向き）から取ったまま、速度だけを「機体と一緒に
        // 動いていた分＋射出ラックの一突き」へ替える。レールの初速は点火の tick に返す（steer）。
        // 両側がここを通る——サーバーは launch() から、クライアントは DATA_LAUNCH が届いた時に——ので、
        // 両側で同じ速度になる。飛行の途中から追跡を始めたクライアントは落ちている最中ではないので触らない。
        if (this.isDropping()) {
            this.setDeltaMovement(velocity.subtract(this.axis.scale(this.getRound().speed())).add(this.eject));
        }
    }

    /**
     * ドロップ・ローンチにする。航空機の架台（{@code WeaponMounts}）だけが、{@link #launch} の<b>前に</b>呼ぶ。
     *
     * <p>落ちる時間は兵装ファイルの {@code firing.drop}。どこから撃たれたかで当てるかを決めるのは呼ぶ側で、
     * 地上車両や艦の発射機はこれを呼ばない。
     *
     * @param down 機体の下方向（単位ベクトル）。射出ラックが押し出す向き
     */
    public void verticalLaunch() {
        this.climbTicks = VERTICAL_CLIMB_TICKS;
    }

    /** 垂直発射の1発。0 ならレールから撃った普通の弾。 */
    private int climbTicks;

    /** 真上へ上がっている時間と、そこから目標へ倒れる速さ（度/tick）。 */
    private static final int VERTICAL_CLIMB_TICKS = 4;
    private static final double VERTICAL_TURNOVER = 12.0;

    /** 倒れ終わったか。終わるまではシーカーの視野の外でも見失わない。 */
    private boolean turnedOver;

    public void dropLaunch(WeaponDefinition.Drop drop, Vec3 down) {
        this.dropTicks = Math.max(0, drop.ticks());
        this.eject = this.dropTicks > 0 ? down.scale(drop.eject()) : Vec3.ZERO;
    }

    /**
     * 放されて、まだ点火していないか。落ちている間は推力も誘導も無く、煙・炎・モーター音も出ない。
     *
     * <p>{@link #age} で測る。齢は生成データで両側へ渡る（{@code VehicleProjectile.writeSpawnData}）ので、
     * 点火の tick はサーバーとクライアントで同じになる。落ちる長さ {@link #dropTicks} も同じ生成データに載る。
     */
    public boolean isDropping() {
        return this.dropTicks > 0 && this.age <= this.dropTicks;
    }

    /** 点火してからの tick 数。ドロップ・ローンチでない弾では齢そのもの。 */
    private int motorAge() {
        return this.age - this.dropTicks;
    }

    @Override
    protected double flareAge(float partialTick) {
        return Math.max(0.0, this.motorAge() + partialTick);
    }

    /**
     * 落ちている間は本物の重力で落ちる。ミサイルの {@code gravity} は燃焼後の弾道のための 0.0002 級の値で、
     * それでは何も落ちない。{@link WeaponDefinition.Drop#GRAVITY} 参照。
     */
    @Override
    protected float gravityNow() {
        float own = super.gravityNow();

        return this.isDropping() ? Math.max(own, WeaponDefinition.Drop.GRAVITY) : own;
    }

    /**
     * 落ちている間、描く向きは機首（放した時のレールの向き）のまま。速度から取ると、ホバリング中の
     * ヘリから放した弾は真下を向いて落ち、点火の瞬間に前へ跳ね起きる。
     */
    @Override
    public Vec3 travel(float partialTick) {
        if (this.isDropping() && this.axis.lengthSqr() > 1.0E-8) {
            return this.axis;
        }

        return super.travel(partialTick);
    }

    /** 生成データに、落ちる長さと射出の一突きを足す。{@link #isDropping} 参照。 */
    @Override
    public void writeSpawnData(RegistryFriendlyByteBuf buffer) {
        super.writeSpawnData(buffer);
        buffer.writeVarInt(this.dropTicks);
        buffer.writeVarInt(this.climbTicks);
        buffer.writeFloat((float) this.eject.x);
        buffer.writeFloat((float) this.eject.y);
        buffer.writeFloat((float) this.eject.z);
    }

    @Override
    public void readSpawnData(RegistryFriendlyByteBuf buffer) {
        super.readSpawnData(buffer);
        this.dropTicks = buffer.readVarInt();
        this.climbTicks = buffer.readVarInt();
        this.eject = new Vec3(buffer.readFloat(), buffer.readFloat(), buffer.readFloat());

        // 発射速度（DATA_LAUNCH）が先に届いていたら、落とし方を知った今もう一度当て直す。届く順番に
        // 頼らないため。launched は同じ発射速度から同じ値を作るので、2回通っても変わらない。
        Vec3 launch = this.launchVelocity();

        if (this.isDropping() && launch.lengthSqr() > 1.0E-8) {
            this.setDeltaMovement(launch);
            this.launched(launch);
        }
    }

    /**
     * 機首の向き。
     *
     * <p>教えられていない物には進行方向で代用する。たいていはディスクから読み戻したロケットで、保存された
     * 軸は下で復元されるが、そのファイルが軸の導入より古いことがある。それも無ければ正直に答えられる物は
     * 残っていない。軸も速度も無いロケットはどこも向いておらず、方向を捏造すれば誰も選んでいない針路で世界
     * を横断させることになる。だから {@link #steer} は代わりに何もしない。
     */
    private Vec3 axis() {
        if (this.axis.lengthSqr() > 1.0E-8) {
            return this.axis;
        }

        Vec3 velocity = this.getDeltaMovement();

        return velocity.lengthSqr() < 1.0E-8 ? Vec3.ZERO : velocity.normalize();
    }

    /**
     * 追っているのが地上の光点なら、それをまだ保持していると伝える。
     *
     * <p>{@link DesignationEntity} は誰も保持しなくなると数秒で自ら消える。撃った側が撃った直後に手を離す
     * 兵器——座標を渡して架台を畳む弾道弾発射機（{@code TurretLauncher}）——では、その数秒の後に弾の目標が
     * 消えることになる。だから飛んでいる弾自身が保持者になる。渡された物を最後まで持っていくのは弾の仕事
     * であり、渡した側がまだそれを見ているかどうかとは無関係だ。
     *
     * <p>解除がマークを<em>破棄</em>する経路（機体の照準ポッド、{@code AircraftEntity.clearDesignation}）は
     * これに影響されない。破棄されたマークは死んでおり、保持を主張する相手も残っていない。
     */
    private void holdMark() {
        Entity chasing = this.getTarget();

        if (chasing instanceof DesignationEntity mark) {
            mark.held();
        }

        // マーカーを解決できるのはこちら側だけなので、書き写すのもこちらの仕事。DATA_AIM 参照。
        this.recordAim(chasing);
    }

    /** パイロットがロックしていた相手をミサイルへ渡す。これが無ければ無誘導ロケットとして飛ぶ。 */
    public void setTarget(@Nullable Entity target) {
        this.target = target;
        this.entityData.set(DATA_TARGET, target == null ? -1 : target.getId());
        // 据えた点はここで書き写す。最初の tick を待つと、その1tick分だけクライアントは座標を持たない弾を
        // 持つことになる——生成パケットは既に飛んでいるので、遅れて届く分は必ず後追いになる。
        this.recordAim(target);

        // AI の機体は警戒受信機を読まないので、追われたことを直接伝える。
        if (!this.level().isClientSide && target instanceof VehicleEntityBase machine && machine.getPilot() != null) {
            machine.getPilot().onMissileInbound(this);
        }

        // 追う相手を持った誘導弾は受信機と接近警報の名簿に載る（{@code sensor/Emitters}）。
        if (!this.level().isClientSide && target != null) {
            Emitters.inFlight(this);
        }
    }

    /**
     * 自前のレーダーシーカーが電波を出しているか。相手の警戒受信機はこれが真の弾だけを「RF」として聞く。
     * アクティブ弾はピットブルの後、または {@code active_range} を持たない弾なら発射の瞬間から。
     * セミアクティブ弾と指令誘導弾は自分では何も出さない（聞こえるのは撃った機体の照射）。サーバー専用。
     */
    public boolean isSeeking() {
        WeaponDefinition.Guidance guidance = this.getWeapon().guidance().orElse(null);

        if (guidance == null || guidance.seeker() != WeaponDefinition.Guidance.Seeker.RADAR
                || guidance.homing() != WeaponDefinition.Guidance.Homing.ACTIVE) {
            return false;
        }

        return guidance.activeRange() <= 0.0F || this.seeking;
    }

    /**
     * 撃った機体のレーダーに頼る区間の誘導。null ならもう自分のシーカーで追っている（従来どおりの比例航法へ
     * 進む）、{@link #DARK} なら何も見えないので針路を保つ、それ以外はその点へ向かう。サーバー専用。
     *
     * <ul>
     *   <li><b>アクティブ弾</b>はデータリンク（撃った機体の TWS か STT の航跡）が生きている間はそれを、切れたら
     *       最後に聞いた位置と速度から先を読んだ点を追う。推定点が {@code active_range} に入ったらシーカーを
     *       点け、視野と距離の中に相手が見えた瞬間から独りで追う。見えないまま {@code reacquire_ticks} が
     *       過ぎれば失探——振り切られた弾は推定点の先で自爆する</li>
     *   <li><b>セミアクティブ弾</b>は撃った機体が STT で照らしている間だけ反射が見える。照らしが途切れた間は
     *       何も見えず、戻らなければ失探</li>
     *   <li><b>指令誘導弾</b>は撃った機体が追尾か航跡を保っている間だけ舵を受け取る</li>
     * </ul>
     */
    @Nullable
    private Cue directed(WeaponDefinition.Guidance guidance, Entity chasing) {
        Sensors radar = this.firedFrom() instanceof VehicleEntityBase launcher && launcher.isAlive()
                ? launcher.getSensors()
                : null;

        if (guidance.homing().needsLauncher()) {
            boolean supported = radar != null
                    && (guidance.homing() == WeaponDefinition.Guidance.Homing.SEMI_ACTIVE
                            ? radar.illuminates(chasing)
                            : radar.commands(chasing));

            if (supported) {
                this.dark = 0;

                return null;
            }

            if (++this.dark > Math.max(guidance.reacquireTicks(), DARK_TICKS)) {
                this.lose();
            }

            return DARK;
        }

        if (this.seeking && this.acquired) {
            return null;
        }

        // 発射の瞬間はロックが位置を渡している。以後はデータリンクが届く間だけ更新する。
        if (this.knownAt == null || radar != null && radar.datalink(chasing)) {
            this.knownAt = middleOf(chasing);
            this.knownVelocity = velocityOf(chasing);
            this.knownAge = this.age;
        }

        Vec3 at = this.knownAt.add(this.knownVelocity.scale(this.age - this.knownAge));

        if (!this.seeking && at.distanceTo(this.position()) <= guidance.activeRange()) {
            this.seeking = true;
            this.pitbullAge = this.age;
        }

        if (this.seeking) {
            if (this.acquires(guidance, chasing)) {
                this.acquired = true;

                return null;
            }

            if (this.age - this.pitbullAge > Math.max(guidance.reacquireTicks(), DARK_TICKS)) {
                this.lose();

                return DARK;
            }
        }

        return new Cue(at, this.knownVelocity);
    }

    /**
     * 点けたばかりのシーカーに相手が見えるか。視野の中、シーカーの届く距離（{@code active_range} の 1.25 倍に
     * 相手の向き付きの断面積の割合を掛けた物）の中、そしてノッチの外。妨害機は雑音そのものが見えるので
     * 距離も断面積も問わない（home on jam）。
     */
    private boolean acquires(WeaponDefinition.Guidance guidance, Entity chasing) {
        Vec3 gap = middleOf(chasing).subtract(this.position());
        double distance = gap.length();
        Vec3 heading = this.axis();

        if (distance < 1.0E-3) {
            return true;
        }

        if (heading.lengthSqr() < 1.0E-8 || gap.scale(1.0 / distance).dot(heading)
                < Math.cos(Math.toRadians(guidance.trackAngle()))) {
            return false;
        }

        if (AircraftEntity.jamPower(chasing) > 0.0F) {
            return true;
        }

        return distance <= guidance.activeRange() * 1.25 * AircraftEntity.visibilityFrom(chasing, this.position())
                && !(this.level() instanceof ServerLevel server
                        && RadarPhysics.notched(server, this.position(), chasing));
    }

    @Nullable
    public Entity getTarget() {
        if (this.target == null) {
            int id = this.entityData.get(DATA_TARGET);
            this.target = id < 0 ? null : this.level().getEntity(id);
        }

        return this.target;
    }

    /**
     * サーバーが別のことを言った時、クライアントが追っていると思っていた相手を忘れる。
     *
     * <p>{@link #getTarget()} は見つけた物を保持する。ミサイルは飛行の毎tickと描画の毎フレームでそれを訊く
     * し、毎回 ID からエンティティを引くのは無料ではないからだ。しかし保持するということは他の誰もそれを
     * 変えられないということでもある。だからサーバーがミサイルをフレアへ向かわせた後や、目標を完全に諦めた
     * 後も、クライアントは機体へ向かって飛び続けた。両者は別々の物へ誘導し、差が「テレポート」と呼べるほど
     * 開いた時点でミサイルは一跳びでサーバーの経路へ戻された。ここで保持した答えを捨てることが、次の問い
     * 合わせに新しい答えを見せる。
     */
    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);

        if (DATA_TARGET.equals(key) && this.level().isClientSide) {
            this.target = null;
        }

        if (DATA_STEERED.equals(key) && this.level().isClientSide) {
            this.adoptSteering();
        }
    }

    /**
     * サーバーが飛ばしている速度を、向きが食い違っているときだけ採る。
     *
     * <p>届く値は往復の半分ほど古いが、合っている複製まで毎回それで上書きすると、正しく曲がっている弾が
     * 5tickごとに少し前の針路へ戻される。だから閾値を超えたときだけ——別の物を追っている、と読める
     * ときだけ——置き換える。機首（{@link #axis}）も一緒に替える。替えなければ次の steer が古い機首から
     * 舵を切り直す。
     */
    private void adoptSteering() {
        Vec3 server = new Vec3(this.entityData.get(DATA_STEERED));
        double speed = server.length();

        if (speed < 1.0E-4) {
            return;
        }

        Vec3 own = this.getDeltaMovement();
        Vec3 heading = server.scale(1.0 / speed);

        if (own.lengthSqr() > 1.0E-8
                && Math.acos(Mth.clamp(own.normalize().dot(heading), -1.0, 1.0)) < STEER_DISAGREE) {
            return;
        }

        this.axis = heading;
        this.setDeltaMovement(server);
    }

    /** まだ動力飛行中か。加速も誘導もできるのはその間。 */
    public boolean isBurning() {
        return !this.isDropping() && this.motorAge() <= this.getRound().burnTicks();
    }

    /** 動力飛行中はノズルに噴煙があり、惰性飛行中は後ろの航跡だけ。 */
    @Override
    protected boolean underPower() {
        return this.getRound().hasMotor() && this.isBurning();
    }

    @Override
    protected void steer() {
        WeaponDefinition.Projectile round = this.getRound();
        Vec3 velocity = this.getDeltaMovement();
        Vec3 heading = this.axis();

        if (heading.lengthSqr() < 1.0E-8) {
            return;
        }

        // 光点の保持は演算範囲の外でも続ける。ID からエンティティを1つ引いて数え直すだけで、世界には何も
        // 訊いていないからだ。<b>ここを門の内側に置くと弾道弾の目標が飛翔中に消える。</b>発射機から数百
        // ブロック離れた時点で弾は entity ticking 範囲の外へ出るので保持が止まり、ORPHAN_TICKS（40）後に
        // マーカーが自分から諦める。飛び方は DATA_AIM の座標が引き継ぐので気付きにくいが、信管の側は
        // 追っている相手を失って一度も作動しなくなる——60km 飛んだ弾が、目標の上を素通りしていた。
        if (!this.level().isClientSide) {
            this.holdMark();
        }

        // 放されて落ちている間は何もしない。軸は放した時のまま、速度は重力だけが変える（fly）。
        if (this.isDropping()) {
            return;
        }

        // 失探中のシーカーは黙って弾道飛行に落ちるのではなく、まず視野内を探し直す。目標を決めてよいのは
        // サーバーだけなので、こちらだけで回す。捉え直せばこの tick からもう誘導が戻っている。
        // 掃引は演算範囲の中でだけ。空の箱に問い合わせても空しか返らないし、その空を歩く代金は箱の大きさ
        // で払う。VehicleProjectile.simulated 参照。誘導そのものはここに掛からない——比例航法が読むのは
        // 追っている相手の位置だけで、周囲には何も訊かないので、範囲の外でも弾は針路を作り続ける。
        if (!this.level().isClientSide && this.isSimulated() && this.lost) {
            this.searchAgain(heading);
        }

        boolean burning = this.isBurning() && round.hasMotor();
        // 「兵装が誘導できる種類か」ではなく「まだ追う相手がいるか」。何もロックせずに撃った物や、その後
        // 見失った物——{@link #lose} 参照。ここが判定するのと同じやり方で目標を消す——は、モーターが切れた
        // 時点で完全にロケットだ。機首を支える物が残っていないので、永遠に真っ直ぐな針路を保つのではなく
        // 重力で落ちていくべきで、兵装ファイルだけを見れば前者になってしまう。
        //
        // <p><b>据えた点は目標を「持っている」に数える。</b> マーカーが届くのは 2304ブロックまでなので、
        // 弾道弾を追うクライアントでは {@code getTarget()} が必ず null を返す。ここを ID だけで判定すると、
        // その弾はクライアント側で誘導を持たない物になり——DATA_AIM で座標を配ったのに一度も読まれない
        // ——発射機から真上へ出た軸のまま昇り続ける。サーバーは弧を描いているので、描かれる弾は位置
        // パケットのたびに引き戻される。「弾道弾の動きがおかしい」はこの1行だった。
        boolean guided = this.getWeapon().guidance().isPresent()
                && (this.getTarget() != null || this.aimPoint() != null);

        // 無誘導ロケットが向くのはモーターが残した方向だけ。モーターが切れれば機首を支える物は無く、重力
        // が勝手に軌道を弧にする。ロケットをロケットたらしめているのがそれだ。誘導弾はまったく別の機械で、
        // フィンはモーターが止まったずっと後までシーカーに応じ続ける。それこそが、無動力の惰性区間を「弾道
        // 落下」ではなく「迎撃」にしている。燃焼終了で誘導を切る——ミサイルを「数秒だけ操舵できるロケット」
        // として扱う——のが、実戦的な距離で撃った弾が燃焼中は真っ直ぐ飛び、その後まだ届いていない目標から
        // 落ちていった原因。
        //
        // <p><b>ただし空気は抜かない。</b> 惰性の無誘導ロケットと爆弾もここで素の抗力だけは払う。ここで何も
        // せず戻っていた間、爆弾とロケットは真空を落ちていた——着弾点が実物より遠くへ伸び、照準器
        // （BombSight・GunSight）もそれに合わせて真空を描いていた。向きは変えず、速さだけを削る。
        if (!burning && !guided) {
            double speed = velocity.length();

            if (speed > 1.0E-6) {
                double lost = round.airLoss(speed) * this.airDensity();

                this.setDeltaMovement(velocity.scale(Math.max(0.0, speed - lost) / speed));
            }

            return;
        }

        // シーカーが機首を向けたい方向。追う相手のいない物にとっては今の機首方向そのもの。ロケットを回す
        // のはこれだけで、回す量はファイルの turn_rate（1tickあたり）を超えない。
        Vec3 wanted = guided ? this.guidedHeading(heading) : heading;

        // モーターは機首方向へ、保持できる速度まで押す。ロケットモーターは自分の機首を動かすのであって、
        // 機体を横滑りさせない。だからこの tick の速度は全部軸方向へ乗り、前 tick に重力が速度へ与えた分は
        // そのまま——針路の変化ではなく速さの変化として——残る。動力飛行中のロケットが発射時の線を飛ぶのは
        // それが理由。惰性飛行では足す推力が無く、速さは既にあった値そのもの。前 tick の fly() での重力に
        // よる落下分もそこに畳み込まれており、それを古い向きに残さず新しい向きへ乗せることが、フィンが
        // それに抗っている状態そのもの。実際の惰性区間のミサイルと同じ。
        // 落ちてから点火した弾は、その tick にレールの初速を受け取る。放す時に預けておいた分
        // （launched）で、これで燃焼の残りはドロップ無しの弾と同じ速さの積み方になる。
        double kick = this.dropTicks > 0 && this.motorAge() == 1 ? round.speed() : 0.0;
        double speed = burning
                ? Math.min(velocity.length() + kick + this.thrustNow(round),
                        round.topSpeed() > 0.0F ? round.topSpeed() : Double.MAX_VALUE)
                : velocity.length();

        // 空気が持っていく分。この tick に舵を何度切ったかを渡すので、真っ直ぐ飛ぶミサイルと曲がっている
        // ミサイルでは削られ方が違う。
        double turned = Math.acos(Mth.clamp(heading.dot(wanted), -1.0, 1.0));

        speed = Math.max(0.0, speed - this.drag(round, speed, turned, burning));

        this.axis = wanted;
        this.setDeltaMovement(wanted.scale(speed));

        // 追う相手を決めるのはこちらだけなので、誘導中の速度を配る。DATA_STEERED 参照。
        if (guided && !this.level().isClientSide && this.age % STEER_SYNC_TICKS == 0) {
            this.entityData.set(DATA_STEERED, this.getDeltaMovement().toVector3f());
        }
    }

    /**
     * この tick に空気が奪う速さ（1tickあたりブロック）。
     *
     * <p>2つの足し算。<em>素の抗力</em>は速さの2乗に比例し、燃焼が終わってから効く——燃え尽きたミサイルが
     * 目標まで同じ速さで滑っていくのではなく、確実に遅くなっていく理由。<em>誘導抗力</em>は舵を切った分
     * だけ余分に奪い、こちらは燃焼中も効く——急旋回したミサイルが速度を失い、失った速度が戻らないという、
     * 回避が成立する仕組みそのもの。
     *
     * <p>係数はどちらも兵装ファイルの物で、既定値の狙いは
     * {@link WeaponDefinition.Projectile#DEFAULT_DRAG} と
     * {@link WeaponDefinition.Projectile#DEFAULT_TURN_DRAG} にある。0 を書けば従来通り、空気の無い世界を
     * 飛ぶ。
     *
     * @param turned この tick に機首が回った角（ラジアン）
     */
    private double drag(WeaponDefinition.Projectile round, double speed, double turned, boolean burning) {
        double density = this.airDensity();
        double air = burning ? 0.0 : round.airLoss(speed) * density;
        double induced = round.turnDrag() * speed * turned * density;

        return air + induced;
    }

    /**
     * この高さの空気の濃さ。地表で1、上へ行くほど薄くなる。
     *
     * <p><b>ワールドの天井より上には空気が無い。</b> それまでこの MOD の抗力は高さを見ておらず、どこでも
     * 海面の空気を吸っていた。近距離の兵装ではそれで正しい——どれも地面の近くを飛ぶ——が、弾道弾は違う。
     * 60km の射撃は数千ブロック上を渡るのに、そこで {@code drag × 速さ²} を毎tick払わされていた。
     * 実測すると、最高速 88.5 で出た弾が到達時には 2.7（時速 200km）まで落ちており、飛翔は5分を超え、
     * 弾道弾ではなく風に流される凧になっていた。実物の弾道弾が速いのは、飛行のほとんどを空気の無い所で
     * 過ごすからで、この一行がその区間を作る。
     *
     * <p>薄れ方は指数、尺度はワールドの高さそのもの（既定 384）。天井から 2000ブロック上——弾道弾の
     * 巡航高度（{@link #APEX_HEIGHT}）——で 1% 未満になる。ブロックの在る高さでは常にちょうど 1 なので、
     * 天井の下を飛ぶ他の兵装は1つも変わらない。
     *
     * <p>抗力の式そのものは {@link WeaponDefinition.Projectile#airLoss} のまま。あちらは「その弾がどれだけ
     * 空気に削られるか」で、こちらは「そこに空気がどれだけあるか」——別の量なので別の場所に置く。
     */
    private double airDensity() {
        double above = this.getY() - this.level().getMaxBuildHeight();

        if (above <= 0.0) {
            return 1.0;
        }

        return Math.exp(-above / Math.max(1.0, this.level().getHeight()));
    }

    /**
     * <b>基底クラスの抗力は受けない。</b> それは弾のための物——速度の線上に真っ直ぐ働き、いつでも効く——
     * で、ここには当てはまらない。ロケットの抗力は燃焼中は効かず、舵を切った分だけ余計に失い、その全部が
     * {@link #steer} の中で速さと向きを同時に決める1つの計算に入っている。両方を掛ければ惰性区間の
     * ミサイルは二重に削られる。
     */
    @Override
    protected Vec3 dragged(Vec3 velocity) {
        return velocity;
    }

    /** 水の抗力は受けない。水に落ちたロケットと爆弾は今まで通り水底で炸裂する。 */
    @Override
    protected boolean feelsWater() {
        return false;
    }

    /**
     * この tick にモーターが出している推力（1tick二乗あたりブロック）。
     *
     * <p>燃焼開始の最初の tick から全推力を出すわけではない。一度に全部渡されたモーターは数tickでミサイル
     * を最高速へ乗せてしまい、それは加速には見えない——最初からその速度で撃たれたように見える。代わりに
     * {@code spool_ticks} かけて立ち上げる。レール離脱時は少し、動き出せば全部、その間の1〜2秒でミサイルは
     * 目に見えて速度を積む。この値を書かないファイルは従来通り即座に全推力を得る。
     */
    private float thrustNow(WeaponDefinition.Projectile round) {
        int spool = round.spoolTicks();

        if (spool <= 0) {
            return round.thrust();
        }

        return round.thrust() * Mth.clamp((this.motorAge() + 1) / (float) spool, 0.0F, 1.0F);
    }

    /**
     * 目標が放出した物が、目標より魅力的かどうか。
     *
     * <p>誘導中は毎tick確認し、規則ではなく確率で決める。範囲内の各デコイがそれぞれ小さな確率でミサイルを
     * 奪うので、フレア1発は賭け、連続放出なら分の良い賭け、何も出さなければ確実な死になる。それがレバーを
     * 引くタイミングに価値を与えている。
     *
     * <p>確率は一律ではない。シーカーは2つの光源を<em>比べて</em>いるので、賭けの分は両者の明るさで動く。
     * デコイ側は残り寿命——放出直後のフレアが最も明るく、燃え尽きかけの物はほぼ何でもない。目標側は自分の
     * 被探知性——熱源追尾に対してはアフターバーナーの熱、レーダー追尾に対しては反射断面積。バーナーを
     * 焚いたまま逃げる機体はフレアを出しても分が悪く、絞ってから出せば同じフレアがずっと良く効く。それが
     * 「レバーを引くだけ」を「レバーを引き、スロットルも絞る」にしている。
     *
     * <p>そして視野の外のデコイは存在しないのと同じ。シーカーに見えない物はシーカーを騙せない。真後ろへ
     * 抜けたフレアに賭け続けるミサイルは、フレアではなく乱数に負けている。
     *
     * <p>数えるのは<em>この</em>シーカーを騙す種類だけ。そして一度奪われたら返らない——正確には、フレアが
     * 燃え尽きた時に「追う物が消えた」として失探扱いになり、そこからは他の失探と同じ捜索が走る。
     */
    private void checkDecoys(WeaponDefinition.Guidance guidance) {
        Entity chasing = this.getTarget();

        if (chasing instanceof CountermeasureEntity) {
            return;
        }

        Vec3 heading = this.axis();

        if (heading.lengthSqr() < 1.0E-8) {
            return;
        }

        double narrowest = Math.cos(Math.toRadians(guidance.trackAngle()));
        // 目標がどれだけ目立つか。シーカーの種類ごとに見ている物が違う——TargetLock.reachAgainst と同じ
        // 区別。暗い目標ほどデコイが際立つが、下限は設ける。完全なステルスがフレア1発で必中で振り切る
        // 世界にはしない。
        float glare = Math.max(FAINTEST_TARGET, switch (guidance.seeker()) {
            case HEAT -> AircraftEntity.heatVisibility(chasing);
            case RADAR -> AircraftEntity.visibilityFrom(chasing, this.position());
            case LASER, POINT, BEAM -> 1.0F;
        });
        AABB box = this.getBoundingBox().inflate(DECOY_REACH);

        for (CountermeasureEntity decoy : this.level().getEntitiesOfClass(CountermeasureEntity.class, box,
                candidate -> candidate.fools(guidance.seeker()))) {
            Vec3 gap = decoy.middle().subtract(this.position());
            double distance = gap.length();

            // シーカー視野の外にある物は比較の土俵に載らない。
            if (distance < 1.0E-3 || gap.scale(1.0 / distance).dot(heading) < narrowest) {
                continue;
            }

            if (this.random.nextFloat() < guidance.seduction() * decoy.remaining() / glare) {
                this.setTarget(decoy);

                return;
            }
        }
    }

    /**
     * 失探中の1tick分の捜索。見失った相手が視野へ戻れば取り戻し、代わりに別の有効目標が視野に入れば
     * それを取り、どちらも起きないまま {@code reacquire_ticks} が尽きれば——{@link #earlyDetonation} が
     * 自爆させる。
     *
     * <p>TRACK LOST → SEARCH → REACQUIRE。失探を永久にしないのは、それが「振り切られたミサイルは無害」
     * を意味してしまうから。旋回で視野から抜けるのは正しい対抗機動のままだが、抜けた後もミサイルの視野を
     * 横切って戻るのは間違いになる。
     *
     * <p>捜索範囲は意図的に狭い。{@link #SEARCH_REACH} 参照。箱の問い合わせは箱の大きさで払うので、
     * ファイルの {@code lock_range}——km 単位になり得る——をそのまま毎tick歩かせはしない。
     */
    private void searchAgain(Vec3 heading) {
        WeaponDefinition.Guidance guidance = this.getWeapon().guidance().orElse(null);

        if (guidance == null || guidance.reacquireTicks() <= 0) {
            return;
        }

        this.searching++;

        // 撃った機体の照射や指令が無ければ何も見えない弾は、自分で探し直せない。時計だけが進んで自爆する。
        if (guidance.seeker() == WeaponDefinition.Guidance.Seeker.RADAR && guidance.homing().needsLauncher()) {
            return;
        }

        double reach = Math.min(guidance.lockRange(), SEARCH_REACH);
        double narrowest = Math.cos(Math.toRadians(guidance.trackAngle()));
        Vec3 from = this.position();
        AABB box = this.getBoundingBox().inflate(reach);
        Entity best = null;
        double bestAlignment = narrowest;

        for (Entity candidate : this.level().getEntities(this, box, this::couldReacquire)) {
            Vec3 middle = candidate.position().add(0.0, candidate.getBbHeight() * 0.5, 0.0);
            Vec3 gap = middle.subtract(from);
            double distance = gap.length();

            if (distance > reach || distance < 1.0E-3) {
                continue;
            }

            double alignment = gap.scale(1.0 / distance).dot(heading);

            if (alignment < narrowest) {
                continue;
            }

            // 見失った当人が視野内にいるなら、より中央の別人がいてもそちらへ戻る。シーカーが覚えている
            // のはその相手の信号だから。
            if (candidate.getId() == this.lostId) {
                best = candidate;

                break;
            }

            if (alignment > bestAlignment) {
                bestAlignment = alignment;
                best = candidate;
            }
        }

        if (best != null) {
            this.lost = false;
            this.searching = 0;
            this.setTarget(best);
        }
    }

    /**
     * 失探からの捜索が拾ってよい相手。{@link com.ashvehicles.weapon.TargetLock} の couldTarget と同じ
     * 名簿で、デコイだけを除いた物。捜索中のシーカーがフレアを「再取得」するなら、フレア1発が確実に
     * ミサイルを空へ捨てさせることになり、確率で決めている {@link #checkDecoys} の意味が無くなる。
     *
     * <p>撃てる相手の種類を増やす時はここも1行増える。名簿を持つ場所は既に5つあり、これが6つ目。
     */
    private boolean couldReacquire(Entity candidate) {
        Entity vehicle = this.firedFrom();

        // 撃った機体の味方は拾い直さない。シーカーが発射前に味方を掴まないのと同じ線（TargetLock）。
        if (vehicle != null && com.ashvehicles.sensor.Iff.friendly(vehicle, candidate)) {
            return false;
        }

        // 他人のミサイルは有効目標。自分と同じレールから出た物は違う——並走する僚弾を「再取得」した
        // 迎撃弾は、撃たれた理由だった相手を見捨てて味方を食う。
        if (candidate instanceof RocketEntity missile) {
            return missile.isInterceptable() && !missile.wasFiredBy(vehicle);
        }

        if (candidate instanceof VehicleProjectile || candidate instanceof CountermeasureEntity) {
            return false;
        }

        if (vehicle != null && (candidate == vehicle || WeaponMounts.isPartOf(vehicle, candidate))) {
            return false;
        }

        if (!candidate.isAlive() || candidate.isSpectator()) {
            return false;
        }

        if (candidate.getVehicle() instanceof VehicleEntityBase) {
            return false;
        }

        if (candidate instanceof VehicleEntityBase machine) {
            return !machine.isWrecked();
        }

        if (candidate instanceof TargetDroneEntity) {
            return true;
        }

        return candidate instanceof LivingEntity;
    }

    /**
     * この tick にミサイルが向くべき方向。予測点を追うのではなく真の比例航法で求める。実際のシーカーが
     * 打ち消すのは目標への視線の<em>回転</em>であって、その線上の特定の位置ではない。その線がまったく回ら
     * ない針路は、距離や接近速度が何であれ衝突針路だ。だから線を静止させることに成功したミサイルは衝突針路
     * に乗っている。その回転率の {@code nav_gain} 倍を、回っている方向へ回す——それが法則の全部。リード点も
     * 残存時間も無く、目標の進路について予測も仮定もしない。
     *
     * <p>追う相手の無い物——無誘導ロケット、何もロックせず撃たれたミサイル、追っていた相手を見失った物——は
     * 単に針路を保ち、以後ずっと保つ。
     */
    private Vec3 guidedHeading(Vec3 heading) {
        WeaponDefinition.Guidance guidance = this.getWeapon().guidance().orElse(null);

        if (guidance == null) {
            return heading;
        }

        // 据えた点は同期データから読む。マーカーを解決できない側——クライアントは、点が2304ブロックより
        // 遠ければ必ずそうなる——でも、ここから先は両側まったく同じ計算になる。DATA_AIM 参照。
        Vec3 laid = guidance.seeker().laid() ? this.aimPoint() : null;
        Entity chasing = this.lost ? null : this.getTarget();

        // 追う相手が無いので何も追わない。何もロックせずレールを離れたミサイルはシーカーが動いていない
        // ので、自分で目標を探しに行くこともなければ騙される相手にもならない——前方の空中へ投げ込まれた物
        // はただの煙だ。失探した物の探し直しはここではなく searchAgain の仕事で、取り戻した tick には
        // lost が false に戻っているので、この行はまた通らなくなる。
        if (chasing == null && laid == null) {
            return heading;
        }

        // 追っていた物が消えた。撃墜された機体、そして燃え尽きたフレア——奪われたミサイルの信号は本当に
        // そこで消える。どちらも「視野から外れた」のと同じ失探として扱い、捜索と自爆の時計が回り始める。
        //
        // <p>据えた点を持つ弾は別だ。マーカーが片付いても、狙っていた3つの数は変わらない——追っていたのは
        // 元から座標であって、それを運んでいた入れ物ではない。だから飛び続ける。
        if (laid == null && !chasing.isAlive()) {
            this.lose();

            return heading;
        }

        // 撃った機体のレーダーに頼る区間。シーカーが何も見ていないので、デコイにも視野の縁にも掛からない。
        Cue cue = null;

        if (laid == null && guidance.radarDirected() && !this.level().isClientSide) {
            cue = this.directed(guidance, chasing);

            if (cue == DARK) {
                return heading;
            }

            chasing = this.getTarget();

            if (chasing == null) {
                return heading;
            }
        }

        // 掃引と同じ理由で演算範囲の中だけ。フレアを撒くのは機体で、機体は自分の周りを開けているので、
        // 騙される場面は必ずこの内側にある。据えた点を追う弾は何にも騙されない（{@code fooledBy} は
        // LASER・POINT・BEAM に常に false を返す）ので、そもそも問う必要が無い。
        if (laid == null && cue == null && !this.level().isClientSide && this.isSimulated()) {
            this.checkDecoys(guidance);

            // 上の行でデコイに奪われた可能性がある。その場合は今それを追っている。
            chasing = this.getTarget();

            if (chasing == null || !chasing.isAlive()) {
                return heading;
            }
        }

        // 視線そのもの。目標の足元ではなく中心へ、そして予測点ではなく直線で——比例航法に予測点の出番は
        // 無い。
        Vec3 middle = laid != null ? laid
                : cue != null ? cue.at()
                : chasing.position().add(0.0, chasing.getBbHeight() * 0.5, 0.0);
        Vec3 los = middle.subtract(this.position());
        double range = los.length();

        if (range < 1.0E-3) {
            return heading;
        }

        Vec3 losDirection = los.scale(1.0 / range);

        // 前方に見えなくなった物は永久に失われる。後ろを見られるシーカーはミサイルを振り切れない物にして
        // しまい、それは意図ではない。判定は視線そのものに対して行う。実際のジンバルが制限されるのはそこ
        // だから——シーカー視野の十分内側にあるリード点も、それを作った目標が視野の縁からはみ出していれば
        // 役に立たない。
        double off = Math.toDegrees(Math.acos(Mth.clamp(losDirection.dot(heading), -1.0, 1.0)));

        // 据えた点は「見失う」対象ではない。座標は視野から出て行かないし、失探させたところで捜索する物も
        // 無い。弾道弾は真上へ上がってから倒し込むので、上昇中の視線角は平気で90度を超える——ここで捨てて
        // いたら、上がりきった瞬間に誘導を失って落ちるだけの物になる。諦めるかどうかは follow の管轄だ。
        if (this.climbTicks > 0 && !this.turnedOver) {
            if (this.age <= this.climbTicks) {
                return heading;
            }

            if (off > guidance.trackAngle() * 0.5) {
                Vec3 axis = heading.cross(losDirection);

                // 真後ろはどちらへ倒れても同じ。
                return rotateAbout(heading, axis.lengthSqr() < 1.0E-8 ? new Vec3(1.0, 0.0, 0.0) : axis.normalize(),
                        Math.toRadians(Math.min(off, VERTICAL_TURNOVER)));
            }

            this.turnedOver = true;
        }

        if (laid == null && cue == null && off > guidance.trackAngle()) {
            this.lose();

            return heading;
        }

        // 自前のレーダーで追っている弾は、地面を背にして真横へ逃げる相手をノッチで見失う。少しの間は記憶で
        // 追うが、抜けなければ失探。セミアクティブ弾は撃った機体のレーダーが同じ理由で照らせなくなる方で外れる。
        if (laid == null && cue == null && this.isSeeking() && this.level() instanceof ServerLevel server) {
            if (RadarPhysics.notched(server, this.position(), chasing)) {
                if (++this.notchTicks > NOTCH_TICKS) {
                    this.lose();

                    return heading;
                }
            } else {
                this.notchTicks = 0;
            }
        }

        // 人が据えた点を追う弾は見越さない。その点そのものへ機首を向ける。
        //
        // <p>比例航法は<em>動く物に当てる</em>ための式で、視線の回転率を打ち消すことで衝突針路を作る。追って
        // いるのが人の据えた一点では、打ち消すべき回転が最初からほとんど無い——点は動かないので、式に渡る
        // 回転率は自分の速度の横成分を距離で割った値でしかなく、遠いほど小さくなる。3750ブロック先の点に
        // 対しては、要求される旋回が実際に持っている舵の1%にもならなかった。
        //
        // <p><b>これは BEAM だけの話ではない。</b>{@code laid()} の3つ——光点も、座標も、照準線上の点も——は
        // どれも速度を持たない点であり、同じ式に同じ答えを出させる。以前ここが BEAM しか見ていなかったので、
        // レーザー爆弾と弾道弾は遠距離で事実上無誘導だった。1500ブロック先を指したGBU-12 は、機首が20度
        // 外れていても毎tick 0.2度ほどしか寄せられない——舵は2.2度切れるのに、その1割も使わない。投下時の
        // 針路のまま飛ぶので、パイロットからは「横へ飛んでいく」ように見える。近距離では効いていたのは、
        // 同じ式が距離に反比例して強くなるからにすぎない。
        //
        // <p>だからこれらは追尾ではなく追従で飛ぶ。据えられた物へ機首を向け、舵の許す速さでそこへ寄せる。
        // 実物のレーザー誘導爆弾がしているのもこれで、射手が照準を振った分だけ弾が付いてくるという操作感も、
        // 見越しではなくこちらから出る。
        //
        // <p><b>ただし据えた先が動く物なら見越す。</b>ポッドが実体を指した指示（{@code AircraftEntity#designate}）
        // では、追う相手はマーカーではなく走っている車両そのものであり、そちらは本物の速度を持っている。真っ直ぐ
        // 相手へ向け続ける弾はその分だけ後ろへ流れるので、動いている分を先回りした点へ向ける。止まっている物と
        // マーカーでは速度が0なので、この式はそのまま元の追従に戻る——場合分けを増やさずに両方が正しくなる。
        //
        // <p>そして座標へ飛ぶ弾（POINT）は、視線ではなく<em>弾道</em>を飛ぶ。{@link #ballistic} 参照。
        if (guidance.seeker().laid()) {
            if (guidance.seeker() == WeaponDefinition.Guidance.Seeker.POINT) {
                // 弾道弾は真上へ上がってから倒し込む。BOOST_TICKS 参照。
                if (this.age < BOOST_TICKS) {
                    return heading;
                }

                // 狙うのは指示点そのものではなく、その散布高度の一点。信管がそこで切れるので
                // （{@link #burstOverPoint}）、弾がその点を通れば子弾はちょうど目標の真上で撒かれる。
                // 指示点そのものを狙わせると、55度で降りてくる弾は散布高度に達した時点で
                // {@code proximity ÷ tan55} だけ手前におり、絨毯が丸ごと手前へずれる。
                Vec3 burst = middle.add(0.0, guidance.proximity(), 0.0);

                return this.follow(heading, this.ballistic(burst), guidance, false, POINT_GAIN);
            }

            return this.follow(heading, this.leadTo(middle, chasing, range), guidance, true, BEAM_GAIN);
        }

        // 視線が回転する速さをベクトルで。向きが回転軸、長さが回転率そのもの（1tickあたりラジアン）。
        // (視線 × 相対速度) / |視線|^2 がその閉じた形——回転する位置ベクトルの角速度の標準的な恒等式——で、
        // 前 tick の記憶を必要としない。目標の運動について一度に1つの値しか渡されないクライアントでは
        // それが効く。
        Vec3 relativeVelocity = (cue != null ? cue.velocity() : velocityOf(chasing))
                .subtract(this.getDeltaMovement());
        Vec3 losRate = los.cross(relativeVelocity).scale(1.0 / (range * range));
        double rate = losRate.length();

        if (rate < 1.0E-9) {
            // 打ち消すべき回転が無い。既に一定方位の正面にいる＝そのままで衝突針路であり、何もする必要が
            // 無い。
            return heading;
        }

        // 至近距離では、この式が要求する回転率がファイルの許容値を遥かに超え得る。他の場所では特異点らしい
        // 特異点を持たない同じ閉形式が、距離0では特異点を持つ——そしてミサイルは設計上そこへ向かっている。
        // 従来通り turn_rate で頭打ちにする。実際のシーカーの操舵権限が尽きるのもそこなので、終末の数秒は
        // 「この式が要求し、現実には誰も作れない値」ではなく「ミサイルに残っている分」を引き出すことになる。
        double commanded = Math.min(guidance.navGain() * rate, Math.toRadians(guidance.turnRate()));

        return rotateAbout(heading, losRate.scale(1.0 / rate), commanded);
    }

    /**
     * 信管が作動した。爆風の前に、弾頭を追っていた相手へ渡す。
     *
     * <p><b>これが無いと兵装ファイルの {@code damage} が誘導弾では一度も使われない。</b> 近接信管を持つ
     * ミサイルは相手に触れる前に炸裂する——それが近接信管だ——ので、{@code onHitEntity} の直撃経路には
     * 一度も入らない。残るのはバニラの爆発だけで、あれは炸薬の大きさしか見ない。200点の弾頭を積んだ
     * ミサイルが、爆風の10点だけを置いて消えていたのはそれが理由。
     *
     * <p>渡す量は外した距離で減る。破片は球状に広がるので、機体を貫く距離を通ったミサイルは弾頭全部を、
     * 信管の効く縁をかすめたミサイルは何も渡さない——縁の側にも爆風はあり、そちらは従来通り届く。
     */
    @Override
    protected void detonate(Vec3 where) {
        Entity chasing = this.getTarget();
        WeaponDefinition.Guidance guidance = this.getWeapon().guidance().orElse(null);
        float dealt = 0.0F;
        // 撃破の判定は炸裂を挟んで測る。HitReportPayload.isDown 参照。
        boolean standing = false;
        // 破片が最初に叩く板を抜けたか。Penetration 参照。
        boolean held = false;

        if (guidance != null && chasing != null && chasing.isAlive()) {
            standing = !HitReportPayload.isDown(chasing);
            held = !Penetration.pierces(this.getRound(), plateFacing(chasing, where));
            dealt = this.warhead(chasing, where, guidance.proximity(), held);

            if (!held && dealt > 0.0F
                    && (chasing instanceof VehiclePart hull ? hull.getParent() : chasing)
                            instanceof GroundVehicleEntity ground) {
                ground.damageModules(null, where, this.getDeltaMovement(), this.damageSource(), dealt);
            }
        }

        // 報告に載せる進行方向と撃った者は、自分が消える前に控える。
        Entity shooter = this.getOwner();
        Vec3 travel = this.getDeltaMovement();

        // 爆風が弾頭を受けた相手に重ねて効かないように。VehicleProjectile.blastMachines 参照。
        this.noteWarhead(chasing, dealt);
        this.scatter(where);
        super.detonate(where);

        // 直撃と同じく撃った者だけに伝える。近接信管で終わった弾は目標に触れていないので、これが無いと
        // 命中は画面上のどこにも現れない。
        //
        // 爆風の後に報告する。弾頭の破片で倒れなかった目標を爆風が倒すことがあり、炸裂の前に読んだ答えは
        // その撃破を「命中」としか読み上げない。
        if (dealt > 0.0F && chasing != null) {
            HitReportPayload.report(shooter, chasing, where, travel, dealt, false, held,
                    standing && HitReportPayload.isDown(chasing));
        }
    }

    /**
     * 散弾筒の近接信管。真下の地面が開傘高度まで近付いていれば、今いる高さ。まだなら null。
     *
     * <p>投下されるだけのクラスター爆弾に要る。誘導弾の信管は目標との距離で切れるが（{@link #earlyDetonation}
     * の残り）、目標を持たない爆弾にはその距離が無い。触れてから開けば子弾は撒く高さを失い、202発だろうと
     * 全部が同じ穴に落ちる——それは大きな爆弾1発であって、クラスター弾ではない。
     *
     * <p>訊くのは真下だけで、進む先ではない。実物の信管が見ているのがそれだからで、急角度で落ちてくる爆弾に
     * とっては同じことでもある。地面を持たない側——まだ生成されていない chunk の上——では答えが出ないので開かず、
     * そのまま落ちて着弾で開く。{@link #groundBelow} 参照。
     *
     * <p><b>これは世界に問い合わせるので、演算されている場所でしか働かない。</b>信管の残り半分——追っている
     * 相手までの距離を測る方——が門の外側に置いてあるのとは逆だ（{@code simulated()} 参照）。あちらは何にも
     * 問い合わせないから外に置けるのであって、地面の高さを訊く物を同じ場所に置けば、誰も開けていない空を
     * 落ちていく爆弾が毎tick自分の下の chunk を探すことになる。実際には失う物が無い：投下した本人が近くに
     * いる以上、爆弾は落ちる間ずっと門の内側にいる。
     */
    @Nullable
    private Vec3 dispenserHeight() {
        WeaponDefinition.Cluster cluster = this.getWeapon().cluster().orElse(null);

        if (cluster == null || cluster.open() <= 0.0F || !this.isSimulated()) {
            return null;
        }

        return this.groundBelow(cluster.open()) == null ? null : this.position();
    }

    /**
     * クラスター弾頭を開く。炸裂点から子弾を撒く。
     *
     * <p>撒くだけで、ここは何も壊さない。破壊は子弾が地面に着いた時に、子弾自身のファイルが書いている規模で
     * 起こる。だから親の {@code explosion} は開傘の合図であるべきで、0でも構わない——弾頭の重さは数×規模の
     * 方に入っている。{@link WeaponDefinition.Cluster} 参照。
     *
     * <p><b>子弾は普通の弾だ。</b>誘導を持たないので落ちるに任せ、触れた物で炸裂し、着弾は他の弾とまったく
     * 同じ経路を通る。撃った者も撃った機体も親から受け継ぐので、当てた責任の行き先も変わらない。
     *
     * <p>撒く速度は3つの合成だ。親の速度の一部（{@code inherit}）で前方向の勢いを残し、横向きのばらつき
     * （{@code spread}）で撒布界を作り、鉛直成分は与えない——落下は重力の仕事であって、撒く側の仕事ではない。
     * 横のばらつきの形（正規分布・円・輪）と前後への伸び（{@code stretch}）は {@link WeaponDefinition.Cluster#scatter}。
     */
    private void scatter(Vec3 where) {
        WeaponDefinition.Cluster cluster = this.getWeapon().cluster().orElse(null);

        if (cluster == null || !(this.level() instanceof ServerLevel level)) {
            return;
        }

        Entity vehicle = this.firedFrom();
        Vec3 inherited = this.getDeltaMovement().scale(cluster.inherit());
        Vec3 flat = new Vec3(this.getDeltaMovement().x, 0.0, this.getDeltaMovement().z);
        Vec3 along = flat.lengthSqr() < 1.0E-8 ? Vec3.ZERO : flat.normalize();

        for (int i = 0; i < cluster.count(); i++) {
            RocketEntity bomblet = new RocketEntity(ModEntities.ROCKET.get(), level);

            bomblet.setup(cluster.submunition(), vehicle == null ? this : vehicle, this.getOwner());
            bomblet.setPos(where);
            bomblet.launch(inherited.add(cluster.scatter(this.random, along)));

            level.addFreshEntity(bomblet);
        }
    }

    /**
     * 弾頭1発分を、外した距離で目減りさせて相手へ。渡した量を返す——報告は爆風の後に出すので、
     * ここでは数えるだけだ。{@link #detonate} 参照。
     *
     * @param held 破片が最初に叩く板を抜けなかったか。そうなら直撃と同じく半分。{@link #plateFacing} 参照
     */
    private float warhead(Entity target, Vec3 where, float reach, boolean held) {
        float share = fragments(where.distanceTo(middleOf(target)), reach);
        float damage = this.getRound().damage() * share * (held ? Penetration.HELD : 1.0F);

        if (damage <= 0.0F) {
            return 0.0F;
        }

        target.hurt(this.damageSource(), damage);

        return damage;
    }

    /** 相手の真ん中。弾頭の外し方はここから測る。 */
    private static Vec3 middleOf(Entity target) {
        return target.position().add(0.0, target.getBbHeight() * 0.5, 0.0);
    }

    /**
     * 触れずに炸裂した弾頭の破片が叩く板の厚さ（mm）。相手が機体でなければ 0。
     *
     * <p>近接信管の弾には「入った面」が無いので、炸裂点から相手の真ん中へ線を引いて最初に入る箱の面を
     * 答えにする（{@code VehicleEntityBase.plateToward}）。これが無いと、装甲を書いた車両に対して
     * 近接信管の弾だけが常に全部を渡し、触発の弾だけが止められる。
     */
    private static float plateFacing(Entity target, Vec3 where) {
        Entity hull = target instanceof VehiclePart part ? part.getParent() : target;

        return hull instanceof VehicleEntityBase machine ? machine.plateToward(where, middleOf(target)) : 0.0F;
    }

    /**
     * その外し方で弾頭のどれだけが届くか。0から1まで。
     *
     * <p>信管の効く距離の内側でも、近ければ近いほど多く届く。ただし「ほぼ触れている」範囲では全部届く
     * ——実際の弾頭も、機体の直近で炸裂すればその機体を貫く破片を出すだけの密度を持っている。
     */
    private static float fragments(double miss, float reach) {
        if (reach <= 0.0F) {
            return 1.0F;
        }

        double contact = Math.min(CONTACT, reach * CONTACT_SHARE);

        if (miss <= contact) {
            return 1.0F;
        }

        return (float) Mth.clamp(1.0 - (miss - contact) / (reach - contact), 0.0, 1.0);
    }

    /** {@code vector} を {@code axis} 回りに {@code radians} だけ回す。軸は単位ベクトル前提。 */
    /**
     * 機首を、狙っている方向へ舵の許す分だけ寄せる。見越しは無い。
     *
     * <p>{@link #guidedHeading} の比例航法と対になる、単純な追従。ただし<em>単純に舵一杯</em>ではない。
     * 命じる旋回は残差に比例させ（{@link #BEAM_GAIN}）、そのうえで実際の旋回速度を1次遅れで追わせる
     * （{@link #BEAM_SMOOTH}）。理由は2つとも同じで、角の立った軌跡を出さないためだ:
     *
     * <ul>
     * <li><b>比例</b>——残差が小さいときまで舵一杯を切れば、線に乗った瞬間に行き過ぎる。残差に比例させれば
     *     指数的に寄って、乗ったところで止まる。</li>
     * <li><b>1次遅れ</b>——舵は瞬時に効かない。命令が跳ねてもフィンの効きは数tickかけて立ち上がるので、
     *     照準を急に振っても軌跡は折れずに曲がる。</li>
     * </ul>
     *
     * <p>上限は {@code turn_rate} のまま。だから照準を速く振れば弾は遅れて付いてくるし、振り切れば置いて
     * いかれる。
     *
     * <p><b>後ろにある点は追わない。</b>照準が別の兵装へ移れば点は更新されなくなり、弾はやがてその点を追い
     * 越す。そこで振り返らせると、弾は点の周りを永遠に回る——空に輪を描く。追い越したらそのまま飛ばす方が、
     * 誘導を手放された弾のすることとして正しい。
     */
    /**
     * 据えた目標へ機首を向ける方向。止まっている物へは真っ直ぐ、動いている物へは動く分だけ先へ。
     *
     * <p>{@link #follow} に渡す狙い先を作る。追従は見越しを持たない法則なので、走っている車両へ真っ直ぐ向け
     * 続ける弾は常に相手の後ろを追うことになる——当たりはするが、当たるのは弾が追い付けるだけ遅い相手に限られる。
     * 相手が動く分だけ先の点を作って追従に渡せば、追従はその点へ向かい、結果として交差する針路になる。
     *
     * <p>到達時間は自分の速さと距離から1度だけ求める。反復して精度を上げることはしない。動く目標との速度差は
     * この兵器では大きく——爆弾でも車両の10倍以上ある——1回の見積もりで残る誤差は終末で追従自身が詰める。
     *
     * <p>マーカーを追っている弾はここを素通りする。据えられた点の速度は0だからだ（{@code hold} は位置を
     * 置き直すだけで速度を持たせない）ので、返る方向は相手そのものへの視線に一致する。
     */
    private Vec3 leadTo(Vec3 middle, @Nullable Entity chasing, double range) {
        Vec3 straight = middle.subtract(this.position());
        // 追う相手を解決できない側では見越せない。据えた点しか無いということは動く物ではないということ
        // なので、見越す物がそもそも無い。DATA_AIM 参照。
        Vec3 drift = chasing == null ? Vec3.ZERO : velocityOf(chasing);
        double speed = this.getDeltaMovement().length();

        if (drift.lengthSqr() < 1.0E-8 || speed < 1.0E-6) {
            return straight.normalize();
        }

        Vec3 lead = straight.add(drift.scale(range / speed));

        return lead.lengthSqr() < 1.0E-8 ? straight.normalize() : lead.normalize();
    }

    /**
     * 弾道弾がこの tick に向くべき方向。狙い先への視線ではなく、<em>弾道そのもの</em>の接線。
     *
     * <p>これが弾道弾を弾道弾にしている。真っ直ぐ狙い先へ機首を向ける弾は、真上へ上がった直後に倒し込んで
     * あとは60km を水平に飛ぶ——弾道弾ではなく、非常に速い矢だ。だからここが決めるのは方位ではなく
     * <b>経路角</b>——水平から測った上下の角度——であり、方位は常に指示点への真っ直ぐな向きになる。
     *
     * <p><b>基準になる高度が1本ある。</b> 残りの水平距離 {@code g} に対して
     * {@code href = APEX × (1 - e^(-g·tanθ / APEX))}。遠いところでは {@link #APEX_HEIGHT} で平ら、
     * 目標に近づくにつれ傾き {@code tanθ} の直線に漸近する——つまり<em>上がって、渡って、
     * {@link #DIVE_ANGLE} で降りる</em>1本の滑らかな曲線で、繋ぎ目も場合分けも無い。経路角はその微分
     * {@code -atan(tanθ · e^(-g·tanθ / APEX))} をそのまま取る。
     *
     * <p>命令はその接線に、基準高度からのずれを直す分を足したもの。低ければ登り、高ければ余分に降りる。
     * 発射直後は基準高度より遥かに下にいるので {@link #PROFILE_TRIM} が丸ごと効いて、垂直に出た弾が
     * 登りながら方位を作る。
     *
     * <p><b>状態を持たない。</b> 「今どの段階か」は残り距離と高度から毎tick引き直すので、撃ち直しも再
     * ロードもワールドの再起動も跨げるし、サーバーとクライアントが別の tick で計算しても同じ答えになる。
     * 弾道弾は両側で同時に飛ぶ（{@link #DATA_AIM} 参照）ので、そこが一致しないと弾は跳ねる。
     */
    private Vec3 ballistic(Vec3 aim) {
        Vec3 relative = aim.subtract(this.position());
        Vec3 flat = new Vec3(relative.x, 0.0, relative.z);
        double ground = flat.length();

        // 指示点が真下。方位が決まらないし、弾道の残りは落ちることだけだ。
        if (ground < 1.0E-3) {
            return new Vec3(0.0, -1.0, 0.0);
        }

        double slope = Math.tan(Math.toRadians(DIVE_ANGLE));
        double fade = Math.exp(-ground * slope / APEX_HEIGHT);
        double reference = APEX_HEIGHT * (1.0 - fade);
        double trim = Math.toRadians(PROFILE_TRIM)
                * Mth.clamp((reference - (this.getY() - aim.y)) / PROFILE_SPAN, -1.0, 1.0);

        // 真上・真下は方位を失う。88度あれば垂直に見えるし、方位は残る。
        double path = Mth.clamp(-Math.atan(slope * fade) + trim,
                -Math.toRadians(88.0), Math.toRadians(88.0));
        Vec3 bearing = flat.scale(1.0 / ground);
        double level = Math.cos(path);

        return new Vec3(bearing.x * level, Math.sin(path), bearing.z * level).normalize();
    }

    /**
     * @param mayAbandon 狙い先が後ろへ回り込んだら誘導を捨ててよいか。座標へ飛ぶ弾では false——真上へ
     *                   上がる弾は上昇中に必ず大角度を通るし、座標は逃げないので捨てる理由が無い
     * @param gain 残差のどれだけを1tickで詰めに行くか。{@link #BEAM_GAIN} と {@link #POINT_GAIN} 参照
     */
    private Vec3 follow(Vec3 heading, Vec3 wanted, WeaponDefinition.Guidance guidance,
            boolean mayAbandon, double gain) {
        double away = Math.acos(Mth.clamp(heading.dot(wanted), -1.0, 1.0));

        if (mayAbandon && away > BEAM_ABANDON) {
            this.beamRate = 0.0;

            return heading;
        }

        Vec3 axis = heading.cross(wanted);

        // ちょうど正面か正反対。回す軸が決まらないので、この tick は舵を戻すだけにする。
        if (away < 1.0E-6 || axis.lengthSqr() < 1.0E-12) {
            this.beamRate *= 1.0 - BEAM_SMOOTH;

            return heading;
        }

        double demand = Math.min(away * gain, Math.toRadians(guidance.turnRate()));

        this.beamRate += (demand - this.beamRate) * BEAM_SMOOTH;

        return this.beamRate < 1.0E-7 ? heading
                : rotateAbout(heading, axis.normalize(), Math.min(this.beamRate, away));
    }

    private static Vec3 rotateAbout(Vec3 vector, Vec3 axis, double radians) {
        double cos = Math.cos(radians);
        double sin = Math.sin(radians);

        return vector.scale(cos)
                .add(axis.cross(vector).scale(sin))
                .add(axis.scale(axis.dot(vector) * (1.0 - cos)))
                .normalize();
    }

    /**
     * 目標を諦める——サーバー側で。それを決めてよいのはサーバーだけ。
     *
     * <p>クライアントがシーカー視野の縁に達する瞬間はサーバーとわずかにずれる。自分の針路と、1パケット古い
     * 数値で計算しているからだ。それに基づいて行動させると、サーバーがまだ誘導しているミサイルの操舵を
     * 止めてしまい、両者は差が「一跳びで直せる」ほど開くまで離れていく。だからクライアントはここで告げられ
     * た通りにしか従わない。サーバーが目標を消し、その消去は次のパケットで届く。
     */
    private void lose() {
        if (this.level().isClientSide) {
            return;
        }

        // 誰を見失ったかを覚えてから手放す。捜索はその相手を優先して取り戻しに行く。searchAgain 参照。
        Entity was = this.getTarget();

        this.lost = true;
        this.lostId = was == null ? -1 : was.getId();
        this.searching = 0;
        this.setTarget(null);
    }

    /**
     * ミサイルが関心を持っている相手の実際の速度（1tickあたりブロック）。
     *
     * <p>意図的に deltaMovement を使わない。操縦者が乗っている機体はサーバーがまったく動かしていない——
     * 位置はパケットで届き、tick の間に適用される——ので、サーバー自身の tick の中から測れば「動いていない」
     * ことになり、サーバーはそこに意図的にゼロを保持している。真値を持っているのは飛ばしているクライアント
     * だ。deltaMovement を読めば両側は同じミサイルを別の数値で誘導する。クライアントは目標をリードし、
     * サーバーは追いかけ、描かれる物は位置パケットが届くたび2つの経路の間で引きずられる。
     * {@link VehicleEntityBase#getVelocity()} は両側で同じ値になる。
     */
    private static Vec3 velocityOf(Entity entity) {
        return entity instanceof VehicleEntityBase vehicle ? vehicle.getVelocity() : entity.getDeltaMovement();
    }

    /**
     * ミサイルは追っている相手に触れる必要が無い。これ以上近づけないところまで近づいた時点で炸裂する。
     *
     * <p>肝心なのは、判定をミサイルの到達点ではなくこの tick の飛行区間全体に対して行うこと。この種の物は
     * 1tickで30ブロック進むので、目標を綺麗に貫通したミサイルは何かが見る頃には100ブロック先におり、区間の
     * 端だけを測る信管は一度も作動しない。線分上の最近接点で測れば、tick のどこで通過したかに関わらず捉え
     * られる。
     */
    @Override
    @Nullable
    protected Vec3 earlyDetonation() {
        Vec3 opened = this.dispenserHeight();

        if (opened != null) {
            return opened;
        }

        WeaponDefinition.Guidance guidance = this.getWeapon().guidance().orElse(null);

        if (guidance == null) {
            return null;
        }

        Vec3 overhead = this.burstOverPoint(guidance);

        if (overhead != null) {
            return overhead;
        }

        // 捜索が空振りのまま尽きた。振り切られたミサイルの終わり方は「どこか遠くの地面に落ちる」ではなく
        // 自爆で、それは律儀に近接信管の経路を通る——弾頭は目標がいないので渡らず、爆発だけが空に置かれる。
        if (this.lost && guidance.reacquireTicks() > 0 && this.searching > guidance.reacquireTicks()) {
            return this.position();
        }

        // 信管はまだ寝ている。発射直後のミサイルはレールの横の自機や隣を飛ぶ僚機の鼻先を必ず通るので、
        // その数tickは目標の横を通ろうと炸裂しない。直撃は別——触れた物には触れた時に当たる。
        if (this.age < guidance.armTicks()) {
            return null;
        }

        Entity chasing = this.getTarget();

        if (chasing == null || !chasing.isAlive()) {
            return null;
        }

        // この tick の終わりに目標がいる位置。相手も動いているので。
        Vec3 middle = chasing.position().add(velocityOf(chasing))
                .add(0.0, chasing.getBbHeight() * 0.5, 0.0);
        Vec3 from = this.position();
        Vec3 to = from.add(this.getDeltaMovement());
        Vec3 nearest = nearestPointOn(from, to, middle);

        return nearest.distanceTo(middle) <= guidance.proximity() ? nearest : null;
    }

    /**
     * 弾道弾の信管。指示点からの<em>高さ</em>が {@code proximity} を下向きに切った点。切っていなければ null。
     *
     * <p><b>斜距離ではなく高度で測る。</b> 近接信管は「相手にこれ以上近づけない」を測る物で、動く相手には
     * それが正しい。据えた座標は動かないので、同じ半径の球は<em>降りてくる角度しだいで開く場所が変わる</em>
     * 物にしかならない——55度で入れば目標の 26ブロック手前、20度なら 42ブロック手前だ。散布高度を書いた
     * ファイルが、書いた通りの高さで開かない。高さで測れば開く点は毎回同じで、しかも {@code ballistic} が
     * その一点を狙っているので、子弾はちょうど目標の真上から撒かれる。
     *
     * <p><b>マーカーではなく同期された座標を読む。</b> 光点は誰も保持しなければ数秒で消えるし、届く距離も
     * 2304ブロックまでしかない。60km 先で開く信管がそれに依存していてはいけない。{@link #DATA_AIM} 参照。
     *
     * <p>下向きに切った時だけ。上っていく弾は——発射機が指示点より低ければ発射直後がそうだ——同じ高さを
     * 必ず1度通るので、向きを見なければレールを離れた所で開く。
     */
    @Nullable
    private Vec3 burstOverPoint(WeaponDefinition.Guidance guidance) {
        if (guidance.seeker() != WeaponDefinition.Guidance.Seeker.POINT
                || guidance.proximity() <= 0.0F
                || this.age < guidance.armTicks()) {
            return null;
        }

        Vec3 aim = this.aimPoint();

        if (aim == null) {
            return null;
        }

        Vec3 step = this.getDeltaMovement();
        double from = this.getY() - aim.y;
        double to = from + step.y;

        if (step.y >= 0.0 || from <= guidance.proximity() || to > guidance.proximity()) {
            return null;
        }

        return this.position().add(step.scale((from - guidance.proximity()) / (from - to)));
    }

    /** 線分 {@code from}〜{@code to} 上で {@code target} に最も近い点。 */
    private static Vec3 nearestPointOn(Vec3 from, Vec3 to, Vec3 target) {
        Vec3 along = to.subtract(from);
        double lengthSqr = along.lengthSqr();

        if (lengthSqr < 1.0E-8) {
            return from;
        }

        double t = Mth.clamp(target.subtract(from).dot(along) / lengthSqr, 0.0, 1.0);

        return from.add(along.scale(t));
    }

    /**
     * 迎撃の対象になり得るか。飛行中の誘導ミサイルだけ。
     *
     * <p>ミサイルだけなのは名簿の各所（{@link com.ashvehicles.weapon.TargetLock} など）がシーカーに
     * 見せる物を選ぶ問いだから。機関砲の1発や無誘導ロケットの雨をロック候補に載せれば、スコープは
     * 撃ち合いの間じゅう弾で埋まり、本当の脅威——こちらへ向かって曲がってくる1本——がその中に紛れる。
     */
    public boolean isInterceptable() {
        return this.isAlive() && this.getWeapon().type() == WeaponDefinition.Type.MISSILE;
    }

    /**
     * 機関砲の弾で撃ち落とせる。弾の掃引（{@code ProjectileUtil.getEntityHitResult}）が拾うかどうかは
     * {@code Projectile.canHitEntity} がこれを訊いて決める。親の {@link #isPickable} は false のままなので、
     * 照準の十字線やプレイヤーの手には掛からない。迎撃の対象と同じ問いにしてあるので、無誘導ロケットは
     * 撃っても素通りする。
     */
    @Override
    public boolean canBeHitByProjectile() {
        return this.isInterceptable();
    }

    /**
     * 撃たれたミサイルはそこで終わる。骨組みとモーターと弾頭を薄皮で包んだ物に、破片を受けて飛び続ける
     * 余地は無い。
     *
     * <p>届く経路は2つ。迎撃弾の弾頭渡し（{@link #warhead}——近接信管はここへ来る）と、至近で起きた爆発の
     * 爆風。どちらも量は見ない。1点でも届けば炸裂して落ちる。
     */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        Boolean dud = this.hurtWhileDud(amount);

        if (dud != null) {
            return dud;
        }

        if (this.level().isClientSide || this.isRemoved()) {
            return true;
        }

        if (this.isInvulnerableTo(source) || amount <= 0.0F) {
            return false;
        }

        this.markHurt();
        this.burst(this.position().add(0.0, this.getBbHeight() * 0.5, 0.0), null);

        return true;
    }

    /** 寿命を迎えたロケットは静かに消えるのではなく炸裂する。 */
    @Override
    protected void expire() {
        if (this.getRound().explosion() > 0.0F && !this.level().isClientSide) {
            this.burst(this.position(), null);
        } else {
            this.discard();
        }
    }

    /**
     * コントローラーは無し。ミサイルに再生するアニメーションは無い。ジオメトリファイルから描かれ、
     * レンダラーが飛行経路に沿うよう回すだけで、自分で動く部分は何も無い。
     */
    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.animatableCache;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.entityData.set(DATA_TARGET, tag.contains("Target") ? tag.getInt("Target") : -1);
        this.lost = tag.getBoolean("Lost");
        this.lostId = tag.contains("LostId") ? tag.getInt("LostId") : -1;
        this.searching = tag.getInt("Searching");
        this.axis = tag.contains("Axis")
                ? new Vec3(tag.getDouble("AxisX"), tag.getDouble("AxisY"), tag.getDouble("AxisZ"))
                : Vec3.ZERO;
        this.dropTicks = tag.getInt("DropTicks");
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt("DropTicks", this.dropTicks);
        tag.putInt("Target", this.entityData.get(DATA_TARGET));
        tag.putBoolean("Lost", this.lost);
        tag.putInt("LostId", this.lostId);
        tag.putInt("Searching", this.searching);
        // 保存するのは、速度がこれの安全な代用にならないから。翼から落ちて離れている最中に保存された物
        // は、地面を向いた状態で戻ってくる。
        tag.putBoolean("Axis", true);
        tag.putDouble("AxisX", this.axis.x);
        tag.putDouble("AxisY", this.axis.y);
        tag.putDouble("AxisZ", this.axis.z);
    }
}
