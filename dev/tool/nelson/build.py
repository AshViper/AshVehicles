"""Battleship Nelson (1931): writes the model copy, definition, weapons, recipe and names.
Afterwards: MIN_CUBE=12 node dev/tool/import/boxes.js nelson:vehicle && python dev/tool/tree/build.py"""
import json, math, re, uuid

R = "common/src/main/resources/"
D = R + "data/ashvehicles/"


def load(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def dump(path, data):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(data, ensure_ascii=False, indent=2) + "\n")


# scale 1: the model is life size (219 m). Definition x keeps the model's sign, z is mirrored, /16.
model = load("F:/AIModel/BBModels/nelson_1931.bbmodel")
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


def rotate(v, rotation):
    """Blockbench's cube rotation (Euler ZYX: x applied first)."""
    x, y, z = v
    for axis, angle in enumerate(rotation):
        cos, sin = math.cos(math.radians(angle)), math.sin(math.radians(angle))
        if axis == 0:
            y, z = y * cos - z * sin, y * sin + z * cos
        elif axis == 1:
            x, z = x * cos + z * sin, -x * sin + z * cos
        else:
            x, y = x * cos - y * sin, x * sin + y * cos
    return [x, y, z]


def centre(e):
    """Where the cube's centre really is, in model units."""
    origin = e.get("origin", [0, 0, 0])
    offset = [(e["from"][i] + e["to"][i]) / 2 - origin[i] for i in range(3)]
    return [o + c for o, c in zip(origin, rotate(offset, e.get("rotation", [0, 0, 0])))]


def bore_of(name):
    """Unit direction (model axes) of the longest barrel cube, pointing away from the gun's pivot."""
    pivot = group(name)["origin"]
    barrels = [e for e in cubes(name) if e["name"] == "barrel"]
    e = max(barrels, key=lambda e: max(abs(e["to"][i] - e["from"][i]) for i in range(3)))
    size = [abs(e["to"][i] - e["from"][i]) for i in range(3)]
    axis = rotate([float(i == size.index(max(size))) for i in range(3)], e.get("rotation", [0, 0, 0]))
    out = sum((centre(e)[i] - pivot[i]) * axis[i] for i in range(3))
    return axis if out > 0 else [-c for c in axis]


def matrix(rotation):
    columns = [rotate([float(i == j) for i in range(3)], rotation) for j in range(3)]
    return [[columns[j][i] for j in range(3)] for i in range(3)]


def level(name):
    """The AA guns are modelled raised and trained; the game lays them from level, so level them in the copy."""
    pivot = group(name)["origin"]
    bx, by, bz = bore_of(name)
    flat = math.hypot(bx, bz)
    pitch = math.atan2(by, flat)
    if abs(pitch) < 0.01:
        return
    # turn by -pitch about the horizontal axis across the bore (Rodrigues)
    k = [bz / flat, 0.0, -bx / flat]
    cos, sin = math.cos(pitch), math.sin(pitch)

    def turn(v):
        dot = sum(a * b for a, b in zip(k, v))
        cross = [k[1] * v[2] - k[2] * v[1], k[2] * v[0] - k[0] * v[2], k[0] * v[1] - k[1] * v[0]]
        return [v[i] * cos + cross[i] * sin + k[i] * dot * (1 - cos) for i in range(3)]

    for e in cubes(name):
        origin = e.get("origin", [0, 0, 0])
        new = [p + c for p, c in zip(pivot, turn([o - p for o, p in zip(origin, pivot)]))]
        for key in ("from", "to"):
            e[key] = [e[key][i] + new[i] - origin[i] for i in range(3)]
        e["origin"] = new
        old = matrix(e.get("rotation", [0, 0, 0]))
        columns = [turn([old[i][j] for i in range(3)]) for j in range(3)]
        m = [[columns[j][i] for j in range(3)] for i in range(3)]
        e["rotation"] = [round(math.degrees(a), 5) for a in (
            math.atan2(m[2][1], m[2][2]), math.asin(max(-1, min(1, -m[2][0]))), math.atan2(m[1][0], m[0][0]))]
    assert abs(bore_of(name)[1]) < 0.01, name


# A station names one gun bone, so the three barrels of a turret go under one parent at the centre trunnion.
for turret in ("Main1", "Main2", "Main3"):
    barrels = [nodes[turret + side + "Armament"] for side in "LCR"]
    new = dict(group(turret + "CArmament"), name=turret + "GunArmament",
               uuid=str(uuid.uuid5(uuid.NAMESPACE_URL, "nelson/" + turret)))
    node = {"uuid": new["uuid"], "isOpen": False, "children": barrels}
    mount = nodes[turret + "Armament"]
    mount["children"] = [c for c in mount["children"] if not any(c is b for b in barrels)] + [node]
    model["groups"].append(new)
    groups[new["uuid"]] = new
    nodes[new["name"]] = node


def mounts(prefix):
    """RDP1, RDP2, ... in number order."""
    found = [n[:-len("Armament")] for n in nodes if re.fullmatch(prefix + r"\d+Armament", n)]
    return sorted(found, key=lambda n: int(n[len(prefix):]))


