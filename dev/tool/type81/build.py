# -*- coding: utf-8 -*-
"""
Writes the Type 81 short-range SAM from the one description below: the launcher's definition, its
missile, the recipe, the language lines and both bbmodels (cubes and an embedded texture).

    python dev/tool/type81/build.py                # write everything
    python dev/tool/type81/build.py --views OUT    # also draw the launcher's front and side to OUT (a png)

Model units are Blockbench pixels (1/16 block) at scale 1, so a metre is a block. The nose points to
-z in the file with no half turn on the root, as ciws_phalanx does, so a point in the definition is
(-x, y, -z) / 16 of the same point in the file.
"""
import argparse
import base64
import io
import json
import os
import uuid

from PIL import Image, ImageDraw

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
DATA = os.path.join(ROOT, "common", "src", "main", "resources", "data", "ashvehicles")
ASSETS = os.path.join(ROOT, "common", "src", "main", "resources", "assets", "ashvehicles")

VEHICLE = "type81"
MISSILE = "type81sam"

# The look is the MIM-23 HAWK's M192 launcher: three long missiles abreast on one beam. The flight
# numbers further down are the Type 81's.
TRUNNION = 44.0      # height of the elevation axis, pixels
RAILS = (-22.0, 0.0, 22.0)  # the three missiles across the beam
MISSILE_Y = 9.0      # how far above the axis a missile rides
MISSILE_Z = -12.0    # the missile's centre, ahead of the axis so its tail clears the column
HALF_LENGTH = 40.0   # a 5 m missile

SWATCH = {
    # name: (fill, line, highlight)
    "olive": ((88, 96, 62), (62, 69, 44), (114, 122, 82)),
    "dark": ((58, 62, 50), (38, 41, 33), (80, 85, 70)),
    "rail": ((120, 124, 112), (84, 88, 78), (150, 154, 142)),
    "white": ((224, 224, 216), (172, 172, 164), (244, 244, 238)),
    "nose": ((46, 48, 50), (30, 31, 33), (74, 76, 80)),
    "band": ((226, 190, 72), (168, 136, 44), (246, 218, 126)),
    "lens": ((70, 130, 170), (40, 82, 116), (140, 196, 226)),
    "pad": ((70, 72, 66), (46, 48, 44), (96, 98, 90)),
}
ORDER = list(SWATCH)

_ids = iter(range(1, 100000))


def next_uuid(name):
    """Stable across rebuilds, so a rewritten file differs only where the shape does."""
    return str(uuid.uuid5(uuid.NAMESPACE_URL, "ashvehicles/%s/%d" % (name, next(_ids))))


