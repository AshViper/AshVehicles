"""Type 16 MCV, Type 90, Type 10, M1A2, Type 87 and Gepard: takes the delivered models in and writes their
definitions, recipes, the 105 mm gun and the twin 35 mm.

    python dev/tool/jgsdf/build.py F:/AIModel/BBModels [id...]  # rewrites the definitions, hit boxes included
    node dev/tool/import/boxes.js type90:vehicle type10:vehicle    # so run this after it, same ids
    python dev/tool/tree/build.py

Nose is -z with no half turn on the root, so definition = (bb.x, bb.y, -bb.z) * scale / 16.
Speeds are the published ones x 2/3 (blocks/tick x 72 is km/h).
"""
import json
import os
import shutil
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
RES = os.path.join(ROOT, "common", "src", "main", "resources")
DATA = os.path.join(RES, "data", "ashvehicles")
ASSETS = os.path.join(RES, "assets", "ashvehicles")

MG_AMMO = ["ashvehicles:machine_gun_ap", "ashvehicles:machine_gun_ball"]
TANK_AMMO = ["ashvehicles:tank_gun_apfsds", "ashvehicles:tank_gun_he", "ashvehicles:tank_gun_heat"]
AUTO_AMMO = ["ashvehicles:autocannon_he", "ashvehicles:autocannon_apfsds", "ashvehicles:autocannon_heat"]


def radar(range_):
    return {"range": range_, "arc": 180, "sweep_ticks": 5, "warning_range": 250000, "elevation": 60,
            "frame_ticks": 20}


def spaag(source, scale, names, speed, radar_range, barrel_x, eye, seats):
    """A twin 35 mm on a tank hull: a gun each side of the turret, a tracking dish that nods and a search dish that spins."""
    wheel_count = 9 if source.startswith("gepard") else 7
    return {
        "source": source, "scale": scale, "names": names,
        "model": {"bones": {"turret": "turret", "gun": "barrel", "mantlet": "radar_track"},
                  "road_wheels": wheels(wheel_count), "track": {"link": "track_link"},
                  "propellers": ["radar_search"], "propeller_axis": "y"},
        "powertrain": {"max_speed": speed, "reverse_speed": 0.23, "acceleration": 0.0045, "braking": 0.03,
                       "rolling_resistance": 0.003, "steer_rate": 1.0, "pivot_rate": 1.3, "grade_resistance": 0.05},
        "suspension": {"climb_height": 1.25, "slope_limit": 31, "settle_rate": 0.25, "grip": 0.9,
                       "travel": 0.3, "stiffness": 0.18, "damping": 0.3, "dive": 2.2, "lean": 2.2},
        "turret": {"traverse_rate": 4.5, "elevation_rate": 2.25, "depression": 5, "elevation": 85},
        "gun": "kda35", "ammunition": AUTO_AMMO, "barrel_x": barrel_x, "radar": radar(radar_range),
        "hull": {"cost": 270, "health": 330, "explosion_power": 4.5, "armour": 2.0},
        "seats": seats, "eye": eye,
        "recipe": [("steel_plate", 7), ("armor_plate", 5), ("machine_parts", 7), ("circuit_board", 3),
                   ("engine", 1), ("avionics", 4)],
    }


def wheels(n):
    return ["wheel_%s%d" % (side, i) for side in "rl" for i in range(1, n + 1)]


