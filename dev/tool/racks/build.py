# -*- coding: utf-8 -*-
"""
Writes the racks this folder describes: the definition file, the recipe and the bbmodel (cubes and
an embedded texture), all from the one table in RACKS below.

    python dev/tool/racks/build.py            # write everything
    python dev/tool/racks/build.py --views    # also draw dev/drafts/racks/<id>.png (front and side, with stores)

Model units are Blockbench pixels (1/16 block). The frame is the file's: +y up, the stations are the
same points divided by 16. Every rack here is symmetric in x and z, so the half turn the body bone
carries (and the game's own) does not change where anything lands.

The pylon point is y = 0. A store's centre hangs on its station; the rack's hooks sit a pixel or two
above the store's top, as the shipped triple ejector does.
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

# ---------------------------------------------------------------------------------------------------
# The texture: a 32x32 sheet of 8x8 panels. Each cube face shows one whole panel, so every face gets
# a one-pixel panel line and a highlight, the pixel-art look the shipped models have.
# ---------------------------------------------------------------------------------------------------
SWATCH = {
    # name: (fill, line, highlight)
    "body": ((178, 180, 182), (132, 134, 136), (204, 206, 208)),
    "dark": ((96, 100, 106), (64, 67, 72), (124, 128, 134)),
    "rail": ((146, 150, 156), (104, 108, 114), (176, 180, 186)),
    "hook": ((70, 72, 76), (44, 46, 50), (98, 100, 104)),
    "accent": ((236, 206, 96), (176, 146, 52), (252, 232, 150)),
    "plug": ((92, 168, 220), (52, 108, 156), (150, 206, 244)),
}
ORDER = list(SWATCH)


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
        # a rivet line across the middle, the panel's one detail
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


def cube(a, b, paint="body", rot=None, pivot=None):
    """One cube from corner a to corner b (pixels). rot is [x, y, z] degrees about pivot."""
    lo = [min(a[i], b[i]) for i in range(3)]
    hi = [max(a[i], b[i]) for i in range(3)]
    e = {"name": "cube", "type": "cube", "uuid": str(uuid.uuid4()), "export": True,
         "from": lo, "to": hi, "autouv": 0, "color": 0,
         "origin": pivot or [(lo[0] + hi[0]) / 2, (lo[1] + hi[1]) / 2, (lo[2] + hi[2]) / 2],
         "box_uv": False, "faces": faces(paint)}
    if rot:
        e["rotation"] = rot
    return e


def mirror_x(a, b):
    return [-b[0], a[1], a[2]], [-a[0], b[1], b[2]]


def pair(a, b, paint="body", rot=None):
    """The cube and its mirror across x = 0. A z rotation flips sign with the mirror."""
    ma, mb = mirror_x(a, b)
    if rot:
        c = cube(a, b, paint, rot)
        m = cube(ma, mb, paint, [rot[0], -rot[1], -rot[2]])
        return [c, m]
    return [cube(a, b, paint), cube(ma, mb, paint)]


# ---------------------------------------------------------------------------------------------------
# The racks
# ---------------------------------------------------------------------------------------------------
def m299():
    """M299: four Hellfire rails, two over two either side of a deep spine (AH-64, MQ-9 and the rest)."""
    up, low = 0.0, -7.0          # station heights in pixels
    sx = 3.52                    # 0.22 block either side
    els = [
        cube([-1, -6, -8], [1, 7, 9], "body"),            # spine
        cube([-2, 5, -5], [2, 7.5, 7], "dark"),           # attach shoe
        cube([-1.5, -5, 9], [1.5, 6, 11.5], "dark"),      # nose of the spine
        cube([-1.5, 0, -10], [1.5, 2.5, -8], "plug"),     # umbilical box
    ]
    els += pair([1, up + 3, -10], [5.5, up + 4.5, 10], "rail")      # upper rails
    els += pair([1, low + 3, -10], [5.5, low + 4.5, 10], "rail")    # lower rails
    els += pair([5.5, up + 3, 8], [6.0, up + 4.5, 10], "accent")    # rail-end detents
    els += pair([5.5, low + 3, 8], [6.0, low + 4.5, 10], "accent")
    x = round(sx / 16, 4)
    return els, [[x, up / 16, 0.0], [-x, up / 16, 0.0], [x, low / 16, 0.0], [-x, low / 16, 0.0]]


def bru41():
    """BRU-41 (MER-10N): two triple ejectors on one beam, six 500-lb class stores."""
    els = [
        cube([-2.5, 2, -29], [2.5, 7, 29], "body"),       # beam
        cube([-2, 7, -5], [2, 8.5, 5], "dark"),           # attach lugs
        cube([-2, 2.5, 29], [2, 6.5, 32], "dark"),        # nose fairing
        cube([-2, 2.5, -32], [2, 6.5, -29], "dark"),      # tail fairing
        cube([-1, 3, -2], [1, 7.5, 2], "plug"),           # electrical box
    ]
    for z in (23.2, -23.2):
        els.append(cube([-8, 3, z - 3], [8, 5, z + 3], "dark"))          # cross arm
        els.append(cube([-1, 1, z - 1.5], [1, 2.5, z + 1.5], "hook"))    # centre hook
        els += pair([6, 1, z - 1.5], [8, 2.5, z + 1.5], "hook")          # shoulder hooks
        els += pair([3, 1.5, z + 2], [4, 3, z + 3], "accent")            # sway braces
    places = []
    # 1.45 blocks fore and aft: far enough that two GBU-12s, the longest store it takes, do not meet
    for z in (1.45, -1.45):
        places += [[0.0, -0.125, z], [-0.44, 0.0, z], [0.44, 0.0, z]]
    return els, places


def bru33():
    """BRU-33 canted vertical ejector rack: two stores either side, shoes canted outward."""
    els = [
        cube([-2, 2, -9], [2, 7.5, 9], "body"),           # body
        cube([-1.5, 7.5, -4], [1.5, 8.5, 4], "dark"),     # attach lugs
        cube([-1.5, 2.5, 9], [1.5, 6.5, 11], "dark"),     # nose
        cube([-1.5, 2.5, -11], [1.5, 6.5, -9], "dark"),   # tail
    ]
    # the canted shoes, outer edge low; on +x a negative z rotation lowers the outer end
    els += pair([2, 2.5, -6], [7.5, 4, 6], "rail", rot=[0, 0, -35])
    els += pair([5.2, 0.4, -4.5], [6.7, 1.6, -2.5], "hook")
    els += pair([5.2, 0.4, 2.5], [6.7, 1.6, 4.5], "hook")
    els += pair([2, 4.5, -1], [3, 6, 1], "accent")                       # gas cartridges
    # 0.36 either side clears the body for a FAB-500, the widest store it takes
    return els, [[0.36, -0.15, 0.0], [-0.36, -0.15, 0.0]]


def mbd3():
    """MBD3-U2T: two bombs in tandem on one long beam (Su-24, Su-34, Su-25)."""
    els = [
        cube([-2, 2, -34], [2, 6.5, 34], "body"),         # beam
        cube([-1.5, 6.5, -6], [1.5, 8, 6], "dark"),       # attach shoe
        cube([-1.5, 2.5, 34], [1.5, 6, 38], "dark"),      # nose fairing
        cube([-1.5, 2.5, -38], [1.5, 6, -34], "dark"),    # tail fairing
        cube([-1, 3, -2], [1, 6.5, 2], "plug"),
    ]
    for z in (28, -28):
        els.append(cube([-1.5, 0.5, z - 3], [1.5, 2, z + 3], "hook"))    # bomb lock
        for dz in (-6, 5):
            els += pair([2, 1.5, z + dz], [5, 3, z + dz + 1], "dark")     # sway brace arms
            els += pair([4, 0.5, z + dz], [5, 1.5, z + dz + 1], "hook")   # brace pads
        els.append(cube([-2.1, 3, z - 1], [2.1, 4.5, z + 1], "accent"))   # station stencil band
    return els, [[0.0, -0.2, 1.75], [0.0, -0.2, -1.75]]


def aku170():
    """AKU-170: the ejector launcher a semi-active or active missile is thrown clear by."""
    els = [
        cube([-2.5, 2.5, -14], [2.5, 7, 14], "body"),     # housing
        cube([-2, 2.8, 14], [2, 6.5, 18], "dark"),        # nose fairing
        cube([-2, 2.8, -17], [2, 6.5, -14], "dark"),      # tail fairing
        cube([-1.5, 7, -4], [1.5, 8, 4], "dark"),         # attach lugs
        cube([2.5, 3.5, -3], [3.5, 5.5, 3], "plug"),      # umbilical
        cube([-3.5, 3.5, -3], [-2.5, 5.5, 3], "plug"),
    ]
    for z in (7.5, -7.5):
        els.append(cube([-1, 1, z - 1.5], [1, 2.5, z + 1.5], "hook"))    # ejector piston
        els += pair([2.5, 1.2, z - 2], [3.5, 3, z + 2], "hook")          # sway braces
        els.append(cube([-2.6, 4, z - 0.5], [2.6, 5, z + 0.5], "accent"))
    return els, [[0.0, -0.06, 0.0]]


RACKS = {
    "m299": dict(build=m299, mass=65, accepts=["missile"], max_store_mass=60,
                 en="M299 Hellfire Launcher", ja="M299 ヘルファイア4連装ランチャー",
                 recipe=[("ashvehicles:single_rail", 4), ("ashvehicles:steel_plate", 1),
                         ("ashvehicles:machine_parts", 1)]),
    "bru41": dict(build=bru41, mass=100, accepts=["bomb"], max_store_mass=300,
                  en="BRU-41 Six-Store Ejector Rack", ja="BRU-41 6連装投下ラック",
                  recipe=[("ashvehicles:triple_ejector", 2), ("ashvehicles:steel_plate", 1),
                          ("ashvehicles:machine_parts", 1)]),
    "bru33": dict(build=bru33, mass=50, accepts=["bomb"], max_store_mass=600,
                  en="BRU-33 Canted Twin Ejector Rack", ja="BRU-33 斜め2連装投下ラック",
                  recipe=[("ashvehicles:single_rail", 2), ("ashvehicles:steel_plate", 1),
                          ("ashvehicles:machine_parts", 1)]),
    "mbd3": dict(build=mbd3, mass=60, accepts=["bomb"], max_store_mass=550,
                 en="MBD3-U2T Tandem Bomb Rack", ja="MBD3-U2T 縦列2連装ラック",
                 recipe=[("ashvehicles:single_rail", 2), ("ashvehicles:steel_plate", 2),
                         ("ashvehicles:machine_parts", 1)]),
    "aku170": dict(build=aku170, mass=45, accepts=["missile"], max_store_mass=0,
                   en="AKU-170 Ejector Launcher", ja="AKU-170 射出式ランチャー",
                   recipe=[("ashvehicles:single_rail", 1), ("ashvehicles:machine_parts", 1)],
                   count=1),
}


def bbmodel(rid, els):
    return {
        "meta": {"format_version": "4.5", "model_format": "animated_entity_model", "box_uv": False},
        "name": rid, "model_identifier": rid, "visible_box": [3, 3, 0],
        "resolution": {"width": 32, "height": 32},
        "elements": els,
        "outliner": [{"name": "body", "uuid": str(uuid.uuid4()), "export": True, "isOpen": False,
                      "origin": [0, 0, 0], "rotation": [0, -180, 0],
                      "children": [e["uuid"] for e in els]}],
        "textures": [{"name": rid + ".png", "folder": "", "namespace": "", "id": "0",
                      "width": 32, "height": 32, "uv_width": 32, "uv_height": 32,
                      "particle": False, "render_mode": "default", "visible": True,
                      "internal": True, "saved": True, "uuid": str(uuid.uuid4()),
                      "source": texture()}],
        "animations": [],
    }


def write_json(path, doc, compact=False):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        if compact:
            json.dump(doc, f, ensure_ascii=False, separators=(",", ":"))
        else:
            json.dump(doc, f, ensure_ascii=False, indent=2)
            f.write("\n")


def definition(spec, places):
    doc = {"mass": spec["mass"], "stations": places, "accepts": spec["accepts"]}
    if spec["max_store_mass"]:
        doc["max_store_mass"] = spec["max_store_mass"]
    return doc


def recipe(rid, spec):
    return {"type": "ashvehicles:vehicle_crafting", "group": "ashvehicles_rack", "tab": "equipment",
            "materials": [{"item": i, "count": n} for i, n in spec["recipe"]],
            "result": {"count": spec.get("count", 1), "id": "ashvehicles:" + rid}}


def lang(path, key_of, names):
    """Insert the item names after the multiple ejector's line, keeping the file's own layout."""
    with open(path, encoding="utf-8") as f:
        lines = f.read().split("\n")
    lines = [l for l in lines if not any(('"%s"' % key_of(r)) in l for r in names)]
    at = next(i for i, l in enumerate(lines) if '"item.ashvehicles.multiple_ejector"' in l)
    new = ['  "%s": %s,' % (key_of(r), json.dumps(n, ensure_ascii=False)) for r, n in names.items()]
    lines[at + 1:at + 1] = new
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines))


def store_box(weapon):
    """A store's extent in pixels, from its bbmodel, or None."""
    p = os.path.join(ASSETS, "bbmodel", "weapon", weapon + ".bbmodel")
    if not os.path.exists(p):
        return None
    d = json.load(open(p, encoding="utf-8"))
    lo = [1e9] * 3
    hi = [-1e9] * 3
    for e in d["elements"]:
        if "from" not in e:
            continue
        for i in range(3):
            lo[i] = min(lo[i], e["from"][i], e["to"][i])
            hi[i] = max(hi[i], e["from"][i], e["to"][i])
    return lo, hi


