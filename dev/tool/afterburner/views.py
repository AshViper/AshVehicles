"""Rear and side views of every afterburning aircraft with its nozzles drawn on, to place them by eye.

    python dev/tool/afterburner/views.py [ids...]   ->  dev/drafts/afterburner/sheet_N.png

Red rings are engine.afterburner.nozzles (radius = AfterburnerPlume.NOZZLE_RADIUS). Grid lines are 1 block apart,
labelled in the definition's axes (+x right, y up, +z forward).
"""
import glob, json, os, sys
import numpy as np
from PIL import Image, ImageDraw

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
sys.path.insert(0, os.path.join(REPO, 'dev', 'tool', 'livery'))
import bb
from build import box_faces

RES = os.path.join(REPO, 'common', 'src', 'main', 'resources')
W, H, PX = 560, 400, 60  # pixels per block


def panel(model, tex, mscale, nozzles, yaw, centre):
    """centre and nozzles in the definition's axes."""
    units = lambda p: np.array([p[0], p[1], -p[2]], float) * 16 / mscale
    scale = PX * mscale / 16
    img = bb.render(model, tex, yaw, 0, scale=scale, size=(W, H), step=0.7 / max(scale, 1), centre=units(centre),
                    bg=(70, 110, 160))
    d = ImageDraw.Draw(img)
    R = bb.view_matrix(yaw, 0)

    def at(p):
        cam = R @ (units(p) - units(centre))
        return -cam[0] * scale + W / 2, -cam[1] * scale + H / 2

    side = yaw != 180
    for k in range(-20, 21):
        x, _ = at((centre[0], centre[1], k) if side else (k, centre[1], centre[2]))
        _, y = at((centre[0], k, centre[2]))
        if 0 <= x < W:
            d.line([(x, H - 8), (x, H)], fill=(255, 255, 0))
            d.text((x + 2, H - 12), str(k), fill=(255, 255, 0))
        if 0 <= y < H and k >= 0:
            d.line([(0, y), (8, y)], fill=(255, 255, 0))
            d.text((10, y - 5), str(k), fill=(255, 255, 0))
    for n in nozzles:
        x, y = at(n)
        r = 0.5 * PX
        if side:
            d.line([(x, y - r), (x, y + r)], fill=(255, 0, 0), width=2)
            d.line([(x, y), (x + (r * 2 if at((0, 0, -1))[0] > at((0, 0, 0))[0] else -r * 2), y)], fill=(255, 0, 0))
        else:
            d.ellipse([x - r, y - r, x + r, y + r], outline=(255, 0, 0), width=2)
    return img


def main(ids):
    out = os.path.join(REPO, 'dev', 'drafts', 'afterburner')
    os.makedirs(out, exist_ok=True)
    rows = []
    for path in sorted(glob.glob(os.path.join(RES, 'data/ashvehicles/ashvehicles/aircraft/*.json'))):
        aid = os.path.basename(path)[:-5]
        d = json.load(open(path, encoding='utf-8'))
        ab = d['engine'].get('afterburner')
        nz = ab['nozzles'] if ab else d['engine'].get('exhaust')
        if ids and aid not in ids or not (nz or ids):
            continue
        model = bb.Model(os.path.join(RES, 'assets/ashvehicles/bbmodel/entity', aid + '.bbmodel'))
        tex = model.texture()
        for e in model.elements:  # a box-UV cube saves its faces' uv as zeros
            if e.get('box_uv'):
                boxed = box_faces(e)
                for face, fd in e['faces'].items():
                    if not any(fd['uv']):
                        fd['uv'] = boxed[face]
        ms = d.get('model', {}).get('scale', 1.0)
        centre = (0.0, nz[0][1], nz[0][2]) if nz else (0.0, 2.0, -4.0)
        nz = nz or []
        row = Image.new('RGB', (W * 2, H))
        row.paste(panel(model, tex, ms, nz, 180, centre), (0, 0))
        row.paste(panel(model, tex, ms, nz, 90, centre), (W, 0))
        ImageDraw.Draw(row).text((14, 6), f'{aid} {nz}', fill=(255, 255, 255))
        rows.append(row)
    for i in range(0, len(rows), 4):
        sheet = Image.new('RGB', (W * 2, H * len(rows[i:i + 4])), 'black')
        for j, r in enumerate(rows[i:i + 4]):
            sheet.paste(r, (0, j * H))
        sheet.save(os.path.join(out, f'sheet_{i // 4}.png'))
        print(os.path.join(out, f'sheet_{i // 4}.png'))


if __name__ == '__main__':
    main(sys.argv[1:])
