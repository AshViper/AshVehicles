"""Writes the weapons that come from F:/AIModel/BBModels/Weapons: model, definition, recipe and names.

    python dev/tool/weapons/build.py

Running it again overwrites those files, so change the numbers here, not in the JSON.
Missile motor and drag are solved by dev/tool/ranges/apply.py (its MISSILES table holds the real ranges).
"""
import json
import os
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.join(HERE, '..', '..', '..')
sys.path.insert(0, os.path.join(HERE, '..', 'ranges'))
import apply  # noqa: E402

RES = os.path.join(ROOT, 'common', 'src', 'main', 'resources')
DATA = os.path.join(RES, 'data', 'ashvehicles')
MODELS = os.path.join(RES, 'assets', 'ashvehicles', 'bbmodel', 'weapon')
LANG = os.path.join(RES, 'assets', 'ashvehicles', 'lang')
SOURCE = 'F:/AIModel/BBModels/Weapons'

# source file -> id of a weapon that already exists and only gets the new model
REPLACED = {'b8m1': 's8_pod', 'kh25ml': 'kh25', 'type81': 'type81sam', 'bgm71_tow': 'tow',
            '57e6': '57e6', 'mo_1_01_04': 'mo_1_01', 'hrim2': 'grim_2_missile'}
SOURCE_NAME = {'ataka': 'ataka_9m120', 'fab1500': 'fab_1500m54', 'fab3000': 'fab_3000m54',
               'fritzx': 'fritz_x', 'irist': 'iris_t'}

# id: name, nation, kg, damage, explosion, blast, top speed (blocks/tick), turn (deg/tick), seeker
# German wartime stores are "de-ww2" so that the modern German airframes' presets do not reach for them.
MISSILES = {
    'agm65':   ('AGM-65 Maverick', 'us', 210, 300, 4.5, 0, 16.0, 4.5, 'radar'),
    'agm84':   ('AGM-84 Harpoon', 'us', 690, 600, 9.0, 450, 14.0, 2.5, 'radar'),
    'agm86':   ('AGM-86C CALCM', 'us', 1950, 700, 10.0, 700, 12.0, 2.0, 'radar'),
    'agm88':   ('AGM-88 HARM', 'us', 360, 220, 4.5, 0, 34.0, 4.0, 'radar'),
    'agm154':  ('AGM-154C JSOW', 'us', 485, 500, 8.0, 300, 12.0, 2.5, 'radar'),
    'ataka':   ('9M120 Ataka', 'ru', 50, 240, 2.5, 0, 26.0, 7.0, 'laser'),
    'kh22':    ('Kh-22', 'ru', 5820, 1000, 13.0, 1200, 50.0, 1.8, 'radar'),
    'kh29t':   ('Kh-29T', 'ru', 680, 450, 7.5, 350, 20.0, 3.5, 'radar'),
    'kh31':    ('Kh-31P', 'ru', 600, 300, 5.5, 0, 50.0, 4.0, 'radar'),
    'kh58':    ('Kh-58', 'ru', 650, 320, 5.8, 0, 60.0, 3.5, 'radar'),
    'kh101':   ('Kh-101', 'ru', 2400, 700, 10.0, 700, 12.0, 2.0, 'radar'),
    'kinzhal': ('Kh-47M2 Kinzhal', 'ru', 4300, 900, 11.0, 900, 100.0, 1.8, 'radar'),
    'taurus':  ('Taurus KEPD 350', 'de', 1400, 700, 9.5, 600, 13.0, 2.5, 'radar'),
    'r60':     ('R-60', 'ru', 44, 100, 2.0, 0, 45.0, 8.0, 'heat'),
    'irist':   ('IRIS-T', 'de', 88, 145, 2.7, 0, 51.0, 9.5, 'heat'),
    'x4':      ('Ruhrstahl X-4', 'de-ww2', 60, 150, 3.0, 0, 14.0, 5.0, 'heat'),
    'fritzx':  ('Fritz X', 'de-ww2', 1570, 900, 12.0, 800, 17.0, 2.0, 'laser'),
    'hs293':   ('Henschel Hs 293', 'de-ww2', 1045, 600, 9.5, 450, 12.0, 2.5, 'laser'),
}

