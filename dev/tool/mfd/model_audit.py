"""Every MFD against the model's own cubes (what the player sees), not the hitbox.

    python dev/tool/mfd/model_audit.py [id ...]          (MFILE=DIR: read DIR/<id>.json first)

audit.py measures against the hitbox, which leaves out the small cubes a screen and its bezel are
made of, so it flags every screen laid on the model's screen cubes (16 machines on 2026-11-05)
and misses one buried in the model. This one casts the same lines at the bbmodel's cubes:

  on     share of a 5x5 grid whose eye line meets a model cube within 0.04 of the screen plane
  front  share of the grid where a cube is hit more than 0.04 short of the screen (hidden)
  past   share where nothing is within 0.04 (hanging in the air, or over an edge)
  sunk   corners (lifted 0.02 as drawn) inside a cube
  ang    angle between the screen normal and the face hit at the middle (a 0-thick plane can read near 180)

Flags on < 75%, front > 8%, a sunk corner, ang > 12 or a screen turned past 70 degrees from the eye.
A yoke or stick in front (B-52, Tu-95, F-14 and RAH-66 rear seats) reads as front and is the model's.
"""
import sys, os, json, glob, math
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
import frame as F
import place as P
import audit as A


def grid(boxes, eye, s, k=5):
    r, u, n = P.axes(s['tilt'], s['yaw'])
    on = front = past = 0
    for a in np.linspace(-0.85, 0.85, k):
        for b in np.linspace(-0.85, 0.85, k):
            p = s['pos'] + r * a * s['width'] / 2 + u * b * s['height'] / 2
            d = p - eye
            dist = float(np.linalg.norm(d))
            h = P.first(boxes, eye, d / dist, dist + 0.3)
            if h is None or h[0] - dist > 0.04:
                past += 1
            elif h[0] < dist - 0.04:
                front += 1
            else:
                on += 1
    N = k * k
    return on / N, front / N, past / N


def run(aid, d, verbose):
    cubes = F.model_cubes(aid, d)
    rows = []
    for seat, eye, screens, generic in A.seats_screens(d):
        boxes = [c for c in cubes if not c.contains(eye)[0]]
        for raw in screens:
            s = dict(pos=np.array(raw['pos'], float), width=raw.get('width', 0.22), height=raw.get('height', 0.22),
                     tilt=raw.get('tilt', 20.0), yaw=raw.get('yaw', 0.0), page=raw.get('page', 'pfd'))
            on, front, past = grid(boxes, eye, s)
            sunk = P.buried(boxes, P.corners(s))
            r, u, n = P.axes(s['tilt'], s['yaw'])
            dd = s['pos'] - eye
            dist = float(np.linalg.norm(dd))
            h = P.first(boxes, eye, dd / dist, dist + 0.3)
            ang = None if h is None else P.angle(n, h[1])
            gap = None if h is None else h[0] - dist
            facing = float(-(dd / dist) @ n)   # 1 = square to the eye
            bad = on < 0.75 or front > 0.08 or sunk or (ang is not None and ang > 12) or facing < 0.35
            rows.append(dict(seat=seat, page=s['page'], generic=generic, on=on, front=front, past=past,
                             sunk=sunk, ang=ang, gap=gap, facing=facing, dist=dist, bad=bad,
                             pos=raw['pos'], tilt=s['tilt']))
    return rows


if __name__ == '__main__':
    ids = sys.argv[1:] or sorted(os.path.basename(p)[:-5] for p in glob.glob(os.path.join(F.DEFS, '*.json')))
    for aid in ids:
        alt = os.path.join(os.environ.get('MFILE', '-'), aid + '.json')
        d = json.load(open(alt, encoding='utf-8')) if os.path.exists(alt) else F.definition(aid)
        if not F.seats_of(d) or not F.has_model(aid):
            continue
        rows = run(aid, d, True)
        bad = [r for r in rows if r['bad']]
        print(f"{aid:12s} {'ok' if not bad else 'CHECK':5s} screens {len(rows):2d}")
        for r in bad:
            g = 'none' if r['gap'] is None else f"{r['gap']:+.3f}"
            a = '-' if r['ang'] is None else f"{r['ang']:.0f}"
            print(f"    seat {r['seat']} {r['page']:5s}{' GEN' if r['generic'] else ''} on {r['on']:.0%} front {r['front']:.0%} "
                  f"past {r['past']:.0%} sunk {r['sunk']} gap {g} ang {a} facing {r['facing']:.2f} dist {r['dist']:.2f} "
                  f"pos {r['pos']} tilt {r['tilt']}")
