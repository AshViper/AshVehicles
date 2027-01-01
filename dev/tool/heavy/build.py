"""FV721 Fox, Maus, Jagdtiger and the BMPT: models, definitions, recipes, names and their guns.

    python dev/tool/heavy/build.py F:/AIModel/BBModels          # rewrites the definitions, hit boxes included
    node dev/tool/import/boxes.js fv721:vehicle maus:vehicle jagdtiger:vehicle bmpt:vehicle
    python dev/tool/tree/build.py
    python dev/tool/reload/build.py --missing

Uses the writers of dev/tool/jgsdf and dev/tool/tanks. Speeds are the published ones x 2/3.
"""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "tanks"))
sys.path.insert(0, os.path.join(HERE, "..", "jgsdf"))
import importlib.util  # noqa: E402

import build as jg  # noqa: E402

_spec = importlib.util.spec_from_file_location("tanks_build", os.path.join(HERE, "..", "tanks", "build.py"))
tanks = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(tanks)


def auto(nation, ammo, rps, damage, speed, pitch, **extra):
    doc = {"nation": nation, "type": "gun", "item": False, "ammo": ammo, "gun_class": "autocannon",
           "firing": {"rounds_per_second": rps, "spread": 0.3},
           "projectile": {"damage": damage, "speed": speed, "gravity": 0.0245, "drag": 3e-04, "range": 3000.0,
                          "ricochet": 30.0, "tracer": "FFD27A"},
           "sound": {"volume": 1.8, "pitch": pitch}}
    doc["firing"].update(extra)
    return doc


GRENADE = auto("ru", 300, 5.0, 6.0, 9.25, 0.7)
GRENADE["firing"]["spread"] = 1.2
GRENADE["projectile"].update(explosion=1.2, ricochet=0.0, range=1700.0)

# id: (weapon file, en, ja)
GUNS = {
    # PaK 44 / KwK 44. Its own id: the P-1000 loads the modern rounds into 128mmkwk44.
    "128mmpak44": (tanks.gun("de-ww2", 40, 0.07, 240.0, 46.0, 90.0, 37.5, 3.4, 0.72), "12.8cm PaK 44",
                   "12.8cm PaK 44"),
    # 2A42 x2, 550 rpm each, 960 m/s.
    "2a42": (auto("ru", 850, 9.17, 9.0, 48.0, 1.0, salvo=2, salvo_spread=0.3), "Twin 30mm 2A42",
             "30mm 2A42 連装機関砲"),
    # 90 rpm, 1070 m/s, fed by hand in clips.
    "rarden30": (auto("gb", 99, 1.5, 16.0, 53.5, 0.9), "30mm RARDEN", "30mm RARDEN 機関砲"),
    "ags17": (GRENADE, "AGS-17 Grenade Launcher", "AGS-17 自動擲弾銃"),
}

# Seats are file pixels, nose -z: driver, then the turret crew.
# 5.08 m gun forward, 2.13 m wide, 6.1 t, 104 km/h. Four wheels, three crew.
fox = tanks.tank("fv721_british", 0.95, ("FV721 Fox", "FV721 フォックス"), 0.963, 0.4, 2.2, "rarden30",
                 (110, 160, 1.0), [[0, 10, -18], [5, 22, 6], [-5, 22, 6]], [-6, 38, -2], (3, 2, 6),
                 coax=(0.2, 0.0, 0.8), ammunition=jg.AUTO_AMMO, accel=0.008, steer=2.2)
fox["model"] = {"bones": {"turret": "turret", "gun": "barrel"}, "road_wheels": jg.wheels(2),
                "steered_wheels": ["wheel_r1", "wheel_l1"], "steer_lock": 32}
fox["powertrain"].update(pivot_rate=0, braking=0.034)
fox["suspension"].update(climb_height=1.0, grip=0.85, travel=0.32, stiffness=0.2, dive=3.0, lean=4.0)
fox["turret"].update(depression=14, elevation=40)
fox["height"] = 2.2

