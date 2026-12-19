package com.ashvehicles.sensor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

import com.ashvehicles.entity.RocketEntity;

import net.minecraft.world.level.Level;

/**
 * 今電波を出しているレーダーと、飛んでいる誘導弾の名簿。サーバー専用。
 *
 * <p><b>警戒受信機は空を掃引しない。</b> 聞くのは電波を出している物だけで、それはサーバー全体でも十数台しか
 * ない。だから受信機は箱を問い合わせるのではなくこの名簿を読む——以前は受信機のためにレーダーと同じ大きさの
 * 箱（数km）を掃いていたので、レーダーを持たない攻撃機やヘリも、警戒範囲の分だけ高価な問い合わせを払っていた。
 *
 * <p>弱参照で持つ。外す手順を忘れた物（chunk ごと下ろされた機体、保存されて消えた弾）は放っておいても
 * 消え、読む側は生きているかを毎回確かめる。
 */
public final class Emitters {
    private static final Set<Sensors> RADIATING = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<RocketEntity> MISSILES = Collections.newSetFromMap(new WeakHashMap<>());

    private Emitters() {
    }

    /** そのレーダーが電波を出し始めた・やめた。 */
    static void radiating(Sensors sensors, boolean on) {
        if (on) {
            RADIATING.add(sensors);
        } else {
            RADIATING.remove(sensors);
        }
    }

    /** そのワールドで今電波を出しているレーダー。 */
    static List<Sensors> radiating(Level level) {
        List<Sensors> found = new ArrayList<>();

        RADIATING.removeIf(sensors -> !sensors.live());

        for (Sensors sensors : RADIATING) {
            if (sensors.level() == level) {
                found.add(sensors);
            }
        }

        return found;
    }

    /** 誘導弾が飛び始めた。{@code RocketEntity} が最初の誘導の tick に呼ぶ。 */
    public static void inFlight(RocketEntity missile) {
        MISSILES.add(missile);
    }

    /** そのワールドで飛んでいる誘導弾。 */
    static List<RocketEntity> missiles(Level level) {
        List<RocketEntity> found = new ArrayList<>();

        MISSILES.removeIf(missile -> missile.isRemoved() || !missile.isAlive());

        for (RocketEntity missile : MISSILES) {
            if (missile.level() == level) {
                found.add(missile);
            }
        }

        return found;
    }
}