# id: name, nation, kg, damage, explosion, blast, laser turn (0 = unguided)
BOMBS = {
    'mk82':    ('Mk 82 Bomb', 'us', 227, 500, 7.9, 270, 0),
    'mk83':    ('Mk 83 Bomb', 'us', 454, 500, 10.2, 500, 0),
    'mk84':    ('Mk 84 Bomb', 'us', 894, 700, 13.0, 1000, 0),
    'gbu31':   ('GBU-31 JDAM', 'us', 925, 700, 13.0, 1000, 2.2),
    'gbu39':   ('GBU-39 SDB', 'us', 130, 400, 5.0, 130, 2.5),
    'fab1500': ('FAB-1500M54 Bomb', 'ru', 1550, 900, 14.0, 1200, 0),
    'fab3000': ('FAB-3000M54 Bomb', 'ru', 3067, 1200, 15.0, 1600, 0),
    'sc50':    ('SC 50 Bomb', 'de-ww2', 55, 250, 4.5, 80, 0),
    'sc250':   ('SC 250 Bomb', 'de-ww2', 250, 500, 8.3, 300, 0),
    'sc500':   ('SC 500 Bomb', 'de-ww2', 500, 500, 10.8, 600, 0),
    'sc1000':  ('SC 1000 Bomb', 'de-ww2', 1000, 700, 13.0, 1000, 0),
    'rbk500':  ('RBK-500 Cluster Bomb', 'ru', 427, 0, 0.0, 0, 0),
    'b61':     ('B61 Nuclear Bomb', 'us', 320, 500, 12.0, 0, 0),
}

# id: name, nation, loaded kg, tubes, damage, explosion, top speed, rounds/s, salvo
PODS = {
    'lau3':  ('LAU-3 Rocket Pod', 'us', 250, 19, 40, 1.7, 35.0, 4.0, 2),
    'm260':  ('M260 Rocket Pod', 'us', 90, 7, 40, 1.7, 35.0, 4.0, 2),
    'lau10': ('LAU-10 Rocket Pod', 'us', 240, 4, 110, 3.2, 32.0, 2.0, 1),
    'ub32':  ('UB-32 Rocket Pod', 'ru', 260, 32, 25, 1.2, 30.0, 8.0, 4),
    'b13l':  ('B-13L Rocket Pod', 'ru', 450, 5, 130, 3.5, 26.0, 2.0, 1),
}

WW2_AIRCRAFT = ('bf_109g', 'ju_87d', 'me_262')
JA = {'Bomb': '爆弾', 'Cluster Bomb': 'クラスター爆弾', 'Nuclear Bomb': '核爆弾', 'Rocket Pod': 'ロケットポッド'}


def dump(path, value):
    with open(path, 'w', encoding='utf-8', newline='\n') as out:
        json.dump(value, out, indent=2, ensure_ascii=False)
        out.write('\n')


def base(kind, nation, mass, ammo, rate, salvo=1, spread=0.0):
    return {'type': kind, 'nation': nation, 'item': True, 'ammo': ammo, 'mass': mass,
            'firing': {'rounds_per_second': rate, 'spread': spread, 'salvo': salvo}}


def missile(key):
    name, nation, mass, damage, explosion, blast, top, turn, seeker = MISSILES[key]
    cruise = top <= 14.0
    air = seeker == 'heat'
    projectile = {'damage': float(damage), 'speed': 0.6 if cruise else 1.5, 'thrust': 0.0, 'burn_ticks': 0,
                  'spool_ticks': 40 if cruise else 16, 'top_speed': top, 'gravity': 0.0004 if cruise else 0.00025,
                  'range': 0, 'explosion': explosion, 'tracer': 'FFD0A0',
                  'trail': {'colour': 'FFFFFF', 'exhaust': 'FFFFFF', 'density': 0.8 if cruise else 1.8,
                            'size': 0.8 if mass < 1000 else 1.6}}
    if blast:
        projectile['blast'] = float(blast)
    km = apply.MISSILES[key][0]
    reach = apply.compress(km)
    motor, flown, _ = apply.tune(key, projectile, reach)
    assert abs(flown - reach) < reach * 0.1, (key, flown, reach)
    projectile.update(motor)
    guidance = {'turn_rate': turn, 'lock_angle': 20.0 if air else 15.0, 'lock_range': float(reach),
                'lock_ticks': 5 if air else 10, 'track_angle': 80.0 if air else 90.0,
                'proximity': 3.0 if air else 0.0, 'seeker': seeker}
    d = base('missile', nation, mass, 1, 1.0)
    d.update(projectile=projectile, guidance=guidance, sound={'volume': 1.0, 'pitch': 0.8})
    return name, d


def bomb(key):
    name, nation, mass, damage, explosion, blast, turn = BOMBS[key]
    d = base('bomb', nation, mass, 1, 0.5 if mass >= 1000 or key == 'b61' else 2.0)
    projectile = {'damage': float(damage), 'speed': 0.15, 'gravity': 0.0245,
                  'drag': float('%.2g' % (0.000048 * (500.0 / mass) ** 0.33)), 'range': 4000.0,
                  'explosion': explosion, 'tracer': '7C806E', 'trail': False}
    if blast:
        projectile['blast'] = float(blast)
    d['projectile'] = projectile
    if turn:
        d['guidance'] = {'turn_rate': turn, 'lock_angle': 30.0, 'lock_range': 400.0, 'lock_ticks': 8,
                         'track_angle': 90.0, 'proximity': 0.0, 'seeker': 'laser'}
    if key == 'rbk500':
        d['cluster'] = {'submunition': 'ashvehicles:blu97', 'count': 20, 'spread': 0.4, 'inherit': 0.15,
                        'open': 60.0, 'pattern': 'gaussian', 'stretch': 2.2}
    if key == 'b61':
        d['nuclear'] = {'show': 200.0, 'radius': 220.0, 'damage': 5000.0, 'fire': 320.0, 'push': 2.0,
                        'crater': 12.0, 'match': {'cost': 2500, 'carriers': [
                            'ashvehicles:' + c for c in ('b_2', 'b_21', 'f_15', 'f_16', 'f_35b', 'tornado')]}}
    d['sound'] = {'volume': 1.0, 'pitch': 0.6}
    return name, d


