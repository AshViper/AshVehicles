"""Freccia, OF-40, Ariete and Centauro: definitions and recipes from the delivered models, the jgsdf way.

    python dev/tool/italy/build.py F:/AIModel/BBModels
    node dev/tool/import/boxes.js freccia:vehicle of40:vehicle ariete:vehicle centauro:vehicle
    python dev/tool/tree/build.py
"""
import importlib.util
import os
import sys

spec = importlib.util.spec_from_file_location(
    "jgsdf", os.path.join(os.path.dirname(__file__), "..", "jgsdf", "build.py"))
jgsdf = importlib.util.module_from_spec(spec)
spec.loader.exec_module(jgsdf)
wheels = jgsdf.wheels

WHEELED = {"climb_height": 1.0, "slope_limit": 31, "settle_rate": 0.25, "grip": 0.85,
           "travel": 0.32, "stiffness": 0.2, "damping": 0.3, "dive": 3.0, "lean": 4.0}
TRACKED = {"climb_height": 1.25, "slope_limit": 31, "settle_rate": 0.25, "grip": 0.9,
           "travel": 0.3, "stiffness": 0.18, "damping": 0.3, "dive": 2.2, "lean": 2.2}


def drive(speed, reverse, acceleration, steer, pivot):
    return {"max_speed": speed, "reverse_speed": reverse, "acceleration": acceleration, "braking": 0.032,
            "rolling_resistance": 0.003, "steer_rate": steer, "pivot_rate": pivot, "grade_resistance": 0.05}


def turn(traverse, elevation_rate, depression, elevation):
    return {"traverse_rate": traverse, "elevation_rate": elevation_rate, "depression": depression,
            "elevation": elevation}


def hull(cost, health, explosion, armour):
    return {"cost": cost, "health": health, "explosion_power": explosion, "armour": armour}


def recipe(plate, armor, parts, circuit):
    return [("steel_plate", plate), ("armor_plate", armor), ("machine_parts", parts),
            ("circuit_board", circuit), ("engine", 1)]


def wheeled(steered):
    return {"road_wheels": wheels(4), "steered_wheels": steered, "steer_lock": 30}


EIGHT = ["wheel_r1", "wheel_r2", "wheel_l1", "wheel_l2"]

# Speeds are the published ones x 2/3: 105, 60, 65 and 108 km/h.
MACHINES = {
    # 8.0 m long, 2.98 m wide, 28 t. Oerlikon KBA 25 mm: the Bradley's M242 stands in for it.
    "freccia": {
        "source": "freccia_italy", "scale": 0.98, "names": ("VBM Freccia", "フレッチャ歩兵戦闘車"),
        "model": dict({"bones": {"turret": "turret", "gun": "barrel"}}, **wheeled(EIGHT)),
        "powertrain": drive(0.972, 0.3, 0.0065, 2.0, 0), "suspension": WHEELED,
        "turret": turn(3.0, 2.2, 10, 60), "gun": "m242", "ammunition": jgsdf.AUTO_AMMO, "coax": [0.3, 0.0, 0.9],
        "hull": hull(240, 270, 4, 1.7),
        # Driver, commander, gunner, then four dismounts.
        "seats": [[-9, 14, -36], [7, 24, 8], [-7, 24, 8], [-8, 14, 25], [8, 14, 25], [-8, 14, 45], [8, 14, 45]],
        "eye": [-7, 52, 2], "recipe": recipe(4, 4, 9, 3),
    },
    # 9.22 m gun forward, 3.51 m wide, 45.5 t.
    "of40": {
        "source": "of40_uae", "scale": 0.98, "names": ("OF-40 Mk.2", "OF-40 Mk.2"),
        "model": {"bones": {"turret": "turret", "gun": "barrel", "mg": "mg"}, "road_wheels": wheels(9),
                  "track": {"link": "track_link"}},
        "powertrain": drive(0.556, 0.23, 0.0045, 1.0, 1.3), "suspension": TRACKED,
        "turret": turn(2.0, 1.0, 9, 20), "gun": "105mm", "coax": [0.35, 0.05, 1.0],
        "hull": hull(260, 400, 5, 3.8),
        "seats": [[9, 11, -33], [9, 22, 6], [9, 20, -4], [-9, 22, 6]],  # driver, commander, gunner, loader
        "eye": [9, 47, -2], "recipe": recipe(4, 7, 10, 2),
    },
    # 9.67 m gun forward, 3.60 m wide, 54 t.
    "ariete": {
        "source": "ariete_italy", "scale": 1.0, "names": ("C1 Ariete", "C1 アリエテ"),
        "model": {"bones": {"turret": "turret", "gun": "barrel"}, "road_wheels": wheels(9),
                  "track": {"link": "track_link"}},
        "powertrain": drive(0.602, 0.3, 0.0045, 1.0, 1.3), "suspension": TRACKED,
        "turret": turn(2.0, 1.0, 9, 20), "gun": "120mm_cannon", "coax": [0.35, 0.05, 1.0],
        "hull": hull(300, 490, 5, 5.4),
        "seats": [[9, 11, -40], [9, 22, 8], [9, 20, -4], [-9, 22, 6]],
        "eye": [10, 49, -4], "recipe": recipe(3, 9, 10, 3),
    },
    # 8.55 m gun forward, 2.94 m wide, 25 t.
    "centauro": {
        "source": "centauro_italy", "scale": 0.97, "names": ("B1 Centauro", "B1 チェンタウロ"),
        "model": dict({"bones": {"turret": "turret", "gun": "barrel"}}, **wheeled(EIGHT)),
        "powertrain": drive(1.0, 0.35, 0.0065, 2.0, 0), "suspension": WHEELED,
        "turret": turn(2.2, 1.1, 6, 15), "gun": "105mm", "coax": [0.3, 0.0, 0.9],
        "hull": hull(220, 260, 4, 1.7),
        "seats": [[-8, 14, -28], [8, 24, 18], [8, 22, 8], [-8, 24, 18]],
        "eye": [7, 50, 10], "recipe": recipe(3, 5, 9, 2),
    },
}


def main():
    for vid, m in MACHINES.items():
        jgsdf.build(vid, m, os.path.join(sys.argv[1], m["source"] + ".bbmodel"))
        if m["gun"] == "m242":  # an autocannon kicks far less than the tank gun build() assumes
            path = os.path.join(jgsdf.DATA, "ashvehicles", "vehicle", vid + ".json")
            definition = jgsdf.read(path)
            definition["armament"].update(recoil=0.11, recoil_ticks=3)
            jgsdf.write(path, definition)
    for code, i in (("en_us", 0), ("ja_jp", 1)):
        jgsdf.lang(code, [("%s.ashvehicles.type81" % kind, "%s.ashvehicles.%s" % (kind, vid), m["names"][i])
                          for vid, m in reversed(list(MACHINES.items())) for kind in ("item", "entity")])


if __name__ == "__main__":
    main()
