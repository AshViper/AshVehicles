package com.ashvehicles.vehicle;

/**
 * 空母の飛行甲板の寸法。カタパルト・制動索・エレベーターが共用する。x は右舷、z は艦首、y は喫水線の原点から
 * （定義ファイルの箱と同じ）。甲板の絵に描いてある線から測った値で、{@code dev/tool/cvn73/deck.py} の模型と揃える。
 *
 * <p>shortcut: CVN-73 の決め打ち。2隻目の空母が来たら定義ファイルへ移す。
 */
public final class CarrierLayout {
    /** この甲板を持つ艦の id。 */
    public static final String SHIP = "cvn73";

    public static final double DECK = 19.2;
    /** エレベーターの下り幅。格納庫の床（7.0）まで。 */
    public static final float ELEVATOR_TRAVEL = 12.2F;
    public static final int ELEVATOR_TICKS = 200;

    /** 甲板に引いた線。始点から終点へ。 */
    public record Line(double x0, double z0, double x1, double z1) {
        public double length() {
            return Math.hypot(this.x1 - this.x0, this.z1 - this.z0);
        }

        public double dirX() {
            return (this.x1 - this.x0) / this.length();
        }

        public double dirZ() {
            return (this.z1 - this.z0) / this.length();
        }

        /** 始点から線に沿った距離。 */
        public double along(double x, double z) {
            return (x - this.x0) * this.dirX() + (z - this.z0) * this.dirZ();
        }

        /** 線から右へ外れた距離。 */
        public double across(double x, double z) {
            return (x - this.x0) * this.dirZ() - (z - this.z0) * this.dirX();
        }
    }

    /** エレベーターの床。 */
    public record Platform(double minX, double minZ, double maxX, double maxZ) {
        public boolean contains(double x, double z, double margin) {
            return x > this.minX - margin && x < this.maxX + margin && z > this.minZ - margin && z < this.maxZ + margin;
        }

        /** 床から甲板の側へはみ出すか。舷外への張り出しは何にも当たらないので数えない。 */
        public boolean overhangs(double x, double z) {
            return z < this.minZ || z > this.maxZ || (this.minX > 0.0 ? x < this.minX : x > this.maxX);
        }
    }

    /** 艦首の2本と左舷の2本。始点はシャトルの待機位置で、ディフレクターに機体が乗らないだけ前。 */
    public static final Line[] CATAPULTS = {
            new Line(10.46, 59.19, 6.3, 150.0),
            new Line(3.49, 54.15, -4.5, 146.1),
            new Line(-15.15, -14.93, -26.7, 69.2),
            new Line(-27.12, -22.89, -36.7, 59.2),
    };

    /** 制動索。艦尾の側から順に、右舷の滑車から左舷の滑車へ。 */
    public static final Line[] WIRES = {
            new Line(15.6, -104.4, -18.5, -109.3),
            new Line(13.8, -92.6, -20.2, -97.5),
            new Line(12.0, -80.7, -22.0, -85.7),
            new Line(10.25, -68.8, -23.75, -73.8),
    };

    /** 着艦帯の中心線。艦尾から左舷の艦首側へ 8.5 度振れている。 */
    public static final Line LANDING = new Line(7.3, -165.6, -27.5, 67.9);

    public static final Platform[] ELEVATORS = {
            new Platform(21.1, 5.2, 36.9, 29.0),
            new Platform(21.1, -40.3, 36.9, -16.5),
            new Platform(21.1, -112.8, 36.9, -89.0),
            new Platform(-35.9, -119.3, -21.1, -95.5),
    };

    /** 機体の原点からフックまで。 */
    public static final double HOOK_BEHIND = 4.0;
    /** 前輪がシャトルに触れたとみなす距離。 */
    private static final double SHUTTLE_REACH = 1.5;
    /** 掴める機首のずれ（45 度）。掴んだ後に揃える。 */
    private static final double SHUTTLE_HEADING = 0.7;

    private CarrierLayout() {
    }

    /** 前輪（wheelX, wheelZ）がシャトルに触れているカタパルトの番号。無ければ −1。 */
    public static int shuttleAt(double wheelX, double wheelZ, double headingX, double headingZ) {
        for (int i = 0; i < CATAPULTS.length; i++) {
            Line line = CATAPULTS[i];

            if (Math.abs(line.along(wheelX, wheelZ)) < SHUTTLE_REACH && Math.abs(line.across(wheelX, wheelZ)) < SHUTTLE_REACH
                    && headingX * line.dirX() + headingZ * line.dirZ() > SHUTTLE_HEADING) {
                return i;
            }
        }

        return -1;
    }

    /** この tick に (x, z) から (toX, toZ) へ動くフックが跨いだ制動索。無ければ −1。 */
    public static int wireCrossed(double x, double z, double toX, double toZ) {
        for (int i = 0; i < WIRES.length; i++) {
            Line wire = WIRES[i];
            double before = wire.across(x, z);
            double after = wire.across(toX, toZ);
            double along = wire.along(toX, toZ);

            // 線は右舷から左舷へ引いてあるので、艦首の側が across の正。
            if (before < 0.0 && after >= 0.0 && along > 0.0 && along < wire.length()) {
                return i;
            }
        }

        return -1;
    }

    /** この点のエレベーター。無ければ −1。 */
    public static int elevatorAt(double x, double z, double margin) {
        for (int i = 0; i < ELEVATORS.length; i++) {
            if (ELEVATORS[i].contains(x, z, margin)) {
                return i;
            }
        }

        return -1;
    }
}
