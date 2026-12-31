"""Pilot view with the game's MFD quads (camera.displays) outlined in magenta."""
import sys, os, json, math
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, 'F:/Java/AshVehicles/drafts/paint_lib')
sys.path.insert(0, 'F:/Java/AshVehicles/tool/mfd')
import numpy as np
from PIL import Image, ImageDraw
import bb
import place as MP
from cur_views import box_faces
from persp import render
ENT = 'F:/Java/AshVehicles/src/main/resources/assets/ashvehicles/bbmodel/entity'
DEF = 'F:/Java/AshVehicles/src/main/resources/data/ashvehicles/ashvehicles/aircraft'
OUT = os.path.dirname(os.path.abspath(__file__))

for n in sys.argv[1:]:
    m = bb.Model(os.path.join(ENT, n + '.bbmodel'))
    for e in m.elements:
        if e.get('box_uv'):
            box_faces(e)
    d = json.load(open(os.path.join(DEF, n + '.json'), encoding='utf-8'))
    s = d['model']['scale']; U = 16 / s
    tomodel = lambda p: np.array([p[0], p[1], -p[2]]) * U
    seats = d['airframe']['seats']
    eyes = []
    for x in seats:
        e = x.get('eye') if isinstance(x, dict) else None
        eyes.append(tomodel(e if e is not None else d['camera']['cockpit']))
    near = [e for e in m.elements if min(np.linalg.norm(m.to_world(e, np.array([e['from'], e['to']], float)).mean(0) - p) for p in eyes) < 3 * U]
    m.elements = near
    tex = m.texture()
    W, H, fov, pitch = 640, 480, 80.0, float(os.environ.get('PITCH', '-18'))
    f = (W / 2) / math.tan(math.radians(fov / 2))
    b = math.radians(pitch)
    fwd = np.array([0, math.sin(b), -math.cos(b)]); right = np.cross(fwd, [0, 1, 0]); right /= np.linalg.norm(right); up = np.cross(right, fwd)
    imgs = []
    for k, eye in enumerate(eyes):
        if k >= int(os.environ.get('SEATS', '99')):
            continue
        im = render(m, tex, eye, 0, pitch, fov=fov, step=0.18)
        dr = ImageDraw.Draw(im)
        for disp in d['camera'].get('displays', []):
            if disp.get('seat', k) != k and len(eyes) > 1 and 'seat' in disp:
                continue
            r, u, nn = MP.axes(disp.get('tilt', 0), disp.get('yaw', 0))
            p = np.array(disp['pos'], float); w, h = disp['width'] / 2, disp['height'] / 2
            pts = [p - r * w - u * h, p + r * w - u * h, p + r * w + u * h, p - r * w + u * h]
            xy = []
            for q in pts:
                D = tomodel(q) - eye; z = D @ fwd
                xy.append(((D @ right) / z * f + W / 2, -(D @ up) / z * f + H / 2))
            dr.polygon(xy, outline=(255, 0, 255))
        imgs.append(im)
    out = Image.new('RGB', (640 * len(imgs), 480))
    for i, im in enumerate(imgs):
        out.paste(im, (640 * i, 0))
    ImageDraw.Draw(out).text((6, 6), n, fill=(255, 255, 0))
    out.save(os.path.join(OUT, 'mfd_' + n + '.png'))
    print(n, len(d['camera'].get('displays', [])))
