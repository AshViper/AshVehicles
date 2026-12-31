"""Radar, lock and missile flight ranges from the real published values.

Radar detection and receiver ranges are the published figures at 1 block = 1 m (200 km -> 200000 blocks).
Missile ranges use the same compression as aircraft speeds (aircraft-speeds-are-the-real-specs): the exponent
0.35, anchored so that 1 km stays 1 km.

    blocks = 1000 * (real km) ** 0.35        105 km -> 5100, 35 km -> 3470, 300 km -> 7360

What it writes:

* every radar's ``range`` (the 50% detection range against a normal fighter, real) and ``warning_range`` (the
  receiver's sensitivity, one value for every receiver: a real 250 km receiver)
* every lock-on missile's ``guidance.lock_range`` (its compressed maximum range) and, for active radar missiles,
  ``guidance.active_range`` (its compressed seeker range)
* the motor and drag (``projectile.burn_ticks`` ``spool_ticks`` ``thrust`` ``drag``) so that the missile, flown
  by the same per-tick rules as ``RocketEntity.steer``, runs out of energy exactly at its lock range: it burns for
  the first 60% of the flight (85% for slow missiles), reaching its real top speed as the motor burns out, then
  coasts until it is no faster than ``SLOWEST``. Because the distance is compressed and the speed is not, the
  boost is harder than the real one's: an AIM-120 pulls about 30 g.
  The flight is simulated at sea-level air (density 1). Above the build height the air thins and the same
  missile flies further, as the real ones do at altitude.

Run from the repository root:

    python dev/tool/ranges/apply.py            # print the table, change nothing
    python dev/tool/ranges/apply.py --apply    # write the definition files
"""
import json
import math
import os
import re
import sys

ROOT = os.path.join(os.path.dirname(__file__), '..', '..', '..')
DATA = os.path.join(ROOT, 'common', 'src', 'main', 'resources', 'data', 'ashvehicles', 'ashvehicles')


def compress(km):
    """Real distance in km to game blocks, compressed like the aircraft speeds."""
    return round(1000.0 * km ** 0.35, -1)


def real(km):
    """Real distance in km to game blocks at 1 block = 1 m."""
    return int(round(km * 1000.0))


# Radar detection range against a fighter-sized target, km. Published or commonly quoted figures.
RADARS = {
    'aircraft/f_22': 200,        # AN/APG-77
    'aircraft/adfx_02': 160,     # fictional: set between the Su-27 family and the F-22
    'aircraft/su_57': 200,       # N036 Byelka
    'aircraft/mig_31': 200,      # Zaslon-M against a fighter
    'aircraft/f_14': 170,        # AN/AWG-9
    'aircraft/f_15': 160,        # AN/APG-63(V)3
    'aircraft/eurofighter': 160,  # CAPTOR
    'aircraft/f_35b': 150,       # AN/APG-81
    'aircraft/fa_18e': 150,      # AN/APG-79
    'aircraft/su_30sm': 140,     # N011M Bars
    'aircraft/f_2': 120,         # J/APG-1
    'aircraft/jas_39': 120,      # PS-05/A
    'aircraft/su_34': 120,       # Sh-141
    'aircraft/f_16': 100,        # AN/APG-68(V)9
    'aircraft/su_27': 100,       # N001
    'aircraft/su_33': 100,       # N001K
    'aircraft/b_1': 100,         # AN/APQ-164
    'aircraft/av_8b': 80,        # AN/APG-65
    'aircraft/mig_29': 70,       # N019
    'aircraft/f_4': 70,          # AN/APQ-120
    'aircraft/b-52': 60,         # AN/APQ-166 (a strike radar, not an air search set)
    'aircraft/tu_95': 60,        # Obzor-MS
    'aircraft/ac_130u': 50,      # AN/APQ-180 fire control
    'aircraft/f_104g': 40,       # NASARR F15A
    'aircraft/x_47b': 36,        # no air search radar is known; keeps its old reach
    'aircraft/b_2': 30,          # AN/APQ-181, a mapping radar
    'aircraft/b_21': 30,
    'aircraft/mig_21mf': 30,     # RP-22 Sapfir
    'aircraft/mq_9': 25,         # Lynx
    'vehicle/zumwalt': 150,      # AN/SPY-3
    'vehicle/ddg125': 150,      # AN/SPY-6(V)1
    'vehicle/cvn73': 150,       # AN/SPS-48 / SPS-49
    'vehicle/yamato': 70,        # Type 21
    'vehicle/pantsir_s1': 36,    # 1RS2 search radar
    'vehicle/type81': 30,
    'vehicle/otomatic': 20,      # VPS-A05 search radar
    'vehicle/ciws_phalanx': 5.6,  # Phalanx search antenna
}