# 10.2 m gun forward, 3.71 m wide, 188 t, 20 km/h. The 7.5 cm sits beside the 12.8 cm.
maus = tanks.tank("maus_grey", 1.0, ("Panzer VIII Maus", "VIII号戦車 マウス"), 0.185, 0.06, 0.35, "128mmpak44",
                  (480, 900, 9.0), [[-9, 19, -44], [8, 35, 26], [8, 35, 12], [-8, 35, 22]], [8, 57, 20],
                  (8, 24, 12), coax=(0.4, -0.09, 1.75), wheels=14, accel=0.0018, steer=0.55)
maus["coax_gun"] = "75mmkwk42"
maus["turret"].update(depression=7, elevation=23)
maus["height"] = 3.4

# No turret: the hull is turned to aim. 10.65 m gun forward, 3.6 m wide, 72 t, 34 km/h. The MG is in the glacis.
jagdtiger = tanks.tank("jagdtiger_653", 0.96, ("Jagdtiger", "ヤークトティーガー"), 0.315, 0.08, 0.0, "128mmpak44",
                       (320, 620, 8.0), [[-10, 16, -30], [9, 26, 6], [9, 24, -8], [-9, 26, 8]], [9, 52, -8],
                       (6, 16, 8), coax=(0.56, -0.62, 1.83), wheels=11, accel=0.0025, steer=0.7)
jagdtiger["turret"].update(traverse=10, traverse_rate=0.4, elevation_rate=0.6, depression=7, elevation=15)
jagdtiger["powertrain"]["pivot_rate"] = 0.8
jagdtiger["height"] = 2.9

# BMPT: 3.8 m wide, 48 t, 60 km/h. Twin 30 mm, four Ataka, two grenade launchers in the sponsons.
bmpt = tanks.tank("bmpt_russia", 0.95, ("BMPT Terminator", "BMPT ターミネーター"), 0.556, 0.046, 2.4, "2a42",
                  (300, 480, 5.0), [[0, 10, -34], [-8, 21, 12], [8, 21, 12], [18, 16, -24], [-18, 16, -24]],
                  [-8, 46, 4], (2, 15, 10), coax=(0.3, 0.0, 0.9), ammunition=jg.AUTO_AMMO, accel=0.0045)
bmpt["turret"].update(depression=5, elevation=45, elevation_rate=2.0)
bmpt["barrel_x"] = 2.85
bmpt["height"] = 3.0

MACHINES = {"fv721": fox, "maus": maus, "jagdtiger": jagdtiger, "bmpt": bmpt}


def extras(vid):
    """What jg.build() does not write: the BMPT's missiles and grenade launchers."""
    path = os.path.join(jg.DATA, "ashvehicles", "vehicle", vid + ".json")
    doc = jg.read(path)
    k = MACHINES[vid]["scale"] / 16

    def at(x, y, z):
        return [round(x * k, 3), round(y * k, 3), round(-z * k, 3)]

    # Two tubes a side, filled outer pair last so that it is fired first.
    mounts = [at(x, y, 12.5) for y in (37.6, 41.2) for x in (15.5, -15.5)]
    doc["launcher"] = {"missile": "ashvehicles:ataka", "rail": mounts[0], "mounts": mounts}
    doc["turrets"] = [{"name": name, "seat": seat, "weapon": "ashvehicles:ags17", "ring": at(x, 26, -25),
                       "trunnion": at(x, 26, -25), "barrel_length": round(3 * k, 3), "traverse": 15,
                       "elevation": 20, "depression": 5}
                      for name, seat, x in (("ags_right", 3, 22.2), ("ags_left", 4, -22.2))]
    jg.write(path, doc)


def main():
    for wid, (doc, _, _) in GUNS.items():
        jg.write(os.path.join(jg.DATA, "ashvehicles", "weapon", wid + ".json"), doc)
    for vid, m in MACHINES.items():
        jg.build(vid, m, os.path.join(sys.argv[1], m["source"] + ".bbmodel"))
    extras("bmpt")
    for code, i in (("en_us", 0), ("ja_jp", 1)):
        entries = [("item.ashvehicles.120mm_cannon", "item.ashvehicles." + w, g[1 + i]) for w, g in GUNS.items()]
        for vid, m in reversed(list(MACHINES.items())):
            for kind in ("item", "entity"):
                entries.append(("%s.ashvehicles.type81" % kind, "%s.ashvehicles.%s" % (kind, vid), m["names"][i]))
        jg.lang(code, entries)


if __name__ == "__main__":
    main()
