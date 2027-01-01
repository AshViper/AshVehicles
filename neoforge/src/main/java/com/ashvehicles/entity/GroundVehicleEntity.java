package com.ashvehicles.entity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import javax.annotation.Nullable;

import com.ashvehicles.match.Deathmatch;
import com.ashvehicles.weapon.ModuleHit;
import com.ashvehicles.data.Definitions;
import com.ashvehicles.vehicle.CarrierLayout;
import com.ashvehicles.vehicle.VehicleShape;
import com.ashvehicles.vehicle.Attitude;
import com.ashvehicles.item.WeaponItem;
import com.ashvehicles.item.AmmunitionItem;
import com.ashvehicles.item.FuelItem;
import com.ashvehicles.item.GroundVehicleItem;
import com.ashvehicles.item.WrenchItem;
import com.ashvehicles.vehicle.GroundVehicleDefinition;
import com.ashvehicles.vehicle.Ride;
import com.ashvehicles.vehicle.Tumble;
import com.ashvehicles.vehicle.VehicleChassis;
import com.ashvehicles.weapon.BuiltInGun;
import com.ashvehicles.weapon.Magazine;
import com.ashvehicles.weapon.TargetLock;
import com.ashvehicles.weapon.TurretLauncher;
import com.ashvehicles.weapon.TurretStations;
import com.ashvehicles.weapon.WeaponDefinition;
import com.ashvehicles.weapon.WeaponMounts;

import com.ashvehicles.particle.TintedParticleOption;
import com.ashvehicles.registry.ModParticles;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.FluidTags;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.VehicleEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import org.joml.Quaternionf;
import org.joml.Vector3f;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.util.GeckoLibUtil;

/**
 * MOD 内の全地上車両に共通する挙動。単純な駆動系、乗っている地面に沿って寝る車体、その両方と独立に照準
 * される砲塔、そして戦車を炎上させるダメージ処理。
 *
 * <p><b>移動処理が走る場所。</b>航空機やバニラのボートと同じく、車両は「操作している側」がシミュレートする。
 * プレイヤーが座っている間は運転クライアント、それ以外はサーバー。判定は {@link #isControlledByLocalInstance()}。
 * 位置・ヨー・ピッチはバニラの ServerboundMoveVehiclePacket でサーバーへ届く。車体のロール、速度、砲塔の指向
 * にはバニラの対応物が無いのでクライアントが
 * {@link com.ashvehicles.network.GroundVehicleInputPayload} で送り、サーバーが同期データへ複製して他全員へ渡す。
 *
 * <p><b>航空機との違い。</b>航空機は自分で姿勢を決め、世界に口出しの余地は無い。戦車は逆で、運転手が決めるのは
 * 進行方向だけ、車体のピッチとロールは毎tick履帯の下の地面から読み取る。つまりここでの姿勢は積分ではなく
 * 組み立てだ——運転手が操る方位＋地形が決める2角——だから累積回転のドリフトも正規化も存在しない。
 *
 * <p>砲塔だけはその全てに逆らって照準される。車体座標系で保持し、車体が回った分だけ巻き戻すので、目標に
 * 据えた砲塔は車体が下で溝を越えても据わったまま。それがスタビライザーの仕事であり、戦車と自走砲の違いだ。
 */