# Real: Type 16 8.45 m gun forward, 2.98 m wide, 26 t, 100 km/h. Type 90 9.80 m, 3.43 m wide, 50 t, 70 km/h.
MACHINES = {
    "type16": {
        "source": "type16_jgsdf", "scale": 0.9, "names": ("Type 16 MCV", "16式機動戦闘車"),
        "model": {"bones": {"turret": "turret", "gun": "barrel"}, "road_wheels": wheels(4),
                  "steered_wheels": ["wheel_r1", "wheel_r2", "wheel_l1", "wheel_l2"], "steer_lock": 30},
        "powertrain": {"max_speed": 0.926, "reverse_speed": 0.35, "acceleration": 0.0065, "braking": 0.032,
                       "rolling_resistance": 0.003, "steer_rate": 2.0, "pivot_rate": 0, "grade_resistance": 0.055},
        "suspension": {"climb_height": 1.0, "slope_limit": 31, "settle_rate": 0.25, "grip": 0.85,
                       "travel": 0.32, "stiffness": 0.2, "damping": 0.3, "dive": 3.0, "lean": 4.0},
        "turret": {"traverse_rate": 2.0, "elevation_rate": 1.0, "depression": 6, "elevation": 15},
        "gun": "105mm", "coax": [0.3, 0.0, 0.9],   # from the trunnion, blocks
        "hull": {"cost": 220, "health": 280, "explosion_power": 4, "armour": 1.8},
        # Driver front, then commander and gunner in the turret, loader last. File pixels.
        "seats": [[-8, 14, -38], [8, 24, 4], [-8, 24, 2], [-8, 24, 16]],
        "eye": [-7, 46, -12],
        "recipe": [("steel_plate", 3), ("armor_plate", 5), ("machine_parts", 9), ("circuit_board", 2), ("engine", 1)],
    },
    "type90": {
        "source": "type90_jgsdf", "scale": 0.99, "names": ("Type 90 Tank", "90式戦車"),
        "model": {"bones": {"turret": "turret", "gun": "barrel", "mg": "mg"}, "road_wheels": wheels(8),
                  "track": {"link": "track_link"}},
        "powertrain": {"max_speed": 0.648, "reverse_speed": 0.389, "acceleration": 0.0045, "braking": 0.03,
                       "rolling_resistance": 0.003, "steer_rate": 0.95, "pivot_rate": 1.25, "grade_resistance": 0.05},
        "suspension": {"climb_height": 1.25, "slope_limit": 31, "settle_rate": 0.25, "grip": 0.9,
                       "travel": 0.3, "stiffness": 0.18, "damping": 0.3, "dive": 2.2, "lean": 2.2},
        "turret": {"traverse_rate": 2.0, "elevation_rate": 1.0, "depression": 7, "elevation": 12},
        "gun": "120mm_cannon", "coax": [0.35, 0.05, 1.0],
        "hull": {"cost": 290, "health": 480, "explosion_power": 5, "armour": 5.5},
        "seats": [[8, 11, -45], [9, 22, 4], [-9, 22, 0]],   # three crew: the gun loads itself
        "eye": [-9, 45, -20],
        "recipe": [("steel_plate", 3), ("armor_plate", 9), ("machine_parts", 10), ("circuit_board", 3), ("engine", 1)],
    },
    # 9.42 m gun forward, 3.24 m wide, 44 t, 70 km/h both ways (CVT).
    "type10": {
        "source": "type10_jgsdf", "scale": 1.02, "names": ("Type 10 Tank", "10式戦車"),
        "model": {"bones": {"turret": "turret", "gun": "barrel", "mg": "mg"}, "road_wheels": wheels(7),
                  "track": {"link": "track_link"}},
        "powertrain": {"max_speed": 0.648, "reverse_speed": 0.648, "acceleration": 0.0055, "braking": 0.032,
                       "rolling_resistance": 0.003, "steer_rate": 1.1, "pivot_rate": 1.45, "grade_resistance": 0.05},
        "suspension": {"climb_height": 1.25, "slope_limit": 31, "settle_rate": 0.25, "grip": 0.9,
                       "travel": 0.3, "stiffness": 0.18, "damping": 0.32, "dive": 2.0, "lean": 2.0},
        "turret": {"traverse_rate": 2.4, "elevation_rate": 1.2, "depression": 7, "elevation": 15},
        "gun": "120mm_cannon", "coax": [0.35, 0.05, 1.0],
        "hull": {"cost": 320, "health": 470, "explosion_power": 5, "armour": 5.8},
        "seats": [[0, 10, -38], [9, 21, 8], [-9, 21, 4]],   # three crew, driver on the centreline
        "eye": [-11, 42, -14],
        "recipe": [("steel_plate", 3), ("armor_plate", 9), ("machine_parts", 10), ("circuit_board", 4), ("engine", 1)],
    },
    # 9.77 m gun forward, 3.66 m wide, 62 t, 67 km/h, 40 astern.
    "m1a2": {
        "source": "m1a2_desert", "scale": 1.0, "names": ("M1A2 Abrams", "M1A2 エイブラムス"),
        "model": {"bones": {"turret": "turret", "gun": "barrel", "mg": "mg"}, "road_wheels": wheels(9),
                  "track": {"link": "track_link"}},
        "powertrain": {"max_speed": 0.62, "reverse_speed": 0.37, "acceleration": 0.0045, "braking": 0.03,
                       "rolling_resistance": 0.003, "steer_rate": 1.0, "pivot_rate": 1.3, "grade_resistance": 0.05},
        "suspension": {"climb_height": 1.25, "slope_limit": 31, "settle_rate": 0.25, "grip": 0.9,
                       "travel": 0.3, "stiffness": 0.18, "damping": 0.3, "dive": 2.2, "lean": 2.2},
        "turret": {"traverse_rate": 2.1, "elevation_rate": 1.1, "depression": 10, "elevation": 20},
        "gun": "120mm_cannon", "coax": [0.35, 0.05, 1.0],
        "hull": {"cost": 320, "health": 520, "explosion_power": 5, "armour": 6.0},
        "seats": [[0, 10, -40], [9, 22, 8], [9, 20, -4], [-9, 22, 6]],   # driver, commander, gunner, loader
        "eye": [9, 47, -6],
        "recipe": [("steel_plate", 3), ("armor_plate", 10), ("machine_parts", 10), ("circuit_board", 4), ("engine", 1)],
    },
    # 7.99 m guns forward, 3.18 m wide, 38 t, 53 km/h.
    "type87": spaag("type87_jgsdf", 1.0, ("Type 87 SPAAG", "87式自走高射機関砲"), 0.491, 20000, 13.95,
                    [8, 49, -4], [[8, 11, -38], [8, 24, 0], [-8, 24, 0]]),
    # 7.68 m guns forward, 3.71 m wide, 47.5 t, 65 km/h.
    "gepard": spaag("gepard_bundeswehr", 1.05, ("Gepard", "ゲパルト"), 0.602, 15000, 14.4,
                    [8, 48, -4], [[8, 11, -30], [8, 24, 4], [-8, 24, 4]]),
}

