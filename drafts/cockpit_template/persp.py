"""Perspective point-splat render from a seat's eye, looking forward and a little down (what the pilot sees)."""
import sys, os, json, math
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, 'F:/Java/AshVehicles/drafts/paint_lib')
import numpy as np
from PIL import Image, ImageDraw
import bb
from cur_views import box_faces
from transplant import eyes_of, DEF

OUT = os.path.dirname(os.path.abspath(__file__))


def render(m, tex, eye, yaw=0.0, pitch=-15.0, fov=80.0, size=(640, 480), step=0.25, bg=(140, 170, 205)):
    T = np.asarray(tex.convert('RGBA'), np.float32) / 255.0
    th, tw = T.shape[:2]
    W, H = size
    f = (W / 2) / math.tan(math.radians(fov / 2))
    a, b = math.radians(yaw), math.radians(pitch)
    # camera axes in model space: forward is -z
    fwd = np.array([math.sin(a) * math.cos(b), math.sin(b), -math.cos(a) * math.cos(b)])
    right = np.cross(fwd, [0, 1, 0]); right /= np.linalg.norm(right)
    up = np.cross(right, fwd)
    zbuf = np.full((H, W), np.inf, np.float32)
    img = np.zeros((H, W, 3), np.float32); img[:] = np.array(bg) / 255
    L = np.array([0.3, 0.8, -0.5]); L /= np.linalg.norm(L)
    for e in m.elements:
        for face, fd in e['faces'].items():
            if fd.get('texture') is None:
                continue
            Cn = m.to_world(e, bb.face_point(e, face, np.array([0, 1, 0, 1.]), np.array([0, 0, 1, 1.])))
            Dn = Cn - eye; zn = Dn @ fwd
            if (zn <= 0.5).all():
                continue
            zc = np.maximum(zn, 0.5)
            px = np.stack([(Dn @ right) / zc * f, -(Dn @ up) / zc * f], 1)
            if (px[:, 0].max() < -W) or (px[:, 0].min() > W) or (px[:, 1].max() < -H) or (px[:, 1].min() > H):
                continue
            eu = max(np.linalg.norm(px[1] - px[0]), np.linalg.norm(px[3] - px[2]))
            ev = max(np.linalg.norm(px[2] - px[0]), np.linalg.norm(px[3] - px[1]))
            nu = int(np.clip(eu * 1.2, 2, 1400)); nv = int(np.clip(ev * 1.2, 2, 1400))
            t, s = np.meshgrid((np.arange(nu) + 0.5) / nu, (np.arange(nv) + 0.5) / nv)
            t = t.ravel(); s = s.ravel()
            P = m.to_world(e, bb.face_point(e, face, t, s))
            n = m.to_world_dir(e, np.array(bb.NORMALS[face], float))
            u1, v1, u2, v2 = fd['uv']
            U = (u1 + t * (u2 - u1)) * tw / m.res[0]
            V = (v1 + s * (v2 - v1)) * th / m.res[1]
            C = T[np.clip(V.astype(int), 0, th - 1), np.clip(U.astype(int), 0, tw - 1)]
            keep = C[:, 3] > 0.5
            if not keep.any():
                continue
            C = C[keep, :3]; P = P[keep]
            D = P - eye
            z = D @ fwd
            ok = z > 0.5
            D, z, C = D[ok], z[ok], C[ok]
            if len(z) == 0:
                continue
            x = (D @ right) / z * f + W / 2
            y = -(D @ up) / z * f + H / 2
            shade = 0.55 + 0.45 * abs(float(np.dot(n, L)))
            X, Y = x.astype(int), y.astype(int)
            for ox, oy in ((0, 0), (1, 0), (0, 1), (1, 1)):
                xx, yy = X + ox, Y + oy
                okk = (xx >= 0) & (xx < W) & (yy >= 0) & (yy < H)
                xx, yy, zz, cc = xx[okk], yy[okk], z[okk], C[okk]
                o = np.argsort(-zz)
                xx, yy, zz, cc = xx[o], yy[o], zz[o], cc[o]
                closer = zz < zbuf[yy, xx]
                zbuf[yy[closer], xx[closer]] = zz[closer]
                img[yy[closer], xx[closer]] = cc[closer] * shade
    return Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8))


if __name__ == '__main__':
    src = sys.argv[1]
    for n in sys.argv[2:]:
        m = bb.Model(os.path.join(src, n + '.bbmodel'))
        for e in m.elements:
            if e.get('box_uv'):
                box_faces(e)
        d = json.load(open(os.path.join(DEF, n + '.json'), encoding='utf-8'))
        U = 16 / d['model']['scale']
        E = eyes_of(d)
        near = []
        for e in m.elements:
            c = m.to_world(e, np.array([e['from'], e['to']], float)).mean(0)
            if min(np.linalg.norm(c - p) for p in E) < 3.5 * U:
                near.append(e)
        m.elements = near
        tex = m.texture()
        imgs = []
        for k, eye in enumerate(E):
            imgs.append(render(m, tex, eye, 0, -18, step=0.18))
            imgs.append(render(m, tex, eye, 0, -55, fov=90, step=0.18))
        out = Image.new('RGB', (1280, 480 * len(E)))
        for i, im in enumerate(imgs):
            out.paste(im, ((i % 2) * 640, (i // 2) * 480))
        ImageDraw.Draw(out).text((6, 6), n, fill=(255, 255, 0))
        out.save(os.path.join(OUT, 'eye_' + n + ('' if src.endswith('out') else '_src') + '.png'))
        print(n)
