"""Bring the F:/AIModel models into the mod: bbmodel (gear animations added, modelled-in stores removed),
definition (cloned from the closest machine already in the mod), workbench recipe, names, and the entries the
seat and pylon tools need (spec.json, read by dev/tool/seats/crew.py and dev/tool/pylons/layouts.py).

    python dev/tool/import/build.py [id ...]      then boxes.js, dev/tool/gear, dev/tool/seats, dev/tool/pylons, dev/tool/mfd

Hit boxes are not written here (boxes.js does). The definitions of machines being updated are read from HEAD,
so a re-run replaces this script's own output instead of stacking on it.
"""
import copy, json, math, os, subprocess, sys, time

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
SRC = 'F:/AIModel/BBModels'
RES = os.path.join(REPO, 'common/src/main/resources')
DEFS = os.path.join(RES, 'data/ashvehicles/ashvehicles')
BB = os.path.join(RES, 'assets/ashvehicles/bbmodel/entity')

# Gear: how each leg folds -> (bbmodel axis, stowed angle). Only a start: dev/tool/gear/solve.py finds the angle.
IN = {'LGear': ('z', 90), 'RGear': ('z', -90)}
OUT = {'LGear': ('z', -90), 'RGear': ('z', 90)}
FWD = {'LGear': ('x', -90), 'RGear': ('x', -90)}
AFT = {'LGear': ('x', 90), 'RGear': ('x', 90)}
NOSE = {'FGear': ('x', -90)}
NOSE_AFT = {'FGear': ('x', 90)}
TAIL = {'BGear': ('x', 90)}


# id, source model, donor, English name, Japanese name, nation, real top speed km/h, empty mass kg, payload kg,
# real span m (rotor diameter for helicopters), guns, gear, seats, pylons per wing, extras
def m(src, donor, name, ja, nation, kmh, mass, payload, span, guns=(), gear=None, seats=1, pairs=0, **kw):
    return dict(src=src, donor=donor, name=name, ja=ja, nation=nation, kmh=kmh, mass=mass, payload=payload,
                span=span, guns=list(guns), gear=gear, seats=seats, pairs=pairs, **kw)


