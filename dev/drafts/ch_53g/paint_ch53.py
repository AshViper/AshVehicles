"""CH-53G (German, overall bronze green): lay out per-face UVs (1 px/unit; the rotor blades and the tail rotor too)
on one sheet and paint it in the bundled aircraft's habits (house / house2). The cockpit is not painted here:
cockpit_ch53.py puts the F-22 template in afterwards, into the free part of this sheet.
usage: python paint_ch53.py <in.bbmodel> <out.bbmodel> <sheet.png>"""
import os, sys, math
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'paint_lib'))
import numpy as np
import bb, house
from house import hexc, hsh, pixel_text, _pixelate, _rgba, dilate
from house2 import Painter
from aircraft3 import side_decal

SIZE = 1024
UPPER, LOWER = hexc('#4C5145'), hexc('#53584C')
BLACK, WHITE, RED = hexc('#1E1E1E'), hexc('#F2F2EE'), hexc('#C8202A')
CABIN, CABIN_FLOOR = hexc('#5D6355'), hexc('#3D403A')
PIT, PIT_FLOOR = hexc('#2E302E'), hexc('#232523')
HULL = ('body', 'body2', 'nose', 'nose2', 'ramp')
WHEELS = {'wheel_l1', 'wheel_l2', 'wheel_r1', 'wheel_r2', 'wheel_n1', 'wheel_n2'}
STRUTS = {'gear_left', 'gear_right', 'gear_nose', 'nose_fender'}
GUNS = {'gun_left', 'gun_right', 'gun_left_barrel', 'gun_right_barrel'}

house.FONT.update({'+': ['000', '010', '111', '010', '000']})


def corners(m, e):
    (x1, y1, z1), (x2, y2, z2) = e['from'], e['to']
    return m.to_world(e, np.array([[x, y, z] for x in (x1, x2) for y in (y1, y2) for z in (z1, z2)], float))


def classify_all(m):
    mats = {}
    for e in m.elements:
        ch = [g['name'] for g in m.chain(e)]
        last = ch[-1] if ch else ''
        size = sorted(abs(b - a) for a, b in zip(e['from'], e['to']))
        C = corners(m, e); c = C.mean(0)
        if last == 'rotor':
            mat = 'blade' if size[2] > 100 else 'cuff' if size[2] > 40 else 'rotor_hub'
        elif last == 'tail_rotor':
            mat = 'tblade' if size[2] > 20 else 'rotor_hub'
        elif last in WHEELS: mat = 'tyre'
        elif last in STRUTS: mat = 'strut'
        elif last in GUNS: mat = 'belt' if e['name'] == 'belt_box' else 'gun'
        elif last in ('windows_left', 'windows_right'): mat = 'window'
        elif last in ('nose', 'nose2') and size[0] <= 0.7 and c[1] > 33 and c[2] < -60: mat = 'frame'
        else: mat = 'skin'
        mats[e['uuid']] = (mat, last)
    return mats


def density(mats):
    return lambda e, f: 1


CROSS = ['...BBBBB...', '....BBB....', '....BBB....', 'B...BBB...B', 'BBBBBBBBBBB', 'BBBBBBBBBBB',
         'BBBBBBBBBBB', 'B...BBB...B', '....BBB....', '....BBB....', '...BBBBB...']


def cross(size=13):
    """the Bundeswehr cross: black, arms flaring at the ends, a white rim one pixel wide (drawn by hand: a
    polygon pixelated at 11 px came out as a blob)."""
    black = np.pad(np.array([[c == 'B' for c in row] for row in CROSS]), 1)
    rim = dilate(black) & ~black
    out = np.zeros(black.shape + (4,), np.float32)
    out[rim, :3] = WHITE; out[rim, 3] = 1
    out[black, :3] = BLACK; out[black, 3] = 1
    return out


def top_decal(img, x, z):
    """on the upper deck, reading from the nose (image up = forward, right = +x)."""
    region = lambda P: (np.abs(P[:, 0] - x) < img.shape[1]) & (P[:, 1] > 60)
    return [(img, (x, 0, z), (1, 0, 0), (0, 0, -1), lambda n: n[1] > 0.8, region)]


