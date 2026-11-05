"""Yak-9U, P-51D and Ju-87D: the three WWII props share one model template (seat 'bone5', a 56-cube propeller,
tyres in rotated sets). Lay out per-face UVs (cockpit 4 px/unit, glass 2, the rest 1) on a 1024 sheet and paint
them in the bundled aircraft's habits (house / house2).
usage: python paint_ww2.py <id> <in.bbmodel> <out.bbmodel> <sheet.png> [views.png]"""
import sys, math
sys.path.insert(0, r'F:\Java\AshVehicles\drafts\paint_lib')
import numpy as np
import bb, house
from house import hexc, hsh, soviet_star, us_insignia, _pixelate, _rgba, dilate
from house2 import Painter

SIZE = 1024

# -- letters the house font lacks ------------------------------------------------------------
house.FONT.update({
    'B': ['110', '101', '110', '101', '110'], 'C': ['111', '100', '100', '100', '111'],
    'D': ['110', '101', '101', '101', '110'], 'E': ['111', '100', '110', '100', '111'],
    'K': ['101', '101', '110', '101', '101'], 'T': ['111', '010', '010', '010', '010'],
    'N': ['101', '111', '111', '111', '101'], '+': ['000', '010', '111', '010', '000'],
    ' ': ['000', '000', '000', '000', '000'], 'S': ['011', '100', '010', '001', '110'],
})


def text(txt, fill, edge=None, cell=1):
    return house.pixel_text(txt, fill, edge, cell)


def balkenkreuz(size, black, white):
    """black cross with white flanks and a thin black edge outside the white."""
    def draw(d, s):
        S = size * s
        c = S / 2
        a, b, k = S * 0.50, S * 0.30, S * 0.16       # outer black arm, white arm, inner black arm (half widths ~)
        for half, col in ((S * 0.5, black), (S * 0.5 - s, white)):
            w = half * 0.36
            d.rectangle((c - half, c - w, c + half, c + w), fill=_rgba(col))
            d.rectangle((c - w, c - half, c + w, c + half), fill=_rgba(col))
        w = S * 0.5 * 0.17
        L = S * 0.5 - 2.2 * s
        d.rectangle((c - L, c - w, c + L, c + w), fill=_rgba(black))
        d.rectangle((c - w, c - L, c + w, c + L), fill=_rgba(black))
    return _pixelate(draw, size, size)


def sz(e):
    return np.abs(np.array(e['to'], float) - e['from'])


def gear_part(e):
    s = sz(e)
    if s[2] > 1.5 * s[1] and s[0] < s[1]:
        return 'tyre'
    if abs(s[1] - s[2]) < 0.25 and s[0] < s[1]:
        return 'hub'
    return 'strut'


GEAR_GROUPS = ('tya', 'tya2', 'tya3', 'Bgear', 'Lgear', 'Rgear', 'Bleg')


def classify_common(e, idx, last, glass_group, extra):
    if idx in extra:
        return extra[idx]
    if last == glass_group:
        return 'glass'
    if last == 'bone5':
        s = sz(e)
        return 'interior' if s.max() > 19 or (s[0] < 8 and s[2] > 8.5 and s[1] > 5) else 'seat'
    if last == 'propeller':
        return 'blade' if sz(e)[1] >= 20 else 'spinner'
    if last in GEAR_GROUPS:
        return gear_part(e)
    return 'skin'


