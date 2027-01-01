package com.ashvehicles.client.sound;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;

import javax.annotation.Nullable;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.GroundVehicleEntity;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.EntityBoundSoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;

/**
 * 戦車の主砲の装填音。撃った直後、装填が始まった瞬間に鳴る一発物で、その長さが装填作業そのものを語る。
 *
 * <p><b>送信する物は無い。</b>主砲の装填の残り時間は既に {@code DATA_RELOAD} として同期されており（照準器の
 * 装填表示も後座もそれを読む）、どのクライアントもそれが数え下がるのを見ている。だから砲塔の音
 * （{@link TurretSounds}）と同じく、ここは見えている物を読むだけで鳴らせる。
 *
 * <p><b>鳴らし始めるのは装填が始まった tick。</b>発砲すると残りが装填時間まで跳ね上がる。それを見た tick に
 * 鳴らす——後座（{@code GroundVehicleEntity.getRecoil}）と発砲の煙が「撃った」を読むのと同じ跳ね上がりだ。
 * 録音は装填の始めから流れ、<b>長さが装填時間そのもの</b>なので、鳴り終わる瞬間が「撃てる」になる。
 *
 * <p><b>長さは砲ごとに違う</b>（120mm 6.65 秒、125mm 7.7 秒、28cm 16.65 秒）が、元の録音は1本なので、
 * {@code tool/reload/build.py} が砲ごとに音程を保ったまま伸ばした複製を作り、{@code weapon.<砲>.reload} に
 * 登録してある。<b>主砲の {@code rounds_per_second} を変えたら、あるいは装填の遅い主砲を持つ車両を足したら
 * 打ち直すこと</b>——さもないと音と装填がずれる。複製の無い砲は伸ばしていない {@code reload.default} を鳴らす。
 *
 * <p><b>分割録音。</b>車両の {@code sound.reload} が {@code X} で {@code X.open} があれば、1本の代わりに
 * {@code X.open}（発砲直後）・{@code X.load}（装填の中間）・{@code X.close}（残り {@link #CLOSE_TICKS}）を置く。
 *
 * <p><b>鳴らさない砲。</b>
 * <ul>
 * <li>装填が {@link #MIN_RELOAD_TICKS} より短い砲。機関砲や機銃の「装填」は発射間隔であって誰かの作業では
 *     ない。毎 tick 閉鎖機の音がしたら機関砲の音が壊れる。</li>
 * <li>弾倉が空になった砲。撃った弾が最後の1発なら、装填する弾が無い。</li>
 * <li>牽引砲（{@code hull.crewed}）。装填は人が弾薬を手に持ってクリックする作業で、その瞬間に既に
 *     積み込みの音（{@code weapon.load}）が鳴る。</li>
 * </ul>
 *
 * <p><b>どの録音を使うか。</b>車両ファイルの {@code sound.reload}、無ければ車両名の
 * {@code <namespace>:reload.<vehicle>}、無ければ主砲の兵装名の {@code weapon.<weapon>.reload}、無ければ
 * MOD 同梱の {@code ashvehicles:reload.default}（人力装填の楔式閉鎖機）。自動装填装置の車両に別の音を
 * 与えるのは最初の2つのどちらか。
 */
public final class ReloadSounds {
    /** これより速く次弾が来る砲は、装填ではなく連射なので鳴らさない。2秒。 */
    private static final int MIN_RELOAD_TICKS = 40;
    /** 装填音の大きさ。1 で 16 ブロック先まで届く。車内の作業音なのでそれ以上は要らない。 */
    private static final float VOLUME = 1.0F;
    /** 分割録音の「閉じる」を鳴らす残り tick。閉じる音は1秒で作る。 */
    private static final int CLOSE_TICKS = 20;

    /**
     * このクライアントから見える地上車両と、前回見た装填の残り tick。発砲は残りが前回より増えたことで読む。
     * 同期は毎 tick とは限らないが、数え下がりは減る一方なので、増えたのは発砲以外に無い。
     */
    private static final Map<GroundVehicleEntity, Integer> SEEN = new WeakHashMap<>();

    /** 既に警告した要求済み録音。欠落ファイルについてのログを1行に留めるため。 */
    private static final Set<ResourceLocation> WARNED = new HashSet<>();

