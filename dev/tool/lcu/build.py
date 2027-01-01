"""揚陸艇 LCU Mk10 と LCU 1610。持ち込みの模型(実寸なので scale 1)を写し、定義・レシピ・名前を書いて箱を作る。
艦首の道板だけ開閉する(ramp_travel は負 = 艦首側へ倒れる)。後に python dev/tool/tree/build.py。"""
import json, math, os, subprocess

R = "common/src/main/resources/"
D = R + "data/ashvehicles/"


def load(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def dump(path, data, indent=2):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(data, ensure_ascii=False, indent=indent) + "\n")


# すべて模型の座標(画素、艦首が -z)。定義の x と z は模型の反転を /16
BOATS = {
    "lcu_mk10": dict(
        source="lcu_mk10_rm", nation_name=("LCU Mk10 (Royal Marines)", "LCU Mk10 汎用揚陸艇"),
        deck=12.0, front=-210.1, tip=(65.5, -236.1), ramp_width=81.6,
        floor=47.2, bridge=(34.4, 110.4), weapon="mg3",
        guns=[("LGPMGArmament", -50.4, -129.6, 34.4, 49.0), ("RGPMGArmament", 50.4, -129.6, 34.4, 49.0)],
        health=500, speed=0.257, size=(7.6, 11.0), contact=(24, 6), materials=(8, 2, 1)),
    "lcu1610": dict(
        source="lcu1610_usn", nation_name=("LCU 1610", "LCU 1610 型汎用揚陸艇"),
        deck=16.0, front=-286.2, tip=(45.5, -328.0), ramp_width=97.6,
        floor=60.8, bridge=(48.0, -69.6), weapon="m2browning",
        # 箱の生成器が取りこぼす艦首側の甲板 (幅, 後端, 前端)
        deck_plates=[(7.34, 10.45, 14.45), (6.27, 14.45, 17.89)],
        guns=[("LM2Armament", -58.4, -189.6, 37.9, 57.0), ("RM2Armament", 54.4, -15.2, 48.0, 68.0)],
        health=700, speed=0.283, size=(9.2, 10.0), contact=(34, 8), materials=(10, 3, 2)),
}

base = load(D + "ashvehicles/vehicle/ddg125.json")
recipe_base = load(D + "recipe/ddg125.json")

