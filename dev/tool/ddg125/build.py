"""DDG-125: copies the model and writes the definition, recipe and names (the hull numbers come from zumwalt).
Afterwards: MIN_CUBE=12 node dev/tool/import/boxes.js ddg125:vehicle"""
import json, shutil

R = "common/src/main/resources/"
D = R + "data/ashvehicles/"
# scale 1: the model is already life size (155 m). Model -z is the bow and the bbmodel x keeps its sign in the definition.
shutil.copyfile("F:/AIModel/BBModels/ddg125_usn.bbmodel", R + "assets/ashvehicles/bbmodel/entity/ddg125.bbmodel")

base = json.load(open(D + "ashvehicles/vehicle/zumwalt.json", encoding="utf-8"))


def station(name, seat, weapon, x, y, z, bone, gun, length, bearing=0):
    return {"name": name, "seat": seat, "weapon": "ashvehicles:" + weapon, "ring": [x, y, z],
            "trunnion": [x, y + 1.7, z], "barrel_length": length, "bearing": bearing, "traverse": 180,
            "elevation": 85 if weapon == "m61" else 60, "depression": 10, "traverse_rate": 4,
            "elevation_rate": 3, "model": {"bone": bone, "gun": gun},
            "ammunition": ["ashvehicles:autocannon_he", "ashvehicles:autocannon_apfsds"]}


base["model"] = {"scale": 1.0, "bones": {"turret": "GunArmament", "gun": "GunBarrelArmament"}}
base["turret"].update(ring=[0.0, 7.9, 48.35], elevation=65)
base["armament"].update(trunnion=[0.0, 10.05, 48.45], barrel_length=7.57)
del base["armament"]["barrels"]
base["launcher"]["rail"] = [0.0, 7.8, 40.6]
base["launcher"]["missile"] = "ashvehicles:sm2"
# The VLS hatches, fore and aft alternately (definition x/z are the model's mirrored).
model = json.load(open("F:/AIModel/BBModels/ddg125_usn.bbmodel", encoding="utf-8"))
elements = {e["uuid"]: e for e in model["elements"]}
groups = {g["uuid"]: g for g in model["groups"]}
hatches = []
for node in model["outliner"]:
    if isinstance(node, dict) and groups.get(node["uuid"], node).get("name") in ("VLSFArmament", "VLSAArmament"):
        found = {(round(-(e["from"][0] + e["to"][0]) / 32, 2), round(e["to"][1] / 16, 2),
                  round(-(e["from"][2] + e["to"][2]) / 32, 2))
                 for e in (elements[k] for k in node["children"] if isinstance(k, str))
                 if e["name"].startswith("vls_hatch") and e["to"][0] - e["from"][0] < 16}
        hatches.append(sorted(found))
# 32 cells forward and 64 aft, as on the real ship; the launcher holds one missile per cell.
assert sorted(map(len, hatches)) == [32, 64], [len(h) for h in hatches]
base["launcher"]["cells"] = [list(h[i]) for i in range(64) for h in hatches if i < len(h)]
base["turrets"] = [
    station("ciws", 1, "m61", 0.0, 11.9, -28.05, "CIWSArmament", "CIWSGunArmament", 2.85, 180),
    # shortcut: the Mk38 has no separate barrel bone, so the whole mount pitches; split the model if it shows
    station("mk38_right", 2, "m242", 7.6, 7.0, 1.95, "RMk38Armament", "", 1.3),
    station("mk38_left", 3, "m242", -7.6, 7.0, 1.95, "LMk38Armament", "", 1.3),
]
# Driver: the starboard chair on the bridge (floor 16.4, ceiling 18.7, windows 17.5-18.55, model z -28..-19).
# The CIWS barrels are modelled pointing aft.
base["turrets"][0]["model"]["rest"] = 180
base["hull"]["seats"] = [[-0.75, 16.93, 23.2], [0.0, 12.6, -24.0], [5.0, 7.0, 1.95], [-5.0, 7.0, 1.95]]
base["camera"] = {"pos": [0.0, 24.0, -40.0], "tilt": 12, "cockpit": [-0.75, 17.95, 23.2]}
base["hitbox"].update(width=20.0, height=44.0, boxes=[])


def dump(path, data):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(data, ensure_ascii=False, indent=2) + "\n")


dump(D + "ashvehicles/vehicle/ddg125.json", base)
recipe = json.load(open(D + "recipe/zumwalt.json", encoding="utf-8"))
recipe["result"]["id"] = "ashvehicles:ddg125"
recipe["tree"]["requires"] = "ashvehicles:zumwalt"
dump(D + "recipe/ddg125.json", recipe)
