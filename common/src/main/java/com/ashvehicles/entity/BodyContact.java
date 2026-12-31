package com.ashvehicles.entity;

import com.ashvehicles.vehicle.Hitbox;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Vector3d;

/**
 * 機体の箱がブロックに当たった時の剛体の答え。どこに当たったか（点と法線）から、機体の速度と回り方が
 * どう変わるかを衝撃量で解く。
 *
 * <p>世界は動かない（質量無限）ので、機体の質量は約分されて消える。だから質量を1とし、慣性テンソルは
 * 箱の体積を重みにして組む——「どこに重さがあるか」の比だけが要る。主翼の先に当たれば機体は重心の
 * まわりに大きく回り、重心の真正面に当たれば回らずに跳ね返る。
 *
 * <p>単位は全部ゲームの物: 速度はブロック/tick、角速度はラジアン/tick（ワールド座標）、距離はブロック。
 */
final class BodyContact {
    /** 接触1つ。{@code normal} は壁から機体へ向く単位ベクトル。 */
    record Contact(Vec3 point, Vec3 normal) {
    }

    /** 当たりの答え。{@code severity} は接触点が壁へ向かっていた速さ（擦りを一部含む）の最大。 */
    record Response(Vec3 linear, Vec3 angular, double severity) {
    }

    /** 体積の下限。厚みゼロの板の箱が重さゼロにならないように。 */
    private static final double LEAST_VOLUME = 1.0E-3;
    /** 慣性テンソルに足す小さな対角。箱1枚の機体でも逆行列が取れるように（質量1あたり ブロック²）。 */
    private static final double REGULARISE = 0.05;
    /** 箱の点を取る時、この成分未満の軸は面・稜線として中央に取る。{@link Hitbox#support} */
    private static final double FLAT = 0.2;
    /** 当たった相手のブロックを探す時、箱をどれだけ先へ出してみるか（ブロック）。 */
    private static final double PROBE = 0.1;
    /** これより遅く壁へ向かう接触は跳ねない（ブロック/tick）。重力1tickの 0.08 の少し上。 */
    private static final double RESTING = 0.12;

    private static final Direction.Axis[] AXES = Direction.Axis.values();

    private BodyContact() {
    }

    /** 機体の重心と、重心まわりの慣性テンソルの逆。 */
    record Body(Vec3 centre, Matrix3d inverseInertia) {
        static Body of(List<Hitbox> boxes) {
            Vec3 centre = BodyContact.centre(boxes);
            double total = 0.0;
            double[][] inertia = new double[3][3];

            for (Hitbox box : boxes) {
                double mass = volume(box);
                total += mass;

                // 箱自身の軸での主慣性モーメント（中実の直方体）。半長 a,b,c なら m(b²+c²)/3 など。
                double hx = box.half(0);
                double hy = box.half(1);
                double hz = box.half(2);
                double[] principal = {
                        mass * (hy * hy + hz * hz) / 3.0,
                        mass * (hx * hx + hz * hz) / 3.0,
                        mass * (hx * hx + hy * hy) / 3.0
                };

                for (int k = 0; k < 3; k++) {
                    Vec3 a = box.axis(k);
                    double[] v = {a.x, a.y, a.z};

                    for (int i = 0; i < 3; i++) {
                        for (int j = 0; j < 3; j++) {
                            inertia[i][j] += principal[k] * v[i] * v[j];
                        }
                    }
                }

                // 平行軸の定理で重心へ移す。
                Vec3 d = box.centre().subtract(centre);
                double[] dv = {d.x, d.y, d.z};
                double dd = d.lengthSqr();

                for (int i = 0; i < 3; i++) {
                    for (int j = 0; j < 3; j++) {
                        inertia[i][j] += mass * ((i == j ? dd : 0.0) - dv[i] * dv[j]);
                    }
                }
            }

            double scale = total > 0.0 ? 1.0 / total : 0.0;
            // 対称行列なので、行優先か列優先かは答えを変えない。
            Matrix3d matrix = new Matrix3d(
                    inertia[0][0] * scale + REGULARISE, inertia[0][1] * scale, inertia[0][2] * scale,
                    inertia[1][0] * scale, inertia[1][1] * scale + REGULARISE, inertia[1][2] * scale,
                    inertia[2][0] * scale, inertia[2][1] * scale, inertia[2][2] * scale + REGULARISE);

            return new Body(centre, matrix.invert());
        }