# -- painting ---------------------------------------------------------------------------------
class WarPainter(Painter):
    GX0, GZ0, GNX, GNZ, GY0, GNY = -200, -200, 400, 400, -20, 160

    def build_maps(self):
        super().build_maps()
        sp = [f['P'] for f in self.faces if f['mat'] == 'spinner']
        Q = np.concatenate(sp)
        self.prop_axis = (Q[:, 0].mean(), Q[:, 1].mean())
        bl = np.concatenate([f['P'] for f in self.faces if f['mat'] == 'blade'])
        self.prop_r = np.hypot(bl[:, 0] - self.prop_axis[0], bl[:, 1] - self.prop_axis[1]).max()
        g = [f['P'] for f in self.faces if f['mat'] == 'glass']
        self.glass_c = np.concatenate(g).mean(0)

    def skin(self, f):
        C = super().skin(f)
        hook = self.cfg.get('skin_hook')
        if hook:
            C = hook(self, f, C)
        return C

    def glass(self, f):
        """clear panes; the frame is what cfg['frames'] says for this pane, a streak on the outward face."""
        P, n = f['P'], f['n']
        A = np.zeros((len(P), 4), np.float32)
        i, j, nw, nh = f['i'], f['j'], f['nw'], f['nh']
        col = self.cfg['frame']
        if min(nw, nh) <= 2:
            A[:, :3] = col; A[:, 3] = 1
            return A
        rim = self.cfg['frames'](f, i, j, nw, nh)
        A[rim, :3] = col; A[rim, 3] = 1
        c = P.mean(0) - self.glass_c
        if float(n @ c) > 0:
            s = (P[:, 2] * 0.8 + np.abs(P[:, 0]) * 1.2 + P[:, 1]) % 15
            streak = (s < 0.7) & ~rim & ((P[:, 2] % 13) < 5)
            A[streak, :3] = hexc('#E9F4FA'); A[streak, 3] = 1
        return A

    def store(self, f, kind):
        P, n, i, j, nw, nh = f['P'], f['n'], f['i'], f['j'], f['nw'], f['nh']
        N = len(P)
        cfg = self.cfg
        tl = (i == 0) | (j == 0)
        br = ((i == nw - 1) | (j == nh - 1)) & ~tl
        if kind == 'blade':
            r = np.hypot(P[:, 0] - self.prop_axis[0], P[:, 1] - self.prop_axis[1])
            C = np.tile(cfg['blade'], (N, 1))
            C[tl] *= 1.25
            tip = cfg.get('blade_tip')
            if tip is not None:
                C[r > self.prop_r - 3] = tip
            return C
        if kind == 'spinner':
            C = np.tile(cfg['spinner'], (N, 1))
            C[tl] *= 1.07
            C[br] *= 0.82
            return C
        if kind == 'door':
            C = cfg['scheme'](P, n, True, f).astype(np.float32)
            if min(nw, nh) > 4:
                C[tl] *= cfg['light_k']; C[br] *= cfg['dark_k']
            return C
        if kind == 'gun':
            C = np.tile(hexc('#2F3236'), (N, 1)); C[tl] *= 1.2; return C
        if kind == 'dark':
            return np.tile(hexc('#1E2022'), (N, 1))
        if kind == 'metal':
            C = np.tile(hexc('#8E9396'), (N, 1)); C[tl] *= 1.08; C[br] *= 0.78; return C
        if kind == 'exhaust':
            C = np.tile(hexc('#3A3532'), (N, 1))
            if abs(n[0]) > 0.5 or n[1] > 0.5:
                stack = (np.floor(P[:, 2]) % 5) < 3
                C[stack] = hexc('#6A5A4C')
                C[stack & ((np.floor(P[:, 2]) % 5) == 0)] = hexc('#8A7460')
            return C
        if kind == 'grille':
            C = cfg['scheme'](P, n, True, f).astype(np.float32)
            if n[2] < -0.5:
                C[:] = hexc('#1C1E21')
                C[(j % 2) == 0] = hexc('#3A3D40')
                C[tl | br] = cfg['scheme'](P[:1], n, True, f)[0] * 0.8
            return C
        return super().store(f, kind)


# -- shared scheme helpers --------------------------------------------------------------------
def step(v, k=3):
    return np.floor(v / k) * k


def flat(upper, lower):
    U, L = hexc(upper), hexc(lower)
    return lambda P, n, low, f: np.tile(L if low else U, (len(P), 1))


