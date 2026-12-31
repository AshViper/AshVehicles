"""Eight WW2 tanks and the Merkava: models, definitions, recipes, names and their guns.

    python dev/tool/tanks/build.py F:/AIModel/BBModels        # rewrites the definitions, hit boxes included
    node dev/tool/import/boxes.js tiger_1:vehicle ...            # so run this after it (the ids it prints)
    python dev/tool/tree/build.py
    python dev/tool/reload/build.py

Uses dev/tool/jgsdf/build.py's writer. Speeds are the published ones x 2/3 (blocks/tick x 72 is km/h),
muzzle velocities the real m/s / 20. WW2 guns load the shared tank shells with their own ballistics.
"""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "jgsdf"))
import build as jg  # noqa: E402

AP, HE = "ashvehicles:tank_gun_apfsds", "ashvehicles:tank_gun_he"


def gun(nation, ammo, rps, ap_damage, ap_speed, he_damage, he_speed, explosion, pitch):
    ap = {"damage": ap_damage, "speed": ap_speed, "gravity": 0.0245, "drag": 7e-05, "range": 3000.0,
          "ricochet": 65.0, "tracer": "FFE9B0"}
    he = {"damage": he_damage, "speed": he_speed, "gravity": 0.0245, "drag": 9e-05, "range": 3000.0,
          "explosion": explosion, "ricochet": 0.0, "tracer": "FFC062"}
    return {"nation": nation, "type": "gun", "item": False, "ammo": ammo, "gun_class": "tank_gun",
            "firing": {"rounds_per_second": rps, "automatic": False, "spread": 0.18},
            "projectile": ap, "rounds": {AP: {"projectile": ap}, HE: {"projectile": he}},
            "sound": {"fire": "ashvehicles:weapon.tank", "volume": 2.3, "pitch": pitch}}


# id: (weapon file, en, ja)
GUNS = {
    "88mmkwk36": (gun("de-ww2", 92, 0.14, 125.0, 38.65, 75.0, 41.0, 2.4, 0.85), "8.8cm KwK 36", "8.8cm KwK 36"),
    "75mmkwk42": (gun("de-ww2", 79, 0.16, 130.0, 46.75, 55.0, 35.0, 1.9, 0.95), "7.5cm KwK 42", "7.5cm KwK 42"),
    "85mmzis": (gun("ru", 56, 0.14, 110.0, 39.6, 70.0, 39.6, 2.3, 0.88), "85mm ZiS-S-53", "85mm ZiS-S-53"),
    "76mmzis": (gun("ru", 114, 0.17, 90.0, 33.1, 60.0, 34.0, 2.0, 0.95), "76mm ZiS-5", "76mm ZiS-5"),
    "152mmm10": (gun("ru", 36, 0.06, 150.0, 25.4, 130.0, 21.6, 4.5, 0.7), "152mm M-10T", "152mm M-10T"),
    "75mmm3": (gun("us", 90, 0.2, 80.0, 30.9, 55.0, 23.2, 1.9, 1.0), "75mm M3", "75mm M3"),
    "57mmtype97": (gun("jp", 120, 0.22, 45.0, 17.5, 45.0, 17.5, 1.5, 1.1), "Type 97 57mm Gun", "九七式五糎七戦車砲"),
    "122mmd25": (gun("ru", 28, 0.08, 140.0, 39.75, 100.0, 39.0, 3.4, 0.78), "122mm D-25T", "122mm D-25T"),
}


def tank(source, scale, names, speed, reverse, turret_rate, gun_id, hull, seats, eye, plates, coax=(0.3, 0.0, 0.8),
         wheels=8, mg=False, ammunition=(AP, HE), accel=0.0035, steer=0.9, traverse=None):
    bones = {"turret": "turret", "gun": "barrel"}
    if mg:
        bones["mg"] = "mg"
    cost, health, armour = hull
    return {
        "source": source, "scale": scale, "names": names,
        "model": {"bones": bones, "road_wheels": jg.wheels(wheels), "track": {"link": "track_link"}},
        "powertrain": {"max_speed": speed, "reverse_speed": reverse, "acceleration": accel, "braking": 0.028,
                       "rolling_resistance": 0.003, "steer_rate": steer, "pivot_rate": steer, "grade_resistance": 0.05},
        "suspension": {"climb_height": 1.25, "slope_limit": 31, "settle_rate": 0.25, "grip": 0.9,
                       "travel": 0.25, "stiffness": 0.18, "damping": 0.3, "dive": 2.2, "lean": 2.2},
        "turret": {"traverse_rate": turret_rate, "elevation_rate": turret_rate / 2, "depression": 6, "elevation": 20},
        "gun": gun_id, "ammunition": list(ammunition), "coax": list(coax),
        "hull": {"cost": cost, "health": health, "explosion_power": 4, "armour": armour},
        "seats": seats, "eye": eye,
        "recipe": [("steel_plate", plates[0]), ("armor_plate", plates[1]), ("machine_parts", plates[2]), ("engine", 1)],
    }


