import com.ashvehicles.vehicle.CarrierLayout;
import com.ashvehicles.vehicle.CarrierLayout.Line;
import com.ashvehicles.vehicle.CarrierLayout.Platform;

/** 甲板の寸法表の検算。python dev/tool/cvn73/deck.py --check が走らせる。 */
public final class CarrierLayoutCheck {
    public static void main(String[] args) {
        for (int i = 0; i < 4; i++) {
            Line cat = CarrierLayout.CATAPULTS[i];
            double x = cat.x0() + cat.dirX() * 10.0;
            double z = cat.z0() + cat.dirZ() * 10.0;
            check(CarrierLayout.shuttleAt(cat.x0() + 1.0, cat.z0() - 1.0, cat.dirX(), cat.dirZ()) == i, "shuttle " + i);
            check(CarrierLayout.shuttleAt(cat.x0(), cat.z0(), -cat.dirX(), -cat.dirZ()) < 0, "backwards on " + i);
            check(CarrierLayout.shuttleAt(x, z, cat.dirX(), cat.dirZ()) < 0, "past shuttle " + i);
            check(Math.abs(cat.along(x, z) - 10.0) < 1e-9 && Math.abs(cat.across(x, z)) < 1e-9, "axes " + i);

            Platform lift = CarrierLayout.ELEVATORS[i];
            double midX = (lift.minX() + lift.maxX()) / 2;
            double midZ = (lift.minZ() + lift.maxZ()) / 2;
            check(CarrierLayout.elevatorAt(midX, midZ, 0.0) == i, "elevator " + i);
            check(!lift.overhangs(midX * 2, midZ), "outboard overhang is free " + i);
            check(lift.overhangs(0.0, midZ) && lift.overhangs(midX, midZ + 13.0), "inboard overhang " + i);
        }

        // 着艦帯を走ると4本を艦尾側から順に跨ぐ。1tick の歩幅によらず取りこぼさない。
        Line deck = CarrierLayout.LANDING;
        for (double step : new double[] {0.3, 2.0, 4.0}) {
            int next = 0;
            for (double s = 0.0; s < 120.0; s += step) {
                int hit = CarrierLayout.wireCrossed(deck.x0() + deck.dirX() * s, deck.z0() + deck.dirZ() * s,
                        deck.x0() + deck.dirX() * (s + step), deck.z0() + deck.dirZ() * (s + step));
                if (hit >= 0) {
                    check(hit == next++, "wire order " + hit);
                }
            }
            check(next == 4, "wires crossed " + next + " at step " + step);
        }
        check(CarrierLayout.wireCrossed(0.0, 0.0, 0.0, 3.0) < 0, "no wire amidships");
        System.out.println("carrier layout ok");
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }
}
