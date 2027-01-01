"""CVN-73: copies the model and writes the definition, recipe and names (the hull numbers come from ddg125).
Run after dev/tool/ddg125/build.py. Afterwards: MIN_CUBE=24 node dev/tool/import/boxes.js cvn73:vehicle
and then python dev/tool/cvn73/deck.py"""
import json, shutil

R = "common/src/main/resources/"
D = R + "data/ashvehicles/"
# scale 1: the model is life size (333 m). Definition x keeps the model's sign, z is mirrored, /16.
shutil.copyfile("F:/AIModel/BBModels/cvn73_usn.bbmodel", R + "assets/ashvehicles/bbmodel/entity/cvn73.bbmodel")


def load(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def dump(path, data):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(data, ensure_ascii=False, indent=2) + "\n")


base = load(D + "ashvehicles/vehicle/ddg125.json")


def station(name, seat, weapon, ring, height, length, bearing, bone, gun):
    ciws = weapon == "m61"
    x, y, z = ring
    s = {"name": name, "seat": seat, "weapon": "ashvehicles:" + weapon, "ring": ring,
         "trunnion": [x, height, z], "barrel_length": length, "bearing": bearing, "traverse": 180,
         "elevation": 85 if ciws else 60, "depression": 10, "traverse_rate": 4, "elevation_rate": 3,
         "model": {"bone": bone, "gun": gun}}
    if ciws:
        s["model"]["rest"] = 180  # the barrels are modelled pointing aft
        s["ammunition"] = ["ashvehicles:autocannon_he", "ashvehicles:autocannon_apfsds"]
    return s


m2 = [("M21Armament", 27.6, 69.6), ("M22Armament", -16.4, 133.6),
      ("M23Armament", -36.9, -78.4), ("M24Armament", 28.6, -146.4)]
# shortcut: the M2 mounts have no separate barrel bone, so the whole mount pitches
base["turrets"] = [
    station("ciws_left", 1, "m61", [-23.4, 7.6, -159.0], 9.35, 2.4, 180, "LCIWSArmament", "LCIWSGunArmament"),
    station("ciws_right", 2, "m61", [20.4, 7.1, -161.0], 8.85, 2.4, 180, "RCIWSArmament", "RCIWSGunArmament"),
] + [station(f"m2_{i + 1}", 3 + i, "m2browning", [x, 16.65, z], 17.75, 1.4, 0, bone, "")
     for i, (bone, x, z) in enumerate(m2)]

# Driver: the chair on the island bridge (floor 29.9, ceiling 32.22). The gunners stand behind their mounts.
base["hull"]["seats"] = ([[31.25, 30.45, -50.1], [-23.4, 8.2, -156.0], [20.4, 7.7, -158.0]]
                         + [[x, 17.2, z - 1.2] for _, x, z in m2])
base["hull"].update(health=6000, explosion_power=12)

# One launcher for the two Sea Sparrow and two RAM boxes: 8 + 8 + 21 + 21 rounds.
boxes = [(-22.0, 16.4, 103.6, 8), (33.4, 17.1, -133.4, 8), (22.8, 16.5, 99.1, 21), (-23.2, 9.9, -149.5, 21)]
base["launcher"] = {"missile": "ashvehicles:sm2", "rail": [-22.0, 16.4, 103.6],
                    "cells": [[x, y, z] for i in range(21) for x, y, z, n in boxes if i < n]}

base["model"] = {"scale": 1.0, "bones": {}}
base["armament"] = {"trunnion": [0.0, 20.0, 0.0]}  # no main gun
base["powertrain"].update(steer_rate=0.25, acceleration=0.0008)
base["suspension"].update(contact_length=250, contact_width=40)
base["camera"] = {"pos": [0.0, -0.9, -141.3], "tilt": 14, "cockpit": [31.25, 31.47, -50.1]}
base["hitbox"].update(width=20.0, height=60.0, boxes=[])
dump(D + "ashvehicles/vehicle/cvn73.json", base)

recipe = load(D + "recipe/ddg125.json")
recipe["result"]["id"] = "ashvehicles:cvn73"
recipe["tree"]["requires"] = "ashvehicles:ddg125"
dump(D + "recipe/cvn73.json", recipe)

for lang, name in (("en_us", "USS George Washington (CVN-73)"), ("ja_jp", "空母 ジョージ・ワシントン")):
    path = R + f"assets/ashvehicles/lang/{lang}.json"
    with open(path, "rb") as f:
        text = f.read().decode("utf-8")
    for kind in ("entity", "item"):
        key = f'"{kind}.ashvehicles.cvn73"'
        if key not in text:
            at = text.index(f'"{kind}.ashvehicles.ddg125"')
            text = text[:at] + f'{key}: {json.dumps(name, ensure_ascii=False)},\n  ' + text[at:]
    with open(path, "wb") as f:
        f.write(text.encode("utf-8"))
