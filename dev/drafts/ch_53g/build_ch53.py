"""CH-53G: the downloaded Blockbench model made into a bundled airframe (geometry only; paint_ch53.py paints it).

    python build_ch53.py source.bbmodel out.bbmodel

What it does, in order:
  1. turn it round: the source was built nose to +z; bundled aircraft fly nose to -z (texture-guide 2.5). A half
     turn about y: x -> -x, z -> -z, element/group rotations (rx, ry, rz) -> (-rx, ry, -rz), faces north<->south and
     east<->west. Centred on the fuselage (x -4.66), the main rotor mast at z 0, the wheels' lowest point at -0.17
     units (-0.01 block at scale 0.94; dev/tool/gear/ground.py checks it).
  2. name the groups for what they are (nos = nose, korpys = body, shashi = gear, propeller = rotor ...), with the
     left/right taken from the sign of x after the turn, not from the Russian names.
  3. pivots: gear legs at the top of the strut (they were at the axle), the rotor on the mast's axis, the ramp on
     its hinge (front bottom edge). The two halves of the ramp become one group `ramp`.
  4. the cockpit's own seats, pedestal and instrument panel go (the F-22 template goes in their place,
     cockpit_ch53.py). The floor, the bulkhead and the shell stay.
  5. the crew doors slide open (aft, along the outside of the wall), and an MG3 is put in each door
     (gun_left / gun_left_barrel, gun_right / gun_right_barrel, built pointing forward and turned outboard by the
     barrel group as the UH-60's are).
  6. gear_up / gear_down: every leg folds forward (bbmodel rx +90 at the stowed end, keyframe x -90).
"""
import sys, json, uuid, copy, math
import numpy as np

XC, ZC, YB = -4.66, 4.16, 0.8 + 0.17

RENAME = {
    'stalion': 'ch53', 'korpys': 'body', 'korpys2': 'body2', 'nos': 'nose', 'nos2': 'nose2',
    'propeller': 'rotor', 'prop': 'tail_rotor', 'vozdyx': 'engine_left', 'vozdyx2': 'engine_right',
    'shashi': 'gear_left', 'shashi2': 'gear_right', 'shashi3': 'gear_nose', 'zakrylk': 'nose_fender',
    'koleso': 'wheel_l1', 'koleso2': 'wheel_l2', 'koleso3': 'wheel_r1', 'koleso4': 'wheel_r2',
    'koleso5': 'wheel_n1', 'koleso6': 'wheel_n2',
    'dver': 'door_left', 'dver2': 'door_right', 'steklo': 'windows_left', 'steklo2': 'windows_right',
}


def P(p):
    return [round(-(p[0] - XC), 5), round(p[1] - YB, 5), round(-(p[2] - ZC), 5)]


def R(r):
    return [(-r[0]) + 0.0, r[1] + 0.0, (-r[2]) + 0.0]


SW = {'north': 'south', 'south': 'north', 'east': 'west', 'west': 'east', 'up': 'up', 'down': 'down'}


def rot(r):
    rx, ry, rz = [math.radians(a) for a in r]
    cx, sx, cy, sy, cz, sz = math.cos(rx), math.sin(rx), math.cos(ry), math.sin(ry), math.cos(rz), math.sin(rz)
    Rx = np.array([[1, 0, 0], [0, cx, -sx], [0, sx, cx]])
    Ry = np.array([[cy, 0, sy], [0, 1, 0], [-sy, 0, cy]])
    Rz = np.array([[cz, -sz, 0], [sz, cz, 0], [0, 0, 1]])
    return Rz @ Ry @ Rx


def corners(e):
    (x1, y1, z1), (x2, y2, z2) = e['from'], e['to']
    C = np.array([[x, y, z] for x in (x1, x2) for y in (y1, y2) for z in (z1, z2)], float)
    o = np.array(e.get('origin', [0, 0, 0]), float)
    return (C - o) @ rot(e.get('rotation', [0, 0, 0])).T + o


def new_uuid():
    return str(uuid.uuid4())


def cube(name, frm, to, proto):
    e = {k: copy.deepcopy(v) for k, v in proto.items() if k not in ('uuid', 'rotation', 'faces')}
    e.update(name=name, uuid=new_uuid(), **{'from': [round(v, 4) for v in frm], 'to': [round(v, 4) for v in to]},
             origin=[round((a + b) / 2, 4) for a, b in zip(frm, to)], color=3)
    e['faces'] = {f: {'uv': [0, 0, 1, 1], 'texture': None} for f in ('north', 'east', 'south', 'west', 'up', 'down')}
    return e