def side_decal(img, x, y, z, region, up=(0, 1, 0)):
    """on both sides of the fuselage, each reading nose-left (r = u x n)."""
    out = []
    for s in (1, -1):
        reg = (lambda s: lambda P: (np.sign(P[:, 0]) == s) & region(P))(s)
        out.append((img, (s * x, y, z), (0, 0, -1) if s > 0 else (0, 0, 1), up,
                    (lambda s: lambda n: n[0] * s > 0.5)(s), reg))
    return out


def wing_decal(img, x, y, z, below, region=None):
    reg = (lambda s: lambda P: (np.sign(P[:, 0]) == s) & (np.abs(P[:, 0]) > 20))(np.sign(x))
    if region is not None:
        r0 = reg; reg = lambda P: r0(P) & region(P)
    nok = (lambda n: n[1] < -0.8) if below else (lambda n: n[1] > 0.8)
    return [(img, (x, y, z), (-1, 0, 0) if below else (1, 0, 0), (0, 0, -1), nok, reg)]


def common(**kw):
    base = dict(edge_light=hexc('#E2E6E9'), stencil=None, walkway=None, rivets=True,
                dark_k=0.80, light_k=1.10, rivet_k=0.88, slot=hexc('#2E3236'),
                frame_glass=hexc('#CFE3EE'), gear=dict(hub=hexc('#B9BDBF'), strut=hexc('#C9CCCD')),
                stores=dict(), blade=hexc('#232426'), blade_tip=None)
    base.update(kw)
    return base