N, W = 'nose', 'wing'
NOSE_DOORS = {'FLGearHatch': -100, 'FRGearHatch': 100}   # make_italy.py hinges its doors at the outer edge
ALL_DOORS = {**NOSE_DOORS, 'LGearHatch': -95, 'RGearHatch': 95}
MACHINES = {
    # ---- model updates: physics stay, the model and everything measured from it change
    'adfx_02': m('adfx01_pixy', 'adfx_02', None, None, None, None, None, None, 15.9,
                 gear={**IN, **NOSE}, update=True),
    'ju_87d': m('ju87_splinter', 'ju_87d', None, None, None, None, None, None, 13.8, update=True, seats=2),
    'p_51': m('p51d_usaaf', 'p_51', None, None, None, None, None, None, 11.28, gear={**IN, **TAIL}, update=True),
    'yak_9': m('yak9_vvs', 'yak_9', None, None, None, None, None, None, 9.74, gear={**IN, **TAIL}, update=True),
    # built at 16 units to the metre, doors modelled shut (the angles open them)
    'f_16': m('f16_usaf', 'f_16', None, None, None, None, None, None, 10, gear={**FWD, **NOSE_AFT}, update=True, scale=1.0,
              doors={'LGearHatch': -110, 'RGearHatch': 110, 'FGearHatch': 95}, gun_at=[-0.8, 2.1, 1.6]),
    'f_2': m('f2a_jasdf', 'f_2', None, None, None, None, None, None, 11.1, gear={**FWD, **NOSE_AFT}, update=True, scale=1.0,
             doors={'LGearHatch': -70, 'RGearHatch': 70, 'FGearHatch': -95}, gun_at=[-0.8, 2.2, 2.0]),
    'f_15': m('f15ex_usaf', 'f_15', None, None, None, None, None, None, 13, gear={**FWD, **NOSE}, update=True, scale=1.0,
              seats=2, doors={'LGearHatch': 95, 'RGearHatch': -95, 'FLGearHatch': -100, 'FRGearHatch': 100},
              gun_at=[1.75, 2.65, 0.9]),
    # ---- propellers
    'a_1': m('a1_navy', 'p_51', 'A-1 Skyraider', 'A-1 スカイレイダー', 'us', 518, 5430, 3600, 15.25,
             [('m2browning', W)], {**IN, **TAIL}, pairs=4, centre=True),
    'a6m2': m('a6m2_green', 'p_51', 'A6M2 Zero', '零式艦上戦闘機二一型', 'jp', 533, 1680, 300, 12.0,
              [('shvak', W), ('mg3', N)], {**IN, **TAIL}, pairs=1, centre=True),
    'bf_109g': m('bf109g_yellow1', 'p_51', 'Bf 109 G', 'Bf 109 G', 'de', 640, 2250, 500, 9.92,
                 [('shvak', N), ('mg3', N)], {**OUT, **TAIL}, pairs=0, centre=True),
    'f4u': m('f4u_vf84', 'p_51', 'F4U-1A Corsair', 'F4U-1A コルセア', 'us', 671, 4100, 1800, 12.5,
             [('m2browning', W)], {**AFT, **TAIL}, pairs=2, centre=True),
    'spitfire': m('spitfire_raf', 'p_51', 'Spitfire', 'スピットファイア', 'gb', 594, 2300, 450, 11.23,
                  [('shvak', W), ('mg3', W)], {**OUT, **TAIL}, pairs=1, centre=True),
    # ---- jets
    'me_262': m('me262_jg7', 'mig_19s', 'Me 262', 'Me 262', 'de', 870, 3800, 1000, 12.6,
                [('bk_27', N)], {**IN, **NOSE}, pairs=2),
    'a_6': m('a6_navy', 'su_25', 'A-6 Intruder', 'A-6 イントルーダー', 'us', 1040, 12100, 8000, 16.15,
             [], {**FWD, **NOSE}, seats=2, pairs=2, centre=True),
    'f_111': m('f111e_sea', 'f_14', 'F-111E Aardvark', 'F-111E アードバーク', 'us', 2655, 21400, 14000, 19.2,
               [('m61', N)], {**FWD, **NOSE}, seats=2, pairs=3, sweep=True),
    'f_16xl': m('f16xl_nasa', 'f_16', 'F-16XL', 'F-16XL', 'us', 2145, 9980, 6800, 10.44,
                [('m61', N)], {**IN, **NOSE}, pairs=4, tips=True, centre=True),
    'j_20': m('j20_plaaf', 'su_57', 'J-20', 'J-20', 'cn', 2450, 19400, 11000, 13.01,
              [], {**FWD, **NOSE}, pairs=2, bay=6),
    'j_36': m('j36_splinter', 'su_57', 'J-36', 'J-36', 'cn', 2450, 30000, 14000, 24.0,
              [], {**FWD, **NOSE}, seats=2, pairs=0, bay=8),
    'kfir': m('kfir_israel', 'f_16', 'IAI Kfir', 'クフィル', 'il', 2440, 7285, 6000, 8.22,
              [('gsh_30_1', N)], {**IN, **NOSE}, pairs=2, centre=True),
    'mirage_2000': m('mirage2000_armee', 'f_16', 'Mirage 2000', 'ミラージュ2000', 'fr', 2336, 7500, 6300, 9.13,
                     [('gsh_30_1', N)], {**IN, **NOSE}, pairs=3, centre=True),
    'rafale': m('rafale_armee', 'eurofighter', 'Rafale', 'ラファール', 'fr', 1912, 10300, 9500, 10.9,
                [('gsh_30_1', N)], {**FWD, **NOSE}, pairs=4, tips=True, centre=True),
    'sr_71': m('sr71_usaf', 'mig_31', 'SR-71 Blackbird', 'SR-71 ブラックバード', 'us', 3540, 30600, 1600, 16.94,
               [], {**IN, **NOSE}, seats=2),
    'sr_72': m('sr72_concept', 'mig_31', 'SR-72', 'SR-72', 'us', 3900, 30000, 4000, 18.0,
               [], {**IN, **NOSE}, bay=4),
    'su_24': m('su24_russia', 'f_14', 'Su-24', 'Su-24', 'ru', 1654, 22300, 8000, 17.64,
               [('gsh_6_23', N)], {**FWD, **NOSE}, seats=2, pairs=3, sweep=True, centre=True),
    'mig_23': m('mig23_vvs', 'f_14', 'MiG-23ML', 'MiG-23ML', 'ru', 2500, 10200, 3000, 13.97,
                [('gsh_6_23', N)], {**IN, **NOSE}, pairs=2, sweep=True, travel=56, centre=True),
    'mig_35': m('mig35_russia', 'mig_29', 'MiG-35', 'MiG-35', 'ru', 2100, 11000, 6500, 12.0,
                [('gsh_30_1', N)], {**IN, 'FGear': ('x', 90)}, seats=2, pairs=4, centre=True,
                gun_at=[-1.2, 2.0, 3.2]),   # the left wing root
    'su_47': m('su47_berkut', 'su_27', 'Su-47 Berkut', 'Su-47 ベールクト', 'ru', 2500, 16380, 8000, 16.7,
               [('gsh_30_1', N)], {**FWD, **NOSE}, pairs=3, tips=True, centre=True),
    'su_75': m('su75_digital', 'su_57', 'Su-75 Checkmate', 'Su-75 チェックメイト', 'ru', 2200, 11000, 7400, 11.3,
               [('gsh_30_1', N)], {**IN, **NOSE}, pairs=2, bay=4, pan=(0.0, 53.0, -100.0)),
    'tornado': m('tornado_gulf', 'f_14', 'Tornado IDS', 'トーネード IDS', 'gb', 2400, 13890, 9000, 13.91,
                 [('bk_27', N)], {**FWD, **NOSE}, seats=2, pairs=2, sweep=True, centre=True),
    # ---- Italy (F:/AIModel/tools/make_italy.py; gun muzzles read from there)
    'c_202': m('c202_regia', 'p_51', 'C.202 Folgore', 'C.202 フォルゴーレ', 'it', 600, 2491, 320, 10.58,
               [('m2browning', N)], {**IN, **TAIL}, pairs=1,
               guns_at={'m2browning': [[-0.13, 2.4, 2.2], [0.13, 2.4, 2.2]]}),
    'g_55': m('g55_ami', 'p_51', 'G.55 Centauro', 'G.55 チェンタウロ', 'it', 623, 2630, 320, 11.85,
              [('shvak', N), ('m2browning', N)], {**IN, **TAIL}, pairs=1,
              guns_at={'shvak': [[0, 1.91, 3.4], [-1.95, 1.43, 1.5], [1.95, 1.43, 1.5]],
                       'm2browning': [[-0.14, 2.4, 2.5], [0.14, 2.4, 2.5]]}),
    'cr_42': m('cr42_regia', 'p_51', 'CR.42 Falco', 'CR.42 ファルコ', 'it', 441, 1782, 200, 9.70,
               [('m2browning', N)], pairs=1, guns_at={'m2browning': [[-0.16, 2.45, 1.7], [0.16, 2.45, 1.7]]}),
    'sm_79': m('sm79_regia', 'p_51', 'SM.79 Sparviero', 'SM.79 スパルヴィエロ', 'it', 460, 7700, 1200, 21.2,
               [('m2browning', N)], {**AFT, **TAIL}, seats=2, pairs=0, centre=True, bay=4,
               guns_at={'m2browning': [[0, 4.47, 1.6]]}),
    'g_91': m('g91_ami', 'su_25', 'G.91R', 'G.91R', 'it', 1075, 3100, 680, 8.56,
              [('m2browning', N)], {**IN, **NOSE}, pairs=2, doors=NOSE_DOORS,
              guns_at={'m2browning': [[x, y, 3.5] for x in (-0.64, 0.64) for y in (1.72, 1.5)]}),
    'mb_339': m('mb339_frecce', 'su_25', 'MB-339', 'MB-339', 'it', 898, 3125, 1815, 10.86,
                [], {**IN, **NOSE}, seats=2, pairs=3, doors=NOSE_DOORS, pans=[(0, 24.0, -48.8), (0, 28.7, -25.5)]),
    'amx': m('amx_ami', 'su_25', 'AMX Ghibli', 'AMX ギブリ', 'it', 1053, 6700, 3800, 8.87,
             [('m61', N)], {**FWD, **NOSE}, pairs=2, tips=True, centre=True, doors=ALL_DOORS, guns_at={'m61': [[-0.53, 1.29, 4.7]]}),
    'm_346': m('m346_ami', 'su_25', 'M-346 Master', 'M-346 マスター', 'it', 1090, 4900, 3000, 9.72,
               [], {**FWD, **NOSE}, seats=2, pairs=3, centre=True, doors=ALL_DOORS, pans=[(0, 21.3, -47.3), (0, 29.5, -27.3)]),
    # ---- helicopters
    'a_129': m('a129_ei', 'ah-64', 'A129 Mangusta', 'A129 マングスタ', 'it', 278, 2530, 1200, 11.9,
               [('m230', N)], seats=2, pairs=2, heli=True, guns_at={'m230': [[0, 0.48, 5.6]]},
               pans=[(0, 15.4, -40.5), (0, 26.6, -23.7)]),
    'ch_47': m('ch47d_army', 'ch_53g', 'CH-47D Chinook', 'CH-47D チヌーク', 'us', 298, 10185, 10900, 18.29,
               seats=2, heli=True),
    'ka_52': m('ka52_russia', 'ah-64', 'Ka-52 Alligator', 'Ka-52 アリゲーター', 'ru', 300, 7700, 2000, 14.5,
               [('m230', N)], {**AFT, **NOSE}, seats=2, pairs=2, heli=True),
    'mh_6': m('ah6_soar', 'mh_6', 'MH-6 Little Bird', 'MH-6 リトルバード', 'us', 282, 720, 700, 8.33,
              [('m134', W)], seats=2, heli=True, update=True),
    'ah_1s': m('ah1s_jgsdf', 'ah-64', 'AH-1S Cobra', 'AH-1S コブラ', 'jp', 228, 2993, 1500, 13.4,
               [('m61', N)], seats=2, pairs=2, heli=True, scale=1.0, guns_at={'m61': [[0, 0.5, 4.7]]}),
}


