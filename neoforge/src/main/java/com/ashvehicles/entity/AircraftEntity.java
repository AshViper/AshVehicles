package com.ashvehicles.entity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.Optional;

import javax.annotation.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.particles.ParticleTypes;

import com.ashvehicles.vehicle.VehicleChassis;
import com.ashvehicles.data.Definitions;
import com.ashvehicles.aircraft.AircraftDefinition;
import com.ashvehicles.vehicle.Attitude;
import com.ashvehicles.vehicle.Hitbox;

import com.ashvehicles.vehicle.VehicleShape;
import com.ashvehicles.client.model.AircraftAnimations;
import com.ashvehicles.particle.TintedParticleOption;
import com.ashvehicles.sensor.Sensors;
import com.ashvehicles.registry.ModParticles;
import com.ashvehicles.item.AmmunitionItem;
import com.ashvehicles.item.EquipmentItem;
import com.ashvehicles.item.FuelItem;
import com.ashvehicles.item.RackItem;
import com.ashvehicles.item.WeaponItem;
import com.ashvehicles.weapon.WeaponDefinition;
import com.ashvehicles.item.WrenchItem;
import com.ashvehicles.weapon.Dispenser;
import com.ashvehicles.weapon.TargetLock;
import com.ashvehicles.weapon.EquipmentDefinition;
import com.ashvehicles.weapon.GunStations;
import com.ashvehicles.weapon.WeaponMounts;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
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
import net.minecraft.world.item.ItemStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.common.NeoForgeMod;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.util.GeckoLibUtil;

/**
 * MOD 内の全固定翼機に共通する挙動。簡略化した飛行モデル、座席、そして機体を黒煙の穴に変えるダメージ処理。
 *
 * <p><b>物理が走る場所。</b>バニラのボート同様、航空機は「操作している側」がシミュレートする。プレイヤーが
 * 操縦桿を握っている間は操縦クライアント、それ以外はサーバー。判定は {@link #isControlledByLocalInstance()}。
 * 操縦クライアントの位置はバニラの ServerboundMoveVehiclePacket でサーバーへ送られ、ヨーとピッチも同梱される。
 * バンク角とスロットルにはバニラの対応物が無いのでクライアントが
 * {@link com.ashvehicles.network.AircraftInputPayload} で送り、サーバーが同期データへ複製して他全員へ渡す。
 */
public class AircraftEntity extends VehicleEntityBase implements GeoEntity {
    /**
     * 航空機に乗るプレイヤーを座席の点から上げる量。足は座席の 0.6 下ではなく 0.4 下に来る
     * （seat-point-is-not-the-riders-feet）。2026-11-05、乗員が沈んで見えたので 0.2 上げた。
     */
    public static final double PLAYER_RIDER_LIFT = 0.2;

    @Override
    public double riderLift(Entity passenger) {
        return passenger instanceof Player ? PLAYER_RIDER_LIFT : 0;
    }

    /** エンジン出力設定（0〜1）。他クライアントがエンジンのアニメーションを回せるよう同期する。 */
    /** エンジンの健全度（1 が無傷、0 が停止）。機体の耐久とは別に持つ。{@link #damageEngine} 参照。 */
    private static final EntityDataAccessor<Float> DATA_ENGINE =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.FLOAT);
    /** エンジンの耐久は機体の耐久のこの割合。機体より先に止まり得る。 */
    private static final float ENGINE_POOL = 0.4F;
    /** エンジンの名を持つ箱以外に当たった打撃が、エンジンへ漏れる割合。爆風もこちら。 */
    private static final float ENGINE_SPILL = 0.15F;
    /** 健全度がこれ未満でアフターバーナーを失い、スロットルの上限が下がり始め、煙を吹く。 */
    public static final float ENGINE_DAMAGED = 0.5F;
    /** これ未満では、当たるたびに火が点く（{@link DamageControl}）。 */
    public static final float ENGINE_BURNING = 0.25F;
    private static final EntityDataAccessor<Float> DATA_THROTTLE =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.FLOAT);
    /**
     * アフターバーナーの出力（0〜1）。操縦している側から送られる。
     *
     * <p>float 1つとしては珍しく3つの理由で同期している。機体が見える全クライアントはノズルからのプルームを
     * 描きエンジン音のピッチを上げるが、どちらも他の送信データからは算出できない。さらにサーバーは誰が見ていよう
     * と必要とする。バーナーの本当の代償は熱であり、シーカーがこの機体をどこまで見えるかはサーバー側で決まる。
     * {@link #reportAfterburner} 参照。
     */
    private static final EntityDataAccessor<Float> DATA_AFTERBURNER =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.FLOAT);
    /**
     * 機体の指向を回転として保持。Minecraft はエンティティに方位と仰角しか与えず、宙返り頂点で背面になった機体を
     * 表現できない。よって本当の姿勢はここが持ち、バニラの角度は後ろで追随させる。
     */
    private static final EntityDataAccessor<Quaternionf> DATA_ATTITUDE =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.QUATERNION);
    /**
     * 機体の実速度（ブロック/tick）。操縦している側から送られる。
     *
     * <p>飛行モデルを回すのは1台だけで、他のコピーは位置の流れから機体を描くしかない。その流れから速度を綺麗に
     * 逆算することはできない——更新は平均で1tickに1回届くが、正確に1tickごとではないので、2つの差は同期していない
     * 3つの時計のずれを速度として読んでしまう。値の送信コストは1tickあたりfloat 3個で、推測を完全に排除できる。
     * {@link AircraftInterpolation} 参照。
     */
    private static final EntityDataAccessor<Vector3f> DATA_VELOCITY =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.VECTOR3);
    /**
     * 自機軸周りの角速度（ラジアン/tick）。同じ理由・同じずれ対策。3つの角度ではなくスケール済み軸ベクトルで
     * 書くことで加法性を保ち、独自の継ぎ目を持たない——{@link Attitude#rotationVector} 参照。
     */
    private static final EntityDataAccessor<Vector3f> DATA_BODY_RATE =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.VECTOR3);
    /** 降着装置のセレクタ。脚は {@link #getGearCycleTicks()} tick かけて動く。 */
    /**
     * 兵装倉の扉が開いているか。
     *
     * <p>降着装置と同じ形——サーバーが持つ真偽値1つと、両側が自分で進める作動量。扉は角度ではなく手順
     * だが、脚と違って途中の姿勢に意味は無い（引っ掛かる物も、抗力も無い）ので、アニメーションファイル
     * ではなくコードで振る。{@code AircraftModel.applyPose} 参照。
     */
    private static final EntityDataAccessor<Boolean> DATA_BAY_OPEN =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.BOOLEAN);
    /**
     * 後部ハッチが開いているか。
     *
     * <p>兵装倉の扉とまったく同じ形——サーバーが持つ真偽値1つと、両側が自分で進める作動量。倉と分けて
     * あるのは、この2つが同じ機体の別の物だからだ。倉の扉は開けばレーダーに映り、機内の兵装の門番を
     * する。後部ハッチはどちらもしない。積んだ物を出し入れする口であって、兵装倉ではない。
     */
    private static final EntityDataAccessor<Boolean> DATA_RAMP_OPEN =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.BOOLEAN);
    /**
     * 外部灯火のスイッチ。{@link #LIGHT_NAV} などのビットの組。
     *
     * <p>倉の扉と同じく、サーバーが持つ値を乗員が MFD から切り替える。点いているかどうかしか持たず、
     * 明滅の位相は両側が世界の時刻から自分で出す。{@code NavLights} 参照。
     */
    private static final EntityDataAccessor<Byte> DATA_LIGHTS =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.BYTE);
    /** 航法灯。左翼端の赤、右翼端の緑、尾部の白。 */
    public static final int LIGHT_NAV = 1;
    /** 衝突防止灯。胴体の上下で赤く明滅する。 */
    public static final int LIGHT_BEACON = 2;
    /** ストロボ。翼端と尾部で白く閃く。 */
    public static final int LIGHT_STROBE = 4;
    /**
     * フライトリミット。灯火ではないが、同じくサーバーの持つ1ビットを乗員が MFD かキーで切り替える物なので
     * 同じバイトと同じパケットに相乗りする。リミットが入っている（既定）のが元の性能で、ビットが立つのは
     * 解除したとき。解除すると推力・最高速度・角速度が {@link #FLIGHT_LIMIT_FACTOR} 倍。ビットを「解除」の
     * 向きにしたのは、このビットを知らない既存の保存データと既定値がそのまま「リミット入り」になるからだ。
     */
    public static final int SWITCH_LIMIT_RELEASED = 8;
    public static final float FLIGHT_LIMIT_FACTOR = 1.5F;
    private AircraftDefinition boosted;
    private AircraftDefinition boostedFrom;
    private static final EntityDataAccessor<Boolean> DATA_GEAR_DOWN =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.BOOLEAN);
    /**
     * 胴体着陸して腹で地面に寝ているか。立てるのはサーバーだけ（{@link #tickGear}）。立っている間は脚が出ず、
     * 推力が出ず、機体は {@link #bellyDrop} だけ沈んで腹が地面に着く。畳む（シフト＋レンチ）と下りる。
     */
    private static final EntityDataAccessor<Boolean> DATA_BELLY =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.BOOLEAN);

    /**
     * 選んだ塗装（リバリー）の名前。空文字が標準の絵。絵そのものはクライアントのリソース
     * （{@code textures/entity/<機体>/<塗装>.png}、{@code client/Liveries}）で、ここは名前を持ち歩くだけ。
     * 選ぶのは染料のクリックで開く一覧の画面（{@code client/screen/LiveryScreen}）、置くのはサーバー
     * （{@code network/LiveryPayload}）。サーバーは絵を持たないので名前の形だけを確かめる。
     */
    private static final EntityDataAccessor<String> DATA_LIVERY =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.STRING);

    /** 標準の塗装（機体の bbmodel に埋め込まれた絵）。 */
    public static final String STANDARD_LIVERY = "";

    /** 塗装名の長さの上限。ファイル名なので短い。 */
    private static final int LIVERY_NAME_LENGTH = 32;
    /**
     * 揚力系のセレクタ（装備機のみ）。ノズルはファイルが指定する転換時間をかけて動く。
     */
    private static final EntityDataAccessor<Boolean> DATA_VTOL =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.BOOLEAN);
    /** フラップのセレクタ。下げれば低速で揚力を得るが、どの速度でも抗力を払う。 */
    private static final EntityDataAccessor<Boolean> DATA_FLAPS_DOWN =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.BOOLEAN);
    /**
     * ハードポイントの搭載物と、トリガーの選択先。機体の保存に使うのと同じタグで送る。計器が必要とし、搭載済み
     * パイロンにポッドを描くレンダラーも必要とするからだ。
     */
    private static final EntityDataAccessor<CompoundTag> DATA_WEAPONS =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.COMPOUND_TAG);
    /** 貨物室の床のチェストの場所と向き。{@link HoldChests} が書く。 */
    static final EntityDataAccessor<CompoundTag> DATA_CHESTS =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.COMPOUND_TAG);
    /**
     * 砲座の残弾と、砲が今向いている方向。パイロンと同じ扱いで、同じ理由による——射手の計器が両方を必要と
     * する。弾がどこへ行くかを描くのに向きが要り、撃つ前に知りたい数値が残弾だ。{@link GunStations} 参照。
     */
    private static final EntityDataAccessor<CompoundTag> DATA_STATIONS =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.COMPOUND_TAG);
    /**
     * ターゲティングポッドが捉えている対象のエンティティID。指示された地点に立つ
     * {@link DesignationEntity マーカー}か、パイロットが車両を指示したならその車両自身。何も無ければ {@code -1}。
     *
     * <p>両側が必要とし、どちらも算出できないので同期する。所有者はサーバー——レーザー誘導兵器がレールを離れる
     * ときに渡される値だ——で、パイロットのクライアントは地上にマークを描きポッドカメラをそこへ向ける。
     * {@link #designate} 参照。
     */
    private static final EntityDataAccessor<Integer> DATA_DESIGNATED =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.INT);
    /**
     * 機体の残存耐久力（HP）。
     *
     * <p>サーバーだけの問題ではないので同期する。パイロットの計器が表示するし、撃たれた機体は見ている全員に
     * とって同じ機体だ。値の所有者はサーバーで、クライアントは最後に通知された値を読む。
     */
    /**
     * 機上に残るフレアとチャフの数。専用パケット無しで計器が読めるよう同期する。変更するのはサーバーだけ。
     * {@link Dispenser} 参照。
     */
    private static final EntityDataAccessor<Integer> DATA_FLARES =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_CHAFF =
            SynchedEntityData.defineId(AircraftEntity.class, EntityDataSerializers.INT);

    /**
     * 下向き加速度（ブロック/tick^2）。1ブロック=1m、1tick=1/20秒なので、これは 9.81 m/s^2 ——Minecraft の重力
     * ではなく実際の重力だ。機体は実機の諸元で作ってあり、その諸元は本物の重力を前提にしている。
     */
    protected static final double GRAVITY = 0.02453;
    /** 吊り荷が飛行に効く重さの上限（機体の重さに対する比）。一番余力の無い CH-53G でも上昇できる値。 */
    private static final double SLING_BURDEN = 0.15;
    /**
     * ホバリング減衰を失速速度のどれだけの範囲に広げるか。
     *
     * <p>1/4——歩く程度の速度——で、この値は見た目より重要だ。減衰はホバリング中の機体が置かれた場所から流される
     * のを防ぐためにあり、どこへも行かせないためではない。失速速度全域に広げると後者もやってしまい、失速速度に
     * 達せない機体は決して主翼へ荷重を渡せない——燃料が尽きるまで、この場合は永久にホバリングし続ける。ここまで
     * 下げておけば、流れは収まり、意図的な加速は歩行速度に達した時点で干渉を受けなくなる。
     */
    private static final double HOVER_BAND = 0.25;
    /**
     * シフトとコントロールが要求する昇降率（ブロック/tick）。{@link #trimCollective} 参照。
     *
     * <p>上げ側の 0.75 は 15 m/s。<b>要求であって能力ではない</b>——空荷の UH-60 が海面高度で出せる上昇率が
     * ちょうどこの辺りなので、実際には吊り物・高度・気温のどれかで必ず下回る。つまりシフトは常に「出せるだけ
     * 上がれ」を意味し、どれだけ上がるかはローターとディスク抗力が決める。実際に出せる値を書くと、そこだけ
     * 機体が急に頭打ちになったように感じられる。
     *
     * <p>下げ側の 0.45（9 m/s）は逆に、<b>常に達成できるので本物の制限になる</b>。重力は無料であり、
     * コレクティブを抜けばディスク抗力の許す 19 m/s まで落ちられる。降下を制限にしておくと、コントロールは
     * 「落ちる」ではなく「降りる」になり、着陸のたびに機体を掴み直さずに済む。
     */
    private static final double CLIMB_RATE = 0.75;
    private static final double SINK_RATE = 0.45;
    /**
     * 手を離した高度へ戻る強さ（ブロック/tickの昇降率、高度1ブロックあたり）と、その上限。
     *
     * <p>10ブロック外れて 0.1 blocks/tick（2 m/s）。ゆっくりだ。ここを強くすると、機体は保持というより
     * レールに吊られているように動き、旋回のたびに引き戻される手応えが出る。守っているのは「置いた高度」で
     * あって「1ブロックの誤差」ではない。
     */
    private static final double HOLD_GAIN = 0.01;
    private static final double HOLD_RATE = 0.12;
    /**
     * 昇降率の誤差1（ブロック/tick）に対して、ホバリングのコレクティブへ足す量。
     *
     * <p>2.0 は「0.5 blocks/tick ずれたらレバーを端まで」という強さ。要求と実速度の差は最大でも
     * {@link #CLIMB_RATE} 程度なので、キーを押している間レバーはほぼ端に張り付き、目標昇降率へ近づくにつれて
     * 緩む。緩めるとキーへの応答が鈍り、上げると釣り合いの周りで上下に振れ始める。
     */
    private static final double TRIM_GAIN = 2.0;
    /**
     * 地上滑走の上限速度（ブロック/tick）。30 km/h。
     *
     * <p>実機の駐機場での上限とだいたい同じ。これは「押している間に出る速さ」であって性能ではない——
     * 離陸滑走はスロットルの仕事であり、そちらに上限は無い。
     */
    private static final double TAXI_SPEED = 0.42;
    /** 目標速度へ寄せる強さ（ブロック/tick^2）。上限まで約2.5秒。 */
    private static final double TAXI_ACCEL = 0.008;
    /**
     * スロットルのうち、地上では<b>速度</b>として読む範囲。
     *
     * <p>下から 1/4。ここに入っている間、接地した固定翼機は推力ではなくレバーの位置に比例した速度で転がる
     * ——レバー 1/8 で 15 km/h、1/4 で 30 km/h。それを超えたレバーは従来どおりの推力で、機体は加速を始める。
     *
     * <p><b>なぜレバーを速度として読むのか。</b>推力のままだと、地上に釣り合う速度が無い。転がり抵抗は
     * 0.999 なので、スロットル 5% でも最後には 80 km/h に達する——つまり駐機場を 20 km/h で流す設定が
     * レバー上に存在しない。実機のパイロットはアイドル推力とブレーキを交互に使ってそこを作るが、キーボードで
     * その往復はやれない。だからこの範囲だけ、レバーは「どれだけ押すか」ではなく「どれだけの速さで行くか」
     * を意味する。
     */
    private static final float TAXI_BAND = 0.25F;
    /**
     * 操舵ハンドルが効かなくなる速度の下限（ブロック/tick）。
     *
     * <p>{@link #TAXI_SPEED} の2.5倍。地上移動の上限で切れてしまわない値であり、固定翼機がファイルに書いて
     * いる {@code steer_fade}（1.1〜1.3）とほぼ同じなので、そちらの手応えは何も変わらない。
     */
    private static final double TAXI_GRIP = TAXI_SPEED * 2.5;

    /** ディスクの上向き成分の下限。真横を向いたディスクでコレクティブを無限大にしないための床。 */
    private static final double LEAST_UPRIGHT = 0.25;

    /** 人が操縦するヘリのピッチ角速度の倍率。定義の値のままだと宙返りに15秒かかる。 */
    private static final float AEROBATIC_PITCH = 2.5F;

    /**
     * ホバリングのキーが、残っている速度1（ブロック/tick）に対して要求する傾き（度）。{@link #hoverStop} 参照。
     *
     * <p>80 は「7 km/h の流れに 8 度」。機体の {@code max_tilt}（20〜25度）で頭打ちになるので、30 km/h 以上で
     * 押せば最初は目一杯傾き、速度が抜けるにつれて自分で浅くなる。上げると止まりが速くなる代わりに、行き過ぎて
     * 反対へ振れ始める——止めているのは傾いたディスクであり、傾け直すには機体の旋回率ぶんの時間が要るからだ。
     */
    private static final double STOP_TILT = 80.0;
    /**
     * その姿勢へ向かう強さ。姿勢の誤差1度あたりの角速度（度/tick）。
     *
     * <p>0.2 なら5度の誤差で UH-60 のピッチ率（1.1度/tick）に達する。つまりほぼ常に機体の最大角速度で動き、
     * 実際の速さを決めているのは {@code handling} の旋回率の方だ。ここは「どれだけ強く」ではなく「どこで
     * 緩めるか」を決めている。
     */
    private static final float STOP_GAIN = 0.2F;
    /**
     * 接地中、ホバリングに要るコレクティブの何割に置くか。
     *
     * <p>浮かない値であること。ここを1にすると駐機中のヘリが自分で飛び立つ。0にしないのは、レバーを抜いた
     * 機体は尾輪を回す力も失う（地上操向はコレクティブから取っている）上に、離陸のたびに下限から釣り合いまで
     * レバーを上げ直す数秒を払うことになるからだ。
     */
    private static final double ON_WHEELS = 0.75;
    /** これを超えると主翼が機体を支えていることにならないノズル角（度）。 */
    private static final float HOVERING_ANGLE = 30.0F;
    /**
     * ローター全速・コレクティブ0のヘリの音量を、作動中のそれと比べた比率。
     *
     * <p>意図的に高くしてある。ヘリの騒音の大半は回っているローターであり、コレクティブが生む差はその下で
     * エンジンが荷重を引き受ける分だ。フライトアイドルの機体は静かなのではなく、単に引いていないだけ。
     */
    private static final float ROTOR_IDLE_NOTE = 0.75F;

    /**
     * 当たり判定の箱がどれだけブロック内部に入ったら機体が埋没扱いになるか（ブロック）。翼端が斜面へ手のひら幅
     * 分入っているだけの機体を「山に埋められた機体」と誤判定しないよう、余裕を持たせてある。
     */
    private static final double EMBEDDED_MARGIN = 0.25;

    /** ブロックに当たった機体の反発係数。金属の機体と石なので、ほとんど跳ねない。 */
    private static final double KNOCK_RESTITUTION = 0.25;
    /** 当たった所の摩擦係数。主翼の先が壁を擦れば、擦った向きへ機体が振られる。 */
    private static final double KNOCK_FRICTION = 0.4;
    /**
     * 擦った速さを当たりの強さにどれだけ数えるか。正面から壁へ向かう速さは丸ごと、壁に沿った速さは
     * この割合で。巡航で崖の面を翼端で長く擦れば（10 ブロック/tick なら 2.5）普通の機体の墜落速度に届く。
     */
    private static final double KNOCK_SCRAPE = 0.25;
    /** 空中で当たりの回りが1tickに残る割合。空気と舵面がその回りを止める。 */
    private static final double KNOCK_AIR_KEEP = 0.9;
    /** 接地している時に当たりの回りが1tickに残る割合。脚と地面がずっと強く止める。 */
    private static final double KNOCK_GROUND_KEEP = 0.6;
    /** 当たりの回りの上限（ラジアン/tick）。1秒に約 570 度。 */
    private static final double KNOCK_MAX = 0.5;
    /** これ未満の当たりの回りは捨てる（ラジアン/tick）。 */
    private static final double KNOCK_REST = 1.0E-4;

    /**
     * この側がまだ持っていない地面の上を飛んだ後、衝突を墜落と読まなくなる時間（tick）。
     *
     * <p>2秒。機体が生成器を追い越してから、追い抜かれた chunk が実際に届いて機体の周りに地形が現れるまでの
     * 間隔として測ってある。短すぎれば、通り過ぎた直後に到着した斜面が機体を壊す。長すぎれば、パイロットが
     * 十分見えていた山へ突っ込んでも無傷で済んでしまう。
     */
    private static final int LATE_WORLD_GRACE = 40;

    /** {@link #beyondTheWorld} が経路を辿る刻み幅（ブロック）。半 chunk なので経路上の chunk を飛ばさない。 */
    private static final double CHUNK_SAMPLE = 8.0;

    /**
     * {@link #beyondTheWorld} が何tick 先まで経路を見るか。
     *
     * <p>1tick 分では遅い。猶予が必要になるのは<em>通り過ぎた後</em>——地面が届いた瞬間——なので、入る前に
     * 張っておく必要がある。3tick は最速の機体で50ブロックほどの先読みで、chunk 数個分の予告になる。
     */
    private static final double CHUNK_LOOK_AHEAD = 3.0;

    /** 機体の設計耐G を超えた1G あたり、1tick に受ける機体損傷。 */
    private static final float OVER_G_DAMAGE = 4.0F;
    /** 機体原点から主翼までの高さ。パーティクル用の概算値。 */
    private static final double WING_HEIGHT = 1.5;
    /**
     * ベイパーコーンの中心。{@code effects.cone} を書いていない機体用で、書いた機体はこれを使わない。
     * {@link AircraftDefinition.Effects} 参照。
     */
    private static final Vec3 DEFAULT_CONE = new Vec3(0.0, WING_HEIGHT, 2.0);
    /** 主翼上面が白くなる荷重。翼端の渦が出始める荷重にこれを足す。 */
    private static final float WING_SHEET_LOAD = 2.0F;
    /**
     * コーンが出始める速度。全機共通の「音速」。機体の速度は実値を {@code 60.24 × v^0.35} で圧縮してあるので、
     * 音速 1225 km/h も同じ式で 726 km/h。blocks/tick × 72 = km/h。
     */
    private static final double CONE_ONSET = 60.24 * Math.pow(1225.0, 0.35) / 72.0;
    /** 音速を超えた瞬間の一発が続く tick 数。 */
    private static final int CONE_TICKS = 6;
    /** 超音速側にいるか。最初から超えて現れた機体では鳴らないよう、true で始める。 */
    private boolean supersonic = true;
    private int coneTicks;
    /** 凝結は水と光なので、翼のどこにできても同じ淡い塊になる。 */
    private static final int VAPOUR_COLOUR = 0xF2F5F7;

    /** 凝結の形（{@link #vapourShape}）と、それを組んだ時の箱。 */
    @Nullable
    private VapourShape vapourShape;
    @Nullable
    private VehicleShape vapourShapeOf;

    /** {@link #reloadWith} の補給先指定で「機体上のどこでもよい」を意味する値。 */
    private static final int ANY_STATION = -1;

    /**
     * 飛行機雲が出始める高度。
     *
     * <p>実際の対流圏上層に相当する。エンジンの排気には燃焼で生じた水蒸気が含まれていて、外気が十分冷たく薄い
     * 高度では、それが排気の後ろで氷の結晶になって残る——低空で同じ機体が何も曳かないのは、そこの空気が暖かく
     * 水蒸気を抱えたままにできるからだ。だから高度が条件であって、速度でもGでもない。
     */
    private static final double CONTRAIL_ALTITUDE = 220.0;

    /**
     * 曳き始めてから完全な太さになるまでの高度差（ブロック）。
     *
     * <p>閾値1つで切り替えると、その高度を跨いで飛ぶ機体の後ろで航跡が点いたり消えたりする。実際の飛行機雲も
     * 境界では切れ切れに現れるので、帯にして濃さを渡す方が正しく、見た目にも境界を跨いだ瞬間が分からない。
     */
    private static final double CONTRAIL_BAND = 60.0;

    /** 飛行機雲の色。翼端ベイパーより白い——あちらは水滴、こちらは氷。 */
    private static final int CONTRAIL_COLOUR = 0xFFFFFF;

    /**
     * ノズル1つあたり、飛行経路1ブロックにつき置く粒数。
     *
     * <p>tick あたりではなく距離あたりで数える。この高度の機体は tick 間に数ブロック進むので、tick あたりで
     * 数えると航跡の密度が速度で変わり、加速するほど筋が透けていく。粒の大きさが1ブロック強あるので、1粒/
     * ブロックで隣に届き、途切れない1本になる。
     */
    private static final double CONTRAIL_DENSITY = 1.0;

    /** 1tick・1ノズルあたりの粒数の上限。速度がいくら出ても、これ以上は撒かない。 */
    private static final int CONTRAIL_MOST_PUFFS = 8;

    /** 粒の大きさ（ブロック）。 */
    private static final float CONTRAIL_SIZE = 1.1F;

    /** 粒が航跡の軸からどれだけ外れて出てよいか。線ではなく筋に見せる。 */
    private static final double CONTRAIL_SCATTER = 0.35;
    /** ローターの吹き下ろしが地面に届く高さ（ブロック）。これより上では地面は何も巻き上げない。 */
    private static final double WASH_HEIGHT = 14.0;
    /** 低空航過で地面を叩き始める高さ（ブロック）。 */
    private static final double LOW_PASS_HEIGHT = 10.0;
    /** そして叩くのに要る速さ（ブロック/tick）。タキシングや離着陸の滑走で砂埃を立てないため。 */
    private static final double LOW_PASS_SPEED = 2.0;
    /** 1 tick に撒く数の上限。両方とも。 */
    private static final int WASH_MOST_PUFFS = 8;
    /** 水面で巻き上がる飛沫の色。 */
    private static final int SPRAY_COLOUR = com.ashvehicles.particle.Effects.SPRAY;
    /** 巻き上げる砂埃の今の色。ブロックごとに跳ねないよう、下の色へ少しずつ寄せる。-1 はまだ無い。 */
    private int washColour = -1;

    /**
     * 出た粒が機体の速度をどれだけ受け継ぐか。
     *
     * <p>0 にすると航跡は機体の後ろに完全に静止し、置かれた瞬間から空に描かれた線になる。少しだけ持たせると
     * 引き出されたように見え、しかもすぐ止まる——{@link com.ashvehicles.client.particle.SmokeParticle#CONTRAIL}
     * は摩擦が強いので、この速度は最初の数tickで消える。
     */
    private static final double CONTRAIL_DRIFT = 0.25;

    /**
     * これ以下のスロットルでは曳かない。
     *
     * <p>飛行機雲はエンジンが吐いた水蒸気であって、機体が空気を掻き回した跡ではない。絞り切って滑空している
     * 機体の後ろには何も出ないのが正しい。
     */
    private static final float CONTRAIL_THROTTLE = 0.15F;

    /**
     * レバーが既にストッパーに当たった状態でスロットルを開き続け、バーナーが点火するまでのtick数。
     *
     * <p>これがデテントであり、この操作の全てだ。実機のスロットルクアドラントにはミリタリー推力全開の位置に
     * 物理的なゲートがあり、パイロットはレバーをそこで持ち上げねばならない。前へ押しただけでアフターバーナーに
     * 入り後から気付く、という事態を防ぐためだ。ここでは指の下に段差を作れないので、代わりに時間を段差にする。
     * エンジンの持ち分以上を要求し続ける0.75秒——パイロットが全開まで動かす一瞬よりはるかに長く、耐え忍ぶ対象に
     * なるほどは長くない。
     */
    private static final int GATE_TICKS = 15;
    /** これを超えるとバーナー点火と見なすアフターバーナー出力。計器・プルーム・音の判定用。 */
    private static final float LIT = 0.05F;
    /**
     * バーナー点火音の、発生地点での音量とピッチ。
     *
     * <p>ここが述べるのは<em>点火地点での大きさ</em>で、どこまで届くかは {@link #AFTERBURNER_CARRY} が別に
     * 持つ。兵器の発射音と同じ分け方であり、同じ理由による（{@code WeaponDefinition.SoundSetup.gain()}）。
     * クライアントが距離から本当の音量を組み直すために値を知る必要があるので public。
     * {@code AfterburnerSounds} 参照。
     */
    public static final float AFTERBURNER_VOLUME = 1.0F;
    public static final float AFTERBURNER_LIGHT_PITCH = 1.0F;
    /**
     * バーナーの点火音が聞こえる距離（ブロック）。
     *
     * <p>大量の燃料が一度に着火する音は、機体のエンジン音（{@code sound.range} は戦闘機で 1024）と同じ
     * 空にある。それが 64 ブロックで消えていたのは、ゲームが音を送る距離が {@code max(volume,1) * 16} で
     * 決まるからだ——つまり「聞こえない」のではなく<b>パケットが出ていなかった</b>。兵器と同じ手で、
     * volume 欄に距離を入れて送る（{@link #playAfterburnerLight}）。
     *
     * <p>エンジン音より短いのは、点火が一瞬だからだ。連続音は遠くでも「そこに何かがいる」と分かるが、
     * 一瞬の破裂音はある距離から先で風景の音に紛れる。
     */
    public static final float AFTERBURNER_CARRY = 700.0F;
    /**
     * {@code engine.<aircraft>.afterburner}: バーナーの点火音。
     *
     * <p>発生を判断するのはサーバーなのでこちら側で名前を決める。ただしサーバーにできるのは名前を指すことだけだ
     * ——リソースパックはクライアントが持つ物で、サーバーは見たことがない。実際にどの録音が鳴るかは向こうで
     * 決まる。{@code AfterburnerSounds} 参照。
     */
    public static final String AFTERBURNER_ROLE = "afterburner";

    /** 迎角リミッターが効き始める点。保持する限界値に対する割合。 */
    private static final float ALPHA_LIMITER_BITE = 0.6F;

    /**
     * 操縦桿を一杯に引いている間、1G のトリムへ戻す尾翼の復元のうち黙る割合。1にしないのは、引いた分の
     * 手応え——離せば機首が戻る感触——を少し残すため。
     */
    private static final double HELD_TRIM = 0.9;

    /** 失速角の手前のどれだけの幅（失速角に対する割合）で {@link #HELD_TRIM} を戻し始めるか。 */
    private static final double HELD_TRIM_FADE = 0.25;

    /**
     * 失速を越え、推力偏向が機首を握っているとき、水平尾翼の復元のうち失われる割合。1 なので尾翼は完全に
     * 黙り、立てた機首は離しても立ったまま——戻すのはパイロットの押しとノズルの仕事。0.85 で離した瞬間に
     * 機首が気流へ戻るようにしていたが、ポストストール機動の最中に勝手に姿勢を戻されると読まれた。
     */
    private static final double POST_STALL_TAIL_LOSS = 1.0;
    /** ハイG旋回の補助で昇降舵の指令に掛ける倍率。 */
    private static final float HIGH_G_BOOST = 1.4F;

    /** リミッターを解除していない固定翼機が引ける G の上限。 */
    private static final double G_LIMIT = 8.0;
    /** 補助に入る操縦桿の引き。キーの引き切りは1で、G で握りが抜けた分を少し見込む。 */
    private static final float HIGH_G_TRIGGER = 0.9F;
    /** コンボ中の速度の下限（blocks/tick）。×72 が km/h なので 300 km/h。 */
    private static final double COMBO_MIN_SPEED = 300.0 / 72.0;

    /**
     * 推力偏向が効き始める速さ（失速速度に対する倍率）。これより速い間、ノズルを持つ機体も他の戦闘機と
     * 同じに飛ぶ。ここから失速速度へ向けて効きが増え、失速速度以下で満額になる。以前は動圧に反比例して
     * 薄れる形だったが、それでは 2 倍の速さでも 1/4 が残り、普段の機動まで他の機体より鋭かった。
     */
    private static final double NOZZLE_ONSET = 1.2;

    /** 推力偏向のうちヨーに回る割合。ピッチだけを振るノズル（F-22）もあるので、ヨーは半分に留める。 */
    private static final float NOZZLE_YAW_SHARE = 0.5F;

    /**
     * 胴体の横力が満額になる速さ（失速速度に対する倍率）。それより遅いと横滑りを殺す力は速さに比例して弱まり、
     * 機体は横へ流れ続ける。横力は動圧の力なので、遅い機体ほど慣性に負ける。
     */
    private static final double SLIP_REFERENCE = 3.0;
    /**
     * 昇降舵が機首を押さえる力がフェードインし始める、ローテーション速度に対する割合。滑走の終盤で機体が軽く
     * なる形にし、操縦桿が段階的に急に効き出さないようにする。
     */
    private static final double ROTATION_FADE = 0.25;
    /**
     * 車輪が機体の下にあると言えるための、水平姿勢への近さ。揚力方向の鉛直成分なので、1が完全水平、0が横倒し。
     */
    private static final double UPRIGHT = 0.5;
    /**
     * 地上速度に関わらず降着装置が吸収できる降下率。許容接地速度に対する割合。着陸ではなく滑走の判定基準になる。
     * これを超えると機体は車輪で接地できるだけの低速でなければならず、<em>それ</em>も超えると脚が出ていても
     * 意味は無い——着陸ではなく、脚を出したまま地面に衝突しているだけだ。
     */
    private static final double TOUCHDOWN_SINK = 0.25;
    /**
     * 胴体着陸として生き残れる水平の速さ。許容接地速度に対する倍率。
     *
     * <p>脚を出した着陸には速さの上限が無い（浅い沈下なら滑走と同じに読む）が、腹には上限を置く。置かなければ
     * 脚を上げて地面を掠めた音速の機体が「胴体着陸」になる。1.5 倍は既定の 200km/h で 300km/h——ジェットの
     * 進入速度は収まり、低空の高速航過は収まらない。
     */
    private static final double BELLY_SPEED = 1.5;
    /** 腹で滑る間、前後と左右の速さを1tickごとにどれだけ残すか。2.8 ブロック/tick で降りれば約90ブロック滑る。 */
    private static final double BELLY_FRICTION = 0.97;
    private static final double BELLY_SCRUB = 0.8;
    /** これより遅く腹で滑っている機体は止まる（ブロック/tick）。掛け算の摩擦は0に届かない。 */
    private static final double BELLY_STOP = 0.03;
    /** 腹へ沈むのに掛かる tick 数。接地した後に脚の高さぶんを落ちる時間で、遅すぎると宙に浮いて見える。 */
    private static final float BELLY_SETTLE_TICKS = 6.0F;
    /** 腹の下のこれより低いブロックは擦って越える（ブロック、素の直方体の底から）。ハーフブロックと雪は越える。 */
    private static final double BELLY_SCRAPE = 0.5;
    /** 胴体着陸が機体に与える打撃。最大耐久に対する割合で、これで尽きることはない（最後の1点は残す）。 */
    private static final float BELLY_DAMAGE = 0.25F;
    /** 尾部が滑走路を擦る前に車輪が許す機首上げ姿勢。 */
    private static final float GROUND_PITCH_LIMIT = 15.0F;
    /** 前脚から主脚までの半分（機体の幅に対する割合）。F-16（幅6）で 2.1、実機の脚間 4 m の半分。 */
    private static final double GEAR_BASE = 0.35;
    /** 見た目の車輪の半径（ブロック）。機体ファイルは持たないので一律。 */
    private static final double WHEEL_RADIUS = 0.35;
    /** 前輪の見た目の最大切れ角（度）と、そこへ寄せる速さ（度/tick）。 */
    private static final float WHEEL_STEER_LIMIT = 60.0F;
    private static final float WHEEL_STEER_RATE = 6.0F;
    /** 地上旋回で主脚を軸にするために前 tick の速度へ足した横移動。次の tick の頭で抜く。 */
    private Vec3 pivotShift = Vec3.ZERO;
    /** 主脚の輪距の半分（幅に対する割合）。F-16 で 1.2、実機 2.4 m の半分。 */
    private static final double GEAR_TRACK = 0.2;
    /** ピッチとロールの回転半径（幅に対する割合）。機体の質量の広がり。 */
    private static final double PITCH_GYRATION = 0.4;
    private static final double ROLL_GYRATION = 0.3;
    /** 脚のばねの強さ（1/tick²）と、臨界に対する減衰の比。減衰が弱いので接地や段差で少し揺れる。 */
    private static final float GEAR_STIFFNESS = 0.2F;
    private static final float GEAR_DAMPING_RATIO = 0.45F;
    /** 接地の一撃の跳ね返り。オレオが受け止める分だけ1より小さい。 */
    private static final double GEAR_RESTITUTION = 0.3;
    /**
     * 降着装置が沿う地面の傾きの上限（度）。これを超える斜面は車輪が寝る相手ではなく、機体が突っ込む相手だ。
     * 上限があることで、プローブの読み違え1つが機体を機首で立たせることもない。
     */
    private static final float GROUND_SLOPE_LIMIT = 30.0F;
    /** 車輪下の地面を探すトレースの、機体原点からの上下の伸び（ブロック）。原点は車輪の位置にある。 */
    private static final double GROUND_PROBE_ABOVE = 1.5;
    private static final double GROUND_PROBE_BELOW = 3.0;
    /**
     * 気流がパイロットに渡しうる操舵権限の上限。失速速度での値の倍数で表す。権限は速度ではなく動圧に追従する
     * ようになったので——舵面が実際に相手にしているのはそれだ——これは旧上限の2乗であり、失速速度の1.5倍で
     * ちょうど一致する。
     */
    private static final double AUTHORITY_CEILING = 2.25;

    /**
     * パイロットの舵に必ず残る効き。ファイルの角速度に対する割合。
     *
     * <p>操舵権限は動圧に比例するので、速度が落ちれば0へ向かう。空力としては正しく、遊びとしては壊れている
     * ——落ちていく機体で操縦桿を引いても何も起きないのは、パイロットには「機体が言うことを聞かない」では
     * なく「ゲームが反応しない」と読める。半分を床にすれば、どれだけ遅くても機体を向け直す手段は残る。
     *
     * <p>これが効くのは低速側だけだ。失速速度の付近で既に1を超え、コーナー速度では2倍あるので、ここが仕事を
     * するのは失速速度のおよそ7割より下——つまり、そもそも主翼が飛んでいない領域に限られる。
     */
    private static final float TURN_RATE_FLOOR = 0.5F;


    /**
     * ロール率の速度に対する形。最高速度（{@code max_speed}、無ければ推力と抗力の釣り合い）に対する割合で書く。
     *
     * <p>補助翼を一定の角だけ切った機体の定常ロール率は速度に比例する（翼端のねじれ角 pb/2V が舵角で決まる
     * から）。だから低速ではのろく、速くなるほど速く回る。その伸びが止まるのは舵が切り切れなくなった所——
     * レシプロ機なら操縦桿が重くなって腕力が尽きる所、ジェット戦闘機なら操縦系が指令ロール率を頭打ちにする
     * 所——で、そこから先は桿の重さと主翼のねじれ（補助翼の逆効き）でロール率が<em>落ちる</em>。P-51 は
     * 480 km/h 前後で最も速く回り、急降下の速度では半分近くまで落ちる。F-16 は広い速度域で平らで、最高速度の
     * 付近で落ちる。
     *
     * <p>速度は機体ごとの最高速度に対する割合で測る。レシプロ機と戦闘機と爆撃機では最高速度が数倍違い、
     * km/h の絶対値で山を置くと機種ごとにずれる。
     *
     * <p>低速の側には {@link #TURN_RATE_FLOOR} が今まで通り床を張る。ロールは動圧の立ち上がり
     * （{@link #AUTHORITY_CEILING}）を使わず、満権限にこの形を掛ける——ロール率は速度の1乗に比例するので、
     * 動圧（2乗）と掛けると低速で3乗になって速く落ちすぎる。
     */
    private static final double ROLL_FULL_JET = 0.4;
    /** ジェット機のロール率が平らな区間の終わり。ここから最高速度へ向けて落ちる。 */
    private static final double ROLL_FADE_JET = 0.7;
    /** ジェット機が最高速度で残すロール率の割合。 */
    private static final double ROLL_AT_TOP_JET = 0.6;
    /** レシプロ機のロール率が最も速い所。平らな区間は無く、山は尖っている。 */
    private static final double ROLL_FULL_PROP = 0.65;
    /** レシプロ機が最高速度（急降下の制限速度）で残すロール率の割合。桿が重くて腕が切れない。 */
    private static final double ROLL_AT_TOP_PROP = 0.4;

    /**
     * ジェットエンジンの回転上昇の速さが、アイドルで全速の何割か。
     *
     * <p>タービンを加速するのは自分の排気であり、回転の低いエンジンは自分を押す力も小さい。だからアイドルからの
     * 立ち上がりが一番のろく、回り出すほど速くなる——戦闘機でアイドル→全開に4秒前後、その最後の3割は1秒で
     * 出る。レシプロ機はクランクに直結したプロペラのピッチを変えるだけなので、これを掛けない。
     */
    private static final float SPOOL_IDLE_SHARE = 0.25F;
    /**
     * {@code spool_rate} を「1 tick に動ける推力の上限」へ換える倍率。0.1（F-16）でアイドル→全開 3.9 秒、
     * 0.05（A-10）で 7.4 秒、0.035（B-52）で 10.5 秒、0.15 のレシプロ機で 1.5 秒になる。
     */
    private static final float SPOOL_STEP = 0.25F;
    /**
     * 上限の内側で残りを詰める割合（1 tick あたり）。小さなスロットルの動きは上限に当たらず、これだけで約0.3秒で
     * 追い付く。以前の形（残りの {@code spool_rate} 倍を毎 tick 詰める指数の遅れ）は、全開でも1割の調整でも
     * 同じ秒数かかっていた。
     */
    private static final float SPOOL_SETTLE = 0.25F;

    /**
     * 全機体の操舵効きに掛かる倍率。機動性そのものを1つの数値で上下させるための物。
     *
     * <p>ファイル側の {@code pitch_rate} などを13機分書き換えるのではなくここに置いてあるのは、これが
     * 「この機体は他よりよく曲がる」ではなく「この MOD の機体はどれくらい曲がる物か」という問いだからだ。
     * 機種同士の相対関係——重い迎撃機と軽い戦闘機の差——はファイルが持ち、その全体の水準をここが決める。
     * 片方をもう片方で表そうとすると、全体を動かすたびに機種間の釣り合いを組み直す羽目になる。
     *
     * <p>1.0 が調整前の値。0.7 はそこから3割落とした値で、旋回にはっきり時間がかかるようになるが、
     * 機首が動かないとは感じない範囲。速度域を問わず一律に効く。
     */
    private static final float CONTROL_SCALE = 0.7F;
    /**
     * どれだけ高く上げても空気がこれより薄くならない下限。海面値に対する倍数。推力も揚力も空気に追従するので、
     * 下限が無いと十分高く上げた機体は両方を失い、上昇限度であるべき物が落とし穴になる。
     */
    private static final double THINNEST_AIR = 0.35;
    /** 空気密度の基準高度。ファイルの諸元が示されている高度でもある。 */
    private static final double DENSITY_DATUM = 64.0;
    /**
     * 空気密度が半減する高度差。
     *
     * <p>実大気を Minecraft の世界にスケールした場合より意図的に緩くしてある。空気が薄くなる意義は、機体が無限に
     * 上昇せず上昇限度を持つことだ。通常の飛行で到達するほど低い限度にすると、得る物より失う物が多い。しかも
     * それが最も響くのは最も反論できない機体——ホバリング中の揚力系は差を埋める速度を持たないので、急な勾配は
     * F-35B が梢より上でホバリングすること自体を禁じてしまう。
     */
    private static final double DENSITY_SCALE = 512.0;
    /**
     * パイロットのクライアントが自機速度を報告したとき信用する上限（ブロック/tick）。機体が到達しうる値から
     * 十分離してあり、この値を使って機関砲弾を世界の果てまで投げられないようにするためにある。
     */
    private static final double MAX_PILOT_SPEED = 40.0;
    /** パイロンの箱の大きさ（ブロック）。狙える程度に大きく、隣と区別できる程度に小さく。 */
    public static final double PYLON_BOX = 1.2;
    /** ステーションが密な機体で、どこまで小さくなることを許すか。 */
    private static final double SMALLEST_PYLON_BOX = 0.5;
    /** これ未満なら停止扱いとする速度の2乗。 */
    private static final double PARKED_SPEED = 1.0E-4;
    /**
     * 残骸が落下中、1tickごとに速度をどれだけ保つか。焼け落ちた機体は空気を切って飛ぶ翼ではなく空気中を落ちる
     * 塊なので、この1つの値が空力全体の代役を務める。全損機が対気速度を地面まで持ち込むのを止める程度には効き、
     * 支える程には効かない。
     */
    private static final double WRECK_DRAG = 0.99;
    /** 残骸が地面に当たった時の反発係数。 */
    private static final double WRECK_RESTITUTION = 0.15;
    /**
     * 残骸と地面の摩擦係数。腹で滑る残骸は重力の衝撃×これで毎tick減速する（0.6 なら 1 tick に約 0.05
     * ブロック/tick）——3 ブロック/tick で接地した機体は約 3 秒、90 ブロックほど掘り進んで止まる。
     */
    private static final double WRECK_GRIP = 0.6;
    /** 宙で回る残骸の回りの減衰。 */
    private static final double WRECK_SPIN_DRAG = 0.995;
    /** これより遅く地面を滑る残骸は止まる（ブロック/tick）。 */
    private static final double WRECK_REST_SPEED = 0.05;
    /** 止まりかけた残骸の回りをこれ未満なら捨てる（ラジアン/tick）。 */
    private static final double WRECK_SLEEP_SPIN = 0.015;
    /** 残骸の回りの上限（ラジアン/tick）。毎秒 1.5 回転ほど。 */
    private static final double WRECK_SPIN_MAX = 0.5;
    /** 埋まった残骸を押し出す刻み（ブロック）。 */
    private static final double WRECK_LIFT_STEP = 0.25;
    /** 押し出す高さの上限に、機体の高さへ足す余り（ブロック）。 */
    private static final double WRECK_LIFT_SPARE = 1.0;
    /** 横から阻まれた残骸が登れる段の高さ（ブロック）。 */
    private static final double WRECK_CLIMB = 1.5;
    /** 登ったと数える最小の水平移動（ブロック）。 */
    private static final double WRECK_CLIMB_MIN = 0.02;
    /** 段を登るたびに残す水平の速さ。 */
    private static final double WRECK_CLIMB_KEEP = 0.9;
    /** 地面に受け止められた tick に残す回り。 */
    private static final double WRECK_GROUND_SPIN_KEEP = 0.8;
    /** 地上で横転した機体が倒れ始める回り（ラジアン/tick）。 */
    private static final double GROUND_TIP_SPIN = 0.12;
    /** 生きている機体を爆風が一度に揺する角の上限（ラジアン）。 */
    private static final double SHOVE_JOLT_MAX = 0.15;

    /**
     * 乗員を抱えた残骸が「着いた」と見なされる、地形までの距離（ブロック）。
     *
     * <p>{@link #CRASH_CONTACT} と同じ余裕。素の直方体は車輪の位置にあって機体の実寸を持たないので、
     * 端点だけを見ると翼から先に地面へ入った機体がまだ空中にいることになる。
     */
    private static final double WRECK_CONTACT = 0.5;

    /**
     * 操縦側が報告した墜落を、サーバーが「本当に何かに触れている」と認める余裕（ブロック）。これに機体の速さを足す。
     *
     * <p>速さを足すのは、サーバーの機体の位置が移動の報告1つぶん遅れうるから。墜落を報告した tick にサーバーの機体は
     * まだ1tick 手前——戦闘機なら十数ブロック手前——にいることがある。{@link #reportCrash} 参照。
     */
    private static final double CRASH_CONTACT = 0.5;

    /**
     * 操縦側のクライアントが墜落の報告を送り続ける長さ（tick）。これを過ぎてもサーバーが機体を残骸にしなければ、その
     * 報告は捨てられた物として降ろす。
     *
     * <p>以前は降ろさなかった。{@code crashing} を下ろすのはサーバー側の {@link #onWrecked} だけなので、捨てられた
     * 報告はクライアントに残って毎tick送られ続け、<b>後で普通に着陸した瞬間に受理されて機体が爆発した</b>。
     */
    private static final int CRASH_REPORT_TICKS = 20;

    /**
     * 着水と見なす水深（ブロック）。機体の箱の底から測る。
     *
     * <p>1.0 は「水を含んだブロック1つ分より深い」という意味。あれが作る水位は 0.889 なので、滑走路脇の
     * 水を含んだ階段や1マスの水たまりでは機体は落ちない。本物の水面——川でも海でも——は必ずこれを超える。
     */
    private static final double DITCH_DEPTH = 1.0;

    private final AnimatableInstanceCache animatableCache = GeckoLibUtil.createInstanceCache(this);
    /** 機体の搭載物。サーバー側が正であり、クライアント側はタグの複製。 */
    private final WeaponMounts weapons = new WeaponMounts(this);
    /** 乗員が撃つ砲。持たない機体では毎tick何もしない。 */
    private final GunStations stations = new GunStations(this);
    private final HoldChests holdChests = new HoldChests(this);
    /**
     * この機体のポッドが地上に置いたマーカー（置いている間のみ）。サーバー限定で、クライアントは他と同様
     * {@link #DATA_DESIGNATED} 経由で知る。
     */
    @Nullable
    private DesignationEntity marker;
    /** フレアとチャフ、および次弾を放出できるようになる時刻。 */
    private final Dispenser dispenser = new Dispenser(this);

    private AircraftInput input = AircraftInput.NONE;
    private float throttle;
    /**
     * 回転翼機が守っている高度。パイロットが昇降のキーを離した所で決まり、押している間は {@code NaN}
     * ——つまり「今は守っていない」。{@link #trimCollective} 参照。
     *
     * <p>同期しない。飛ばしている側が決めてコレクティブとして送ってくる物であり、受け取る側はレバーの
     * 位置だけ知っていればよい（{@link com.ashvehicles.network.AircraftInputPayload} 参照）。
     */
    private double holdAltitude = Double.NaN;
    /**
     * レバーの要求値に対し、エンジンが実際に出している出力。一致させず追従させる。エンジンはスプールするからだ。
     * レバーを一気に前へ倒して始めた離陸滑走は、飛び出すのではなくゆっくり始まって伸びるべきだ。
     */
    private float thrustLevel;
    /**
     * パイロットがレバーをゲートの向こうへ押し込んだか。押しっ放しのキーではなくラッチ。スロットルは置いた位置に
     * 留まり、アフターバーナーから抜けるには引き戻す。
     */
    private boolean reheatCommanded;
    /** バーナーの実出力（0〜1）。点火は速いが、段階的に一気には点かない。 */
    private float reheat;
    /** レバーをストッパーに当て続けたtick数。{@link #GATE_TICKS} へのカウント。 */
    private int gateHeld;
    /**
     * 機体重量のうち車輪がまだ支えている割合。1なら全て車輪、0なら全て主翼。地面摩擦をこれで拡縮するので、
     * 離陸滑走の終盤は浮上の瞬間まで食い付き続けるのではなく、主翼が引き受けるにつれて軽くなる。
     */
    private float weightOnWheels = 1.0F;
    /** 脚の上の姿勢の角速度（度/tick）。{@link #settleOnGear}。 */
    private float gearPitchRate;
    private float gearBankRate;
    /** 最後に脚で地面に立っていた tick。空いていれば次に立つ tick が接地。 */
    private int lastOnGear = Integer.MIN_VALUE / 2;
    /** 直前1tickの方位変化。パイロットの視界が機体と共に回るよう渡す。 */
    private float deltaRotation;
    // 角速度（度/tick）。tickをまたいで保持し、操縦に重みを持たせる。
    private float pitchVelocity;
    /** このtick、ハイG旋回の補助（エアブレーキ＋引き切り）が掛かっているか。 */
    private boolean highG;
    /** このtick、エアブレーキで尾翼の機首戻しを止めているか。 */
    private boolean holdAttitude;
    private float rollVelocity;
    private float yawVelocity;
    /** 主翼が気流に対して成す角（度）。失速角を超えると厄介なことになる。 */
    private float angleOfAttack;
    /** 機体が高速で何かに当たったとき、物理を回した側が設定する。 */
    private boolean crashing;
    /** 操縦側のクライアントが今の墜落の報告を送り始めてからの tick。{@link #CRASH_REPORT_TICKS} 参照。 */
    private int crashReportAge;
    /**
     * この側がまだ持っていない地面の上を飛んでから経った残り時間（tick）。0より大きい間、衝突は墜落と読まれない。
     *
     * <p>物理を回す側だけが持ち、同期しない。問いは「この機体は墜落したか」ではなく「<em>この側</em>は、
     * 機体を止めた地面を、止まる前から持っていたか」であり、答えは側ごとに違う。パイロットのクライアントと
     * サーバーとでは、届いている chunk が別物だからだ。
     */
    private int lateWorld;
    /**
     * 猶予の元になった chunk と、それぞれの残り時間（tick）。{@link #lateWorld} は「最近どこかが欠けていた」
     * しか言わないので、それだけで判定すると、低空を速く飛ぶ間ずっと張り直される猶予が、ずっと前から見えて
     * いた山への衝突まで見逃していた。猶予を与えるのは、当たった場所がここに載っている時だけ。{@link #lateHere}
     */
    private final Long2IntOpenHashMap lateChunks = new Long2IntOpenHashMap();
    /**
     * この tick、遅れて届いた地面が拒んだ移動量。拒まれなかった tick は {@link Vec3#ZERO}。
     *
     * <p>{@link #flyOnThroughLateWorld} が実際に走った tick にだけ入る。つまり猶予が開いていて、かつ本当に
     * 衝突があった tick だけだ。tick の頭で必ず捨てるので、機体を止めた物が2秒前に届いていた地面なら——猶予が
     * 切れていれば——ここは空のままになる。
     *
     * <p>あるのは {@link #getVelocity} のためで、理由は1つ。あちらは操縦側で「どこまで進んだか」から速度を
     * 測るので、遅れて届いた地面に止められた tick は0を答える。すると回廊が縮む。{@code AircraftChunkLoader}
     * の確保が、長さを速度に比例させているからだ——{@code LEAD_TICKS} を掛ける相手はこの値だ。
     *
     * <p>それが自分で自分を育てる。生成を追い越した機体は地面に止められ、止められたので0を申告し、0を申告
     * したので先読みが止まり、先読みが止まったので次の地面もまた遅れる。機体は猶予に救われて速度を取り戻し
     * ——{@link #flyOnThroughLateWorld} がそうする——同じ壁へ同じ速度で入っていく。回廊が縮んだ状態で。
     *
     * <p>だからここに入るのは、衝突が奪う前の速度、すなわち機体が次の tick も持って行く速度そのものだ。
     * 進んだ距離ではなく速度を訊いている物——回廊、先読み、計器、初速——にとってはそれが正しい答えで、
     * 進んだ距離を訊いている物（{@link #lastTravel}）はこれを読まない。
     */
    private Vec3 deniedByLateWorld = Vec3.ZERO;
    /**
     * 前回の自己移動で機体が実際に進んだ距離（要求距離ではなく）。
     *
     * <p>読むのは残骸だけで、残骸が運動量を地面へ持ち込めるのはこれが全てだ。デルタ移動では代用できない。
     * {@code move} は阻まれた軸を取り除くので、400ノットで野原へ突っ込んだ機体もtick終了時の速度は0——エプロンに
     * 駐機していた機体と同じ値になる。両者で違うのは実際にどれだけ進んだかであり、それをここで測る。
     */
    private Vec3 lastTravel = Vec3.ZERO;
    /** 直前の飛行1tickでの回り方（ワールド座標の角速度、ラジアン/tick）。残骸が引き継ぐ。 */
    private Vec3 lastSpin = Vec3.ZERO;
    /** 地上で横転した tick に足す回り。倒れた翼の側へ回り始める。 */
    private Vec3 tipSpin = Vec3.ZERO;
    /** 残骸の角速度（ワールド座標、ラジアン/tick）。 */
    private Vec3 spin = Vec3.ZERO;
    /** 残骸が壊れた瞬間の回転を引き継いだか。 */
    private boolean spinTaken;
    /**
     * ブロックとの当たりが機体に与えた回り（ワールド座標の角速度、ラジアン/tick）。飛行モデルの舵の回りとは
     * 別に持ち、毎tick重心のまわりに回して減衰させる。物理を回す側だけが持ち、同期しない。{@link #knockBack}
     */
    private Vec3 knock = Vec3.ZERO;
    /** この tick に {@link #knock} を重心まわりに回したことで原点が動く量。移動に足す。 */
    private Vec3 knockShift = Vec3.ZERO;
    /** この tick の回り（飛行モデル＋当たり。ワールド座標、ラジアン/tick）。接触点の速さを測るのに使う。 */
    private Vec3 turning = Vec3.ZERO;
    /** 直前の {@link #limitToShape} で箱が止められた所。 */
    private final List<BodyContact.Contact> contacts = new ArrayList<>();
    /** 直前の自己移動で、素の直方体（バニラ）が止めた軸。bit 0/1/2 が x/y/z。 */
    private int bareStops;
    /** 飛行中この機体が開いたまま保持しているチャンク（あれば）。 */
    private Set<ChunkPos> heldChunks = Set.of();
    /**
     * 回廊を最後に引き直した tick。{@link #claimCorridorTick} 参照。
     *
     * <p>保存しない。再起動の向こうで意味を持つのはチケットの方であって、この番号ではない。
     */
    private long corridorTick = Long.MIN_VALUE;
    /** 操縦していないクライアントでこの機体をどう描くか。 */
    private final AircraftInterpolation interpolation = new AircraftInterpolation();
    /** パイロットのクライアントが申告する速度。飛行中、サーバーが持つ唯一の正直な答え。 */
    private Vec3 pilotVelocity = Vec3.ZERO;
    /**
     * この側が前の tick もこの機体を飛ばしていたか。操縦を受け取った最初の tick を見分けるためだけにある
     * （{@link #takeControl}）。保存しない。
     */
    private boolean flownHere;
    /**
     * サーバー側: 最後の更新が届いた時点の姿勢。以降の旋回量を、サーバー自身の1tickではなく操縦側の丸1tickに
     * 対して測れるようにする。
     */
    private final Quaternionf ratedAttitude = new Quaternionf();
    private boolean hasRatedAttitude;
    // クライアント限定: 世界が行く手を遮っているかの最後の判定結果と、その算出時刻。線のトレースには
    // コストがあり、1tick内で答えはほとんど変わらない。
    /** 降着装置の展開度。0が上げロック、1が下げロック。 */
    private float gearProgress = 1.0F;
    private float gearProgressO = 1.0F;
    /** 腹へ沈んだ量。0が脚の高さ、1が腹が地面に着いた所。{@link #DATA_BELLY} を両側で同じ速さで追う。 */
    private float bellyProgress;
    private float bellyProgressO;
    /** {@link #bellyDrop} の答えと、それを出した形状。定義の再読み込みで形状が変われば測り直す。 */
    private double bellyDrop;
    @Nullable
    private VehicleShape bellyShape;
    /** 兵装倉の扉の開き量。0が閉、1が全開。 */
    private float bayProgress;
    private float bayProgressO;
    /** 後部ハッチの開き量。0が閉、1が全開。 */
    private float rampProgress;
    private float rampProgressO;
    /** ノズルの振れ量。0が格納、1が完全下向き。 */
    private float vtolProgress;
    private float vtolProgressO;
    /** フラップの作動量。0が格納、1が全下げ。 */
    private float flapsProgress;
    private float flapsProgressO;
    /**
     * 可変翼の後退量。0が全開前進、1が全開後退。可変翼を持たない機体では常に0。
     *
     * <p>ローターと同じく送信せず各側で算出する。依存するのは対気速度1つだけで、それは既に全側が持っている
     * ——{@link #getVelocity()} は操縦側でも、サーバーでも、見物人のクライアントでも正直な答えを返す。全員が
     * 同じ数値に同じ関数を当てるのだから、翼の位置を伝えるためにパケットを使う理由が無い。
     */
    private float sweepProgress;
    private float sweepProgressO;
    /**
     * ローターの回転数。定格に対する割合で、ローターを持たない機体では0。
     *
     * <p>送信せず各側で算出する。依存する物を全側が既に知っているからだ。ローターは誰かが操縦席にいる間に回転を
     * 上げ、無人になれば下がる。誰が乗っているかは搭乗者情報として同期済み。車輪の回転速度を伝えるためだけに
     * 1tickに1パケット使うのは無駄だ。
     */
    private float rotorSpeed;
    private float rotorSpeedO;
    /**
     * ローターの現在角（度）。描画専用で、描画する側で積分する。
     *
     * <p>テールローターはメインローターからの拡大ではなく別々に数える。数倍速く回り、両者は都合のよい角度で同期
     * し直したりしないので、メインから算出したテール角はメインが1回転内に折り返されるたび跳ねてしまう。
     */
    private float rotorAngle;
    private float rotorAngleO;
    // 車輪の見た目。tickWheels が動きから読む。
    private float wheelSteer;
    private float wheelSteerO;
    private float wheelSpin;
    private float wheelSpinO;
    @Nullable
    private Vec3 wheelFrom;
    private float wheelYaw;
    private float tailAngle;
    private float tailAngleO;

    // 自分でこの機体をシミュレートしていない側のための補間状態。
    private int lerpSteps;
    private double lerpX;
    private double lerpY;
    private double lerpZ;
    private double lerpYRot;
    private double lerpXRot;

    public AircraftEntity(EntityType<? extends AircraftEntity> type, Level level) {
        super(type, level);
        // 他と同様に視錐台でカリングする。ゴースト開始距離を超えるとゲームのエンティティループ自体が降板し、
        // ゴーストパスがスナップショットから機体を描くので、視錐台の遠方面が捨てる物はもう無い。
        // com.ashvehicles.client.ghost.GhostRenderDispatcher 参照。
        this.blocksBuilding = true;
        // 最初のtickではなくここで構築する。レベルはエンティティ追加時にそのパーツを記録するので、まだ
        // パーツを持たないエンティティは「無し」として覚えられてしまう。
        this.buildParts();
        // 新造機体は無傷。ワールドから読み戻した機体はタグでこれを上書きし、クライアントには他の同期データと
        // 共に実値が届く。
        this.setHealth(this.getMaxHealth());
        // 新造機は無傷の機体と同様、弾倉も満載で出てくる。
        this.setCountermeasures(true, this.getStats().countermeasures().flares());
        this.setCountermeasures(false, this.getStats().countermeasures().chaff());
        // タンクも同様。工場から空で出てくる機体は、置いた場所から動かせない置物だ。
        this.setFuel(this.fuelSetup().capacity());
        // 重力は flightTick() で自前に積分している。サーバーへそう伝えることで、飛行中の機体が浮遊エンティティ
        // 扱いされるのも防げる。さもないと離陸4秒後に「flying is not enabled on this server」でキックされる。
        this.setNoGravity(true);
    }

    // ------------------------------------------------------------------
    // 飛行特性。機体のデータパックファイルから読む。
    //
    // 毎回引かずに保持するが、ファイルが変わらない間だけ。Definitions が別バージョンを報告した瞬間に複製を捨てる
    // ので、既に飛行中の機体にも /reload が効く。フィールド2つ分の価値はある。機体は1tickに数十回自分の諸元を
    // 問い合わせる——飛行モデルだけで十数レコードを読む——うえ、1回ごとにエンティティレジストリの逆引きで名前を
    // 組み、その名前のハッシュとマップ検索を行っていた。1tickに1回で十分だ。
    // ------------------------------------------------------------------

    /** その名前の諸元と形状、およびその出所のファイル群。 */
    @Nullable
    private AircraftDefinition stats;
    @Nullable
    private int statsVersion = -1;

    /**
     * この機体のID（エンティティタイプのID）。ファイル・モデル・設置アイテムまで、機体に関する他の全てが同じ
     * 名前で見つかる。
     */
    public ResourceLocation getAircraftId() {
        return this.getVehicleId();
    }

    public AircraftDefinition getStats() {
        AircraftDefinition current = this.stats;

        if (current == null || this.statsVersion != Definitions.version()) {
            current = Definitions.AIRCRAFT.get(this.getAircraftId());
            this.stats = current;
            this.statsVersion = Definitions.version();
        }

        return current;
    }

    /** 飛行モデルが使う性能。フライトリミットを解除していれば {@link #FLIGHT_LIMIT_FACTOR} 倍の写し。 */
    private AircraftDefinition flightStats() {
        AircraftDefinition base = this.getStats();

        if (!this.isLightOn(SWITCH_LIMIT_RELEASED)) {
            return base;
        }

        if (this.boostedFrom != base) {
            this.boosted = base.boosted(FLIGHT_LIMIT_FACTOR);
            this.boostedFrom = base;
        }

        return this.boosted;
    }

    /** スロットル全開時の機首方向加速度（ブロック/tick^2）。 */
    public float getMaxThrust() {
        return this.getStats().engine().maxThrust();
    }

    /** スロットルキー押下中の1tickあたりのスロットル変化量。 */
    public float getThrottleRate() {
        return this.getStats().engine().throttleRate();
    }

    /** この機体がアフターバーナーを持つか。大半は持たない。 */
    public boolean hasAfterburner() {
        return this.getStats().engine().afterburner().isPresent();
    }

    /** アフターバーナーの出力（0〜1）。 */
    @Override
    public float getAfterburner() {
        return this.reheat;
    }

    /** バーナーが点火しているか。計器・プルーム・音が全てこれを読む。 */
    public boolean isAfterburning() {
        return this.reheat > LIT;
    }

    /** 速度の絶対上限（ブロック/tick）。 */
    public float getMaxSpeed() {
        return this.getStats().wing().maxSpeed();
    }

    /** これを下回ると主翼が食い付かなくなり操縦が甘くなる対気速度。 */
    public float getStallSpeed() {
        return this.getStats().wing().stallSpeed();
    }

    /** 対気速度 (ブロック/tick)^2 あたりの揚力。これが重力と釣り合う所で水平飛行になる。 */
    public float getLiftCoefficient() {
        return this.getStats().wing().lift();
    }

    /** 毎tick失う現在速度の割合。 */
    public float getDragCoefficient() {
        return this.getStats().wing().drag();
    }

    /**
     * 吊り物を含めた今の重さが、機体ファイルが書いた空虚時の何倍か。
     *
     * <p>飛行計算が推力・揚力・抗力を加速度に直すときに割る値であり、満載の機体が鈍く感じる理由の全部だ。
     * 重さを書いていない機体では常に1で、その機体は書く前とまったく同じに飛ぶ。
     *
     * <p>両側で同じ答えが要る。搭載物は既にクライアントへ届いており（計器も描画もそれを読んでいる）、
     * 抗力が同じ場所から同じように引かれているので、予測と実際がここで食い違うことはない。
     */
    public double getBurden() {
        return this.getStats().airframe().burden(this.weapons.storeMass() + this.slungMass());
    }

    /**
     * 鎖で吊っている物の、飛行に効かせる重さ（kg）。
     *
     * <p>{@link #SLING_BURDEN} で頭打ちにする。機体ファイルの {@code mass} は最大離陸重量に近い値で、ローターの余力は
     * その 2〜3 割しかない。実機の UH-60 が機内を空けて D-30 を吊るところを、満載のままの重さへ足すと持ち上がらない。
     */
    private float slungMass() {
        if (!(this.getTowed() instanceof EmplacementEntity load) || load.getVehicle() != this) {
            return 0.0F;
        }

        return (float) Math.min(load.mass(), this.mass() * SLING_BURDEN);
    }

    /** 今吊っている物の合計重量（kg）。計器が出す物であり、地上要員が次の1発の可否を決める物。 */
    public float getStoreMass() {
        return this.weapons.storeMass();
    }

    /** この機体がパイロンに吊れる合計重量（kg）。0なら無制限。 */
    public float getPayloadCapacity() {
        return this.weapons.payloadCapacity();
    }

    /** 舵一杯・操舵権限全開時のピッチ角速度（度/tick）。 */
    public float getPitchRate() {
        return this.getStats().handling().pitchRate();
    }

    /** 舵一杯・操舵権限全開時のロール角速度（度/tick）。 */
    public float getRollRate() {
        return this.getStats().handling().rollRate();
    }

    /** 方向舵のみによるヨー角速度（度/tick）。 */
    public float getYawRate() {
        return this.getStats().handling().yawRate();
    }

    /** これを超えて何かに当たると機体が全損する衝突速度（ブロック/tick）。 */
    protected float getCrashSpeed() {
        return this.getStats().airframe().crashSpeed();
    }

    /**
     * どう飛んできたかに関わらず車輪での接地が生存可能な速度（ブロック/tick）。ファイル指定が無ければ固定翼機
     * 200km/h、ヘリ 50km/h。
     */
    protected float getLandingSpeed() {
        return this.getStats().landingSpeed();
    }

    @Override
    protected float explosionPower() {
        return this.getStats().airframe().explosionPower();
    }

    /** 降着装置が上げロックから下げロックまで動くのに要するtick数。 */
    public int getGearCycleTicks() {
        return this.getStats().landingGear().cycleTicks();
    }

    /** 脚を出したときの追加抗力。クリーン形態の値に対する割合。 */
    protected float getGearDragPenalty() {
        return this.getStats().landingGear().dragPenalty();
    }

    protected int getFlapsCycleTicks() {
        return this.getStats().flaps().cycleTicks();
    }

    /** フラップ全下げによる追加揚力。クリーン翼の値に対する割合。 */
    protected float getFlapsLiftBonus() {
        return this.getStats().flaps().liftBonus();
    }

    protected float getFlapsDragPenalty() {
        return this.getStats().flaps().dragPenalty();
    }

    // ------------------------------------------------------------------
    // 基底クラスが航空機に要求する物
    // ------------------------------------------------------------------

    @Override
    public VehicleChassis.Hitbox hitbox() {
        return this.getStats().hitbox();
    }

    @Override
    public VehicleChassis.Sound soundSetup() {
        return this.getStats().sound();
    }

    @Override
    protected float health() {
        return this.getStats().airframe().health();
    }

    @Override
    protected int declaredSalvage() {
        return this.getStats().airframe().salvage();
    }

    @Override
    protected List<VehicleChassis.Seat> seats() {
        return this.getStats().airframe().seats();
    }

    // ------------------------------------------------------------------
    // 無人機
    // ------------------------------------------------------------------

    /**
     * 乗員の乗る場所が無い機体か。無人機はこれで名乗る。
     *
     * <p><b>座席が0であること自体が申告だ。</b>専用の真偽値は置いていない。置けば、座席を持つのに無人と
     * 書いた機体や、その逆が書けてしまう——そして意味を決めるのは結局どちらか一方になる。座席の一覧が
     * 空であることは、それだけで「この機体に人は乗らない」と言い切っており、矛盾のしようが無い。
     *
     * <p>{@code AircraftDefinition} の最上位フィールドが Mojang の codec の16個上限にちょうど達している、
     * という事情もある。だがそちらは理由ではなく、都合が良かっただけだ。
     */
    public boolean isUnmanned() {
        return this.getStats().airframe().seats().isEmpty();
    }

    /**
     * 今この機体を遠隔操作している者。誰も繋いでいなければ null。
     *
     * <p><b>接続は搭乗そのものだ。</b>別の台帳は持たない。操作者は無人機の搭乗者として乗っており、それが
     * リンクである。乗っている限り繋がっているし、降りれば切れる——プレイヤーの切断でも、機体の破壊でも、
     * チャンクの外へ出ることでも。Minecraft が既に完璧に管理している関係を、もう一度別の場所で管理し直す
     * 理由が無い。{@link com.ashvehicles.entity.RemoteLink} 参照。
     *
     * <p>操作者が機体の位置に「本当にいる」ことは副作用ではなく目的だ。クライアントに chunk を送らせ、
     * 世界を描かせ、カメラと HUD を従来通り動かすのは、そこに座っている乗員だけである。
     */
    public Player getOperator() {
        return this.isUnmanned() && this.getFirstPassenger() instanceof Player operator ? operator : null;
    }

    /**
     * <b>無人機は決して搭乗者に操縦権を渡さない。</b>
     *
     * <p>操縦権を渡すとは「その者のクライアントが飛行モデルを回す」という意味で
     * （{@link #isControlledByLocalInstance}）、遠隔操作ではそれが成立しない。操作者のクライアントは
     * 機体の位置をサーバーへ送れないからだ——バニラの ServerboundMoveVehiclePacket は操縦している乗り物に
     * しか使えず、それを回避する道は無い。
     *
     * <p>よって無人機はサーバーが飛ばす。操作者が送るのは操縦桿の位置だけで、機体がどこにいるかを決めるのは
     * 常にサーバーだ。往復1回分の遅れが乗るが、それは無人機の操作感として正しい方向の誤差でもある。
     */
    @Override
    public LivingEntity getControllingPassenger() {
        return this.isUnmanned() ? null : super.getControllingPassenger();
    }

    /** 席のパイロット、いなければ回線の向こうの操作者。 */
    @Override
    public LivingEntity getAviator() {
        LivingEntity pilot = this.getControllingPassenger();

        return pilot != null ? pilot : this.getOperator();
    }

    /**
     * 今、サーバーが操作者の舵を受けて飛ばしているか。
     *
     * <p>操作者のいない無人機は舵中立で飛び続ける——{@link #tick} の「操縦者不在」と同じ扱いで、繋ぎ直す
     * まで最後のスロットルのまま進む。落ちるのではなく、待っている。
     */
    public boolean isRemotelyFlown() {
        return !this.level().isClientSide && this.getOperator() != null;
    }

    /**
     * <b>無人機には歩いて乗り込めない。</b>座席が無いのだから当然だが、明示的に断る。
     *
     * <p>遠隔リンクはここを通らない。{@link com.ashvehicles.entity.RemoteLink} は force 付きで乗せるので、
     * バニラはこの判定を飛ばす——「操作者だけ許す」という条件をここに書くと、実際には誰も通らない条件文が
     * 残るだけになる。ここが守っているのは、リンク以外のあらゆる経路から機体に人が入らないことだ。
     */
    @Override
    protected boolean canAddPassenger(Entity passenger) {
        return !this.isUnmanned() && super.canAddPassenger(passenger);
    }

    @Override
    protected VehicleChassis.CameraMount cameraMount() {
        return this.getStats().camera();
    }

    /**
     * 箱の中心位置。ファイルが置いた場所を、後部ハッチの箱ならヒンジ回りに振り、機体姿勢を通してワールドへ出す。
     *
     * <p>機体構造から離れて動く箱はこれ1種類だけだ。舵面もプロペラもローターも箱を持たない——描くだけで、
     * 当たり判定には現れない。ハッチだけが違うのは、開いたランプが「歩ける床」であり「弾の当たる板」でも
     * あるからで、それは箱でしか表せない。
     */
    @Override
    protected Vec3 boxCentre(VehicleShape.Box box) {
        return this.position().subtract(0.0, this.stanceSink(1.0F), 0.0)
                .add(Attitude.toWorld(this.attitude, this.mountOffset(box)));
    }

    /**
     * 尾輪式が主輪を軸に尻を下ろす分だけ、機体座標系の原点を沈める。前輪式では位置そのものを返す。
     *
     * <p>{@link #stanceSink} 参照。ここを通る物——当たり判定箱、座席、コクピットとカメラ、銃口、そして
     * {@code AircraftRenderer} が描く模型——は全部同じ点の周りに回るので、絵と当たる場所が食い違わない。
     */
    @Override
    protected Vec3 bodyOrigin(float partialTick) {
        float sink = this.stanceSink(partialTick);

        return sink == 0.0F ? super.bodyOrigin(partialTick)
                : super.bodyOrigin(partialTick).subtract(0.0, sink, 0.0);
    }

    /**
     * 車輪を地面へ着けるために機体を沈める量（ブロック）。前輪式では常に0。
     *
     * <p>模型は巡航姿勢——水平——で作られている。尾輪式はそのままでは尾輪が宙に浮くので
     * {@code ground_stance} だけ機首を上げるのだが、姿勢が回るのは機体の原点であって主輪ではない。原点周りに
     * 回すと主輪が {@code stance_pivot × sin(角)} だけ持ち上がり、機体ごと地面から浮く。その差を引く。
     *
     * <p><b>脚の作動量には比例させない。</b>比例させると、格納・展開のたびに空中で機体ごと上下して見える。
     * 動くのは脚だけでよい。胴体着陸のときだけ、腹の高さの沈み込みへ置き換える。
     */
    public float stanceSink(float partialTick) {
        float rise = this.getStats().landingGear().stanceRise();
        float belly = Mth.lerp(partialTick, this.bellyProgressO, this.bellyProgress);

        // 胴体着陸。原点（素の直方体）は脚の高さのまま地面に立っているので、腹が地面に着くまで機体の側を下げる。
        // 尾輪式の沈み込みと同じ道を通すので、箱・座席・カメラ・銃口・模型が一緒に下がる。
        return belly == 0.0F ? rise : Mth.lerp(belly, rise, (float) this.bellyDrop());
    }

    /**
     * 脚を上げた機体の腹が、原点（脚の接地点）からどれだけ上にあるか（ブロック）。
     *
     * <p>機体側の箱（{@code mount} が hull の物）の角のうち最も低い y。可動部（ハッチ・倉の扉・可変翼・ノズル）
     * は開けば腹より下へ出るので数えない。パイロンの箱は形状に入っていない。箱を持たない機体は0——沈まない。
     */
    private double bellyDrop() {
        VehicleShape shape = this.getShape();

        if (shape != this.bellyShape) {
            this.bellyShape = shape;
            this.bellyDrop = lowestHullPoint(shape.boxes(), this.getStats().hitbox().height());
        }

        return this.bellyDrop;
    }

    /** 機体側の箱の角の最も低い y（機体座標）。0 から {@code ceiling} に収める。 */
    static double lowestHullPoint(List<VehicleShape.Box> boxes, double ceiling) {
        double lowest = Double.POSITIVE_INFINITY;
        Vector3f corner = new Vector3f();

        for (VehicleShape.Box box : boxes) {
            if (box.mount() != VehicleShape.Mount.HULL) {
                continue;
            }

            Quaternionf turn = box.orientation();
            Vec3 size = box.size();

            for (int i = 0; i < 8; i++) {
                corner.set(((i & 1) == 0 ? -0.5F : 0.5F) * (float) size.x,
                        ((i & 2) == 0 ? -0.5F : 0.5F) * (float) size.y,
                        ((i & 4) == 0 ? -0.5F : 0.5F) * (float) size.z);
                turn.transform(corner);
                lowest = Math.min(lowest, box.offset().y + corner.y());
            }
        }

        return Double.isInfinite(lowest) ? 0.0 : Mth.clamp(lowest, 0.0, Math.max(ceiling, 0.0));
    }

    /** 胴体着陸して腹で寝ているか。 */
    public boolean isBellied() {
        return this.entityData.get(DATA_BELLY);
    }

    /** 選んだ塗装の名前。{@link #STANDARD_LIVERY}（空文字）なら標準の絵。{@link #DATA_LIVERY} 参照。 */
    public String getLivery() {
        return this.entityData.get(DATA_LIVERY);
    }

    /** 形の正しくない名前は標準に戻す。名前の絵が実在するかはサーバーには分からない（絵はクライアントの物）。 */
    public void setLivery(String livery) {
        this.entityData.set(DATA_LIVERY, isLiveryName(livery) ? livery : STANDARD_LIVERY);
    }

    /** 塗装名として使える形か。ファイル名なので小文字・数字・下線だけ、32 文字まで。空文字は標準。 */
    public static boolean isLiveryName(String livery) {
        return livery.length() <= LIVERY_NAME_LENGTH && livery.chars().allMatch(
                c -> (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_');
    }

    /**
     * 腹が地面に触れる形態か。胴体着陸していて、ひっくり返っていないこと。{@link #onWheels} の対で、滑る摩擦・
     * 擦って越える床の線・推力の遮断がこれを訊く。
     */
    private boolean onBelly() {
        return this.isBellied() && this.getLiftVector().y > UPRIGHT;
    }

    /**
     * この機体が胴体着陸できるか。固定翼機で、人が飛ばしているか誰も飛ばしていないこと。
     *
     * <p>ヘリは除く——脚を上げて降りても腹で滑る速さを持たず、従来どおり接地で脚が出る。AI も除く。腹で寝た機体
     * から AI が降りる手段は無く、試合の席を1つ永久に塞ぐ。AI の機体は従来どおり（遅ければ脚が出る、速ければ
     * 墜落）。
     */
    private boolean canBellyLand() {
        return this.getStats().rotor().isEmpty() && !this.isBotDriven();
    }

    /** 機体内での箱自身の角度、後部ハッチの箱ならその開き角、次にワールド内での機体の角度。 */
    @Override
    protected Quaternionf boxRotation(VehicleShape.Box box) {
        Vec3 swing = this.swingOf(box, 1.0F);
        Quaternionf rotation = new Quaternionf(this.attitude);

        if (swing.lengthSqr() != 0.0) {
            rotation.mul(swingOf(swing));
        }

        return rotation.mul(box.orientation());
    }

    /** 現時点での機体座標系における箱の位置。可動部の箱だけが自分のヒンジ回りに振れる。 */
    private Vec3 mountOffset(VehicleShape.Box box) {
        return swung(box, this.swingOf(box, 1.0F));
    }

    /**
     * 可動部の今の振れ。単位は度で、箱自身の {@code rotation} とまったく同じ約束——x が機首上げ、
     * y が右へのヨー、z が右舷下げ。動かない箱では {@link Vec3#ZERO}。
     *
     * <p><b>ここはモデル側の {@code AircraftModel.applyPose} の写しであって、別の判断ではない。</b>
     * 同じ状態から同じ角度を出す2箇所であり、食い違えば「見えている場所と当たる場所が違う」になる。
     * 片方を変えたらもう片方も変えること。
     *
     * <p>ここに無い可動部は意図的に無い。舵面は数度しか振れず、動くのは薄板の後縁だけなので箱の意味が
     * 変わらない。プロペラとローターは毎tick一周するので、追従させるべき形ではなく、そもそも当たり判定に
     * 含めない側（エディタの「ローターと脚を除く」）だ。
     */
    public Vec3 swingOf(VehicleShape.Box box, float partialTick) {
        VehicleChassis.Model model = this.getStats().model();

        return switch (box.mount()) {
            case RAMP -> new Vec3(this.getRampAngle(partialTick), 0.0, 0.0);
            // 倉の扉は腹の下で前後軸周りに、左右が逆へ割れる。模型が既に開いた姿勢で作られている分
            // （bay_rest）を引くのはモデル側と同じ。
            //
            // 符号は導出ではなく実測で決めた。B-1 の扉のキューブの角 24 個は、この符号なら全開でも全部が
            // 箱の中に留まり、逆符号では 6 個しか残らない。可変翼も同じ理由で反転している。
            case BAY_LEFT -> new Vec3(0.0, 0.0, -this.bayAngle(model, partialTick));
            case BAY_RIGHT -> new Vec3(0.0, 0.0, this.bayAngle(model, partialTick));
            case NOZZLE -> new Vec3(this.getVtolProgress(partialTick) * VehicleChassis.NOZZLE_TRAVEL
                    - model.nozzleRest(), 0.0, 0.0);
            // 可変翼。符号は名前ではなくヒンジの位置から出す——VehicleGeoModel.sweepAboutY と同じ理屈だ。
            //
            // 正のヨーで左右とも翼端が後ろへ行く（2026-12-29 実機、トーネードの翼下の吊り物で確認）。
            case WING_LEFT, WING_RIGHT -> new Vec3(0.0,
                    Math.signum(box.hinge().x) * this.getWingSweep(partialTick), 0.0);
            default -> Vec3.ZERO;
        };
    }

    /** 兵装倉の扉が今開いている角度（度）。左側の値で、右側はその逆。 */
    private float bayAngle(VehicleChassis.Model model, float partialTick) {
        return this.getBayProgress(partialTick) * model.bayTravel() - model.bayRest();
    }

    /**
     * その振れの分だけヒンジ回りに振った点。
     *
     * <p>戦車の砲が砲耳回りに揺れるのと同じ計算で、同じ理由だ（{@code GroundVehicleEntity.onGun} 参照）。
     *
     * <p>描く側（{@code VehicleShapeRenderer}）も同じここを通る。当たる箱と描く箱が別々の計算から出て
     * きたら、形状を目で合わせている最中にどちらを信じてよいか分からなくなる。
     */
    public static Vec3 swung(VehicleShape.Box box, Vec3 swing) {
        if (swing.lengthSqr() == 0.0) {
            return box.offset();
        }

        return swungPoint(box.offset(), box.hinge(), swing);
    }

    private static Vec3 swungPoint(Vec3 point, Vec3 hinge, Vec3 swing) {
        Vector3f local = new Vector3f((float) -(point.x - hinge.x),
                (float) (point.y - hinge.y), (float) (point.z - hinge.z));
        swingOf(swing).transform(local);

        return new Vec3(hinge.x - local.x(), hinge.y + local.y(), hinge.z + local.z());
    }

    /**
     * ハードポイントの今の位置。可変翼の軸より外側のものは翼と一緒に回る。動くのは位置だけで、
     * 吊り物は実機の旋回パイロンと同じく前を向いたまま。軸より内側（胴体とグローブ）は動かない。
     */
    public Vec3 hardpointAt(int slot, float partialTick) {
        Vec3 pos = this.getStats().hardpoints().get(slot).pos();

        if (!this.hasSweepWing()) {
            return pos;
        }

        for (VehicleShape.Box box : this.getShape().boxes()) {
            if (box.mount() != VehicleShape.Mount.WING_LEFT && box.mount() != VehicleShape.Mount.WING_RIGHT) {
                continue;
            }

            Vec3 hinge = box.hinge();

            if (pos.x * hinge.x > 0.0 && Math.abs(pos.x) > Math.abs(hinge.x)) {
                return swungPoint(pos, hinge, this.swingOf(box, partialTick));
            }
        }

        return pos;
    }

    /** その振れを回転として。箱自身の {@code rotation} を組むのとまったく同じ順で組む。 */
    public static Quaternionf swingOf(Vec3 swing) {
        return Attitude.rotate(new Quaternionf(), (float) swing.z, (float) swing.x, (float) swing.y);
    }

    /** ハッチの開き角だけヒンジ回りに振った点。 */
    public static Vec3 onRamp(Vec3 offset, Vec3 hinge, float angle) {
        Vec3 local = offset.subtract(hinge);
        float radians = -angle * Mth.DEG_TO_RAD;
        double sin = Mth.sin(radians);
        double cos = Mth.cos(radians);

        return hinge.add(new Vec3(local.x,
                local.y * cos - local.z * sin,
                local.y * sin + local.z * cos));
    }

    /**
     * ハッチが今開いている角度（度）。0で閉。
     *
     * <p>作動量そのものではなく角度を返すのは、これを受け取る側——箱と、それを描く形状表示——が角度で
     * 考えるからだ。モデルを振る側は作動量のまま受け取る（{@code AircraftModel.Pose}）。
     */
    public float getRampAngle(float partialTick) {
        return this.getRampProgress(partialTick) * this.getStats().model().rampTravel();
    }

    /**
     * 乗員が世界を見る視点。砲に取り付いた目——ガンカメラ——だけが機体構造から離れて動く。
     *
     * <p>{@code "mount": "gun"} と書かれた席の目は、その席が受け持つ砲座の耳軸周りに運ばれる。撃つ物に
     * 固定された箱であり、砲が振れれば一緒に振れ、俯角を取れば一緒に下を向く。AC-130 の砲手のように、
     * 席が機体の反対側にあって胴体しか見えない乗員のためのもの——見るべき物は自分の砲の向こうにある。
     *
     * <p>その席が砲座を持たない機体ファイルでは、書かれた点をそのまま使う。砲を降ろした機体でも、砲座の
     * 番号が席と食い違っている機体でも、視点が原点へ飛ぶよりは席に留まる方がよい。
     */
    @Override
    protected Vec3 eyeToWorld(int seat, VehicleShape.Mount mount, Vec3 eye, float partialTick) {
        if (mount == VehicleShape.Mount.HULL) {
            return this.toWorld(eye, partialTick);
        }

        int station = this.stations.stationForSeat(seat);

        return this.toWorld(station == GunStations.NONE ? eye : this.stations.carry(station, eye),
                partialTick);
    }

    /**
     * パイロン。当たり判定の箱には含めない。兵装を吊る場所は機体の一部というより機体上の位置であり、単独で
     * クリックできる価値がある。
     */
    @Override
    protected List<VehiclePart> extraParts() {
        List<AircraftDefinition.Hardpoint> hardpoints = this.getStats().hardpoints();
        List<VehiclePart> pylons = new java.util.ArrayList<>(hardpoints.size());

        for (int i = 0; i < hardpoints.size(); i++) {
            pylons.add(VehiclePart.pylon(this, hardpoints.get(i).name(), i));
        }

        return pylons;
    }

    // ------------------------------------------------------------------
    // 状態
    // ------------------------------------------------------------------

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_THROTTLE, 0.0F);
        builder.define(DATA_ENGINE, 1.0F);
        builder.define(DATA_AFTERBURNER, 0.0F);
        builder.define(DATA_ATTITUDE, new Quaternionf());
        builder.define(DATA_VELOCITY, new Vector3f());
        builder.define(DATA_BODY_RATE, new Vector3f());
        builder.define(DATA_GEAR_DOWN, true);
        builder.define(DATA_BELLY, false);
        builder.define(DATA_LIVERY, STANDARD_LIVERY);
        builder.define(DATA_BAY_OPEN, false);
        builder.define(DATA_RAMP_OPEN, false);
        builder.define(DATA_LIGHTS, (byte) (LIGHT_NAV | LIGHT_BEACON));
        builder.define(DATA_FLAPS_DOWN, false);
        builder.define(DATA_VTOL, false);
        builder.define(DATA_WEAPONS, new CompoundTag());
        builder.define(DATA_CHESTS, new CompoundTag());
        builder.define(DATA_STATIONS, new CompoundTag());
        builder.define(DATA_FLARES, 0);
        builder.define(DATA_CHAFF, 0);
        builder.define(DATA_DESIGNATED, -1);
    }

    /**
     * ハードポイントの搭載物。実体はサーバー側の複製で、クライアントはサーバーが最後に送った値を読む。計器と
     * ポッドの描画にはそれで足りる。
     */
    /**
     * レーダーと警戒受信機。
     *
     * <p>問い合わせはサーバー限定。この機体自身のtickと、「この機体のレーダーが自分を捉えているか」を知りたい
     * 他機の受信機から呼ばれる。クライアントには画を送るのであって、算出を許すのではない。
     */
    /**
     * 機上に残るフレア数、またはチャフ量。
     *
     * @param flare フレアなら true、チャフなら false
     */
    public int getCountermeasures(boolean flare) {
        return this.entityData.get(flare ? DATA_FLARES : DATA_CHAFF);
    }

    /**
     * 機体自身の弾倉に、積んでいる投射ポッドの分を足した搭載量。
     *
     * <p><b>ポッドを吊った瞬間に弾が増えるのではなく、増えるのは入る量である。</b>実際に手へ入るのは駐機
     * して地上要員が補充してからで、機体自身の弾倉とまったく同じ扱いになる。降ろせば入る量が戻るので、
     * 超過分は次に1発使った時点で切り落とされる。
     */
    public int countermeasureCapacity(boolean flare) {
        return this.getStats().countermeasures().capacity(flare)
                + this.weapons.podCountermeasures(flare);
    }

    /** 0を下回らず、機体の搭載量を超えない。 */
    public void setCountermeasures(boolean flare, int left) {
        int held = Mth.clamp(left, 0, this.countermeasureCapacity(flare));

        this.entityData.set(flare ? DATA_FLARES : DATA_CHAFF, held);
    }

    /**
     * この機体がレーダーにどれだけ大きく映るか。クリーン形態の機体＋外部に取り付けた物。
     *
     * <p>ウェポンベイ内の兵装は数えない。それがベイの存在理由の全てであり、ステルス機のパイロットが自機の
     * シグネチャについて実際に下せる唯一の判断だ。それ以外は形状を引いた者が既に決めてしまっている。
     */
    public float radarCrossSection() {
        AircraftDefinition.Signature signature = this.getStats().signature();

        return (signature.radar() + signature.store() * this.weapons.externalStores())
                * this.weapons.radarGain();
    }

    /**
     * そのエンティティをレーダーがどこまで見えるか。同じレーダーが通常の戦闘機に対して出す距離に対する割合。
     * ここでは航空機以外は全て通常の戦闘機扱い——つまり何も決めていない、ということだ。
     */
    public static float visibility(Entity entity) {
        return entity instanceof AircraftEntity aircraft
                ? AircraftDefinition.Signature.reach(aircraft.radarCrossSection())
                : 1.0F;
    }

    /**
     * そのエンティティに向けたレーダーロックが、何も積んでいない相手に対して要する時間の何倍かかるか。
     * ジャマーを吊っている機体では1を超え、それ以外は全て1。
     *
     * <p>反射断面積とは別物で、両方を同時に持つ。断面積は「どこまで遠くで見つかるか」、こちらは「見つけた
     * 後どれだけ長く照準線に乗せ続けねばならないか」を決める。ジャマーの本領は後者だ——射程の外へ逃がすの
     * ではなく、相手が旋回で失うより長く保持することを要求して、間に合わなくさせる。
     *
     * <p>両側で同じ値になる。搭載内容は機体の同期データに乗っており、クライアントは目標の機体を追跡して
     * いれば読める。だから画面上の枠は実際のロック速度で閉じる。
     */
    public static float lockDelay(Entity entity) {
        return entity instanceof AircraftEntity aircraft ? aircraft.weapons.lockDelay() : 1.0F;
    }

    /**
     * その位置から見たこの機体の反射断面積。{@link #radarCrossSection} の正面の値に、見る向きの倍率
     * （{@link AircraftDefinition.Signature#aspect}）を掛けた物。外部搭載物と妨害ポッドの分は向きに依らない。
     *
     * <p>ステルス機の取引の残り半分がこれ。正面からは鳥ほどにしか返さない機体も、真横や真下からは
     * 何十倍も返す——反射を散らす形は「どの向きへ散らすか」を選んだ形であって、消した形ではない。
     */
    public float radarCrossSectionFrom(Vec3 viewer) {
        AircraftDefinition.Signature signature = this.getStats().signature();
        Vec3 toViewer = viewer.subtract(this.getBoundingBox().getCenter());
        double distance = toViewer.length();
        float aspect = 1.0F;

        if (distance > 1.0E-3) {
            Quaternionf attitude = this.getAttitude(1.0F);
            Vec3 look = toViewer.scale(1.0 / distance);

            aspect = signature.aspect(look.dot(Attitude.nose(attitude)), look.dot(Attitude.right(attitude)),
                    look.dot(Attitude.up(attitude)));
        }

        return (signature.radar() * aspect + signature.store() * this.weapons.externalStores())
                * this.weapons.radarGain();
    }

    /**
     * そのエンティティがその位置のレーダーにどれだけの反射を返すか。基準目標（通常の戦闘機を正面から）を 1 と
     * する。航空機以外は全て 1——地上の物と歩く人を地面から分けるのは断面積ではなくクラッタの規則の方だ
     * （{@code sensor/RadarPhysics}）。
     */
    public static float crossSection(Entity entity, Vec3 viewer) {
        return entity instanceof AircraftEntity aircraft ? aircraft.radarCrossSectionFrom(viewer) : 1.0F;
    }

    /** {@link #visibility} の向き付き版。シーカーが相手を見る距離の割合で、上限は 1。 */
    public static float visibilityFrom(Entity entity, Vec3 viewer) {
        return entity instanceof AircraftEntity
                ? AircraftDefinition.Signature.reach(crossSection(entity, viewer))
                : 1.0F;
    }

    /** そのエンティティが出している雑音妨害の出力。妨害ポッドを積んだ航空機以外は 0。 */
    public static float jamPower(Entity entity) {
        return entity instanceof AircraftEntity aircraft ? aircraft.weapons.jamPower() : 0.0F;
    }

    public WeaponMounts getWeapons() {
        return this.weapons;
    }

    /** 乗員が撃つ砲。機体が1門も持たなければ空のまま何もしない。 */
    public GunStations getStations() {
        return this.stations;
    }

    // ------------------------------------------------------------------
    // ターゲティングポッド
    // ------------------------------------------------------------------

    /**
     * ポッドが捉えている対象。無ければ null。
     *
     * <p>指示地点に立つ {@link DesignationEntity} か、パイロットが十字線を合わせた車両のいずれか。両側から問える。
     * サーバーはレーザー誘導兵器がレールを離れる際に渡し、パイロットのクライアントはマークを描きカメラで追う。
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

    /** ポッドが捉えている位置。無ければ null。爆弾を誘導していく先の点。 */
    @Nullable
    public Vec3 getDesignatedPoint() {
        Entity held = this.getDesignated();

        return held == null ? null : held.position().add(0.0, held.getBbHeight() * 0.5, 0.0);
    }

    /**
     * ポッドを地上の一点、または動く物へ据える。
     *
     * <p>両者が1つの呼び出しなのは、1つのキーの1回の押下だからだ。パイロットは十字線を何かに合わせて指示する
     * のであって、その下にあったのが戦車か斜面かを2度判断させられる筋合いは無い。車両はそれ自身として保持する
     * ので、動く物への指示は追従する。地点はそこへ置いたマーカーで保持する。この MOD で誘導する物は全て
     * エンティティへ向かうからだ。{@link DesignationEntity} 参照。
     *
     * <p>再指示は2つ目を残さずマークを移動させ、可能な限り同じマーカーを再利用する。保持役のポッドが搭載されて
     * いなければ即座に拒否する——この仕組み全体がポッドの仕事であり、素のセンサーステーションしか無い機体には
     * 指示する手段が無い。
     *
     * <p><b>地点はパイロットが見た物ではなく計算結果でありうる。</b>ポッドはクライアントがチャンクを持つ範囲より
     * はるかに遠くまで届くので、その外で行った指示は仮定した床の上に立ち、実際の地面との差だけずれる。そうした
     * 地点もそのまま受け入れる——機体が飛んで行って見ることのできた地面であり、指示とはそれが全てだからだ——
     * うえでマーカーへ算出に使った視線を渡し、その地面がロードされ次第、実際の地表へ自力で歩み寄れるようにする。
     * {@link DesignationEntity} と {@link com.ashvehicles.client.Terrain} 参照。
     *
     * @param point 地上のどこか。{@code entity} を指示するなら null
     * @param entity 保持する対象。地点を保持するなら null
     * @param estimated 地点がブロック上で見えた物ではなく、クライアントの世界の外で算出された物か
     * @return 現在何かが指示されているか
     */
    public boolean designate(@Nullable Vec3 point, @Nullable Entity entity, boolean estimated) {
        if (!this.weapons.hasPod(EquipmentDefinition.Kind.TARGETING)) {
            this.clearDesignation();

            return false;
        }

        if (entity != null && entity.isAlive() && !WeaponMounts.isPartOf(this, entity)) {
            this.dropMarker();
            this.entityData.set(DATA_DESIGNATED, entity.getId());

            return true;
        }

        if (point == null) {
            this.clearDesignation();

            return false;
        }

        // 後で地面を探す必要があるマークのために、マークを見つけた視線を保持する。ポッドのレンズではなく機体
        // から取る。レンズは機体から数ブロック横にあるが、この種の指示が行われる数百ブロックの距離では差は1度
        // 未満であり、用途はその遠端での数十ブロックの補正だからだ。
        Vec3 sight = null;

        if (estimated) {
            Vec3 line = point.subtract(this.position());
            sight = line.lengthSqr() > 1.0E-6 ? line.normalize() : null;
        }

        if (this.marker == null || !this.marker.isAlive()) {
            this.marker = DesignationEntity.at(this.level(), point, sight);
            this.level().addFreshEntity(this.marker);
        } else {
            this.marker.hold(point, sight);
        }

        this.entityData.set(DATA_DESIGNATED, this.marker.getId());

        return true;
    }

    /** ポッドが捉えていた物を解放し、マーカーも片付ける。 */
    public void clearDesignation() {
        this.dropMarker();
        this.entityData.set(DATA_DESIGNATED, -1);
    }

    private void dropMarker() {
        if (this.marker != null) {
            this.marker.discard();
            this.marker = null;
        }
    }

    /**
     * 保持1tick分。マーカーへ「まだ保持者がいる」と伝え、保持対象を失った指示は解放する。
     *
     * <p>これが無いとマーカーは数秒で自ら諦める。tickの合間に機体が撃墜された場合のマーカーはそれで消える。
     * {@link DesignationEntity} 参照。指示を終わらせうる他の要因——ポッドの脱落、目標の破壊、機体の全損——は
     * すべてここで処理する。
     */
    private void tickDesignation() {
        if (this.entityData.get(DATA_DESIGNATED) < 0) {
            return;
        }

        if (this.isWrecked() || !this.weapons.hasPod(EquipmentDefinition.Kind.TARGETING)
                || this.getDesignated() == null) {
            this.clearDesignation();

            return;
        }

        if (this.marker != null) {
            // 伝えるのは「まだ保持者がいる」ことだけ。位置はマーカー自身の管轄だ。実際の地面を探している最中
            // のマーカーは自力でそこへ歩み寄っており、毎tick元の位置へ戻せば機体がそれを台無しにしてしまう。
            this.marker.held();
        }
    }

    /** 特殊ステーションのポッドがシーカーにとって持つ価値。{@link WeaponMounts} 参照。 */
    @Override
    public float seekerRangeGain() {
        return this.weapons.seekerRangeGain();
    }

    @Override
    public float lockRateGain() {
        return this.weapons.lockRateGain();
    }

    /** 航空機は機体を向けて照準するので、兵装が見るのは機首の方向。 */
    @Override
    public Vec3 getAimDirection(float partialTick) {
        return Attitude.nose(this.getAttitude(partialTick));
    }

    @Override
    public VehicleChassis.Radar radar() {
        return this.getStats().radar();
    }

    /** シーカーはパイロンと同居する。探す対象はそこに吊られている物が決めるからだ。 */
    @Override
    public TargetLock lock() {
        return this.weapons.lock();
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);

        if (DATA_WEAPONS.equals(key) && this.level().isClientSide) {
            this.weapons.load(this.entityData.get(DATA_WEAPONS));
        }

        if (DATA_CHESTS.equals(key) && this.level().isClientSide) {
            this.holdChests.loadSync(this.entityData.get(DATA_CHESTS));
        }

        if (DATA_STATIONS.equals(key) && this.level().isClientSide) {
            this.stations.load(this.entityData.get(DATA_STATIONS));
        }
    }

    private final CarrierDeck carrierDeck = new CarrierDeck();

    public float getThrottle() {
        return this.throttle;
    }

    public void setThrottle(float throttle) {
        this.throttle = Mth.clamp(throttle, 0.0F, this.throttleLimit());

        if (!this.level().isClientSide) {
            this.entityData.set(DATA_THROTTLE, this.throttle);
        }
    }

    /**
     * 飛んでいる状態で世界に出す。速度とスロットルを持たせ、エンジンは既に回っている。サーバーのみ、世界に置く前に呼ぶ。
     *
     * <p><b>デルタ移動を置くだけでは、人が乗る機体は落ちる。</b> 人が乗った瞬間から飛ばすのはパイロットのクライアントで、
     * サーバーのデルタ移動はその tick から0へ戻る（{@link #tick} の非操縦の枝）。クライアントが引き継ぐのは DATA_VELOCITY と
     * DATA_THROTTLE で（{@link #takeControl}）、サーバーはその DATA_VELOCITY を毎 tick パイロットの申告値で上書きする
     * （{@link #publishVelocity}）。だから申告が届くまでの値として {@link #pilotVelocity} にも同じ速度を置く。AI が飛ばす
     * 機体はサーバーが飛ばすので、デルタ移動がそのまま使われる。
     */
    public void launch(Vec3 velocity, float throttle) {
        this.setDeltaMovement(velocity);
        this.setThrottle(throttle);
        this.thrustLevel = this.throttle;
        this.pilotVelocity = velocity;
        this.entityData.set(DATA_VELOCITY, new Vector3f((float) velocity.x, (float) velocity.y, (float) velocity.z));
    }

    /**
     * この側が機体を飛ばし始める最初の tick に、速度とスロットルを最後に届いた値から持つ。
     *
     * <p>操縦しているクライアントは速度もスロットルも自分で積み、サーバーからは受け取らない（{@link #lerpMotion} は捨て、
     * DATA_THROTTLE は読まない）。見ていた機体を引き継ぐなら、見ている間の枝が両方をそれらしく保っている——速度は見えた
     * 移動量、スロットルは同期値。<b>だが最初から操縦する機体にはその枝が1度も走らない。</b> チームデスマッチで空中に出した
     * 機体（{@code match/Deathmatch.launch}）がそうで、パイロットのクライアントは速度0・スロットル0から飛ばし始め、高度500から
     * そのまま落ちていた（2026-09-14 の報告「playerが航空機でスポーンした際に速度がない」）。
     *
     * <p>引き継ぐ値として正しいのは常に DATA_VELOCITY。有人機ではサーバーがパイロットの申告値を毎 tick 流しており、それ以外は
     * サーバー自身の移動量なので、座席を替えて操縦を受け取る場合も1tick遅れの同じ値になる。
     *
     * <p>サーバーでは、操縦中のデルタ移動は0なので、パイロットが降りた機体はその最後の申告速度から飛び続ける。
     * 申告の無い機体（置かれただけ・読み込んだだけ）は持っている移動量のまま。スロットルは非操縦の枝が持っている。
     */
    private void takeControl() {
        if (!this.level().isClientSide) {
            if (this.pilotVelocity.lengthSqr() > 0.0) {
                this.setDeltaMovement(this.pilotVelocity);
                this.pilotVelocity = Vec3.ZERO;
            }

            return;
        }

        Vector3f velocity = this.entityData.get(DATA_VELOCITY);

        this.setDeltaMovement(velocity.x(), velocity.y(), velocity.z());
        this.throttle = this.entityData.get(DATA_THROTTLE);
        this.thrustLevel = this.throttle;
    }

    /** 甲板と一緒に回った姿勢はサーバーでは同期もする。飛行モデルが回っていない駐機中は他に書く者がいない。 */
    @Override
    public void turnWithDeck(float degrees) {
        super.turnWithDeck(degrees);
        this.setAttitude(this.attitude);
    }

    /**
     * 機体を指向させる。Minecraft が把握している方位と仰角も追随させる。バニラはそれらを他へ送り、搭乗者の配置
     * にも使うからだ。
     */
    public void setAttitude(Quaternionf attitude) {
        this.attitude = attitude.normalize(new Quaternionf());
        this.setYRot(Attitude.heading(this.attitude));
        this.setXRot(Attitude.elevation(this.attitude));

        if (!this.level().isClientSide) {
            this.entityData.set(DATA_ATTITUDE, this.attitude);
        }
    }

    /**
     * 姿勢を即座に設定し、レンダラーに補間する物を残さない。tickせず設置と同時に描く代替機体用。
     */
    public void snapAttitude(Quaternionf attitude) {
        this.setAttitude(attitude);
        this.attitudeO = new Quaternionf(this.attitude);
        this.yRotO = this.getYRot();
        this.xRotO = this.getXRot();
        // ここでは飛行ではなく設置なので旋回しておらず、旋回として外挿されてはならない。次tickの角速度をここ
        // から測ることで、設置自体が旋回として読まれるのも防げる。代替機体ではそれがほぼ1回転になりうる。
        this.ratedAttitude.set(this.attitude);
        this.hasRatedAttitude = true;

        if (!this.level().isClientSide) {
            this.entityData.set(DATA_BODY_RATE, new Vector3f());
        }
    }

    /**
     * 操縦中のクライアントから姿勢を受け取る。1回につき向こうの1tick分。
     *
     * <p>{@link #setAttitude} と分けてあるのは処理内容ではなくタイミングのため。これ1回がパイロットの飛行モデル
     * の丸1tickであり、だからこそその間の旋回量が機体の本当の角速度になる。サーバー自身のtickは測定に適さない
     * ——パイロットの時計とサーバーの時計は互いにずれるので、サーバーの1tickにこの更新が2回入ることも0回のことも
     * あり、それを基準に取った角速度はそのずれを「痙攣するようにロールする機体」として報告してしまう。
     */
    public void reportAttitude(Quaternionf attitude) {
        this.setAttitude(attitude);
        this.recordTurnRate();
    }

    /**
     * 前回呼び出しからの旋回量を求め、更新間の姿勢外挿に使う角速度として全視聴者へ伝える。
     *
     * <p>操縦側から更新1回につき1度呼ぶ。有人機ならパケットごと、サーバーが飛ばしているならtickごと。同じ回転に
     * ついて2度呼んではならない——飛行モデルは1tick内で機体を数段階に分けて回すので、その各段階は角速度ではなく
     * 旋回の一部でしかない。
     */
    private void recordTurnRate() {
        if (this.level().isClientSide) {
            return;
        }

        if (this.hasRatedAttitude) {
            this.entityData.set(DATA_BODY_RATE, Attitude.rotationVector(
                    new Quaternionf(this.ratedAttitude).conjugate().mul(this.attitude).normalize()));
        }

        this.ratedAttitude.set(this.attitude);
        this.hasRatedAttitude = true;
    }

    /**
     * サーバーから毎tick、機体速度を全視聴者へ伝える。
     *
     * <p>飛行モデルを回している側以外に正直に答えられる者はおらず、他の全コピーはカクつかせずに描くためこれを
     * 必要とする。参照先は {@link #getVelocity()} が既に把握している——操縦者がいる間はパイロット自身の値、
     * それ以外は今tickの移動量——ので、ここは中継するだけ。
     */
    private void publishVelocity() {
        Vec3 velocity = this.getVelocity();

        this.entityData.set(DATA_VELOCITY,
                new Vector3f((float) velocity.x, (float) velocity.y, (float) velocity.z));
    }

    /** 描画用の姿勢。直近2tick間を近い側の経路で補間する。 */
    public Quaternionf getAttitude(float partialTick) {
        return new Quaternionf(this.attitudeO).slerp(this.attitude, partialTick).normalize();
    }

    /** バンク角。右翼が下がる方向を正とする。 */
    public float getRoll() {
        return Attitude.bank(this.attitude);
    }

    public float getRoll(float partialTick) {
        return Attitude.bank(this.getAttitude(partialTick));
    }

    /**
     * 直前1tickの自機軸周りの旋回量（度）。レンダラーはこれで舵面を偏向させる。パイロットの生入力と違い同期
     * 状態から来るので、全クライアントで機能する。
     */
    public float getRollDelta() {
        return this.bodyRate(2);
    }

    public float getPitchDelta() {
        return this.bodyRate(0);
    }

    public float getYawDelta() {
        return this.bodyRate(1);
    }

    /** 前tickから今tickまでの回転の1軸成分。機体座標系で測る。 */
    private float bodyRate(int axis) {
        Quaternionf change = new Quaternionf(this.attitudeO).conjugate().mul(this.attitude).normalize();
        float sine = (float) Math.sqrt(Math.max(0.0, 1.0 - change.w * change.w));

        if (sine < 1.0E-5F) {
            return 0.0F;
        }

        float angle = 2.0F * (float) Math.acos(Mth.clamp(change.w, -1.0F, 1.0F));
        float component = switch (axis) {
            case 0 -> -change.x;
            case 1 -> -change.y;
            default -> change.z;
        };

        return (float) Math.toDegrees(angle * component / sine);
    }

    /** この機体が揚力系（推力偏向）を持つか。 */
    public boolean isVtolCapable() {
        return this.getStats().vtol().isPresent();
    }

    /** パイロットがノズル下げを要求しているか。 */
    public boolean isVtolSelected() {
        return this.entityData.get(DATA_VTOL);
    }

    /** ノズルの実際の振れ量（0〜1）。描画用に補間済み。 */
    public float getVtolProgress(float partialTick) {
        return Mth.lerp(partialTick, this.vtolProgressO, this.vtolProgress);
    }

    /** 同じ物を角度で。尾部方向からの度数で、計器が表示する値。 */
    public float getNozzleAngle() {
        return this.vtolProgress * this.getStats().vtol().map(AircraftDefinition.Vtol::maxAngle).orElse(0.0F);
    }

    /**
     * ノズルを反対側へ振る。
     *
     * <p>機体の転換速度を超えている場合、下げ方向は拒否する。500ノットで気流を横切るよう向けたエンジンは揚力系
     * ではなく事故だ。戻す方向は常に許可され、それが転換を可逆にしている。
     */
    public void toggleVtol() {
        if (this.level().isClientSide || !this.isVtolCapable()) {
            return;
        }

        AircraftDefinition.Vtol vtol = this.getStats().vtol().get();

        if (!this.isVtolSelected() && this.getVelocity().length() > vtol.conversionSpeed()) {
            return;
        }

        this.entityData.set(DATA_VTOL, !this.isVtolSelected());
    }

    /** この機体が兵装倉を持つか。扉のボーンを1枚でも名指ししていればそう。 */
    public boolean hasBay() {
        return this.getStats().model().hasBay();
    }

    /** 兵装倉の扉が開いているか。開く途中も含めて、乗員が選んでいる状態。 */
    public boolean isBayOpen() {
        return this.entityData.get(DATA_BAY_OPEN);
    }

    /**
     * 兵装倉を開閉する。
     *
     * <p><b>扉は無料ではない。</b> 開いている間、倉の中身は外から見える——つまりレーダーに映る。ステルス
     * 機が兵装を機内に積む理由がまさにそれで、扉を開けた瞬間にその利点は消える。だから開けっ放しにする
     * 選択肢はあるが、代償がある。{@link #radarCrossSection()} 参照。
     *
     * <p>倉を持たない機体では何も起きない。翼下に吊る機体にレバーだけあっても意味が無い。
     */
    public void toggleBay() {
        if (this.level().isClientSide || !this.hasBay()) {
            return;
        }

        this.entityData.set(DATA_BAY_OPEN, !this.isBayOpen());
    }

    /** 扉が行き先まで動き終えたか。 */
    public boolean isBaySettled() {
        return this.bayProgress == (this.isBayOpen() ? 1.0F : 0.0F);
    }

    /** 描画用の扉の開き量。0が閉、1が全開。 */
    public float getBayProgress(float partialTick) {
        return Mth.lerp(partialTick, this.bayProgressO, this.bayProgress);
    }

    /** 扉が開ききるまでの時間（tick）。モデル設定から。 */
    public int getBayCycleTicks() {
        return Math.max(this.getStats().model().bayCycleTicks(), 1);
    }

    /** この機体が後部ハッチを持つか。ランプか上扉のボーンを1枚でも名指ししていればそう。 */
    public boolean hasRamp() {
        return this.getStats().model().hasRamp();
    }

    /** 後部ハッチが開いているか。開く途中も含めて、乗員が選んでいる状態。 */
    public boolean isRampOpen() {
        return this.entityData.get(DATA_RAMP_OPEN);
    }

    /**
     * 後部ハッチを開閉する。
     *
     * <p>兵装倉と違って代償を課していない。開いたランプはレーダーに映る面積を変えないし、撃てる物も
     * 変えない——後部ハッチは兵装倉ではなく、その先にあるのは搭載物ではなく貨物室だ。速度の制限も
     * 置いていない。実物の輸送機は飛びながらこれを開ける。それがこの扉の用途そのものだからだ。
     *
     * <p>持たない機体では何も起きない。輸送機以外にレバーだけあっても意味が無い。
     */
    public void toggleRamp() {
        if (this.level().isClientSide) {
            return;
        }

        if (!this.hasRamp()) {
            CarrierDeck.toggleElevatorUnder(this);

            return;
        }

        this.entityData.set(DATA_RAMP_OPEN, !this.isRampOpen());
    }

    /** 原点から前輪まで（ブロック）。模型に脚のボーンが無い機体は戦闘機のおよその値。 */
    public double getNoseWheel() {
        float wheel = this.getStats().landingGear().noseWheel();

        return wheel == 0.0F ? 4.0 : wheel;
    }

    /** 操縦している側: 掴んでいるカタパルトを放す。 */
    public void releaseCatapult() {
        this.carrierDeck.release();
    }

    /** その灯火のスイッチが入っているか。 */
    public boolean isLightOn(int light) {
        return (this.entityData.get(DATA_LIGHTS) & light) != 0;
    }

    /** 灯火のスイッチを切り替える。{@code lights} は切り替えるビットの組。 */
    public void toggleLights(int lights) {
        if (this.level().isClientSide || lights == 0) {
            return;
        }

        this.entityData.set(DATA_LIGHTS, (byte) (this.entityData.get(DATA_LIGHTS) ^ lights));
    }

    /** ハッチが行き先まで動き終えたか。 */
    public boolean isRampSettled() {
        return this.rampProgress == (this.isRampOpen() ? 1.0F : 0.0F);
    }

    /** 描画用のハッチの開き量。0が閉、1が全開。 */
    public float getRampProgress(float partialTick) {
        return Mth.lerp(partialTick, this.rampProgressO, this.rampProgress);
    }

    /** ハッチが開ききるまでの時間（tick）。モデル設定から。 */
    public int getRampCycleTicks() {
        return Math.max(this.getStats().model().rampCycleTicks(), 1);
    }

    /** この機体が貨物室を持つか。持たない機体には何も積めない。 */
    public boolean hasHold() {
        return this.getStats().airframe().hold().isPresent();
    }

    /**
     * 貨物が今自由か。
     *
     * <p><b>後部ハッチが全開で、かつ接地している間だけ。</b> それ以外——扉が動いている、閉まっている、
     * 車輪が地面を離れている——では、貨物室にいる車両は機体に固定される。積み下ろしのキーを増やさなかった
     * のはこの1行のためで、手順は「ランプを下ろす・乗り入れる・閉じる・飛ぶ」に落ちる。ハッチを持たない
     * 輸送機（定義に {@code ramp} を書いていない機体）では、接地しているだけで自由になる。
     */
    public boolean isHoldOpen() {
        if (!this.onGround()) {
            return false;
        }

        return !this.hasRamp() || (this.isRampOpen() && this.isRampSettled());
    }

    /**
     * 貨物室の中の車両を機体に固定し、また解放する。サーバー限定——搭乗は片側が決めることだ。
     *
     * <p>積むのは「貨物室の内側にいる」ことだけを条件にする。運転手が乗っているかも、動いているかも問わ
     * ない。乗り入れて止めた車両がそこにあるなら、それは積み荷だ。
     */
    private void tickHold() {
        if (this.level().isClientSide || !this.hasHold()) {
            return;
        }

        AircraftDefinition.Hold hold = this.getStats().airframe().hold().get();

        if (this.isHoldOpen() || this.isWrecked()) {
            for (Entity aboard : List.copyOf(this.getPassengers())) {
                // 鎖で吊っている物は貨物室にいない。後部ハッチの開閉とは関係が無い。
                if (aboard instanceof VehicleEntityBase && (this.isWrecked() || aboard != this.getTowed())) {
                    aboard.stopRiding();
                }
            }

            return;
        }

        AABB around = this.getBoundingBox().inflate(Math.max(hold.size().x,
                Math.max(hold.size().y, hold.size().z)));

        for (Entity nearby : this.level().getEntities(this, around,
                found -> found instanceof VehicleEntityBase && !found.isPassenger())) {
            Vec3 inside = Attitude.toBody(this.attitude, nearby.position().subtract(this.position()));

            if (hold.contains(inside) && nearby.startRiding(this, true)) {
                ((VehicleEntityBase) nearby).setHoldOffset(inside);
            }
        }
    }

    /** 貨物室の床に置いたチェスト。 */
    public HoldChests getHoldChests() {
        return this.holdChests;
    }

    /** 貨物室を持つ機体だけが車両を積む。積める場所が無ければ何も積めない。 */
    @Override
    protected boolean canHold(VehicleEntityBase cargo) {
        return this.hasHold() && !this.isWrecked() && cargo != this;
    }

    /**
     * その物が貨物室の内側にいるか。積み荷の車両だけでなく、機内を歩いている乗客もここで真になる。
     *
     * <p>足元ではなく位置で問う。歩いている人も、跳ねた人も、床から離れた瞬間の人も、飛んでいる胴体の
     * 中にいる限りその機体と一緒に動く場所にいる。
     */
    @Override
    public boolean holdsInside(Entity rider) {
        Optional<AircraftDefinition.Hold> hold = this.getStats().airframe().hold();

        return hold.isPresent() && hold.get().contains(
                Attitude.toBody(this.attitude, rider.position().subtract(this.position())));
    }

    /** この機体が主翼ではなくローターで支えられているか。 */
    public boolean isRotorcraft() {
        return this.getStats().rotor().isPresent();
    }

    /**
     * 音のうえでの推進方式。ローターを持てば回転翼、それ以外は固定翼。
     *
     * <p>プロペラ機を分けていない。分けるなら録音がもう1本要るし、依頼は車両・ヘリ・機体の3つだった
     * ——C-130 と F-22 の違いは、戦車とヘリと機体の違いより小さい。分けたくなったら
     * {@code engine.prop} を足してここで返せばよく、解決順（{@code EngineSounds.engineSound}）は
     * 何も変わらない。
     */
    @Override
    public String engineClass() {
        return this.isRotorcraft() ? "rotor" : "jet";
    }

    /** ローターの回転数。0が停止、1が定格。ローターを持たない機体では0。 */
    public float getRotorSpeed() {
        return this.rotorSpeed;
    }

    /**
     * エンジン音が追従すべき値（0〜1）。
     *
     * <p>固定翼機ではスロットル。レバーと音は同じ物だ。ヘリのローターはコレクティブが何をしていようと一定回転で
     * 回り、パイロットが何か要求するずっと前から機体で最も大きい音源になっている——なのでヘリでは音はローターの
     * 回転上昇に追従し、パイロットが引いたときエンジンが受ける負荷分としてコレクティブを少し上乗せする。
     */
    public float getEngineNote() {
        // 乾いたタンクは音を止める。エンジンが止まった機体は、レバーがどこにあろうと無音で滑空する——
        // そしてこの値は燃料消費そのものでもあるので、空のタンクが燃料を消し続けることも無くなる。
        if (this.isOutOfFuel() || this.isEngineDead()) {
            return 0.0F;
        }

        if (!this.isRotorcraft()) {
            return this.getThrottle();
        }

        return this.rotorSpeed * Mth.lerp(this.getThrottle(), ROTOR_IDLE_NOTE, 1.0F);
    }

    @Override
    public VehicleChassis.Fuel fuelSetup() {
        return this.getStats().engine().fuel();
    }

    /**
     * 増槽から本体タンクへ移送する。パイロンに吊った増槽が航続距離を伸ばす仕組みの全部がこれだ。
     *
     * <p>燃やした直後に呼ばれ、空いた分だけを引く。だから外側が先に空になり、本体タンクは増槽が尽きるまで
     * 満タンのまま残る。{@code WeaponMounts.drawFuel} 参照。
     */
    @Override
    protected float drawExternalFuel(float wanted) {
        float drawn = this.weapons.drawFuel(wanted);

        // 引けば残量が変わり、残量は計器に出る。搭載構成の同期はここでしか起きないので、変わったことを
        // 伝えるのはこの場だ。
        if (drawn > 0.0F && this.weapons.consumeDirty()) {
            this.entityData.set(DATA_WEAPONS, this.weapons.syncTag());
        }

        return drawn;
    }

    /** 吊っている増槽に残っている燃料の合計。計器向け。 */
    public int getTankFuel() {
        return this.weapons.tankFuel();
    }

    /**
     * 吊っている増槽へ燃料を入れる。給油から。
     *
     * @return 実際に入った量。増槽を積んでいないか、全部満タンなら0
     */
    public int fillTanks(int units) {
        if (this.level().isClientSide) {
            return 0;
        }

        int filled = this.weapons.fillTanks(units);

        if (filled > 0) {
            this.entityData.set(DATA_WEAPONS, this.weapons.syncTag());
        }

        return filled;
    }

    /**
     * 吊っている増槽を全部切り離す。パイロットの操作から。
     *
     * <p>飛行中でも構わない。むしろそれが目的で、空になった増槽を抱えたまま戦闘に入る理由はどこにも無い。
     * 落とした物は返らない——それは投棄であって取り外しではない。持ち帰りたければ地上でレンチを使う。
     */
    public void jettisonTanks() {
        if (this.level().isClientSide) {
            return;
        }

        if (this.weapons.jettisonTanks() > 0) {
            this.entityData.set(DATA_WEAPONS, this.weapons.syncTag());
            this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                    SoundEvents.ITEM_FRAME_REMOVE_ITEM, SoundSource.NEUTRAL, 0.9F, 0.8F);
        }
    }

    /**
     * タンクが空なのでエンジンが止まっている。止まっているならレバーを引き戻し、真を返す。
     *
     * <p>推力を直接0にせずレバーを戻すのは、そこから先を既存のスプールが引き受けるからだ。推力は瞬時に
     * 消えるのではなく数秒かけて落ちていき、実機のフレームアウトもそう感じられる。バーナーは即座に落とす。
     * そちらは燃料を吹き込んで点火する装置であって、吹き込む物が無ければ何も残らない。
     *
     * <p><b>主翼と舵は生きている。</b> ここが切るのはエンジンだけだ。動圧が舵面を動かし、主翼は揚力を作り
     * 続けるので、燃料切れの機体は落ちるのではなく滑空する。降りる場所を選ぶのはパイロットの仕事として
     * 残る——それが「燃料切れ」を、事故ではなく判断の結果にしている。
     */
    private boolean flameout() {
        if (!this.isOutOfFuel() && !this.isEngineDead()) {
            // 傷んだエンジンはバーナーを点けられない。燃料を吹き込む先のノズルが生きていない。
            if (this.getEngineHealth() < ENGINE_DAMAGED && (this.reheatCommanded || this.reheat > 0.0F)) {
                this.reheatCommanded = false;
                this.gateHeld = 0;
                this.reheat = 0.0F;

                if (!this.level().isClientSide) {
                    this.entityData.set(DATA_AFTERBURNER, 0.0F);
                }
            }

            return false;
        }

        this.setThrottle(0.0F);
        this.reheatCommanded = false;
        this.gateHeld = 0;
        this.reheat = 0.0F;

        if (!this.level().isClientSide) {
            this.entityData.set(DATA_AFTERBURNER, 0.0F);
        }

        return true;
    }

    /** メインローターの現在角（度）。描画用に補間済み。 */
    public float getRotorAngle(float partialTick) {
        return Mth.lerp(partialTick, this.rotorAngleO, this.rotorAngle);
    }

    /** テールローターの同じ値。数倍速く回るので別々に数える。 */
    public float getTailRotorAngle(float partialTick) {
        return Mth.lerp(partialTick, this.tailAngleO, this.tailAngle);
    }

    public boolean isGearDown() {
        return this.entityData.get(DATA_GEAR_DOWN);
    }

    /**
     * 降着装置を上げ下げする。車輪で接地している間は拒否する——実機の重量感知スイッチの仕事だ——し、脚が
     * 引き込まない機体では常に拒否する。
     */
    public void toggleGear() {
        // 腹で寝ている機体の脚は、自分の重さの下では出ない。
        if (this.level().isClientSide || !this.getStats().landingGear().retractable()
                || (this.isGearDown() && this.onGround()) || this.isBellied()) {
            return;
        }

        this.entityData.set(DATA_GEAR_DOWN, !this.isGearDown());
    }

    /**
     * 降着装置が行き先まで動き終えたか。true の間は作動アニメーションを再生せず最終フレームで保持するので、
     * 既に接地している機体が改めて脚を出すように見えることはない。
     */
    public boolean isGearSettled() {
        return this.gearProgress == (this.isGearDown() ? 1.0F : 0.0F);
    }

    /** 描画用の降着装置作動量。0が完全格納、1が完全展開。 */
    public float getGearProgress(float partialTick) {
        return Mth.lerp(partialTick, this.gearProgressO, this.gearProgress);
    }

    public boolean isFlapsDown() {
        return this.entityData.get(DATA_FLAPS_DOWN);
    }

    public void toggleFlaps() {
        if (!this.level().isClientSide) {
            this.entityData.set(DATA_FLAPS_DOWN, !this.isFlapsDown());
        }
    }

    /** 描画用のフラップ作動量。0が格納、1が全下げ。 */
    public float getFlapsProgress(float partialTick) {
        return Mth.lerp(partialTick, this.flapsProgressO, this.flapsProgress);
    }

    /** 主翼が速度に合わせて動く機体か。 */
    public boolean hasSweepWing() {
        return this.getStats().wing().sweep().isPresent();
    }

    /**
     * 主翼の後退角（度）。ジオメトリが翼を置いた位置からの移動量で、モデルも計器もこれを読む。可変翼を
     * 持たない機体では0。
     */
    public float getWingSweep(float partialTick) {
        return this.getStats().wing().sweep()
                .map(sweep -> sweep.angle(Mth.lerp(partialTick, this.sweepProgressO, this.sweepProgress)))
                .orElse(0.0F);
    }

    public AircraftInput getInput() {
        return this.input;
    }

    public void setInput(AircraftInput input) {
        this.input = input;
    }

    /**
     * 地上員が作業できる程度に機体が静止しているか。
     *
     * <p>原則は「車輪が接地していること」。「まったく動いていない」を併記してあるのは、その判定が常に起きている
     * とは限らないからだ。脚に沈み込みつつある機体や、サーバーではなくパイロットのクライアントが移動を回して
     * いる機体は、明らかにエプロンに駐機していても1〜2tickの間「空中」と申告しうる。ステーションへの兵装搭載は
     * 1クリックであり、そのtickに当たったクリックは黙って何もしない——機体が兵装を拒否したのと区別が付かない。
     */
    public boolean isParked() {
        return this.onGround() || this.getVelocity().lengthSqr() < PARKED_SPEED;
    }

    /** 機体が全損するほど強く何かに当たったら true。 */
    public boolean isCrashing() {
        return this.crashing;
    }

    /** 主翼が気流に対して成す角（度）。 */
    public float getAngleOfAttack() {
        return this.angleOfAttack;
    }

    /** 主翼が飛ばなくなったら true。速度ではなく角度の問題。 */
    public boolean isStalled() {
        return !this.onGround() && !this.isHovering()
                && Math.abs(this.angleOfAttack) > this.getStats().wing().stallAngle();
    }

    /**
     * 揚力系が機体を十分に支えており、主翼の状態が問題にならないか。
     *
     * <p>「主翼が飛んでいない」ことに警告を出すはずの箇所から問われる。実際飛んでいないが、そのためのノズルだ。
     * ヘリは常に yes を返す。そもそも主翼が支えていたことなど無いからだ。
     */
    public boolean isHovering() {
        if (this.isRotorcraft()) {
            return true;
        }

        return this.getStats().vtol()
                .map(vtol -> this.vtolProgress * vtol.maxAngle() > HOVERING_ANGLE)
                .orElse(false);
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
        // 撃ち落とされた無人機に繋いだままにはしない。残骸は飛ばないので操縦桿は何もせず、操作者は燃えている
        // 機体の中で回線を握り続けることになる。ここで切れば RemoteLink が基地へ帰す——失うのは機体だけだ。
        if (!this.level().isClientSide && this.isWrecked() && this.getOperator() != null) {
            this.getOperator().stopRiding();
        }

        this.attitudeO = new Quaternionf(this.attitude);
        this.rideDeck();

        if (this.level().isClientSide) {
            this.smokeEngine();
            this.scrapeBelly();
        }

        this.tickGear();
        this.tickVtol();
        this.tickRotor();
        // ハッチの作動量が今 tick の分まで進んだ後に問う。固定と解放を決めるのは「全開かどうか」であり、
        // それは tickGear が進めた値だ。
        this.tickHold();
        this.tickLerp();
        this.tickWheels();

        if (this.isControlledByLocalInstance()) {
            // 操縦を受け取った最初の tick。飛行モデルが自分の速度とスロットルを積み始める前に、最後に届いた値を持つ。
            if (!this.flownHere) {
                this.flownHere = true;
                this.takeControl();
            }

            // 前 tick の申告はもう配り終えている。ここで捨てるのは、この tick の移動より前でなければ
            // ならないから——xOld は今 tick の直前に現在位置へ揃えられており、travelled() は移動が済むまで
            // 必ず0を返す。飛行モデルがその0を見る、という従来の約束をここが保つ。deniedByLateWorld 参照。
            this.deniedByLateWorld = Vec3.ZERO;

            // 遠隔操作中の無人機はここを通る。サーバーが飛ばしているので「操縦者不在」だが、舵は不在では
            // ない——操作者が毎tick送ってくる。DroneInputPayload 参照。
            if (!(this.getControllingPassenger() instanceof Player) && !this.isRemotelyFlown()) {
                if (!this.level().isClientSide && this.getPilot() != null && !this.isCargo()) {
                    // AI が飛ばしている機体は、この tick の舵をここで決める。人の舵がパケットで届くのと同じ位置
                    // ——飛ぶ前、撃つ前——であり、ここから下は人が飛ばしている時と同じ経路を通る
                    // （[[bots-are-a-pilot-object-on-the-vehicle]]）。操縦席に人が座れば上の条件で手を離す。
                    this.getPilot().tick();
                } else {
                    // 操縦者不在: 舵は中立へ戻り、スロットルは少しずつ下がって機体は止まる（空中なら降りていく）。
                    // 無人機だけは別で、繋ぎ直すまで最後のスロットルのまま飛ぶ。
                    this.input = AircraftInput.NONE;

                    if (!this.isUnmanned()) {
                        this.setThrottle(this.throttle - this.getStats().engine().throttleRate());
                    }
                }
            }

            // 残骸は飛ばさない。落ちて、落ちた場所に横たわる。
            Quaternionf attitudeBefore = new Quaternionf(this.attitude);

            this.contacts.clear();

            if (this.isWrecked()) {
                this.knock = Vec3.ZERO;
                this.knockShift = Vec3.ZERO;
                this.wreckTick();
            } else {
                this.flightTick();
                // ブロックに当たった回りは舵の回りの上に重ねる。重心のまわりに回すので原点も少し動く（knockShift）。
                this.spinFromKnock();
                // 壊れた瞬間の回転を残骸へ引き継ぐため、毎 tick の回り方を覚えておく（ワールド座標の角速度）。
                Vector3f turned = Attitude.rotationVector(
                        new Quaternionf(this.attitude).mul(new Quaternionf(attitudeBefore).conjugate()).normalize());
                this.turning = new Vec3(turned.x(), turned.y(), turned.z());
                this.lastSpin = this.turning.add(this.tipSpin);
                this.tipSpin = Vec3.ZERO;
            }

            // 空母のカタパルトと制動索は甲板に対する速度を決め直す。
            this.setDeltaMovement(this.carrierDeck.apply(this, this.getDeltaMovement()));

            Vec3 impactVelocity = this.getDeltaMovement();

            // 回転の当たり。移動は掃引されるが回転はされないので、ここで止めないと主翼や尾部は回っただけで地面へ
            // 入り、下の分岐がそれを外へ出すか床として見逃していた。turnedIntoTerrain 参照。
            if (!this.isWrecked() && !(this.lateWorld > 0 && this.lateHere(impactVelocity))) {
                this.turnedIntoTerrain(attitudeBefore, impactVelocity);
                // 当たった尾や翼端が機体を跳ね返したなら速度が変わっている。
                impactVelocity = this.getDeltaMovement();
            } else if (this.isWrecked()) {
                // 残骸の転がりも箱で受け止める。転がった翼が地面に入ったら、そこで弾かれて反対へ回る。
                this.wreckTurnedIntoTerrain(attitudeBefore);
                impactVelocity = this.getDeltaMovement();
            }

            // 機体の周りに後から現れた地面は、機体が突っ込んだ地面ではない。
            //
            // チャンクは飛行経路に沿って要求され別スレッドで生成されるが、数百ノットでは要求が競争に負けうる。
            // 機体はまだ確定していない空間を横切り、次の瞬間、元々そこにあるはずだった斜面が機体を内包した形で
            // 生成される。通常の衝突として扱えばそれは墜落であり、パイロットは見たことも避けようも無い地形に
            // 破壊される。
            //
            // よって、既に世界の内側にいる機体はそこへ突っ込むのではなく外へ飛び出す。他は何も変わらない。外側
            // から出会った斜面は従来通り表面で機体を止める。move() のスイープ判定はすり抜けられないからだ。ここで
            // 何かの内側にいられる唯一の道は、それが後から現れたことだ。
            //
            // ただし残骸は除く。この違いが重要だ。機体を斜面から押し出すのは自身の対気速度だが、残骸のそれは
            // ゆっくりした降下だけ。それで世界を押し進み、止める物も無い状態で——この分岐は何とも衝突しない——
            // 斜面に降りた全損機は地面を沈み続けてしまう。斜面に埋まった残骸はそこで止まる方がよく、それが残骸の
            // あるべき姿だ。
            //
            // 外へ、決して奥へは進めない。この分岐は何とも衝突しないので、与えられた距離は機体が岩盤を貫いて進む
            // 距離になる。横と上へならそれは脱出だが、地面でできた世界では下へはただ深くなるだけだ。降下率を
            // 持たせたままにすると、低い位置で何かの内側に入った機体は毎tick少しずつ床の下へ送り込まれ、止める
            // 物には決して行き当たらない。水平に保てば対気速度で脱出する。元々それが脱出させるはずの物だ。

            // 到着が間に合わなかった地面は、パイロットが避けられた地面ではない。上の分岐が拾うのは機体を既に
            // 内包している地形だけで、ここが数える機体はまだその手前にいる——この tick に横切る空間を、この側は
            // まだ持っていない。危ないのは数えている瞬間ではなく数え終えた後、地面が実際に届く数tick後なので、
            // 猶予は旗ではなく時計として持つ。beyondTheWorld 参照。
            this.ageLateChunks();

            if (!this.isWrecked() && this.beyondTheWorld(impactVelocity)) {
                this.lateWorld = LATE_WORLD_GRACE;
            } else if (this.lateWorld > 0) {
                this.lateWorld--;
            }

            // 猶予が開いていても、当たる場所が欠けていなかった chunk なら猶予は無い。
            boolean late = this.lateWorld > 0 && this.lateHere(impactVelocity);

            if (!this.isWrecked() && this.insideTerrain()) {
                // 後から来た地面でないなら、機体が自分で入ったということだ。箱は移動では掃引されるが、回転では
                // 掃引されない——低空でロールした主翼、斜面の上で機首を下げた尾部は、回っただけで地形の中へ入る。
                // それを「後から現れた地面」として外へ出していた頃は、主翼で丘をすり抜けても何も起きなかった。
                // 遅れた地面の窓の外で、着陸できる速さを超えて入ったなら墜落。遅い物（ホバリング中のヘリの尾部）は
                // 今まで通り外へ出す。
                if (!late
                        && impactVelocity.length() > Math.max(this.getCrashSpeed(), this.getLandingSpeed())) {
                    this.crashing = true;
                }

                this.setPos(this.getX() + impactVelocity.x,
                        this.getY() + Math.max(impactVelocity.y, 0.0),
                        this.getZ() + impactVelocity.z);
            } else {
                this.move(MoverType.SELF, impactVelocity.add(this.knockShift));

                // 残骸が斜面に当たっても、それは残骸が斜面に当たっただけ。全損させる機体はもう残っておらず、
                // どれだけ強く当たったかを判定する必要も無い。
                if (!this.isWrecked()) {
                    if (late) {
                        this.flyOnThroughLateWorld(impactVelocity);
                    } else {
                        this.detectCrash(impactVelocity);
                    }
                } else {
                    this.wreckOverTerrain(impactVelocity);
                }
            }

            if (!this.level().isClientSide) {
                // ここで飛ばしているのでこの側が知っている。移動後に測る。機体が実際に進んだ距離こそ他が
                // 描くべき物であり、斜面は飛行モデルの要求と世界の承認の間でそれをかなり削りうるからだ。
                this.recordTurnRate();
                this.publishVelocity();
            }
        } else {
            this.flownHere = false;
            // 当たりの回りは物理を回している側の物。手放したら捨てる——取り戻した時に古い回りで回り出さない。
            this.knock = Vec3.ZERO;
            this.knockShift = Vec3.ZERO;

            // この側が実際に見た移動量であって、パイロットの申告速度では意図的にない。航空機は速度更新の対象
            // に登録されているので、これが変わるたびサーバーは motion パケットをブロードキャストする——そして
            // パイロット自身のクライアントもその宛先に含まれる。ここに本当の速度を入れると毎tickパイロットへ
            // パケットが飛び、そのクライアントは自分の飛行モデルが今算出した速度の上からそれを適用して、毎tick
            // 1tick分の旋回を捨ててしまう。この側から見える差分のままにしておけばサーバーでは常に0で、何も
            // ブロードキャストされない。
            //
            // 過G判定にも同じ値を渡すので、サーバーではその0となり、有人機では何もしない。従来からそうであり、
            // 有効化するのは修理ではなく別種の変更だ。Su-25 の現在の数値では、きつい旋回で約12G に達する一方
            // 限界は6.5G で、0.5秒足らずで機体が壊れてしまう。効かせる前に限界値と損傷量を揃えて再調整したい。
            Vec3 travelled = this.travelled();
            this.setDeltaMovement(travelled);
            this.throttle = this.entityData.get(DATA_THROTTLE);
            // この側では一切算出しない。保持すべきゲートもラッチも無いので、バーナーの状態は操縦側が最後に
            // 申告した通りになる。
            this.reheat = this.entityData.get(DATA_AFTERBURNER);
            // ここでエンジンをスプールさせる物は無いが、この側はいつ機体を引き渡されるか分からない——パイロット
            // の降機や、クライアントの操縦引き継ぎ——ので、既に飛行中の機体で冷えたエンジンから始めると空から
            // 落としてしまう。
            this.thrustLevel = this.throttle;

            Quaternionf reported = this.entityData.get(DATA_ATTITUDE);

            if (this.level().isClientSide) {
                // 描画されるので、届く姿勢の間も機体を回し続ける価値がある。止めておいて跳ばせるよりよい。
                // AircraftInterpolation 参照。
                Vector3f rate = this.entityData.get(DATA_BODY_RATE);

                // 姿勢より前に行う。補正を、補正自体から逆算するのではなく機体の現在の挙動を知った上で
                // 取り込めるようにするため。
                this.interpolation.receiveBodyRate(rate.x(), rate.y(), rate.z());

                if (this.interpolation.isNewAttitude(reported)) {
                    this.interpolation.receiveAttitude(reported);
                }
                this.interpolation.advanceAttitude(this.attitude);
                this.setYRot(Attitude.heading(this.attitude));
                this.setXRot(Attitude.elevation(this.attitude));
            } else {
                // サーバーは何も描かないし、この値が正であるのはここだけだ。ここで外挿しても、推測を
                // ブロードキャスト内容へ差し戻すだけになる。
                this.attitude = new Quaternionf(reported);
            }

            if (!this.level().isClientSide) {
                this.checkStructuralLoad(travelled);
                // クライアントが飛ばしているので、出て行くのはそのクライアントの申告値。角速度はここでは
                // なく各更新の到着時に記録する。reportAttitude 参照。
                this.publishVelocity();
            }
        }

        // 可変翼は他の tick* と違い、移動の「後」で動かす。目標後退角を決めるのは対気速度だが、操縦側での
        // それは travelled() ——位置と旧位置の差——であり、tick は旧位置を現在位置へ揃えた直後に始まる。
        // 移動前に測れば実速度にかかわらず必ず0で、翼は全開前進に貼り付いたまま二度と動かない。サーバーと
        // 非操縦クライアントは申告値を読むので順序を問わないが、測る側に全側を合わせる。recordTurnRate が
        // 移動後に測るのと同じ理由。
        this.tickSweep();

        // 海に降りた機体は、そこで飛ぶことをやめる。ditching 参照。
        if (!this.level().isClientSide && !this.isWrecked() && this.ditching()) {
            this.crashing = true;
        }

        if (this.crashing) {
            this.crash();
        }

        // 操縦側のクライアントの報告には期限を付ける。CRASH_REPORT_TICKS 参照。
        if (this.crashing && this.level().isClientSide && !this.isWrecked()) {
            if (++this.crashReportAge > CRASH_REPORT_TICKS) {
                this.crashing = false;
                this.crashReportAge = 0;
            }
        } else {
            this.crashReportAge = 0;
        }

        this.settleDeck();
        this.tickParts();

        if (this.level().isClientSide) {
            this.spawnFlightEffects();
        } else if (!this.isWrecked()) {
            // 焼け落ちた機体には引くトリガーも、走査するレーダーも、放出するディスペンサーも無い。
            this.tickWeapons();
            this.getSensors().tick();
            this.dispenser.tick(this.input.flare(), this.input.chaff());
        }

        // 直下のチャンクを開いたまま保持する。全員の描画距離の外へ飛んだだけで機体が存在しなくなることを
        // 防ぐ。
        this.heldChunks = AircraftChunkLoader.update(this, this.heldChunks);

        this.checkInsideBlocks();
    }

    /**
     * トリガーが選択している物を発射し、残数をクライアントへ伝える。サーバー限定。飛行モデルは操縦側が回すが、
     * 弾はサーバーの管轄であり、クライアントが弾を生み出したり命中を主張したりはできない。
     */
    private void tickWeapons() {
        this.tickDesignation();

        // 照準が先、発砲が後。砲座は自分では撃たず、パイロンの側が「その砲座は今どこを向いていて、引き金は
        // 引かれているか」を訊きに来る——だから向きはその問いより前に、この tick の物になっていないといけ
        // ない。GunStations 参照。
        this.stations.tick();
        this.weapons.tick(this.input.fire(), this.input.lock());

        if (this.weapons.consumeDirty()) {
            this.entityData.set(DATA_WEAPONS, this.weapons.syncTag());
        }

        if (this.stations.consumeDirty()) {
            this.entityData.set(DATA_STATIONS, this.stations.save());
        }
    }

    /**
     * 搭載兵装の選択を {@code step} 個ぶん送る。パイロットの入力パケットから呼ばれるのでサーバー側。
     *
     * @param step 進める数。負なら逆へ。マウスホイールが向きを持つため
     */
    public void cycleWeapon(int step) {
        if (this.level().isClientSide) {
            return;
        }

        // 砲座を持っているパイロットにとって、このキーが巡るのはパイロンの兵装と砲座の両方だ。砲座を
        // 持たない機体では選ぶ物が変わらないので、キーは従来通りパイロンだけを進める。
        if (this.stations.cycle(step)) {
            this.entityData.set(DATA_STATIONS, this.stations.save());

            return;
        }

        this.weapons.selectStep(step);
    }

    /**
     * 機体が世界の手前ではなく内側にいるか。
     *
     * <p>移動のたびに問い、true になるのは地面が後から来た場合だけ。斜面へ飛び込んだ機体はその表面で止まるので、
     * <em>内側</em>にいるということは地面が後から現れたということだ。接地中は問わない。地面に立っている機体は
     * 立っているだけで、車輪がブロックの縁に載っているのは緊急事態ではない。
     *
     * <p>ただし滑走路の上にいる方法は接地だけではなく、そのために床の線がある。進入の最後の数フィートは機首上げ
     * で飛び、機体は降着装置の高さより長い。フレアは尾部を車輪より半ブロック以上下げ、バンクは翼端に同じことを
     * するが、その間ずっと車輪は空中にある。全ブロックを一律に測ると、機体はこれから着陸する滑走路の<em>内側</em>
     * にいることになり、この分岐が機体を世界の外へ——進行方向が下だったので下へ——飛ばし、そのまま床を抜けて
     * 落ち続ける。よって車輪より高くない地面は世界ではなく床とする。{@link #floorLine} であり、{@link #move} が
     * 既に擦り抜けている線と同じ物だ。
     */
    private boolean insideTerrain() {
        return !this.onGround() && !this.hasRoomHere(EMBEDDED_MARGIN, this.floorLine());
    }

    /**
     * この tick の回転が機体の箱を地面へ入れたなら、地面が回転を止める。
     *
     * <p>箱は移動では掃引されるが回転では掃引されない。低空のクルビットで振り下ろした尾部、ハイG旋回で
     * 地面を掃いた翼端は、回っただけで地形の中へ入る。{@link #insideTerrain} は床の線（車輪の高さ）より下を
     * 数えないので、脚を上げた機体の尾部が滑走路へ入っても何も起きず、それより上なら遅い物は外へ出すだけ
     * だった——どちらも地面をすり抜ける。
     *
     * <p>だからここは床の線を使わず、全部のブロックで問う。床を数えるのを避けていた理由は、埋まった機体を
     * 速度方向へ<em>動かして</em>出す分岐が機体を床の下へ送り込むことだった（[[aircraft-flies-out-of-terrain-uncollided]]）。
     * ここは機体を動かさず、回転を戻すだけなので、その罠に落ちない。回転の前は空いていて回転の後に埋まった
     * 時だけ働くので、既に何かに接している機体（滑走路に尾を擦っている着陸）を新たに捕まえることもない。
     *
     * <p>戻した上で角速度を捨てる——地面に当たった尾部はそれ以上回らない。当たった部位の速さ（回転の弧の
     * 長さ＋地面へ向かう速さ）が墜落速度を超えていれば墜落。尾部を軽く擦っただけなら機首が
     * それ以上上がらないだけで済む。
     */
    private void turnedIntoTerrain(Quaternionf before, Vec3 velocity) {
        if (this.onGround()) {
            return;
        }

        TurnedIn hit = this.undoTurnIntoTerrain(before);

        if (hit == null) {
            return;
        }

        this.pitchVelocity = 0.0F;
        this.rollVelocity = 0.0F;
        this.yawVelocity = 0.0F;

        if (hit.found().isEmpty()) {
            // 箱が自分の中心のまわりに回っただけで入った（中心は動いていない）。当たった点が分からないので従来どおり、
            // 回転の弧と地面へ向かう速さで測って止めるだけ。
            this.knock = Vec3.ZERO;

            if (hit.arc() + Math.max(-velocity.y, 0.0) > this.getCrashSpeed()) {
                this.crashing = true;
            }

            return;
        }

        // 当たった所で剛体の衝撃を解く。地面へ向かう速さ（回転の弧＋機体の沈下）で墜落を測り、生き残れば
        // 尾や翼端が地面に弾かれた分だけ機体が跳ね、反対へ回る。機体の速さを丸ごと数えないのは以前と同じ理由
        // ——フレアで尾を擦っただけで全損させない。地面に沿った速さは KNOCK_SCRAPE の割合でしか数えない。
        BodyContact.Response response = BodyContact.resolve(BodyContact.Body.of(hit.placed()), hit.found(),
                velocity, this.turning, KNOCK_RESTITUTION, KNOCK_FRICTION, KNOCK_SCRAPE);

        if (response.severity() > this.getCrashSpeed()) {
            this.crashing = true;

            return;
        }

        this.setDeltaMovement(response.linear());
        // 舵の回りは上で0にしたので、当たった後の回り全部を当たりの回りとして持つ。
        this.knock = limitKnock(response.angular());
    }

    /**
     * 回転で地面へ入った箱の答え。{@code placed} は戻した姿勢の箱全部、{@code found} は当たった所、
     * {@code arc} は回った角×機体の半分の差し渡し（当たった点が分からない時の代わりの速さ）。
     */
    private record TurnedIn(List<Hitbox> placed, List<BodyContact.Contact> found, double arc) {
    }

    /**
     * この tick の回転だけが箱をブロックへ入れたなら、姿勢を回転の前へ戻し、どの箱がどこへ当たったかを返す。
     * 入っていない、または回転の前から入っていたなら姿勢はそのままで null。
     *
     * <p>生きている機体（{@link #turnedIntoTerrain}）も残骸（{@link #wreckTurnedIntoTerrain}）もここを通る。
     * 当たった所は、戻した姿勢の箱を、回転で箱の中心が動いた分だけブロックへ掃引して取る。
     */
    private TurnedIn undoTurnIntoTerrain(Quaternionf before) {
        float dot = Math.min(Math.abs(before.dot(this.attitude)), 1.0F);
        double swing = 2.0 * Math.acos(dot);

        if (swing < 1.0E-4) {
            return null;
        }

        AABB spread = this.placedBounds();

        if (spread == null) {
            return null;
        }

        double reach = Math.max(spread.getXsize(), Math.max(spread.getYsize(), spread.getZsize())) * 0.5;

        // 箱を囲む直方体にブロックが1つも無ければ、どの箱も何にも入っていない。空を飛んでいる間の大半はこの
        // 1回の問い合わせで終わる。囲む直方体は前回の配置なので、その後に回った分だけ広げて問う。
        if (WorldShape.noCollision(this.level(), this, spread.inflate(swing * reach + EMBEDDED_MARGIN))) {
            return null;
        }

        if (this.hasRoomHere(EMBEDDED_MARGIN)) {
            return null;
        }

        Quaternionf turned = new Quaternionf(this.attitude);
        List<VehicleShape.Box> shape = this.getShape().boxes();
        List<Vec3> turnedCentres = new ArrayList<>(shape.size());

        for (VehicleShape.Box box : shape) {
            turnedCentres.add(this.hitbox(box).centre());
        }

        this.setAttitude(before);

        // 回転の前から埋まっていたなら、入ったのは回転のせいではない。姿勢は回したまま、従来の分岐に任せる。
        if (!this.hasRoomHere(EMBEDDED_MARGIN)) {
            this.setAttitude(turned);

            return null;
        }

        // この tick に重心のまわりへ回した分も姿勢ごと戻した。原点を動かす分も無かったことにする。
        this.knockShift = Vec3.ZERO;

        List<Hitbox> placed = new ArrayList<>(shape.size());
        List<BodyContact.Contact> found = new ArrayList<>();

        for (int i = 0; i < shape.size(); i++) {
            Hitbox box = this.hitbox(shape.get(i));
            placed.add(box);
            Vec3 step = turnedCentres.get(i).subtract(box.centre());

            if (step.lengthSqr() < 1.0E-10) {
                continue;
            }

            Vec3 got = Hitboxes.throughBlocks(this, box, step);

            if (got.equals(step)) {
                continue;
            }

            List<AABB> blocks = Hitboxes.blocksAround(this, box.reach().expandTowards(step).inflate(0.5));
            BodyContact.collect(box.move(got), step, got, got, blocks, found);
        }

        return new TurnedIn(placed, found, swing * reach);
    }

    /** 今の姿勢と位置の箱全部。 */
    private List<Hitbox> placedBoxes() {
        List<VehicleShape.Box> shape = this.getShape().boxes();
        List<Hitbox> boxes = new ArrayList<>(shape.size());

        for (VehicleShape.Box box : shape) {
            boxes.add(this.hitbox(box));
        }

        return boxes;
    }

    /**
     * 角速度 {@code spin}（ワールド、ラジアン/tick）の1tick分を、重心のまわりに姿勢へ足す。原点が動く量を返す
     * ——それはこの tick の移動に足す物で、速度には入れない（入れれば回り終わった後も機体が流れ続ける）。
     * 箱の無い機体は原点のまわりに回す。
     */
    private Vec3 turnAboutCentre(Vec3 spin) {
        double rate = spin.length();

        if (rate < 1.0E-6) {
            return Vec3.ZERO;
        }

        List<Hitbox> boxes = this.placedBoxes();
        Vec3 arm = boxes.isEmpty() ? Vec3.ZERO : this.position().subtract(BodyContact.centre(boxes));
        Vec3 axis = spin.scale(1.0 / rate);
        Quaternionf delta = new Quaternionf().rotateAxis((float) rate, (float) axis.x, (float) axis.y,
                (float) axis.z);

        this.setAttitude(new Quaternionf(delta).mul(this.attitude));

        Vector3f swung = delta.transform(new Vector3f((float) arm.x, (float) arm.y, (float) arm.z));

        return new Vec3(swung.x(), swung.y(), swung.z()).subtract(arm);
    }

    /**
     * ブロックに当たった回り（{@link #knock}）をこの tick の姿勢へ足す。
     *
     * <p>舵の回り（飛行モデル）は機体の原点のまわりに回すが、当たりの回りは重心のまわりに回す——物が
     * 当たって回るなら、回る中心は重心だから。原点の動く量（{@link #knockShift}）はこの tick の移動に足す。
     */
    private void spinFromKnock() {
        this.knockShift = Vec3.ZERO;

        if (this.knock.length() < KNOCK_REST) {
            this.knock = Vec3.ZERO;

            return;
        }

        this.knockShift = this.turnAboutCentre(this.knock);
        this.knock = this.knock.scale(this.onGround() || this.onWheels() ? KNOCK_GROUND_KEEP : KNOCK_AIR_KEEP);
    }

    private static Vec3 limitKnock(Vec3 spin) {
        double rate = spin.length();

        return rate > KNOCK_MAX ? spin.scale(KNOCK_MAX / rate) : spin;
    }

    /**
     * 箱がブロックに当たった後の機体の答え。当たった所（{@link #contacts}）で剛体の衝撃を解き、機体の速度と
     * 回りを書き換える。
     *
     * <p>以前は止まった軸の速度を0にするだけだった——低速で崖へ寄せた機体はそこで貼り付き、主翼の先が柱に
     * 当たっても機体は向きを変えなかった。今は当たった点と重心の位置関係で回る。翼端なら機体はその翼の側へ
     * 振られ、機首の真正面なら回らずに跳ね返り、腹を擦れば擦った向きへ機首が振れる。
     *
     * @param velocity 当たる前の速度
     * @param limit    これを超える強さで当たったら墜落
     * @return 墜落と判定したか
     */
    private boolean knockBack(Vec3 velocity, double limit) {
        BodyContact.Response response = BodyContact.resolve(BodyContact.Body.of(this.placedBoxes()), this.contacts, velocity,
                this.turning, KNOCK_RESTITUTION, KNOCK_FRICTION, KNOCK_SCRAPE);

        if (response.severity() > limit) {
            this.crashing = true;

            return true;
        }

        // 素の直方体（車輪の位置）が止めた軸はバニラが0にしたままにする。そちらは脚が床に立っている答えだ。
        Vec3 v = response.linear();
        Vec3 now = this.getDeltaMovement();
        this.setDeltaMovement(
                (this.bareStops & 1) != 0 ? now.x : v.x,
                (this.bareStops & 2) != 0 ? now.y : v.y,
                (this.bareStops & 4) != 0 ? now.z : v.z);
        this.knock = limitKnock(this.knock.add(response.angular().subtract(this.turning)));

        return false;
    }

    /**
     * この tick に機体が横切る空間のどこかを、この側がまだ持っていないか。
     *
     * <p>持っていない chunk は空気として読まれる。{@code PilotChunkGateMixin} が意図してそう決めており、機体は
     * 実際そこを飛べる。問題はその後だ。追い抜かれた chunk が数tick 遅れて届くと、そこにあるはずだった斜面が
     * 一度に現れる。既に機体を内包していれば {@link #insideTerrain} が外へ出すが、機体がまだ手前にいれば、
     * 次に来るのは<em>表面への</em>正面衝突だ。{@link #detectCrash} はそれを読み違えない——本当に何かへ突っ込んで
     * いる——が、パイロットは何にも突っ込んでいない。突っ込む相手は、避けようと思った瞬間には存在すらしていな
     * かった。
     *
     * <p>だからここが問うのは「墜落したか」ではなく「この側は、機体を止めた地面を、止まる前から持っていたか」。
     * 側ごとに答えが違う問いであり、そこが要点だ。パイロットのクライアントで走ればクライアントに届いている
     * chunk を問うので、答えは<em>パイロットに見えていたか</em>と正確に一致する。見えていない地面に殺されない、
     * というのがこの猶予の全部だ。サーバーが飛ばす無人機では、サーバーがロードしている chunk を問う。
     *
     * <p>問い合わせはどちらの側でもロードを起こさない。{@code ChunkSource.getChunkNow} は読める chunk か
     * null しか返さず、無ければ生成もロードも待ちもしない。ここで生成を起こせばそれは tick スレッド上の
     * ワールド生成——{@code AircraftChunkLoader} が回廊をわざわざ非同期にしてまで避けている、まさにその
     * 代償——になる。
     *
     * @param step この tick の移動量
     */
    private boolean beyondTheWorld(Vec3 step) {
        ChunkSource chunks = this.level().getChunkSource();

        // 欠けていた chunk は全部覚える（lateChunks）。最初の1つで返さないのは、猶予を与えてよい場所の一覧が
        // 要るからだ。
        boolean missing = this.noteMissing(chunks, this.getX(), this.getZ());

        // 機体の真ん中だけでなく、箱が広がっている範囲も。翼幅50ブロックの機体は翼端で隣の chunk を跨いでおり、
        // そこへ遅れて届いた斜面に翼が埋まっても、真ん中の線だけを見ていれば「後から来た地面」だと分からない
        // ——それは insideTerrain で墜落として読まれる。
        AABB spread = this.placedBounds();

        if (spread != null) {
            AABB area = spread.expandTowards(step.x, 0.0, step.z);

            for (int x = SectionPos.blockToSectionCoord(Mth.floor(area.minX));
                    x <= SectionPos.blockToSectionCoord(Mth.floor(area.maxX)); x++) {
                for (int z = SectionPos.blockToSectionCoord(Mth.floor(area.minZ));
                        z <= SectionPos.blockToSectionCoord(Mth.floor(area.maxZ)); z++) {
                    if (chunks.getChunkNow(x, z) == null) {
                        this.lateChunks.put(ChunkPos.asLong(x, z), LATE_WORLD_GRACE);
                        missing = true;
                    }
                }
            }
        }

        double flat = Math.sqrt(step.x * step.x + step.z * step.z);
        double reach = flat * CHUNK_LOOK_AHEAD;

        if (reach < CHUNK_SAMPLE) {
            return missing;
        }

        // 半 chunk ずつ辿る。1tick に十数ブロック進む機体では、端点だけ見ると経路の途中の chunk を丸ごと
        // 飛び越える。点の列を作らず2つの数値として歩くのは {@code AircraftChunkLoader.ahead} と同じ理由だ。
        double stepX = step.x / flat * CHUNK_SAMPLE;
        double stepZ = step.z / flat * CHUNK_SAMPLE;
        double x = this.getX();
        double z = this.getZ();

        for (double walked = 0.0; walked < reach; walked += CHUNK_SAMPLE) {
            x += stepX;
            z += stepZ;

            missing |= this.noteMissing(chunks, x, z);
        }

        return missing;
    }

    /** その座標の chunk をこの側が持っていなければ、猶予の一覧に載せて true。 */
    private boolean noteMissing(ChunkSource chunks, double x, double z) {
        if (hasChunkAt(chunks, x, z)) {
            return false;
        }

        this.lateChunks.put(ChunkPos.asLong(SectionPos.blockToSectionCoord(Mth.floor(x)),
                SectionPos.blockToSectionCoord(Mth.floor(z))), LATE_WORLD_GRACE);

        return true;
    }

    /** 猶予の一覧の時計を1tick進め、切れた chunk を外す。 */
    private void ageLateChunks() {
        if (this.lateChunks.isEmpty()) {
            return;
        }

        var entries = this.lateChunks.long2IntEntrySet().fastIterator();

        while (entries.hasNext()) {
            var entry = entries.next();

            if (entry.getIntValue() <= 1) {
                entries.remove();
            } else {
                entry.setValue(entry.getIntValue() - 1);
            }
        }
    }

    /**
     * この tick に機体の箱が触れうる範囲に、最近まで欠けていた chunk が掛かっているか。
     *
     * <p>掛かっていなければ、そこの地面はずっと前からこの側にあった——パイロットに見えていた——ので、
     * 当たれば本物の墜落だ。範囲は箱を囲む直方体をこの tick の移動ぶん伸ばした物。
     */
    private boolean lateHere(Vec3 step) {
        if (this.lateChunks.isEmpty()) {
            return false;
        }

        AABB spread = this.placedBounds();
        AABB area = spread == null
                ? this.getBoundingBox().expandTowards(step)
                : spread.expandTowards(step);

        for (int x = SectionPos.blockToSectionCoord(Mth.floor(area.minX));
                x <= SectionPos.blockToSectionCoord(Mth.floor(area.maxX)); x++) {
            for (int z = SectionPos.blockToSectionCoord(Mth.floor(area.minZ));
                    z <= SectionPos.blockToSectionCoord(Mth.floor(area.maxZ)); z++) {
                if (this.lateChunks.containsKey(ChunkPos.asLong(x, z))) {
                    return true;
                }
            }
        }

        return false;
    }

    /**
     * その座標の chunk をこの側が<em>今</em>持っているか。持っていなければ false。ロードは決して起こさない。
     *
     * <p>{@code hasChunk} ではなく {@code getChunkNow}。前者はチケット水準しか見ないので、先読みチケットが
     * 置かれた瞬間に「ある」と答え、その答えを信じて進んだ {@code move()} が生成の終わりを待つことになる。
     * 後者は読める chunk か null しか返さない。{@code VehicleProjectile.groundUnder} と同じ問い方。
     */
    private static boolean hasChunkAt(ChunkSource chunks, double x, double z) {
        return chunks.getChunkNow(SectionPos.blockToSectionCoord(Mth.floor(x)),
                SectionPos.blockToSectionCoord(Mth.floor(z))) != null;
    }

    /** その範囲に掛かる chunk を、この側が今全部持っているか。ロードは決して起こさない。{@link #hasChunkAt} と同じ問い方。 */
    private boolean holdsChunks(AABB area) {
        ChunkSource chunks = this.level().getChunkSource();
        int minX = SectionPos.blockToSectionCoord(Mth.floor(area.minX));
        int maxX = SectionPos.blockToSectionCoord(Mth.floor(area.maxX));
        int minZ = SectionPos.blockToSectionCoord(Mth.floor(area.minZ));
        int maxZ = SectionPos.blockToSectionCoord(Mth.floor(area.maxZ));

        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (chunks.getChunkNow(x, z) == null) {
                    return false;
                }
            }
        }

        return true;
    }

    /**
     * 遅れて届いた地面に止められた機体を、止められなかったことにして飛ばし続ける。
     *
     * <p>{@link #detectCrash} の代わりに走るので機体は全損しない。それだけでは足りない。{@code move} は阻まれた
     * 軸を既に0にしており、放置すれば機体は無傷のまま速度を失って——数百ノットから1tick で——空から落ちる。
     * パイロットから見ればそれは墜落しなかっただけで、やはり見えない物に殺されている。だから衝突が奪った物を
     * 返す。衝突自体が無かったことになるので、衝突フラグも降ろす。この後それを読む物——過G判定も着陸判定も——
     * にとって、何も当たっていないのが正しい。
     *
     * <p>機体は今も動けない場合がある。届いた斜面の面に押し付けられていれば {@code move} は次の tick も阻む。
     * だがそれは行き止まりではない。速度を保った機体は面に沿って滑るし、めり込んでいれば {@link #insideTerrain}
     * が外へ出す。猶予が切れる頃には地形は数秒前から見えているので、そこから先の衝突は正真正銘の墜落だ。
     *
     * <p><b>位置は返さない。</b>返すのは速度だけだ。{@code move} が拒んだ距離を戻せば機体は面の向こうへ出る
     * ——それは、この猶予が開いている間ずっと有効な、地形をすり抜ける飛び方になる。猶予は旗ではなく2秒の時計
     * で、しかも未踏の地面へ全速で入った機体では毎tick張り直される（{@link #beyondTheWorld}）ので、「たまに
     * 数tick」ではなく「その飛行の間ずっと」開きうる。そのうえ次の tick には {@link #insideTerrain} が機体を
     * 山の奥へ1tick分ずつ押し込む係になる。速度を返すだけなら機体は面に沿って滑り、そこから先は世界が決める。
     */
    private void flyOnThroughLateWorld(Vec3 impactVelocity) {
        if (!this.horizontalCollision && !this.verticalCollision) {
            return;
        }

        // 進めなかったこと自体は残る。残さないのは「進めなかった＝この機体は止まっている」という読み方の方だ。
        // 速度を訊く物にはここから答える。deniedByLateWorld 参照。
        this.deniedByLateWorld = impactVelocity;
        this.setDeltaMovement(impactVelocity);
        this.horizontalCollision = false;
        this.verticalCollision = false;
    }

    /** 甲板の縁にぶつかって、これより多く水平速度を失えば墜落（ブロック/tick）。タキシングは下回る。 */
    private static final double LEDGE_WALL_SPEED = 0.5;

    /**
     * 機体を止めた衝突が生存可能だったかを判定する。基準になるのは {@link #move} 前の速度だ。move() は阻まれた軸
     * を0にするので、戻ってきた時点では測る物が残っていない。
     */
    private void detectCrash(Vec3 impactVelocity) {
        if (!this.horizontalCollision && !this.verticalCollision) {
            return;
        }

        // 甲板の縁（艦尾など）に車輪から速くぶつかれば、着地ではなく墜落。縁は進む先の箱の上面が足より高いことで分かる。
        Vec3 along = new Vec3(impactVelocity.x, 0.0, impactVelocity.z);

        if (this.horizontalCollision
                && along.length() - this.getDeltaMovement().horizontalDistance() > LEDGE_WALL_SPEED) {
            if (this.ledgeAhead(along, 0.5)) {
                this.crashing = true;
                return;
            }
        }

        float limit = this.getCrashSpeed();
        double safe = this.getLandingSpeed();

        // 今起きたのが「到達」ではなく「着陸」だったか。2点は議論の余地が無い。脚が出ていること、その上で機体
        // が正立していること。そのうえで機体が地面に対して行ったことは、2通りのいずれかで着陸と認められる。
        //
        // 1つ目は降着装置が吸収できる降下率で、これが機体に滑走路を使わせている。離陸滑走は毎tick地面と衝突する
        // ので、「野原を転がっている」のと「野原へ突っ込んでいる」のを区別できるのは速度ではなく沈下率だけだ。
        // 浅い降下は鉛直軸を阻まれ、滑走とまったく同じように滑る。
        //
        // 2つ目は十分ゆっくり到達すること。パイロットが実際に狙って飛べるのはこちらだ。降着装置の定格速度以下
        // ——本人の計器に出ている値で、固定翼機 200km/h、ヘリ 50km/h——なら、最後にどれだけ強く降りようと、
        // どう飛んだかで機体が全損することはない。ヘリの着陸はこれが全てだ。停止してから降下するので沈下判定を
        // 通れる浅い進入が無く、固定翼機の墜落速度の何分の一かに縛っていた頃は、這うような速度以外での接地が
        // 機体を破壊していた。
        boolean landing = this.gearProgress > 0.5F
                && this.getLiftVector().y > UPRIGHT
                && (impactVelocity.y > -safe * TOUCHDOWN_SINK || impactVelocity.length() <= safe);

        // 胴体着陸。脚が上がっていて、正立していて、沈下が脚で降りるのと同じだけ浅く、そして水平の速さが
        // BELLY_SPEED に収まっていること。腹で寝た後の毎tickもここを通る——滑っている間も地面との衝突は続く。
        // 遅い方の救済（「許容接地速度以下なら何でも可」）は腹には無い。真下へ落ちた機体の腹は脚のように
        // 受け止めない。
        boolean belly = !landing
                && this.canBellyLand()
                && this.gearProgress <= 0.5F
                && this.getLiftVector().y > UPRIGHT
                && impactVelocity.y > -safe * TOUCHDOWN_SINK
                && impactVelocity.horizontalDistance() <= safe * BELLY_SPEED;

        if (landing || belly) {
            // 無事に降りた。だがその後に何かへ突っ込むことは依然としてありうる。衝突が実際に奪った速度で測る
            // ——move() は阻まれた軸を既に0にしている——ので、翼端が滑走路灯を掠めたり、幅6ブロックの箱の角が
            // ブロックの縁に引っ掛かったりしても、本来通り何も起きない。
            Vec3 surviving = this.getDeltaMovement();
            double before = Math.sqrt(impactVelocity.x * impactVelocity.x + impactVelocity.z * impactVelocity.z);
            double after = Math.sqrt(surviving.x * surviving.x + surviving.z * surviving.z);

            // 墜落速度が何と言おうと、接地を許される速度を下回らせない。ヘリは 50km/h で接地してよいので、
            // 進入中にスキッドがブロックの縁を引っ掛けたことが全損の原因になってはならない——実際そうなって
            // いた。墜落速度がその半分未満だったからだ。
if (this.horizontalCollision && before - after > Math.max(limit, safe)) {
                this.crashing = true;

                return;
            }

            // 生き残った当たりは機体を回す。地上滑走で主翼の先を格納庫の柱へ当てれば、機体はその柱の側へ振られる。
            // 強さはもう上で測ったので、ここでは墜落させない。
            if (!this.contacts.isEmpty()) {
                this.knockBack(impactVelocity, Double.MAX_VALUE);
            }

            return;
        }

        // それ以外で世界に出会った場合。箱が当たった所が分かっていれば、その点が壁へ向かっていた速さ（壁に沿って
        // 擦った速さは KNOCK_SCRAPE の割合で）で測り、生き残れば剛体の衝撃で跳ね、回る。正面から崖へ突っ込めば
        // 突入速度がそのまま強さになるので、急降下から無傷で歩き去れる穴は開かない。
        if (!this.contacts.isEmpty()) {
            this.knockBack(impactVelocity, limit);

            return;
        }

        // 止めたのが素の直方体だけ（箱の当たりが無い）なら従来どおり、3軸まとめた突入速度で測る。鉛直軸を阻まれた
        // 後に地面を滑ったからといって衝突が生存可能になるわけではない。
        if (impactVelocity.length() > limit) {
            this.crashing = true;
        }
    }

    /**
     * 機体が着水したか。
     *
     * <p><b>なぜ {@link #detectCrash} がこれを見つけられないか。</b> あちらは衝突フラグでしか動かず、水には
     * 当たり判定が無い（{@code LiquidBlock} の衝突形状は空）。だから海面へ突っ込んだ機体は水平にも垂直にも
     * 「何かに当たった」と報告せず、判定は2行目で戻る。この MOD の他の2つの衝突経路——{@code limitToShape}
     * と {@code insideTerrain}——も最後は {@code getBlockCollisions} に行き着くので、同じように水を見ない。
     * 飛行モデル自体も流体を一度も問わないので、揚力も推力も操縦権限も海面下40ブロックで変わらない。
     * それが「海に入った機体が操作できている」の全部だ。
     *
     * <p><b>速度を測らない理由。</b> この機群にフロートを持つ機体は無い——{@code Undercarriage} が持つのは
     * 車輪の摩擦と操向と段差高だけだ。だから海は、どの機体にとっても到達できる面ではない。問うべきは
     * 「どれだけ強く当たったか」ではなく「まだ飛んでいるか」で、答えは速度に依らず否になる。
     *
     * <p><b>判定はサーバーで行う。ここが {@link #detectCrash} と違う唯一の点であり、違えなければ何も
     * 起きない。</b> 飛行モデルは操縦側のクライアントでしか回らないので、あちらで {@code crashing} を立てても
     * {@code wreck} はサーバーでなければ即座に戻る。唯一の橋である {@link #reportCrash} は報告を
     * {@code noCollision} で検算するが、それはブロックの当たり判定しか見ない——水には無い——ので、外洋からの
     * 報告は必ず捨てられる。しかも {@code crashing} を下ろすのはサーバー側の {@code onWrecked} だけなので、
     * 捨てられた報告はクライアントに残り、毎tick再送され続ける。
     *
     * <p><b>接触ではなく深さで問う。</b> {@code isInWater()} は箱に水が1滴でも入れば真になる。機体の箱は
     * 10ブロック四方あるので、滑走路の端の水を含んだ階段1つ、雨上がりの水たまり1つでそれが起きる。だから
     * バニラが同じ走査で既に測っている水位を使う——{@code getFluidTypeHeight} は箱の底からの水の高さで、
     * 追加のコストは無い。水を含んだブロック1つが作る高さ（0.889）を超える値を求めれば、それらは通らない。
     *
     * <p><b>雨で落ちないこと。</b> {@code isInWater()} は雨を含まない（あれは {@code isInWaterOrRain}）。
     * 大釜も流体状態を持たないので通らない。
     *
     * <p>問い合わせは無料で、チャンクも開かない。{@code wasTouchingWater} も水位も
     * {@code Entity.baseTick} が毎tick更新しており、その走査は {@code touchingUnloadedChunk()} で
     * 門前払いされる——つまり届いていない地面の上では「水は無い」と答え、生成を起こさない。LateWorld の
     * 窓と喧嘩しない理由がそれだ。
     */
    private boolean ditching() {
        return this.isInWater()
                && this.getFluidTypeHeight(NeoForgeMod.WATER_TYPE.value()) >= DITCH_DEPTH;
    }

    /**
     * アフターバーナーのゲートと、その先のバーナー。操縦側が毎tick、スロットルレバーの移動を許す前に1度実行する。
     *
     * <p><b>専用キーが無い理由。</b>アフターバーナーはパネルのスイッチではなく、スロットル自身の可動域の頂点に
     * あり、パイロットがレバーを押し通すべきストッパーの向こうにある。よってスロットルで操作する。エンジンが既に
     * 全力を出している状態でレバーを開き続け、{@link #GATE_TICKS} 後にゲートを通過する。そこでラッチされる。
     * スロットルは置いた位置に留まる物だし、超音速ダッシュをキー押しっ放しで飛ぶ者はいない。
     *
     * <p>抜けるときも同じゲートを逆から通る。スロットルを引く最初の操作はレバーをアフターバーナーから外すだけで
     * それ以上は動かない——このメソッドが返しうる {@code true} はそのためにある——ので、ミリタリー推力が欲しかった
     * パイロットは通り過ぎずにミリタリー推力を得る。2度目以降の操作は従来通りレバーを動かす。
     *
     * <p>バーナーの実出力はラッチに一致させず追従させる。エンジンのスプールより速い——アフターバーナーの点火は
     * タービンの回転上昇ではなくマッチの火だ——が瞬時ではない。プルームも音も推力の押しも、届くには一瞬要る。
     *
     * @return このtickのスロットル入力が、レバー移動ではなくゲートからの脱出に消費されたなら true
     */
    private boolean tickAfterburner(AircraftDefinition definition) {
        AircraftDefinition.Afterburner burner = definition.engine().afterburner().orElse(null);

        if (burner == null) {
            this.reheatCommanded = false;
            this.gateHeld = 0;
            this.reheat = 0.0F;

            return false;
        }

        // 揚力系を展開中はパイロットが何を要求しても不可。排気はノズルで下へ向けられ、エンジン出力のかなりが
        // 天井のファンを回している。アフターバーナーを入れる場所は無いし、ホバリング中に点火した機体は地面へ
        // 向いたロケットになる。ここから見た転換動作は「スロットル全開の保持」に見えるので、これが無いとゲートが
        // 毎回開いてしまう。
        boolean converted = this.vtolProgress > 0.0F;
        boolean swallowed = false;

        if (converted) {
            this.reheatCommanded = false;
            this.gateHeld = 0;
        } else if (this.input.throttle() < 0.0F) {
            this.gateHeld = 0;
            swallowed = this.reheatCommanded;
            this.reheatCommanded = false;
        } else if (this.reheatCommanded) {
            // ラッチ済み。カウントする対象も、パイロットが続けるべき操作も無い。
            this.gateHeld = GATE_TICKS;
        } else if (this.throttle >= 1.0F && this.input.throttle() > 0.0F) {
            this.reheatCommanded = ++this.gateHeld >= GATE_TICKS;
        } else {
            this.gateHeld = 0;
        }

        // ラッチが何と言おうと、レバーがストッパーから離れた瞬間に消える。バーナーは前段のエンジンから供給を
        // 受けており、部分スロットルのエンジンに燃やす余剰は無い。
        float commanded = this.reheatCommanded && this.throttle >= 1.0F ? 1.0F : 0.0F;
        this.reheat += (commanded - this.reheat) * Mth.clamp(burner.lightRate(), 0.01F, 1.0F);

        if (this.reheat < 1.0E-3F) {
            this.reheat = 0.0F;
        }

        if (!this.level().isClientSide) {
            // この側が飛ばしているので、公開するのもこの側。操縦中のクライアントは代わりに自分の値を上げて
            // 送る。reportAfterburner 参照。
            this.entityData.set(DATA_AFTERBURNER, this.reheat);
        }

        return swallowed;
    }

    /** バーナーがエンジン推力を何倍しているか。バーナー無し、または未点火なら1。 */
    private double reheatThrust() {
        if (this.reheat <= 0.0F) {
            return 1.0;
        }

        AircraftDefinition.Afterburner burner = this.getStats().engine().afterburner().orElse(null);

        return burner == null ? 1.0 : burner.thrustFactor(this.reheat);
    }

    /**
     * 操縦中のクライアントからのアフターバーナー設定値。信用して受け取り、他全員へ複製する——隣のスロットルと
     * 同じ仕組み、同じ理由。
     *
     * <p>クランプし、ファイルにバーナーが無い機体では即座に拒否するので、届く値は必ず機体が自力で出せた値になる。
     * スロットルよりここでの重要度は高い。推力はどちらにせよクライアントの管轄だが、シーカーがこの機体をどこまで
     * 見えるかはこの側で、この数値から決まるからだ。
     */
    public void reportAfterburner(float level) {
        float delivered = this.hasAfterburner() ? Mth.clamp(level, 0.0F, 1.0F) : 0.0F;
        boolean was = this.reheat > LIT;

        this.reheat = delivered;
        this.entityData.set(DATA_AFTERBURNER, delivered);

        if (!was && delivered > LIT) {
            this.playAfterburnerLight();
        }
    }

    /**
     * バーナー点火の破裂音。発生地点で聞こえる。
     *
     * <p>兵器の発射音と違い、volume 欄を到達距離として使わず本来の音量で送る。これは機体が出す音であり、機体には
     * 既にファイルが指定する距離まで届く音がある。点火が加えるのはパイロットと、今頭上を通過された者のための音だ。
     *
     * <p>録音はこの機体自身の名前で探し、クライアント側で解決する。リソースパックを見たことがあるのはそちらだけ
     * だからだ。ここには何も同梱していない。代わりを見つける {@code AfterburnerSounds} 参照。
     */
    private void playAfterburnerLight() {
        ResourceLocation id = this.getAircraftId();
        ResourceLocation event = id.withPath(
                VehicleEntityBase.SOUND_PREFIX + id.getPath() + "." + AFTERBURNER_ROLE);

        // volume 欄には音量ではなく「どこまで送るか」を入れる。ゲームはこの値でパケットの送り先を決め
        // （max(volume,1) * 16 ブロック）、耳に届く大きさはクライアントが距離から組み直す。
        // AFTERBURNER_CARRY と AfterburnerSounds 参照。
        this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                SoundEvent.createVariableRangeEvent(event), SoundSource.NEUTRAL,
                AFTERBURNER_CARRY / 16.0F, AFTERBURNER_LIGHT_PITCH);
    }

    /**
     * 赤外線誘導にとってこの機体がどれだけ熱く見えるか。冷えた状態の機体の値と、点火中はその上に乗るバーナー分。
     *
     * <p>{@link #radarCrossSection} の対になる値で、意図的に同じ数字ではない。ステルス機が形状で買ったのは小さな
     * レーダー反射であり、その形状は排気を冷たくしない。どのみち点火すれば差は帳消しになる。
     */
    public float infraredSignature() {
        AircraftDefinition.Afterburner burner = this.getStats().engine().afterburner().orElse(null);
        float clean = this.getStats().signature().heat();

        float lit = burner == null ? clean : clean * burner.heatFactor(this.reheat);

        return lit * this.weapons.heatGain();
    }

    /**
     * 赤外線シーカーがそのエンティティをどこまで見えるか。同じシーカーが最も熱い目標に対して出す距離に対する
     * 割合。ここでは航空機以外は全てその最も熱い目標扱い——つまり何も決めていない、ということだ。
     */
    public static float heatVisibility(Entity entity) {
        return entity instanceof AircraftEntity aircraft
                ? AircraftDefinition.Signature.heatReach(aircraft.infraredSignature())
                : 1.0F;
    }

    /**
     * 飛行1tick分。この機体が従うモデルで実行する。
     *
     * <p>モデルは2つあり、切り替えスイッチ付きの1機ではなく本当に別種の機体だ。固定翼機は前へ投げ出され、通過する
     * 空気に支えられる。ヘリは自分で気流を作り、静止したままそれに支えられる。どちらを使うかはファイルが決める。
     * {@code rotor} ブロックがあればヘリ、それ以外に判定材料は無い。
     */
    private void flightTick() {
        AircraftDefinition definition = this.flightStats();
        AircraftDefinition.Rotor rotor = definition.rotor().orElse(null);

        if (rotor == null) {
            this.wingFlightTick(definition);
        } else {
            this.rotorFlightTick(definition, rotor);
        }
    }

    /**
     * 主翼で飛ぶ1tick分。
     *
     * <p>機体は機首方向へ押し出されるのではない。推力は機首方向に、重力は下向きに働き、主翼は気流に対して直角に、
     * 気流と成す角に比例した揚力を生む。「航空機らしさ」の全てはそこから出てくる。離陸には機首上げが要り、バンクは
     * 揚力が主翼と共に傾くから旋回になり、失速角を超えて機首を引き上げれば落ち、きつい旋回は揚力がただではない
     * ので速度を失う。
     */
    private void wingFlightTick(AircraftDefinition definition) {
        AircraftDefinition.Wing wing = definition.wing();
        AircraftDefinition.Handling handling = definition.handling();
        AircraftDefinition.Undercarriage gear = definition.landingGear();
        boolean rolling = this.onGround();

        Vec3 motion = this.getDeltaMovement();
        double speed = motion.length();

        // ゲートはレバー移動より先に処理する。ゲートはレバーの脇ではなくレバーの可動域の中にあるからだ。
        // スロットルを引いたとき最初に起きるのはアフターバーナーからの離脱であり、そのtickではそれだけが起きる。
        // tickAfterburner 参照。
        if (this.flameout()) {
            // タンクが空。レバーがどこにあろうとエンジンには入れる物が無い。
        } else if (!this.tickAfterburner(definition)) {
            this.setThrottle(this.throttle + this.input.throttle() * definition.engine().throttleRate());
        }

        // レバーは即座に動くがエンジンは動かない。全開を要求されたターボファンが応えるまでには数秒かかり、
        // 離陸滑走の感触の大半はその待ち時間だ。燃料が尽きた場合もこれが働き、推力は瞬時に消えるのではなく
        // 数秒かけて落ちる。実機のフレームアウトもそう感じられる。
        // ノズルの振れ量。エンジン出力のうち、前へ押すのではなく機体を支えている割合として扱う。転換能力の
        // 無い機体では0。
        AircraftDefinition.Vtol vtol = definition.vtol().orElse(null);
        double lifting = vtol == null
                ? 0.0
                : Math.sin(Math.toRadians(this.vtolProgress * vtol.maxAngle()));

        this.spoolEngine(definition.engine(), (float) lifting);

        // 空気は高度と共に薄くなり、エンジンも主翼もそれを相手にしている。機体に上昇限度がある理由はそれが
        // 全てだ。十分上れば、パイロットが機首をどうしようと重量に必要な揚力を作る空気が無くなる。
        double density = this.airDensity();

        // 舵面は空気が流れている間しか効かず、その相手は速度そのものではなく動圧——空気密度×速度の2乗——だ。
        // 海面高度の失速速度で1になるので、ファイルの角速度はこれまで通りの意味を保つ。それ未満では旧値より小さく、
        // それ以上では大きい。これが「失速近くで甘い機体」と「単に鈍く感じる機体」の違いになる。
        double reference = Math.max(wing.stallSpeed(), 1.0E-4F);
        double pressure = density * speed * speed / (reference * reference);
        // 動圧が尾翼と舵面に与える分。下で VTOL の噴流がパイロットの分だけを引き上げるので、区別して保持する。
        float aeroAuthority = (float) Math.min(pressure, AUTHORITY_CEILING);
        float authority = aeroAuthority;

        // そしてパイロットに権限を与えるのと同じ舵面が、生じた回転を減衰させる。これが無いと権限だけが速度と
        // 共に上がり、それを収める物が伴わないので、高速機は実機のように硬くなる代わりにふらつく。
        //
        // 減衰も権限と同じ飽和値から取る。同じ舵面なのだから、与える力が頭打ちなら奪う力も頭打ちだ。以前は
        // 権限だけが {@link #AUTHORITY_CEILING} で止まり、減衰は動圧のまま速度の2乗で伸び続けたので、旋回率は
        // その商として高速域で崩壊した——1000km/h でコーナー速度の1/4、1500km/h で1/8。マッハで飛ぶ機体が
        // 泥の中を旋回することになり、それは「硬い」ではなくただの故障だ。両方が同じ所で止まれば、コーナー
        // 速度で得た旋回率を機体はそのまま持ち続ける。それ以上の味付けはファイルの aero_damping の仕事だ。
        float damping = 1.0F + handling.aeroDamping() * aeroAuthority;

        // 揚力系は主翼を気にしない。ホバリング中の機体を飛ばすのは自前の噴流であり、それが無ければ主翼が働かなく
        // なった瞬間からパイロットはレンガの操縦桿を握ることになる。だがその噴流もエンジンの物で、アイドルまで
        // 絞られたエンジンは偏向させる推力を供給していない——なので下の力と同じスプール済み推力で拡縮する。
        // スロットルを下限に置いたままではホバリングの維持どころか、その場旋回もできない。
        if (vtol != null) {
            authority = Math.max(authority, (float) (lifting * vtol.authority()) * this.thrustLevel);
        }

        // パイロットの操縦桿に残る効き。ファイルの角速度に対する倍率であり、下限を持つ。
        //
        // 下限が要る理由は、この商が速度と共に0へ落ちるからだ。低速では動圧が小さく、権限はそれに比例する
        // ので、失速に近づくにつれ操縦桿は何にも繋がっていない棒になる。空力としては正しいが、遊びとしては
        // 「機体が壊れた」としか読めない——落ちていく機体で操縦桿を引いても何も起きない、という状態だ。
        // 半分を残せば、パイロットは常に機体を向け直す手段を持つ。実機の低速域より効くが、実機のパイロット
        // は画面越しではなく座席から機体を感じている。
        //
        // 尾翼には掛けない。あちらは下の weathervane が別に扱う。風見に下限を与えると、動圧の無いホバリング
        // 中の機体が「飛行経路」——垂直上昇なら真上——へ機首を叩き込まれて背面へ裏返る。パイロットの舵と
        // 尾翼の空力は別物であり、下限を持ってよいのは前者だけだ。
        // 倍率は下限より内側に掛ける。下限は「遅くても機体を向け直せる」という遊びの保証であって機動性の設定
        // ではないので、機体を鈍くする調整に巻き込んで一緒に下げてはならない。順序を逆にすると、鈍くするほど
        // 低速域の救済まで薄くなり、最も操縦を必要とする場面が最も効かなくなる。
        float control = Math.max(authority / damping * CONTROL_SCALE, TURN_RATE_FLOOR);

        // 推力偏向。ノズルは空気ではなく排気を曲げるので、効きは動圧ではなくエンジンの実出力に比例し、気流の
        // 減衰も受けない。昇降舵と方向舵の軸だけ——ノズルは補助翼の代わりにはならない。失速後の機体を
        // 機首から回せるのはこれだけで、ポストストール機動（コブラ・クルビット）はここから来る。
        //
        // 舵の効きに<em>足す</em>。大きい方を取ると、400 km/h 前後では空力が既に勝っていてノズルが何も足さず、
        // 機首の回る速さ（約1.7度/tick）が主翼が飛行経路を曲げる速さ（約3.3度/tick）に届かない——迎角は失速の
        // 手前で止まり、機体はただ宙返りする。ポストストール機動は機首が経路を追い越して初めて起きる。
        //
        // 効くのは失速速度の近くから下だけ（NOZZLE_ONSET）。それより速い間は他の戦闘機と同じに飛び、
        // ポストストール機動は失速速度まで減速して初めて入る。
        double relative = speed / reference;
        float vectored = handling.thrustVectoring() * this.thrustLevel
                * (float) Mth.clamp((NOZZLE_ONSET - relative) / (NOZZLE_ONSET - 1.0), 0.0, 1.0);
        float steering = control + vectored;

        // 空力の効きに対してノズルが占める割合。1に近いほど機首を握っているのは尾翼ではなくノズルで、迎角
        // リミッターも尾翼の復元もそれだけ道を譲る。
        float nozzleShare = vectored <= 0.0F
                ? 0.0F
                : Mth.clamp(vectored / Math.max(aeroAuthority / damping * CONTROL_SCALE, 1.0E-3F), 0.0F, 1.0F);

        float previousYRot = this.getYRot();
        float weathervaneYaw = 0.0F;
        float weathervanePitch = 0.0F;

        // 指令角速度。即座にではなく数tickかけて到達する。舵面は機体の質量を相手にするからだ。これらはワールド
        // 軸ではなく機体自身の軸周りの角速度だ。昇降舵は機首をキャノピー天頂の向きへ振るので、バンクした機体は
        // 上昇せず旋回へ引き込まれる。
        // 吊り物は翼の上の重りで、機体を回すのに要る力も増える（回転の慣性）。満載の機体は舵への応えも、
        // 舵を戻した後の止まりも鈍い。重さの比で割るので、何も吊っていない機体は従来通り。
        float lag = Mth.clamp(handling.controlLag() / (float) Math.max(this.getBurden(), 1.0), 0.02F, 1.0F);

        float commandedPitch = this.limitToWing(
                this.input.pitch() * handling.pitchRate() * steering, Math.max(lifting, nozzleShare));

        // 接地中は、水平尾翼を持ち上げるだけの空気が流れるまで機首は上がらない。その速度こそ離陸を離陸たらしめ
        // る。機体は走り、操縦桿はどれだけ引いても何も起きず、そして数ノットのうちに機首が軽くなって上がる——その
        // 頃には主翼はもう飛べる状態に近く、機体は自力で地面を離れる。このゲートが無いとパイロットはその場で機首
        // を上げ、尾部を滑走路に擦りながら主翼が追い付くのを待つ姿勢で座り込むことになる。
        float wheels = rolling ? this.rotationAuthority(wing, speed) : 1.0F;

        // 符号を問わず掛ける。以前は機首上げ側だけを絞っていたが、滑走路上の機首下げに押す相手は無い——前輪は
        // もう地面に着いている——ので、通してよい理由は初めから無かった。そしてマウスで飛ばす機体の舵はちょうど
        // 0になることがほぼ無いので、地上の機体は毎tick幾らかの機首下げを指令され続け、車輪が機体を地面の線へ
        // 戻す力と釣り合う角度で座り込む。機首はその角度ぶん滑走路の中へ沈み、駐機した機体が地面にめり込んで
        // 見えていた。
        if (rolling) {
            commandedPitch *= wheels;
        }

        // ロールは満権限に速度の形を掛ける（ROLL_FULL_JET 参照）。ホバリング中の VTOL は主翼ではなく噴流で
        // 傾くので、その効きは今まで通り control から来る。
        float saturated = (float) (AUTHORITY_CEILING / (1.0 + handling.aeroDamping() * AUTHORITY_CEILING))
                * CONTROL_SCALE;
        float rollControl = Math.max(saturated * this.rollShape(definition, speed), TURN_RATE_FLOOR);
        if (lifting > 0.0) {
            rollControl = Math.max(rollControl, control * (float) lifting);
        }
        float commandedRoll = this.input.roll() * handling.rollRate() * rollControl;

        // 補助翼も同じ理由で同様に。滑走路上で機体の翼を水平に保っているのは操縦系ではなく降着装置だ。ゲートを
        // 設けないと補助翼がじわじわ勝つ——車輪は毎tick機体を1/4だけ水平へ戻し、補助翼は加え続けるので、車輪が
        // しっかり接地したまま舵一杯で数度のバンクに落ち着いてしまう。主翼が荷重を受け持つにつれて効き始める。
        // 実機で本当に効き始めるのもそこだ。
        if (rolling) {
            commandedRoll *= wheels;
        }

        float commandedYaw = this.input.yaw() * handling.yawRate() * (control + vectored * NOZZLE_YAW_SHARE);

        // 腹で地面に寝た機体の舵は何も動かさない。姿勢は地面が決める（bellyTick）。
        boolean belly = rolling && this.onBelly();

        if (belly) {
            commandedPitch = 0.0F;
            commandedRoll = 0.0F;
            commandedYaw = 0.0F;
        }

        // 機動の補助。エアブレーキを握ったまま舵を切り切ると（ピッチ・ロール・ヨーのどれも、どちら向きでも）、
        // その軸の効きが上がり、尾翼も機首を戻そうとしなくなる。機首を決め打ちで回すのではなく効きを足すだけ
        // なので、迎角リミッターは残り、引けるGは機体と速度が決める。減速はブレーキの抗力がそのまま担う。
        // AI は速すぎるとブレーキを握ったまま引くので外す。
        this.holdAttitude = !rolling && !this.isBotDriven() && this.input.brake();
        this.highG = this.holdAttitude && Math.abs(this.input.pitch()) >= HIGH_G_TRIGGER;

        if (this.highG) {
            commandedPitch *= HIGH_G_BOOST;
        }

        boolean rollBoost = this.holdAttitude && Math.abs(this.input.roll()) >= HIGH_G_TRIGGER;
        boolean yawBoost = this.holdAttitude && Math.abs(this.input.yaw()) >= HIGH_G_TRIGGER;

        if (rollBoost) {
            commandedRoll *= HIGH_G_BOOST;
        }

        if (yawBoost) {
            commandedYaw *= HIGH_G_BOOST;
        }

        // コンボ中か。下で速度の下限を掛けるのに使う。
        boolean combo = this.highG || rollBoost || yawBoost;

        this.pitchVelocity += (commandedPitch - this.pitchVelocity) * lag;
        this.rollVelocity += (commandedRoll - this.rollVelocity) * lag;
        this.yawVelocity += (commandedYaw - this.yawVelocity) * lag;

        // リミッター。解除（エアブレーキ保持）していなければ、迎角が G_LIMIT 分を超える機首上げは通さない。
        // 舵の指令ではなく慣性の後の角速度を抑えるので、行き過ぎない。
        if (!rolling && !this.holdAttitude) {
            this.pitchVelocity = Math.min(this.pitchVelocity, this.gLimitedPitchRate(motion, density));
        }

        // 前輪操舵。これはまったく別物で、機体が駐機場から自走で向きを変えられる理由だ。地上の車輪は垂直尾翼を
        // 流れる空気の速さを気にしないので、気流が与える操舵権限を迂回し、操縦ラグを通さず即座に応える。方向舵が
        // 引き継ぐにつれて手放す。高速でも噛む前輪は、機体を滑走路に沿わせるどころか外へ放り出してしまうからだ。
        //
        // ただしエンジンは要る。前輪を動かすのは他の全てと同じエンジンから取る油圧か電力であり、スロットルを下限に
        // 置いた冷えきった機体には回す余裕が無い——なので飛行操縦系と同じスプール済み推力で拡縮する。何もして
        // いないスロットルでは、駐機中の機体はその場で向きを変えられない。
        boolean taxiing = this.taxiing(rolling);
        float nosewheel = this.nosewheel(gear, speed, this.wheeled(rolling));

        Vec3 nose = this.getNoseVector();
        Vec3 up = this.getLiftVector();
        Vec3 right = Attitude.right(this.attitude);

        // 推力は機首方向、機体真下、あるいはその中間へ。ノズルを下げることは同じ押しの向きを変えるだけでは
        // ない。揚力系は取り付け元の巡航エンジンより大きな値を持つし、そうでなければならない。停止状態で機体を
        // 支える物はエンジンしか無く、エンジンはそれで重力に勝たねばならないからだ。
        Vec3 thrustAxis = lifting <= 0.0 ? nose : nose.scale(Math.cos(Math.asin(lifting))).add(up.scale(lifting));
        // 地上でレバーが下から 1/4 に収まっている間、その位置は推力ではなく速度を意味する。エンジンは
        // ここでは何も押さず、押すのは groundTick の taxi だ。両方が働くと、速度指令が指したその上へ推力が
        // 積まれて機体は結局加速していく——つまり速度指令が何も指せなくなる。
        // 胴体着陸した機体のエンジンは押さない。吸気口とノズルは地面に擦られ、プロペラは地面を叩いた。押させると
        // 腹で走るそりになり、腹から離陸できてしまう。
        double thrust = taxiing || this.isBellied() ? 0.0 : vtol == null
                ? definition.engine().maxThrust()
                : Mth.lerp(lifting, definition.engine().maxThrust(), vtol.liftThrust());

        // 吊り物を含めた今の重さ。ここから下で積み上げる力は全部、最後にこれで割られて加速度になる。重力
        // だけはこの袋に入らない——重力は力ではなく加速度としてこの MOD に入っているので、重い機体も軽い
        // 機体も同じ速さで落ちる。{@link AircraftDefinition.Airframe#burden} 参照。
        double burden = this.getBurden();

        // 吸い込んでいる空気に対して、レバーの要求値ではなくエンジンの実出力に対して、さらにその上へバーナー
        // を乗せて計算する。
        Vec3 forces = thrustAxis.scale(thrust * this.thrustLevel * this.reheatThrust() * density);

        // そしてホバリングは滑走ではない。歩行速度では空力は何も効かない——抗力は2乗則で、小さい数の2乗は無に
        // 等しい——ので、ホバリング中に横へ押された機体は何かに当たるまで横へ流れ続ける。これは揚力系による
        // 位置保持であり、ホバリングと「ただゆっくり落ちている」ことの違いだ。
        //
        // 主翼が引き継ぐにつれて手放す。保持することより、この解放の方が重要だ。全速度域で効かせたままだと位置
        // 保持ではなくパーキングブレーキになる。ホバリングから加速しようとする機体は失速速度の何分の一かで止まり、
        // 主翼は飛び始めず、転換自体が不可能になる。
        if (lifting > 0.0 && speed > 1.0E-4) {
            double band = Math.max(wing.stallSpeed() * HOVER_BAND, 1.0E-4);
            double slow = Mth.clamp(1.0 - speed / band, 0.0, 1.0);

            forces = forces.add(motion.scale(-vtol.hoverDrag() * lifting * slow));
        }

        double lift = 0.0;

        if (speed > 1.0E-4) {
            Vec3 flow = motion.scale(1.0 / speed);

            // 迎角。空気が主翼のどれだけ下から来ているか。
            this.angleOfAttack = (float) Math.toDegrees(Math.asin(Mth.clamp(-flow.dot(up), -1.0, 1.0)));
            // 主翼の素の係数に掛かる分。フラップ、後退角、地面効果。トリム（下）が同じ翼について解くので、
            // 係数と分けて保持する。
            double liftGain = this.sweepLift() * this.groundEffect();
            // フラップは翼の反りを足す物で、係数に掛かる倍率ではない。flapCamber 参照。
            double camber = this.flapCamber(wing, this.angleOfAttack);
            double liftCoefficient = (wing.liftCoefficient(this.angleOfAttack) + camber) * liftGain;

            // 揚力は気流に直角に働き、主翼と共に傾く。その傾きが機体を旋回させる。バンクすれば、支えていた
            // のと同じ力が機体を回し始める。
            Vec3 liftAxis = up.subtract(flow.scale(up.dot(flow)));

            lift = wing.lift() * liftCoefficient * speed * speed * density;

            if (liftAxis.lengthSqr() > 1.0E-8) {
                forces = forces.add(liftAxis.normalize().scale(lift));
            }

            // 抗力。形状のコストと揚力のコストの和。きつい旋回で速度が落ちるのは後者のせいだ。
            // 吊っている物の抗力は主翼の抗力へ足す。空気は何が垂れ下がっているかを気にしないし、増槽が
            // 「ただ航続距離が伸びるだけの選択」にならないのはこれのおかげだ——燃料と引き換えに速度と旋回を
            // 差し出すので、積むかどうかが判断になる。抗力を書いていない兵装は0を足す。
            // 可変翼は形状抗力そのものに掛かる。翼を後退させて減るのは翼が支払っている分であって、外に吊った
            // 物が支払っている分ではない——増槽の抵抗は翼がどこにあろうと変わらない。だから括弧の中、兵装の
            // 抗力を足す前に掛ける。
            double parasitic = (wing.drag() * this.sweepDrag() * (1.0
                    + this.gearProgress * this.getGearDragPenalty()
                    + this.flapsProgress * this.getFlapsDragPenalty())
                    + this.weapons.storeDrag())
                    * (this.input.brake() ? wing.airBrakeDrag() : 1.0);
            double drag = parasitic + wing.inducedDrag() * liftCoefficient * liftCoefficient;
            forces = forces.add(flow.scale(-drag * speed * speed * density));

            // 失速の先では主翼は翼ではなく板になる。揚力係数は失速角の2倍で0へ落ちるので、それだけだと迎角90度の
            // 機体は揚力も誘導抗力も失い、腹で空気を受けているのに抵抗が減る——コブラで速度が抜けない。板が受ける
            // 力は板の法線に沿い、気流の法線成分の2乗に比例する。分解すれば迎角45度で最大の揚力と、90度で最大の
            // 抗力が自ずと出る。失速を越えた分だけ入れるので、失速角までは今まで通り翼として飛ぶ。
            double plate = Mth.clamp((Math.abs(this.angleOfAttack) - wing.stallAngle())
                    / Math.max(wing.stallAngle(), 1.0F), 0.0, 1.0);

            if (plate > 0.0) {
                double normal = -flow.dot(up);
                double peak = wing.liftCoefficient(wing.stallAngle());

                forces = forces.add(up.scale(normal * Math.abs(normal) * wing.lift() * peak * liftGain
                        * plate * speed * speed * density));
            }

            this.checkStructuralLoad(motion);

            // 垂直尾翼は機首を飛行経路へ引き戻す。方向舵同様、機体自身の垂直軸周りに働くので、背面では機体
            // に対しては同じ向き、ワールドに対しては逆向きに引く。実際の垂直尾翼と同じだ。ただし脚が出ている
            // 間は働かせない。滑走路上で機首の向きを決めるのは降着装置であり、垂直尾翼がそれと争うと機体は
            // センターラインを蛇行することになる。
            if (!rolling) {
                // 風見は尾翼の仕事であり、尾翼の権限は空気力学の分——動圧の分——だけだ。VTOL の噴流権限
                // （上の authority に入っている）をここへ貸してはならない。垂直に浮き上がった機体の「飛行経路」
                // は真上であり、推力いっぱいの風見は機首をそこへ叩き込んで機体を背面へひっくり返す。降下中なら
                // 同じ物が機首を真下へ叩き込む。ホバリングの漂いは気流ではないので、尾翼は黙っているのが正しい。
                // パイロットの操縦だけが噴流の権限を受け取る——ノズルの反力操縦はまさにそれ用の装備だ。
                weathervaneYaw = (float) (flow.dot(right) * handling.weathervane() * aeroAuthority / damping);

                // 水平尾翼は機体自身の横軸周りに同じことをし、垂直尾翼が横滑りから引き戻すのと同様に、高迎角
                // から機首を引き下げる。これは迎角リミッターを完全に迂回する——これはリミッターではなく、
                // リミッターが前に立っている当のものだ——ので、失速の深部でも機首を気流へ引き戻し続ける。そこでは
                // {@link #limitToWing} が既にパイロットの操縦桿を無効まで落としている。これが無いと失速機は最後に
                // 操縦桿が残した向きを指したまま、重力だけが実際の行き先を決めることになる。待つ以外に抜け道の
                // 無いテールスライドだ。
                //
                // <b>引き戻す先は迎角0ではなくトリム迎角だ。</b>この MOD の翼は対称翼で、迎角0の揚力係数は0
                // ——気流にぴったり沿った機体は何も支えていない。尾翼をそこへ向けると、機体は水平飛行に必要な
                // 迎角を自分で毎tick捨てることになる。パイロットから見えるのは「速度は十分あるのに機首が下がり
                // 続け、操縦桿を引きっぱなしにしなければ真っ直ぐ飛べない」機体で、それは実機で言えばトリムが
                // 取れていない状態そのものだ。実機の水平尾翼は迎角0を向いてなどおらず、水平安定板が据えられた
                // 角度——つまり1G を支える迎角——を向いている。{@link #trimAngleOfAttack} 参照。
                double trim = this.trimAngleOfAttack(wing, speed, density, liftGain, this.flapCamber(wing, 0.0F));

                weathervanePitch = (float) (Math.sin(Math.toRadians(trim - this.angleOfAttack))
                        * handling.weathervane() * aeroAuthority / damping);

                // 引いている間、尾翼は引いた迎角を新しいトリムとして受け入れる。実機の昇降舵はトリム迎角そのもの
                // を動かす舵であり、尾翼はパイロットが据えた迎角を守るのであって、1G の迎角へ戻そうと争いはしない。
                // 争わせると操縦桿の効きの大半が尾翼に食われ、F-16 が 430 km/h で 5G、580 km/h でも 7G しか
                // 引けなかった——ハイG旋回が成立しない。
                //
                // 主翼が翼として働いている間だけ。失速角に近づくにつれ戻し、失速の先では従来通り尾翼が機首を
                // 気流へ引き戻す。そこで黙らせると、引きっぱなしの失速機は抜け出す手段を失う。
                if (weathervanePitch * this.input.pitch() < 0.0F) {
                    double stall = Math.max(wing.stallAngle(), 1.0F);
                    // ノズルが機首を握っている機体は失速の先でも同じ。失速角で尾翼が全力に戻ると、そこが壁になって
                    // ポストストール機動が失速角で止まる。
                    double inside = Math.max(Mth.clamp(
                            (stall - Math.abs(this.angleOfAttack)) / (stall * HELD_TRIM_FADE), 0.0, 1.0), nozzleShare);

                    weathervanePitch *= (float) (1.0 - Math.abs(this.input.pitch()) * HELD_TRIM * inside);
                }

                // 失速の先で、ノズルが機首を握っている分だけ尾翼は黙る。主翼の後流に沈んだ水平尾翼は実機でも
                // ほとんど効かない。操縦桿を離しても戻らない——機首を気流へ下ろすのはパイロットの押しだ。
                // ノズルを持たない機体（share 0）は従来通り尾翼が戻す。
                weathervanePitch *= (float) (1.0 - nozzleShare * plate * POST_STALL_TAIL_LOSS);

                // そして胴体は横向きに飛ぶことを拒む——ただしそれは空気の力で、空気の力は動圧に比例し、重さで
                // 割られる。毎tick決まった割合を消していた頃は、遅くても重くても横滑りが0.3秒で消え、機体は
                // 機首の向いた方へ線路の上のように進んだ。今は遅いほど、重いほど横へ流れ続ける。
                double grip = wing.lateralDrag() * density
                        * Math.min(1.0, speed / (SLIP_REFERENCE * Math.max(wing.stallSpeed(), 1.0E-4F)))
                        / Math.max(this.getBurden(), 1.0);

                motion = motion.subtract(right.scale(motion.dot(right) * Math.min(grip, 1.0)));
            }
        } else {
            this.angleOfAttack = 0.0F;
        }

        // 荷重のうちタイヤに残っている割合。下の地上操作用に保持する。離陸滑走の終盤が最後の瞬間まで食い付か
        // ずに軽くなるのはこれのおかげだ。満載の機体はここで長く重いままになる——同じ主翼が同じ揚力を作って
        // いても、支えるべき機体が重いのだから。
        this.weightOnWheels = (float) Mth.clamp(1.0 - lift / burden / GRAVITY, 0.0, 1.0);

        // エアブレーキを握っている間は尾翼が機首を戻さない。引き切りを離しても据えた姿勢がそのまま残る。
        if (this.holdAttitude) {
            weathervanePitch = 0.0F;
            weathervaneYaw = 0.0F;
        }

        // 車輪に載った機体は転がった分しか向きを変えられない。方向舵の効きの下限と風見がそのままだと、止まった
        // 機体がその場で回っていた。荷重が主翼へ移るにつれて空中の振る舞いへ戻す。
        float aeroYaw = this.yawVelocity + weathervaneYaw;

        if (rolling && this.onWheels()) {
            float rolled = (float) Math.min(speed / TAXI_SPEED, 1.0);
            aeroYaw *= Mth.lerp(this.weightOnWheels, 1.0F, rolled);
        }

        this.applyBodyRotation(this.rollVelocity, this.pitchVelocity + weathervanePitch, aeroYaw + nosewheel);
        this.deltaRotation = Mth.wrapDegrees(this.getYRot() - previousYRot);
        motion = motion.add(forces.scale(1.0 / burden)).add(0.0, -GRAVITY, 0.0);

        // 前 tick に足した回り込みの横移動は速度ではないので、摩擦に通す前に抜く。
        motion = motion.subtract(this.pivotShift);
        this.pivotShift = Vec3.ZERO;

        if (rolling) {
            motion = this.groundTick(motion, taxiing);
            this.pivotShift = this.gearPivot(this.deltaRotation);
            motion = motion.add(this.pivotShift);
        }

        // コンボ中は 300 km/h より下へ減速しない。向きは今の運動のまま（慣性で流れる）で、大きさだけを
        // 入った時の速度か下限の小さい方に保つ。既に下限より遅い機体を押し上げはしない。
        if (combo && !rolling) {
            double floor = Math.min(speed, COMBO_MIN_SPEED);
            double now = motion.length();

            if (now > 1.0E-6 && now < floor) {
                motion = motion.scale(floor / now);
            }
        }

        // 暴走を止める最後の砦であり、ファイルが要求した場合のみ。最高速度は抗力が自ずと決める。
        if (wing.maxSpeed() > 0.0F && motion.length() > wing.maxSpeed()) {
            motion = motion.normalize().scale(wing.maxSpeed());
        }

        this.setDeltaMovement(motion);
    }

    /**
     * ローターで飛ぶ1tick分。
     *
     * <p>ヘリの全ては1つの力だ。ローターは自身のディスクに直角に引き、ディスクは下にぶら下がる機体に直角で、
     * だから機体を向けることが唯一の操縦になる。機首を下げれば前進し、バンクすれば横へ動き、水平なら留まる。
     * 以下のどこにも機首方向の推力は無い。ヘリはそれを持たないからだ。前へ運ぶのは支えているのと同じ力の一部で
     * あり、まさにそれが巡航中に機首下げになる理由であり、コレクティブを急に引くと加速ではなく上昇する理由だ。
     *
     * <p><b>そのコレクティブを動かすのは、もうパイロットの指ではない。</b> シフトとコントロールが要求するのは
     * 昇降であって、レバーの位置ではない——手を離せば機体はその高度に留まる。レバーを直接上下させていた頃、
     * ホバリングに要る値は重さと空気密度で動くので（UH-60 で地上63%、高度136で95%）、パイロットは高度を変える
     * たびに新しい釣り合いを手探りしていた。{@link #trimCollective} 参照。飛行モデルは何も緩んでいない。
     * そちらが出すのは 0〜1 のレバー位置だけで、その先の力は以下がそのまま計算する。
     *
     * <p>よってサイクリックはディスクを動かしてそのまま置き、キーを離した瞬間に水平へ戻したりしない。現代のヘリ
     * が全て備える姿勢保持装置の働きであり、キーボードで巡航を要求する唯一の方法でもある。キーは押し切りか非押下
     * のどちらかなので、水平へ戻る操縦桿では機体はホバリングと全力前進の2設定しか持てず、その中間がまったく無く
     * なる。水平に戻すのはパイロットの仕事だ。実機とまったく同じ。傾斜限界でディスクを戻すのは AI と無人機
     * だけで、人が操縦する間は限界が無く、宙返りもロールもできる。
     *
     * <p>空力は依然として全て存在し、固定翼機と同じ意味を持つ——抗力、垂直尾翼、ガンシップの持つスタブウイング
     * ——が、いずれも速度の2乗に比例し、ヘリは小さい数の2乗が無に等しい速度域で生涯を過ごす。それが要点だ。
     * この機体を飛ばすのはローターであり、ローターはどこかへ行こうとしているかどうかを気にしない。
     */
    private void rotorFlightTick(AircraftDefinition definition, AircraftDefinition.Rotor rotor) {
        AircraftDefinition.Wing wing = definition.wing();
        AircraftDefinition.Handling handling = definition.handling();
        AircraftDefinition.Undercarriage gear = definition.landingGear();
        boolean rolling = this.onGround();

        Vec3 motion = this.getDeltaMovement();
        double speed = motion.length();

        // コレクティブ。固定翼機のスロットルと同じレバー・同じキーだが、仕事はまるで違う。機体の速さではなく
        // ローターの引きの強さ、つまり上がるか下がるかを決める。そしてそのレバーを動かすのはパイロットの指
        // ではなく機体自身だ——シフトとコントロールが要求するのは高度であって、レバーの位置ではない。
        // trimCollective 参照。
        //
        // 燃料が尽きればレバーは何にも繋がっていない。ローターは tickRotor で回転を落としていき、揚力は
        // 回転数の2乗で消えるので、機体はオートローテーション——制御された降下——に入る。ローターが回って
        // いる間は操縦できるので、降りる場所を選ぶ余地は残る。
        if (!this.flameout()) {
            this.trimCollective(definition, rotor, motion);
        }

        // ブレードピッチは即座に応える。ヘリで時間がかかるのはローター自体であり、それはここではなく
        // tickRotor で回転を上げる。
        float spool = Mth.clamp(definition.engine().spoolRate(), 0.01F, 1.0F);
        this.thrustLevel += (this.throttle - this.thrustLevel) * spool;

        double density = this.airDensity();
        float collective = Mth.clamp(this.thrustLevel, 0.0F, 1.0F);

        // 揚力はブレードの回転速度の2乗に比例するので、半速のローターは揚力1/4しか出せず機体はどこへも行けない。
        // 乗り込んだ後の待ち時間が実際に買っているのはこれだ。
        double turning = (double) this.rotorSpeed * this.rotorSpeed;

        // 垂直尾翼とスタブウイング。固定翼機の構成であり同じように振る舞う。動圧に依存し、機体が静止している
        // 間はまったく効かない。
        double reference = Math.max(wing.stallSpeed(), 1.0E-4F);
        double pressure = density * speed * speed / (reference * reference);
        float damping = 1.0F + handling.aeroDamping() * (float) pressure;

        // そして実際にヘリを飛ばしている物、つまりローター。上のいずれにも影響されない。停止中の機体が完全な
        // 操縦性を持ち、高速の機体もそれ以上は持たない。固定翼機と正反対であり、ヘリが林間の空き地へ降りられる
        // 理由の全てだ。
        float bite = Math.min(this.rotorSpeed * this.rotorSpeed * rotor.authority(), 1.0F);

        float previousYRot = this.getYRot();
        float weathervaneYaw = 0.0F;
        float lag = Mth.clamp(handling.controlLag(), 0.02F, 1.0F);
        float tilt = Mth.clamp(rotor.maxTilt(), 1.0F, 89.0F);
        // 人が操縦する間は傾きの限界も trim の弱めも掛けない。宙返りもロールもできる。AI と無人機には従来どおり掛ける。
        boolean free = this.getAviator() != null && !this.isBotDriven();
        float trim = free ? 1.0F : Mth.clamp(rotor.trim(), 0.01F, 1.0F);
        float stability = free ? 0.0F : rotor.stability();
        float pitchRate = handling.pitchRate() * (free ? AEROBATIC_PITCH : 1.0F);

        // サイクリックはディスクを動かして置いた場所に残す。姿勢保持装置の働きであり、キーボードで巡航を要求
        // できる唯一の方法だ。キーは押し切りか非押下しかないので、水平へ戻る操縦桿では機体はホバリングと全力
        // 前進の2設定しか持てず、その中間がまったく無くなる。
        //
        // 差し引いているのはリミッターで、機体が限界内にいる間——生涯の大半——はまったくの0だ。AI と無人機は限界を超えると
        // ディスクを戻す（人の操縦には掛けない）。Minecraft の仰角は
        // 機首下げが正なので、このクラスの他の部分で使う機首上げ表記へ符号を反転している。バンク角は右翼下げが
        // 既に正。
        float commandedPitch = Mth.clamp(
                this.input.pitch() * pitchRate * trim
                        - overTilt(-this.getXRot(), tilt) * stability,
                -pitchRate, pitchRate) * bite;
        float commandedRoll = Mth.clamp(
                this.input.roll() * handling.rollRate() * trim
                        - overTilt(this.getRoll(), tilt) * stability,
                -handling.rollRate(), handling.rollRate()) * bite;

        // ホバリングのキーを押している間、サイクリックはパイロットの手を離れ、機体を止める方へ預けられる。
        // hoverStop 参照。
        if (this.input.hover() && !rolling) {
            Vec2 stop = this.hoverStop(handling, motion, tilt);

            commandedPitch = stop.x * bite;
            commandedRoll = stop.y * bite;
        }

        // 接地中、サイクリックは降着装置と争って負ける。それでよい。駐機中のヘリを水平に保つのは車輪だ。
        // ローターが荷重を受け持つのと同時に効き始める。実機がスキッド上で軽くなり、飛ばされ始める瞬間だ。
        if (rolling) {
            float airborne = 1.0F - this.weightOnWheels;

            commandedPitch *= airborne;
            commandedRoll *= airborne;
        }

        // ペダル。角度ではなく角速度だ。テールローターは機首を振ってそのまま置き、機体はどこへも動かない。
        // 固定翼機の方向舵にはまったくできない芸当で、ヘリが進行方向と別の向きを向けられる理由だ。
        float commandedYaw = this.input.yaw() * handling.yawRate() * bite / damping;

        this.pitchVelocity += (commandedPitch - this.pitchVelocity) * lag;
        this.rollVelocity += (commandedRoll - this.rollVelocity) * lag;
        this.yawVelocity += (commandedYaw - this.yawVelocity) * lag;

        // 操向可能な尾輪。前輪操舵と同じ物で、ここにある理由も同じだ。地上を転がっている間、ペダルはローター
        // ではなく車輪を回す。エンジンを必要とする理由も同じ。コレクティブを下限に置き出力がどこへも行っていない
        // 状態では何も操向しない。
        float nosewheel = this.nosewheel(gear, speed, this.wheeled(rolling));

        Vec3 up = this.getLiftVector();
        Vec3 right = Attitude.right(this.attitude);
        Vec3 nose = this.getNoseVector();

        // 固定翼機と同じ袋。吊り物を含めた重さで最後に割られ、重力だけがそこから外れる。ヘリではこれが
        // 最も分かりやすく効く——満載のガンシップがホバリングから上がらないのは、ローターが弱いのではなく
        // ローターが持ち上げる物が重いからだ。
        double burden = this.getBurden();
        double disc = this.rotorLift(rotor, motion);
        Vec3 forces = up.scale(disc);

        // 上下から来る空気はローターとその下に吊られた全てに横腹から当たり、前から来る空気は胴体に当たる。
        // 差は1桁近くあり、ヘリの上昇率がフィート/分で、隣の速度がノットで示される理由でもある——胴体自身の
        // 抗力では両方の数字を説明し始めることすらできない。コレクティブを下げたとき機体が落下に抗う相手でも
        // あり、ローターと連動するので、ローターが止まった機体は今やそうである金属の塊として落ちる。
        double sink = motion.y;

        forces = forces.add(new Vec3(0.0,
                -rotor.discDrag() * sink * Math.abs(sink) * turning * density, 0.0));

        // 胴体はローターにぶら下がっており、一方向に回るローターは取り付け先を逆方向へ押す。テールローターが
        // その答えだが、これはコレクティブに追従するので、上昇を要求するたび機首が振れる——手動でヘリを飛ばす
        // 作業の大半はそれだ。
        float torqueYaw = (float) (rotor.torque() * collective * turning);

        double lift = 0.0;

        if (speed > 1.0E-4) {
            Vec3 flow = motion.scale(1.0 / speed);

            this.angleOfAttack = (float) Math.toDegrees(Math.asin(Mth.clamp(-flow.dot(up), -1.0, 1.0)));

            // スタブウイング。ガンシップでは本物の主翼であり、高速時には機体の相応の割合を支える——兵装を
            // 吊る場所でもあり、そちらが本来の目的だ。ここでは失速しない。臨界角を超えると主翼は単に助けるのを
            // やめるだけで、どのみち仕事をしていたのはローターだ。
            double liftCoefficient = wing.liftCoefficient(this.angleOfAttack);
            Vec3 liftAxis = up.subtract(flow.scale(up.dot(flow)));

            lift = wing.lift() * liftCoefficient * speed * speed * density;

            if (liftAxis.lengthSqr() > 1.0E-8) {
                forces = forces.add(liftAxis.normalize().scale(lift));
            }

            // 抗力。しかも相当な量だ。ヘリは誰も速く飛ぶために選んでいない形状であり、最高速度を決めるのは
            // これに対してディスクの傾斜が尽きる点だ。
            //
            // どちらを向いているかがここでは効き、固定翼機では効かない。ヘリは好きな方向へ飛べるが固定翼機は
            // 飛べないからだ。胴体は前進のための形状で、後ろ向きにすれば納屋の扉になる。明記しなければ、機体は
            // 後ろ向きに飛んで前進最高速度に達してしまう。
            double bluff = Mth.lerp((1.0 - Mth.clamp(flow.dot(nose), -1.0, 1.0)) * 0.5,
                    1.0, Math.max(rotor.bluffDrag(), 1.0F));
            double drag = wing.drag() * bluff * (this.input.brake() ? wing.airBrakeDrag() : 1.0)
                    + wing.inducedDrag() * liftCoefficient * liftCoefficient;

            forces = forces.add(flow.scale(-drag * speed * speed * density));
            this.checkStructuralLoad(motion);

            if (!rolling) {
                // 垂直尾翼。ここの空力全般と同じ動圧で弱まるので、ホバリング中の機体が、ほとんど存在しない
                // 飛行経路へ引き回されることはない。
                double aerodynamic = Math.min(pressure, AUTHORITY_CEILING);

                weathervaneYaw = (float) (flow.dot(right) * handling.weathervane() * aerodynamic / damping);

                // そして胴体の横飛び嫌い。これも同様に薄れていく。固定翼機では決して薄れない。横に飛べと
                // 要求されないからだ。ヘリは常時それを要求されるし、拒めばヘリの価値の半分が失われる。
                motion = motion.subtract(right.scale(motion.dot(right) * wing.lateralDrag()
                        * Mth.clamp(pressure, 0.0, 1.0)));
            }

            // ホバリングは滑走ではない。歩行速度では空力は何も効かないので、これが無いと横へ押された機体は
            // 何かに当たるまで流れ続ける。速度が乗るにつれて手放す。さもなければホバリングではなくパーキング
            // ブレーキになる。
            //
            // 見た目より弱く設定する必要があり、その理由は記しておく価値のある罠だ。速度と共に増えてから薄れる
            // ので、帯域の途中——hover_drag の1/4×帯域——で頂点を持つ。その頂点は、機体がどこかへ行く前に越え
            // させられる壁になる。大きく取ると位置保持ではなく閾値になり、穏やかな前進操作ではまったく何も起き
            // ず、ある点を超えた途端ヘリが飛び出す。頂点を、誰かが意図的に使う最小の傾斜より下に保てば、壁は
            // 床下という本来あるべき場所に収まる。
            //
            // 帯域も力も水平だけで測る。位置保持が引き止めている物は横流れであり、上下は既に disc_drag が
            // 受け持っているからだ。合成速度で測っていた頃、この2行はホバリングを壊す正のフィードバックの
            // 半分だった——{@link #rotorLift} の注記参照。降下は毎回この帯域の何倍も速いので、進入中は位置
            // 保持が丸ごと消えており、パイロットが最も欲しい所——着陸地点の真上——で機体は流れるに任された。
            double band = Math.max(rotor.translationalSpeed() * HOVER_BAND, 1.0E-4);
            double slow = Mth.clamp(1.0 - horizontalSpeed(motion) / band, 0.0, 1.0);

            forces = forces.add(new Vec3(motion.x, 0.0, motion.z)
                    .scale(-rotor.hoverDrag() * turning * slow));
        } else {
            this.angleOfAttack = 0.0F;
        }

        // 車輪がまだ支えている機体の割合。上のサイクリックゲートは1tick遅れでこれを読むが、誰にも見えない
        // 1tickであり、ローターを2度計算せずに済む。
        this.weightOnWheels = (float) Mth.clamp(1.0 - (disc + lift) / burden / GRAVITY, 0.0, 1.0);

        // ペダルは機体の上軸ではなく鉛直軸で回す。機体軸で振ると、前傾したディスクが旋回の外側へ傾いて残り、
        // 右へ振ったヘリが左へバンクしていた。Attitude.turn 参照。
        this.applyBodyRotation(this.rollVelocity, this.pitchVelocity, 0.0F);
        this.setAttitude(Attitude.turn(this.attitude,
                this.yawVelocity + weathervaneYaw + nosewheel + torqueYaw));
        this.deltaRotation = Mth.wrapDegrees(this.getYRot() - previousYRot);
        motion = motion.add(forces.scale(1.0 / burden)).add(0.0, -GRAVITY, 0.0);

        if (rolling) {
            motion = this.groundTick(motion, false);
        }

        if (wing.maxSpeed() > 0.0F && motion.length() > wing.maxSpeed()) {
            motion = motion.normalize().scale(wing.maxSpeed());
        }

        this.setDeltaMovement(motion);
    }

    /**
     * ホバリングのキーを押している間、サイクリックが要求する角速度（ピッチ, ロール）。
     *
     * <p>止めるという操作は、実機では2段階だ。流れている向きの逆へディスクを傾け、速度が抜けるのを待ち、
     * 抜けきる前に水平へ戻す。戻すのが早ければ流れが残り、遅ければ逆へ動き出す。キーボードでは「少し戻して
     * 待つ」が上手くやれない——キーは押し切りか非押下しかないからだ（サイクリックが離した位置に留まる理由と
     * 同じ問題の裏側で、{@code rotorFlightTick} の注記参照）。だからここは、その一連を機体にやらせる。
     *
     * <p>やっていることは「速度を姿勢に写す」だけである。今の水平速度を機体の前後・左右成分に分け、その大きさ
     * に比例した傾きを<em>逆向きに</em>要求する。速いほど深く傾き、遅くなるにつれ浅くなり、止まれば水平。
     * だから戻すタイミングを誰も決めなくてよく、行き過ぎれば符号が反転して自分で引き戻す。
     *
     * <p><b>力を足していない。</b> ここが出すのは姿勢の要求だけで、機体を止めるのは今までどおり傾いた
     * ディスクだ。だから見えている姿勢と減速は必ず一致する——止まるヘリは水平のまま滑るのではなく、ちゃんと
     * 起こして止まる——し、傾けられない状況（接地中、ローターが回っていない、燃料切れ）では何も起きない。
     *
     * @param motion 今の速度。水平成分だけを読む
     * @param tilt この機体が自分に許している傾き（度）。要求はここで頭打ちになる
     */
    private Vec2 hoverStop(AircraftDefinition.Handling handling, Vec3 motion, float tilt) {
        Vec3 nose = this.getNoseVector();
        Vec3 right = Attitude.right(this.attitude);
        // 機首と右手を水平面へ落とす。傾いている機体でも「前」は水平の前だ——止めたい速度が水平なので。
        double noseFlat = Math.sqrt(nose.x * nose.x + nose.z * nose.z);
        double rightFlat = Math.sqrt(right.x * right.x + right.z * right.z);

        if (noseFlat < 1.0E-4 || rightFlat < 1.0E-4) {
            return Vec2.ZERO;
        }

        double forward = (motion.x * nose.x + motion.z * nose.z) / noseFlat;
        double lateral = (motion.x * right.x + motion.z * right.z) / rightFlat;

        // 前進していれば機首上げ、右へ流れていれば左バンク。Minecraft の仰角は機首下げが正なので、比較する
        // 現在値は符号を反転する。バンクは右翼下げが既に正。
        float wantPitch = (float) Mth.clamp(forward * STOP_TILT, -tilt, tilt);
        float wantRoll = (float) Mth.clamp(-lateral * STOP_TILT, -tilt, tilt);

        return new Vec2(
                Mth.clamp((wantPitch + this.getXRot()) * STOP_GAIN,
                        -handling.pitchRate(), handling.pitchRate()),
                Mth.clamp((wantRoll - this.getRoll()) * STOP_GAIN,
                        -handling.rollRate(), handling.rollRate()));
    }

    /**
     * ローターの引き（ブロック/tick^2）。ヘリの揚力の全て。
     *
     * <p>インラインではなくここで算出するのは、計器が飛行モデルと同じ値を問えるようにするため。必要な物は全て
     * 同期済みか全側で同一に算出されるので、答えは物理を回しているかどうかに依存しない。
     *
     * <p>中の並進項は、ホバリング中のローターが既に下へ叩いて使い終わった空気を打っている状態を表す。機体を
     * 前進させれば各ブレードが手つかずの空気に届き、同じコレクティブでより多くの揚力が出る。垂直に浮けないほど
     * 重い機体でも地上滑走からなら飛び立てることが多い理由であり、離陸最初の数秒が「足場を見つけている」ように
     * 感じられる理由だ。
     *
     * <p><b>並進揚力は水平速度で測る。合成速度ではない。</b>ブレードが手つかずの空気へ届くのは機体が横へ
     * 動いたときであって、上へ動いたときではない——吹き下ろしは上昇する機体に付いて来る。合成速度で測って
     * いた頃、これはホバリングを壊す正のフィードバックの残り半分だった。わずかな流れが並進揚力を呼び、
     * 揚力が上昇を呼び、その上昇速度が今度は自分で並進揚力を名乗り、同時に上の位置保持の帯域を追い出す。
     * サイクリックを1tick叩いただけ（0.49度）の機体が、60秒で 9.5 km/h まで流れながら 83 ブロック上昇して
     * いた。今は 0.8 km/h と 2 ブロックで落ち着く。前進飛行はどちらでも同じだ——並進項は 14 km/h で頭打ち
     * になるので、飛んでいる機体は元から上限に張り付いている。
     */
    private double rotorLift(AircraftDefinition.Rotor rotor, Vec3 motion) {
        return this.discPerCollective(rotor, motion) * Mth.clamp(this.thrustLevel, 0.0F, 1.0F);
    }

    /**
     * コレクティブを動かす。要求されているのはレバーの位置ではなく<b>高度</b>だ。
     *
     * <p>シフトで上がり、コントロールで下がり、離せばその高度に留まる。以前は同じ2キーがレバーそのものを
     * 上下させていたが、ヘリのレバーは「そこに置けば高度が決まる」物ではない——ホバリングに要るコレクティブは
     * 重さと空気密度で動く。UH-60 は地上で 63%、高度136で 95%、高度237ではもう全開でも浮かない。つまり
     * パイロットは、上がるたび下がるたびに新しい釣り合いを手探りすることになり、目を離した機体は必ず静かに
     * 昇るか沈むかしていた。ヘリを飛ばす作業がその手探りで埋まっていた。
     *
     * <p>だから釣り合いはこちらで解く。上の {@link #discPerCollective} に「今の空気・回転数・地面効果で
     * コレクティブ1あたりどれだけ引けるか」を訊けば、要るレバーの位置は重さを割るだけで出る（{@code hover}）。
     * パイロットの指が乗るのはその上に足す<b>昇降率</b>の方だ。
     *
     * <p><b>飛行モデルは何も緩めていない。</b> ここが出すのは 0〜1 のレバー位置であり、その先は今までどおり
     * ローターが引き、ディスク抗力が上昇率を頭打ちにし、空気が薄ければ全開でも足りない。高い所で全開のまま
     * 沈んでいくヘリは、以前とまったく同じ理由で沈む——違いは、パイロットがその全開を自分で見つけなくて
     * よくなったことだけだ。
     *
     * <p><b>接地中は下げる。</b> 車輪が支えている間は上下速度が常に0なので、釣り合いを解く相手がいない。
     * ここでレバーを保持すると、着陸した機体が着陸時のコレクティブのまま飛び上がる。実機の着陸後と同じく、
     * レバーは下がりきる。上げの指令があればそこから上がり、揚力が重さを超えた時点で浮く。
     */
    private void trimCollective(AircraftDefinition definition, AircraftDefinition.Rotor rotor, Vec3 motion) {
        float rate = Mth.clamp(definition.engine().throttleRate(), 0.001F, 1.0F);
        float command = this.input.throttle();

        // 背面ではディスクが下へ押すのでレバーを抜く。起こしたら、その場の高度を覚え直す。
        if (!this.onGround() && this.getLiftVector().y < 0.0) {
            this.holdAltitude = Double.NaN;
            this.setThrottle(this.throttle - Math.min(this.throttle, rate));

            return;
        }

        // 誰も操作していない機体は自分で高度を保たない。レバーは tick 側が少しずつ下げる（無人機は置かれたまま）。
        // AI は操作している。
        if (this.getAviator() == null && !this.isBot()) {
            this.holdAltitude = Double.NaN;

            return;
        }

        double per = this.discAtFullRotor(rotor, motion);
        // ディスクが傾いているぶん、上向きに使える分は減る。バンクしたまま高度を保つには引き起こす——実機で
        // パイロットがやることであり、ここでは機体がやる。
        double upward = Math.max(this.getLiftVector().y, LEAST_UPRIGHT);
        double hover = per <= 1.0E-9 ? 1.0 : GRAVITY * this.getBurden() / upward / per;

        // 接地中は釣り合いを解く相手がいない。車輪が支えている間、上下速度は指令が何であれ0だからだ。だから
        // ここだけは高度ではなくレバーの位置を直接置く。
        //
        // 手を離していれば、浮く手前。0にしないのは2つ理由がある——尾輪はコレクティブから操向の力をもらうので
        // レバーを抜いた機体は地上で向きを変えられないし、離陸のたびに下限から釣り合いまで数秒かけて上げ直す
        // ことになる。浮かない値に置いておけば、車輪は荷重を持ったまま、シフト1つで即座に上がる。
        //
        // 下げのキーはそこからさらに抜き切る。地上でそれを押すのは「もっと降りたい」ではなく「畳みたい」だ。
        if (this.onGround() && command <= 0.0F) {
            double parked = command < 0.0F ? 0.0 : hover * ON_WHEELS;

            this.holdAltitude = Double.NaN;
            this.setThrottle(this.throttle + (float) Mth.clamp(parked - this.throttle, -rate, rate));

            return;
        }

        double want;

        if (command != 0.0F) {
            // 指が乗っている間は高度を覚えない。離した所が新しい高度になる。
            this.holdAltitude = Double.NaN;
            want = command * (command > 0.0F ? CLIMB_RATE : SINK_RATE);
        } else {
            if (Double.isNaN(this.holdAltitude)) {
                this.holdAltitude = this.getY();
            }

            // 保持は速度ではなく高度に対して掛ける。上下速度だけを0に保つと、風でも旋回でも押された分が
            // そのまま残り、機体は「今の高度」ではなく「押された後の高度」を守ることになる。
            want = Mth.clamp((this.holdAltitude - this.getY()) * HOLD_GAIN, -HOLD_RATE, HOLD_RATE);
        }

        double target = hover + (want - motion.y) * TRIM_GAIN;

        // レバー自体の速さは機体の物のまま。目標へ跳ばず、実機のコレクティブと同じ速さで動く。
        this.setThrottle(this.throttle + (float) Mth.clamp(target - this.throttle, -rate, rate));
    }

    /**
     * コレクティブ全開1に対するローターの引き（ブロック/tick^2）。
     *
     * <p>{@link #rotorLift} からレバーの位置だけを抜いた物。分けてあるのは、レバーを<em>逆算</em>する側が
     * あるからだ——{@link #trimCollective} は「今この空気・この回転数・この重さでホバリングするのに要る
     * コレクティブ」を知る必要があり、それは重さをこの値で割れば出る。飛行モデルと逆算が同じ1本の式を読む
     * ので、両者が食い違うことはない。
     */
    private double discPerCollective(AircraftDefinition.Rotor rotor, Vec3 motion) {
        return this.discAtFullRotor(rotor, motion) * this.rotorSpeed * this.rotorSpeed;
    }

    /**
     * 同じ物を、ローターが規定回転に達しているものとして。
     *
     * <p>{@link #trimCollective} が釣り合いを解くのに読むのはこちらだ。今の回転数で解くと、始動直後——
     * まだ回転が上がりきっていない間——の「ホバリングに要るコレクティブ」は無限大に近い値になり、レバーは
     * 端まで張り付く。そして回転が揃った瞬間、その端のレバーで機体が跳ね上がる。回転はどのみち数秒で揃うし、
     * 揃うまでの間に機体が知りたいのは「回った後にどこへレバーを置くか」の方だ。
     */
    private double discAtFullRotor(AircraftDefinition.Rotor rotor, Vec3 motion) {
        double translational = 1.0 + rotor.translationalLift() * Mth.clamp(
                horizontalSpeed(motion) / Math.max(rotor.translationalSpeed(), 1.0E-4F), 0.0, 1.0);

        return rotor.lift() * this.airDensity() * translational * this.groundEffect();
    }

    /** 速度の水平成分（ブロック/tick）。ローターが「どこかへ行っているか」を問う所はここを読む。 */
    private static double horizontalSpeed(Vec3 motion) {
        return Math.sqrt(motion.x * motion.x + motion.z * motion.z);
    }

    /**
     * 機体が姿勢を保持してよい角度を、どれだけ超えたか（度）。その角度内——ヘリが生涯を過ごす範囲——では0。
     * 戻り値は符号付きなので、指令角速度から引けばディスクは近い側の経路で戻る。
     */
    private static float overTilt(float angle, float limit) {
        return angle - Mth.clamp(angle, -limit, limit);
    }

    /**
     * この機体は今、飛ぶのではなく地上を転がっているか。
     *
     * <p>車輪が地面に着いていて、脚が出ていて、燃料があり、そして<b>レバーが地上の範囲にある</b>とき。
     * レバーを開けた機体は滑走しているのであってタキシングしていない——{@link #TAXI_BAND} がその境目で、
     * 越えた瞬間にレバーは速度ではなく推力に戻る。
     *
     * <p>回転翼機には無い。あちらのシフトは高度を要求するレバーであって出力の表明ではないし
     * （{@link #trimCollective}）、車輪で転がるより浮いた方が速い。
     */
    private boolean taxiing(boolean rolling) {
        return this.wheeled(rolling) && this.thrustLevel <= TAXI_BAND;
    }

    /**
     * 車輪が地面を掴んでいるか。前輪操舵が効く条件で、こちらは出力を問わない。
     *
     * <p><b>スロットルを要求しない。</b>以前は前輪の切れ角にスプール済み推力を掛けており、レバーを下限に
     * 置いた機体はその場で向きを変えられなかった——「油圧はエンジンから取る」という理屈だったが、実際に
     * 起きるのは「アイドルでは曲がれない」であり、それは駐機場で最も曲がりたい状態そのものだ。回っている
     * エンジンがあれば前輪は回る。燃料が尽きた機体だけが例外で、そこは {@code isOutOfFuel} が見る。
     *
     * <p>離陸滑走の間も曲がれる。前輪が仕事を手放すのは速度に対してであって、レバーの位置に対してでは
     * ない——{@link #nosewheel} の {@code steer_fade} がそれを担う。
     */
    private boolean wheeled(boolean rolling) {
        return rolling && this.gearProgress > 0.5F && !this.isOutOfFuel();
    }

    /**
     * 前輪の切れ角（度/tick）。ペダルと操舵ハンドルの2つが同じ車輪を回す。
     *
     * <p>ペダル（Q/E）がそのまま前輪へ行く。飛んでいる間は方向舵を蹴るのと同じキーで、地面の上では車輪を
     * 切る——空中と地上で意味が変わるが、同時に意味を持つことは無い。
     *
     * <p>速度で薄れる（{@code steer_fade}）。高速でも噛む前輪は、機体を滑走路に沿わせるどころか外へ放り
     * 出してしまう。
     */
    private float nosewheel(AircraftDefinition.Undercarriage gear, double speed, boolean wheeled) {
        if (!wheeled) {
            return 0.0F;
        }

        // 速度で薄れるのは従来どおり。ただし薄れ始める速度には下限を置く。ファイルの steer_fade が語っている
        // のは滑走路の高速域で、回転翼機はそこを 0.2（14 km/h）と書いている——ホバータキシーしか想定して
        // いなかった頃の値だ。そのままでは、車輪で走り出したヘリが走り出した瞬間に曲がれなくなる。
        // 前輪は向きを変えるのではなく進む向きを変える。切った車輪が機体を回せるのは転がった距離の分だけなので、
        // 回る速さは速度に比例し、止まった機体はその場では回らない。タキシングの上限速度でファイルの値に届く。
        float rolled = (float) Math.min(speed / TAXI_SPEED, 1.0);

        return this.input.yaw() * gear.steerRate() * rolled * grip(speed, Math.max(gear.steerFade(), TAXI_GRIP));
    }

    /** その速度で前輪に残っている効き。速度とともに手放す——高速でも噛む前輪は機体を滑走路の外へ放り出す。 */
    private static float grip(double speed, double fade) {
        return (float) Mth.clamp(1.0 - speed / Math.max(fade, 1.0E-3), 0.0, 1.0);
    }

    /**
     * 地上をスロットルで転がる。レバーの位置がそのまま速度になる。
     *
     * <p>キーは増えない。<b>進めるのはスロットル、曲げるのはペダル</b>——飛んでいる時と同じ2つで、意味だけが
     * 地面の上では素直になる。レバー {@link #TAXI_BAND} までが 0〜30 km/h に対応し、そこを超えたレバーは
     * 従来どおりの推力に戻るので、離陸滑走はレバーを開けるだけで始まる。
     *
     * <p><b>減速はしない。</b>ここが押すのは目標速度に足りない分だけで、超えている間は何もしない。走り過ぎた
     * 機体を止めるのはブレーキ（{@code air_brake}）と車輪の転がり抵抗の仕事だ。レバーを絞れば目標は下がるが、
     * そこへ引き戻す力は無い——地上の乗り物としてはそれが正しい手応えで、実機のパイロットも同じ理由で
     * ブレーキを踏む。
     *
     * @param ground 摩擦を通した後の水平速度
     * @param forwards 機首の水平方向（単位ベクトル）
     */
    private Vec3 taxi(Vec3 ground, Vec3 forwards) {
        double want = TAXI_SPEED * Mth.clamp(this.thrustLevel / TAXI_BAND, 0.0F, 1.0F);
        double gap = want - ground.dot(forwards);

        if (gap <= 0.0) {
            return ground;
        }

        return ground.add(forwards.scale(Math.min(TAXI_ACCEL, gap)));
    }

    /**
     * 脚が出ている間、昇降舵が機首上げ指令をどれだけ実際に出せるか。
     *
     * <p>ローテーション速度の少し手前まではまったく0で、そこから滑走の終盤にかけてフェードインする。閾値を
     * 越えた瞬間に跳ね上がるのではなく機首が軽くなる形にするためだ。結果はパイロットが期待する離陸になる。
     * 加速し、機体が軽くなるのを感じ、機首をそっと上げ、飛び立つ——歩行速度で尾部を接地させて機体を立てるのでは
     * なく。
     */
    private float rotationAuthority(AircraftDefinition.Wing wing, double speed) {
        float rotate = wing.effectiveRotateSpeed();

        if (rotate <= 0.0F) {
            return 1.0F;
        }

        double band = rotate * ROTATION_FADE;

        return (float) Mth.clamp((speed - (rotate - band)) / band, 0.0, 1.0);
    }

    /**
     * 機体が地面に接するはずの部位が車輪かどうか。
     *
     * <p>脚が出ていて、その上で機体が正立していること。既に接地しているかどうかは一切問わない。それが降着装置が
     * 機体を保持している形態であり、車輪があることから導かれる3つの事柄——形状が当たらず擦り抜ける物、箱が
     * ぶつからず乗り上げる物、機体が滑走路へ押さえ付けられているか——すべての背後にある唯一の問いだ。3つは同じ
     * 問いでなければならない。形状は通れて箱は通れない縁石は、何も無い所に建った壁になる。
     *
     * <p>{@code onGround} を意図的に使わない。あのフラグは直前の衝突の残りかすで、滑走路上で true になるのは
     * {@link #groundTick} が車輪を地面へ押し込んでいるからにすぎない。ここで参照すると降着装置がそれに合わせて
     * 出たり消えたりしてしまう。
     */
    private boolean onWheels() {
        return this.gearProgress > 0.5F && this.getLiftVector().y > UPRIGHT;
    }

    /**
     * 機体がぶつからず乗り越える段差の高さ。
     *
     * <p>脚が出ているときのみ。脚を上げた空中では何も乗り越えないし、胴体着陸には乗り越える車輪が無い。脚が出て
     * いれば、これが降着装置と壁の違いになる——当たり判定は差し渡し6ブロックの正方形の箱1つなので、これが無いと
     * その下のどこかにある1ブロックの縁が正面衝突になる。しかも機体は飛ぶために自身の墜落速度を超えねばならない
     * ので、完全に平坦でない地面からの離陸は毎回その衝突で致命的になっていた。
     *
     * <p>機体形状が擦り抜けるのと同じ線であり、理由も同じ——{@link #onWheels} 参照。車輪が何かに接地しているかを
     * 問わなくても失う物は無い。バニラがこれを参照するのは移動が止められ、機体が地上に立っているか降りてきている
     * ときだけなので、これが加えるのは「脚を出した接地時に、当たった縁石で急停止せず乗り上げる」ことだけだ。段差
     * より高い物はここへ来る前に {@link #limitToShape} が移動から取り除いている。
     */
    @Override
    public float maxUpStep() {
        return this.onWheels() ? this.getStats().landingGear().climbHeight() : 0.0F;
    }

    /**
     * 機体を自機軸周りに回す。姿勢が2つの角度ではなく回転なので、ここにクランプすべき物は無く、機体が向けない
     * 方向も無い。宙返りも背面ロールも、垂直越えも、折り返しを起こさずにこなす。
     *
     * @param roll 機首軸周りの角速度。右が正
     * @param pitch 翼軸周りの角速度。機首上げが正
     * @param yaw 機体垂直軸周りの角速度。機首右が正
     */
    private void applyBodyRotation(float roll, float pitch, float yaw) {
        this.setAttitude(Attitude.rotate(new Quaternionf(this.attitude), roll, pitch, yaw));
    }

    /**
     * 主翼が最も強く引く角度で機体を保持し、パイロットがそこを通り越して引き切るのを防ぐ。
     *
     * <p>昇降舵は、主翼が飛行経路を追えるより数倍速く機首を振れる。放置すると、強く引いたパイロットは0.3秒で
     * 失速角に達し、旋回ではなく落下することになる。きつい旋回を要求したことへの報いとしてはひどい。よって迎角が
     * 限界に近づくにつれ操縦桿をフェードアウトさせる。悪化させる方向のみで、荷重を抜く操作は常に許可され、逆へ
     * 引く操作も許可される。
     *
     * <p>結果は限界のすぐ下に落ち着く。そこがまさに最小旋回半径の点だ。
     */
    private float limitToWing(float commanded, double lifting) {
        AircraftDefinition.Handling handling = this.getStats().handling();
        AircraftDefinition.Wing wing = this.getStats().wing();

        // 滑走路上では働かせない。地上を転がっている間、迎角は単に機体が座っている角度であり、離陸に必要な
        // 機首上げは失速角の大半を占める。それを失速の予兆と読むリミッターは、パイロットが機体に必要な唯一の
        // ことを要求したまさにその瞬間に操縦桿を殺し、離陸は「上げることを許されなかった機首に主翼が追い付くの
        // を延々と待つ作業」になる。
        if (this.onGround()) {
            return commanded;
        }

        // 主翼が失速する角度。ファイルがそこで保持したい場合に使う。未設定——{@code alpha_limit} が1——なら、
        // 他に制限の無い機体は従来通り失速を越えて飛べる。
        float limit = handling.alphaLimit() < 1.0F
                ? wing.stallAngle() * handling.alphaLimit()
                : Float.MAX_VALUE;

        // ここには荷重によるリミッターも居た。速いほど許される迎角を下げ、{@code max_g} に達する角度で操縦桿を
        // フェードアウトさせる物で、意図的に外してある。
        //
        // 理屈は正しかったが、操縦席では「引いたのに機体が戻される」としか読めなかった。速度が上がるほど許され
        // る角度は下がるので、パイロットが最も強く引きたい瞬間——速い機体できつい旋回に入る瞬間——にちょうど
        // 操縦桿が抜ける。しかも抜ける理由は画面のどこにも出ない。荷重計だけが理由を知っていて、それは数字が
        // 動くだけの1行だ。守られていることが分からない保護は、故障と区別が付かない。
        //
        // 過荷重そのものは今も存在する。{@link #checkStructuralLoad} が機体を歪ませるので、引き切れば主翼は
        // 外れる。違いは、それがパイロットの選択の結果になったことだ——リミッターは選ばせずに防いでいた。
        // 迎角リミッター（上の {@code alpha_limit}）は残してある。あちらが防ぐのは失速であって荷重ではなく、
        // 失速は「引いたのに曲がらない」であって「引いたのに戻される」ではない。
        if (limit >= Float.MAX_VALUE || limit <= 0.0F || commanded * this.angleOfAttack <= 0.0F) {
            return commanded;
        }

        float bite = limit * ALPHA_LIMITER_BITE;
        float over = (Math.abs(this.angleOfAttack) - bite) / Math.max(limit - bite, 1.0E-3F);
        float limited = commanded * Mth.clamp(1.0F - over, 0.0F, 1.0F);

        // そしてリミッターは、揚力系が引き受けた荷重の割合に応じて道を譲る。真上へ上がる機体は自分の気流を真上
        // から受けるので主翼は迎角90度を読み、主翼の失速を防ぐために存在するリミッターは機首下げを一切許さなく
        // なる。垂直上昇で唯一意味のある操作がそれなのに、だ。ホバリングは主翼で飛んでいるわけではなく、そこに
        // 守るべき物は何も無い。
        return (float) Mth.lerp(lifting, limited, commanded);
    }

    /**
     * {@link #G_LIMIT} を超えない機首上げ角速度の上限（度/tick）。飛行経路が G_LIMIT で曲がる速さに、その G を
     * 出す迎角までの残りを足したもの。失速角でも G_LIMIT に届かない速度では制限しない。
     */
    private float gLimitedPitchRate(Vec3 velocity, double density) {
        double speed = velocity.length();
        AircraftDefinition.Wing wing = this.getStats().wing();
        // 主翼が G_LIMIT を出すのに要る揚力係数。密度は掛けない——計器の G（getLoadFactor）と揃える。
        double needed = G_LIMIT * GRAVITY
                / (wing.lift() * this.sweepLift() * Math.max(speed * speed, 1.0E-8));
        float low = 0.0F;
        float high = wing.stallAngle();

        if (wing.liftCoefficient(high) + this.flapCamber(wing, high) <= needed) {
            return Float.MAX_VALUE;
        }

        for (int i = 0; i < 12; i++) {
            float middle = (low + high) * 0.5F;

            if (wing.liftCoefficient(middle) + this.flapCamber(wing, middle) > needed) {
                high = middle;
            } else {
                low = middle;
            }
        }

        // 実際の揚力は密度倍なので、経路が曲がる速さもそれで見る。
        double path = Math.toDegrees((G_LIMIT * density - this.getLiftVector().y) * GRAVITY / speed);

        return (float) Math.max(path + low - this.angleOfAttack, 0.0);
    }

    /**
     * パイロットが設計耐Gを超えて引いた場合に機体を歪ませる。見ている側で適用する。操縦クライアントは自分が
     * 回している空力から算出し、サーバーは姿勢と移動距離から改めて算出するので、損傷は通知に依存しない。
     */
    private void checkStructuralLoad(Vec3 velocity) {
        float limit = this.getStats().airframe().maxG();

        if (limit <= 0.0F || this.level().isClientSide) {
            return;
        }

        // 大きさで見る。主翼は押し込みでも同じだけ曲がる——実機の負側の制限が正側より小さいのは
        // 構造ではなく人間の都合が先に来るからで、ここで区別する物は無い。符号は getLoadFactor 参照。
        float load = Math.abs(this.getLoadFactor(velocity));

        // 十分強く十分長く引けば、撃ち落とされるのを待たずに空中で主翼が外れる。
        if (load > limit && this.wound((load - limit) * OVER_G_DAMAGE)) {
            this.crash();
        }
    }

    /**
     * 接地中の処理。機体前後方向の転がり摩擦、横方向のスクラブ、ブレーキ、そして降着装置が許す姿勢。
     *
     * <p>タイヤは一方向へ転がり、直交方向へは擦れる。その差こそが、機体が滑走路上を滑り回らずに真っ直ぐ走る理由
     * の全てだ。以前のように地上速度を両方向へ均等に減衰させると、車輪の上の機体は氷上の機体のような振る舞いに
     * なる。
     *
     * <p>両方の値をタイヤに残る荷重で拡縮する。摩擦はそれを支える荷重を通して働くので、主翼が機体重量を受け持つ
     * につれ車輪はグリップを失い、離陸滑走は空中へ踏み出す瞬間まで食い付くのではなく終盤で軽くなる。
     *
     * <p>意図的に<em>入れていない</em>のが主脚周りの回転だ。実機は主脚を軸に回転し、機首が上がるにつれ重心が
     * 上がる。だがエンティティの箱は軸整列で傾かないので、その回転が滑走路へ押し込む物も、補正すべき物も無い。
     * それでも上昇分を足すと、入れないより悪くなる——主翼が作っていない鉛直速度なので、機首上げ動作自体が機体を
     * 持ち上げ、重力が地面へ落とし戻す。回転ではなくバウンドに見える。1秒ほどかけて機首が上がり、それに伴って
     * 主翼が荷重を受け持つ、というのが持つ価値のある効果の全てで、その両方はここで本物だ。
     */
    private Vec3 groundTick(Vec3 motion, boolean taxiing) {
        if (this.onBelly()) {
            return this.bellyTick(motion);
        }

        // 姿勢を決めるのはパイロットではなく車輪であり、車輪が載っているのは地面だ。翼は地面に沿い、機首はその
        // 線から尾部が許す最大の機首上げまでのどこかに収まる。
        Slope slope = this.groundSlope();
        float surface = -slope.pitch();

        // 降着装置そのものが持っている機首上げ。前輪式は0で、車輪は模型の姿勢のまま地面に並ぶ。尾輪式は
        // <em>立っているだけで</em>機首を上げており、水平に置けば尾輪が宙に浮く。地面の傾きに足すので、坂の
        // 上でも三点が地面に着く。Undercarriage#groundStance 参照。
        float stance = this.getStats().landingGear().groundStance();
        float rest = surface - stance;

        // パイロットが保持している機首上げ。地面そのものの傾きではなく、そこからどれだけ引き起こしているかだ。
        // 差を取らないと、上り坂に立っているだけの機体が「もう引き起こし済み」と読まれ、坂の上では機首が上がら
        // なくなる。
        //
        // 上限は地面から測った尾部の余裕なので、既に機首を上げて立っている機体はその分だけ残りが少ない。下限は
        // 逆に「尾を持ち上げて水平まで」——尾輪式が滑走中にやることで、前輪式（stance が0）では 0 のまま、
        // つまり以前の範囲そのものになる。
        float rotation = Mth.clamp(this.getXRot() - rest, -(GROUND_PITCH_LIMIT - stance), stance);

        // 機首上げを保持するのは、パイロットが実際に引いている間だけ。「入力がちょうど0か」ではなく「引いて
        // いるか」を問う。マウスで飛ばす機体の舵はちょうど0になることがほぼ無く、0との比較では一度上がった機首が
        // 滑走の残り全部にわたって上がったままになる。
        if (this.input.pitch() <= 0.0F) {
            rotation = approach(rotation, 0.0F, 2.0F);
        }

        this.settleOnGear(rest + rotation, slope.bank(), motion);

        AircraftDefinition.Undercarriage gear = this.getStats().landingGear();

        double along = this.input.brake() ? gear.brakeFriction() : gear.rollingFriction();
        double across = gear.lateralFriction();

        // タイヤに残る荷重を通してのみ働く。車輪に荷重が無ければ擦る物も無い。主翼が機体全体を支えている状態
        // では、行き先について地面に発言権は無い。
        along = Mth.lerp(this.weightOnWheels, 1.0, along);
        across = Mth.lerp(this.weightOnWheels, 1.0, across);

        Vec3 heading = this.getNoseVector();
        Vec3 forwards = new Vec3(heading.x, 0.0, heading.z);
        Vec3 ground = new Vec3(motion.x, 0.0, motion.z);

        if (forwards.lengthSqr() > 1.0E-8) {
            forwards = forwards.normalize();

            Vec3 sideways = new Vec3(-forwards.z, 0.0, forwards.x);

            ground = forwards.scale(ground.dot(forwards) * along)
                    .add(sideways.scale(ground.dot(sideways) * across));

            if (taxiing) {
                ground = this.taxi(ground, forwards);
            }
        } else {
            // 真上か真下を向いている。車輪が意見を持つ状況ではない。0で割らず、均等に減速させる方へ倒す。
            ground = ground.scale(along);
        }

        // そして車輪は滑走路へ押し付け続ける。ちょうど0に落ち着かせると——沈下中の機体を0でクランプするとそう
        // なる——機体は完全に水平な線に沿って移動しようとし、下に何も出会わず、バニラは「何の上にも立っていない」
        // と結論する。onGround は次のtickで消え、その次のtickで重力が機体を地面へ落とすと戻り、離陸滑走の間ずっと
        // その明滅を続ける。そこにぶら下がる全て——タイヤのグリップ、水平化、とりわけ降着装置が乗り越えてよい
        // 段差——も一緒に明滅するので、本来なら真っ直ぐ乗り越える縁石が1tickおきに壁になる。それだけで1ブロック
        // が機体を急停止させうる。これはそれを防ぐためにある。
        //
        // 車輪が支える荷重の1tick分だけで、それ以上ではない。床がそれを受け止めればそれで足りる。これより重く
        // すると降下率として読まれ始め、detectCrash が滑走を滑走と呼ばなくなる——TOUCHDOWN_SINK 参照。
        //
        // 接している物が車輪である間のみ。胴体着陸では押し付ける先が無いし、そこでの接地は依然として「到達」だ。
        double onto = this.onWheels() ? -GRAVITY : 0.0;

        this.checkGroundTip(ground, slope);

        return new Vec3(ground.x, Math.max(motion.y, onto), ground.z);
    }

    /**
     * 腹で滑る1tick。{@link #groundTick} の胴体着陸版。
     *
     * <p>姿勢は地面の傾きへ、尾輪式の機首上げも無しで寝かせる——脚の無い腹は模型の巡航姿勢のまま地面に着く。
     * 寄せ方は脚と同じばね（{@link #settleOnGear}）で、沈下の一撃もそのまま効く。パイロットの舵は地面に着いた
     * 腹を動かせないので、ピッチ・ロール・ヨーの角速度はここで捨てる（{@link #wingFlightTick} も同じ理由で
     * 舵を通さない）。
     *
     * <p>摩擦はタイヤのような前後と左右の差をほとんど持たない。腹は転がらないので、前へも {@link #BELLY_FRICTION}
     * で削られ、横へはそれより強く削られる。ブレーキは何も足さない。止まった機体はそこで止まり、二度と走らない
     * ——推力は {@link #wingFlightTick} が切っている。
     *
     * <p>そして車輪と同じく1tick分の重さで床へ押し付け続ける。でないと接地フラグが1tickおきに抜け、抜けた
     * tick には飛行の分岐が回る。
     */
    private Vec3 bellyTick(Vec3 motion) {
        Slope slope = this.groundSlope();

        this.pitchVelocity = 0.0F;
        this.rollVelocity = 0.0F;
        this.yawVelocity = 0.0F;
        this.settleOnGear(-slope.pitch(), slope.bank(), motion);

        Vec3 heading = this.getNoseVector();
        Vec3 forwards = new Vec3(heading.x, 0.0, heading.z);
        Vec3 ground = new Vec3(motion.x, 0.0, motion.z);

        if (forwards.lengthSqr() > 1.0E-8) {
            forwards = forwards.normalize();

            Vec3 sideways = new Vec3(-forwards.z, 0.0, forwards.x);

            ground = forwards.scale(ground.dot(forwards) * BELLY_FRICTION)
                    .add(sideways.scale(ground.dot(sideways) * BELLY_SCRUB));
        } else {
            ground = ground.scale(BELLY_SCRUB);
        }

        if (ground.lengthSqr() < BELLY_STOP * BELLY_STOP) {
            ground = Vec3.ZERO;
        }

        return new Vec3(ground.x, Math.max(motion.y, -GRAVITY), ground.z);
    }

    /**
     * 地上で向きを変えた分だけ、主脚を軸に回るよう原点をずらす水平移動。
     *
     * <p>原点のまわりに回すと機首と尾が逆へ振れ、機体がその場で独楽のように回る。実機は操向輪（前輪式なら
     * 前輪）が横へ出て、主脚の位置はほとんど動かない。主脚は原点から {@link #GEAR_BASE} だけ後ろ——尾輪式
     * では操向輪が後ろにあるので前——に見積もる。速度ではないので次の tick の頭で抜く（{@link #pivotShift}）。
     */
    private Vec3 gearPivot(float turned) {
        if (turned == 0.0F || !this.onWheels() || this.weightOnWheels <= 0.0F) {
            return Vec3.ZERO;
        }

        double width = Math.max(this.getStats().hitbox().width(), 1.0F);
        double arm = width * GEAR_BASE * (this.getStats().landingGear().steersFromBehind() ? -1.0 : 1.0);
        float now = (float) Math.toRadians(this.getYRot());
        float before = (float) Math.toRadians(this.getYRot() - turned);

        // 主脚 = 原点 − arm·前方。それを動かさないので、原点は arm·(今の前方 − 前の前方) だけ動く。
        return new Vec3(-Mth.sin(now) + Mth.sin(before), 0.0, Mth.cos(now) - Mth.cos(before))
                .scale(arm * this.weightOnWheels);
    }

    /** 車輪の下の地面が機体へ与える傾き（度）。機首上げが正、右翼下げが正。 */
    private record Slope(float pitch, float bank) {
    }

    /**
     * 降着装置の上の機体を、地面が求める姿勢へ寄せる。寄せ方はばね——脚のオレオが機体を支えている。
     *
     * <p>以前は毎 tick 目標へ一定の割合で寄せていたので、片脚から接地しても機首から落ちても機体は同じ速さで
     * 静かに水平へ戻るだけだった。ここでは姿勢の角速度を持ち、
     *
     * <ul>
     * <li><b>接地の一撃。</b> 空中から地面に着いた tick、先に地面に触れた脚（今の姿勢と地面の差で、低い側の
     * 主脚、あるいは機首上げなら主脚・機首下げなら前脚）が沈下速度を受け止め、重心のまわりに機体を回す。
     * 片翼を下げて降りた機体は残りの脚へ叩き付けられて少し行き過ぎ、機首上げで降りた機体は前脚へ落ちる。
     * 大きさは「沈下速度 × 腕の長さ ÷ 回転半径²」で、強く降りるほど強い。
     * <li><b>ばね。</b> その後は減衰の弱いばねで地面の姿勢へ戻る。段差や窪みを越えるたびに目標が変わるので、
     * 凸凹の上では機体が揺すられる。
     * </ul>
     *
     * @param targetX 目標の X 回転（Minecraft の向き。負が機首上げ）
     * @param targetBank 目標のバンク（右翼下げが正）
     * @param motion この tick の速度。接地の tick に沈下速度を読む
     */
    private void settleOnGear(float targetX, float targetBank, Vec3 motion) {
        float x = Attitude.elevation(this.attitude);
        float bank = Attitude.bank(this.attitude);
        boolean touchdown = this.tickCount - this.lastOnGear > 1;
        this.lastOnGear = this.tickCount;

        if (touchdown) {
            this.gearPitchRate = 0.0F;
            this.gearBankRate = 0.0F;

            double sink = Math.max(-motion.y, 0.0);
            double width = Math.max(this.getStats().hitbox().width(), 1.0F);
            float pitchError = targetX - x;
            float bankError = targetBank - bank;

            this.gearPitchRate = touchdownKick(sink, width * GEAR_BASE, width * PITCH_GYRATION, pitchError);
            this.gearBankRate = touchdownKick(sink, width * GEAR_TRACK, width * ROLL_GYRATION, bankError);
        }

        float damping = 2.0F * Mth.sqrt(GEAR_STIFFNESS) * GEAR_DAMPING_RATIO;
        this.gearPitchRate += (targetX - x) * GEAR_STIFFNESS - this.gearPitchRate * damping;
        this.gearBankRate += Mth.wrapDegrees(targetBank - bank) * GEAR_STIFFNESS - this.gearBankRate * damping;

        this.setAttitude(Attitude.of(this.getYRot(), x + this.gearPitchRate)
                .rotateZ((float) Math.toRadians(bank + this.gearBankRate)));
    }

    /**
     * 接地の一撃が生む角速度（度/tick）。先に触れた脚が沈下速度を受け止め、機体を地面の姿勢の側へ回す。
     * 地面との差より大きく回しはしない（行き過ぎは半分まで）。差が1度未満なら全部の脚が同時に着いたので回らない。
     */
    private static float touchdownKick(double sink, double lever, double gyration, float error) {
        if (Math.abs(error) < 1.0F || sink <= 0.0) {
            return 0.0F;
        }

        float kick = (float) Math.toDegrees(sink * lever * (1.0 + GEAR_RESTITUTION) / (gyration * gyration));

        return Math.copySign(Math.min(kick, Math.abs(error) * 1.5F), error);
    }

    /**
     * 車輪の上での横転。重心に掛かる横向きの加速度——旋回の遠心力と斜面の重力——が、主脚の輪距と重心の高さが
     * 決める限界（{@code g × 半輪距 / 重心高}、地上車両の {@link com.ashvehicles.vehicle.Tumble} と同じ式）を
     * 超えたら、外側の主脚を支点に倒れる。翼が地面を打つので、それは墜落として扱う。残骸は倒れた側へ回り始め、
     * そのまま転がる（{@link #wreckTick}）。
     *
     * <p>機体ファイルは輪距を持たないので、素の直方体の幅の4分の1を半輪距、高さの半分を重心高と見積もる。
     * 戦闘機で横 1g ほど——高速の地上旋回で初めて届く値で、普通のタキシングでは倒れない。
     */
    private void checkGroundTip(Vec3 ground, Slope slope) {
        if (!this.onWheels() || this.weightOnWheels < 0.5F || this.crashing) {
            return;
        }

        double speed = ground.horizontalDistance();
        double yawRate = Math.toRadians(Mth.wrapDegrees(this.getYRot() - this.yRotO));
        // 右旋回の遠心力は左（負）へ。右翼下げの斜面は右へ引く。
        double lateral = -speed * yawRate + GRAVITY * Math.sin(Math.toRadians(slope.bank()));
        double halfTrack = Math.max(this.getStats().hitbox().width(), 1.0F) * 0.25;
        double height = Math.max(this.getStats().hitbox().height(), 1.0F) * 0.5;

        if (Math.abs(lateral) <= GRAVITY * halfTrack / height) {
            return;
        }

        this.crashing = true;
        // 左へ倒れるなら機首の逆まわり（右側が持ち上がる）、右へなら機首まわり。
        this.tipSpin = this.getNoseVector().scale(Math.signum(lateral) * GROUND_TIP_SPIN);
    }

    /**
     * 降着装置の四隅の下の地面を読み、機体が寝るべき傾きを求める。
     *
     * <p>1本ではなく4本のプローブを使う。1本では地面がどちらへ傾いているか分からないからだ。前2本と後2本の差が
     * ピッチ、左2本と右2本の差がバンク。穴の上に張り出した隅は「無し」と読まれ両方から除外されるので、溝に車輪を
     * 出した機体は水平のまま固まらず前のめりになる。{@code GroundVehicleEntity} が履帯に対して行っているのと同じ
     * 処理であり、傾斜地に置かれた機体が水平に浮いて片側を地面へ埋めるのをやめさせるのが目的だ。
     *
     * <p>接地面は素の直方体の底面——降着装置が置かれている当の場所——を正方形として取る。ファイルに輪距や軸距は
     * 書かれておらず、そもそも読み値から求まるのは傾斜「角」なので、接地面の大きさが変えるのは角度そのものではなく
     * どれだけ広い範囲を均すかだけだ。大きい機体ほど広く読み、細かい凸凹を無視する。それは望ましい方向でもある。
     *
     * <p>読み値はそのまま採らない。呼び出し側の slerp が姿勢を毎tick一部だけ寄せるので、隅が段差を越えた瞬間に
     * 丸1ブロック変化する読み値も、機体の上では滑らかな動きになる。
     */
    private Slope groundSlope() {
        // 読む範囲は脚の並び——前脚から主脚までの長さと、主脚の輪距。素の直方体の幅をそのまま使うと、F-16 で
        // 主翼の端の外まで読み、脚の下に無い段差で機体が傾いていた。機体ファイルは脚の位置を持たないので、幅
        // から見積もる（{@link #GEAR_BASE}・{@link #GEAR_TRACK}）。
        double width = Math.max(this.getStats().hitbox().width(), 1.0F);
        double halfBase = width * GEAR_BASE;
        double halfTrack = width * GEAR_TRACK;
        float radians = (float) Math.toRadians(this.getYRot());
        Vec3 forward = new Vec3(-Mth.sin(radians), 0.0, Mth.cos(radians));
        Vec3 right = new Vec3(-forward.z, 0.0, forward.x);
        Vec3 centre = this.position();

        // 3×3 の読み値に最小二乗で平面を当てる。4隅の平均では1つの隅が段を跨ぐたびに角度が丸ごと跳ねた。
        // 平面なら1点の跳ねは9分の1に薄まり、階段の坂は坂として読める。読めなかった点は外す。
        double n = 0.0, ms = 0.0, mt = 0.0, mh = 0.0;
        double[] s = new double[9];
        double[] t = new double[9];
        double[] h = new double[9];

        for (int i = 0; i < 9; i++) {
            s[i] = (i / 3 - 1) * halfBase;
            t[i] = (i % 3 - 1) * halfTrack;
            h[i] = this.groundUnder(centre.add(forward.scale(s[i])).add(right.scale(t[i])));

            if (!Double.isNaN(h[i])) {
                n++;
                ms += s[i];
                mt += t[i];
                mh += h[i];
            }
        }

        float pitch = 0.0F;
        float bank = 0.0F;

        // 下に何も無ければ水平と読む。車輪が何にも載っていない機体が向かうべき姿勢はそれだ。
        if (n >= 3.0) {
            ms /= n;
            mt /= n;
            mh /= n;
            double ss = 0.0, tt = 0.0, st = 0.0, sh = 0.0, th = 0.0;

            for (int i = 0; i < 9; i++) {
                if (Double.isNaN(h[i])) {
                    continue;
                }

                double ds = s[i] - ms;
                double dt = t[i] - mt;
                double dh = h[i] - mh;
                ss += ds * ds;
                tt += dt * dt;
                st += ds * dt;
                sh += ds * dh;
                th += dt * dh;
            }

            double det = ss * tt - st * st;

            if (det > 1.0E-6) {
                double alongSlope = (sh * tt - th * st) / det;
                double acrossSlope = (th * ss - sh * st) / det;
                pitch = (float) Math.toDegrees(Math.atan(alongSlope));
                // 右（+t）が低ければ右翼下げ。
                bank = (float) Math.toDegrees(Math.atan(-acrossSlope));
            }
        }

        // 上限を設けるのは、読み違え1つが機体を機首で立たせないため。これを超える地形は降着装置が沿う相手では
        // なく、機体が突っ込む相手だ。
        return new Slope(Mth.clamp(pitch, -GROUND_SLOPE_LIMIT, GROUND_SLOPE_LIMIT),
                Mth.clamp(bank, -GROUND_SLOPE_LIMIT, GROUND_SLOPE_LIMIT));
    }

    /**
     * ある地点の下の地面の高さ。届く範囲に無ければ {@link Double#NaN}。
     *
     * <p>ハイトマップではなくトレースで求める。ハイトマップは格納庫の中も橋の上も知らないが、機体はその両方に
     * 立つからだ。トレースは短く——機体の上下数ブロック——接地面の内側に収まる。機体がそこに立っている以上、
     * その範囲は定義上ロード済みだ。接地中にしか呼ばれないので、{@link #heightAboveGround} が避けている「未ロード
     * の地形をtickスレッド上で生成してしまう」問題はここには無い。
     *
     * <p>車輪が乗り越えられる高さより上の読み値は捨てる。プローブは素の直方体の隅ちょうどに立つので、機体の脇に
     * 壁があればトレースはその境界面上を降りることになり、壁の天端を「車輪の下の地面」として持ち帰りうる。車輪が
     * 立てない高さの物は、機体が寝るべき地面ではない。
     */
    private double groundUnder(Vec3 where) {
        Vec3 from = new Vec3(where.x, this.getY() + GROUND_PROBE_ABOVE, where.z);
        Vec3 to = new Vec3(where.x, this.getY() - GROUND_PROBE_BELOW, where.z);
        BlockHitResult hit = WorldShape.clip(this.level(),
                new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));

        double ground = hit.getType() == HitResult.Type.MISS ? Double.NaN : hit.getLocation().y;
        double deck = Hitboxes.deckUnder(this, from, to);

        if (!Double.isNaN(deck)) {
            ground = Double.isNaN(ground) ? deck : Math.max(ground, deck);
        }

        return ground > this.getY() + this.getStats().landingGear().climbHeight() ? Double.NaN : ground;
    }

    /**
     * 自由大気中の同じ速度・同じ角度と比べて、主翼が今どれだけの揚力を出しているか。
     *
     * <p>地面近くでは主翼は自身の鏡像に対して働き、同じ角度でより多くの揚力を出す。機体が滑走路から浮き上がる
     * のに使う物であり、着陸最後の数フィートで「到達」ではなく浮くようにしている物だ。翼幅ぶんの高度で完全に
     * 消える。
     */
    private double groundEffect() {
        AircraftDefinition.Wing wing = this.getStats().wing();

        if (wing.groundEffect() <= 0.0F) {
            return 1.0;
        }

        double reach = Math.max(wing.span(), 1.0);
        double height = this.heightAboveGround();

        if (height >= reach) {
            return 1.0;
        }

        return 1.0 + wing.groundEffect() * Mth.clamp(1.0 - height / reach, 0.0, 1.0);
    }

    /**
     * 直下の物からの高度（ブロック）。
     *
     * <p>トレースせずハイトマップから読む。毎tick必要であり、地面効果が成立するにはブロック単位の精度で足りる
     * うえ、未ロードの地面の上でトレースを下ろすとトレース相手の地形を生成してしまうからだ。
     *
     * <p>チャンクはロードも生成も許さずに要求する——{@code false} の意味であり、生成途中のチャンクが null として
     * 返ることも意味する——そして高さはチャンク自身から読む。代わりにレベルへ問うのが罠だ。
     * {@code Level#getHeight} はロードを許してチャンクを取得するので、まだ無い物をtickスレッド上で黙って生成し、
     * その間サーバー全体を止める。{@code hasChunkAt} も防げない。より早い段階で存在するだけのチャンクにも true
     * を返すからだ。この機体は設計上常にtickするので、誰も訪れていない地面の上を自律飛行する機体は、高度を問う
     * ためだけに新規地形の回廊を掘ることになる。どのみちその外では答えに意味が無い。チャンクが無ければ地面効果も
     * 無く、それが高高度での真実だ。
     */
    private double heightAboveGround() {
        if (this.onGround()) {
            return 0.0;
        }

        BlockPos at = this.blockPosition();
        ChunkAccess chunk = this.level().getChunkSource().getChunk(at.getX() >> 4, at.getZ() >> 4, false);

        if (chunk == null) {
            return Double.MAX_VALUE;
        }

        return Math.max(0.0,
                this.getY() - chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, at.getX(), at.getZ()));
    }

    /**
     * ここでの空気の濃さ。ファイルの諸元が前提とする値に対する倍数。
     *
     * <p>推力も揚力もこれに対して計算されるので、上昇する機体はエンジンと主翼を同時に使い切り、無限に上らず
     * 上昇限度に落ち着く。下限を設けてあるのは、0に達する空気が上昇限度を落とし穴に変えてしまうからだ。
     */
    private double airDensity() {
        double sea = this.getStats().engine().seaLevelDensity();
        double thinning = Math.pow(2.0, -(this.getY() - DENSITY_DATUM) / DENSITY_SCALE);
        // ファイルが空気について妙な値を指定していても、下限が上限を超えてはならない。
        double floor = Math.min(THINNEST_AIR, sea);

        return Mth.clamp(sea * thinning, floor, sea);
    }

    /**
     * 機体の実速度（ブロック/tick）。どの側から問われても答える。
     *
     * <p>デルタ移動ではなくこちらを読むこと。飛行モデルを回すのは1台だけで、他のコピーが持つデルタ移動は無意味
     * だからだ。操縦側が測定し、他の側へは送られる。推測ではなく1tick遅れの同じ値だ。機体の速度を知る必要がある
     * 物——計器、兵器の初速、描画用の予測——は全てここへ来るべきだ。
     */
    public Vec3 getVelocity() {
        // サーバーでは、パイロットが操縦中の機体をここで動かす物は無い。位置はパケットで届き、それらは旧位置が
        // 記録された後、tickの合間に適用される。よってここから測るとこのtickではまったく動いておらず、実際の速度に
        // かかわらず差は完全に0になる——それが、そこから発射される全兵器の初速を黙って奪っていた。この側で正直な
        // 答えはパイロット自身の申告値だけだ。
        if (this.isControlledByLocalInstance()) {
            // ただし、遅れて届いた地面に止められた tick は「進んだ距離」が速度ではない。機体は止まっていない
            // ——次の tick も同じ速度を持って行く（{@link #flyOnThroughLateWorld} が返している）——のに、
            // 進んだ距離は0になる。その0が回廊と先読みを畳み、次の地面をさらに遅らせる。
            // deniedByLateWorld 参照。
            if (this.deniedByLateWorld.lengthSqr() > 0.0) {
                return this.deniedByLateWorld;
            }

            return this.travelled();
        }

        if (!this.level().isClientSide) {
            return this.pilotVelocity;
        }

        // 操縦していないクライアントへも、サーバーと同じ理由で送る。そこから見える動きは平滑化・予測された
        // 描画上の近似であり、計器は描画ではなく機体そのものを読むべきだからだ。
        Vector3f reported = this.entityData.get(DATA_VELOCITY);

        return new Vec3(reported.x(), reported.y(), reported.z());
    }

    /**
     * この tick でまだ回廊を引き直していなければ true を返し、引いたことにする。
     *
     * <p>{@code AircraftChunkLoader.update} は2か所から呼ばれる——機体自身の tick と、パイロットの移動報告
     * の処理だ。普段はどちらか片方が先に走り、もう片方は同じ答えを出して短絡する。だが報告は固まって届く
     * ので、詰まった直後には同じ tick に数十本が着き、その1本1本がちがう位置からちがう回廊を要求する。
     * 回廊が答えるべき問いは1tick に1つなので、最初の1本に答えて残りは断る。
     */
    boolean claimCorridorTick() {
        long now = this.level().getGameTime();

        if (this.corridorTick == now) {
            return false;
        }

        this.corridorTick = now;

        return true;
    }

    /**
     * <em>この</em>側から見えた直前1tickの移動量。他者が操縦中のサーバーでは完全に0になる。
     *
     * <p>これを必要とする物はほぼ無い。正直な答えは {@link #getVelocity()} であり、参照すべきはそちらだ。これが
     * あるのは真実を伝えてはならない唯一の相手——有人機についてサーバーが保持するデルタ移動——のためだ。それは
     * パイロットへブロードキャストされ、実値を持てば本人の飛行モデルと衝突してしまう。
     */
    private Vec3 travelled() {
        return this.position().subtract(this.xOld, this.yOld, this.zOld);
    }

    /**
     * パイロットのクライアントから毎tick、実速度の通知を受ける。
     *
     * <p>クランプする。クライアントから届き、物を投げるのに使われるからだ。制限が無ければ、送信者の好きな速度で
     * 機関砲弾を撃つ手段になってしまう。
     */
    public void setPilotVelocity(Vec3 velocity) {
        double speed = velocity.length();

        this.pilotVelocity = speed > MAX_PILOT_SPEED ? velocity.scale(MAX_PILOT_SPEED / speed) : velocity;
    }

    /**
     * 機体が現在何G を引いているか。1が水平飛行、0が無重量。設計耐Gを超えると機体が歪み始める。
     *
     * <p><b>符号を持つ。</b>正は座席へ押し付けられる向き（引き起こし）、負はベルトへ浮く向き
     * （押し込み・背面飛行・急な機首下げ）。長らく {@code Math.abs} を通して返していたので、負の側は
     * <em>一度も存在しなかった</em>——{@code PilotLoad} の赤化（負G の症状）は条件が成立しないまま
     * 書かれており、計器の G 表示も押し込みで正の数を出していた。主翼の揚力係数は迎角の符号を素直に
     * 引き継ぐので、絶対値を外すだけで正しい符号が出る。
     *
     * <p><b>大きさが欲しい所は自分で絶対値を取ること。</b>機体が壊れるのも翼端が蒸気を曳くのも
     * 向きに依らないので、{@link #checkStructuralLoad} と翼端渦はそうしている。人間の側だけが向きを
     * 区別する——上向きと下向きで、耐えられる量も症状も違うからだ（{@code PilotLoad}）。
     */
    public float getLoadFactor(Vec3 velocity) {
        double speed = velocity.length();

        AircraftDefinition.Rotor rotor = this.getStats().rotor().orElse(null);

        // ヘリにはこれを読む主翼が無いし、必要も無い。引いているのはローターが引いている分であり、ホバリング中
        // も旋回中も同じ値だ。下の主翼の値と違って全側で正直でもある——ここには飛行モデルの実行に依存する物が
        // 無いので、サーバーも見物人もパイロットと同じ答えを得る。
        if (rotor != null) {
            return (float) (this.rotorLift(rotor, velocity) / GRAVITY);
        }

        if (speed < 1.0E-4) {
            return 0.0F;
        }

        AircraftDefinition.Wing wing = this.getStats().wing();
        Vec3 flow = velocity.scale(1.0 / speed);
        float angle = (float) Math.toDegrees(Math.asin(Mth.clamp(-flow.dot(this.getLiftVector()), -1.0, 1.0)));
        double coefficient = (wing.liftCoefficient(angle) + this.flapCamber(wing, angle)) * this.sweepLift();

        return (float) (wing.lift() * coefficient * speed * speed / GRAVITY);
    }

    /**
     * 水平尾翼が機首を向ける迎角。その速度・その空気で機体の重量を支えるのに要る分（度）。
     *
     * <p>実機の水平安定板が据えられている角度に相当する。だから操縦桿から手を離した機体は、機首を落とすの
     * ではなくその高度を保つ——それがトリムの定義だ。
     *
     * <p>解いているのは1本の式でしかない。揚力＝重量、つまり
     * {@code lift * Cl * v^2 * density == GRAVITY} を {@code Cl} について解き、{@code lift_slope} で迎角へ
     * 戻す。速いほど小さく、薄い空気の高高度ほど大きく、フラップを下ろせば小さくなる——実機のトリムが
     * 速度と高度と形態で変わるのとまったく同じ理由で、同じ向きに変わる。
     *
     * <p><b>失速角で頭打ちにする。</b>翼が出せる以上の係数を尾翼が要求しても、翼はそれを作らない。失速速度
     * より遅い機体は要求が上限に張り付いたまま沈み、沈めば速度が戻り、要求は上限より下へ帰ってくる。上限を
     * 置かずに解を信じると、尾翼は失速の遥か奥の迎角へ機首を持ち上げ続け、機体は自力で抜けられなくなる。
     * 逆に言えば、この上限に触れない速度——ファイルの {@code stall_speed} 以上——では、機体はパイロットが
     * 何もしなくても真っ直ぐ飛ぶ。
     *
     * @param gain 主翼の素の係数に掛かる分。フラップ・後退角・地面効果。呼び出し側が揚力そのものに使うのと
     *             同じ値でなければならない——違う値で解けば、機体は自分が実際に作る揚力とは別の迎角へ
     *             トリムされる
     */
    private double trimAngleOfAttack(AircraftDefinition.Wing wing, double speed, double density, double gain,
            double camber) {
        double pressure = wing.lift() * speed * speed * density * gain;

        if (pressure <= 1.0E-8) {
            return 0.0;
        }

        double slope = Math.max(wing.liftSlope(), 1.0E-4F);

        // フラップの反りが既に作っている分は迎角で作らなくてよい。だからフラップを下ろした機体は機首を下げて
        // 同じ速さを飛ぶ——下回ればその分だけ負の迎角を向く。
        return Math.min(Math.toDegrees((GRAVITY / pressure - camber) / slope), wing.stallAngle());
    }

    /**
     * フラップが翼に足す揚力係数。
     *
     * <p>以前は係数への倍率（1 + lift_bonus）だった。倍率では迎角0の翼に何も足さず、トリムがその倍率で解き
     * 直すので、下ろした瞬間に機首が少し下がるだけで機体は何も変わらなかった——「効かない」の正体はそれだ。
     * 実機のフラップは翼の反りを増やす物で、同じ迎角で揚力を足す。下ろせば機体は浮き上がろうとし、同じ速さ
     * をより低い迎角で飛べ、失速速度が下がる。
     *
     * <p>量は {@code lift_bonus} × 失速角での揚力係数。0.4 なら最大揚力が4割増える。失速の先では翼の揚力と
     * 一緒に薄れる。
     */
    private double flapCamber(AircraftDefinition.Wing wing, float angleOfAttack) {
        if (this.flapsProgress <= 0.0F) {
            return 0.0;
        }

        double stall = Math.max(wing.stallAngle(), 1.0F);
        double beyond = Math.max(0.0, Math.abs(angleOfAttack) - stall) / stall;

        return this.flapsProgress * this.getFlapsLiftBonus() * wing.liftCoefficient(wing.stallAngle())
                * Math.max(0.0, 1.0 - beyond);
    }

    /** 揚力の作用方向。キャノピーを貫いて上向き。その向きがどこであれ。 */
    public Vec3 getLiftVector() {
        return Attitude.up(this.attitude);
    }

    /** 機首の指向。 */
    public Vec3 getNoseVector() {
        return Attitude.nose(this.attitude);
    }

    private static float approach(float current, float target, float step) {
        return current > target ? Math.max(current - step, target) : Math.min(current + step, target);
    }

    /**
     * 可変翼の1tick分。
     *
     * <p>翼が行くべき位置を決めるのは対気速度だけであり、それは操縦席の誰かではなく空気が決めている。だから
     * ここには入力が1つも現れない。機体が加速すれば翼は下がり、減速すれば戻る。パイロットが着陸のために翼を
     * 前へ出し忘れることは、そもそも起こり得ない。{@link AircraftDefinition.Sweep} 参照。
     *
     * <p>目標へ一息には行かず、機体ファイルが書いた作動時間で追い掛ける。翼を動かしているのは油圧であって
     * 空気ではないので、急加速した機体の翼はしばらく前進位置に取り残される——その間、機体は後退位置で得られる
     * はずの抗力を払っていない。
     *
     * <p>残骸も動かす。翼を途中で止める理由が無く、落ちていく残骸は減速するので、翼は自然に前へ戻っていく。
     *
     * <p>呼ぶのは移動の後。操縦側の対気速度は位置と旧位置の差であり、移動前にはまだ0だからだ。
     * {@link #tick()} の呼び出し箇所を参照。
     */
    private void tickSweep() {
        this.sweepProgressO = this.sweepProgress;

        AircraftDefinition.Sweep sweep = this.getStats().wing().sweep().orElse(null);

        if (sweep == null) {
            return;
        }

        this.sweepProgress = approach(this.sweepProgress, sweep.progressAt(this.getVelocity().length()),
                1.0F / Math.max(sweep.cycleTicks(), 1));
    }

    /**
     * 今の後退角における揚力倍率。後退した翼は気流を斜めに受けるので、同じ迎え角でも作る揚力が減る。可変翼を
     * 持たない機体では1。
     */
    private double sweepLift() {
        AircraftDefinition.Sweep sweep = this.getStats().wing().sweep().orElse(null);

        return sweep == null ? 1.0 : sweep.liftFactor(this.sweepProgress);
    }

    /** 同じ物を形状抗力について。翼を後退させる目的がこちらで、高速域では1未満になる。 */
    private double sweepDrag() {
        AircraftDefinition.Sweep sweep = this.getStats().wing().sweep().orElse(null);

        return sweep == null ? 1.0 : sweep.dragFactor(this.sweepProgress);
    }

    /**
     * ノズル作動の1tick分。ここから動くのはノズル自体だけで、扉の動きはアニメーションファイルの管轄。
     */
    private void tickVtol() {
        this.vtolProgressO = this.vtolProgress;

        AircraftDefinition.Vtol vtol = this.getStats().vtol().orElse(null);

        if (vtol == null) {
            this.vtolProgress = 0.0F;

            return;
        }

        this.vtolProgress = approach(this.vtolProgress, this.isVtolSelected() ? 1.0F : 0.0F,
                1.0F / Math.max(vtol.cycleTicks(), 1));
    }

    /**
     * ローター回転の1tick分。
     *
     * <p>意図的に全側で実行する。依存するのは誰が座席にいるかで、それはどのみち全側へ通知されるので送る物が無い。
     * つまり誰もシミュレートしていないヘリでもローターは回り続ける——谷の向こうから見ているクライアントは、両者の
     * 間にパケット1つ通さずパイロットのクライアントとまったく同じに描く。
     *
     * <p>乗り込みがスターターで、降機がシャットダウン。ヘリは走って乗り込んで即離陸できる機体ではない。まず
     * ローターの回転を上げねばならず、その待ち時間こそが「浮かぶレンガの運転」ではなく「ヘリの操縦」らしさの
     * 大半を作っている。降りれば回転が落ちていくので、駐機場に残された機体は急停止せず静まっていく。
     */
    /**
     * 車輪の見た目の1tick分。前輪の切れ角と車輪の回転角を、操縦入力ではなく実際の動きから読む。
     *
     * <p>ローターと同じく全側で回す。入力は操縦しているクライアントにしか無いが、位置と向きはどこにでもある。
     * 切れ角は自転車の式を逆に解いた物——転がった距離 v で向きが dψ 変わったなら、軸距 L の前輪は
     * atan(dψ·L/v) 切れている。止まっている間は解けないので、切れ角はそのまま残す。
     */
    private void tickWheels() {
        this.wheelSteerO = this.wheelSteer;
        this.wheelSpinO = this.wheelSpin;

        Vec3 here = this.position();
        Vec3 moved = this.wheelFrom == null ? Vec3.ZERO : here.subtract(this.wheelFrom);
        float yaw = this.getYRot();
        float turned = this.wheelFrom == null ? 0.0F : Mth.wrapDegrees(yaw - this.wheelYaw);
        this.wheelFrom = here;
        this.wheelYaw = yaw;

        if (!this.onGround() || this.gearProgress <= 0.5F) {
            this.wheelSteer = approach(this.wheelSteer, 0.0F, WHEEL_STEER_RATE);
            return;
        }

        float radians = (float) Math.toRadians(yaw);
        double along = moved.x * -Mth.sin(radians) + moved.z * Mth.cos(radians);

        this.wheelSpin += (float) Math.toDegrees(along / WHEEL_RADIUS);

        while (this.wheelSpin >= 360.0F) {
            this.wheelSpin -= 360.0F;
            this.wheelSpinO -= 360.0F;
        }

        while (this.wheelSpin < 0.0F) {
            this.wheelSpin += 360.0F;
            this.wheelSpinO += 360.0F;
        }

        if (Math.abs(along) > 1.0E-3) {
            double base = 2.0 * Math.max(this.getStats().hitbox().width(), 1.0F) * GEAR_BASE;
            float want = (float) Math.toDegrees(Math.atan(Math.toRadians(turned) * base / along));

            this.wheelSteer = approach(this.wheelSteer, Mth.clamp(want, -WHEEL_STEER_LIMIT, WHEEL_STEER_LIMIT),
                    WHEEL_STEER_RATE);
        }
    }

    /** 前輪の切れ角（度）。右旋回が正。 */
    public float getWheelSteer(float partialTick) {
        return Mth.lerp(partialTick, this.wheelSteerO, this.wheelSteer);
    }

    /** 車輪の転がった角（度）。前進で増える。 */
    public float getWheelSpin(float partialTick) {
        return Mth.lerp(partialTick, this.wheelSpinO, this.wheelSpin);
    }

    private void tickRotor() {
        this.rotorSpeedO = this.rotorSpeed;
        this.rotorAngleO = this.rotorAngle;
        this.tailAngleO = this.tailAngle;

        AircraftDefinition.Rotor rotor = this.getStats().rotor().orElse(null);

        if (rotor == null) {
            this.tickPropellers();

            return;
        }

        // 無人回転翼機のローターは操作者が繋がっている間回る。回すのはそこにいる乗員ではなく、そこに
        // 誰かが繋がっているという事実だ。AI が飛ばしている機体も同じで、そちらは同期フラグで両側が知る。
        boolean running = this.getControllingPassenger() != null || this.getOperator() != null
                || this.isBotDriven();

        this.rotorSpeed = approach(this.rotorSpeed, running ? 1.0F : 0.0F,
                1.0F / Math.max(rotor.spoolTicks(), 1));
        this.rotorAngle += this.rotorSpeed * rotor.degreesPerTick();
        this.tailAngle += this.rotorSpeed * rotor.tailDegreesPerTick();

        // float が大きくならないよう1回転内に収める。前回角も一緒に折り返す。継ぎ目をまたぐ 359→1 の補間は
        // 1フレームだけローターを逆回転に描くし、毎秒つっかえるローターは、まったく回らないローターより悪い。
        while (this.rotorAngle >= 360.0F) {
            this.rotorAngle -= 360.0F;
            this.rotorAngleO -= 360.0F;
        }

        while (this.tailAngle >= 360.0F) {
            this.tailAngle -= 360.0F;
            this.tailAngleO -= 360.0F;
        }
    }

    /**
     * プロペラ。ローターを持たない機体が回す物であり、同じ角度の変数を使う——1機がローターとプロペラの両方を
     * 持つことはないので、2つ目を持ち回る意味が無い。
     *
     * <p><b>回転数はエンジンの働きに従う。</b>ローターと違い自分の慣性を持たない。実機の定速プロペラは出力に
     * 関わらず一定回転で回るが、画面の上でそれをやると、止まっているのに羽根だけ全速で回る駐機中の機体になる。
     * ここでの回転は「エンジンが回っている」ことの表示であって、回転計ではない。燃料が尽きれば
     * {@link #getEngineNote()} が0を返すので、羽根もそこで止まる。
     */
    private void tickPropellers() {
        float degrees = this.getStats().engine().propellerDegreesPerTick();

        if (degrees <= 0.0F) {
            this.rotorSpeed = 0.0F;
            this.rotorAngle = 0.0F;
            this.rotorAngleO = 0.0F;
            this.tailAngle = 0.0F;
            this.tailAngleO = 0.0F;

            return;
        }

        this.rotorSpeed = this.getEngineNote();
        this.rotorAngle += this.rotorSpeed * degrees;

        // ローターと同じく1回転内へ折り返す。理由も同じで、継ぎ目をまたぐ補間は1フレームだけ逆回転に見える。
        while (this.rotorAngle >= 360.0F) {
            this.rotorAngle -= 360.0F;
            this.rotorAngleO -= 360.0F;
        }
    }

    /**
     * 降着装置とフラップの作動1tick分。加えて、地面に降りた機体は自分で脚を出す。
     *
     * <p>脚を出すのは離陸前と着陸前の1回ずつだが、忘れられるのは常に後者だ。しかも忘れた結果が現れるのは接地の
     * 瞬間——取り返しの付かない場所——であり、脚が上がったまま滑走路に触れた機体は、パイロットが操作を1つ落とした
     * ことに気付く前に胴体で滑っている。よって地面に立っている機体は脚が出ている、という形を機体側で保証する。
     * 実際、降りている機体で車輪が要らない場面は無い。
     *
     * <p>これがパイロットと争うことはない。{@link #toggleGear} は接地中の格納を既に拒んでいるので、脚が上がった
     * まま地面に居ることを誰かが要求している状態というのが存在しない。離陸して地面を離れれば、空中では従来通り
     * 好きに上げ下げできる。
     *
     * <p>脚が上がっている間は {@link #groundTick} が機体を滑走路へ押し付けないので、接地フラグは1tickおきに
     * 明滅する——{@code onGround} は結局のところ直前の衝突の残りかすだ。ここではそれで足りる。展開は一方向の
     * ラッチであり、必要なのは true が1度立つことだけだから。
     *
     * <p>全損機は除く。残骸に降着装置は無いし、脚を伸ばしながら滑っていく残骸は誰も望んでいない。
     */
    private void tickGear() {
        if (!this.level().isClientSide && !this.isGearDown() && !this.isWrecked() && !this.isBellied()
                && this.onGround()) {
            // 脚が半分より上がっていれば、地面に着いたのは腹だ。墜落ではなかったこと（速さと沈下）は操縦側の
            // detectCrash が既に決めている。ここまで来た機体は生き残った。
            if (this.gearProgress <= 0.5F && this.canBellyLand()) {
                this.bellyLanded();
            } else {
                this.entityData.set(DATA_GEAR_DOWN, true);
            }
        }

        this.bellyProgressO = this.bellyProgress;
        this.bellyProgress = approach(this.bellyProgress, this.isBellied() ? 1.0F : 0.0F,
                1.0F / BELLY_SETTLE_TICKS);
        this.gearProgressO = this.gearProgress;
        this.gearProgress = approach(this.gearProgress, this.isGearDown() ? 1.0F : 0.0F,
                1.0F / Math.max(this.getGearCycleTicks(), 1));
        this.flapsProgressO = this.flapsProgress;
        this.flapsProgress = approach(this.flapsProgress, this.isFlapsDown() ? 1.0F : 0.0F,
                1.0F / Math.max(this.getFlapsCycleTicks(), 1));
        this.bayProgressO = this.bayProgress;
        this.bayProgress = approach(this.bayProgress, this.isBayOpen() ? 1.0F : 0.0F,
                1.0F / this.getBayCycleTicks());
        this.rampProgressO = this.rampProgress;
        this.rampProgress = approach(this.rampProgress, this.isRampOpen() ? 1.0F : 0.0F,
                1.0F / this.getRampCycleTicks());
    }

    /**
     * 腹で地面に着いた。サーバーのみ、1度だけ。
     *
     * <p>機体は壊れるが落ちはしない。{@link #BELLY_DAMAGE} だけ削り、最後の1点は残す——胴体着陸は乗員を連れて
     * 帰るための選択で、それで機体が残骸になるなら墜落と変わらない。吊っていた物は腹と一緒に擦られるが、
     * 外しはしない（レンチで降ろせる）。
     */
    private void bellyLanded() {
        this.entityData.set(DATA_BELLY, true);

        float blow = Math.min(this.getMaxHealth() * BELLY_DAMAGE, this.getHealth() - 1.0F);

        if (blow > 0.0F) {
            this.wound(blow);
        }

        this.level().playSound(null, this.getX(), this.getY(), this.getZ(), SoundEvents.ANVIL_LAND,
                this.getSoundSource(), 4.0F, 0.5F);
    }


    /**
     * 操縦していないクライアントが描くべき位置へ機体を置く。
     *
     * <p>バニラ自身の乗り物補間は意図的に使わない——高速機に対して何をするかは {@link AircraftInterpolation}
     * 参照。実際の位置よりほぼ1チャンク後ろに描いてしまう。下のフォールバックへ来るのは、予測が起点となる位置を
     * まだ持たない間か、待つのを諦めた後だけだ。
     */
    private void tickLerp() {
        if (this.isControlledByLocalInstance()) {
            this.lerpSteps = 0;
            this.interpolation.release();
            this.syncPacketPositionCodec(this.getX(), this.getY(), this.getZ());

            return;
        }

        if (!this.level().isClientSide) {
            // サーバーは何も描かないし、有人機の位置はパイロットの移動パケットで丸ごと届く。その上から予測
            // しても衝突するだけだ。
            return;
        }

        AircraftDefinition.Sync sync = this.getStats().sync();

        this.interpolation.tune(sync.correctionTicks(), sync.snapDistance(), sync.maxPredictionTicks());

        // 直近2回の位置更新から見える値ではなく、操縦側の申告値を使う。予測が動く前に渡すので、このtickから
        // 既に反映される。
        Vector3f velocity = this.entityData.get(DATA_VELOCITY);

        this.interpolation.receiveVelocity(velocity.x(), velocity.y(), velocity.z());

        if (this.interpolation.advance()) {
            this.lerpSteps = 0;
            this.setPos(this.interpolation.renderX(), this.interpolation.renderY(), this.interpolation.renderZ());

            return;
        }

        if (this.lerpSteps > 0) {
            this.lerpPositionAndRotationStep(this.lerpSteps, this.lerpX, this.lerpY, this.lerpZ, this.lerpYRot, this.lerpXRot);
            this.lerpSteps--;
        }
    }

    /**
     * サーバーが考えるこの機体の速度。操縦側は無視しなければならない。
     *
     * <p>有人機はパイロットのクライアントが飛ばし、サーバーは意図的にデルタ移動を0のまま保つ——{@link #tick()}
     * の注記参照。この0は通常送られない。ゲームは変化した速度しかブロードキャストせず、これは変化しないからだ。
     * ただし1つ、しかも厄介な例外がある。ダメージを受けたエンティティは、見ている全員がノックバックを見られる
     * よう、そのtickの終わりに速度を<em>強制</em>ブロードキャストされる。機体にノックバックは無いので、出て
     * 行ったのはその0だ——追跡中の全クライアントへ、パイロットのクライアントを含めて。そして本人の飛行モデルが
     * 完全停止で上書きされた。
     *
     * <p>結果、300ノットの機体が何かに触れられた瞬間に空中で停止していた。機関砲弾1発、爆風の破片1つで速度が0
     * になる。速度についてサーバーから聞く価値のある情報は何も無い。知っているのは操縦している側だ。
     */
    @Override
    public void lerpMotion(double x, double y, double z) {
        if (this.isControlledByLocalInstance()) {
            return;
        }

        super.lerpMotion(x, y, z);
    }

    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) {
        this.lerpX = x;
        this.lerpY = y;
        this.lerpZ = z;
        this.lerpYRot = yRot;
        this.lerpXRot = xRot;
        this.lerpSteps = 10;

        // この機体を実際に描くのは予測であり、上のフィールドは予測が走る前のフォールバックにすぎない。本来の
        // 位置だけでなく現在描かれている位置も渡している点に注意。最初の補正を跳ばずに描画位置から始められる。
        if (this.level().isClientSide && !this.isControlledByLocalInstance()) {
            this.interpolation.receivePosition(x, y, z, this.getX(), this.getY(), this.getZ());

            if (this.interpolation.consumeSnap()) {
                this.lerpSteps = 0;
                this.setPos(this.interpolation.renderX(), this.interpolation.renderY(),
                        this.interpolation.renderZ());
            }
        }
    }

    @Override
    public double lerpTargetX() {
        return this.interpolation.isSeeded() ? this.interpolation.targetX()
                : (this.lerpSteps > 0 ? this.lerpX : this.getX());
    }

    @Override
    public double lerpTargetY() {
        return this.interpolation.isSeeded() ? this.interpolation.targetY()
                : (this.lerpSteps > 0 ? this.lerpY : this.getY());
    }

    @Override
    public double lerpTargetZ() {
        return this.interpolation.isSeeded() ? this.interpolation.targetZ()
                : (this.lerpSteps > 0 ? this.lerpZ : this.getZ());
    }

    @Override
    public float lerpTargetXRot() {
        return this.lerpSteps > 0 ? (float) this.lerpXRot : this.getXRot();
    }

    @Override
    public float lerpTargetYRot() {
        return this.lerpSteps > 0 ? (float) this.lerpYRot : this.getYRot();
    }

    // ------------------------------------------------------------------
    // ダメージ
    // ------------------------------------------------------------------

    /**
     * 機体の箱を、姿勢が運んだ位置へ移動させる。
     *
     * <p>各箱は回転した箱を囲む直立の箱だ。ゲームが衝突できるのは直立の箱だけだからだ。よって機体がロールすると
     * 寸法が変わる。主翼は水平飛行では薄い板、横倒しでは背の高い板になる。実際に主翼があるのはその位置だ。
     *
     * <p><b>箱の個数は一度決まったら変わらない。</b>レベルはエンティティ参加時にその箱を教えられ、後から別の
     * 集合を教える手段が無い。だからここで新しい集合を作ると、レベルは古い方を持ち続け——最後の位置で固まり、
     * 依然として固体で、依然として撃てる——新しい方は何からも見えなくなる。素の当たり判定も標的だった頃は
     * それでも耐えられた。今や機体を撃つ手段が箱だけになった以上、それは機体を黙って被弾不能にしてしまうので、
     * 個数は生涯固定にしてある。
     *
     * <p>よって形状を変える {@code /reload} は、既存機体の箱を移動させるだけで、完全な反映は次に設置される機体
     * からになる。ファイルがもう記述しなくなった箱は、空中に残さず機体内部へ畳み込む。
     */
    private void tickParts() {
        if (this.partsSettled(this.stanceSink(1.0F), this.getRampAngle(1.0F), this.getBayProgress(1.0F),
                this.getVtolProgress(1.0F), this.getWingSweep(1.0F))) {
            this.carryStanders();

            return;
        }

        List<VehicleShape.Box> shape = this.getShape().boxes();

        List<AircraftDefinition.Hardpoint> hardpoints = this.getStats().hardpoints();

        for (int i = 0; i < this.parts.length; i++) {
            VehiclePart part = this.parts[i];

            if (part.isPylon()) {
                this.placePylon(part, hardpoints);

                continue;
            }

            if (i >= shape.size()) {
                part.fold(this.position());

                continue;
            }

            part.place(this.hitbox(shape.get(i)));
        }

        this.notePlacement();
        this.carryStanders();
    }

    /**
     * パイロンの箱をハードポイントの位置に、プレイヤーが無理なく届く大きさで置く。
     *
     * <p>吊っている物の形に合わせず正方形にする。パイロンは物体ではなく機体上の位置であり、何も吊っていないとき
     * こそ届く必要がある。まさにそのとき誰かが何かを吊りたがるのだから。
     */
    private void placePylon(VehiclePart part, List<AircraftDefinition.Hardpoint> hardpoints) {
        int slot = part.getPylon();

        if (slot >= hardpoints.size()) {
            // ファイルがもうこれを列挙していない。消せないので畳み込む。
            part.fold(this.position());

            return;
        }

        Vec3 where = this.hardpointAt(slot, 1.0F);
        Vec3 centre = this.position().subtract(0.0, this.stanceSink(1.0F), 0.0)
                .add(Attitude.toWorld(this.attitude, where));
        part.place(centre, pylonBox(where, hardpoints, slot));
    }

    /**
     * パイロンの箱の大きさ。無理なく届き、かつ隣のパイロンまで届いてしまわない大きさ。
     *
     * <p>1m 間隔で5つのステーションを持つ主翼では、さもないと5つの箱が重なり合い、1つを狙ったクリックが周囲3つ
     * のどれに当たってもおかしくない。どのパイロンを指しているかがクリックの意味の全てなので、ステーションが密な
     * 場所では箱もそれに合わせて縮み、各箱が自分の兵装の上に立つようにする。
     */
    private static double pylonBox(Vec3 where, List<AircraftDefinition.Hardpoint> hardpoints, int slot) {
        double room = PYLON_BOX;

        for (int i = 0; i < hardpoints.size(); i++) {
            if (i != slot) {
                room = Math.min(room, where.distanceTo(hardpoints.get(i).pos()));
            }
        }

        return Math.max(room, SMALLEST_PYLON_BOX);
    }

    /**
     * 空気を可視化する。主翼が強く働いているときの翼端ベイパーと、最高速度に近づいたときに機体を包む
     * ベイパーコーン。
     *
     * <p>どちらも同じ物理現象だ。主翼の周りを引き回された空気や、高速機の前方で圧縮された空気は圧力が下がり、
     * それに伴って温度も下がって、中の水分が凝結する。だから翼端ベイパーは速度ではなく引いているGに結び付いて
     * おり、きつい旋回で現れ、荷重を抜くと消える理由もそれだ。
     *
     * <p>バニラの雲パーティクルではなく MOD 自前のパーティクルで描く。兵器と同じ2つの理由からだ。バニラは32
     * ブロックでパーティクルを捨てるし、光レベルを読むチャンクが下に無いと残った分を真っ黒に描く。きつい旋回は
     * 機体が行う最も目を引く動作であり、それより遠くから見える価値がある。
     */
    private void spawnFlightEffects() {
        // 残骸のすることは何一つ飛行ではない。落下中の焼けた機体の翼端から出るベイパーは、まだGを引いて
        // いるように見えてしまう。
        if (this.isWrecked()) {
            return;
        }

        Vec3 velocity = this.getVelocity();
        double speed = velocity.length();

        // ホバリング中のヘリこそ一番巻き上げるので、速度の門番より前に置く。
        this.spawnGroundWash(velocity, speed);

        if (speed < 0.5) {
            return;
        }

        this.spawnContrail(velocity, speed);

        Vec3 position = this.position();
        Vec3 up = this.getLiftVector();
        Vec3 right = Attitude.right(this.attitude);
        Vec3 nose = this.getNoseVector();
        Vec3 drift = velocity.scale(0.5);
        RandomSource random = this.level().random;
        // 定数として持たずここで求める。このクラスはレジストリ構築中に読み込まれるので、その時点では問い合わせ
        // 可能なパーティクルタイプがまだ存在しない。
        TintedParticleOption vapour = ModParticles.VAPOUR.get().of(VAPOUR_COLOUR, 1.0F);

        AircraftDefinition.Effects effects = this.getStats().effects();

        // 翼端。主翼が強く引いているほど見える量が増える。向きは問わない——背面で引いても渦は同じだけ
        // 巻く。符号は getLoadFactor 参照。
        float load = Math.abs(this.getLoadFactor(velocity));

        if (load > effects.vortexLoad()) {
            // 右翼端。ファイルが書いていなければ当たり判定形状の最も外側から。左は x を反転した鏡像で、
            // Attitude.toWorld は x を右向きに測るので、そのまま両翼になる。
            Vec3 tipOffset = effects.vortex()
                    .orElseGet(() -> new Vec3(this.getWingSpan(), WING_HEIGHT, 0.0));
            int puffs = Math.min((int) ((load - effects.vortexLoad()) * 2.0F) + 1, 4);

            for (int side = -1; side <= 1; side += 2) {
                Vec3 tip = position.add(Attitude.toWorld(this.attitude,
                        new Vec3(tipOffset.x * side, tipOffset.y, tipOffset.z)));

                for (int i = 0; i < puffs; i++) {
                    this.level().addParticle(vapour,
                            tip.x + random.nextGaussian() * 0.2,
                            tip.y + random.nextGaussian() * 0.2,
                            tip.z + random.nextGaussian() * 0.2,
                            drift.x, drift.y, drift.z);
                }
            }
        }

        // そしてコーン。機体が前方の空気を、その空気が逃げるより速く押し始めたら発生する。全機で同じ速度を
        // 超えた瞬間に一度だけ出る。境目で出直さないよう、5% 下がるまでは超えたままと数える。
        if (speed > CONE_ONSET) {
            if (!this.supersonic) {
                this.supersonic = true;
                this.coneTicks = CONE_TICKS;
            }
        } else if (speed < CONE_ONSET * 0.95) {
            this.supersonic = false;
        }

        if (this.coneTicks > 0) {
            this.coneTicks--;
            VapourShape shape = this.vapourShape();
            // 粒の大きさと数を輪郭の大きさに比例させる。粒の大きさが一定だと大型機の殻は疎らな点になり、小型機の
            // 殻は1つの塊に潰れる。周に沿った密度を揃えれば、どの機体でも同じ見た目の殻になる。
            float scale = (float) Mth.clamp(shape.largest / 3.0, 0.5, 3.0);
            TintedParticleOption puff = ModParticles.VAPOUR.get().of(VAPOUR_COLOUR, scale);
            int count = Math.min((int) Math.ceil(7 * shape.perimeter / (6.0 * scale)), 48);

            for (int i = 0; i < count; i++) {
                double angle = random.nextDouble() * Math.PI * 2.0;

                // 方位を一様に選ぶと、輪郭の張り出した所（主翼の付け根）ほど粒が疎らになる。半径の比で
                // 間引いて、周に沿って一様にする。
                if (random.nextDouble() * shape.largest > shape.radius(angle)) {
                    continue;
                }

                // 殻は前端が最も濃く、後ろへ開きながら薄れる。
                double along = random.nextDouble() * random.nextDouble();
                Vec3 rim = position.add(Attitude.toWorld(this.attitude, shape.shell(angle, along)));

                this.level().addParticle(puff, rim.x, rim.y, rim.z, drift.x, drift.y, drift.z);
            }
        }

        // 主翼上面。翼端の渦よりもう一段強く引いたとき、翼の上の低圧域が丸ごと白くなる。翼の箱の上面、
        // 前縁寄りに薄く置く。
        float sheetLoad = effects.vortexLoad() + WING_SHEET_LOAD;

        if (load > sheetLoad && !this.vapourShape().wings.isEmpty()) {
            List<VapourShape.Panel> wings = this.vapourShape().wings;
            int puffs = Math.min((int) ((load - sheetLoad) * 3.0F) + 1, 6);

            for (int i = 0; i < puffs; i++) {
                VapourShape.Panel wing = wings.get(random.nextInt(wings.size()));
                double side = random.nextBoolean() ? 1.0 : -1.0;
                double x = Mth.lerp(random.nextDouble(), wing.inner(), wing.outer()) * side;
                double z = Mth.lerp(random.nextDouble() * 0.6, wing.front(), wing.back());
                Vec3 at = position.add(Attitude.toWorld(this.attitude, new Vec3(x, wing.top() + 0.25, z)));

                this.level().addParticle(vapour, at.x, at.y, at.z, drift.x, drift.y, drift.z);
            }
        }
    }

    /** 機体の形から起こした凝結の形。箱が変わったときだけ組み直す。 */
    private VapourShape vapourShape() {
        VehicleShape shape = this.getShape();

        if (this.vapourShape == null || this.vapourShapeOf != shape) {
            AircraftDefinition.Effects effects = this.getStats().effects();
            this.vapourShape = VapourShape.of(shape.boxes(), DEFAULT_CONE,
                    effects.cone().orElse(null), effects.coneRadius());
            this.vapourShapeOf = shape;
        }

        return this.vapourShape;
    }

    /**
     * 高高度で機体が曳く飛行機雲。
     *
     * <p>翼端ベイパー（{@link #spawnFlightEffects}）とは別物だ。あちらは主翼が引き回した空気の中の水分が凝結
     * した物で、Gを抜けば消える。こちらはエンジンが吐いた水蒸気が冷たい薄い空気の中で凍った物なので、機体が
     * 何をしていようと、高いところをエンジンを回して飛んでいる限り後ろに残り続ける。だから条件は高度と
     * スロットルであって、速度でもGでもない。
     *
     * <p><b>1tickに1粒では航跡にならない。</b>ミサイルの航跡（{@code VehicleProjectile.spawnTrail}）と同じ
     * 事情で、この高度を飛ぶ機体は tick 間に数ブロック進む。実際に飛んだ区間に沿って粒を分けて置くので、
     * 巡航でも全開でも同じ密度の1本の筋になる。
     *
     * <p>ノズルから出す。双発機は2本曳き、単発機は1本——実機を見上げて数えられるのと同じ本数になる。
     * ノズル位置を書いていない機体は当たり判定形状の後端から1本で、これは{@code nozzles} のフォールバックが
     * 元から言っている通り。
     */
    private void spawnContrail(Vec3 velocity, double speed) {
        // 濃さ。閾値の高度で0から始まり、そこから帯の分だけ上で完全になる。
        double thickness = Mth.clamp((this.getY() - CONTRAIL_ALTITUDE) / CONTRAIL_BAND, 0.0, 1.0);

        // エンジンが回っていなければ吐く水蒸気も無い。読むのはスロットルではなく実際に出ている推力
        // （スプール済み）だ。絞った直後の機体はエンジンがまだ回っており、航跡はすぐには切れない。
        //
        // ローター機は曳かない。ターボシャフトも排気は出すが、この航跡は機体の後ろへ真っ直ぐ引き出される
        // 筋であって、ローターが吹き下ろす空気の中に置いた粒はそう振る舞わない。そしてヘリがこの高度を
        // 飛ぶこと自体がほとんど無い。
        if (thickness <= 0.0 || this.thrustLevel <= CONTRAIL_THROTTLE
                || this.getStats().rotor().isPresent()) {
            return;
        }

        AircraftDefinition.Afterburner burner = this.getStats().engine().afterburner().orElse(null);
        List<Vec3> nozzles = burner == null
                ? List.of(new Vec3(0.0, WING_HEIGHT, -this.getBbWidth() / 2.0))
                : this.nozzles(burner);
        RandomSource random = this.level().random;
        TintedParticleOption ice = ModParticles.CONTRAIL.get()
                .of(CONTRAIL_COLOUR, (float) (CONTRAIL_SIZE * thickness));
        Vec3 drift = velocity.scale(CONTRAIL_DRIFT);
        // 飛んだ区間をこれだけに割る。速い機体ほど多く——間隔ではなく密度を一定に保つのが狙いなので。
        int puffs = Mth.clamp((int) (speed * CONTRAIL_DENSITY), 1, CONTRAIL_MOST_PUFFS);

        for (Vec3 nozzle : nozzles) {
            Vec3 lip = this.position().add(Attitude.toWorld(this.attitude, nozzle));

            for (int i = 0; i < puffs; i++) {
                // この tick に通ってきた区間へ遡って置く。揺らぎを混ぜるのは、連続する tick が同じ位置に
                // 粒を積んで筋が杭垣にならないようにするため。
                Vec3 at = lip.subtract(velocity.scale((i + random.nextDouble()) / puffs));

                this.level().addParticle(ice,
                        at.x + random.nextGaussian() * CONTRAIL_SCATTER,
                        at.y + random.nextGaussian() * CONTRAIL_SCATTER,
                        at.z + random.nextGaussian() * CONTRAIL_SCATTER,
                        drift.x, drift.y, drift.z);
            }
        }
    }

    /**
     * 地面が巻き上げる物。ヘリのローターが吹き下ろす砂埃の輪と、低空を高速で抜ける機体の下に立つ砂埃の帯。
     *
     * <p>色は真下のブロックの地図色。水の上なら白い飛沫になる。地面の高さは {@link #heightAboveGround} と同じく
     * チャンク自身の高さマップから読むので、ロードされていない地面の上では何も起きない。
     */
    private void spawnGroundWash(Vec3 velocity, double speed) {
        boolean rotor = this.getStats().rotor().isPresent();
        double reach = rotor ? WASH_HEIGHT : LOW_PASS_HEIGHT;
        // heightAboveGround は使えない。クライアントのチャンクには MOTION_BLOCKING しか送られず、
        // NO_LEAVES の高さマップは空のまま（世界の底）を答えるので、ここでは常に「遥か上空」になる。
        BlockPos column = this.blockPosition();
        ChunkAccess chunk = this.level().getChunkSource().getChunk(column.getX() >> 4, column.getZ() >> 4, false);

        if (chunk == null) {
            return;
        }

        double height = this.onGround() ? 0.0 : Math.max(0.0,
                this.getY() - chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, column.getX(), column.getZ()) - 1.0);

        // ヘリはローターが吹き下ろす。レバー（thrustLevel）はローターが止まっていても残るので、
        // 回転数の2乗（ディスクの推力と同じ形）も掛けて、止まったローターからは何も巻き上げない。
        float drive = rotor ? Math.min(this.thrustLevel, 1.0F) * this.rotorSpeed * this.rotorSpeed
                : Math.min(this.thrustLevel, 1.0F);

        if (height >= reach || drive <= 0.05F) {
            return;
        }

        // 低空航過は速さが要る。ヘリは速さを問わない。
        double strength = (1.0 - height / reach) * drive;

        if (!rotor) {
            if (speed < LOW_PASS_SPEED) {
                return;
            }

            strength *= Math.min(speed / (LOW_PASS_SPEED * 2.0), 1.0);
        }

        double groundY = this.getY() - height;
        BlockPos below = BlockPos.containing(this.getX(), groundY - 0.5, this.getZ());
        BlockState surface = WorldShape.stateAt(this.level(), below);
        // 巻き上げる土煙は下のブロックの色にしない。煙の色が地面ごとに変わって見えた（Effects.DUST の注記と
        // 同じ理由）。水の上だけは飛沫の白。空気（地図の色 0）の上では何も巻き上げない。
        int colour = !surface.getFluidState().isEmpty() ? SPRAY_COLOUR
                : surface.getMapColor(this.level(), below).col == 0 ? 0
                : com.ashvehicles.particle.Effects.DUST;

        if (colour == 0) {
            return;
        }

        this.washColour = com.ashvehicles.particle.Effects.settle(this.washColour, colour);
        colour = this.washColour;

        RandomSource random = this.level().random;
        int puffs = Mth.clamp((int) (strength * WASH_MOST_PUFFS + random.nextDouble()), 0, WASH_MOST_PUFFS);
        double span = Math.max(this.getWingSpan(), 3.0);
        TintedParticleOption dust = ModParticles.BLAST_SMOKE.get()
                .of(colour, (float) (0.6 + strength * (rotor ? 1.2 : 1.6)));

        for (int i = 0; i < puffs; i++) {
            if (rotor) {
                // 機体の真下から外へ吹き出す輪。ディスクの半径の外側で立ち上がる。
                double angle = random.nextDouble() * Math.PI * 2.0;
                double radius = span * (0.6 + random.nextDouble() * 0.9);
                double cos = Math.cos(angle);
                double sin = Math.sin(angle);
                double out = 0.25 + strength * 0.45;

                this.level().addParticle(dust,
                        this.getX() + cos * radius, groundY + 0.3, this.getZ() + sin * radius,
                        cos * out, 0.03 + random.nextDouble() * 0.05, sin * out);
            } else {
                // この tick に通った区間の真下に、左右へ押し分けられる帯として置く。
                double along = random.nextDouble();
                double side = (random.nextDouble() * 2.0 - 1.0);
                Vec3 right = Attitude.right(this.attitude);
                Vec3 at = this.position().subtract(velocity.scale(along))
                        .add(right.scale(side * span * 0.6));

                this.level().addParticle(dust,
                        at.x, groundY + 0.3, at.z,
                        velocity.x * 0.15 + right.x * side * 0.35 * strength,
                        0.04 + random.nextDouble() * 0.08 * strength,
                        velocity.z * 0.15 + right.z * side * 0.35 * strength);
            }
        }
    }

    /** バーナーのノズル。機体座標系（+x が右）。バーナーの無い機体は空。プルームはレンダラーが描く（{@code AfterburnerPlume}）。 */
    public List<Vec3> getAfterburnerNozzles() {
        return this.getStats().engine().afterburner().map(this::nozzles).orElse(List.of());
    }

    /** 陽炎を出す排気口。バーナー持ちはノズル、他は {@code engine.exhaust}。 */
    public List<Vec3> getExhaustNozzles() {
        return this.getStats().engine().afterburner().map(this::nozzles).orElse(this.getStats().engine().exhaust());
    }

    /**
     * プルームの噴出位置。機体座標系。
     *
     * <p>ファイルの指定値。指定が無ければ当たり判定形状の後端から1本。このフォールバックは胴体内の単発エンジン
     * には正しく、離れて置かれた双発には誤りだ。だから気にする機体は自分で指定する。
     */
    private List<Vec3> nozzles(AircraftDefinition.Afterburner burner) {
        if (!burner.nozzles().isEmpty()) {
            return burner.nozzles();
        }

        double tail = -this.getBbWidth() / 2.0;

        for (VehicleShape.Box box : this.getShape().boxes()) {
            tail = Math.min(tail, box.offset().z - box.size().z / 2.0);
        }

        return List.of(new Vec3(0.0, WING_HEIGHT, tail));
    }

    /** 機体最大幅の半分。当たり判定形状から取る。 */
    private double getWingSpan() {
        double span = this.getBbWidth() / 2.0;

        for (VehicleShape.Box box : this.getShape().boxes()) {
            span = Math.max(span, Math.abs(box.offset().x) + box.size().x / 2.0);
        }

        return span;
    }

    /**
     * エンジンの回転をスロットルへ寄せる。1 tick に動ける量に上限があり、ジェットは回転が低いほどその上限が
     * 小さい（{@link #SPOOL_IDLE_SHARE}）。下げる側は回転に依らない——燃料を絞れば回転は自分で落ちる。
     *
     * @param lifting VTOL のノズルが下を向いている割合。ホバリングの高さは推力で握るので、その間は
     *                アイドル付近の立ち上がりの遅さを外す（実機の Pegasus も浮揚中は応答を速める）
     */
    private void spoolEngine(AircraftDefinition.Engine engine, float lifting) {
        float spool = Mth.clamp(engine.spoolRate(), 0.01F, 1.0F) * SPOOL_STEP;
        float gap = this.throttle - this.thrustLevel;
        float limit = spool;

        if (gap > 0.0F && engine.propellerRpm() <= 0.0F) {
            float idle = Mth.lerp(Mth.clamp(lifting, 0.0F, 1.0F), SPOOL_IDLE_SHARE, 1.0F);
            limit *= idle + (1.0F - idle) * Mth.clamp(this.thrustLevel, 0.0F, 1.0F);
        }

        this.thrustLevel += Mth.clamp(gap * SPOOL_SETTLE, -spool, limit);
    }

    /** その速度でのロール率の割合（0〜1）。{@link #ROLL_FULL_JET} 参照。 */
    private float rollShape(AircraftDefinition definition, double speed) {
        double top = definition.wing().maxSpeed() > 0.0F ? definition.wing().maxSpeed() : this.topSpeed();
        double share = speed / Math.max(top, 1.0E-4);
        boolean prop = definition.engine().propellerRpm() > 0.0F;
        double full = prop ? ROLL_FULL_PROP : ROLL_FULL_JET;
        double fade = prop ? ROLL_FULL_PROP : ROLL_FADE_JET;
        double atTop = prop ? ROLL_AT_TOP_PROP : ROLL_AT_TOP_JET;

        if (share <= full) {
            return (float) (share / full);
        }

        if (share <= fade) {
            return 1.0F;
        }

        return (float) Math.max(Mth.lerp((share - fade) / (1.0 - fade), 1.0, atTop), atTop);
    }

    /** 推力と抗力が釣り合う点。ファイルが上限を指定していない機体用。 */
    private double topSpeed() {
        AircraftDefinition.Wing wing = this.getStats().wing();

        return wing.drag() > 0.0F ? Math.sqrt(this.getStats().engine().maxThrust() / wing.drag()) : 1.0;
    }

    /** 進む先に、足より高い機体の箱（甲板の縁）があるか。車輪だけが当たると当たり箱は何にも触れない。 */
    private boolean ledgeAhead(Vec3 direction, double reach) {
        Vec3 flat = new Vec3(direction.x, 0.0, direction.z).normalize();
        Vec3 ahead = this.position().add(flat.scale(this.getBbWidth() / 2.0 + reach));
        return Hitboxes.deckUnder(this, ahead.add(0.0, 2.0, 0.0), ahead.add(0.0, -1.0, 0.0)) > this.getY() + 0.1;
    }

    /**
     * 操縦クライアントが検出した衝突を報告する。サーバーは機体が本当に何かに接している場合のみ受理するので、
     * 迷子のパケットが何も無い所に爆発を生み出すことはできない。
     *
     * <p><b>検算するのは機体の箱全部だ</b>（2026-09-14 修正）。以前は素の直方体——車輪の位置の小さな箱——だけを
     * 0.5 膨らませて訊いていたので、主翼や尾部で崖に当たった機体は胴体が何にも触れておらず、報告は必ず捨てられた。
     * 機体は壊れずに崖へ擦り付けられ続け、捨てられた報告はクライアントに残り、後の着陸で受理されていた
     * （{@link #CRASH_REPORT_TICKS}）。余裕には速さを足す（{@link #CRASH_CONTACT}）。
     *
     * <p><b>持っていない地面の上では検算しない。</b> 箱全部を訊くと素の直方体より広い範囲のブロックを引く。
     * そこに生成の終わっていない chunk があれば、{@code getBlockCollisions} はパケット処理の上で生成を待つ
     * （[[late-world-is-air-for-aircraft]]）。その tick は受理せず、クライアントは期限まで送り直す。
     */
    public void reportCrash() {
        double margin = CRASH_CONTACT + this.getVelocity().length();
        AABB plain = this.getBoundingBox().inflate(margin);
        AABB spread = this.placedBounds();
        AABB area = spread == null ? plain : new AABB(
                Math.min(plain.minX, spread.minX - margin), Math.min(plain.minY, spread.minY - margin),
                Math.min(plain.minZ, spread.minZ - margin), Math.max(plain.maxX, spread.maxX + margin),
                Math.max(plain.maxY, spread.maxY + margin), Math.max(plain.maxZ, spread.maxZ + margin));

        if (!this.holdsChunks(area)) {
            return;
        }

        // 空中で他の機体に当たった報告も受ける。ブロックだけの検算はそれを必ず捨てていた。
        if (!WorldShape.noCollision(this.level(), this, plain) || !this.hasRoomHere(-margin)
                || Hitboxes.touchedMachine(this, margin) != null
                || this.ledgeAhead(this.getNoseVector(), margin)) {
            this.crashing = true;
        }
    }

    @Override
    public void onRemovedFromLevel() {
        super.onRemovedFromLevel();
        // 機体が完全に消えたとき——破壊、破棄、別ディメンションへの移動——に回廊を手放す。手放すだけだ。これは
        // チャンクシステム自身の更新ループの内側から発火するので、そこでチケットを取るとチャンクがロードされ、
        // 反復の途中で同じループへ再入してしまう（DistanceManager.runAllUpdates の ConcurrentModificationException）。
        //
        // チャンクへアンロードされるだけのときは断じて手放さない。そこで解放するのは、機体を空中で永久に凍り
        // 付かせるデッドロックだった。誰も開いていないチャンクへ書き出された機体に次のtickは無いので、「次のtick
        // でまた要求する」は誰も守れない約束だった。そのチャンクを——ひいては機体を——ロードし戻す唯一の物が
        // そのチケットだったのだ。だからアンロードされた機体はチケットを保持する。チケットはワールドと共に保存
        // され、再起動後に回廊を復元し、機体は目覚めたとき自身の NBT に保存した集合と突き合わせる。
        if (this.getRemovalReason() != RemovalReason.UNLOADED_TO_CHUNK) {
            this.heldChunks = AircraftChunkLoader.release(this, this.heldChunks);
        }
    }

    /**
     * 機体の最期。飛行モデル側での呼び名で置いてある。処理は {@link VehicleEntityBase#wreck} の担当で、撃墜
     * でも斜面への激突でも同じだ。
     *
     * <p><b>{@code wreck} を直に呼ばず {@code destroy} を通す</b>（2026-09-14 修正）。試合に「1機失った」を伝える
     * 出口は {@code destroy} だけ（{@code Deathmatch.onVehicleDestroyed}）で、以前ここが {@code wreck} を直に呼んで
     * いた頃は、地面や水に突っ込んだ機体はチケットも減らず、キルログにも出ず、乗っていた者は出撃待ちに入らなかった。
     * 墜落には撃った者がいないので、出所は「壁に飛び込んだ」打撃にする——{@code Deathmatch.attackerOf} は誰も返さない。
     *
     * <p>残骸は二度数えない。落ちていく残骸がもう一度地面に当たって {@code crashing} が立っても、ここで止まる。
     */
    protected void crash() {
        if (this.level().isClientSide || this.isWrecked()) {
            return;
        }

        // 空中衝突は相手の機体も落とす。相手は自分の移動で触れに来ていないので、自分では墜落を立てない。
        if (Hitboxes.touchedMachine(this, CRASH_CONTACT) instanceof AircraftEntity other && !other.isWrecked()) {
            other.crashing = true;
        }

        this.destroy(this.damageSources().flyIntoWall());
    }

    /**
     * <b>飛んでいる機体は追跡から外れない。</b>
     *
     * <p>これは {@link com.ashvehicles.mixin.CorridorTicketMixin} と対になっており、片方だけでは入れられ
     * ない。あちらは回廊のチケットが地形の完成を待つのをやめさせる。待たなくなると、機体は「チケットは
     * 立っているが地形はまだ無い」chunk へ入る瞬間ができる。その瞬間に何が起きるかがここの話だ。
     *
     * <p>{@code Visibility} は {@code FullChunkStatus} から来て、その昇格は chunk の生成が<em>成功した後</em>
     * にしか通知されない（{@code ChunkHolder.scheduleFullChunkPromotion}）。だから地形が届くまでその
     * section は {@code HIDDEN} で、{@code PersistentEntitySectionManager.Callback.updateStatus} は
     * {@code stopTracking} を呼び、{@code ServerLevel.EntityCallbacks.onTrackingEnd} が
     * {@code onRemovedFromLevel} を呼ぶ。機体は tick を止めるのではなく<em>世界から消える</em>。
     *
     * <p>それを止められるのは {@code getEffectiveStatus} の1行だけだ——
     * {@code entity.isAlwaysTicking() ? Visibility.TICKING : visibility}。真を返せば、移動を理由に追跡が
     * 切れることが構造的に起こらなくなる。
     *
     * <p><b>これは「ロードされていない地面の上で物理を回す」という意味ではない。</b> 基底クラスのコメントが
     * 恐れているのはそれだが、このフラグにその力は無い。tick そのものは
     * {@code ServerLevel.tickEntities} の {@code inEntityTickingRange} が別に握っていて、そちらはチケット
     * 水準だけを見る。つまりフラグが買うのは {@code entityTickList} への在籍であって tick ではない。回廊は
     * 機体の下の chunk を entity-ticking の水準（31）で必ず押さえているので、tick は今まで通り来る。
     * 変わるのは、地形が数tick遅れて届く窓の間に機体が消えなくなることだけだ。
     */
    @Override
    public boolean isAlwaysTicking() {
        return true;
    }

    /**
     * <b>機体は落下距離を数えない。</b>
     *
     * <p>数えないのは、数えた結果が使われないからではなく、数えていること自体が飛行を止めていたからだ。
     *
     * <p>{@code Entity.move} は移動を確定する直前にこの一節を通る——
     * {@code if (this.fallDistance != 0.0F && d0 >= 1.0) level().clip(...FALLDAMAGE_RESETTING...)}。
     * 落下中の物が着地を柔らかくするブロックを掠めたかどうかを見るためのもので、歩く物には安い。機体には
     * 安くない。あの {@code clip} は<em>この tick に申告された移動の全長</em>を1ブロックずつ歩き、
     * その各点で {@code Level.getBlockState} を引く。そして {@code Level.getBlockState} は
     * {@code getChunk(x, z)}——{@code ChunkStatus.FULL} を {@code requireChunk = true} で——なので、
     * 通り道の chunk が1つでも未生成なら、その場でワールド生成が走り、tick スレッドが止まる。
     *
     * <p>巡航で1tick 17ブロック、F-22 で37ブロック。移動パケットは毎秒20個来る。しかも通り道は
     * <em>着地点だけではなく途中の全部</em>で、そこは {@link AircraftChunkLoader} の回廊が押さえている
     * 範囲より広い。未踏の空を高速で横切る機体が「引っかかる」感触の出所がこれだ。
     *
     * <p><b>そして一度飛べば、二度と消えない。</b> {@code fallDistance} を0に戻すのは
     * {@code checkFallDamage} の接地分岐だけで、この MOD が {@code resetFallDistance} を呼ぶのは乗員に
     * 対してだけ（{@link EjectionSeat}、{@link Hitboxes#carry}、{@link RemoteLink}）。機体自身は一度
     * 降下した時点で値を持ち、以後ずっとこの光線を撃ち続ける。
     *
     * <p>失う物はほぼ無い。ここが他にやっていたのは {@code fallOn} と {@code HIT_GROUND} で、つまり
     * 着陸した機体が農地を踏み荒らすことと、スライムブロックで跳ねることだ。機体が落下ダメージを受ける
     * ことは元から無い——墜落は {@link #detectCrash} が対気速度で判定する、まったく別の仕組みで、
     * そちらはここに一切依存していない。
     */
    @Override
    protected void checkFallDamage(double distance, boolean onGround, BlockState state, BlockPos pos) {
    }

    /** 爆発の後でチェストを出す。先に出すと、撒いたアイテムが機体自身の爆風で消える。 */
    @Override
    protected void burst(ServerLevel level) {
        super.burst(level);
        this.holdChests.spill();
    }

    /** 地面（水・甲板）にいるか地形へ突っ込んだ時はその場で。空中衝突は落ちてから。 */
    @Override
    protected boolean burstsNow() {
        return this.wreckHasComeToRest()
                || this.crashing && !(Hitboxes.touchedMachine(this, CRASH_CONTACT) instanceof AircraftEntity);
    }

    /**
     * 機体が機体でなくなった瞬間に停止処理を行う。
     *
     * <p>3つあり、いずれも放置すれば焼けた機体で起こり続けることだ。エンジンは停止するので音量は0。主翼の下に
     * 吊っていた物は機体と共に吹き飛んだのでパイロンは空——誰にも降ろさせない無傷のミサイルを積んだ黒焦げの残骸
     * は、何も積んでいない残骸より悪い。
     *
     * <p>そして機体はもう回転していない。これはここよりクライアント側で効く。クライアントは姿勢更新の間、最後の
     * 角速度を継続して機体を描くので、きついバンク中に全損した残骸は放置すると永久にロールし続ける。姿勢を現在値
     * へスナップすれば、何も動かさずに角速度0を公開できる。
     */
    @Override
    protected void onWrecked() {
        // 残骸は腹で寝ている機体ではない。転がりと地形への当たりは残骸の側（wreckTick）が持っており、腹の
        // 沈み込みと床の線を持ち込むとそちらの前提が崩れる。
        this.entityData.set(DATA_BELLY, false);
        this.setThrottle(0.0F);
        this.thrustLevel = 0.0F;
        this.reheatCommanded = false;
        this.gateHeld = 0;
        this.reheat = 0.0F;
        this.entityData.set(DATA_AFTERBURNER, 0.0F);
        this.input = AircraftInput.NONE;
        // 既に処理済み。放置すると落下の毎tickで crash() が再び呼ばれ、その都度 wreck() が「やることが無い」と
        // 判断する羽目になる。
        this.crashing = false;
        this.weapons.clear();
        this.clearDesignation();
        this.entityData.set(DATA_WEAPONS, this.weapons.syncTag());
        this.snapAttitude(this.attitude);
    }

    /**
     * <b>撃墜されたパイロットは機体と一緒に落ちる。</b>
     *
     * <p>被弾した瞬間に空中へ放り出されるのは、その出来事の中で唯一起きなかったことだ。実際に起きるのは
     * 「まだ座っていて、もう飛んでいない」数秒間で、その間にできることは1つしかない——ハンドルを引くか、
     * 引ける座席が無ければ地面が来るのを見るか。{@link EjectionSeat} が用意しているのはこの数秒であり、
     * ここが無ければ座席は「引く暇の無い装備」でしかなかった。
     *
     * <p>降ろす仕事は残骸が地面に着いてからで、{@link #wreckHasComeToRest} が判定する。
     */
    @Override
    protected boolean holdsCrewToTheGround() {
        return true;
    }

    /**
     * 残骸が地面に着いたか。乗員を抱えている間だけ問われる。
     *
     * <p>速度からは読まない。パイロットが乗っている限り機体を動かしているのはそのクライアントで、サーバー
     * 側の {@code deltaMovement} は位置パケットで更新されないから毎tick古い値のままだ——それを読めば、まだ
     * 落ちている残骸が着地したことになり、抱える意味そのものが消える。位置は正直に届いているので、位置から
     * 問う。
     *
     * <p>問い合わせの前に chunk を確かめる。無い chunk は空気として読まれるので、ロードの追いつかない空を
     * 落ちている残骸が「何にも当たっていない」と答えるのは正しいが、生成を起こしてまで訊く価値は無い。
     */
    @Override
    protected boolean wreckHasComeToRest() {
        if (this.onGround() || this.verticalCollision || this.isInWater()) {
            return true;
        }

        if (!hasChunkAt(this.level().getChunkSource(), this.getX(), this.getZ())) {
            return false;
        }

        return !WorldShape.noCollision(this.level(), this, this.getBoundingBox().inflate(WRECK_CONTACT));
    }

    /**
     * 残骸としての1tick。推力も揚力も操縦も無く、重力と空気だけが掛かる。
     *
     * <p>落ちた残骸がどう転がるかは、ここではなく箱が決める（2026-11-11）。重力で落ち、壊れた瞬間の回りを
     * 重心のまわりに保ち、地面に触れた箱の所で {@link BodyContact} の衝撃を受ける——翼端から落ちれば翼端を
     * 支点に側転し、機首から落ちれば前へつんのめり、腹で落ちれば摩擦で止まるまで滑る。以前の「滑る向きへ
     * 転がる回りへ寄せる」「止まりかけたら腹か背中へ寝かせる」は形を見ない作り物だったので外した。
     *
     * <p>速度はデルタ移動そのもの。{@code move} が箱で止めた軸を0にしても、{@link #wreckOverTerrain} が当たる前の
     * 速度から衝撃を解いて書き直す——地面へ向かった分は奪われ、地面に沿った分は摩擦の分だけ減って残る。
     */
    private void wreckTick() {
        if (!this.spinTaken) {
            this.spinTaken = true;
            this.spin = this.spin.add(this.lastSpin);
        }

        Vec3 velocity = this.getDeltaMovement();
        this.setDeltaMovement(velocity.x * WRECK_DRAG, velocity.y * WRECK_DRAG - GRAVITY, velocity.z * WRECK_DRAG);
        this.spin = limitSpin(this.spin.scale(WRECK_SPIN_DRAG), WRECK_SPIN_MAX);
        this.knockShift = this.turnAboutCentre(this.spin);
    }

    private static Vec3 limitSpin(Vec3 spin, double most) {
        double rate = spin.length();

        return rate > most ? spin.scale(most / rate) : spin;
    }

    /**
     * 残骸の回りが箱を地面へ入れたなら、回りを戻してそこで弾く。{@link #turnedIntoTerrain} の残骸版で、墜落の
     * 判定は無い。
     *
     * <p>転がる残骸では毎tickのように起きる。側転している機体の翼は回るたびに地面を叩き、叩いた所を支点に
     * 次の回りが決まる。当たった点が分からない（箱が自分の中心のまわりに回っただけ）なら回りを地面の分だけ削る。
     */
    private void wreckTurnedIntoTerrain(Quaternionf before) {
        TurnedIn hit = this.undoTurnIntoTerrain(before);

        if (hit == null) {
            return;
        }

        if (hit.found().isEmpty()) {
            this.spin = this.spin.scale(WRECK_GROUND_SPIN_KEEP);

            return;
        }

        BodyContact.Response response = BodyContact.resolve(BodyContact.Body.of(hit.placed()), hit.found(),
                this.getDeltaMovement(), this.spin, WRECK_RESTITUTION, WRECK_GRIP, 0.0);

        this.setDeltaMovement(response.linear());
        this.spin = limitSpin(response.angular(), WRECK_SPIN_MAX);
    }

    /**
     * 移動の後、残骸を地形に当てる。
     *
     * <p>3つ。(1) 箱が当たった所で剛体の衝撃を解き、速度と回りを書き直す——これが残骸の転がりの本体。
     * (2) それでも箱が地形に埋まっていれば上へ押し出す（回転は掃引されないので、深く入った箱は
     * {@link #wreckTurnedIntoTerrain} の後でも残りうる。押し出せなければ回りを捨てる）。
     * (3) 地面を滑っていて横から段に阻まれたなら、{@link #WRECK_CLIMB} までは登らせる。ブロックの世界の斜面は
     * 段の連なりで、箱をそのまま当てると上り斜面のどの段でも残骸が止まってしまうから。登れたらその段の横の当たりは
     * 衝撃に数えない。
     *
     * @param requested この tick に求めた移動（衝撃は当たる前のこの速度から解く）
     */
    private void wreckOverTerrain(Vec3 requested) {
        Vec3 start = this.position();
        List<BodyContact.Contact> hits = new ArrayList<>(this.contacts);

        if (!this.hasRoomHere(EMBEDDED_MARGIN)) {
            double reach = Math.max(this.getStats().hitbox().height(), 1.0F) + WRECK_LIFT_SPARE;

            for (double up = WRECK_LIFT_STEP; up <= reach; up += WRECK_LIFT_STEP) {
                this.setPos(start.x, start.y + up, start.z);

                if (this.hasRoomHere(EMBEDDED_MARGIN)) {
                    this.verticalCollision = true;
                    // 地面が受け止めた。下へ向かう速さは奪い、回りは地面の分だけ削る。
                    Vec3 velocity = this.getDeltaMovement();
                    this.setDeltaMovement(velocity.x, Math.max(velocity.y, 0.0), velocity.z);
                    this.spin = this.spin.scale(WRECK_GROUND_SPIN_KEEP);

                    return;
                }
            }

            // 押し出せない。元の高さに戻し、回りを捨てる。
            this.setPos(start.x, start.y, start.z);
            this.spin = Vec3.ZERO;

            return;
        }

        if (this.climbStep(requested, start)) {
            // 段を登った。横の当たりは登ったことで済んでいるので、床の当たりだけを解く。
            hits.removeIf(contact -> contact.normal().y < 0.5);
        }

        if (hits.isEmpty()) {
            return;
        }

        Vec3 velocity = this.getDeltaMovement();
        // 当たる前の速度から解く。move が箱で止めた軸を0にしているが、それは「止まった」であって答えではない。
        // 素の直方体（車輪の位置）が止めた軸だけは、バニラが0にしたまま。
        Vec3 before = new Vec3(
                (this.bareStops & 1) != 0 ? velocity.x : requested.x,
                (this.bareStops & 2) != 0 ? velocity.y : requested.y,
                (this.bareStops & 4) != 0 ? velocity.z : requested.z);
        BodyContact.Response response = BodyContact.resolve(BodyContact.Body.of(this.placedBoxes()), hits,
                before, this.spin, WRECK_RESTITUTION, WRECK_GRIP, 0.0);
        Vec3 after = response.linear();
        Vec3 spin = limitSpin(response.angular(), WRECK_SPIN_MAX);

        // 止まった。地面に置かれた残骸が、衝撃の解き残しで毎tick少しずつ回り続けないように。傾いて支えを失って
        // いる残骸は重力の衝撃だけでこれを超える回りを得るので、倒れるべき物は倒れ続ける。
        if (after.horizontalDistance() < WRECK_REST_SPEED && spin.length() < WRECK_SLEEP_SPIN) {
            after = new Vec3(0.0, after.y, 0.0);
            spin = Vec3.ZERO;
        }

        this.setDeltaMovement(after);
        this.spin = spin;
    }

    /**
     * 地面を滑る残骸を、横から阻んだ段の上へ登らせる。登れたら true。
     *
     * <p>登った高さは速度に残さない。持ち上げた分まで勢いにすると、残骸が段ごとに跳ね上がる。
     */
    private boolean climbStep(Vec3 requested, Vec3 start) {
        if (!this.horizontalCollision) {
            return false;
        }

        Vec3 across = new Vec3(requested.x, 0.0, requested.z);
        Vec3 made = new Vec3(this.lastTravel.x, 0.0, this.lastTravel.z);

        if (across.length() - made.length() < 1.0E-3) {
            return false;
        }

        Vec3 travelled = this.lastTravel;

        // 登れる高さを探して、そこから残りを進む。move を使うので箱の掃引は効いたまま。
        for (double up = WRECK_LIFT_STEP; up <= WRECK_CLIMB; up += WRECK_LIFT_STEP) {
            this.setPos(start.x, start.y + up, start.z);

            if (!this.hasRoomHere(EMBEDDED_MARGIN)) {
                continue;
            }

            this.move(MoverType.SELF, across.subtract(made));
            Vec3 gained = this.position().subtract(start.x, start.y + up, start.z);

            if (gained.horizontalDistance() > WRECK_CLIMB_MIN) {
                this.horizontalCollision = false;
                this.verticalCollision = true;
                this.lastTravel = new Vec3(travelled.x + gained.x, Math.max(travelled.y, 0.0),
                        travelled.z + gained.z);
                this.setDeltaMovement(requested.x * WRECK_CLIMB_KEEP, Math.max(requested.y, 0.0),
                        requested.z * WRECK_CLIMB_KEEP);

                return true;
            }

            break;
        }

        this.setPos(start.x, start.y, start.z);
        this.lastTravel = travelled;

        return false;
    }

    @Override
    public double mass() {
        float written = this.getStats().airframe().mass();

        if (written > 0.0F) {
            return written;
        }

        // 書かれていなければ箱から。F-16（6×3）でおよそ 10 トン。
        float width = Math.max(this.getStats().hitbox().width(), 1.0F);

        return Math.max(width * width * this.getStats().hitbox().height() * 95.0, 300.0);
    }

    /**
     * 押しを足す。速度へそのまま、重心から外れた分は回りへ。生きている機体は一度だけ揺すられ、残骸は回り続ける。
     */
    @Override
    public void applyShove(Vec3 impulse, Vec3 at, boolean tilts) {
        if (this.isCargo()) {
            return;
        }

        // 残骸の速度もデルタ移動そのもの（wreckTick）なので、ここへ足すだけで残骸にも効く。
        this.setDeltaMovement(this.getDeltaMovement().add(impulse));

        // 重心と回りにくさは箱から（BodyContact）。箱の無い機体だけ従来の目安で。
        List<Hitbox> boxes = this.placedBoxes();
        Vec3 kick;

        if (!boxes.isEmpty()) {
            BodyContact.Body body = BodyContact.Body.of(boxes);
            kick = body.inverse(at.subtract(body.centre()).cross(impulse));
        } else {
            Vec3 centre = this.position().add(Attitude.toWorld(this.attitude,
                    new Vec3(0.0, this.getStats().hitbox().height() * 0.5, 0.0)));
            double inertia = Math.max(this.reach() * this.reach() / 3.0, 1.0);
            kick = at.subtract(centre).cross(impulse).scale(1.0 / inertia);
        }

        if (!tilts) {
            return;
        }

        if (this.isWrecked()) {
            this.spin = this.spin.add(kick);

            return;
        }

        double angle = Math.min(kick.length(), SHOVE_JOLT_MAX);

        if (angle > 1.0E-4) {
            Vec3 axis = kick.normalize();
            this.setAttitude(new Quaternionf().rotateAxis((float) angle, (float) axis.x, (float) axis.y,
                    (float) axis.z).mul(this.attitude));
        }
    }

    // ------------------------------------------------------------------
    // 搭乗
    // ------------------------------------------------------------------

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        // クライアントにこれを判断する立場は無く、試みてもならない。誰も操縦していない機体の移動を回すことは
        // 無いので、機体がどれだけしっかり車輪で座っていても向こうでは onGround() が false であり、そこから導く
        // 答えは全て誤りだ。
        //
        // 誤り以上に厄介なのは、クリックを消費しない答えが、同じ操作をもう一方の手で最初からやり直させることだ。
        // その時点でゲームは既に1回目をサーバーへ送っている。メインハンドで搭載したパイロンが、直後に空のオフ
        // ハンドで降ろされていた——傍目には機体が兵装を受け付けていないようにしか見えない。だからクライアントは
        // 全てに yes を返し、実際に何が起きたかはサーバーが決める。
        // 染料を持ったクリックは塗装の一覧を開く。画面はクライアントの物なので、ここだけはクライアントが
        // 自分で決める。開くのはクリックした本人の画面だけで、サーバーは何もしない（CONSUME で乗車も
        // パイロンも止める）。選んだ塗装は画面が LiveryPayload で送る。パイロンの箱を叩いても同じ
        // （VehiclePart.interact が染料を素通しする）。
        if (player.getItemInHand(hand).getItem() instanceof net.minecraft.world.item.DyeItem
                && !this.isWrecked()) {
            if (this.level().isClientSide) {
                com.ashvehicles.client.screen.LiveryScreen.open(this);
                return InteractionResult.SUCCESS;
            }

            return InteractionResult.CONSUME;
        }

        if (this.level().isClientSide) {
            return InteractionResult.SUCCESS;
        }

        // 鎖か鋏を持っていれば、それは牽引の操作。TowChain 参照。
        InteractionResult chained = TowChain.interact(this, player, hand);

        if (chained != null) {
            return chained;
        }

        InteractionResult chest = this.holdChests.interact(player, player.getItemInHand(hand));

        if (chest != InteractionResult.PASS) {
            return chest;
        }

        // 視線がパイロンを貫いたクリックは、ゲームがどの箱へ渡したかに関わらずそのパイロンへのクリックだ。
        //
        // ピック任せにせずここで決める必要がある。パイロンの箱は大抵主翼の箱の内側にあるからだ。ゲームは視線が
        // 最初に入った箱へクリックを渡すが、大半の角度ではそれが主翼になる。放置すると、主翼下のパイロンへ手を
        // 伸ばしたつもりがコックピットへ乗り込むことになる。意図と正反対で、起きてしまうと反論しにくい。
        //
        // 差し出す物が無いパイロン——空のパイロンに素手——は PASS を返し、クリックはそのまま下へ流れて通常の
        // 意味を持つ。
        //
        // しゃがんでいる者だけは例外で、それはステーションではなく機体そのものを指す。主翼下面の大半はクリック
        // の観点ではパイロンなので、これが無いとレンチで機体を畳むことができない——手が届く場所が全部
        // 「そこの兵装を1つ外す」になってしまう。{@code VehiclePart.interact} が同じ規則を守っている。
        VehiclePart pylon = player.isSecondaryUseActive() ? null : this.pylonInSight(player);

        if (pylon != null) {
            InteractionResult reached = this.interactPylon(player, hand, pylon.getPylon());

            if (reached.consumesAction()) {
                return reached;
            }
        }

        ItemStack held = player.getItemInHand(hand);

        // 弾薬箱も搭乗より先に見る。ベルトを抱えて機体へ歩み寄る者は内蔵砲を装填したいのであって、乗り
        // 込みたいのではない。入る砲が無ければクリックは素通りして通常の意味を持つ——満載の機体を撫でて
        // ベルトを1本失うことは起きない。戦車が弾薬箱を受ける場所と同じ位置づけ。
        // 名前の付いた1弾種は、汎用の弾薬箱より先に見る。徹甲弾のベルトを抱えて歩み寄る者は、その弾を
        // 積みたいのであって「機関砲弾なら何でも」ではない。地上車両が同じ順で見る。
        if (held.getItem() instanceof AmmunitionItem round) {
            InteractionResult loaded = this.loadRound(player, held, round.getAmmunitionId());

            if (loaded.consumesAction()) {
                return loaded;
            }
        }

        // 燃料缶を持って機体へ歩み寄る者は給油したいのであって、乗り込みたいのではない。兵装と同じ理由で
        // 搭乗より先に置く。満タンなら缶は減らず、クリックは素通りして通常の意味を持つ——それが「満タンの
        // 機体をうっかり撫でて缶を1個失う」を防いでいる。
        if (held.getItem() instanceof FuelItem && FuelItem.refuel(this, player, held)) {
            return InteractionResult.CONSUME;
        }

        // パイロンに載せられる物は、クリックが持ちえた他のどの意味よりも優先してパイロンに載る。ミサイルを
        // 持って駐機中の機体へ歩み寄る者は武装させたいのであって、乗り込みたいのでも機体をポケットへ畳みたいの
        // でもない。
        //
        // 載せられるかどうかは、試した後ではなくクリックを消費する前に判定する。さもないと空きパイロンが無い
        // 機体はクリックを飲み込んで何もせず、ゲームがプレイヤーを無視しているように見える。収まる場所の無い
        // 兵装を差し出せば、クリックは素通りして通常の意味を持つ。
        if (this.canBeArmedWith(held)) {
            if (this.fitAnywhere(held)) {
                this.report(player, "message.ashvehicles.mounted", held.getHoverName());
                held.consume(1, player);
                this.entityData.set(DATA_WEAPONS, this.weapons.syncTag());
            }

            return InteractionResult.CONSUME;
        }

        // 吊る場所はもう無いが、吊ってある同じ物にまだ弾が入る。半分撃ったガンポッドを翼から降ろさずに満たす
        // 手段であり、弾庫が担っていた仕事のうち「補給」だった部分の行き先。搭載より後に置くのは、新品を差し
        // 出した者がまず空きレールへ吊りたいからだ。
        if (held.getItem() instanceof WeaponItem store && this.isParked()) {
            InteractionResult loaded = this.reloadWith(player, held, store.getWeaponId(), ANY_STATION);

            if (loaded.consumesAction()) {
                return loaded;
            }
        }

        if (held.getItem() instanceof WrenchItem) {
            return this.dismantle(player);
        }

        // 弾や吊り物を持ったクリックは搭載の操作。入らなくても乗せず、理由の候補を言う。
        if (isStore(held) || held.getItem() instanceof AmmunitionItem) {
            this.report(player, "message.ashvehicles.cannot_load", held.getHoverName());
            return InteractionResult.CONSUME;
        }

        return player.startRiding(this) ? InteractionResult.CONSUME : InteractionResult.PASS;
    }

    /**
     * レンチで機体を解体する。まず兵装を1つずつ、それが済んでから機体本体。
     *
     * <p>この順序こそ、1か所でまとめて行う理由の全てだ。搭載したまま畳んだ機体はアイテムへ戻り、吊っていた物を
     * 黙って全部持って行ってしまう。だから機体が畳まれる前にパイロンは空でなければならない。
     *
     * <p>どの兵装が外れるかは大抵ここへ来る前に決まっている。特定のパイロンへ向けたレンチは、そのパイロンへの
     * クリックとして処理されるからだ。ここが答えるのは機体全体へ向けたレンチであり、最後に搭載したステーション
     * から遡って外していく。
     */
    private InteractionResult dismantle(Player player) {
        // 残骸は先に、別の答えを返す。外す兵装も畳む機体ももう無く、片付けるべき残骸とその中の金属があるだけ
        // だ。駐機していることも求めない。落下中の全損機も全損機であり、着地を待たせて得る物は何も無い。
        if (this.isWrecked()) {
            return this.salvage();
        }

        // 地上作業であり、誰か座っている間は不可。数えるのは乗員だけ——積み荷の車両は席に座っておらず、
        // 翼の下のパイロンを外す作業の邪魔にもならない。
        if (this.crewAboard() > 0 || !this.isParked()) {
            return InteractionResult.PASS;
        }

        // シフトを添えたレンチは外さずに畳む。兵装・弾・燃料はアイテムの中に残り、置けばそのまま戻る。
        if (player.isShiftKeyDown()) {
            ItemStack packed = this.packedItem();
            this.discard();

            if (!player.addItem(packed)) {
                player.drop(packed, false);
            }

            return InteractionResult.CONSUME;
        }

        if (this.weapons.hasRemovable()) {
            ItemStack removed = this.weapons.strip();
            this.entityData.set(DATA_WEAPONS, this.weapons.syncTag());

            if (!player.addItem(removed)) {
                player.drop(removed, false);
            }

            return InteractionResult.CONSUME;
        }

        this.holdChests.spill();
        this.destroy(this.getDropItem());

        return InteractionResult.CONSUME;
    }

    /**
     * 特定のステーション1つへのクリック。そのステーションだけを意味し、他は意味しない。
     *
     * <p>受け取れる物を差し出せば受け取り、レンチを差し出せば最も外側に保持している物を返す。どちらも搭乗へは
     * 素通りしない。ステーションへ手を伸ばした者はコックピットへ手を伸ばしたのではないし、満載のステーションを
     * 「乗ってよい」の合図と解釈するのは、意図的な照準への答えとしてひどい。
     *
     * <p><b>ステーションが受け取る物は、その種類と現在の搭載状況で決まる。</b>兵装パイロンは空のときラックを
     * 受け取り、ラックが載れば兵装を受け取る——空のパイロンへミサイルを差し出しても何も起きない。空のパイロンには
     * ミサイルを吊る物が無いからだ。特殊ステーションはポッドを1つ受け取り、ラックは決して受け取らない。
     * {@link WeaponMounts} 参照。
     *
     * <p>それ以外——とりわけ素手——は背後の機体へそのまま通す。ステーションの箱は主翼の箱の内側にあるので、
     * クリックにとっては主翼の下面全体がステーションだ。素手で外せるようにしたら、武装した機体へ歩み寄って乗り
     * 込むだけで、通りすがりに兵装をエプロン中へ撒き散らすことになる。
     */
    public InteractionResult interactPylon(Player player, InteractionHand hand, int slot) {
        if (this.level().isClientSide) {
            return InteractionResult.SUCCESS;
        }

        // 武装は地上作業であり、ステーションはそれ以外何もしない。搭乗もさせないし機体も畳まない。ステーション
        // は物を吊るための場所で、吊ることも外すこともできないクリックは単に何もしない。乗りたい者には機体の
        // 残り全部がクリック対象として残っている。
        //
        // 残骸にステーションは存在しない。パイロンは空で兵装を吊る物も無いので、クリックは背後の機体へ流れ、
        // そこでレンチが残骸を片付ける。
        if (this.isWrecked() || !this.isParked()) {
            return InteractionResult.PASS;
        }

        ItemStack held = player.getItemInHand(hand);

        if (this.fitAt(slot, held)) {
            this.report(player, "message.ashvehicles.mounted", held.getHoverName());
            held.consume(1, player);
            this.entityData.set(DATA_WEAPONS, this.weapons.syncTag());

            return InteractionResult.CONSUME;
        }

        // 満載のラックへ同じ兵装を差し出したなら、それは「装填」だ。ステーションを名指ししたクリックが機体
        // 全体へのクリックより出来ることが少ない理由は無い。補給先はこのステーションだけ——名指しした以上、
        // 反対の翼のポッドが黙って満たされてはならない。
        if (held.getItem() instanceof WeaponItem store) {
            InteractionResult loaded = this.reloadWith(player, held, store.getWeaponId(), slot);

            if (loaded.consumesAction()) {
                return loaded;
            }
        }

        // 「決して受け取れない物」ではなく「今は受け取れない物」を差し出した場合——空のパイロンへミサイル、
        // 既にラックのあるパイロンへラック。クリックは消費され何も起きない。明らかにこのステーションで作業中の
        // 者への答えとしてはそれが正しい——素通りさせると、持ち物を間違えただけでコックピットへ入ってしまう。
        if (isStore(held)) {
            this.report(player, "message.ashvehicles.cannot_load", held.getHoverName());
            return InteractionResult.CONSUME;
        }

        // 取り外しには工具が要る。機体本体の解体と同じだ。兵装を持ったままの2度目のクリックは、次を搭載しよう
        // としている者であって、前のを取り消そうとしている者ではない。
        if (held.getItem() instanceof WrenchItem && this.weapons.canStripAt(slot)) {
            ItemStack removed = this.weapons.strip(slot);
            this.entityData.set(DATA_WEAPONS, this.weapons.syncTag());

            if (!player.addItem(removed)) {
                player.drop(removed, false);
            }

            return InteractionResult.CONSUME;
        }

        return InteractionResult.PASS;
    }

    /**
     * 手持ちの兵装アイテム1個を、既に吊ってある同じ兵装へ注ぎ込む。
     *
     * <p><b>通貨は「発」で、アイテムは財布。</b> 60発残ったポッドは60発分の補給であり、入りきらなかった分は
     * 中身の残ったポッドとして手元へ戻る——満載間際の兵装へ新品を差し出しても、残りは失われない。弾庫が
     * 「半分のベルトを半分のまま返す」ことでやっていたのと同じ取り決めを、手の中で行う。
     *
     * @param slot 補給先を1ステーションに限るならその番号。{@link #ANY_STATION} なら機体上のどこでも
     * @return 何発か入ったなら CONSUME。入る先が無ければ PASS で、クリックは本来の意味へ流れる
     */
    private InteractionResult reloadWith(Player player, ItemStack held, ResourceLocation weapon, int slot) {
        WeaponDefinition fitted = Definitions.weapon(weapon);

        // 増槽だけはここを通さない。増槽の「残弾」は燃料であり、素直に通せば1本を溶かして吊ってある方へ
        // 注ぐ処理になる。増槽を満たすのは燃料缶で、空にした物を投棄して新しい1本を吊るのも変わらず正しい。
        if (fitted.type() == WeaponDefinition.Type.TANK) {
            return InteractionResult.PASS;
        }

        int capacity = fitted.ammo();
        int stored = WeaponItem.ammoOf(held);
        // 残弾の記載が無ければ満載。そこから1発も撃たれていないということ。
        int offered = stored < 0 ? capacity : stored;
        Component name = held.getHoverName();
        int taken = this.weapons.reload(slot, weapon, offered);

        if (taken <= 0) {
            return InteractionResult.PASS;
        }

        held.consume(1, player);

        // 余りは中身の残ったポッドとして返す。クリエイティブでは元のアイテムが減っていないので、返す物も無い。
        if (taken < offered && !player.getAbilities().instabuild) {
            ItemStack rest = WeaponItem.stackOf(weapon, offered - taken);

            if (!player.addItem(rest)) {
                player.drop(rest, false);
            }
        }

        this.entityData.set(DATA_WEAPONS, this.weapons.syncTag());
        this.report(player, "message.ashvehicles.reloaded", name, taken, this.weapons.ammoOf(weapon));

        return InteractionResult.CONSUME;
    }

    /**
     * 手にある1弾種を、それを受け付ける内蔵砲へ積む。
     *
     * <p>機体の砲が持てるベルトは1本なので、別の弾種が残っている砲は受け取らない
     * （{@code WeaponMounts.loadRound} 参照）。撃ち尽くせば入る。
     *
     * @return 何か入ったなら CONSUME。入らなければ PASS で、クリックは本来の意味へ流れる
     */
    private InteractionResult loadRound(Player player, ItemStack held, ResourceLocation round) {
        if (this.isWrecked() || !this.isParked()) {
            return InteractionResult.PASS;
        }

        WeaponMounts.Resupply loaded = this.weapons.loadRound(round, held.getCount());

        if (loaded == null) {
            return InteractionResult.PASS;
        }

        held.consume(loaded.taken(), player);
        WeaponMounts.playLoadSound(this, true);
        this.entityData.set(DATA_WEAPONS, this.weapons.syncTag());
        // 何がどこへ入ったかを言う。砲の名前だけでは足りない——同じ砲に何種類も入るので、入ったのが
        // どれかこそ知りたいことだ。
        this.report(player, "message.ashvehicles.loaded_belt",
                Component.literal(weaponLabel(loaded.weapon())),
                Component.translatable("item." + round.getNamespace() + "." + round.getPath()),
                loaded.rounds(), loaded.capacity());

        return InteractionResult.CONSUME;
    }

    /**
     * 出撃整備。燃料を満たしたうえで、内蔵砲のベルトを満たす。
     *
     * <p>翼下の物には触れない。あちらはそれ自体がアイテムであり、何をいくつ吊るかは注文書
     * （{@code match/Loadout}）が既に決めている。ここで満たすのは、ファイルが機体に与えていて誰も
     * 選べない砲だけだ。
     *
     * <p>弾種を並べた砲には最初の1種を入れる。飛びながら替えられない以上、出撃時に選ばれた1本が
     * その出撃のベルトになる（{@code AircraftDefinition.Hardpoint.ammunition} 参照）。
     */
    @Override
    public void rearm() {
        super.rearm();

        if (this.level().isClientSide) {
            return;
        }

        List<AircraftDefinition.Hardpoint> hardpoints = this.getStats().hardpoints();

        for (AircraftDefinition.Hardpoint hardpoint : hardpoints) {
            if (!hardpoint.isFixed()) {
                continue;
            }

            if (!hardpoint.ammunition().isEmpty()) {
                while (this.weapons.loadRound(hardpoint.ammunition().get(0), Integer.MAX_VALUE) != null) {
                    // 満ちた砲から次の砲へ。
                }
            }
        }


        this.entityData.set(DATA_WEAPONS, this.weapons.syncTag());
    }

    /**
     * 砲の呼び名。計器が出しているのと同じ形で、ファイル名をそのまま読む。
     *
     * <p>機体の砲には「主砲」「同軸」のような決まった呼び名が無い。座席と砲座の対応は機体ごとに違い、
     * 同じ砲が機首にも翼根にも付く。乗員にとっての名前はそこに載っている砲の名前だけだ。
     */
    private static String weaponLabel(ResourceLocation weapon) {
        return weapon.getPath().replace('_', '-').toUpperCase(Locale.ROOT);
    }

    /**
     * 地上作業の結果を、それを行った者のホットバー上へ1行で。
     *
     * <p>音だけでは足りない。機外に立っている者の画面にはこの機体の計器が1つも出ておらず、翼下で何が起きたか
     * ——何が載ったか、何発入ったか、あと何発入るか——を言える場所が他に無い。チャットではなくアクションバー
     * なのは、これが履歴に残す知らせではなく「今のクリックの手応え」だからだ。
     */
    private void report(Player player, String key, Object... args) {
        player.displayClientMessage(Component.translatable(key, args), true);
    }

    /**
     * プレイヤーの視線が通る最も手前のパイロン。どれにも当たらなければ null。
     *
     * <p>パイロンの箱と主翼の箱が同じ空間を占めるので必要になる。ゲームは視線が最初に入った箱へクリックを渡す
     * が、主翼の下ではそれは主翼だ。だから視線上で最手前でないパイロンは決して届かなくなる。パイロンだけに対して
     * 視線を通せば、プレイヤーが実際に問うていた問いに答えられる。
     *
     * <p>「機体に最も近い」ではなく「視線上で最も手前」。同じ主翼の内側と外側に兵装を積む機体は両方が同時に視界
     * に入るので、手前にある方が指されている物だ。
     */
    @Nullable
    private VehiclePart pylonInSight(Player player) {
        Vec3 eye = player.getEyePosition();
        Vec3 reach = eye.add(player.getViewVector(1.0F).scale(player.entityInteractionRange()));
        VehiclePart nearest = null;
        double closest = Double.MAX_VALUE;

        for (VehiclePart part : this.parts) {
            if (!part.isPylon() || !part.isPickable()) {
                continue;
            }

            Optional<Vec3> hit = part.clip(eye, reach, 0.0);

            if (hit.isEmpty()) {
                continue;
            }

            double distance = eye.distanceToSqr(hit.get());

            if (distance < closest) {
                closest = distance;
                nearest = part;
            }
        }

        return nearest;
    }

    /**
     * このハードポイントが、今あるいは後でプレイヤーが物を吊れる物か。機体に固定された機銃ではなくパイロンか。
     *
     * <p>パイロン自身の箱が「そもそも届く価値があるか」を判断するために問う。残骸には1つも無い。ステーションは
     * 機体と共に吹き飛び、できることは何も無いので、全ての箱が身を引いてクリックを背後の機体へ届かせる——そこで
     * レンチが残骸を片付ける。両側に届く状態から両側で算出するので、どのクリックが何を狙っていたかについて
     * クライアントとサーバーの見解が一致する。
     */
    public boolean isLoadablePylon(int slot) {
        if (this.isWrecked()) {
            return false;
        }

        List<AircraftDefinition.Hardpoint> hardpoints = this.getStats().hardpoints();

        return slot >= 0 && slot < hardpoints.size() && !hardpoints.get(slot).isFixed();
    }

    /**
     * このスタックが今この機体に取り付けられる物か。種類が正しく、受け取れる場所が機上にあり、機体が車輪の上で
     * 静止していること。武装は地上作業だ。
     *
     * <p>両側に届く状態から両側が自力で算出するので、通知無しでもクリックの意味についてクライアントとサーバーの
     * 見解が一致する。
     */
    private boolean canBeArmedWith(ItemStack held) {
        if (!this.isParked()) {
            return false;
        }

        if (held.getItem() instanceof RackItem rack) {
            return this.weapons.hasBarePylon(rack.getRackId());
        }

        if (held.getItem() instanceof EquipmentItem pod) {
            return this.weapons.hasBareSpecial(pod.getEquipmentId());
        }

        return held.getItem() instanceof WeaponItem weapon && this.weapons.canMount(weapon.getWeaponId());
    }

    /** この機体が受け取れるかどうかに関わらず、ステーションに載る3種のいずれかか。 */
    private static boolean isStore(ItemStack held) {
        return held.getItem() instanceof WeaponItem || held.getItem() instanceof RackItem
                || held.getItem() instanceof EquipmentItem;
    }

    /**
     * 手持ちの物を指定ステーションへ1つ載せる（そのステーションが受け取るなら）。
     *
     * <p>どのアイテムが搭載機構の3つの入口のどれへ行くかを知っている唯一の場所。ステーションへのクリックと機体
     * 全体へのクリックが同じ規則で武装するようにするためだ。
     *
     * @return 何か載ったか。スタックから消費すべきかどうかも兼ねる
     */
    private boolean fitAt(int slot, ItemStack held) {
        if (held.getItem() instanceof RackItem rack) {
            return this.weapons.fitRackAt(slot, rack.getRackId());
        }

        if (held.getItem() instanceof EquipmentItem pod) {
            return this.weapons.fitEquipmentAt(slot, pod.getEquipmentId());
        }

        return held.getItem() instanceof WeaponItem weapon
                && this.weapons.mountAt(slot, weapon.getWeaponId(), WeaponItem.ammoOf(held));
    }

    /** 同じ処理を、受け取れる最初のステーションに対して行う版。機体へのクリックの意味。 */
    private boolean fitAnywhere(ItemStack held) {
        if (held.getItem() instanceof RackItem rack) {
            return this.weapons.fitRack(rack.getRackId());
        }

        if (held.getItem() instanceof EquipmentItem pod) {
            return this.weapons.fitEquipment(pod.getEquipmentId());
        }

        return held.getItem() instanceof WeaponItem weapon
                && this.weapons.mount(weapon.getWeaponId(), WeaponItem.ammoOf(held));
    }

    @Override
    protected void positionRider(Entity passenger, Entity.MoveFunction moveFunction) {
        // 鎖で吊っている物は席にも貨物室にも居ない。鎖の下で振れている所に置き、機体の旋回にも付き合わせない。
        if (passenger instanceof EmplacementEntity load && this.getTowed() == load) {
            Vec3 foot = load.hangingFoot();

            moveFunction.accept(load, foot.x, foot.y, foot.z);

            return;
        }

        super.positionRider(passenger, moveFunction);

        // 搭乗者は全員、パイロットを含めて旋回で運ばれる。機体はキー操作で飛ばすので視界は好きな向きでよく、
        // それなら進行方向を向いていた方がよい。
        // 残骸の回りには付き合わせない。視界がぐるぐる回るだけになる。
        if (!this.isWrecked()) {
            passenger.setYRot(passenger.getYRot() + this.deltaRotation);
            passenger.setYHeadRot(passenger.getYHeadRot() + this.deltaRotation);
        }
        this.clampRotation(passenger);
    }

    @Override
    public void onPassengerTurned(Entity passenger) {
        this.clampRotation(passenger);
    }

    /**
     * 搭乗者を機体の向きに合わせて座らせる。
     *
     * <p>体だけ。以前は<em>視線</em>もここで左右135度にクランプしていた。頭はそれ以上回らないから、という理屈
     * だ。頭については正しいが、カメラについては正しくない。機外視点にはそもそも頭が関与しないし、外部視点の
     * 唯一の存在意義は後ろを見ることであって——その制限はそれを不可能にしていた。コックピット視点は今も首の
     * 限界で止まるが、止めるのは {@code CockpitView} であり、方位ではなく機体に対して測る。正しくできるのは
     * 2つのうちそちらだけだ。
     */
    protected void clampRotation(Entity passenger) {
        passenger.setYBodyRot(this.getYRot());
    }

    /**
     * 自前の箱を持つ機体自身は固体ではない。固体なのは箱の方だ。
     *
     * <p>Minecraft はエンティティに正方形底面の直立直方体を1つ与えるが、15m の機体にとってそれは小屋だ——主翼が
     * 何をしていようと差し渡し6.5ブロックで、バンクすれば主翼からかけ離れる。機体自身のファイルにある箱こそ本当
     * の形状なので、箱が1つでもあればそちらが仕事をし、素の直方体はふりをやめる。
     *
     * <p>降板しても失う物は無い。{@link VehiclePart} が被弾・クリック・ピック結果を機体へそのまま渡すので、
     * 撃たれることも乗り込まれることも上に立たれることも従来通りここへ届く。自前の箱を持たない機体は素の直方体を
     * 保つ。さもないと一切触れられなくなるからだ。
     *
     * <p>素の直方体は依然として存在し、依然として役目を果たす。機体自身の移動が衝突する相手であり、接地判定であり、
     * ゲームが機体の所属チャンクや描画価値を決めるのに使う物だ。譲り渡すのは障害物と標的の役目だけ。
     */
    @Override
    public boolean canBeCollidedWith() {
        return !this.isRemoved() && !this.hasAirframeBoxes();
    }

    @Override
    public boolean isPickable() {
        return !this.isRemoved() && !this.hasAirframeBoxes();
    }

    /**
     * 機体の箱のうち、パイロンではなく機体構造である物が1つでもあるか。
     *
     * <p>パイロンだけでは素の直方体を降板させるのに足りない。ハードポイントはあるが自前の箱を持たない機体は、
     * さもないとクリックも被弾も主翼下の小さな箱5つでしか受けられず、乗り込む手段がまったく無くなる。
     */
    private boolean hasAirframeBoxes() {
        for (VehiclePart part : this.parts) {
            if (!part.isPylon()) {
                return true;
            }
        }

        return false;
    }

    /**
     * 機体を移動させる。止めるのは Minecraft が与える箱ではなく、実際に持っている形状だ。
     *
     * <p>エンティティは直立の箱1つで衝突し、機体ではその箱を小さく保たねばならない——ワールド軸に整列した15m の
     * 箱は何にでも引っ掛かり、機体を設置不能にする。だから機体はゲームの各種処理向けに小さい箱を保持したまま、
     * 移動はまず本物の箱に対して測る。最も早く止められる箱が、機体がどこまで進めるかを決める。斜面に当たりそうに
     * 見える主翼が、実際に当たるようになった。
     *
     * <p>この方式で判定するのはブロックだけ。エンティティは従来通り素の直方体に任せる。それが機体が自分の箱と
     * 衝突するのを防いでもいる。
     *
     * <p>ただし対象は飛行モデル自身の移動だけ。それ以外で機体を動かす物は、<em>既に到達した</em>位置を伝えている
     * ——とりわけバニラの vehicle パケットは、サーバーへ {@link MoverType#PLAYER} の移動として届き、ここで何を
     * 決めようと数行後の {@code absMoveTo} に上書きされる。その報告を形状に対して判定するのは無益を通り越して
     * 有害だ。答えは捨てられるうえ、算出には機体を構成する全ての箱を飛行経路の丸1tick分——最速で17ブロック——
     * にわたって十数回スイープする必要がある。サーバースレッド上で、誰かが飛ばしている全機体について、だ。
     * サーバー全員が感じるヒッチであり、得る物はまったく無い。操縦側は実際に見えている地面に対してこの判定を
     * 既に済ませている。{@code GroundVehicleEntity} が報告移動に対してこれを走らせたことが無いのも同じ理由だ。
     */
    @Override
    public void move(MoverType type, Vec3 movement) {
        if (type != MoverType.SELF) {
            super.move(type, movement);

            // パイロットの移動報告は、サーバー側のtickが走っているかに関わらず機体を運ぶ——そして tick が
            // 止まるのはまさに、機体が生成器を追い越してまだ作られていないチャンクへ入ったときだ。それが、まだ
            // 動いている機体の後ろに回廊を置き去りにしていた。だから報告による移動も回廊を引きずる。普通の
            // サーバースレッド上のパケット処理であり、update() を呼んでよい2か所のうちの1つ。tick でも実行された
            // 場合の2回目の呼び出しは equals() で短絡しコストは無い。
            if (type == MoverType.PLAYER && !this.level().isClientSide) {
                this.heldChunks = AircraftChunkLoader.update(this, this.heldChunks);
            }

            return;
        }

        Vec3 allowed = this.limitToShape(movement);
        Vec3 before = this.position();

        super.move(type, allowed);
        // 世界が実際に許した移動量。要求値でもなく、事後のデルタ移動が保持する値でもない。残骸はこれだけを頼り
        // に飛ぶ。wreckTick 参照。
        this.lastTravel = this.position().subtract(before);
        // 箱が許したのに進めなかった軸は、素の直方体（車輪の位置）が止めた。knockBack はそこを触らない。
        this.bareStops = (Math.abs(this.lastTravel.x - allowed.x) > 1.0E-7 ? 1 : 0)
                | (Math.abs(this.lastTravel.y - allowed.y) > 1.0E-7 ? 2 : 0)
                | (Math.abs(this.lastTravel.z - allowed.z) > 1.0E-7 ? 4 : 0);

        // super.move が知っているのは素の直方体が止められたかどうかだけ。自前の形状で止まったならフラグに
        // そう書かねばならない。さもないと主翼が崖に折り畳まれても誰も気付かない——衝突検出が読むのはまさに
        // これらだ。
        //
        // 止められた軸の速度も捨てる（2026-09-14 修正）。バニラは素の直方体で止まった軸だけを0にするので、箱で
        // 止まった機体は速度を持ったまま毎tick同じ壁へ押し付けられ続けていた。飛行モデルの速度はこの値そのもの
        // なので、捨てなければ「止まった」ことにならない。detectCrash の着陸側が測る「衝突が奪った速さ」も、
        // 箱で当たった時には0と読まれていた。
        boolean acrossX = allowed.x != movement.x;
        boolean acrossZ = allowed.z != movement.z;

        if (acrossX || acrossZ) {
            Vec3 velocity = this.getDeltaMovement();

            this.horizontalCollision = true;
            this.setDeltaMovement(acrossX ? 0.0 : velocity.x, velocity.y, acrossZ ? 0.0 : velocity.z);
        }

        if (allowed.y != movement.y) {
            Vec3 velocity = this.getDeltaMovement();

            this.verticalCollision = true;
            this.setDeltaMovement(velocity.x, 0.0, velocity.z);
        }

        // setOnGround を意図的に呼ばない。接地しているかは車輪についての問いであり、素の直方体は車輪の位置に
        // ある。さもないと飛行中に翼端が斜面を掠めただけで機体は着陸したと判断し、水平に戻って空中で速度を失う。
    }

    /**
     * 自分の箱のどれかが世界に当たるまで、機体がどれだけ動けるか。
     *
     * <p>箱ごとに個別に問い、各軸で最も停止に近い答えを採って統合する。連結形状の完全なスイープではない——ある箱
     * が既に止められたことを他の箱は知らない——が、箱を壁に通さない点については厳密であり、目に見えるのはその部分
     * だ。
     */
    private Vec3 limitToShape(Vec3 movement) {
        this.contacts.clear();

        if (movement.lengthSqr() == 0.0 || this.level().isClientSide && !this.isControlledByLocalInstance()) {
            return movement;
        }

        List<VehicleShape.Box> shape = this.getShape().boxes();

        if (shape.isEmpty()) {
            return movement;
        }

        Vec3 allowed = movement;
        // 残骸に床は無い。脚で立っているのでも腹で滑っているのでもなく、箱全部が地面に当たって転がる。
        double underside = this.isWrecked() ? Hitboxes.UNDERSIDE_NONE : this.scrapeLine();
        Hitbox[] boxes = new Hitbox[shape.size()];
        Vec3[] stops = new Vec3[shape.size()];
        AABB whole = null;

        for (int i = 0; i < boxes.length; i++) {
            // 実際に寝ている姿の箱をブロックに対してスイープする。バンクした主翼は斜めの薄板を占めるが、その
            // 薄板を囲む直立の板で止めると、旋回でロールした機体は何も無い空気に急停止させられる。
            boxes[i] = this.hitbox(shape.get(i));
            whole = whole == null ? boxes[i].reach() : whole.minmax(boxes[i].reach());
        }

        // 機体全体を囲む範囲に当たり得るブロックが無ければ、箱ごとに引き直しても無い。
        if (Hitboxes.nothingAbove(this, whole.expandTowards(movement), underside)) {
            return movement;
        }

        for (int i = 0; i < boxes.length; i++) {
            Vec3 stopped = Hitboxes.throughBlocks(this, boxes[i], movement, underside);
            stops[i] = stopped;

            allowed = new Vec3(
                    nearerToZero(allowed.x, stopped.x),
                    nearerToZero(allowed.y, stopped.y),
                    nearerToZero(allowed.z, stopped.z));
        }

        // どの箱がどこで止めたか。止まった軸ごとに、その軸を決めた箱が壁に触れている（knockBack が読む）。
        // 当たらなかった tick はブロックを引き直さない。
        if (!allowed.equals(movement)) {
            for (int i = 0; i < boxes.length; i++) {
                if (stops[i].equals(movement)) {
                    continue;
                }

                Hitbox moved = boxes[i].move(allowed);
                List<AABB> blocks = Hitboxes.above(
                        Hitboxes.blocksAround(this, moved.reach().inflate(0.5)), underside);
                BodyContact.collect(moved, movement, stops[i], allowed, blocks, this.contacts);
            }
        }

        return allowed;
    }

    /** 2つのうち移動量の小さい方。パイロットが要求した符号は保つ。 */
    private static double nearerToZero(double a, double b) {
        return Math.abs(a) <= Math.abs(b) ? a : b;
    }

    /**
     * これより下の地面は、機体が突っ込む相手ではなく擦る相手になる、という高さ。
     *
     * <p>降着装置は機体が地面に触れることを想定された最も低い部位だが、機体が<em>持っている</em>最も低い部位では
     * ない。離陸のための機首上げは尾部を車輪より下、滑走路の中へ振り下ろす。フレアを取った着陸も進入中に同じこと
     * をする。他と同様にブロックへスイープすると、その尾部は機体が飛行速度で突っ込む壁になる——離陸滑走は急停止
     * し、衝突が奪った速度がその全てになり、{@link #detectCrash} は「1tickで80ノット失った機体は何かに当たった」
     * とまったく正しく結論する。実際当たっている。走っていた滑走路に、だ。
     *
     * <p>よって、車輪が地面に触れる形態にある間——脚が出ていて翼がほぼ水平——は、車輪と車輪が乗り越える段差より
     * 高くない物は機体を止めない。その線より上は従来通り全て止める。それが「滑走路を擦る」ことと「その先の丘へ
     * 突っ込む」ことの違いだ。脚を上げた空中や、翼端が車輪より低くなるまでロールした状態では、機体は再び全てに
     * 当たる。
     *
     * <p>機体を床下へ通すことはできない。素の直方体は車輪の位置にあり、従来通り {@code move} が世界に対して決着
     * させるので、車輪より下の地面は依然として機体を支え、そこへの降下は到達速度が何であれ依然として「到達」だ。
     */
    private double scrapeLine() {
        // 腹で寝た機体の腹は床に接している（stanceSink が原点の高さまで下げた）。床を数えると腹の箱が地面に
        // 重なった瞬間から limitToShape があらゆる向きの移動を止める。腹は床を擦って滑る物なので、素の直方体の
        // 底から BELLY_SCRAPE までは越える。
        if (this.onBelly()) {
            return this.getBoundingBox().minY + BELLY_SCRAPE;
        }

        if (!this.onWheels()) {
            return Hitboxes.UNDERSIDE_NONE;
        }

        // 車輪だけでなく降着装置が乗り越える段差も含める。車輪が登る縁石は、機体が止められるべき縁石ではない。
        // maxUpStep 参照。
        return this.getBoundingBox().minY + this.getStats().landingGear().climbHeight();
    }

    /**
     * これより下のブロックは、機体が埋まっている世界ではなく機体が乗っている床である、という高さ。
     *
     * <p>{@link #scrapeLine} の対で、移動ではなく {@link #insideTerrain} 用。2つを同じメソッドにしていない理由は
     * 脚を上げた機体だ。そのとき擦る動作は存在しない——胴体には転がる車輪が無いので機体は全てに当たり、到達は
     * 到達だ——が、機体が何の<em>内側</em>にいるかという問いの答えはどちらでも同じになる。素の直方体は車輪の位置
     * にあり通常通り {@code move} が世界に対して決着させるので、その底面より高くない物が機体を支えている物だ。
     * それと重なっているのは、下から見た「地面に立っている」状態にすぎない。世界が機体の上に閉じたわけではないし、
     * 飛び出すことがその答えでもない。
     *
     * <p>本当に機体の周りに現れた地形はこれに影響されない。飛行中の機体の位置に現れた斜面は車輪を越えてさらに上
     * まで届く——それが斜面の内側にいるということだ——ので、この線より上のブロックは全て従来通り数えられる。
     */
    private double floorLine() {
        double scrape = this.scrapeLine();

        // 脚が出て正立しているなら、降着装置が乗り越える段差も床のうち。
        return scrape == Hitboxes.UNDERSIDE_NONE ? this.getBoundingBox().minY : scrape;
    }

    /**
     * 機体は送られてくる距離まで描く価値がある。
     *
     * <p>Minecraft はエンティティの描画価値のある距離を大きさから算出し、機体では数百ブロックになるが、まるで
     * 足りない。サーバーは {@code ghost_range} まで機体を報告するし、報告されて描かれない物は空に空いた穴に
     * すぎない。これは外側の上限だけを定める。ゲーム自身のレンダラーがどこで止まりゴーストパスが引き継ぐかは
     * クライアント側の {@code AircraftRenderer.shouldRender} が決める。
     */
    @Override
    public boolean shouldRenderAtSqrDistance(double distance) {
        VehicleChassis.Hitbox hitbox = this.getStats().hitbox();

        if (!hitbox.hasGhostLimit()) {
            return true;
        }

        double range = hitbox.ghostRange();

        return distance < range * range;
    }

    /**
     * コントローラは降着装置用の1つだけ。機体が自身に対して行う他の全ては飛行状態に毎瞬追従する物で、
     * {@link com.ashvehicles.client.model.AircraftModel#setCustomAnimations} がコードでポーズを付ける。脚は手順
     * なので、代わりに機体のアニメーションファイルから再生する。
     *
     * <p>その両半分は {@link com.ashvehicles.client.model.AircraftAnimations} で算出される。クライアントコードだ。
     * ここから届く物は何も無い。コントローラは何かが描画されている間しか処理されないので、サーバーはこれを登録
     * した後は二度と見ない。
     *
     * <p>トランジションは、作動途中で気が変わったパイロットに対応する。GeckoLib はアニメーションを逆再生できない
     * ので、代わりに脚が到達した位置からもう一方のアニメーションの先頭へブレンドする。数tickのそれは、脚のテレ
     * ポートではなく「ためらい」に見える。
     */
    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, "gear", AircraftAnimations.TRANSITION_TICKS,
                AircraftAnimations::gearCycle).setAnimationSpeedHandler(AircraftAnimations::gearSpeed));
    }

    /** エンジンの健全度。1 が無傷、0 が停止。 */
    public float getEngineHealth() {
        return this.entityData.get(DATA_ENGINE);
    }

    /** エンジンが壊れて止まったか。燃料切れと同じく、主翼と舵は生きたまま滑空する（{@link #flameout}）。 */
    public boolean isEngineDead() {
        return !this.isWrecked() && this.getEngineHealth() <= 0.0F;
    }

    /**
     * 傷んだエンジンが出せるスロットルの上限。{@link #ENGINE_DAMAGED} までは全開、そこから 0 で 0.3 まで
     * 直線に下がる。止まったエンジンは {@link #flameout} が 0 に置く。
     */
    private float throttleLimit() {
        float engine = this.getEngineHealth();

        return engine >= ENGINE_DAMAGED ? 1.0F : Mth.lerp(engine / ENGINE_DAMAGED, 0.3F, 1.0F);
    }

    /**
     * 打撃のうちエンジンへ行く分を引く。サーバーのみ。
     *
     * <p>当たった箱の名前にエンジンの部位（engine・nozzle・intake・exhaust）があれば打撃の全部、それ以外の箱と、
     * どの箱にも当たっていない爆風は {@link #ENGINE_SPILL} だけ。箱の名前は模型のボーン名なので、エンジンの名を
     * 持つ箱が1つも無い機体の方が多い（32 機中 28 機）。そういう機体では機体の後ろ3分の1の箱をエンジンと読む。エンジンの耐久は機体の {@link #ENGINE_POOL}
     * なので、エンジンを狙った数発は機体を落とす前にエンジンを止める。
     */
    private void damageEngine(float amount) {
        boolean direct = this.struckPart != null && this.isEngineBox(this.struckPart);
        float pool = Math.max(1.0F, this.getMaxHealth() * ENGINE_POOL);
        float share = direct ? 1.0F : ENGINE_SPILL;

        this.entityData.set(DATA_ENGINE, Math.max(0.0F, this.getEngineHealth() - amount * share / pool));
    }

    @Override
    protected boolean wound(float amount) {
        if (amount > 0.0F) {
            this.damageEngine(amount);
        }

        return super.wound(amount);
    }

    /**
     * 腹で滑る機体が擦り出す火花と土煙。クライアントのみ。腹の前後に散らし、速いほど多い。
     *
     * <p>速さは {@code getVelocity}——操縦していない側にも同期されている値——から読む。
     */
    private void scrapeBelly() {
        if (!this.isBellied() || this.isWrecked() || this.bellyProgress < 1.0F) {
            return;
        }

        Vec3 velocity = this.getVelocity();
        double speed = velocity.horizontalDistance();

        if (speed < BELLY_STOP * 2.0) {
            return;
        }

        RandomSource random = this.level().random;
        Vec3 nose = this.getNoseVector();
        Vec3 right = Attitude.right(this.attitude);
        double length = Math.max(this.getStats().hitbox().width(), 1.0F) * 0.6;
        int count = Math.min(1 + (int) (speed * 3.0), 8);

        for (int i = 0; i < count; i++) {
            Vec3 at = this.position()
                    .add(nose.scale((random.nextDouble() - 0.5) * length))
                    .add(right.scale((random.nextDouble() - 0.5) * length * 0.3))
                    .add(0.0, 0.1, 0.0);
            Vec3 kick = velocity.scale(-0.2).add(random.nextGaussian() * 0.15, 0.1 + random.nextDouble() * 0.2,
                    random.nextGaussian() * 0.15);

            this.level().addParticle(ParticleTypes.CRIT, at.x, at.y, at.z, kick.x, kick.y, kick.z);

            if (random.nextInt(3) == 0) {
                this.level().addParticle(ParticleTypes.LARGE_SMOKE, at.x, at.y, at.z,
                        velocity.x * 0.1, 0.03, velocity.z * 0.1);
            }
        }
    }

    /** 傷んだエンジンが吹く煙と火。クライアントのみ。機体の後ろ寄りから出す。 */
    private void smokeEngine() {
        float engine = this.getEngineHealth();

        if (engine >= ENGINE_DAMAGED || this.isWrecked() || this.random.nextFloat() > 0.6F) {
            return;
        }

        Vec3 at = this.getBoundingBox().getCenter()
                .subtract(this.getAimDirection(1.0F).scale(this.getBbWidth() * 0.35));

        // 火は DamageControl がサーバーから出す。ここは傷んだエンジンの煙だけ。
        this.level().addParticle(ParticleTypes.LARGE_SMOKE, at.x, at.y, at.z, 0.0, 0.05, 0.0);
    }

    // ------------------------------------------------------------------
    // 火災・修理
    // ------------------------------------------------------------------

    /** 航空機の修理は地上で、地上車両より長い。 */
    @Override
    public int repairTicks() {
        return 600;
    }

    /** 機内消火装置は1回分。修理で詰め直す。 */
    @Override
    public int extinguishers() {
        return 1;
    }

    @Override
    public boolean needsRepair() {
        return super.needsRepair() || this.getEngineHealth() < 1.0F;
    }

    @Override
    protected boolean canStartRepair() {
        return this.onGround() || this.isBellied();
    }

    @Override
    protected void repaired() {
        this.entityData.set(DATA_ENGINE, 1.0F);
    }

    @Override
    protected boolean engineAblaze() {
        float engine = this.getEngineHealth();

        return engine > 0.0F && engine < ENGINE_BURNING;
    }

    /**
     * 畳んだ機体は脚を下ろして戻る。胴体着陸した機体を回収する手段がこれで、置き直せば車輪で立つ。
     * 耐久は畳んだ時のまま持ち越す。
     */
    @Override
    public ItemStack packedItem() {
        ItemStack stack = super.packedItem();
        net.minecraft.world.item.component.CustomData data =
                stack.get(net.minecraft.core.component.DataComponents.ENTITY_DATA);

        if (data != null) {
            CompoundTag tag = data.copyTag();

            if (tag.getBoolean("Belly")) {
                tag.remove("Belly");
                tag.putBoolean("GearDown", true);
                stack.set(net.minecraft.core.component.DataComponents.ENTITY_DATA,
                        net.minecraft.world.item.component.CustomData.of(tag));
            }
        }

        return stack;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.entityData.set(DATA_ENGINE, tag.contains("Engine") ? tag.getFloat("Engine") : 1.0F);
        this.setThrottle(tag.getFloat("Throttle"));

        if (tag.contains("Attitude")) {
            ListTag stored = tag.getList("Attitude", Tag.TAG_FLOAT);
            this.snapAttitude(new Quaternionf(stored.getFloat(0), stored.getFloat(1),
                    stored.getFloat(2), stored.getFloat(3)));
        } else {
            this.snapAttitude(Attitude.of(this.getYRot(), this.getXRot()));
        }
        // 耐久システムが存在する前にワールドへ書き出された機体には読む値が無いので、残量0ではなく無傷で戻る。
        this.setHealth(tag.contains("Health") ? tag.getFloat("Health") : this.getMaxHealth());
        this.setCountermeasures(true, tag.contains("Flares")
                ? tag.getInt("Flares") : this.getStats().countermeasures().flares());
        this.setCountermeasures(false, tag.contains("Chaff")
                ? tag.getInt("Chaff") : this.getStats().countermeasures().chaff());
        this.entityData.set(DATA_GEAR_DOWN, !tag.contains("GearDown") || tag.getBoolean("GearDown"));
        this.gearProgress = this.isGearDown() ? 1.0F : 0.0F;
        this.gearProgressO = this.gearProgress;
        this.entityData.set(DATA_BELLY, tag.getBoolean("Belly"));
        this.setLivery(tag.getString("Livery"));
        this.bellyProgress = this.isBellied() ? 1.0F : 0.0F;
        this.bellyProgressO = this.bellyProgress;
        this.entityData.set(DATA_VTOL, tag.getBoolean("Vtol"));
        this.vtolProgress = this.isVtolSelected() ? 1.0F : 0.0F;
        this.vtolProgressO = this.vtolProgress;
        this.entityData.set(DATA_BAY_OPEN, tag.getBoolean("BayOpen"));
        this.bayProgress = this.isBayOpen() ? 1.0F : 0.0F;
        this.bayProgressO = this.bayProgress;
        this.entityData.set(DATA_RAMP_OPEN, tag.getBoolean("RampOpen"));

        if (tag.contains("Lights")) {
            this.entityData.set(DATA_LIGHTS, tag.getByte("Lights"));
        }
        this.rampProgress = this.isRampOpen() ? 1.0F : 0.0F;
        this.rampProgressO = this.rampProgress;
        this.entityData.set(DATA_FLAPS_DOWN, tag.getBoolean("FlapsDown"));
        this.flapsProgress = this.isFlapsDown() ? 1.0F : 0.0F;
        this.flapsProgressO = this.flapsProgress;
        this.weapons.load(tag.getCompound("Weapons"));
        this.stations.load(tag.getCompound("Stations"));
        this.entityData.set(DATA_WEAPONS, this.weapons.syncTag());
        this.holdChests.load(tag, this.registryAccess());

        // 書き出し時にこの機体が開いたまま保持していた回廊。チケット自体はワールドと共に保存される——このチャンク
        // を、ひいてはこの機体をロードし戻したのがそれだ——が、キーは自分の UUID であり、どれが自分の物かを他は
        // 知らない。読み戻した後、次の update() が突き合わせる。まだ必要な物は二重取得せずに保持し、飛行が必要と
        // しなくなった物は解放して、地面を永久に開いたままにしない。
        long[] corridor = tag.getLongArray("HeldChunks");

        if (corridor.length > 0) {
            Set<ChunkPos> held = new HashSet<>(corridor.length);

            for (long packed : corridor) {
                held.add(new ChunkPos(packed));
            }

            this.heldChunks = Set.copyOf(held);
        }
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putFloat("Throttle", this.getThrottle());
        this.holdChests.save(tag, this.registryAccess());

        ListTag stored = new ListTag();
        stored.add(FloatTag.valueOf(this.attitude.x));
        stored.add(FloatTag.valueOf(this.attitude.y));
        stored.add(FloatTag.valueOf(this.attitude.z));
        stored.add(FloatTag.valueOf(this.attitude.w));
        tag.put("Attitude", stored);
        tag.putFloat("Health", this.getHealth());
        tag.putFloat("Engine", this.getEngineHealth());
        tag.putInt("Flares", this.getCountermeasures(true));
        tag.putInt("Chaff", this.getCountermeasures(false));
        tag.putBoolean("GearDown", this.isGearDown());
        tag.putBoolean("Belly", this.isBellied());

        // 畳んだアイテム（packedItem）も同じ保存を通るので、塗装はレンチで畳んでも残る。
        if (!this.getLivery().isEmpty()) {
            tag.putString("Livery", this.getLivery());
        }
        tag.putBoolean("FlapsDown", this.isFlapsDown());
        tag.putBoolean("BayOpen", this.isBayOpen());
        tag.putBoolean("RampOpen", this.isRampOpen());
        tag.putByte("Lights", this.entityData.get(DATA_LIGHTS));
        tag.putBoolean("Vtol", this.isVtolSelected());
        tag.put("Weapons", this.weapons.save());
        tag.put("Stations", this.stations.save());

        // この機体の保存済みチケットがどのチャンク向けか。readAdditionalSaveData 参照。
        long[] corridor = new long[this.heldChunks.size()];
        int at = 0;

        for (ChunkPos pos : this.heldChunks) {
            corridor[at++] = pos.toLong();
        }

        tag.putLongArray("HeldChunks", corridor);
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.animatableCache;
    }
}
