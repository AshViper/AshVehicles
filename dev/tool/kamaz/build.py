"""KAMAZ-5350: the imported chassis, a flatbed added on it, and the definition file.

    python dev/tool/kamaz/build.py [source.bbmodel]        # writes the model and vehicle/kamaz_5350.json
    python dev/tool/kamaz/build.py --views out.png         # outlines of the result, for checking

The model as delivered is a bare chassis (cab, frame, fuel tanks, spare wheel) with no bed. This adds
one bone `bed` on the frame, painted on texels nothing else uses, and leaves every delivered cube and
UV alone. The deck top is what `hull.bed.anchor` points at, so both come from the numbers below.

Root bone is a half turn, as on the Leopard and the Pantsir, so the bbmodel's +z is forward and
    file = (-bb.x, bb.y, bb.z) * SCALE / 16

Real: wheelbase 3.69 + 1.32 m, width 2.5 m, flat bed about 4.8 x 2.4 m, top speed 90 km/h.
"""
import base64, io, json, math, os, sys
from PIL import Image, ImageDraw
import numpy as np

REPO = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), os.pardir, os.pardir, os.pardir))
SOURCE = r'F:\Model\KAMAZ 5350 V.bbmodel'
OUT_MODEL = os.path.join(REPO, 'common/src/main/resources/assets/ashvehicles/bbmodel/entity/kamaz_5350.bbmodel')
OUT_DEF = os.path.join(REPO, 'common/src/main/resources/data/ashvehicles/ashvehicles/vehicle/kamaz_5350.json')

SCALE = 0.9
K = SCALE / 16.0

# The bed, in bbmodel units. Clear of the mudguards (top 25.2) and behind the spare wheel (z 8.5).
DECK_LOW, DECK_TOP = 25.5, 27.5
HALF_WIDTH = 21.5
FRONT, REAR = 7.5, -83.0
BOARD = 4.0      # drop-side height: low, because split trails reach out over it
HEADBOARD = 14.0
THICK = 1.5

# name, from, to, painter
CUBES = [
    ('deck', [-HALF_WIDTH, DECK_LOW, REAR], [HALF_WIDTH, DECK_TOP, FRONT], 'deck'),
    ('side_l', [HALF_WIDTH - THICK, DECK_TOP, REAR], [HALF_WIDTH, DECK_TOP + BOARD, FRONT - THICK], 'board'),
    ('side_r', [-HALF_WIDTH, DECK_TOP, REAR], [-HALF_WIDTH + THICK, DECK_TOP + BOARD, FRONT - THICK], 'board'),
    ('head', [-HALF_WIDTH, DECK_TOP, FRONT - THICK], [HALF_WIDTH, DECK_TOP + HEADBOARD, FRONT], 'board'),
    ('tail', [-HALF_WIDTH + THICK, DECK_TOP, REAR], [HALF_WIDTH - THICK, DECK_TOP + BOARD, REAR + THICK], 'board'),
    ('runner_l', [5.0, 23.4, REAR + 1], [8.0, DECK_LOW, FRONT - 1], 'dark'),
    ('runner_r', [-8.0, 23.4, REAR + 1], [-5.0, DECK_LOW, FRONT - 1], 'dark'),
] + [
    ('cross%d' % i, [-HALF_WIDTH + 1, 24.0, z], [HALF_WIDTH - 1, DECK_LOW, z + 2.5], 'dark')
    for i, z in enumerate((-80.0, -58.0, -36.0, -14.0, 3.0))
]


def rot(rx, ry, rz):
    rx, ry, rz = map(math.radians, (rx, ry, rz))
    cx, sx, cy, sy, cz, sz = math.cos(rx), math.sin(rx), math.cos(ry), math.sin(ry), math.cos(rz), math.sin(rz)
    Rx = np.array([[1, 0, 0], [0, cx, -sx], [0, sx, cx]])
    Ry = np.array([[cy, 0, sy], [0, 1, 0], [-sy, 0, cy]])
    Rz = np.array([[cz, -sz, 0], [sz, cz, 0], [0, 0, 1]])
    return Rz @ Ry @ Rx