# ============================================================================================
# Yak-9U: AMT-11 blue-grey and AMT-12 dark grey over AMT-7 light blue, red spinner, white number
# ============================================================================================
def yak9(m):
    G1, G2, LOW = hexc('#7D8A96'), hexc('#525B64'), hexc('#A9BAC8')

    def scheme(P, n, low, f):
        if low:
            return np.tile(LOW, (len(P), 1))
        x, y, z = step(P[:, 0]), step(P[:, 1]), step(P[:, 2])
        # big angular blotches across the top and down the flanks, 3-unit steps
        v = np.sin(x * 0.045 + z * 0.032 + 0.6) + np.sin(z * 0.05 - x * 0.021 + y * 0.04 + 2.1)
        C = np.tile(G1, (len(P), 1))
        C[v > 0.55] = G2
        # the lower flank follows the underside: AMT-7 below y of the wing root line
        if abs(n[0]) > 0.5:
            side = np.abs(P[:, 0]) < 16
            C[side & (P[:, 1] < cut_y(P[:, 2]))] = LOW
        return C

    def cut_y(z):          # the demarcation line along the fuselage side
        return np.interp(z, [-130, -60, 0, 60, 100], [44, 42, 44, 52, 58])

    def frames(f, i, j, nw, nh):
        e = f['idx']
        rim = (i == 0) | (j == 0) | (i == nw - 1) | (j == nh - 1)
        if e in (192, 196):                # windscreen and the fixed rear glazing: framed all round
            return rim
        P = f['P']
        z = P[:, 2]
        hoop = (np.abs(z - (-45.5)) < 0.8) | (np.abs(z - (-20.5)) < 0.8)       # the sliding hood's two hoops
        if e in (194, 195):
            hoop |= (i == 0) | (i == nw - 1) | (j == 0) | (j == nh - 1)
            hoop &= ~((np.abs(z) < 19.9) & (z < -21.3) & (z > -44.6) & (P[:, 1] > 70.5))
        return hoop

    extra = {114: 'door', 120: 'door'}
    star = soviet_star(17, hexc('#C8202A'), hexc('#F2F2EE'))
    fstar = soviet_star(19, hexc('#C8202A'), hexc('#F2F2EE'))
    wstar = soviet_star(25, hexc('#C8202A'), hexc('#F2F2EE'))
    num = text('34', hexc('#F2F2EE'), None, 2)
    decals = side_decal(star, 7, 52, 48, lambda P: (np.abs(P[:, 0]) > 3) & (P[:, 2] > 25) & (P[:, 2] < 72)) \
        + side_decal(num, 12, 49.5, -30, lambda P: (np.abs(P[:, 0]) > 9) & (P[:, 2] < -4) & (P[:, 2] > -60)) \
        + side_decal(fstar, 1, 79, 75, lambda P: (P[:, 1] > 67) & (P[:, 2] > 58) & (P[:, 2] < 87.5)) \
        + wing_decal(wstar, -100, 0, WING_Z.get(('yak_9', -100), -55), True) \
        + wing_decal(wstar, 100, 0, WING_Z.get(('yak_9', 100), -55), True)

    def hook(p, f, C):
        P, n = f['P'], f['n']
        # spinner-red nose ring? no: the Yak-9U wore plain cowlings; exhaust soot on the flanks
        if abs(n[0]) > 0.5:
            soot = (P[:, 2] > -112) & (P[:, 2] < -84) & (np.abs(P[:, 1] - 52) < 3) & (np.abs(P[:, 0]) > 7)
            C[soot] = hexc('#3E4246')
            C[soot & ((np.floor(P[:, 2]) % 4) == 0)] = hexc('#2C2F33')
        return C

    return dict(cls=lambda e, idx, last: classify_common(e, idx, last, 'bone4', extra)), common(
        scheme=scheme, frames=frames, frame=hexc('#59626B'), spinner=hexc('#C8202A'), blade=hexc('#2A2B2D'),
        edge_light=hexc('#C7D0D8'), gear=dict(hub=hexc('#A9BAC8'), strut=hexc('#B5BCC2')),
        fin=lambda P: (np.abs(P[:, 0]) < 2.6) & (P[:, 1] > 64) & (P[:, 2] > 60),
        surfaces=('Bflap', 'Vflap', 'Rflap', 'Lflap'), vertical_surfaces=('Vflap',),
        fus_half=12, fus_lines=[4, 8], wing_cuts=[30, 52, 74, 98, 122],
        stations=np.arange(-128.0, 110, 19.0), side_lines=[46, 58],
        tub=(11.5, 50, 72, -53, 8),
        interior=dict(tub=hexc('#727B80'), sill=hexc('#8C959A'), panel=hexc('#2E3236'), panel_dark=hexc('#1D1F21'),
                      dial=hexc('#121417'), dial_ring=hexc('#CFD3D0'), switch=hexc('#C8202A'), seat=hexc('#6A7176'),
                      seat2=hexc('#5E656A'), seat_rim=hexc('#33383B'), seat_frame=hexc('#4A5054')),
        skin_hook=hook, decals=decals, dense2=(34, 35, 36, 37, 38, 51, 56, 88, 93, 52, 53, 54, 55, 89, 90, 91, 92))