# Figures per machine: thrust (blocks/tick2; 0 for rotors), pitch and roll rate, max g, health, cost,
# radar reach km (0 none), radar cross-section. Judged from the real aircraft against the machines already in.
PERF = {
    'a_1': (0.0128, 1.05, 2.4, 6, 260, 120, 0, 1.2), 'a6m2': (0.0130, 1.5, 3.2, 7, 140, 80, 0, 0.6),
    'bf_109g': (0.0138, 1.25, 2.6, 7.5, 180, 100, 0, 0.6), 'f4u': (0.0140, 1.15, 3.0, 8, 240, 130, 0, 0.9),
    'spitfire': (0.0135, 1.4, 3.2, 8, 180, 100, 0, 0.6), 'me_262': (0.0125, 0.95, 2.4, 6, 220, 160, 0, 0.8),
    'a_6': (0.0110, 1.0, 2.8, 6.5, 300, 240, 80, 1.6), 'f_111': (0.0185, 0.95, 2.7, 6.5, 330, 280, 110, 1.3),
    'f_16xl': (0.0215, 1.35, 4.6, 9, 270, 270, 100, 1.1), 'j_20': (0.0240, 1.2, 4.4, 9, 320, 380, 200, 0.12),
    'j_36': (0.0250, 0.95, 3.0, 6, 420, 500, 250, 0.08), 'kfir': (0.0205, 1.25, 4.4, 8, 230, 170, 60, 0.9),
    'mirage_2000': (0.0215, 1.35, 5.0, 9, 250, 240, 90, 0.8), 'rafale': (0.0250, 1.45, 5.3, 9, 270, 340, 150, 0.35),
    'sr_71': (0.0225, 0.6, 1.8, 3, 300, 350, 0, 0.3), 'sr_72': (0.0270, 0.65, 1.8, 3.5, 320, 420, 0, 0.15),
    'su_24': (0.0170, 0.95, 2.7, 6, 320, 270, 70, 1.6), 'su_47': (0.0235, 1.45, 4.6, 9, 300, 320, 160, 0.5),
    'mig_23': (0.0210, 1.1, 3.4, 7.5, 260, 210, 70, 1.1),
    'mig_35': (0.0235, 1.35, 4.6, 9, 280, 310, 160, 0.6),
    'su_75': (0.0235, 1.25, 4.6, 8, 260, 300, 160, 0.15), 'tornado': (0.0180, 1.05, 3.3, 7, 300, 260, 90, 1.2),
    'ch_47': (0, 0.8, 2.8, 3, 380, 280, 0, 2.4), 'ka_52': (0, 1.25, 5.2, 3.5, 250, 260, 20, 1.2),
    'mh_6': (0, 1.5, 6.2, 3.5, 110, 80, 0, 0.5),
    'c_202': (0.0133, 1.35, 3.0, 7.5, 170, 90, 0, 0.6), 'g_55': (0.0138, 1.25, 2.7, 7.5, 190, 110, 0, 0.7),
    'cr_42': (0.0112, 1.6, 3.0, 7, 140, 60, 0, 0.8), 'sm_79': (0.0105, 0.75, 1.5, 4, 320, 140, 0, 2.2),
    'g_91': (0.0125, 1.2, 3.4, 8, 200, 140, 0, 0.7), 'mb_339': (0.0110, 1.2, 3.2, 8, 180, 120, 0, 0.7),
    'amx': (0.0130, 1.1, 3.6, 8, 240, 210, 60, 0.9), 'm_346': (0.0140, 1.35, 4.2, 8, 220, 230, 90, 0.8),
    'ah_1s': (0, 1.3, 5.2, 3.5, 200, 180, 0, 1.0),
    'a_129': (0, 1.35, 5.5, 3.5, 200, 200, 0, 0.8),
}

