"""Give the roof machine gun to seat 1 as a turret station riding the main turret.

Idempotent; run again after a generator rewrites one of these vehicle files.
Positions are read off each bbmodel's mg bone (machine axes: x right, y up, z forward).
"""
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
VEHICLES = ROOT / "common/src/main/resources/data/ashvehicles/ashvehicles/vehicle"

# vehicle: (weapon, bone, ring, trunnion, barrel_length)
GUNS = {
    "leopard_2a6": ("mg3", "mg3", [-0.9, 2.43, -0.32], [-1.04, 2.55, -0.2], 0.88),
    "m1a2": ("mg3", "mg", [0.47, 2.73, 0.5], [0.555, 2.76, 0.5], 1.35),
    "m4_sherman": ("mg3", "mg", [0.45, 2.88, -0.9], [0.38, 2.9, -0.9], 1.18),
    "merkava": ("mg3", "mg", [0.5, 2.76, -0.54], [0.56, 2.8, -0.54], 0.82),
    "of40": ("mg3", "mg", [-0.43, 2.82, -0.46], [-0.49, 2.85, -0.46], 0.98),
    "type10": ("mg3", "mg", [0.17, 2.78, 0.45], [0.055, 2.8, 0.45], 1.14),
    "type90": ("mg3", "mg", [-0.09, 2.6, 0.71], [-0.2, 2.62, 0.71], 1.11),
    "t_90m": ("kord", "rws_gun", [0.22, 2.85, -1.31], [0.23, 2.83, -1.31], 0.93),
    "kf41": ("mg3", "rws_gun", [0.16, 3.28, -0.66], [0.26, 3.38, -0.66], 1.04),
}
# Their coaxial gun was placed on the roof gun; put it beside the main gun instead.
COAX = {"leopard_2a6": [0.35, 1.95, 2.6], "t_90m": [0.3, 1.74, 1.6]}

for name, (weapon, bone, ring, trunnion, length) in GUNS.items():
    path = VEHICLES / f"{name}.json"
    text = path.read_text(encoding="utf-8")
    if name in COAX:
        text = re.sub(r'("coaxial"\s*:\s*\{.*?"muzzle"\s*:\s*)\[[^\]]*\]',
                      lambda m: m.group(1) + json.dumps(COAX[name]), text, count=1, flags=re.S)
    if "turrets" not in json.loads(text):
        station = {
            "name": "roof_mg", "seat": 1, "on_turret": True, "weapon": f"ashvehicles:{weapon}",
            "ring": ring, "trunnion": trunnion, "barrel_length": length,
            "elevation": 45, "depression": 8, "traverse_rate": 4.0, "elevation_rate": 3.0,
            "model": {"bone": bone},
            "ammunition": ["ashvehicles:machine_gun_ball", "ashvehicles:machine_gun_ap"],
        }
        text = text.replace("{", '{\n  "turrets": [\n    ' + json.dumps(station) + "\n  ],", 1)
    json.loads(text)
    path.write_text(text, encoding="utf-8", newline="")
    print(name)
