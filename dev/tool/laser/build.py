"""Laser weapons: the pulse laser gun pod (lasergun) and the TLS pod (tls).

Writes, from the tables below:

  assets/ashvehicles/bbmodel/weapon/<id>.bbmodel   cubes + embedded 32x32 pixel-art texture
  assets/ashvehicles/sounds/laser_pulse.ogg        one pulse, played every firing tick
  assets/ashvehicles/sounds/tls_beam.ogg           0.65 s of beam hum, replayed every 10 ticks
                                                   (sound.interval in weapon/tls.json)

The weapon definitions (data/ashvehicles/ashvehicles/weapon/*.json), the recipes, the language
lines and sounds.json are hand-written; this only makes what is generated.

Models follow the shipped stores: no root rotation, nose (the emitter) toward -Z, pixels.

    python dev/tool/laser/build.py            # write everything
    python dev/tool/laser/build.py --sounds   # only the sounds
    python dev/tool/laser/build.py --models   # only the models
"""
import argparse
import base64
import io
import json
import os
import subprocess
import tempfile
import uuid

import numpy as np
import soundfile as sf
from PIL import Image, ImageDraw

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
ASSETS = os.path.join(ROOT, "common", "src", "main", "resources", "assets", "ashvehicles")

# ---------------------------------------------------------------------------------------------------
# Texture: 32x32 sheet of 8x8 panels, one panel per paint, the pixel-art look of the shipped models.
# ---------------------------------------------------------------------------------------------------
SWATCH = {
    # name: (fill, line, highlight)
    "body": ((160, 166, 172), (116, 122, 128), (196, 202, 208)),
    "dark": ((70, 74, 82), (44, 47, 54), (98, 102, 110)),
    "vent": ((52, 55, 60), (30, 32, 36), (84, 88, 94)),
    "red": ((236, 60, 60), (150, 20, 24), (255, 170, 170)),
    "blue": ((80, 196, 255), (24, 110, 170), (200, 240, 255)),
    "gold": ((214, 176, 84), (150, 116, 40), (246, 222, 150)),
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
        if name == "vent":
            for py in range(y + 2, y + 7, 2):
                d.line([x + 2, py, x + 6, py], fill=line)
        elif name in ("red", "blue"):
            # a lens: bright centre
            d.rectangle([x + 3, y + 3, x + 4, y + 4], fill=(255, 255, 255))
        else:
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
    lo = [min(a[i], b[i]) for i in range(3)]
    hi = [max(a[i], b[i]) for i in range(3)]
    e = {"name": "cube", "type": "cube", "uuid": str(uuid.uuid4()), "export": True,
         "from": lo, "to": hi, "autouv": 0, "color": 0,
         "origin": pivot or [(lo[0] + hi[0]) / 2, (lo[1] + hi[1]) / 2, (lo[2] + hi[2]) / 2],
         "box_uv": False, "faces": faces(paint)}
    if rot:
        e["rotation"] = rot
    return e


def octagon(r, z0, z1, paint="body", y=0.0):
    """A round-ish body: a square and the same square turned 45 degrees about z."""
    return [cube([-r, y - r, z0], [r, y + r, z1], paint),
            cube([-r, y - r, z0], [r, y + r, z1], paint, rot=[0, 0, 45], pivot=[0, y, (z0 + z1) / 2])]


def lasergun():
    """A slim pod: body, cooling fins at the back, a ring and a red emitter at the nose."""
    els = []
    els += octagon(2.4, -11, 13)
    els += [cube([-2.6, -2.6, 2], [2.6, 2.6, 8], "vent")]          # radiator band
    els += [cube([-0.4, -4.4, 8], [0.4, 4.4, 14], "dark"),         # cross fins at the tail
            cube([-4.4, -0.4, 8], [4.4, 0.4, 14], "dark")]
    els += octagon(1.9, -15, -11, "dark")                          # nose ring
    els += [cube([-1.2, -1.2, -16.5], [1.2, 1.2, -15], "red")]     # emitter lens
    els += [cube([-0.6, 2.4, -6], [0.6, 3.4, 4], "gold")]          # lug strip on top
    return els


def tls():
    """A heavy pod with a ball turret under the front holding a blue mirror."""
    els = []
    els += octagon(3.4, -14, 18)
    els += [cube([-3.6, -3.6, 4], [3.6, 3.6, 12], "vent"),          # radiators
            cube([-3.6, -3.6, -9], [3.6, 3.6, -6], "dark")]
    els += octagon(2.6, -19, -14, "dark")                           # tapered nose
    els += [cube([-1.6, -1.6, -20], [1.6, 1.6, -19], "blue")]       # forward window
    # the turret: a ball under the front with a mirror facing forward and down
    els += [cube([-2.6, -6.6, -12], [2.6, -2.6, -6], "dark"),
            cube([-2.6, -6.6, -12], [2.6, -2.6, -6], "dark", rot=[0, 45, 0], pivot=[0, -4.6, -9]),
            cube([-1.6, -6.0, -12.6], [1.6, -3.4, -11.8], "blue")]
    els += [cube([-0.5, -5.5, 14], [0.5, 5.5, 20], "dark"),         # tail fins
            cube([-5.5, -0.5, 14], [5.5, 0.5, 20], "dark")]
    els += [cube([-0.8, 3.4, -8], [0.8, 4.4, 8], "gold")]           # lug strip
    return els


def bbmodel(rid, els):
    return {
        "meta": {"format_version": "4.5", "model_format": "animated_entity_model", "box_uv": False},
        "name": rid, "model_identifier": rid, "visible_box": [3, 3, 0],
        "resolution": {"width": 32, "height": 32},
        "elements": els,
        "outliner": [{"name": "root", "uuid": str(uuid.uuid4()), "export": True, "isOpen": False,
                      "origin": [0, 0, 0], "rotation": [0, 0, 0],
                      "children": [e["uuid"] for e in els]}],
        "textures": [{"name": rid + ".png", "folder": "", "namespace": "", "id": "0",
                      "width": 32, "height": 32, "uv_width": 32, "uv_height": 32,
                      "particle": False, "render_mode": "default", "visible": True,
                      "internal": True, "saved": True, "uuid": str(uuid.uuid4()),
                      "source": texture()}],
        "animations": [],
    }


def write_json(path, doc):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        json.dump(doc, f, ensure_ascii=False, indent=2)
        f.write("\n")


# ---------------------------------------------------------------------------------------------------
# Sounds. Mono (positional), 44.1 kHz, one-shots, so the Vorbis seam rule for loops does not apply.
# ---------------------------------------------------------------------------------------------------
RATE = 44100


def pulse():
    """0.14 s: a fast downward chirp with a click and a little hiss. The classic pew."""
    n = int(RATE * 0.14)
    t = np.arange(n) / RATE
    f = 2600.0 * np.exp(-t * 14.0) + 520.0
    phase = 2 * np.pi * np.cumsum(f) / RATE
    tone = np.sin(phase) + 0.35 * np.sin(2 * phase) + 0.15 * np.sign(np.sin(phase))
    env = np.exp(-t * 26.0) * np.minimum(1.0, t / 0.002)
    noise = np.random.default_rng(7).normal(0, 1, n) * np.exp(-t * 60.0) * 0.25
    return (tone * env + noise) * 0.45


def beam():
    """0.65 s: low mains-like buzz, a ringing mid and a high whine, gently throbbing."""
    n = int(RATE * 0.65)
    t = np.arange(n) / RATE
    buzz = np.sign(np.sin(2 * np.pi * 96 * t)) * 0.25 + np.sin(2 * np.pi * 192 * t) * 0.25
    mid = np.sin(2 * np.pi * 880 * t + 3 * np.sin(2 * np.pi * 7 * t)) * 0.22
    whine = np.sin(2 * np.pi * 3150 * t) * 0.10
    throb = 0.8 + 0.2 * np.sin(2 * np.pi * 11 * t)
    noise = np.random.default_rng(11).normal(0, 1, n) * 0.04
    env = np.minimum(1.0, t / 0.03) * np.minimum(1.0, (0.65 - t) / 0.18)
    return (buzz + mid + whine + noise) * throb * env * 0.6


def write_ogg(name, samples):
    out = os.path.join(ASSETS, "sounds", name + ".ogg")
    peak = np.max(np.abs(samples))
    samples = samples / peak * 0.9 if peak > 0 else samples
    with tempfile.TemporaryDirectory() as tmp:
        wav = os.path.join(tmp, name + ".wav")
        sf.write(wav, samples.astype(np.float32), RATE, subtype="PCM_16")
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", wav, "-ac", "1", "-c:a", "libvorbis",
                        "-q:a", "6", out], check=True)
    print("wrote", os.path.relpath(out, ROOT))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--sounds", action="store_true")
    ap.add_argument("--models", action="store_true")
    args = ap.parse_args()
    both = not args.sounds and not args.models

    if both or args.models:
        for rid, els in (("lasergun", lasergun()), ("tls", tls())):
            path = os.path.join(ASSETS, "bbmodel", "weapon", rid + ".bbmodel")
            write_json(path, bbmodel(rid, els))
            print("wrote", os.path.relpath(path, ROOT))

    if both or args.sounds:
        write_ogg("laser_pulse", pulse())
        write_ogg("tls_beam", beam())


if __name__ == "__main__":
    main()
