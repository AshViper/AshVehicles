"""A C-130 style flight deck built into an aircraft's .bbmodel as new cubes, painted on its own sheet.

The C-130 and AC-130U are the models whose cockpit reads best from the first person: charcoal
panel and glare shield, navy-bezelled screens with rows of grey buttons, seats with brown leather
cushions on blue-grey frames, dark yokes and a pedestal between the pilots. This writes the same
parts, sized to another aircraft's cabin, into a bone of their own (`flightdeck`), so a machine
whose cockpit was a few grey slabs gets one. The palette is sampled from c_130.bbmodel.

Usage, from a spec (dev/tool/cockpit/specs.py):

    kit = Kit('b_21')
    kit.remove(lambda i, e, path: ...)          # the old interior cubes, by index or bone
    kit.seat(x, pan_top, back_z, ...)           # parts: seat, panel, screen, console, stick ...
    kit.write(eyes=[...])                       # UVs, paint, the bone; writes the .bbmodel

Frame: everything is given in the definition file's frame (x right, y up from the wheels, z to
the nose, blocks) and written to Blockbench's as (x, y, -z) * 16 / scale. A part turns about its
own centre by (rx, ry, rz) degrees about the file's axes (+rx tips the top towards the nose);
in Blockbench that is (-rx, -ry, rz) (the z flip turns the x and y rotations round).

UVs: each face the crew can see gets its own rectangle at DENSITY texels per model unit, packed
into the sheet where nothing is drawn and no face points; faces turned away from every eye share
one small swatch of the part's colour. Painting is in each face's own texel grid with the
Blockbench Java convention bb.face_point() uses (north x2->x1, east z2->z1, up z1->z2, down
z2->z1, v down), so a face a pilot looks at from behind reads unmirrored.
"""
import json, math, os, sys, uuid, base64, io
import numpy as np
from PIL import Image

REPO = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), os.pardir, os.pardir, os.pardir))
DEFS = os.path.join(REPO, 'common', 'src', 'main', 'resources', 'data', 'ashvehicles', 'ashvehicles', 'aircraft')
BBMODELS = os.path.join(REPO, 'common', 'src', 'main', 'resources', 'assets', 'ashvehicles', 'bbmodel', 'entity')

DENSITY = 4          # texels per model unit on a face the crew sees
BONE = 'flightdeck'  # not 'cockpit': dev/tool/seats reads cockpit/cokpit bones as the canopy


def hexc(s):
    s = s.lstrip('#')
    return np.array([int(s[i:i + 2], 16) for i in (0, 2, 4)] + [255], np.uint8)


# From c_130.bbmodel (2026-11-05): panel/wall #3f4349 with #2a2c31 shadow and #585e66 lit edge,
# seat frame #6e788c/#585e70/#8b95a3, cushions #4d352c/#35241e, yoke #141617/#292c2f/#42474b,
# screen boxes navy #001b35/#00284e/#000e1b, screen glass black with a #d2f7ff glint, buttons #8d8e92.
PALETTES = {
    'c130': dict(
        panel=('#3f4349', '#2a2c31', '#585e66'),
        glare=('#2a2c31', '#1b1d21', '#3f4349'),
        console=('#3f4349', '#2a2c31', '#585e66'),
        wall=('#3f4349', '#2a2c31', '#4b5057'),
        floor=('#2a2c31', '#1b1d21', '#33363c'),
        frame=('#6e788c', '#585e70', '#8b95a3'),
        cushion=('#4d352c', '#35241e', '#64463a'),
        stick=('#292c2f', '#141617', '#42474b'),
        bezel=('#001b35', '#000e1b', '#00284e'),
        button='#8d8e92', button_dark='#5f6064', glint='#d2f7ff',
        red='#b83a32', green='#3c9a4a', amber='#d9a032', white='#e0e4e6',
    ),
}
# The Tu-95's own flight deck (dev/drafts/tu_95/paint_tu95.py) is Soviet turquoise #3a9e96 with
# #2a726c/#49c6bc edges, seats #4e4032 leather on #4a5052 frames and black dial faces: a kit built
# into it takes those and its screens become dial boards (page 'dials').
PALETTES['tu95'] = dict(PALETTES['c130'],
                        panel=('#3a9e96', '#2a726c', '#49c6bc'),
                        console=('#3a9e96', '#2a726c', '#49c6bc'),
                        wall=('#3a9e96', '#2a726c', '#45b3aa'),
                        floor=('#2a726c', '#1e5550', '#3a9e96'),
                        glare=('#2a726c', '#1e5550', '#3a9e96'),
                        cushion=('#4e4032', '#2f2822', '#5a4a3a'),
                        frame=('#4a5052', '#353a3b', '#5d6467'),
                        bezel=('#2a726c', '#1e5550', '#3a9e96'),
                        white='#c9d2cf')