    public static void offer(Entity entity) {
        if (entity instanceof GroundVehicleEntity vehicle) {
            SEEN.put(vehicle, vehicle.getReload());
        }
    }

    public static void forget() {
        SEEN.clear();
    }

    public static void tick(Minecraft minecraft) {
        if (SEEN.isEmpty()) {
            return;
        }

        Iterator<Map.Entry<GroundVehicleEntity, Integer>> entries = SEEN.entrySet().iterator();

        while (entries.hasNext()) {
            Map.Entry<GroundVehicleEntity, Integer> entry = entries.next();
            GroundVehicleEntity vehicle = entry.getKey();

            if (vehicle.isRemoved() || vehicle.level() != minecraft.level) {
                entries.remove();

                continue;
            }

            int reload = vehicle.getReload();
            int before = entry.getValue();
            entry.setValue(reload);

            if (!loads(vehicle)) {
                continue;
            }

            SoundManager sounds = minecraft.getSoundManager();
            // 撃った tick は残りが装填時間まで跳ね上がる。
            boolean fired = reload > before;
            ResourceLocation parts = vehicle.getStats().sound().reload()
                    .filter(id -> ModSounds.exists(sounds, part(id, "open")))
                    .orElse(null);

            if (parts == null) {
                ResourceLocation recording = fired ? reloadSound(sounds, vehicle) : null;

                if (recording != null) {
                    play(sounds, vehicle, recording);
                }

                continue;
            }

            // 分割録音。開ける→込める→閉じるを装填の残り tick に合わせて置くので、どの装填時間でも伸縮しない。
            if (fired) {
                play(sounds, vehicle, part(parts, "open"));
            } else if (crossed(before, reload, vehicle.getReloadTicks() / 2)) {
                play(sounds, vehicle, part(parts, "load"));
            } else if (crossed(before, reload, CLOSE_TICKS)) {
                play(sounds, vehicle, part(parts, "close"));
            }
        }
    }

    private static boolean crossed(int before, int now, int mark) {
        return before > mark && now <= mark;
    }

    private static ResourceLocation part(ResourceLocation id, String name) {
        return id.withSuffix("." + name);
    }

    private static void play(SoundManager sounds, GroundVehicleEntity vehicle, ResourceLocation recording) {
        sounds.play(new EntityBoundSoundInstance(
                SoundEvent.createVariableRangeEvent(recording), SoundSource.NEUTRAL, VOLUME,
                0.96F + vehicle.getRandom().nextFloat() * 0.08F, vehicle, vehicle.getRandom().nextLong()));
    }

    /** この砲の装填が、誰かが弾を込める作業かどうか。 */
    private static boolean loads(GroundVehicleEntity vehicle) {
        return !vehicle.isWrecked()
                && !vehicle.isCrewed()
                && vehicle.getRounds() > 0
                && vehicle.getReloadTicks() >= MIN_RELOAD_TICKS;
    }

    /**
     * その車両の主砲の装填音。どのリソースパックも提供しなければ null。鳴らすたびに解決し直すので、
     * リソースパックの変更は再起動なしで反映される。
     */
    @Nullable
    public static ResourceLocation reloadSound(SoundManager sounds, GroundVehicleEntity vehicle) {
        Optional<ResourceLocation> requested = vehicle.getStats().sound().reload();

        if (requested.isPresent()) {
            if (ModSounds.exists(sounds, requested.get())) {
                return requested.get();
            }

            if (WARNED.add(requested.get())) {
                AshVehicles.LOGGER.warn("Vehicle {} asks for reload sound {} which no resource pack provides; looking for another",
                        vehicle.getVehicleId(), requested.get());
            }
        }

        ResourceLocation byVehicle = ModSounds.named(vehicle.getVehicleId(), ModSounds.RELOAD_PREFIX);
        Optional<ResourceLocation> gun = vehicle.getStats().armament().main();

        return gun.isPresent()
                ? ModSounds.firstPresent(sounds, byVehicle,
                        ModSounds.named(gun.get(), ModSounds.WEAPON_PREFIX, ModSounds.RELOAD_ROLE), ModSounds.RELOAD)
                : ModSounds.firstPresent(sounds, byVehicle, ModSounds.RELOAD);
    }

    private ReloadSounds() {
    }
}