        Vec3 inverse(Vec3 torque) {
            Vector3d out = this.inverseInertia.transform(new Vector3d(torque.x, torque.y, torque.z));

            return new Vec3(out.x, out.y, out.z);
        }
    }

    /** 箱の体積を重みにした重心。 */
    static Vec3 centre(List<Hitbox> boxes) {
        Vec3 sum = Vec3.ZERO;
        double total = 0.0;

        for (Hitbox box : boxes) {
            double mass = volume(box);
            sum = sum.add(box.centre().scale(mass));
            total += mass;
        }

        return total > 0.0 ? sum.scale(1.0 / total) : Vec3.ZERO;
    }

    private static double volume(Hitbox box) {
        return Math.max(8.0 * box.half(0) * box.half(1) * box.half(2), LEAST_VOLUME);
    }

    /**
     * 1つの箱が止められた軸ごとに接触を足す。
     *
     * <p>{@code limitToShape} は箱ごとに3軸を順に掃引し、各軸で一番手前で止まった箱が機体の移動を決める。
     * その軸を決めたのがこの箱なら、この箱がそこで壁に触れている。法線はその軸の、移動と逆向き。
     *
     * <p>点は箱がその向きへ一番張り出した所——角で当たれば角、面で当たれば面の中央——を、実際に触れている
     * ブロックの広がりへ寄せた物。主翼の前縁が柱1本に当たったなら、点は前縁の中央ではなく柱の所に来る。
     * そこが機体を回す腕の長さを決める。
     *
     * @param moved   最終的な移動を済ませた位置の箱
     * @param wanted  機体が求めた移動
     * @param stopped この箱だけで掃引した時に許された移動
     * @param allowed 全部の箱をまとめて許された移動
     * @param blocks  箱の周りのブロック
     */
    static void collect(Hitbox moved, Vec3 wanted, Vec3 stopped, Vec3 allowed, List<AABB> blocks,
            List<Contact> out) {
        for (int axis = 0; axis < 3; axis++) {
            double want = component(wanted, axis);
            double got = component(allowed, axis);
            double mine = component(stopped, axis);

            if (Math.abs(got) >= Math.abs(want) - 1.0E-7 || Math.abs(mine) > Math.abs(got) + 1.0E-7) {
                continue;
            }

            Vec3 toward = unit(axis, Math.signum(want));
            Vec3 point = moved.support(toward, FLAT);
            Hitbox probe = moved.move(toward.scale(PROBE));
            AABB touched = null;

            for (AABB block : blocks) {
                if (probe.overlaps(block)) {
                    touched = touched == null ? block : touched.minmax(block);
                }
            }

            if (touched != null) {
                point = clampAcross(point, axis, moved.reach(), touched);
            }

            out.add(new Contact(point, toward.scale(-1.0)));
        }
    }

    /** 法線の軸以外の2軸で、点を「箱の広がり」と「触れたブロックの広がり」の重なりへ寄せる。 */
    private static Vec3 clampAcross(Vec3 point, int normalAxis, AABB box, AABB blocks) {
        double[] p = {point.x, point.y, point.z};

        for (int axis = 0; axis < 3; axis++) {
            if (axis == normalAxis) {
                continue;
            }

            double lo = Math.max(box.min(AXES[axis]),
                    blocks.min(AXES[axis]));
            double hi = Math.min(box.max(AXES[axis]),
                    blocks.max(AXES[axis]));

            if (lo <= hi) {
                p[axis] = Math.max(lo, Math.min(hi, p[axis]));
            }
        }

        return new Vec3(p[0], p[1], p[2]);
    }

