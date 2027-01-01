"""CVN-73 flight deck machinery. Run from the repository root after build.py and boxes.js (running it twice is harmless).

- model: adds the bones JBD1..4 (blast deflectors) and Shuttle1..4, cut from the painted deck, and paints out
  the arresting wires, which CarrierEffects draws instead
- definition: makes the elevator boxes follow their platform ("mount": "elevator")

Coordinates are CarrierLayout's: x starboard, z bow, in metres. `--check` only checks CarrierLayout.java."""
import base64, io, json, math, os, re, subprocess, sys, tempfile, uuid

R = "common/src/main/resources/"
MODEL = R + "assets/ashvehicles/bbmodel/entity/cvn73.bbmodel"
SHIP = R + "data/ashvehicles/ashvehicles/vehicle/cvn73.json"
LAYOUT = "common/src/main/java/com/ashvehicles/vehicle/CarrierLayout.java"
DECK = 19.2
PX = 12  # texture pixels per metre of deck
JBD_WIDTH, JBD_LENGTH = 10.8, 5.2
JBD_CENTRES = [(11.3, 39.3), (5.25, 34.1), (-12.35, -35.4), (-24.6, -43.4)]
FREE = (3746, 2)  # an unused corner of the 4096 sheet


def lines(name):
    """The Line table `name` of CarrierLayout.java, so the numbers live in one place."""
    with open(LAYOUT, encoding="utf-8") as f:
        body = re.search(name + r" = \{(.*?)\};", f.read(), re.S).group(1)
    return [tuple(float(v) for v in m.split(",")) for m in re.findall(r"new Line\((.*?)\)", body)]


def check():
    with tempfile.TemporaryDirectory() as out:
        subprocess.run(["javac", "-encoding", "UTF-8", "-d", out, LAYOUT, "dev/tool/cvn73/CarrierLayoutCheck.java"], check=True)
        subprocess.run(["java", "-cp", out, "CarrierLayoutCheck"], check=True)


