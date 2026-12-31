"""Paint each aircraft's three liveries from its own model and texture.

    python dev/tool/livery/build.py                 # every aircraft
    python dev/tool/livery/build.py su_30sm f_22    # some
    python dev/tool/livery/build.py --views su_30sm # also draw dev/drafts/liveries/<id>.png to look at

Writes common/src/main/resources/assets/ashvehicles/textures/entity/<id>/<livery>.png -- the files client/Liveries
finds. Each is the bundled texture (embedded in the bbmodel) repainted where the outside of the airframe is,
and left alone everywhere else.

What is repainted and what is kept:
  * outside      -- a texel is outside if some view from one of 26 directions sees it (depth splat of every
                    face, canopy glass included, so the cockpit behind the glass is hidden). Interiors, wheel
                    wells and the insides of intakes keep their pixels, named bones or not.
  * kept anyway  -- transparent pixels, bones named like the cockpit/canopy, the very nose (radome, spinner),
                    saturated markings (stars, roundels, bands), bright white markings and near-black parts.
  * pixel art    -- the 1-pixel panel lines and highlights of the original are carried over as a high-pass of
                    its brightness, added onto the new paint.

The three schemes (after the pictures the user gave, 2026-11-07):
  dark      -- one dark blue-grey all over (Su-30SM)
  splinter  -- light blue / mid blue / pale grey camouflage on top and sides, pale blue underneath
  ace       -- charcoal with orange outer wings and fin tips
Axes: the model's nose points to -z, up is +y, span is x (VehicleRenderer turns the model half a turn).
"""
import glob
import math
import os
import re
import sys

import numpy as np
from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bb  # noqa: E402

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..', '..'))
RES = os.path.join(ROOT, 'common', 'src', 'main', 'resources')
DEFS = os.path.join(RES, 'data', 'ashvehicles', 'ashvehicles', 'aircraft')
MODELS = os.path.join(RES, 'assets', 'ashvehicles', 'bbmodel')
OUT = os.path.join(RES, 'assets', 'ashvehicles', 'textures', 'entity')
VIEWS = os.path.join(ROOT, 'dev', 'drafts', 'liveries')

KEEP_BONES = re.compile(r'(?i)^(cockpit\d*|cokpit|cockpitinterior\d*|flightdeck|stick\d*|canopy\d*|glass\d*'
                        r'|cockpithatch\d*|seat.*|pilot.*)$')


def hexc(h):
    return np.array([int(h[i:i + 2], 16) for i in (1, 3, 5)], np.float32) / 255


# ----------------------------------------------------------------------------------------------------------
# geometry: where every texel is
# ----------------------------------------------------------------------------------------------------------

def uv_rotate(t, s, rotation):
    """Face-corner fractions for a texel at (t, s) of a face whose UV is turned by `rotation` degrees."""
    r = int(rotation or 0) % 360
    if r == 90:
        return s, 1 - t
    if r == 180:
        return 1 - t, 1 - s
    if r == 270:
        return 1 - s, t
    return t, s


def box_faces(e):
    """Blockbench's box UV as per-face rectangles (cube.js mapAutoUV, box_uv branch). A box-UV cube saves its
    faces' uv as zeros; the real layout is the unfolded box at uv_offset."""
    dx, dy, dz = [math.floor(abs(e['to'][k] - e['from'][k]) + 1e-7) for k in range(3)]
    u, v = e.get('uv_offset', [0, 0])
    fl = {'east': ([0, dz], [dz, dy]), 'west': ([dz + dx, dz], [dz, dy]),
          'up': ([dz + dx, dz], [-dx, -dz]), 'down': ([dz + 2 * dx, 0], [-dx, dz]),
          'south': ([2 * dz + dx, dz], [dx, dy]), 'north': ([dz, dz], [dx, dy])}
    if e.get('mirror_uv'):
        fl['east'], fl['west'] = fl['west'], fl['east']
        fl = {k: ([a[0] + b[0], a[1]], [-b[0], b[1]]) for k, (a, b) in fl.items()}
    return {k: [u + a[0], v + a[1], u + a[0] + b[0], v + a[1] + b[1]] for k, (a, b) in fl.items()}


