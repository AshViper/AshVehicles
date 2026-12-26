"""Put the bundled template cockpit (the F-22's `cockpit` group) into other aircraft.

    python transplant.py OUTDIR id ...        write OUTDIR/<id>.bbmodel
    python transplant.py --apply id ...       rewrite the bundled models

Run 2026-11-05 on f_100d f_104g f_117 f_15 f_16 f_2 f_4 mig_19s mig_21mf su_27 su_30sm av_8b, from the
models and definitions as HEAD d194a11 had them (oldint.committed: the room and the eyes are read from the
commit, since the seats in the working tree moved that day). Then, in this order:
  * python remfd.py --apply <machines that draw MFDs whose committed screens were on the old panel>
    (dev/tool/mfd/place.py keeps a file's committed screens, so it would leave them where the old panel was)
  * look: persp.py (what the pilot sees), mfdview.py (the game's MFD quads over it),
    jcheck/run.py (bakes the files the way BbModels.bake does, javac only, runs while the game does)
  * NOT dev/tool/seats/place.py: its canopy rays hit the template's headrest and drop the eye 0.9-1.1
    in the F-100D, F-15 and F-4. The template is placed on the design eye, so eye and seat stay.
Companions: oldint.py (which cubes are the old interior), classify.py / cur_views.py / listing.py
(helpers and the before/after views). Needs dev/drafts/paint_lib/bb.py.

For each aircraft:
  1. the old interior goes (oldint.old_interior), and the texels only it used are cleared;
  2. one copy of the template per crew station is placed so that it stands to that station's eye
     as it stands to the F-22's eye, at the same real size (model units scaled by s_f22 / s);
  3. a rear seat's panel is cut short so that it stops in front of the seat ahead of it;
  4. the faces get rectangles in the free part of the sheet, the F-22's own texels copied in and
     recoloured to the aircraft's palette (US modern = the F-22's own, US older = the A-10's,
     Soviet = turquoise); machines that draw no MFD get round gauges on the screen cubes.
"""
import sys, os, json, math, copy, uuid, collections
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, 'F:/Java/AshVehicles/drafts/paint_lib')
import numpy as np
from PIL import Image
import bb
from cur_views import box_faces
from classify import corners
from oldint import old_interior

ROOT = 'F:/Java/AshVehicles'
ENT = ROOT + '/src/main/resources/assets/ashvehicles/bbmodel/entity'
DEF = ROOT + '/src/main/resources/data/ashvehicles/ashvehicles/aircraft'
SRC = 'f_22'

# ---- palettes: F-22 template colour -> aircraft colour ----
def H(s):
    return tuple(int(s[i:i + 2], 16) for i in (0, 2, 4))

US_OLD = {'404040': '282725', '595959': '43423E', '262626': '0F0E0E', '272727': '0F0E0E', '222222': '0F0E0E',
          '9A8972': '4B5342', '80715E': '33382C', 'BAA385': '636F59', '000E1B': '000E1B', '00284E': '00284E'}
SOVIET = {'404040': '3E9AA0', '595959': '6CC3C6', '262626': '1F5E62', '272727': '1F5E62', '222222': '1F5E62',
          '9A8972': '5B6156', '80715E': '4C5148', 'BAA385': '6E756A', '545454': '2E322C', '494949': '2E322C',
          '000E1B': '0E2A12', '00284E': '32D04B'}
PALETTES = {'us': {}, 'us_old': US_OLD, 'soviet': SOVIET}