class StallionPainter(Painter):
    GX0, GZ0, GNX, GNZ, GY0, GNY = -60, -110, 120, 390, -5, 145

    def skin(self, f):
        C = super().skin(f)
        P, n = f['P'], f['n']
        if f['last'] in HULL:
            C = self.inside(C, f)
        # anti-collision beacons: on top of the tail boom, and under the cabin
        top = (np.abs(P[:, 0]) < 1.5) & (np.abs(P[:, 2] - 165) < 1.5) & (n[1] > 0.7)
        bot = (np.abs(P[:, 0]) < 1.5) & (np.abs(P[:, 2] - 10) < 1.5) & (n[1] < -0.7) & (P[:, 1] < 16)
        C[top | bot] = RED
        if f['last'].startswith('engine'):
            C = self.engine(C, f)
        return C

    def inside(self, C, f):
        """faces seen from the cockpit and the cabin: the walls, floor and bulkhead in the interior colours."""
        P, n = f['P'], f['n']
        e = f['e']
        cab = (np.abs(P[:, 0]) < 19.3) & (P[:, 1] > 12.5) & (P[:, 1] < 64) & (P[:, 2] > -97) & (P[:, 2] < 128)
        inward = (n[0] * np.sign(P[:, 0]) < -0.3) & (np.abs(P[:, 0]) > 2)
        floor = (n[1] > 0.5) & (P[:, 1] < 21)
        roof = (n[1] < -0.5) & (P[:, 1] > 30)
        size = np.abs(np.subtract(e['to'], e['from']))
        bulkhead = sorted(size)[1] > 30 and sorted(size)[0] < 1.5 and -70 < P[:, 2].mean() < -64
        sel = cab & (inward | floor | roof)
        if bulkhead:
            sel = np.ones(len(P), bool)
        if not sel.any():
            return C
        pit = P[:, 2] < -67.5 if not bulkhead else np.full(len(P), n[2] < 0)
        wall = np.where(pit[:, None], PIT, CABIN)
        flo = np.where(pit[:, None], PIT_FLOOR, CABIN_FLOOR)
        Cn = np.where((floor & ~bulkhead)[:, None], flo, wall).astype(np.float32)
        i, j = f['i'], f['j']
        Cn[(i == 0) | (j == 0)] *= 1.15
        Cn[(i == f['nw'] - 1) | (j == f['nh'] - 1)] *= 0.8
        # the cabin: a row of troop-seat frames along each wall, a stripe of webbing
        web = ~pit & inward & (np.floor(P[:, 1]) % 9 == 4) & (P[:, 1] < 40)
        Cn[web] *= 0.82
        C[sel] = Cn[sel]
        return C

    def engine(self, C, f):
        P, n = f['P'], f['n']
        if n[2] < -0.7 and P[:, 2].mean() < -50:            # the intake: dark, a ring and the hub
            cx = 17.4 * np.sign(P[:, 0].mean())
            r = np.hypot(P[:, 0] - cx, P[:, 1] - 51)
            C[:] = hexc('#1C1E21')
            C[np.abs(r - 5) < 0.6] = hexc('#3A3D40')
            C[r < 2] = hexc('#55595D')
        elif n[2] > 0.7 and P[:, 2].mean() > 5:              # the exhaust
            C[:] = hexc('#2B2A28')
            C[(f['i'] == 0) | (f['j'] == 0) | (f['i'] == f['nw'] - 1) | (f['j'] == f['nh'] - 1)] = hexc('#5A5650')
        return C

    def window(self, f):
        P, n = f['P'], f['n']
        i, j, nw, nh = f['i'], f['j'], f['nw'], f['nh']
        C = np.tile(hexc('#26323A'), (len(P), 1))
        rim = (i == 0) | (j == 0) | (i == nw - 1) | (j == nh - 1)
        C[rim] = hexc('#3E4349')
        if abs(n[0]) > 0.7 and min(nw, nh) > 3:
            s = (P[:, 2] * 0.9 + P[:, 1] * 1.4) % 14
            C[(s < 0.8) & ~rim] = hexc('#8FA6B2')
        return C

    def blade(self, f, mat):
        P = f['P']
        hub = self.hub if mat in ('blade', 'cuff') else self.thub
        if mat == 'tblade':
            r = np.hypot(P[:, 1] - hub[1], P[:, 2] - hub[2])
            C = np.tile(hexc('#3A3D3F'), (len(P), 1))
            C[r > self.tR - 2] = RED
            C[(r > self.tR - 4) & (r <= self.tR - 2)] = WHITE
            C[(r > self.tR - 6) & (r <= self.tR - 4)] = RED
            return C
        r = np.hypot(P[:, 0] - hub[0], P[:, 2] - hub[2])
        if mat == 'cuff':
            C = np.tile(hexc('#4A4D50'), (len(P), 1))
            C[(f['i'] == 0) | (f['j'] == 0)] *= 1.12
            return C
        C = np.tile(hexc('#2F3234'), (len(P), 1))
        C[r > self.R - 5] = hexc('#C9B458')
        C[(np.floor(r) % 24 == 0) & (r < self.R - 5)] *= 0.8          # the blade's pocket joints
        return C

    def metal(self, f, col, light=1.12, dark=0.78):
        C = np.tile(hexc(col), (len(f['P']), 1))
        C[(f['i'] == 0) | (f['j'] == 0)] *= light
        C[(f['i'] == f['nw'] - 1) | (f['j'] == f['nh'] - 1)] *= dark
        return C

    def wheel(self, f):
        P, n = f['P'], f['n']
        cy, cz, R = self.wheel_box[f['last']]
        C = np.tile(hexc('#262728'), (len(P), 1))
        if abs(n[0]) > 0.5:
            r = np.hypot(P[:, 1] - cy, P[:, 2] - cz)
            C[r < R * 0.58] = hexc('#4C5145')
            C[np.abs(r - R * 0.58) < 0.6] = hexc('#3A3E35')
            C[r < 1.0] = hexc('#2A2C2E')
        else:
            C[(f['i'] % 2) == 0] *= 0.75
        return C

    def paint(self):
        ps = lambda g: np.concatenate([fc['P'] for fc in self.faces if fc['last'] == g])
        self.wheel_box = {}
        for g in WHEELS:
            Q = ps(g); lo, hi = Q.min(0), Q.max(0)
            self.wheel_box[g] = ((lo[1] + hi[1]) / 2, (lo[2] + hi[2]) / 2, (hi[1] - lo[1]) / 2)
        self.hub = np.array(self.cfg['hub']); self.R = self.cfg['R']
        self.thub = np.array(self.cfg['thub']); self.tR = self.cfg['tR']
        out = np.zeros((self.H, self.W, 4), np.float32)
        for f in self.faces:
            mat = f['mat']
            if mat == 'skin': C = self.decals(self.skin(f), f['P'], f['n'])
            elif mat == 'frame': C = self.frame(f)
            elif mat in ('blade', 'cuff', 'tblade'): C = self.blade(f, mat)
            elif mat == 'rotor_hub': C = self.metal(f, '#3A3D40')
            elif mat == 'tyre': C = self.wheel(f)
            elif mat == 'strut': C = self.metal(f, '#B5B9B1', 1.06, 0.78)
            elif mat == 'gun': C = self.metal(f, '#2A2C2E', 1.35, 0.8)
            elif mat == 'belt': C = self.metal(f, '#4C5236')
            elif mat == 'window': C = self.window(f)
            else: raise SystemExit('no paint for ' + mat)
            out[f['Y'], f['X']] = np.c_[np.clip(C, 0, 1), np.ones(len(C), np.float32)]
        from PIL import Image
        return Image.fromarray((out * 255 + 0.5).astype(np.uint8), 'RGBA')