def tree(bb):
    """(path of bone names, element, parent turn M, parent shift t) for every cube, leaving out the root half turn."""
    els = {e['uuid']: e for e in bb['elements']}
    groups = {g['uuid']: g for g in bb['groups']}
    out = []

    def walk(node, M, t, path):
        if isinstance(node, str):
            if node in els:
                out.append((path, els[node], M, t))
            return
        g = groups[node['uuid']]
        if path:  # the root is the half turn, carried by the frame change instead
            o = np.array(g.get('origin', [0, 0, 0]), float)
            R = rot(*g.get('rotation', [0, 0, 0]))
            t = M @ (o - R @ o) + t
            M = M @ R
        for child in node.get('children', []):
            walk(child, M, t, path + [g['name']])

    for root in bb['outliner']:
        walk(root, np.eye(3), np.zeros(3), [])
    return out


def box_of(e, M, t):
    """The cube as a definition-file box: centre, size, and the rotation the game turns a box by."""
    f, to = np.array(e['from'], float), np.array(e['to'], float)
    o = np.array(e.get('origin', [0, 0, 0]), float)
    R = rot(*e.get('rotation', [0, 0, 0]))
    mid = M @ (R @ ((f + to) / 2 - o) + o) + t
    A = np.diag([-1.0, 1, 1]) @ (M @ R) @ np.diag([-1.0, 1, 1])
    # A = Ry(ry) Rx(-rx) Rz(-rz), see dev/tool/seats/model.py rot_box
    sx = math.asin(max(-1.0, min(1.0, -A[1, 2])))
    ry = math.atan2(A[0, 2], A[2, 2])
    rz = math.atan2(A[1, 0], A[1, 1])
    return np.array([-mid[0], mid[1], mid[2]]) * K, (to - f) * K, [-math.degrees(sx), math.degrees(ry), -math.degrees(rz)]


def free_shelf(bb, sheet):
    """Texels from row 395 down that are transparent and no face uses."""
    used = np.array(sheet.split()[3]) > 0
    for e in bb['elements']:
        for face in e['faces'].values():
            if face.get('uv'):
                a, b, c, d = face['uv']
                used[int(min(b, d)):int(max(b, d)) + 1, int(min(a, c)):int(max(a, c)) + 1] = True
    return used