def texels(model, tw, th):
    """Every texel some face paints: arrays of (pixel index, world point, world normal, keep-bone, face id)."""
    # UVs are in the texture's own UV size, which need not be the image's (x_47b: 512 UV on a 1024 image).
    tex = model.d['textures'][0]
    kx = tw / (tex.get('uv_width') or model.res[0])
    ky = th / (tex.get('uv_height') or model.res[1])
    idx, pts, nrm, keep, fid = [], [], [], [], []
    face_no = 0
    for e in model.elements:
        if e.get('visibility') is False:
            continue
        named = any(KEEP_BONES.match(g.get('name', '')) for g in model.chain(e))
        boxed = box_faces(e) if e.get('box_uv') else None
        for face, fd in e['faces'].items():
            if fd.get('texture') is None or 'uv' not in fd:
                continue
            u1, v1, u2, v2 = fd['uv']
            if boxed is not None and not any(fd['uv']):
                u1, v1, u2, v2 = boxed[face]
            if abs(u2 - u1) < 1e-6 or abs(v2 - v1) < 1e-6:
                continue
            x0, x1 = int(math.floor(min(u1, u2) * kx)), int(math.ceil(max(u1, u2) * kx))
            y0, y1 = int(math.floor(min(v1, v2) * ky)), int(math.ceil(max(v1, v2) * ky))
            x0, y0 = max(x0, 0), max(y0, 0)
            x1, y1 = min(x1, tw), min(y1, th)
            if x1 <= x0 or y1 <= y0:
                continue
            px, py = np.meshgrid(np.arange(x0, x1), np.arange(y0, y1))
            px, py = px.ravel(), py.ravel()
            t = ((px + 0.5) / kx - u1) / (u2 - u1)
            s = ((py + 0.5) / ky - v1) / (v2 - v1)
            t, s = uv_rotate(np.clip(t, 0, 1), np.clip(s, 0, 1), fd.get('rotation'))
            P = model.to_world(e, bb.face_point(e, face, t, s))
            n = model.to_world_dir(e, np.array(bb.NORMALS[face], float))
            idx.append(py * tw + px)
            pts.append(P)
            nrm.append(np.repeat(n[None, :], len(px), 0))
            keep.append(np.full(len(px), named))
            fid.append(np.full(len(px), face_no))
            face_no += 1
    return (np.concatenate(idx), np.concatenate(pts).astype(np.float32), np.concatenate(nrm).astype(np.float32),
            np.concatenate(keep), np.concatenate(fid))


def surface_samples(model, step):
    """Points covering every face (textured or not, transparent or not) -- the occluders."""
    out = []
    for e in model.elements:
        if e.get('visibility') is False:
            continue
        for face in e['faces']:
            fw, fh = bb.face_axes(e, face)
            nu, nv = max(2, int(fw / step) + 2), max(2, int(fh / step) + 2)
            t, s = np.meshgrid(np.linspace(0, 1, nu), np.linspace(0, 1, nv))
            out.append(model.to_world(e, bb.face_point(e, face, t.ravel(), s.ravel())))
    return np.concatenate(out).astype(np.float32)


def directions():
    d = []
    for x in (-1, 0, 1):
        for y in (-1, 0, 1):
            for z in (-1, 0, 1):
                if (x, y, z) != (0, 0, 0):
                    d.append(np.array([x, y, z], float) / math.sqrt(x * x + y * y + z * z))
    return d


