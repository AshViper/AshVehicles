"""List cubes whose centre lies in the cockpit room, relative to the seat's eye, in blocks (x right, y up, z forward)."""
import sys, os, json, math, collections
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from cur_views import load
from classify import corners, glassy, interior, seats_model


def eyes_model(d):
    s = d['model']['scale']
    out = []
    seats = d['airframe']['seats']
    for i, x in enumerate(seats):
        e = x.get('eye') if isinstance(x, dict) else None
        if e is None:
            e = d['camera']['cockpit']
        out.append(np.array([-e[0] * 16 / s, e[1] * 16 / s, -e[2] * 16 / s]))
    return out


def blocks(v, s):
    return np.array([-v[0], v[1], -v[2]]) * s / 16 * np.array([-1, 1, 1]) * np.array([1, 1, 1])


if __name__ == '__main__':
    n = sys.argv[1]
    m, d = load(n)
    s = d['model']['scale']; U = 16 / s
    A = np.asarray(m.texture())
    E = eyes_model(d)
    inner = {e['uuid'] for e in interior(m, d)}
    th, tw = A.shape[:2]
    for i, e in enumerate(m.elements):
        P = corners(m, e); c = P.mean(0); lo, hi = P.min(0), P.max(0)
        for k, ey in enumerate(E):
            r = (c - ey) / U * np.array([1, 1, -1])   # x right(+x model), y up, z forward
            if abs(r[0]) < 0.6 and -1.9 < r[1] < 0.5 and -2.2 < r[2] < 1.2:
                cols = collections.Counter()
                for f, fd in e['faces'].items():
                    u1, v1, u2, v2 = fd['uv']; x0, x1 = sorted((u1, u2)); y0, y1 = sorted((v1, v2))
                    kx, ky = tw / m.res[0], th / m.res[1]
                    rr = A[int(y0 * ky):int(math.ceil(y1 * ky)), int(x0 * kx):int(math.ceil(x1 * kx))]
                    for px in rr[rr[..., 3] > 0][:, :3][::7]:
                        cols['%02X%02X%02X' % tuple(px)] += 1
                sz = (hi - lo) / U
                g = '/'.join(x.get('name', '?') for x in m.chain(e)[-2:])
                print(f"{i:4d} s{k} {'DEL' if e['uuid'] in inner else '   '} {'G' if glassy(m, e, A) else ' '} {g[:22]:22s} c=({r[0]:+.2f},{r[1]:+.2f},{r[2]:+.2f}) size=({sz[0]:.2f},{sz[1]:.2f},{sz[2]:.2f}) {' '.join(c for c, _ in cols.most_common(3))}")
                break