def rot_zyx(r):
    rx, ry, rz = [math.radians(a) for a in r]
    cx, sx, cy, sy, cz, sz = math.cos(rx), math.sin(rx), math.cos(ry), math.sin(ry), math.cos(rz), math.sin(rz)
    Rx = np.array([[1, 0, 0], [0, cx, -sx], [0, sx, cx]])
    Ry = np.array([[cy, 0, sy], [0, 1, 0], [-sy, 0, cy]])
    Rz = np.array([[cz, -sz, 0], [sz, cz, 0], [0, 0, 1]])
    return Rz @ Ry @ Rx


NORMALS = {'north': (0, 0, -1), 'south': (0, 0, 1), 'east': (1, 0, 0), 'west': (-1, 0, 0), 'up': (0, 1, 0), 'down': (0, -1, 0)}
FACES = ('north', 'east', 'south', 'west', 'up', 'down')


def face_point(e, face, t, s):
    (x1, y1, z1), (x2, y2, z2) = e['from'], e['to']
    if face == 'north':
        return np.array([x2 - t * (x2 - x1), y2 - s * (y2 - y1), z1])
    if face == 'south':
        return np.array([x1 + t * (x2 - x1), y2 - s * (y2 - y1), z2])
    if face == 'east':
        return np.array([x2, y2 - s * (y2 - y1), z2 - t * (z2 - z1)])
    if face == 'west':
        return np.array([x1, y2 - s * (y2 - y1), z1 + t * (z2 - z1)])
    if face == 'up':
        return np.array([x1 + t * (x2 - x1), y2, z1 + s * (z2 - z1)])
    return np.array([x1 + t * (x2 - x1), y1, z2 - s * (z2 - z1)])


def face_dims(e, face):
    (x1, y1, z1), (x2, y2, z2) = e['from'], e['to']
    dx, dy, dz = abs(x2 - x1), abs(y2 - y1), abs(z2 - z1)
    return {'north': (dx, dy), 'south': (dx, dy), 'east': (dz, dy), 'west': (dz, dy), 'up': (dx, dz), 'down': (dx, dz)}[face]


class Part:
    def __init__(self, kind, centre, size, rot, opts):
        self.kind, self.centre, self.size, self.rot, self.opts = kind, np.array(centre, float), np.array(size, float), tuple(rot), opts