# Seats are file pixels, nose -z: driver, then the turret crew.
MACHINES = {
    "tiger_1": tank("tiger1_131", 1.0, ("Tiger I", "ティーガーI"), 0.417, 0.11, 0.55, "88mmkwk36", (190, 400, 3.2),
                    [[8, 14, -30], [6, 24, 8], [6, 23, -6], [-6, 24, 4]], [6, 48, 4], (5, 7, 8), wheels=10),
    "panther": tank("panther_ambush", 1.02, ("Panther", "パンター"), 0.426, 0.04, 0.8, "75mmkwk42", (185, 370, 3.0),
                    [[8, 14, -30], [6, 25, 14], [6, 24, 2], [-6, 25, 8]], [6, 48, 8], (5, 6, 8), wheels=10),
    "m4_sherman": tank("m4sherman_usarmy", 0.99, ("M4 Sherman", "M4 シャーマン"), 0.417, 0.04, 1.2, "75mmm3",
                       (130, 270, 2.0), [[7, 14, -24], [5, 26, 10], [5, 25, -2], [-5, 26, 6]], [5, 49, 8], (4, 4, 6),
                       mg=True),
    "t_34_85": tank("t34_85_soviet", 1.0, ("T-34-85", "T-34-85"), 0.509, 0.1, 1.0, "85mmzis", (150, 300, 2.3),
                    [[7, 12, -28], [-5, 22, 4], [-5, 21, -8], [5, 22, 2]], [-5, 47, -2], (4, 5, 6), wheels=7,
                    accel=0.0045),
    "kv_1": tank("kv1_soviet", 1.05, ("KV-1", "KV-1"), 0.324, 0.07, 0.6, "76mmzis", (160, 390, 3.0),
                 [[0, 12, -30], [-5, 22, 8], [-5, 21, -4], [5, 22, 4]], [-5, 46, 4], (5, 7, 6)),
    "kv_2": tank("kv2_soviet", 1.04, ("KV-2", "KV-2"), 0.26, 0.06, 0.4, "152mmm10", (180, 400, 2.9),
                 [[0, 12, -30], [-6, 30, 10], [-6, 29, -4], [6, 30, 4]], [-6, 57, 4], (5, 8, 6)),
    "chi_ha": tank("chiha_ija", 0.97, ("Type 97 Chi-Ha", "九七式中戦車 チハ"), 0.352, 0.08, 1.0, "57mmtype97",
                   (80, 160, 1.0), [[6, 10, -24], [6, 22, 4], [0, 22, -4]], [6, 40, 2], (3, 2, 4)),
    "churchill": tank("churchill_british", 1.0, ("Churchill", "チャーチル"), 0.222, 0.08, 0.9, "75mmm3",
                      (165, 420, 3.3), [[7, 11, -40], [5, 22, 8], [5, 21, -4], [-5, 22, 4]], [5, 45, 4], (5, 8, 6),
                      wheels=13),
    # Modern: the 120 mm and its own shells.
    "merkava": tank("merkava_idf", 0.96, ("Merkava Mk.4", "メルカバ Mk.4"), 0.593, 0.25, 2.1, "120mm_cannon",
                    (320, 510, 5.9), [[-9, 14, -28], [8, 24, 14], [8, 23, 2], [-8, 24, 10]], [8, 50, 6], (3, 10, 10),
                    mg=True, ammunition=jg.TANK_AMMO, accel=0.0045, steer=1.0),
    # 9.63 m gun forward, 3.78 m wide, 46.5 t, 60 km/h, 4 astern. Three crew: the gun loads itself.
    "t_90m": tank("t90m_russia", 0.99, ("T-90M", "T-90M"), 0.556, 0.046, 1.8, "125mm_cannon", (310, 500, 5.8),
                  [[0, 10, -34], [8, 21, 12], [-8, 21, 12]], [-8, 46, -4], (3, 12, 9), mg=True,
                  ammunition=jg.TANK_AMMO, accel=0.0045, coax=(0.228, 1.089, -1.119)),
    # 9.83 m gun forward, 3.09 m wide, 46 t, 37 km/h. Height without the antennas.
    "is_2": tank("is2_soviet", 1.0, ("IS-2", "IS-2"), 0.343, 0.08, 0.7, "122mmd25", (210, 420, 3.6),
                 [[0, 12, -30], [-6, 23, 8], [-6, 22, -4], [6, 23, 4]], [-6, 49, 4], (6, 9, 7)),
    # 11.55 m gun forward, 3.52 m wide, 62.5 t, 59 km/h. The L30 fires the shared 120 mm.
    "challenger_2": tank("challenger2_olive", 1.02, ("Challenger 2", "チャレンジャー2"), 0.546, 0.25, 2.0,
                         "120mm_cannon", (340, 540, 6.5), [[0, 14, -44], [8, 23, 12], [8, 22, 0], [-8, 23, 8]],
                         [9, 50, 5], (4, 12, 10), ammunition=jg.TANK_AMMO, accel=0.004),
}
MACHINES["is_2"]["height"] = 2.9
MACHINES["challenger_2"]["height"] = 3.0

