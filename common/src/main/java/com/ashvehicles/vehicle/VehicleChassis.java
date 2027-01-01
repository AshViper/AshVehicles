package com.ashvehicles.vehicle;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * 飛ぶ物でも走る物でも、全機体のファイルが持つ4つのブロック。ゲームから見た大きさ、描き方、カメラ位置、
 * そして音。
 *
 * <p>以前は同じレコードが2つの定義に1つずつ、計2回書かれており、既に食い違い始めていた——同じフィールドに
 * 2つの既定値があり、片方にだけ修正が入っていた。機体と戦車で本当に違うのは機体と戦車そのもの、つまり翼・
 * 駆動系・砲塔であって、そのどれもここには無い。
 *
 * <p>片方の種類にしか意味の無いフィールドは単に optional にし、もう片方は書かない。機体は脚の作動音を
 * 指定し戦車は指定しない。戦車は転輪を並べ機体は並べない。誰も無意味な行を書かされず、1フィールドのために
 * 自分専用のレコードを持たされることもない。
 */
public final class VehicleChassis {
    private VehicleChassis() {
    }

    /**
     * Minecraft がエンティティを登録する素の直方体。エンティティ型の登録時に固定される。起動時に MOD
     * 同梱のファイルから読むので、他と違いデータパックからは変えられない。
     *
     * <p>Minecraft はエンティティを「底面が正方形の直立した箱」としてしか記述できず、15m の機体や 7m の
     * 戦車にとってそれは小屋だ。だから意図的に小さくしてある。胴体と翼根、あるいは車体だけを覆い、残りは
     * はみ出させる。本当の形は隣の {@code boxes} で、弾が当たる相手も、上に立つ床も、地上車両なら進行を
     * 止める相手も、こちらではなくそちら。
     *
     * @param shape 機体が実際に構成される箱。同じブロック内の {@code boxes} から読む。幅・高さと違い、
     *              ファイル内の他の項目と同様 {@code /reload} のたびに読み直される
     * @param trackingRange 他プレイヤーへこの機体が送られる距離（チャンク）
     * @param ghostRange 機体が送られ続ける距離（ブロック）。追跡距離を越え、プレイヤーがロードしている
     *                   chunk の縁を越えても報告され続け、ゴーストとして描かれる。高高度の機体は真下の
     *                   地面よりずっと遠くから見えるから。0 で制限なし。地上の物には用途が無い
     */
    public record Hitbox(float width, float height, int trackingRange, int ghostRange, VehicleShape shape) {
        public static final Hitbox DEFAULT = new Hitbox(4.0F, 2.0F, 12, 0, VehicleShape.NONE);

