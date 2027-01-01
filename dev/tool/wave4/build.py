"""ADATS, A7V, the 8.8 cm Flak and the BMP-1TS: models, definitions, recipes, names and their weapons.

    python dev/tool/wave4/build.py F:/AIModel/BBModels          # rewrites the definitions, hit boxes included
    node dev/tool/import/boxes.js adats:vehicle a7v:vehicle flak_88:vehicle bmp_1ts:vehicle
    python dev/tool/tree/build.py

Uses the writers of dev/tool/jgsdf, tanks and heavy. Speeds are the published ones x 2/3.
The Barrier missile is the Ataka's numbers and the Flak fires the KwK 36's rounds.
"""
import os
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "jgsdf"))
import importlib.util  # noqa: E402

import build as jg  # noqa: E402


def load(folder):
    spec = importlib.util.spec_from_file_location(folder + "_build", os.path.join(HERE, "..", folder, "build.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


tanks, heavy = load("tanks"), load("heavy")
DEFS = os.path.join(jg.DATA, "ashvehicles")

# 57 mm Maxim-Nordenfelt, 487 m/s. ZTM-1 (2A72), 330 rpm, 960 m/s.
NORDENFELT = tanks.gun("de-ww2", 180, 0.3, 35.0, 24.35, 40.0, 20.0, 1.4, 1.15)
ZTM1 = heavy.auto("ru", 500, 5.5, 9.0, 48.0, 1.0)

# ADATS: laser beam rider, Mach 3, 10 km (1000 x 10^0.35 blocks), against aircraft and armour.
ADATS = {
    "type": "missile", "nation": "us", "pylon": False, "ammo": 8, "mass": 51,
    "firing": {"rounds_per_second": 0.5, "spread": 0.0, "salvo": 1},
    "projectile": {"damage": 220.0, "speed": 3.0, "thrust": 1.0, "burn_ticks": 56, "spool_ticks": 6,
                   "top_speed": 51.0, "gravity": 0.00025, "range": 0, "explosion": 2.8, "tracer": "FFE0A0",
                   "trail": {"colour": "FFFFFF", "exhaust": "FFFFFF", "density": 2.0, "size": 0.9},
                   "drag": 0.00116},
    "guidance": {"turn_rate": 7.0, "lock_angle": 15.0, "lock_range": 2240.0, "lock_ticks": 8,
                 "track_angle": 90.0, "proximity": 3.0, "arm_ticks": 8, "reacquire_ticks": 0, "seeker": "beam"},
    "sound": {"volume": 2.2, "pitch": 1.1},
}

WEAPONS = {  # id: (file, en, ja)
    "57mmnordenfelt": (NORDENFELT, "57mm Maxim-Nordenfelt", "57mm マキシム・ノルデンフェルト砲"),
    "2a72": (ZTM1, "30mm ZTM-1 (2A72)", "30mm ZTM-1 (2A72) 機関砲"),
    "adatsmissile": (ADATS, "ADATS Missile", "ADATS ミサイル"),
}

# The missile round's crafting materials, the 57E6's.
ROUND = [("steel_plate", 2), ("seeker", 1), ("rocket_motor", 1), ("high_explosive", 1), ("fuze", 1)]


def machine(vid, m, source):
    jg.build(vid, m, source)
    path = os.path.join(DEFS, "vehicle", vid + ".json")
    return path, jg.read(path)


def at(scale, x, y, z):
    return [round(x * scale / 16, 3), round(y * scale / 16, 3), round(-z * scale / 16 + 0.0, 3)]


def adats(source):
    m = tanks.tank("", 0.94, ("ADATS", "ADATS 対空対戦車ミサイル"), 0.593, 0.1, 4.0, "", (240, 260, 1.0),
                   [[-9, 14, -28], [0, 20, 6], [0, 20, 18]], [-6, 50, -20], (6, 3, 7), wheels=7,
                   accel=0.0055, steer=1.4)
    m["model"].update(bones={"turret": "turret", "gun": "launcher"}, propellers=["radar"], propeller_axis="y")
    m["turret"].update(elevation_rate=2.5, depression=10, elevation=75)
    m["radar"] = jg.radar(25000)
    m["recipe"] = m["recipe"] + [("circuit_board", 3), ("avionics", 4)]
    path, doc = machine("adats", m, source)
    del doc["coaxial"]
    t = doc["armament"]["trunnion"]
    doc["armament"] = {"trunnion": t, "barrel_length": 0, "recoil": 0}
    # Four tubes a side, muzzle end. The inner ones are filled last, so they are fired first.
    mounts = [at(0.94, side * x, y, -26.4) for x in (17.7, 12.5) for y in (38.3, 43.4) for side in (1, -1)]
    doc["launcher"] = {"missile": "ashvehicles:adatsmissile", "rail": mounts[0], "mounts": mounts}
    jg.write(path, doc)


def bmp(source):
    m = tanks.tank("", 1.0, ("BMP-1TS", "BMP-1TS"), 0.602, 0.1, 2.0, "2a72", (200, 250, 1.2),
                   [[-9, 14, -30], [-6, 22, 10], [6, 22, 10]], [6, 46, 4], (6, 3, 7), coax=(0.25, 0.0, 0.8),
                   wheels=8, accel=0.0055, steer=1.4, ammunition=jg.AUTO_AMMO)
    m["turret"].update(depression=5, elevation=60, elevation_rate=1.5)
    # The first and last wheels are the drive sprocket and idler; the rollers turn with the track.
    path, doc = machine("bmp_1ts", m, source)
    mounts = [at(1.0, x, 35.4, -11.6) for x in (18.2, -18.2)]
    doc["launcher"] = {"missile": "ashvehicles:ataka", "rail": mounts[0], "mounts": mounts}
    jg.write(path, doc)


def a7v(source):
    k = 0.98
    m = tanks.tank("", k, ("A7V", "A7V 突撃戦車"), 0.139, 0.1, 0.8, "57mmnordenfelt", (150, 260, 1.2),
                   [[0, 26, -4]], [0, 52, -8], (8, 5, 6), wheels=17, accel=0.0025, steer=0.6)
    m["model"]["bones"] = {"turret": "turret", "gun": "barrel"}
    path, doc = machine("a7v", m, source)
    del doc["coaxial"]
    # No driver's turret: every gun has its own gunner, and an empty station is the driver's.
    doc["model"]["bones"] = {}
    doc["turret"] = {"traverse_rate": 0, "elevation_rate": 0}
    doc["armament"] = {}

    stations = [{"name": "57mm", "seat": 1, "weapon": "ashvehicles:57mmnordenfelt",
                 "ring": at(k, 0, 31, -52), "trunnion": at(k, 0, 31, -57), "barrel_length": round(11.8 * k / 16, 3),
                 "traverse": 25, "elevation": 20, "depression": 20, "traverse_rate": 0.8,
                 "model": {"bone": "turret", "gun": "barrel"},
                 "ammunition": ["ashvehicles:tank_gun_he", "ashvehicles:tank_gun_apfsds"]}]
    seats = [[0, 26, -4], [0, 16, -42]]
    # bone, pivot x, z, where it was modelled pointing (degrees, positive to the right), barrel pixels
    guns = [("MG_R1", 19.5, -25, 90, 9.9), ("MG_R2", 19.5, 24, 90, 9.9), ("MG_L1", -19.5, -25, -90, 9.9),
            ("MG_L2", -19.5, 24, -90, 9.9), ("MG_BR", 10.7, 53.2, 180, 9.9), ("MG_BL", -10.7, 53.2, 180, 9.9)]
    for bone, x, z, bearing, length in guns:
        pivot = at(k, x, 33 if "B" not in bone else 30.4, z)
        stations.append({"name": bone, "seat": len(seats), "weapon": "ashvehicles:mg3", "ring": pivot,
                         "trunnion": pivot, "barrel_length": round(length * k / 16, 3), "bearing": bearing,
                         "traverse": 45, "elevation": 20, "depression": 15, "traverse_rate": 3.0,
                         "elevation_rate": 2.0, "model": {"bone": bone, "rest": bearing},
                         "ammunition": jg.MG_AMMO})
        seats.append([x * 0.55, 16, z * 0.8])
    doc["turrets"] = stations
    doc["hull"]["seats"] = [at(k, *s) for s in seats]
    jg.write(path, doc)


def flak(source):
    shutil.copyfile(source, os.path.join(jg.ASSETS, "bbmodel", "entity", "flak_88.bbmodel"))
    base = jg.read(os.path.join(DEFS, "vehicle", "d_30.json"))
    base["hitbox"] = {"width": 5.1, "height": 2.4, "tracking_range": 10, "boxes": []}
    base["model"] = {"scale": 1.0, "bones": {"turret": "turret", "gun": "barrel"}}
    base["suspension"].update(contact_length=5.9, contact_width=5.0)
    base["turret"] = {"traverse_rate": 1.6, "elevation_rate": 1.2, "depression": 3, "elevation": 85,
                      "ring": at(1.0, 0, 16, 0)}
    base["armament"] = {"main": "ashvehicles:88mmkwk36",
                        "ammunition": ["ashvehicles:tank_gun_apfsds", "ashvehicles:tank_gun_he"],
                        "trunnion": at(1.0, 0, 26, 0), "barrel_length": round(58.15 / 16, 3),
                        "recoil": 0.55, "recoil_ticks": 14}
    base["hull"].update(mass=7400, cost=200, health=110)
    base["hull"]["handles"] = {"traverse": {"at": at(1.0, 9, 23, 4), "mount": "turret"},
                               "elevate": {"at": at(1.0, -9, 23, 4), "mount": "gun"}}
    base["camera"] = {"pos": [0.0, 3.0, -9.0], "tilt": 12, "cockpit": at(1.0, 8.5, 29, 6)}
    jg.write(os.path.join(DEFS, "vehicle", "flak_88.json"), base)
    jg.write(os.path.join(jg.DATA, "recipe", "flak_88.json"), {
        "type": "ashvehicles:vehicle_crafting", "group": "ashvehicles_vehicle",
        "materials": [{"item": "ashvehicles:" + i, "count": n}
                      for i, n in (("steel_plate", 6), ("armor_plate", 2), ("machine_parts", 6))],
        "result": {"count": 1, "id": "ashvehicles:flak_88"}})


BUILD = {  # id: (writer, delivered file, en, ja)
    "adats": (adats, "adats_canada", "ADATS", "ADATS 地対空ミサイル車両"),
    "a7v": (a7v, "a7v_wotan", "A7V", "A7V 突撃戦車"),
    "flak_88": (flak, "flak88_grey", "8.8cm Flak 36", "8.8cm 高射砲 Flak 36"),
    "bmp_1ts": (bmp, "bmp1ts_ukraine", "BMP-1TS", "BMP-1TS"),
}


def main():
    for wid, (doc, _, _) in WEAPONS.items():
        jg.write(os.path.join(DEFS, "weapon", wid + ".json"), doc)
    jg.write(os.path.join(jg.DATA, "recipe", "adatsmissile.json"), {
        "type": "ashvehicles:vehicle_crafting", "group": "ashvehicles_ammo", "tab": "ammo",
        "materials": [{"item": "ashvehicles:" + i, "count": n} for i, n in ROUND],
        "result": {"count": 1, "id": "ashvehicles:adatsmissile"}})
    for vid, (writer, source, _, _) in BUILD.items():
        writer(os.path.join(sys.argv[1], source + ".bbmodel"))
    for code, i in (("en_us", 0), ("ja_jp", 1)):
        entries = [("item.ashvehicles.120mm_cannon", "item.ashvehicles." + w, v[1 + i]) for w, v in WEAPONS.items()]
        for vid, v in reversed(list(BUILD.items())):
            for kind in ("item", "entity"):
                entries.append(("%s.ashvehicles.type81" % kind, "%s.ashvehicles.%s" % (kind, vid), v[2 + i]))
        jg.lang(code, entries)


if __name__ == "__main__":
    main()