def config(mats, m):
    serial = pixel_text('84+24', BLACK, None, 2)
    decals = side_decal(serial, 16, 39.5, 104, 10, 20, 33, 46, 82, 125) \
        + side_decal(cross(13), 18, 33, 73, 14, 20, 24, 42, 64, 82) \
        + top_decal(cross(13), 0, 32)
    # the rotor hub and blade radius, the tail rotor's
    rot = [e for e in m.elements if m.chain(e)[-1]['name'] == 'rotor']
    C = np.concatenate([corners(m, e) for e in rot])
    g = next(gg for gg in m.d['groups'] if gg['name'] == 'rotor')
    hub = g['origin']
    R = float(np.hypot(C[:, 0] - hub[0], C[:, 2] - hub[2]).max())
    tg = next(gg for gg in m.d['groups'] if gg['name'] == 'tail_rotor')
    tr = [e for e in m.elements if m.chain(e)[-1]['name'] == 'tail_rotor']
    TC = np.concatenate([corners(m, e) for e in tr])
    thub = tg['origin']
    tR = float(np.hypot(TC[:, 1] - thub[1], TC[:, 2] - thub[2]).max())
    fin = lambda P: (P[:, 2] > 185) & (P[:, 1] > 52)
    return dict(
        classify=lambda e, idx, last: mats[e['uuid']][0],
        scheme=lambda P, n, low, f: np.tile(LOWER if low else UPPER, (len(P), 1)),
        dark_k=0.8, light_k=1.12, rivet_k=0.88, slot=hexc('#2A2D27'), edge_light=hexc('#747A6B'),
        stencil=hexc('#30332C'), walkway=hexc('#383C33'), rivets=True,
        frame_glass=hexc('#3E4349'), frame_edge=hexc('#3E4349'),
        fin=fin, surfaces=(), vertical_surfaces=(),
        fus_half=19.5, fus_lines=[6, 13], wing_cuts=[28],
        stations=np.arange(-110.0, 280, 18.0), side_lines=[22, 46],
        tub=(0, 0, 0, 0, 0),
        interior=dict(tub=CABIN, sill=CABIN, panel=CABIN, panel_dark=CABIN_FLOOR),
        stores=dict(), decals=decals, hub=hub, R=R, thub=thub, tR=tR)


if __name__ == '__main__':
    src, dst, png = sys.argv[1:4]
    m = bb.Model(src)
    mats = classify_all(m)
    rows = house.layout(m, density(mats), SIZE, name='ch_53g')
    print('uv layout uses', rows, 'rows of', SIZE)
    m.res = (SIZE, SIZE)
    img = StallionPainter(m, config(mats, m)).paint()
    img.save(png)
    m.set_texture(img)
    m.save(dst)
    print('painted', dst)
