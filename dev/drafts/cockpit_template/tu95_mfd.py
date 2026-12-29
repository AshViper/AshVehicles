"""Tu-95: the pilots' screens as dev/tool/mfd/place.py lays them, the four crew behind the bulkhead on
the screen cubes dev/tool/cockpit drew for them (place.py misses those: the navigators' upper screens
are above the eye and there is one per station, and laid on the hitbox they sank 0.05 into the
board, three screens on one 0.46 cube).

    python fix_tu95.py OUTDIR   /   python fix_tu95.py --apply
"""
import sys, os, json
sys.path.insert(0, 'F:/Java/AshVehicles/tool/mfd')
import numpy as np
import frame as F
import place as P

aid = 'tu_95'
path = os.path.join(P.ROOT, aid + '.json')
text = P.without(P.source(aid), 'displays')
d = json.loads(text)
displays, gc, notes = P.build(aid, d)
cubes = F.model_cubes(aid, d)
eyes = [F.eye_of(d, i) for i in range(len(F.seats_of(d)))]

# the pilots' (eye z 17.345) from build; the rest go
keep = [s for s in displays if s['eye'][2] > 17]
for s in keep:
    owners = [i for i, e in enumerate(eyes) if np.allclose(e, s['eye'])]
    s['seat'] = owners[0]

# the screen cubes behind the bulkhead: (seat, [(page) top to bottom])
PAGES = {2: ['nav', 'map'], 3: ['radar', 'sms'], 4: ['eng'], 5: ['iff']}
extra = []
for seat, pages in PAGES.items():
    eye = eyes[seat]
    mine = []
    for c in cubes:
        if c.name != 'screen':
            continue
        size = 2 * c.half
        thin = int(np.argmin(size))
        n = c.axes[thin].copy()
        to_eye = eye - c.mid
        if n @ to_eye < 0:
            n = -n
        dist = float(np.linalg.norm(to_eye))
        if dist > 1.0 or c.mid[2] < eye[2] or abs(c.mid[0] - eye[0]) > 0.2:
            continue
        others = [k for k in range(3) if k != thin]
        across = others[0] if abs(c.axes[others[0]][0]) >= abs(c.axes[others[1]][0]) else others[1]
        up = others[1] if across == others[0] else others[0]
        tilt, yaw = P.angles(n)
        mine.append(dict(pos=c.mid + n * size[thin] / 2, width=float(size[across]), height=float(size[up]),
                         tilt=tilt, yaw=yaw))
    mine.sort(key=lambda s: -s['pos'][1])
    assert len(mine) == len(pages), (seat, len(mine))
    for s, page in zip(mine, pages):
        s['page'] = page
        s['seat'] = seat
        s['buttons'] = P.soft_keys(s)
        extra.append(s)

new = P.splice(text, keep + extra, gc)
after = json.loads(new)
assert P.without_screens(after) == P.without_screens(json.load(open(path, encoding='utf-8')))
for s in keep + extra:
    print(s['seat'], s['page'], np.round(s['pos'], 3).tolist(), round(s['width'], 3), round(s['height'], 3),
          round(s['tilt'], 1), len(s['buttons']))
if sys.argv[1] == '--apply':
    P.write_beside(path, new)
else:
    os.makedirs(sys.argv[1], exist_ok=True)
    open(os.path.join(sys.argv[1], aid + '.json'), 'w', encoding='utf-8', newline='\n').write(new)