# No turret: the hull is turned to aim and only the gun elevates. 9 m gun forward, 3.63 m wide, 42 t, 50 km/h.
MACHINES["strv_103"] = tank("strv103_warthunder", 1.0, ("Strv 103", "Strv 103"), 0.463, 0.42, 0.0, "105mm",
                            (250, 420, 4.5), [[-8, 14, 4], [9, 24, 13], [8, 14, 24]], [9, 43, 13], (4, 8, 8),
                            wheels=6, accel=0.0045, steer=1.4)
MACHINES["strv_103"]["model"]["bones"] = {"gun": "barrel"}
MACHINES["strv_103"]["turret"].update(elevation_rate=1.5, depression=10, elevation=12, hull_elevation=True)
MACHINES["strv_103"]["powertrain"]["pivot_rate"] = 1.8
MACHINES["strv_103"]["height"] = 2.4

# 9.87 m gun forward, 3.71 m wide, 56 t, 71 km/h, 38 astern. Three crew: the gun loads itself.
MACHINES["leclerc"] = tank("leclerc_armee", 1.0, ("Leclerc", "ルクレール"), 0.657, 0.35, 2.4, "120mm_cannon",
                           (330, 520, 6.2), [[0, 13, -36], [-8, 23, 10], [8, 23, 10]], [-8, 48, 6], (3, 12, 10),
                           ammunition=jg.TANK_AMMO, accel=0.0055, steer=1.0)
MACHINES["leclerc"]["height"] = 2.9


# The Kord on the remote station, not the tank() default.
MACHINES["t_90m"]["model"]["bones"]["mg"] = "rws_gun"
MACHINES["t_90m"]["coax_gun"] = "kord"
MACHINES["t_90m"]["height"] = 2.9  # the whip antennas would make it 4 blocks tall


def main():
    ids = sys.argv[2:] or list(MACHINES)  # name ids to leave the others (and the guns) alone
    for wid, (doc, _, _) in ({} if sys.argv[2:] else GUNS).items():
        jg.write(os.path.join(jg.DATA, "ashvehicles", "weapon", wid + ".json"), doc)
    for vid in ids:
        jg.build(vid, MACHINES[vid], os.path.join(sys.argv[1], MACHINES[vid]["source"] + ".bbmodel"))
    for code, i in (("en_us", 0), ("ja_jp", 1)):
        entries = [("item.ashvehicles.120mm_cannon", "item.ashvehicles." + w, g[1 + i]) for w, g in GUNS.items() if not sys.argv[2:]]
        for vid, m in reversed([(v, MACHINES[v]) for v in ids]):
            for kind in ("item", "entity"):
                entries.append(("%s.ashvehicles.type81" % kind, "%s.ashvehicles.%s" % (kind, vid), m["names"][i]))
        jg.lang(code, entries)
    print(" ".join(v + ":vehicle" for v in ids))


if __name__ == "__main__":
    main()