        public static final Codec<Hitbox> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.FLOAT.fieldOf("width").forGetter(Hitbox::width),
                Codec.FLOAT.fieldOf("height").forGetter(Hitbox::height),
                Codec.INT.optionalFieldOf("tracking_range", 12).forGetter(Hitbox::trackingRange),
                Codec.INT.optionalFieldOf("ghost_range", 0).forGetter(Hitbox::ghostRange),
                VehicleShape.MAP_CODEC.forGetter(Hitbox::shape)
        ).apply(instance, Hitbox::new));

        /** ある距離で報告が止まる機体かどうか。 */
        public boolean hasGhostLimit() {
            return this.ghostRange > 0;
        }
    }

    /**
     * 機体の描き方。ジオメトリ・テクスチャ・アニメーションのファイルは名前で見つかるので、{@code su_25}
     * という機体は指定しなくても {@code geo/entity/su_25.geo.json} と
     * {@code textures/entity/su_25.png} から描かれる。
     *
     * @param scale モデルへ一様に掛けるスケール。Minecraft の縮尺で作られていないモデル向け
     * @param bones ジオメトリのどのボーンがどの役割を担うか。キーは機体種別ごとに定義された役割名。
     *              書かれなかった物は単に動かない
     * @param roadWheels 装軌車両の転輪と起動輪のボーン。走行距離から求めた速度で全部一緒に回る。役割名で
     *                   はなくリストなのは、戦車の転輪は台数分あって互いに区別が要らないから
     *                   （レオパルト2 なら18個で、これを読む側はどれがどれか気にしない）
     * @param steeredWheels 操舵で向きが変わるボーン。装輪車なら前1〜2軸、装軌車なら該当なし。ここに載る
     *                      車輪はたいてい {@link #roadWheels} にも載る。両者は同じ車輪への別の問い
     *                      （どれだけ転がったか／どちらを向いているか）で、駆動する前輪は両方に該当する
     * @param steerLock フルロック時の切れ角（度）。省略した場合は0で、いくら操舵しても真っ直ぐのまま
     * @param track 履帯全体を組み立てる元になる1リンク。ジオメトリ内に他のパーツと同様に履帯が描かれて
     *              いる車両では省略する
     * @param propellers 回すプロペラのボーン。役割名ではなくリストなのは、4発機のプロペラは4枚あって互いに
     *                   区別が要らないから——戦車の転輪と同じ理由だ。回転の中心は各ボーン自身のジオメトリの
     *                   中心で、支点がそこに無くても構わない。実際、プロペラを複製して作ったモデルでは4枚が
     *                   同じ支点を共有していることの方が多く、そのまま支点周りに回せば3枚が遠くの1点を公転
     *                   する。{@code VehicleGeoModel.spinZ} 参照。地上車両では捜索レーダーなど回り続ける部品を書く
     * @param slavedTurrets 主砲塔と同じ目標に指向される追加砲塔のボーン。同じ射撃指揮に従属した軍艦の
     *                      第2砲塔など。それぞれ自分のリング回りに主砲塔の照準へ旋回・俯仰するので、
     *                      揃って指向する。主砲塔自体は {@code turret}/{@code gun} ボーンでありここには
     *                      書かない。単砲の車両は空にする
     */
    public record Model(float scale, Map<String, String> bones, List<String> roadWheels,
            List<String> steeredWheels, float steerLock, Optional<Track> track, List<String> slavedTurrets,
            List<String> propellers, String propellerAxis, float nozzleRest,
            float bayTravel, float bayRest, int bayCycleTicks,
            float rampTravel, int rampCycleTicks) {
        public static final Model DEFAULT =
                new Model(1.0F, Map.of(), List.of(), List.of(), 0.0F, Optional.empty(), List.of(),
                        List.of(), "z", 0.0F, DEFAULT_BAY_TRAVEL, 0.0F, DEFAULT_BAY_CYCLE,
                        DEFAULT_RAMP_TRAVEL, DEFAULT_RAMP_CYCLE);

        public static final Codec<Model> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.FLOAT.optionalFieldOf("scale", 1.0F).forGetter(Model::scale),
                Codec.unboundedMap(Codec.STRING, Codec.STRING).optionalFieldOf("bones", Map.of())
                        .forGetter(Model::bones),
                Codec.STRING.listOf().optionalFieldOf("road_wheels", List.of()).forGetter(Model::roadWheels),
                Codec.STRING.listOf().optionalFieldOf("steered_wheels", List.of())
                        .forGetter(Model::steeredWheels),
                Codec.FLOAT.optionalFieldOf("steer_lock", 0.0F).forGetter(Model::steerLock),
                Track.CODEC.optionalFieldOf("track").forGetter(Model::track),
                Codec.STRING.listOf().optionalFieldOf("slaved_turrets", List.of())
                        .forGetter(Model::slavedTurrets),
                Codec.STRING.listOf().optionalFieldOf("propellers", List.of()).forGetter(Model::propellers),
                // プロペラの円板がボーンのどの軸周りに回るか。既定は Z——機首方向を向いた円板であり、
                // 固定翼機のプロペラは全部それだ。水平に寝た円板（ホバー姿勢で作られたティルトローターの
                // ナセル）は Y になる。模型の作られ方の話なので、模型ごとにここで言う。
                Codec.STRING.optionalFieldOf("propeller_axis", "z").forGetter(Model::propellerAxis),
                // 模型が既に振られているノズル角（度）。0で巡航姿勢——固定翼機のノズルは全部そう作られて
                // いる。ティルトローター機のナセルはホバー姿勢で寝かせて作られることがあり、そのままでは
                // 巡航中に立ってホバーで前を向く、まるごと逆の絵になる。90 と書けばそのぶん差し引かれる。
                //
                // 向きが逆に見えたら符号を反転する。振れる向きは模型の作り方次第で、ここがその1機分の答えだ。
                Codec.FLOAT.optionalFieldOf("nozzle_rest", 0.0F).forGetter(Model::nozzleRest),
                // 兵装倉の扉が開ききったときの角度（度）。左側の扉がこの角度、右側が同じだけ逆へ振れる。
                //
                // 符号は模型の作られ方で決まる。扉が機体の中へめり込むなら反転すること——振れる向きは
                // ボーンの親の連なり次第で、ここがその1機分の答えだ。既に開いた姿勢で作られている扉
                // （RAH-66 の兵装倉がそう）では、閉じる向きの角度を負で書くことになる。
                Codec.FLOAT.optionalFieldOf("bay_travel", DEFAULT_BAY_TRAVEL).forGetter(Model::bayTravel),
                // 模型が既に振られている扉の角度（度）。0で閉じた姿勢——爆弾倉の扉は普通そう作られている。
                // 開いた姿勢で作られている扉（RAH-66 の兵装倉がそうで、武装ごと外へ振り出した形になって
                // いる）では、その角度をここに書く。ノズルの nozzle_rest とまったく同じ仕組みで、同じ
                // 理由だ——模型がどの姿勢で作られているかは模型ごとの話であり、模型ごとにここで言う。
                //
                // 開いた姿勢で作られた扉では bay_travel と同じ値になる。0（閉）でちょうど作られた姿勢の
                // 逆へ振り、1（開）で作られた姿勢そのものに戻るからだ。
                Codec.FLOAT.optionalFieldOf("bay_rest", 0.0F).forGetter(Model::bayRest),
                // 扉が開ききる（あるいは閉じきる）までの時間。降着装置の cycle_ticks と同じ単位で、
                // 同じ役目を果たす。
                Codec.INT.optionalFieldOf("bay_cycle_ticks", DEFAULT_BAY_CYCLE).forGetter(Model::bayCycleTicks),
                // 後部ハッチが開ききったときの角度（度）。ランプ（{@code ramp}）がこの角度だけ振り下がり、
                // その上を塞ぐ扉（{@code ramp_door}）が同じだけ逆——つまり機内へ跳ね上がる。輸送機の後部は
                // 実物もそう動く。片方しか持たない模型では、持っている方だけが動く。
                //
                // 符号は模型の作られ方で決まる。倉の扉とまったく同じ話で、ランプが機内へめり込むなら反転
                // すること。ヒンジより後ろへ伸びる板は正の rotX で下がる。
                Codec.FLOAT.optionalFieldOf("ramp_travel", DEFAULT_RAMP_TRAVEL).forGetter(Model::rampTravel),
                // ランプが開ききる（あるいは閉じきる）までの時間。倉の扉より遅い既定にしてあるのは、
                // 実物がそうだからだ——爆弾倉の扉は1秒台で開き、貨物ランプは人が歩いて渡れる物として
                // 十数秒かけて降りる。
                Codec.INT.optionalFieldOf("ramp_cycle_ticks", DEFAULT_RAMP_CYCLE).forGetter(Model::rampCycleTicks)
        ).apply(instance, Model::new));

        /**
         * 兵装倉の扉を持つか。左右どちらかに1枚でも名指しされていればそう。
         *
         * <p>持たない機体では倉の開閉そのものが存在せず、キーを押しても何も起きない。翼下に吊る機体の
         * 大半がそれだ。
         */
        public boolean hasBay() {
            for (int pair = 1; pair <= BAY_PAIRS; pair++) {
                if (!this.bone(bayDoor(false, pair)).isEmpty() || !this.bone(bayDoor(true, pair)).isEmpty()) {
                    return true;
                }
            }

            return false;
        }

        /**
         * 後部ハッチを持つか。ランプか上扉のどちらか1枚でも名指しされていればそう。
         *
         * <p>持たない機体ではハッチの開閉そのものが存在せず、キーを押しても何も起きない。輸送機以外の
         * ほぼ全部がそれだ。
         */
        public boolean hasRamp() {
            return !this.bone(RAMP).isEmpty() || !this.bone(RAMP_DOOR).isEmpty();
        }

        /** この機体に操舵で向きが変わる車輪があるか。 */
        public boolean isSteered() {
            return this.steerLock > 0.0F && !this.steeredWheels.isEmpty();
        }

        /** その役割に指定されたボーン名。該当する部位が無ければ空文字。 */
        public String bone(String role) {
            return this.bones.getOrDefault(role, "");
        }
    }

    /** 兵装倉の扉が開ききる角度の既定値（度）。腹の下へ振り下ろす、ごく普通の扉。 */
    public static final float DEFAULT_BAY_TRAVEL = 95.0F;

    /** 扉が開ききるまでの既定の時間（tick）。1.5秒。実物の爆弾倉扉はおおむねその程度で開く。 */
    public static final int DEFAULT_BAY_CYCLE = 30;

    /**
     * 名指しできる扉の対の数。
     *
     * <p>3対まで。B-1 が3つの倉にそれぞれ左右1枚ずつ持っており、MOD 内でそれが最も多い。倉の数が増えれば
     * ここを増やすだけで、他はどこも触らずに済む。
     */
    public static final int BAY_PAIRS = 3;

    /**
     * 兵装倉の扉の役割名。1対目は添字なし——{@code bay_left} と {@code bay_right}——で、倉が1つしかない
     * 機体のファイルに数字が現れないようにしてある。2対目以降が {@code bay_left_2} のようになる。
     */
    public static String bayDoor(boolean right, int pair) {
        return (right ? "bay_right" : "bay_left") + (pair <= 1 ? "" : "_" + pair);
    }

    /**
     * 後部ハッチのランプ——踏んで渡る方の板——の役割名。ヒンジは前縁にあり、後縁が下がる。
     *
     * <p>倉の扉と違って左右の対にしていない。輸送機の後部は左右に割れる物ではなく、上下に開く物だからだ。
     */
    public static final String RAMP = "ramp";

    /**
     * ランプの上を塞ぐ扉の役割名。ランプと逆へ——機内の天井側へ——振れる。
     *
     * <p>C-130 や C-17 の後部が2枚に分かれているのがこれで、模型が1枚でしか作られていなければ書かなくて
     * よい。書かなければ動かないだけで、ランプは変わらず動く。
     */
    public static final String RAMP_DOOR = "ramp_door";

    /**
     * ノズルが完全に下を向いたときの角度（度）。
     *
     * <p>模型を振る側（{@code AircraftModel}）と当たり判定の箱を振る側（{@code AircraftEntity}）の
     * 両方が使うので、どちらにも属さないここに置いてある。飛行モデルの {@code vtol.max_angle} とは
     * 別物だ——あちらは推力が向く角度、こちらは絵と箱が向く角度で、機体ファイルごとに違ってよい前者と
     * 違ってこちらは模型の作り方の話になる。
     */
    public static final float NOZZLE_TRAVEL = 90.0F;

    /** 後部ハッチが開ききる角度の既定値（度）。ランプが水平よりわずかに下、地面へ向く角度。 */
    public static final float DEFAULT_RAMP_TRAVEL = 65.0F;

    /** ハッチが開ききるまでの既定の時間（tick）。5秒。実物の貨物ランプはおおむねその程度で降りる。 */
    public static final int DEFAULT_RAMP_CYCLE = 100;

    /**
     * 1つのリンクから描画時に組み立てる履帯。
     *
     * <p>代案は多くの戦車モデルがやっていること。60本前後のボーンをリンク1つにつき1本、手作業で車輪の
     * 周りに並べ、作者が曲げられるよう親子付けする方式だ。それは車両1台につき半日の作業で、車輪が動いた
     * 瞬間に破綻し、そもそもアニメーションできない——リンクは置かれた場所にあるだけなので、履帯は回らない
     * か、60本全部にキーフレームを打つかの二択になる。
     *
     * <p>そこで、1リンクを何度も描く。リンクの配置は転輪自体から求める（ファイルは既に転輪を列挙している）。
     * 各転輪は自分のジオメトリが与える大きさで扱われ、履帯はその全部に張った帯になる。実物の履帯が起動輪・
     * 誘導輪・転輪に張られた帯であるのと同じ。モデル上で車輪を動かしても大きくしても、ここは1行も変えずに
     * 履帯が追従する。
     *
     * <p>左右とも同じリンクから作る。車輪は車体のどちら側にあるかで2群に分かれ、各群が自分の車輪の張り出し
     * 位置に自分の帯を得るので、車両に必要なリンクボーンは片側ごとではなく1本。
     *
     * @param link 1リンク分を持つボーン。履帯のリンク数だけ描かれる。子付けされた物も一緒に来るので、
     *             センターガイドやパッドの付いたリンクもここでは1ボーン
     * @param wheels 帯を張る対象のボーン。空なら転輪を使う。履帯が転輪でない非回転物（上部支持輪、履帯
     *               スキッド）に触れる場合や、ある車輪が帯を形作らず内側にある場合に指定する価値がある
     * @param pitch リンク間の距離（ブロック）。0 ならリンク自身のジオメトリから取る。ジオメトリから取った
     *              場合はリンクの長さそのものになり、隙間の無い履帯になる
     * @param spacing ピッチの倍率。隣と重ねたい、あるいは離したいリンク用。1未満なら重なって密になる
     * @param outset 帯が車輪のリムからどれだけ外側に出るか（ブロック）。空ならリンク自身の厚みの半分——
     *               リンクの内面が車輪に接する、本来あるべき位置になる
     * @param maxLinks 片側に描くリンク数の上限。ピッチがほぼ0になって1万個要求されるのを防ぐ保険であり、
     *                 調整用の数値ではない
     * @param axles 帯だけが見る車軸のずらし。車輪のボーン名ごとに書く。描かれる車輪は動かない。模型の車輪の
     *              中心が帯の通るべき位置と合わない車両で、帯の側を直すためのもの
     */
    public record Track(String link, List<String> wheels, float pitch, float spacing,
            Optional<Float> outset, int maxLinks, Map<String, Axle> axles) {
        public static final Codec<Track> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.STRING.fieldOf("link").forGetter(Track::link),
                Codec.STRING.listOf().optionalFieldOf("wheels", List.of()).forGetter(Track::wheels),
                Codec.FLOAT.optionalFieldOf("pitch", 0.0F).forGetter(Track::pitch),
                Codec.FLOAT.optionalFieldOf("spacing", 1.0F).forGetter(Track::spacing),
                Codec.FLOAT.optionalFieldOf("outset").forGetter(Track::outset),
                Codec.INT.optionalFieldOf("max_links", 256).forGetter(Track::maxLinks),
                Codec.unboundedMap(Codec.STRING, Axle.CODEC).optionalFieldOf("axles", Map.of())
                        .forGetter(Track::axles)
        ).apply(instance, Track::new));

        /** 帯を張る対象のボーン。ここに書かれた物、無ければ転輪。 */
        public List<String> wheelsOr(List<String> roadWheels) {
            return this.wheels.isEmpty() ? roadWheels : this.wheels;
        }

        /** 帯が見る車輪の直し。模型のブロック単位（縮尺前）で、up が上、forward が車首側、radius は半径への増減。 */
        public record Axle(float up, float forward, float radius) {
            public static final Axle NONE = new Axle(0.0F, 0.0F, 0.0F);

            public static final Codec<Axle> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.FLOAT.optionalFieldOf("up", 0.0F).forGetter(Axle::up),
                    Codec.FLOAT.optionalFieldOf("forward", 0.0F).forGetter(Axle::forward),
                    Codec.FLOAT.optionalFieldOf("radius", 0.0F).forGetter(Axle::radius)
            ).apply(instance, Axle::new));
        }
    }

    /**
     * カメラの位置。
     *
     * @param pos 追従カメラ。機体軸ではなく<em>視界</em>軸で測る。x が画面右、y が真上、z が視線方向で
     *            負が後方。これにより機体がどちらを向いていても画面内で静止する。
     *            {@link com.ashvehicles.client.ChaseCamera} 参照
     * @param tilt 追従視点を下向きに傾ける角度（度）。機体をたまたま通る水平線に沿ってではなく、上から
     *             見下ろすため。{@code pos.y} とは別物で、あちらは画面内で機体を下げるだけで他の写り方を
     *             変えない。こちらは視界全体を回し、それに伴い {@code pos} を測る軸も回るので、傾けると
     *             カメラが上がる。戦車には数度欲しい——戦う相手のいる地面は空より画面を占める価値がある。
     *             機体には不要で、あちらは空にこそ全てがある
     * @param cockpit 一人称視点の目の位置。機体軸で x が右、y が上、z が前。機体に固定されているので、
     *                視界は翼と一緒にロールし、車体と一緒に斜面へ傾く。砲塔付きの機体では砲塔上の点で、
     *                砲塔正面時の座標で書き、リング回りに一緒に振られる
     *                <p>自前の目を持たない座席はこの目を使う。座席が目を持てるようになる以前は、全機体の
     *                ファイルがこれだけを書いていた——{@link Seat} 参照
     */
    public record CameraMount(Vec3 pos, float tilt, Vec3 cockpit, Optional<List<Display>> displays,
            boolean genericCockpit) {
        public static final CameraMount DEFAULT =
                new CameraMount(new Vec3(0.0, 2.5, -24.0), 0.0F, new Vec3(0.0, 2.5, 3.4), Optional.empty(), true);

        public static final Codec<CameraMount> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Vec3.CODEC.fieldOf("pos").forGetter(CameraMount::pos),
                Codec.FLOAT.optionalFieldOf("tilt", 0.0F).forGetter(CameraMount::tilt),
                Vec3.CODEC.fieldOf("cockpit").forGetter(CameraMount::cockpit),
                Display.CODEC.listOf().optionalFieldOf("displays").forGetter(CameraMount::displays),
                // displays を書かない機体に共通の操縦席を出すか。爆撃機やレシプロ機は false にしている。
                Codec.BOOL.optionalFieldOf("generic_cockpit", true).forGetter(CameraMount::genericCockpit)
        ).apply(instance, CameraMount::new));

        // 照準ポッド用の3つ目のカメラは意図的に置いていない。あの映像が撮られるのは機体上の場所では
        // なくポッド上の場所であり、ポッドがどのステーションに吊られているかは機体ファイルではなく機体を
        // 武装させた者が決めるから。EquipmentDefinition.lensAt 参照。
    }

    /**
     * 計器盤の多機能表示器（MFD）1枚。{@link com.ashvehicles.client.CockpitDisplays} が一人称のときだけ
     * その面へ生きた画面を描く。
     *
     * <p>{@code camera.displays} を書かない機体には画面を描かない。位置は模型の画面の面から取る。
     *
     * @param pos 画面の中心。機体軸（x 右、y 上、z 前）でブロック単位
     * @param width 横幅（ブロック）
     * @param height 縦幅（ブロック）
     * @param tilt 鉛直から奥へ寝かせる角度（度）。上端がパイロットから離れる向きが正
     * @param yaw 中心へ向ける振り角（度）。右が正。左の画面は少し右を向くので正
     * @param page 起動時に映す頁。{@code pfd}（姿勢と速度）・{@code nav}（方位と位置）・{@code radar}・
     *             {@code sms}（兵装）・{@code eng}（推力・燃料・機体の状態）。押しボタンで切り替わる
     * @param buttons 画面の縁の押しボタン（模型の小さな四角）の中心。機体軸でブロック単位。役割は位置から
     *                決まる——{@link com.ashvehicles.client.CockpitControls} 参照
     * @param seat この画面を見る座席の番号（0 が操縦席）。空なら席を問わず、目から手の届く距離にある席が
     *             見る。複座機の前席の画面を後席から 2 ブロック先に浮かべないため——
     *             {@link com.ashvehicles.client.GenericCockpit#displays} 参照
     */
    public record Display(Vec3 pos, float width, float height, float tilt, float yaw, String page,
            List<Vec3> buttons, Optional<Integer> seat) {
        public Display(Vec3 pos, float width, float height, float tilt, float yaw, String page,
                List<Vec3> buttons) {
            this(pos, width, height, tilt, yaw, page, buttons, Optional.empty());
        }

        public static final Codec<Display> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Vec3.CODEC.fieldOf("pos").forGetter(Display::pos),
                Codec.FLOAT.optionalFieldOf("width", 0.22F).forGetter(Display::width),
                Codec.FLOAT.optionalFieldOf("height", 0.22F).forGetter(Display::height),
                Codec.FLOAT.optionalFieldOf("tilt", 20.0F).forGetter(Display::tilt),
                Codec.FLOAT.optionalFieldOf("yaw", 0.0F).forGetter(Display::yaw),
                Codec.STRING.optionalFieldOf("page", "pfd").forGetter(Display::page),
                Vec3.CODEC.listOf().optionalFieldOf("buttons", List.of()).forGetter(Display::buttons),
                Codec.INT.optionalFieldOf("seat").forGetter(Display::seat)
        ).apply(instance, Display::new));
    }

    /**
     * 乗り込む場所と、そこにいる者が何を通して外を見るか。
     *
     * <p>以前、乗員位置は点でしかなく、対応する目は機体全体で1点だった。単座機には正しく、それ以外には
     * 間違っている。7人乗りの CV90 では下車兵の目が車長キューポラにあり、F-14 の後席は前席のキャノピー
     * から外を見て、駆逐艦は艦橋の8ブロック下に座らせた者に艦橋を見せていた。そこで目は座席の物とし、
     * 座席の隣に置いた。座席を動かしても増やしても両者が離れないように。
     *
     * <p>座席は今も裸の点として書けるし、そう書かれている大多数は従来通りの意味を保つ。目は
     * {@code camera.cockpit} にフォールバックし、視界も以前のまま。動かし続けるために書き直す必要は無く、
     * 機体は座席1つずつ改善していける。
     *
     * @param pos 乗員の位置。機体軸（x 右、y 上、z 前）でブロック単位。これは<em>足元</em>であって、
     *            そこから見る点ではない。最初の座席が操縦席
     * @param eye その乗員の目の位置。同じ軸で。空なら機体の {@code camera.cockpit}。座席からの高さでは
     *            なく絶対位置で与える。ハッチから身を乗り出した頭は、車体床にある足の真上には無いから
     * @param mount 目の取り付け先。空なら機体の既定（砲塔があれば砲塔、艦や機体なら船体）。座席ごとに
     *              書く価値があるのは、戦車の乗員が実際に違うから。車長の頭は砲塔上面から出ていて砲と
     *              一緒に回るが、操縦手の頭は前面装甲の中にあって回らない。これは<em>目</em>の話であって
     *              座席の話ではない。乗員の体をどこへ置くかは機体側の判断で、ここでは変えない
     */
    public record Seat(Vec3 pos, Optional<Vec3> eye, Optional<VehicleShape.Mount> mount) {
        /** 位置以外を何も言わない座席。ファイル内の裸の点はこれになる。 */
        public static Seat at(Vec3 pos) {
            return new Seat(pos, Optional.empty(), Optional.empty());
        }

        private static final Codec<Seat> SPELLED_OUT = RecordCodecBuilder.create(instance -> instance.group(
                Vec3.CODEC.fieldOf("pos").forGetter(Seat::pos),
                Vec3.CODEC.optionalFieldOf("eye").forGetter(Seat::eye),
                VehicleShape.Mount.CODEC.optionalFieldOf("mount").forGetter(Seat::mount)
        ).apply(instance, Seat::new));

        /**
         * どちらの形式も受ける。従来から書けた裸の点と、位置以上を言うブロック。書き出しは座席が実際に
         * 必要とする形式で行うので、新しいことを何も言わないファイルの全座席が波括弧に包まれたりしない。
         */
        public static final Codec<Seat> CODEC = Codec.either(Vec3.CODEC, SPELLED_OUT).xmap(
                either -> either.map(Seat::at, seat -> seat),
                seat -> seat.saysMoreThanWhere()
                        ? com.mojang.datafixers.util.Either.right(seat)
                        : com.mojang.datafixers.util.Either.left(seat.pos()));

        private boolean saysMoreThanWhere() {
            return this.eye.isPresent() || this.mount.isPresent();
        }

        /** この座席の目。持たなければ機体共通の目。 */
        public Vec3 eyeOr(Vec3 machineWide) {
            return this.eye.orElse(machineWide);
        }

        /** この座席の目の取り付け先。指定が無ければ機体の既定。 */
        public VehicleShape.Mount mountOr(VehicleShape.Mount machineWide) {
            return this.mount.orElse(machineWide);
        }
    }

    /**
     * エンジンの音。音声そのものは他の Minecraft の音と同様、リソースパックの {@code sounds.json} と
     * {@code .ogg} にある。ここが言うのはどれを使い、どう鳴らすかだけ。
     *
     * <p>音声は次の順で探す。ここに書かれた {@code engine} イベント、無ければ機体名から作った名前
     * （{@code su_25} なら {@code ashvehicles:engine.su_25}）、それも無ければ MOD の既定。だから専用の
     * 音声を持たない機体も何らかの音は出すし、専用の音を与えるにはファイルを置いて {@code sounds.json}
     * に書くだけでよく、ここは変更不要。
     *
     * <p>音声は一定の設定で回るエンジンの定常ループであること。負荷の高さは音量と再生速度で表現し、
     * 音声を切り替えることでは表現しない。
     *
     * @param engine 使う音イベント。空なら機体名から探す
     * @param gear 機体の脚が作動する音のイベント。空なら機体名から探す。これもループで、脚が動いている
     *             間だけ、音量も再生速度も一定で鳴らす。以下の数値はエンジン専用。地上の物は持たない
     * @param dive 急降下中に鳴らすサイレンのイベント。<b>ここが空の機体は急降下しても無音であり、それが
     *             既定である</b>——サイレンは空力で回る装置であって、翼が生む音ではない。書いた機体だけが
     *             それを積んでいる（Ju 87 の Jericho-Trompete）。ループで、音量と再生速度は降下角と対気
     *             速度から作られる。{@code client.sound.DiveSounds} 参照
     * @param turret 砲塔・砲架が動いている間に出す音のイベント。空なら車両名から探し、それも無ければ
     *               MOD の既定へ落ちる——ただし<b>既定は2つあり、どちらになるかは {@code hull.crewed} が
     *               決める</b>。電動／油圧の架台（{@code turret.default}）と、人が回すハンドル
     *               （{@code turret.crank}）は別の音であり、同じ機構ではないからだ。ループで、音量も
     *               再生速度も架台が今出している速さから作られる。{@code client.sound.TurretSounds} 参照
     * @param reload 主砲の装填音のイベント。空なら車両名（{@code reload.<vehicle>}）、主砲の兵装名
     *               （{@code weapon.<weapon>.reload}）の順に探し、どちらも無ければ MOD 同梱の
     *               {@code reload.default}。自動装填装置の車両はここで別の録音を指す。一発物で、発砲して
     *               装填が始まった tick に鳴る。
     *               {@code client.sound.ReloadSounds} 参照
     * @param volume 全開時、機体の真横での音量。1 が収録そのまま
     * @param idleVolume エンジンが回っている停止時の、上記に対する比率
     * @param pitchMin 停止時の再生速度
     * @param pitchMax 全開時の再生速度
     * @param range これより遠いと一切聞こえない距離（ブロック）。そこまで滑らかに減衰する。ジェットは
     *              見えるずっと前から聞こえるので数百ブロック欲しい。ディーゼルは開けた地形をよく通るが
     *              そこまでではない
     */
    public record Sound(Optional<ResourceLocation> engine, Optional<ResourceLocation> gear,
            Optional<ResourceLocation> dive, Optional<ResourceLocation> turret,
            Optional<ResourceLocation> reload,
            float volume, float idleVolume, float pitchMin, float pitchMax, float range) {
        public static final Sound DEFAULT =
                new Sound(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                        Optional.empty(), 1.0F, 0.35F, 0.7F, 1.25F, 512.0F);

        public static final Codec<Sound> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                ResourceLocation.CODEC.optionalFieldOf("engine").forGetter(Sound::engine),
                ResourceLocation.CODEC.optionalFieldOf("gear").forGetter(Sound::gear),
                ResourceLocation.CODEC.optionalFieldOf("dive").forGetter(Sound::dive),
                ResourceLocation.CODEC.optionalFieldOf("turret").forGetter(Sound::turret),
                ResourceLocation.CODEC.optionalFieldOf("reload").forGetter(Sound::reload),
                Codec.FLOAT.optionalFieldOf("volume", DEFAULT.volume()).forGetter(Sound::volume),
                Codec.FLOAT.optionalFieldOf("idle_volume", DEFAULT.idleVolume()).forGetter(Sound::idleVolume),
                Codec.FLOAT.optionalFieldOf("pitch_min", DEFAULT.pitchMin()).forGetter(Sound::pitchMin),
                Codec.FLOAT.optionalFieldOf("pitch_max", DEFAULT.pitchMax()).forGetter(Sound::pitchMax),
                Codec.FLOAT.optionalFieldOf("range", DEFAULT.range()).forGetter(Sound::range)
        ).apply(instance, Sound::new));
    }

    /**
     * 機体のレーダーと、警戒受信機の可聴距離。
     *
     * <p>レーダーは機体が照準に使う方向だけを見る。その周りの円錐を掃引するので、誰かを見つけるには居そう
     * な方向を向く必要があり、目標から向きを外せば失探する。それが「空の地図」ではなく「レーダー」を持つ
     * 意味になる。機体では円錐は機首回りなのでパイロットが機体を向け、砲塔付き車両では砲身回りなので乗員が
     * 旋回させる——同じ計器が、その機体が照準に使う物に従っているだけ。
     * {@link com.ashvehicles.sensor.Sensors} 参照。
     *
     * <p>警戒受信機は逆で、円錐を一切持たない。他人のレーダーをどの方向からでも聞く。それこそが存在理由
     * で、この装置が扱うのは「見えていなかった物」であり、それは背後にある。
     *
     * @param range レーダーの探知距離（ブロック）。<b>基準目標（反射断面積 1、通常の戦闘機）を1回の照射で
     *              半分の確率で見つける距離</b>。確率はレーダー方程式で距離の4乗に従って動き、半分の距離で
     *              95%、1.2倍で25%、1.5倍で5%（{@code sensor/RadarPhysics}）。0以下ならレーダー非搭載で、
     *              レーダーの無い乗員はスコープを持たず、シーカーの届く相手しかロックできない
     * @param arc 走査範囲の方位の半頂角（度）。機体が照準する方向からの角度。180 は回転式の捜索レーダー
     *            ——機体と一緒にではなく自分の架台で 360 度回る装置
     * @param sweepTicks 走査の結果をまとめて処理する間隔（tick）。この間にビームが掃いた帯だけを調べる
     * @param warningRange 警戒受信機の感度の上限（ブロック）。照射が聞こえるのは相手のレーダーの
     *                     {@code range} の 1.6 倍（片道なので往復のレーダーより遠い）とこの値の近い方
     * @param elevation 走査範囲の仰角の半頂角（度）。航空機では機首の仰角を中心に上下へ、回転式では
     *                  水平の少し下からこの角まで
     * @param frameTicks 走査範囲を1回掃き終える時間（tick）。機械式のアンテナは 40〜60、電子走査（AESA）は
     *                   20 前後、回転式は1回転の時間
     * @param doppler パルス・ドップラーか。真なら地面を背にした目標も速度で拾える（ただし真横へ飛ぶ目標は
     *                ノッチに落ちて消える）。偽の古いレーダーは見下ろしでほとんど何も見えない
     */
    public record Radar(float range, float arc, int sweepTicks, float warningRange, float elevation,
            int frameTicks, boolean doppler) {
        /**
         * レーダーの節を<em>書いた</em>機体が、書かなかった項目に受け取る値。
         *
         * <p>節ごと書かなかった機体が受け取る値ではない。そちらは {@link #NONE} だ——機体でも車両でも、
         * 黙っている機械はレーダーを積んでいない。ここに残っているのは「レーダーはあるが射程しか書いて
         * いない」ファイルのためで、そういう物に走査角や受信機の射程を書かせる理由は無い。
         */
        public static final Radar DEFAULT = new Radar(3000.0F, 55.0F, 10, 4000.0F, 25.0F, 40, true);
        /** レーダーも受信機も持たない機械。書いていない物は全部これになる。 */
        public static final Radar NONE = new Radar(0.0F, 0.0F, 10, 0.0F, 0.0F, 40, false);

        public static final Codec<Radar> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.FLOAT.optionalFieldOf("range", DEFAULT.range()).forGetter(Radar::range),
                Codec.FLOAT.optionalFieldOf("arc", DEFAULT.arc()).forGetter(Radar::arc),
                Codec.INT.optionalFieldOf("sweep_ticks", DEFAULT.sweepTicks()).forGetter(Radar::sweepTicks),
                Codec.FLOAT.optionalFieldOf("warning_range", DEFAULT.warningRange()).forGetter(Radar::warningRange),
                Codec.FLOAT.optionalFieldOf("elevation", DEFAULT.elevation()).forGetter(Radar::elevation),
                Codec.INT.optionalFieldOf("frame_ticks", DEFAULT.frameTicks()).forGetter(Radar::frameTicks),
                Codec.BOOL.optionalFieldOf("doppler", DEFAULT.doppler()).forGetter(Radar::doppler)
        ).apply(instance, Radar::new));

        /** そもそもレーダーを積んでいるか。 */
        public boolean fitted() {
            return this.range > 0.0F;
        }

        /** 自分の架台で 360 度回る捜索レーダーか。方位の扇を持たない。 */
        public boolean rotating() {
            return this.arc >= 180.0F;
        }

        /** 掃引する理由があるか（レーダー、受信機、またはその両方）。 */
        public boolean exists() {
            return this.fitted() || this.warningRange > 0.0F;
        }

        /** 探す価値のある最大距離。レーダーと受信機の遠い方。 */
        public double reach() {
            return Math.max(this.range, this.warningRange);
        }
    }

    /**
     * 燃料タンク。積める量と、エンジンがそれを消す速さ。
     *
     * <p>機体も戦車も艦も同じ物を持つのでここにある。中身は全部「エンジンが働くと減る1つの数」で、種類ごとに
     * 違うのはその数の大きさだけだ。
     *
     * <p><b>消費はエンジン負荷に従う。</b> 速度でも移動距離でもない。全開のジェットは駐機してアイドルしている
     * ジェットの何倍も燃料を吸うし、それは前へ進んでいるかどうかとは無関係だ——垂直に上っている機体はまさに
     * それを最も速く消費する。だから {@code VehicleEntityBase.getEngineNote()}——各機械が既に「エンジンが
     * どれだけ働いているか」として答えている値——を燃料計算にもそのまま使う。エンジン音を決めている物と
     * 燃費を決める物が同じであるべきなのは、実機でも同じだ。
     *
     * <p><b>アイドルは無料ではないが、放置は無料だ。</b> 誰も乗っておらずスロットルも入っていない機械は
     * エンジンが止まっていると見なし、何も消費しない。野原に置き去りにした戦車が、翌週には空タンクで
     * 動かせなくなっている——それは誰も望まない現実味であり、燃料切れを「補給を怠った結果」ではなく
     * 「時間が経った結果」にしてしまう。
     *
     * @param capacity 満タンの量。0以下なら燃料の概念そのものを持たない機械になり、無限に走る。書かない
     *                 ファイルには既定値が入るので、これは「燃料を切りたい」と明示するための逃げ道
     * @param burnRate ミリタリー全開1tickあたりの消費量。既定値は容量1000に対する物で、全開でおよそ10分
     * @param idleFraction スロットルを絞りきったエンジンが、全開の何割を消費するか。0では「アイドル中は
     *                     完全に無料」になり、着陸してから給油するまでの猶予が無限になる
     * @param afterburnerRate 全再燃焼時の消費倍率。バーナーの対価のうち、熱と音に続く3つ目。戦闘機で3前後が
     *                        妥当で、それが「点けっぱなしで飛ぶ」を戦術ではなく失敗にする
     * @param refuelRate 燃料アイテム1個が入れる量
     */
    public record Fuel(float capacity, float burnRate, float idleFraction, float afterburnerRate,
            float refuelRate) {
        /** 燃料を書いていない機体向け。全開でおよそ10分、アイドルなら1時間以上。 */
        public static final Fuel DEFAULT = new Fuel(1000.0F, 0.083F, 0.12F, 3.0F, 250.0F);

        /**
         * 燃料を書いていない地上車両向け。全開でおよそ40分、アイドルならその何倍も走る。
         *
         * <p>機体の既定値より寛容にしてある。戦車は前線へ自走してから戦い、そして帰る。給油の間隔が飛行と
         * 同じでは、燃料は兵站ではなく雑務になる。再燃焼は持たないので、その倍率は1のままだ。
         *
         * <p>地上車両側ではなくここに置いてある。あちらに置くと、そちらのファイル先頭の {@code CODEC} が
         * 初期化される時点——同じクラスの、この定数より前の行——で {@code Powertrain.CODEC} が読みに来て
         * null を掴み、既定値 null の {@code optionalFieldOf} がワールド生成時に NPE で落ちる。別クラスの
         * 定数なら、最初に触れられた時点で必ず初期化済みになる。
         */
        public static final Fuel GROUND = new Fuel(1000.0F, 0.021F, 0.10F, 1.0F, 250.0F);

        /** 燃料を持たない機械。何も消費せず、給油もできない。 */
        public static final Fuel NONE = new Fuel(0.0F, 0.0F, 0.0F, 1.0F, 0.0F);

        public static final Codec<Fuel> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.FLOAT.optionalFieldOf("capacity", DEFAULT.capacity()).forGetter(Fuel::capacity),
                Codec.FLOAT.optionalFieldOf("burn_rate", DEFAULT.burnRate()).forGetter(Fuel::burnRate),
                Codec.FLOAT.optionalFieldOf("idle_fraction", DEFAULT.idleFraction())
                        .forGetter(Fuel::idleFraction),
                Codec.FLOAT.optionalFieldOf("afterburner_rate", DEFAULT.afterburnerRate())
                        .forGetter(Fuel::afterburnerRate),
                Codec.FLOAT.optionalFieldOf("refuel_rate", DEFAULT.refuelRate()).forGetter(Fuel::refuelRate)
        ).apply(instance, Fuel::new));

        /** そもそも燃料を積む機械か。容量を持たない物は、何も消費せず止まりもしない。 */
        public boolean fitted() {
            return this.capacity > 0.0F;
        }

        /**
         * この負荷で1tickに消える量。
         *
         * @param load エンジンがどれだけ働いているか（0〜1）。{@code getEngineNote()} の値
         * @param reheat 再燃焼の割合（0〜1）。持たないエンジンでは0
         */
        public float burn(float load, float reheat) {
            float idle = Mth.clamp(this.idleFraction, 0.0F, 1.0F);
            float working = idle + (1.0F - idle) * Mth.clamp(load, 0.0F, 1.0F);
            float burner = 1.0F + Mth.clamp(reheat, 0.0F, 1.0F) * (Math.max(this.afterburnerRate, 1.0F) - 1.0F);

            return Math.max(this.burnRate, 0.0F) * working * burner * BURN_SCALE;
        }

        /**
         * 全機械の消費に一律で掛ける倍率。定義ファイルの burn_rate を1つずつ書き換えずに燃費全体を
         * 動かすためのもの。0.5 で、各機体の燃料はファイルに書いた想定の2倍もつ。
         */
        private static final float BURN_SCALE = 0.5F;
    }
}
