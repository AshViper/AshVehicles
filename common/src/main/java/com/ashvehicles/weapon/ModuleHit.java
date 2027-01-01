package com.ashvehicles.weapon;

/**
 * 貫通した打撃が車内のどのモジュールに当たったか。箱の名前は当てにならないので、当たった箱の載る場所と
 * 車体の中の位置だけで決める。
 */
public final class ModuleHit {
    public static final int ENGINE = 1;
    public static final int TRACK = 2;
    public static final int GUN = 4;
    public static final int TURRET = 8;
    /** 弾薬庫。壊れるのではなく誘爆して撃破になるので、状態には残らない。{@link #ammo} で決める。 */
    public static final int AMMO = 16;
    /** 切れた履帯が右側（{@link #TRACK} に添える、見た目用）。 */
    public static final int RIGHT = 32;

    /** 箱の載る場所。 */
    public enum Place {
        HULL, TURRET, GUN
    }

    private ModuleHit() {
    }

    /** 貫通した弾が車内を進む長さ（ブロック）。側面からは中心に届き、車首や車尾からは弾薬庫に届かない。 */
    public static final double REACH = 2.0;

    /**
     * その点が弾薬庫の中か。砲塔リングの下の車体中央（搭載弾）と、砲塔の後ろの張り出し（即用弾）の2か所。
     *
     * @param x 中心線からの左右（ブロック）
     * @param y 接地面からの高さ
     * @param z 砲塔リングからの前後。前が正
     * @param ring 砲塔リングの高さ
     */
    public static boolean ammo(double x, double y, double z, double ring) {
        if (Math.abs(x) > 0.9) {
            return false;
        }

        boolean stowage = y > ring * 0.5 && y <= ring && Math.abs(z) < 1.0;
        boolean bustle = y > ring && y < ring + 1.0 && z < -0.7 && z > -2.5;

        return stowage || bustle;
    }

    /**
     * @param forward 車体の前後位置。-1 が車尾、1 が車首
     * @param side 中心線からの左右の離れ。0 から 1
     * @param height 接地面からの高さ。0 から 1
     * @param weight この打撃の重さ。最大耐久の 15% 以上で 1
     * @param roll 0 以上 1 未満の乱数
     * @return 壊れたモジュール。何も壊れなければ 0
     */
    public static int pick(Place place, double forward, double side, double height, double weight, double roll) {
        double odds = roll / Math.max(Math.min(weight, 1.0), 1.0E-6);

        return switch (place) {
            case GUN -> odds < 0.5 ? GUN : 0;
            case TURRET -> odds < 0.3 ? TURRET : odds < 0.45 ? GUN : 0;
            case HULL -> {
                if (side > 0.6 && height < 0.35) {
                    yield odds < 0.7 ? TRACK : 0;
                }

                yield forward < -0.33 && odds < 0.6 ? ENGINE : 0;
            }
        };
    }
}
