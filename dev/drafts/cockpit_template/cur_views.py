"""Render the current cockpit area of each model (box UV converted to face UV for the renderer)."""
import sys, os, json, math, copy
sys.path.insert(0, 'F:/Java/AshVehicles/drafts/paint_lib')
import numpy as np
from PIL import Image, ImageDraw
import bb

ENT = 'F:/Java/AshVehicles/src/main/resources/assets/ashvehicles/bbmodel/entity'
DEF = 'F:/Java/AshVehicles/src/main/resources/data/ashvehicles/ashvehicles/aircraft'
OUT = os.path.dirname(os.path.abspath(__file__))


def box_faces(e):
    w, h, d = [math.floor(round(e['to'][i] - e['from'][i], 4)) for i in range(3)]
    u, v = e.get('uv_offset', [0, 0])
    F = {
        'east': ([0, d], [d, h]), 'west': ([d + w, d], [d, h]),
        'up': ([d + w, d], [-w, -d]), 'down': ([d + 2 * w, 0], [-w, d]),
        'south': ([2 * d + w, d], [w, h]), 'north': ([d, d], [w, h]),
    }
    if e.get('mirror_uv'):
        F['east'], F['west'] = (F['west'][0], F['east'][1]), (F['east'][0], F['west'][1])
        F = {k: ([f[0] + s[0], f[1]], [-s[0], s[1]]) for k, (f, s) in F.items()}
    for k, (f, s) in F.items():
        if k in e['faces']:
            e['faces'][k]['uv'] = [u + f[0], v + f[1], u + f[0] + s[0], v + f[1] + s[1]]


def load(n):
    m = bb.Model(os.path.join(ENT, n + '.bbmodel'))
    for e in m.elements:
        if e.get('box_uv'):
            box_faces(e)
    d = json.load(open(os.path.join(DEF, n + '.json'), encoding='utf-8'))
    return m, d


if __name__ == '__main__':
    for n in sys.argv[1:]:
        m, d = load(n)
        s = d['model']['scale']
        eye = d['camera']['cockpit']
        E = np.array([0, eye[1] * 16 / s, -eye[2] * 16 / s])
        tex = m.texture()
        keep = []
        for e in m.elements:
            c = m.to_world(e, np.array([[(e['from'][k] + e['to'][k]) / 2 for k in range(3)]]))[0]
            if abs(c[0]) < 40 / s and abs(c[2] - E[2]) < 60 / s and c[1] > E[1] - 40 / s:
                keep.append(e)
        allm = m.elements
        m.elements = keep
        k = 7 * s
        views = [(0, -90), (0, -35), (200, -35), (90, 0)]
        imgs = [bb.render(m, tex, y, p, scale=k, size=(560, 460), step=0.12 / s * 0.8, centre=E) for y, p in views]
        # mark eye in top view
        dr = ImageDraw.Draw(imgs[0]); dr.ellipse([280 - 4, 230 - 4, 280 + 4, 230 + 4], outline=(255, 60, 60))
        sheet = Image.new('RGB', (1120, 920))
        for i, im in enumerate(imgs):
            sheet.paste(im, ((i % 2) * 560, (i // 2) * 460))
        ImageDraw.Draw(sheet).text((6, 6), n, fill=(255, 255, 0))
        sheet.save(os.path.join(OUT, 'cur_' + n + '.png'))
        print(n, 'kept', len(keep), 'eye(model)', E.round(1))