# The smallest enlargement over real size at which the pilot fits (dev/tool/import/sizes.py).
_SIZES = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'sizes.json')
SIZES = json.load(open(_SIZES)) if os.path.exists(_SIZES) else {}


def load(path):
    with open(path, encoding='utf-8') as f:
        return json.load(f)


def head(rel):
    return json.loads(subprocess.check_output(['git', 'show', 'HEAD:' + rel], cwd=REPO).decode('utf-8'))


def definition(aid):
    return head(f'common/src/main/resources/data/ashvehicles/ashvehicles/aircraft/{aid}.json')


def dump(path, data, compact=False):
    text = json.dumps(data, ensure_ascii=False, **({'separators': (',', ':')} if compact else {'indent': 2}))
    for attempt in range(20):   # an IDE or indexer holds these files for a moment (EINVAL on Windows)
        try:
            with open(path, 'w', encoding='utf-8', newline='\n') as f:
                f.write(text + ('' if compact else '\n'))
            return
        except OSError:
            if attempt == 19:
                raise
            time.sleep(0.5)


class Model:
    def __init__(self, bb):
        self.bb = bb
        self.groups = {g['uuid']: g for g in bb.get('groups', [])}
        self.elements = {e['uuid']: e for e in bb['elements']}
        self.nodes = {}

        def walk(node):
            if isinstance(node, dict):
                g = {**self.groups.get(node.get('uuid'), {}), **node}
                self.nodes[g['name']] = g
                for c in g.get('children', []):
                    walk(c)
        for n in bb['outliner']:
            walk(n)

    def cubes(self, names=None):
        def under(node):
            for c in node.get('children', []):
                if isinstance(c, str):
                    if c in self.elements:
                        yield self.elements[c]
                else:
                    yield from under({**self.groups.get(c.get('uuid'), {}), **c})
        if names is None:
            return [e for e in self.elements.values() if 'from' in e]
        return [e for n in names if n in self.nodes for e in under(self.nodes[n]) if 'from' in e]

    def box(self, names=None):
        c = self.cubes(names)
        return ([min(e['from'][i] for e in c) for i in range(3)], [max(e['to'][i] for e in c) for i in range(3)])

    def pans(self):
        """Centres of the seat pans: the lowest cube of each `seat` (turned about its origin)."""
        found = []
        for e in self.cubes():
            if e.get('name') != 'seat':
                continue
            o = e.get('origin', [0, 0, 0])
            p = [(e['from'][i] + e['to'][i]) / 2 - o[i] for i in range(3)]
            for axis, angle in enumerate(e.get('rotation', [0, 0, 0])):   # X, then Y, then Z
                a, b = [(1, 2), (2, 0), (0, 1)][axis]
                c, n = math.cos(math.radians(angle)), math.sin(math.radians(angle))
                p[a], p[b] = c * p[a] - n * p[b], n * p[a] + c * p[b]
            found.append([p[i] + o[i] for i in range(3)])
        if not found:
            return []
        floor = min(c[1] for c in found)
        pans = {}
        for c in found:
            if c[1] < floor + 6:
                pans.setdefault((round(c[0] / 6), round(c[2] / 6)), c)
        return list(pans.values())

    def remove(self, names):
        gone = {e['uuid'] for e in self.cubes(names)}
        uuids = {self.nodes[n]['uuid'] for n in names if n in self.nodes}
        self.bb['elements'] = [e for e in self.bb['elements'] if e['uuid'] not in gone]

        def prune(nodes):
            return [n if isinstance(n, str) else {**n, 'children': prune(n.get('children', []))}
                    for n in nodes if not (n in gone if isinstance(n, str) else n.get('uuid') in uuids)]
        self.bb['outliner'] = prune(self.bb['outliner'])
        if 'groups' in self.bb:
            self.bb['groups'] = [g for g in self.bb['groups'] if g['uuid'] not in uuids]
        for n in names:
            self.nodes.pop(n, None)