def panel_origin(name):
    i = ORDER.index(name)
    return (i % 4) * 8, (i // 4) * 8


def texture():
    im = Image.new("RGBA", (32, 32), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    for name, (fill, line, hi) in SWATCH.items():
        x, y = panel_origin(name)
        d.rectangle([x, y, x + 7, y + 7], fill=fill)
        d.rectangle([x, y, x + 7, y + 7], outline=line)
        d.line([x + 1, y + 1, x + 6, y + 1], fill=hi)
        d.line([x + 1, y + 1, x + 1, y + 6], fill=hi)
        for px in range(x + 2, x + 7, 2):
            d.point((px, y + 4), fill=line)
    buf = io.BytesIO()
    im.save(buf, "PNG")
    return "data:image/png;base64," + base64.b64encode(buf.getvalue()).decode("ascii")


def faces(name):
    x, y = panel_origin(name)
    uv = [x, y, x + 8, y + 8]
    flipped = [x + 8, y + 8, x, y]
    return {f: {"uv": uv if f not in ("up", "down") else flipped, "texture": 0}
            for f in ("north", "east", "south", "west", "up", "down")}


def cube(a, b, paint, rot=None, pivot=None):
    lo = [min(a[i], b[i]) for i in range(3)]
    hi = [max(a[i], b[i]) for i in range(3)]
    e = {"name": "cube", "type": "cube", "uuid": next_uuid("cube"), "export": True,
         "from": lo, "to": hi, "autouv": 0, "color": 0,
         "origin": pivot or [(lo[0] + hi[0]) / 2, (lo[1] + hi[1]) / 2, (lo[2] + hi[2]) / 2],
         "box_uv": False, "faces": faces(paint)}
    if rot:
        e["rotation"] = rot
    return e


def pair(a, b, paint):
    return [cube(a, b, paint), cube([-b[0], a[1], a[2]], [-a[0], b[1], b[2]], paint)]


def missile(cx=0.0, cy=0.0, cz=0.0):
    """A HAWK's shape, nose at -z: a long body, a stepped ogive and big delta wings set in an X."""

    def at(a, b, paint, rot=None, pivot=None):
        return cube([a[0] + cx, a[1] + cy, a[2] + cz], [b[0] + cx, b[1] + cy, b[2] + cz], paint, rot, pivot)

    r = 3.0
    fin = 0.3
    axis = [cx, cy, cz]
    els = [
        at([-r, -r, -30], [r, r, 40], "white"),
        at([-r, -r, -30], [r, r, 40], "white", [0, 0, 45], axis),
        at([-2.2, -2.2, -35], [2.2, 2.2, -30], "white"),
        at([-1.3, -1.3, -38.5], [1.3, 1.3, -35], "nose"),
        at([-0.5, -0.5, -40], [0.5, 0.5, -38.5], "nose"),
        at([-3.1, -3.1, -16], [3.1, 3.1, -14.5], "band"),
        at([-3.1, -3.1, 38], [3.1, 3.1, 40], "nose"),
    ]
    # The wing in three steps, widest at the back, each a plate across the body turned 45 degrees each way.
    for span, front, back in ((4.5 + r, 12, 20), (7.0 + r, 20, 28), (9.5 + r, 28, 36)):
        for turn in (45, -45):
            els.append(at([-span, -fin, front], [span, fin, back], "white", [0, 0, turn], axis))
    return els


def base_cubes():
    els = [
        cube([-16, 6, -26], [16, 11, 26], "olive"),     # trailer frame
        cube([-10, 11, -10], [10, 17, 10], "dark"),     # pedestal
        cube([-2, 7, -42], [2, 10, -26], "olive"),      # tow bar
        cube([-34, 3, -22], [34, 6, -18], "olive"),     # outriggers
        cube([-34, 3, 18], [34, 6, 22], "olive"),
    ]
    for z in (-20, 20):
        els += pair([29, 1, z - 2], [33, 3, z + 2], "dark")     # jacks
        els += pair([26, 0, z - 6], [38, 1, z + 6], "pad")      # jack pads
    # The trailer's wheels, a square and the same square turned 45 degrees about the axle.
    els += pair([17, 3.5, -5.5], [22, 14.5, 5.5], "nose")
    for side in (1, -1):
        lo, hi = sorted((side * 17, side * 22))
        els.append(cube([lo, 3.5, -5.5], [hi, 14.5, 5.5], "nose", [45, 0, 0], [(lo + hi) / 2, 9, 0]))
    return els


def turret_cubes():
    els = [
        cube([-12, 17, -12], [12, 20, 12], "dark"),     # slew ring
        cube([-7, 20, -8], [7, 38, 8], "olive"),        # column
    ]
    els += pair([8, 24, -4], [12, 47, 4], "olive")      # yoke
    return els


def launcher_cubes():
    t = TRUNNION
    els = [cube([-27, t - 3, -4], [27, t + 3, 4], "dark")]
    for x in RAILS:
        els.append(cube([x - 1.5, t + 3, -34], [x + 1.5, t + 5, 6], "rail"))
        for z in (-26, -4):
            els.append(cube([x - 1, t + 5, z - 1.5], [x + 1, t + 6.2, z + 1.5], "dark"))
    return els      # the missiles themselves are drawn per round loaded, from launcher.mounts


def group(name, origin, children):
    return {"name": name, "uuid": next_uuid("group"), "export": True, "isOpen": False,
            "origin": origin, "rotation": [0, 0, 0], "children": children}


def uuids(els):
    return [e["uuid"] for e in els]


def bbmodel(name, elements, outliner):
    return {
        "meta": {"format_version": "4.5", "model_format": "animated_entity_model", "box_uv": False},
        "name": name, "model_identifier": name, "visible_box": [5, 5, 0],
        "resolution": {"width": 32, "height": 32},
        "elements": elements,
        "outliner": outliner,
        "textures": [{"name": name + ".png", "folder": "", "namespace": "", "id": "0",
                      "width": 32, "height": 32, "uv_width": 32, "uv_height": 32,
                      "particle": False, "render_mode": "default", "visible": True,
                      "internal": True, "saved": True,
                      "uuid": str(uuid.uuid5(uuid.NAMESPACE_URL, "ashvehicles/texture/" + name)),
                      "source": texture()}],
        "animations": [],
    }


def box(name, a, b, mount=None):
    """A hit box over the file's corners a and b, in the definition's frame."""
    centre = [-(a[0] + b[0]) / 32, (a[1] + b[1]) / 32, -(a[2] + b[2]) / 32]
    doc = {"name": name,
           "offset": [round(v + 0.0, 3) for v in centre],
           "size": [round(abs(b[i] - a[i]) / 16, 3) for i in range(3)]}
    if mount:
        doc["mount"] = mount
    return doc


def hit_boxes():
    t = TRUNNION
    boxes = [
        box("main", [-16, 3, -26], [16, 11, 26]),
        box("main_2", [-34, 0, -22], [34, 6, -18]),
        box("main_3", [-34, 0, 18], [34, 6, 22]),
        box("pedestal", [-10, 11, -10], [10, 17, 10]),
        box("turret", [-12, 17, -12], [12, 20, 12], "turret"),
        box("turret_2", [-7, 20, -8], [7, 38, 8], "turret"),
        box("yoke_l", [8, 24, -4], [12, 47, 4], "turret"),
        box("yoke_r", [-12, 24, -4], [-8, 47, 4], "turret"),
        box("gun", [-27, t - 3, -4], [27, t + 3, 4], "gun"),
    ]
    for n, x in enumerate(RAILS):
        boxes.append(box("gun_%d" % (n + 1), [x - 1.5, t + 3, -34], [x + 1.5, t + 5, 6], "gun"))
    return boxes


def vehicle_definition():
    trunnion = [0.0, TRUNNION / 16, 0.0]
    return {
        "type": "emplacement",
        "hitbox": {"width": 3.5, "height": 3.5, "tracking_range": 10, "boxes": hit_boxes()},
        "model": {"scale": 1.0, "bones": {"turret": "turret", "gun": "launcher"}},
        "powertrain": {"max_speed": 0, "reverse_speed": 0, "acceleration": 0, "braking": 1,
                       "rolling_resistance": 1, "steer_rate": 0, "pivot_rate": 0, "grade_resistance": 1,
                       "fuel": {"capacity": 0, "burn_rate": 0}},
        "suspension": {"climb_height": 0, "slope_limit": 90, "settle_rate": 0.4, "grip": 1,
                       "wheel_radius": 0.1, "contact_length": 3.25, "contact_width": 4.25, "travel": 0,
                       "stiffness": 1, "damping": 1, "dive": 0, "lean": 0},
        "turret": {"traverse_rate": 3.0, "elevation_rate": 2.0, "depression": 5, "elevation": 70,
                   "ring": [0.0, 0.0, 0.0]},    # past 70 degrees the centre missile's wings reach the column
        # No main gun: the launcher is the whole armament, as on grim_2.
        "armament": {"trunnion": trunnion, "barrel_length": 0, "recoil": 0},
        # On the elevation axis, the one point of the arms that stays put however high they are laid.
        # Empty until loaded with anti-air missile items. The centre rail fills first and fires last.
        "launcher": {"missile": "ashvehicles:" + MISSILE, "rail": trunnion,
                     "mounts": [[-x / 16 + 0.0, (TRUNNION + MISSILE_Y) / 16, -MISSILE_Z / 16]
                                for x in (RAILS[1], RAILS[0], RAILS[2])]},
        "hull": {"mass": 2300, "cost": 300, "health": 160, "explosion_power": 3, "salvage": 8, "armour": 0,
                 "seats": [[0.0, 0.6, -2.4]]},
        # The eye sits in the gap between two missiles, clear of both bodies.
        "camera": {"pos": [0.0, 4.6, -12.0], "tilt": 8, "cockpit": [0.7, 3.6, 1.0]},
        "sound": {"engine": "ashvehicles:engine.tank", "volume": 0.25, "idle_volume": 0.25,
                  "pitch_min": 1.6, "pitch_max": 1.7, "range": 40},
        "radar": {"range": 2600, "arc": 180, "sweep_ticks": 5, "warning_range": 3000},
    }


def missile_definition():
    return {
        "type": "missile",
        "nation": "jp",
        "item": False,
        "ammo": 3,
        "mass": 100,
        "firing": {"rounds_per_second": 0.5, "spread": 0.0, "salvo": 1},
        "projectile": {
            "damage": 150.0,
            "speed": 3.0,
            "thrust": 0.7,
            "burn_ticks": 150,
            "spool_ticks": 10,
            "top_speed": 40.8,     # Mach 2.4
            "gravity": 0.00025,
            "range": 0,
            "explosion": 2.8,      # a 9 kg warhead, the AIM-9's class
            "tracer": "FFDD66",
            "trail": {"colour": "FFFFFF", "exhaust": "FFFFFF", "density": 2.0, "size": 0.9},
        },
        "guidance": {"turn_rate": 5.0, "lock_angle": 20.0, "lock_range": 2600.0, "lock_ticks": 8,
                     "track_angle": 60.0, "proximity": 3.0, "seeker": "heat"},
        "sound": {"volume": 2.2, "pitch": 1.0},
    }


def recipe():
    return {"type": "ashvehicles:vehicle_crafting", "group": "ashvehicles_vehicle",
            "materials": [{"item": "ashvehicles:steel_plate", "count": 3},
                          {"item": "ashvehicles:machine_parts", "count": 2},
                          {"item": "ashvehicles:circuit_board", "count": 2},
                          {"item": "ashvehicles:avionics", "count": 2}],
            "result": {"count": 1, "id": "ashvehicles:" + VEHICLE}}


def write_json(path, doc, compact=False):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        if compact:
            json.dump(doc, f, ensure_ascii=False, separators=(",", ":"))
        else:
            json.dump(doc, f, ensure_ascii=False, indent=2)
            f.write("\n")


def lang(path, name):
    """Put the two names after the Phalanx's lines, keeping the file's own line endings."""
    with open(path, encoding="utf-8", newline="") as f:
        text = f.read()
    eol = "\r\n" if "\r\n" in text else "\n"
    keys = ["entity.ashvehicles." + VEHICLE, "item.ashvehicles." + VEHICLE]
    lines = [l for l in text.split(eol) if not any('"%s"' % k in l for k in keys)]
    at = next(i for i, l in enumerate(lines) if '"item.ashvehicles.ciws_phalanx"' in l)
    lines[at + 1:at + 1] = ['  "%s": %s,' % (k, json.dumps(name, ensure_ascii=False)) for k in keys]
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write(eol.join(lines))


def views(elements, out):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from matplotlib.patches import Rectangle

    fig, axes = plt.subplots(1, 2, figsize=(12, 6))
    for ax, (u, title) in zip(axes, ((0, "front (x, y)"), (2, "side (z, y), nose left"))):
        for e in elements:
            lo, hi = e["from"], e["to"]
            ax.add_patch(Rectangle((lo[u], lo[1]), hi[u] - lo[u], hi[1] - lo[1], fc="#9a9", ec="#333", lw=0.5))
        ax.axhline(0, color="#4a8", lw=0.6)
        ax.set_aspect("equal")
        ax.autoscale_view()
        ax.set_title(title)
    fig.tight_layout()
    fig.savefig(out, dpi=90)
    plt.close(fig)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--views")
    args = ap.parse_args()

    base, turret, launcher = base_cubes(), turret_cubes(), launcher_cubes()
    tree = group("main", [0, 0, 0], uuids(base) + [
        group("turret", [0, 0, 0], uuids(turret) + [
            group("launcher", [0, TRUNNION, 0], uuids(launcher))])])
    elements = base + turret + launcher
    write_json(os.path.join(ASSETS, "bbmodel", "entity", VEHICLE + ".bbmodel"),
               bbmodel(VEHICLE, elements, [tree]), compact=True)

    shot = missile()
    write_json(os.path.join(ASSETS, "bbmodel", "weapon", MISSILE + ".bbmodel"),
               bbmodel(MISSILE, shot, [group("root", [0, 0, 0], uuids(shot))]), compact=True)

    write_json(os.path.join(DATA, "ashvehicles", "vehicle", VEHICLE + ".json"), vehicle_definition())
    write_json(os.path.join(DATA, "ashvehicles", "weapon", MISSILE + ".json"), missile_definition())
    write_json(os.path.join(DATA, "recipe", VEHICLE + ".json"), recipe())
    lang(os.path.join(ASSETS, "lang", "en_us.json"), "Type 81 Short-Range SAM")
    lang(os.path.join(ASSETS, "lang", "ja_jp.json"), "81式短距離地対空誘導弾")

    if args.views:
        views(elements, args.views)
    print(VEHICLE, len(elements), "cubes;", MISSILE, len(shot), "cubes")


if __name__ == "__main__":
    main()
