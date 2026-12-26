"""Put the F-22's template cockpit (dev/drafts/cockpit_template/transplant.py) into the CH-53G, one per pilot.

    python cockpit_ch53.py painted.bbmodel out.bbmodel

The CH-53G's own seats, pedestal and panel were taken out by build_ch53.py. The pilots sit side by side (the
aircraft commander on the right, seat 0; the co-pilot on the left). Each copy stands to its pilot's eye as the
F-22's stands to the F-22's eye, at real size (the template's model units times 0.67 / 0.94). Two things the
fighters did not need:
  * the panel block reaches 1.54 ahead of the eye and the helicopter's nose is shorter there: it is cut short
    (transplant.cut_forward) 3 units inside the nose skin;
  * the template stands on a fighter's floor, 0.95 under the eye. The eye here is high (over the glare shield
    and the nose), so the tub's lowest cubes are stretched down to the cabin floor instead of hanging 0.35 over it.
Colours are the A-10's black and olive ('us_old'), the screens navy (the game's MFDs are drawn over them).
"""
import sys, os, json, math, copy, uuid, collections, io, base64
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, '..', 'cockpit_template'))
sys.path.insert(0, os.path.join(HERE, '..', 'paint_lib'))
import numpy as np
from PIL import Image
import bb
import transplant as T

SCALE = 0.94
EYES = [np.array([9.5, 41.0, -75.0]), np.array([-9.5, 41.0, -75.0])]   # seat 0 right, seat 1 left (model units)
NOSE_LIMIT = -94.0      # nothing of the template ahead of this (model z)
FLOOR = 18.7            # the cockpit floor's top


def main(src, dst):
    pal = T.PALETTES['us_old']
    TP = T.template()
    src_tex = TP['tex']
    d = json.load(open(src, encoding='utf-8'))
    m = bb.Model(src)
    tex = np.array(m.texture())
    th, tw = tex.shape[:2]
    resw, resh = m.res
    kx, ky = tw / resw, th / resh
    taken = tex[..., 3] > 0
    for e in m.elements:
        for fd in e['faces'].values():
            u1, v1, u2, v2 = fd['uv']; x0, x1 = sorted((u1, u2)); y0, y1 = sorted((v1, v2))
            taken[int(y0 * ky):int(math.ceil(y1 * ky)), int(x0 * kx):int(math.ceil(x1 * kx))] = True

    copies = []
    for eye in EYES:
        els, groups = T.place(TP, eye, SCALE)
        for i in T.PANEL:
            T.cut_forward(els[i], NOSE_LIMIT)
        for e in els:
            if T.cube_corners(e)[:, 2].min() < NOSE_LIMIT:
                T.cut_forward(e, NOSE_LIMIT)
        low = min(T.cube_corners(e)[:, 1].min() for e in els)
        for e in els:
            if any(e.get('rotation', [0, 0, 0])):
                continue
            if e['from'][1] - low < 0.06 * 16 / SCALE and e['from'][1] > FLOOR:
                h = e['to'][1] - e['from'][1]
                e['_k'][1] *= (e['to'][1] - FLOOR) / h
                e['from'][1] = FLOOR
        copies.append((els, groups))

    find = T.free_finder(taken)
    faces = [(e, f, fd) for els, _ in copies for e in els for f, fd in e['faces'].items()]

    def src_rect(fd):
        u1, v1, u2, v2 = fd['uv']
        x0, x1 = sorted((u1, u2)); y0, y1 = sorted((v1, v2))
        return int(x0), int(y0), int(math.ceil(x1)), int(math.ceil(y1))
    order = sorted(range(len(faces)), key=lambda i: -(src_rect(faces[i][2])[3] - src_rect(faces[i][2])[1]))
    items = []
    for i in order:
        e, f, fd = faces[i]
        X0, Y0, X1, Y1 = src_rect(fd)
        crop = src_tex[Y0:Y1, X0:X1].copy()
        if crop.size == 0:
            continue
        a, b = T.FACE_AXES[f]
        w = max(1, int(round((X1 - X0) * e['_k'][a])))
        h = max(1, int(round((Y1 - Y0) * e['_k'][b])))
        if (w, h) != (crop.shape[1], crop.shape[0]):
            crop = np.asarray(Image.fromarray(crop).resize((w, h), Image.NEAREST))
        items.append((fd, T.recolour(crop, pal)))
    ROW = 96
    rows, row, rx = [], [], 0
    for fd, crop in items:
        h, w = crop.shape[:2]
        if row and rx + w > ROW:
            rows.append(row); row, rx = [], 0
        row.append((fd, crop, rx)); rx += w + 1
    if row:
        rows.append(row)
    for row in rows:
        rw = row[-1][2] + row[-1][1].shape[1]
        rh = max(c.shape[0] for _, c, _ in row)
        pos = find(rw, rh)
        if pos is None:
            raise SystemExit('sheet full')
        x0, y0 = pos
        taken[y0 - 1:y0 + rh + 1, x0 - 1:x0 + rw + 1] = True
        find = T.free_finder(taken)
        for fd, crop, ox in row:
            h, w = crop.shape[:2]
            x = x0 + ox
            tex[y0:y0 + h, x:x + w] = crop
            u1, v1, u2, v2 = fd['uv']
            nu = [x / kx, (x + w) / kx] if u1 <= u2 else [(x + w) / kx, x / kx]
            nv = [y0 / ky, (y0 + h) / ky] if v1 <= v2 else [(y0 + h) / ky, y0 / ky]
            fd['uv'] = [nu[0], nv[0], nu[1], nv[1]]

    for k, (els, groups) in enumerate(copies):
        suffix = '' if k == 0 else str(k + 1)
        for e in els:
            e.pop('_src'); e.pop('_k')
            e['uuid'] = str(uuid.uuid4())
            e['box_uv'] = False; e['autouv'] = 0; e.pop('uv_offset', None)
            for fd in e['faces'].values():
                fd['texture'] = 0
            for key in ('from', 'to', 'origin'):
                e[key] = [round(v, 5) for v in e[key]]
            d['elements'].append(e)
        kids = {name: [els[i]['uuid'] for i in g['kids']] for name, g in groups.items()}
        sub = [T.new_group(d, name + suffix, [round(v, 5) for v in groups[name]['origin']], groups[name]['rotation'], kids[name])
               for name in ('stick', 'throttle')]
        top = T.new_group(d, 'cockpit' + suffix, [round(v, 5) for v in groups['cockpit']['origin']],
                          groups['cockpit']['rotation'], kids['cockpit'] + sub)
        d['outliner'][0]['children'].append(top)
    buf = io.BytesIO(); Image.fromarray(tex).save(buf, 'PNG')
    d['textures'][0]['source'] = 'data:image/png;base64,' + base64.b64encode(buf.getvalue()).decode()
    json.dump(d, open(dst, 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    print('added', sum(len(c[0]) for c in copies), 'cubes ->', dst)


if __name__ == '__main__':
    main(*sys.argv[1:3])