AIRCRAFT = {
    'f_100d': dict(pal='us_old', gauges=False),
    'f_104g': dict(pal='us_old', gauges=False),
    'f_4': dict(pal='us_old', gauges=False),
    'f_117': dict(pal='us', gauges=False),
    'f_15': dict(pal='us', gauges=False),
    'f_16': dict(pal='us', gauges=False),
    'f_2': dict(pal='us', gauges=False),
    'mig_19s': dict(pal='soviet', gauges=False),
    'mig_21mf': dict(pal='soviet', gauges=False),
    'su_27': dict(pal='soviet', gauges=False),
    'su_30sm': dict(pal='soviet', gauges=False),
    'av_8b': dict(pal='us', gauges=False),
}
GAUGE = [['141618', '5E6266', '141618'], ['5E6266', 'D9D9D2', '5E6266'], ['141618', '5E6266', '141618']]
PANEL = (0, 1, 2)          # template cubes of the panel block, cut short for a rear seat
GAP = 0.06                 # blocks kept between a rear panel and the seat in front


def eyes_of(d):
    """Model-unit eye of each seat that has a cockpit (pilot/crew), in seat order."""
    s = d['model']['scale']
    out = []
    for x in d['airframe']['seats']:
        e = x.get('eye') if isinstance(x, dict) else None
        if e is None:
            e = d['camera']['cockpit']
        out.append(np.array([-e[0] * 16 / s, e[1] * 16 / s, -e[2] * 16 / s]))
    return out


def template():
    m = bb.Model(os.path.join(ENT, SRC + '.bbmodel'))
    d = json.load(open(os.path.join(DEF, SRC + '.json'), encoding='utf-8'))
    tex = np.asarray(m.texture())
    groups = {}
    def walk(nodes, parent):
        for n in nodes:
            if isinstance(n, dict):
                g = m.groups.get(n['uuid'], n)
                if g.get('name') in ('cockpit', 'stick', 'throttle'):
                    groups[g['name']] = (g, parent, [c for c in n.get('children', []) if isinstance(c, str)])
                walk(n.get('children', []), g.get('name'))
    walk(m.d['outliner'], None)
    ids = [u for k in ('cockpit', 'stick', 'throttle') for u in groups[k][2]]
    byid = {e['uuid']: e for e in m.elements}
    els = [byid[u] for u in ids]
    return dict(m=m, d=d, tex=tex, groups=groups, els=els, eye=eyes_of(d)[0], scale=d['model']['scale'])


def rot(r):
    return bb.rot_matrix(r)


def place(T, eye, s):
    """Copies of the template elements and groups moved to this eye at this model scale."""
    f = T['scale'] / s
    E0 = T['eye']
    mv = lambda p: (eye + (np.asarray(p, float) - E0) * f).tolist()
    els = []
    for e in T['els']:
        n = copy.deepcopy(e)
        n['from'], n['to'], n['origin'] = mv(e['from']), mv(e['to']), mv(e['origin'])
        n['_src'] = e
        n['_k'] = [1.0, 1.0, 1.0]
        els.append(n)
    groups = {}
    for k, (g, parent, kids) in T['groups'].items():
        groups[k] = dict(origin=mv(g.get('origin', [0, 0, 0])), rotation=list(g.get('rotation', [0, 0, 0])),
                         parent=parent, kids=[T['els'].index(next(x for x in T['els'] if x['uuid'] == u)) for u in kids])
    return els, groups


def world(e, P):
    o = np.array(e['origin'], float)
    return (np.asarray(P, float) - o) @ rot(e.get('rotation', [0, 0, 0])).T + o


def cube_corners(e):
    (x1, y1, z1), (x2, y2, z2) = e['from'], e['to']
    return world(e, [[x, y, z] for x in (x1, x2) for y in (y1, y2) for z in (z1, z2)])