def paint(image, x, y, w, h, kind, base):
    """Pixel-art panels: one-pixel seams and highlights, no soft shading (textures-are-pixel-art-panels)."""
    d = ImageDraw.Draw(image)
    dark = tuple(int(c * 0.55) for c in base) + (255,)
    lite = tuple(min(255, int(c * 1.25)) for c in base) + (255,)
    body = tuple(base) + (255,)
    if kind == 'dark':
        d.rectangle([x, y, x + w - 1, y + h - 1], fill=(38, 40, 38, 255))
        return
    d.rectangle([x, y, x + w - 1, y + h - 1], fill=body)
    if kind == 'deck':  # planks running fore and aft (the long side of the face)
        along = w >= h
        span = h if along else w
        for i in range(0, span, 6):
            shade = tuple(int(c * (0.92 + 0.05 * ((i // 6 * 7) % 3))) for c in base) + (255,)
            if along:
                d.rectangle([x, y + i, x + w - 1, y + min(i + 5, h - 1)], fill=shade)
                d.line([x, y + i, x + w - 1, y + i], fill=dark)
            else:
                d.rectangle([x + i, y, x + min(i + 5, w - 1), y + h - 1], fill=shade)
                d.line([x + i, y, x + i, y + h - 1], fill=dark)
    else:  # drop side: ribs and a lit top edge
        for i in range(0, w, 10):
            d.line([x + i, y, x + i, y + h - 1], fill=dark)
        if h > 2:
            d.line([x, y, x + w - 1, y], fill=lite)
            d.line([x, y + h - 1, x + w - 1, y + h - 1], fill=dark)


def add_bed(bb):
    t = bb['textures'][0]
    head, data = t['source'].split(',', 1)
    sheet = Image.open(io.BytesIO(base64.b64decode(data))).convert('RGBA')
    used = free_shelf(bb, sheet)
    # the cab's own paint, so the bed is the same green
    a = np.array(sheet)[0:60, 130:220, :3].reshape(-1, 3)
    base = [int(v) for v in np.median(a[(a.sum(1) > 200) & (a.sum(1) < 700)], axis=0)]

    cur_x, cur_y, row = 2, 397, 0
    uuids = []
    painted = {}

    def place(w, h):
        nonlocal cur_x, cur_y, row
        for _ in range(3000):
            if cur_x + w + 1 >= 512:
                cur_x, cur_y, row = 2, cur_y + row + 1, 0
            if cur_y + h + 1 >= 512:
                raise SystemExit('out of free texels')
            if used[cur_y - 1:cur_y + h + 1, cur_x - 1:cur_x + w + 1].any():
                cur_x += 2
                continue
            at = (cur_x, cur_y)
            used[cur_y:cur_y + h, cur_x:cur_x + w] = True
            cur_x += w + 1
            row = max(row, h)
            return at
        raise SystemExit('out of free texels')

    for i, (name, lo, hi, kind) in enumerate(CUBES):
        sx, sy, sz = [max(1, int(round(hi[a] - lo[a]))) for a in range(3)]
        faces = {}
        for face, (w, h) in (('up', (sx, sz)), ('down', (sx, sz)), ('north', (sx, sy)), ('south', (sx, sy)),
                             ('east', (sz, sy)), ('west', (sz, sy))):
            k = kind if face == 'up' or kind != 'deck' else 'board'
            if face == 'down':
                k = 'dark'
            # Faces that look the same share texels; every dark face is one stretched patch.
            key = ('dark', 4, 4) if k == 'dark' else (k, w, h)
            if key not in painted:
                painted[key] = place(key[1], key[2])
                paint(sheet, painted[key][0], painted[key][1], key[1], key[2], k, base)
            x, y = painted[key]
            faces[face] = {'uv': [x, y, x + key[1], y + key[2]], 'texture': 0}
        uuid = 'b0000000-0000-4000-8000-%012d' % i
        uuids.append(uuid)
        bb['elements'].append({'name': name, 'box_uv': False, 'render_order': 'default', 'locked': False, 'export': True,
                               'allow_mirror_modeling': True, 'from': lo, 'to': hi, 'autouv': 0, 'color': 3,
                               'origin': [0, 0, 0], 'faces': faces, 'type': 'cube', 'uuid': uuid})

    group = 'b1000000-0000-4000-8000-000000000000'
    bb['groups'].append({'name': 'bed', 'origin': [0, 0, 0], 'rotation': [0, 0, 0], 'color': 0, 'uuid': group,
                         'export': True, 'mirror_uv': False, 'isOpen': False, 'locked': False, 'visibility': True,
                         'autouv': 0})
    bb['outliner'][0]['children'].append({'uuid': group, 'isOpen': False, 'children': uuids})

    buffer = io.BytesIO()
    sheet.save(buffer, 'PNG')
    t['source'] = head + ',' + base64.b64encode(buffer.getvalue()).decode('ascii')


# Cubes smaller than this (bb units cubed) are detail and get no box: mirrors, handles, lamps.
BOX_MIN_VOLUME = 700.0


def round3(v):
    return [round(float(x), 3) for x in v]


def hitboxes(bb):
    boxes, wheels, names = [], {}, {}

    def named(base):
        names[base] = names.get(base, 0) + 1
        return base if names[base] == 1 else '%s_%d' % (base, names[base])

    for path, e, M, t in tree(bb):
        bone = path[-1]
        if bone.startswith('WHEEL'):
            wheels.setdefault(bone, []).append((e, M, t))
            continue
        f, to = np.array(e['from'], float), np.array(e['to'], float)
        if np.prod(to - f) < BOX_MIN_VOLUME and bone != 'bed':
            continue
        mid, size, rotation = box_of(e, M, t)
        box = {'name': named(bone.lower()), 'offset': round3(mid), 'size': round3(np.maximum(size, 0.05))}
        if any(abs(r) > 0.05 for r in rotation):
            box['rotation'] = round3(rotation)
        boxes.append(box)

    # One upright box per wheel: the tyre, not its twenty tread blocks.
    for bone, cubes in sorted(wheels.items()):
        corners = []
        for e, M, t in cubes:
            f, to = np.array(e['from'], float), np.array(e['to'], float)
            o = np.array(e.get('origin', [0, 0, 0]), float)
            R = rot(*e.get('rotation', [0, 0, 0]))
            for x in (f[0], to[0]):
                for y in (f[1], to[1]):
                    for z in (f[2], to[2]):
                        corners.append(M @ (R @ (np.array([x, y, z]) - o) + o) + t)
        corners = np.array(corners)
        lo, hi = corners.min(0), corners.max(0)
        mid = (lo + hi) / 2
        boxes.append({'name': bone.lower(), 'offset': round3(np.array([-mid[0], mid[1], mid[2]]) * K),
                      'size': round3((hi - lo) * K * np.array([1.0, 0.92, 0.92]))})
    return boxes


def definition(bb):
    deck_y = round(DECK_TOP * K, 3)
    # Where a gun's origin may stand: inside the boards, with a little margin.
    length = FRONT - THICK - (REAR + THICK)
    anchor_z = (FRONT - THICK + REAR + THICK) / 2 * K
    return {
        'hitbox': {'width': 2.6, 'height': 3.4, 'tracking_range': 10, 'boxes': hitboxes(bb)},
        'model': {
            'scale': SCALE,
            'bones': {},
            'road_wheels': ['WHEEL', 'WHEEL2', 'WHEEL3', 'WHEEL8', 'WHEEL6', 'WHEEL7'],
            'steered_wheels': ['WHEEL', 'WHEEL2'],
            'steer_lock': 32,
        },
        'powertrain': {'max_speed': 0.833, 'reverse_speed': 0.2, 'acceleration': 0.0065, 'braking': 0.032,
                       'rolling_resistance': 0.003, 'steer_rate': 2.2, 'pivot_rate': 0, 'grade_resistance': 0.07},
        'suspension': {'climb_height': 1, 'slope_limit': 32, 'settle_rate': 0.25, 'grip': 0.8, 'wheel_radius': 0.635,
                       'contact_length': round((31.64 + 53.86) * K, 2), 'contact_width': 2.04, 'travel': 0.3,
                       'stiffness': 0.2, 'damping': 0.28, 'dive': 4, 'lean': 5},
        'hull': {
            'health': 140, 'explosion_power': 5, 'armour': 0, 'mass': 9000,
            'seats': [[-0.68, 1.57, 1.85], [0.68, 1.57, 1.85]],
            'bed': {'anchor': [0.0, deck_y, round(anchor_z, 3)],
                    'width': round((HALF_WIDTH - THICK) * 2 * K, 2), 'length': round(length * K, 2)},
        },
        'camera': {'pos': [0.0, 3.0, -12.0], 'tilt': 10, 'cockpit': [-0.68, 2.59, 1.9]},
        'sound': {'engine': 'ashvehicles:engine.tank', 'volume': 0.8, 'idle_volume': 0.4, 'pitch_min': 1,
                  'pitch_max': 1.4, 'range': 140},
    }


def views(bb, path):
    pts = []
    for p, e, M, t in tree(bb):
        f, to = np.array(e['from'], float), np.array(e['to'], float)
        o = np.array(e.get('origin', [0, 0, 0]), float)
        R = rot(*e.get('rotation', [0, 0, 0]))
        c = np.array([M @ (R @ (np.array([x, y, z]) - o) + o) + t for x in (f[0], to[0]) for y in (f[1], to[1]) for z in (f[2], to[2])])
        pts.append((p[-1], c))
    S, lo, hi = 6, np.min([c.min(0) for _, c in pts], 0), np.max([c.max(0) for _, c in pts], 0)
    H1, H2, W = int((hi[1] - lo[1] + 20) * S), int((hi[0] - lo[0] + 20) * S), int((hi[2] - lo[2] + 20) * S)
    im = Image.new('RGB', (W, H1 + H2), (40, 44, 52))
    d = ImageDraw.Draw(im)
    for bone, c in pts:
        col = (120, 230, 120) if bone == 'bed' else (120, 130, 150)
        a, b = c.min(0), c.max(0)
        d.rectangle([(a[2] - lo[2] + 10) * S, H1 - (b[1] - lo[1] + 10) * S, (b[2] - lo[2] + 10) * S, H1 - (a[1] - lo[1] + 10) * S], outline=col)
        d.rectangle([(a[2] - lo[2] + 10) * S, H1 + (a[0] - lo[0] + 10) * S, (b[2] - lo[2] + 10) * S, H1 + (b[0] - lo[0] + 10) * S], outline=col)
    im.save(path)


def main():
    args = sys.argv[1:]
    view = None
    if args and args[0] == '--views':
        view = args[1]
        args = args[2:]
    bb = json.load(open(args[0] if args else SOURCE, encoding='utf-8'))
    bb['name'] = 'kamaz_5350'
    bb['reference_images'] = []  # the delivered blueprint is 1.8 MB and only Blockbench reads it
    for e in bb['elements']:
        if not e.get('name', '').isascii():
            e['name'] = 'cube'
    add_bed(bb)
    if view:
        views(bb, view)
        return
    json.dump(bb, open(OUT_MODEL, 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    d = definition(bb)
    json.dump(d, open(OUT_DEF, 'w', encoding='utf-8'), indent=2, ensure_ascii=False)
    print('boxes', len(d['hitbox']['boxes']), 'bed', d['hull']['bed'])


if __name__ == '__main__':
    main()