STORES = ['LTank', 'RTank', 'CTank', 'CBomb', 'LBomb', 'RBomb', 'LMissile', 'RMissile']


def shut_doors(model):
    """Open angles of hinged gear doors modelled shut: the free edge swings down, about z."""
    on_legs = {e['uuid'] for e in model.cubes(['LGear', 'RGear', 'FGear', 'BGear'])}
    out = {}
    for name, node in model.nodes.items():
        cubes = model.cubes([name]) if 'GearHatch' in name else []
        o = node.get('origin', [0, 0, 0])
        if not cubes or not any(o) or all(e['uuid'] in on_legs for e in cubes):
            continue
        dx, dy = (sum((e['from'][i] + e['to'][i]) / 2 for e in cubes) / len(cubes) - o[i] for i in (0, 1))
        if abs(dx) > abs(dy):
            out[name] = -100 if dx > 0 else 100
    return out


def keep_legs(new, old, end):
    """The leg angles already solved for this machine (dev/tool/gear) survive a redrawn model."""
    solved = {(a['name'], an['name']): an['keyframes'] for a in old.get('animations', [])
              for an in a['animators'].values() if 'Hatch' not in an['name'] and 'door' not in an['name']}
    for a in new:
        for an in a['animators'].values():
            keys = [k for k in solved.get((a['name'], an['name']), []) if k['channel'] != 'scale']
            if not keys or 'Hatch' in an['name']:
                continue
            up = a['name'] == 'gear_up'
            lo, hi = min(k['time'] for k in keys), max(k['time'] for k in keys)
            a0, a1 = (0.0, end) if up else (1.0 - end, 1.0)
            an['keyframes'] = [{**k, 'time': round(a0 + (k['time'] - lo) / ((hi - lo) or 1) * (a1 - a0), 3)}
                               for k in keys]


