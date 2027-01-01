package com.ashvehicles.weapon;

/**
 * 弾が装甲板を抜けたか、板に止められたか。
 *
 * <p>比べるのは2つの厚さだけ。弾が抜ける厚さ（弾側の {@code penetration}）と、弾が入った面の装甲厚（箱の
 * {@code plate}、{@code VehicleShape.Plate} 参照）。抜けた弾はファイルの威力をそのまま渡し、止められた弾は
 * 何も渡さない。
 *
 * <p><b>跳弾とは別の問いで、順番がある。</b> 先に {@link Ricochet} が「そもそも板に入ったか」を角度で
 * 決め、入った弾にだけここが「抜けたか」を厚さで決める。弾かれた弾は威力を渡さないので、ここへは来ない。
 *
 * <p>傾斜は見かけの厚さ（板厚 ÷ cos 入射角）にする（{@link #sloped}）。距離では落とさない。
 */
public final class Penetration {
    /** 板に止められた弾が渡す威力の割合。 */
    public static final float HELD = 0.0F;

    /** 斜めに入った弾が通る厚さ。約 72 度で頭打ち（その先は跳弾の領分）。 */
    public static float sloped(float plate, double cosine) {
        return (float) (plate / Math.max(Math.abs(cosine), 0.3));
    }

    private Penetration() {
    }

    /**
     * その厚さの板を抜けるか。
     *
     * <p>厚さ 0 以下は装甲が無い面で、貫通の数値を持たない弾でも抜ける。だから {@code plate} を1つも書いて
     * いない機体では、どの弾も従来通り全部の威力を渡す。
     */
    public static boolean pierces(WeaponDefinition.Projectile round, float thickness) {
        return thickness <= 0.0F || round.penetration() >= thickness;
    }
}