def cut_forward(e, limit_z):
    """Shorten the cube along its local axis nearest the fuselage axis so that nothing of it lies
    ahead of (model z below) limit_z; the end nearer the eye stays."""
    R = rot(e.get('rotation', [0, 0, 0]))
    a = int(np.argmax(np.abs(R[2, :])))
    if cube_corners(e)[:, 2].min() >= limit_z:
        return
    lo, hi = float(e['from'][a]), float(e['to'][a])
    # which end lies forward: the one whose face centre has the lower model z
    def end_z(v):
        c = [(e['from'][i] + e['to'][i]) / 2 for i in range(3)]
        c[a] = v
        return world(e, [c])[0][2]
    fwd_is_hi = end_z(hi) < end_z(lo)
    L = hi - lo
    keep_lo, keep_hi = 0.0, L
    for _ in range(40):
        mid = (keep_lo + keep_hi) / 2
        t = copy.deepcopy(e)
        if fwd_is_hi:
            t['to'][a] = lo + mid
        else:
            t['from'][a] = hi - mid
        if cube_corners(t)[:, 2].min() >= limit_z:
            keep_lo = mid
        else:
            keep_hi = mid
    k = max(keep_lo, 0.05 * L) / L
    if fwd_is_hi:
        e['to'][a] = lo + L * k
    else:
        e['from'][a] = hi - L * k
    e['_k'][a] *= k


FACE_AXES = {'north': (0, 1), 'south': (0, 1), 'east': (2, 1), 'west': (2, 1), 'up': (0, 2), 'down': (0, 2)}


def free_finder(mask):
    """mask True = taken. find(w, h) -> (x, y) of a free w x h window with a 1 px margin, top-left first by rows."""
    H_, W_ = mask.shape
    def find(w, h):
        ww, hh = w + 2, h + 2
        I = np.zeros((H_ + 1, W_ + 1), np.int32)
        I[1:, 1:] = np.cumsum(np.cumsum(mask, 0), 1)
        S = I[hh:, ww:] - I[:-hh, ww:] - I[hh:, :-ww] + I[:-hh, :-ww]
        ys, xs = np.nonzero(S == 0)
        if len(ys) == 0:
            return None
        i = np.lexsort((xs, ys))[0]
        return int(xs[i]) + 1, int(ys[i]) + 1
    return find


def recolour(px, pal):
    out = px.copy()
    for src, dst in pal.items():
        s = np.array(H(src)); t = np.array(H(dst))
        sel = (px[..., 0] == s[0]) & (px[..., 1] == s[1]) & (px[..., 2] == s[2]) & (px[..., 3] > 0)
        out[sel, :3] = t
    return out


def is_screen(crop):
    op = crop[crop[..., 3] > 0][:, :3]
    if len(op) == 0:
        return False
    dark = (op.max(1) <= 0x1C) | ((op[:, 0] == 0) & (op[:, 2] > op[:, 1]))
    return dark.mean() > 0.6


def gauge(w, h):
    g = np.array([[list(H(c)) + [255] for c in row] for row in GAUGE], np.uint8)
    out = np.zeros((h, w, 4), np.uint8)
    for y in range(h):
        for x in range(w):
            out[y, x] = g[y % 3, x % 3]
    return out


def outliner_remove(nodes, gone):
    keep = []
    for n in nodes:
        if isinstance(n, str):
            if n not in gone:
                keep.append(n)
        else:
            n['children'] = outliner_remove(n.get('children', []), gone)
            keep.append(n)
    return keep


def prune_groups(d, names):
    """Drop now-empty groups of these names (the Su-30SM's old cockpit / cockpit2)."""
    groups = {g['uuid']: g for g in d.get('groups', [])}
    dropped = set()
    def walk(nodes):
        out = []
        for n in nodes:
            if isinstance(n, dict):
                n['children'] = walk(n.get('children', []))
                g = groups.get(n['uuid'], n)
                if g.get('name') in names and not n['children']:
                    dropped.add(n['uuid'])
                    continue
            out.append(n)
        return out
    d['outliner'] = walk(d['outliner'])
    if 'groups' in d:
        d['groups'] = [g for g in d['groups'] if g['uuid'] not in dropped]


