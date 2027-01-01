"""Battleship Yamato: writes the model copy, definition, weapons, recipe and names.
Afterwards: MIN_CUBE=12 node dev/tool/import/boxes.js yamato:vehicle"""
import json, math, uuid

R = "common/src/main/resources/"
D = R + "data/ashvehicles/"


def load(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def dump(path, data):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(data, ensure_ascii=False, indent=2) + "\n")


# scale 1: the model is life size (263 m). Definition x keeps the model's sign, z is mirrored, /16.
model = load("F:/AIModel/BBModels/yamato_1945.bbmodel")
elements = {e["uuid"]: e for e in model["elements"]}
groups = {g["uuid"]: g for g in model["groups"]}
nodes = {}


def walk(node):
    if isinstance(node, dict):
        nodes[groups.get(node["uuid"], node)["name"]] = node
        for child in node.get("children", []):
            walk(child)


for top in model["outliner"]:
    walk(top)


def group(name):
    return groups[nodes[name]["uuid"]]


def cubes(name):
    return [elements[c] for c in nodes[name]["children"] if isinstance(c, str)]


def point(name):
    """A bone's pivot in definition axes (metres)."""
    x, y, z = group(name)["origin"]
    return [x / 16, y / 16, -z / 16]


# A station names one gun bone, so the three barrels of a turret go under one parent at the centre trunnion.
for turret in ("Main1", "Main2", "Main3", "Second1", "Second2"):
    barrels = [nodes[turret + side + "Armament"] for side in "LCR"]
    new = dict(group(turret + "CArmament"), name=turret + "GunArmament",
               uuid=str(uuid.uuid5(uuid.NAMESPACE_URL, "yamato/" + turret)))
    node = {"uuid": new["uuid"], "isOpen": False, "children": barrels}
    mount = nodes[turret + "Armament"]
    mount["children"] = [c for c in mount["children"] if not any(c is b for b in barrels)] + [node]
    model["groups"].append(new)
    groups[new["uuid"]] = new
    nodes[new["name"]] = node

# The AA guns are modelled raised (16-28 degrees). The game lays them from level, so level them in the copy.
for name in [n for n in nodes if n[1:3] in ("HA", "AA") and n.endswith("GunArmament")]:
    px, py, _ = group(name)["origin"]
    angle = next(e["rotation"][2] for e in cubes(name) if e["name"] == "barrel")
    cos, sin = math.cos(math.radians(-angle)), math.sin(math.radians(-angle))
    for e in cubes(name):
        ox, oy, oz = e.get("origin", [0, 0, 0])
        nx = px + (ox - px) * cos - (oy - py) * sin
        ny = py + (ox - px) * sin + (oy - py) * cos
        for key in ("from", "to"):
            e[key] = [e[key][0] + nx - ox, e[key][1] + ny - oy, e[key][2]]
        e["origin"] = [nx, ny, oz]
        r = e.get("rotation", [0, 0, 0])
        e["rotation"] = [r[0], r[1], r[2] - angle]

with open(R + "assets/ashvehicles/bbmodel/entity/yamato.bbmodel", "w", encoding="utf-8", newline="\n") as f:
    json.dump(model, f, ensure_ascii=False, separators=(",", ":"))


def turn(x, z, rest):
    """A modelled offset from the ring, taken back to the pose facing the bow (positive rest = to the right)."""
    cos, sin = math.cos(math.radians(rest)), math.sin(math.radians(rest))
    return x * cos - z * sin, x * sin + z * cos


def rounded(v):
    return [round(c, 3) + 0.0 for c in v]


def gun_geometry(mount, rest):
    """ring, trunnion, barrel length and one trunnion per barrel, all in the bow-facing pose."""
    ring = point(mount + "Armament")
    gun = mount + "GunArmament"
    pivot = point(gun)
    bore = (math.sin(math.radians(rest)), math.cos(math.radians(rest)))

    def along(x, z):
        return (x - pivot[0]) * bore[0] + (z - pivot[2]) * bore[1]

    if mount.startswith(("Main", "Second")):
        sides = [point(mount + s + "Armament") for s in "LCR"]
        tips = [e for s in "LCR" for e in cubes(mount + s + "Armament")]
    else:
        tips = cubes(gun)
        # one barrel per distinct offset across the bore, read from the barrel cubes
        across = {}
        for e in tips:
            if e["name"] == "barrel":
                x, z = (e["from"][0] + e["to"][0]) / 32, -(e["from"][2] + e["to"][2]) / 32
                offset = round((x - pivot[0]) * bore[1] - (z - pivot[2]) * bore[0], 2)
                across[offset] = [pivot[0] + offset * bore[1], pivot[1], pivot[2] - offset * bore[0]]
        sides = [across[k] for k in sorted(across)]
    # muzzle: the far end of the barrel (or bore) cubes along the bore
    length = max(along(e[k][0] / 16, -e[k][2] / 16)
                 for e in tips if e["name"] in ("barrel", "bore") for k in ("from", "to"))

    def forward(p):
        x, z = turn(p[0] - ring[0], p[2] - ring[2], rest)
        return rounded([ring[0] + x, p[1], ring[2] + z])

    return rounded(ring), forward(pivot), round(length, 3), [{"trunnion": forward(p)} for p in sides]


