package com.ashvehicles.entity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

import javax.annotation.Nullable;

import com.ashvehicles.network.HitMarkPayload;
import com.ashvehicles.weapon.Penetration;
import com.ashvehicles.AshVehicles;
import com.ashvehicles.ai.BotPilot;
import com.ashvehicles.ai.log.BattleEvents;
import com.ashvehicles.data.Definitions;
import com.ashvehicles.match.Deathmatch;
import com.ashvehicles.network.VehicleGonePayload;
import com.ashvehicles.particle.Effects;
import com.ashvehicles.sensor.Sensors;
import com.ashvehicles.weapon.TargetLock;
import com.ashvehicles.network.ShovePayload;
import com.ashvehicles.vehicle.Attitude;
import com.ashvehicles.vehicle.Hitbox;
import com.ashvehicles.vehicle.VehicleChassis;
import com.ashvehicles.vehicle.VehicleShape;
import com.ashvehicles.vehicle.WreckEffects;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.VehicleEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import net.neoforged.fml.ModList;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 飛ぶ物でも走る物でも、この MOD の全機体に共通する部分。
 *
 * <p>物理は含まない。機体は自分で姿勢を選び自分を支え、戦車は地面に寝てその上を押される。動き方について
 * 両者が互いに言うことはほとんど無い。共有しているのはその<em>周り</em>の全部だ。どちらも1つの正方形の
 * 当たり判定ではなく複数の箱でできており、どちらもボートの4点ではなく数百点の価値があり、どちらも乗り込ま
 * れて座られ、どちらも自分の名前で見つかるファイルに記述される。
 *
 * <p>ここには4つの物がある。
 *
 * <p><b>箱。</b> Minecraft がエンティティに与えるのは底面が正方形の直立した箱1つで、それは機体の形でも
 * 戦車の形でもなく、歩ける面でもない。代わりに両者ともファイルの箱定義から配置した {@link VehiclePart}
 * でできている。各箱がどこにあり、どちらを向いているかだけが違う——機体の箱は構造に固定され、戦車の箱は
 * 砲塔に運ばれ得る——のでそこはフック2つにし、残りは共有する。
 *
 * <p><b>ダメージ。</b> 耐久と、いくつの箱を経由して届いても1回だけ数える打撃。
 *
 * <p><b>座席。</b> 乗員がどこに座るか（機体自身の軸で）と、何人乗れるか。
 *
 * <p><b>名前。</b> 機体の ID はエンティティ型の ID であり、ファイル・モデル・形状・設置アイテムはすべて
 * その名前で見つかる。
 */