SAMPLE = {"m299": "agm114", "bru41": "gbu_12", "bru33": "fab_500", "mbd3": "fab_500",
          "aku170": "aim120"}


def views(rid, els, places, out):
    """Front (x-y) and side (z-y) silhouettes, the rack in grey, the sample stores in outline."""
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from matplotlib.patches import Polygon, Rectangle
    import math

    def corners(e):
        lo, hi = e["from"], e["to"]
        pts = [[x, y, z] for x in (lo[0], hi[0]) for y in (lo[1], hi[1]) for z in (lo[2], hi[2])]
        r = e.get("rotation")
        if r and r[2]:
            a = math.radians(r[2])
            ox, oy = e["origin"][0], e["origin"][1]
            pts = [[ox + (p[0] - ox) * math.cos(a) - (p[1] - oy) * math.sin(a),
                    oy + (p[0] - ox) * math.sin(a) + (p[1] - oy) * math.cos(a), p[2]] for p in pts]
        return pts

    fig, axes = plt.subplots(1, 2, figsize=(12, 4.5), gridspec_kw={"width_ratios": [1, 2]})
    box = store_box(SAMPLE[rid])
    for ax, (u, title) in zip(axes, ((0, "front (x, y)"), (2, "side (z, y)"))):
        for e in els:
            pts = corners(e)
            if u == 0 and e.get("rotation"):
                hull = sorted({(round(p[0], 3), round(p[1], 3)) for p in pts})
                cx = sum(h[0] for h in hull) / len(hull)
                cy = sum(h[1] for h in hull) / len(hull)
                hull.sort(key=lambda h: math.atan2(h[1] - cy, h[0] - cx))
                ax.add_patch(Polygon(hull, fc="#999", ec="#333", lw=0.6))
            else:
                us = [p[u] for p in pts]
                ys = [p[1] for p in pts]
                ax.add_patch(Rectangle((min(us), min(ys)), max(us) - min(us), max(ys) - min(ys),
                                       fc="#999", ec="#333", lw=0.6))
        if box:
            lo, hi = box
            for s in places:
                c = [s[0] * 16, s[1] * 16, s[2] * 16]
                ax.add_patch(Rectangle((c[u] + lo[u], c[1] + lo[1]), hi[u] - lo[u], hi[1] - lo[1],
                                       fc="none", ec="#c33", lw=1))
        ax.axhline(0, color="#4a8", lw=0.6)
        ax.set_aspect("equal")
        ax.autoscale_view()
        ax.set_title("%s %s, stores %s" % (rid, title, SAMPLE[rid]))
    fig.tight_layout()
    fig.savefig(out, dpi=90)
    plt.close(fig)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--views", action="store_true")
    args = ap.parse_args()

    for rid, spec in RACKS.items():
        els, places = spec["build"]()
        write_json(os.path.join(DATA, "ashvehicles", "rack", rid + ".json"), definition(spec, places))
        write_json(os.path.join(DATA, "recipe", rid + ".json"), recipe(rid, spec))
        write_json(os.path.join(ASSETS, "bbmodel", "rack", rid + ".bbmodel"), bbmodel(rid, els),
                   compact=True)
        if args.views:
            out = os.path.join(ROOT, "dev", "drafts", "racks")
            os.makedirs(out, exist_ok=True)
            views(rid, els, places, os.path.join(out, rid + ".png"))
        print(rid, len(els), "cubes,", len(places), "stations")

    lang(os.path.join(ASSETS, "lang", "en_us.json"), lambda r: "item.ashvehicles." + r,
         {r: s["en"] for r, s in RACKS.items()})
    lang(os.path.join(ASSETS, "lang", "ja_jp.json"), lambda r: "item.ashvehicles." + r,
         {r: s["ja"] for r, s in RACKS.items()})


if __name__ == "__main__":
    main()