def pod(key):
    name, nation, mass, tubes, damage, explosion, top, rate, salvo = PODS[key]
    with open(os.path.join(DATA, 'ashvehicles', 'weapon', 's8_pod.json'), encoding='utf-8') as f:
        d = json.load(f)
    d.update(base('rocket', nation, mass, tubes, rate, salvo, 0.8))
    d['firing']['salvo_spread'] = 2.5
    d['projectile'].update(damage=float(damage), explosion=explosion, top_speed=top)
    return name, d


def recipe(key, kind):
    if kind == 'missile':
        heavy = MISSILES[key][2] >= 500
        items = {'steel_plate': 5 if heavy else 3, 'seeker': 1, 'rocket_motor': 2 if heavy else 1,
                 'high_explosive': 3 if heavy else 1, 'fuze': 1}
    elif kind == 'bomb':
        mass, turn = BOMBS[key][2], BOMBS[key][6]
        items = {'steel_plate': max(1, min(8, mass // 250 + 1)), 'high_explosive': max(1, min(8, mass // 200)),
                 'fuze': 1}
        if turn:
            items.update(circuit_board=1, seeker=1)
        if key == 'b61':
            items = dict(json_materials('nuclear_bomb'))
    else:
        items = dict(json_materials('s8_pod'))
    return {'type': 'ashvehicles:vehicle_crafting', 'group': 'ashvehicles_' + kind, 'tab': 'weapon',
            'materials': [{'item': i if ':' in i else 'ashvehicles:' + i, 'count': n} for i, n in items.items()],
            'result': {'count': 1, 'id': 'ashvehicles:' + key}}


def json_materials(key):
    with open(os.path.join(DATA, 'recipe', key + '.json'), encoding='utf-8') as f:
        return [(m['item'], m['count']) for m in json.load(f)['materials']]


def add_names(names):
    for file in ('en_us.json', 'ja_jp.json'):
        path = os.path.join(LANG, file)
        with open(path, 'rb') as f:
            text = f.read().decode('utf-8')
        eol = '\r\n' if '\r\n' in text else '\n'
        have = json.loads(text)
        lines = []
        for key, name in names.items():
            if 'item.ashvehicles.' + key in have:
                continue
            if file == 'ja_jp.json':
                for english, japanese in sorted(JA.items(), key=lambda p: -len(p[0])):
                    name = name.replace(english, japanese)
            lines.append('  "item.ashvehicles.%s": %s' % (key, json.dumps(name, ensure_ascii=False)))
        if lines:
            body = text.rstrip()[:-1].rstrip()
            text = body + ',' + eol + (',' + eol).join(lines) + eol + '}' + eol
            json.loads(text)
            with open(path, 'wb') as f:
                f.write(text.encode('utf-8'))


def main():
    names = {}
    for kind, table, make in (('missile', MISSILES, missile), ('bomb', BOMBS, bomb), ('rocket', PODS, pod)):
        for key in table:
            names[key], definition = make(key)
            dump(os.path.join(DATA, 'ashvehicles', 'weapon', key + '.json'), definition)
            dump(os.path.join(DATA, 'recipe', key + '.json'), recipe(key, kind))
            shutil.copyfile(os.path.join(SOURCE, SOURCE_NAME.get(key, key) + '.bbmodel'),
                            os.path.join(MODELS, key + '.bbmodel'))
    for source, key in REPLACED.items():
        shutil.copyfile(os.path.join(SOURCE, source + '.bbmodel'), os.path.join(MODELS, key + '.bbmodel'))
    add_names(names)

    for key in WW2_AIRCRAFT:
        path = os.path.join(DATA, 'ashvehicles', 'aircraft', key + '.json')
        with open(path, 'rb') as f:
            raw = f.read()
        raw = raw.replace(b'"nation": "de"', b'"nation": "de-ww2"')
        assert b'"de-ww2"' in raw, key
        with open(path, 'wb') as f:
            f.write(raw)
    print('%d weapons, %d models replaced' % (len(names), len(REPLACED)))


if __name__ == '__main__':
    main()