# Oerlikon KDA x2: 550 rpm a gun, 1175 m/s (blocks/tick x 20), 680 rounds.
GUN_35 = {
    "nation": "de", "type": "gun", "item": False, "ammo": 680, "gun_class": "autocannon",
    "firing": {"rounds_per_second": 9.17, "salvo": 2, "salvo_spread": 0.3, "spread": 0.45},
    "projectile": {"damage": 9.0, "speed": 58.75, "gravity": 0.0245, "drag": 3.0e-04, "range": 4000.0,
                   "ricochet": 32.0, "tracer": "FFD27A"},
    "sound": {"volume": 2.0, "pitch": 0.95},
}

GUN_105 = {
    "nation": "jp", "type": "gun", "item": False, "ammo": 40, "gun_class": "tank_gun",
    "firing": {"rounds_per_second": 0.15, "automatic": False, "spread": 0.13},
    "projectile": {"damage": 130.0, "speed": 75.0, "gravity": 0.0245, "drag": 4.0e-05, "range": 3800.0,
                   "ricochet": 65.0, "tracer": "FFE9B0"},
    "sound": {"fire": "ashvehicles:weapon.tank", "volume": 2.3, "pitch": 0.95},
}


def read(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def write(path, doc):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        json.dump(doc, f, ensure_ascii=False, indent=2)
        f.write("\n")


def lang(code, entries):
    """Adds the missing lines after the Type 81's, keeping the file's own line endings."""
    path = os.path.join(ASSETS, "lang", code + ".json")
    with open(path, encoding="utf-8", newline="") as f:
        text = f.read()
    eol = "\r\n" if "\r\n" in text else "\n"
    lines = text.split(eol)
    for anchor, key, value in entries:
        if not any('"%s"' % key in line for line in lines):
            at = next(i for i, line in enumerate(lines) if '"%s"' % anchor in line)
            lines.insert(at + 1, '  "%s": %s,' % (key, json.dumps(value, ensure_ascii=False)))
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write(eol.join(lines))


def build(vid, m, source):
    bb = read(source)
    shutil.copyfile(source, os.path.join(ASSETS, "bbmodel", "entity", vid + ".bbmodel"))
    elements = {e["uuid"]: e for e in bb["elements"]}
    groups = {g["uuid"]: g for g in bb["groups"]}
    bones = {}

    def walk(node):
        name = groups[node["uuid"]]["name"]
        bones[name] = (groups[node["uuid"]]["origin"], [elements[c] for c in node["children"] if isinstance(c, str)])
        for child in node["children"]:
            if isinstance(child, dict):
                walk(child)

    for node in bb["outliner"]:
        if isinstance(node, dict):
            walk(node)
    named = m["model"]["road_wheels"] + list(m["model"]["bones"].values())
    assert all(n in bones for n in named), (vid, sorted(bones))

    scale = m["scale"]
    k = scale / 16

    def at(p):
        return [round(v * k + 0.0, 3) for v in (p[0], p[1], -p[2])]

    lo = [min(min(e["from"][i], e["to"][i]) for e in elements.values()) for i in range(3)]
    hi = [max(max(e["from"][i], e["to"][i]) for e in elements.values()) for i in range(3)]
    gun = m["model"]["bones"].get("gun", "barrel")
    trunnion = bones[gun][0]
    muzzle = min(e["from"][2] for e in bones[gun][1])
    tyre = bones["wheel_r2"][1]
    radius = (max(e["to"][1] for e in tyre) - min(e["from"][1] for e in tyre)) / 2
    axles = [bones[w][0][2] for w in m["model"]["road_wheels"]]
    track_x = [v for w in m["model"]["road_wheels"] for e in bones[w][1] for v in (e["from"][0], e["to"][0])]

    suspension = dict(m["suspension"], wheel_radius=round(radius * k, 3),
                      contact_length=round((max(axles) - min(axles)) * k, 3),
                      contact_width=round((max(track_x) - min(track_x)) * k, 3))
    t = at(trunnion)
    definition = {
        "hitbox": {"width": round((hi[0] - lo[0]) * k, 3), "height": m.get("height", round(hi[1] * k * 0.85, 3)),
                   "tracking_range": 10, "boxes": []},
        "model": dict({"scale": scale}, **m["model"]),
        "powertrain": m["powertrain"],
        "suspension": suspension,
        "turret": dict(m["turret"], ring=at(bones.get("turret", bones[gun])[0])),
        "armament": {"main": "ashvehicles:" + m["gun"], "ammunition": m.get("ammunition", TANK_AMMO), "trunnion": t,
                     "barrel_length": round((trunnion[2] - muzzle) * k, 3), "recoil": 0.4, "recoil_ticks": 16},
        "coaxial": {"gun": "ashvehicles:" + m.get("coax_gun", "mg3"), "ammunition": MG_AMMO,
                    "muzzle": [round(a + b, 3) for a, b in zip(t, m.get("coax", (0, 0, 0)))]},
        "hull": dict(m["hull"], seats=[at(s) for s in m["seats"]]),
        "camera": {"pos": [0.0, 1.444, -9.88], "tilt": 10, "cockpit": at(m["eye"])},
        "sound": {"engine": "ashvehicles:engine.tank", "volume": 1, "idle_volume": 0.5,
                  "pitch_min": 0.8 if "track" in m["model"] else 1.0,
                  "pitch_max": 1.2 if "track" in m["model"] else 1.4, "range": 160},
    }
    if "coax" not in m:
        del definition["coaxial"]
    if "barrel_x" in m:
        x = round(m["barrel_x"] * k, 3)
        definition["armament"].update(recoil=0.08, recoil_ticks=2, barrels=[
            {"trunnion": [side, t[1], t[2]], "barrel_length": definition["armament"]["barrel_length"]}
            for side in (-x, x)])
    if "radar" in m:
        definition["radar"] = m["radar"]
    write(os.path.join(DATA, "ashvehicles", "vehicle", vid + ".json"), definition)
    # The tree block is dev/tool/tree/build.py's to write.
    write(os.path.join(DATA, "recipe", vid + ".json"), {
        "type": "ashvehicles:vehicle_crafting", "group": "ashvehicles_vehicle",
        "materials": [{"item": "ashvehicles:" + i, "count": n} for i, n in m["recipe"]],
        "result": {"count": 1, "id": "ashvehicles:" + vid}})


def main():
    for vid in sys.argv[2:] or MACHINES:
        build(vid, MACHINES[vid], os.path.join(sys.argv[1], MACHINES[vid]["source"] + ".bbmodel"))
    write(os.path.join(DATA, "ashvehicles", "weapon", "105mm.json"), GUN_105)
    write(os.path.join(DATA, "ashvehicles", "weapon", "kda35.json"), GUN_35)
    for code, i, gun, twin in (("en_us", 0, "105mm Rifled Gun", "Twin 35mm Oerlikon KDA"),
                               ("ja_jp", 1, "105mm ライフル砲", "35mm 連装機関砲 KDA")):
        entries = [("item.ashvehicles.120mm_cannon", "item.ashvehicles.105mm", gun),
                   ("item.ashvehicles.120mm_cannon", "item.ashvehicles.kda35", twin)]
        for vid, m in reversed(list(MACHINES.items())):
            for kind in ("item", "entity"):
                entries.append(("%s.ashvehicles.type81" % kind, "%s.ashvehicles.%s" % (kind, vid), m["names"][i]))
        lang(code, entries)


if __name__ == "__main__":
    main()