public abstract class VehicleEntityBase extends VehicleEntity implements PartHost {
    /** 轢かれた打撃の種別。{@link #runOverSource} 参照。 */
    public static final ResourceKey<DamageType> RUN_OVER = ResourceKey.create(
            Registries.DAMAGE_TYPE, ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "run_over"));

    /** この機体の残り耐久（ヒットポイント）。0 なら煙を上げる穴。 */
    private static final EntityDataAccessor<Float> DATA_HEALTH =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.FLOAT);

    /**
     * 機体が全損しているか。
     *
     * <p>同期するのは、残骸であることが見た目の大半を占めるから。クライアントは燃え尽きた機体を炭化した姿
     * で、生きている機体を本来の色で描くが、それを見分ける手段が他に無い。フラグの持ち主はサーバーで、
     * {@link #wreck()} 以外がこれを設定することは無い。
     */
    private static final EntityDataAccessor<Boolean> DATA_WRECKED =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.BOOLEAN);

    /** 乗って運ばれている機体の ID（無ければ -1）と、その機体から見た自分の位置。{@link #followDeck} 参照。 */
    private static final EntityDataAccessor<Integer> DATA_CARRIER =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Vector3f> DATA_CARRIER_AT =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.VECTOR3);
    private long deckSeen;
    /** パーツの索引。置き直したら次に訊かれた時に組み直す。 */
    private PartTree partTree;
    private int partTreeAt = -1;

    /** 直立した箱が {@code box} に触れるパーツ。 */
    final List<VehiclePart> partsIn(AABB box) {
        if (this.partTree == null || this.partTreeAt != this.placement) {
            // 一度も置いていない間の並びは無意味なので引き継がない。
            this.partTree = new PartTree(this.parts, this.partTreeAt > 0 ? this.partTree : null);
            this.partTreeAt = this.placement;
        }

        return this.partTree.in(box);
    }

    private Vec3 partsAt;
    private Quaternionf partsAttitude;
    private VehicleShape partsShape;
    private int partsVersion;
    private float[] partsMoving;
    private boolean partsResting;
    private int placement;

    /** 箱を置き直すたびに変わる番号。同じ番号なら箱は1つも動いていない。 */
    public final int placement() {
        return this.placement;
    }

    /**
     * 前に箱を置いた時から何も動いておらず、置き直さなくてよいか。駐機した100機の数万個の箱を毎 tick
     * 組み直さないための物。
     *
     * @param moving 箱を動かす可動部の値の全部。足し忘れると、その部分の箱が止まったまま取り残される
     */
    protected final boolean partsSettled(float... moving) {
        VehicleShape shape = this.getShape();

        if (shape != this.partsShape || this.shapeVersion != this.partsVersion
                || !this.position().equals(this.partsAt) || !this.attitude.equals(this.partsAttitude)
                || !Arrays.equals(moving, this.partsMoving)) {
            this.partsShape = shape;
            this.partsVersion = this.shapeVersion;
            this.partsAt = this.position();
            this.partsAttitude = new Quaternionf(this.attitude);
            this.partsMoving = moving;
            this.partsResting = false;

            return false;
        }

        if (!this.partsResting) {
            // 前回位置を今の位置へ揃える。でないと補間が止まった箱を動かし続ける。
            for (VehiclePart part : this.parts) {
                part.setOldPosAndRot();
            }

            this.partsResting = true;
        }

        return true;
    }

    /** 鎖で引いている機体のエンティティ番号。居なければ -1。描く側が鎖を引くために（{@link TowChain}）。 */
    private static final EntityDataAccessor<Integer> DATA_TOWED =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.INT);

    /** 鎖で引いている機体。保存して持ち歩く。サーバー側。 */
    @Nullable
    private UUID towing;

    /**
     * どの乗員がどの座席にいるか。両者を切り離すための情報。
     *
     * <p>バニラにはこの概念が無い。搭乗者の席は「搭乗者リストの中の位置」＝乗り込んだ順でしかなく、降りて
     * 誰かを先に乗せない限り変えられない。ここではその2つを切り離す——座席ごとに1つ、空席なら空欄の、同期
     * された乗員 ID の列——ので、乗員は誰も降りずに別の席へ、運転席を含めて移れる。持ち主はサーバー。読むの
     * は両側だ。座席は搭乗者の描画位置（{@link #getPassengerAttachmentPoint}）と操縦者
     * （{@link #getControllingPassenger}）を決め、それらは両側で問われるから。{@link #switchToNextSeat}
     * 参照。
     *
     * <p>通信形式は乗員の {@link UUID} を座席順にカンマ区切りで並べた物。空席は空欄になる。
     * {@code "u0,,u2"} なら座席0に運転手、座席1は空、座席2に搭乗者。
     */
    private static final EntityDataAccessor<String> DATA_SEATS =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.STRING);

    /**
     * 貨物として運ばれている間、運んでいる側の軸で見た自分の位置。
     *
     * <p>座席と違って番号ではなく座標を持つのは、貨物室に決まった置き場が無いから。乗り入れて止まった所が
     * その車両の場所であり、それは運転手が決めることだ。運んでいる側はこの値を読んで毎tick置き直す
     * （{@link #getPassengerAttachmentPoint}）ので、両側が同じ計算で同じ場所へ置く——運搬
     * （{@code Hitboxes.carry}）と違って位置パケットが介在せず、機体が毎tick2ブロック進んでも遅れない。
     * <b>それが「甲板に立てる」と「積んで飛べる」を分けている全部だ。</b>
     */
    private static final EntityDataAccessor<Vector3f> DATA_HOLD =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.VECTOR3);

    /** 荷台に積まれた物の向き。運んでいる車両の車首から測った方位（度、右が正）。 */
    private static final EntityDataAccessor<Float> DATA_HOLD_YAW =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.FLOAT);

    /**
     * 立っている Sable の構造物（甲板）。無ければ空。{@code compat.sable.ShipDeck} 参照。
     *
     * <p>位置を世界座標ではなく甲板からの相対で配る。構造物の姿勢は側ごとに違う瞬間のもの（クライアントは補間の
     * ぶん遅れている）なので、世界座標で配ると動いている甲板の上で側ごとにずれる。相対で配り、受け取った側が
     * 自分の見ている構造物の姿勢で置けば、どこから見ても甲板の同じ場所に立つ。
     */
    private static final EntityDataAccessor<java.util.Optional<UUID>> DATA_DECK =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.OPTIONAL_UUID);

    /** 甲板の上の位置。構造物の座標（plot）で、構造物の回転中心からの相対。 */
    private static final EntityDataAccessor<Vector3f> DATA_DECK_AT =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.VECTOR3);

    /** 甲板の上の向き。構造物の座標で測った方位（度、Minecraft の流儀）。 */
    private static final EntityDataAccessor<Float> DATA_DECK_YAW =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.FLOAT);

    /**
     * タンクに残っている燃料。
     *
     * <p>同期する理由は2つあり、どちらも「持ち主はサーバーだが、必要とするのはクライアント」だ。飛行モデル
     * を回しているのは操縦しているクライアントなので、乾いたタンクが実際に推力を切るにはそちら側がそれを
     * 知っていなければならない。そして計器はそれを表示する。数値の持ち主はサーバーで、燃やすのも給油する
     * のもあちら側だけだ。
     */
    private static final EntityDataAccessor<Float> DATA_FUEL =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.FLOAT);

    /**
     * AI が動かしているか。
     *
     * <p>操縦役（{@link #getPilot}）はサーバーにしか無いので、クライアントが「誰かが動かしている」を知る手段がこれ
     * だけになる。AI のヘリのローターは、これが無いと止まったまま飛んで見える（{@code AircraftEntity.tickRotor}）。
     */
    private static final EntityDataAccessor<Boolean> DATA_BOT =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.BOOLEAN);

    /** 燃えているか。火の持ち主はサーバー（{@link DamageControl}）で、クライアントは警告と計器のために読む。 */
    private static final EntityDataAccessor<Boolean> DATA_BURNING =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.BOOLEAN);

    /** 消火か修理の残り tick。0 なら何もしていない。種類は火の有無で決まる（{@link #getDamageControlKind}）。 */
    private static final EntityDataAccessor<Integer> DATA_WORK =
            SynchedEntityData.defineId(VehicleEntityBase.class, EntityDataSerializers.INT);

    /** 名前でエンジンと分かる箱。航空機も地上車両も同じ規則。 */
    private static final java.util.regex.Pattern ENGINE_PART =
            java.util.regex.Pattern.compile("(?i)engine|nozzle|intake|exhaust");

    /** 修理を続けられる速さの上限（ブロック/tick）。 */
    private static final double STILL = 0.05;

    /** ファイルが1つも無い機体の耐久。最初の擦り傷で終わらないように。 */
    public static final float DEFAULT_HEALTH = 300.0F;

    /**
     * 自分のスクラップ量をファイルに書いていない機体で、鉄インゴット1個が相当する耐久値。300点の機体なら
     * 13個で、機体1台分の金属としては妥当だが「壊すために機体を作る」理由にはならない量。
     */
    private static final float HEALTH_PER_INGOT = 24.0F;

    /**
     * 外皮を拳で叩いた時の音量と高さ。
     *
     * <p>静かで、素材を借りてきた両方の金属音より高い。欲しいのは「これが鋼でできていると気付いた音」で
     * あって、鍛冶場の音ではない。
     */
    private static final float KNUCKLE_VOLUME = 0.45F;
    private static final float KNUCKLE_PITCH = 1.5F;

    /** この機体を構成する箱。コンストラクタで一度だけ組む。{@link #buildParts} 参照。 */
    /**
     * 1tickでどれだけ動いても「そこへ置かれた」ではなく「そこまで進んだ」と見なすか。これを超えたら、甲板
     * の上に立っている者はその場に留まる。
     */
    private static final double CARRY_LIMIT = 32.0;

    /**
     * 一度乗った者を、足が離れても何 tick 運び続けるか。
     *
     * <p>8 tick、0.4秒。<b>接触を毎tick問い直すのをやめるための猶予だ。</b> 甲板が跳ねれば足は離れ、機体が
     * 降下すれば床は足元から逃げ、人が跳べば当然離れる——そのどれもが「降りた」ではないのに、接触だけを
     * 見ていると降りたことにされ、機体だけが進んで人は端から落ちる。
     *
     * <p>これは C-130 の貨物室が確実な理由をそのまま持ってきた物でもある。あちらは積んだ車両を搭乗者に
     * するので、接触という問い自体が無い（{@code AircraftEntity.tickHold}）。人を搭乗者にはできない——
     * 歩けなくなる——ので、代わりに「乗った」という状態の方を持つ。
     */
    private static final int ABOARD_GRACE = 8;

    /**
     * 今この機体に乗っている物と、猶予の残り。
     *
     * <p>弱参照キー。消えたエンティティを掴んだままにしないため。両側がそれぞれ自分の分を持つ——運ぶのは
     * 側ごとの判断だ（{@code Hitboxes.owns}）。
     */
    private final Map<Entity, Integer> aboard = new WeakHashMap<>();

    /**
     * 残骸が乗員を抱えたまま落ち続けてよい上限（tick）。
     *
     * <p>20秒。{@link #holdsCrewToTheGround} を返す機体で、地面が最後まで来なかった場合の逃げ道だ。奈落へ
     * 落ちる残骸、地形の無い場所で凍った残骸、接地を報告できないまま操縦者が回線を失った残骸——どれも本来
     * 起こるはずの「着地」が来ないので、待つ側は永遠に待つことになる。それは撃墜の演出ではなく、脱出でき
     * ないバグとして体験される。
     */
    private static final int WRECK_HOLD = 400;

    /**
     * 残骸が世界に残る時間（tick）。
     *
     * <p>5分。火が消えるのは1分強（{@code WreckEffects.BURN_OUT_TICKS}）なので、そこから4分近くは冷えた
     * 鉄の塊として立っている——レンチを持った誰かが金属を持ち帰るための時間だ（{@link #salvage}）。誰も
     * 来なければ片付く。
     *
     * <p><b>残骸を残すこと自体は今も意図的だ。</b>撃墜された機体がその場から消えるのは、撃墜という出来事が
     * まったく伝わらない唯一の形である（{@link #wreck} の注記）。期限が変えるのは「いつまで」だけで、
     * 「残すかどうか」ではない。これが無いと、戦場は誰も片付けない黒い船体で埋まっていき、そのどれもが
     * 当たり判定とtickを持ち続ける。
     *
     * <p><b>試合中に壊れた物は30秒</b>（{@code Deathmatch.WRECK_LIFETIME}）。どちらになるかは壊れた瞬間に
     * 決まり、{@link #wreckLifetime} が持つ。
     */
    private static final int WRECK_LIFETIME = 6000;
    /** 爆風の押し。爆発の強さ1・爆心のすぐ脇で、1トンの機体が得る速度（ブロック/tick）。 */
    private static final double BLAST_PUSH = 0.75;
    /** 爆風がどれだけ上へ逃げるか。押す向きに足す鉛直成分。 */
    private static final double BLAST_HEAVE = 0.5;
    /** 押しの上限。軽い機体が至近弾で吹き飛ぶのは良いが、世界の外まで飛ばしはしない。 */
    private static final double BLAST_MAX_SPEED = 0.6;
    /** 撃破の誘爆が自分の車体を持ち上げる速さ。強さ1・1トンあたり。 */
    private static final double WRECK_HEAVE = 0.9;

    protected VehiclePart[] parts = new VehiclePart[0];

    /** 当たった箱。{@link VehiclePart#hurt} が親へ渡す間だけ置く。 */
    @Nullable
    VehiclePart struckPart;

    /** 箱の中にエンジンの名を持つ物があるか。箱の集合は生涯変わらないので1度だけ数える。null は未計算。 */
    @Nullable
    private Boolean namedEngine;

    /** 火災・消火・修理。サーバーだけが動かす。 */
    private final DamageControl damageControl = new DamageControl(this);
    /** 前回配置した時点で全ての箱がどこにあったか。{@link #placedBounds} 参照。 */
    @Nullable
    private AABB placed;
    /** その時点で機体自身がどこにいて、どちらを向いていたか。{@link #carryStanders} 参照。 */
    @Nullable
    private Vec3 carriedFrom;
    private float carriedHeading;

    /** 直近に受けた打撃。複数の箱を同時に経由して届いた1発が1回だけ効くように。 */
    @Nullable
    private DamageSource lastHurtSource;
    private long lastHurtTime = Long.MIN_VALUE;

    /**
     * 残骸になってからの tick 数と、前 tick にまだどれだけ動いていたか。
     *
     * <p>年齢は炎が燃え尽きていく基準で、他の物と一緒にワールドへ書き込まれる。一晩置かれた残骸は朝には
     * 燃えたてではなく冷えている。他の2つは tick と tick の間でしか要らない——落下中の残骸が到着した瞬間を
     * 検出する手段であり、それは「速度が速度でなくなる tick」だ。
     */
    private int wreckAge;
    /**
     * この残骸が片付くまでの tick。壊れた瞬間に決め（{@link #wreck}）、保存して持ち歩く。試合が終わっても
     * 始まっても変わらないように。{@code Deathmatch.wreckLifetime} 参照。
     */
    private int wreckLifetime = WRECK_LIFETIME;
    private boolean wasFalling;
    /** 空中で全損して、爆発を着地まで持ち越しているか。サーバーのみ。 */
    private boolean burstPending;
    private Vec3 wreckLastPos;
    private int wreckStill;
    private double fallSpeed;

    /** 名前。変わることは無い。エンティティの型は生成時に決まるので。 */
    @Nullable
    private ResourceLocation vehicleId;
    /** その名前に対応する箱と、それがどのファイル群から来たか。 */
    @Nullable
    private VehicleShape shape;
    private int shapeVersion = -1;

    /**
     * 弾庫が存在した頃のセーブデータから読み戻した積荷。次のサーバー tick で地面へ出て、この参照は消える。
     *
     * <p>機械はもう内部に物を積まない——弾は手から直接入る——が、弾庫が消えたバージョンで初めて開かれた
     * ワールドには、まだ物の入った弾庫を持つ機械が駐まっている。それはプレイヤーの物であり、更新した瞬間に
     * 黙って消える理由は無い。読む時点では世界がまだアイテムを受け取れないので、置くのは tick まで待つ。
     */
    @Nullable
    private List<ItemStack> spilledHold;

    protected VehicleEntityBase(EntityType<?> type, Level level) {
        super(type, level);
    }

    // ------------------------------------------------------------------
    // 機体が何であるか
    // ------------------------------------------------------------------

    /**
     * この機体の ID＝エンティティ型の ID。ファイルからモデルから設置アイテムまで、この機体に関する他の全部
     * が同じ名前で見つかる。
     */
    public ResourceLocation getVehicleId() {
        ResourceLocation id = this.vehicleId;

        if (id == null) {
            id = BuiltInRegistries.ENTITY_TYPE.getKey(this.getType());
            this.vehicleId = id;
        }

        return id;
    }

    /**
     * この機体を構成する箱。
     *
     * <p>毎回引き直さず保持するが、それはファイルが動かない間だけ。{@link Definitions} が別のバージョンを
     * 報告した瞬間に写しを捨てるので、{@code /reload} は既に世界にいる機体にも効く。
     */
    public VehicleShape getShape() {
        VehicleShape current = this.shape;

        if (current == null || this.shapeVersion != Definitions.version()) {
            current = Definitions.shape(this.getVehicleId());
            this.shape = current;
            this.shapeVersion = Definitions.version();
            this.shapeReach = -1.0;
            this.onShapeChanged();
        }

        return current;
    }

    /** {@link #shapeReach()} の写し。形が入れ替わるまで有効。負なら未計算。 */
    private double shapeReach = -1.0;

    /** リロードで機体に別の箱一式が渡された時に呼ばれる。 */
    protected void onShapeChanged() {
    }

    /**
     * エンジンの音。機体自身のファイルから。
     *
     * <p>ここで宣言しているのは、{@code EngineSounds} に「機体」を渡せるようにするため（「飛行機」ではなく）。
     * 戦車のエンジンとジェットのエンジンについて言うべきことはまったく同じ3つ——どの音声か、どれだけの音量
     * か、どこまで届くか——であり、鳴らす側がどちらを持っているか知る理由は元々無かった。
     */
    /**
     * 種類を問わず全機体が持つ車体諸元。素の直方体の大きさ、追跡距離、そしてロード済みの世界を越えた後も
     * 報告され続ける距離。
     *
     * <p>訊いてくるのは {@code EntityTrackingMixin} で、あちらは判断対象が飛ぶか走るかを知る必要が無い
     * ——「機体は牛より遠くから知らせる価値がある」ということだけ分かればよい。
     */
    /**
     * どこにいても tick する。ただしクライアントでのみ。
     *
     * <p>プレイヤーがロードした世界の外にいる機体も送られ続け、ゴーストとして描かれ続ける。しかしクライアン
     * トは chunk を持っていない物の tick を止める——tick されない物は位置パケットが供給する補間を回さないの
     * で、そこで描かれるのは「縁を越えた瞬間に凍り付いた目標」になる。常に tick すると宣言することがそれを
     * 動かし続ける。戦車でも機体でも答えは同じだ。凍ったゴーストの砲塔は画面上で最も誤解を招く物になる。
     *
     * <p>サーバーでは断じてやらない。あちらでは何かが chunk を開いているから機体が tick するのであって、
     * それでも tick させれば、サーバーがロードしていない地面の上で物理を回し、問い合わせた全ブロックがその
     * 場で生成されることになる。
     */
    @Override
    public boolean isAlwaysTicking() {
        return this.level().isClientSide;
    }

    /**
     * 他に何をしていようと全機体がやる唯一のこと。残骸なら燃える。
     *
     * <p>各機体の tick ではなくここに置いてあるのは、どちらでも同じ火だからで、両者ともここへ上がってくる
     * から。サーバー側のみ。この演出は1つ残らずパーティクルパケットか音であり、クライアントが自前で作れば
     * 見える者には火が二重に描かれる。
     *
     * <p>この tick に機体が動く前に走らせる。それが、残骸の残す煙を前方ではなく後方に置く。
     */
    @Override
    public void tick() {
        super.tick();

        // 残骸の判定より前に。燃料はどの機械も、飛んでいようが走っていようが同じように消す物であり、以下の
        // 残骸専用の分岐に入る資格とは無関係だ。中で自分の条件を見る。
        if (!this.level().isClientSide) {
            this.tickFuel();
            this.spillOldHold();
            TowChain.tick(this);

            if (!this.isWrecked() && this.level() instanceof ServerLevel server) {
                this.damageControl.tick(server);
            }
        }

        if (!this.isWrecked() || !(this.level() instanceof ServerLevel level)) {
            return;
        }

        this.wreckAge++;

        if (this.wreckAge >= this.wreckLifetime) {
            this.clearAway(level);

            return;
        }

        if (this.burstPending) {
            this.fallToBurst(level);

            return;
        }

        // getVelocity() ではなく deltaMovement を使う。これはこの tick に機体が動く前に走り、物理を回して
        // いる側の getVelocity() は「どこまで進んだか」から測るので、tick のこの時点では毎回ゼロになる。
        // ここで delta が持っているのは前 tick が残した値で、それがまさに残骸の落ち方。
        Vec3 velocity = this.getDeltaMovement();
        // まだ落ちているかどうかは、まだ動いているかどうかとは別。全損機は速度を地面へ持ち込んでそのまま
        // 滑るので、畑の上端で接地した残骸が下端でもまだ動いていることがある——そして噴煙が属するのは最初に
        // 当たった場所であって、滑走が止まった場所ではない。
        boolean falling = velocity.lengthSqr() > WreckEffects.FALLING && !this.onGround();
        double reach = this.reach();

        if (falling) {
            // 落下中に出した最大速度であって、止まる時にたまたま持っていた速度ではない。残骸は着地後も
            // 数tick滑るし、衝撃は滑走の終わりではなく落ちてきた高さに見合うべきだから。
            this.fallSpeed = Math.max(this.fallSpeed, velocity.length());
        } else if (this.wasFalling) {
            WreckEffects.impact(level, this.position(), this.fallSpeed, reach);
            this.fallSpeed = 0.0;
        }

        this.wasFalling = falling;

        // 落ちるところまで一緒に落ちた乗員を、着いた場所で降ろす。抱えないと言った機体はここに用が無い
        // ——あちらは全損したその tick に既に全員を降ろしている。holdsCrewToTheGround 参照。
        if (this.holdsCrewToTheGround() && this.isVehicle()
                && (this.wreckAge > WRECK_HOLD || this.wreckHasComeToRest())) {
            this.ejectPassengers();
        }

        WreckEffects.burn(level, this.position(), this.getAttitude(), this.wreckAge, velocity, reach,
                this.getShape().boxes());
    }

    /** 着地するまではエンジンだけが燃え、着いた所で全体が爆発する。 */
    private void fallToBurst(ServerLevel level) {
        // 操縦者のいる残骸は deltaMovement がサーバーで古いので、動きは位置の差から読む。
        Vec3 moved = this.wreckLastPos == null ? Vec3.ZERO : this.position().subtract(this.wreckLastPos);
        this.wreckLastPos = this.position();
        // 箱の角で寝て接地の判定を外した残骸も、1秒動かなければ着いたことにする。
        this.wreckStill = moved.lengthSqr() < 1.0E-4 ? this.wreckStill + 1 : 0;

        if (this.wreckHasComeToRest() || this.wreckStill >= 20) {
            this.burstPending = false;
            this.burst(level);

            return;
        }

        if (this.wreckAge > WRECK_HOLD && this.isVehicle()) {
            this.ejectPassengers();
        }

        WreckEffects.engineFire(level, this.damageControl.engineBay(), moved, this.reach());
    }

    /**
     * 期限の来た残骸を片付ける。
     *
     * <p>中に残っている物を先に降ろす。落ちるところまで一緒に落ちた乗員は普通この前に降りている
     * （{@link #WRECK_HOLD}）が、貨物室の車両や、着地を報告できないまま抱えられ続けた者はまだ中にいる
     * ことがある。残骸と一緒に消えてよい物は1つも無い。
     *
     * <p>音も光も無く、土埃だけ立てて消える。爆発ではないからだ——起きているのは、燃え尽きた船体が自分の
     * 重さで崩れて地面の一部になることであり、それを見た者に伝わるべきなのは「片付いた」であって
     * 「今もう一度何かが起きた」ではない。
     *
     * <p>{@code discard} は {@link #remove} を通るので、クライアントには「本当に消えた」と伝わる
     * ——さもないと回収済みの機体のゴーストがその場に立ち続ける。
     */
    private void clearAway(ServerLevel level) {
        this.ejectPassengers();
        WreckEffects.settle(level, this.position(), this.reach());
        this.discard();
    }

    public abstract VehicleChassis.Hitbox hitbox();

    public abstract VehicleChassis.Sound soundSetup();

    /**
     * {@code engine.<vehicle>}。機体のエンジン音が収録される名前の根。
     *
     * <p>他の音と一緒ではなくこちら側で名付けているのは、サーバーがこれを要求できる必要があり、サーバーは
     * リソースパックを一度も見たことが無いから。同じ名前のクライアント側は {@code ModSounds} にある。
     */
    public static final String SOUND_PREFIX = "engine.";

    /**
     * この機械が音のうえで何で動いているか。{@code engine.<これ>} が推進方式ごとの既定になる。
     *
     * <p><b>1 つの既定を全部で分け合っていた。</b>解決順は「ファイルの指定 → 機体名 → 既定」で、
     * MOD 内でファイルに書いてあるのは地上車両の {@code engine.tank} だけなので、戦闘機もヘリも
     * 無人機も同じ {@code engine.default} を鳴らしていた。ジェットとローターが同じ音であることに
     * 理由は無い——録音が 1 本しか無かった、というだけである。
     *
     * <p>ここが答えるのは<em>種別</em>であって録音ではない。{@code engine.jet} を提供する
     * リソースパックがあればジェットだけが差し替わり、無ければ従来どおり既定へ落ちる。録音を
     * 増やさずに、増やせる場所を作るのがこのメソッドの仕事だ。
     */
    public abstract String engineClass();

    /** エンジンの負荷（[0,1]）。音の高さと音量をここから決める。 */
    public abstract float getEngineNote();

    // ------------------------------------------------------------------
    // 燃料
    // ------------------------------------------------------------------

    /**
     * この機械のタンクの仕様。機体はエンジンの、地上車両は駆動系の一部として書く。
     *
     * <p>抽象のままにしてあるのは、燃料が「どこに書かれているか」だけが種類ごとに違い、それ以外は全部同じ
     * だからだ。燃料を持たない機械は {@link VehicleChassis.Fuel#NONE} を返せばよく、そうすれば以下は
     * 何もしない。
     */
    public abstract VehicleChassis.Fuel fuelSetup();

    /**
     * タンクに残っている量。サーバーは燃やしている本当の値、クライアントは最後に届いた写しを返す。
     *
     * <p>写しは {@link #FUEL_SYNC_STEP} 刻みでしか届かない。燃焼は毎tick微量ずつ進むので、値そのものを
     * 同期させると走っている機械1台ごとに毎tick同期パケットが1つ出ていた。計器が読むのは割合の整数
     * パーセントで、刻みはその5分の1。空と満タンは刻みを待たずに届ける——「まだある」と「もう無い」の
     * 判断は両側で同じ tick に一致していなければならない。
     */
    public float getFuel() {
        return this.level().isClientSide ? this.entityData.get(DATA_FUEL) : this.fuelHeld;
    }

    /** 0を下回らず、タンクの容量を超えない。サーバーのみ。 */
    public void setFuel(float left) {
        if (this.level().isClientSide) {
            return;
        }

        float capacity = this.fuelSetup().capacity();
        float held = Mth.clamp(left, 0.0F, capacity);
        this.fuelHeld = held;

        float published = this.entityData.get(DATA_FUEL);

        if (held == 0.0F || held == capacity || Math.abs(held - published) >= capacity * FUEL_SYNC_STEP) {
            this.entityData.set(DATA_FUEL, held);
        }
    }

    /** 写しを送り直すまでに動いてよい量。容量に対する割合。{@link #getFuel} 参照。 */
    private static final float FUEL_SYNC_STEP = 0.002F;

    /** サーバーが持つ本当の残量。クライアントでは使わない。 */
    private float fuelHeld;

    /**
     * タンクへ入れて、実際に入った量を返す。溢れる分は受け取らない——燃料アイテムは満タンの機械に対して
     * 消費されずに済むべきで、それを判断できるのは入れてみた結果だけだ。
     *
     * @return 実際に入った量。満タンなら0
     */
    public float addFuel(float amount) {
        if (this.level().isClientSide || amount <= 0.0F) {
            return 0.0F;
        }

        float before = this.getFuel();
        this.setFuel(before + amount);

        return this.getFuel() - before;
    }

    /**
     * 燃料を満たし、弾倉を満たす。出撃整備1回ぶん。サーバーのみ。
     *
     * <p><b>手で置いた機体はこれを通らない。</b> 工廠で組んだ機体は空の弾倉と空のタンクで出てくる
     * ——満たすのは燃料缶と弾薬箱を持った誰かの仕事で、それがこの MOD の兵站だ。これを呼ぶのは、その
     * 手順ごと省く場所——チームデスマッチの出撃（{@code match/Deathmatch.deploy}）だけ。試合の最中に
     * 弾薬箱を探しに戻る遊びは誰も望んでいない。
     *
     * <p>基底が満たすのは燃料だけ。弾倉の形は機体と車両で別物なので、それぞれが足す。
     */
    public void rearm() {
        if (this.level().isClientSide) {
            return;
        }

        this.setFuel(this.fuelSetup().capacity());
    }

    /** 満タンに対する残量の割合（[0,1]）。燃料を持たない機械は常に満タンと答える。 */
    public float getFuelFraction() {
        VehicleChassis.Fuel fuel = this.fuelSetup();

        return fuel.fitted() ? Mth.clamp(this.getFuel() / fuel.capacity(), 0.0F, 1.0F) : 1.0F;
    }

    /**
     * エンジンを回せるだけの燃料があるか。
     *
     * <p>タンクを持たない機械——ファイルが容量0と書いた物——は常に真だ。燃料の概念そのものを持たない機械が
     * 燃料切れで止まることはない。
     */
    public boolean hasFuel() {
        return !this.fuelSetup().fitted() || this.getFuel() > 0.0F;
    }

    /** 燃料を積む機械が、それを切らしているか。計器と警報が問う向き。 */
    public boolean isOutOfFuel() {
        return this.fuelSetup().fitted() && this.getFuel() <= 0.0F;
    }

    /**
     * 今この機械を動かしている者。
     *
     * <p>普通は運転席の乗員そのものだが、<em>席に座っていることが操縦の条件ではない</em>機械が1種類ある
     * ——無人機だ。操作者は席にいないどころか席が存在せず、それでも計器を読み、引き金を引き、目標を指示
     * するのはその人物である。{@link com.ashvehicles.entity.AircraftEntity#getOperator} 参照。
     *
     * <p><b>「操縦権」とは別の問いだ。</b>{@link #getControllingPassenger} が答えるのは「誰のクライアント
     * が物理を回すか」で、無人機ではそれが誰でもない（サーバーが回す）。こちらが答えるのは「誰が操って
     * いるか」。有人機では同じ人物を指すが、同じ問いではない。
     *
     * <p>操縦席を条件にしていた物——レーダーの報告先、引き金、指示の受理、撃った弾の持ち主、燃料を燃やす
     * かどうか——は全部こちらを見るべきだ。どれも「誰のクライアントが物理を回すか」とは無関係だった。
     */
    @Nullable
    public LivingEntity getAviator() {
        return this.getControllingPassenger();
    }

    /**
     * この機械を動かしている AI。人が動かしているなら null。
     *
     * <p>サーバーだけが持ち、保存しない。付け直すのは {@code match/Bots} で、印そのものは車両の
     * {@code getPersistentData} にある——だからチャンクの再ロードでも再起動でも、戻ってきた車両は
     * また自分で走り出す。
     */
    @Nullable
    private BotPilot pilot;

    @Nullable
    public BotPilot getPilot() {
        return this.pilot;
    }

    public void setPilot(@Nullable BotPilot pilot) {
        this.pilot = pilot;
        this.entityData.set(DATA_BOT, pilot != null);
    }

    /** AI が動かしている機械か。サーバーでだけ答える。 */
    public boolean isBot() {
        return this.pilot != null;
    }

    /** AI が動かしている機械か。{@link #isBot} と違い、クライアントでも答える。 */
    public boolean isBotDriven() {
        return this.entityData.get(DATA_BOT);
    }

    /**
     * 今この機械を動かしている者がいるか。人でも AI でも。
     *
     * <p><b>{@link #getAviator} の有無で代用してはいけない場所のための問い。</b> あちらは<em>誰が</em>に
     * 答えるので、AI には答えようがない——人ではないからだ。だが「シーカーが空を掃いてよいか」「エンジンが
     * 掛かっているか」が本当に訊いているのは<em>動かしている者がいるか</em>であって、その者が人かどうか
     * ではない。放置された機械を外すという目的はどちらでも変わらない。
     */
    public boolean isOperated() {
        return this.getAviator() != null || this.pilot != null;
    }

    /**
     * エンジンが今かかっているか。燃料を消すかどうかの判断であって、出力の大小ではない。
     *
     * <p>誰かが乗っているか、あるいはレバーが入っているか。放置された機械のエンジンは止まっていると見なす。
     * 野原に置いた戦車が翌週には空タンクになっている——それは誰も望まない現実味だ。
     */
    protected boolean isEngineRunning() {
        return this.isOperated() || this.getEngineNote() > 0.0F;
    }

    /**
     * この tick 分の燃料を燃やす。サーバーのみ。残骸は燃やさない——燃える物はもう燃えた。
     *
     * <p>消費はエンジン負荷に従う。速度でも距離でもない。垂直に上っている機体は最も速く消費するし、それは
     * どこへも進んでいない。{@link VehicleChassis.Fuel#burn} 参照。
     */
    private void tickFuel() {
        VehicleChassis.Fuel fuel = this.fuelSetup();

        if (!fuel.fitted() || this.isWrecked() || !this.isEngineRunning()) {
            return;
        }

        float burnt = fuel.burn(this.getEngineNote(), this.getAfterburner());

        if (burnt > 0.0F) {
            this.setFuel(this.getFuel() - burnt);
        }

        // 燃やした分を外部タンクから補う。実機と同じで、増槽は直接エンジンへ送るのではなく本体タンクへ
        // 移送する。だから増槽が先に空になり、本体は満タンのまま残る——投棄した瞬間に航続距離が尽きること
        // にはならない。増槽を持たない機械では下の呼び出しが0を返して終わる。
        // 空きが1単位に満たないうちは引かない。外部タンクは整数単位で数えるので、入る場所が0.08単位しか
        // 無いところへ1単位を引けば、差の0.92単位は満タンで切り捨てられて消える——1tickあたり十数倍の速さで
        // 増槽が空になる。溜まって1単位ぶんの空きができてから引けば、1滴も失われない。
        float room = fuel.capacity() - this.getFuel();

        if (room >= 1.0F) {
            this.setFuel(this.getFuel() + this.drawExternalFuel(room));
        }
    }

    /**
     * 外部タンクから燃料を引く。既定では持っていないので0。
     *
     * <p>{@code AircraftEntity} だけが増槽を吊れるので、そちらが上書きする。基底に置いてあるのは、燃料を
     * 燃やしているのがここだからで、「どこから補うか」は「いつ補うか」と同じ場所で決まるべきだ。
     *
     * @param wanted 本体タンクの空き。これ以上引いても入れる場所が無い
     * @return 実際に引けた量
     */
    protected float drawExternalFuel(float wanted) {
        return 0.0F;
    }

    /**
     * エンジンが出している再燃焼の量（[0,1]）。
     *
     * <p>ほとんどの物では常に0だ。戦車にアフターバーナーは無いしヘリコプターにも無い。機体側ではなくここで
     * 訊くのは、エンジン音がここで訊かれるからで、バーナーがその音に何をするかは「エンジンの負荷」と同じ
     * 問いだから。{@code EngineSoundInstance} 参照。
     */
    public float getAfterburner() {
        return 0.0F;
    }

    /** 機体の本当の速度（1tickあたりブロック）。訊いている側がどちらでも同じ値。 */
    public abstract Vec3 getVelocity();

    /**
     * 機体の質量（kg）。押す力をどれだけの速度に変えるかと、ぶつかった2台がどう押し合うかを決める。
     */
    public abstract double mass();

    /**
     * 機体を押す。爆風・被弾・衝突から、サーバーで呼ぶ。
     *
     * <p>物理を回しているのが運転しているクライアントなら、ここで足しても次の報告で巻き戻される。だから
     * {@link ShovePayload} で追跡している全員へ配り、物理を回している側だけが {@link #applyShove} する。
     *
     * @param impulse 速度の変化（ブロック/tick）。呼ぶ側が質量で割ってある
     * @param at      押された点。重心から外れているほど車体が回る
     */
    public void shove(Vec3 impulse, Vec3 at) {
        this.shove(impulse, at, true);
    }

    /**
     * @param tilts 押しが車体を傾け・転がしてよいか。鎖の引きは false——向きは変えるが、倒れた車体を起こしも
     *              倒しもしない。起こすのはレンチ（{@code GroundVehicleEntity.right}）
     */
    public void shove(Vec3 impulse, Vec3 at, boolean tilts) {
        if (!(this.level() instanceof ServerLevel) || this.isRemoved() || impulse.lengthSqr() < 1.0E-8) {
            return;
        }

        if (this.isControlledByLocalInstance()) {
            this.applyShove(impulse, at, tilts);
        } else {
            PacketDistributor.sendToPlayersTrackingEntity(this,
                    new ShovePayload(this.getId(), impulse, at, tilts));
        }
    }

    /**
     * 爆心から押す。打撃（エネルギーの目安）を距離で薄め、質量で割って速度にする。押す点は爆心に一番近い
     * 箱の表面の側——横で炸裂した榴弾は車体を傾け、腹の下の地雷は持ち上げる。
     *
     * @param power  爆発の強さ（バニラの explosion の数字）
     * @param reach  届く半径。ここで押しが0になる
     */
    public void blastFrom(Vec3 centre, double power, double reach) {
        if (power <= 0.0 || reach <= 0.0) {
            return;
        }

        double distance = this.distanceToShape(centre);

        if (distance >= reach) {
            return;
        }

        double falloff = 1.0 - distance / reach;
        Vec3 middle = this.position().add(0.0, this.getBbHeight() * 0.5, 0.0);
        Vec3 away = middle.subtract(centre);
        away = away.lengthSqr() < 1.0E-6 ? new Vec3(0.0, 1.0, 0.0) : away.normalize();
        // 地面で炸裂した爆風は横より上へ抜ける。押しは少し持ち上げる向きへ寄せる。
        away = away.add(0.0, BLAST_HEAVE, 0.0).normalize();
        double speed = Math.min(BLAST_PUSH * power * falloff * falloff / Math.max(this.mass() / 1000.0, 1.0),
                BLAST_MAX_SPEED);
        // 押す点は爆心と重心の間、機体の大きさの半分まで。中心を押せば回らず、端を押せば回る。
        Vec3 at = middle.add(centre.subtract(middle).normalize().scale(Math.min(this.reach() * 0.5,
                middle.distanceTo(centre))));

        this.shove(away.scale(speed), at);
    }

    /**
     * 爆風の届く範囲の機体を全部押す。半径は強さの2倍——バニラの爆発がブロックを読む範囲と同じ。
     *
     * @param except 押さない機体（爆発の元になった残骸自身など）。無ければ null
     */
    public static void blastAll(ServerLevel level, Vec3 centre, double power, @Nullable Entity except) {
        double reach = power * 2.0;

        if (reach <= 0.0) {
            return;
        }

        Set<VehicleEntityBase> seen = new HashSet<>();

        for (Entity entity : level.getEntities(except, new AABB(centre, centre).inflate(reach + 1.0))) {
            Entity subject = entity instanceof VehiclePart part ? part.getParent() : entity;

            if (subject instanceof VehicleEntityBase machine && machine != except && !machine.isRemoved()
                    && seen.add(machine)) {
                machine.blastFrom(centre, power, reach);
            }
        }
    }

    /** 鎖で引いている機体の UUID。サーバー側。 */
    @Nullable
    public UUID getTowing() {
        return this.towing;
    }

    /** 鎖をつなぐ・外す。サーバー側。 */
    public void setTowing(@Nullable VehicleEntityBase towed) {
        VehicleEntityBase was = this.getTowed();

        // 吊っていた物は、鎖が無くなれば落ちる。
        if (was != null && was != towed && was.getVehicle() == this) {
            was.stopRiding();
        }

        this.towing = towed == null ? null : towed.getUUID();
        this.publishTowed(towed == null ? -1 : towed.getId());
    }

    void publishTowed(int id) {
        this.entityData.set(DATA_TOWED, id);
    }

    /** 鎖で引いている機体。どちらの側でも。居なければ null。 */
    @Nullable
    public VehicleEntityBase getTowed() {
        int id = this.entityData.get(DATA_TOWED);

        return id >= 0 && this.level().getEntity(id) instanceof VehicleEntityBase towed ? towed : null;
    }

    /**
     * 押しを実際に足す。物理を回している側でだけ呼ばれる。既定では何もしない。
     */
    public void applyShove(Vec3 impulse, Vec3 at, boolean tilts) {
    }

    /** レーダーと警戒受信機。サーバー側で、操縦席にいる者へ画面が送られる。 */
    private final Sensors sensors = new Sensors(this);

    /**
     * この機体が他の全部について見える物と、この機体を見ている相手。
     *
     * <p>機体側ではなく基底に置いてあるのは、両方の種類が同じ計器を欲しがるからで、しかも<em>互いについて
     * </em>欲しがるから。機体の警戒受信機は、地上の発射機が自分を見ていることを聞き取れなければならず、それ
     * ができるのは地上の発射機が同種のレーダーを持っている場合だけだ。ファイルがレーダーも受信機も与えて
     * いない機体は何も掃引せず、コストもゼロ。
     */
    public Sensors getSensors() {
        return this.sensors;
    }

    /**
     * この機体の兵装がどちらを向いているか。
     *
     * <p>機体が<em>どう寝ているか</em>とは別の問い。機体は自分を向けて狙うのでこれは機首になり、砲塔付きの
     * 機体は旋回して狙うのでこれは砲身方向であり車体とは無関係だ。兵装の指向方向を知る必要がある物——シーカー、
     * レーダーの視野、照準——は、2つのどちらかを選ぶのではなくここへ訊く。それが3つとも両方の機体種別で動く
     * 理由。
     */
    public abstract Vec3 getAimDirection(float partialTick);

    /** 機体ファイルが言う探知手段。大半は {@link VehicleChassis.Radar#NONE}。 */
    public abstract VehicleChassis.Radar radar();

    /**
     * 機体に取り付けた物のおかげで、シーカーが兵装ファイルの値よりどれだけ遠くまで届くか、そしてロックが
     * どれだけ速く決まるか。
     *
     * <p>役立つ物を積んでいない機体では1。全地上車両と、センサーステーションが空の全機体がそれ。照準ポッド
     * を積んだ機体はそれ以上を返す（{@link com.ashvehicles.weapon.EquipmentDefinition} 参照）。訊くのは
     * {@link com.ashvehicles.weapon.TargetLock} が見る tick で、ポッドの価値がシーカーの中に散らばらず
     * 1箇所で決まるようにしてある。
     */
    public float seekerRangeGain() {
        return 1.0F;
    }

    /** ロックが決まる速さについての同じ物。{@link #seekerRangeGain} 参照。 */
    public float lockRateGain() {
        return 1.0F;
    }

    /**
     * シーカーが捉えている物。シーカーを持たない機体では null。
     *
     * <p>兵装を何個積んでいても機体につき最大1つ。シーカーは撃たれる物ではなく見る物で、乗員の目は1対しか
     * 無い。実際にどこに置かれているかは各機体の都合——機体はパイロンと一緒に、発射機は発射筒と一緒に持つ
     * ——で、ここではどちらかを知る必要が無い。
     */
    @Nullable
    public TargetLock lock() {
        return null;
    }

    /**
     * 機体がどう寝ているか。3つの角度ではなく回転として。
     *
     * <p>方位・仰角・バンクは Minecraft が mob の向きを表す方法で、上下が保たれる物には十分だ。ここの機体は
     * どちらもそうではない。宙返りの頂点の機体は背面かつ後ろ向きだし、斜面を横切る戦車には Minecraft に
     * フィールドすら無いロールがある。回転にはその継ぎ目が無い。
     *
     * <p>{@code attitudeO} は前 tick 終了時の値で、2つの tick の間に描かれる物を補間できるようにする。
     * 姿勢がどう値を得るかは各機体の都合——一方は操作から積分し、他方は地面から組み立てる。
     */
    protected Quaternionf attitude = new Quaternionf();
    protected Quaternionf attitudeO = new Quaternionf();

    /**
     * 誰も操縦していない機体を指定の姿勢にする。それを描く計器のため。
     *
     * <p>この MOD の全機体には「描かれるためだけに存在する複製」がある。命中表示は弾が着いた相手の絵を必要
     * とするが、この距離で撃たれる以上その相手はたいていクライアント自身の世界の外にいる。だからエンティティ
     * 型から1つ作り、どこにも追加せず、サーバーが言った通りの姿勢にする——それがこれ。
     *
     * <p>現在の姿勢と前回の姿勢の両方を設定する。tick されない機体には前回が無く、レンダラーは2つを補間する
     * から。片方だけ設定すれば、生成時の姿勢へ半分戻った状態で描かれる。
     *
     * @param turret 砲塔の指向。持たない物では無視される
     * @param gun 砲の仰角。持たない物では無視される
     */
    public void poseForDrawing(Quaternionf hull, float turret, float gun) {
        this.attitude = new Quaternionf(hull);
        this.attitudeO = new Quaternionf(hull);
    }

    public Quaternionf getAttitude() {
        return this.attitude;
    }

    /** Sable（Create Aeronautics）が読み込まれているか。{@link #rideDeck} 参照。 */
    private static final boolean SABLE = ModList.get().isLoaded("sable");

    /** {@code compat.sable.ShipDeck} が機体ごとに持つ覚え書き。中身はあちらの型で、ここは預かるだけ。 */
    @Nullable
    private Object deckMemory;

    /**
     * Sable の動く構造物の甲板に立っていれば、構造物と一緒に運ばれる。{@code compat.sable.ShipDeck} 参照。
     *
     * <p>各機体の tick が {@code attitudeO} を取った直後に呼ぶ。それより前に回すと、構造物が回った分が補間
     * されずに tick ごとの跳びとして描かれる。位置の方は {@code xo} が先に取られているので同じく補間される。
     *
     * <p>物理を回している側だけ。他の側は {@link #settleDeck} で甲板からの相対位置に置かれる。何かに乗って
     * いる機体（貨物室・荷台・吊り荷）は乗っている物が運ぶ。
     */
    protected final void rideDeck() {
        if (SABLE && this.isControlledByLocalInstance() && !this.isPassenger()) {
            com.ashvehicles.compat.sable.ShipDeck.carry(this);
        }
    }

    /**
     * tick の終わり、箱を置く直前に呼ぶ。物理を回している側は甲板からの相対位置を書き留めて配り、他の側は
     * 配られた相対位置へ、自分の見ている構造物の姿勢で機体を置く。
     */
    protected final void settleDeck() {
        if (SABLE) {
            com.ashvehicles.compat.sable.ShipDeck.settle(this);
        }
    }

    @Nullable
    public Object deckMemory() {
        return this.deckMemory;
    }

    public void setDeckMemory(@Nullable Object memory) {
        this.deckMemory = memory;
    }

    /** 立っている構造物。無ければ null。{@link #DATA_DECK} 参照。 */
    @Nullable
    public UUID deck() {
        return this.entityData.get(DATA_DECK).orElse(null);
    }

    public Vector3f deckAt() {
        return this.entityData.get(DATA_DECK_AT);
    }

    public float deckYaw() {
        return this.entityData.get(DATA_DECK_YAW);
    }

    /** 甲板の上の位置を配る。サーバーで呼ぶ（運転クライアントの分は DeckPayload が運ぶ）。 */
    public void setDeck(@Nullable UUID deck, Vector3f at, float yaw) {
        this.entityData.set(DATA_DECK, java.util.Optional.ofNullable(deck));
        this.entityData.set(DATA_DECK_AT, at);
        this.entityData.set(DATA_DECK_YAW, yaw);
    }

    /**
     * 甲板を離れた。構造物がその点で1 tick に動いていた分を、機体自身の速度として持ち越す。
     *
     * <p>持ち越さないと、動いている構造物から飛び立った機体は離れた瞬間に構造物の速度を丸ごと失い、後ろへ
     * 置いていかれる。速度を {@code deltaMovement} で持たない機体は上書きする。
     */
    public void leaveDeck(Vec3 shift) {
        this.setDeltaMovement(this.getDeltaMovement().add(shift));
    }

    /**
     * 足元の甲板が垂直軸回りに回った分だけ機体を向け直す。方位の流儀は Minecraft のもの（増えると機首は
     * +Z から −X へ）なので、世界の Y 軸回りには負の向きに回す。
     *
     * <p>姿勢を自前の方位から組み直す機体は、その方位も一緒に回すこと。
     */
    public void turnWithDeck(float degrees) {
        this.attitude = new Quaternionf().rotationY((float) Math.toRadians(-degrees)).mul(this.attitude).normalize();
        this.setYRot(this.getYRot() + degrees);
    }

    /** 2つの tick の間の任意の瞬間における同じ物。描画側のため。 */
    public Quaternionf getAttitude(float partialTick) {
        return new Quaternionf(this.attitudeO).slerp(this.attitude, partialTick);
    }

    // ------------------------------------------------------------------
    // ダメージ
    // ------------------------------------------------------------------

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        // この機体自身の最大値ではなく定数を使う。これはエンティティのコンストラクタの中から走り、その
        // 時点で訊ける機体がまだ無いから。本当の値はコンストラクタが埋める。
        builder.define(DATA_HEALTH, DEFAULT_HEALTH);
        builder.define(DATA_WRECKED, false);
        builder.define(DATA_TOWED, -1);
        builder.define(DATA_CARRIER, -1);
        builder.define(DATA_CARRIER_AT, new Vector3f());
        builder.define(DATA_SEATS, "");
        builder.define(DATA_HOLD, new Vector3f());
        builder.define(DATA_HOLD_YAW, 0.0F);
        // 耐久と同じ理由で0から始める。これはコンストラクタの中から走るのでまだ機体に訊けない。本当の量は
        // コンストラクタが満タンで埋める。
        builder.define(DATA_FUEL, 0.0F);
        builder.define(DATA_BOT, false);
        builder.define(DATA_BURNING, false);
        builder.define(DATA_WORK, 0);
        builder.define(DATA_DECK, java.util.Optional.empty());
        builder.define(DATA_DECK_AT, new Vector3f());
        builder.define(DATA_DECK_YAW, 0.0F);
    }

    /**
     * これが機体ではなく残骸か。同じ場所に同じ形であるが、焼け抜けており、中の金属以外に用途が無い。
     *
     * <p>あちこちで、しかも両側から訊かれる。残骸では何も動かない——エンジンもレーダーも引き金も無く、誰も
     * 乗っていない——し、これを持つレンダラーは炭化した姿で描く。
     */
    public boolean isWrecked() {
        return this.entityData.get(DATA_WRECKED);
    }

    protected void setWrecked(boolean wrecked) {
        this.entityData.set(DATA_WRECKED, wrecked);
    }

    /** この種類の機体1台分の価値。ファイルから。 */
    protected abstract float health();

    /**
     * この種類の機体1台分の耐久値。ファイルが何と言おうと0にはしない。0の機体は最初の擦り傷で破壊され、
     * それは誰も書くつもりのない値だし、機体が消えたという結果から原因を突き止めるのは極めて難しい。
     */
    public float getMaxHealth() {
        return Math.max(this.health(), 1.0F);
    }

    public float getHealth() {
        return this.entityData.get(DATA_HEALTH);
    }

    /**
     * 残り耐久を設定する。0未満にも、機体の最大値超にもしない。
     *
     * <p>上限は下限と同じくらい重要だ。駐機してからファイルの値を下げられた機体は、そうしないと持てる量を
     * 超えた状態でワールドから戻ってくる。
     */
    public void setHealth(float health) {
        this.entityData.set(DATA_HEALTH, Mth.clamp(health, 0.0F, this.getMaxHealth()));
    }

    /** 機体1台分に対する残り耐久の割合（[0,1]）。 */
    public float getHealthFraction() {
        float max = this.getMaxHealth();

        return max <= 0.0F ? 0.0F : Mth.clamp(this.getHealth() / max, 0.0F, 1.0F);
    }

    // ------------------------------------------------------------------
    // 火災・消火・修理（DamageControl）
    // ------------------------------------------------------------------

    public boolean isBurning() {
        return this.entityData.get(DATA_BURNING);
    }

    void setBurning(boolean burning) {
        this.entityData.set(DATA_BURNING, burning);
    }

    /** 消火か修理の残り tick。 */
    public int getDamageControlTicks() {
        return this.entityData.get(DATA_WORK);
    }

    void setDamageControlTicks(int ticks) {
        this.entityData.set(DATA_WORK, Math.max(ticks, 0));
    }

    /** 今している作業。 */
    public DamageControl.Kind getDamageControlKind() {
        if (this.getDamageControlTicks() <= 0) {
            return DamageControl.Kind.NONE;
        }

        return this.isBurning() ? DamageControl.Kind.EXTINGUISH : DamageControl.Kind.REPAIR;
    }

    /** 今の作業に掛かる全体の tick。計器の進み具合のため。 */
    public int getDamageControlTotal() {
        return this.isBurning() ? DamageControl.EXTINGUISH_TICKS : this.repairTicks();
    }

    /** 乗員がダメージコントロールのキーを押した。サーバーのみ。 */
    public void requestDamageControl(Player player) {
        if (!this.level().isClientSide && this.hasPassenger(player)) {
            this.damageControl.request(player);
        }
    }

    /** 修理に掛かる時間（tick）。 */
    public int repairTicks() {
        return 400;
    }

    /** 積んでいる消火器の数。-1 は無制限。 */
    public int extinguishers() {
        return -1;
    }

    /** 直す物があるか。 */
    public boolean needsRepair() {
        return this.getHealth() < this.getMaxHealth();
    }

    /** 修理を続けられるほど止まっているか。 */
    public boolean isStationary() {
        return this.getVelocity().lengthSqr() < STILL * STILL;
    }

    /** 修理を始めてよい姿勢か。航空機は地上にいること。 */
    protected boolean canStartRepair() {
        return true;
    }

    /** 修理が終わった。耐久は {@link DamageControl} が満たす。機体ごとの別の傷（エンジンなど）をここで直す。 */
    protected void repaired() {
    }

    /** 当たるたびに確実に燃えるほど傷んでいるか。航空機のエンジンがそう答える。 */
    protected boolean engineAblaze() {
        return false;
    }

    /**
     * 火が耐久を削る。被弾の道（{@link #hurt}）を通さないのは、同 tick の重複排除・味方撃ちの門・機体の被弾倍率が
     * どれも火には当てはまらないから。倒したら {@link #destroy} へ——手柄は火を点けた者に付く。
     */
    /**
     * 燃える面（ナパーム、{@code weapon/NapalmFires}）の中にいる。火災を点け、焼いた分を削る。サーバーのみ。
     * 被弾の道を通さないのは {@link #burn} と同じ理由。消火しても面の中に居続ければまた点く。
     */
    public void scorch(float amount, DamageSource source) {
        if (this.level().isClientSide || this.isWrecked() || this.isRemoved()) {
            return;
        }

        this.damageControl.ignite(source, null);

        if (amount > 0.0F) {
            this.burn(amount, source);
        }
    }

    void burn(float amount, DamageSource source) {
        if (this.isWrecked() || this.isRemoved()) {
            return;
        }

        float before = this.getHealth();
        boolean finished = this.wound(amount);

        BattleEvents.vehicleHurt(this, source, before - this.getHealth());

        if (finished) {
            this.destroy(source);
        }
    }

    /**
     * その箱がエンジンか。名前（engine・nozzle・intake・exhaust）を持つ箱が1つでもあれば名前で、無ければ
     * 機首方向で最も後ろの箱までの 1/3 より後ろの箱をエンジンと読む。
     */
    protected boolean isEngineBox(VehiclePart part) {
        if (this.namedEngine == null) {
            this.namedEngine = java.util.Arrays.stream(this.parts)
                    .anyMatch(each -> !each.isPylon() && ENGINE_PART.matcher(each.getPartName()).find());
        }

        if (this.namedEngine) {
            return ENGINE_PART.matcher(part.getPartName()).find();
        }

        Vec3 nose = Attitude.nose(this.getAttitude());
        Vec3 centre = this.position();
        double rearmost = 0.0;

        for (VehiclePart each : this.parts) {
            if (!each.isPylon()) {
                rearmost = Math.min(rearmost, each.getBoundingBox().getCenter().subtract(centre).dot(nose));
            }
        }

        double along = part.getBoundingBox().getCenter().subtract(centre).dot(nose);

        return rearmost < 0.0 && along < rearmost / 3.0;
    }

    /**
     * この機体の箱に当たった弾が「装甲に当たった」ことになるか。つまり中へ入らず弾かれ得るか。
     * {@link com.ashvehicles.weapon.Ricochet} 参照。
     *
     * <p>既定は false で、機体には正直な答えだ。主翼はリブの上に張った外皮であり、機関砲弾はどんな角度で
     * 出会っても通り抜ける。装甲であることと厚いことは別だし、弾かれることと被弾に耐えることも別なので、
     * 耐久が高いからといってこれが得られることは無い。
     */
    public boolean isArmoured() {
        return false;
    }

    /**
     * 貫通に対するこの機体の装甲の価値。装甲板が弾を弾くのに本来必要な角度から引く度数で表す。
     *
     * <p>{@link #isArmoured} が true を返す物にしか訊かない。角度自体はここに無いし、必要も無い——箱は機体
     * が寝ている通りに寝ているので、射線へ向けて振った車体は既に浅い当たりになっている。
     */
    public float armour() {
        return 0.0F;
    }

    /**
     * 届いた打撃のうち、この機体が実際に受け取る割合。既定は1で、書かれた点数がそのまま引かれる。
     *
     * <p>耐久を増やすのとは別の物だ。耐久は「何発で壊れるか」、これは「1発がどれだけ効くか」。厚い装甲を
     * 持つ車体を、計器に出る点数を膨らませずに固くするための口で、読み手にとっては 4000 のままの方が
     * 「何発耐えるか」が読みやすい。
     *
     * <p><b>自分で自分を傷つける分には掛からない。</b>掛けるのは {@link #hurt} ——外から届いた打撃——の
     * 中だけで、機体が自分の構造に掛けた荷重（{@code AircraftEntity.checkStructuralLoad}）は装甲の話では
     * ないので {@link #wound} を直に呼ぶ。
     */
    protected float damageTaken() {
        return 1.0F;
    }

    /**
     * 弾が入った面の装甲厚（mm）。{@link com.ashvehicles.weapon.Penetration} へ渡す。
     *
     * <p>面は箱自身の向きで数える（{@link VehicleShape.Plate} 参照）。パイロン、まだ配置されていない箱、
     * リロードでファイルがもう記述しなくなった箱（{@link VehiclePart#fold} された物）は 0——装甲の無い場所。
     *
     * @param part この機体の箱。呼ぶ側が親を確かめてから渡す
     * @param margin 命中を見つけた判定が箱を膨らませた量。面は同じ大きさの箱で求めないと、稜線付近で隣の
     *               面を指す（{@link Hitbox#normalAt} 参照）
     */
    public float plateAt(VehiclePart part, Vec3 at, double margin, Vec3 travel) {
        List<VehicleShape.Box> shape = this.getShape().boxes();
        Hitbox box = part.hitbox();

        if (part.isPylon() || box == null || part.getBox() >= shape.size()) {
            return 0.0F;
        }

        Hitbox grown = box.grow(margin);

        Vec3 normal = grown.normalAt(at);
        float plate = this.plateOf(shape.get(part.getBox())).facing(grown.local(normal));

        return Penetration.sloped(plate, travel.normalize().dot(normal));
    }

    /** 当たった場所を、この機体を見ている全員へ弾痕として送る。サーバーのみ。 */
    void markHit(VehiclePart part, Vec3 at, float damage, boolean pierced) {
        Hitbox box = part.hitbox();

        if (this.level().isClientSide || part.isPylon() || box == null) {
            return;
        }

        Vec3 local = box.local(at.subtract(box.centre()));
        double[] value = {local.x, local.y, local.z};
        int face = 0;

        // 当たった点は膨らませた箱の上にあるので、一番はみ出している軸の面へ寄せる。
        for (int axis = 1; axis < 3; axis++) {
            if (Math.abs(value[axis]) - box.half(axis) > Math.abs(value[face]) - box.half(face)) {
                face = axis;
            }
        }

        for (int axis = 0; axis < 3; axis++) {
            value[axis] = Mth.clamp(value[axis], -box.half(axis), box.half(axis));
        }

        value[face] = Math.copySign(box.half(face), value[face]);

        PacketDistributor.sendToPlayersTrackingEntity(this, new HitMarkPayload(this.getId(), part.getBox(),
                (float) value[0], (float) value[1], (float) value[2], face,
                Mth.clamp(0.07F + damage / 1500.0F, 0.08F, 0.28F), pierced));
    }

    /** その箱の装甲。箱に書かれていなければ機体の側の値。 */
    protected VehicleShape.Plate plateOf(VehicleShape.Box box) {
        return box.plate();
    }

    /**
     * 点から点へ引いた線が最初に入る箱の、その面の装甲厚（mm）。どの箱にも入らなければ 0。
     *
     * <p>触れずに炸裂した弾頭用。近接信管の弾には「入った面」が無いので、炸裂点から機体の真ん中へ線を引き、
     * 破片が最初に叩く板を答えにする。炸裂点が既に箱の中なら、その箱の最も近い面。
     */
    public float plateToward(Vec3 from, Vec3 to) {
        List<VehicleShape.Box> shape = this.getShape().boxes();
        float plate = 0.0F;
        double nearest = Double.MAX_VALUE;

        for (VehiclePart part : this.parts) {
            Hitbox box = part.hitbox();

            if (part.isPylon() || box == null || part.getBox() >= shape.size()) {
                continue;
            }

            Vec3 entry = box.clip(from, to).orElse(null);

            if (entry != null && entry.distanceToSqr(from) < nearest) {
                nearest = entry.distanceToSqr(from);
                plate = this.plateOf(shape.get(part.getBox())).facing(box.local(box.normalAt(entry)));
            }
        }

        return plate;
    }

    /**
     * 点から機体の形までの距離（ブロック）。一番近い箱の表面まで。点が箱の中なら0。
     *
     * <p>爆風が届くかを測るための物で、原点からの距離では測らない。原点は車輪の間に沈んでおり、全長の長い機体の端で
     * 炸裂した爆弾は、原点から見れば遠い。箱を持たない機体だけ、素の当たり判定から測る。
     */
    public double distanceToShape(Vec3 point) {
        List<VehicleShape.Box> shape = this.getShape().boxes();
        double nearest = Double.MAX_VALUE;

        for (VehiclePart part : this.parts) {
            Hitbox box = part.hitbox();

            if (part.isPylon() || box == null || part.getBox() >= shape.size()) {
                continue;
            }

            nearest = Math.min(nearest, box.distanceTo(point));
        }

        if (nearest < Double.MAX_VALUE) {
            return nearest;
        }

        AABB plain = this.getBoundingBox();
        double x = Math.max(Math.max(plain.minX - point.x, point.x - plain.maxX), 0.0);
        double y = Math.max(Math.max(plain.minY - point.y, point.y - plain.maxY), 0.0);
        double z = Math.max(Math.max(plain.minZ - point.z, point.z - plain.maxZ), 0.0);

        return Math.sqrt(x * x + y * y + z * z);
    }

    /**
     * 打撃を受ける。機体のいくつの箱を経由して届いても1回だけ。
     *
     * <p>範囲にダメージを与える物——とりわけ爆発——はレベルへ範囲内の全部を問い合わせ、順に傷つける。そして
     * 機体の箱は全部そのリストに入っている。素通しにすれば、1回の爆風が機体の記述に使われた箱の数だけ命中
     * する。Su-25 なら11回、レオパルトなら7回。それでは機体の頑丈さが「形をどれだけ細かく描いたか」で決まる
     * ことになり、完全に逆だ。
     *
     * <p>だから同じ打撃は1回だけ数える。同一性の基準はダメージソースそのもの。1回の爆発はそれを1つ作って
     * 触れた全部へ渡すが、同じ tick に届いた2発の砲弾はそれぞれ1つずつ持ってくるので両方数えられる。
     *
     * <p>全部が耐久を通り、機体を早期に退場させる物は無い。ボートはクリエイティブの誰かの1発の殴打で即座に
     * 除去され、この2種類はどちらもそれを継承していた。矢1本、振り間違えた一撃、試し撃ち——それで、耐久計に
     * 300点残ったまま機体1台が消えた。処分したい者はレンチを使う。あちらは地面に撒き散らすのではなくポケット
     * へ戻す。
     */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.level().isClientSide || this.isRemoved()) {
            return true;
        }

        // 素手は機体に対して音を出す以外に何もしない。残骸判定より前に置いてあるので、焼け残った船体も
        // 生きている機体と同じように拳の下で鳴る。
        Player fist = knuckles(source);

        if (fist != null) {
            this.clank(fist);

            return true;
        }

        if (this.isInvulnerableTo(source)) {
            return false;
        }

        // 爆風の打撃を自前で持つ弾（{@code projectile.blast}）の、バニラの爆発の分は受けない。その弾は機体への爆風を
        // VehicleProjectile.blastMachines で別に渡している——両方数えれば、至近弾がバニラの式の分だけ重くなる。
        if (source.is(DamageTypeTags.IS_EXPLOSION) && source.getDirectEntity() instanceof VehicleProjectile shot
                && shot.getRound().blast() > 0.0F) {
            return false;
        }

        // 試合中の味方撃ち。陣営を持たない機体と、味方撃ちを許した試合では何も起きない。
        if (Deathmatch.protects(this, source)) {
            return false;
        }

        // 残骸には起こり得ることが既に全部起きている。それ以上進む物は無い。使う耐久が残っていないし、
        // もう一周すれば自分の爆発を2度目に起こすことになる——その爆風が残骸自身の箱へ届けばまさにそうなる。
        if (this.isWrecked()) {
            return true;
        }

        long now = this.level().getGameTime();

        if (source == this.lastHurtSource && now == this.lastHurtTime) {
            return true;
        }

        this.lastHurtSource = source;
        this.lastHurtTime = now;

        // 意図的に markHurt() を呼ばない。あれがやるのは tick の終わりにこの機体の速度を送信させることで、
        // ボートにとってはノックバックだが、この機体にとってはそれは自分の物理が持つ値だ。
        this.setHurtDir(-this.getHurtDir());
        this.setHurtTime(10);
        this.gameEvent(GameEvent.ENTITY_DAMAGE, source.getEntity());

        float before = this.getHealth();
        float dealt = amount * this.damageTaken();
        boolean finished = this.wound(dealt);

        // 戦闘 AI の被弾の記憶と与ダメージの勘定。撃破を数えるより前に置く——倒した1発の打撃も、倒した者の
        // 与ダメージに入る。渡すのは実際に減った耐久で、書かれた点数ではない。
        BattleEvents.vehicleHurt(this, source, before - this.getHealth());

        if (finished) {
            this.destroy(source);
        } else {
            this.damageControl.onHit(source, dealt, this.struckPart);
        }

        return true;
    }

    /**
     * その打撃が素手だったか。この大きさの機体は素手を感じない。
     *
     * <p>人ではなく手を見る。問うのはダメージの直接原因であって背後にいる者ではないので、プレイヤー自身の
     * 弾も爆弾も爆風も、それぞれの価値通りに数えられる。それらはどれも間に何かを挟んで届く。
     *
     * <p>空手のみ。何かを持っていれば、それは MOD が既に答えを持っている行為だ——レンチは機体を回収し、
     * それ以外は兵装であり兵装として扱われる。
     */
    @Nullable
    static Player knuckles(DamageSource source) {
        return source.getDirectEntity() instanceof Player player && player.getMainHandItem().isEmpty()
                ? player
                : null;
    }

    /**
     * 数トンの機体を手で叩いた時の音。
     *
     * <p>ゲーム本体の音声を2つ使うので、どのクライアントも既に両方持っており、同梱する物は無い。打撃には
     * 金属ブロックのノック音、そこへ響きを乗せるために金床の音をぐっと下げて高くした物を重ねる。単体ではどち
     * らも足りない——ノックだけでは足音、金床だけでは鍛冶場になる。
     *
     * <p>鳴らす位置は機体ではなく拳。機体の原点は車輪の間に沈んでおり、実際に叩かれたパネルから30m 離れて
     * いることもあるから。
     */
    private void clank(Player player) {
        Vec3 at = player.getEyePosition();
        float jitter = (this.random.nextFloat() - 0.5F) * 0.2F;

        this.level().playSound(null, at.x, at.y, at.z, SoundEvents.METAL_HIT, SoundSource.NEUTRAL,
                KNUCKLE_VOLUME, KNUCKLE_PITCH + jitter);
        this.level().playSound(null, at.x, at.y, at.z, SoundEvents.ANVIL_LAND, SoundSource.NEUTRAL,
                KNUCKLE_VOLUME * 0.3F, KNUCKLE_PITCH + 0.3F + jitter);
    }

    /**
     * どこから来た物であれ耐久を引く。
     *
     * <p>点数はそのまま。兵装ファイルが言う値がここでの値であり、ボートが掛けるような換算は一切無い。機体は
     * 数百点、プレイヤーは20点の価値なので、人からハート2個分を奪う同じ弾が機体からは300点中の4点を奪う。
     * その2つの数値が意味するのはそれで全部。
     *
     * @return これで尽きたなら true
     */
    protected boolean wound(float amount) {
        if (amount <= 0.0F) {
            return false;
        }

        this.setHealth(this.getHealth() - amount);

        return this.getHealth() <= 0.0F;
    }

    /** 撃破された機体は、使える機体を落とすのではなくバラバラになる。 */
    @Override
    protected void destroy(DamageSource source) {
        // 撃破を数える唯一の場所。弾でも爆風でも墜落でもここを通るので、試合はここだけを見ればよい。
        Deathmatch.onVehicleDestroyed(this, source);
        this.wreck();
    }

    /**
     * 機体が世界から消える唯一の出口。ここで、本当に消えたのかどうかをクライアントへ述べる。
     *
     * <p>クライアントは除去理由を受け取らない。レンチで畳まれた機体も、片付けられた残骸も、チャンクごと
     * 眠っただけの機体も、届くのは同じ「このエンティティを消せ」1つだけだ。ゴーストは駐機した機体の受信
     * が止まることを「世界が眠った」と読む（{@code AircraftGhostAdapter} 参照）ので、それが正しくない
     * 場合——回収・片付け・撃破——はサーバーが言わなければならない。言わなければ、回収した機体の写真が
     * 誰も戻ってこない場所に永久に立ち続ける。
     *
     * <p>アンロードとディメンション移動では何も送らない。{@code shouldDestroy} が偽になるのがまさに
     * 「機体はまだ在るが、ここからは見えなくなった」場合であり、ゴーストが在る理由そのものだ。
     */
    @Override
    public void remove(RemovalReason reason) {
        boolean gone = !this.isRemoved() && reason.shouldDestroy();
        Level level = this.level();

        super.remove(reason);

        if (gone && level instanceof ServerLevel server) {
            VehicleGonePayload.broadcast(server, this.getUUID());
        }
    }

    /** これが残す穴の大きさ。 */
    protected abstract float explosionPower();

    /**
     * 終わり。全員を降ろし、爆発させ、機体があった場所に焼け残った船体を立てる。
     *
     * <p>機体は除去しない。破壊された機体がその瞬間にただ存在しなくなるのは、撃墜された事実がまったく
     * 伝わらない唯一の形だ——空も地面も空っぽになる。代わりに残すのは、同じ場所の同じ形で、黒く、動かず、
     * 中の金属以外に価値の無い物。レンチを持った誰かがそれを片付けてスクラップを持ち帰る（{@link #salvage}）。
     * 誰も来なければ5分で自ら片付く（{@link #WRECK_LIFETIME}）。試合中に壊れた物は30秒。
     *
     * <p>全損フラグは爆発の後ではなく前に立てる。爆発は起きた瞬間に届く範囲の全部を傷つけ、この機体自身の
     * 当たり判定の箱も届く範囲にある。箱はその打撃を通し、機体は再び破壊され、再び爆発する。先にフラグを
     * 立てれば {@link #hurt} が何もしなくなり、それが以前は除去がやっていた仕事になる。
     */
    protected void wreck() {
        if (!(this.level() instanceof ServerLevel level) || this.isRemoved() || this.isWrecked()) {
            return;
        }

        this.setWrecked(true);
        this.damageControl.clear();
        // いつ片付くかは今決める。試合中に壊れた残骸は30秒、それ以外は5分。Deathmatch.wreckLifetime 参照。
        this.wreckLifetime = Deathmatch.wreckLifetime(this, WRECK_LIFETIME);

        // 降ろす機体はここで降ろす。抱えたままにする機体は、残骸が地面に着くまで tick() 側が待つ。
        if (!this.holdsCrewToTheGround()) {
            this.ejectPassengers();
        }

        // onWrecked が墜落の印を消すので、その前に訊く。
        boolean now = this.burstsNow();
        this.onWrecked();

        if (now) {
            this.burst(level);
        } else {
            this.burstPending = true;
        }
    }

    /** 全損したその場で爆発するか。偽なら着地まで持ち越す（空中の航空機）。 */
    protected boolean burstsNow() {
        return true;
    }

    /** 機体全体の爆発。 */
    protected void burst(ServerLevel level) {
        // 車輪や履帯にある原点から少しずらす。爆発するのは機体であって、その下の地面ではない。
        double reach = this.reach();
        Vec3 pos = this.position().add(0.0, reach * 0.15, 0.0);
        float power = this.explosionPower();

        // バニラではなく MOD 自前の爆発を使う。バニラのそれは60ブロック以遠の誰にも聞こえない爆発音と、
        // 32ブロックで捨てられる煙を持ち歩く。高高度で分解する機体にとってそれは「全部が誰にも見えない場所
        // で起きる」ことを意味する。兵装が既にそれについてやっていること全部を、機体も同じ理由で欲しがる。
        Effects.blast(level, this, pos, power, Effects.EMBER);
        WreckEffects.destroyed(level, pos, this.getAttitude(), power, reach);
        // 誘爆は車体を自分で持ち上げる。中心から外れた所で起きるので、残骸は跳ねて転がる。周りの機体も押す。
        Vec3 off = new Vec3(this.random.nextGaussian(), 0.0, this.random.nextGaussian()).scale(reach * 0.25);
        double heave = Math.min(WRECK_HEAVE * power / Math.max(this.mass() / 1000.0, 1.0), BLAST_MAX_SPEED);
        this.shove(new Vec3(-off.x, 1.0, -off.z).normalize().scale(heave), pos.add(off));
        blastAll(level, pos, power, this);
    }

    /**
     * 機体が残骸になった瞬間にサーバーで呼ばれる。種類ごとに止めるべき物——エンジン、レーダー、翼下に吊って
     * いた物——のために。
     */
    protected void onWrecked() {
    }

    /**
     * 全損した瞬間に乗員を投げ出すか、落ちきるまで座らせたままにするか。
     *
     * <p>既定は投げ出す方。地上車両が撃破されるのは既に地面の上であり、そこには「落ちきる」という続きが
     * 無い。乗員を車体に括り付けたまま燃えている残骸の中で待たせる理由が存在しない。
     *
     * <p>航空機だけが逆を返す。高度8000で被弾したパイロットが次の瞬間に空中へ現れるのは、撃墜という出来事
     * の中で唯一起きなかったことだ。落ちる機体には落ちる時間があり、その数秒がハンドルを引く時間になる
     * ——{@link EjectionSeat} が用意しているのはまさにその数秒であって、座席の無い機体ではそのまま機体と
     * 一緒に落ちていく。どちらも撃墜されたという事実の一部だ。
     *
     * <p>抱えている間に乗員が傷つくことは無い。{@link CrewSafety} は「乗っているか」しか見ておらず、機体が
     * 全損しているかどうかを条件にしていない——爆風も、地面も、その後の落下も、降りるまでは機体の問題で
     * ある。
     */
    protected boolean holdsCrewToTheGround() {
        return false;
    }

    /**
     * 乗員を抱えた残骸が、もう落ちていないか。{@link #holdsCrewToTheGround} を返す機体だけが問われる。
     *
     * <p>既定は即座に true。抱えないと言った機体がここへ来ることは無いので、答えは何であれ使われない。
     */
    protected boolean wreckHasComeToRest() {
        return true;
    }

    // ------------------------------------------------------------------
    // 残骸の片付け
    // ------------------------------------------------------------------

    /**
     * 機体ファイルが言う残骸の価値（鉄インゴット）。書かれていなければ0。訊く側が呼ぶべきなのは
     * {@link #getSalvage()} の方。
     */
    protected abstract int declaredSalvage();

    /**
     * この機体の残骸に残っている金属の量（鉄インゴット）。
     *
     * <p>ファイルが意見を持っていればそれを使い、無ければ耐久値から求める。全機体が既に持っている値の中で
     * 「どれだけの量があるか」に最も近いのが頑丈さなので、誰も2つ目の数値を書かなくても戦車は機体より重く
     * なる。
     */
    public int getSalvage() {
        int declared = this.declaredSalvage();

        return declared > 0 ? declared : Math.max(1, Math.round(this.getMaxHealth() / HEALTH_PER_INGOT));
    }

    /**
     * レンチで残骸を片付け、金属を地面に残す。
     *
     * <p>破壊された機体に対してまだできる唯一のこと。残骸を即座に消さず立たせておく価値がある理由でもある。
     * 使える機体を畳む道具と同じ工具にしてあるのは意図的だ。機体をばらすのは、飛べる物が残っているかどうかに
     * 関わらずレンチの仕事だから。
     *
     * <p>戻ってくるのはスクラップであって機体ではない。機体を取り戻したい者は、失わないようにするしかない。
     */
    public InteractionResult salvage() {
        if (!this.isWrecked()) {
            return InteractionResult.PASS;
        }

        if (this.level().isClientSide) {
            return InteractionResult.SUCCESS;
        }

        // バニラの destroy() が従うのと同じゲームルール。エンティティのドロップを切ったワールドが、これ
        // から黙って金属を得ることのないように。
        if (this.level().getGameRules().getBoolean(GameRules.RULE_DOENTITYDROPS)) {
            int stack = Math.max(Items.IRON_INGOT.getDefaultMaxStackSize(), 1);

            for (int left = this.getSalvage(); left > 0; left -= stack) {
                this.spawnAtLocation(new ItemStack(Items.IRON_INGOT, Math.min(left, stack)));
            }
        }

        this.discard();

        return InteractionResult.CONSUME;
    }

    // ------------------------------------------------------------------
    // 座席
    // ------------------------------------------------------------------

    /**
     * 乗員位置。機体自身の軸（x 右、y 上、z 前）でブロック単位。最初の1つが操縦する席。
     */
    protected abstract List<VehicleChassis.Seat> seats();

    /** 自前の目を持たない乗員のカメラ位置と、追従視点の吊り方。 */
    protected abstract VehicleChassis.CameraMount cameraMount();

    /**
     * 座席が指定していない場合に一人称視点の目が取り付く先。
     *
     * <p>砲塔を持つ物では砲塔。戦車のハッチはそこにあるからだ。砲を横に向ければ視界も車体の側面へ回り込む。
     * 実際のキューポラと同じ。艦と機体には振れる物が無いので船体になる。
     */
    protected VehicleShape.Mount defaultEyeMount() {
        return VehicleShape.Mount.HULL;
    }

    public int getMaxPassengers() {
        return Math.max(this.seats().size(), 1);
    }

    /** その添字の座席。範囲外なら最後の座席。null にはならないので確認不要。 */
    private VehicleChassis.Seat seatAt(int index) {
        List<VehicleChassis.Seat> seats = this.seats();

        return seats.isEmpty()
                ? VehicleChassis.Seat.at(Vec3.ZERO)
                : seats.get(Mth.clamp(index, 0, seats.size() - 1));
    }

    /** エンティティ原点からの座席位置。機体の姿勢を適用する前の値。 */
    public Vec3 getSeatOffset(int index) {
        return this.seatAt(index).pos();
    }

    /**
     * その座席の乗員が世界を見る位置。機体自身の軸で。
     *
     * <p>座席が自前の目を持っていればそれ。無ければ機体唯一の {@code camera.cockpit}——座席が目を持てる
     * 以前は全座席がそれを使っていたので、手を加えていないファイルは今もそう動く。
     */
    public Vec3 getSeatEye(int index) {
        return this.seatAt(index).eyeOr(this.cameraMount().cockpit());
    }

    /** その目の取り付け先。座席自身の答え、無ければ機体の答え。 */
    public VehicleShape.Mount getSeatEyeMount(int index) {
        return this.seatAt(index).mountOr(this.defaultEyeMount());
    }

    /**
     * 搭乗者が世界を見る位置を世界座標で。自分の座席の目を、その目が取り付いている機体の部位が運んだ結果。
     */
    public Vec3 eyeOf(Entity rider, float partialTick) {
        int seat = this.getSeatIndex(rider);

        return this.eyeToWorld(seat, this.getSeatEyeMount(seat), this.getSeatEye(seat), partialTick);
    }

    /**
     * 世界座標での一人称視点の目。振れる物に取り付いた目以外にこれを {@link #toWorld} 以上の物にする要素は
     * 無いので、そういう物を持つ機械だけがこれを上書きする。
     *
     * <p>席番号を渡すのは、何が目を運ぶかが席によって変わりうるからだ。戦車の砲塔は1つなので取り付け先の
     * 種別だけで足りるが、機体の砲座は席ごとに別の物であり、どの砲が運ぶかはその席が受け持つ砲座で決まる。
     */
    protected Vec3 eyeToWorld(int seat, VehicleShape.Mount mount, Vec3 eye, float partialTick) {
        return this.toWorld(eye, partialTick);
    }

    /**
     * 搭乗者がどの座席にいるか。
     *
     * <p>{@link #DATA_SEATS} による割り当て席であって、搭乗者リストの中の位置ではない。以前は同じ物だったが、
     * 今は乗員が降りずに席を移れるので、リスト順はもう誰がどこに座っているかを語らない。割り当てがまだ追い
     * 付いていない搭乗者——サーバーが席を配る前の tick に乗っている者——はリスト順へフォールバックする。
     * どのみち最初の1人が座ったであろう席がそこだ。
     */
    public int getSeatIndex(Entity passenger) {
        UUID id = passenger.getUUID();
        UUID[] seated = this.seatOccupants();

        for (int i = 0; i < seated.length; i++) {
            if (id.equals(seated[i])) {
                return i;
            }
        }

        // 割り当てが届く前の1tick分のフォールバック。搭乗者リストの中の位置だが、積み荷は数えない
        // ——先に戦車を積んでいると、最初に乗り込んだ乗員が座席0ではなく座席1から始まってしまう。
        int index = 0;

        for (Entity aboard : this.getPassengers()) {
            if (aboard == passenger) {
                return index;
            }

            if (!(aboard instanceof VehicleEntityBase)) {
                index++;
            }
        }

        return 0;
    }

    /**
     * 残骸には誰も乗り込まない。座席は残っておらず、そこでできることも無い。
     *
     * <p>貨物は席を数えない。積める物は乗員ではないし、C-130 の座席8つのうち1つを戦車が占めるのは、
     * 数え方として単に間違っている。入れるかどうかは {@link #canHold} が別に答える。
     */
    @Override
    protected boolean canAddPassenger(Entity passenger) {
        if (this.isWrecked()) {
            return false;
        }

        return passenger instanceof VehicleEntityBase cargo
                ? this.canHold(cargo)
                : this.crewAboard() < this.getMaxPassengers();
    }

    /**
     * 今乗っている乗員の数。積み荷は数えない。
     *
     * <p>{@code getPassengers().size()} をそのまま定員と比べてはいけない。貨物室の車両も搭乗者なので、
     * 戦車を1台積んだ C-130 は座席が8つあるのに7人しか乗れなくなる。
     */
    public int crewAboard() {
        int crew = 0;

        for (Entity aboard : this.getPassengers()) {
            if (!(aboard instanceof VehicleEntityBase)) {
                crew++;
            }
        }

        return crew;
    }

    /**
     * この機体が、その車両を貨物として積めるか。貨物室を持つ機体だけが真を返す。
     *
     * <p>既定は偽。積める場所を持つのは輸送機だけで、戦闘機の胴体にも戦車の車内にも戦車の入る空間は無い。
     */
    protected boolean canHold(VehicleEntityBase cargo) {
        return false;
    }

    /** これが何かの貨物室に積まれているか。乗っている相手が機体なら、席ではなく貨物室にいる。 */
    public boolean isCargo() {
        return this.getVehicle() instanceof VehicleEntityBase;
    }

    /**
     * その物が、この機体の貨物室の中にいるか。
     *
     * <p>搭乗（{@link #isCargo}）とは別の問い。積まれた車両は搭乗者だが、機内を歩いている人は搭乗者では
     * ない——歩けなくなってしまう。この問いが答えるのは「機体と一緒に動く場所にいるか」であり、
     * {@code Hitboxes} が2つのことに使う。<b>中にいる物は運ぶ</b>（足元が床に触れているかを問わない。
     * 上昇する機体の床は毎tick足元から離れ、床は人を押し上げないので、接触を条件にすると機内の人は
     * 置き去りになる）。そして<b>中にいる物は轢かない</b>（機内に立つ人の体は当然その機体の箱の中に
     * あるので、数えれば輸送機は飛行中ずっと自分の乗客を轢き続ける）。
     *
     * <p>既定は偽。貨物室を持たない機体の「中」は、単に機体の一部だ。
     */
    public boolean holdsInside(Entity rider) {
        return false;
    }

    /** 貨物として運ばれている間の、運んでいる側の軸で見た自分の位置。 */
    public Vec3 getHoldOffset() {
        Vector3f held = this.entityData.get(DATA_HOLD);

        return new Vec3(held.x(), held.y(), held.z());
    }

    public void setHoldOffset(Vec3 offset) {
        this.entityData.set(DATA_HOLD,
                new Vector3f((float) offset.x, (float) offset.y, (float) offset.z));
    }

    /** 荷台の上の向き。運んでいる車両の車首から測った方位（度、右が正）。 */
    public float getHoldYaw() {
        return this.entityData.get(DATA_HOLD_YAW);
    }

    public void setHoldYaw(float yaw) {
        this.entityData.set(DATA_HOLD_YAW, yaw);
    }

    /**
     * 最初に乗り込んだ者ではなく、運転席——座席0、操縦装置のある席——にいる者。たいていは同じ乗員だが、誰か
     * が席を移った時点で別れる。操縦装置は席に従うので、座席0に着いた者が機体を得るし、そこを離れた者は誰か
     * が再び座るまで機体をサーバーへ返すことになる。
     */
    @Override
    public LivingEntity getControllingPassenger() {
        UUID[] seated = this.seatOccupants();

        if (seated.length > 0 && seated[0] != null) {
            for (Entity passenger : this.getPassengers()) {
                if (seated[0].equals(passenger.getUUID())) {
                    return passenger instanceof LivingEntity crew ? crew : super.getControllingPassenger();
                }
            }

            // その席が、もう乗っていない者を指している——サーバーがまだ片付けていない古い記述だ。片付く
            // までは誰も運転していない。
            return super.getControllingPassenger();
        }

        // 最初の割り当てが届く前は旧規則へフォールバックする。乗り込んだ機体が、次の tick ではなく乗り
        // 込んだ tick から運転できるように。
        return seated.length == 0 && this.getFirstPassenger() instanceof LivingEntity crew
                ? crew
                : super.getControllingPassenger();
    }

    // ------------------------------------------------------------------
    // 座席間の移動
    // ------------------------------------------------------------------

    /** {@link #seatOccupants} の裏のキャッシュ。同期文字列が変わった時だけ解析し直す。 */
    @Nullable
    private String seatLine;
    private UUID[] seatCache = new UUID[0];

    /**
     * 座席ごとの乗員を座席番号順に。空席は null。両側とも {@link #DATA_SEATS} から直接読み、キャッシュする。
     * 頻繁に呼ぶ側——描画される全座席と、運転者の確認全部——が既に見た文字列を解析し直さないように。
     */
    private UUID[] seatOccupants() {
        String line = this.entityData.get(DATA_SEATS);

        if (!line.equals(this.seatLine)) {
            this.seatLine = line;
            this.seatCache = parseSeats(line);
        }

        return this.seatCache;
    }

    private static UUID[] parseSeats(String line) {
        if (line.isEmpty()) {
            return new UUID[0];
        }

        String[] fields = line.split(",", -1);
        UUID[] seated = new UUID[fields.length];

        for (int i = 0; i < fields.length; i++) {
            if (!fields[i].isEmpty()) {
                try {
                    seated[i] = UUID.fromString(fields[i]);
                } catch (IllegalArgumentException ignored) {
                    // 壊れた項目は単に空席として扱う。ここにクラッシュに値する物は無い。
                }
            }
        }

        return seated;
    }

    /**
     * 現在の座席割りを、機体の定員分の枠として読み出し、リストがまだ名指ししている「もう乗っていない者」を
     * 落とす。サーバー側の作業用の写しで、呼び出し側が変更して {@link #writeSeats} で書き戻す。
     */
    private UUID[] currentSeating() {
        int max = this.getMaxPassengers();
        UUID[] seated = new UUID[max];
        UUID[] stored = this.seatOccupants();

        for (int i = 0; i < max && i < stored.length; i++) {
            seated[i] = stored[i];
        }

        // その後降りた者の ID を追い出し、その席が空席として読まれるようにする。
        for (int i = 0; i < max; i++) {
            if (seated[i] != null && !this.isAboard(seated[i])) {
                seated[i] = null;
            }
        }

        return seated;
    }

    private boolean isAboard(UUID id) {
        for (Entity passenger : this.getPassengers()) {
            if (id.equals(passenger.getUUID())) {
                return true;
            }
        }

        return false;
    }

    private void writeSeats(UUID[] seated) {
        StringBuilder line = new StringBuilder();

        for (int i = 0; i < seated.length; i++) {
            if (i > 0) {
                line.append(',');
            }

            if (seated[i] != null) {
                line.append(seated[i]);
            }
        }

        this.entityData.set(DATA_SEATS, line.toString());
    }

    /** 乗り込んできた者を最も若い空席に座らせる。最初の1人にとってそれは運転席。 */
    private void seatBoarding(Entity passenger) {
        UUID[] seated = this.currentSeating();
        UUID id = passenger.getUUID();

        // 既に着席済み——新規搭乗ではなく並べ替え——なら何もしなくてよい。
        for (UUID occupant : seated) {
            if (id.equals(occupant)) {
                return;
            }
        }

        for (int i = 0; i < seated.length; i++) {
            if (seated[i] == null) {
                seated[i] = id;
                this.writeSeats(seated);

                return;
            }
        }
    }

    /** 降りる者の席を空ける。次の者のために。 */
    private void seatLeaving(Entity passenger) {
        UUID[] seated = this.currentSeating();
        UUID id = passenger.getUUID();
        boolean changed = false;

        for (int i = 0; i < seated.length; i++) {
            if (id.equals(seated[i])) {
                seated[i] = null;
                changed = true;
            }
        }

        if (changed) {
            this.writeSeats(seated);
        }
    }

    /**
     * 搭乗者を次の空席へ移す。最後の席からは最初へ回る。乗員が降りずに配置を変える方法だ。1人だけ乗っている
     * なら運転席を含めて全席を1つずつ巡れるし、複数人なら誰かが空けるまで各自が自分の席に留まる。使用中の席
     * をその乗員の下から奪うことは決してない——空きが無い状態で押しても何も起きない。
     *
     * <p>サーバー側、座席切替キーから。実際に移動したかを返す。
     */
    public boolean switchToNextSeat(Entity passenger) {
        if (this.level().isClientSide || !this.hasPassenger(passenger)) {
            return false;
        }

        UUID[] seated = this.currentSeating();
        int max = seated.length;

        if (max < 2) {
            return false;
        }

        int from = this.getSeatIndex(passenger);

        for (int step = 1; step <= max; step++) {
            int to = (from + step) % max;

            if (seated[to] == null) {
                seated[from] = null;
                seated[to] = passenger.getUUID();
                this.writeSeats(seated);

                return true;
            }
        }

        return false;
    }

    @Override
    protected void addPassenger(Entity passenger) {
        super.addPassenger(passenger);

        // 貨物は席を取らない。取らせると、戦車1台を積んだ輸送機の乗員が1人減る。
        if (!this.level().isClientSide && !(passenger instanceof VehicleEntityBase)) {
            this.seatBoarding(passenger);
        }
    }

    @Override
    protected void removePassenger(Entity passenger) {
        super.removePassenger(passenger);

        if (!this.level().isClientSide && !(passenger instanceof VehicleEntityBase)) {
            this.seatLeaving(passenger);
        }
    }

    /**
     * ヨーとピッチだけからではなく機体自身の軸から組む。だから座席は翼と一緒にバンクし、車体と一緒に傾く。
     * オイラー角でオフセットを回すと、ロールした機体の中で乗員だけが直立し、モデルが描くコックピットから
     * 浮いてしまう。
     *
     * <p><b>搭乗者側の取り付け点も機体軸で引く。</b> Minecraft は乗員を {@code 座席点 − 搭乗者の取り付け点}
     * に置く（{@code Entity.positionRider}）が、その取り付け点——プレイヤーなら {@code (0, 0.6, 0)}——は
     * Y 軸周りにしか回らない（{@code EntityAttachments.transformPoint}）ので、<em>ワールドの真下</em>へ
     * 0.6 引かれる。水平飛行では機体の下とワールドの下が同じ向きなので誰も気付かないが、傾けた瞬間に
     * その 0.6 が機体軸から外れる: 60 度バンクで約 0.6、90 度で約 0.85 ブロック、乗員が低い翼の側へ
     * 滑り出す。旋回とロールの間だけ、乗員がキャノピーからはみ出して見えていたのはこれだ。
     *
     * <p>ここで足し戻して、姿勢を通した同じ長さを引く。差し引きは 0 なので水平では従来と1ミリも変わらず、
     * 傾いた機体でだけ、乗員が座面に対して同じ場所に留まる。<b>直すのは描画ではなく置く位置の方だ</b>
     * ——当たり判定も降車位置もここから出るので、モデルだけ座席へ戻すと見えている頭に弾が当たらなくなる。
     * 描画側（{@code client/PassengerTiltHandler}）はこの答えを再現する。
     *
     * <p>取り付け点は縦にしか伸びない。プレイヤーが {@code (0, 0.6, 0)}、既定は {@code (0, 0, 0)} で、
     * 貨物として積まれる機体は後者だから沈まない。だから姿勢を通すのに向きの取り違えは起きない。
     */
    @Override
    protected Vec3 getPassengerAttachmentPoint(Entity passenger, EntityDimensions dimensions, float scale) {
        // 貨物は席に着いていない。乗り入れて止まった所にいる。
        Vec3 offset = passenger instanceof VehicleEntityBase cargo
                ? cargo.getHoldOffset()
                : this.getSeatOffset(this.getSeatIndex(passenger)).add(0, this.riderLift(passenger), 0);

        Quaternionf attitude = this.getAttitude();
        Vec3 drop = passenger.getVehicleAttachmentPoint(this);

        // 原点が沈む機体（尾輪式・胴体着陸）は、乗員も模型と一緒に下げる。
        return this.bodyOrigin(1.0F).subtract(this.position())
                .add(Attitude.toWorld(attitude, offset)).add(drop).subtract(Attitude.toWorld(attitude, drop));
    }

    /**
     * 搭乗者を座席の点から機体の上方向へ持ち上げる量。座席の値（定義ファイル）とは別に、型ごとに一律で効く。
     *
     * <p>置く位置そのものを上げるので、当たり判定・降車位置・描かれるモデルが一緒に動く。描画側
     * （{@code client/PassengerTiltHandler}）も同じ値を足す。一人称視点は座席の {@code eye} か
     * {@code camera.cockpit} から解くので、これでは動かない。
     */
    public double riderLift(Entity passenger) {
        return 0;
    }

    /**
     * 機体自身の軸（x 右、y 上、z 前）で書かれたオフセットを、2つの tick の間の任意の瞬間の世界座標へ変換
     * する。座席・砲口・一人称視点の目に使うので、そのどれもが機体の動きに乗る。
     */
    public Vec3 toWorld(Vec3 offset, float partialTick) {
        return this.bodyOrigin(partialTick).add(Attitude.toWorld(this.getAttitude(partialTick), offset));
    }

    /**
     * 機体座標系の原点が、この瞬間ワールドのどこにあるか。
     *
     * <p>ふつうはエンティティの位置そのもの。姿勢は<em>この点の周り</em>に回るので、模型が回ってほしい点と
     * ここが食い違う機体だけが上書きする（{@link com.ashvehicles.entity.AircraftEntity#bodyOrigin} — 尾輪式
     * が主輪を軸に尻を下ろす）。**箱も座席もカメラも銃口も、描画までが1つの答えを共有していること**が要点で、
     * 分けて持つと描かれている機体と当たる場所がずれる。
     */
    protected Vec3 bodyOrigin(float partialTick) {
        return this.getPosition(partialTick);
    }

    // ------------------------------------------------------------------
    // 機体を構成する箱
    // ------------------------------------------------------------------

    /**
     * 箱を組む。コンストラクタからだけ呼ばれる。レベルはエンティティが追加された瞬間にそのパーツを記録し、
     * その時点でパーツを持たない物は「持たない物」として覚えられ、後から与えることはできないから。
     */
    protected final void buildParts() {
        List<VehicleShape.Box> shape = this.getShape().boxes();
        List<VehiclePart> extra = this.extraParts();
        this.parts = new VehiclePart[shape.size() + extra.size()];

        for (int i = 0; i < shape.size(); i++) {
            // ファイルの何番目の箱かを伝える。機体が毎tick正しい箱を正しい場所へ置けるように。以後その
            // パーツが判定される相手は、配置に使った Hitbox であって、運搬用の直立した箱では決してない。
            this.parts[i] = VehiclePart.airframe(this, shape.get(i).name(), i);
        }

        for (int i = 0; i < extra.size(); i++) {
            this.parts[shape.size() + i] = extra.get(i);
        }

        // エンティティカウンタが配った番号をそのまま使わず、機体自身の ID から番号を振る。どの箱がどれか
        // について両側が一致するように。setId 参照。
        this.setId(this.getId());
    }

    /**
     * ファイルに列挙されていない箱。機体のパイロンで、機体の一部ではなく機体上の「場所」だ。他の物は持た
     * ない。
     */
    protected List<VehiclePart> extraParts() {
        return List.of();
    }

    /**
     * 機体の箱に、機体自身の ID から派生した番号を振る。両側が同じ箱を同じ名前で呼べるように。
     *
     * <p>箱は ID を持つエンティティで、ID は各側が自分で持つカウンタから出る。サーバーが機体を作ると、その
     * 箱が次の数個の番号を取る。クライアントはその後で機体の ID を伝えられ、機体だけを黙って番号付け直す
     * ——箱は自分のカウンタが到達していた番号のまま残る。結果、両側は全ての箱について食い違う。
     *
     * <p>プレイヤーが箱をクリックするまで誰も気付かない。被弾はサーバーが自分の箱に対して決めるので境界を
     * 越えないが、クリックは「クライアントが当たった物を名指ししてサーバーに処理を頼む」行為だ。サーバーの
     * 知らない番号で名指しされたクリックは何にも届かず、搭乗は単に起きない。
     *
     * <p>各箱の ID を機体の ID から導けば、両側は構造的に一致する。バニラがエンダードラゴンに対して同じ理由
     * でやっていることでもある。
     */
    @Override
    public void setId(int id) {
        super.setId(id);

        // エンティティ自身のコンストラクタから1回、番号を振る箱がまだ無い時点で呼ばれる。
        if (this.parts == null) {
            return;
        }

        for (int i = 0; i < this.parts.length; i++) {
            this.parts[i].setId(id + i + 1);
        }
    }

    @Override
    public boolean isMultipartEntity() {
        return this.parts.length > 0;
    }

    @Override
    public VehiclePart[] getParts() {
        return this.parts;
    }

    /** 箱の中心の世界座標。それを運んでいる物が置いた場所。 */
    protected abstract Vec3 boxCentre(VehicleShape.Box box);

    /** 箱が世界で取っている回転。機体内での自分の角度も含む。 */
    protected abstract Quaternionf boxRotation(VehicleShape.Box box);

    /**
     * その物を今この機体が運ぶか。
     *
     * <p>問うのは「今その上に立っているか」ではなく<b>「乗ったまま離れていないか」</b>だ。足が触れていれば
     * 猶予は満タンに戻り、離れても{@link #ABOARD_GRACE}tick は運び続ける——ただし<b>機体の上から水平に
     * 外れたらその場で終わり</b>。跳ねても降下しても運ばれ、脇へ歩いて降りれば運ばれなくなる。
     *
     * <p>高さは見ない。甲板の上で跳んだ者も、機体が沈んで足元が離れた者も、まだその機体の上にいる。
     *
     * @param touching 今この tick、足がこの機体の箱に触れているか
     */
    final boolean carries(Entity rider, boolean touching) {
        if (touching) {
            this.aboard.put(rider, ABOARD_GRACE);

            return true;
        }

        Integer left = this.aboard.get(rider);

        if (left == null) {
            return false;
        }

        AABB bounds = this.placed;
        AABB box = rider.getBoundingBox();
        boolean over = bounds != null && bounds.minX < box.maxX && bounds.maxX > box.minX
                && bounds.minZ < box.maxZ && bounds.maxZ > box.minZ;

        // 足が離れた理由が「宙にいるから」である間だけ猶予は続く。跳んだ者、甲板が下から逃げた者は
        // まだ乗っている。<b>何か固い物の上に立った者は降りている</b>——動いている船から桟橋へ降りた人を
        // 0.4秒引きずらないための1行で、甲板の上に立っている限り上の touching が毎tick真になるので、
        // 本当に乗っている者がこの条件で落とされることはない。
        if (!over || rider.onGround() || left <= 1) {
            this.aboard.remove(rider);

            return false;
        }

        this.aboard.put(rider, left - 1);

        return true;
    }

    /**
     * その物が今この機体に乗っているか。数えるだけで、猶予は動かさない。
     *
     * <p>運搬が「自分を運んでいる相手を運び返す」のを防ぐために問われる。{@code Hitboxes.rides} 参照。
     */
    public final boolean isAboard(Entity rider) {
        return this.aboard.containsKey(rider);
    }

    /**
     * 前回の配置時点で、機体の全ての箱が収まっていた世界の領域。
     *
     * <p>全部を囲む箱1つ。1回の判定で「この機体を問い合わせる価値があるか」を決めるため。80個の箱で記述され
     * た空母の近くを動く物は、80個の何かに触れずに「近くにいない」と分かるべきで、その手段がこれ。
     *
     * <p>機体が一度も箱を配置していなければ null。
     */
    @Nullable
    public AABB placedBounds() {
        return this.placed;
    }

    /**
     * 機体の上に立っている物を、前回の箱配置以降に機体が進んだ距離と回った角度の分だけ一緒に運ぶ。
     *
     * <p>箱を配置した処理が、その直後に呼ぶ。箱が今の機体位置に来ていなければ誰かがその上に立っていることを
     * 見つけられないし、この tick の移動を終えていなければ運ぶべき距離が存在しない。
     *
     * <p>別の場所へそのまま置かれた機体——生成、読み込み、テレポート——はその tick に誰も運ばない。その距離は
     * 機体が進んだ距離ではないから。
     */
    protected final void carryStanders() {
        Vec3 now = this.position();
        float heading = Attitude.heading(this.attitude);
        Vec3 before = this.carriedFrom;
        float pointed = this.carriedHeading;

        this.carriedFrom = now;
        this.carriedHeading = heading;

        if (before == null) {
            return;
        }

        Vec3 shift = now.subtract(before);
        float turn = Mth.wrapDegrees(heading - pointed);

        // 轢く方は上限に掛けない。CARRY_LIMIT は「運ぶ」ための物で、1tickにそれ以上進んだ機体は
        // テレポートしたと見なして誰も連れて行かない。だが轢くのは速い機体こそが轢くのであって、
        // 速すぎるから無害になる道理は無い。
        boolean runOver = !this.level().isClientSide;
        boolean carry = shift.lengthSqr() <= CARRY_LIMIT * CARRY_LIMIT
                && (shift.lengthSqr() > 1.0E-12 || Math.abs(turn) > 1.0E-4F || this.isLifting());

        if (runOver) {
            Hitboxes.runOver(this, shift);
        }

        if (carry) {
            Hitboxes.carryLater(this, before, shift, turn);
        }
    }

    /** 甲板の一部がこの tick に上下したか。空母のエレベーター。 */
    boolean isLifting() {
        return false;
    }

    /** {@code rider} の立つ床がこの tick に上がった量。 */
    double liftUnder(Entity rider) {
        return 0.0;
    }

    /** サーバー: この tick、{@code deck} に運ばれている。 */
    final void standOnDeck(VehicleEntityBase deck) {
        this.deckSeen = this.level().getGameTime();
        this.entityData.set(DATA_CARRIER, deck.getId());
        this.entityData.set(DATA_CARRIER_AT, Hitboxes.turned(this.position().subtract(deck.position()),
                -Attitude.heading(deck.attitude)).toVector3f());
    }

    /**
     * レベルの tick の終わりに呼ばれる。サーバーは運ばれなくなった物の印を消す。クライアントは自分が
     * 動かしていない機体を、届いた座標ではなく<em>手元の</em>甲板の上に置き直す。届く座標は遅れて来るので、
     * 艦を操縦している画面では駐機した機体が後ろへ取り残される（Sable の「船から見た座標」と同じ考え）。
     */
    final void followDeck() {
        int id = this.entityData.get(DATA_CARRIER);

        if (id < 0) {
            return;
        }

        if (!this.level().isClientSide) {
            // 運転クライアントの報告が来ない tick は艦が動かず運搬も無い。その都度消すと駐機がガクつく。
            if (this.level().getGameTime() - this.deckSeen > 5) {
                this.entityData.set(DATA_CARRIER, -1);
            }
        } else if (!this.isControlledByLocalInstance() && !this.isPassenger()
                && this.level().getEntity(id) instanceof VehicleEntityBase deck) {
            Vector3f local = this.entityData.get(DATA_CARRIER_AT);
            this.setPos(deck.position().add(Hitboxes.turned(new Vec3(local.x, local.y, local.z),
                    Attitude.heading(deck.attitude))));
        }
    }

    /**
     * 轢かれた者に届く打撃の出所。
     *
     * <p>与えたのは機体で、そうさせたのは操縦していた者。無人で転がっている機体には後者がいないので、
     * 出所は機体だけになる——それでも打撃は届く。
     */
    DamageSource runOverSource() {
        return new DamageSource(
                this.level().registryAccess().registryOrThrow(Registries.DAMAGE_TYPE)
                        .getHolderOrThrow(RUN_OVER),
                this, this.getAviator());
    }

    /**
     * それを箱の配置の最後に1回だけ計算する。配置した処理が呼ぶ。全ての箱が正しい場所にあると分かっている
     * 唯一の瞬間がそこだから。
     */
    protected final void notePlacement() {
        AABB union = null;

        for (VehiclePart part : this.parts) {
            Hitbox box = part.hitbox();

            if (box != null) {
                union = union == null ? box.reach() : union.minmax(box.reach());
            }
        }

        this.placed = union;
        this.placement++;
    }

    /**
     * 機体の箱1つを、世界で実際に寝ている姿で。機体が運んだ位置に、ファイルが与える大きさで、寝ている角度
     * のまま。
     *
     * <p>直立した箱ではないし、直立した箱から組んでもいない。{@link Hitbox} 参照。あれがこの MOD 自前の形状
     * であり、この機体に関する物が判定される唯一の相手。
     */
    protected Hitbox hitbox(VehicleShape.Box box) {
        return new Hitbox(this.boxCentre(box), box.size(), this.boxRotation(box));
    }

    /**
     * 機体の本当の形状が今いる場所に収まる余地があるか。余裕を差し引いて判定する。
     *
     * <p>設置時に使う。箱は世界に対して止まるので、主翼や履帯が斜面に埋まった状態で置かれた機体はそこで
     * 嵌まって動けなくなる。中央だけでなく形状全体が空いている必要がある。
     *
     * @param margin 各箱が世界とどれだけ重なっても「空いている」と数えるか。翼端が斜面へごくわずかに食い
     *               込んでいるだけで設置不能にならないようにする値
     */
    public boolean hasRoomHere(double margin) {
        return this.hasRoomHere(margin, Hitboxes.UNDERSIDE_NONE);
    }

    /**
     * 同じ処理に、「これ以下のブロックは機体が埋まっている物ではなく床である」高さを与えた版。
     *
     * <p>地面に立っている、あるいは降下してくる機体に対して「世界が閉じてきたか」を問うため。車輪より下の
     * 物はその問いの答えにならない。{@code Hitboxes.clearOfBlocks} 参照。
     *
     * @param underside これ以下のブロックを床と見なす高さ。全部を数えるなら
     *                  {@link Hitboxes#UNDERSIDE_NONE}
     */
    /** 形状のどれかの箱がプレイヤーに重なるか。観戦者は数えない。 */
    public boolean coversPlayer() {
        List<VehicleShape.Box> shape = this.getShape().boxes();

        for (Player player : this.level().players()) {
            if (player.isSpectator()) {
                continue;
            }

            if (shape.isEmpty() && this.getBoundingBox().intersects(player.getBoundingBox())) {
                return true;
            }

            for (VehicleShape.Box box : shape) {
                if (this.hitbox(box).overlaps(player.getBoundingBox())) {
                    return true;
                }
            }
        }

        return false;
    }

    /** 軸ごとの差し渡し（{@link #shapeReach}）から箱の対角まで伸ばす係数。√3。 */
    private static final double ROOM_SPHERE = 1.7320508075688772;

    /** 砲塔に載って振れる箱・開いたハッチ・脚の沈み込みが差し渡しの外へ出る分の余裕（ブロック）。 */
    private static final double ROOM_SLACK = 4.0;

    public boolean hasRoomHere(double margin, double underside) {
        List<VehicleShape.Box> shape = this.getShape().boxes();

        if (shape.isEmpty()) {
            return WorldShape.noCollision(this.level(), this, this.getBoundingBox().deflate(margin));
        }

        // 飛んでいる機体はこれを毎tick問う（AircraftEntity.insideTerrain）。周りのチャンク区画が全部
        // 空気なら、どの箱も何にも入っていない——箱を組み直さずそこで終える。問う範囲は形が届きうる
        // 球で、砲塔や可動部が軸ごとの差し渡しの外へ振れる分と機体の沈み込みを余裕に足す。空気でない
        // 区画が1つでもあれば従来どおり箱ごとに判定するので、答えが変わることはない。
        double radius = this.shapeReach() * ROOM_SPHERE + ROOM_SLACK + Math.max(-margin, 0.0);

        if (Hitboxes.onlyAirAround(this.level(), this.position(), radius)) {
            return true;
        }

        for (VehicleShape.Box box : shape) {
            // 実際に寝ている姿の箱を、実際にあるブロックに対して判定する。斜面に置かれた機体を囲む直立
            // した箱は、機体が決して触れない斜面をかなり含んでしまう。
            if (!Hitboxes.clearOfBlocks(this, this.hitbox(box), margin, underside)) {
                return false;
            }
        }

        return true;
    }

    /**
     * レンダラーが可視判定に使う箱。機体が衝突に使う箱とは意図的に別物。
     *
     * <p>素の当たり判定は意図的に小さく保ってある——胴体や車体だけを覆うので、はみ出した翼端や砲身が機体を
     * 設置不能にしたり戸口ごとに引っ掛かったりしない。衝突には正しい大きさだが、描画判定にはまるで正しくな
     * い。6m の箱が画面から外れたばかりの15m の機体はまだ十分に画面上にいるのに、消えてしまう。だからカリング
     * には実際に占めている形状を渡す。
     */
    @Override
    public AABB getBoundingBoxForCulling() {
        double reach = this.shapeReach();

        return reach > 0.0 ? this.getBoundingBox().inflate(reach) : this.getBoundingBox();
    }

    /**
     * 機体が中心からどれだけ届くか（ブロック）。
     *
     * <p>実際に構成されている形状の最長差し渡しの半分であって、素の直方体の半分ではない。15m の機体にとって
     * あれは間違った場所で測った小屋だ。これは「爆発の尺度ではなく機体の尺度で描かれる物」の大きさを決める。
     * 燃える機体に沿って炎をどこまで並べるか、破片がどこまで飛ぶか。
     *
     * <p>箱を1つも持たない機体は素の直方体へフォールバックする。大きさについて誰かが言ったのはそれだけだから。
     */
    public double reach() {
        double reach = this.shapeReach();

        return reach > 0.0 ? reach : Math.max(this.getBbWidth(), this.getBbHeight()) * 0.5;
    }

    /** 当たり判定の箱だけから求めた同じ値。箱を持たない機体では0。 */
    private double shapeReach() {
        List<VehicleShape.Box> boxes = this.getShape().boxes();
        double reach = this.shapeReach;

        // getShape が形を入れ替えた時に捨てる。描画のカリングが毎フレーム問うので、箱を毎回歩かない。
        if (reach >= 0.0) {
            return reach;
        }

        reach = 0.0;

        for (VehicleShape.Box box : boxes) {
            for (int axis = 0; axis < 3; axis++) {
                double corner = Math.abs(component(box.offset(), axis)) + component(box.size(), axis) / 2.0;
                reach = Math.max(reach, corner);
            }
        }

        this.shapeReach = reach;

        return reach;
    }

    protected static double component(Vec3 v, int axis) {
        return axis == 0 ? v.x : axis == 1 ? v.y : v.z;
    }

    /**
     * 機体は自分自身と衝突しない。自分の箱は他の全員にとって固体であり、それが箱の存在意義だが、機体にとって
     * それは単に「自分がいる場所」だ。これが無いと機体は毎tick自分の主翼を押しのけて進むことになり、決して
     * 速度が乗らない。
     */
    @Override
    public boolean canCollideWith(Entity other) {
        return !(other instanceof VehiclePart part && part.getParent() == this) && super.canCollideWith(other);
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    /**
     * 弾庫と一緒に消えるはずだった積荷を、1度だけ地面へ出す。
     *
     * <p>バニラの {@code destroy} が従うのと同じゲームルールの下で行う。エンティティのドロップを切った
     * ワールドが、これから機体の積荷を得ることのないように。
     */
    private void spillOldHold() {
        List<ItemStack> cargo = this.spilledHold;

        if (cargo == null) {
            return;
        }

        this.spilledHold = null;

        if (!this.level().getGameRules().getBoolean(GameRules.RULE_DOENTITYDROPS)) {
            return;
        }

        for (ItemStack stack : cargo) {
            this.spawnAtLocation(stack);
        }
    }

    /**
     * 弾庫を持っていたバージョンのセーブデータから積荷を拾い出す。書き戻すことは二度と無いので、次の tick
     * で地面へ出すためだけに読む。この鍵を持たない機械——このバージョン以降に保存された全部——では何もしない。
     */
    private void readOldHold(CompoundTag tag) {
        ListTag list = tag.getList("Hold", Tag.TAG_COMPOUND);

        if (list.isEmpty()) {
            return;
        }

        List<ItemStack> cargo = new ArrayList<>(list.size());

        for (int at = 0; at < list.size(); at++) {
            ItemStack.parse(this.registryAccess(), list.getCompound(at)).ifPresent(cargo::add);
        }

        this.spilledHold = cargo;
    }

    /**
     * 他に何を保持していようと全機体が書き出す唯一の物であり、ワールドを閉じられても生き延びねばならない
     * 唯一の物。野原に残された残骸は明日も残骸だ。
     *
     * <p>{@link Entity} のように抽象のままにせずここで実装してあるので、各機体の実装はまずこちらを呼ぶ必要
     * がある。
     */
    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        this.towing = tag.hasUUID("Towing") ? tag.getUUID("Towing") : null;
        this.setWrecked(tag.getBoolean("Wrecked"));
        this.burstPending = tag.getBoolean("BurstPending");
        this.wreckAge = tag.getInt("WreckAge");
        // 期限を持つ前に保存された残骸は5分のまま。
        this.wreckLifetime = tag.contains("WreckLifetime") ? tag.getInt("WreckLifetime") : WRECK_LIFETIME;
        this.readOldHold(tag);
        // 燃料システムが存在する前にワールドへ書き出された機械には読む値が無いので、空ではなく満タンで戻る。
        // 耐久と同じ判断だ。空で戻せば、更新した瞬間に世界中の機械が一斉に動かなくなる。
        this.setFuel(tag.contains("Fuel") ? tag.getFloat("Fuel") : this.fuelSetup().capacity());
        this.damageControl.load(tag);

        if (tag.contains("Hold")) {
            ListTag held = tag.getList("Hold", Tag.TAG_DOUBLE);

            if (held.size() == 3) {
                this.setHoldOffset(new Vec3(held.getDouble(0), held.getDouble(1), held.getDouble(2)));
            }
        }

        this.setHoldYaw(tag.getFloat("HoldYaw"));
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        if (this.towing != null) {
            tag.putUUID("Towing", this.towing);
        }
        tag.putBoolean("Wrecked", this.isWrecked());
        tag.putBoolean("BurstPending", this.burstPending);
        tag.putInt("WreckAge", this.wreckAge);
        tag.putInt("WreckLifetime", this.wreckLifetime);
        tag.putFloat("Fuel", this.getFuel());
        this.damageControl.save(tag);

        // 貨物室の中の居場所。搭乗そのものはバニラが保存するが、どこに置かれていたかは知らない。
        if (this.isCargo()) {
            Vec3 offset = this.getHoldOffset();
            ListTag held = new ListTag();
            held.add(DoubleTag.valueOf(offset.x));
            held.add(DoubleTag.valueOf(offset.y));
            held.add(DoubleTag.valueOf(offset.z));
            tag.put("Hold", held);
            tag.putFloat("HoldYaw", this.getHoldYaw());
        }
    }

    @Override
    protected Item getDropItem() {
        return BuiltInRegistries.ITEM.get(this.getVehicleId());
    }

    /**
     * 中ボタン（クリエイティブのピック）は、兵装も燃料も含めて今の状態をそのまま写したアイテムを返す。
     * 置けば {@link com.ashvehicles.item.VehicleItem} が同じ状態で起こす。
     */
    @Override
    public ItemStack getPickResult() {
        return this.packedItem();
    }

    /**
     * この機体を状態ごと畳んだアイテム。中身はバニラの ENTITY_DATA で、居場所・向き・速度・UUID・搭乗者は
     * 写さない。それは置いた先が決めることで、UUID を持ち越せば写しと元が同じ機体を名乗る。
     */
    public ItemStack packedItem() {
        ItemStack stack = new ItemStack(this.getDropItem());
        CompoundTag tag = new CompoundTag();
        this.saveWithoutId(tag);

        for (String key : new String[] {"Pos", "Motion", "Rotation", "UUID", "Passengers", "FallDistance",
                "OnGround", "Air", "Fire", "PortalCooldown", "Hold", "HoldYaw", "Attitude", "HeldChunks", "Towing"}) {
            tag.remove(key);
        }

        tag.putString("id", BuiltInRegistries.ENTITY_TYPE.getKey(this.getType()).toString());
        stack.set(DataComponents.ENTITY_DATA, CustomData.of(tag));
        return stack;
    }
}