# The saluting guns and the directors are scenery.
SECONDARY = mounts("RSec"), mounts("LSec")
HIGH_ANGLE = mounts("RHA"), mounts("LHA")
POMPOM = mounts("RAA"), mounts("LAA")
for mount in [m for pair in (SECONDARY, HIGH_ANGLE, POMPOM) for side in pair for m in side]:
    level(mount + "GunArmament")

with open(R + "assets/ashvehicles/bbmodel/entity/nelson.bbmodel", "w", encoding="utf-8", newline="\n") as f:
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

    def flat(e):
        x, _, z = centre(e)
        return x / 16, -z / 16

    def along(p):
        return (p[0] - pivot[0]) * bore[0] + (p[1] - pivot[2]) * bore[1]

    if mount.startswith("Main"):
        sides = [point(mount + s + "Armament") for s in "LCR"]
        tips = [e for s in "LCR" for e in cubes(mount + s + "Armament")]
    else:
        tips = cubes(gun)
        # one barrel per distinct offset across the bore
        across = {}
        for e in tips:
            if e["name"] == "barrel":
                x, z = flat(e)
                offset = round((x - pivot[0]) * bore[1] - (z - pivot[2]) * bore[0], 1)
                across[offset] = [pivot[0] + offset * bore[1], pivot[1], pivot[2] - offset * bore[0]]
        sides = [across[k] for k in sorted(across)]
    # muzzle: the far end of the barrel (or bore) cubes along the bore
    length = max(along(flat(e)) + max(abs(e["to"][i] - e["from"][i]) for i in range(3)) / 32
                 for e in tips if e["name"] in ("barrel", "bore"))

    def forward(p):
        x, z = turn(p[0] - ring[0], p[2] - ring[2], rest)
        return rounded([ring[0] + x, p[1], ring[2] + z])

    return rounded(ring), forward(pivot), round(length, 3), [{"trunnion": forward(p)} for p in sides]


NAVAL = ["ashvehicles:naval_gun_ap", "ashvehicles:naval_gun_he"]
# weapon, traverse, elevation, depression, traverse rate, elevation rate, ammunition
KINDS = {
    "Main": ("bl16mk1", 150, 40, 3, 0.2, 0.25, NAVAL),
    "Sec": ("bl6mk22", 110, 60, 5, 0.5, 0.4, ["ashvehicles:tank_gun_he"]),
    "HA": ("qf47mk8", 130, 90, 5, 0.6, 0.6, ["ashvehicles:tank_gun_he"]),
    "AA": ("qf2pdr", 130, 80, 5, 1.25, 1.25, ["ashvehicles:autocannon_he", "ashvehicles:autocannon_apfsds"]),
}


def station(seat, mount, rest=None):
    kind = next(k for k in KINDS if k in mount)
    weapon, traverse, elevation, depression, yaw_rate, pitch_rate, ammunition = KINDS[kind]
    if rest is None:
        x, _, z = bore_of(mount + "GunArmament")
        rest = round(math.degrees(math.atan2(x, -z)))
    ring, trunnion, length, barrels = gun_geometry(mount, rest)
    return {"name": mount.lower(), "seat": seat, "weapon": "ashvehicles:" + weapon, "ring": ring,
            "trunnion": trunnion, "barrel_length": length, "barrels": barrels, "bearing": rest,
            "traverse": traverse, "elevation": elevation, "depression": depression, "traverse_rate": yaw_rate,
            "elevation_rate": pitch_rate,
            "model": {"bone": mount + "Armament", "gun": mount + "GunArmament", "rest": rest},
            "ammunition": ammunition}


# Seat 0 lays all three main turrets (1 is the vehicle's own turret). A seat fires every station it holds.
turrets = [station(0, "Main2", 0), station(0, "Main3", 0)]
for seat, names in enumerate((*SECONDARY, *HIGH_ANGLE, *POMPOM), start=1):
    turrets += [station(seat, name) for name in names]
ring, trunnion, length, barrels = gun_geometry("Main1", 0)

base = load(D + "ashvehicles/vehicle/cvn73.json")
del base["launcher"]
base["model"] = {"scale": 1.0, "bones": {"turret": "Main1Armament", "gun": "Main1GunArmament"}}
base["turret"] = {"traverse_rate": 0.2, "elevation_rate": 0.25, "depression": 3, "elevation": 40, "ring": ring}
base["armament"] = {"main": "ashvehicles:bl16mk1", "ammunition": NAVAL, "trunnion": trunnion,
                    "barrel_length": length, "recoil": 1.2, "recoil_ticks": 40, "barrels": barrels}
base["turrets"] = turrets
# 23 kn = 11.8 m/s = 0.592 blocks/tick
base["powertrain"].update(max_speed=0.592, reverse_speed=0.2, acceleration=0.0007, braking=0.0035, steer_rate=0.2)
base["suspension"].update(contact_length=200, contact_width=32)