# A radar warning receiver hears a radar further than that radar can see; one modern receiver for all.
WARNING_KM = 250

# Missiles: maximum range km, seeker (pitbull) range km for active radar missiles.
MISSILES = {
    'aim120': (105, 18),
    'r77': (110, 20),
    'aim54': (190, 18),
    'r37m': (300, 40),
    'aim7': (70, None),
    'r27r': (73, None),
    'aim9': (35, None),
    'r73': (30, None),
    '57e6': (20, None),
    'type81sam': (7, None),
    'agm114': (8, None),
    'lmur': (14.5, None),
    'kh25': (20, None),
    'jassmxr': (1900, None),
    'tow': (3.75, None),
    'agm65': (27, None),
    'agm84': (130, None),
    'agm86': (1200, None),
    'agm88': (150, None),
    'agm154': (130, None),
    'ataka': (6, None),
    'kh22': (600, None),
    'kh29t': (30, None),
    'kh31': (110, None),
    'kh58': (120, None),
    'kh101': (2800, None),
    'kinzhal': (2000, None),
    'taurus': (500, None),
    'r60': (8, None),
    'irist': (25, None),
    'sm2': (167, None),      # SM-2MR
    'x4': (3.5, None),
    'fritzx': (5, None),
    'hs293': (8, None),
}

# A missile is spent when it is no faster than this (blocks/tick): a little above the fastest aircraft (13.5).
SLOWEST = 16.0
# Slow missiles (anti-tank, cruise) are spent at this share of their top speed instead.
SLOW_SHARE = 0.6
# Speed of the launching aircraft added to the rail speed (blocks/tick); ground launchers add nothing.
CARRIER = 8.0
GROUND_LAUNCHED = {'sm2', '57e6', 'type81sam', 'tow'}
# Share of the range flown under power. Fast missiles boost early and coast; slow ones sustain to the end.
POWERED_FAST = 0.6
POWERED_SLOW = 0.85


def fly(start, thrust, burn, spool, top, drag, slowest, limit=20000):
    """Distance flown before the missile is no faster than slowest. Per tick, as RocketEntity.steer does."""
    speed = start
    distance = 0.0
    for age in range(1, limit):
        burning = age <= burn
        if burning:
            ramp = min(1.0, (age + 1) / spool) if spool > 0 else 1.0
            speed = min(speed + thrust * ramp, top)
        else:
            speed -= drag * speed * speed
        distance += speed
        if not burning and speed <= slowest:
            return distance
    return distance


def powered(start, thrust, burn, spool, top):
    speed = start
    distance = 0.0
    for age in range(1, burn + 1):
        ramp = min(1.0, (age + 1) / spool) if spool > 0 else 1.0
        speed = min(speed + thrust * ramp, top)
        distance += speed
    return distance, speed