NAVAL = ["ashvehicles:naval_gun_ap", "ashvehicles:naval_gun_he"]
# weapon, traverse, elevation, depression, traverse rate, elevation rate, ammunition
KINDS = {
    "Main": ("46cmtype94", 150, 45, 5, 0.2, 0.3, NAVAL),
    "Second": ("155mm3nen", 150, 55, 7, 0.5, 0.6, NAVAL),
    "HA": ("127mmtype89", 100, 90, 7, 1.2, 1.2, ["ashvehicles:tank_gun_he"]),
    "AA": ("25mmtype96", 110, 85, 10, 3, 2.5, ["ashvehicles:autocannon_he", "ashvehicles:autocannon_apfsds"]),
}


def station(seat, mount, rest):
    kind = next(k for k in KINDS if k in mount)
    weapon, traverse, elevation, depression, yaw_rate, pitch_rate, ammunition = KINDS[kind]
    ring, trunnion, length, barrels = gun_geometry(mount, rest)
    return {"name": mount.lower(), "seat": seat, "weapon": "ashvehicles:" + weapon, "ring": ring,
            "trunnion": trunnion, "barrel_length": length, "barrels": barrels, "bearing": rest,
            "traverse": traverse, "elevation": elevation, "depression": depression, "traverse_rate": yaw_rate,
            "elevation_rate": pitch_rate,
            "model": {"bone": mount + "Armament", "gun": mount + "GunArmament", "rest": rest},
            "ammunition": ammunition}


# Seat 0 lays all three main turrets (1 is the vehicle's own turret). A seat fires every station it holds.
# shortcut: all 48 triple 25mm mounts sync and tick; thin them out if a moving Yamato costs too much
turrets = ([station(0, "Main2", 0), station(0, "Main3", 180),
            station(1, "Second1", 0), station(1, "Second2", 180)]
           + [station(2, f"RHA{i}", 90) for i in range(1, 7)]
           + [station(3, f"LHA{i}", -90) for i in range(1, 7)]
           + [station(4, f"RAA{i}", 90) for i in range(1, 25)]
           + [station(5, f"LAA{i}", -90) for i in range(1, 25)])
ring, trunnion, length, barrels = gun_geometry("Main1", 0)

base = load(D + "ashvehicles/vehicle/cvn73.json")
del base["launcher"]
base["model"] = {"scale": 1.0, "bones": {"turret": "Main1Armament", "gun": "Main1GunArmament"}}
base["turret"] = {"traverse_rate": 0.2, "elevation_rate": 0.3, "depression": 5, "elevation": 45, "ring": ring}
base["armament"] = {"main": "ashvehicles:46cmtype94", "ammunition": NAVAL, "trunnion": trunnion,
                    "barrel_length": length, "recoil": 1.5, "recoil_ticks": 40, "barrels": barrels}
base["turrets"] = turrets
# 27.46 kn = 14.1 m/s = 0.706 blocks/tick
base["powertrain"].update(max_speed=0.706, reverse_speed=0.18, acceleration=0.0006, braking=0.003, steer_rate=0.18)
base["suspension"].update(contact_length=240, contact_width=36)

# Driver: behind the compass on the first bridge (floor 34.5, windows 35.8-36.6). Seat/eye as on DDG-125.
eye = [0.0, 36.05, -1.6]
seats = [{"pos": [0.0, 35.03, -1.6], "eye": eye}]
# Gunners: eyes clear above the mount (or group of mounts) they lay.
for x, y, z in ([0.0, 25.0, 12.2], [13.5, 18.0, 17.4], [-13.5, 18.0, 17.4], [18.0, 12.5, 11.2], [-18.0, 12.5, 11.2]):
    seats.append({"pos": [x, round(y - 1.02, 2), z], "eye": [x, y, z], "mount": "hull"})