public class GroundVehicleEntity extends VehicleEntityBase implements GeoEntity {
    /**
     * 車体がどう寝ているかを回転として保持。Minecraft はエンティティに方位と仰角しか与えずロールが無く、
     * 斜面を横切る戦車を表現できない。よって本当の姿勢はここが持ち、バニラの角度は後ろで追随させる。
     */
    private static final EntityDataAccessor<Quaternionf> DATA_ATTITUDE =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.QUATERNION);
    /**
     * 自機の前方向への速度（ブロック/tick）。運転している側から送られる。
     *
     * <p>移動を回すのは1台だけで、他のコピーは位置の流れから車両を描くしかない。その流れから速度を逆算すると
     * 同期していない3つの時計のずれを速度として読んでしまう。送るコストは1tickあたりfloat 1個で、これが
     * 転輪の回転速度でありエンジン音のピッチ元。
     */
    private static final EntityDataAccessor<Float> DATA_SPEED =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.FLOAT);
    /** 砲塔の指向。車体正面からの角度（度）、右が正。 */
    private static final EntityDataAccessor<Float> DATA_TURRET_YAW =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.FLOAT);
    /** 砲塔上面線からの砲の仰角（度）。負が俯角。 */
    private static final EntityDataAccessor<Float> DATA_GUN_PITCH =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.FLOAT);
    /** 主兵装の残弾。 */
    private static final EntityDataAccessor<Integer> DATA_ROUNDS =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.INT);
    /**
     * 装填完了までのtick数。カウントダウン。
     *
     * <p>全員が必要とし、誰も自力では算出できないので送る。乗員が発砲判断に使う計器であり、砲身の後座を描く
     * 元でもある——そして0から跳ね上がったカウンタは「発砲した」という報せそのものなので、イベントでないまま
     * イベントの仕事もこなす。{@link com.ashvehicles.weapon.BuiltInGun} 参照。
     */
    private static final EntityDataAccessor<Integer> DATA_RELOAD =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.INT);
    /**
     * 同軸機銃のベルト残量と、その独自の発射間隔。
     *
     * <p>1つ目を分け合うのではなく2つ目の組を持つ。2つの銃身は別々に装填され、別々に撃たれ、別々に尽きる。
     * 装填手が砲弾に掛かりきりで黙る機関銃など誰も当てにできない。
     */
    private static final EntityDataAccessor<Integer> DATA_COAX_ROUNDS =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_COAX_RELOAD =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.INT);
    /** 発射筒に残るミサイル数と、次弾までの待ち時間。 */
    private static final EntityDataAccessor<Integer> DATA_MISSILES =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_MISSILE_RELOAD =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.INT);
    /**
     * 架台ごとの弾種別の残弾と、今どの弾種を選んでいるか。
     *
     * <p>弾種を並べた車両でだけ中身を持つ。並べていない車両——MOD 内の大半——では空のまま一度も書かれず、
     * 上の残弾カウンタが従来通り唯一の値になる。{@link com.ashvehicles.weapon.Magazine} 参照。
     *
     * <p>数値ではなくタグで送るのは、数える対象が車両ファイル次第で1個から任意個になるから。同期データの
     * 枠は宣言時に固定なので、可変長の物はタグ1つに畳むしかない。中身は架台ごとに小さな整数が数個で、
     * 書き込みは装填・切り替え・発砲のときだけだ。
     */
    private static final EntityDataAccessor<CompoundTag> DATA_MAGAZINE =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.COMPOUND_TAG);
    /**
     * 独立砲塔の向きと弾。砲塔ごとに方位・仰角・残弾・装填カウンタの4つ。
     *
     * <p>弾倉と同じ理由でタグ1つに畳む——数える対象が車両ファイル次第で0個から任意個になる。据えるのが
     * サーバーなので（{@link TurretStations} 参照）、全クライアントはここからしか砲塔の向きを知らない。
     * 砲塔を1つも持たない車両では一度も書かれない。
     */
    private static final EntityDataAccessor<CompoundTag> DATA_TURRETS =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.COMPOUND_TAG);
    /**
     * トリガーがどちらの兵装を撃つか。
     *
     * <p>計器がこれを元に描かれ、決めるのがサーバーなので同期する。キー入力はパケットで届き、他の全クライアント
     * は乗員が見ているのと同じ照準を描かねばならない。
     */
    private static final EntityDataAccessor<Integer> DATA_ARMAMENT =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.INT);
    /**
     * シーカーが捉えている対象のエンティティ番号と、ロックの進行度。
     *
     * <p>シーカー関連が全部そうであるように、算出ではなく送信する。兵器が何を向いているかの決定はクライアント
     * の仕事ではない。計器に必要なのはこの2つの数値だけ——どれに枠を描くか、どこまで閉じたか——で、進行度は
     * 既にミサイル自身の lock_ticks で正規化済み。だからクライアントは筒の中の弾について何も知らずに描ける。
     */
    private static final EntityDataAccessor<Integer> DATA_LOCK_TARGET =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Float> DATA_LOCK_PROGRESS =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.FLOAT);
    /**
     * 発射機が据えている点に立つ {@link DesignationEntity} のエンティティ番号。据えていなければ -1。
     *
     * <p>シーカーの捕捉と同じ理由で同期する。何を狙っているかを決めるのはサーバーで、乗員の計器も、同じ車両を
     * 見ている他の全クライアントも、その1つの数から描く。
     */
    private static final EntityDataAccessor<Integer> DATA_DESIGNATED =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.INT);
    /**
     * 座標を入れてから撃てるようになるまでの tick 数。
     *
     * <p>短いが 0 ではない。実物が座標を入力してから発射準備が整うまでの間であり、ここでは同じボタンで据えて
     * 撃つ操作（{@code GroundVehicleInputHandler} 参照）が、クリック2回で発射にならないための間でもある。
     */
    private static final int LAY_SETTLE_TICKS = 20;

    /**
     * 砲塔が停止から全速へ達するまでの tick 数。動き出しと止まりの重さがここで決まる。
     *
     * <p>1tickあたりの加速度はこれと車両ファイルの旋回速度から出る（{@code 旋回速度 / SLEW_RAMP}）ので、速い
     * 砲塔も遅い砲塔も、自分の全速に達するまでに同じだけの tick を使う。3 なら 0.15 秒——数トンの架台が動き
     * 出したと分かる長さで、狙いを詰める操作に遅れが乗るほどではない。
     *
     * <p><b>残差に比例した速度で近付いてはいけない。</b>比例させると、残差が小さいほど遅くなる——止まるのに
     * 掛かる時間が残差によらず一定になり、最後の数度が延々と縮まらない。砲手が実際にしているのはその最後の
     * 数度なので、それでは操作の全部が鈍く感じられる。頭が一定の速度で振られている間も、砲は速度に比例した
     * 角度だけ後ろに居続けて決して追い付かない——照準環が画面中央から離れたまま泳ぐ。
     *
     * <p>代わりに「今から一定の加速度で減速してちょうど目標角で止まれる速度」を出す。遠い角へは全速、近い
     * 角へはその角で止まれるだけの速度、そして<em>止まる</em>。追い付ける限り残差は残らない。
     */
    private static final float SLEW_RAMP = 3.0F;

    /**
     * 運転していない側が、報告された砲塔角へ1tickで詰める割合。
     *
     * <p>受信の粗さを均すためだけの値で、機械の限界とは無関係——限界は運転側で既に掛かっている。0.3 なら
     * 跳びは数tickで吸収され、遅れは目に見えるほど溜まらない。{@link #tick} 参照。
     */
    private static final float TURRET_CATCH_UP = 0.3F;

    /**
     * ハンドルの切れ量。-1〜1。
     *
     * <p>速度と同じ理由で送る。運転を回すのは1台だけで、他は位置の流れから描くしかない。しかもこれは流れから
     * 逆算もできない——装輪車は停止中に旋回できないので、停止中に全舵を当てても誰にも測れる変化は起きないのに、
     * 前輪は明らかに切れている。車輪が追うのは車体ではなく運転手だ。
     */
    private static final EntityDataAccessor<Float> DATA_STEER =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.FLOAT);


    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);

    /** ブロック/tick^2。バニラの値だが、車両を自前で動かすので自前で適用する。 */
    private static final double GRAVITY = 0.08;
    /** この角度（ラジアン、約29度）を超えて転がった車体は、履帯で走れも曲がれもしない。 */
    private static final double OVERTURNED = 0.5;
    /**
     * 物理を引き継いだとき、これ（度）を超える傾きは転倒の疑いがある。疑いだけで、履帯の両端がその傾きで地面に
     * 着いていれば斜面の姿勢（{@link #restsOnTracks}）。角度だけで決めると 45 度の階段で降りた車体が浮いた。
     */
    private static final float TIP_EVIDENT = 45.0F;
    /** 質量が書かれていない車両の見積もり（kg / 接地面積×車高）。 */
    private static final double ESTIMATED_DENSITY = 850.0;
    /**
     * 崖の縁の向こうに地面が無いとき、接地のばねが車体をその側へ倒し込む目標の角度（度）。{@link #TIP_EVIDENT}
     * より小さくなければならない。倒し込んだ車体の片端は宙にあるので、超えると運転手の乗り降りで物理を引き継いだ側
     * （{@link #takeTip}）がこの傾きを転倒と読み、Tumble の持ち上げで車体を宙に浮かせる。
     */
    private static final float CLIFF_LEAN = 40.0F;
    /** 転輪の可動域の下限（ブロック）。車両の suspension.travel が小さすぎるか 0 のときの下限。 */
    private static final float MIN_WHEEL_REACH = 0.3F;
    /** 当たり判定の箱のうち、最も低い底からこの高さ（ブロック）以内に底を持つ物を接地面と読む。 */
    private static final double BASE_BAND = 0.5;
    /** 押しが車体の向きを変える割合。残りは履帯が地面に食い込んで受け止める。 */
    private static final float YAW_GIVE = 0.5F;
    /** 終端速度。崖から落ちた車両が世界を突き抜けないように。 */
    private static final double MAX_FALL = 3.0;

    /**
     * 車体の上下どこまで地面を探すか（ブロック）。
     *
     * <p>{@code PROBE_ABOVE} は逆方向へ引っ張る2つの要求の妥協点。登坂可能な最急斜面での車両の角に届かないと
     * 読み値が頭打ちになり、車体が坂より寝てしまう——5ブロック履帯の半分が35度斜面なら角は中心より1.75ブロック
     * 上になる。一方で、車両が普通に入りうる物の天井より<em>下</em>に収める必要もある。トンネル天井の内側から
     * 始まったプローブは天井を地面として報告し、車両は進入を拒む。2ブロックなら段差2を見て、高さ3のトンネルに
     * 収まる。
     *
     * <p>頭打ちは安全側に外れる。これで抑えられた読み値は登りを実際より小さく見せるので、何も無い所で止まるより
     * 車両を通す方に転ぶ。
     *
     * <p>ただし登坂能力（climb_height）より低い上限は安全側ではない。壁はどれだけ高くても上限の高さの段と
     * 読まれるので、上限が登坂能力以下だとあらゆる壁が「登れる段」になる。P.1000（2.5）はそれで崖にも山にも
     * 入っていった。実際の上限は {@link #probeAbove}。
     */
    private static final double PROBE_ABOVE = 2.0;
    /** 登坂能力の大きい車両で、プローブの上限を登坂能力からこれだけ上に置く（ブロック）。 */
    private static final double PROBE_ABOVE_CLIMB_MARGIN = 0.5;
    /**
     * 窓の下側（ブロック）。接地のばねが崖の縁へ倒し込んだ車体は、この深さまでに下の地面が見つからなければ
     * 倒れ込んだ角度で宙に止まる。3 では、縁から 2〜3 ブロック下に階段状の坂があるだけで後ろが宙に浮いたままに
     * なった。
     */
    private static final double PROBE_BELOW = 6.0;

    /**
     * 姿勢のばねの減衰比。1 未満なので段差の後に小さく1回揺り返す。0.35 では2〜3回揺れ、凸凹を渡る車体が
     * ぼよんぼよんと波打って見えた。
     */
    private static final float SUSPENSION_DAMPING_RATIO = 0.75F;
    /** 段差に乗り上げた高さのうち、上向きの速度として車体に残る割合（全速のとき）。 */
    private static final double STEP_KICK = 0.15;
    /** この速さ（ブロック/tick）で段差の跳ね上げが満額になる。 */
    private static final double KICK_FULL_SPEED = 0.5;
    /** 着地の速度のうち跳ね返る割合。 */
    private static final double LANDING_RESTITUTION = 0.25;
    /** これより遅い着地は跳ねずに止まる。 */
    private static final double LANDING_SETTLE = 0.06;
    /** 着地の衝撃（ブロック/tick）1あたりに車首を揺する角速度（度/tick）。 */
    private static final float LANDING_NOD = 12.0F;
    /** 宙にある車体の回転が1tickで空気に削られる割合。 */
    private static final float AIR_SPIN_DRAG = 0.02F;
    /** 飛び出してから駆動系を切るまでの tick。段差の連続で接地と空中が交互に来ても揺れないように。 */
    private static final int AIR_GRACE = 2;
    /**
     * 飛び出しで転がりへ渡す回転の上限（度/tick）。宙の回転は減らないので、4 では数ブロックの落下の間に機首が
     * 60 度を越え、着地で姿勢を渡せずに車体が機首で立った。
     */
    private static final float LAND_SPIN_CAP = 1.5F;
    /** 飛び出しの回転を転がりへ渡す落差の下限（ブロック）。これより浅い段では回転はばねに残す。 */
    private static final double SPIN_HAND_DROP = 2.5;
    private static final double CLIMB_SMOOTHING = 0.25;
    /** 着地の跳ね返りの上限（ブロック/tick）。 */
    private static final double MAX_BOUNCE = 0.12;
    /** 着地で機首を揺する回転の上限（度/tick）。 */
    private static final float MAX_LANDING_NOD = 3.0F;
    private static final int KICK_COOLDOWN = 10;
    /** 車体がこれ（度）より傾いていれば、段差は坂の一部なので跳ねない。 */
    private static final float KICK_MAX_PITCH = 12.0F;
    /** 縁の下の地面へ姿勢を渡す転がりの角度の範囲（ラジアン）。上は横倒し・逆さまの手前で、そこから先は転がりの物。 */
    private static final double HAND_OVER_MIN = Math.toRadians(4.0);
    private static final double HAND_OVER_MAX = Math.toRadians(80.0);
    /** 横の転がりがこれを超えたら履帯は地面に着いていない（ラジアン）。履帯の下の支えを転がりへ渡さない。 */
    private static final double SIDE_DOWN = Math.toRadians(45.0);
    /** 横倒し・逆さまの車体の転がりに1tickごとに残す角速度の割合。 */
    private static final double SIDE_DOWN_SCRUB = 0.85;
    /** 横倒し・逆さまの車体が1tickに押し上げられる高さの上限（ブロック）。 */
    private static final double SIDE_DOWN_RISE = 0.05;
    /** 地面の読み値の途切れを直前の値で埋める tick 数。 */
    private static final int SUPPORT_MISS_GRACE = 2;
    /** これだけ接地していた車体の飛び出しだけが、回転を転がりへ渡す（tick）。 */
    private static final int SPIN_HAND_GROUNDED = 10;
    /** 端がこの距離まで地面に寄ったら着いたと見なす（ブロック）。 */
    private static final double HAND_OVER_REACH = 0.15;
    /** これより遅いとき、姿勢を箱の下の凸包に乗せる（ブロック/tick）。速いほど平面へ戻す。 */
    private static final double SETTLE_BLEND_SPEED = 0.15;

    /** 履帯に沿って地面を読む間隔の上限（ブロック）。ブロック1つの起伏を取りこぼさない細かさ。 */
    private static final double TRACK_SAMPLE_SPACING = 0.9;
    /**
     * 読み値を「地表」ではなく「プローブ自身の上限」と見なすための、上端からの許容幅（ブロック）。
     *
     * <p>ブロック内部から始めたトレースは開始点より自身の長さの1/1000だけ下を返す——{@code VoxelShape.clip} が
     * 内部判定の前に開始点をずらすため——ので読み値は {@link #PROBE_ABOVE} ちょうどではなく僅かに下に来る。
     * 1cm の余裕でそれを吸収でき、地形の測定単位よりはるかに小さい。
     */
    private static final double PROBE_CEILING_SLACK = 0.05;

    /** これ未満の速度は0扱い。車両は停止しており、停止させたままにすべき。 */
    private static final float STANDSTILL = 1.0E-4F;
    /** 砂埃が立ち始める速さ（ブロック/tick）。 */
    private static final double DUST_SPEED = 0.15;
    /** 排気の色。軽油の黒煙。 */
    private static final int EXHAUST_COLOUR = 0x2E2B28;
    /** 水上で立つ飛沫の色。 */
    private static final int SPRAY_COLOUR = com.ashvehicles.particle.Effects.SPRAY;
    /** 損傷で煙を吹き始める耐久の割合。 */
    private static final float SMOKING_HEALTH = 0.5F;
    /** 火を吹き始める割合。 */
    private static final float BURNING_HEALTH = 0.2F;

    /**
     * 操舵輪が1tickで振れる量を、全舵角に対する割合で。
     *
     * <p>度/tick ではなく割合にしてあるので、舵角の大きい車両も小さい車両も全舵まで同じtick数で届く——実際に
     * 運転手がハンドルを回す様子はそれだし、車両ごとに個別調整したい類の値でもない。1tickあたり1/5なら、直進
     * から全舵まで0.25秒強。
     */
    private static final float STEER_SWING = 0.22F;

    /**
     * トレースする価値が生じる隙間の高さ（ブロック）。
     *
     * <p>全高が自身の段差高に収まる車両には、止めうる頭上物が存在しない。長さ0のトレースは行わない方がよい。
     */
    private static final double HEADROOM_MARGIN = 0.1;

    /**
     * 登坂判定に持たせる僅かな遊び（ブロック）。
     *
     * <p>地面の読み値はレイがブロック面に当たった位置をレイ上で算出した物なので、ちょうど1ブロック差の面に立つ
     * 2つのプローブが double の最下位ビット分だけ食い違いうる。厳密に取ると、戦車が1ブロックの縁石を越えられる
     * か——{@code climb_height: 1.0} が明らかに越えると言っており、45度斜面の全ての段差でもある——が、その1
     * ビットの転び方次第になってしまう。
     */
    private static final double CLIMB_SLACK = 1.0E-3;

    /**
     * 破砕の開始高さを、段差より更にどれだけ車体上方へ上げるか（ブロック）。
     *
     * <p>車両が押し破る領域の床は、自身のサスペンションが沿っている平面より段差1つ分上にある——登坂判定が引く
     * のと同じ線なので、車両を止める物と乗り越える物が同一のブロック集合になる。ただしその平面は地面から直接
     * 取るのではなく地面へ<em>なめらかに追従</em>するので、斜面に当たったばかりの車体は1〜2tick斜面に遅れる。
     * その間平面は斜面の下に潜り、厳密に取ると車両はこれから乗り越える段差を壊してしまう。半ブロックあれば遅れ
     * を吸収でき、実害は無い——壊せる壁は1段目ではなく2段目から壊れ、1段目は縁石同様に乗り越えられる。
     */
    private static final double CRUSH_CLEARANCE = 0.5;

    /**
     * 破砕領域を車体平面に沿わせる際、その平面の傾きとして許す最大値（度）。垂直を越えると平面の傾きは数値で
     * なくなるし、被弾で横倒しになった車体が地中1マイルまで届いてもらっては困る。
     */
    private static final float CRUSH_SLOPE_CAP = 60.0F;

    /** 降車者を車両からどれだけ離して降ろすか（ブロック）。 */
    private static final double DISMOUNT_MARGIN = 0.2;
    /** 荷台に積む砲架の原点どうしの最小距離（ブロック）。開脚が重なるのは許し、同じ場所への二重置きだけ断る。 */
    private static final double BED_SPACING = 1.2;
    /** 降車位置として許す、車体の原点からの落差（ブロック）。 */
    private static final double DISMOUNT_DROP = 3.0;

    /**
     * 地面が船の喫水線よりどれだけせり上がったら「船を止める岸」と見なすか（ブロック）。これ未満なら深い水の
     * 下の海底で、船はその上を素通りする。超えれば水面を破る陸で、船は座礁する。
     */
    private static final double SHORE_CLEARANCE = 0.5;

    /** 運転していないクライアントで、サーバーからの補正を何tickかけて馴らすか。 */
    private static final int LERP_TICKS = 3;

    private final AnimatableInstanceCache animatableCache = GeckoLibUtil.createInstanceCache(this);

    /** 砲塔の主砲（あれば）。発砲はサーバーのみ。 */
    private final BuiltInGun gun = new BuiltInGun(this, BuiltInGun.Mount.MAIN);
    /**
     * それに固定された機関銃（あれば）。上の主砲と同じクラス・同じ条件——同じクリックで装填し、サーバーで発砲
     * ——だが独自のトリガーを持つ。同軸機銃は<em>選択</em>される物ではなく、主兵装が何をしていようとそこに
     * あるからだ。
     */
    private final BuiltInGun coax = new BuiltInGun(this, BuiltInGun.Mount.COAXIAL);
    /** 発射筒のミサイル（あれば）。常時捜索するシーカーもここ。 */
    private final TurretLauncher launcher = new TurretLauncher(this);
    /**
     * 主砲塔以外の砲塔（あれば）。1つ1つが自分の席の乗員に据えられ、自分の弾倉を数える。砲塔を書かない
     * 車両——同梱のほぼ全部——では、このオブジェクトは毎tick何もしない。
     */
    private final TurretStations turrets = new TurretStations(this);
    /** 据えた点に立たせているマーカー。サーバー側だけが持つ。{@link #designate} 参照。 */
    @Nullable
    private DesignationEntity marker;
    /**
     * 運転側での前tickの装填カウンタ値。これが増えたtickが発砲したtickであり、発砲の反動が速度を所有する側へ
     * 届く手段になる——クライアントが運転中の車両にサーバーが反動を加えても、直後のクライアント報告が速度を
     * 上書きしてしまうため。
     */

    /** 運転手が操る方位。Minecraft 流の度数で、0 が +Z 方向。 */
    private float heading;
    /** 車首が車尾よりどれだけ上か（度）。履帯下の地面が決める。 */
    private float hullPitch;
    /** 右側が左側よりどれだけ下か（度）。同じ読み値から。 */
    private float hullBank;
    /** 姿勢の角速度（度/tick）。サスペンションのばねが揺り戻す分。 */
    private float hullPitchRate;
    private float hullBankRate;

    /**
     * 地面に沿って寝た姿勢の上に重なる、転がりの分。横転（ロール）と前転（ピッチ）。
     *
     * <p>ばねの姿勢（{@link #hullBank}）は「履帯の下の地面が向いている角度」で、地面から離れることが無い。
     * こちらは片側の履帯が浮いて縁を支点に回る分で、重心の外へ合力が出たときだけ動く——急斜面の横切り、
     * 坂での急旋回、爆風。{@link Tumble} 参照。ロールの正は右側が持ち上がる向き（{@code hullBank} とは逆）。
     */
    private final Tumble tipRoll = new Tumble();
    private final Tumble tipPitch = new Tumble();
    /** 転がりが原点を地面から持ち上げている高さ。地面の読みはこれを引いた高さで行う。 */
    private double tipLift;
    /** この側が物理を回し始めたか。回し始めた最初の tick に、届いていた姿勢から転がりを拾い直す。 */
    private boolean drivenHere;
    /** 前後（左右）の一方にしか地面が無く、接地のばねが車体を崖の縁へ倒し込んでいる。{@link #tip} は斜面と読まない。 */
    private boolean cliffPitch;
    private boolean cliffBank;
    /** サーバーが前の tick に見た車首方向の速度。衝突を「急に止まった」ことから読む（{@link VehicleCollisions}）。 */
    private float speedLastTick;

    /** 車首方向の速度（ブロック/tick）。負は後進。 */
    private float speed;

    /**
     * 落下速度（ブロック/tick）。それ以外の意味は持たない。地上車両は何かの上に立っているか、何かへ落ちている
     * かのどちらかで、高さは衝突ではなく {@link #rest} が決める。
     */
    private double fallSpeed;

    /**
     * 地面を離れて飛んでいるか。地面が届く範囲より下へ落ちた（崖・丘の頂点から飛び出した）瞬間に立ち、着地で
     * 倒れる。段差の跳ね上がり（STEP_KICK）では立たない。立っている間、駆動系も操舵も車体を動かさない。
     */
    private boolean launched;
    /** {@link #launched} が立ってからの tick。切り替えの揺れを殺すため、数 tick 続いてから空中と見なす。 */
    private int airTicks;
    /** 接地中に1tickで上下した高さを均した物。飛び出しの鉛直の初速の上限（{@link #launch}）。 */
    private double groundClimb;
    /** 着地してから段差の蹴り上げ（STEP_KICK）を止めておく残り tick。 */
    private int kickCooldown;
    /** 最後に読めた支えの高さと、そこから読み値が途切れ続けている tick。 */
    private double lastSupport = Double.NaN;
    private int supportMisses;
    /** 接地してからの tick。飛び出しの回転を転がりへ渡すのは、しばらく地面にいた車体だけ。 */
    private int groundedTicks;

    /**
     * 船が今水に浮いているか。{@link #settleOnWater} が最後に判定した値。
     *
     * <p>船は水中でしか進めない。スクリューは水の外で噛む物が無いので、浜に乗り上げたり陸に置かれたりした船は
     * その場から自力で動けない。{@link #steer} と {@link #accelerate} が駆動系を動かすか決めるのに読む。船で
     * ない車両には無意味で、浮かないし参照もしない。設定の1tick後に読まれるが、体感できない差であり、駆動系の
     * 前に接地処理を並べ直す手間を省ける。
     */
    private boolean afloat;

    /** 車体座標系での砲塔の指向と、その前tick値。 */
    private float turretYaw;
    private float turretYawO;
    /** 前の tick に見た装填カウンタと速さ。クライアントの演出が発砲と加速を読むためだけに持つ。 */
    private int reloadSeen;
    private double speedSeen;
    /** 巻き上げる砂埃の今の色。-1 はまだ無い。{@link com.ashvehicles.particle.Effects#settle} 参照。 */
    private int dustColour = -1;
    private float gunPitch;
    private float gunPitchO;
    /**
     * 砲塔が今出している旋回・俯仰の速度（度/tick）。命令ではなく<em>効き</em>。
     *
     * <p>{@code RocketEntity.beamRate} と同じ考え方で、理由も同じだ。命令された速度をその tick で出せば、
     * 架台は止まっている状態から全速へ1tickで飛び移り、目標角で同じだけ唐突に止まる——動いてはいるが、
     * 質量を持った物には見えない。加速度に上限を掛ければ、動き出しと止まりに数tickかかる。数トンの架台が
     * 実際にすることであり、垂直に起き上がる発射機ではそこが一番目に付く。
     *
     * <p>同期しない。運転側が自分で回し、他の側は報告された角へ寄せるだけなので（{@link #tick} 参照）、
     * どちらもこの値を必要としない。
     */
    private float turretRate;
    private float pitchRate;

    /**
     * 乗員の視線を自分の目線からどれだけ下へ倒したか（度）。砲もそれに合わせて下げられる。
     * {@link #setSightTilt} 参照。
     */
    private float sightTilt;

    /**
     * 車両の総走行距離（ブロック）。転輪の回転はこれから求める。長距離走行で精度を失わないよう1回転内に
     * 丸め込んである。
     */
    /**
     * 左右の履帯が送った距離。別々に持つ。
     *
     * <p>1つで足りていたのは、車体が真っ直ぐ走る間だけ両側が同じだけ回るからだ。超信地旋回では車体は1
     * ブロックも進まないまま両履帯が逆向きに回っており、そこが装軌車両の見どころでもある。1つの距離では
     * その場面が「履帯の止まった戦車がその場で回る」になる。
     */
    private float trackLeft;
    private float trackLeftO;
    private float trackRight;
    private float trackRightO;

    /** 捜索レーダーが1tickに回る角度（度）。毎分30回転。 */
    private static final float SPIN_RATE = 9.0F;

    /** 回り続ける部品（{@code model.propellers}、捜索レーダーなど）の角度（度）。描く側だけが進める。 */
    private float spin;
    private float spinO;
    /**
     * この tick に操舵が車体を回した角度（度）。右回りが正。
     *
     * <p>履帯の送りを求めるのに要る。旋回中の外側履帯は車体より速く、内側は遅く——超信地旋回では逆向きに
     * ——回る。{@link #steer} が求めた値をそのまま使う。方位の差分から取り直すと、地面が与える向きの変化
     * まで拾ってしまう。
     */
    private float turned;
    /** 船の舵角（-1〜1）と回頭の速さ（度/tick）。舵は一気に切れず、船体の向きも慣性で遅れて付いてくる。 */
    private float rudder;
    private float yawRate;

    /** 操舵輪の切れ角（度）と、その前tick値。 */
    private float steerAngle;
    private float steerAngleO;

    /**
     * バネの上の車体。路面と、駆動系と運転手の操作によってどれだけ揺すられたか。
     *
     * <p>送信せず各側で回す。これを駆動する物——速度、方位、高さ、車体の寝方——は全側が既に持っているから。
     * {@link Ride} 参照。当たり判定や砲の照準からこれを除外する理由もそこに書いてある。
     */
    private final Ride.Springs springs = new Ride.Springs();


    private GroundVehicleInput input = GroundVehicleInput.NONE;

    /**
     * 砲の脇に立って操作している者。乗員ではない——{@code hull.crewed} の砲には座る場所が無い——ので、
     * 搭乗者一覧にも {@link #getControllingPassenger} にも現れない。サーバーだけが持つ。
     *
     * <p><b>報告が途切れたら手が離れたと見なす。</b> 操作者は毎tick要求を送る（{@code GunCrewHandler} 参照）
     * ので、届かなくなったということは、ハンドルから手を離したか、離れたか、切断したかのいずれかだ。どれで
     * あっても砲がすべきことは同じで、そこで止まる。降車のような明示的な離脱経路を持たないのは、そもそも
     * 乗っていないからである。
     */
    @Nullable
    private Player crew;
    /** ハンドルをどちら向きに回しているか。右／上げが +1、左／下げが -1、回していなければ 0。 */
    private int crewDirection;
    /** 今回している方のハンドル。手が離れていれば {@link Crank#NONE}。 */
    private Crank crewCrank = Crank.NONE;
    /** 操作者が引き金（左クリック）を引いているか。 */
    private boolean crewTrigger;
    /** 操作者の報告が途切れてから、手を離したと見なすまでの残りtick。 */
    private int crewTicks;

    // 自分でこの車両をシミュレートしていない側のための補間状態。
    private int lerpSteps;
    private double lerpX;
    private double lerpY;
    private double lerpZ;
    private double lerpYRot;

    /** その名前の定義値と、どのファイル群から来たか。 */
    @Nullable
    private GroundVehicleDefinition stats;
    private int statsVersion = -1;

    public GroundVehicleEntity(EntityType<? extends GroundVehicleEntity> type, Level level) {
        super(type, level);
        this.blocksBuilding = true;
        // 最初のtickではなくここで構築する。レベルはエンティティ追加時にそのパーツを記録するので、まだ
        // パーツを持たないエンティティは「無し」として覚えられてしまう。
        this.buildParts();
        // 新造車両は無傷であり、かつ空である。砲も発射筒も誰かが弾薬を持って右クリックしない限り満たされ
        // ないので、置かれたばかりの車両は撃つ弾を持たない。BuiltInGun と TurretLauncher 参照。
        // ワールドから読み戻した個体はタグでこれを上書きし、クライアントには他の同期データと共に実値が届く。
        this.setHealth(this.getMaxHealth());
        // 弾は空でもタンクは満タン。置いた場所から動かせない車両を配りたい者はいない。
        this.setFuel(this.fuelSetup().capacity());
        // 重力は driveTick() で自前で適用しており、それが下り坂へ車体を押し付ける力にもなっている。
        // サーバーへそう伝えることで、浮遊エンティティ扱いされずに済む。
        this.setNoGravity(true);
    }

    /** この車両の独立砲塔。持たない車両でも null にはならない——空の砲塔一覧を持つだけだ。 */
    public TurretStations getTurrets() {
        return this.turrets;
    }

    public GroundVehicleDefinition getStats() {
        GroundVehicleDefinition current = this.stats;

        if (current == null || this.statsVersion != Definitions.version()) {
            current = Definitions.VEHICLES.get(this.getVehicleId());
            this.stats = current;
            this.statsVersion = Definitions.version();
        }

        return current;
    }

    // ------------------------------------------------------------------
    // 状態
    // ------------------------------------------------------------------

    /** 壊れているモジュール（{@link ModuleHit} のビット）。 */
    private static final EntityDataAccessor<Integer> DATA_BROKEN =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.INT);

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_BROKEN, 0);
        builder.define(DATA_ATTITUDE, new Quaternionf());
        builder.define(DATA_SPEED, 0.0F);
        builder.define(DATA_TURRET_YAW, 0.0F);
        builder.define(DATA_GUN_PITCH, 0.0F);
        builder.define(DATA_ROUNDS, 0);
        builder.define(DATA_RELOAD, 0);
        builder.define(DATA_COAX_ROUNDS, 0);
        builder.define(DATA_COAX_RELOAD, 0);
        builder.define(DATA_MISSILES, 0);
        builder.define(DATA_MISSILE_RELOAD, 0);
        builder.define(DATA_MAGAZINE, new CompoundTag());
        builder.define(DATA_TURRETS, new CompoundTag());
        builder.define(DATA_ARMAMENT, Armament.MAIN.ordinal());
        builder.define(DATA_LOCK_TARGET, -1);
        builder.define(DATA_LOCK_PROGRESS, 0.0F);
        builder.define(DATA_DESIGNATED, -1);
        builder.define(DATA_STEER, 0.0F);
        builder.define(DATA_RAMP_OPEN, false);
        builder.define(DATA_ELEVATORS, (byte) 0);
    }

    // 艦首の道板。開き角は model の ramp_travel（艦首側は負）。
    private static final EntityDataAccessor<Boolean> DATA_RAMP_OPEN =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.BOOLEAN);
    private float rampProgress;
    private float rampProgressO;

    /** 空母では全エレベーター、エレベーターに載った車両ではその1基、道板のある艇では道板。 */
    public void toggleRamp() {
        if (this.level().isClientSide) {
            return;
        }

        if (this.isCarrier()) {
            boolean raise = this.entityData.get(DATA_ELEVATORS) != 0;

            for (int i = 0; i < this.elevator.length; i++) {
                if (this.isElevatorDown(i) == raise) {
                    this.toggleElevator(i, this.getControllingPassenger());
                }
            }
        } else if (this.getStats().model().hasRamp()) {
            this.entityData.set(DATA_RAMP_OPEN, !this.entityData.get(DATA_RAMP_OPEN));
        } else {
            CarrierDeck.toggleElevatorUnder(this);
        }
    }

    // 空母のエレベーター。番号ごとの1ビットが「下ろせ」で、床の高さは両側が自分で寄せる。
    private static final EntityDataAccessor<Byte> DATA_ELEVATORS =
            SynchedEntityData.defineId(GroundVehicleEntity.class, EntityDataSerializers.BYTE);
    private final float[] elevator = new float[CarrierLayout.ELEVATORS.length];
    private final float[] elevatorO = new float[CarrierLayout.ELEVATORS.length];

    public boolean isCarrier() {
        return this.getVehicleId().getPath().equals(CarrierLayout.SHIP);
    }

    private boolean isElevatorDown(int index) {
        return (this.entityData.get(DATA_ELEVATORS) & 1 << index) != 0;
    }

    /** 甲板の高さから下がっている量（ブロック）。 */
    public float getElevatorDrop(int index, float partialTick) {
        return Mth.lerp(partialTick, this.elevatorO[index], this.elevator[index]) * CarrierLayout.ELEVATOR_TRAVEL;
    }

    /** サーバー: 1基を動かす。機体が床から甲板側へはみ出していれば、甲板に引っ掛けて壊すので断る。 */
    void toggleElevator(int index, @Nullable Entity by) {
        for (VehicleEntityBase load : this.level().getEntitiesOfClass(VehicleEntityBase.class,
                new AABB(this.position(), this.position()).inflate(180.0, 40.0, 180.0))) {
            if (load != this && this.elevatorUnder(load) == index && this.overhangs(load, index)) {
                if (by instanceof Player player) {
                    player.displayClientMessage(Component.translatable("message.ashvehicles.elevator_overhang"), true);
                }

                return;
            }
        }

        this.entityData.set(DATA_ELEVATORS, (byte) (this.entityData.get(DATA_ELEVATORS) ^ 1 << index));

        CarrierLayout.Platform platform = CarrierLayout.ELEVATORS[index];
        Vec3 at = this.fromDeck(new Vec3((platform.minX() + platform.maxX()) / 2.0,
                CarrierLayout.DECK - this.getElevatorDrop(index, 1.0F), (platform.minZ() + platform.maxZ()) / 2.0));
        this.level().playSound(null, at.x, at.y, at.z, SoundEvents.PISTON_EXTEND, SoundSource.BLOCKS, 3.0F, 0.5F);
    }

    /** {@code rider} が床の上にいるエレベーター。いなければ −1。 */
    int elevatorUnder(Entity rider) {
        if (!this.isCarrier() || this.isWrecked()) {
            return -1;
        }

        Vec3 at = this.toDeck(rider.position());
        int index = CarrierLayout.elevatorAt(at.x, at.z, 0.0);

        if (index < 0) {
            return -1;
        }

        double above = at.y - (CarrierLayout.DECK - this.getElevatorDrop(index, 0.0F));

        return above > -1.0 && above < 3.0 ? index : -1;
    }

    private boolean overhangs(VehicleEntityBase load, int index) {
        for (VehiclePart part : load.getParts()) {
            Vec3 at = this.toDeck(part.position());

            if (CarrierLayout.ELEVATORS[index].overhangs(at.x, at.z)) {
                return true;
            }
        }

        return false;
    }

    /** ワールドの点を艦の座標（x 右舷、z 艦首）へ。 */
    public Vec3 toDeck(Vec3 world) {
        Vec3 offset = world.subtract(this.position());
        float yaw = Attitude.heading(this.attitude) * DEG_TO_RAD;
        double sin = Mth.sin(yaw);
        double cos = Mth.cos(yaw);

        return new Vec3(-offset.x * cos - offset.z * sin, offset.y, -offset.x * sin + offset.z * cos);
    }

    /** {@link #toDeck} の逆。 */
    public Vec3 fromDeck(Vec3 deck) {
        return this.position().add(this.deckVector(deck.x, deck.z)).add(0.0, deck.y, 0.0);
    }

    /** 艦の座標の水平な向きをワールドへ。 */
    public Vec3 deckVector(double x, double z) {
        float yaw = Attitude.heading(this.attitude) * DEG_TO_RAD;
        double sin = Mth.sin(yaw);
        double cos = Mth.cos(yaw);

        return new Vec3(-x * cos - z * sin, 0.0, -x * sin + z * cos);
    }

    @Override
    boolean isLifting() {
        return !Arrays.equals(this.elevator, this.elevatorO);
    }

    @Override
    double liftUnder(Entity rider) {
        int index = this.isLifting() ? this.elevatorUnder(rider) : -1;

        return index < 0 ? 0.0 : this.getElevatorDrop(index, 0.0F) - this.getElevatorDrop(index, 1.0F);
    }

    private void tickElevators() {
        for (int i = 0; i < this.elevator.length; i++) {
            float before = this.elevator[i];
            float target = this.isElevatorDown(i) ? 1.0F : 0.0F;
            // 現れた tick は途中を見せない。下りている床が上から降りてくると、床の上の者を潰す。
            float step = this.tickCount <= 1 ? 1.0F : 1.0F / CarrierLayout.ELEVATOR_TICKS;
            this.elevator[i] = Mth.approach(this.elevator[i], target, step);
            this.elevatorO[i] = this.tickCount <= 1 ? this.elevator[i] : before;
        }
    }

    public float getRampAngle(float partialTick) {
        return Mth.lerp(partialTick, this.rampProgressO, this.rampProgress) * this.getStats().model().rampTravel();
    }

    /** 主兵装の残弾。 */
    public int getRounds() {
        return this.entityData.get(DATA_ROUNDS);
    }

    public void setRounds(int rounds) {
        this.entityData.set(DATA_ROUNDS, Math.max(rounds, 0));
    }

    /** 装填完了までのtick数。0なら発砲可能。 */
    public int getReload() {
        return this.entityData.get(DATA_RELOAD);
    }

    public void setReload(int ticks) {
        this.entityData.set(DATA_RELOAD, Math.max(ticks, 0));
    }

    /** 薬室に弾があり乗員が撃てる状態か。 */
    public boolean isLoaded() {
        return this.getReload() <= 0 && this.getRounds() > 0;
    }

    /** 装填に要する全体時間（tick）。{@link #getReload} はここから数え下がる。 */
    public int getReloadTicks() {
        return this.gun.reloadTicks();
    }

    /** 満載時の主砲弾数。 */
    public int getRoundCapacity() {
        return this.gun.capacity();
    }

    /**
     * トリガーが向けられる兵装。切り替えはこの順に回る。
     *
     * <p>並び順が切り替えの順序そのものになる。砲、機関銃、ミサイル——砲手が実際に手を伸ばす順で、
     * 積んでいない物は飛ばされる。
     *
     * <p><b>機関銃がここに居るのは新しい。</b> 以前は選択の対象ではなく、専用の引き金だけを持っていた
     * ——「主兵装が何をしていようとそこにある」のが同軸機銃だという理由で。その引き金は今も残っている。
     * ここへ加えたのは選択肢としての機関銃で、専用の引き金を置き換えた訳ではない。
     */
    public enum Armament {
        /** 主砲。 */
        MAIN,
        /** 機関銃。専用の引き金も別に持つ。 */
        COAX,
        /** 発射筒のミサイル。 */
        MISSILE;

        /** 添字で引くための不変の配列。{@code values()} は呼ぶたびに複製を作る。 */
        public static final Armament[] VALUES = values();

        /** この車両がその兵装を積んでいるか。 */
        boolean exists(GroundVehicleEntity vehicle) {
            return switch (this) {
                case MAIN -> vehicle.getStats().armament().exists();
                case COAX -> vehicle.hasCoaxial();
                case MISSILE -> vehicle.hasMissiles();
            };
        }

        /** 同期用の添字から。範囲外なら主砲。 */
        static Armament byIndex(int index) {
            return index >= 0 && index < VALUES.length ? VALUES[index] : MAIN;
        }

        /** セーブされた名前から。読めなければ主砲。 */
        static Armament byName(String name) {
            for (Armament armament : VALUES) {
                if (armament.name().equals(name)) {
                    return armament;
                }
            }

            return MAIN;
        }
    }

    // ------------------------------------------------------------------
    // 車外に立って操作する砲
    // ------------------------------------------------------------------

    /**
     * 砲手が回している方のハンドル。
     *
     * <p>牽引砲に操縦席は無く、砲を向ける物は2つのハンドルしかない——旋回と俯仰で、1人が同時に回せるのは
     * 片方だけだ。だから「どこを狙うか」は1つの方向ではなく2つの操作になり、そのどちらを今しているかが
     * この値になる。乗って照準する車両ではこれに相当する物が存在しない。乗員は頭を向けるだけで、旋回も
     * 俯仰も同時に付いてくるからだ。
     */
    public enum Crank {
        /** ハンドルから手が離れている。砲はそのままの角度で止まっている。 */
        NONE,
        /** 旋回ハンドル。右クリックで右へ、シフト+右クリックで左へ。 */
        TRAVERSE,
        /** 俯仰ハンドル。右クリックで上げ、シフト+右クリックで下げ。 */
        ELEVATE;

        public static final Crank[] VALUES = values();

        /** 同期用の添字から。範囲外なら「手が離れている」。 */
        public static Crank byIndex(int index) {
            return index >= 0 && index < VALUES.length ? VALUES[index] : NONE;
        }
    }

    /** 操作者の報告が途切れてから手が離れたと見なすまでのtick数。往復1回ぶんの取りこぼしを許す長さ。 */
    private static final int CREW_LAPSE = 3;

    /** 砲の中心から、ハンドルに手が届くと見なす距離（ブロック）。当たり判定の幅に足す。 */
    private static final double CREW_REACH = 4.0;

    /**
     * 車両ファイルがハンドルを書いていないとき、旋回ハンドルを砲塔リングからどれだけ持ち上げるか
     * （ブロック）。リングは床の高さにあるので、そのままでは俯仰ハンドル（砲耳）と上下に分かれない。
     */
    private static final double DERIVED_HANDLE_LIFT = 0.6;

    /**
     * 乗る物ではなく、脇に立って操作する砲か。
     *
     * <p>これが真である車両は乗車を断り、砲は {@link #tickCrewedTurret} が据え、弾倉は1回の装填分しか
     * 持たない。{@code hull.crewed} 参照。
     */
    public boolean isCrewed() {
        return this.getStats().hull().crewed();
    }

    /** 走行中に排気の煙を吐くか。艦の排気は煙突の話なのでここでは出さない。 */
    protected boolean hasExhaust() {
        return !this.getStats().isShip();
    }

    /** その者がハンドルに手を届かせられる位置に立っているか。 */
    public boolean isWithinCrewReach(Entity operator) {
        double reach = this.hitbox().width() * 0.5 + CREW_REACH;

        return operator.level() == this.level() && operator.distanceToSqr(this) <= reach * reach;
    }

    /** 今この砲を操作している者。サーバー側のみ。 */
    @Nullable
    public Player getCrew() {
        return this.crew;
    }

    /**
     * 車外の操作者からの1tick分の要求。どちらのハンドルをどちら向きに回しているか、引き金を引いているか。
     *
     * <p><b>操作者の視線は要求に含まれない。</b> 乗っている砲手は頭を向ければ砲がそこへ寄るが、ハンドルを
     * 回す者が要求できるのは「回す向き」だけだ。だから狙いを付けるとは、砲を見ながら止まるまで回すこと
     * であり、それが牽引砲の照準そのものになる。
     *
     * <p><b>先に取り付いた者が持つ。</b> 2人が同じ砲を別の方へ回せば砲はどちらへも行かない。操作者が手を
     * 離すか離れるかすれば次の者が取れるので、奪い合いは起きても数tickで終わる。
     *
     * <p>何も要求していない報告は「手を離した」であり、それを送ってくるのは他でもない操作者自身なので、
     * 掴んだままの状態がその場に残ることはない。届かなくなった場合は {@link #CREW_LAPSE} が同じ後始末を
     * する。
     */
    public void crank(Player operator, Crank handle, int direction, boolean trigger) {
        // 運ばれている砲は据えられていない。手を伸ばしても回せないし、撃てない。
        if (this.isCargo()) {
            if (this.crew == operator) {
                this.releaseCrew();
            }

            return;
        }

        if (this.crew != null && this.crew != operator && this.crewTicks > 0) {
            return;
        }

        int turn = handle == Crank.NONE ? 0 : Mth.clamp(direction, -1, 1);

        if (turn == 0 && !trigger) {
            if (this.crew == operator) {
                this.releaseCrew();
            }

            return;
        }

        this.crew = operator;
        this.crewCrank = turn == 0 ? Crank.NONE : handle;
        this.crewDirection = turn;
        this.crewTrigger = trigger;
        this.crewTicks = CREW_LAPSE;
    }

    /**
     * そのハンドルが今どこにあるか、ワールド座標で。
     *
     * <p>ハンドルは砲塔や砲に付いているので、砲が振られれば一緒に運ばれる。掴む判定も、計器がワールド上に
     * 置く印も、どちらもここから取る——2つが同じ点であることが、「見ている輪を掴んでいる」という体験の
     * 全部だ。
     *
     * <p>車両ファイルが書いていなければ、その軸を実際に回している場所を使う——旋回は砲塔リングの少し上、
     * 俯仰は砲耳。書かなくても2つは上下に分かれるので、掴み分けは成立する。
     */
    public Vec3 getHandle(Crank which, float partialTick) {
        GroundVehicleDefinition stats = this.getStats();
        GroundVehicleDefinition.Handle handle = stats.hull().handles()
                .map(pair -> which == Crank.ELEVATE ? pair.elevate() : pair.traverse())
                .orElse(null);

        if (handle == null) {
            return which == Crank.ELEVATE
                    ? this.gunToWorld(stats.armament().trunnion(), partialTick)
                    : this.turretToWorld(stats.turret().ring().add(0.0, DERIVED_HANDLE_LIFT, 0.0),
                            partialTick);
        }

        return switch (handle.mount()) {
            case GUN -> this.gunToWorld(handle.at(), partialTick);
            case TURRET -> this.turretToWorld(handle.at(), partialTick);
            default -> this.toWorld(handle.at(), partialTick);
        };
    }

    /** 手が離れた。砲は今いる角度に残る。 */
    private void releaseCrew() {
        this.crew = null;
        this.crewCrank = Crank.NONE;
        this.crewDirection = 0;
        this.crewTrigger = false;
        this.crewTicks = 0;
    }

    /**
     * 操作者がまだそこに居るか確かめ、居なければ手を離させる。サーバー側で毎tick。
     *
     * <p>報告の途切れだけでなく、死亡・退出・離れすぎ・残骸化も同じ1つの出口へ集める。
     */
    private void tickCrew() {
        if (this.crew == null) {
            return;
        }

        if (!this.crew.isAlive() || this.crew.isRemoved() || this.isWrecked()
                || !this.isWithinCrewReach(this.crew) || --this.crewTicks <= 0) {
            this.releaseCrew();
        }
    }

    /**
     * 席の乗員、いなければ砲の脇に立っている者。
     *
     * <p>撃った弾の持ち主も、命中報告の宛先も、撃破の帰属もここから取る。牽引砲を撃った者は乗員一覧の
     * どこにも現れないが、引き金を引いたのは間違いなくその者だ。記憶ノート
     * {@code a-drone-is-an-aircraft-with-no-seats} が言うとおり、席ではなくこちらが「誰が操作しているか」
     * に答える。
     */
    @Override
    public LivingEntity getAviator() {
        LivingEntity seated = this.getControllingPassenger();

        return seated != null ? seated : this.crew;
    }

    /** この車両が機関銃を積んでいるか。 */
    public boolean hasCoaxial() {
        return this.coax.exists();
    }

    /** 同軸機銃のベルト残弾。 */
    public int getCoaxRounds() {
        return this.entityData.get(DATA_COAX_ROUNDS);
    }

    public void setCoaxRounds(int rounds) {
        this.entityData.set(DATA_COAX_ROUNDS, Math.max(rounds, 0));
    }

    /** 同軸機銃が次に撃てるまでのtick数。0なら準備完了。 */
    public int getCoaxReload() {
        return this.entityData.get(DATA_COAX_RELOAD);
    }

    public void setCoaxReload(int ticks) {
        this.entityData.set(DATA_COAX_RELOAD, Math.max(ticks, 0));
    }

    /** 機関銃にベルト残弾があり発砲可能か。 */
    public boolean isCoaxLoaded() {
        return this.getCoaxReload() <= 0 && this.getCoaxRounds() > 0;
    }

    /** ベルト満載時の弾数。 */
    public int getCoaxCapacity() {
        return this.coax.capacity();
    }

    /** 発射筒の残ミサイル数。 */
    public int getMissiles() {
        return this.entityData.get(DATA_MISSILES);
    }

    public void setMissiles(int missiles) {
        this.entityData.set(DATA_MISSILES, Math.max(missiles, 0));
    }

    /** 次のミサイルが出るまでのtick数。0なら準備完了。 */
    public int getMissileReload() {
        return this.entityData.get(DATA_MISSILE_RELOAD);
    }

    public void setMissileReload(int ticks) {
        this.entityData.set(DATA_MISSILE_RELOAD, Math.max(ticks, 0));
    }

    /** 満載時の発射筒数と、発射間隔にかかる時間。 */
    public int getMissileCapacity() {
        return this.launcher.capacity();
    }

    public int getMissileReloadTicks() {
        return this.launcher.reloadTicks();
    }

    /** この車両がミサイルを積んでいるか。 */
    public boolean hasMissiles() {
        return this.getStats().launcher().exists();
    }

    /**
     * トリガーがどちらの兵装を撃つか。
     *
     * <p>単に読むのではなく算出するので、片方しか積まない車両にどちらを選択中か教える必要が無い。発射筒が
     * 無ければフラグが何を言おうと答えは砲、砲が無ければミサイル。両方積む車両——対空車両がそれだ——だけが
     * 切り替える物を持ち、そこでだけフラグに意味がある。
     */
    public boolean isMissileMode() {
        return this.selected() == Armament.MISSILE;
    }

    /** トリガーが機関銃を撃つか。同軸機銃はこれとは別に専用の引き金も持ち続ける。 */
    public boolean isCoaxMode() {
        return this.selected() == Armament.COAX;
    }

    /**
     * 弾種別の残弾を持つタグ。書き換えるのは {@link com.ashvehicles.weapon.Magazine} だけで、それ以外は
     * 読むだけ。
     */
    public CompoundTag getMagazineTag() {
        return this.entityData.get(DATA_MAGAZINE);
    }

    public void setMagazineTag(CompoundTag tag) {
        this.entityData.set(DATA_MAGAZINE, tag);
    }

    /**
     * どれか1つの架台の残弾。3組ある同じ形のカウンタを、架台を引数に取る1組にまとめた物。
     *
     * <p>弾倉が弾種を持つ車両では、この値は「選択中の弾種の残弾」であって積んでいる全部ではない。
     * 弾種を知らずに残弾だけを読む側——計器も、装填完了の判定も、発砲の可否も——がそのまま正しくいられる
     * のはそのためだ。{@link com.ashvehicles.weapon.Magazine} 参照。
     */
    public int getRounds(Armament station) {
        return switch (station) {
            case MAIN -> this.getRounds();
            case COAX -> this.getCoaxRounds();
            case MISSILE -> this.getMissiles();
        };
    }

    public void setRounds(Armament station, int rounds) {
        switch (station) {
            case MAIN -> this.setRounds(rounds);
            case COAX -> this.setCoaxRounds(rounds);
            case MISSILE -> this.setMissiles(rounds);
        }
    }

    /**
     * 今トリガーが向いている架台に装填されている弾種。弾種を持たない架台では null で、そのときは兵装
     * ファイル自身が書いた弾が出る。
     *
     * <p>撃つ側と照準器と計器が同じ物を必要とするので、問い合わせ先は1つ。
     */
    @Nullable
    public ResourceLocation getSelectedAmmunition() {
        return Magazine.selected(this, this.selected());
    }

    /**
     * 今トリガーが向いている兵装。
     *
     * <p>保存された値をそのまま信じない。車両が積んでいない物が選ばれていることがあるからだ——別の車両で
     * 使った番号がそのまま入ってきた時、パックが兵装を書き換えた時、そして「1種しか積まないので選択に
     * 意味が無い」時。積んでいなければ、積んでいる最初の物へ落とす。だから片方しか持たない車両に
     * 「どちらを選択中か」を教える必要がない。
     */
    public Armament selected() {
        Armament stored = Armament.byIndex(this.entityData.get(DATA_ARMAMENT));

        if (stored.exists(this)) {
            return stored;
        }

        for (Armament armament : Armament.VALUES) {
            if (armament.exists(this)) {
                return armament;
            }
        }

        return Armament.MAIN;
    }

    /**
     * その架台を選択中にする。積んでいない物は選ばない。
     *
     * <p>人は {@link #cycleWeapon} で順に送るが、AI は選びたい物を名指しできる——巡っている途中の状態を
     * 1tickだけ通る必要が無いし、送りの向きを気にする理由も無い。
     */
    public void selectWeapon(Armament armament) {
        if (!this.level().isClientSide && armament.exists(this)) {
            this.entityData.set(DATA_ARMAMENT, armament.ordinal());
        }
    }

    /** AI の砲手が狙っている一点。人が動かしている車両では常に null。 */
    @Nullable
    private Vec3 botAim;

    /**
     * AI の砲手に狙い点を渡す。null で手を離す。
     *
     * <p>渡すのは<b>角度ではなく点</b>だ。人の砲手が視線という点を持つのと同じで、そこから角度を出すのは
     * 砲塔の側の仕事——見越しも弾道の落ちも AI が点に織り込んでおり、機械の限界と制動はここから下が掛ける。
     */
    @Nullable
    public Vec3 getBotAim() {
        return this.botAim;
    }

    public void aimAt(@Nullable Vec3 point) {
        this.botAim = point;
    }

    /**
     * 積んでいる兵装を順に切り替える。積んでいない物は飛ばす。
     *
     * <p>1種しか積まない車両では1周して同じ物に戻るので、何も起きない。
     */
    public void cycleWeapon(int step) {
        int direction = Integer.signum(step);

        // ホイールは1tick に複数段を報告しうる。1段ずつ同じ処理を繰り返すのは、送りが「弾種の中を進み、
        // 尽きたら次の架台へ」という入れ子だからだ。まとめて飛ばす式にすると、架台をまたぐ瞬間の
        // 弾種の着地点が段数によって変わる。
        for (int taken = Math.abs(step); taken > 0 && direction != 0; taken--) {
            this.cycleOnce(direction);
        }
    }

    /**
     * 切り替えを1段だけ動かす。
     *
     * <p>同じ架台にまだ次の弾種があるなら、切り替えはそこへ行く。実際の砲手が最も頻繁に行う切り替えは
     * 「主砲から機銃へ」ではなく「徹甲弾から榴弾へ」であり、どちらも同じ操作で済むべきだ。弾種を並べて
     * いない車両では次の弾種が常に null になり、架台の送りだけが残る。
     *
     * <p>逆送りは各段の鏡になっている。弾種を1つ戻し、先頭まで来ていたら前の架台へ移って<em>末尾</em>の
     * 弾種に着く。前の架台で先頭に着地すると、送りと戻しで通る順序が変わり、同じ回数だけ戻しても元の
     * 場所に帰ってこない。
     */
    private void cycleOnce(int direction) {
        Armament now = this.selected();
        ResourceLocation nextRound = direction > 0
                ? Magazine.next(this, now)
                : Magazine.previous(this, now);

        if (nextRound != null) {
            Magazine.select(this, now, nextRound);

            return;
        }

        for (int step = 1; step <= Armament.VALUES.length; step++) {
            Armament next = Armament.VALUES[Math.floorMod(
                    now.ordinal() + step * direction, Armament.VALUES.length)];

            if (next.exists(this)) {
                this.entityData.set(DATA_ARMAMENT, next.ordinal());
                // 架台へ入り直したら、送りなら先頭の弾種から、戻しなら末尾から。そうしないと、一度端まで
                // 送った架台は二度と反対の端を通らず、切り替えが一巡しても戻ってこない弾種が残る。
                if (direction > 0) {
                    Magazine.rewind(this, next);
                } else {
                    Magazine.wind(this, next);
                }

                return;
            }
        }
    }

    /** シーカーが捉えている対象。全側から見た値で、無ければ null。 */
    @Nullable
    public Entity getSeekerTarget() {
        int id = this.entityData.get(DATA_LOCK_TARGET);

        return id < 0 ? null : this.level().getEntity(id);
    }

    /** ロックの進行度。0〜1で、1がロック成立、それ未満は捕捉中。 */
    public float getSeekerProgress() {
        return this.entityData.get(DATA_LOCK_PROGRESS);
    }

    /** シーカーが目標を捕捉済みか（誘導弾に行き先があるか）。 */
    public boolean isSeekerLocked() {
        return this.getSeekerProgress() >= 1.0F && this.entityData.get(DATA_LOCK_TARGET) >= 0;
    }

    // ------------------------------------------------------------------
    // 座標へ据える発射機
    // ------------------------------------------------------------------

    /**
     * この車両の筒に入っているのが、シーカーではなく<em>座標</em>へ飛ぶ弾か。
     *
     * <p>兵装ファイルが答える（{@link WeaponDefinition.Guidance.Seeker#POINT}）。乗員の操作も計器も発射条件も
     * この1つの問いで分かれるので、その分岐は全部ここを読む。積んでいる弾で戦い方が変わるのであって、車両の
     * 名前で変わるのではない——同じ筒に別の弾を入れたパックの車両も、書き足す物なしにこちらの手順で動く。
     */
    public boolean laysPoint() {
        return this.seeker() == WeaponDefinition.Guidance.Seeker.POINT;
    }

    /**
     * この車両の発射機が、シーカーの捕捉ではなく<em>据えた点</em>へ弾を送るか。
     *
     * <p>{@link #laysPoint} より広い問い。座標を打ち込む物（POINT）と、照準線を追わせる物（BEAM）の両方が
     * ここに入る。どちらも {@link #designate} が置いたマークを弾に渡すので、目標の持ち方は同じだ——違うのは
     * 誰がその点を決めるか（乗員が盤で／照準そのものが毎tick）だけである。
     *
     * <p><b>{@code LASER} は入らない。</b>{@link WeaponDefinition.Guidance.Seeker#laid()} には入るが、あちらは
     * 機体の話だ——光点を当て続けるのは照準ポッドであり、それを積んでいる車両はこの MOD に1台も無い。だから
     * 車両に載ったレーザー誘導弾は従来どおりシーカーで捕捉する。ここで {@code laid()} をそのまま使うと、
     * 誰も当てていない光点を待って永遠に撃てない発射機ができる。
     */
    public boolean aimsAtPoint() {
        WeaponDefinition.Guidance.Seeker seeker = this.seeker();

        return seeker == WeaponDefinition.Guidance.Seeker.POINT
                || seeker == WeaponDefinition.Guidance.Seeker.BEAM;
    }

    /** 発射筒に入っている弾のシーカー種別。積んでいないか誘導を持たなければ null。 */
    @Nullable
    private WeaponDefinition.Guidance.Seeker seeker() {
        WeaponDefinition missile = this.getStats().launcher().missile()
                .map(Definitions::weapon).orElse(null);

        return missile == null ? null
                : missile.guidance().map(WeaponDefinition.Guidance::seeker).orElse(null);
    }

    /**
     * 発射機が据えている物。無ければ null。
     *
     * <p>機体の照準ポッドが保持する物とまったく同じで、実体も同じ {@link DesignationEntity} だ。この MOD で
     * 誘導される物は全てエンティティへ向かうので、座標を狙うという操作も「そこにマーカーを1つ置く」ことに
     * なる。だからミサイル側に足す物は何も無い——渡された物へ飛ぶ、いつもの弾のままである。
     */
    @Nullable
    public Entity getDesignated() {
        int id = this.entityData.get(DATA_DESIGNATED);

        if (id < 0) {
            return null;
        }

        Entity held = this.level().getEntity(id);

        return held != null && held.isAlive() ? held : null;
    }

    /**
     * この車両が今、据えた点を1つ持っているか。<em>その点がどこかは問わない。</em>
     *
     * <p>{@link #getDesignated} との違いが要点で、それは距離の問題だ。あちらは保持している物をこちら側の世界から
     * 引いてくるので、答えられるのはマーカーがこのクライアントへ届いている間だけ——{@code EntityTrackingMixin} が
     * 送るのは登録距離（{@code clientTrackingRange} 144 chunk ＝ 2304ブロック）までである。ところが弾道弾の盤が
     * 受け付ける座標は {@code lock_range} まで、Grim-2 では60000ブロックだ。26倍離れている。
     *
     * <p>だから「保持しているか」を「マーカーが見えるか」で答えると、遠くを指した瞬間に嘘になる。架台を起こすのは
     * 運転クライアント（{@link #tickTurret}）で、その判断が偽になれば架台は上がらず、上がらなければサーバーの
     * {@code TurretLauncher} は撃たない——盤で座標を入れて LOCK を押しても<em>何も起きない</em>。射程の大半で
     * 撃てない兵器になっていた。
     *
     * <p>こちらは保持そのものを問う。{@code DATA_DESIGNATED} は車両自身の同期データで、車両はどれだけ離れていても
     * 乗員の目の前にいる。据えた点の<em>座標</em>を要る者はいない——架台は方位を振らず（真上へ起きるだけ）、弾は
     * 発射時にサーバー側でマーカーを受け取る。要るのは「据えたか」の一語だけだ。
     */
    public boolean hasDesignation() {
        return this.entityData.get(DATA_DESIGNATED) >= 0;
    }

    /**
     * 発射機が座標を受け付ける水平距離（ブロック）。
     *
     * <p>ミサイルファイルの {@code guidance.lock_range} を読む。シーカーを持つ弾ではあれが「どこまで掴めるか」
     * だが、掴む物を持たないこの弾では「どこまで送れるか」になる——どちらにせよ、その弾が交戦できる距離を1つの
     * 数で言っている場所だ。盤も同じ数を見て、押す前に射程外だと言う（{@code LaunchPoint.withinReach}）。
     */
    public double launcherReach() {
        return this.getStats().launcher().missile()
                .map(id -> (double) Definitions.weapon(id).guidance()
                        .map(WeaponDefinition.Guidance::lockRange).orElse(0.0F))
                .orElse(0.0);
    }

    /** 据えた点。無ければ null。 */
    @Nullable
    public Vec3 getDesignatedPoint() {
        Entity held = this.getDesignated();

        return held == null ? null : held.position().add(0.0, held.getBbHeight() * 0.5, 0.0);
    }

    /**
     * 地上の一点へ発射機を据える。
     *
     * <p>座標へ飛ぶ弾を積んだ車両だけ。それ以外の発射機はシーカーで目標を取るので、据える点は持たないし、
     * 持たせれば「ロックしていないのに撃てる筒」になる。
     *
     * <p><b>据え直しは待ち時間を作る。</b>点を受け取るたび短い装填待ちを置くので、クリック2回が「据えて即
     * 撃つ」にはならない。実物が座標を入れてから撃てるようになるまでの間であり、ここでは誤射の防波堤でも
     * ある——弾道ミサイルは引き金の震え1回で出ていってよい物ではない。
     *
     * @param point 地上のどこか
     * @param estimated 点がブロック上で見えた物ではなく、クライアントの世界の外で算出された物か
     *                  （{@link com.ashvehicles.client.Terrain} 参照）
     */
    public boolean designate(@Nullable Vec3 point, boolean estimated) {
        if (point == null || this.isWrecked() || !this.aimsAtPoint()) {
            this.clearDesignation();

            return false;
        }

        // 射程の検査は打ち込まれた座標にだけ掛ける。照準線の先に置く点（BEAM）は弾が届く距離に置いた物で
        // あって乗員が選んだ場所ではないし、そもそも弾はそこへ行き着く前に何かへ当たる。
        if (this.laysPoint()
                && point.subtract(this.position()).horizontalDistance() > this.launcherReach()) {
            this.clearDesignation();

            return false;
        }

        // 高さがまだ分からない座標には、真下を向いた視線を持たせる。機体の指示が使う斜めの視線ではない
        // ——あちらはポッドが実際に地面を追った線なので、降ろすと同時に手前へ引き戻すのが正しい補正だが、
        // こちらは乗員が盤に打ち込んだ2つの数であり、その X と Z は動かしてはならない。真下なら、マークは
        // 自分の下に地面が現れたとき垂直にだけ降りる。DesignationEntity#settle 参照。
        Vec3 sight = estimated ? new Vec3(0.0, -1.0, 0.0) : null;

        if (this.marker == null || !this.marker.isAlive()) {
            this.marker = DesignationEntity.at(this.level(), point, sight);
            this.level().addFreshEntity(this.marker);
        } else {
            this.marker.hold(point, sight);
        }

        this.entityData.set(DATA_DESIGNATED, this.marker.getId());

        // 据え付けの間も、打ち込まれた座標にだけ。照準線は毎tick置き直される物なので、そのたびに待ちを
        // 入れれば発射機は永遠に撃てない。
        if (this.laysPoint()) {
            this.setMissileReload(Math.max(this.getMissileReload(), LAY_SETTLE_TICKS));
        }

        return true;
    }

    /** 据えていた点を捨てる。 */
    public void clearDesignation() {
        if (this.marker != null) {
            this.marker.discard();
            this.marker = null;
        }

        this.entityData.set(DATA_DESIGNATED, -1);
    }

    /**
     * 据えていた点から手を離す。ただし点そのものは消さない。
     *
     * <p>撃った直後の発射機がすること。弾はもう座標を持って飛んでいるので、発射機の側に据え続ける理由は無く
     * ——架台を畳んで走り去るのが正しい——それでも弾の行き先を消してよいわけではない。だから保持を降りるだけ
     * にして、マーク自体は飛んでいる弾に持たせる（{@code RocketEntity.holdMark}）。
     *
     * <p>{@link #clearDesignation} との違いはそこだけだ。あちらは乗員が「やめた」と言う経路なので、行き先ごと
     * 消える。
     */
    public void releaseDesignation() {
        this.marker = null;
        this.entityData.set(DATA_DESIGNATED, -1);
    }

    /**
     * 保持1tick分。マーカーへ「まだ保持者がいる」と伝え、保持できなくなった点は捨てる。
     *
     * <p>これが無いとマーカーは数秒で自ら諦める——tickの合間に車両が破壊された場合の後始末だ。
     * {@link DesignationEntity} 参照。
     */
    private void tickDesignation() {
        if (this.entityData.get(DATA_DESIGNATED) < 0) {
            return;
        }

        if (this.isWrecked() || !this.aimsAtPoint() || this.getDesignated() == null) {
            this.clearDesignation();

            return;
        }

        if (this.marker != null) {
            this.marker.held();
        }
    }

    /**
     * シーカー本体。探す対象は発射筒の中身が決めるので発射筒と同居する。意味を持つのはサーバーのみで、
     * 他の側は上の3つの値を読む。
     */
    @Override
    public TargetLock lock() {
        return this.launcher.lock();
    }

    /**
     * tick間の任意時点における砲身の後座量（0〜1）。
     *
     * <p>送信ではなく装填カウンタから算出する。カウンタが全てを語っているからだ——発砲tickに最大値を取り
     * そこから下がるので、「いつ撃ったか」という1つの値から両方が作れる。弾が出た瞬間に後座し、後座時間を
     * かけて復座する。それが後座の見え方であり、復座が遅い側の半分だ。
     */
    /**
     * 走る車両の周りの細かい演出。走行の砂埃、排気煙、発砲の爆風、損傷の煙と火。全部クライアントだけで撒く。
     *
     * <p>発砲は装填カウンタが跳ね上がった tick として読む。{@link #getRecoil} と同じ値で、送信を足さない。
     */
    private void spawnDriveEffects() {
        int reload = this.getReload();
        boolean fired = reload > this.reloadSeen;
        this.reloadSeen = reload;

        RandomSource random = this.level().random;
        double half = Math.max(this.getBbWidth() * 0.5, 0.8);

        // 損傷。残骸も燃え続ける。
        float health = this.isWrecked() ? 0.0F : this.getHealthFraction();

        if (health < SMOKING_HEALTH && random.nextFloat() < 0.6F) {
            float damage = 1.0F - health / SMOKING_HEALTH;
            Vec3 top = this.position().add(random.nextGaussian() * half * 0.4, this.getBbHeight() * 0.8,
                    random.nextGaussian() * half * 0.4);
            int grey = damage > 0.6F ? 0x1E1C1A : 0x55524E;

            this.level().addParticle(ModParticles.BLAST_SMOKE.get().of(grey, 0.8F + damage * 1.4F),
                    top.x, top.y, top.z, random.nextGaussian() * 0.02, 0.08 + damage * 0.08,
                    random.nextGaussian() * 0.02);

            if (health < BURNING_HEALTH && random.nextFloat() < 0.5F) {
                this.level().addParticle(ModParticles.FIRE.get().of(0xFFA040, 0.6F + damage * 0.6F),
                        top.x, top.y - 0.3, top.z, 0.0, 0.04, 0.0);
            }
        }

        if (this.isWrecked()) {
            return;
        }

        double speed = Math.abs(this.getSpeed());
        boolean ship = this.getStats().isShip();

        // 地面の色。船は水面。
        BlockPos below = BlockPos.containing(this.getX(), this.getY() - 0.2, this.getZ());
        BlockState surface = WorldShape.stateAt(this.level(), below);
        // 砂埃は下のブロックの色にしない（Effects.DUST の注記と同じ理由）。空気（地図の色 0）の上では立たない。
        int ground = ship || !surface.getFluidState().isEmpty() ? SPRAY_COLOUR
                : surface.getMapColor(this.level(), below).col == 0 ? 0
                : com.ashvehicles.particle.Effects.DUST;

        if (ground != 0) {
            this.dustColour = com.ashvehicles.particle.Effects.settle(this.dustColour, ground);
            ground = this.dustColour;
        }

        // 走行の砂埃。車体の後ろ両側、左右の足回りから。
        if (speed > DUST_SPEED && ground != 0 && (this.onGround() || ship)) {
            double strength = Math.min((speed - DUST_SPEED) / 0.6, 1.0);
            // 足元から立つ薄い埃であって土煙の壁ではない。全速でも 1 tick に1粒ほど。
            int puffs = (int) (strength * 1.2 + random.nextDouble() * 0.6);
            TintedParticleOption dust = ModParticles.BLAST_SMOKE.get().of(ground, (float) (0.3 + strength * 0.4));
            Vec3 back = Attitude.nose(this.attitude).scale(-Math.signum(this.getSpeed()));

            // 船は艦尾の外から。幅の半分では長い船体の中ほどになり、しぶきが甲板を包む。
            double aft = ship ? this.getStats().suspension().contactLength() * 0.5 + 1.0 : half;

            for (int i = 0; i < puffs; i++) {
                int side = random.nextBoolean() ? 1 : -1;
                Vec3 at = this.position().add(Attitude.toWorld(this.attitude,
                        new Vec3(side * half * 0.8, 0.2, 0.0))).add(back.scale(aft));

                this.level().addParticle(dust, at.x, at.y, at.z,
                        back.x * 0.05 + random.nextGaussian() * 0.03, 0.03 + random.nextDouble() * 0.04,
                        back.z * 0.05 + random.nextGaussian() * 0.03);
            }
        }

        // 排気。踏み込んでいる間と、走り出す瞬間に濃く吹く。
        float drive = Math.abs(this.getInput().drive());
        double accel = Math.abs(speed - this.speedSeen);
        this.speedSeen = speed;
        float exhaust = Math.min(0.15F + drive * 0.4F + (float) (accel * 20.0), 1.0F);

        if (this.hasExhaust() && random.nextFloat() < exhaust) {
            Vec3 pipe = this.position().add(Attitude.toWorld(this.attitude,
                    new Vec3(0.0, this.getBbHeight() * 0.6, -half)));

            this.level().addParticle(ModParticles.MOTOR_SMOKE.get().of(EXHAUST_COLOUR, 0.4F + exhaust * 0.6F),
                    pipe.x, pipe.y, pipe.z,
                    random.nextGaussian() * 0.02, 0.05 + exhaust * 0.05, random.nextGaussian() * 0.02);
        }

        // 発砲の爆風が銃口の下の地面から輪になって巻き上げる砂埃。銃口の煙は全ての銃と同じく
        // client.GunSmoke が弾から撒く（ここでも撒くと主砲だけ二重になっていた）。
        if (fired) {
            Vec3 muzzle = this.getMuzzle(1.0F);
            double ground0 = this.getY();

            if (ground != 0 && muzzle.y - ground0 < 4.0) {
                TintedParticleOption dust = ModParticles.BLAST_SMOKE.get().of(ground, 1.4F);

                for (int i = 0; i < 14; i++) {
                    double angle = random.nextDouble() * Math.PI * 2.0;
                    double cos = Math.cos(angle);
                    double sin = Math.sin(angle);

                    this.level().addParticle(dust, muzzle.x + cos * 0.5, ground0 + 0.2, muzzle.z + sin * 0.5,
                            cos * 0.35, 0.02 + random.nextDouble() * 0.03, sin * 0.35);
                }
            }
        }
    }

    public float getRecoil(float partialTick) {
        GroundVehicleDefinition.Armament armament = this.getStats().armament();

        // 主砲の無い車両は装填 0 のままで、「撃った直後」と読めてしまい反動が毎tick繰り返される。
        if (!armament.exists()) {
            return 0.0F;
        }
        int ticks = Math.max(armament.recoilTicks(), 1);
        int loading = this.gun.reloadTicks();
        float since = loading - (this.getReload() - partialTick);

        if (since < 0.0F || since >= ticks) {
            return 0.0F;
        }

        return 1.0F - since / ticks;
    }

    public GroundVehicleInput getInput() {
        return this.input;
    }

    public void setInput(GroundVehicleInput input) {
        this.input = input;
    }

    /** 車首方向の速度（ブロック/tick）。どの側から問われても答える。 */
    public float getSpeed() {
        return this.isControlledByLocalInstance() ? this.speed : this.entityData.get(DATA_SPEED);
    }

    /**
     * ハンドルの切れ量（-1〜1）。どの側から問われても答える。
     *
     * <p>運転側は自分の入力を他より1tick早く知る。他の側へは送られるので、推測ではなく1tick遅れの同じ値だ。
     * 速度と同じ仕組みで、同じ理由。
     */
    public float getSteerInput() {
        return this.isControlledByLocalInstance() ? this.input.steer() : this.entityData.get(DATA_STEER);
    }

    /**
     * tick間の任意時点における操舵輪の切れ角（度）。右が正。ファイルで操舵輪を指定していない車両——つまり
     * 全ての装軌車両——では常に0。
     */
    public float getSteerAngle(float partialTick) {
        return Mth.lerp(partialTick, this.steerAngleO, this.steerAngle);
    }

    /**
     * tick間の任意時点における、バネ上の車体の変位。
     *
     * <p>読むのは車両を描く側と乗員の視点だけ。当たり判定・照準・接地位置がいずれも剛体車体から求められ
     * これを見ない理由は {@link Ride} 参照。
     */
    public Ride getRide(float partialTick) {
        Ride ride = this.springs.at(partialTick);
        float planted = this.planted();

        // 架台を立てている間、車体はバネの上で揺れない。実物が発射前に張り出すジャッキであり、それを踏まえて
        // 見れば、ここでの「揺れる」は絵として間違っている——バネの動きは車体の中心・地面の高さを支点に模型
        // 全体を傾けるので（{@code GroundVehicleRenderer.applyBodyMotion}）、7ブロックの筒を垂直に立てると
        // その先端は数度の傾きで大きく横へ振れる。車体が揺れているのではなく、筒が横滑りしているように見える。
        //
        // 起き上がる分だけ滑らかに止める。据えた瞬間に固まるのではなく、架台が立つのに合わせて車体が落ち着く
        // ——ジャッキが降りていく絵として読める。
        return this.rock(planted <= 0.0F ? ride : Ride.between(ride, Ride.LEVEL, planted), partialTick);
    }

    /**
     * 発砲の反動で車体をバネの上に沈める。
     *
     * <p><b>車両は動かない。</b> 60トンの装軌車体は砲を撃っても目に見えて動かないし、撃つたび後ろへ滑る
     * 車体は重量感ではなく不具合に見える。だが車体はトーションバーの上で確かに<em>座る</em>——それがこれだ。
     *
     * <p>地面が与える揺れと同じ変位に足す。だから走行装置は {@code GroundVehicleModel.plant} と
     * {@link com.ashvehicles.client.model.TrackBelt} が地面へ戻す分だけ元の位置に留まり、その上で車体だけが
     * 傾く。段差を越えるときの動きと同じ経路を通っており、実物の反動もまさに同じバネが受ける。
     *
     * <p>砲の向いている方へ倒れる。前を向いた砲は車首を上げ、真横を向いた砲は車体を反対側へ傾ける。
     * 斜め向きの砲はその両方を、成分の分だけ。
     *
     * <p>状態を持たない。装填カウンタが発砲した瞬間を既に知っており（{@link #getRecoil} 参照）、砲身の
     * 後座を描いているのと同じ値だ。だから揺れは後座と正確に同じ時間だけ続き、同時に収まる。
     */
    private Ride rock(Ride ride, float partialTick) {
        float recoil = this.getRecoil(partialTick);
        float rock = this.getStats().armament().rockDegrees();

        if (recoil <= 0.0F || rock <= 0.0F) {
            return ride;
        }

        Vec3 aim = this.getAimDirection(partialTick);
        Vec3 nose = this.headingVector();
        // 車体の右手。方位を4分の1回した向きで、砲が真横を向いているかを測るのに要る。
        Vec3 right = new Vec3(-nose.z, 0.0, nose.x);
        float swing = rock * recoil;

        // 車首を上げるのは正のピッチ。右へ撃った車体は左へ傾き、それは負のリーンだ。どちらの符号も
        // GroundVehicleRenderer.applyBodyMotion が読む向きに合わせてある。
        return new Ride(ride.heave(),
                ride.pitch() + swing * (float) aim.dot(nose),
                ride.lean() - swing * (float) aim.dot(right));
    }

    /**
     * 架台がどれだけ立っているか。0で寝ており、1で立ち切っている。起立する発射機を持たない車両では常に0。
     *
     * <p>{@link #getRide} が「車体を揺らさない度合い」として読む。仰角そのものから出すので、状態を持たずに
     * 済むし、据えた・解除したの両方向で自動的に正しい向きへ動く。
     */
    private float planted() {
        // 安い問いから順に。{@link #laysPoint} は兵装ファイルを引くので、そこまで来るのは実際に発射筒を
        // 積んでいて、しかも架台が上がっている車両だけにする。ここは毎フレーム、車両ごとに数回通る。
        float pitch = this.getGunPitch(1.0F);

        if (pitch <= 0.0F || !this.getStats().launcher().exists() || !this.laysPoint()) {
            return 0.0F;
        }

        float upright = this.getStats().turret().elevation();

        return upright <= 0.0F ? 0.0F : Mth.clamp(pitch / upright, 0.0F, 1.0F);
    }

    /** エンジンの負荷（0〜1）。エンジン音のピッチはここから。 */
    public float getEngineNote() {
        // 乾いたタンクは音を止める。燃料の消費もこの値から出るので、空の車両が消し続けることも無くなる。
        if (this.isOutOfFuel()) {
            return 0.0F;
        }

        float max = Math.max(this.getStats().powertrain().maxSpeed(), STANDSTILL);

        return Mth.clamp(Math.abs(this.getSpeed()) / max, 0.0F, 1.0F);
    }

    @Override
    public VehicleChassis.Fuel fuelSetup() {
        return this.getStats().powertrain().fuel();
    }

    /** 補間せず車両を向ける。設置時や読み戻し時用。 */
    public void snapAttitude(float heading, float pitch, float bank) {
        this.heading = heading;
        this.hullPitch = pitch;
        this.hullBank = bank;
        this.attitude = this.buildAttitude();
        this.attitudeO = new Quaternionf(this.attitude);
        this.entityData.set(DATA_ATTITUDE, new Quaternionf(this.attitude));
        this.setYRot(heading);
        this.setXRot(-pitch);
        this.yRotO = heading;
        this.xRotO = -pitch;
    }

    /**
     * 車首方向の速度は {@code speed} が持ち、{@code deltaMovement} が tick をまたいで持つのは横滑りと落下だけ
     * （{@link #travel}）。構造物の動きのうち車首方向の分は {@code speed} へ足す。宙にいる間は駆動系が速度に
     * 触らないので、甲板の縁から飛び出した車体は構造物の速度を乗せたまま放物線を描く。
     */
    @Override
    public void leaveDeck(Vec3 shift) {
        Vec3 forward = this.headingVector();
        double along = shift.x * forward.x + shift.z * forward.z;

        super.leaveDeck(new Vec3(shift.x - forward.x * along, shift.y, shift.z - forward.z * along));
        this.speed += (float) along;
    }

    /** 姿勢は方位から組み直されるので、方位も一緒に回す。VehicleEntityBase.turnWithDeck 参照。 */
    @Override
    public void turnWithDeck(float degrees) {
        super.turnWithDeck(degrees);
        this.heading = Mth.wrapDegrees(this.heading + degrees);
    }

    /** 運転クライアントの報告を元にサーバーで適用する。 */
    public void reportState(Quaternionf hull, float travelSpeed, float turret, float gun) {
        if (this.level().isClientSide) {
            return;
        }

        this.attitude = new Quaternionf(hull).normalize();
        this.entityData.set(DATA_ATTITUDE, new Quaternionf(this.attitude));
        this.heading = Attitude.heading(this.attitude);
        this.hullPitch = -Attitude.elevation(this.attitude);
        this.hullBank = Attitude.bank(this.attitude);
        this.speed = travelSpeed;
        this.entityData.set(DATA_SPEED, travelSpeed);
        this.setTurret(turret, gun);
        this.hullPitch -= this.hullLay();
    }

    /** 同上に砲塔と砲を加えた版。戦車で見える物の大半はこれ。 */
    @Override
    public void poseForDrawing(Quaternionf hull, float turret, float gun) {
        super.poseForDrawing(hull, turret, gun);

        this.turretYaw = Mth.wrapDegrees(turret);
        this.turretYawO = this.turretYaw;
        this.gunPitch = gun;
        this.gunPitchO = gun;
    }

    public float getTurretYaw(float partialTick) {
        return Mth.rotLerp(partialTick, this.turretYawO, this.turretYaw);
    }

    public float getGunPitch(float partialTick) {
        // 車体固定の砲は車体に対して動かない。俯仰は buildAttitude が車体の傾きとして出す。
        return this.getStats().turret().hullElevation() ? 0.0F : this.getElevation(partialTick);
    }

    /** 照準が今取っている俯仰角。車体で俯仰する車両では砲ではなく車体の傾き。 */
    public float getElevation(float partialTick) {
        return Mth.lerp(partialTick, this.gunPitchO, this.gunPitch);
    }

    /** 車体の傾きのうち、地面ではなく照準が作っている分（度）。 */
    private float hullLay() {
        return this.getStats().turret().hullElevation() ? this.gunPitch : 0.0F;
    }

    /**
     * 架台が今出している速さ。その車両の全速を1とした割合（0〜1）で、旋回と俯仰の大きい方。
     *
     * <p>音のためにある（{@link com.ashvehicles.client.sound.TurretSounds}）。<b>命令ではなく効きを問う。</b>
     * 命令を持っているのは架台を回している1者だけ——運転席のクライアント、あるいは牽引砲ならサーバー——で、
     * 他の全員は報告された角へ寄せているだけだ（{@link #tick} 参照）。どのクライアントでも同じ答えが出せる
     * のは「前tickから何度動いたか」の方であり、そして架台の音を聞く価値があるのは主に外に立っている者だ。
     *
     * <p>寄せは指数的なので、他人の車両では振り終わりに短い尾が残る。音としてはフェードアウトそのもので、
     * ちょうど惰性のように聞こえるので直していない。
     *
     * <p><b>割合にしてあるのは、この値が音量と音程の両方になるからだ。</b>度/tick のままでは、旋回の遅い
     * 榴弾砲が常に小さく、パーンツィリが常に全開になる——どちらもその架台にとっては同じ「全速」である。
     */
    public float getSlewEffort() {
        GroundVehicleDefinition.Turret turret = this.getStats().turret();

        return Math.min(1.0F, Math.max(
                slewEffort(Mth.wrapDegrees(this.turretYaw - this.turretYawO), turret.traverseRate()),
                slewEffort(this.gunPitch - this.gunPitchO, turret.elevationRate())));
    }

    /** 1tickで動いた角を、その軸の全速に対する割合へ。振れない軸は常に0。 */
    private static float slewEffort(float moved, float limit) {
        return limit > 0.0F ? Math.abs(moved) / limit : 0.0F;
    }

    /**
     * ワールド座標での砲身の指向。
     *
     * <p>組み付け順に3つの回転を重ねる。車体は地面が決める姿勢で寝て、砲塔は車体上で旋回し、砲は砲塔内で
     * 俯仰する。互いに右から掛けるので、各回転は1つ前が残した座標系で作用する——だから車首から左20度に据えた
     * 砲は、車体が斜面を横切っても左20度のままで、ワールド内で振り回されない。
     */
    @Override
    public Vec3 getAimDirection(float partialTick) {
        return Attitude.nose(this.aim(partialTick));
    }

    private Quaternionf aim(float partialTick) {
        return new Quaternionf(this.getAttitude(partialTick))
                .rotateY(-this.getTurretYaw(partialTick) * DEG_TO_RAD)
                .rotateX(-this.getGunPitch(partialTick) * DEG_TO_RAD);
    }

    /**
     * ワールド座標での銃口位置。点が1つで足りる用途のために第1砲身を返す——弾着マークのように「どこから
     * 出るか」を1点で言えば済む物には、2本目を渡す先が無い。
     */
    public Vec3 getMuzzle(float partialTick) {
        return this.getMuzzle(0, partialTick);
    }

    /**
     * ワールド座標での、この砲架の銃口の1つ。
     *
     * <p>固定点ではなく耳軸＋長さから組む。砲身は振れるからだ。耳軸は砲塔上の一点で砲塔と共に回り、銃口は
     * そこから現在の砲の指向へ砲身長だけ進んだ位置になる。固定点1つでは、ある俯仰角で正しく他の全てで狂う。
     *
     * <p>1つの砲架の全砲身は同じ方向に据えられる——それが「1つの砲架」の意味だ——ので、違うのは起点と、その
     * 線上でどこまで伸びるかだけ。{@link GroundVehicleDefinition.Barrel} 参照。以下2つの構成に対応する。
     *
     * <p>1つの砲架に2本の砲身がある場合、それらは俯仰の耳軸を挟んで両側に位置し、耳軸と共に上下する——だから
     * ここで同軸機銃と全く同様に耳軸周りに揺らす。砲腔の上にある砲身は、砲架が上がってもずり落ちず、どの
     * 俯仰角でも上にあり続ける。
     *
     * <p>同じ射撃指揮下の第2砲架——軍艦の後部砲塔——は自前の耳軸で俯仰し、記述もその耳軸で行う。揺らす相手が
     * 無く、前部砲塔の耳軸周りに揺らせば船の全長分振り回してしまう。よって自前の旋回輪を指定した砲身はその場に
     * 置かれ、その旋回輪の周りを回るだけになる。
     */
    public Vec3 getMuzzle(int barrel, float partialTick) {
        GroundVehicleDefinition.Armament armament = this.getStats().armament();

        return this.getBreech(barrel, partialTick).add(this.getAimDirection(partialTick)
                .scale(armament.barrel(barrel).lengthOr(armament.barrelLength())));
    }

    /**
     * ワールド座標での、この砲身の付け根——砲身の線が始まる点。銃口はここから指向の向きへ砲身長だけ先にある。
     *
     * <p>砲を「ある点へ向ける」なら、角はここから測る（AI の砲手、{@link #tickTurret}）。車両の原点から測った
     * 角へ据えると、砲身は耳軸の高さぶん平行にずれた線を向き、狙った点の上を通る。
     */
    public Vec3 getBreech(int barrel, float partialTick) {
        GroundVehicleDefinition.Barrel one = this.getStats().armament().barrel(barrel);
        Vec3 seat = one.ring().isPresent() ? one.trunnion() : this.onGun(one.trunnion(), partialTick);
        Vec3 ring = one.ringOr(this.getStats().turret().ring());

        return this.position().add(Attitude.toWorld(this.getAttitude(partialTick),
                this.onRing(seat, ring, partialTick)));
    }

    /** 主兵装が持つ砲身数。1本ずつ順に撃つ。 */
    public int getBarrelCount() {
        return this.getStats().armament().barrelCount();
    }

    /**
     * 砲塔上の一点を車両自身の座標系で表し、砲塔の旋回量だけ旋回輪周りに回した位置。
     *
     * <p>車両座標系（x が右、z が車首方向）で測るので、砲塔を右へ回すと旋回輪の前方にあった点は右側へ運ばれる。
     */
    private Vec3 onTurret(Vec3 offset, float partialTick) {
        return this.onRing(offset, this.getStats().turret().ring(), partialTick);
    }

    /**
     * 同じ処理を、車両自身ではなく呼び出し側が指定した旋回輪の周りで行う版。
     *
     * <p>1つを除く全ての砲架は車両自身の旋回輪を使う。別物が要るのは同じ射撃指揮で据えられる第2砲架だ——
     * 軍艦の後部砲塔は前部と同じ方位へ回るが、回るのは自分のバーベット周り。前部砲塔の旋回輪周りに回すと、
     * 船の反対端に取り付けた砲身を描いてしまう。
     */
    private Vec3 onRing(Vec3 offset, Vec3 ring, float partialTick) {
        Vec3 local = offset.subtract(ring);
        float radians = this.getTurretYaw(partialTick) * DEG_TO_RAD;
        double sin = Mth.sin(radians);
        double cos = Mth.cos(radians);

        return ring.add(new Vec3(
                local.x * cos + local.z * sin,
                local.y,
                -local.x * sin + local.z * cos));
    }

    /**
     * 砲上の一点を車両座標系で表し、砲の俯仰量だけ耳軸周りに揺らした位置——{@link #onTurret} と同じ考え方だが、
     * 旋回輪・水平面ではなく耳軸・垂直面で行う。
     *
     * <p>戻り値は砲塔の旋回前の座標系。砲は砲塔と共に回るので、砲塔が運ぶ他の点と同様、この後 {@link #onTurret}
     * で旋回輪周りに回す必要がある。
     */
    private Vec3 onGun(Vec3 offset, float partialTick) {
        Vec3 trunnion = this.getStats().armament().trunnion();
        Vec3 local = offset.subtract(trunnion);
        float radians = -this.getGunPitch(partialTick) * DEG_TO_RAD;
        double sin = Mth.sin(radians);
        double cos = Mth.cos(radians);

        return trunnion.add(new Vec3(
                local.x,
                local.y * cos - local.z * sin,
                local.y * sin + local.z * cos));
    }

    /**
     * 砲塔上の一点をワールド座標へ。旋回量だけ旋回輪周りに回し、次に車体姿勢を通す。車体に固定ではなく砲塔と
     * 共に回る物のため——とりわけ車長視点は砲塔上面のハッチから覗き、砲塔の行く所へ行く。砲塔の無い車両は
     * 回す物が無いので、点は単に車体上に乗る。
     */
    public Vec3 turretToWorld(Vec3 offset, float partialTick) {
        return this.toWorld(this.getStats().turret().exists() ? this.onTurret(offset, partialTick) : offset,
                partialTick);
    }

    /**
     * 砲上の一点をワールド座標へ。俯仰量だけ耳軸周りに揺らし、旋回量だけ旋回輪周りに回し、車体姿勢を通す。
     * 砲塔固定物に対する {@link #turretToWorld} と同じ役割を、砲身固定物に対して果たす——同軸機銃の銃口が
     * まさにそれで、「同軸」である理由そのものだ。
     */
    public Vec3 gunToWorld(Vec3 offset, float partialTick) {
        return this.turretToWorld(this.onGun(offset, partialTick), partialTick);
    }

    /** 砲上の一点を車体の座標系へ。姿勢は通さない。車体の上に物を描く側が使う。 */
    /** 主砲塔に載っている点を、車体の座標で今の位置へ。 */
    public Vec3 turretToHull(Vec3 offset, float partialTick) {
        return this.getStats().turret().exists() ? this.onTurret(offset, partialTick) : offset;
    }

    public Vec3 gunToHull(Vec3 offset, float partialTick) {
        return this.onTurret(this.onGun(offset, partialTick), partialTick);
    }

    /**
     * tick間の任意時点における転輪の回転角（度）。
     *
     * <p>送信ではなく走行距離から算出する。全側が既に車速を知っており、車輪の位置を伝えるためだけに1tickに
     * 1パケット使うのは無駄だからだ。補間は2つの角度のブレンドではなく距離を進めて行う。全速の戦車の転輪は
     * 1tickでほぼ1回転するうえ、角度は折り返されるためだ。
     */
    public float getWheelAngle(float partialTick, boolean right) {
        float radius = Math.max(this.getStats().suspension().wheelRadius(), 0.05F);
        float distance = right
                ? Mth.lerp(partialTick, this.trackRightO, this.trackRight)
                : Mth.lerp(partialTick, this.trackLeftO, this.trackLeft);

        return distance / (float) (2.0 * Math.PI * radius) * 360.0F;
    }

    /** 回り続ける部品の角度（度）。誰も動かしていない車両と残骸では止まる。 */
    public float getSpin(float partialTick) {
        return Mth.rotLerp(partialTick, this.spinO, this.spin);
    }

    /**
     * シーカーの捕捉結果を同期データへ複製し、全側が描けるようにする。
     *
     * <p>毎tick無条件に行う。エンティティデータは実際に変化した物しか送らないので、同じ目標を捉え続ける
     * シーカーはコスト0であり、目標を失った側は次の走査を待たずそのtickで通知できる。
     */
    private void reportSeeker() {
        Entity target = this.launcher.lock().target();

        this.entityData.set(DATA_LOCK_TARGET, target == null ? -1 : target.getId());
        this.entityData.set(DATA_LOCK_PROGRESS, this.launcher.progress());
    }

    private void setTurret(float yaw, float pitch) {
        this.turretYaw = this.getStats().turret().clampYaw(yaw);
        this.gunPitch = pitch;
        this.entityData.set(DATA_TURRET_YAW, this.turretYaw);
        this.entityData.set(DATA_GUN_PITCH, this.gunPitch);
    }

    // ------------------------------------------------------------------
    // 基底クラスが地上車両に要求する物
    // ------------------------------------------------------------------

    @Override
    public VehicleChassis.Hitbox hitbox() {
        return this.getStats().hitbox();
    }

    @Override
    public VehicleChassis.Sound soundSetup() {
        return this.getStats().sound();
    }

    /** 音のうえでの推進方式。車両と艦はディーゼル1種で足りる。 */
    @Override
    public String engineClass() {
        return "tank";
    }

    /**
     * 車両の索敵手段。ほぼ全ての車両では無し。
     *
     * <p>戦車にレーダーは要らない。相手は地上の木立の中にいて、見つける手段は目視だ。このフィールドが存在する
     * のは、それ無しでは戦えない車両——数km上空を目視で追えない速度で飛ぶ目標を相手にする発射機——のため。
     */
    @Override
    public VehicleChassis.Radar radar() {
        return this.getStats().radar();
    }

    /**
     * 実際の速度ベクトル。車首方向のみ。装軌車両は向いている方へ進み、横滑りは1〜2tickで消える程度しかない。
     */
    @Override
    public Vec3 getVelocity() {
        return this.headingVector().scale(this.getSpeed());
    }

    @Override
    protected float health() {
        return this.getStats().hull().health();
    }

    /**
     * 戦車は装甲であり、その全ての箱もそうだ。車体、砲塔、スカート、走行装置いずれも厚みのある板であり、
     * どこに飛来した弾も弾かれうる——だから戦車は、撃ってくる相手へ正対させるのではなく、被弾方向へ向けて
     * 戦うのだ。
     */
    @Override
    public boolean isArmoured() {
        return true;
    }

    @Override
    public float armour() {
        return this.getStats().hull().armour();
    }

    @Override
    protected float damageTaken() {
        return this.getStats().hull().damageTaken();
    }

    @Override
    protected int declaredSalvage() {
        return this.getStats().hull().salvage();
    }

    @Override
    protected float explosionPower() {
        return this.getStats().hull().explosionPower();
    }

    @Override
    protected List<VehicleChassis.Seat> seats() {
        return this.getStats().hull().seats();
    }

    @Override
    protected VehicleChassis.CameraMount cameraMount() {
        return this.getStats().camera();
    }

    /**
     * 座席が別途指定しない限り、戦車の視点は砲塔上にある。砲塔上面から覗き砲と共に回るので、片側へ砲を据えた
     * 乗員はその側の地面を見る。船は逆で——艦橋は船体に固定され、砲はその下から旋回していく——砲塔が回っても
     * 視界は動かない。
     */
    @Override
    protected VehicleShape.Mount defaultEyeMount() {
        return this.getStats().isShip() ? VehicleShape.Mount.HULL : VehicleShape.Mount.TURRET;
    }

    /**
     * 乗員が世界を見る視点。そして、バネ上の車体変位が描画の外へ出ることを許される唯一の場所。
     *
     * <p>頭は走行装置ではなく車体に固定されているので、車体の行く所へ行く。制動で車首が沈めば下がり、コーナー
     * で車体が傾けば横へ振れ、段差ごとに上下する。ただし回転ではなく平行移動として——つまり視界は揺れるが乗員の
     * <em>照準</em>は揺れない。意図的だ。砲は乗員の視線で据えられるので、地形で照準が振られたら敵ではなく
     * サスペンションと戦うことになる。見える物は動き、狙っている物は動かない。
     */
    @Override
    protected Vec3 eyeToWorld(int seat, VehicleShape.Mount mount, Vec3 eye, float partialTick) {
        Vec3 seated = mount == VehicleShape.Mount.TURRET && this.getStats().turret().exists()
                ? this.onTurret(eye, partialTick)
                : eye;

        return this.toWorld(this.getRide(partialTick).carry(seated), partialTick);
    }

    /**
     * 箱の中心位置。ファイルが置いた場所を、砲塔上の箱なら旋回輪周りに回し、車体姿勢を通してワールドへ出す。
     */
    @Override
    protected Vec3 boxCentre(VehicleShape.Box box) {
        return this.position().add(Attitude.toWorld(this.attitude, this.mountOffset(box)));
    }

    /**
     * 箱が寝ている姿勢。車体姿勢、砲塔上なら旋回、さらに砲上にも乗るなら俯仰、最後に担い手の中での箱自身の
     * 角度、の順に重ねる。
     */
    @Override
    protected Quaternionf boxRotation(VehicleShape.Box box) {
        Quaternionf rotation = new Quaternionf(this.attitude);
        // 独立砲塔の箱は、車両自身の砲塔ではなくその砲塔の角で振れる。番号を書かない箱——単砲塔の車両では
        // 全部——は今までどおり車両自身の砲塔に乗る。
        int station = this.stationOf(box);
        float yaw = station < 0 ? this.turretYaw : this.turrets.yawOf(station, 1.0F);
        float pitch = station < 0 ? this.gunPitch : this.turrets.pitchOf(station, 1.0F);

        if (box.mount() == VehicleShape.Mount.TURRET || box.mount() == VehicleShape.Mount.GUN) {
            rotation.rotateY(-yaw * DEG_TO_RAD);
        }

        if (box.mount() == VehicleShape.Mount.GUN) {
            rotation.rotateX(-pitch * DEG_TO_RAD);
        }

        if (box.mount() == VehicleShape.Mount.RAMP) {
            rotation.mul(AircraftEntity.swingOf(new Vec3(this.getRampAngle(1.0F), 0.0, 0.0)));
        }

        return rotation.mul(box.orientation());
    }

    /**
     * その箱が乗っている独立砲塔の番号。車両自身の砲塔なら −1。
     *
     * <p>ファイルが存在しない番号を書いていても −1 に落ちる。車両自身の砲塔に乗った箱になるだけで、
     * 箱が消えたり車両が止まったりはしない。
     */
    private int stationOf(VehicleShape.Box box) {
        int station = box.stationIndex();

        return station >= 0 && station < this.turrets.count() ? station : -1;
    }

    /** 設置面積は箱から算出するので、鮮度は箱と同じ。 */
    @Override
    protected void onShapeChanged() {
        this.footprint = null;
    }

    /**
     * 現時点での車両座標系における箱の位置。車体上の箱はファイル通りの位置、砲塔上の箱は旋回量だけ旋回輪
     * 周りに回した位置、砲上の箱はまず俯仰量だけ耳軸周りに揺らし、その後は他の砲塔箱と同様に砲塔と共に回す。
     */
    private Vec3 mountOffset(VehicleShape.Box box) {
        if (box.mount() == VehicleShape.Mount.ELEVATOR) {
            return box.offset().subtract(0.0, this.getElevatorDrop(box.stationIndex(), 1.0F), 0.0);
        }

        int station = this.stationOf(box);

        if (station >= 0) {
            return switch (box.mount()) {
                case GUN -> this.turrets.carryGun(station, box.offset(),
                        this.turrets.trunnionOf(station), 1.0F);
                case TURRET -> this.turrets.carry(station, box.offset(), 1.0F);
                default -> box.offset();
            };
        }

        return switch (box.mount()) {
            case GUN -> this.onTurret(this.onGun(box.offset(), 1.0F), 1.0F);
            case TURRET -> this.onTurret(box.offset(), 1.0F);
            case RAMP -> AircraftEntity.onRamp(box.offset(), box.hinge(), this.getRampAngle(1.0F));
            // 倉の扉、ノズル、可変翼は車両には無いので、車体上の箱として扱う。
            default -> box.offset();
        };
    }

    /**
     * 全ての箱を、車体と（乗っていれば）砲塔が運んだ位置へ、両者が残した姿勢のまま配置する。車両が何に
     * 止められ、何の上に立ち、何に当たるかは全てこの箱で決まる——{@code Hitbox} 参照。これは MOD 自前の形状で
     * あって Minecraft の物ではない。
     */
    private void tickParts() {
        int stations = this.turrets.count();
        float[] moving = new float[3 + stations * 2 + this.elevator.length];

        moving[0] = this.turretYaw;
        moving[1] = this.gunPitch;
        moving[2] = this.getRampAngle(1.0F);

        for (int i = 0; i < stations; i++) {
            moving[3 + i * 2] = this.turrets.yawOf(i, 1.0F);
            moving[4 + i * 2] = this.turrets.pitchOf(i, 1.0F);
        }

        System.arraycopy(this.elevator, 0, moving, 3 + stations * 2, this.elevator.length);

        if (this.partsSettled(moving)) {
            this.carryStanders();

            return;
        }

        List<VehicleShape.Box> shape = this.getShape().boxes();

        for (int i = 0; i < this.parts.length; i++) {
            VehiclePart part = this.parts[i];

            if (i >= shape.size()) {
                // リロードで定義が短くなり、ファイルがもう記述しなくなった箱。元の位置に空中で残さず、
                // 車体内部へ畳み込む。
                part.fold(this.position());

                continue;
            }

            VehicleShape.Box box = shape.get(i);


            part.place(this.hitbox(box));
        }

        this.notePlacement();
        this.carryStanders();
    }

    // ------------------------------------------------------------------
    // tick 処理
    // ------------------------------------------------------------------

    @Override
    public void tick() {
        if (this.getHurtTime() > 0) {
            this.setHurtTime(this.getHurtTime() - 1);
        }

        super.tick();

        this.attitudeO = new Quaternionf(this.attitude);
        this.turretYawO = this.turretYaw;
        this.gunPitchO = this.gunPitch;
        this.trackLeftO = this.trackLeft;
        this.trackRightO = this.trackRight;
        this.spinO = this.spin;
        this.rampProgressO = this.rampProgress;
        this.rampProgress = Mth.approach(this.rampProgress, this.entityData.get(DATA_RAMP_OPEN) ? 1.0F : 0.0F,
                1.0F / Math.max(this.getStats().model().rampCycleTicks(), 1));
        this.tickElevators();
        this.rideDeck();

        // 独立砲塔は描く側全部で寄せる。据えるのはサーバーだけ（下の分岐）で、運転しているクライアントも
        // 例外ではない——砲手の視線を読めるのはサーバーしかないからだ。{@link TurretStations} 参照。
        if (this.level().isClientSide) {
            this.turrets.clientTick();
            this.spawnDriveEffects();
            this.smokeEngine();

            if (!this.isWrecked() && (this.isOperated() || this.isBotDriven())) {
                this.spin = Mth.wrapDegrees(this.spin + SPIN_RATE);
            }
        }

        // AI が動かしている車両は、この tick の操作をここで決める。人の操作がパケットで届くのと同じ位置
        // ——走る前、据える前、撃つ前——であり、これより下は人が運転している時とまったく同じ経路を通る。
        // 積まれている車両は走らないので、運ばれている間は手を離す。
        //
        // <b>運転席に人が座れば AI は手を離す。</b> 乗り込んだ者が舵を取り、降りればまた AI が走らせる
        // ——同じ車両を2人で奪い合う形にはしない。砲の狙い点も一緒に手放す。座っている砲手の視線より
        // 優先される狙い点があっては、砲塔が言うことを聞かない。
        if (!this.level().isClientSide && !this.isCargo() && this.getPilot() != null) {
            if (this.getControllingPassenger() instanceof Player) {
                this.botAim = null;
            } else {
                this.getPilot().tick();
            }
        }

        if (this.isCargo()) {
            // 積まれている間は走らないし、地面も読まない。位置を決めているのは運んでいる側であり、ここで
            // 自分の接地判定を回せば、毎tick機内の床と喧嘩したうえで負ける——運んでいる側は搭乗者を
            // 置き直す方の側だからだ。AircraftEntity.tickHold 参照。
            this.stowed();
        } else if (this.isControlledByLocalInstance()) {
            if (!this.drivenHere) {
                this.drivenHere = true;
                this.takeTip();
            }

            // 座席が空: ブレーキが掛かり惰性で停止する。運転手が降りた時点の動きを引き継ぎ、足元で急停止
            // したりはしない。残骸も同じ扱いが恒久化した物で——座る席がもう無い——被弾地点ではなく自分の
            // 履帯の上で止まる。
            //
            // AI が乗っている車両は席が空でも「空」ではない。運転しているのは上で tick したそちらであって、
            // ここで消せば AI は毎tick自分の操作を打ち消されることになる。
            if (this.isWrecked() || (!(this.getControllingPassenger() instanceof Player) && !this.isBot())) {
                this.input = GroundVehicleInput.PARKED;
            }

            this.holdPosition();
            this.driveTick();

            if (!this.level().isClientSide) {
                this.entityData.set(DATA_SPEED, this.speed);
            }
        } else {
            // 転がりは物理を回している側の物。手放したら忘れ、取り戻したときに姿勢から拾い直す。
            this.drivenHere = false;
            this.tipRoll.set(0.0, 0.0);
            this.tipPitch.set(0.0, 0.0);
            this.tipLift = 0.0;
            this.tickLerp();
            this.attitude = new Quaternionf(this.entityData.get(DATA_ATTITUDE));
            this.heading = Attitude.heading(this.attitude);
            this.hullPitch = -Attitude.elevation(this.attitude);
            this.hullBank = Attitude.bank(this.attitude);
            this.speed = this.entityData.get(DATA_SPEED);
            // 報告された角へ<em>寄せる</em>。そのまま代入してはいけない。
            //
            // <p>同期データが届くのは値が変わった時だけ、しかもエンティティの更新間隔ごとにまとめてだ。
            // 代入すると砲塔は「何tickも static、届いた tick に一気に跳ぶ」を繰り返す——運転している本人は
            // 毎tick自分で回しているので滑らかなのに、他の全員には小刻みに震えて見える。砲塔を眺めている
            // 側から報告されていた「カクつき」の正体はこれで、砲塔の動きが速いほど跳びも大きくなる。
            //
            // <p>指数的に寄せるので、届いた値が飛んでいても数tickで吸収され、届かない間も動き続ける。
            // 追い付く速さは砲塔の旋回速度とは無関係——これは機械の限界ではなく受信の粗さを均す処理であり、
            // 限界の方は既に運転側で掛かっている。
            float reportedYaw = this.entityData.get(DATA_TURRET_YAW);
            float reportedPitch = this.entityData.get(DATA_GUN_PITCH);

            this.turretYaw = Mth.wrapDegrees(this.turretYaw
                    + Mth.wrapDegrees(reportedYaw - this.turretYaw) * TURRET_CATCH_UP);
            this.gunPitch += (reportedPitch - this.gunPitch) * TURRET_CATCH_UP;
            // この側へ通知された速度から進める。運転側が自分の車輪を回しているのと同じ値だ。
            this.hullPitch -= this.hullLay();
            this.windTrack(this.speed);
        }

        // 砲はサーバー専任。航空機の弾と同じ理由で、発砲できるクライアントは弾を無から作り命中を主張できて
        // しまう。クライアントが送るのはトリガー、返ってくるのは装填カウンタ。
        if (!this.level().isClientSide) {
            // 無人車両はトリガーを引き続けない。入力は最後の運転手の報告値のまま届かなくなるので、押しっ放し
            // で降りた者がいると、そのままでは戦車が置かれている限り自動で撃ち続けてしまう。AI の車両は
            // 毎tick自分で置き直しているので、この心配が無い側にいる。
            if ((this.getControllingPassenger() == null && !this.isBot()) || this.isWrecked()) {
                this.input = GroundVehicleInput.PARKED;
            }

            // 車外の操作者も同じ理由で確かめる。あちらは降車という区切りを持たないので、居なくなったことに
            // 気付く手段は報告が途切れたことしかない。
            this.tickCrew();

            // 焼け落ちたトラックに荷台は無い。積み荷は自分の足で地面へ落ちる。
            if (this.isWrecked() && this.hasBed()) {
                this.getPassengers().stream().filter(VehicleEntityBase.class::isInstance).toList()
                        .forEach(Entity::stopRiding);
            }

            // 他の機体にぶつかった・押しているなら、その分を相手と分け合う。前の tick の速さと比べるので毎 tick 覚える。
            VehicleCollisions.tick(this, this.speedLastTick);
            this.speedLastTick = this.speed;

            // 焼け落ちた車体には装填する砲も、捜索するシーカーも、それらを向ける対象も無い。
            if (!this.isWrecked()) {
                // トリガーは乗員が選択中の兵装だけに届く。もう一方も tick は回り続ける。砲は選択の有無に
                // かかわらず装填を進めるし、シーカーは発射筒が選択されていなくても捜索を続ける——それが
                // 航空機へ「追尾されている」と警告する仕組みだ。TurretLauncher 参照。
                Armament selected = this.selected();
                // 引き金は2箇所から来る。乗員の操作入力と、車外に立っている操作者の左クリックだ。どちらで
                // あろうと砲にとっては同じ1つの引き金なので、ここで1つにまとめてから架台へ配る。
                boolean trigger = this.input.fire() || this.crewTrigger;

                this.gun.tick(trigger && selected == Armament.MAIN && !this.isBroken(ModuleHit.GUN));
                this.launcher.tick(trigger && selected == Armament.MISSILE, this.input.lock());
                // 同軸機銃は2択のどちらでもない。独自のトリガーを持ち同じ砲架で据えられるので、既に目標へ
                // 照準している砲手は主兵装を仕舞わずに掃射できる——同軸機銃の存在理由そのものだ。
                // 選択されていれば主トリガーでも撃つ。専用の引き金は残したままなので、機関銃を選んで
                // いない砲手も今まで通り掃射できる——同軸機銃の存在理由はそのままにして、切り替えでも
                // 選べるようにした形。
                this.coax.tick(this.input.coax()
                        || (trigger && selected == Armament.COAX));
                // 独立砲塔。据えるのも撃つのもここ1箇所で、運転手の引き金と砲手のパケットの両方が
                // 内側で解かれる。
                this.turrets.tick();
                this.reportSeeker();
                this.tickDesignation();
                this.getSensors().tick();
            }
        }

        // 全側で、車体ではなく運転手の入力から。DATA_STEER 参照。サーバーは誰かが読む前に受け取った値を
        // 公開するので、全側が同一の値で動く。
        if (!this.level().isClientSide) {
            this.entityData.set(DATA_STEER, this.input.steer());

            // 砲塔が動いた分・撃った分だけ写しを送る。持たない車両では一度も真にならない。
            if (this.turrets.consumeDirty()) {
                this.entityData.set(DATA_TURRETS, this.turrets.save());
            }
        }

        this.windSteering();
        // 車体を動かしうる全処理の後、全側で実行する。バネの挙動は車体が今どう変化したかから求めるので、
        // 前tickの車体を読む側はまだ来ていない段差への反応を描いてしまう。
        this.springs.tick(this.getStats(), this.speed, this.heading, this.getY(), this.hullPitch, this.hullBank,
                this.onGround());

        // 車体を動かしうる全処理の後に置くことで、壊すのは1tick前ではなく今めり込んでいる物になる。
        //
        // 積まれている間は壊さない。土手を割るのは自分で踏み込んだ車両の権利であって、輸送機の腹の中を
        // 運ばれている車両の物ではない——そのままでは、戦車を1台積んだ輸送機が超低空で山を掘り進む。
        if (!this.isCargo()) {
            this.crushBlocks();
        }
        this.settleDeck();
        this.tickParts();

        AABB whole = this.inKeel();

        try {
            this.checkInsideBlocks();
        } finally {
            this.setBoundingBox(whole);
        }
    }

    /**
     * 船の素の直方体を、中央の1ブロック角の柱にすり替える。返すのは元の箱。
     *
     * <p>ゲームは水と「中にいるブロック」を、素の直方体が覆う全ブロックを読んで調べる。20ブロック角の船では
     * 1隻で毎 tick 1万個を超え、100隻でゲームが止まった。船は自分の水面を自分で測るので、柱で足りる。
     */
    private AABB inKeel() {
        AABB whole = this.getBoundingBox();

        if (this.getStats().isShip()) {
            Vec3 middle = whole.getCenter();

            this.setBoundingBox(new AABB(middle.x - 0.5, whole.minY, middle.z - 0.5,
                    middle.x + 0.5, whole.maxY, middle.z + 0.5));
        }

        return whole;
    }

    @Override
    protected boolean updateInWaterStateAndDoFluidPushing() {
        AABB whole = this.inKeel();

        try {
            return super.updateInWaterStateAndDoFluidPushing();
        } finally {
            this.setBoundingBox(whole);
        }
    }

    /**
     * 貨物として積まれている1tick分。走行の代わりに置かれる。
     *
     * <p>やることは3つしかない。止まっていること、落ちていないこと、そして運んでいる機体と同じ姿勢で
     * 寝ていること。車体が水平のまま輸送機と一緒に上昇すると、機首上げの機内で戦車だけが水平に浮いて見える。
     *
     * <p>砲塔はここでは触らない。積まれた車両の砲は動いてよい——運ばれる戦車の砲手には、外を見て砲を向ける
     * 以外にすることが無いからだ。撃てるかどうかは砲の側の判断で、ここの話ではない。
     */
    private void stowed() {
        boolean onBed = this.getVehicle() instanceof GroundVehicleEntity truck && truck.hasBed();

        // 荷台は屋根の無い発射台なので砲手の引き金を残す。走らないのは driveTick を通らないから。
        if (!onBed) {
            this.input = GroundVehicleInput.PARKED;
        }

        this.speed = 0.0F;
        this.fallSpeed = 0.0;
        this.launched = false;
        this.setOnGround(true);
        this.setDeltaMovement(Vec3.ZERO);
        this.resetFallDistance();

        if (onBed) {
            // トラックは搭乗者より先に tick するので、今の姿勢から組めば旋回中も遅れない。荷台で横を向いた
            // 砲架の傾きも、車両の上軸で回すので斜面に沿う。
            VehicleEntityBase truck = (VehicleEntityBase) this.getVehicle();

            this.attitude = Attitude.rotate(new Quaternionf(truck.getAttitude()), 0.0F, 0.0F, this.getHoldYaw());
            this.heading = Attitude.heading(this.attitude);
            this.hullPitch = -Attitude.elevation(this.attitude);
            this.hullBank = Attitude.bank(this.attitude);
            this.setYRot(this.heading);
            this.setXRot(-this.hullPitch);
            this.tickTurret(this.getStats().turret());

            if (!this.level().isClientSide) {
                this.entityData.set(DATA_ATTITUDE, new Quaternionf(this.attitude));
                this.entityData.set(DATA_SPEED, this.speed);
            }

            return;
        }

        if (this.getVehicle() instanceof VehicleEntityBase carrier) {
            this.matchCarrier(carrier);
        }

        // ヨーは運んでいる側が置き直すたびに回してくれる（{@code AircraftEntity.positionRider}）ので、
        // そこから読む。ここで自分の方位を積み上げると、機体の旋回に対して二重に回る。
        this.heading = this.getYRot();
        this.setXRot(-this.hullPitch);
        this.attitude = this.buildAttitude();
        // 砲塔だけは動かす。運ばれている戦車の砲手には、外を見て砲を向ける以外にすることが無い。
        this.tickTurret(this.getStats().turret());

        if (!this.level().isClientSide) {
            this.entityData.set(DATA_ATTITUDE, new Quaternionf(this.attitude));
            this.entityData.set(DATA_SPEED, this.speed);
        }
    }

    /** 積まれている間の車体の傾き。貨物室の中では運んでいる機体と同じに寝る。 */
    protected void matchCarrier(VehicleEntityBase carrier) {
        Quaternionf riding = carrier.getAttitude();
        this.hullPitch = -Attitude.elevation(riding);
        this.hullBank = Attitude.bank(riding);
    }

    /** 車体を水平に置く。 */
    protected final void levelHull() {
        this.hullPitch = 0.0F;
        this.hullBank = 0.0F;
    }

    /**
     * 走行1tick分。操舵→駆動→下にある物への接地、の順。
     *
     * <p>順序が重要。操舵が方位を決め、駆動系がその方向の速度を決め、その後で初めて地面から車体姿勢を読む——
     * 車体の四隅の位置は、今どちらを向いていてどこまで進んだかで決まるからだ。
     */
    public boolean isBroken(int module) {
        return (this.entityData.get(DATA_BROKEN) & module) != 0;
    }

    /** 走れないほど壊れているか。 */
    private boolean immobile() {
        return this.isBroken(ModuleHit.ENGINE | ModuleHit.TRACK);
    }

    /**
     * 貫通した打撃をモジュールに配る。サーバーのみ。船と車外操作の砲架には無い。
     *
     * @param part 当たった箱。近接信管なら null で、車体に当たった扱いになる
     */
    void damageModules(@Nullable VehiclePart part, Vec3 at, Vec3 travel, DamageSource source, float damage) {
        if (this.level().isClientSide || this.isWrecked() || this.getStats().isShip() || this.isCrewed()
                || Deathmatch.protects(this, source)) {
            return;
        }

        List<VehicleShape.Box> boxes = this.getShape().boxes();
        double front = 0.0;
        double rear = 0.0;
        double half = 0.0;
        double top = 0.0;

        for (VehicleShape.Box box : boxes) {
            front = Math.max(front, box.offset().z + box.size().z / 2.0);
            rear = Math.min(rear, box.offset().z - box.size().z / 2.0);
            half = Math.max(half, Math.abs(box.offset().x) + box.size().x / 2.0);
            top = Math.max(top, box.offset().y + box.size().y / 2.0);
        }

        Vector3f local = new Vector3f((float) (at.x - this.getX()), (float) (at.y - this.getY()),
                (float) (at.z - this.getZ()));
        Quaternionf toHull = new Quaternionf(this.getAttitude()).conjugate();
        toHull.transform(local);

        ModuleHit.Place place = ModuleHit.Place.HULL;

        if (part != null && !part.isPylon() && part.getBox() < boxes.size()) {
            VehicleShape.Mount mount = boxes.get(part.getBox()).mount();
            place = mount == VehicleShape.Mount.GUN ? ModuleHit.Place.GUN
                    : mount == VehicleShape.Mount.TURRET ? ModuleHit.Place.TURRET : ModuleHit.Place.HULL;
        }

        int hit = ModuleHit.pick(place, local.z / Math.max(local.z < 0.0F ? -rear : front, 0.1),
                Math.abs(local.x) / Math.max(half, 0.1), local.y / Math.max(top, 0.1),
                damage / (this.getMaxHealth() * 0.15F), this.random.nextDouble());

        // 弾薬庫は乱数ではなく位置で決まる。重い弾は通れば必ず誘爆し、軽い弾はまれに。
        double weight = damage / (this.getMaxHealth() * 0.15F);

        if (place != ModuleHit.Place.GUN && this.crossesAmmo(local, toHull, travel, top)
                && (weight >= 1.0 || this.random.nextDouble() < weight * 0.3)) {
            this.tellCrew("message.ashvehicles.module.ammo");
            this.setHealth(0.0F);
            this.destroy(source);
        } else if (hit != 0 && !this.isBroken(hit)) {
            this.entityData.set(DATA_BROKEN, this.entityData.get(DATA_BROKEN) | hit | this.side(hit, at));
            this.tellCrew(switch (hit) {
                case ModuleHit.ENGINE -> "message.ashvehicles.module.engine";
                case ModuleHit.TRACK -> "message.ashvehicles.module.track";
                case ModuleHit.GUN -> "message.ashvehicles.module.gun";
                default -> "message.ashvehicles.module.turret";
            });
        }
    }

    /**
     * 装甲の外に出ている部品（履帯と主砲の砲身）に当たったか。サーバーのみ。
     *
     * @return {@link ModuleHit#TRACK}、{@link ModuleHit#GUN}、どちらでもなければ 0
     */
    int externalHit(VehiclePart part, Vec3 at) {
        List<VehicleShape.Box> boxes = this.getShape().boxes();

        if (this.getStats().isShip() || this.isCrewed() || part.isPylon() || part.getBox() >= boxes.size()) {
            return 0;
        }

        VehicleShape.Box box = boxes.get(part.getBox());

        if (box.mount() == VehicleShape.Mount.GUN) {
            // 砲尾から砲身の 35% より先は防盾の外。独立砲塔の砲は数えない。
            double length = this.getStats().armament().barrelLength();

            return box.station().isEmpty() && at.distanceTo(this.getBreech(0, 1.0F)) > length * 0.35
                    ? ModuleHit.GUN : 0;
        }

        if (box.mount() != VehicleShape.Mount.HULL) {
            return 0;
        }

        double half = 0.0;

        for (VehicleShape.Box each : boxes) {
            if (each.mount() == VehicleShape.Mount.HULL) {
                half = Math.max(half, Math.abs(each.offset().x) + each.size().x / 2.0);
            }
        }

        Vector3f local = new Vector3f((float) (at.x - this.getX()), (float) (at.y - this.getY()),
                (float) (at.z - this.getZ()));
        new Quaternionf(this.getAttitude()).conjugate().transform(local);

        return Math.abs(local.x) > half * 0.6 && local.y < this.getStats().suspension().wheelRadius() * 2.0F + 0.2F
                ? ModuleHit.TRACK : 0;
    }

    /** 外部の部品を壊す。 */
    void breakExternal(int module, Vec3 at, DamageSource source) {
        if (!this.isWrecked() && !this.isBroken(module) && !Deathmatch.protects(this, source)) {
            this.entityData.set(DATA_BROKEN, this.entityData.get(DATA_BROKEN) | module | this.side(module, at));
            this.tellCrew(module == ModuleHit.TRACK
                    ? "message.ashvehicles.module.track" : "message.ashvehicles.module.gun");
        }
    }

    /** 当たった点から弾の向きへ {@link ModuleHit#REACH} 進むあいだに弾薬庫を通るか。 */
    private boolean crossesAmmo(Vector3f from, Quaternionf toHull, Vec3 travel, double top) {
        Vec3 ring = this.getStats().turret().ring();
        double ringHeight = ring.y > 0.0 ? ring.y : top * 0.5;
        Vector3f way = toHull.transform(travel.normalize().toVector3f());

        for (double along = 0.0; along <= ModuleHit.REACH; along += 0.2) {
            if (ModuleHit.ammo(from.x + way.x * along, from.y + way.y * along,
                    from.z + way.z * along - ring.z, ringHeight)) {
                return true;
            }
        }

        return false;
    }

    /** 切れた履帯が右側なら {@link ModuleHit#RIGHT}。車体の座標では右が負の x。 */
    private int side(int module, Vec3 at) {
        Vector3f local = new Vector3f((float) (at.x - this.getX()), (float) (at.y - this.getY()),
                (float) (at.z - this.getZ()));
        new Quaternionf(this.getAttitude()).conjugate().transform(local);

        return module == ModuleHit.TRACK && local.x < 0.0F ? ModuleHit.RIGHT : 0;
    }

    /** エンジンが壊れている間、車尾から黒煙を上げる。クライアントのみ。 */
    private void smokeEngine() {
        if (!this.isBroken(ModuleHit.ENGINE) || this.isWrecked() || this.random.nextFloat() > 0.6F) {
            return;
        }

        Vector3f rear = new Vector3f(0.0F, this.getBbHeight() * 0.6F, -this.getBbWidth() * 0.7F);
        this.getAttitude(1.0F).transform(rear);

        this.level().addParticle(ModParticles.BLAST_SMOKE.get().of(0x161412, 1.6F),
                this.getX() + rear.x + this.random.nextGaussian() * 0.2, this.getY() + rear.y,
                this.getZ() + rear.z + this.random.nextGaussian() * 0.2,
                this.random.nextGaussian() * 0.01, 0.12, this.random.nextGaussian() * 0.01);
    }

    private void tellCrew(String key) {
        for (Entity passenger : this.getPassengers()) {
            if (passenger instanceof Player player) {
                player.displayClientMessage(Component.translatable(key), true);
            }
        }
    }

    @Override
    public boolean needsRepair() {
        return super.needsRepair() || this.entityData.get(DATA_BROKEN) != 0;
    }

    @Override
    protected void repaired() {
        super.repaired();
        this.entityData.set(DATA_BROKEN, 0);
    }

    @Override
    protected VehicleShape.Plate plateOf(VehicleShape.Box box) {
        if (!box.plate().equals(VehicleShape.Plate.NONE)) {
            return box.plate();
        }

        return box.mount() == VehicleShape.Mount.TURRET || box.mount() == VehicleShape.Mount.GUN
                ? this.getStats().turret().plate()
                : this.getStats().hull().plate();
    }

    private void driveTick() {
        GroundVehicleDefinition definition = this.getStats();
        this.airTicks = this.launched && !this.onGround() ? this.airTicks + 1 : 0;
        this.groundedTicks = this.onGround() ? this.groundedTicks + 1 : 0;
        this.kickCooldown = Math.max(this.kickCooldown - 1, 0);
        this.steer(definition.powertrain());
        this.accelerate(definition.powertrain(), definition.suspension());

        if (definition.isShip()) {
            this.dragInTurn(definition.powertrain());
        }

        this.travel();

        // 船が戦車と異なるのは車体の支えられ方だけで、違いはそれが全てだ。戦車は履帯下の地面に沿って寝、
        // 船は下の海が決める喫水線で浮く。それより上——操舵、駆動系、後座、砲塔——は全て同じ仕組みが同じように
        // 動く。
        if (definition.isShip()) {
            this.settleOnWater(definition.buoyancy());
        } else {
            // 地面は転がりが持ち上げる前の高さで読む。持ち上げたまま読めば、横倒しの車体は毎tick宙に居る。
            this.setPos(this.getX(), this.getY() - this.tipLift, this.getZ());
            this.settleOnGround(definition.suspension());
            this.tip();
        }

        this.attitude = this.buildAttitude();
        this.tickTurret(definition.turret());
        this.windTrack(this.speed);

        if (!this.level().isClientSide) {
            this.entityData.set(DATA_ATTITUDE, new Quaternionf(this.attitude));
        }
    }

    /**
     * 車体を旋回させる。
     *
     * <p>装軌車両は片側の履帯を強く駆動して曲がるので、停止時に最も速く曲がり高速時に最も鈍い——操舵輪とは
     * 逆であり、旋回率が1つの値ではなく2値の補間である理由だ。信地旋回できない車両は停止側の値が0なので、
     * 転がり出すまで曲がれない。装輪車両として正しい挙動だ。
     *
     * <p><b>どちらへ回るかは進行方向にもよる</b>。運転手の操舵方向だけでは決まらない。舵を右に当てて後進すると
     * 車尾が右へ振れ、したがって車首は<em>左</em>を向く——前進時と逆で、車庫入れの経験がある者なら想像通りだ。
     * これは履帯でもタイヤでも同じ。右を要求することは右側を左側より短く進ませることであり、それがどちら端を
     * 振り回すかは履帯の進行方向が変わった瞬間に入れ替わる。
     *
     * <p>停止中はどちらでもなく、運転手の入力に素直に従う。その場で信地旋回する車両には符号を取る進行方向が
     * 無いし、右へ倒したレバーは右へ回すべきだ。速度を参照するのは進行方向が存在してからでよい。
     */
    private void steer(GroundVehicleDefinition.Powertrain powertrain) {
        this.turned = 0.0F;

        if (this.immobile()) {
            return;
        }

        // 水から出た船は走れないのと同様に曲がれない。船体の下に舵もスクリューも噛む物が無い。
        if (this.getStats().isShip() && !this.afloat) {
            return;
        }

        // 履帯が地面を離れた車体も同じ。
        if (this.overturned() || this.flying()) {
            return;
        }

        if (this.getStats().isShip()) {
            this.steerShip(powertrain);
            return;
        }

        if (this.input.steer() == 0.0F) {
            return;
        }

        float top = Math.max(powertrain.maxSpeed(), STANDSTILL);
        float fraction = Mth.clamp(Math.abs(this.speed) / top, 0.0F, 1.0F);
        float rate = powertrain.pivotRate() <= 0.0F
                ? wheeledSteerRate(fraction, powertrain.steerRate())
                : Mth.lerp(fraction, powertrain.pivotRate(), powertrain.steerRate());
        // 大きさは速度から、符号は進行方向から取る。大きさだけを取ると——上の abs が残すのがそれだ——後進中の
        // 車両が前進時と同じ向きに曲がってしまい、後退でコーナーを回ると舵が逆になる。
        float astern = this.speed < -STANDSTILL ? -1.0F : 1.0F;
        this.turnHull(this.input.steer() * rate * astern);
    }

    /** 舵が端から端の半分を動く速さ（1 tick）。中立から一杯まで2秒。 */
    private static final float RUDDER_RATE = 0.025F;

    /** 回頭が舵の求める速さへ近づく割合（1 tick）。 */
    private static final float YAW_RESPONSE = 0.035F;

    /** 一杯に舵を切って回っている間に出せる速度の割合の落ち込みと、そこへ落ちる速さ。 */
    private static final float TURN_DRAG = 0.3F;
    private static final float TURN_BRAKING = 0.003F;

    /** 傾き（度）＝これ × 速度 × 角速度（ラジアン）。全速の急旋回で約8度。 */
    private static final float HEEL_GAIN = 1200.0F;

    /** 舵は水の流れが当たって初めて効く。停まった船は回らず、速いほどよく回る。 */
    private void steerShip(GroundVehicleDefinition.Powertrain powertrain) {
        this.rudder = Mth.approach(this.rudder, this.input.steer(), RUDDER_RATE);
        float flow = Mth.clamp(this.speed / Math.max(powertrain.maxSpeed(), STANDSTILL), -1.0F, 1.0F);
        float asked = this.rudder * powertrain.steerRate() * Math.signum(flow) * Mth.sqrt(Math.abs(flow));
        this.yawRate = Mth.lerp(YAW_RESPONSE, this.yawRate, asked);
        this.turnHull(this.yawRate);
    }

    /** 回頭で食われる行き足。 */
    private void dragInTurn(GroundVehicleDefinition.Powertrain powertrain) {
        float hard = Math.min(Math.abs(this.yawRate) / Math.max(powertrain.steerRate(), 0.001F), 1.0F);
        float limit = powertrain.maxSpeed() * (1.0F - TURN_DRAG * hard);

        if (this.speed > limit) {
            this.speed = Math.max(limit, this.speed - TURN_BRAKING);
        }
    }

    private void turnHull(float turn) {
        this.turned = turn;
        this.heading = Mth.wrapDegrees(this.heading + turn);
        this.setYRot(this.heading);
        // 砲塔が照準するのは車体ではなくワールドなので、車体が今行った回転を——どちら向きであれ——巻き戻す。
        // これがスタビライザーの全てだ。無ければ車体が曲がるたび砲が目標から外れ、砲手は戦闘中ずっと据え直す
        // ことになる。
        if (!this.getStats().turret().hullElevation()) {
            this.turretYaw = this.getStats().turret().clampYaw(this.turretYaw - turn);
        }
    }

    /** 装輪車両の旋回率が最大になる速度（最高速に対する比）。 */
    private static final float WHEELED_STEER_KNEE = 0.25F;
    /** 最高速での旋回率の、最大値に対する比。 */
    private static final float WHEELED_STEER_AT_TOP = 0.35F;

    /**
     * 装輪車両の旋回率。{@code steer_rate} を最大値として、転がり出してから急に立ち上がり（平方根）、
     * {@link #WHEELED_STEER_KNEE} で頂点に達した後は高速ほど鈍る。実車の旋回は低速では舵角の、
     * 高速ではタイヤの横グリップの限界で決まり、後者は速度に反比例するからだ。最高速では
     * {@link #WHEELED_STEER_AT_TOP} 倍まで落ちる。
     */
    private static float wheeledSteerRate(float fraction, float steerRate) {
        if (fraction < WHEELED_STEER_KNEE) {
            return steerRate * Mth.sqrt(fraction / WHEELED_STEER_KNEE);
        }
        float past = (fraction - WHEELED_STEER_KNEE) / (1.0F - WHEELED_STEER_KNEE);
        return steerRate * Mth.lerp(past, 1.0F, WHEELED_STEER_AT_TOP);
    }

    /**
     * 駆動系・制動・斜面に沿った重力を1つの速度にまとめる。
     *
     * <p>{@code drive} はスロットルレバーではなくペダル。要求速度を示し、離せば要求0となって惰行停止する。
     * 加速はエンジンの、減速はブレーキの仕事なので、どちらの値を消費するかは現在より速く走れと言われているか
     * 遅く走れと言われているかで決まる。
     */
    private void accelerate(GroundVehicleDefinition.Powertrain powertrain,
            GroundVehicleDefinition.Suspension suspension) {
        // 水から出た船は自力では動けない。スクリューが噛む物が無いので駆動系は何も与えず、残っていた惰性は
        // 乗り上げた地面で船体が擦れて止まる形で失われる。
        if (this.getStats().isShip() && !this.afloat) {
            this.speed = approach(this.speed, 0.0F, powertrain.braking());

            if (Math.abs(this.speed) < STANDSTILL) {
                this.speed = 0.0F;
            }

            return;
        }

        // 飛んでいる車体の履帯は何も掴まない。前進の速度は飛び出した瞬間のまま保つ——ここで駆動系に決め
        // 直させると、丘から飛び出した戦車が宙で失速して真下へ落ちた。
        if (this.flying()) {
            return;
        }

        // 倒れた車体の履帯は空を掻く。残った惰性は車体が地面を擦って失う。
        if (this.overturned()) {
            this.speed = approach(this.speed, 0.0F, powertrain.braking() * 2.0F);

            if (Math.abs(this.speed) < STANDSTILL) {
                this.speed = 0.0F;
            }

            return;
        }

        float target;
        float step;

        if (this.immobile()) {
            target = 0.0F;
            step = powertrain.braking();
        } else if (this.isOutOfFuel()) {
            // タンクが空。駆動系に渡す物が無いので、車両は転がり抵抗だけで惰行して止まる。操舵は残る
            // ——舵を効かせているのは車輪であってエンジンではない——ので、坂を下りながら向きは選べる。
            target = 0.0F;
            step = powertrain.rollingResistance();
        } else if (this.input.brake()) {
            target = 0.0F;
            step = powertrain.braking();
        } else if (this.input.drive() > 0.0F) {
            target = this.input.drive() * powertrain.maxSpeed();
            step = this.speed < target ? powertrain.acceleration() : powertrain.braking();
        } else if (this.input.drive() < 0.0F) {
            target = this.input.drive() * powertrain.reverseSpeed();
            step = this.speed > target ? powertrain.acceleration() : powertrain.braking();
        } else {
            target = 0.0F;
            step = powertrain.rollingResistance();
        }

        // 登坂限界超え。駆動系に坂へ回す余力が無いので牽引をやめ、下の重力処理が次を決める——この傾斜なら
        // ずり落ちる。
        // 崖の縁へ倒れ込んでいる傾きは登る坂ではない。数えると、車首を縁から出した車体が後進で戻れなかった。
        float limit = holdableSlope(suspension);

        if (!this.cliffPitch && target > 0.0F && this.hullPitch > limit) {
            target = 0.0F;
        }

        if (!this.cliffPitch && target < 0.0F && this.hullPitch < -limit) {
            target = 0.0F;
        }

        this.speed = approach(this.speed, target, step);

        // 斜面に沿った重力。坂を登るのにコストを払わせ、下りでは返す。効くのは車両が立っている物だけ。空中に
        // 転がり落ちる斜面は無く、落下は鉛直処理側で扱う。船は平らな水面で水平なので、そもそも転がり落ちる
        // 斜面が無く対象外。
        if (this.onGround() && !this.getStats().isShip()) {
            double along = -Attitude.nose(this.attitude).y;
            this.speed += (float) (along * GRAVITY * powertrain.gradeResistance());
        }

        if (Math.abs(this.speed) < STANDSTILL) {
            this.speed = 0.0F;
        }
    }

    /**
     * 走行を許す車体傾斜の上限（度）。車両の登坂限界に、傾斜読み取り誤差の最大値を足した値。
     *
     * <p>この世界の斜面は階段であり、4本のプローブは段差の置く場所に着地する。5ブロックの接地長では、45度の
     * 階段は車両が渡る間 {@code atan(4/5)} から {@code atan(6/5)}——39度から50度——まで振れる。車体をなめらか
     * に降ろしてもこの波は狭まるだけで消えない。度単位で厳密に比較すると、車両自身の数値が登れると言っている
     * まさにその斜面で半分近くのtickで出力が切られ、途中で立ち往生する。誤差は接地長あたり1ブロック分が全て
     * なので、それを見込むことで {@code slope_limit} が書いてある通りの傾斜を意味するようになる。
     */
    private static float holdableSlope(GroundVehicleDefinition.Suspension suspension) {
        double span = Math.max(suspension.contactLength(), 1.0);
        double rise = Math.tan(Math.toRadians(Mth.clamp(suspension.slopeLimit(), 0.0F, 89.0F))) * span;

        return (float) Math.toDegrees(Math.atan2(rise + 1.0, span));
    }


    /**
     * 車両を地図上で動かす。車首方向へは駆動系が決めた速度で、横方向へはまだ止まりきっていない滑り分だけ。
     *
     * <p>水平方向のみ。地上車両の高さは落下と衝突の結果ではまったくない——何かの<em>上に</em>立っており、その
     * 何かがどこにあるかは {@link #settleOnGround} が自前のプローブで測る。だから両者は分離されている。ここは
     * 地面のどこにいるかを決め、あちらが高さと角度を決める。ここでは素の直方体を一切参照しないし、その必要も
     * ない。
     *
     * <p>接地している間、tick をまたぐ運動量は横方向成分だけ。車首方向は全て駆動系の管轄で毎回決め直すが、
     * 旋回したばかりの車体はまだ少し前の方向へ進んでおり、それがどれだけ速く消えるかが「履帯が地面を噛む」
     * ということだ。
     *
     * <p>飛んでいる間（{@link #flying}）は全部を持ち越す。駆動系は速度を触らず、横滑りも履帯が噛まないので
     * 減らない。丘や崖から飛び出した車体は、離れた瞬間の速度のまま放物線を描く（鉛直は {@link #rest}）。
     */
    private void travel() {
        Vec3 forward = this.headingVector();
        Vec3 sideways = new Vec3(-forward.z, 0.0, forward.x);
        Vec3 was = this.getDeltaMovement();
        double drift = new Vec3(was.x, 0.0, was.z).dot(sideways)
                * (this.flying() ? 1.0 : 1.0 - Mth.clamp(this.getStats().suspension().grip(), 0.0F, 1.0F));

        Vec3 asked = forward.scale(this.speed).add(sideways.scale(drift));
        Vec3 allowed = this.getStats().isShip() ? this.limitAfloat(asked) : this.limitToShape(asked);

        // 運転は move() を通らないので、他の機体の箱もここで止める。四隅のプローブだけでは間を抜けて
        // 相手の車体へめり込んだ。Hitboxes.betweenMachines 参照。
        if (!(this.level().isClientSide && !this.isControlledByLocalInstance())) {
            allowed = Hitboxes.betweenMachines(this, allowed,
                    this.getStats().isShip() ? 0.0 : this.getStats().suspension().climbHeight());
        }

        this.horizontalCollision = allowed.x != asked.x || allowed.z != asked.z;
        this.setDeltaMovement(allowed.x, this.fallSpeed, allowed.z);
        this.setPos(this.getX() + allowed.x, this.getY(), this.getZ() + allowed.z);

        // 世界が実際に許した移動量。駆動系の要求と世界の承認の間で、斜面は1tick分の移動をかなり削りうる。
        // 壁に押し付けられているのに速度が30のままの車両は永久に空転し、エンジン音が全開に張り付く。
        double covered = new Vec3(allowed.x, 0.0, allowed.z).dot(forward);

        if (Math.abs(covered) < Math.abs(this.speed)) {
            this.speed = (float) covered;
        }
    }

    /**
     * 何かにぶつかるまでに車両がどれだけ動けるか。
     *
     * <p>素の直方体は参照しないし、結局のところ航空機が使うスイープも使わない。どちらも地上車両にとっては誤った
     * 問いに答えている。Minecraft はエンティティを正方形底面の直立直方体でしか記述できず、7m の戦車にとって
     * それは小屋だ。代わりに当たり判定の箱をスイープする案は、もっと微妙な理由で失敗する——箱はそれを囲む
     * <em>直立</em>直方体で運ばれるので、斜面へ傾いた8ブロックの車体を囲む直立直方体は履帯より2ブロック下へ
     * 潜り、前方の斜面の楔を丸ごと含んでしまう。それでスイープすると戦車はどんな斜面も登れない。立っている坂
     * と永久に衝突し続けるからだ。
     *
     * <p>そこで代わりに、運転手が問うであろう問いを、車両が実際に持つ形状の四隅で問う。<em>この隅の下の地面は
     * 車両の登坂能力より速くせり上がっているか？</em> 斜面は毎tick少しずつ持ち上げるので登れる。縁石は段差
     * 1つ分持ち上げるので乗り越えられる——それが {@code climb_height} の意味だ。壁は車両の限界を超えて持ち上げる
     * ので止められる。逆向きの崖の縁も同様。車体がどう寝ているかには一切依存しない。スイープ方式に欠けていた
     * のはまさにその性質だ。
     *
     * <p>2軸は別々に問うので、壁へ斜めに突っ込んだ車両は、壁に沿う分の移動量を失わずに残せる。
     */
    private Vec3 limitToShape(Vec3 movement) {
        if (movement.lengthSqr() == 0.0
                || this.level().isClientSide && !this.isControlledByLocalInstance()) {
            return movement;
        }

        Footprint footprint = this.footprint();

        if (footprint.isEmpty()) {
            return movement;
        }

        // 段差は履帯と車輪（接地面の箱）の四隅から読む。車体の張り出しの四隅で読むと、履帯がまだ触れていない
        // 段を車首の下で「登る段」と数え、手前で止まったり宙で持ち上がったりした。張り出しの四隅は、その下の
        // 隙間（底の高さ）ぶん高い段まで素通りさせる。
        GroundVehicleDefinition.Suspension suspension = this.getStats().suspension();
        double climbHeight = suspension.climbHeight();
        // 隅は車体座標 {前へ s, 右へ t} で持ち、ワールドの位置と高さは今の車体の傾きから出す（{@link #onHull}）。
        // 以前は隅を原点の高さで読んでいたので、坂の途中では登り側の隅がプローブの上限で頭打ちになり（上限
        // 同士の差は 0 なので、どんな壁へも通した）、下り側の隅は窓の下へ地面を見失った。
        double[][] body = {
                {footprint.baseFront(suspension), -footprint.baseHalfWidth(suspension)},
                {footprint.baseFront(suspension), footprint.baseHalfWidth(suspension)},
                {footprint.baseBack(suspension), -footprint.baseHalfWidth(suspension)},
                {footprint.baseBack(suspension), footprint.baseHalfWidth(suspension)},
                {footprint.front(), -footprint.halfWidth()},
                {footprint.front(), footprint.halfWidth()},
                {footprint.back(), -footprint.halfWidth()},
                {footprint.back(), footprint.halfWidth()}};
        Vec3[] corners = new Vec3[body.length];
        double[] levels = new double[body.length];
        double[] allowance = new double[body.length];

        for (int i = 0; i < body.length; i++) {
            corners[i] = this.onHull(body[i][0], body[i][1]);
            levels[i] = this.hullLevel(body[i][0], body[i][1]);
            allowance[i] = i < 4 ? climbHeight
                    : Math.max(climbHeight, footprint.clearance(i < 6) - footprint.bottom());
        }

        double[] before = new double[corners.length];

        for (int i = 0; i < corners.length; i++) {
            before[i] = this.groundUnder(corners[i], levels[i]);
        }

        double x = this.canStep(new Vec3(movement.x, 0.0, 0.0), corners, levels, before, footprint, allowance)
                ? movement.x : 0.0;
        double z = this.canStep(new Vec3(0.0, 0.0, movement.z), corners, levels, before, footprint, allowance)
                ? movement.z : 0.0;

        return new Vec3(x, movement.y, z);
    }

    /**
     * 車体の点 {前へ s, 右へ t}（接地面の高さ）が今あるワールドの水平位置。車体は傾いているので、前後の
     * 距離は cos だけ縮む。縮めずに読むと、40 度で立った車体の先端の読み値は履帯の端より 1 ブロック近く先の
     * 地面で、まだ触れていない段に車体が持ち上がって後ろが浮いた。
     */
    private Vec3 onHull(double s, double t) {
        Vec3 forward = this.headingVector();
        Vec3 right = new Vec3(-forward.z, 0.0, forward.x);
        double ahead = s * Math.cos(Math.toRadians(this.hullPitch));
        double across = t * Math.cos(Math.toRadians(this.hullBank));

        return this.position().add(forward.scale(ahead)).add(right.scale(across));
    }

    /** 車体の点 {前へ s, 右へ t} の、今の傾きでの高さ（{@link #onHull} の位置に立てた窓の中心）。 */
    private double hullLevel(double s, double t) {
        return this.getY() + s * Math.sin(Math.toRadians(this.hullPitch))
                - t * Math.sin(Math.toRadians(this.hullBank));
    }

    /**
     * 車両が1歩進めるか。どの隅でも地面が登坂能力を超えて上がっておらず、どの隅でもその地面の上に覆い被さる物
     * が無いこと。
     *
     * <p>2つ目の判定は1つ目にできないことをやる。壁は「上がった地面」として現れる——外側で落としたプローブが
     * 天面に着地するからだ。だが頭上の橋桁はまったく現れない。その下の地面は車両が今立っているのと同じ地面
     * だからだ。よって頭上空間は別途、局所地面の段差1つ上から車両上端までを見て、その隙間にある物は車体が
     * ぶつかる物として扱う。
     */
    private boolean canStep(Vec3 step, Vec3[] corners, double[] levels, double[] before, Footprint footprint,
            double[] allowance) {
        if (step.lengthSqr() == 0.0) {
            return true;
        }

        for (int i = 0; i < corners.length; i++) {
            double climb = allowance[i];
            double level = levels[i];
            Vec3 to = corners[i].add(step);
            double ground = this.groundUnder(to, level);

            if (Double.isNaN(ground)) {
                // その隅の下に何も無い。溝か崖の縁で、車両は自由に乗り出せるし、踏み切れば落ちる。
                continue;
            }

            // 段は 2 つの物差しで測り、両方が「登れない」と言ったときだけ止める。
            // 隅が今ある高さから: 崖から乗り出した隅（読み値は何ブロックも下）を縁へ戻す 1 歩は、前の読み値から
            // 測ると「登れない段」になって後進で戻れなかった。
            // 前の読み値から: 坂を登る車体の傾きは数 tick 遅れるので、隅の高さだけで測ると階段状の坂の 1 段ごとに
            // 止まって動きにくかった。1 段ずつ上がる地面は、隅がまだ低くても登れる。
            // ただし窓の上限で頭打ちした読み値は壁で、前の読み値も頭打ちなら差が 0 になるので、前の読み値の
            // 物差しには掛けない（以前はそれでどんな壁の中へも進めた）。既に壁の中に居る隅（押し込まれた、傾きの
            // 読み違え）は、深くならない歩みだけ許して抜け出させる。
            boolean overLevel = ground - level > climb + CLIMB_SLACK;
            boolean overBefore = this.isProbeCeiling(ground, level)
                    || Double.isNaN(before[i]) || ground - before[i] > climb + CLIMB_SLACK;
            boolean inside = before[i] - level > climb + CLIMB_SLACK && ground <= before[i] + CLIMB_SLACK;

            if (overLevel && overBefore && !inside) {
                // 立ちはだかっているのが機体なら、そこで終わり。押し通れるかを問うのは
                // {@link BlockCrusher} でありブロックの話なので、船体の前で問えば「その空間に硬い
                // ブロックは無い」——空気は柔らかい——と答えて、戦車を輸送機の胴体へ通してしまう。
                double deck = Hitboxes.deckUnder(this, this.probeFrom(to, level), this.probeTo(to, level));

                if (!Double.isNaN(deck) && deck - level > climb + CLIMB_SLACK) {
                    return false;
                }

                return this.crushesThrough(step);
            }

            // 頭上空間を問う価値があるのは、プローブが実際に地表を見つけた場所だけ。PROBE_ABOVE で頭打ちに
            // なった読み値はそうではない。それは「ここの地面は少なくともこの高さ」としか言っておらず、本当は
            // 数ブロック上にある床から上へ隙間を測ると、斜面そのものを覗き込んで「車両に覆い被さる物」と報告
            // してしまう。1ブロック段差の連なりの前で戦車が急停止していたのはこれが原因だ——しかも平地で、
            // 最初の段差の数ブロック手前で止まる。坂を読むのは車首側に張り出した隅だからだ。除外しても失う物は
            // 無い。その高さの地面は、隅が最初に触れたtickで上の登坂判定が既に拒否している。
            if (!this.isProbeCeiling(ground, level) && !this.hasHeadroom(to, ground, footprint.top(), climb)) {
                return this.crushesThrough(step);
            }
        }

        return true;
    }

    /**
     * ここから1歩先で行く手を塞ぐ物が全て、押し通れるほど柔らかいか。
     *
     * <p>何かに既に拒否された1歩に対してのみ問い、その拒否に対する最終判断となる。土の壁や木立は装軌車両を
     * 止められないので、車両はそこへ進入を許される。ここでは何も壊さない。壊すのはサーバー側の
     * {@link #crushBlocks} で、車両が実際に到達した位置から行う——同じ領域に同じ問いを投げるので、これを根拠に
     * 許された1歩の障害物はそのtick内に消える。両者の実装は {@link BlockCrusher} にある。
     *
     * <p>判定領域は異議を唱えた隅ではなく車体全体。安全側だ。永久に片付けられない物が1つある空間へ車両を通せば、
     * その車両は壁の中に永久駐車される。
     */
    private boolean crushesThrough(Vec3 step) {
        return BlockCrusher.opens(this.level(), this.body(this.position().add(step)),
                this.getStats().crush().resistance());
    }

    /**
     * ある位置で車体が占める領域。{@link BlockCrusher} が投げる2つの問いのために使う。
     *
     * <p>水平化せず車体が沿っている平面に沿わせる。これがこの機構を掘削機にしない全てだ。ここでのピッチとロール
     * はサスペンションが履帯下の地面から読んだ値なので、斜面ではこの領域の床が斜面そのものになり、中に壊す物は
     * 無い。平地では床も平らで、段差を超える高さの土手は領域内に入り、消える。
     */
    private BlockCrusher.Body body(Vec3 at) {
        Footprint footprint = this.footprint();
        double climb = this.getStats().suspension().climbHeight();
        double rise = Math.tan(Math.toRadians(Mth.clamp(this.hullPitch, -CRUSH_SLOPE_CAP, CRUSH_SLOPE_CAP)));
        // ロールは左側が高いときを正として記述し、横軸は右向き。
        double tilt = -Math.tan(Math.toRadians(Mth.clamp(this.hullBank, -CRUSH_SLOPE_CAP, CRUSH_SLOPE_CAP)));

        return new BlockCrusher.Body(at, this.headingVector(), footprint.halfWidth(), footprint.front(),
                footprint.back(), rise, tilt, climb + CRUSH_CLEARANCE, footprint.top());
    }

    /**
     * 車体が突っ込んだ物を破壊する。サーバー限定。
     *
     * <p>車両が動いている間は毎tick、行き先ではなく現在位置から実行する。これが運転手が乗った車両で機能する
     * 理由であり、そこが肝心な場合だ。そうした車両は運転手自身のクライアントでシミュレートされ、サーバーは移動
     * をまったく走らせないので、ここで問うべき1歩は存在しない——あるのは届いた位置と、クライアントが「進入
     * できる」と判断した物の中に立つ車体だけだ。その車体でスイープすればまさにそのブロックが壊れる。クライアント
     * に判断を委ねることなく。
     *
     * <p>何も押さずに地上で停止している車両は対象外。コストのためではなく（無料ではないが）、何かに寄せて駐車
     * した車両はそこに留まるべきで、じわじわ食い荒らすべきではないからだ。スロットルを踏み込んでいる運転手は別
     * 問題で、車両がどれだけ動けていなくても対象外にはしない。移動が止められ、破壊が片付けたはずの物は常に
     * 1tick後に自ら片付くのであり、速度だけを見ていると車両はそこで擦って止まったまま動かなくなる。今tick何も
     * 進めなかった車両とは、地面が速度を奪ったばかりの車両だからだ。
     */
    private void crushBlocks() {
        if (this.level().isClientSide) {
            return;
        }

        if (Math.abs(this.speed) < STANDSTILL && this.input.drive() == 0.0F && this.onGround()) {
            return;
        }

        Footprint footprint = this.footprint();

        if (footprint.isEmpty()) {
            return;
        }

        GroundVehicleDefinition.Crush crush = this.getStats().crush();

        BlockCrusher.crush(this.level(), this, this.body(this.position()), crush.resistance(), crush.drops());
    }

    /**
     * 地面の読み値が、実際に見つけた地表ではなくプローブの上限かどうか。
     *
     * <p>{@link #groundUnder} は車両の {@link #PROBE_ABOVE} 上からトレースを始め、ブロック内部から始めた
     * トレースは開始点をそのまま返す——だからそれより高い地面は、実際にどれだけ上にあってもちょうどその高さと
     * 読まれる。登坂判定にとっては安全側だが、地表の位置を知りたい用途にはまったく無価値だ。
     */
    private boolean isProbeCeiling(double ground) {
        return this.isProbeCeiling(ground, this.getY());
    }

    /** 窓を {@code level} に置いたプローブの読み値が、その上限かどうか。 */
    private boolean isProbeCeiling(double ground, double level) {
        return ground >= level + this.probeAbove() - PROBE_CEILING_SLACK;
    }

    /** 地面のプローブを窓の高さからどこまで上で始めるか。登坂能力より必ず上（{@link #PROBE_ABOVE}）。 */
    private double probeAbove() {
        return Math.max(PROBE_ABOVE, this.getStats().suspension().climbHeight() + PROBE_ABOVE_CLIMB_MARGIN);
    }

    /** ある地点の地面上の隙間が、車両が通れる高さあるか。 */
    private boolean hasHeadroom(Vec3 where, double ground, double top, double climb) {
        Vec3 from = new Vec3(where.x, ground + climb, where.z);
        Vec3 to = new Vec3(where.x, ground + top, where.z);

        if (to.y - from.y < HEADROOM_MARGIN) {
            return true;
        }

        return WorldShape.clip(this.level(), new ClipContext(from, to, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, this)).getType() == HitResult.Type.MISS;
    }

    /**
     * 車両座標系での形状の張り出し量。車幅、前後の張り出し、車高。
     *
     * <p>素の直方体ではなく当たり判定の箱から取るので、移動を測る隅は実体の隅になる。ただし形を決めるのは
     * <em>車体</em>上の箱だけで、高さには全ての箱が寄与する。真横へ据えた砲で止められるのは運転手の想定外だし、
     * 地形に引っ掛かる砲身があると、壁際で旋回するたび戦車が嵌まってしまう。
     *
     * <p>これは砲塔だけでなく砲身にも当てはまり、以前はそうなっていなかった。砲身は砲塔ではなく砲に取り付いた
     * 独立の箱なので、砲塔の箱を除外しても砲身は残り、移動判定の隅が、全長4.5ブロックの車体の前方9ブロックまで
     * 伸びた形状の隅になっていた——レオパルトが何にでも4ブロック手前で止まり、登坂判定の地面を次の丘の中腹で
     * 読んでいたわけだ。
     *
     * @param front 車首方向への張り出し。戦車では砲口ではなく車体前面
     * @param back 同じく後方への張り出し。負値
     */
    private record Footprint(double halfWidth, double front, double back, double top, List<double[]> undersides,
            double baseHalfWidthOrZero, double baseFrontOrZero, double baseBackOrZero, double bottom,
            @Nullable Tumble.Section roll, @Nullable Tumble.Section pitch) {
        static Footprint of(VehicleShape shape) {
            double halfWidth = 0.0;
            double front = 0.0;
            double back = 0.0;
            double top = 0.0;
            List<double[]> undersides = new ArrayList<>();
            // 箱ごとの {前, 後, 半幅, 底}。接地面は読む点（内側へ寄せてある）ではなく箱の縁から取る。
            List<double[]> extents = new ArrayList<>();

            for (VehicleShape.Box box : shape.boxes()) {
                Vec3 half = box.size().scale(0.5);
                top = Math.max(top, box.offset().y + half.y);

                if (box.mount() != VehicleShape.Mount.HULL) {
                    continue;
                }

                halfWidth = Math.max(halfWidth, Math.abs(box.offset().x) + half.x);
                front = Math.max(front, box.offset().z + half.z);
                back = Math.min(back, box.offset().z - half.z);

                // 箱の底の格子 {前へ s, 右へ t, 底の高さ}。箱の +x は左なので t はその符号反転。四隅だけを読むと、
                // 隅と隅の間に入ったブロック（長い車首の下の段、車体側面の下の土手）を見落とし、箱がそこへ
                // 埋まった。履帯と同じ細かさで底の縁を読む（内側だけに当たる柱は稀で、毎tick読む数が箱の面積で
                // 増えるのは割に合わない）。四隅は必ず含む。
                double bottom = box.offset().y - half.y;
                extents.add(new double[] {box.offset().z + half.z, box.offset().z - half.z,
                        Math.abs(box.offset().x) + half.x, bottom});
                int alongCount = Math.max(2, Mth.ceil(box.size().z / TRACK_SAMPLE_SPACING) + 1);
                int acrossCount = Math.max(2, Mth.ceil(box.size().x / TRACK_SAMPLE_SPACING) + 1);

                for (int i = 0; i < alongCount; i++) {
                    double s = box.offset().z - half.z + box.size().z * i / (alongCount - 1);

                    for (int j = 0; j < acrossCount; j++) {
                        if (i != 0 && i != alongCount - 1 && j != 0 && j != acrossCount - 1) {
                            continue;
                        }

                        double t = -(box.offset().x - half.x + box.size().x * j / (acrossCount - 1));
                        undersides.add(new double[] {s, t, bottom});
                    }
                }
            }

            // 接地面: 車体の箱のうち、いちばん低い底から BASE_BAND 以内に底を持つ物の広がり。履帯・車輪・船底の
            // 箱がこれに当たる。
            double floor = Double.MAX_VALUE;

            for (double[] extent : extents) {
                floor = Math.min(floor, extent[3]);
            }

            double baseHalfWidth = 0.0;
            double baseFront = 0.0;
            double baseBack = 0.0;

            for (double[] extent : extents) {
                if (extent[3] > floor + BASE_BAND) {
                    continue;
                }

                baseHalfWidth = Math.max(baseHalfWidth, extent[2]);
                baseFront = Math.max(baseFront, extent[0]);
                baseBack = Math.min(baseBack, extent[1]);
            }

            return new Footprint(halfWidth, front, back, top, List.copyOf(undersides), baseHalfWidth, baseFront,
                    baseBack, undersides.isEmpty() ? 0.0 : floor, section(shape, true), section(shape, false));
        }

        /**
         * 転がりの断面（{@link Tumble.Section}）。砲身（GUN）以外の全部の箱を、横転なら左右と上下の面へ、前転なら
         * 前後と上下の面へ投影し、凸包を取る。砲塔の箱は入る——逆さまの戦車を支えるのはそれだ。砲身は入れない。
         * 地形に引っかけない約束（壁際での旋回が詰む）を転がりでも守る。
         *
         * <p>重心は箱の体積で重み付けた中心。質量の配分は定義ファイルに無いので一様な密度と見なす。車体の箱が
         * 大きいので、砲塔の重さぶん実車より少し低めに出る。箱の回転は読まない（{@link #of} の接地面と同じ）。
         *
         * @param across 横転（右が +x）なら真、前転（前が +x）なら偽
         */
        @Nullable
        private static Tumble.Section section(VehicleShape shape, boolean across) {
            List<double[]> points = new ArrayList<>();
            // 接地面の帯（BASE_BAND）に底を持つ箱は、底を一番低い底に揃える。接地の処理はそれらを1枚の面として
            // 地面に置いているので、ここで数 cm の差を残すと、平地に立った車両が止まったまま少し傾き直した。
            double floor = Double.MAX_VALUE;

            for (VehicleShape.Box box : shape.boxes()) {
                if (box.mount() != VehicleShape.Mount.GUN) {
                    floor = Math.min(floor, box.offset().y - box.size().y * 0.5);
                }
            }

            double mass = 0.0;
            double cx = 0.0;
            double cy = 0.0;

            for (VehicleShape.Box box : shape.boxes()) {
                if (box.mount() == VehicleShape.Mount.GUN) {
                    continue;
                }

                Vec3 half = box.size().scale(0.5);
                // 箱の +x は左。断面の +x は右なので反転する。
                double x = across ? -box.offset().x : box.offset().z;
                double w = across ? half.x : half.z;
                double volume = box.size().x * box.size().y * box.size().z;
                mass += volume;
                cx += x * volume;
                cy += box.offset().y * volume;

                double low = box.offset().y - half.y;

                if (low <= floor + BASE_BAND) {
                    low = floor;
                }

                for (int i = 0; i < 4; i++) {
                    points.add(new double[] {x + ((i & 1) == 0 ? -w : w),
                            (i & 2) == 0 ? low : box.offset().y + half.y});
                }
            }

            if (points.size() < 4 || mass <= 0.0) {
                return null;
            }

            return Tumble.Section.of(points, new double[] {cx / mass, cy / mass});
        }

        private boolean hasBase() {
            return this.baseHalfWidthOrZero > 0.0 && this.baseFrontOrZero - this.baseBackOrZero > 0.0;
        }

        /** 接地面の半幅。箱が無ければ定義ファイルの contact_width から。 */
        double baseHalfWidth(GroundVehicleDefinition.Suspension suspension) {
            return this.hasBase() ? this.baseHalfWidthOrZero : suspension.contactWidth() * 0.5;
        }

        double baseFront(GroundVehicleDefinition.Suspension suspension) {
            return this.hasBase() ? this.baseFrontOrZero : suspension.contactLength() * 0.5;
        }

        double baseBack(GroundVehicleDefinition.Suspension suspension) {
            return this.hasBase() ? this.baseBackOrZero : -suspension.contactLength() * 0.5;
        }

        double baseLength(GroundVehicleDefinition.Suspension suspension) {
            return this.baseFront(suspension) - this.baseBack(suspension);
        }

        boolean isEmpty() {
            return this.halfWidth <= 0.0 || this.top <= 0.0;
        }

        /**
         * 張り出しの下の隙間の高さ（箱の座標）。接地面の前端より前（{@code nose}）か後端より後ろにある箱の底の
         * 最低値。張り出しが無ければ接地面の底。
         */
        double clearance(boolean nose) {
            double edge = nose ? this.baseFrontOrZero : this.baseBackOrZero;
            double lowest = Double.MAX_VALUE;

            for (double[] corner : this.undersides) {
                if (nose ? corner[0] > edge + 1.0E-3 : corner[0] < edge - 1.0E-3) {
                    lowest = Math.min(lowest, corner[2]);
                }
            }

            return lowest == Double.MAX_VALUE ? this.bottom : lowest;
        }

        /** ある位置・方位における設置面積の四隅（ワールド座標）。 */
        Vec3[] corners(Vec3 at, Vec3 forward) {
            Vec3 right = new Vec3(-forward.z, 0.0, forward.x);
            Vec3 nose = forward.scale(this.front);
            Vec3 tail = forward.scale(this.back);
            Vec3 side = right.scale(this.halfWidth);

            return new Vec3[] {
                    at.add(nose).subtract(side), at.add(nose).add(side),
                    at.add(tail).subtract(side), at.add(tail).add(side)};
        }
    }

    /**
     * 最後に読んだ形状の設置面積と、その出所のファイル群。形状と共に再構築する。全箱に対する比較を数回行う
     * 処理であり、移動処理が1tickに2回要求するからだ。
     */
    @Nullable
    private Footprint footprint;

    private Footprint footprint() {
        VehicleShape shape = this.getShape();
        Footprint current = this.footprint;

        if (current == null) {
            current = Footprint.of(shape);
            this.footprint = current;
        }

        return current;
    }

    /**
     * 原点から車体の後ろ端までの距離（ブロック）。形が無ければ 0。
     *
     * <p>AI が後ろへ下がる前に、車体の後ろに地面があるかを確かめるため（{@code ai/navigation/Navigator}）。
     */
    public double getRearReach() {
        Footprint current = this.footprint();

        return current.isEmpty() ? 0.0 : -current.back();
    }

    /**
     * バニラを含め、何もこの車両を素の直方体で動かさない。戦車を押す物は全て、駆動系と同様に実際の構成箱に
     * 対して解決される。
     *
     * <p>例外が1つあり、それが重要。{@link MoverType#PLAYER} の移動は運転クライアントが<em>既に到達した</em>
     * 位置の報告で、バニラの vehicle パケットで届く。サーバーはこれに異を唱える立場にない。1tick遅れており、
     * 地面プローブは旧位置の地形を読み、拒否した分はバニラに「クライアントが不正に動いた」と解釈される——
     * その時点でバニラは車両を元に戻しクライアントへ補正を送る。斜面へ突っ込んだ戦車が静かに後ろへ引き戻される
     * わけだ。運転側は実際に見えている地面に対してこの判定を既に済ませている。情報の少ないここで再実行しても
     * 移動を削る効果しかない。
     *
     * <p>これはバニラがその報告に対して行うことの半分にすぎない。もう半分は素の直方体が空中に立っているかを
     * 問うが、この形状で構成されていない車両にとってそれは同じ誤りを別の形で問うだけだ——
     * {@code VehicleMoveCheckMixin} がそれを無効化している。
     */
    @Override
    public void move(MoverType type, Vec3 movement) {
        Vec3 allowed = type == MoverType.SELF
                ? (this.getStats().isShip() ? this.limitAfloat(movement) : this.limitToShape(movement))
                : movement;

        // 他の機体は地面プローブの四隅の間を抜けてくるので、箱でも止める。Hitboxes.betweenMachines 参照。
        if (type == MoverType.SELF && !(this.level().isClientSide && !this.isControlledByLocalInstance())) {
            allowed = Hitboxes.betweenMachines(this, allowed,
                    this.getStats().isShip() ? 0.0 : this.getStats().suspension().climbHeight());
        }

        this.setPos(this.getX() + allowed.x, this.getY() + allowed.y, this.getZ() + allowed.z);
        this.horizontalCollision = allowed.x != movement.x || allowed.z != movement.z;
    }

    /**
     * 履帯の四隅の下の地面を読み、その上に車体を寝かせる。
     *
     * <p>1本ではなく4本のプローブを使う。1本では地面がどちらへ傾いているか分からないからだ。前2本と後2本の差が
     * ピッチ、左2本と右2本の差がロール。穴の上に張り出した隅は「無し」と読まれ両方から除外されるので、溝に車首
     * を出した戦車は水平のまま固まらず前のめりになる。
     *
     * <p>結果は直接採用せず、なめらかに追従させる。隅が段差を越えた瞬間に車両下の地面は丸1ブロック変化するので、
     * 毎回の読み値をそのまま採る車体は耕地を渡るだけでバラバラに揺れる。
     */
    private void settleOnGround(GroundVehicleDefinition.Suspension suspension) {
        // 接地面は定義ファイルの数字ではなく当たり判定の箱から取る（{@link Footprint#base}）。
        Footprint base = this.footprint();
        double baseFront = base.baseFront(suspension);
        double baseBack = base.baseBack(suspension);
        double halfLength = (baseFront - baseBack) * 0.5;
        double halfWidth = base.baseHalfWidth(suspension);

        // 四隅だけでは履帯の中ほどの起伏が見えない。稜線を跨いだ戦車は前後の平均の高さに置かれ、腹が丘に
        // 埋まっていた。そこで左右の履帯それぞれに沿って約1ブロックおきに地面を読む。
        int along = Math.max(2, Mth.ceil(halfLength * 2.0 / TRACK_SAMPLE_SPACING) + 1);
        int count = along * 2;
        double[] s = new double[count];
        double[] t = new double[count];
        double[] h = new double[count];
        // 読み値が壁（プローブの開始点がブロックの中）だった点。高さには使わないが、崖の縁でもない。
        boolean[] wall = new boolean[count];
        // プローブの窓は原点の高さではなく、今の車体の平面がその点を通る高さに置く（{@link #hullLevel}）。原点の
        // 高さに置くと、急な坂では登り側の端の窓が地面の中から始まり（壁と読まれ）、下り側の端の窓は地面に
        // 届かず（崖と読まれ）、坂の途中の車体が崖の縁に乗り出したと読まれていた。
        // 読む位置も傾きで縮める（{@link #onHull}）。s と t は以後、履帯に沿った車体座標ではなく、その点の原点
        // からの水平距離。平面の傾きも凸包も「水平距離あたりの高さ」でなければ、45 度の坂で角度が 10 度近く
        // 甘く出る。
        double alongScale = Math.cos(Math.toRadians(this.hullPitch));
        double acrossScale = Math.cos(Math.toRadians(this.hullBank));

        for (int side = 0; side < 2; side++) {
            double across = side == 0 ? -halfWidth : halfWidth;

            for (int i = 0; i < along; i++) {
                int k = side * along + i;
                double along0 = baseBack + halfLength * 2.0 * i / (along - 1);
                Vec3 at = this.onHull(along0, across);
                double level = this.hullLevel(along0, across);
                s[k] = along0 * alongScale;
                t[k] = across * acrossScale;
                double raw = this.groundUnder(at, level);
                h[k] = this.supportUnder(at, level, suspension.climbHeight(), raw);
                wall[k] = Double.isNaN(h[k]) && this.isProbeCeiling(raw, level);
            }
        }

        // 姿勢は読み値に最小二乗で当てた平面から取る。下に何も無ければ水平と読むが、宙にある車体はこの目標へ
        // 寄せない（下のばねが止まる）。飛び出した車体は離れたときの姿勢と回転を保ったまま飛ぶ。
        double[] plane = fitPlane(s, t, h);

        // 車体を支えるのは転輪（履帯）の下の地面だけ。以前は箱の底の縁の下も支えに数えていたが、箱は見た目の
        // 車体より大きいので、段の角をかすめただけで車体の後ろが宙へ持ち上がった。箱の底は姿勢にも高さにも
        // 入れない（下の under を読む処理は空の配列で素通りする）。
        double[][] under = new double[0][];
        // ハーフブロックのような小さな段は転輪が縮んで呑む（描画は client/model/WheelGround）。平面からの
        // はみ出しが転輪の可動域に収まる間は、車体は均した平面のまま動かさない。収まらない段だけが、凸包で
        // 車体を傾け持ち上げる。
        double reach = wheelReach(suspension);
        boolean absorbed = deviationFrom(plane, s, t, h) <= reach;
        float targetPitch = (float) Math.toDegrees(Math.atan(absorbed ? plane[0]
                : restingSlope(s, h, along, under, Math.tan(Math.toRadians(this.hullPitch)), plane[0])));
        // ロールは左が高いときを正とし、t は右向き。
        // 止まっているか遅いときは、横も箱の下の凸包に乗せる（片側の履帯の下の岩、張り出しの下の段）。速いと
        // 1ブロック単位の読み値で凸包の辺が tick ごとに入れ替わり車体が震えるので、平面へ速度で混ぜ戻す。
        double across = plane[1];

        if (!absorbed) {
            double slow = 1.0 - Mth.clamp(Math.abs(this.speed) / SETTLE_BLEND_SPEED, 0.0, 1.0);

            if (slow > 0.0) {
                double resting = restingSlopeAcross(t, h, under, -Math.tan(Math.toRadians(this.hullBank)), plane[1]);
                across = Mth.lerp(slow, plane[1], resting);
            }
        }

        float targetBank = (float) Math.toDegrees(Math.atan(-across));

        // 崖の縁。原点のどちらか一方に地面が1点も無い（窓の下まで何も無い）なら、その側へ倒れ込む。ばねが回し、
        // 高さは残った読み値のいちばん高い点から取るので、車体は最後に地面のある点を支点に下がる。以前は転がり
        // （Tumble）に縁の偏りを力として渡していたが、Tumble は箱の角の下に平らな地面があると見なして回すので、
        // 角の下が空でも車体ごと持ち上げて宙に浮かせた。壁の点は地面がある側に数える。
        boolean ahead = false;
        boolean behind = false;
        boolean onRight = false;
        boolean onLeft = false;

        for (int k = 0; k < count; k++) {
            if (Double.isNaN(h[k]) && !wall[k]) {
                continue;
            }

            ahead |= s[k] >= 0.0;
            behind |= s[k] <= 0.0;
            onRight |= t[k] >= 0.0;
            onLeft |= t[k] <= 0.0;
        }

        this.cliffPitch = ahead != behind;
        this.cliffBank = onRight != onLeft;

        if (this.cliffPitch) {
            targetPitch = ahead ? CLIFF_LEAN : -CLIFF_LEAN;
        }

        // ロールは左が高いときを正とする。右に地面が無ければ右が下がる。
        if (this.cliffBank) {
            targetBank = onLeft ? CLIFF_LEAN : -CLIFF_LEAN;
        }

        // 姿勢は追従ではなくばね。settle_rate をばね定数に読み、減衰を臨界より弱くすると、段差を越えた車体は
        // 目標の角度を少し行き過ぎて揺り返す。
        // 宙にある車体を地面へ向けて回す力は無い。ばねは転輪が地面を押しているときだけ働き、宙では離れた
        // ときの回転がそのまま続く（空気が僅かに削るだけ）。宙でも掛けると、飛んだ車体が見えない手で水平に
        // 保たれていた。
        // ただし止めるのは本当に飛んだ車体（launched）だけ。段差の跳ね（STEP_KICK）や着地の跳ね返りでも止めると、
        // 1 ブロックの段に乗っただけで宙の数 tick の間に車首の回転が積もり、8 輪装甲車が 30 度で前輪を浮かせた。
        if (this.launched) {
            this.hullPitchRate *= 1.0F - AIR_SPIN_DRAG;
            this.hullBankRate *= 1.0F - AIR_SPIN_DRAG;
        } else {
            float stiffness = Mth.clamp(suspension.settleRate(), 0.0F, 1.0F);
            float damping = 2.0F * Mth.sqrt(stiffness) * SUSPENSION_DAMPING_RATIO;
            this.hullPitchRate += (targetPitch - this.hullPitch) * stiffness - this.hullPitchRate * damping;
            this.hullBankRate += (targetBank - this.hullBank) * stiffness - this.hullBankRate * damping;
        }
        this.hullPitch = Mth.clamp(this.hullPitch + this.hullPitchRate, -60.0F, 60.0F);
        this.hullBank = Mth.clamp(this.hullBank + this.hullBankRate, -60.0F, 60.0F);
        this.setXRot(-this.hullPitch);

        // 高さは平均ではなく「今描いている車体の平面がどの読み値の下にも潜らない最低の高さ」。履帯は一番高い
        // 所に乗るのであって、地面の平均に乗るのではない。姿勢がまだ追い付いていない間も、潜るより浮く側へ
        // 倒れる。
        double tanPitch = Math.tan(Math.toRadians(this.hullPitch));
        double tanBank = Math.tan(Math.toRadians(this.hullBank));
        double support = Double.NaN;

        for (int k = 0; k < count; k++) {
            if (Double.isNaN(h[k])) {
                continue;
            }

            double origin = h[k] - s[k] * tanPitch + t[k] * tanBank;
            support = Double.isNaN(support) ? origin : Math.max(support, origin);
        }

        // いちばん高い読み値から可動域ぶんまでは転輪が縮んで受け、車体はその残りだけ持ち上がる。呑める段なら
        // 車体は下の地面の高さに留まり、1ブロックの丸太なら転輪が縮み切った残りぶんだけ乗り上げる。
        if (!Double.isNaN(support)) {
            double lowest = Double.NaN;

            for (int k = 0; k < count; k++) {
                if (!Double.isNaN(h[k])) {
                    double origin = h[k] - s[k] * tanPitch + t[k] * tanBank;
                    lowest = Double.isNaN(lowest) ? origin : Math.min(lowest, origin);
                }
            }

            support = Math.max(support - reach, lowest);
        }

        this.rest(support, suspension);
    }

    /** 転輪が車体に対して上下できる距離（ブロック）。client/model/WheelGround.reachOf と同じ値でなければならない。 */
    public static float wheelReach(GroundVehicleDefinition.Suspension suspension) {
        return Math.max(suspension.travel(), MIN_WHEEL_REACH);
    }

    /** 読み値が、当てた平面からいちばん上へはみ出した量。 */
    private static double deviationFrom(double[] plane, double[] s, double[] t, double[] h) {
        double sum = 0.0;
        int n = 0;

        for (int k = 0; k < h.length; k++) {
            if (!Double.isNaN(h[k])) {
                sum += h[k] - plane[0] * s[k] - plane[1] * t[k];
                n++;
            }
        }

        if (n == 0) {
            return 0.0;
        }

        double c = sum / n;
        double most = 0.0;

        for (int k = 0; k < h.length; k++) {
            if (!Double.isNaN(h[k])) {
                most = Math.max(most, h[k] - (c + plane[0] * s[k] + plane[1] * t[k]));
            }
        }

        return most;
    }

    /**
     * 車体が前後方向に乗る傾き。最小二乗の平面は段差を均してしまい、段の縁に乗った車体を段の高さで浮かせたまま
     * 車首を地面へ下ろさなかった。履帯は地面の上側の凸包に乗り、重心（s = 0）の真下にある凸包の辺がその傾きを
     * 決める。重心が頂点（段の縁）の真上なら、その両側の辺の傾きの間ならどこでも釣り合うので今の傾きを保つ。
     * 重心の前か後ろに支えが無ければ凸包は決まらないので平面の傾きのまま（その先は {@link #tip} が倒す）。
     */
    private static double restingSlope(double[] s, double[] h, int along, double[][] under, double current,
            double fallback) {
        double[] xs = new double[along + under.length];
        double[] ys = new double[along + under.length];
        int n = 0;

        // 箱の底が地面より上にある所は支えにならないが、凸包に入れても車体の線より下に落ちるだけなので害は無い。
        for (double[] corner : under) {
            if (!Double.isNaN(corner[1])) {
                xs[n] = corner[0];
                ys[n] = corner[1];
                n++;
            }
        }

        for (int i = 0; i < along; i++) {
            double a = h[i];
            double b = h[along + i];
            double top = Double.isNaN(a) ? b : Double.isNaN(b) ? a : Math.max(a, b);

            if (Double.isNaN(top)) {
                continue;
            }

            xs[n] = s[i];
            ys[n] = top;
            n++;
        }

        return upperHullSlope(xs, ys, n, current, fallback);
    }

    /**
     * 車体が左右方向に乗る傾き（右へ1ブロックあたりの上がり）。{@link #restingSlope} の横版で、左右の履帯の
     * 読み値と、全部の箱の底の下の地面から、上側の凸包を取る。片側の履帯の下にだけ岩があれば、車体はその岩と
     * 反対側の履帯を結ぶ線に乗る（最小二乗の平面は岩を均して半分しか傾けない）。張り出した箱の底が段に乗れば
     * それも支えになる。
     */
    private static double restingSlopeAcross(double[] t, double[] h, double[][] under, double current,
            double fallback) {
        double[] xs = new double[h.length + under.length];
        double[] ys = new double[h.length + under.length];
        int n = 0;

        for (double[] corner : under) {
            if (!Double.isNaN(corner[1])) {
                xs[n] = corner[2];
                ys[n] = corner[1];
                n++;
            }
        }

        for (int k = 0; k < h.length; k++) {
            if (!Double.isNaN(h[k])) {
                xs[n] = t[k];
                ys[n] = h[k];
                n++;
            }
        }

        return upperHullSlope(xs, ys, n, current, fallback);
    }

    /**
     * 点 (x, y) の上側の凸包のうち、x = 0（重心）の真下の辺の傾き。重心が頂点の真上なら両側の辺の傾きの間で
     * 今の傾きを保つ。重心の片側に点が無ければ {@code fallback}。
     */
    private static double upperHullSlope(double[] xs, double[] ys, int n, double current, double fallback) {
        // x の昇順に並べる。
        Integer[] order = new Integer[n];

        for (int i = 0; i < n; i++) {
            order[i] = i;
        }

        java.util.Arrays.sort(order, (p, q) -> Double.compare(xs[p], xs[q]));
        double[] sortedX = new double[n];
        double[] sortedY = new double[n];

        for (int i = 0; i < n; i++) {
            sortedX[i] = xs[order[i]];
            sortedY[i] = ys[order[i]];
        }

        System.arraycopy(sortedX, 0, xs, 0, n);
        System.arraycopy(sortedY, 0, ys, 0, n);

        if (n < 2 || xs[0] > 0.0 || xs[n - 1] < 0.0) {
            return fallback;
        }

        // 上側の凸包（s は昇順に並んでいる）。
        int[] hull = new int[n];
        int m = 0;

        for (int i = 0; i < n; i++) {
            while (m >= 2) {
                int p = hull[m - 2];
                int q = hull[m - 1];
                double cross = (xs[q] - xs[p]) * (ys[i] - ys[p]) - (ys[q] - ys[p]) * (xs[i] - xs[p]);

                if (cross < 0.0) {
                    break;
                }

                m--;
            }

            hull[m++] = i;
        }

        for (int k = 0; k + 1 < m; k++) {
            double x0 = xs[hull[k]];
            double x1 = xs[hull[k + 1]];

            if (x1 < 0.0) {
                continue;
            }

            double slope = (ys[hull[k + 1]] - ys[hull[k]]) / (x1 - x0);

            if (Math.abs(x1) > 0.05 || k + 2 >= m) {
                return slope;
            }

            // 重心が頂点の上: 後ろの辺の傾き（大きい側）と前の辺の傾きの間で釣り合う。
            double ahead = (ys[hull[k + 2]] - ys[hull[k + 1]]) / (xs[hull[k + 2]] - x1);

            return Mth.clamp(current, ahead, slope);
        }

        return fallback;
    }

    /**
     * 読み値 h = c + a·s + b·t に最小二乗で当てた傾き {a, b}。NaN は除外する。片側の履帯しか地面を読んで
     * いなければ横の傾きは決まらないので 0、点が足りなければ両方 0。
     */
    private static double[] fitPlane(double[] s, double[] t, double[] h) {
        double n = 0.0, ms = 0.0, mt = 0.0, mh = 0.0;

        for (int k = 0; k < h.length; k++) {
            if (!Double.isNaN(h[k])) {
                n++;
                ms += s[k];
                mt += t[k];
                mh += h[k];
            }
        }

        if (n < 2.0) {
            return new double[] {0.0, 0.0};
        }

        ms /= n;
        mt /= n;
        mh /= n;
        double ss = 0.0, tt = 0.0, st = 0.0, sh = 0.0, th = 0.0;

        for (int k = 0; k < h.length; k++) {
            if (Double.isNaN(h[k])) {
                continue;
            }

            double ds = s[k] - ms;
            double dt = t[k] - mt;
            double dh = h[k] - mh;
            ss += ds * ds;
            tt += dt * dt;
            st += ds * dt;
            sh += ds * dh;
            th += dt * dh;
        }

        double det = ss * tt - st * st;

        if (det > 1.0E-6) {
            return new double[] {(sh * tt - th * st) / det, (th * ss - sh * st) / det};
        }

        if (ss > 1.0E-6) {
            return new double[] {sh / ss, 0.0};
        }

        return new double[] {0.0, tt > 1.0E-6 ? th / tt : 0.0};
    }

    /**
     * 履帯下で測ったばかりの地面から、車両の立つ高さを決める。
     *
     * <p>地上車両がこの MOD の他の全てと最も異なる点。航空機は落ち、ぶつかった物に止められる。戦車は何かの
     * <em>上に立って</em>おり、その高さは衝突の残りかすではなく答えのある問いだ。だから高さは接地面下の地面から
     * 取り、何も衝突しない——素の直方体を移動処理から完全に外せるのもこのためだ。素の直方体は車両を持ち上げる
     * 以外の仕事をしていなかった。
     *
     * <p>段差高で3つの場合に分かれる。車両と同じか上の地面は縁石で、乗り上げる。少し下の地面は坂で、追従して
     * 下る——重力任せだと一瞬浮いてから叩きつけられる。全速の戦車は、最初の数tickの落下よりはるかに速く降りる
     * からだ。ずっと下、あるいは何も無ければ落差で、そこでは他と同様に落ちる。
     */
    private void rest(double support, GroundVehicleDefinition.Suspension suspension) {
        double climb = suspension.climbHeight();

        // 読み値が1〜2tick途切れても直前の地面を使う。急な川岸を登る車体では地面のプローブが tick おきに外れ、
        // そのたびに飛び出しと読んで転がりへ回転を渡し直し、積もった回転で車体が縦に回った。
        if (Double.isNaN(support) && this.supportMisses < SUPPORT_MISS_GRACE && !Double.isNaN(this.lastSupport)) {
            this.supportMisses++;
            support = this.lastSupport;
        } else if (!Double.isNaN(support)) {
            this.supportMisses = 0;
        }

        this.lastSupport = support;
        double rise = support - this.getY();

        if (Double.isNaN(support)) {
            this.launch(Double.POSITIVE_INFINITY);
            this.fall();

            return;
        }

        // 跳ね上がっている最中か、既に宙にいる車両は、坂を下るように地面へ吸い付かせず放物線で落とす。
        // 地面より下へ出たらそこが着地で、衝撃の一部を跳ね返し、車首を揺する。
        if (this.fallSpeed > 0.0 || !this.onGround() && rise < 0.0) {
            this.fall();

            if (this.getY() < support) {
                double impact = -this.fallSpeed;
                this.setPos(this.getX(), Math.min(support, this.getY() + climb), this.getZ());

                if (this.launched) {
                    this.land(impact);
                }

                if (impact > LANDING_SETTLE) {
                    // 跳ね返りと揺れには上限を置く。丘から慣性のまま飛ぶようになって着地が強くなり、衝撃に比例
                    // させたままでは着地のたびに車体が跳ね直し、機首が何十度も振れた。
                    this.fallSpeed = Math.min(impact * LANDING_RESTITUTION, MAX_BOUNCE);
                    // 車首を揺するのは本当に飛んだ着地だけ。段差の跳ね（STEP_KICK）の着地でも揺すると、階段状の
                    // 坂では跳ねるたびに車首が下へ押され、登っている間ずっと前へ倒される力に見えた。
                    if (this.launched) {
                        this.hullPitchRate -= (float) Math.min(impact * LANDING_NOD, MAX_LANDING_NOD);
                    }
                    this.kickCooldown = KICK_COOLDOWN;
                } else {
                    this.fallSpeed = 0.0;
                    this.setOnGround(true);
                }
            }

            return;
        }

        if (rise < -climb) {
            this.launch(-rise);
            this.fall();

            return;
        }

        // 飛んできて斜面へ横から着いた（地面が足元より上）。
        if (this.launched) {
            this.land(-this.fallSpeed);
        }

        // 段差へ乗り上げるか、坂を下る。登坂能力を超える高さは、ここへ来る前に水平方向で止められている。
        // 上限は、読み違えが車両を崖に沿って打ち上げるのを防ぐためのもの——本来は崖で止まるべきなのだ。
        // 横倒し・逆さまの車体は段を登らない。地面の読み値は立っているときの転輪の位置で取るので、寝た車体の
        // 隣の1段を拾って車体ごと登坂の高さまで持ち上げ、次の tick にそこから落ちて、止まったまま浮き沈みした。
        // 地面へ埋まらない分だけゆっくり押し上げる。
        double up = Math.min(rise, Math.abs(this.tipRoll.angle()) > SIDE_DOWN ? SIDE_DOWN_RISE : climb);
        this.setPos(this.getX(), this.getY() + up, this.getZ());
        this.groundClimb += (up - this.groundClimb) * CLIMB_SMOOTHING;

        // 速く段差へ乗り上げた車体は、持ち上げられた勢いのまま少し宙へ出る。坂の連続した持ち上げで跳ねない
        // よう、1tick で目に見えるほど持ち上がったときだけ。
        double pace = Mth.clamp(Math.abs(this.speed) / KICK_FULL_SPEED, 0.0, 1.0);
        // 跳ねるのは平地の縁石。坂の途中の段は坂の一部なので跳ねない——跳ねると階段状の坂で 10 tick ごとに
        // 宙に出て、ばねが止まり、着地のたびに揺れた。
        if (Math.abs(this.hullPitch) > KICK_MAX_PITCH || Math.abs(this.hullBank) > KICK_MAX_PITCH) {
            pace = 0.0;
        }
        // 着地の直後は蹴らない。着いた先が登り坂だと、段ごとに蹴られて跳ね続けた。
        this.fallSpeed = up > 0.2 && this.kickCooldown == 0 ? up * STEP_KICK * pace : 0.0;

        // 跳ねている間はばねが止まるので、段を越えた瞬間のばねの速さ（数度/tick）がそのまま続き、着地まで
        // に車首が何十度も振れてから揺り戻した。飛び出し（{@link #launch}）と同じ上限に抑える。
        if (this.fallSpeed > 0.0) {
            this.hullPitchRate = Mth.clamp(this.hullPitchRate, -LAND_SPIN_CAP, LAND_SPIN_CAP);
            this.hullBankRate = Mth.clamp(this.hullBankRate, -LAND_SPIN_CAP, LAND_SPIN_CAP);
        }

        this.setOnGround(true);
    }

    /**
     * 地面を離れた瞬間。接地していた車体だけが飛び出す（既に宙にあれば何もしない）。
     *
     * <p>鉛直の速度は、車首方向の速度を今の車体の傾きで立ち上げた物。坂を登り切って丘の頂点を越えた戦車は
     * 上向きの勢いのまま飛び、下り坂の途中で地面が切れた戦車は下向きの勢いのまま落ちる。0 から落とし始めると
     * どちらも頂点で一度止まって見えた。
     */
    private void launch(double drop) {
        if (!this.onGround() || this.launched) {
            return;
        }

        this.launched = true;
        this.airTicks = 0;

        // 宙での回転は転がりが持つ。ばねの姿勢は ±60 度で頭打ちになるので、そちらに回転を残すと宙返りしかけた
        // 車体が途中で見えない壁に当たったように止まった。転がりには角度の上限が無い。ただし小さい段では渡さない。
        // 転がりは前の縁を支点に回るので、1〜2ブロック降りるだけの車体が後ろを掬い上げられた。
        // 着いたばかりの車体が跳ねて離れるたびに渡すと、回転が積もって縦に回る。
        if (drop > SPIN_HAND_DROP && this.groundedTicks >= SPIN_HAND_GROUNDED) {
            double cap = Math.toRadians(LAND_SPIN_CAP);
            this.tipPitch.kick(Mth.clamp(Math.toRadians(this.hullPitchRate), -cap, cap));
            this.tipRoll.kick(Mth.clamp(-Math.toRadians(this.hullBankRate), -cap, cap));
            this.hullPitchRate = 0.0F;
            this.hullBankRate = 0.0F;
        } else {
            // 渡さない回転もばねに満額は残さない。宙ではばねが効かないので、段を越えた瞬間のばねの速さ（10 度/tick
            // を超える）がそのまま続き、川岸から落ちた車体が -60 度から +60 度まで振れた。
            this.hullPitchRate = Mth.clamp(this.hullPitchRate, -LAND_SPIN_CAP, LAND_SPIN_CAP);
            this.hullBankRate = Mth.clamp(this.hullBankRate, -LAND_SPIN_CAP, LAND_SPIN_CAP);
        }
        // 車体の傾きはばねで揺れ、段差の上では一瞬 40 度にもなる。それをそのまま初速にすると、階段状の斜面の
        // 縁ごとに車体が打ち上げられた。実際に上下していた速さ（groundClimb）と同じ向きのときだけ、小さい方を採る。
        double climbing = Attitude.nose(this.attitude).y * this.speed;
        double vertical = Math.signum(climbing) == Math.signum(this.groundClimb)
                ? Math.signum(climbing) * Math.min(Math.abs(climbing), Math.abs(this.groundClimb)) : 0.0;
        this.fallSpeed = Mth.clamp(vertical, -MAX_FALL, MAX_FALL);
    }

    /**
     * 飛んでいた車体の着地。宙の回転は飛び出したときから転がり（{@link Tumble}）が持っているので、ここでは飛行の
     * 印を下ろすだけ。転がるかどうかは着いた先で支点と重心が決める。
     */
    private void land(double impact) {
        this.launched = false;
        this.airTicks = 0;
    }

    /** 飛び出してから切り替えの猶予を過ぎたか。駆動系と操舵はこの間、車体を動かさない。 */
    private boolean flying() {
        return this.launched && this.airTicks >= AIR_GRACE;
    }

    /** 落下1tick分。終端速度で頭打ちにし、崖から落ちた車両が何も追い越さないようにする。 */
    private void fall() {
        this.fallSpeed = Math.max(this.fallSpeed - GRAVITY, -MAX_FALL);
        this.setPos(this.getX(), this.getY() + this.fallSpeed, this.getZ());
        this.setOnGround(false);
    }

    /**
     * ある地点の下の地面の高さ。届く範囲に無ければ {@link Double#NaN}。
     *
     * <p>ハイトマップではなくトレースで求める。ハイトマップは洞窟の中も橋も切通しも知らないが、戦車はその全て
     * を走るからだ。トレースは短く——車体の上下数ブロック——車両自身の設置面積内に収まる。車両がそこに立って
     * いる以上、その範囲は定義上ロード済みだ。
     *
     * <p>落下が速いほど下方向へ長く伸ばす。さもないと終端速度で崖から落ちた車両は1tickでプローブの視程より
     * 長く進み、着地するはずだった床をプローブが一度も触れないまま突き抜ける。
     */
    private double groundUnder(Vec3 where) {
        return this.groundUnder(where, this.getY());
    }

    /**
     * {@link #groundUnder(Vec3)} の窓を {@code level} の上下に置いた物。傾いた車体の端は原点と同じ高さには無い
     * ので、端の下を読むときはその端が今ある高さを渡す。
     */
    protected double groundUnder(Vec3 where, double level) {
        Vec3 from = this.probeFrom(where, level);
        Vec3 to = this.probeTo(where, level);
        BlockHitResult hit = WorldShape.clip(this.level(), new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
        double blocks = hit.getType() == HitResult.Type.MISS ? Double.NaN : hit.getLocation().y;
        double deck = Hitboxes.deckUnder(this, from, to);

        if (Double.isNaN(deck)) {
            return blocks;
        }

        return Double.isNaN(blocks) ? deck : Math.max(blocks, deck);
    }

    /**
     * 車体を支える読み値としての地面。{@code raw} は同じ点を {@link #groundUnder(Vec3, double)} で読んだ物。
     * プローブの上限で頭打ちした読み値は地表ではなく「開始点がブロックの中だった」という意味しか無い（頭上の
     * 葉や天井、履帯の脇の壁）。それをそのまま支えに数えると、何も無い所に地面があると読んで車体が急に浮き
     * 上がった。登坂能力の高さから読み直し、そこもブロックの中なら支えは無い（その高さの壁へは limitToShape が
     * 入らせない）。
     */
    private double supportUnder(Vec3 where, double level, double climb, double raw) {
        if (Double.isNaN(raw) || !this.isProbeCeiling(raw, level)) {
            return raw;
        }

        Vec3 from = new Vec3(where.x, level + climb + CLIMB_SLACK, where.z);
        Vec3 to = this.probeTo(where, level);
        BlockHitResult hit = WorldShape.clip(this.level(), new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
        double blocks = hit.getType() == HitResult.Type.MISS ? Double.NaN : hit.getLocation().y;
        double deck = Hitboxes.deckUnder(this, from, to);
        double lowered = Double.isNaN(deck) ? blocks : Double.isNaN(blocks) ? deck : Math.max(blocks, deck);

        // 下げた開始点もブロックの中なら、そこは床ではなく壁。
        return !Double.isNaN(lowered) && lowered >= from.y - PROBE_CEILING_SLACK ? Double.NaN : lowered;
    }

    private Vec3 probeFrom(Vec3 where, double level) {
        return new Vec3(where.x, level + this.probeAbove(), where.z);
    }

    private Vec3 probeTo(Vec3 where, double level) {
        return new Vec3(where.x, level - (PROBE_BELOW + Math.abs(this.fallSpeed)), where.z);
    }

    // ------------------------------------------------------------------
    // 船である場合
    // ------------------------------------------------------------------

    /**
     * 車体を地面に寝かせる代わりに喫水線で浮かせる。船が戦車と袂を分かつ唯一の箇所。
     *
     * <p>船体を支えるのは排除した水であり、その全体は1つの釣り合いだ。浮く深さから押しのけられるほど水は強く
     * 押し返し、そこで残る上下動は減衰が取り除くので、振動せず落ち着く。だからここでの高さは戦車のように何かから
     * 読むのではなく、航空機のように積分する——ただし重力ではなく静止喫水線へ向けて。平らな水面では船体も水平
     * なので、戦車と違って沿うべき斜面が無く、姿勢は水平へ戻されるだけだ。
     *
     * <p>水の外では浮く物が無い。空中に落とされた船、浜へ乗り上げた船は、戦車とまったく同じように落ちて地面で
     * 止まる——それが砂浜を走らせず岸で座礁させる仕組みだ。
     */
    private void settleOnWater(GroundVehicleDefinition.Buoyancy buoyancy) {
        // 平らな水面に傾斜は無いので、船は傾けた物の角度を保たず常に水平へ戻る。
        float trim = Mth.clamp(buoyancy.trimRate(), 0.0F, 1.0F);
        this.hullPitch = Mth.lerp(trim, this.hullPitch, 0.0F);
        // 旋回中は遠心力で外側へ傾く。正のバンクは右舷下げなので、右回頭では負。
        float heel = -HEEL_GAIN * this.speed * this.yawRate * DEG_TO_RAD;
        this.hullBank = Mth.lerp(trim, this.hullBank, this.afloat ? heel : 0.0F);
        this.setXRot(-this.hullPitch);

        double surface = this.waterSurfaceUnder(this.position());

        if (Double.isNaN(surface)) {
            // 水上ですらない。座礁したか空中に落とされたか。他の車体同様に落ち、降りた場所で地面に止められる
            // ——大抵は岸で、陸へ突っ込んだ船の行き着く先だ。水の外では進めない。フィールドの説明参照。
            this.afloat = false;
            this.rest(this.groundUnder(this.position()), this.getStats().suspension());

            return;
        }

        this.afloat = true;

        // 静止喫水へ向かうバネ。減衰を効かせて1〜2秒で落ち着かせる。
        double restY = surface - buoyancy.draught();
        double error = restY - this.getY();
        this.fallSpeed += error * buoyancy.buoyancy();
        this.fallSpeed *= 1.0 - Mth.clamp(buoyancy.damping(), 0.0F, 1.0F);
        this.fallSpeed = Mth.clamp(this.fallSpeed, -MAX_FALL, MAX_FALL);

        this.setPos(this.getX(), this.getY() + this.fallSpeed, this.getZ());
        // 水に支えられているので、他の全処理からは接地扱いになる。落下していないので、全損させる落下距離を
        // 溜めることも、空中扱いされることもない。
        this.setOnGround(true);
    }

    /**
     * ある地点の下の水面高さ。届く範囲に無ければ {@link Double#NaN}。
     *
     * <p>船体のすぐ上から落下しうる距離まで下方へトレースし、上から最初に出会った水を水面とする——そのブロック
     * 自身の充填高さを使うので、船は下のブロック境界ではなく水の上面に浮く。水以外は数えない。船は海にだけ浮く。
     */
    private double waterSurfaceUnder(Vec3 where) {
        int x = Mth.floor(where.x);
        int z = Mth.floor(where.z);
        int top = Mth.floor(this.getY() + PROBE_ABOVE);
        int bottom = Mth.floor(this.getY() - (PROBE_BELOW + Math.abs(this.fallSpeed)));
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int y = top; y >= bottom; y--) {
            pos.set(x, y, z);
            FluidState fluid = this.level().getFluidState(pos);

            if (fluid.is(FluidTags.WATER)) {
                return y + fluid.getHeight(this.level(), pos);
            }
        }

        return Double.NaN;
    }

    /**
     * 座礁するまでに船がどれだけ動けるか。戦車の移動制限と同じ枠組みだが、問いを船の流儀で立てる。
     *
     * <p>戦車は登坂能力を超えて上がる地面に止められる。船を止めるのは浮いている水面を破る陸だけで、海底が
     * どれだけ近くても素通りする。よって判定は地面の上がる速さではなく高さだ。前方で自艦の喫水線を超える物は
     * 岸、それ以下は本来その上を通る深みである。2軸は別々に問うので、海岸へ斜めに突っ込んだ船は岸に沿う分の
     * 進路を残せる。
     */
    private Vec3 limitAfloat(Vec3 movement) {
        if (movement.lengthSqr() == 0.0
                || this.level().isClientSide && !this.isControlledByLocalInstance()) {
            return movement;
        }

        Footprint footprint = this.footprint();

        if (footprint.isEmpty()) {
            return movement;
        }

        Vec3[] corners = footprint.corners(this.position(), this.headingVector());
        double x = this.clearAfloat(new Vec3(movement.x, 0.0, 0.0), corners) ? movement.x : 0.0;
        double z = this.clearAfloat(new Vec3(0.0, 0.0, movement.z), corners) ? movement.z : 0.0;

        return new Vec3(x, movement.y, z);
    }

    /** {@code step} だけ進めた船のどの隅も、喫水線より上の陸に当たらないか。 */
    private boolean clearAfloat(Vec3 step, Vec3[] corners) {
        if (step.lengthSqr() == 0.0) {
            return true;
        }

        double waterline = this.getY();

        for (Vec3 corner : corners) {
            double ground = this.groundUnder(corner.add(step));

            if (!Double.isNaN(ground) && ground > waterline + SHORE_CLEARANCE) {
                return false;
            }
        }

        return true;
    }

    /**
     * 乗員の視界が自分の目線からどれだけ下へ倒されているか（度）。
     *
     * <p>運転クライアントが毎tick設定し、他では0。三人称視点は車両の {@code camera.tilt} だけ下へ回され、
     * 空ではなく地面が画面に入る——{@code GroundVehicleCameraHandler} 参照——ので、砲も同じ量だけ下げて画面中央
     * が砲の線であり続けるようにする。これが無いと両者は傾き分そのままずれ、この種の車両では5〜12度になる。
     * 乗員が目標に十字線を合わせても砲はその遥か上を向いており、弾はそちらへ飛ぶ。
     *
     * <p>ここで算出せず通知を受ける。乗員がどの視点を使い、それがどう傾いているかは本人のクライアントにしか
     * 答えられないからだ。信頼しても失う物は無い。砲塔は既にこのクライアント上で据えられており
     * （{@link #tickTurret} 参照）、サーバーへ伝わるのは角度であって、その根拠ではない。
     */
    public void setSightTilt(float degrees) {
        this.sightTilt = degrees;
    }

    /**
     * 運転手の視界が自分の目線からどれだけ下へ倒されているか（度）。
     *
     * <p>主砲塔は運転しているクライアントが自分で読むが、独立砲塔を据えているのはサーバーなので、そちらへは
     * 操縦入力と一緒に届く（{@link com.ashvehicles.network.GroundVehicleInputPayload}）。
     */
    public float getSightTilt() {
        return this.sightTilt;
    }

    /**
     * 乗員が見ている方向へ、可能な最大速度で砲塔を回す。
     *
     * <p>2つの角度は車体座標系で保持されワールド座標系で照準されるので、ここで求めるのはその差——砲手の視線
     * から車体の指向を引いた値だ。機械的な限界は車体基準なので（砲は自分の車体上面へそこまでしか俯角を取れない）、
     * 車体自身のピッチを除いた後に適用する。前ではない。
     *
     * <p>据える先は乗員の視線ではなく画面中央。三人称視点ではこの2つは別方向だ。{@link #setSightTilt} 参照。
     *
     * <p><b>方位は乗員の {@code yRot} から取る。{@code getYHeadRot} ではない。</b>あれは<em>他人の</em>頭を描く
     * ために同期される値で、自分のクライアントでは誰も書かない——バニラがそれを {@code yRot} へ合わせるのは
     * {@code Player.serverAiStep} だけであり、あれはサーバー側でしか走らない。そして砲塔を据えているのは運転
     * している本人のクライアントだ（{@link #tick} 参照）。つまり読んでいたのは乗車した時の向きのまま凍った値で、
     * 砲塔はマウスを無視し、その固定方位へ回って止まっていた。仰角は {@code getXRot} なので正しく付いてくる
     * ——「砲は上下するのに旋回だけ言うことを聞かない」の正体はこれだ。機体の砲座が視線ベクトルから取っている
     * のと同じ理由で（{@code GunStations.aim}）、視線は乗員自身の角度から取らねばならない。
     */
    private void tickTurret(GroundVehicleDefinition.Turret turret) {
        if (!turret.exists() || this.isBroken(ModuleHit.TURRET)) {
            return;
        }

        // 乗る物ではない砲は、乗員の視線ではなくハンドルから据わる。据えているのは砲の脇に立っている者で、
        // 席に居ないのだから下の分岐はどう書いても偽になる。
        if (this.isCrewed()) {
            this.tickCrewedTurret(turret);

            return;
        }

        // AI の砲手。人の視線の代わりに、狙っている一点が渡される。据わり方はここから下と同じ——
        // 同じ制限角、同じ制動（{@link #slewYaw}）で、AI だから速く回るということは無い。
        //
        // <b>角は砲尾（{@link #getBreech}）から測る。車両の原点からではない。</b> 砲身の線は砲尾を通るので、原点
        // から測った角へ据えると、砲は耳軸の高さぶん平行にずれた線を向いて狙った点の上を通る——レオパルト 2A4
        // では 55 ブロック先で2度上。AI の引き金は砲口から見て0.5度の内を求めるので、交戦距離のどこでも一発も
        // 撃てなかった（2026-09-13）。そして角は車体の座標系で読む（{@link Attitude#mountAngles}）。車首方位と
        // 車体の仰角を引くだけでは、斜面で砲塔を横へ回したときに車体のバンクが俯仰へ漏れる。
        if (this.botAim != null) {
            Vec3 want = this.botAim.subtract(this.getBreech(0, 1.0F));

            if (want.lengthSqr() > 1.0E-6) {
                float[] angles = Attitude.mountAngles(this.getAttitude(1.0F), want);

                this.setTurret(
                        this.slewYaw(turret.hullElevation() ? 0.0F : angles[0], turret.traverseRate()),
                        this.slewPitch(Mth.clamp(angles[1] + this.hullLay(), -turret.depression(), turret.elevation()),
                                turret.elevationRate()));
            }

            return;
        }

        if (!(this.getControllingPassenger() instanceof LivingEntity crew)) {
            return;
        }

        // 車体固定の砲は左右に振れない。向けるのは車体の旋回だけ。
        float wantYaw = turret.hullElevation() ? 0.0F : Mth.wrapDegrees(crew.getYRot() - this.heading);
        float wantPitch = Mth.clamp(-(crew.getXRot() + this.sightTilt) - this.hullPitch,
                -turret.depression(), turret.elevation());

        // 座標へ飛ぶ弾の発射機は、乗員の視線をまったく見ない。狙いは盤で決まっており
        // （{@code LaunchConsoleScreen}）、弾は出た後に自分で目標へ向き直るので、架台に残っている仕事は
        // 「立つ」ことだけだ。だから振らない——方位を合わせる意味が無いし、実物の弾道弾発射機も真上へ向けて
        // 撃つ。据えれば起立し、解除すれば寝る。それが車両の外から見える唯一の状態表示でもある。
        if (this.laysPoint()) {
            wantYaw = 0.0F;
            // 点の座標ではなく保持そのものを問う。架台は方位を振らないので座標は要らないし、弾道弾の座標は
            // マーカーがこのクライアントへ届く距離の遥か外にあることの方が多い。hasDesignation 参照。
            wantPitch = this.hasDesignation() ? turret.elevation() : 0.0F;
        }

        float yaw = this.slewYaw(wantYaw, turret.traverseRate());
        float pitch = this.slewPitch(wantPitch, turret.elevationRate());

        this.setTurret(yaw, pitch);
    }

    /**
     * ハンドルを回している間だけ、その向きへ砲を送る。乗る物ではない砲の照準はこれが全部。
     *
     * <p><b>要求は「向き」であって「角度」ではない。</b> 乗っている砲手は頭を向ければ砲がそこへ寄るが、
     * ハンドルにできるのは回すことだけだ。だから照準とは、砲を見ながら止まるまで回すことになる——
     * 実際に牽引砲を据える手順そのもので、方位を合わせてから高さを合わせる2段階になる理由でもある。
     *
     * <p><b>1度に動くのは1軸だけ。</b> 回しているハンドルの軸だけが動き、もう一方はそのままの角度で残る。
     * 片手が回せるハンドルは1つだからで、乗員照準との違いはそこに尽きる。
     *
     * <p><b>止まる場所は行き過ぎではなく手の側にある。</b> 目標角が無いので制動距離の計算（{@link #slewRate}）
     * は要らない。要るのは重さだけで、速度は {@link #SLEW_RAMP} tick かけて全速へ乗る——短く押せば僅かに
     * 送れるので、最後の微調整はそれで行う。手を離せばその場で止まる。ウォームギヤの架台は惰性で回らない
     * し、惰性で回れば据え終わりが毎回行き過ぎる。
     *
     * <p>サーバーで走る。操作者は乗っていないので、この車両を回しているクライアントは存在しない
     * ——{@code isControlledByLocalInstance} はパイロット無しの車両をサーバーへ落とす。全クライアントは
     * 他人の戦車の砲塔と同じように、報告された角へ寄っていく（{@link #tick} 参照）。
     */
    private void tickCrewedTurret(GroundVehicleDefinition.Turret turret) {
        if (this.crewCrank == Crank.NONE || this.crewDirection == 0) {
            // 手が離れている。回そうとしている速度も一緒に置いていく。さもないと次に掴んだ瞬間、砲は
            // 前回の振り終わりの速度で動き出す。
            this.turretRate = 0.0F;
            this.pitchRate = 0.0F;

            return;
        }

        if (this.crewCrank == Crank.TRAVERSE) {
            this.turretRate = this.wind(this.turretRate, this.crewDirection * turret.traverseRate(),
                    turret.traverseRate());
            this.pitchRate = 0.0F;
            this.setTurret(this.turretYaw + this.turretRate, this.gunPitch);

            return;
        }

        this.pitchRate = this.wind(this.pitchRate, this.crewDirection * turret.elevationRate(),
                turret.elevationRate());
        this.turretRate = 0.0F;

        float pitch = Mth.clamp(this.gunPitch + this.pitchRate, -turret.depression(),
                turret.elevation());

        // 止めに当たった。速度を残すと、押し続けている間ずっと歯車が食い込み続けたことになり、逆へ回した
        // 瞬間に貯めた分だけ跳ねる。
        if (pitch == this.gunPitch) {
            this.pitchRate = 0.0F;
        }

        this.setTurret(this.turretYaw, pitch);
    }

    /**
     * 砲塔を目標方位へ、質量のある物として回す。{@link #turretRate} 参照。
     *
     * <p>最短経路で回すのは従来通り。変わったのは速度の出し方だけで、目標角で止まれる速度を上限で頭打ちにし、
     * そこへ一定の加速度で寄せる。だから遠い角へは全速で振れるのに、動き出しと止まりには数tickかかり、しかも
     * 追い付ける速さの目標には遅れずに付いていく。
     */
    private float slewYaw(float target, float limit) {
        // 限界のある砲は両端が固定なので、後ろを回る近道は無い。
        target = this.getStats().turret().clampYaw(target);
        float error = Mth.wrapDegrees(target - this.turretYaw);

        if (limit <= 0.0F) {
            this.turretRate = 0.0F;

            return Mth.wrapDegrees(target);
        }

        this.turretRate = this.slewRate(this.turretRate, error, limit);

        return Mth.wrapDegrees(this.turretYaw + this.step(this.turretRate, error));
    }

    /** 同じ処理を俯仰へ。角度を折り返さない点だけが違う——砲は一周しない。 */
    private float slewPitch(float target, float limit) {
        float error = target - this.gunPitch;

        if (limit <= 0.0F) {
            this.pitchRate = 0.0F;

            return target;
        }

        this.pitchRate = this.slewRate(this.pitchRate, error, limit);

        return this.gunPitch + this.step(this.pitchRate, error);
    }

    /**
     * 今の速度を、残差の求める速度へ1tick分近づけた値。
     *
     * <p>求める速度は「今から一定の加速度で減速して、ちょうど目標角で止まれる速度」——制動距離が残差に等しく
     * なる速度だ。それを超えていれば行き過ぎるし、下回っていれば急ぐ余地がある。上限は車両ファイルの旋回速度。
     * 加速度は1tickあたりの変化量の上限としてそのまま効く。{@link #SLEW_RAMP} 参照。
     *
     * <p>制動距離はtick単位で数える。20分の1秒を刻む物に連続時間の式を当てれば、その刻み分だけ足りない。
     */
    private float slewRate(float rate, float error, float limit) {
        float accel = limit / SLEW_RAMP;
        // 制動距離は連続時間の v²/2a ではない。1tickは丸ごと今の速度で進むので、そこへ v/2 だけ余分に乗る。
        // v²/2a + v/2 = 残差 を解いた物がこれだ。連続時間の式のまま使うと毎tick僅かに行き過ぎ、step が位置を
        // 頭打ちにして辻褄を合わせる——砲塔は残った速度のまま唐突に止まる。振り終わりの度に出る小さな衝きが
        // それで、砲塔が速いほど、そして照準で覗いているほど目に付く。
        float brake = (float) (Math.sqrt(accel * accel + 8.0F * accel * Math.abs(error)) - accel) / 2.0F;

        return this.wind(rate, Math.signum(error) * Math.min(limit, brake), limit);
    }

    /**
     * 今の速度を、求められた速度へ1tick分だけ近づける。架台の重さはここにしかない。
     *
     * <p>加速度の上限は「全速へ乗るまで {@link #SLEW_RAMP} tick」から出るので、速い架台も遅い架台も
     * 同じ時間だけかけて自分の全速へ達する。目標角へ据える {@link #slewRate} と、向きだけを要求される
     * ハンドル（{@link #tickCrewedTurret}）が共有する——どちらも「命令された速度」の出どころが違うだけで、
     * 架台がそれにどう追いつくかは同じ物だ。
     */
    private float wind(float rate, float demand, float limit) {
        float accel = limit / SLEW_RAMP;

        return rate + Mth.clamp(demand - rate, -accel, accel);
    }

    /** その速度で実際に動く量。残差を超えて回して行き過ぎることはしない。 */
    private float step(float rate, float error) {
        return error < 0.0F ? Math.max(rate, error) : Math.min(rate, error);
    }

    /**
     * 操舵輪を運転手の要求方向へ毎tick少しずつ振る。
     *
     * <p>「合わせる」ではなく「向かわせる」。1tickで全舵から全舵へ跳ねる車輪は操舵ではなくグリッチに見えるし、
     * この振れこそが「滑っているのではなく運転されている」ことを示す大半だ。追うのは車体ではなく<em>運転手</em>
     * なので、停止中に舵を当てたままの車両はそれを表示する——装輪車両ではそうせざるを得ない。停止中は曲がれない
     * ので、車体は運転手が何をしているか何も語らないからだ。
     */
    private void windSteering() {
        VehicleChassis.Model model = this.getStats().model();

        this.steerAngleO = this.steerAngle;

        if (!model.isSteered()) {
            this.steerAngle = 0.0F;

            return;
        }

        float lock = model.steerLock();

        this.steerAngle = approach(this.steerAngle, this.getSteerInput() * lock, lock * STEER_SWING);
    }

    /**
     * 1tick分の走行距離だけ転輪を回す。1回転内に収める。
     *
     * <p><b>左右で違う距離を送る。</b> 旋回中、外側の履帯は車体の中心より長い弧を、内側は短い弧を描く。
     * 速度0でその場で回る超信地旋回では、車体は1ブロックも進まないまま両履帯が逆向きに同じだけ回っており
     * ——装軌車両がその場で向きを変えられる理由がそれだ——車体の速度だけを見ていると履帯が止まって見える。
     */
    private void windTrack(float travelled) {
        float circumference = (float) (2.0 * Math.PI * Math.max(this.getStats().suspension().wheelRadius(), 0.05F));
        // 片側が中心から離れている距離は車体半幅とした。実際の輪距はそれより少し狭いが、この値が決めるのは
        // 「旋回中に履帯がどれだけ速く流れるか」だけで、当たり判定にも走行にも一切影響しない。
        float swing = (float) Math.toRadians(this.turned) * this.getStats().hitbox().width() * 0.5F;

        this.trackLeft = (this.trackLeft + travelled + swing) % circumference;
        this.trackRight = (this.trackRight + travelled - swing) % circumference;

        // 継ぎ目の両側で折り返す。0をまたいで後進したとき、前回距離が丸1回転ぶん離れてしまい、1フレームだけ
        // 車輪が逆回転するのを防ぐ。
        if (Math.abs(this.trackLeft - this.trackLeftO) > circumference * 0.5F) {
            this.trackLeftO = this.trackLeft;
        }

        if (Math.abs(this.trackRight - this.trackRightO) > circumference * 0.5F) {
            this.trackRightO = this.trackRight;
        }
    }

    /** 車体の回転。運転手が操る方位＋地面が与える2角から組む。 */
    private Quaternionf buildAttitude() {
        float pitch = this.hullPitch + this.hullLay() + (float) Math.toDegrees(this.tipPitch.angle());
        float bank = this.hullBank - (float) Math.toDegrees(this.tipRoll.angle());

        return Attitude.of(this.heading, -pitch).rotateZ(bank * DEG_TO_RAD);
    }

    // ------------------------------------------------------------------
    // 転がり
    // ------------------------------------------------------------------

    /**
     * 転がりの1tick。地面への接地（{@link #settleOnGround}）の後、地面の傾きの上で。
     *
     * <p>車体を断面の箱として、横向きの力が支点の外へ合力を出したときだけ傾く（{@link Tumble}）。横の力は
     * 斜面の重力と旋回の遠心力、前後の力は斜面の重力と加減速。どちらも重心の高さに掛かるので、背の高い車両ほど
     * 倒れやすい。止まった車体が履帯の上に戻ることは無い——転がる勢いが無ければ、横倒しは横倒しのまま。
     *
     * <p>加減速は入れない。{@code travel} は段差や壁に当たるたびに速度をその tick に進めた分まで切り詰める
     * ので、速度の差を読むとブロックの縁ごとに急制動が起き、平地を走るだけで車首が上下に揺れ続けた。
     */
    private void tip() {
        double g = GRAVITY;
        double bank = Math.toRadians(this.hullBank);
        double pitch = Math.toRadians(this.hullPitch);
        Tumble.Section rollShape = this.rollSection();
        Tumble.Section pitchShape = this.pitchSection();
        double halfWidth = this.tipHalfWidth();
        double halfLength = this.tipHalfLength();
        double rollBefore = this.tipRoll.angle();
        double pitchBefore = this.tipPitch.angle();
        double across = 0.0;
        double along = 0.0;

        if (this.onGround()) {
            double normal = g * Math.cos(bank) * Math.cos(pitch);
            // 左が高い斜面は車体を右（+x）へ引く。右へ曲がる車体の遠心力は左へ。崖の縁へ倒れ込んでいる傾きは
            // 斜面ではないので重力の分を渡さない（渡すと箱の角を支点に回して車体を持ち上げる）。
            double lateral = (this.cliffBank ? 0.0 : g * Math.sin(bank) * Math.cos(pitch))
                    - this.speed * Math.toRadians(this.turned);
            // 機首上げの坂は車体を後ろへ引く。
            double forward = this.cliffPitch ? 0.0 : -g * Math.sin(pitch);

            // 崖の縁から乗り出した車体は転がりではなく接地のばねが倒す（{@link #settleOnGround} の CLIFF_LEAN）。
            // Tumble は箱の角の下に平らな地面があると見なして回すので、縁の偏りをここへ渡すと、角の下が空でも
            // 車体ごと持ち上げて宙に浮かせた。
            if (Math.abs(this.tipRoll.angle()) > SIDE_DOWN) {
                // 側面や屋根は履帯より強く地面を擦る。SCRUB だけでは横倒しの車体が側面と屋根の間を数秒揺れ続け、
                // そのたびに持ち上げが上下して浮いて見えた。
                this.tipRoll.damp(SIDE_DOWN_SCRUB);
                this.tipPitch.damp(SIDE_DOWN_SCRUB);
            }

            across = this.tipRoll.step(rollShape, lateral, normal);
            along = this.tipPitch.step(pitchShape, forward, normal);
        } else {
            this.tipRoll.drift();
            this.tipPitch.drift();
        }

        // 支点が地面に留まるよう車体ごと横へずらす。原点（底面の基準点）は重心の下にあり、傾けば横へ出る。
        double right = across + Tumble.rotatedX(rollShape.origin(), this.tipRoll.angle())
                - Tumble.rotatedX(rollShape.origin(), rollBefore);
        double ahead = along + Tumble.rotatedX(pitchShape.origin(), this.tipPitch.angle())
                - Tumble.rotatedX(pitchShape.origin(), pitchBefore);
        Vec3 forward = this.headingVector();
        Vec3 side = new Vec3(-forward.z, 0.0, forward.x);
        Vec3 shift = side.scale(right).add(forward.scale(ahead));

        this.tipLift = this.tipLiftFor();
        this.setPos(this.getX() + shift.x, this.getY() + this.tipLift, this.getZ() + shift.z);

        if (this.onGround()) {
            this.handOverAtDrop(halfWidth, halfLength);
        }
    }

    /**
     * 段や崖の縁を越えて倒れていく車体が、下の本物の地面に着いたら、その傾きを地面に沿う姿勢（ばね）へ渡して
     * 転がりをやめる。
     *
     * <p>{@link Tumble} は支点と同じ高さに平らな地面が続いていると見なして解く。縁の向こうの地面がもっと低くても
     * 前面が仮想の床に着く 90 度まで回り、車首を下にして穴の中に立ったまま止まった。倒れていく側の端の真下を
     * 読み、その端が地面に届いた時点の角度を {@code hullPitch} / {@code hullBank} へ移す。ばねはその後、縁から下の
     * 地面へ掛けての傾きに車体を寝かせる。平らな地面では端が届くのは角度 0 なので何もしない。
     */
    private void handOverAtDrop(double halfWidth, double halfLength) {
        double pitch = this.tipPitch.angle();
        double roll = this.tipRoll.angle();
        boolean pitchOver = Math.abs(pitch) > HAND_OVER_MIN && Math.abs(pitch) < HAND_OVER_MAX;
        boolean rollOver = Math.abs(roll) > HAND_OVER_MIN && Math.abs(roll) < HAND_OVER_MAX;

        if (!pitchOver && !rollOver) {
            return;
        }

        Quaternionf now = this.buildAttitude();
        // 角度が負なら前（右）が下がっている。
        boolean pitchTouches = pitchOver && this.touchesBelow(now,
                new Vec3(0.0, 0.0, pitch < 0.0 ? halfLength : -halfLength));
        boolean rollTouches = rollOver && this.touchesBelow(now,
                new Vec3(roll < 0.0 ? halfWidth : -halfWidth, 0.0, 0.0));

        if (!pitchTouches && !rollTouches) {
            return;
        }

        double before = this.tipLift;

        // 回る勢いも一緒に渡す。角度だけ渡すと、倒れていく車体が縁の下に着いた瞬間にぴたりと止まった。
        if (pitchTouches) {
            this.hullPitch = Mth.clamp(this.hullPitch + (float) Math.toDegrees(pitch), -60.0F, 60.0F);
            this.hullPitchRate = (float) Math.toDegrees(this.tipPitch.rate());
            this.tipPitch.set(0.0, 0.0);
        }

        if (rollTouches) {
            this.hullBank = Mth.clamp(this.hullBank - (float) Math.toDegrees(roll), -60.0F, 60.0F);
            this.hullBankRate = (float) -Math.toDegrees(this.tipRoll.rate());
            this.tipRoll.set(0.0, 0.0);
        }

        this.setXRot(-this.hullPitch);
        this.tipLift = this.tipLiftFor();
        this.setPos(this.getX(), this.getY() - before + this.tipLift, this.getZ());
    }

    /** 車体の点（右・上・前）が、その真下の地面に届いているか。 */
    private boolean touchesBelow(Quaternionf attitude, Vec3 body) {
        Vec3 at = this.position().add(Attitude.toWorld(attitude, body));
        double ground = this.groundUnder(at, at.y);

        return !Double.isNaN(ground) && at.y <= ground + HAND_OVER_REACH;
    }

    /**
     * 転がりが原点を持ち上げる高さ。立っていれば0。
     *
     * <p>重心の高さ（一番低い頂点から）の立っているときからの増分に、原点の重心に対する高さの変化を足す。
     * 2軸は別々に解いているので、原点はロールで回してからピッチで回す。
     */
    private double tipLiftFor() {
        Tumble.Section roll = this.rollSection();
        Tumble.Section pitch = this.pitchSection();
        double rollAngle = this.tipRoll.angle();
        double pitchAngle = this.tipPitch.angle();
        double[] o = roll.origin();
        double oy = o[1];
        double rolledY = Tumble.rotatedY(o, rollAngle);
        double ahead = pitch.origin()[0];
        double originY = ahead * Math.sin(pitchAngle) + rolledY * Math.cos(pitchAngle);

        return roll.lift(rollAngle) - roll.height() + pitch.lift(pitchAngle) - pitch.height() + originY - oy;
    }

    /** 重心から車体の底面まで。 */
    private double tipHeight() {
        return Math.max(this.rollSection().height(), 0.25);
    }

    private double tipHalfWidth() {
        return Math.max(this.footprint().baseHalfWidth(this.getStats().suspension()), 0.25);
    }

    private double tipHalfLength() {
        return Math.max(this.footprint().baseLength(this.getStats().suspension()), 0.5) * 0.5;
    }

    /** 横転の断面。箱が無ければ接地面の幅と車高の長方形。 */
    private Tumble.Section rollSection() {
        Tumble.Section section = this.footprint().roll();

        return section != null ? section : Tumble.Section.rectangle(this.tipHalfWidth(), this.boxHeight());
    }

    /** 前転の断面。 */
    private Tumble.Section pitchSection() {
        Tumble.Section section = this.footprint().pitch();

        return section != null ? section : Tumble.Section.rectangle(this.tipHalfLength(), this.boxHeight());
    }

    /** 車高の半分。箱が無い車両の代役の断面に。 */
    private double boxHeight() {
        Footprint shape = this.footprint();
        double height = shape.isEmpty() ? this.hitbox().height() : shape.top() - shape.bottom();

        return Math.max(height, 0.5) * 0.5;
    }

    /**
     * 倒れた車体を履帯の上へ戻す。レンチから、サーバーで。
     *
     * <p>転がりを消して姿勢を地面の平面へ戻し、立っていた高さまで下ろす。物理を回しているのが運転席の
     * クライアントだと、ここで直してもその側の転がりが次の報告で上書きするので、乗っている者は降ろす——
     * 倒れた車両の中にいる者にできることは、もともと降りること以外に無い。
     */
    private InteractionResult right(Player player) {
        if (Math.abs(this.speed) > STANDSTILL || this.isCargo()) {
            return InteractionResult.PASS;
        }

        this.ejectPassengers();
        this.setPos(this.getX(), this.getY() - this.tipLift, this.getZ());
        this.tipRoll.set(0.0, 0.0);
        this.tipPitch.set(0.0, 0.0);
        this.tipLift = 0.0;
        this.hullBank = 0.0F;
        this.hullBankRate = 0.0F;
        this.hullPitch = 0.0F;
        this.hullPitchRate = 0.0F;
        // 降ろした後はサーバーが物理を回す。拾い直し（takeTip）は届いていた倒れた姿勢を読むので、させない。
        this.drivenHere = true;
        this.attitude = this.buildAttitude();
        this.attitudeO = new Quaternionf(this.attitude);
        this.entityData.set(DATA_ATTITUDE, new Quaternionf(this.attitude));
        this.setXRot(0.0F);
        this.level().playSound(null, this.blockPosition(), SoundEvents.ANVIL_PLACE, SoundSource.NEUTRAL,
                0.6F, 0.7F);

        return InteractionResult.CONSUME;
    }

    /** 履帯が地面を噛めないほど傾いているか。 */
    public boolean overturned() {
        return Math.abs(this.tipRoll.angle()) > OVERTURNED || Math.abs(this.tipPitch.angle()) > OVERTURNED;
    }

    /**
     * 届いている姿勢が、地面の傾きでは説明できない転倒か。{@link #takeTip} と同じ判定で、斜面に乗っている
     * 45 度超は転倒ではない。レンチで起こすか畳むかの分かれ目。
     */
    private boolean looksTipped() {
        float bank = Attitude.bank(this.attitude);
        float pitch = -Attitude.elevation(this.attitude) - this.hullLay();
        float keptBank = this.hullBank;
        float keptPitch = this.hullPitch;
        this.hullBank = bank;
        this.hullPitch = pitch;
        boolean tipped = Math.abs(bank) > TIP_EVIDENT && !this.restsOnTracks(true)
                || Math.abs(pitch) > TIP_EVIDENT && !this.restsOnTracks(false);
        this.hullBank = keptBank;
        this.hullPitch = keptPitch;

        return tipped;
    }

    /**
     * 物理を回し始めた側が、届いていた姿勢から転がりを拾い直す。地面の傾きでは説明できない角度——45度を
     * 超える傾き——だけを転がりと読む。それ以下はばねの姿勢がすぐ地面へ寄せ直す。
     */
    private void takeTip() {
        if (!this.tipRoll.upright() || !this.tipPitch.upright()) {
            return;
        }

        float bank = Attitude.bank(this.attitude);
        float pitch = -Attitude.elevation(this.attitude) - this.hullLay();
        // 角度だけでは斜面と転倒を分けられない。45 度の階段では車体の傾きが 39〜50 度を振れるので、降りた
        // 瞬間に 48 度の車体を転倒と読み、Tumble の持ち上げで車体ごと宙に浮かせてから後ろへ倒していた。
        // 履帯の両端がその傾きで地面に着いていれば、それは斜面の姿勢であってばねの物。
        this.hullBank = bank;
        this.hullPitch = pitch;

        if (Math.abs(bank) > TIP_EVIDENT && !this.restsOnTracks(true)) {
            this.tipRoll.set(-Math.toRadians(bank), 0.0);
            this.hullBank = 0.0F;
            this.hullBankRate = 0.0F;
        }

        if (Math.abs(pitch) > TIP_EVIDENT && !this.restsOnTracks(false)) {
            this.tipPitch.set(Math.toRadians(pitch), 0.0);
            this.hullPitch = 0.0F;
            this.hullPitchRate = 0.0F;
        }

        this.hullPitch = Mth.clamp(this.hullPitch, -60.0F, 60.0F);
        this.hullBank = Mth.clamp(this.hullBank, -60.0F, 60.0F);
        this.tipLift = this.tipLiftFor();
    }

    /**
     * 今の {@code hullPitch} / {@code hullBank} で、接地面の両端（{@code across} なら左右、でなければ前後）の
     * 下に、その端の高さから登坂能力の範囲に地面があるか。あれば車体はその傾きの地面に乗っている。
     */
    private boolean restsOnTracks(boolean across) {
        Footprint footprint = this.footprint();
        GroundVehicleDefinition.Suspension suspension = this.getStats().suspension();
        double climb = Math.max(suspension.climbHeight(), 1.0);
        double front = footprint.baseFront(suspension);
        double back = footprint.baseBack(suspension);
        double halfWidth = footprint.baseHalfWidth(suspension);

        if (front - back <= 0.0 || halfWidth <= 0.0) {
            return false;
        }

        for (int end = 0; end < 2; end++) {
            boolean touched = false;

            for (int i = 0; i < 2 && !touched; i++) {
                double s = across ? (i == 0 ? front : back) : (end == 0 ? front : back);
                double t = across ? (end == 0 ? -halfWidth : halfWidth) : (i == 0 ? -halfWidth : halfWidth);
                double level = this.hullLevel(s, t);
                double raw = this.groundUnder(this.onHull(s, t), level);
                double ground = this.supportUnder(this.onHull(s, t), level, suspension.climbHeight(), raw);
                touched = !Double.isNaN(ground) && Math.abs(ground - level) <= climb;
            }

            if (!touched) {
                return false;
            }
        }

        return true;
    }

    @Override
    public double mass() {
        float written = this.getStats().hull().mass();

        if (written > 0.0F) {
            return written;
        }

        // 書かれていなければ箱から。主力戦車（接地 3.7×6、車高 2.9）でおよそ 55 トンになる密度。
        GroundVehicleDefinition.Suspension suspension = this.getStats().suspension();

        return Math.max(suspension.contactWidth() * suspension.contactLength() * this.hitbox().height()
                * ESTIMATED_DENSITY, 500.0);
    }

    /**
     * 押しを足す。車首方向は速度へ、横は滑りへ、上は跳ね上がりへ。重心から外れた押しは転がりを回す。
     */
    @Override
    public void applyShove(Vec3 impulse, Vec3 at, boolean tilts) {
        if (this.isCargo()) {
            return;
        }

        Vec3 forward = this.headingVector();
        Vec3 side = new Vec3(-forward.z, 0.0, forward.x);

        this.speed += (float) impulse.dot(forward);
        Vec3 was = this.getDeltaMovement();
        this.setDeltaMovement(was.add(side.scale(impulse.dot(side))));

        if (impulse.y > 0.0) {
            this.fallSpeed = Math.max(this.fallSpeed, 0.0) + impulse.y;
            this.setOnGround(false);
        }

        double b = this.tipHeight();
        double halfWidth = this.tipHalfWidth();
        double halfLength = this.tipHalfLength();
        Vec3 centre = this.position().add(0.0, this.tipLift + b, 0.0);
        Vec3 torque = at.subtract(centre).cross(impulse);
        // 断面の反時計回りは、ロールでは車首の逆まわり、ピッチでは右まわり。
        if (tilts) {
            // 慣性は支点（一番遠い角）まわり。箱の凸包から。
            Tumble.Section roll = this.rollSection();
            Tumble.Section pitch = this.pitchSection();
            this.tipRoll.kick(-torque.dot(forward) / (roll.gyration() + roll.reach() * roll.reach()));
            this.tipPitch.kick(torque.dot(side) / (pitch.gyration() + pitch.reach() * pitch.reach()));
        }

        // 鉛直まわりの分は向きを変える。鎖で横から引かれた車体は鎖の方へ首を振る。ヨーの正は右回り（上から見て
        // 時計回り）で、上向きの軸まわりの回転とは逆。履帯の横の摩擦が大半を食うので、効くのは grip の残り。
        float swing = (float) Math.toDegrees(-torque.y / ((halfLength * halfLength + halfWidth * halfWidth) / 3.0))
                * YAW_GIVE;
        this.heading = Mth.wrapDegrees(this.heading + swing);
        this.setYRot(this.heading);
        if (!this.getStats().turret().hullElevation()) {
            this.turretYaw = this.getStats().turret().clampYaw(this.turretYaw - swing);
        }
    }

    /** 車体の指向を水平面上の単位ベクトルで。 */
    private Vec3 headingVector() {
        float radians = this.heading * DEG_TO_RAD;

        return new Vec3(-Mth.sin(radians), 0.0, Mth.cos(radians));
    }

    /** ある区間の高低差から傾斜角（度）を求める。 */
    private static float slopeAngle(double high, double low, double span) {
        if (Double.isNaN(high) || Double.isNaN(low) || span <= 0.0) {
            return 0.0F;
        }

        return (float) (Math.atan2(high - low, span) * (180.0 / Math.PI));
    }

    /** 2つの読み値の平均。片方しか有効でなければその値。 */
    private static double mean(double a, double b) {
        if (Double.isNaN(a)) {
            return b;
        }

        if (Double.isNaN(b)) {
            return a;
        }

        return (a + b) * 0.5;
    }

    private static float approach(float current, float target, float step) {
        if (step <= 0.0F) {
            return target;
        }

        return current < target
                ? Math.min(current + step, target)
                : Math.max(current - step, target);
    }

    /** 同じ処理を、円周上の近い側を通って行う版。 */
    private static float approachAngle(float current, float target, float step) {
        float difference = Mth.wrapDegrees(target - current);

        if (step <= 0.0F || Math.abs(difference) <= step) {
            return Mth.wrapDegrees(target);
        }

        return Mth.wrapDegrees(current + Math.signum(difference) * step);
    }

    // ------------------------------------------------------------------
    // 他者が運転している場合
    // ------------------------------------------------------------------

    /**
     * 運転手が降りてこの側が運転をやめるtickに備え、引き継ぎ状態を維持する。
     *
     * <p>この側で運転される車両は2つの物を置き去りにし、どちらも運転手が<em>乗り込んだ</em>時点の位置を指した
     * まま止まる。1つ目は下の lerp で、運転中は単に走らないので最後に通知された値を保つ。2つ目はもっと厄介だ。
     * 追跡エンティティの位置は前回位置からの<em>差分</em>として届き、両端がその基準を各自保持するのだが、バニラ
     * はローカルプレイヤーが運転中の車両についてはそうしたパケットを全て捨てる——デコード前に捨てるので、
     * クライアント側の基準は決して更新されない。更新されるのは絶対位置が来たときだけで、サーバーがそれを送るのは
     * 400tickに1回。
     *
     * <p>運転中は何も表面化しない。この側は自前の物理で車両を描いており、パケットは無視されているからだ。表面化
     * するのは運転手が降りた瞬間だ。ようやく次の差分がデコードされ、その基準は運転20秒分古いことすらありうる。
     * そして車両はその差分の先へ戻される——乗員には、今降りたばかりの戦車が来た道を走り去っていくように見える。
     * ここで毎tick基準を進めるコストはベクトル1つで、引き継ぎは最悪でも1tick前の位置から始まる。
     */
    private void holdPosition() {
        this.lerpSteps = 0;
        this.syncPacketPositionCodec(this.getX(), this.getY(), this.getZ());
    }

    /**
     * サーバーが最後に送った位置へ、瞬間移動ではなくなめらかに寄せる。
     *
     * <p>この側で誰も運転していない車両は1tickに1つの位置として届き、そのまま採用すればいずれも階段状の跳躍に
     * なる。数tickかけて広げれば走行している車両になる。実際そうなのだから。
     */
    private void tickLerp() {
        if (this.lerpSteps <= 0) {
            return;
        }

        double x = this.getX() + (this.lerpX - this.getX()) / this.lerpSteps;
        double y = this.getY() + (this.lerpY - this.getY()) / this.lerpSteps;
        double z = this.getZ() + (this.lerpZ - this.getZ()) / this.lerpSteps;
        float yaw = this.getYRot() + Mth.wrapDegrees((float) this.lerpYRot - this.getYRot()) / this.lerpSteps;

        this.lerpSteps--;
        this.setPos(x, y, z);
        this.setYRot(yaw);
    }

    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) {
        this.lerpX = x;
        this.lerpY = y;
        this.lerpZ = z;
        this.lerpYRot = yRot;
        this.lerpSteps = LERP_TICKS;
    }

    @Override
    public double lerpTargetX() {
        return this.lerpSteps > 0 ? this.lerpX : this.getX();
    }

    @Override
    public double lerpTargetY() {
        return this.lerpSteps > 0 ? this.lerpY : this.getY();
    }

    @Override
    public double lerpTargetZ() {
        return this.lerpSteps > 0 ? this.lerpZ : this.getZ();
    }

    @Override
    public float lerpTargetYRot() {
        return this.lerpSteps > 0 ? (float) this.lerpYRot : this.getYRot();
    }

    /** この車両が砲架を積める荷台を持つか。 */
    public boolean hasBed() {
        return this.getStats().hull().bed().isPresent();
    }

    /** 荷台に積めるのは据え置きの砲架だけ。自走する車両は荷台に乗る寸法でも意味でもない。 */
    @Override
    protected boolean canHold(VehicleEntityBase cargo) {
        return this.hasBed() && !this.isWrecked() && cargo instanceof GroundVehicleEntity gun
                && gun.getStats().isEmplacement();
    }

    /** 荷台の上の人はトラックと一緒に動き、轢かれない。{@link VehicleEntityBase#holdsInside} 参照。 */
    @Override
    public boolean holdsInside(Entity rider) {
        return this.getStats().hull().bed()
                .filter(bed -> bed.holds(Attitude.toBody(this.attitude, rider.position().subtract(this.position()))))
                .isPresent();
    }

    /**
     * プレイヤーの視線が荷台の床に当たる点（車両の軸）。荷台の外を見ていれば一番近い床の点で、地面から
     * 横の板を指しても積める。視線が床と平行に近いときは、視線上で荷台の中心に一番近い点を使う。
     */
    public Vec3 bedSpot(Player player) {
        GroundVehicleDefinition.Bed bed = this.getStats().hull().bed().orElseThrow();
        Vec3 eye = Attitude.toBody(this.attitude, player.getEyePosition().subtract(this.position()));
        Vec3 look = Attitude.toBody(this.attitude, player.getViewVector(1.0F));
        double along = Math.abs(look.y) > 0.05 && (bed.anchor().y - eye.y) / look.y > 0.0
                ? (bed.anchor().y - eye.y) / look.y
                : Math.max(bed.anchor().subtract(eye).dot(look), 0.0);

        return bed.nearest(eye.add(look.scale(along)));
    }

    /** 荷台のその点が既に別の砲架で塞がっているか。原点どうしの距離で問う。 */
    public boolean bedOccupiedAt(Vec3 spot) {
        for (Entity aboard : this.getPassengers()) {
            if (aboard instanceof VehicleEntityBase cargo
                    && cargo.getHoldOffset().distanceToSqr(spot) < BED_SPACING * BED_SPACING) {
                return true;
            }
        }

        return false;
    }

    /**
     * 乗員の体を車体の向きに合わせ、頭はそのままにする。
     *
     * <p>航空機とは意図的に異なる。航空機は搭乗者の視界を機体と共に回す。キー操作で飛ばす以上、視界も進行方向を
     * 向いていた方がよいからだ。戦車は視界で照準する。車体と共に視界を回せば、運転手が操縦桿に触れるたび砲が
     * 目標から引き剥がされる——{@link #steer} のスタビライザーがまさに防いでいる事態だ。
     */
    @Override
    protected void positionRider(Entity passenger, Entity.MoveFunction moveFunction) {
        super.positionRider(passenger, moveFunction);
        passenger.setYBodyRot(this.getYRot());
    }

    @Override
    public void onPassengerTurned(Entity passenger) {
        passenger.setYBodyRot(this.getYRot());
    }

    /**
     * 降車者を車両の脇の地面、車体から離れた場所へ降ろす。
     *
     * <p>Minecraft の既定は素の直方体の天面中央へ落とすことで、この車両にとってそれは最悪の場所だ。素の直方体
     * には何も衝突しないので、その天面は砲塔の30cmほど内側にある。そこへ置かれた乗員は固体のパーツ箱の中に立つ
     * ことになる——そして箱は内側からクリックできない。ピックは線が箱へ<em>入る</em>位置を問うが、内側から
     * 始まる線は入らないからだ。つまり戦車へ乗り直せない。降りたことへの報いとしてはひどい。
     *
     * <p>実際に人が降りる順で4か所を試す。左側面、右側面、後方、前方。各所は世界に対しても<em>車両自身の箱</em>
     * に対しても空いている必要があり、それは {@code noCollision} が検査してくれる。降車済みの者にとってパーツは
     * 通常の固体エンティティだからだ。4か所とも駄目なら天面へ——最も高い箱の内部ではなく上に置く。少なくとも
     * 立てる場所ではある。
     */
    @Override
    public Vec3 getDismountLocationForPassenger(LivingEntity passenger) {
        Footprint footprint = this.footprint();

        if (footprint.isEmpty()) {
            return super.getDismountLocationForPassenger(passenger);
        }

        Vec3 forward = this.headingVector();
        Vec3 right = new Vec3(-forward.z, 0.0, forward.x);
        double clearance = passenger.getBbWidth() * 0.5 + DISMOUNT_MARGIN;
        Vec3[] beside = {
                right.scale(-(footprint.halfWidth() + clearance)),
                right.scale(footprint.halfWidth() + clearance),
                forward.scale(footprint.back() - clearance),
                forward.scale(footprint.front() + clearance)};

        for (Vec3 offset : beside) {
            Vec3 spot = this.position().add(offset);
            double ground = this.groundUnder(spot);

            // 窓は崖の下まで届くが、乗員をそこへ降ろしはしない。
            if (Double.isNaN(ground) || ground < this.getY() - DISMOUNT_DROP) {
                continue;
            }

            Vec3 candidate = new Vec3(spot.x, ground, spot.z);
            AABB room = passenger.getDimensions(passenger.getPose()).makeBoundingBox(candidate);

            if (WorldShape.noCollision(this.level(), passenger, room)) {
                return candidate;
            }
        }

        return this.position().add(0.0, footprint.top(), 0.0);
    }

    // ------------------------------------------------------------------
    // 操作を受ける
    // ------------------------------------------------------------------

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        // クライアントにこれを判断する立場は無く、試みてもならない。AircraftEntity.interact の同じ注記参照。
        // 全てに yes を返し、何が起きたかはサーバーが決める。
        if (this.level().isClientSide) {
            return InteractionResult.SUCCESS;
        }

        // 鎖か鋏を持っていれば、それは牽引の操作。TowChain 参照。
        InteractionResult chained = TowChain.interact(this, player, hand);

        if (chained != null) {
            return chained;
        }

        ItemStack held = player.getItemInHand(hand);

        // 弾薬箱は搭乗より先に見る。砲弾を抱えて戦車へ歩み寄る者は装填したいのであって、乗り込みたいので
        // はない。入る場所が無ければクリックは素通りして通常どおり乗車になる——満載の車両を撫でて弾薬を
        // 1個失うことは起きない。
        // 名前の付いた1弾種は、汎用の弾薬箱より先に見る。徹甲弾を抱えて歩み寄る者は、その弾を積みたい
        // のであって「砲弾なら何でも」ではない。
        if (this.getStats().isShip() && held.getItem() instanceof com.ashvehicles.item.VehicleItem<?> machine) {
            InteractionResult placed = machine.placeOnDeck(player, held, this);

            if (placed.consumesAction()) {
                return placed;
            }
        }

        if (held.getItem() instanceof AmmunitionItem round) {
            InteractionResult loaded = this.loadRound(player, held, round.getAmmunitionId());

            if (loaded.consumesAction()) {
                return loaded;
            }
        }

        // 発射機に込める1発。筒が撃つ兵装と同じ id のアイテムだけが入る（TurretLauncher.load）。
        if (held.getItem() instanceof WeaponItem round) {
            InteractionResult loaded = this.loadLauncher(player, held, round.getWeaponId());

            if (loaded.consumesAction()) {
                return loaded;
            }
        }

        // 燃料缶は搭乗より先に見る。缶を持って戦車へ歩み寄る者は給油したいのであって、乗り込みたいのでは
        // ない。満タンなら缶は減らず、クリックは素通りして通常どおり乗車になる。
        if (held.getItem() instanceof FuelItem && FuelItem.refuel(this, player, held)) {
            return InteractionResult.CONSUME;
        }

        if (held.getItem() instanceof WrenchItem) {
            // 倒れた車両にレンチを当てれば、畳むのではなく起こす。畳みたければ起こしてからもう一度。
            // 転がりを持っているのは物理を回している側なので、運転席のクライアントが回していればサーバーの
            // 転がりは0。届いている姿勢からも読む。
            if (this.overturned() || this.looksTipped()) {
                return this.right(player);
            }

            return this.dismantle(player);
        }

        // 砲架のアイテムは荷台へ積む。荷台の砲を指していてもトラックへ渡す——床が砲で隠れていても積めるように。
        if (held.getItem() instanceof GroundVehicleItem item) {
            GroundVehicleEntity truck = this.hasBed() ? this
                    : this.getVehicle() instanceof GroundVehicleEntity carrier && carrier.hasBed() ? carrier : null;

            if (truck != null) {
                InteractionResult loaded = item.loadOntoBed(truck, player, held);

                if (loaded != InteractionResult.PASS) {
                    return loaded;
                }
            }
        }

        // 牽引砲には乗り込む場所が無い。ここまで来たクリックには装填でもなく給油でもない意味しか残って
        // おらず、それはハンドルを掴むことだ——そしてそれは押している間の操作なので、クリック1回として
        // ここへは届かない。{@code GunCrewHandler} が押下そのものを読む。
        if (this.isCrewed()) {
            return InteractionResult.PASS;
        }

        // 弾を持ったクリックは装填の操作。入らなくても乗せず、理由の候補を言う。
        if (held.getItem() instanceof AmmunitionItem || held.getItem() instanceof WeaponItem) {
            player.displayClientMessage(
                    Component.translatable("message.ashvehicles.cannot_load", held.getHoverName()), true);
            return InteractionResult.CONSUME;
        }

        if (!this.canAddPassenger(player)) {
            return InteractionResult.PASS;
        }

        // エレベーターの上か、格納庫側のその口に立つ者は、乗艦ではなく昇降を求めている。
        if (this.isCarrier() && held.isEmpty()) {
            Vec3 at = this.toDeck(player.position());
            int index = CarrierLayout.elevatorAt(at.x, at.z, 3.0);

            if (index >= 0 && at.y > CarrierLayout.DECK - CarrierLayout.ELEVATOR_TRAVEL - 1.0
                    && at.y < CarrierLayout.DECK + 2.0) {
                this.toggleElevator(index, player);

                return InteractionResult.CONSUME;
            }
        }

        // force 指定。ここでの意味は、ボートを降りた後にバニラが課す3秒待ちを適用しないというだけ。あの遅延は
        // 歩いて乗り込んでしまう乗り物のための物で、意図的にクリックが要る乗り物では邪魔でしかない。何か確認
        // しようと降りた乗員はすぐ乗り直したいのだ。force が飛ばす2つの検査は上で行っている——スニーク中は
        // 乗らない、満員の車両にも乗らない。
        return player.startRiding(this, true) ? InteractionResult.CONSUME : InteractionResult.PASS;
    }

    /**
     * 手にある1弾種を、それを受け付ける架台へ積み込む。
     *
     * <p>汎用の弾薬箱（{@link #loadAmmo}）と対になる道。あちらは「砲弾なら入る」で、こちらは
     * 「この弾種を並べている架台にだけ入る」。だから 120mm 徹甲弾を 125mm の戦車へ差し出しても何も
     * 起きず、クリックは素通りして乗車になる。
     *
     * <p>探す順は主砲・同軸機銃・発射筒で、そこも汎用の箱と同じ。同じ弾種を2箇所が並べている車両では
     * 主砲が先に満ちる。
     *
     * @return 何か入ったなら CONSUME。入らなければ PASS
     */
    private InteractionResult loadRound(Player player, ItemStack held, ResourceLocation round) {
        if (this.isWrecked() || Math.abs(this.speed) > STANDSTILL) {
            return InteractionResult.PASS;
        }

        int offered = held.getCount();

        for (Armament station : Armament.VALUES) {
            int capacity = switch (station) {
                case MAIN -> this.gun.capacity();
                case COAX -> this.coax.capacity();
                case MISSILE -> this.launcher.capacity();
            };
            int taken = Magazine.load(this, station, round, capacity, offered);

            if (taken == 0) {
                continue;
            }

            // 架台に入り切らない分は、同じクリックで独立砲塔へ配る。
            held.consume(taken + this.turrets.load(round, offered - taken).taken(), player);
            // 人力装填の砲では、今込めた弾がそのまま薬室の弾になる。弾倉は1回の装填分しか無く
            // （{@code BuiltInGun.capacity} 参照）、そこに入っている物以外を選べる余地が無いからだ。
            // 選び直さないと、榴弾を込めた砲が「徹甲弾を選択中・残弾0」のまま撃てなくなる——弾種を切り
            // 替える手段は乗員のホイールしかなく、乗る場所が無い。
            if (this.isCrewed()) {
                Magazine.select(this, station, round);
            }

            WeaponMounts.playLoadSound(this, true);
            // 何がどこへ入ったかを言う。弾種を積む車両では「どの架台か」だけでは足りない——同じ架台が
            // 3種類を持っているので、入ったのがどれかこそ知りたいことだ。
            player.displayClientMessage(Component.translatable("message.ashvehicles.loaded_round",
                    Component.translatable("item." + round.getNamespace() + "." + round.getPath()),
                    Magazine.rounds(this, station, round), Magazine.total(this, station), capacity), true);

            return InteractionResult.CONSUME;
        }

        // 独立砲塔は最後。固定の3架台のどれも受け取らなかった弾だけがここへ来る。砲塔は種類ごとの内訳を
        // 持たないので、言えるのは「どの砲塔に何発入ったか」だけだ。{@link TurretStations#load} 参照。
        TurretStations.Loaded loaded = this.turrets.load(round, offered);

        if (loaded.happened()) {
            held.consume(loaded.taken(), player);
            WeaponMounts.playLoadSound(this, true);
            player.displayClientMessage(Component.translatable("message.ashvehicles.loaded_round",
                    Component.translatable("item." + round.getNamespace() + "." + round.getPath()),
                    this.turrets.roundsOf(loaded.station()), this.turrets.roundsOf(loaded.station()),
                    this.turrets.capacityOf(loaded.station())), true);

            return InteractionResult.CONSUME;
        }

        return InteractionResult.PASS;
    }

    /**
     * 手にある弾薬箱を、それが入る弾倉へ押し込む。かつて車両が持っていた弾庫と装填手の仕事は、全部この1
     * クリックになった。
     *
     * <p><b>1回のクリックで、入るだけ入る。</b> 砲弾40発の戦車に1発ずつ40回クリックさせる仕組みは装填では
     * なく作業だ。手にあるスタックのうち弾倉に収まる分を取り、残りは手に残る。
     *
     * <p>探す順は主砲・同軸機銃・発射筒。同じ種類を2箇所が受け付ける車両——主砲も機関砲で同軸も機関砲の
     * 場合——では主砲が先に満ちる。主兵装だからだ。1回のクリックが満たすのは1箇所だけで、それは
     * 「何が装填されたか」を1行で言えるようにするためでもある。
     *
     * <p><b>停止している車両だけ。</b> 揺れている車体に砲弾を手渡す者はいない。以前この規則は装填の側に
     * 書かれていたが、今は装填する者が車外に立っているので、車両が答える。
     *
     * @return 何か入ったなら CONSUME。入らなければ PASS で、クリックは乗車などの本来の意味へ流れる
     */
    /**
     * 出撃整備。燃料を満たしたうえで、主砲・同軸・発射筒・独立砲塔の弾倉を満たす。
     *
     * <p><b>弾種を並べた架台は種類で割る。</b> 収容40発の砲に徹甲弾40発を積んで出すのは、選べる物を
     * 全部持たせることにならない。均等に割り、割り切れない分は先頭——車両ファイルが最初に書いた弾種、
     * つまりその砲の常用弾——へ回す。
     */
    @Override
    public void rearm() {
        super.rearm();

        if (this.level().isClientSide) {
            return;
        }

        for (Armament station : Armament.VALUES) {
            if (!station.exists(this)) {
                continue;
            }

            int capacity = switch (station) {
                case MAIN -> this.gun.capacity();
                case COAX -> this.coax.capacity();
                case MISSILE -> this.launcher.capacity();
            };
            List<ResourceLocation> types = Magazine.types(this, station);

            if (types.isEmpty()) {
                switch (station) {
                    case MAIN -> this.gun.fill();
                    case COAX -> this.coax.fill();
                    case MISSILE -> {
                        ResourceLocation round = this.launcher.round();

                        if (round != null) {
                            this.launcher.load(round, capacity);
                        }
                    }
                }

                continue;
            }

            for (int at = 0; at < types.size(); at++) {
                ResourceLocation type = types.get(at);
                int perItem = Math.max(1, Definitions.ammunition(type).perItem());
                int share = capacity / types.size() / perItem;

                Magazine.load(this, station, type, capacity, at == 0 ? share + capacity % types.size() : share);
            }

            Magazine.select(this, station, types.get(0));
        }

        for (int index = 0; index < this.turrets.count(); index++) {
            for (ResourceLocation round : this.turrets.station(index).ammunition()) {
                // 1回で1砲塔ぶんだけ差し出す。多く出すと最初の弾種が全砲塔へ配られる。
                int perItem = Math.max(1, Definitions.ammunition(round).perItem());
                this.turrets.load(round, this.turrets.capacityOf(index) / perItem);
            }
        }
    }

    /**
     * 発射機にその兵装を込める。停止中だけで、筒が撃つ物でなければ何もせず通常のクリックへ譲る。
     *
     * <p>主砲と同軸へ入る物は弾種のアイテム（{@link #loadRound}）で、ここへは来ない。
     */
    private InteractionResult loadLauncher(Player player, ItemStack held, ResourceLocation weapon) {
        if (this.isWrecked() || Math.abs(this.speed) > STANDSTILL) {
            return InteractionResult.PASS;
        }

        int taken = this.launcher.load(weapon, held.getCount());
        Component where = Component.translatable("station.ashvehicles.launcher");
        int rounds = this.getMissiles();
        int capacity = this.launcher.capacity();

        if (taken == 0) {
            return InteractionResult.PASS;
        }

        held.consume(taken, player);
        WeaponMounts.playLoadSound(this, true);
        // 弾倉は車両の同期データにあるので、乗っていない者の画面には何も出ない。装填したことが分かる手段は
        // 音とこの1行しかなく、行為の結果——どこへ何発入り、満載まであとどれだけか——はここでしか言えない。
        player.displayClientMessage(Component.translatable("message.ashvehicles.loaded",
                where, rounds, capacity), true);

        return InteractionResult.CONSUME;
    }

    /** 車両をアイテムへ畳み戻す。地上作業であり、誰か乗っている間は不可。 */
    private InteractionResult dismantle(Player player) {
        // 残骸は先に、別の答えを返す。畳む車両はもう無く、片付けるべき残骸とその中の金属があるだけだ。
        if (this.isWrecked()) {
            return this.salvage();
        }

        if (!this.getPassengers().isEmpty() || Math.abs(this.speed) > STANDSTILL) {
            return InteractionResult.PASS;
        }

        this.destroy(this.getDropItem());

        return InteractionResult.CONSUME;
    }

    /**
     * 自前の箱を持つ車両自身は固体ではない。固体なのは箱の方だ。
     *
     * <p>Minecraft はエンティティに正方形底面の直立直方体を1つ与えるが、7m の戦車にとってそれは小屋だ——車体が
     * 何をしていようと正方形で、斜面を横切れば履帯からかけ離れる。車両自身のファイルにある箱こそ本当の形状なので、
     * 箱が1つでもあればそちらが仕事をし、素の直方体はふりをやめる。
     *
     * <p>降板しても失う物は無い。{@link VehiclePart} が被弾・クリック・ピック結果を車両へそのまま渡すので、
     * 撃たれることも乗り込まれることも上に立たれることも従来通りここへ届く。自前の箱を持たない車両は素の直方体を
     * 保つ。さもないと一切触れられなくなるからだ。
     *
     * <p>{@link #limitToShape} と {@link #rest} により、素の直方体にはもう仕事が無い。障害物でもなく、標的でも
     * なく、車両がぶつかる相手でもなく、車両を支える物でもない。残るのは帳簿上の役割——どのチャンクセクションに
     * 登録されるか、範囲クエリで拾われるか——だけであり、描画判定に使われないことは
     * {@link #getBoundingBoxForCulling} が保証している。
     */
    @Override
    public boolean isPickable() {
        return !this.isRemoved() && this.parts.length == 0;
    }

    @Override
    public boolean canBeCollidedWith() {
        return !this.isRemoved() && this.parts.length == 0;
    }

    // ------------------------------------------------------------------
    // 永続化と GeckoLib
    // ------------------------------------------------------------------

    /**
     * 届いた独立砲塔の写しを取り込む。据えるのはサーバーなので、クライアントにとってはこれが唯一の
     * 入手経路だ。{@link TurretStations} 参照。
     */
    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);

        if (DATA_TURRETS.equals(key) && this.level().isClientSide) {
            this.turrets.load(this.entityData.get(DATA_TURRETS));
        }
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);

        float storedHeading = tag.contains("Heading") ? tag.getFloat("Heading") : this.getYRot();
        this.tipRoll.set(tag.getFloat("TipRoll"), 0.0);
        this.tipPitch.set(tag.getFloat("TipPitch"), 0.0);
        this.tipLift = tag.getDouble("TipLift");
        this.snapAttitude(storedHeading, tag.getFloat("HullPitch"), tag.getFloat("HullBank"));
        this.setHealth(tag.contains("Health") ? tag.getFloat("Health") : this.getMaxHealth());
        this.entityData.set(DATA_BROKEN, tag.getInt("Broken"));
        this.setTurret(tag.getFloat("TurretYaw"), tag.getFloat("GunPitch"));
        this.turretYawO = this.turretYaw;
        this.gunPitchO = this.gunPitch;
        this.gun.load(tag);
        this.coax.load(tag);
        this.launcher.load(tag);
        this.turrets.load(tag.getCompound("Turrets"));
        this.entityData.set(DATA_RAMP_OPEN, tag.getBoolean("RampOpen"));
        this.rampProgress = this.rampProgressO = tag.getBoolean("RampOpen") ? 1.0F : 0.0F;
        this.entityData.set(DATA_ELEVATORS, tag.getByte("Elevators"));
        // 弾種の内訳は、上の3つが残弾カウンタを埋めた後で。弾種を持つ車両では内訳の方が正しく、
        // カウンタはそこから改めて書き直される。内訳を持たない古いセーブの分もここで振り分ける。
        Magazine.restore(this, tag);
        // 古いセーブは真偽値1つしか持っていない。その頃の「真」はミサイル、「偽」は主砲だった。
        this.entityData.set(DATA_ARMAMENT, tag.contains("Armament")
                ? Armament.byName(tag.getString("Armament")).ordinal()
                : (tag.getBoolean("MissileMode") ? Armament.MISSILE : Armament.MAIN).ordinal());
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putFloat("Heading", this.heading);
        tag.putFloat("HullPitch", this.hullPitch);
        tag.putFloat("HullBank", this.hullBank);
        tag.putFloat("TipRoll", (float) this.tipRoll.angle());
        tag.putFloat("TipPitch", (float) this.tipPitch.angle());
        tag.putDouble("TipLift", this.tipLift);
        tag.putFloat("Health", this.getHealth());
        tag.putInt("Broken", this.entityData.get(DATA_BROKEN));
        tag.putFloat("TurretYaw", this.turretYaw);
        tag.putFloat("GunPitch", this.gunPitch);
        this.gun.save(tag);
        this.coax.save(tag);
        this.launcher.save(tag);
        tag.put("Turrets", this.turrets.save());
        tag.putBoolean("RampOpen", this.entityData.get(DATA_RAMP_OPEN));
        tag.putByte("Elevators", this.entityData.get(DATA_ELEVATORS));
        Magazine.save(this, tag);
        tag.putString("Armament", this.selected().name());
    }

    /**
     * アニメーションファイルからは何も再生しない。地上車両が自身に対して行うこと——砲塔、砲、転輪——は全て
     * 車両が既に把握している値に毎瞬追従する物で、
     * {@link com.ashvehicles.client.model.GroundVehicleModel#setCustomAnimations} がコードでポーズを付ける。
     * ハッチのように角度ではなく手順である物を足すなら、ここにコントローラが要る。
     */
    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.animatableCache;
    }
}