def model():
    from PIL import Image
    with open(MODEL, encoding="utf-8") as f:
        d = json.load(f)
    groups = {g["uuid"]: g for g in d["groups"]}
    if any(g["name"] == "JBD1" for g in d["groups"]):
        return print("model already has the deck machinery")
    elements = {e["uuid"]: e for e in d["elements"]}
    body = next(o for o in d["outliner"] if isinstance(o, dict) and groups[o["uuid"]]["name"] == "flightdeck")
    sheet = d["textures"][0]
    image = Image.open(io.BytesIO(base64.b64decode(sheet["source"].split(",")[1]))).convert("RGBA")
    old, new = image.copy().load(), image.load()

    # Unrotated deck plates, highest first: that is the one seen where two overlap.
    plates = sorted((elements[c] for c in body["children"] if isinstance(c, str)), key=lambda c: -c["to"][1])
    plates = [c for c in plates if c["to"][1] > 306 and not any(abs(r) > 0.01 for r in c.get("rotation", [0]))]

    def texels(x, z):
        """Every texel painted at a point of the deck, the visible one first."""
        for c in plates:
            (x0, _, z0), (x1, _, z1) = c["from"], c["to"]
            u, v = (x * 16 - x0) / (x1 - x0), (-z * 16 - z0) / (z1 - z0)
            if 0 <= u < 1 and 0 <= v < 1:
                a = c["faces"]["up"]["uv"]
                yield int(a[0] + (a[2] - a[0]) * u), int(a[1] + (a[3] - a[1]) * v)

    def visible(x, z):
        return next(((old[t]) for t in texels(x, z) if old[t][3] > 0), None)

    # Half-texel steps, so no texel of a slanted strip is missed.
    def strip(length, half):
        n, m = int(length * PX * 2), int(half * PX * 2)
        return ((i / PX / 2, j / PX / 2) for i in range(n + 1) for j in range(-m, m + 1))

    for x0, z0, x1, z1 in lines("WIRES"):
        length = math.hypot(x1 - x0, z1 - z0)
        dx, dz = (x1 - x0) / length, (z1 - z0) / length
        for s, t in strip(length - 1.8, 0.35):
            x, z = x0 + dx * (s + 0.9) + dz * t, z0 + dz * (s + 0.9) - dx * t
            clean = visible(x - dz, z + dx)  # a metre forward, along the centre line: same paint, no wire
            for texel in texels(x, z):
                if clean:
                    new[texel] = clean

    cats = lines("CATAPULTS")
    width, depth = round(JBD_WIDTH * PX), round(JBD_LENGTH * PX)
    for (cx, cz), (x0, z0, x1, z1) in zip(JBD_CENTRES, cats):
        length = math.hypot(x1 - x0, z1 - z0)
        dx, dz = (x1 - x0) / length, (z1 - z0) / length
        if (cx, cz) == JBD_CENTRES[0]:  # all four plates share the first one's paint
            for i in range(width):
                for j in range(depth):
                    right, aft = (i + 0.5) / PX - JBD_WIDTH / 2, (j + 0.5) / PX - JBD_LENGTH / 2
                    new[FREE[0] + i, FREE[1] + j] = visible(cx + dz * right - dx * aft, cz - dx * right - dz * aft)
        for s, t in strip(JBD_LENGTH - 0.3, JBD_WIDTH / 2 - 0.15):  # the well it rises out of
            s -= JBD_LENGTH / 2 - 0.15
            for texel in texels(cx + dx * s + dz * t, cz + dz * s - dx * t):
                r, g, b, a = old[texel]
                new[texel] = (r // 3, g // 3, b // 3, a)
    steel = (FREE[0], FREE[1] + depth + 4)
    for i in range(8):
        for j in range(20):
            shade = 150 if i in (0, 7) or j in (0, 19) else 105
            new[steel[0] + i, steel[1] + j] = (shade, shade, shade - 6, 255)

    steel_uv = [steel[0], steel[1], steel[0] + 8, steel[1] + 20]
    plate_uv = [FREE[0], FREE[1], FREE[0] + width, FREE[1] + depth]

    def bone(name, origin, heading, low, high, top):
        faces = {side: {"uv": steel_uv, "texture": 0} for side in ("north", "east", "south", "west", "down")}
        faces["up"] = {"uv": top, "texture": 0}
        cube = {"name": name.lower(), "box_uv": False, "render_order": "default", "locked": False,
                "allow_mirror_modeling": True, "from": [o + v for o, v in zip(origin, low)],
                "to": [o + v for o, v in zip(origin, high)], "autouv": 0, "rotation": [0, 0, 0], "origin": origin,
                "type": "cube", "uuid": str(uuid.uuid5(uuid.NAMESPACE_URL, name + "cube")), "color": 0, "faces": faces}
        group = dict(groups[body["uuid"]], uuid=str(uuid.uuid5(uuid.NAMESPACE_URL, name)), name=name, origin=origin,
                     rotation=[0, heading, 0], children=[])
        d["elements"].append(cube)
        d["groups"].append(group)
        d["outliner"].append({"uuid": group["uuid"], "isOpen": False, "children": [cube["uuid"]]})

    for i, ((cx, cz), (x0, z0, x1, z1)) in enumerate(zip(JBD_CENTRES, cats), 1):
        length = math.hypot(x1 - x0, z1 - z0)
        dx, dz = (x1 - x0) / length, (z1 - z0) / length
        heading = math.degrees(math.asin(-dx))
        # Hinged at the edge towards the aircraft; the aft edge rises.
        hinge = [(cx + dx * JBD_LENGTH / 2) * 16, DECK * 16, -(cz + dz * JBD_LENGTH / 2) * 16]
        half = JBD_WIDTH * 8
        bone(f"JBD{i}", [round(v, 3) for v in hinge], heading, [-half, -4, 0], [half, 0.5, JBD_LENGTH * 16], plate_uv)
        bone(f"Shuttle{i}", [x0 * 16, DECK * 16, -z0 * 16], heading, [-5, 0, -13], [5, 5, 13], steel_uv)

    png = io.BytesIO()
    image.save(png, "PNG", optimize=True)
    sheet["source"] = "data:image/png;base64," + base64.b64encode(png.getvalue()).decode()
    with open(MODEL, "w", encoding="utf-8", newline="\n") as f:
        json.dump(d, f, ensure_ascii=False)


def boxes():
    with open(SHIP, encoding="utf-8") as f:
        d = json.load(f)
    # shortcut: the deflectors and shuttles are drawn only; aircraft roll through a raised deflector
    kept = [b for b in d["hitbox"]["boxes"] if not b["name"].startswith(("jbd", "shuttle"))]
    for b in kept:
        lift = re.match(r"elevator(\d)", b["name"])
        if lift:
            b.update(mount="elevator", station=int(lift.group(1)) - 1)
    d["hitbox"]["boxes"] = kept
    with open(SHIP, "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(d, ensure_ascii=False, indent=2) + "\n")


if __name__ == "__main__":
    check()
    if "--check" not in sys.argv:
        model()
        boxes()