# ============================================================================================
# P-51D: natural metal, olive-drab anti-glare, yellow nose of the 361st FG, invasion stripes below
# ============================================================================================
def p51(m):
    U, L = hexc('#B6BEC5'), hexc('#C2C8CD')
    OD, YEL, BLK, WHT = hexc('#4E5236'), hexc('#E3C12C'), hexc('#1E1E1E'), hexc('#F2F2EE')

    def scheme(P, n, low, f):
        return np.tile(L if low else U, (len(P), 1))

    def frames(f, i, j, nw, nh):
        e = f['idx']
        rim = (i == 0) | (j == 0) | (i == nw - 1) | (j == nh - 1)
        if e in (172, 173, 174, 177, 178):     # the windscreen: framed
            return rim
        P = f['P']
        sill = P[:, 1] < 51.2                 # the bubble has only its sill rail
        return sill & rim

    def stripes(a, a0):
        k = np.floor((a - a0) / 9)
        on = (k >= 0) & (k < 5)
        return on, (k % 2) == 0           # white first

    def hook(p, f, C):
        P, n = f['P'], f['n']
        ax = np.abs(P[:, 0])
        # olive drab anti-glare panel ahead of the windscreen
        if n[1] > 0.35:
            ag = (ax < 7.5) & (P[:, 2] < -33) & (P[:, 2] > -93) & (P[:, 1] > 48)
            C[ag] = OD
        # the yellow nose band (361st FG)
        nose = P[:, 2] < -91
        C[nose] = YEL
        C[nose & (np.floor(P[:, 2]) == -91)] = YEL * 0.8
        # invasion stripes under the wings and round the lower rear fuselage
        if n[1] < -0.5:
            on, w = stripes(ax, 52)
            on &= ax > 14
            C[on & w] = WHT; C[on & ~w] = BLK
        fus = ax < 13
        if fus.any() and (n[1] < -0.35 or abs(n[0]) > 0.5):
            on, w = stripes(P[:, 2], 52)
            low = fus & (P[:, 1] < 40.5)
            C[on & w & low] = WHT; C[on & ~w & low] = BLK
        return C

    extra = {3: 'door', 22: 'door', 95: 'exhaust', 96: 'exhaust', 114: 'grille'}
    extra.update({k: 'gun' for k in range(181, 187)})
    for k in (0, 1, 2, 9, 10, 11, 12, 13, 19, 20, 21):
        extra[k] = 'strut'
    ins = us_insignia(11, hexc('#1F3F86'), WHT, hexc('#B22234'))
    wins = us_insignia(15, hexc('#1F3F86'), WHT, hexc('#B22234'))
    code1, code2 = text('B7', BLK, None, 2), text('R', BLK, None, 2)
    serial = text('413926', BLK, None, 1)
    decals = side_decal(ins, 9, 42, 46, lambda P: (np.abs(P[:, 0]) > 4) & (P[:, 2] > 25) & (P[:, 2] < 68)) \
        + side_decal(code1, 9, 42, 20, lambda P: (np.abs(P[:, 0]) > 4) & (P[:, 2] > 5) & (P[:, 2] < 34)) \
        + side_decal(code2, 9, 41.5, 70, lambda P: (np.abs(P[:, 0]) > 6.3) & (P[:, 1] < 46.8) & (P[:, 2] > 60) & (P[:, 2] < 80)) \
        + wing_decal(wins, -100, 0, WING_Z.get(('p_51', -100), -30), False) \
        + wing_decal(wins, 100, 0, WING_Z.get(('p_51', 100), -30), True)

    return dict(cls=lambda e, idx, last: classify_common(e, idx, last, 'cokpit', extra)), common(
        scheme=scheme, frames=frames, frame=hexc('#8E969C'), spinner=YEL, blade=hexc('#232426'), blade_tip=YEL,
        gear=dict(hub=hexc('#B9BDBF'), strut=hexc('#C9CCCD')),
        fin=lambda P: (np.abs(P[:, 0]) < 3.2) & (P[:, 1] > 52) & (P[:, 2] > 84),
        surfaces=('Bflap', 'Vflap', 'Rflap', 'Lflap'), vertical_surfaces=('Vflap',),
        fus_half=13, fus_lines=[4, 9], wing_cuts=[30, 50, 70, 92, 114],
        stations=np.arange(-104.0, 110, 18.0), side_lines=[30, 44],
        tub=(10.5, 44, 64, -36, 18),
        interior=dict(tub=hexc('#555D3A'), sill=hexc('#6B7349'), panel=hexc('#2A2B2C'), panel_dark=hexc('#1B1C1D'),
                      dial=hexc('#111214'), dial_ring=hexc('#D9D9D2'), switch=hexc('#C8302A'), seat=hexc('#5C5C3B'),
                      seat2=hexc('#4D4D30'), seat_rim=hexc('#2E2E1E'), seat_frame=hexc('#3E4042')),
        skin_hook=hook, decals=decals)


