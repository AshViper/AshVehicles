"""The F-22 template cockpit in the three WWII props (Yak-9U, P-51D, Ju-87D), the way transplant.py put it in
the twelve jets: the old interior (the shared seat group 'bone5') goes, one copy of the F-22's `cockpit`
(with `stick`, `throttle`) is placed at the pilot's eye at real size, the F-22's texels are copied into free
rectangles of the sheet and recoloured to a wartime interior, and every screen cube becomes round gauges.

Differences from transplant.py:
  * the eye is the working tree's (dev/tool/seats moved these seats after HEAD), front seat only: the Ju-87's
    rear gunner faces aft and gets no panel;
  * where the fuselage is narrower than the template (the Yak), the copy is squeezed across (x only) so its
    walls stay inside the skin, by `squeeze`;
  * the tub colour the WWII painter put on the shell's inner faces is matched to the new walls.

    python cockpit_ww2.py <id> <in.bbmodel> <out.bbmodel>
"""
import sys, os, json, math, copy, collections, io, base64
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, 'F:/Java/AshVehicles/drafts/cockpit_template')
sys.path.insert(0, 'F:/Java/AshVehicles/drafts/paint_lib')
import numpy as np
from PIL import Image
import bb
import transplant as tp

DEF = 'F:/Java/AshVehicles/src/main/resources/data/ashvehicles/ashvehicles/aircraft'

# F-22 template colours -> wartime interiors. 404040 walls and panel, 595959 its light line, 262626/272727/222222
# its dark rim, 545454/494949 the buttons, 9A8972/80715E/BAA385 the seat, 101010 the screens' surround.
SOVIET_WW2 = {'404040': '5F676C', '595959': '7C858A', '262626': '3A4044', '272727': '3A4044', '222222': '3A4044',
              '545454': '2C3033', '494949': '2C3033', '9A8972': '6A6F63', '80715E': '52574C', 'BAA385': '858B7E'}
US_WW2 = {'404040': '4A5236', '595959': '626B4A', '262626': '2C311F', '272727': '2C311F', '222222': '2C311F',
          '545454': '1E1F1C', '494949': '1E1F1C', '9A8972': '5C5C3B', '80715E': '45452C', 'BAA385': '75754E'}
RLM66 = {'404040': '3E4246', '595959': '575C61', '262626': '232628', '272727': '232628', '222222': '232628',
         '545454': '1E2022', '494949': '1E2022', '9A8972': '6B5B45', '80715E': '54473A', 'BAA385': '857258'}

AIRCRAFT = {
    'yak_9': dict(pal=SOVIET_WW2, tub='5F676C', sill='7C858A'),
    'p_51': dict(pal=US_WW2, tub='4A5236', sill='626B4A'),
    'ju_87d': dict(pal=RLM66, tub='3E4246', sill='575C61'),
}
OLD_TUB = {'yak_9': ('727B80', '8C959A'), 'p_51': ('555D3A', '6B7349'), 'ju_87d': ('43474A', '5A5F63')}
WALL_GAP = 0.6          # model units kept between the template's sides and the fuselage skin
BAND = (-22, -4)        # rows (model units from the eye) where the cockpit body must fit: floor to sill
PANEL_MOVE = {}   # model units back (+z) and down for the panel assembly, by aircraft
# cubes of the old interior outside 'bone5', by index in the painted model: the Ju-87's instrument panel is a
# 16x3x8 MBody slab tilted 27 degrees just ahead of the eye, which would hide the template's panel
OLD_PANEL = {'ju_87d': (31,)}


def H(s):
    return np.array([int(s[i:i + 2], 16) for i in (0, 2, 4)])


def skin_profile(m, eye, glass_group, lo=-26, hi=6):
    """Inner half-width of the fuselage at each height round the eye (1-unit bins from eye+lo to eye+hi):
    the smallest |x| of the side skin near the eye's station. The sides curve in toward the sill, so the
    room is narrower up there than at the consoles."""
    W = np.full(hi - lo, 1e9)
    for e in m.elements:
        names = [g.get('name') for g in m.chain(e)]
        if glass_group in names or 'bone5' in names or 'propeller' in names:
            continue
        for f in ('east', 'west'):
            t, s = np.meshgrid(np.linspace(0, 1, 24), np.linspace(0, 1, 24))
            P = m.to_world(e, bb.face_point(e, f, t.ravel(), s.ravel()))
            n = m.to_world_dir(e, np.array(bb.NORMALS[f], float))
            if abs(n[0]) < 0.6:
                continue
            k = np.floor(P[:, 1] - eye[1]).astype(int) - lo
            near = (np.abs(P[:, 2] - eye[2]) < 24) & (k >= 0) & (k < hi - lo) & (np.abs(P[:, 0]) > 1)
            for kk, x in zip(k[near], np.abs(P[near, 0])):
                W[kk] = min(W[kk], x)
    return W, lo