def animations(model, gear, hinged):
    """gear_up folds the legs and shrinks the doors away; gear_down is the same backwards.
    `hinged` doors (modelled shut: bone -> open angle about z) swing shut behind the legs instead."""
    legs = {n: v for n, v in gear.items() if n in model.nodes}
    doors = [n for n in model.nodes if 'GearHatch' in n]
    out = []
    for name in ('gear_up', 'gear_down'):
        animators = {}

        def frames(bone, channel, a, b, start=0.0, end=1.0):
            ends = (a, b) if name == 'gear_up' else (b, a)
            times = (start, end) if name == 'gear_up' else (round(1 - end, 3), round(1 - start, 3))
            animators[model.nodes[bone]['uuid']] = {'name': bone, 'type': 'bone', 'keyframes': [
                {'channel': channel, 'time': t, 'interpolation': 'linear',
                 'uuid': f'{name}-{bone}-{int(t * 10)}',
                 'data_points': [{k: str(v) for k, v in zip('xyz', value)}]}
                for t, value in ([(0.0, ends[0])] if times[0] > 0 else []) + list(zip(times, ends))]}

        for bone, (axis, angle) in legs.items():
            frames(bone, 'rotation', [0, 0, 0], [angle if axis == k else 0 for k in 'xyz'],
                   end=0.7 if hinged else 1.0)
        for bone in doors:
            if bone in hinged:
                frames(bone, 'rotation', [0, 0, hinged[bone]], [0, 0, 0], start=0.7)
            else:
                frames(bone, 'scale', [1, 1, 1], [0.01, 0.01, 0.01])
        out.append({'uuid': f'{name}-animation', 'name': name, 'loop': 'hold', 'length': 1.0, 'snapping': 24,
                    'animators': animators})
    return out if legs else []


ROLES = {'elevator_left': ['BLFlap'], 'elevator_right': ['BRFlap'], 'nose_gear': ['FGear', 'BGear'],
         'left_gear': ['LGear'], 'right_gear': ['RGear'], 'nose_gear_door': ['FLGearHatch', 'FGearHatch'],
         'left_gear_door': ['LGearHatch'], 'right_gear_door': ['RGearHatch'], 'ramp': ['Ramp'],
         'bay_left': ['WeaponBayLHatch'], 'bay_right': ['WeaponBayRHatch'],
         'bay_left_2': ['LWeaponBayHatch'], 'bay_right_2': ['RWeaponBayHatch']}


def bones(model, spec):
    has = model.nodes.__contains__
    out = {role: n for role, names in ROLES.items() for n in [next(filter(has, names), None)] if n}
    for side, s in (('left', 'L'), ('right', 'R')):
        flap, aileron = s + 'Flap', s + 'Aileron'
        if has(aileron):
            out['aileron_' + side] = aileron
            if has(flap):
                out['flap_' + side] = flap
        elif has(flap):
            out['aileron_' + side] = flap
        if has(f'VB{s}Flap'):
            out['rudder_' + side] = f'VB{s}Flap'
        if spec.get('sweep') and has(s + 'Wing'):
            out['wing_' + side] = s + 'Wing'
    if has('VBFlap'):
        out['rudder'] = 'VBFlap'
    if spec.get('heli'):
        for role, names in (('rotor', ['Rotor', 'FRotor']), ('tail_rotor', ['TailRotor'])):
            n = next(filter(has, names), None)
            if n:
                out[role] = n
        for k in ('nose_gear', 'left_gear', 'right_gear'):
            if not spec['gear']:
                out.pop(k, None)
    return out


def gun_ammunition():
    """What each gun is fed in the definitions that already carry it."""
    found = {}
    for f in os.listdir(os.path.join(DEFS, 'aircraft')):
        for h in load(os.path.join(DEFS, 'aircraft', f)).get('hardpoints', []):
            if h.get('fixed') and h.get('ammunition'):
                found.setdefault(h['fixed'].split(':')[1], h['ammunition'])
    return found


