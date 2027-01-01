"""装甲厚（車両の hull.plate / turret.plate）と貫徹力（弾の penetration）を定義へ書く。単位は mm。

車両や兵装を足したら下の表に1行足して打ち直す。他の build.py が定義を書き直した後も打ち直す。
表に無いものがあれば止まる（抜けの無い装甲車両や、何も抜けない弾を作らないため）。
"""
import glob
import json
import os
import re

DATA = os.path.join(os.path.dirname(__file__), '../../../common/src/main/resources/data/ashvehicles/ashvehicles')

# 車体(前, 側, 後) / 砲塔(前, 側, 後)。傾斜は当たった角度で別に掛かるので板そのものの厚さに近い値。
# 上面と底面は側面の 1/3。
ARMOUR = {
    # 現代の主力戦車
    'm1a2': ((600, 80, 40), (800, 250, 60)),
    'leopard_2a4': ((500, 80, 40), (600, 200, 50)),
    'leopard_2a6': ((550, 80, 40), (750, 250, 60)),
    'challenger_2': ((600, 100, 40), (800, 250, 60)),
    'leclerc': ((550, 80, 40), (700, 200, 50)),
    'merkava': ((550, 100, 60), (750, 250, 80)),
    'type90': ((500, 60, 35), (600, 150, 40)),
    'type10': ((500, 60, 35), (600, 150, 40)),
    'ariete': ((450, 80, 40), (550, 150, 50)),
    't_90m': ((650, 80, 45), (750, 200, 60)),
    't_80u': ((600, 80, 45), (700, 180, 60)),
    't_80bv': ((500, 80, 45), (550, 150, 60)),
    't_64bv': ((450, 70, 40), (500, 150, 60)),
    'p_1000': ((600, 300, 250), (600, 300, 300)),
    'strv_103': ((300, 50, 30), (300, 50, 30)),
    # 冷戦の旧世代と軽戦車
    'of40': ((200, 60, 30), (250, 100, 50)),
    'type16': ((60, 25, 15), (80, 35, 20)),
    'centauro': ((60, 25, 15), (80, 35, 20)),
    # 大戦
    'tiger_1': ((100, 80, 80), (120, 80, 80)),
    'panther': ((80, 45, 40), (110, 45, 45)),
    'jagdtiger': ((150, 80, 80), (250, 80, 80)),
    'maus': ((200, 180, 160), (240, 200, 200)),
    'is_2': ((120, 90, 60), (160, 100, 90)),
    'kv_1': ((90, 75, 70), (100, 90, 90)),
    'kv_2': ((75, 75, 70), (75, 75, 75)),
    't_34_85': ((45, 45, 45), (90, 75, 52)),
    'm4_sherman': ((51, 38, 38), (89, 51, 51)),
    'churchill': ((150, 95, 50), (150, 95, 95)),
    'chi_ha': ((25, 25, 20), (25, 25, 25)),
    'a7v': ((30, 15, 15), (30, 15, 15)),
    # 歩兵戦闘車・装甲車
    'kf41': ((100, 40, 25), (100, 40, 25)),
    'cv_90': ((80, 35, 20), (80, 35, 20)),
    'm3a3_bradley': ((60, 35, 25), (60, 35, 25)),
    'bmpt': ((500, 80, 45), (60, 40, 30)),
    'bmp_1ts': ((35, 20, 15), (40, 25, 20)),
    'bmd_4': ((35, 15, 10), (40, 20, 15)),
    'freccia': ((50, 25, 15), (50, 25, 15)),
    'btr_80': ((14, 9, 8), (14, 9, 8)),
    'mt_lb': ((14, 8, 7), (10, 8, 7)),
    'fv721': ((25, 15, 10), (25, 15, 10)),
    # 自走砲・対空車両
    '2s1_gvozdika': ((20, 15, 12), (20, 15, 12)),
    'pzh_2000': ((25, 20, 15), (30, 20, 15)),
    'otomatic': ((40, 25, 20), (40, 25, 20)),
    'type87': ((40, 20, 15), (40, 20, 15)),
    'gepard': ((60, 35, 25), (40, 25, 20)),
    'adats': ((40, 30, 20), (20, 15, 10)),
    'pantsir_s1': ((10, 8, 8), (8, 8, 8)),
    'tos': ((200, 70, 40), (25, 15, 15)),
    'bm_21': ((6, 5, 4), (5, 5, 5)),
    'grim_2': ((10, 8, 8), (8, 8, 8)),
    'kamaz_5350': ((6, 5, 4), (5, 5, 5)),
}