# ============================================================================================
# Ju-87D: RLM 70/71 splinter over RLM 65, eastern-front yellow band and wingtips, crosses, codes
# ============================================================================================
def ju87(m):
    R70, R71, R65 = hexc('#353B2B'), hexc('#4A5240'), hexc('#8FA6B6')
    YEL, BLK, WHT = hexc('#D9A51C'), hexc('#1E1E1E'), hexc('#F2F2EE')

    def splinter(P, n):
        # straight-edged splinters: cells of two oblique families of cuts, each cell one of the two greens
        # by a hash, so neighbouring cells merge into irregular polygons; 2-unit steps keep the edges clean stairs
        x, y, z = np.floor(P[:, 0] / 2) * 2, np.floor(P[:, 1] / 2) * 2, np.floor(P[:, 2] / 2) * 2
        if abs(n[1]) >= 0.5:
            k1, k2, sd = np.floor((z + 0.7 * x) / 34), np.floor((x - 0.45 * z + 400) / 41), 61
        else:
            k1, k2, sd = np.floor((z + 1.6 * y) / 30), np.floor((y - 0.35 * z + 400) / 26), 62 + (n[0] > 0)
        a = (hsh(k1.astype(int), k2.astype(int), seed=sd) > 0.5).astype(int)
        C = np.tile(R71, (len(P), 1))
        C[(a % 2) == 0] = R70
        return C

    def scheme(P, n, low, f):
        if low:
            return np.tile(R65, (len(P), 1))
        C = splinter(P, n)
        if abs(n[0]) > 0.5 and np.abs(P[:, 0]).max() < 16:          # flanks: RLM 65 below the soft line
            C[P[:, 1] < np.interp(P[:, 2], [-100, -40, 40, 150], [46, 50, 54, 58])] = R65
        return C

    def frames(f, i, j, nw, nh):
        rim = (i == 0) | (j == 0) | (i == nw - 1) | (j == nh - 1)
        z = f['P'][:, 2]
        bars = ((np.floor(z) + 28) % 9) == 0                       # the greenhouse's frames every 9 units
        return rim | bars

    def hook(p, f, C):
        P, n = f['P'], f['n']
        ax = np.abs(P[:, 0])
        band = (P[:, 2] > 96) & (P[:, 2] < 108) & (ax < 12)
        C[band] = YEL
        if n[1] < -0.5:
            C[ax > 136] = YEL
        return C

    extra = {27: 'dark', 28: 'dark', 29: 'dark', 33: 'grille', 121: 'gun', 123: 'gun',
             126: 'metal', 127: 'metal', 138: 'metal', 139: 'metal'}
    for k in (125, 128, 129, 130, 131, 137, 140, 141, 142, 143):
        extra[k] = 'skin'
    cross = balkenkreuz(17, BLK, WHT)
    wcross = balkenkreuz(25, BLK, WHT)
    c1, c2 = text('S2', BLK, None, 2), text('AC', BLK, None, 2)
    def one_side(img, sgn, z, region):
        return [(img, (sgn * 9, 62, z), (0, 0, -1) if sgn > 0 else (0, 0, 1), (0, 1, 0),
                 (lambda n: n[0] * sgn > 0.5), (lambda P: (np.sign(P[:, 0]) == sgn) & region(P)))]
    fore = lambda P: (np.abs(P[:, 0]) > 3) & (P[:, 2] > 25) & (P[:, 2] < 58)
    aft = lambda P: (np.abs(P[:, 0]) > 2) & (P[:, 2] > 108) & (P[:, 2] < 134)
    # the code reads S2+AC left to right on both sides, so the unit code is forward to port, aft to starboard
    decals = side_decal(cross, 9, 62, 72, lambda P: (np.abs(P[:, 0]) > 3) & (P[:, 2] > 50) & (P[:, 2] < 94)) \
        + one_side(c1, -1, 40, fore) + one_side(c2, -1, 120, aft) + one_side(c2, 1, 40, fore) + one_side(c1, 1, 120, aft) \
        + wing_decal(wcross, -112, 0, WING_Z.get(('ju_87d', -112), -20), False) \
        + wing_decal(wcross, 112, 0, WING_Z.get(('ju_87d', 112), -20), False) \
        + wing_decal(wcross, -100, 0, WING_Z.get(('ju_87d', -100), -20), True) \
        + wing_decal(wcross, 100, 0, WING_Z.get(('ju_87d', 100), -20), True)

    return dict(cls=lambda e, idx, last: classify_common(e, idx, last, 'canopy', extra)), common(
        scheme=scheme, frames=frames, frame=hexc('#2F3428'), spinner=R70, blade=hexc('#2B3024'),
        edge_light=hexc('#7C838B'), light_k=1.12, gear=dict(hub=hexc('#4A5240'), strut=hexc('#8B8E84')),
        fin=lambda P: (np.abs(P[:, 0]) < 3.2) & (P[:, 1] > 79) & (P[:, 2] > 120),
        surfaces=('BFlap', 'VFlap', 'RFlap', 'LFlap'), vertical_surfaces=('VFlap',),
        fus_half=12, fus_lines=[4, 8], wing_cuts=[34, 62, 90, 118, 146],
        stations=np.arange(-98.0, 160, 20.0), side_lines=[48, 66],
        tub=(10, 66, 84, -36, 22),
        interior=dict(tub=hexc('#43474A'), sill=hexc('#5A5F63'), panel=hexc('#2C2F31'), panel_dark=hexc('#1B1D1F'),
                      dial=hexc('#111214'), dial_ring=hexc('#CFD3D0'), switch=hexc('#C8202A'), seat=hexc('#4E5254'),
                      seat2=hexc('#44484A'), seat_rim=hexc('#26292B'), seat_frame=hexc('#3A3D40')),
        skin_hook=hook, decals=decals)