base["hull"] = {"health": 9000, "explosion_power": 14, "armour": 12, "seats": seats}
base["camera"] = {"pos": [0.0, -7.0, -111.6], "tilt": 14, "cockpit": eye}
# Type 21 radar: about 70 km against aircraft (tool/ranges/apply.py: real km = blocks / 1000).
base["radar"].update(range=70000)
base["hitbox"].update(width=20.0, height=60.0, boxes=[])
dump(D + "ashvehicles/vehicle/yamato.json", base)


def shot(damage, speed, drag, reach, explosion=None, tracer="FFE9B0", ricochet=0.0):
    p = {"damage": damage, "speed": speed, "gravity": 0.0245, "drag": drag, "range": reach}
    if explosion:
        p["explosion"] = explosion
    p.update(ricochet=ricochet, tracer=tracer)
    return p


def weapon(name, ammo, gun_class, rps, spread, projectile, volume, pitch, fire="ashvehicles:weapon.tank",
           rounds=None, automatic=False):
    data = {"nation": "jp", "type": "gun", "item": False, "ammo": ammo, "gun_class": gun_class,
            "firing": {"rounds_per_second": rps, "automatic": automatic, "spread": spread},
            "projectile": projectile, "sound": {"volume": volume, "pitch": pitch}}
    if fire:
        data["sound"]["fire"] = fire
    if rounds:
        data["rounds"] = rounds
    dump(D + f"ashvehicles/weapon/{name}.json", data)


# Speed is m/s / 20. rounds_per_second is per mount; its barrels fire in turn.
ap = shot(900.0, 39.0, 1.5e-05, 8000.0, 2.5, ricochet=68.0)
weapon("46cmtype94", 300, "naval_gun", 0.08, 0.12, ap, 4.0, 0.4, rounds={
    "ashvehicles:naval_gun_ap": {"projectile": ap},
    "ashvehicles:naval_gun_he": {"projectile": shot(560.0, 40.25, 1.8e-05, 8000.0, 11.0, "FFC062")}})
ap = shot(170.0, 46.0, 5e-05, 6000.0, 1.0, ricochet=65.0)
weapon("155mm3nen", 450, "naval_gun", 0.3, 0.15, ap, 3.0, 0.75, rounds={
    "ashvehicles:naval_gun_ap": {"projectile": ap},
    "ashvehicles:naval_gun_he": {"projectile": shot(130.0, 46.0, 5e-05, 6000.0, 4.0, "FFC062")}})
he = shot(55.0, 36.0, 0.00015, 4000.0, 2.2, "FFC062")
weapon("127mmtype89", 300, "tank_gun", 0.45, 0.25, he, 2.2, 1.1, automatic=True,
       rounds={"ashvehicles:tank_gun_he": {"proximity": 3.0, "projectile": he}})
weapon("25mmtype96", 1200, "autocannon", 10, 0.9, shot(9.0, 45.0, 0.00045, 3000.0, ricochet=25.0, tracer="FFD27A"),
       2.0, 1.2, fire=None, automatic=True)

recipe = load(D + "recipe/ddg125.json")
recipe["materials"][0]["count"] = 48
recipe["result"]["id"] = "ashvehicles:yamato"
recipe["tree"] = {"nation": "jp", "role": "ship", "rank": 1}  # dev/tool/tree/build.py fills in the row
dump(D + "recipe/yamato.json", recipe)

NAMES = {
    "en_us": {"yamato": "Yamato", "46cmtype94": "Type 94 46cm Gun", "155mm3nen": "3rd Year Type 15.5cm Gun",
              "127mmtype89": "Type 89 12.7cm HA Gun", "25mmtype96": "Type 96 25mm Gun"},
    "ja_jp": {"yamato": "大和", "46cmtype94": "九四式46cm砲", "155mm3nen": "三年式15.5cm砲",
              "127mmtype89": "八九式12.7cm高角砲", "25mmtype96": "九六式25mm機銃"},
}
for lang, names in NAMES.items():
    path = R + f"assets/ashvehicles/lang/{lang}.json"
    with open(path, "rb") as f:
        text = f.read().decode("utf-8")
    for name, value in names.items():
        for kind in ("entity", "item") if name == "yamato" else ("item",):
            key = f'"{kind}.ashvehicles.{name}"'
            if key not in text:
                at = text.index(f'"{kind}.ashvehicles.{"ddg125" if name == "yamato" else "57mmtype97"}"')
                eol = "\r\n" if "\r\n" in text else "\n"
                text = text[:at] + f"{key}: {json.dumps(value, ensure_ascii=False)},{eol}  " + text[at:]
    with open(path, "wb") as f:
        f.write(text.encode("utf-8"))
