import com.ashvehicles.weapon.ModuleHit;

/** java -ea -cp neoforge/build/classes/java/main dev/tool/armour/Check.java */
public class Check {
    public static void main(String[] args) {
        assert ModuleHit.pick(ModuleHit.Place.HULL, 0.0, 0.8, 0.1, 1.0, 0.5) == ModuleHit.TRACK;
        assert ModuleHit.pick(ModuleHit.Place.HULL, -0.8, 0.0, 0.5, 1.0, 0.5) == ModuleHit.ENGINE;
        assert ModuleHit.ammo(0.0, 1.2, 0.0, 1.6) : "hull stowage";
        assert ModuleHit.ammo(0.0, 2.0, -1.2, 1.6) : "bustle";
        assert !ModuleHit.ammo(0.0, 2.0, 1.0, 1.6) : "turret face";
        assert !ModuleHit.ammo(0.0, 1.2, 3.0, 1.6) : "glacis";
        assert ModuleHit.pick(ModuleHit.Place.TURRET, 0.0, 0.0, 0.8, 1.0, 0.2) == ModuleHit.TURRET;
        assert ModuleHit.pick(ModuleHit.Place.GUN, 0.0, 0.0, 0.8, 1.0, 0.2) == ModuleHit.GUN;
        // 軽い打撃はほとんど何も壊さない。
        assert ModuleHit.pick(ModuleHit.Place.TURRET, 0.0, 0.0, 0.8, 0.05, 0.5) == 0;
        System.out.println("ok");
    }
}
