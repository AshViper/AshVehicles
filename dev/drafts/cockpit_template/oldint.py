"""Which cubes are the old cockpit interior.

A cube is interior when its box lies inside the room round a seat, it is not glass, and either it sits in a
group that is the cockpit (cockpit, cockpit2, Cockpit, cokpit, F-15's bone5) or its most common colour is one
of the cockpit palettes the earlier repaints used (dev/drafts/paint_lib/aircraft3.py and the 09c08cc rework,
with the x0.72/x0.8/x1.25 shades they draw panels with). The F-4's cokpit group also holds the canopy
frame, which is the frame grey and stays.
"""
import re, math, collections
import numpy as np
from classify import corners, glassy, seats_model

PALETTE = set('''3C3F42 4B4F53 2B2D30 2A2C2E 4F5356 6A6E71 1D1F21 111214 D9D9D2 D8D8D0 5C5C3B 4D4D30 2E2E1E 3E4042 4E5053 2D2E30
3E9AA0 6CC3C6 3A8F95 49B3BA 2A676B 1F2326 121417 CFD3D0 E2E2DA 5B6156 4C5148 2E322C 3A3D40 14203A 3FB7C9 CFCBB8
545651 484945 60635D 323539 3E3F3B 0F0F11 484A39 545743 3C3D2F 2F3025 23231B 333535 706255'''.split())
GROUPS = re.compile(r'^(cockpit2?|Cockpit|cokpit)$')
EXTRA_GROUPS = {'f_15': {'bone5'}}
KEEP_COLOURS = {'f_4': {'494C4D', '55595A', '616667'}}
ROOM = dict(w=0.5, below=0.75, above=1.5, behind=0.8, ahead=1.9)


def skin_colours(m, d, A, k=8):
    """The airframe's own colours: the commonest on cubes more than 3 blocks from every seat."""
    U = 16 / d['model']['scale']
    S = seats_model(d)
    th, tw = A.shape[:2]
    kx, ky = tw / m.res[0], th / m.res[1]
    cols = collections.Counter()
    for e in m.elements:
        c = corners(m, e).mean(0)
        if min(np.linalg.norm(c - p) for p in S) < 3 * U:
            continue
        for f, fd in e['faces'].items():
            u1, v1, u2, v2 = fd['uv']; x0, x1 = sorted((u1, u2)); y0, y1 = sorted((v1, v2))
            r = A[int(y0 * ky):int(math.ceil(y1 * ky)), int(x0 * kx):int(math.ceil(x1 * kx))]
            for px in r[r[..., 3] > 0][:, :3][::3]:
                cols['%02X%02X%02X' % tuple(px)] += 1
    return {c for c, _ in cols.most_common(k)} - PALETTE


def palette_share(m, e, A, skin=frozenset()):
    """Share of the cube's pixels in the cockpit palettes, and share of the rest that is airframe skin."""
    th, tw = A.shape[:2]
    kx, ky = tw / m.res[0], th / m.res[1]
    n = k = o = sk = 0
    for f, fd in e['faces'].items():
        u1, v1, u2, v2 = fd['uv']; x0, x1 = sorted((u1, u2)); y0, y1 = sorted((v1, v2))
        r = A[int(y0 * ky):int(math.ceil(y1 * ky)), int(x0 * kx):int(math.ceil(x1 * kx))]
        for px in r[r[..., 3] > 0][:, :3]:
            n += 1
            c = '%02X%02X%02X' % tuple(px)
            if c in PALETTE:
                k += 1
            else:
                o += 1
                sk += c in skin
    return (k / n if n else 0.0), (sk / o if o else 0.0)


def top_colour(m, e, A):
    th, tw = A.shape[:2]
    kx, ky = tw / m.res[0], th / m.res[1]
    cols = collections.Counter()
    for f, fd in e['faces'].items():
        u1, v1, u2, v2 = fd['uv']; x0, x1 = sorted((u1, u2)); y0, y1 = sorted((v1, v2))
        r = A[int(y0 * ky):int(math.ceil(y1 * ky)), int(x0 * kx):int(math.ceil(x1 * kx))]
        for px in r[r[..., 3] > 0][:, :3]:
            cols['%02X%02X%02X' % tuple(px)] += 1
    return cols.most_common(1)[0][0] if cols else None