for vid, b in BOATS.items():
    # 模型を写し、道板の蝶番を甲板の前縁へ移す(開くと甲板と面一で始まる)
    bb = load(f"F:/AIModel/BBModels/{b['source']}.bbmodel")
    hinge_px = [0.0, b["deck"], b["front"]]
    moved = 0
    for node in bb.get("groups", []) + bb["outliner"]:
        if isinstance(node, dict) and node.get("name") == "BowRamp":
            node["origin"] = hinge_px
            moved += 1
    assert moved, vid
    dump(R + f"assets/ashvehicles/bbmodel/entity/{vid}.bbmodel", bb, None)

    hinge = [0.0, b["deck"] / 16, -b["front"] / 16]
    rise, reach = b["tip"][0] - b["deck"], b["front"] - b["tip"][1]
    closed = math.degrees(math.atan2(rise, reach))
    length = math.hypot(rise, reach) / 16
    travel = round(closed + 16)  # 開くと水平から 16 度下がり、先端が水際へ届く

    d = json.loads(json.dumps(base))
    for key in ("launcher", "radar", "turrets"):
        d.pop(key, None)
    seat_y = round(b["floor"] / 16 + 0.6, 2)
    driver = [round(-b["bridge"][0] / 16, 2), seat_y, round(-b["bridge"][1] / 16, 2)]
    seats, turrets = [driver], []
    for i, (bone, x, z, ring, height) in enumerate(b["guns"]):
        at = [round(-x / 16, 2), round(ring / 16, 2), round(-z / 16, 2)]
        turrets.append({
            "name": "gun_left" if at[0] < 0 else "gun_right", "seat": i + 1, "weapon": "ashvehicles:" + b["weapon"],
            "ring": at, "trunnion": [at[0], round(height / 16, 2), at[2]], "barrel_length": 1.0,
            "bearing": 0, "traverse": 180, "elevation": 60, "depression": 10,
            "traverse_rate": 4, "elevation_rate": 3, "model": {"bone": bone, "gun": ""}})
        seats.append([at[0], round(at[1] + 0.6, 2), round(at[2] - 1.0, 2)])
    d["turrets"] = turrets
    d["hull"].update(health=b["health"], explosion_power=4, armour=2, seats=seats)
    d["model"] = {"scale": 1.0, "bones": {"ramp": "BowRamp"}, "ramp_travel": -travel}
    d["turret"].update(ring=[0.0, 3.0, 0.0])
    d["armament"] = {"trunnion": [0.0, 3.0, 0.0]}  # 主砲は無い
    d["powertrain"].update(max_speed=b["speed"], reverse_speed=0.1, acceleration=0.002, steer_rate=1.0)
    d["suspension"].update(contact_length=b["contact"][0], contact_width=b["contact"][1])
    d["camera"] = {"pos": [0.0, -1.0, -26.0], "tilt": 14, "cockpit": [driver[0], round(seat_y + 1.02, 2), driver[2]]}
    d["hitbox"].update(width=b["size"][0], height=b["size"][1], tracking_range=12, boxes=[])
    path = D + f"ashvehicles/vehicle/{vid}.json"
    dump(path, d)

    subprocess.run(["node", "dev/tool/import/boxes.js", f"{vid}:vehicle"], check=True,
                   env={**os.environ, "MIN_CUBE": "8"})
    d = load(path)
    half = math.radians(closed)
    boxes = [x for x in d["hitbox"]["boxes"] if x.get("mount") != "ramp"]
    boxes.append({
        "name": "bow_ramp", "mount": "ramp", "pivot": [round(v, 3) for v in hinge],
        "offset": [0.0, round(hinge[1] + length / 2 * math.sin(half), 3), round(hinge[2] + length / 2 * math.cos(half), 3)],
        "size": [round(b["ramp_width"] / 16, 3), 0.15, round(length, 3)],
        "rotation": [round(closed, 3), 0.0, 0.0]})
    for i, (width, aft, fore) in enumerate(b.get("deck_plates", [])):
        boxes.append({"name": f"bow_deck_{i + 1}", "offset": [0.0, round(b["deck"] / 16 - 0.06, 3), round((aft + fore) / 2, 3)],
                      "size": [width, 0.12, round(fore - aft, 3)]})
    d["hitbox"]["boxes"] = boxes
    dump(path, d)

    recipe = json.loads(json.dumps(recipe_base))
    plate, parts, circuit = b["materials"]
    counts = {"armor_plate": plate, "machine_parts": parts, "circuit_board": circuit, "engine": 1}
    recipe["materials"] = [{"item": "ashvehicles:" + k, "count": v} for k, v in counts.items()]
    recipe["result"]["id"] = "ashvehicles:" + vid
    dump(D + f"recipe/{vid}.json", recipe)

    for lang, name in zip(("en_us", "ja_jp"), b["nation_name"]):
        path = R + f"assets/ashvehicles/lang/{lang}.json"
        with open(path, "rb") as f:
            text = f.read().decode("utf-8")
        for kind in ("entity", "item"):
            key = f'"{kind}.ashvehicles.{vid}"'
            if key not in text:
                at = text.index(f'"{kind}.ashvehicles.ddg125"')
                text = text[:at] + f'{key}: {json.dumps(name, ensure_ascii=False)},\n  ' + text[at:]
        with open(path, "wb") as f:
            f.write(text.encode("utf-8"))
    print(vid, "ramp closed", round(closed, 1), "travel", travel, "len", round(length, 2))
