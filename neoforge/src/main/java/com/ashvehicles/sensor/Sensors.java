package com.ashvehicles.sensor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

import com.ashvehicles.entity.AircraftEntity;
import com.ashvehicles.entity.CountermeasureEntity;
import com.ashvehicles.entity.DesignationEntity;
import com.ashvehicles.entity.GroundVehicleEntity;
import com.ashvehicles.entity.LateWorld;
import com.ashvehicles.entity.RocketEntity;
import com.ashvehicles.entity.TargetDroneEntity;
import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.entity.VehiclePart;
import com.ashvehicles.entity.VehicleProjectile;
import com.ashvehicles.network.SensorPayload;
import com.ashvehicles.vehicle.VehicleChassis;
import com.ashvehicles.weapon.TargetLock;
import com.ashvehicles.weapon.WeaponDefinition;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * 1台の機体が周囲について知り得ること。兵装と同じ向きを見るレーダーと、全方位を同時に聞く警戒受信機。
 *
 * <p><b>レーダーは掃くビームである。</b> 走査範囲（方位 ±{@code arc}・仰角 ±{@code elevation}）を
 * {@code frame_ticks} かけて1回掃き、その間にビームが通った帯の中の物だけを照らす。照らした物を見つけるか
 * どうかは確率で、距離・相手の向きで変わる断面積・地面・妨害で決まる（{@link RadarPhysics}）。見つけた物は
 * <em>航跡</em>として覚え、次にビームが通るまで最後に見た位置に置いておく。航跡は2回分の走査で照らせなければ
 * 消える。だからスコープの点は今の位置ではなく、薄れていく過去の位置だ。
 *
 * <p><b>3つの使い方（{@link RadarMode}）。</b> RWS は全範囲を掃いて点を置き、TWS は方位を ±30 度に絞って
 * 速く掃き航跡の速度まで読む。ロックすると STT——ビームを1つの相手に向けたまま離さず、他は何も見えない。
 * 相手の警戒受信機に聞こえるのは捜索と追尾の違いで、TWS の航跡に向けたロックは「捜索」のまま聞こえる。
 *
 * <p><b>受信機は聞く装置である。</b> 空を掃引しない。今電波を出しているレーダーの名簿（{@link Emitters}）を
 * 読み、そのビームの範囲に自分が入っていて、そのレーダーの {@code range} の 1.6 倍以内で（電波は片道なので
 * 往復で見つける側より遠くで聞こえる）、自分の {@code warning_range} 以内で、間に地面が無ければ聞こえる。
 * ステルス機は自分を見つけられないレーダーの照射を、見つけられるずっと前から聞く。誘導弾は種類で聞こえ方が
 * 違う——レーダー弾は電波を出したときに受信機で、それ以外は燃えている間だけ接近警報（MAWS）で
 * （{@link #warnsOf}）。
 *
 * <p><b>「航空機の」計器ではなく「機体の」計器。</b> 地上の発射機は航空機を探すのに航空機と全く同じ仕組みを
 * 使う。{@code arc} が 180 の装置は自分の架台で 360 度回る捜索レーダーで、ビームは機体の向きではなく世界の
 * 方位を回る。
 *
 * <p><b>全部サーバー側で走る。</b> 結果は操縦席の1人にだけ送る。動かしているのが AI なら送り先は無いが、
 * レーダーは同じように電波を出す——以前は人の乗った機体のレーダーしか走らなかったので、AI のレーダーは
 * 誰の受信機も鳴らさなかった。無人の機体は何も動かさない。
 *
 * <p><b>地形は遮る。</b> 尾根の向こうの目標は目標ではない。視線判定は近い順に、1回の掃引で
 * {@link #MOST_SIGHTINGS} 本までしか撃たない。{@link #inSight} 参照。
 */
public final class Sensors {
    /** スコープに描く価値のある上限であり、送る価値のある上限。 */
    private static final int MOST_CONTACTS = 16;
    private static final int MOST_THREATS = 8;
    /** 覚えておく航跡の上限。 */
    private static final int MOST_TRACKS = 32;
    /** 1回の掃引で視線判定を撃つ上限。判定は探知の抽選に通った物にだけ、近い順に撃つ。 */
    private static final int MOST_SIGHTINGS = 24;
    /** TWS が絞る方位の半頂角（度）。 */
    private static final float TWS_ARC = 30.0F;
    /** ビームの半値幅（度）。掃いた帯の縁に足す。 */
    private static final float BEAM = 2.0F;
    /** 回転式の捜索レーダーが見る、水平より下の角（度）。 */
    private static final float BELOW_HORIZON = 5.0F;
    /** STT のアンテナが照準の仰角から振れる限界（度）。 */
    private static final float GIMBAL_ELEVATION = 60.0F;
    /** STT が連続して何 tick 照らし損ねたら追尾が外れるか。ノッチに入った相手は1秒で抜ける。 */
    static final int STT_BREAK = 20;
    /** 接近警報（MAWS）がモーターの炎を拾う距離の上限（ブロック）。実機の約8km を距離の圧縮（{@code tool/ranges}）に通した値。 */
    private static final double MAWS_RANGE = 2000.0;

    /** ビームが1回照らした結果。 */
    private enum Echo {
        NONE,
        /** 妨害の雑音だけが返った。方位は分かるが距離は分からない。 */
        STROBE,
        /** 反射が返った。 */
        ECHO
    }

    /** 覚えている相手1つ。最後に照らした時の位置と、読めていれば速度。 */
    private static final class Track {
        private final Entity entity;
        private Vec3 position;
        @Nullable
        private Vec3 velocity;
        private long painted;
        private int hits;
        private boolean strobe;

        private Track(Entity entity, Vec3 position) {
            this.entity = entity;
            this.position = position;
        }
    }

    /** 掃引の帯に入った物と、その距離。 */
    private record Sighting(Entity entity, double distance) {
    }

    private final VehicleEntityBase vehicle;
    private final RandomSource random = RandomSource.create();
    private final Map<Integer, Track> tracks = new HashMap<>();
    private List<Contact> contacts = List.of();
    private List<Threat> threats = List.of();
    private int sinceSweep;
    /** ビームが掃き終えた最後の tick。次の掃引はその次から始める。 */
    private long scannedTo = Long.MIN_VALUE;
    /** 乗員が選んだ走査（OFF・RWS・TWS）。STT はロックで決まり、ここには入らない。 */
    private RadarMode scan = RadarMode.RWS;
    /** 単一目標追尾で照らしている相手。 */
    @Nullable
    private Entity stt;
    private int sttMissed;
    /** 最後にこの装置が動いた tick。{@link #live} 参照。 */
    private long lastAlive = Long.MIN_VALUE;

    public Sensors(VehicleEntityBase vehicle) {
        this.vehicle = vehicle;
    }

    /** 直前の走査で見つけた物。無人の機体では空。 */
    public List<Contact> contacts() {
        return this.contacts;
    }

    /** この機体を見ている相手。深刻な順。 */
    public List<Threat> threats() {
        return this.threats;
    }

    /** レーダーが今何をしているか。レーダーを積んでいない機体では常に OFF。 */
    public RadarMode mode() {
        if (!this.vehicle.radar().fitted() || !this.scan.radiating()) {
            return RadarMode.OFF;
        }

        return this.stt != null ? RadarMode.STT : this.scan;
    }

    /**
     * 乗員が {@code radar_mode} のキーを押した。OFF → RWS → TWS → OFF。止めれば覚えていた航跡も追尾も
     * 捨てる——電波を出していない装置は何も知らない。
     */
    public void cycleMode() {
        if (!this.vehicle.radar().fitted()) {
            return;
        }

        this.scan = this.scan.next();

        if (!this.scan.radiating()) {
            this.tracks.clear();
            this.stt = null;
            this.contacts = List.of();
            this.scannedTo = Long.MIN_VALUE;
        }
    }

    /** 1tick分。追尾は毎tick、走査は周期が来たら。 */
    public void tick() {
        if (!(this.vehicle.level() instanceof ServerLevel level)) {
            return;
        }

        VehicleChassis.Radar radar = this.vehicle.radar();

        // 動かしている者のいない機体のレーダーは切れている。動作コストが無いと同時に誰も照射しない。
        if (!this.vehicle.isOperated() || !radar.exists()) {
            this.clear();

            return;
        }

        long now = level.getGameTime();
        TargetLock lock = this.vehicle.lock();
        boolean radiating = radar.fitted() && this.scan.radiating();
        // レーダーを積んでいない機体でも、レーダーシーカーで何かを捉えていればそのシーカーが電波を出している。
        boolean seekerEmits = !radar.fitted() && lock != null && lock.target() != null
                && lock.seeker() == WeaponDefinition.Guidance.Seeker.RADAR;

        this.lastAlive = now;
        Emitters.radiating(this, radiating || seekerEmits);
        this.follow(level, radar, now, radiating, lock);

        if (++this.sinceSweep < Math.max(radar.sweepTicks(), 1)) {
            return;
        }

        this.sinceSweep = 0;

        if (radiating && this.stt == null) {
            this.scanStrip(level, radar, now);
        }

        if (!radiating) {
            this.tracks.clear();
            this.scannedTo = Long.MIN_VALUE;
        }

        this.expire(radar, now);
        this.contacts = this.report(radar, now, lock);
        this.threats = this.listen(level, radar);

        ServerPlayer crew = this.crew();

        if (crew != null) {
            PacketDistributor.sendToPlayer(crew,
                    new SensorPayload(this.contacts, this.threats, this.mode().ordinal()));
        }
    }

    private void clear() {
        this.contacts = List.of();
        this.threats = List.of();
        this.tracks.clear();
        this.stt = null;
        this.scannedTo = Long.MIN_VALUE;
        Emitters.radiating(this, false);
    }

    /** 名簿に載っていてよい状態か。壊れた機体、消えた機体、この1〜2tick動いていない機体は外れる。 */
    boolean live() {
        return !this.vehicle.isRemoved() && this.vehicle.isAlive() && !this.vehicle.isWrecked()
                && this.vehicle.level().getGameTime() - this.lastAlive <= 2L;
    }

    Level level() {
        return this.vehicle.level();
    }

    // ------------------------------------------------------------------
    // 追尾
    // ------------------------------------------------------------------

    /**
     * ロックを追う。レーダーシーカーで何かを捉えたら、そのビームはその相手に留まる（STT）。ただし TWS で
     * アクティブ弾を選んでいる時は航跡のままにしておく——それが「黙って撃つ」使い方で、セミアクティブ弾は
     * 照らし続ける相手が要るので TWS でも STT に入る。
     */
    private void follow(ServerLevel level, VehicleChassis.Radar radar, long now, boolean radiating,
            @Nullable TargetLock lock) {
        Entity wanted = radiating && lock != null && lock.target() != null && lock.cued()
                && (this.scan != RadarMode.TWS || lock.homing() != WeaponDefinition.Guidance.Homing.ACTIVE
                        || this.stt == lock.target() || !this.trackedNow(lock.target()))
                ? lock.target()
                : null;

        if (wanted != this.stt) {
            this.stt = wanted;
            this.sttMissed = 0;
        }

        if (this.stt == null) {
            return;
        }

        if (!this.stt.isAlive()) {
            this.stt = null;

            return;
        }

        Echo echo = this.illuminate(level, radar, this.stt, RadarPhysics.TRACK_GAIN, true);

        if (echo == Echo.NONE) {
            this.sttMissed++;
        } else {
            this.sttMissed = 0;
            this.paint(this.stt, now, echo == Echo.STROBE);
        }
    }

    /**
     * レーダーが今もその相手を捉えているか。{@link TargetLock} がロックを保つかどうかを訊く。STT なら照らし
     * 損ねが {@link #STT_BREAK} 以内、TWS の航跡なら新しい間。
     */
    public boolean holds(Entity target) {
        if (!this.vehicle.radar().fitted() || !this.scan.radiating()) {
            return false;
        }

        if (this.stt == target) {
            return this.sttMissed <= STT_BREAK;
        }

        Track track = this.tracks.get(target.getId());

        return track != null && this.fresh(track);
    }

    /**
     * その相手の航跡が新しいか。TWS で至近の相手を照準線の先で掴んだ時（航跡がまだ無い）は、黙ったまま
     * 保てないので STT に入る——{@link #follow} 参照。一度 STT に入ったロックはそのまま保つ。
     */
    private boolean trackedNow(Entity target) {
        Track track = this.tracks.get(target.getId());

        return track != null && this.fresh(track);
    }

    /** ロックに渡せる航跡の相手。{@link TargetLock} が捕捉の候補にする。 */
    public List<Entity> tracked(boolean strobes) {
        if (!this.vehicle.radar().fitted() || !this.scan.radiating()) {
            return List.of();
        }

        List<Entity> found = new ArrayList<>();

        for (Track track : this.tracks.values()) {
            if ((strobes || !track.strobe) && this.fresh(track) && track.entity.isAlive()) {
                found.add(track.entity);
            }
        }

        return found;
    }

    /**
     * アクティブ弾へのデータリンクが目標の位置を送れるか。TWS か STT で、航跡が新しい時だけ。RWS の点は
     * 誰も追っていないので送る物が無い。
     */
    public boolean datalink(Entity target) {
        RadarMode mode = this.mode();

        if (!this.live() || mode != RadarMode.TWS && mode != RadarMode.STT) {
            return false;
        }

        Track track = this.tracks.get(target.getId());

        return track != null && this.fresh(track);
    }

    /** セミアクティブ弾が見る反射を、このレーダーが今作っているか。STT でその相手を照らし続けている時だけ。 */
    public boolean illuminates(Entity target) {
        return this.live() && this.stt == target && this.sttMissed <= STT_BREAK;
    }

    /** 指令誘導の弾へ舵を送れるか。追尾しているか、新しい航跡を持っていれば。 */
    public boolean commands(Entity target) {
        return this.illuminates(target) || this.datalink(target);
    }

    // ------------------------------------------------------------------
    // 走査
    // ------------------------------------------------------------------

    /** その走査で1回掃き終えるまでの tick 数。TWS は範囲が狭い分だけ速い。 */
    public static int frameOf(VehicleChassis.Radar radar, RadarMode mode) {
        if (radar.rotating()) {
            return Math.max(4, radar.frameTicks());
        }

        float arc = arcOf(radar, mode);

        return Math.max(4, Math.round(radar.frameTicks() * arc / Math.max(radar.arc(), 1.0F)));
    }

    /** その走査の方位の半頂角（度）。 */
    public static float arcOf(VehicleChassis.Radar radar, RadarMode mode) {
        if (radar.rotating()) {
            return 180.0F;
        }

        return mode == RadarMode.TWS ? Math.min(radar.arc(), TWS_ARC) : radar.arc();
    }

    /**
     * その tick のビームの方位（度）。扇形の走査では照準からの角度（右が正）で、左端から右端へ掃いて
     * 左端へ戻る。回転式では世界の方位（Minecraft の流儀、南が 0）。
     *
     * <p>クライアントもスコープのビームの線を同じ式で描く。エンティティ ID とゲーム時刻は両側で同じ。
     */
    public static float beamAt(long time, int id, VehicleChassis.Radar radar, RadarMode mode) {
        int frame = frameOf(radar, mode);
        float phase = Math.floorMod(time + id * 7L, frame) / (float) frame;

        if (radar.rotating()) {
            return Mth.wrapDegrees(phase * 360.0F);
        }

        float arc = arcOf(radar, mode);

        return -arc + 2.0F * arc * phase;
    }

    /**
     * ビームが前回の続きから今までに掃いた帯を照らす。帯の中の物それぞれについて探知を抽選し、通った物の
     * うち近い順に {@link #MOST_SIGHTINGS} 本まで視線を確かめて航跡に書く。
     *
     * <p>箱の問い合わせは帯を包む箱だけ。扇の中の細い帯は扇全体の箱よりずっと小さく、問い合わせの代金は
     * 箱の大きさで払う（{@code entity-queries-cost-box-size}）。
     */
    private void scanStrip(ServerLevel level, VehicleChassis.Radar radar, long now) {
        int frame = frameOf(radar, this.scan);
        long first = Math.max(this.scannedTo == Long.MIN_VALUE ? Long.MIN_VALUE : this.scannedTo + 1,
                now - frame + 1);

        this.scannedTo = now;

        Vec3 origin = this.vehicle.getBoundingBox().getCenter();
        Vec3 aim = this.vehicle.getAimDirection(1.0F);
        Vec3 along = flat(aim);
        Vec3 right = new Vec3(-along.z, 0.0, along.x);
        boolean rotating = radar.rotating();
        double aimPitch = Math.toDegrees(Math.asin(Mth.clamp(aim.y, -1.0, 1.0)));
        double low = rotating ? -BELOW_HORIZON : aimPitch - radar.elevation();
        double high = rotating ? radar.elevation() : aimPitch + radar.elevation();
        double reach = radar.range() * RadarPhysics.REACH;
        int ticks = (int) (now - first + 1);
        float[] beams = new float[ticks];
        // 1tick でビームが進む角の半分。その tick の位置の前後この幅も、その tick に掃いたことにする。
        float half = (rotating ? 360.0F : 2.0F * arcOf(radar, this.scan)) / frame * 0.5F + BEAM;

        for (int i = 0; i < ticks; i++) {
            beams[i] = beamAt(first + i, this.vehicle.getId(), radar, this.scan);
        }

        AABB box = stripBox(origin, along, right, rotating, beams, half, reach, low, high);
        List<Sighting> sightings = new ArrayList<>();

        for (Entity other : RadarSight.within(level, this.vehicle, box, this::worthLookingAt)) {
            Vec3 gap = other.getBoundingBox().getCenter().subtract(origin);
            double distance = gap.length();

            if (distance > reach || distance < 1.0) {
                continue;
            }

            double elevation = Math.toDegrees(Math.asin(Mth.clamp(gap.y / distance, -1.0, 1.0)));

            if (elevation < low || elevation > high) {
                continue;
            }

            float direction = rotating ? worldAzimuth(gap) : bearing(gap, along, right);

            if (swept(direction, beams, half)) {
                sightings.add(new Sighting(other, distance));
            }
        }

        sightings.sort(Comparator.comparingDouble(Sighting::distance));

        int sighted = 0;

        for (Sighting sighting : sightings) {
            if (sighted >= MOST_SIGHTINGS) {
                break;
            }

            Echo echo = this.roll(level, radar, sighting.entity(), origin, sighting.distance(), 1.0);

            if (echo == Echo.NONE) {
                continue;
            }

            sighted++;

            if (this.inSight(level, sighting.entity())) {
                this.paint(sighting.entity(), now, echo == Echo.STROBE);
            }
        }
    }

    /** 掃いたビームの位置のどれかが、その方位をビームの幅の中に入れたか。 */
    private static boolean swept(float direction, float[] beams, float half) {
        for (float beam : beams) {
            if (Math.abs(Mth.wrapDegrees(direction - beam)) <= half) {
                return true;
            }
        }

        return false;
    }

    /** 掃いた帯を包む箱。帯の端と各 tick のビームの先を全部含め、弧の膨らみの分だけ広げる。 */
    private static AABB stripBox(Vec3 origin, Vec3 along, Vec3 right, boolean rotating, float[] beams,
            float half, double reach, double low, double high) {
        double minX = origin.x;
        double maxX = origin.x;
        double minZ = origin.z;
        double maxZ = origin.z;

        for (float beam : beams) {
            for (float edge : new float[] {beam - half, beam, beam + half}) {
                double radians = Math.toRadians(edge);
                Vec3 direction = rotating
                        ? new Vec3(-Math.sin(radians), 0.0, Math.cos(radians))
                        : along.scale(Math.cos(radians)).add(right.scale(Math.sin(radians)));
                double x = origin.x + direction.x * reach;
                double z = origin.z + direction.z * reach;

                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                minZ = Math.min(minZ, z);
                maxZ = Math.max(maxZ, z);
            }
        }

        double bulge = reach * 0.06;
        double bottom = origin.y + reach * Math.sin(Math.toRadians(Mth.clamp(low, -90.0, 90.0)));
        double top = origin.y + reach * Math.sin(Math.toRadians(Mth.clamp(high, -90.0, 90.0)));

        return new AABB(minX - bulge, Math.min(origin.y, bottom), minZ - bulge,
                maxX + bulge, Math.max(origin.y, top), maxZ + bulge);
    }

    /**
     * 1回照らして、返ってきた物。断面積は相手の向きから、S/N は地面と妨害で削ってから抽選する。
     *
     * @param gain 照射を積み上げた分の倍率。走査は 1、追尾は {@link RadarPhysics#TRACK_GAIN}
     */
    private Echo roll(ServerLevel level, VehicleChassis.Radar radar, Entity target, Vec3 from, double distance,
            double gain) {
        if (distance > radar.range() * RadarPhysics.REACH) {
            return Echo.NONE;
        }

        double snr = RadarPhysics.signalToNoise(radar.range(), distance,
                AircraftEntity.crossSection(target, from)) * gain
                * RadarPhysics.clutter(level, radar, from, target);
        double jam = RadarPhysics.jamToNoise(radar.range(), distance, AircraftEntity.jamPower(target));

        if (this.random.nextDouble() < RadarPhysics.detection(snr / (1.0 + jam))) {
            return Echo.ECHO;
        }

        return jam > RadarPhysics.STROBE ? Echo.STROBE : Echo.NONE;
    }

    /**
     * 追尾のビームでその相手を照らす。アンテナが向けられる範囲（方位は走査の扇、仰角は照準から
     * {@link #GIMBAL_ELEVATION}）の外へ出た相手は照らせない。
     */
    private Echo illuminate(ServerLevel level, VehicleChassis.Radar radar, Entity target, double gain,
            boolean gimbal) {
        Vec3 from = this.vehicle.getBoundingBox().getCenter();
        Vec3 gap = target.getBoundingBox().getCenter().subtract(from);
        double distance = gap.length();

        if (distance < 1.0E-3) {
            return Echo.ECHO;
        }

        if (gimbal && !radar.rotating()) {
            Vec3 aim = this.vehicle.getAimDirection(1.0F);
            Vec3 along = flat(aim);
            Vec3 right = new Vec3(-along.z, 0.0, along.x);
            double aimPitch = Math.toDegrees(Math.asin(Mth.clamp(aim.y, -1.0, 1.0)));
            double elevation = Math.toDegrees(Math.asin(Mth.clamp(gap.y / distance, -1.0, 1.0)));

            if (Math.abs(bearing(gap, along, right)) > radar.arc()
                    || Math.abs(elevation - aimPitch) > GIMBAL_ELEVATION) {
                return Echo.NONE;
            }
        }

        Echo echo = this.roll(level, radar, target, from, distance, gain);

        return echo != Echo.NONE && this.inSight(level, target) ? echo : Echo.NONE;
    }

    /** 照らせた相手を航跡に書く。2回目からは速度も読む。 */
    private void paint(Entity entity, long now, boolean strobe) {
        Track track = this.tracks.get(entity.getId());
        Vec3 position = entity.getBoundingBox().getCenter();

        if (track == null) {
            if (this.tracks.size() >= MOST_TRACKS) {
                return;
            }

            track = new Track(entity, position);
            this.tracks.put(entity.getId(), track);
        }

        if (!strobe) {
            if (track.hits > 0 && !track.strobe) {
                track.velocity = RadarPhysics.velocityOf(entity);
            }

            track.hits++;
        }

        track.position = position;
        track.painted = now;
        track.strobe = strobe;
    }

    /**
     * 航跡がロックとデータリンクに使えるほど新しいか。ビームは1走査ごとに同じ方位を通るが、探知は抽選なので
     * 1回外れても保つよう2走査分と掃引1回分。
     */
    private boolean fresh(Track track) {
        long age = this.vehicle.level().getGameTime() - track.painted;

        return age <= 2L * frameOf(this.vehicle.radar(), this.scan) + Math.max(this.vehicle.radar().sweepTicks(), 1);
    }

    /** 3回分の走査で照らせなかった航跡、消えた相手、壊れた相手を捨てる。 */
    private void expire(VehicleChassis.Radar radar, long now) {
        long coast = 3L * frameOf(radar, this.scan) + Math.max(radar.sweepTicks(), 1);

        this.tracks.values().removeIf(track -> track.entity.isRemoved() || !track.entity.isAlive()
                || track.entity instanceof VehicleEntityBase machine && machine.isWrecked()
                || now - track.painted > coast);
    }

    /**
     * 航跡をスコープの形にする。近い順に {@link #MOST_CONTACTS} 件。
     *
     * <p>RWS の点は最後に照らした位置のまま動かさない。TWS と STT の航跡は読んだ速度で今の位置まで進めて
     * 描き、進む向きも添える——航跡を持つというのはそういうことだ。
     */
    private List<Contact> report(VehicleChassis.Radar radar, long now, @Nullable TargetLock lock) {
        if (this.tracks.isEmpty()) {
            return List.of();
        }

        Vec3 origin = this.vehicle.getBoundingBox().getCenter();
        Vec3 along = flat(this.vehicle.getAimDirection(1.0F));
        Vec3 right = new Vec3(-along.z, 0.0, along.x);
        Entity seeking = lock == null ? null : lock.target();
        boolean tracking = this.mode() == RadarMode.TWS || this.mode() == RadarMode.STT;
        List<Track> ordered = new ArrayList<>(this.tracks.values());

        ordered.sort(Comparator.comparingDouble(track -> track.position.distanceToSqr(origin)));

        List<Contact> found = new ArrayList<>(Math.min(ordered.size(), MOST_CONTACTS));

        for (Track track : ordered) {
            if (found.size() >= MOST_CONTACTS) {
                break;
            }

            Entity other = track.entity;
            int age = (int) Math.min(now - track.painted, Integer.MAX_VALUE);
            boolean moving = tracking && track.velocity != null;
            Vec3 at = moving ? track.position.add(track.velocity.scale(age)) : track.position;
            Vec3 gap = at.subtract(origin);
            float bearing = bearing(gap, along, right);
            float course = Float.NaN;

            if (moving && track.velocity.horizontalDistanceSqr() > 0.0025) {
                course = bearing(track.velocity, along, right);
            }

            // 標的ドローンは空中の的なので、スコープでは航空機の記号で出す。飛翔中のミサイルも同じ。
            boolean aerial = other instanceof AircraftEntity || other instanceof TargetDroneEntity
                    || other instanceof RocketEntity;
            boolean emitter = other instanceof GroundVehicleEntity ground && ground.radar().fitted();

            if (track.strobe) {
                found.add(new Contact(other.getId(), bearing, 0.0F, 0.0F, other == seeking, aerial,
                        Iff.between(this.vehicle, other), emitter, age, Float.NaN, true));
            } else {
                found.add(new Contact(other.getId(), bearing, (float) gap.length(),
                        (float) (at.y - origin.y), other == seeking, aerial,
                        Iff.between(this.vehicle, other), emitter, age, course, false));
            }
        }

        return List.copyOf(found);
    }

    // ------------------------------------------------------------------
    // 受信機
    // ------------------------------------------------------------------

    /**
     * 警戒受信機と接近警報。電波を出しているレーダーを名簿から読み、自分へ向かっている誘導弾を名簿から読む。
     */
    private List<Threat> listen(ServerLevel level, VehicleChassis.Radar radar) {
        double hearing = radar.warningRange();

        if (hearing <= 0.0) {
            return List.of();
        }

        Vec3 origin = this.vehicle.getBoundingBox().getCenter();
        Vec3 along = flat(this.vehicle.getAimDirection(1.0F));
        Vec3 right = new Vec3(-along.z, 0.0, along.x);
        List<Threat> warnings = new ArrayList<>();

        for (Sensors other : Emitters.radiating(level)) {
            if (other == this) {
                continue;
            }

            VehicleEntityBase emitter = other.vehicle;

            // 味方の照射は鳴らさない。鳴らせば編隊を組んで飛ぶこと自体が不可能になる。
            if (Iff.between(this.vehicle, emitter) == Iff.FRIEND) {
                continue;
            }

            Vec3 gap = emitter.getBoundingBox().getCenter().subtract(origin);
            double distance = gap.length();

            if (distance > hearing) {
                continue;
            }

            Threat.Kind kind = other.attentionTo(this.vehicle, distance);

            if (kind != null && this.inSight(level, emitter)) {
                warnings.add(new Threat(bearing(gap, along, right), kind, symbolOf(emitter)));
            }
        }

        for (RocketEntity missile : Emitters.missiles(level)) {
            if (missile.getTarget() != this.vehicle) {
                continue;
            }

            Vec3 gap = missile.position().subtract(origin);
            double distance = gap.length();

            if (warnsOf(missile, distance, hearing)) {
                warnings.add(new Threat(bearing(gap, along, right), Threat.Kind.MISSILE, missileSymbolOf(missile)));
            }
        }

        warnings.sort(Comparator.comparingInt((Threat threat) -> threat.kind().ordinal()).reversed());

        return List.copyOf(warnings.subList(0, Math.min(warnings.size(), MOST_THREATS)));
    }

    /**
     * このレーダーがその相手に何をしているか。照らしていなければ null。
     *
     * <p>STT の相手には「ロック」、走査の範囲に入っている相手には「捜索」。STT 中のビームはその1つにしか
     * 向いていないので、他の誰にも聞こえない。届くのはこのレーダーの {@code range} の
     * {@link RadarPhysics#LISTEN} 倍まで。
     *
     * <p>レーダーを積まずにレーダーシーカーで捉えている機体（自前のシーカーを点けたまま発射を待つ物）は、
     * 捉えた相手にだけ「ロック」として聞こえる。熱源シーカーは何も出さないので、ここへは来ない。
     */
    @Nullable
    private Threat.Kind attentionTo(Entity target, double distance) {
        VehicleChassis.Radar radar = this.vehicle.radar();
        TargetLock lock = this.vehicle.lock();

        if (!radar.fitted()) {
            return lock != null && lock.target() == target
                    && lock.seeker() == WeaponDefinition.Guidance.Seeker.RADAR ? Threat.Kind.LOCK : null;
        }

        if (!this.scan.radiating() || distance > radar.range() * RadarPhysics.LISTEN) {
            return null;
        }

        if (this.stt != null) {
            return this.stt == target ? Threat.Kind.LOCK : null;
        }

        return this.covers(target) ? Threat.Kind.SEARCH : null;
    }

    /** その相手が今の走査の範囲（方位の扇と仰角の帯）の中か。 */
    private boolean covers(Entity target) {
        VehicleChassis.Radar radar = this.vehicle.radar();
        Vec3 origin = this.vehicle.getBoundingBox().getCenter();
        Vec3 gap = target.getBoundingBox().getCenter().subtract(origin);
        double distance = gap.length();

        if (distance < 1.0E-3) {
            return true;
        }

        double elevation = Math.toDegrees(Math.asin(Mth.clamp(gap.y / distance, -1.0, 1.0)));

        if (radar.rotating()) {
            return elevation >= -BELOW_HORIZON && elevation <= radar.elevation();
        }

        Vec3 aim = this.vehicle.getAimDirection(1.0F);
        Vec3 along = flat(aim);
        Vec3 right = new Vec3(-along.z, 0.0, along.x);
        double aimPitch = Math.toDegrees(Math.asin(Mth.clamp(aim.y, -1.0, 1.0)));

        return Math.abs(bearing(gap, along, right)) <= arcOf(radar, this.scan) + BEAM
                && Math.abs(elevation - aimPitch) <= radar.elevation() + BEAM;
    }

    /**
     * 自分へ向かってくる誘導弾に気付けるか。
     *
     * <ul>
     *   <li><b>レーダー弾が電波を出していれば受信機で。</b>アクティブ弾はシーカーを点けてから（点けるまでは
     *       データリンクで黙って飛ぶ）、セミアクティブ弾と指令誘導弾は発射機の照射と誘導の電波があるので
     *       発射の瞬間から。届くのは受信機の感度まで</li>
     *   <li><b>それ以外は接近警報（MAWS）で。</b>モーターの炎を紫外線・赤外線で拾う装置なので、燃えている
     *       間しか見えない。燃え尽きて滑空してくる弾は黙ってやって来る。届くのは {@link #MAWS_RANGE} まで</li>
     * </ul>
     */
    private static boolean warnsOf(RocketEntity missile, double distance, double hearing) {
        WeaponDefinition.Guidance guidance = missile.getWeapon().guidance().orElse(null);

        if (guidance == null) {
            return false;
        }

        if (guidance.seeker() == WeaponDefinition.Guidance.Seeker.RADAR
                && (guidance.homing().needsLauncher() || missile.isSeeking())
                && distance <= hearing) {
            return true;
        }

        return missile.isBurning() && distance <= Math.min(hearing, MAWS_RANGE);
    }

    /**
     * その相手との間に、地面や建物が挟まっていないか。
     *
     * <p><b>中心から中心へ引く。</b> 機体の原点は胴体の腹にあり、車両のそれは車体の底にある——地面
     * すれすれの点から撃った線は、自分の乗っている地面をかすめて自分自身の足元で止まりうる。箱の中心
     * どうしなら、両端は必ず物体の内側にある。
     *
     * <p><b>まだ届いていない chunk は空として読む。</b> {@link LateWorld} の窓を開けるのがそれで、
     * 開けなければ {@code Level.getBlockState} は無い chunk を<em>生成して</em>答える。持っていない地面は
     * 遮らない。
     *
     * <p>止めるのは当たり判定を持つブロックだけ。草も炎も看板も電波を止めない。
     *
     * <p>探知距離は実寸（100〜200 km）なので、線は地形の高さを通る区間だけを歩く（{@link RadarSight#clear}）。
     */
    private boolean inSight(ServerLevel level, Entity target) {
        return RadarSight.clear(level, this.vehicle.getBoundingBox().getCenter(),
                target.getBoundingBox().getCenter(), this.vehicle);
    }

    /**
     * 警戒受信機に出す発信源の記号。受信機は電波の型で相手を聞き分けるので、型の分かる地対空には実機の呼び名の
     * 数字を、それ以外は種類の頭文字を出す。表に無いレーダー車両は S（型不明の地対空）。
     */
    private static String symbolOf(VehicleEntityBase other) {
        if (other instanceof AircraftEntity aircraft) {
            return aircraft.isRotorcraft() ? "H" : "F";
        }

        if (other instanceof GroundVehicleEntity ground) {
            if (ground.getStats().isShip()) {
                return "N";
            }

            if (ground.radar().fitted()) {
                return switch (ground.getVehicleId().getPath()) {
                    case "pantsir_s1" -> "22";
                    case "ciws_phalanx" -> "PH";
                    case "type81" -> "81";
                    case "type87" -> "87";
                    case "gepard" -> "GP";
                    default -> "S";
                };
            }

            return "A";
        }

        return "U";
    }

    /**
     * 向かってくる誘導弾の記号。シーカーの種類で分ける——避け方（フレアかチャフか、照射元を叩くか）が
     * それで決まるので、パイロットが知りたいのは型番よりこちら。
     */
    private static String missileSymbolOf(RocketEntity missile) {
        return missile.getWeapon().guidance()
                .map(guidance -> switch (guidance.seeker()) {
                    case HEAT -> "IR";
                    case RADAR -> "RF";
                    case LASER -> "LZ";
                    case BEAM -> "WG";
                    case POINT -> "BM";
                })
                .orElse("M");
    }

    /**
     * 世界にある物。ほぼ全部。
     *
     * <p><b>型の名簿を持たない。</b> レーダーが答えるのは「そこに物があるか」であって「それが何か」ではない
     * ので、既定を<em>載せる</em>側に置いてある。地面の上の牛や人がスコープを埋めないのは名簿ではなく
     * 地面のクラッタのおかげだ（{@link RadarPhysics#clutter}）。
     *
     * <p>落とすのは、<b>スコープに1行を割く意味が無い物</b>だけ: 機体自身の当たり判定箱（{@link VehiclePart}）、
     * 何かに乗っている物、ミサイル以外の飛翔物、自分が撃ったミサイル、撒いた物、残骸、指示点のマーカー
     * （{@link DesignationEntity}）、スペクテイター。
     */
    private boolean worthLookingAt(Entity candidate) {
        if (!candidate.isAlive() || candidate instanceof VehiclePart
                || candidate instanceof DesignationEntity || candidate.isPassenger()) {
            return false;
        }

        if (candidate instanceof VehicleProjectile shot) {
            return shot instanceof RocketEntity missile && missile.isInterceptable()
                    && !missile.wasFiredBy(this.vehicle);
        }

        if (candidate instanceof CountermeasureEntity) {
            return false;
        }

        if (candidate instanceof VehicleEntityBase machine) {
            return !machine.isWrecked();
        }

        return !(candidate instanceof Player player) || !player.isSpectator();
    }

    /** 照準線からの角度（度）。右が正、水平面で測る。 */
    private static float bearing(Vec3 gap, Vec3 along, Vec3 right) {
        return (float) Mth.wrapDegrees(Math.toDegrees(
                Math.atan2(gap.x * right.x + gap.z * right.z, gap.x * along.x + gap.z * along.z)));
    }

    /** 世界の方位（度）。Minecraft の向きと同じく南（+z）が 0、西（-x）が 90。 */
    private static float worldAzimuth(Vec3 gap) {
        return (float) Mth.wrapDegrees(Math.toDegrees(Math.atan2(-gap.x, gap.z)));
    }

    /** 上下成分を抜いた進行方位だけ。 */
    private static Vec3 flat(Vec3 direction) {
        Vec3 level = new Vec3(direction.x, 0.0, direction.z);

        return level.lengthSqr() < 1.0E-8 ? new Vec3(0.0, 0.0, 1.0) : level.normalize();
    }

    @Nullable
    private ServerPlayer crew() {
        return this.vehicle.getAviator() instanceof ServerPlayer player ? player : null;
    }
}
