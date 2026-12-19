package com.ashvehicles.sensor;

import com.ashvehicles.entity.AircraftEntity;
import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.vehicle.VehicleChassis;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/**
 * レーダーが1回照らした相手を見つけるかどうか。レーダー方程式と、地面と、妨害。
 *
 * <p><b>見えるかどうかは確率である。</b> 受信機に返ってくる反射の強さ（S/N）は距離の4乗に反比例し、断面積に
 * 比例する。それを雑音と区別できる確率が探知確率で、誤警報の確率を固定すると S/N だけで決まる
 * （Swerling 1 の揺らぐ目標: {@code Pd = Pfa^(1/(1+S/N))}）。ファイルの {@code range} は「基準目標を半分の
 * 確率で見つける距離」と読み、そこから下が決まる——半分の距離で 95%、1.2倍で 25%、1.5倍で 5%。だから探知
 * 距離の縁では接触が点いたり消えたりし、近づくほど確かになる。4乗根の関係（断面積 1/16 で距離半分）は
 * 以前の頭打ちの式と同じで、変わったのは縁の形だけだ。
 *
 * <p><b>地面は最大の反射体である。</b> 見下ろした目標の後ろには必ず地面があり、その反射は目標の何万倍も
 * 強い。古いレーダーはそこで何も見えなくなる。パルス・ドップラーは反射の周波数のずれ（相手の接近速度）で
 * 地面と目標を分けるが、地面に対して止まって見える物——真横へ飛ぶ目標（ビーミング）、ホバリング、地上を走る
 * 車両や歩く人——は地面と同じ周波数に落ちて消える。それがノッチで、低空でビーミングするのが実機の
 * レーダー回避の基本になっている。{@link #clutter} 参照。
 *
 * <p><b>妨害は雑音を足す。</b> 雑音妨害機の出力は片道（距離の2乗）で届き、反射は往復（4乗）で届くので、
 * 遠くでは妨害が勝ち、近づけば反射が勝つ。勝ち始める距離がバーンスルーで、それより遠い妨害機はスコープに
 * 方位の帯として映るが距離が測れない。{@link #jamToNoise} 参照。
 */
public final class RadarPhysics {
    /** 誤警報の確率の自然対数。1e-6。 */
    private static final double LOG_FALSE_ALARM = Math.log(1.0E-6);

    /**
     * 基準距離での1回の照射の S/N。{@code Pd = 0.5} になる値（{@code 1/(1+S) = ln0.5/lnPfa}）。
     */
    private static final double REFERENCE_SNR = LOG_FALSE_ALARM / Math.log(0.5) - 1.0;

    /**
     * 探す価値のある最も遠い距離。{@code range} に対する倍率。
     *
     * <p>基準目標の探知確率はここで約 3%。断面積の大きな目標（爆撃機の側面）はもっと遠くで見えるはずだが、
     * 掃引の箱の問い合わせは箱の大きさで払う（{@code entity-queries-cost-box-size}）ので、ここで切る。
     */
    public static final double REACH = 1.6;

    /**
     * 単一目標追尾がビームを相手に留め続けることで稼ぐ S/N の倍率。走査は相手の上を一瞬で通り過ぎるが、
     * 追尾は同じ相手から何十発ぶんの反射を積み上げる。
     */
    public static final double TRACK_GAIN = 4.0;

    /**
     * ノッチの半幅（ブロック/tick、約 72 km/h）。地面に対するこの速さより遅く、こちらとの距離を詰めも
     * 開きもしない目標は地面の反射と分けられない。
     */
    public static final double NOTCH = 1.0;

    /** 地面からこれより低い物は地面の上に居る物（車両・人・動物・着陸した機体）として扱う。 */
    private static final double SURFACE = 3.0;

    /**
     * 地面からこれより低い空中の目標は、見上げていてもビームの下側が地面を舐める。超低空飛行が効く理由。
     */
    private static final double LOW_LEVEL = 24.0;

    /** パルス・ドップラーが地面を背にした目標に払う分。サイドローブのクラッタ。 */
    private static final double DOPPLER_CLUTTER = 0.6;

    /** ドップラーの無いレーダーが地面を背にした空中の目標に払う分。見下ろしはほぼ役に立たない。 */
    private static final double PULSE_CLUTTER = 0.03;

    /**
     * 妨害の強さの係数。出力 1 の妨害機が基準目標を積んでいると、基準距離の 35% まで近づかれるまで
     * 反射が雑音に埋もれる（バーンスルー）。
     */
    private static final double JAM_SCALE = 8.0;

    /** 妨害の雑音がこれを超えると、スコープに方位の帯として見える。 */
    public static final double STROBE = 1.0;

    /**
     * 警戒受信機がレーダーを聞き取れる距離。そのレーダーの {@code range} に対する倍率。電波は片道で届くので、
     * 往復で見つける側より遠くで聞こえる。受信機側の {@code warning_range} はこの上限の方。
     */
    public static final double LISTEN = 1.6;

    private RadarPhysics() {
    }