ROOMS = {'f_117': dict(w=0.62)}
# the AV-8B's group7 holds the cockpit tub's walls (its painter called them pit_wall): they stay
KEEP_GROUPS = {'av_8b': ('group7',)}
# Old instrument panels built into the fuselage halves, which no colour or group gives away: a box
# relative to the front seat's eye, in blocks (x right, y up, z forward), and the groups they sit in.
# The MiG-19S's panel is a grey slab of bone / bone7 right where the template's panel goes.
EYE_BOXES = {'mig_19s': ((-0.34, 0.34), (-0.95, 0.06), (0.36, 1.27), ('bone', 'bone7', 'bone4', 'bone8'),
                         {26, 31})}     # 26 and 31 are bits of the sill, not of the panel

# The interior the earlier repaints chose, by their own rules (dev/drafts/paint_lib/aircraft3.py, dev/drafts/f_104g/f104.py):
# the group a cube sits in and its Blockbench placeholder colour.
MATERIAL = {
    'mig_21mf': lambda e, i, last: last in ('bone29', 'bone30') or (last == 'main' and e.get('color') == 6),
    'mig_19s': lambda e, i, last: last == 'bone30' or (last == 'main' and e.get('color') == 6),
    'f_100d': lambda e, i, last: (e.get('color') == 2 and last in ('bone3', 'bone9', 'bone10', 'bone4'))
                                 or e.get('color') == 9 or last == 'bone41' or i == 371,
    'f_104g': lambda e, i, last: last == 'bone38' and abs(abs(e['to'][0] - e['from'][0]) - 12.71) >= 0.05,
}


def committed(n):
    """The definition as HEAD has it. Another session is re-placing every seat in the working tree, and the
    room is measured from the seats as they stood when these rules were tuned."""
    import subprocess
    text = subprocess.run(['git', '-C', 'F:/Java/AshVehicles', 'show',
                           f'HEAD:src/main/resources/data/ashvehicles/ashvehicles/aircraft/{n}.json'],
                          capture_output=True, check=True).stdout.decode('utf-8')
    import json
    return json.loads(text)


def old_interior(n, m, d, room=None):
    d = committed(n)
    room = dict(ROOM, **ROOMS.get(n, {}), **(room or {}))
    U = 16 / d['model']['scale']
    A = np.asarray(m.texture())
    S = seats_model(d)
    groups = EXTRA_GROUPS.get(n, set())
    keepc = KEEP_COLOURS.get(n, set())
    skin = skin_colours(m, d, A)
    from listing import eyes_model
    eyes = eyes_model(d)
    out = []
    for e in m.elements:
        P = corners(m, e); lo, hi = P.min(0), P.max(0)
        inside = any(lo[0] >= p[0] - room['w'] * U and hi[0] <= p[0] + room['w'] * U and
                     lo[1] >= p[1] - room['below'] * U and hi[1] <= p[1] + room['above'] * U and
                     lo[2] >= p[2] - room['ahead'] * U and hi[2] <= p[2] + room['behind'] * U for p in S)
        names = [g.get('name') or '' for g in m.chain(e)]
        # a whole cockpit group goes, wherever its cubes reach (the old template copies are bigger than the room)
        whole = any(GROUPS.match(x) for x in names)
        # the template copies (cockpit / cockpit2) carry their own HUD glass, which goes with them;
        # the older groups (Cockpit, cokpit) may hold the canopy, whose glass stays
        template_copy = any(x in ('cockpit', 'cockpit2') for x in names)
        if whole and (template_copy or not glassy(m, e, A)) and top_colour(m, e, A) not in keepc:
            out.append(e)
            continue
        idx = m.elements.index(e)
        rule = MATERIAL.get(n)
        # the painters' own interior (dials are cut out round the face, so they read as glass)
        if inside and rule and rule(e, idx, names[-1] if names else ''):
            out.append(e)
            continue
        box = EYE_BOXES.get(n)
        if box and names and names[-1] in box[3] and idx not in box[4] and not glassy(m, e, A):
            eye = eyes[0]
            R = (P - eye) / U * np.array([1, 1, -1])
            rl, rh = R.min(0), R.max(0)
            if all(box[i][0] <= rl[i] and rh[i] <= box[i][1] for i in range(3)):
                out.append(e)
                continue
        if not inside or glassy(m, e, A):
            continue
        if names and names[-1] in KEEP_GROUPS.get(n, ()):
            continue
        named = any(x in groups for x in names)
        rule = MATERIAL.get(n)
        if rule and rule(e, m.elements.index(e), names[-1] if names else ''):
            named = True
        c = top_colour(m, e, A)
        if c in keepc:
            continue
        if named:
            out.append(e)
        elif c in PALETTE:
            share, skinny = palette_share(m, e, A, skin)
            # a skin panel whose inner face was painted the tub colour keeps its outer skin
            if share >= 0.75 and skinny < 0.5:
                out.append(e)
    return out