class Kit:
    def __init__(self, aid, palette='c130', src=None):
        self.aid = aid
        self.path = src or os.path.join(BBMODELS, aid + '.bbmodel')
        self.d = json.load(open(self.path, encoding='utf-8'))
        self.defn = json.load(open(os.path.join(DEFS, aid + '.json'), encoding='utf-8'))
        self.scale = float(self.defn.get('model', {}).get('scale', 1.0))
        self.k = 16.0 / self.scale
        t = self.d['textures'][0]
        self.tex = Image.open(io.BytesIO(base64.b64decode(t['source'].split(',', 1)[1]))).convert('RGBA')
        self.res = (self.d['resolution']['width'], self.d['resolution']['height'])
        assert self.res == self.tex.size, (self.res, self.tex.size)
        self.box_uv = bool(self.d.get('meta', {}).get('box_uv', False))
        self.pal = {k: (tuple(hexc(c) for c in v) if isinstance(v, tuple) else hexc(v)) for k, v in PALETTES[palette].items()}
        self.parts = []
        self.removed = set()

    # ---- the model as it is ----

    def groups(self):
        return {g['uuid']: g for g in self.d.get('groups', [])}

    def element_paths(self):
        """uuid -> list of bone names, outermost first."""
        gs = self.groups()
        out = {}

        def walk(nodes, chain):
            for n in nodes:
                if isinstance(n, dict):
                    g = gs.get(n['uuid'], n)
                    walk(n.get('children', []), chain + [g.get('name', '')])
                else:
                    out[n] = chain
        walk(self.d['outliner'], [])
        return out

    def remove(self, pick):
        """Leave out the elements for which pick(index, element, bone path) is true."""
        paths = self.element_paths()
        n = 0
        for i, e in enumerate(self.d['elements']):
            if pick(i, e, paths.get(e['uuid'], [])):
                self.removed.add(e['uuid'])
                n += 1
        return n

    def occupied(self):
        """Texels already spoken for: any face rectangle, any box-UV net, any painted texel."""
        W, H = self.res
        occ = np.asarray(self.tex)[..., 3] > 0
        occ = occ.copy()
        for e in self.d['elements']:
            if e.get('type', 'cube') != 'cube':
                continue
            if e.get('box_uv', self.box_uv):
                u, v = e.get('uv_offset', [0, 0])
                dx, dy, dz = [abs(e['to'][i] - e['from'][i]) for i in range(3)]
                w, h = math.ceil(2 * (dx + dz)), math.ceil(dz + dy)
                occ[max(0, int(v)):min(H, int(v) + h + 1), max(0, int(u)):min(W, int(u) + w + 1)] = True
                continue
            for fd in e.get('faces', {}).values():
                uv = fd.get('uv')
                if not uv or fd.get('texture') is None:
                    continue
                u0, u1 = sorted((uv[0], uv[2]))
                v0, v1 = sorted((uv[1], uv[3]))
                occ[max(0, int(math.floor(v0))):min(H, int(math.ceil(v1)) + 1),
                    max(0, int(math.floor(u0))):min(W, int(math.ceil(u1)) + 1)] = True
        return occ

    # ---- parts ----

    def add(self, kind, centre, size, rot=(0, 0, 0), **opts):
        self.parts.append(Part(kind, centre, size, rot, opts))
        return self.parts[-1]

    def seat(self, x, pan_top, back_z, depth=0.62, width=0.62, back_h=1.05, headrest=True, floor=None, tilt=0.0):
        """A pilot seat: cushion whose top is pan_top, back whose front face is at back_z (the rider's
        back rests there, dev/tool/seats puts the seat point 0.135 ahead of it), headrest, frame and the
        pedestal down to the floor when there is room."""
        cz = back_z + depth / 2
        self.add('cushion', (x, pan_top - 0.07, cz), (width - 0.06, 0.14, depth))
        self.add('frame', (x, pan_top - 0.19, cz), (width, 0.10, depth + 0.04))
        if floor is not None and pan_top - 0.24 - floor > 0.04:
            h = pan_top - 0.24 - floor
            self.add('frame', (x, floor + h / 2, cz), (width * 0.55, h, depth * 0.7), dark=True)
        # back: leather in front of a frame, both leaning back by tilt degrees
        self.add('cushion', (x, pan_top + back_h * 0.42, back_z - 0.04), (width - 0.1, back_h * 0.8, 0.08), rot=(-tilt, 0, 0))
        self.add('frame', (x, pan_top + back_h / 2, back_z - 0.13), (width, back_h, 0.10), rot=(-tilt, 0, 0))
        for side in (-1, 1):
            self.add('frame', (x + side * (width / 2 - 0.03), pan_top + 0.24, cz - 0.02), (0.06, 0.06, depth * 0.75))
        if headrest:
            self.add('cushion', (x, pan_top + back_h + 0.02, back_z - 0.07), (width * 0.6, 0.22, 0.12), rot=(-tilt, 0, 0))

    def stick(self, x, base_y, z, top_y):
        """A centre stick: a boot on the floor, the shaft and a grip."""
        self.add('stick', (x, base_y + 0.03, z), (0.16, 0.06, 0.16))
        self.add('stick', (x, (base_y + top_y) / 2, z - 0.02), (0.045, top_y - base_y - 0.1, 0.045), rot=(-8, 0, 0))
        self.add('stick', (x, top_y - 0.05, z - 0.05), (0.08, 0.13, 0.09), grip=True)

    def yoke(self, x, base_y, z, top_y):
        """A control column with a ram's-horn wheel, as the C-130's."""
        self.add('stick', (x, (base_y + top_y) / 2, z), (0.07, top_y - base_y, 0.07))
        self.add('stick', (x, top_y, z - 0.03), (0.42, 0.06, 0.06))
        for side in (-1, 1):
            self.add('stick', (x + side * 0.19, top_y + 0.07, z - 0.03), (0.06, 0.18, 0.06), grip=True)

    def panel(self, x0, x1, y0, y1, z, tilt=12.0, depth=0.12, glare=0.28):
        """The instrument panel: a slab whose face (towards the crew) is at z at its foot, leaning
        back tilt degrees (top towards the nose), with a glare shield over it."""
        h = y1 - y0
        t = math.radians(tilt)
        cy = (y0 + y1) / 2
        L = h / math.cos(t)
        cz = z + L / 2 * math.sin(t) + depth / 2 * math.cos(t)
        self.add('panel', ((x0 + x1) / 2, cy, cz), (x1 - x0, L, depth), rot=(tilt, 0, 0))
        top_z = z + h * math.tan(t)
        self.add('glare', ((x0 + x1) / 2, y1 + 0.03, top_z + glare / 2 - 0.06), (x1 - x0 + 0.04, 0.06, glare))
        return t

    def screen(self, cx, cy, z, w, h, tilt=12.0, page='pfd', buttons=True, panel_y0=None):
        """A display on a panel face: a navy box standing 0.03 proud of the face. z is the panel
        face's z at its foot (panel_y0); cx, cy the screen's middle."""
        t = math.radians(tilt)
        if panel_y0 is not None:
            z = z + (cy - panel_y0) * math.tan(t)
        n = np.array([0, math.sin(t), -math.cos(t)])  # out of the face, towards the crew (file)
        c = np.array([cx, cy, z]) + n * 0.015
        self.add('screen', c, (w, h, 0.03), rot=(tilt, 0, 0), page=page, buttons=buttons)

    def console(self, x0, x1, y_top, z0, z1, y_floor, kind='console', **opts):
        self.add(kind, ((x0 + x1) / 2, (y_top + y_floor) / 2, (z0 + z1) / 2), (x1 - x0, y_top - y_floor, z1 - z0), **opts)

    def lever(self, x, y, z, n=4, spread=0.07, h=0.12):
        for i in range(n):
            xx = x + (i - (n - 1) / 2) * spread
            self.add('stick', (xx, y + h / 2, z), (0.02, h, 0.02))
            self.add('knob', (xx, y + h, z), (0.05, 0.035, 0.05))

    # ---- writing ----

    def element(self, p):
        k = self.k
        c = np.array([p.centre[0], p.centre[1], -p.centre[2]]) * k
        s = p.size * k
        rx, ry, rz = p.rot
        e = {
            'name': p.kind, 'box_uv': False, 'rescale': False, 'locked': False,
            'render_order': 'default', 'allow_mirror_modeling': True,
            'from': [round(float(v), 4) for v in c - s / 2], 'to': [round(float(v), 4) for v in c + s / 2],
            'autouv': 0, 'color': 7, 'origin': [round(float(v), 4) for v in c],
            'faces': {}, 'type': 'cube', 'uuid': str(uuid.uuid4()),
        }
        if rx or ry or rz:
            e['rotation'] = [-rx, -ry, rz]
        return e

    def world(self, e, P):
        """bb-local points of an unparented element -> file frame."""
        o = np.array(e['origin'], float)
        R = rot_zyx(e.get('rotation', [0, 0, 0]))
        W = (P - o) @ R.T + o
        return W * np.array([1, 1, -1]) / self.k

    def normal(self, e, face):
        n = rot_zyx(e.get('rotation', [0, 0, 0])) @ np.array(NORMALS[face], float)
        return n * np.array([1, 1, -1])

    def write(self, eyes, out=None, report=True):
        eyes = [np.array(v, float) for v in eyes]
        els = [(p, self.element(p)) for p in self.parts]
        occ = self.occupied()
        # which faces get their own texels
        jobs = []   # (part, element, face, w, h)
        swatches = {}
        for p, e in els:
            for f in FACES:
                du, dv = face_dims(e, f)
                mid = self.world(e, np.array([face_point(e, f, 0.5, 0.5)]))[0]
                n = self.normal(e, f)
                seen = any(np.dot(n, ey - mid) > 0.005 for ey in eyes)
                if seen and du * dv > 0:
                    jobs.append((p, e, f, max(1, int(round(du * DENSITY))), max(1, int(round(dv * DENSITY)))))
                else:
                    swatches.setdefault(p.kind + ('_d' if p.opts.get('dark') else ''), []).append((e, f))
        rects = [(w + 2, h + 2, ('face', j)) for j, (p, e, f, w, h) in enumerate(jobs)]
        rects += [(4, 4, ('swatch', k)) for k in swatches]
        rects.sort(key=lambda r: (-r[1], -r[0]))
        place = self.pack(occ, rects)
        img = np.asarray(self.tex).copy()
        for (w, h, key), (u, v) in zip(rects, place):
            u0, v0 = u + 1, v + 1
            if key[0] == 'face':
                p, e, f, fw, fh = jobs[key[1]]
                img[v0:v0 + fh, u0:u0 + fw] = self.paint(p, e, f, fw, fh)
                e['faces'][f] = {'uv': [u0, v0, u0 + fw, v0 + fh], 'texture': 0}
            else:
                kind = key[1]
                base = self.base(kind.replace('_d', ''), kind.endswith('_d'))
                img[v0:v0 + 2, u0:u0 + 2] = base[0]
                for e, f in swatches[kind]:
                    e['faces'][f] = {'uv': [u0 + 0.5, v0 + 0.5, u0 + 1.5, v0 + 1.5], 'texture': 0}
        self.tex = Image.fromarray(img)
        self._insert([e for _, e in els])
        buf = io.BytesIO()
        self.tex.save(buf, 'PNG')
        self.d['textures'][0]['source'] = 'data:image/png;base64,' + base64.b64encode(buf.getvalue()).decode()
        path = out or self.path
        text = json.dumps(self.d, ensure_ascii=False, separators=(',', ':'))
        tmp = path + '.tmp'
        with open(tmp, 'w', encoding='utf-8') as fh:
            fh.write(text)
        os.replace(tmp, path)
        if report:
            used = sum(w * h for w, h, _ in rects)
            print(f'{self.aid}: removed {len(self.removed)} cubes, added {len(els)}; {len(jobs)} painted faces, '
                  f'{len(swatches)} swatches, {used} texels -> {path}')
        return path

    def pack(self, occ, rects):
        """First fit, row by row, into texels nothing uses."""
        occ = occ.copy()
        H, W = occ.shape
        out = []
        for w, h, _ in rects:
            S = np.zeros((H + 1, W + 1), np.int32)
            S[1:, 1:] = np.cumsum(np.cumsum(occ, 0), 1)
            win = S[h:, w:] - S[:-h, w:] - S[h:, :-w] + S[:-h, :-w]
            free = np.argwhere(win == 0)
            if len(free) == 0:
                raise SystemExit(f'{self.aid}: no room on the sheet for a {w}x{h} rectangle')
            v, u = free[0]
            occ[v:v + h, u:u + w] = True
            out.append((int(u), int(v)))
        return out

    def _insert(self, new):
        keep = [e for e in self.d['elements'] if e['uuid'] not in self.removed]
        self.d['elements'] = keep + new

        def prune(nodes):
            out = []
            for n in nodes:
                if isinstance(n, dict):
                    n['children'] = prune(n.get('children', []))
                    out.append(n)
                elif n not in self.removed:
                    out.append(n)
            return out
        self.d['outliner'] = prune(self.d['outliner'])
        gs = self.groups()
        # drop an earlier kit's bone, so a spec can be run again on its own output
        old = [n for n in self.d['outliner'] if isinstance(n, dict) and gs.get(n['uuid'], n).get('name') == BONE]
        for n in old:
            gone = set(n.get('children', []))
            self.d['elements'] = [e for e in self.d['elements'] if e['uuid'] not in gone]
            self.d['outliner'].remove(n)
            if 'groups' in self.d:
                self.d['groups'] = [g for g in self.d['groups'] if g['uuid'] != n['uuid']]
        gid = str(uuid.uuid4())
        g = {'name': BONE, 'origin': [0, 0, 0], 'color': 0, 'uuid': gid, 'export': True, 'mirror_uv': False,
             'isOpen': False, 'locked': False, 'visibility': True, 'autouv': 0}
        if 'groups' in self.d:
            g.update({'rotation': [0, 0, 0], 'children': [], 'reset': False, 'shade': True, 'selected': False,
                      'primary_selected': False, 'scope': 0})
            self.d['groups'].append(g)
            self.d['outliner'].append({'uuid': gid, 'isOpen': False, 'children': [e['uuid'] for e in new]})
        else:
            g['children'] = [e['uuid'] for e in new]
            self.d['outliner'].append(g)

    # ---- paint ----

    def base(self, kind, dark=False):
        P = self.pal
        key = {'cushion': 'cushion', 'frame': 'frame', 'panel': 'panel', 'glare': 'glare', 'console': 'console',
               'pedestal': 'console', 'overhead': 'console', 'wall': 'wall', 'floor': 'floor', 'stick': 'stick',
               'screen': 'bezel', 'knob': 'stick'}[kind]
        b = P[key]
        if dark:
            return (b[1], b[1], b[0])
        return b

    def paint(self, p, e, f, w, h):
        base, rim, lit = self.base(p.kind, p.opts.get('dark'))
        P = self.pal
        img = np.empty((h, w, 4), np.uint8)
        img[:] = base
        if p.kind == 'knob':
            img[:] = P['button']
            return img
        if min(w, h) >= 4:
            img[0, :] = rim; img[-1, :] = rim; img[:, 0] = rim; img[:, -1] = rim
            if min(w, h) >= 7:
                img[1, 1:-1] = lit; img[1:-1, 1] = lit
        front = f == 'south' or (f == 'north' and p.opts.get('aft'))
        if p.kind == 'screen' and front:
            self.paint_screen(img, p.opts.get('page', 'pfd'), p.opts.get('buttons', True))
        elif p.kind in ('console', 'pedestal', 'overhead') and (f == 'up' or (p.kind == 'overhead' and f == 'down') or (front and p.opts.get('face_buttons'))):
            self.paint_buttons(img, seed=hash((p.kind, tuple(np.round(p.centre, 2)), f)) & 0xffff)
        elif p.kind == 'panel' and front:
            # a strip of push buttons along the foot, as under the C-130's screens
            r = h - 4
            for x in range(4, w - 4, 4):
                if r > 6:
                    img[r - 2:r, x:x + 2] = P['button']
        elif p.kind == 'cushion' and min(w, h) >= 8:
            # quilting: a seam every 6 texels
            for y in range(5, h - 3, 6):
                img[y, 2:-2] = rim
        elif p.kind == 'stick' and p.opts.get('grip') and f in ('south', 'up'):
            img[1:3, 1:-1] = P['red'] if f == 'up' else lit
        elif p.kind == 'glare' and f == 'south' and h >= 3:
            img[-2, :] = lit
        return img

    def paint_buttons(self, img, seed=1):
        P = self.pal
        h, w = img.shape[:2]
        rng = np.random.default_rng(seed)
        y = 4
        while y + 3 < h - 3:
            row = rng.random()
            if row < 0.18 and w > 16:
                # a small read-out window
                x0 = 4 + int(rng.integers(0, max(1, w - 18)))
                img[y:y + 4, x0:x0 + 10] = P['bezel'][1]
                img[y + 1:y + 3, x0 + 1:x0 + 9] = P['green']
                img[y + 1:y + 3, x0 + 3:x0 + 4] = P['bezel'][1]
                img[y + 1:y + 3, x0 + 6:x0 + 7] = P['bezel'][1]
            else:
                for x in range(4, w - 4, 4):
                    r = rng.random()
                    c = P['button'] if r < 0.75 else (P['button_dark'] if r < 0.85 else (P['red'] if r < 0.9 else (P['green'] if r < 0.95 else P['amber'])))
                    img[y:y + 2, x:x + 2] = c
            y += 6

    def paint_screen(self, img, page, buttons):
        P = self.pal
        h, w = img.shape[:2]
        b = max(2, min(w, h) // 8)          # bezel
        if buttons and min(w, h) >= 14:
            b = max(b, 4)
            for x in range(b + 1, w - b - 1, 4):     # top row of page keys
                img[1:3, x:x + 2] = P['button']
            for y in range(b + 1, h - b - 1, 4):     # side keys
                img[y:y + 2, 1:3] = P['button']
                img[y:y + 2, w - 3:w - 1] = P['button']
        x0, y0, x1, y1 = b, b, w - b, h - b
        if x1 - x0 < 2 or y1 - y0 < 2:
            return
        sw, sh = x1 - x0, y1 - y0
        s = img[y0:y1, x0:x1]
        black = np.array([4, 8, 14, 255], np.uint8)
        cyan = hexc('#4de0ff'); green = hexc('#5be36b'); white = P['white']; amber = P['amber']
        if page == 'pfd':
            s[:] = hexc('#123c78')
            for x in range(sw):                      # ground under a stepped horizon, banked a little
                g = int(sh * 0.55 + (x - sw / 2) * 0.18)
                g = max(0, min(sh, g - (g % 2)))
                s[g:, x] = hexc('#5a3a1e')
                if 0 <= g < sh:
                    s[g, x] = white
            cx, cy = sw // 2, sh // 2
            s[cy, max(0, cx - sw // 5):cx - 1] = amber; s[cy, cx + 2:min(sw, cx + sw // 5)] = amber
            s[cy - 1:cy + 1, cx - 1:cx + 1] = amber
            s[2:sh - 2, 1:4] = black; s[2:sh - 2, sw - 4:sw - 1] = black   # speed and altitude tapes
            for y in range(3, sh - 3, 3):
                s[y, 1:3] = white; s[y, sw - 3:sw - 1] = white
        elif page == 'map':
            s[:] = hexc('#06140e')
            for x in range(0, sw, 6):
                s[:, x] = hexc('#123422')
            for y in range(0, sh, 6):
                s[y, :] = hexc('#123422')
            pts = [(int(sw * a), int(sh * c)) for a, c in ((0.1, 0.85), (0.35, 0.6), (0.55, 0.65), (0.8, 0.2))]
            for (ax, ay), (bx, by) in zip(pts, pts[1:]):
                n = max(abs(bx - ax), abs(by - ay), 1)
                for i in range(n + 1):
                    s[int(ay + (by - ay) * i / n), int(ax + (bx - ax) * i / n)] = cyan
            cx, cy = sw // 2, int(sh * 0.62)
            s[cy, cx - 1:cx + 2] = white; s[cy - 1, cx] = white
        elif page == 'eng':
            s[:] = black
            n = max(2, sw // 6)
            for i in range(n):
                x = 2 + i * (sw - 4) // n
                top = int(sh * (0.3 + 0.4 * ((i * 37) % 10) / 10))
                s[top:sh - 3, x:x + 2] = green if i % 3 else amber
                s[sh - 2, x:x + 2] = white
        elif page == 'sms':
            s[:] = black
            for y in range(2, sh - 2, 4):
                for x in range(2, sw - 4, 6):
                    s[y:y + 2, x:x + 4] = cyan if (x // 6 + y // 4) % 3 else white
        elif page == 'radar':
            s[:] = hexc('#020a04')
            cx, cy = sw // 2, sh - 2
            for r in (sh * 0.35, sh * 0.7, sh * 0.95):
                for a in np.linspace(math.radians(30), math.radians(150), 40):
                    x, y = int(cx + r * math.cos(a)), int(cy - r * math.sin(a))
                    if 0 <= x < sw and 0 <= y < sh:
                        s[y, x] = hexc('#1f7a32')
            for (a, r) in ((70, 0.6), (110, 0.45), (95, 0.8)):
                x, y = int(cx + sh * r * math.cos(math.radians(a))), int(cy - sh * r * math.sin(math.radians(a)))
                if 1 <= x < sw - 1 and 1 <= y < sh - 1:
                    s[y - 1:y + 1, x - 1:x + 1] = green
        elif page == 'dials':
            s[:] = hexc('#151819')
            n = max(1, round(sw / sh * 1.0)) if sh <= sw else 1
            rows = max(1, round(sh / (sw / n)))
            cw, ch = sw / n, sh / rows
            for i in range(n):
                for j in range(rows):
                    cx, cy, r = (i + 0.5) * cw, (j + 0.5) * ch, min(cw, ch) / 2 - 1.5
                    if r < 2:
                        continue
                    for a in np.linspace(0, 2 * math.pi, 48, endpoint=False):
                        x, y = int(cx + r * math.cos(a)), int(cy + r * math.sin(a))
                        if 0 <= x < sw and 0 <= y < sh:
                            s[y, x] = P['white']
                    a = math.radians(200 + 97 * ((i * 3 + j * 5) % 7))
                    for q in np.linspace(0, r * 0.8, 12):
                        x, y = int(cx + q * math.cos(a)), int(cy + q * math.sin(a))
                        if 0 <= x < sw and 0 <= y < sh:
                            s[y, x] = P['white']
            return
        else:
            s[:] = black
        # the glint the C-130's glass has
        if sw > 6 and sh > 6:
            s[1, sw - 4:sw - 2] = P['glint']
            s[2, sw - 3] = P['glint']