def squeeze_for(els, eye, prof):
    """The x scale that keeps every template corner inside the profile, and the cube that sets it."""
    W, lo = prof
    best, who = 1.0, None
    for i, e in enumerate(els):
        for c in tp.cube_corners(e):
            k = int(math.floor(c[1] - eye[1])) - lo
            if 0 <= k < len(W) and W[k] < 1e8 and abs(c[0] - eye[0]) > 0.5:
                r = (W[k] - WALL_GAP) / abs(c[0] - eye[0])
                if r < best:
                    best, who = r, (i, round(c[1] - eye[1], 1), round(abs(c[0]), 1), round(W[k], 1))
    return best, who


def run(n, src, dst):
    cfg = AIRCRAFT[n]
    T = tp.template()
    src_tex = T['tex']
    d = json.load(open(src, encoding='utf-8'))
    dd = json.load(open(os.path.join(DEF, n + '.json'), encoding='utf-8'))
    s = dd['model']['scale']
    m = bb.Model(src)
    tex = np.array(m.texture())
    th, tw = tex.shape[:2]
    kx, ky = tw / m.res[0], th / m.res[1]

    # 1. the old interior: the shared seat group
    gone = {e['uuid'] for e in m.elements if any(g.get('name') == 'bone5' for g in m.chain(e))}
    gone |= {m.elements[i]['uuid'] for i in OLD_PANEL.get(n, ())}
    taken = np.zeros((th, tw), bool)
    old_px = np.zeros((th, tw), bool)
    for e in m.elements:
        for fd in e['faces'].values():
            u1, v1, u2, v2 = fd['uv']; x0, x1 = sorted((u1, u2)); y0, y1 = sorted((v1, v2))
            X0, Y0, X1, Y1 = int(x0 * kx), int(y0 * ky), int(math.ceil(x1 * kx)), int(math.ceil(y1 * ky))
            (old_px if e['uuid'] in gone else taken)[Y0:Y1, X0:X1] = True
    tex[old_px & ~taken] = 0
    d['elements'] = [e for e in d['elements'] if e['uuid'] not in gone]
    d['outliner'] = tp.outliner_remove(d['outliner'], gone)
    tp.prune_groups(d, {'bone5'})
    taken |= tex[..., 3] > 0

    # 2. the template at the pilot's eye (the working tree's)
    eye = tp.eyes_of(dd)[0]
    els, groups = tp.place(T, eye, s)
    glass = {'yak_9': 'bone4', 'p_51': 'cokpit', 'ju_87d': 'canopy'}[n]
    prof = skin_profile(m, eye, glass)
    print(n, 'profile (eye-26..+6):', ' '.join('%.0f' % w if w < 1e8 else '-' for w in prof[0]))
    # one squeeze for the body of the cockpit (floor to sill), then each part still out is pulled in alone
    W, lo = prof
    band = W.copy(); rows = np.arange(len(W)) + lo
    band[(rows < BAND[0]) | (rows > BAND[1])] = 1e9
    kxs, who = squeeze_for(els, eye, (band, lo))
    print(n, 'squeeze %.2f, set by (cube, dy, |x|, room) %s' % (kxs, who))
    def scale_x(e, k):
        for key in ('from', 'to', 'origin'):
            e[key][0] = eye[0] + (e[key][0] - eye[0]) * k
        e['_k'][0] *= k
    for e in els:
        scale_x(e, kxs)
    for g in groups.values():
        g['origin'][0] = eye[0] + (g['origin'][0] - eye[0]) * kxs
    pulled = []
    for i, e in enumerate(els):
        k, _ = squeeze_for([e], eye, (np.where((rows >= BAND[0]) & (rows <= BAND[1] + 4), W, 1e9), lo))
        if k < 1.0:
            scale_x(e, max(k, 0.3))
            pulled.append((i, round(k, 2)))
    print(n, 'pulled in alone:', pulled)
    # a panel the airframe hides can come back and down: the assembly is everything 16.5+ units ahead of the eye
    back, down = PANEL_MOVE.get(n, (0, 0))
    if back or down:
        moved = 0
        for e in els:
            if (tp.cube_corners(e)[:, 2] - eye[2]).max() < -16.5:
                for key in ('from', 'to', 'origin'):
                    e[key][2] += back
                    e[key][1] -= down
                moved += 1
        print(n, 'panel assembly moved back %g, down %g: %d cubes' % (back, down, moved))

    # 3. faces: the F-22's texels, recoloured; screens become round gauges
    faces = [(e, f, fd) for e in els for f, fd in e['faces'].items()]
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
        a, b = tp.FACE_AXES[f]
        w = max(1, int(round((X1 - X0) * e['_k'][a])))
        h = max(1, int(round((Y1 - Y0) * e['_k'][b])))
        if (w, h) != (crop.shape[1], crop.shape[0]):
            crop = np.asarray(Image.fromarray(crop).resize((w, h), Image.NEAREST))
        if tp.is_screen(crop) and w >= 3 and h >= 3:
            crop = tp.gauge(w, h)
        else:
            crop = tp.recolour(crop, cfg['pal'])
        items.append((fd, crop))
    ROW = 96
    rows, row, rx = [], [], 0
    for fd, crop in items:
        h, w = crop.shape[:2]
        if row and rx + w > ROW:
            rows.append(row); row, rx = [], 0
        row.append((fd, crop, rx)); rx += w + 1
    if row:
        rows.append(row)
    find = tp.free_finder(taken)
    for row in rows:
        rw = row[-1][2] + row[-1][1].shape[1]
        rh = max(c.shape[0] for _, c, _ in row)
        pos = find(rw, rh)
        if pos is None:
            raise SystemExit(n + ': sheet full')
        x0, y0 = pos
        taken[y0 - 1:y0 + rh + 1, x0 - 1:x0 + rw + 1] = True
        find = tp.free_finder(taken)
        for fd, crop, ox in row:
            h, w = crop.shape[:2]
            x, y = x0 + ox, y0
            tex[y:y + h, x:x + w] = crop
            u1, v1, u2, v2 = fd['uv']
            nu = [x / kx, (x + w) / kx] if u1 <= u2 else [(x + w) / kx, x / kx]
            nv = [y / ky, (y + h) / ky] if v1 <= v2 else [(y + h) / ky, y / ky]
            fd['uv'] = [nu[0], nv[0], nu[1], nv[1]]

    # 4. the shell's inner faces take the new walls' colour
    for old, new in zip(OLD_TUB[n], (cfg['tub'], cfg['sill'])):
        o, t = H(old), H(new)
        sel = (tex[..., 0] == o[0]) & (tex[..., 1] == o[1]) & (tex[..., 2] == o[2]) & (tex[..., 3] > 0)
        tex[sel, :3] = t
        # the painter's bevel shades of the old tub (x1.15 on the first row)
        o2 = np.clip(np.round(o * 1.15), 0, 255)
        sel = (tex[..., 0] == o2[0]) & (tex[..., 1] == o2[1]) & (tex[..., 2] == o2[2]) & (tex[..., 3] > 0)
        tex[sel, :3] = np.clip(np.round(t * 1.15), 0, 255)

    # 5. write
    tex_id = collections.Counter(fd.get('texture') for e in d['elements'] for fd in e['faces'].values()).most_common(1)[0][0]
    import uuid
    for e in els:
        e.pop('_src'); e.pop('_k')
        e['uuid'] = str(uuid.uuid4()); e['box_uv'] = False; e['autouv'] = 0; e.pop('uv_offset', None)
        for fd in e['faces'].values():
            fd['texture'] = tex_id
        for key in ('from', 'to', 'origin'):
            e[key] = [round(v, 5) for v in e[key]]
        d['elements'].append(e)
    kids = {name: [els[i]['uuid'] for i in g['kids']] for name, g in groups.items()}
    sub = [tp.new_group(d, name, [round(v, 5) for v in groups[name]['origin']], groups[name]['rotation'], kids[name])
           for name in ('stick', 'throttle')]
    d['outliner'].append(tp.new_group(d, 'cockpit', [round(v, 5) for v in groups['cockpit']['origin']],
                                      groups['cockpit']['rotation'], kids['cockpit'] + sub))
    buf = io.BytesIO(); Image.fromarray(tex).save(buf, 'PNG')
    d['textures'][0]['source'] = 'data:image/png;base64,' + base64.b64encode(buf.getvalue()).decode()
    json.dump(d, open(dst, 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    print(n, 'removed', len(gone), 'added', len(els))


if __name__ == '__main__':
    run(*sys.argv[1:4])