def outside(points, normals, occluders, cell):
    """Which texel points some outside view sees."""
    seen = np.zeros(len(points), bool)
    for d in directions():
        a = np.cross(d, [0, 1, 0] if abs(d[1]) < 0.9 else [1, 0, 0])
        a /= np.linalg.norm(a)
        b = np.cross(d, a)
        oa, ob, oz = occluders @ a, occluders @ b, occluders @ d
        lo_a, lo_b = oa.min(), ob.min()
        w = int((oa.max() - lo_a) / cell) + 3
        h = int((ob.max() - lo_b) / cell) + 3
        zbuf = np.full(w * h, np.inf, np.float32)
        ci = ((oa - lo_a) / cell).astype(int) + ((ob - lo_b) / cell).astype(int) * w
        np.minimum.at(zbuf, ci, oz)
        pa, pb, pz = points @ a, points @ b, points @ d
        ia = np.clip(((pa - lo_a) / cell).astype(int), 0, w - 1)
        ib = np.clip(((pb - lo_b) / cell).astype(int), 0, h - 1)
        front = zbuf[ia + ib * w]
        facing = normals @ d < -0.05
        seen |= facing & (pz <= front + 1.5 * cell + 0.3)
    return seen


# ----------------------------------------------------------------------------------------------------------
# paint
# ----------------------------------------------------------------------------------------------------------

def blur(img, r):
    """Separable box blur, twice (close to a gaussian), on a float image."""
    out = img
    for _ in range(2):
        for axis in (0, 1):
            pad = [(0, 0), (0, 0)]
            pad[axis] = (r + 1, r)
            c = np.cumsum(np.pad(out, pad, mode='edge'), axis=axis)
            if axis == 0:
                out = (c[2 * r + 1:] - c[:-2 * r - 1]) / (2 * r + 1)
            else:
                out = (c[:, 2 * r + 1:] - c[:, :-2 * r - 1]) / (2 * r + 1)
    return out


class Noise3:
    """Value noise on a lattice, smooth, tiled -- for camouflage blobs."""

    def __init__(self, seed, n=64):
        self.g = np.random.default_rng(seed).random((n, n, n)).astype(np.float32)
        self.n = n

    def __call__(self, P):
        n, g = self.n, self.g
        f = np.floor(P)
        t = P - f
        t = t * t * (3 - 2 * t)
        i = f.astype(int) % n
        j = (i + 1) % n

        def lerp(a, b, w):
            return a + (b - a) * w

        c = {}
        for dx in (0, 1):
            for dy in (0, 1):
                for dz in (0, 1):
                    x = (j if dx else i)[:, 0]
                    y = (j if dy else i)[:, 1]
                    z = (j if dz else i)[:, 2]
                    c[dx, dy, dz] = g[x, y, z]
        x0 = lerp(lerp(c[0, 0, 0], c[1, 0, 0], t[:, 0]), lerp(c[0, 1, 0], c[1, 1, 0], t[:, 0]), t[:, 1])
        x1 = lerp(lerp(c[0, 0, 1], c[1, 0, 1], t[:, 0]), lerp(c[0, 1, 1], c[1, 1, 1], t[:, 0]), t[:, 1])
        return lerp(x0, x1, t[:, 2])


def underside(n):
    return n[:, 1] < -0.35


def scheme_dark(P, n, frame):
    top, bottom = hexc('#3C4249'), hexc('#4A5058')
    return np.where(underside(n)[:, None], bottom, top)


def scheme_splinter(P, n, frame):
    pale, light, mid = hexc('#C3CED8'), hexc('#97B1CB'), hexc('#5F86B2')
    belly = hexc('#B4C5D6')
    size = frame['length'] / 7.0
    q = np.stack([np.abs(P[:, 0]), P[:, 1] * 0.5, P[:, 2]], 1) / size
    v = Noise3(7)(q + 11.0) * 0.65 + Noise3(13)(q * 2.1 + 3.0) * 0.35
    c = np.where((v < 0.43)[:, None], pale, np.where((v < 0.6)[:, None], light, mid))
    return np.where(underside(n)[:, None], belly, c)


