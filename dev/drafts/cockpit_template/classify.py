"""Mark the cubes that look like the old cockpit interior: whole box inside a room around each seat, no glass.

    python classify.py id ...   -> cls_<id>.png (red = interior to remove, grey = kept) and a printed list
"""
import sys, os, re, json, math, collections
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, 'F:/Java/AshVehicles/drafts/paint_lib')
import numpy as np
from PIL import Image, ImageDraw
import bb
from cur_views import load

OUT = os.path.dirname(os.path.abspath(__file__))
# room around a seat point, in blocks: half width, below, above, behind, ahead
ROOM = dict(w=0.46, below=0.5, above=1.05, behind=0.75, ahead=1.75)
SKIP = re.compile(r'gear|wheel|tyre|tire|hatch|strut', re.I)
ROOM_OVERRIDE = {}


def corners(m, e):
    (x1, y1, z1), (x2, y2, z2) = e['from'], e['to']
    c = np.array([[x, y, z] for x in (x1, x2) for y in (y1, y2) for z in (z1, z2)], float)
    return m.to_world(e, c)


def glassy(m, e, A):
    th, tw = A.shape[:2]
    for f, fd in e['faces'].items():
        u1, v1, u2, v2 = fd['uv']
        x0, x1 = sorted((u1, u2)); y0, y1 = sorted((v1, v2))
        kx, ky = tw / m.res[0], th / m.res[1]
        r = A[int(y0 * ky):int(math.ceil(y1 * ky)), int(x0 * kx):int(math.ceil(x1 * kx))]
        if r.size and (r[..., 3] == 0).mean() > 0.5:
            return True
    return False


def seats_model(d):
    s = d['model']['scale']
    out = []
    for x in d['airframe']['seats']:
        p = x['pos'] if isinstance(x, dict) else x
        out.append(np.array([-p[0] * 16 / s, p[1] * 16 / s, -p[2] * 16 / s]))
    return out


def interior(m, d, room=None):
    room = dict(ROOM, **(room or {}))
    s = d['model']['scale']; U = 16 / s
    A = np.asarray(m.texture())
    S = seats_model(d)
    out = []
    for e in m.elements:
        if any(SKIP.search(g.get('name') or '') for g in m.chain(e)) and not any(re.search('cock|cokpit', g.get('name') or '', re.I) for g in m.chain(e)):
            continue
        P = corners(m, e)
        lo, hi = P.min(0), P.max(0)
        for p in S:
            if (lo[0] >= p[0] - room['w'] * U and hi[0] <= p[0] + room['w'] * U and
                    lo[1] >= p[1] - room['below'] * U and hi[1] <= p[1] + room['above'] * U and
                    lo[2] >= p[2] - room['ahead'] * U and hi[2] <= p[2] + room['behind'] * U):
                if not glassy(m, e, A):
                    out.append(e)
                break
    return out


if __name__ == '__main__':
    for n in sys.argv[1:]:
        m, d = load(n)
        s = d['model']['scale']; U = 16 / s
        S = seats_model(d)
        from oldint import old_interior
        inner = old_interior(n, m, d)
        ids = {e['uuid'] for e in inner}
        near = []
        for e in m.elements:
            c = corners(m, e).mean(0)
            if any(abs(c[0] - p[0]) < 1.0 * U and -0.9 * U < c[1] - p[1] < 2.2 * U and -2.4 * U < c[2] - p[2] < 1.4 * U for p in S):
                near.append(e)
        centre = (S[0] + S[-1]) / 2 + np.array([0, 0.4 * U, -0.3 * U])
        k = 110 / U
        tex = m.texture()
        m.elements = [e for e in near if e['uuid'] in ids]
        imgs = [bb.render(m, tex, y, p, scale=k, size=(560, 420), step=0.3 / k, centre=centre) for y, p in ((0, -30), (90, 0))]
        top = max(p[1] for p in S) + 0.85 * U
        m.elements = [e for e in near if e['uuid'] not in ids and corners(m, e).max(0)[1] < top]
        imgs += [bb.render(m, tex, y, p, scale=k, size=(560, 420), step=0.3 / k, centre=centre) for y, p in ((0, -90), (0, -30))]
        sheet = Image.new('RGB', (1120, 840), (20, 20, 20))
        for i, im in enumerate(imgs):
            sheet.paste(im, ((i % 2) * 560, (i // 2) * 420))
        ImageDraw.Draw(sheet).text((6, 6), f'{n}: {len(inner)} interior cubes (red); top: removed, bottom: what stays below the sill', fill=(255, 255, 0))
        sheet.save(os.path.join(OUT, 'cls_' + n + '.png'))
        g = collections.Counter('/'.join(x.get('name', '?') for x in m.chain(e)[-2:]) for e in inner)
        print(n, len(inner), dict(g))
