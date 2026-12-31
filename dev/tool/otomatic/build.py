"""OTOMATIC: takes the delivered model in, and refits the definition to it.

    python dev/tool/otomatic/build.py F:/AIModel/BBModels/otomatic_green.bbmodel [--views PNG]
    node dev/tool/import/boxes.js otomatic:vehicle      # then the hit boxes

The delivered file has a bone a wheel and one track link already. The one thing moved here is the tracking
radar's pedestal, which shares a group with its dish: only the dish nods, on its own hinge.

Nose is -z with no half turn on the root, so
    definition = (bb.x, bb.y, -bb.z) * SCALE / 16

Real: hull 7.26 m, 9.64 m gun forward, 3.35 m wide, 76/62 at 120 rpm, -5/+60 degrees.
"""
import json
import os
import sys
from concurrent.futures import ProcessPoolExecutor

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, '../../../common/src/main/resources')
MODEL = os.path.normpath(os.path.join(RES, 'assets/ashvehicles/bbmodel/entity/otomatic.bbmodel'))
DEFINITION = os.path.normpath(os.path.join(RES, 'data/ashvehicles/ashvehicles/vehicle/otomatic.json'))
sys.path.insert(0, os.path.join(HERE, '../livery'))
import bb as B  # noqa: E402

SCALE = 0.96
MUZZLE = -96.9
HINGE = [0.0, 62.4, 15.8]   # the dish's elevation axis, through the hexagonal hubs
EYE = [11.5, 54.0, -2.6]    # just ahead of the roof sight's glass


def at(p):
    return [round(v * SCALE / 16 + 0.0, 3) for v in (p[0], p[1], -p[2])]


def build(source):
    d = json.load(open(source, encoding='utf-8'))
    elements = {e['uuid']: e for e in d['elements']}
    groups = {g['uuid']: g for g in d['groups']}
    nodes = {}

    def index(node):
        nodes[groups[node['uuid']]['name']] = node
        for c in node['children']:
            if isinstance(c, dict):
                index(c)

    for n in d['outliner']:
        index(n)

    wheels = ['wheel_%s%d' % (side, i) for side in 'rl' for i in range(1, 10)]
    assert all(n in nodes for n in wheels + ['track_link', 'radar_search']), sorted(nodes)

    # The pedestal and the pillar stay on the turret; the head and the dish nod.
    radar = nodes['radar_track']
    still = [c for c in radar['children'] if elements[c]['from'][1] < 54.05 and elements[c]['to'][1] <= 62.0]
    assert len(still) == 5, len(still)
    radar['children'] = [c for c in radar['children'] if c not in still]
    nodes['turret']['children'] += still
    groups[radar['uuid']]['origin'] = HINGE

    d['name'] = 'otomatic'
    json.dump(d, open(MODEL, 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    return wheels, groups[nodes['turret']['uuid']]['origin'], groups[nodes['barrel']['uuid']]['origin']


def definition(wheels, ring, trunnion):
    d = json.load(open(DEFINITION, encoding='utf-8'))
    k = SCALE / 16
    d['hitbox'].update(width=3.4, height=3.0)
    d['model'] = {'scale': SCALE, 'bones': {'turret': 'turret', 'gun': 'barrel', 'mantlet': 'radar_track'},
                  'road_wheels': wheels, 'track': {'link': 'track_link'},
                  'propellers': ['radar_search'], 'propeller_axis': 'y'}
    d['suspension'].update(wheel_radius=round(5.2 * k, 3), contact_length=round(77.7 * k, 3),
                           contact_width=round(52.8 * k, 3))
    d['turret']['ring'] = at(ring)
    d['armament'].update(trunnion=at(trunnion), barrel_length=round((trunnion[2] - MUZZLE) * k, 3))
    d['camera']['cockpit'] = at(EYE)
    json.dump(d, open(DEFINITION, 'w', encoding='utf-8', newline='\n'), indent=2, ensure_ascii=False)
    print(d['model'], d['suspension'], d['turret'], d['armament'], d['camera'])


VIEWS = {'front': (35, -22), 'rear': (215, -25), 'side': (90, 0), 'top': (0, -89), 'ahead': (0, 0), 'raised': (60, -8)}


def view(name):
    m = B.Model(MODEL)
    for g in m.groups.values():
        if name == 'raised' and g['name'] in ('barrel', 'radar_track'):
            g['rotation'] = [60, 0, 0]
    return B.render(m, m.texture(), *VIEWS[name], scale=5, size=(900, 700), step=0.25, centre=(0, 38, -10))


if __name__ == '__main__':
    definition(*build(sys.argv[1]))
    if '--views' in sys.argv:
        with ProcessPoolExecutor(len(VIEWS)) as pool:
            drawn = list(pool.map(view, VIEWS))
        sheet = Image.new('RGB', (1800, 2100))
        for i, image in enumerate(drawn):
            sheet.paste(image, (i % 2 * 900, i // 2 * 700))
        sheet.save(sys.argv[sys.argv.index('--views') + 1])