def scheme_ace(P, n, frame):
    top, bottom, orange = hexc('#383C42'), hexc('#43484F'), hexc('#D8641E')
    c = np.where(underside(n)[:, None], bottom, top)
    span = np.abs(P[:, 0]) / frame['half_span']
    flat = np.abs(n[:, 1]) > 0.55
    tips = (span > 0.62) & (flat | (span > 0.9))
    # the upper part of whatever stands above the spine: fins
    fin = (P[:, 1] > frame['spine'] + 0.6 * (frame['top'] - frame['spine'])) & (np.abs(n[:, 0]) > 0.6)
    accent = tips | fin
    return np.where(accent[:, None], orange, c)


SCHEMES = {'dark': scheme_dark, 'splinter': scheme_splinter, 'ace': scheme_ace}


HUE_BINS = 12


def hue_bins(rgb):
    """Hue of every pixel in 30-degree bins."""
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    mx, mn = rgb.max(-1), rgb.min(-1)
    d = np.maximum(mx - mn, 1e-6)
    h = np.where(mx == r, ((g - b) / d) % 6, np.where(mx == g, (b - r) / d + 2, (r - g) / d + 4))
    return (h / 6 * HUE_BINS).astype(int) % HUE_BINS


def frame_of(P):
    """The airframe's own measures, from its outside points."""
    x, y, z = P[:, 0], P[:, 1], P[:, 2]
    half_span = float(np.percentile(np.abs(x), 99.5)) or 1.0
    near_centre = np.abs(x) < 0.08 * half_span
    spine = float(np.percentile(y[near_centre], 80)) if near_centre.any() else float(np.median(y))
    return {
        'half_span': half_span,
        'nose': float(np.percentile(z, 0.2)),
        'length': float(np.percentile(z, 99.8) - np.percentile(z, 0.2)) or 1.0,
        'spine': spine,
        'top': float(np.percentile(y, 99.8)),
    }