# Driver: on the compass platform (floor 24.5, roof 26.8), behind its front wall.
eye = [0.0, 26.05, -21.0]
seats = [{"pos": [0.0, 25.03, -21.0], "eye": eye}]
# Gunners: eyes clear above the group of mounts they lay (6 inch, 4.7 inch, 2 pounder; right then left).
for x, y, z in ([14.0, 16.5, -64.0], [-14.0, 16.5, -64.0], [11.0, 16.0, -42.0], [-11.0, 16.0, -42.0],
                [10.0, 18.0, -20.0], [-10.0, 18.0, -20.0]):
    seats.append({"pos": [x, round(y - 1.02, 2), z], "eye": [x, y, z], "mount": "hull"})
base["hull"] = {"health": 8500, "explosion_power": 14, "armour": 12, "seats": seats}
base["camera"] = {"pos": [0.0, -10.9, -92.5], "tilt": 14, "cockpit": eye}
base["hitbox"].update(width=20.0, height=60.0, boxes=[])
dump(D + "ashvehicles/vehicle/nelson.json", base)


def shot(damage, speed, drag, reach, explosion=None, tracer="FFE9B0", ricochet=0.0):
    p = {"damage": damage, "speed": speed, "gravity": 0.0245, "drag": drag, "range": reach}
    if explosion:
        p["explosion"] = explosion
    p.update(ricochet=ricochet, tracer=tracer)
    return p


def weapon(name, ammo, gun_class, rps, spread, projectile, volume, pitch, fire="ashvehicles:weapon.tank",
           rounds=None, automatic=False):
    data = {"nation": "gb", "type": "gun", "item": False, "ammo": ammo, "gun_class": gun_class,
            "firing": {"rounds_per_second": rps, "automatic": automatic, "spread": spread},
            "projectile": projectile, "sound": {"volume": volume, "pitch": pitch}}
    if fire:
        data["sound"]["fire"] = fire
    if rounds:
        data["rounds"] = rounds
    dump(D + f"ashvehicles/weapon/{name}.json", data)


# Speed is m/s / 20. rounds_per_second is per mount; its barrels fire in turn.
ap = shot(760.0, 39.4, 1.6e-05, 8000.0, 2.2, ricochet=68.0)
weapon("bl16mk1", 300, "naval_gun", 0.08, 0.14, ap, 4.0, 0.44, rounds={
    "ashvehicles:naval_gun_ap": {"projectile": ap},
    "ashvehicles:naval_gun_he": {"projectile": shot(470.0, 41.0, 2.0e-05, 8000.0, 9.5, "FFC062")}})
he = shot(110.0, 44.9, 0.0001, 5000.0, 2.8, "FFC062")
weapon("bl6mk22", 300, "tank_gun", 0.17, 0.25, he, 2.6, 0.9, automatic=True,
       rounds={"ashvehicles:tank_gun_he": {"projectile": he}})
he = shot(45.0, 37.5, 0.00018, 3500.0, 2.0, "FFC062")
weapon("qf47mk8", 200, "tank_gun", 0.17, 0.3, he, 2.0, 1.2, automatic=True,
       rounds={"ashvehicles:tank_gun_he": {"proximity": 3.0, "projectile": he}})
weapon("qf2pdr", 600, "autocannon", 1.6, 0.7, shot(14.0, 30.5, 0.0005, 2000.0, 0.8, "FFD27A"),
       1.8, 1.0, fire=None, automatic=True)

recipe = load(D + "recipe/ddg125.json")
recipe["materials"][0]["count"] = 44
recipe["result"]["id"] = "ashvehicles:nelson"
recipe.pop("neoforge:conditions", None)
recipe["tree"] = {"nation": "eu", "role": "ship", "rank": 1}  # dev/tool/tree/build.py fills in the row
dump(D + "recipe/nelson.json", recipe)

NAMES = {
    "en_us": {"nelson": "Nelson", "bl16mk1": 'BL 16" Mk I Gun', "bl6mk22": 'BL 6" Mk XXII Gun',
              "qf47mk8": 'QF 4.7" Mk VIII Gun', "qf2pdr": "QF 2-pounder Pom-pom"},
    "ja_jp": {"nelson": "ネルソン", "bl16mk1": "BL 16インチMk I砲", "bl6mk22": "BL 6インチMk XXII砲",
              "qf47mk8": "QF 4.7インチMk VIII高角砲", "qf2pdr": "QF 2ポンドポンポン砲"},
}
for lang, names in NAMES.items():
    path = R + f"assets/ashvehicles/lang/{lang}.json"
    with open(path, "rb") as f:
        text = f.read().decode("utf-8")
    for name, value in names.items():
        for kind in ("entity", "item") if name == "nelson" else ("item",):
            key = f'"{kind}.ashvehicles.{name}"'
            if key not in text:
                at = text.index(f'"{kind}.ashvehicles.{"ddg125" if name == "nelson" else "57mmtype97"}"')
                eol = "\r\n" if "\r\n" in text else "\n"
                text = text[:at] + f"{key}: {json.dumps(value, ensure_ascii=False)},{eol}  " + text[at:]
    with open(path, "wb") as f:
        f.write(text.encode("utf-8"))