def tune(name, projectile, reach):
    top = projectile['top_speed']
    start = projectile.get('speed', 0.0) + (0.0 if name in GROUND_LAUNCHED else CARRIER)
    slowest = SLOWEST if top * SLOW_SHARE > SLOWEST else top * SLOW_SHARE
    share = POWERED_FAST if top >= 30.0 else POWERED_SLOW
    goal = reach * share

    best = None
    for burn in range(4, 4000):
        spool = max(1, min(projectile.get('spool_ticks', 0) or 1, burn // 4))
        # reach top speed as the motor burns out: the gentlest boost that still gets there
        climb = max(1.0, burn - spool / 2.0)
        thrust = max((top - start) / climb, 0.001)
        far, end = powered(start, thrust, burn, spool, top)
        if far >= goal:
            best = (burn, spool, thrust, far, end)
            break
    burn, spool, thrust, far, end = best

    # drag so that the coast takes the rest: bisection on the full flight
    low, high = 1e-7, 1e-1
    for _ in range(80):
        mid = math.sqrt(low * high)
        if fly(start, thrust, burn, spool, top, mid, slowest) > reach:
            low = mid
        else:
            high = mid
    drag = math.sqrt(low * high)
    flown = fly(start, thrust, burn, spool, top, drag, slowest)
    return {'burn_ticks': burn, 'spool_ticks': spool, 'thrust': round(thrust, 4),
            'drag': float('%.3g' % drag)}, flown, slowest


def block_span(text, block):
    """(start, end) of the body of the top-level object named block: just inside its braces."""
    m = re.search(r'\n(\s*)"%s": \{' % re.escape(block), text)
    if not m:
        return None
    i = m.end()
    depth = 1
    j = i
    while depth:
        if text[j] == '{':
            depth += 1
        elif text[j] == '}':
            depth -= 1
        j += 1
    return i, j - 1


def set_field(text, block, key, value):
    span = block_span(text, block)
    assert span, block
    start, end = span
    body = text[start:end]
    literal = json.dumps(value)
    pattern = re.compile(r'("%s":\s*)(-?[0-9.eE+-]+|"[^"]*"|true|false)' % re.escape(key))
    if pattern.search(body):
        body = pattern.sub(lambda m: m.group(1) + literal, body, count=1)
    else:
        indent = re.search(r'\n(\s*)"', body).group(1)
        stripped = body.rstrip()
        tail = body[len(stripped):]
        body = stripped + ',\n%s"%s": %s' % (indent, key, literal) + tail
    return text[:start] + body + text[end:]


def edit(path, changes):
    raw = open(path, 'rb').read()
    crlf = b'\r\n' in raw
    text = raw.decode('utf-8').replace('\r\n', '\n')
    for block, key, value in changes:
        text = set_field(text, block, key, value)
    json.loads(text)
    if crlf:
        text = text.replace('\n', '\r\n')
    open(path, 'wb').write(text.encode('utf-8'))


def main():
    write = '--apply' in sys.argv
    warning = real(WARNING_KM)

    print('radar                 real km   range   warning')
    for path, km in sorted(RADARS.items(), key=lambda item: -item[1]):
        rng = real(km)
        print('  %-20s %7g %7d %9d' % (path, km, rng, warning))
        if write:
            edit(os.path.join(DATA, path + '.json'), [('radar', 'range', rng), ('radar', 'warning_range', warning)])

    # receivers without a radar get the same receiver
    for kind in ('aircraft', 'vehicle'):
        for name in sorted(os.listdir(os.path.join(DATA, kind))):
            path = os.path.join(DATA, kind, name)
            data = json.load(open(path, encoding='utf-8'))
            radar = data.get('radar')
            if radar and radar.get('warning_range', 0) > 0 and kind + '/' + name[:-5] not in RADARS:
                print('  %-20s receiver only        %9d' % (kind + '/' + name[:-5], warning))
                if write:
                    edit(path, [('radar', 'warning_range', warning)])

    print()
    print('missile      real km   lock  active   burn spool  thrust   drag     flown  spent below')
    for name, (km, seeker_km) in MISSILES.items():
        path = os.path.join(DATA, 'weapon', name + '.json')
        data = json.load(open(path, encoding='utf-8'))
        reach = compress(km)
        motor, flown, slowest = tune(name, data['projectile'], reach)
        active = compress(seeker_km) if seeker_km else None
        print('  %-10s %7g %6d %7s %6d %5d %7.4f %8.3g %8d %6.1f' % (
            name, km, reach, active or '-', motor['burn_ticks'], motor['spool_ticks'], motor['thrust'],
            motor['drag'], flown, slowest))
        if write:
            changes = [('guidance', 'lock_range', float(reach))]
            if active:
                changes.append(('guidance', 'active_range', float(active)))
            for key, value in motor.items():
                changes.append(('projectile', key, value))
            edit(path, changes)

    print()
    print('written' if write else 'dry run: pass --apply to write')


if __name__ == '__main__':
    main()