def paint(aid, views=False):
    path = os.path.join(MODELS, 'entity', aid + '.bbmodel')
    model = bb.Model(path)
    # Write the box-UV rectangles and the texture's UV size into the model in memory, so that the preview
    # renderer (bb.render, which reads face uv and model.res) sees what the game draws.
    tex = model.d['textures'][0]
    model.res = (tex.get('uv_width') or model.res[0], tex.get('uv_height') or model.res[1])
    for e in model.elements:
        if e.get('box_uv'):
            boxed = box_faces(e)
            for face, fd in e['faces'].items():
                if 'uv' in fd and not any(fd['uv']):
                    fd['uv'] = boxed[face]
    base = model.texture()
    tw, th = base.size
    T = np.asarray(base, np.float32) / 255.0

    idx, P, N, named, _ = texels(model, tw, th)
    extent = float(np.max(P.max(0) - P.min(0)))
    cell = extent / 700.0
    seen = outside(P, N, surface_samples(model, cell * 0.7), cell)

    # A texel several faces share is outside if any of them is; its point comes from an outside face.
    order = np.argsort(seen, kind='stable')
    idx, P, N, named, seen = idx[order], P[order], N[order], named[order], seen[order]
    out_px = np.zeros(tw * th, bool)
    np.logical_or.at(out_px, idx, seen)
    named_px = np.zeros(tw * th, bool)
    np.logical_or.at(named_px, idx, named)
    pos = np.zeros((tw * th, 3), np.float32)
    nor = np.zeros((tw * th, 3), np.float32)
    pos[idx] = P
    nor[idx] = N

    frame = frame_of(P[seen])

    flat = lambda a: a.reshape(-1, *a.shape[2:])  # noqa: E731
    rgb, alpha = T[..., :3], T[..., 3]
    lum = rgb @ np.array([0.299, 0.587, 0.114], np.float32)
    # Blur only over texels some face uses: the empty sheet around a UV island is black, and letting it in
    # made every island's edge read as a bright line (and as a white marking, kept unpainted).
    used = np.zeros(tw * th, np.float32)
    used[idx] = 1.0
    used = used.reshape(th, tw) * (alpha > 0.5)

    def local(r):
        return blur(lum * used, r) / np.maximum(blur(used, r), 1e-3)

    detail = np.clip(lum - local(2), -0.22, 0.22)
    wide = lum - local(6)
    mx, mn = rgb.max(-1), rgb.min(-1)
    sat = np.where(mx > 1e-3, (mx - mn) / np.maximum(mx, 1e-3), 0)
    # Saturated pixels are markings only while their colour is rare on the airframe (stars, roundels, thin
    # bands). A colour that covers much of the outside is the old paint itself -- the Su-30SM's orange wings
    # -- and is repainted. Size in the texture cannot tell them apart: the orange is cut into many thin UV
    # islands, each as small as a star.
    vivid = (sat > 0.45) & (mx > 0.3)
    hue = hue_bins(rgb)
    on_skin = flat(vivid) & out_px
    share = np.bincount(flat(hue)[on_skin], minlength=HUE_BINS) / max(1, int(out_px.sum()))
    paint_hue = share > 0.06
    # Near-black is kept as tyres, intakes and nozzles -- unless it is the paint itself (the F-117 and the
    # B-2 are black all over), which the same area share tells.
    black = mx < 0.11
    black_is_paint = (flat(black) & out_px).sum() / max(1, int(out_px.sum())) > 0.25
    # White markings likewise -- the MQ-9's white top skin is cut into thin UV strips between darker ones, so
    # every strip stands out from its neighbourhood the way a white number does.
    bright = (wide > 0.22) & (sat < 0.2)
    bright_is_paint = (flat(bright) & out_px).sum() / max(1, int(out_px.sum())) > 0.06
    marking = (vivid & ~paint_hue[hue]) | (bright & ~bright_is_paint) | (black & ~black_is_paint)

    nose =(pos[:, 2] < frame['nose'] + 0.055 * frame['length']) & (np.abs(pos[:, 0]) < 0.1 * frame['half_span'])
    paintable = out_px & ~named_px & (flat(alpha) > 0.98) & ~flat(marking) & ~nose
    where = np.nonzero(paintable)[0]

    written = []
    os.makedirs(os.path.join(OUT, aid), exist_ok=True)
    for name, scheme in SCHEMES.items():
        colour = scheme(pos[where], nor[where], frame)
        new = flat(rgb).copy()
        new[where] = np.clip(colour + flat(detail)[where, None] * 0.9, 0, 1)
        img = np.concatenate([new.reshape(th, tw, 3), alpha[..., None]], -1)
        target = os.path.join(OUT, aid, name + '.png')
        Image.fromarray((img * 255 + 0.5).astype(np.uint8), 'RGBA').save(target, optimize=True)
        written.append(target)

    share = len(where) / max(1, int(out_px.sum()))
    print(f'{aid:12s} {tw}x{th}  outside {int(out_px.sum()):8d}  repainted {len(where):8d} ({share:.0%})')

    if views:
        os.makedirs(VIEWS, exist_ok=True)
        centre = tuple((P[seen].max(0) + P[seen].min(0)) / 2)
        scale = 640.0 / max(extent, 1.0)
        rows = []
        for tex in [base] + [Image.open(t) for t in written]:
            shots = [bb.render(model, tex, yaw, pitch, scale=scale, size=(700, 520), centre=centre)
                     for yaw, pitch in ((145, 22), (0, 90), (0, -90))]
            row = Image.new('RGB', (2100, 520))
            for i, im in enumerate(shots):
                row.paste(im, (i * 700, 0))
            rows.append(row)
        sheet = Image.new('RGB', (2100, 520 * len(rows)))
        for i, r in enumerate(rows):
            sheet.paste(r, (0, i * 520))
        sheet.save(os.path.join(VIEWS, aid + '.png'))


def main(argv):
    views = '--views' in argv
    ids = [a for a in argv if not a.startswith('--')]
    if not ids:
        ids = sorted(os.path.basename(f)[:-5] for f in glob.glob(os.path.join(DEFS, '*.json')))
    for aid in ids:
        paint(aid, views)


if __name__ == '__main__':
    main(sys.argv[1:])