def build(aid, spec, ammo):
    model = Model(load(f'{SRC}/{spec["src"]}.bbmodel'))
    model.remove([n for n in STORES if n in model.nodes])
    gear = spec['gear'] or {}
    hinged = {**shut_doors(model), **spec.get('doors', {})}
    model.bb['animations'] = animations(model, gear, hinged)
    if os.path.exists(f'{BB}/{aid}.bbmodel'):
        keep_legs(model.bb['animations'], load(f'{BB}/{aid}.bbmodel'), 0.7 if hinged else 1.0)

    lo, hi = model.box()
    heli = spec.get('heli')
    real_span = spec['span']
    spec = dict(spec, span=round(real_span * SIZES.get(aid, 1.0), 3))   # drawn size; physics keep the real span
    scale = spec.get('scale') or round(spec['span'] / ((hi[0] - lo[0]) / 16.0), 3)
    s = scale / 16.0

    def mp(x, y, z):
        return [round(x * s, 3), round(y * s, 3), round(-z * s, 3)]

    donor = definition(spec['donor'])
    d = copy.deepcopy(donor)
    update = spec.get('update')
    d['model'] = {k: v for k, v in d['model'].items() if k in ('bay_travel', 'bay_cycle_ticks')}
    d['model'].update(scale=scale, bones=bones(model, spec))
    if 'Propeller' in model.nodes:
        d['model']['propellers'] = [n for n in model.nodes if n.startswith('Propeller')]
    if 'BRotor' in model.nodes:
        d['model'].update(propellers=['BRotor'], propeller_axis='y')
    if aid == 'adfx_02':   # the canards are its forward control surfaces, as on the old model
        d['model']['bones'].update(elevator_left='LCanard', elevator_right='RCanard')

    half = spec['span'] / 2
    wing = model.box(['LWing']) if 'LWing' in model.nodes else model.box(['wing_L']) if 'wing_L' in model.nodes else None
    wing_y = (wing[0][1] + wing[1][1]) / 2 if wing else hi[1] * 0.4
    wing_front = wing[0][2] if wing else 0.0
    body_y = (lo[1] + hi[1]) * 0.4

    if not update:
        w, e = d['wing'], d['engine']
        speed = round(60.24 * spec['kmh'] ** 0.35 / 72, 3)
        ratio = e['max_thrust'] / (w['drag'] * w['max_speed'] ** 2) if e['max_thrust'] else 0
        thrust, pitch, roll, max_g, health, cost, radar_km, rcs = PERF[aid]
        w.update(max_speed=speed)
        if ratio:   # the donor's balance of thrust and drag at top speed, with this machine's thrust
            e['max_thrust'] = thrust
            w['drag'] = round(thrust / (ratio * speed ** 2), 6)
        if not spec.get('sweep'):
            w.pop('sweep', None)
        elif 'travel' in spec:
            w['sweep']['travel'] = spec['travel']
        a = d['airframe']
        a.update(nation=spec['nation'], mass=spec['mass'], payload=spec['payload'])
        a.pop('hold', None)
        a.update(max_g=max_g, health=health, cost=cost)
        d['handling'].update(pitch_rate=pitch, roll_rate=roll)
        d.setdefault('radar', {})['range'] = radar_km * 1000
        d['signature']['radar'] = rcs
    d['wing']['span'] = real_span

    # ---- seats: a first guess from the cockpit cubes; dev/tool/seats/place.py measures them
    cockpit = model.box(['cockpit']) if 'cockpit' in model.nodes else None
    if cockpit:
        (cx0, cy0, cz0), (cx1, cy1, cz1) = cockpit
    else:   # su75 has no cockpit group: under the top of the nose
        cz0 = lo[2] + (hi[2] - lo[2]) * 0.22
        cz1, cy1, cx0, cx1 = cz0 + 30, hi[1] * 0.6, -8, 8
    side_by_side = aid in ('a_6', 'f_111', 'su_24', 'ka_52', 'mh_6', 'ch_47', 'sm_79')
    eyes = []
    for i in range(spec['seats']):
        x, z = 0.0, (cz0 + cz1) / 2
        if spec['seats'] == 2 and side_by_side:
            x = (cx1 - cx0) / 4 * (-1 if i == 0 else 1)
        elif spec['seats'] == 2:
            z = cz0 + (cz1 - cz0) * (0.3 if i == 0 else 0.75)
        eyes.append(mp(x, cy1 - 4, z))
    pans = [spec['pan']] if 'pan' in spec else spec.get('pans') or model.pans()
    if len(pans) >= spec['seats']:   # the model's own seats: the rider sits on the pan, not over the panel
        pans = sorted(pans, key=lambda c: c[2])[:spec['seats']]
        if side_by_side:
            pans.sort(key=lambda c: c[0])
        eyes = [mp(x, y + 1.3 / s, z) for x, y, z in pans]
    seats = [{'pos': [e[0], round(e[1] - 1.3, 3), e[2]], 'eye': e} for e in eyes]
    if aid == 'ch_47':
        cabin = model.box(['body'])
        for z in (-3.0, -1.8, -0.6, 0.6, 1.8, 3.0):
            for x in (-0.8, 0.8):
                seats.append({'pos': [x, 0.9, z], 'eye': [x, 2.1, z]})
        d['airframe']['hold'] = {'anchor': [0.0, 1.2, -0.3], 'size': [2.3, 2.0, 9.0]}
    d['airframe']['seats'] = seats
    d['camera'] = {'pos': donor['camera']['pos'], 'cockpit': eyes[0]}

    # ---- guns (stations are dev/tool/pylons' work)
    if update:
        hardpoints = [h for h in donor['hardpoints'] if not h.get('fixed')]
        names = [h['fixed'].split(':')[1] for h in donor['hardpoints'] if h.get('fixed')]
        where = {'adfx_02': [('m61', N), ('tls', 'top')], 'ju_87d': [('mg3', W), ('mg3', W)],
                 'p_51': [('m2browning', W), ('m2browning', W)], 'yak_9': [('shvak', N), ('ubs', N), ('ubs', N)]}
        old = [h for h in donor['hardpoints'] if h.get('fixed')]
        counts = {}
        for h, name in zip(old, names):
            if 'gun_at' in spec:
                hardpoints.append({**h, 'pos': spec['gun_at']})
                continue
            place = 'top' if name == 'tls' else W if abs(h['pos'][0]) > 1 else N
            h = dict(h)
            i = counts[place] = counts.get(place, -1) + 1
            if place == W:
                h['pos'] = [round((-1) ** (i + 1) * half * 0.3, 3), *mp(0, wing_y, wing_front)[1:]]
            elif place == N:
                h['pos'] = [[0.0, -0.2, 0.2][i % 3], mp(0, body_y + 8, 0)[1], round(mp(0, 0, lo[2])[2] - 1.0, 3)]
            else:
                h['pos'] = [0.0, mp(0, hi[1] * 0.75, 0)[1], 0.0]
            hardpoints.append(h)
        for h in hardpoints:
            h.pop('internal', None) if h.get('fixed') else None
    else:
        hardpoints = []
        for gun, place in spec['guns']:
            entry = {'fixed': 'ashvehicles:' + gun}
            if gun in ammo:
                entry['ammunition'] = ammo[gun]
            if gun in spec.get('guns_at', {}):   # metres from the model's middle, forward positive
                k = SIZES.get(aid, 1.0)
                for i, at in enumerate(spec['guns_at'][gun]):
                    hardpoints.append(dict(name=f'gun_{gun}' + (f'_{i + 1}' if i else ''),
                                           pos=[round(v * k, 3) for v in at], **entry))
            elif place == W:
                for side, sign in (('left', -1), ('right', 1)):
                    hardpoints.append(dict(name=f'{gun}_{side}', pos=[round(sign * half * 0.3, 3),
                                           *mp(0, wing_y, wing_front)[1:]], **entry))
            else:
                x = 0.25 * len(hardpoints)
                hardpoints.append(dict(name=f'gun_{gun}', pos=spec.get('gun_at') or [x, mp(0, body_y, 0)[1],
                                       round(mp(0, 0, lo[2])[2] * 0.8, 3)], **entry))
        if spec.get('bay'):
            bay = model.box(['WeaponBay']) if 'WeaponBay' in model.nodes and model.cubes(['WeaponBay']) else None
            y = (bay[0][1] + bay[1][1]) / 2 if bay else body_y - 4
            z = -(bay[0][2] + bay[1][2]) / 2 * s if bay else 0.0
            for i in range(spec['bay']):
                row, side = divmod(i, 2)
                hardpoints.append({'name': f'bay{row + 1}_{"left" if side == 0 else "right"}',
                                   'pos': [(-1) ** (side + 1) * (0.35 + 0.55 * (row // 2)), mp(0, y, 0)[1],
                                           round(z + (0.8 if row % 2 == 0 else -0.8), 3)],
                                   'internal': True, 'kind': 'weapon'})
    d['hardpoints'] = hardpoints
    if not update or 'stations' in d:
        d.pop('stations', None)

    # ---- gear
    g = d.get('landing_gear')
    if g is not None:
        g.pop('ground_stance', None)
        g.pop('stance_pivot', None)
        if not spec['gear']:
            g.update(retractable=False, drag_penalty=0)
        elif not update:
            g.pop('retractable', None)
            g.update(drag_penalty=0.6)

    d['hitbox']['boxes'] = []
    if not update:
        length = (hi[2] - lo[2]) * s
        d['hitbox'].update(width=round(min(7, max(2.5, spec['span'] * 0.4)), 2),
                           height=round(min(5, max(2.0, hi[1] * s * 0.8)), 2))
        d['camera']['pos'] = [0.0, round(hi[1] * s * 0.9, 1), round(-length * 0.95, 1)]

    dump(f'{BB}/{aid}.bbmodel', model.bb, compact=True)
    dump(f'{DEFS}/aircraft/{aid}.json', d)


def recipe(aid, spec):
    src = load(f'{RES}/data/ashvehicles/recipe/{spec["donor"]}.json')
    src['result']['id'] = 'ashvehicles:' + aid
    dump(f'{RES}/data/ashvehicles/recipe/{aid}.json', src)


def names(new):
    for lang, key in (('en_us', 'name'), ('ja_jp', 'ja')):
        path = f'{RES}/assets/ashvehicles/lang/{lang}.json'
        data = load(path)
        for aid, spec in new.items():
            for kind in ('entity', 'item'):
                data[f'{kind}.ashvehicles.{aid}'] = spec[key]
        dump(path, data)


if __name__ == '__main__':
    ids = sys.argv[1:] or list(MACHINES)
    ammo = gun_ammunition()
    for aid in ids:
        build(aid, MACHINES[aid], ammo)
        if not MACHINES[aid].get('update'):
            recipe(aid, MACHINES[aid])
        print(aid)
    names({k: v for k, v in MACHINES.items() if k in ids and not v.get('update')})
    # read by crew.py and layouts.py
    dump(os.path.join(os.path.dirname(__file__), 'spec.json'),
         {k: {f: (round(v['span'] * SIZES.get(k, 1.0), 3) if f == 'span' else v.get(f))
              for f in ('seats', 'pairs', 'span', 'tips', 'centre', 'update', 'heli')}
          for k, v in MACHINES.items()})