def new_group(d, name, origin, rotation, children):
    """A group node in this file's own format (4.x: whole group in the outliner; 5.0: groups list + uuid node)."""
    u = str(uuid.uuid4())
    if 'groups' in d:
        proto = dict(d['groups'][0]) if d['groups'] else {}
        g = {k: v for k, v in proto.items() if k not in ('children',)}
        g.update(name=name, uuid=u, origin=origin, rotation=rotation)
        d['groups'].append(g)
        return {'uuid': u, 'isOpen': False, 'children': children}
    return {'name': name, 'uuid': u, 'export': True, 'isOpen': False, 'origin': origin, 'rotation': rotation,
            'children': children}


def run(n, out_path):
    cfg = AIRCRAFT[n]
    pal = PALETTES[cfg['pal']]
    T = template()
    src_tex = T['tex']
    path = os.path.join(ENT, n + '.bbmodel')
    d = json.load(open(path, encoding='utf-8'))
    from oldint import committed
    dd = committed(n)          # the eyes as committed; another session is moving seats in the working tree
    s = dd['model']['scale']
    m = bb.Model(path)
    for e in m.elements:
        if e.get('box_uv'):
            box_faces(e)            # only for reading the sheet; the file keeps its box UV
    tex = np.array(m.texture())
    th, tw = tex.shape[:2]
    resw, resh = m.res
    kx, ky = tw / resw, th / resh

    # 1. the old interior
    gone = {e['uuid'] for e in old_interior(n, m, dd)}
    taken = np.zeros((th, tw), bool)
    old_px = np.zeros((th, tw), bool)
    for e in m.elements:
        for fd in e['faces'].values():
            u1, v1, u2, v2 = fd['uv']; x0, x1 = sorted((u1, u2)); y0, y1 = sorted((v1, v2))
            X0, Y0, X1, Y1 = int(x0 * kx), int(y0 * ky), int(math.ceil(x1 * kx)), int(math.ceil(y1 * ky))
            if e['uuid'] in gone:
                old_px[Y0:Y1, X0:X1] = True
            else:
                taken[Y0:Y1, X0:X1] = True
    clear = old_px & ~taken
    tex[clear] = 0
    d['elements'] = [e for e in d['elements'] if e['uuid'] not in gone]
    d['outliner'] = outliner_remove(d['outliner'], gone)
    prune_groups(d, {'cockpit', 'cockpit2', 'Cockpit', 'cokpit', 'stick', 'throttle'})
    taken |= tex[..., 3] > 0

    # 2. the template at each eye, front seat first
    eyes = eyes_of(dd)
    copies = []
    for k, eye in enumerate(eyes):
        els, groups = place(T, eye, s)
        copies.append((els, groups))
    # 3. a rear seat's panel stops short of the seat in front (model z grows aft)
    for k in range(1, len(copies)):
        front_els = copies[k - 1][0]
        rear_most = max(cube_corners(e)[:, 2].max() for e in front_els)
        limit = rear_most + GAP * 16 / s
        for i in PANEL:
            cut_forward(copies[k][0][i], limit)
        # anything else of the rear copy still reaching into the front one is moved back
        for e in copies[k][0]:
            zmin = cube_corners(e)[:, 2].min()
            if zmin < limit:
                dz = limit - zmin
                e['from'][2] += dz; e['to'][2] += dz; e['origin'][2] += dz

    # 4. faces: copy the F-22's texels into free rectangles
    find = free_finder(taken)
    faces = []
    for els, _ in copies:
        for e in els:
            for f, fd in e['faces'].items():
                faces.append((e, f, fd))
    def src_rect(fd):
        u1, v1, u2, v2 = fd['uv']
        x0, x1 = sorted((u1, u2)); y0, y1 = sorted((v1, v2))
        return int(x0), int(y0), int(math.ceil(x1)), int(math.ceil(y1))
    order = sorted(range(len(faces)), key=lambda i: -(src_rect(faces[i][2])[3] - src_rect(faces[i][2])[1]))
    # the crops, recoloured, then shelved into rows ROW px wide; each row is one rectangle on the sheet
    items = []
    for i in order:
        e, f, fd = faces[i]
        X0, Y0, X1, Y1 = src_rect(fd)
        crop = src_tex[Y0:Y1, X0:X1].copy()
        a, b = FACE_AXES[f]
        w = max(1, int(round((X1 - X0) * e['_k'][a])))
        h = max(1, int(round((Y1 - Y0) * e['_k'][b])))
        if crop.size == 0:
            continue
        if (w, h) != (crop.shape[1], crop.shape[0]):
            crop = np.asarray(Image.fromarray(crop).resize((w, h), Image.NEAREST))
        if cfg['gauges'] and is_screen(crop) and w >= 3 and h >= 3:
            crop = gauge(w, h)
        else:
            crop = recolour(crop, pal)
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
    placed = 0
    pending = []
    for row in rows:
        rw = row[-1][2] + row[-1][1].shape[1]
        rh = max(c.shape[0] for _, c, _ in row)
        pos = find(rw, rh)
        if pos is None:
            raise SystemExit(f'{n}: sheet full after {placed} faces')
        x0, y0 = pos
        taken[y0 - 1:y0 + rh + 1, x0 - 1:x0 + rw + 1] = True
        find = free_finder(taken)
        for fd, crop, ox in row:
            pending.append((fd, crop, x0 + ox, y0))
    for fd, crop, x, y in pending:
        h, w = crop.shape[:2]
        tex[y:y + h, x:x + w] = crop
        u1, v1, u2, v2 = fd['uv']
        nu = [x / kx, (x + w) / kx] if u1 <= u2 else [(x + w) / kx, x / kx]
        nv = [y / ky, (y + h) / ky] if v1 <= v2 else [(y + h) / ky, y / ky]
        fd['uv'] = [nu[0], nv[0], nu[1], nv[1]]
        placed += 1

    # write the elements and groups
    tex_id = collections.Counter(fd.get('texture') for e in d['elements'] for fd in e['faces'].values()).most_common(1)[0][0]
    for k, (els, groups) in enumerate(copies):
        suffix = '' if k == 0 else str(k + 1)
        for e in els:
            e.pop('_src'); e.pop('_k')
            e['uuid'] = str(uuid.uuid4())
            e['box_uv'] = False
            e['autouv'] = 0
            e.pop('uv_offset', None)
            for fd in e['faces'].values():
                fd['texture'] = tex_id
            e['from'] = [round(v, 5) for v in e['from']]
            e['to'] = [round(v, 5) for v in e['to']]
            e['origin'] = [round(v, 5) for v in e['origin']]
            d['elements'].append(e)
        kids = {name: [els[i]['uuid'] for i in g['kids']] for name, g in groups.items()}
        sub = [new_group(d, name + suffix, [round(v, 5) for v in groups[name]['origin']], groups[name]['rotation'], kids[name])
               for name in ('stick', 'throttle')]
        top = new_group(d, 'cockpit' + suffix, [round(v, 5) for v in groups['cockpit']['origin']], groups['cockpit']['rotation'],
                        kids['cockpit'] + sub)
        d['outliner'].append(top)

    img = Image.fromarray(tex)
    import io, base64
    buf = io.BytesIO(); img.save(buf, 'PNG')
    d['textures'][0]['source'] = 'data:image/png;base64,' + base64.b64encode(buf.getvalue()).decode()
    with open(out_path, 'w', encoding='utf-8') as fh:
        json.dump(d, fh, ensure_ascii=False, separators=(',', ':'))
    return dict(removed=len(gone), added=sum(len(c[0]) for c in copies), faces=placed, scale=T['scale'] / s)


if __name__ == '__main__':
    args = sys.argv[1:]
    apply = args[0] == '--apply'
    out = None if apply else args[0]
    for n in args[1:]:
        p = os.path.join(ENT, n + '.bbmodel') if apply else os.path.join(out, n + '.bbmodel')
        print(n, run(n, p))