    /**
     * その距離にいる断面積 {@code cross} の目標の、1回の照射の S/N。
     *
     * @param range レーダーの基準距離（{@code radar.range}）
     */
    public static double signalToNoise(double range, double distance, double cross) {
        if (distance < 1.0E-3) {
            return Double.MAX_VALUE;
        }

        double ratio = range / distance;

        return REFERENCE_SNR * ratio * ratio * ratio * ratio * Math.max(cross, 0.0);
    }

    /** その S/N の照射で見つける確率。 */
    public static double detection(double snr) {
        if (snr <= 0.0) {
            return 0.0;
        }

        return Math.exp(LOG_FALSE_ALARM / (1.0 + snr));
    }

    /**
     * 妨害の雑音が熱雑音の何倍か。妨害機がレーダーのビームの中にいる時だけ効く。
     *
     * @param range 照らしている側のレーダーの基準距離
     * @param power 妨害機の出力（{@code jam_power}）
     */
    public static double jamToNoise(double range, double distance, double power) {
        if (power <= 0.0 || distance < 1.0E-3) {
            return 0.0;
        }

        double ratio = range / distance;

        return JAM_SCALE * power * ratio * ratio;
    }

    /**
     * そのレーダーから見た目標が地面に紛れて失う割合。1 なら空を背にしていて何も失わず、0 なら見えない。
     *
     * <p>地面を背にするのは3つの場合: 目標が地面の上にいる、見下ろしている、目標が超低空にいる。どれでも
     * なければ背景は空で、何も失わない。地面の高さが分からない（その chunk がまだ届いていない）所は空中と
     * して扱う——知らない地面は反射しない（{@link Sensors#inSight} と同じ考え）。
     *
     * <p>パルス・ドップラーは目標自身の、地面に対する接近速度で分ける。視線方向の成分が {@link #NOTCH} より
     * 遅ければ地面と同じ周波数に落ちて消える。<b>自分の速度は効かない</b>——自分が動けば地面も目標も同じだけ
     * ずれるので、差を作るのは目標の動きだけだ。
     */
    public static double clutter(ServerLevel level, VehicleChassis.Radar radar, Vec3 from, Entity target) {
        Vec3 middle = target.getBoundingBox().getCenter();
        double height = heightAboveGround(level, middle);
        boolean surface = height < SURFACE;
        Vec3 gap = middle.subtract(from);
        double distance = gap.length();

        if (distance < 1.0E-3) {
            return 1.0;
        }

        Vec3 look = gap.scale(1.0 / distance);
        boolean lookingDown = look.y < -0.01;

        if (!surface && !lookingDown && height >= LOW_LEVEL) {
            return 1.0;
        }

        if (!radar.doppler()) {
            return surface ? 0.0 : PULSE_CLUTTER;
        }

        return inNotch(target, look) ? 0.0 : DOPPLER_CLUTTER;
    }

    /**
     * 目標の地面に対する速度の、視線方向の成分がノッチの中か。誘導弾のシーカーも同じ問いを使う。
     *
     * @param look 見ている側から目標への単位ベクトル
     */
    public static boolean inNotch(Entity target, Vec3 look) {
        return Math.abs(velocityOf(target).dot(look)) < NOTCH;
    }

    /**
     * 誘導弾のシーカーから見て、目標が地面を背にしてノッチに落ちているか。妨害機は除く——雑音を出して
     * いる相手には、シーカーは反射ではなく雑音そのものへ向かう（home on jam）。
     */
    public static boolean notched(ServerLevel level, Vec3 from, Entity target) {
        if (AircraftEntity.jamPower(target) > 0.0F) {
            return false;
        }

        Vec3 middle = target.getBoundingBox().getCenter();
        Vec3 gap = middle.subtract(from);
        double distance = gap.length();

        if (distance < 1.0E-3) {
            return false;
        }

        Vec3 look = gap.scale(1.0 / distance);
        double height = heightAboveGround(level, middle);

        // 地上の物を追う弾（Kh-25・JASSM-XR）のシーカーは距離で切り分ける作りで、ドップラーに頼らない。
        // ノッチが問題になるのは空中の目標を追う空対空弾だけ。
        if (height < SURFACE || height >= LOW_LEVEL && look.y >= -0.01) {
            return false;
        }

        return inNotch(target, look);
    }

    /**
     * そのエンティティの本当の速度。操縦中の機体はサーバーの tick の中で動かないので、機体には申告値を
     * 訊く（{@code server-cannot-see-piloted-aircraft-velocity}）。
     */
    public static Vec3 velocityOf(Entity entity) {
        return entity instanceof VehicleEntityBase vehicle ? vehicle.getVelocity() : entity.getDeltaMovement();
    }

    /**
     * その点の地面からの高さ。地面の高さが分からなければ {@link Double#MAX_VALUE}。
     *
     * <p>{@code getChunkNow} だけを訊く。読み込まれていない chunk を生成させない
     * （{@code explosions-generate-chunks} と同じ穴）。
     */
    public static double heightAboveGround(ServerLevel level, Vec3 point) {
        int x = Mth.floor(point.x);
        int z = Mth.floor(point.z);
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);

        if (chunk == null) {
            return Double.MAX_VALUE;
        }

        return point.y - chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x & 15, z & 15) - 1.0;
    }
}