CONFIGS = {'yak_9': yak9, 'p_51': p51, 'ju_87d': ju87}
WING_Z = {}
STAR_X = {'yak_9': (100,), 'p_51': (100,), 'ju_87d': (100, 112)}


def wing_mid(m, cls, x):
    """the middle of the wing chord at span station x, from the wing's top faces."""
    zs = []
    for e in m.elements:
        ch = [g['name'] for g in m.chain(e)]
        last = ch[-1] if ch else ''
        if 'wing' not in last.lower():
            continue
        t, s = np.meshgrid(np.linspace(0, 1, 80), np.linspace(0, 1, 80))
        P = m.to_world(e, bb.face_point(e, 'up', t.ravel(), s.ravel()))
        zs.append(P[np.abs(P[:, 0] - x) < 1.5, 2])
    z = np.concatenate(zs)
    return float((z.min() + z.max()) / 2)


if __name__ == '__main__':
    ident, src, dst, png = sys.argv[1:5]
    m = bb.Model(src)
    for x in STAR_X[ident]:
        for sx in (x, -x):
            WING_Z[(ident, sx)] = wing_mid(m, None, sx)
    print('wing mid', {k: round(v, 1) for k, v in WING_Z.items()})
    c, cfg = CONFIGS[ident](m)
    cfg['classify'] = c['cls']
    old_name = m.d['textures'][0].get('name', ident + '.png')
    base = house.density_for(cfg, m)
    d2 = set(cfg.get('dense2', ()))
    idx_of = {e['uuid']: k for k, e in enumerate(m.elements)}
    dens = lambda e, f: max(base(e, f), 2 if idx_of[e['uuid']] in d2 else 1)
    used = house.layout(m, dens, SIZE, name=old_name)
    print(ident, 'uv rows used', used, 'of', SIZE)
    m.res = (SIZE, SIZE)
    img = WarPainter(m, cfg).paint()
    img.save(png)
    m.set_texture(img)
    m.save(dst)
    if len(sys.argv) > 5:
        bb.sheet(m, img, sys.argv[5], scale=2.2)
    print('painted', dst)