def main(src, dst):
    d = json.load(open(src, encoding='utf-8'))
    # 1. turn round
    for e in d['elements']:
        a, b = P(e['from']), P(e['to'])
        e['from'] = [min(a[i], b[i]) for i in range(3)]
        e['to'] = [max(a[i], b[i]) for i in range(3)]
        if 'origin' in e:
            e['origin'] = P(e['origin'])
        if 'rotation' in e:
            e['rotation'] = R(e['rotation'])
        e['faces'] = {SW[k]: v for k, v in e['faces'].items()}
    for g in d['groups']:
        g['origin'] = P(g['origin'])
        if 'rotation' in g:
            g['rotation'] = R(g['rotation'])
    d['name'] = 'ch_53g'
    d['model_identifier'] = 'ch_53g'
    d['meta']['model_format'] = 'animated_entity_model'

    groups = {g['uuid']: g for g in d['groups']}
    byname = {}
    for g in d['groups']:
        g['name'] = RENAME.get(g['name'], g['name'])
        byname.setdefault(g['name'], g)
    els = {e['uuid']: e for e in d['elements']}

    # which group holds which element (outliner)
    owner = {}
    nodes = {}

    def walk(ns, parent):
        for n in ns:
            if isinstance(n, dict):
                nodes[groups[n['uuid']]['name']] = n
                walk(n.get('children', []), n)
            else:
                owner[n] = parent
    walk(d['outliner'], None)

    def group_els(name):
        out = []

        def rec(n):
            for c in n.get('children', []):
                if isinstance(c, dict):
                    rec(c)
                else:
                    out.append(els[c])
        rec(nodes[name])
        return out

    def centre_of(es):
        C = np.concatenate([corners(e) for e in es])
        return (C.min(0) + C.max(0)) / 2, C.min(0), C.max(0)

    # 3. pivots
    for leg in ('gear_left', 'gear_right', 'gear_nose'):
        strut = next(e for e in group_els(leg) if abs((e['to'][1] - e['from'][1]) - 10.2) < 0.2)
        C = corners(strut)
        c = C.mean(0)
        byname[leg]['origin'] = [round(c[0], 4), round(C[:, 1].max() - 0.2, 4), round(c[2], 4)]
    mast = next(e for e in group_els('rotor') if abs((e['to'][1] - e['from'][1]) - 17.9) < 0.2)
    c = corners(mast).mean(0)
    byname['rotor']['origin'] = [round(c[0], 4), byname['rotor']['origin'][1], round(c[2], 4)]
    # ramp: group2 and group3 become one group on the hinge
    halves = [nodes['group2'], nodes['group3']]
    kids = [c for h in halves for c in h['children']]
    _, lo, hi = centre_of([els[k] for k in kids])
    g2 = byname['group2']
    g2['name'] = 'ramp'
    g2['origin'] = [0.0, round(lo[1] + 0.1, 4), round(lo[2], 4)]
    halves[0]['children'] = kids
    root = d['outliner'][0]
    root['children'] = [c for c in root['children'] if not (isinstance(c, dict) and c['uuid'] == halves[1]['uuid'])]
    d['groups'] = [g for g in d['groups'] if g['uuid'] != halves[1]['uuid']]
    nodes['ramp'] = halves[0]

    # 4. the old cockpit interior
    gone = []
    for e in d['elements']:
        grp = groups[owner[e['uuid']]['uuid']]['name'] if owner.get(e['uuid']) else ''
        if grp not in ('body', 'body2'):
            continue
        C = corners(e)
        c = C.mean(0); size = np.subtract(e['to'], e['from'])
        if -100 < c[2] < -66 and abs(c[0]) < 15 and C[:, 1].min() > 16.4 and max(size) < 30:
            gone.append(e['uuid'])
    print('old interior:', len(gone), 'cubes')
    d['elements'] = [e for e in d['elements'] if e['uuid'] not in gone]

    def prune(ns):
        out = []
        for n in ns:
            if isinstance(n, dict):
                n['children'] = prune(n.get('children', []))
                out.append(n)
            elif n not in gone:
                out.append(n)
        return out
    d['outliner'] = prune(d['outliner'])

    # 5. doors slide aft along the outside of the wall; an MG3 in each doorway
    proto = next(iter(d['elements']))
    gun_groups = []
    for side, door in ((-1, 'door_left'), (1, 'door_right')):
        de = group_els(door)[0]
        C = corners(de)
        dz = C[:, 2].max() - C[:, 2].min() - 1.0
        dx = side * (C[:, 0].max() - C[:, 0].min())
        for k in ('from', 'to', 'origin'):
            de[k] = [de[k][0] + dx, de[k][1], de[k][2] + dz]
        byname[door]['origin'] = [byname[door]['origin'][0] + dx, byname[door]['origin'][1], byname[door]['origin'][2] + dz]
        zc = (C[:, 2].min() + C[:, 2].max()) / 2
        px, py, pz = side * 15.6, 34.0, zc
        tag = 'left' if side < 0 else 'right'
        g = lambda n, f, t: cube(n, [px + f[0], py + f[1], pz + f[2]], [px + t[0], py + t[1], pz + t[2]], proto)
        barrel = [
            g('receiver', (-0.6, -0.4, -3.0), (0.6, 1.6, 4.0)),
            g('jacket', (-0.5, 0.3, -15.0), (0.5, 1.3, -3.0)),
            g('muzzle', (-0.35, 0.45, -17.0), (0.35, 1.15, -15.0)),
            g('stock', (-0.5, -1.2, 4.0), (0.5, 1.0, 9.0)),
            g('grip', (-0.4, -2.4, 2.0), (0.4, -0.4, 3.2)),
            g('belt_box', (0.6, -2.4, -2.0), (2.6, 0.4, 1.0)),
            g('sight', (-0.15, 1.6, -1.0), (0.15, 2.2, -0.4)),
        ]
        post = [g('pintle', (-0.45, -9.5, -0.45), (0.45, -0.4, 0.45)),
                g('yoke', (-0.9, -0.9, -0.9), (0.9, -0.4, 0.9))]
        for e in barrel + post:
            d['elements'].append(e)
        gb = {'name': f'gun_{tag}_barrel', 'origin': [px, py, pz], 'rotation': [0, -90 * side, 0], 'color': 0,
              'uuid': new_uuid(), 'export': True, 'mirror_uv': False, 'isOpen': False, 'locked': False,
              'visibility': True, 'autouv': 0, 'selected': False}
        gt = dict(gb, name=f'gun_{tag}', rotation=[0, 0, 0], uuid=new_uuid())
        d['groups'] += [gt, gb]
        gun_groups.append({'uuid': gt['uuid'], 'isOpen': False,
                           'children': [e['uuid'] for e in post] + [{'uuid': gb['uuid'], 'isOpen': False,
                                                                     'children': [e['uuid'] for e in barrel]}]})
    d['outliner'][0]['children'] += gun_groups

    # 6. the gear cycle
    def frames(bone, a, b, t1):
        return {'name': bone, 'type': 'bone', 'keyframes': [
            {'channel': 'rotation', 'data_points': [{'x': str(a), 'y': '0', 'z': '0'}], 'uuid': new_uuid(), 'time': 0.0,
             'color': -1, 'interpolation': 'linear'},
            {'channel': 'rotation', 'data_points': [{'x': str(b), 'y': '0', 'z': '0'}], 'uuid': new_uuid(), 'time': t1,
             'color': -1, 'interpolation': 'linear'}]}
    legs = ('gear_nose', 'gear_left', 'gear_right')
    d['animations'] = [
        {'uuid': new_uuid(), 'name': 'gear_up', 'loop': 'hold', 'override': False, 'length': 1.0, 'snapping': 24,
         'animators': {byname[l]['uuid']: frames(l, 0, -90, 1.0) for l in legs}},
        {'uuid': new_uuid(), 'name': 'gear_down', 'loop': 'hold', 'override': False, 'length': 1.0, 'snapping': 24,
         'animators': {byname[l]['uuid']: frames(l, -90, 0, 1.0) for l in legs}},
    ]
    json.dump(d, open(dst, 'w', encoding='utf-8'), ensure_ascii=False)
    print('wrote', dst, len(d['elements']), 'cubes')


if __name__ == '__main__':
    main(*sys.argv[1:3])