# 徹甲弾で抜ける厚さ。銃砲はこれが通常弾(APFSDS 枠)の値。ミサイル・ロケット・爆弾は弾頭の値。
PENETRATION = {
    # 戦車砲と大口径
    '120mm_cannon': 700, '125mm_cannon': 680, '105mm_gun': 450, '122mmd25': 190, '128mmkwk44': 260,
    '128mmpak44': 260, '152mmm10': 110, '75mmkwk42': 180, '75mmm3': 90, '76mmzis': 100, '85mmzis': 140,
    '88mmkwk36': 165, '57mmnordenfelt': 30, '57mmtype97': 40, 'qf2pdr': 60, 'qf47mk8': 90, '2a70': 40,
    # 榴弾砲と艦砲
    '155mm_howitzer': 60, '155mm3nen': 60, 'm102': 40, 'oto76': 90, '127mmtype89': 100, '5inmk12': 100,
    'bl6mk22': 200, 'bl16mk1': 600, '16inmk7': 700, '28cmskc34': 450, '46cmtype94': 800,
    # 機関砲と機関銃
    '2a42': 70, '2a72': 70, 'm242': 90, 'mk30': 100, 'kda35': 110, 'rarden30': 100, 'bofors_40': 100,
    'gau8': 70, 'gau_13': 60, 'm230': 50, 'bk_27': 60, 'gsh_30_1': 60, 'gsh_30_2': 60, 'flak38': 45,
    '25mmtype96': 40,
    # 誘導弾
    'tow': 900, 'ataka': 900, 'agm114': 900, 'lmur': 1000, 'agm65': 1000, 'adatsmissile': 900,
    'grim_2_missile': 600, 'kh25': 300, 'kh29t': 400,
    # ロケット
    'b13l': 400, 'lau10': 350, 'lau3': 150, 'm260': 150, 's8_pod': 250, 'ub32': 130, 'mo_1_01': 150,
    # クラスターの子弾
    'blu97': 175, 'bomblet': 100,
}
# 上に無いものの種類ごとの値
BY_TYPE = {'bomb': 250, 'missile': 150, 'rocket': 200}
SMALL_ARMS = 12  # 上に無い銃（機関銃）

# 弾種ごとの倍率（砲の値に掛ける）
AMMO = {'tank_gun_apfsds': 1.0, 'tank_gun_heat': 0.7, 'tank_gun_he': 0.06,
        'autocannon_apfsds': 1.0, 'autocannon_heat': 1.5, 'autocannon_he': 0.15,
        'howitzer_he': 1.0, 'howitzer_heat': 5.0, 'naval_gun_ap': 1.0, 'naval_gun_he': 0.15,
        'machine_gun_ap': 1.0, 'machine_gun_ball': 0.6}
# 砲を指定せず弾種ファイルだけで撃たれるときの値
AMMO_DEFAULT = {'tank_gun_apfsds': 600, 'tank_gun_heat': 420, 'tank_gun_he': 35,
                'autocannon_apfsds': 90, 'autocannon_heat': 135, 'autocannon_he': 14,
                'howitzer_he': 60, 'howitzer_heat': 300, 'naval_gun_ap': 600, 'naval_gun_he': 90,
                'machine_gun_ap': 15, 'machine_gun_ball': 9}


def load(path):
    with open(path, encoding='utf-8') as file:
        return json.load(file)


def put(text, keys, key, value):
    """keys の指すオブジェクトに key を書く。ファイルの書式は変えない。"""
    decoder = json.JSONDecoder()
    space = re.compile(r'[\s,]*')
    at = text.index('{')
    for want in keys:
        i = at + 1
        while True:
            name, i = decoder.raw_decode(text, space.match(text, i).end())
            i = re.compile(r'\s*:\s*').match(text, i).end()
            if name == want:
                at = i
                break
            i = decoder.raw_decode(text, i)[1]
    old, end = decoder.raw_decode(text, at)
    written = json.dumps(value)
    if key in old:
        block = re.sub(r'("%s"\s*:\s*)(\{[^{}]*\}|[-\d.]+)' % key, lambda m: m[1] + written, text[at:end], count=1)
    else:
        indent = re.compile(r'\{(\s*)').match(text, at)[1]
        block = '{%s"%s": %s,%s' % (indent, key, written, text[at + 1:end])
    return text[:at] + block + text[end:]


def edit(path, changes):
    with open(path, encoding='utf-8', newline='') as file:
        text = file.read()
    for keys, key, value in changes:
        text = put(text, keys, key, value)
    json.loads(text)
    with open(path, 'w', encoding='utf-8', newline='') as file:
        file.write(text)


def faces(front, side, rear):
    thin = round(side / 3)
    return {'front': front, 'rear': rear, 'left': side, 'right': side, 'top': thin, 'bottom': thin}


def main():
    done = set()
    for path in glob.glob(f'{DATA}/vehicle/*.json'):
        name = os.path.basename(path)[:-5]
        definition = load(path)
        if definition.get('type') in ('ship', 'emplacement'):
            continue
        hull, turret = ARMOUR[name]
        changes = [(['hull'], 'plate', faces(*hull))]
        if 'turret' in definition:
            changes.append((['turret'], 'plate', faces(*turret)))
        edit(path, changes)
        done.add(name)

    for path in glob.glob(f'{DATA}/weapon/*.json'):
        name = os.path.basename(path)[:-5]
        weapon = load(path)
        if 'projectile' not in weapon:
            continue
        kind = weapon.get('type')
        value = PENETRATION.get(name, BY_TYPE.get(kind, SMALL_ARMS))
        changes = [(['projectile'], 'penetration', value)]
        for ammo, override in weapon.get('rounds', {}).items():
            if 'projectile' in override:
                changes.append((['rounds', ammo, 'projectile'], 'penetration', round(value * AMMO[ammo.split(':')[-1]])))
        edit(path, changes)

    for path in glob.glob(f'{DATA}/ammunition/*.json'):
        edit(path, [(['projectile'], 'penetration', AMMO_DEFAULT[os.path.basename(path)[:-5]])])

    missing = set(ARMOUR) - done
    assert not missing, f'車両が無い: {missing}'
    print(len(done), 'vehicles armoured')


if __name__ == '__main__':
    main()