    /**
     * 接触の衝撃量を解く。
     *
     * <p>1巡目は反発係数つきで、接触点が壁へ向かう速さが一番大きい物から順に。2巡目は反発無しで、1巡目の
     * 衝撃が別の接触点を壁へ押し込んだ分だけを止める。摩擦はクーロン（法線の衝撃 × 係数まで、接線の滑りを
     * 止める以上には掛けない）。
     *
     * @param velocity    機体の速度（当たる前）
     * @param spin        機体の角速度（ワールド、ラジアン/tick）
     * @param restitution 反発係数
     * @param friction    摩擦係数
     * @param scrape      擦った速さを当たりの強さにどれだけ数えるか
     */
    static Response resolve(Body body, List<Contact> contacts, Vec3 velocity, Vec3 spin,
            double restitution, double friction, double scrape) {
        Vec3 v = velocity;
        Vec3 w = spin;
        double severity = 0.0;

        // 強さは当たる前の速さで測る。解いた後の速さで測ると、先に解いた接触が他の接触の当たりを消してしまう。
        for (Contact contact : contacts) {
            Vec3 r = contact.point().subtract(body.centre());
            Vec3 at = v.add(w.cross(r));
            double closing = at.dot(contact.normal());

            if (closing < 0.0) {
                double slide = at.subtract(contact.normal().scale(closing)).length() * scrape;
                severity = Math.max(severity, Math.sqrt(closing * closing + slide * slide));
            }
        }

        List<Contact> ordered = contacts.stream()
                .sorted((a, b) -> Double.compare(closing(body, a, velocity, spin), closing(body, b, velocity, spin)))
                .toList();

        for (int pass = 0; pass < 2; pass++) {
            for (Contact contact : ordered) {
                Vec3 n = contact.normal();
                Vec3 r = contact.point().subtract(body.centre());
                Vec3 at = v.add(w.cross(r));
                double vn = at.dot(n);

                if (vn >= 0.0) {
                    continue;
                }

                // 置かれているだけの接触（重力1tick分ほどで押し付けているだけ）は跳ねさせない。跳ねさせると
                // 地面に寝た残骸が毎tick小さく跳ね続ける。
                double e = pass == 0 && -vn > RESTING ? restitution : 0.0;

                double normalImpulse = -(1.0 + e) * vn / effective(body, r, n);
                Vec3 impulse = n.scale(normalImpulse);
                Vec3 sliding = at.subtract(n.scale(vn));
                double slide = sliding.length();

                if (slide > 1.0E-6) {
                    Vec3 t = sliding.scale(1.0 / slide);
                    double stop = slide / effective(body, r, t);
                    impulse = impulse.subtract(t.scale(Math.min(friction * normalImpulse, stop)));
                }

                v = v.add(impulse);
                w = w.add(body.inverse(r.cross(impulse)));
            }
        }

        return new Response(v, w, severity);
    }

    /** 接触点が法線の向きに持つ速さ。負なら壁へ向かっている。 */
    private static double closing(Body body, Contact contact, Vec3 v, Vec3 w) {
        return v.add(w.cross(contact.point().subtract(body.centre()))).dot(contact.normal());
    }

    /** 点 r で向き n に単位の衝撃を与えた時の、点の速さの変化の逆数の逆（実効質量の逆）。質量は1。 */
    private static double effective(Body body, Vec3 r, Vec3 n) {
        return 1.0 + body.inverse(r.cross(n)).cross(r).dot(n);
    }

    private static double component(Vec3 v, int axis) {
        return axis == 0 ? v.x : axis == 1 ? v.y : v.z;
    }

    private static Vec3 unit(int axis, double sign) {
        return axis == 0 ? new Vec3(sign, 0.0, 0.0) : axis == 1 ? new Vec3(0.0, sign, 0.0) : new Vec3(0.0, 0.0, sign);
    }
}
