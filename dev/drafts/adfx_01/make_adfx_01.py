"""ADFX-01/02 Morgan の模型（キューブだけで組む）。MOD にはまだ入れない。

    python dev/drafts/adfx_01/make_adfx_01.py

を回すと、この横に次を書く:

- adfx_01.bbmodel  模型・テクスチャ（埋め込み）・脚の出し入れのアニメーション。Blockbench でそのまま開ける
- adfx_01.json     機体定義の下書き（data/ashvehicles/ashvehicles/aircraft/ に置けば読める形）
- adfx_01.png      テクスチャ
- preview_*.png    確認用の点群レンダー（上・横・正面・斜め、脚上げ）

UV の詰め・塗り・書き出しは dev/drafts/su_47/make_su_47.py の写し。形の組み方は同梱の戦闘機（Su-27 など）に倣い、
輪切りの箱を積まずに面ごとに回した板で張る: 丸い胴は shell（八角形の殻）、平たい部品は plate（台形を辺に載せた
長方形 2〜4 枚、cover_rects）。
座標は機体座標のメートルで書く: x 右、y 上（車輪の下端が 0）、z 機首方向。
bbmodel は x 右・y 上・-z 機首・1 メートル 16 単位なので、model.scale は 1.0 で実寸になる。
"""
import base64
import io
import json
import math
import os
import sys
import uuid

import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
PIXY = os.environ.get("MORGAN_PIXY") == "1"     # 1 なら右翼が赤い Pixy 機
NAME = "adfx_01_pixy" if PIXY else "adfx_01"
U = 16.0
NS = uuid.UUID("5b1f4e0a-47b0-4e2d-9a47-0000adf00001")
_uid_count = [0]


def uid():
    _uid_count[0] += 1
    return str(uuid.uuid5(NS, str(_uid_count[0])))


def bbp(m):
    """機体座標（m）→ bbmodel 座標。"""
    return [m[0] * U, m[1] * U, -m[2] * U]


def rot_matrix(r):
    """bbmodel の回転（度）。点には X, Y, Z の順に掛かる（R = Rz·Ry·Rx）。"""
    rx, ry, rz = (math.radians(a) for a in r)
    cx, sx, cy, sy, cz, sz = math.cos(rx), math.sin(rx), math.cos(ry), math.sin(ry), math.cos(rz), math.sin(rz)
    mx = np.array([[1, 0, 0], [0, cx, -sx], [0, sx, cx]])
    my = np.array([[cy, 0, sy], [0, 1, 0], [-sy, 0, cy]])
    mz = np.array([[cz, -sz, 0], [sz, cz, 0], [0, 0, 1]])
    return mz @ my @ mx


# ---------------------------------------------------------------------------------------------
# 模型の部品

class Group:
    def __init__(self, name, origin_m=(0, 0, 0), rot=(0, 0, 0), parent=None):
        self.name = name
        self.origin = bbp(origin_m)
        self.rot = list(rot)
        self.parent = parent
        self.children = []
        self.uuid = uid()
        if parent is not None:
            parent.children.append(self)


class Cube:
    def __init__(self, group, tag, frm, to, origin=None, rot=(0, 0, 0), plan=None, face_tags=None, name="cube"):
        self.group = group
        self.tag = tag
        self.frm = [min(a, b) for a, b in zip(frm, to)]
        self.to = [max(a, b) for a, b in zip(frm, to)]
        self.origin = origin if origin is not None else [(a + b) / 2 for a, b in zip(self.frm, self.to)]
        self.rot = list(rot)
        self.plan = plan
        self.face_tags = face_tags or {}
        self.name = name
        self.uuid = uid()
        self.uv = {}
        group.children.append(self)


def box(group, tag, x0, x1, y0, y1, z0, z1, **kw):
    """軸に沿った箱。メートル、z は機首方向。"""
    a = bbp((x0, y0, z0))
    b = bbp((x1, y1, z1))
    return Cube(group, tag, a, b, **kw)


def rbox(group, tag, centre_m, size_bb, rot, **kw):
    """自分の中心で回る箱。size は bbmodel 単位で回転前の x, y, z の寸法。"""
    c = bbp(centre_m)
    frm = [c[i] - size_bb[i] / 2 for i in range(3)]
    to = [c[i] + size_bb[i] / 2 for i in range(3)]
    return Cube(group, tag, frm, to, origin=c, rot=rot, **kw)


class Planform:
    """翼の平面形。s はスパン方向（水平翼は |x|、垂直翼は根からの高さ）、z は機首方向（m）。"""

    def __init__(self, axis, base, le, te, root, tip, t_root, t_tip, stations=(), hinges=()):
        self.axis = axis          # 'x' 水平、'y' 垂直
        self.base = base          # 'x' なら (0, y, 0) の y、'y' なら (x, y0, 0) の x と y0
        self.le = le              # ((s0, z0), (s1, z1))
        self.te = te
        self.root, self.tip = root, tip
        self.t_root, self.t_tip = t_root, t_tip
        self.stations = stations
        self.hinges = hinges      # (s0, s1, 後縁からの弦長)

    @staticmethod
    def _line(line, s):
        (s0, z0), (s1, z1) = line
        return z0 + (z1 - z0) * (s - s0) / (s1 - s0)

    def zle(self, s):
        return self._line(self.le, s)

    def zte(self, s):
        return self._line(self.te, s)

    def slope(self, line):
        (s0, z0), (s1, z1) = line
        return (z1 - z0) / (s1 - s0)

    def thick(self, s):
        f = (s - self.root) / (self.tip - self.root)
        return self.t_root + (self.t_tip - self.t_root) * f


def _plate_cap(group, tag, pf, sgn, cs, cz, length, depth, t, ang):
    """(s, z) 面で傾き ang（dz/ds の角）の線に沿った箱。"""
    if pf.axis == "x":
        y = pf.base[1]
        # bbmodel では機首が -z。外向き（+s）に z が前へ進む線は、bb の方向 (1, 0, -tan) になる。
        # Ry(θ) は x を (cosθ, 0, -sinθ) へ送るので θ = ang。左（sgn=-1）は鏡像で -θ。
        rbox(group, tag, (sgn * cs, y, cz), (length * U, t * U, depth * U), (0, sgn * math.degrees(ang), 0),
             plan=(pf, sgn))
    else:
        x, y0 = pf.base[0], pf.base[1]
        # 垂直翼: s は +y。bb の方向 (0, 1, -tan)。Rx(φ) は y を (0, cosφ, sinφ) へ送るので φ = -ang。
        rbox(group, tag, (x, y0 + cs, cz), (t * U, length * U, depth * U), (-math.degrees(ang), 0, 0),
             plan=(pf, sgn))


def bbdir(v):
    """機体座標の向き → bbmodel の向き（z だけ反転、縮尺なし）。"""
    return np.array([v[0], v[1], -v[2]], dtype=float)


def frame_rot(ex, ey):
    """局所の x を ex、y を ey へ向ける bbmodel の回転（度）。R = Rz·Ry·Rx を分解する。"""
    ex = np.asarray(ex, float)
    ex = ex / np.linalg.norm(ex)
    ey = np.asarray(ey, float)
    ey = ey - ex * (ey @ ex)
    ey = ey / np.linalg.norm(ey)
    ez = np.cross(ex, ey)
    R = np.column_stack([ex, ey, ez])
    ry = math.degrees(math.asin(max(-1.0, min(1.0, -R[2, 0]))))
    rx = math.degrees(math.atan2(R[2, 1], R[2, 2]))
    rz = math.degrees(math.atan2(R[1, 0], R[0, 0]))
    return [round(rx, 4), round(ry, 4), round(rz, 4)]


def obox(group, tag, centre_m, ex_m, ey_m, size_m, **kw):
    """局所の x を ex_m、y を ey_m（機体座標の向き）へ向けた箱。size_m は局所 x, y, z の寸法（m）。"""
    rot = frame_rot(bbdir(ex_m), bbdir(ey_m))
    return rbox(group, tag, centre_m, [s * U for s in size_m], rot, **kw)


# ---------------------------------------------------------------------------------------------
# 胴体・ナセル・ポッド・キャノピー: 八角形の殻。ステーションの間の面 1 枚ごとに板 1 枚を傾けて張る
# （Su-27 のナセルと同じ作り）。輪切りを積まないので斜めの面に段が出ない

FACETS = ("top", "ur", "r", "lr", "bottom", "ll", "l", "ul")
SEG_BOXES = []      # 当たり判定用: (名前の元, 中心 x, z 前, z 後, 半幅, 下, 上)


def octagon(xc, w, yb, yt, chamfer):
    h = yt - yb
    c = chamfer * min(w, h / 2)
    return [(xc - w + c, yt), (xc + w - c, yt), (xc + w, yt - c), (xc + w, yb + c),
            (xc + w - c, yb), (xc - w + c, yb), (xc - w, yb + c), (xc - w, yt - c)], c


def profile(table, z):
    t = np.array(sorted(table, key=lambda r: r[0]), dtype=float)
    return (float(np.interp(z, t[:, 0], t[:, 1])), float(np.interp(z, t[:, 0], t[:, 2])),
            float(np.interp(z, t[:, 0], t[:, 3])))


def cap(group, tag, z, xc, w, yb, yt, chamfer, face, face_tag=None, depth=0.05):
    """殻の端を塞ぐ八角形の板（十字に重ねた 2 枚）。face は外を向く面（north が前）。"""
    h = yt - yb
    c = chamfer * min(w, h / 2)
    z0, z1 = (z - depth, z) if face == "north" else (z, z + depth)
    out = []
    for x0, x1, y0, y1 in ((xc - w, xc + w, yb + c, yt - c), (xc - w + c, xc + w - c, yb, yt)):
        if x1 - x0 > 0.01 and y1 - y0 > 0.01:
            cb = box(group, tag, x0, x1, y0, y1, z0, z1, face_tags={face: face_tag or tag})
            cb.sec = (xc, w, yb, yt, c)
            out.append(cb)
    return out


def shell(group, tag, table, z_from, z_to, xc=0.0, chamfer=0.32, t=0.07, skip=(), open_top=None,
          inner_tag=None, hit=None, extra=()):
    """表（z, 半幅, 下, 上）の z_from（前）から z_to（後）までを八角形の殻にする。区切りは表のステーション
    （と extra）。skip は張らない面（FACETS の名前）、open_top=(前, 後) はその範囲で top を張らない（操縦席）。"""
    zs = sorted({z_from, z_to} | {r[0] for r in table if z_to < r[0] < z_from} |
                {z for z in extra if z_to < z < z_from}, reverse=True)
    made = []
    for za, zb in zip(zs[:-1], zs[1:]):
        wa, ba, ta = profile(table, za)
        wb, bb_, tb = profile(table, zb)
        PA, _ = octagon(xc, wa, ba, ta, chamfer)
        PB, _ = octagon(xc, wb, bb_, tb, chamfer)
        zm = (za + zb) / 2
        axis = np.array([xc, (ba + ta + bb_ + tb) / 4, zm])
        for i, name in enumerate(FACETS):
            if name in skip:
                continue
            if name == "top" and open_top is not None and open_top[1] - 1e-6 <= zm <= open_top[0] + 1e-6:
                continue
            j = (i + 1) % 8
            a0 = np.array([PA[i][0], PA[i][1], za])
            a1 = np.array([PA[j][0], PA[j][1], za])
            b0 = np.array([PB[i][0], PB[i][1], zb])
            b1 = np.array([PB[j][0], PB[j][1], zb])
            u = ((a1 - a0) + (b1 - b0)) / 2
            lv = ((b0 - a0) + (b1 - a1)) / 2
            width, length = float(np.linalg.norm(u)), float(np.linalg.norm(lv))
            if width < 0.012 or length < 0.012:
                continue
            n = np.cross(lv, u)
            n /= np.linalg.norm(n)
            mid = (a0 + a1 + b0 + b1) / 4
            if n @ (mid - axis) < 0:
                n = -n
            centre = mid - n * t / 2
            ft = {"down": inner_tag} if inner_tag and open_top and open_top[1] - 1e-6 <= zm <= open_top[0] + 1e-6 else {}
            cb = obox(group, tag, centre, u, n, (width, t, length + t), face_tags=ft, name=f"{tag}_{name}")
            made.append(cb)
        if hit is not None:
            SEG_BOXES.append((hit, xc, za, zb, max(wa, wb), min(ba, bb_), max(ta, tb)))
    return made


# ---------------------------------------------------------------------------------------------
# 翼・カナード・尾翼・甲板: 平面形の台形を少ない数の大きな長方形で覆う。長方形は必ず 1 辺を台形の辺
# （前縁・後縁・翼端・翼根）に載せるので縁は真っ直ぐに出る。重なる板は後のものほど薄くしてちらつかせない


def cover_rects(poly, kmax=4, res=0.03, goal=0.985):
    P = np.array(poly, dtype=float)
    n = len(P)
    area2 = sum(P[i, 0] * P[(i + 1) % n, 1] - P[(i + 1) % n, 0] * P[i, 1] for i in range(n))
    orient = 1.0 if area2 > 0 else -1.0
    lo, hi = P.min(0), P.max(0)
    gs, gz = np.meshgrid(np.arange(lo[0] + res / 2, hi[0], res), np.arange(lo[1] + res / 2, hi[1], res))
    G = np.stack([gs.ravel(), gz.ravel()], -1)
    inside = np.ones(len(G), bool)
    for i in range(n):
        a, b = P[i], P[(i + 1) % n]
        cr = (b[0] - a[0]) * (G[:, 1] - a[1]) - (b[1] - a[1]) * (G[:, 0] - a[0])
        inside &= cr * orient >= -1e-9
    G = G[inside]
    if len(G) == 0:
        return []
    cands = []
    for i in range(n):
        a, b = P[i], P[(i + 1) % n]
        e = b - a
        L = float(np.linalg.norm(e))
        if L < 0.05:
            continue
        u = e / L
        nv = np.array([-u[1], u[0]]) * orient            # 内向きの法線
        V = (P - a) @ nv
        Umap = (P - a) @ u
        dmax = float(V.max())
        for d in np.linspace(dmax / 10, dmax, 14):
            # v = d の線が多角形を切る区間
            us = []
            for k in range(n):
                v0, v1 = V[k], V[(k + 1) % n]
                u0, u1 = Umap[k], Umap[(k + 1) % n]
                if (v0 - d) * (v1 - d) <= 0 and abs(v1 - v0) > 1e-12:
                    f = (d - v0) / (v1 - v0)
                    us.append(u0 + f * (u1 - u0))
            if len(us) < 2:
                continue
            u0, u1 = max(0.0, min(us)), min(L, max(us))
            if u1 - u0 < 0.08:
                continue
            gu = (G - a) @ u
            gv = (G - a) @ nv
            m = (gu >= u0) & (gu <= u1) & (gv >= 0) & (gv <= d)
            cands.append((m, a + u * (u0 + u1) / 2 + nv * d / 2, u, u1 - u0, d))
    covered = np.zeros(len(G), bool)
    out = []
    for _ in range(kmax):
        best = max(cands, key=lambda c: int((c[0] & ~covered).sum()), default=None)
        if best is None or (best[0] & ~covered).sum() < 0.01 * len(G):
            break
        covered |= best[0]
        out.append(best[1:])
        if covered.mean() >= goal:
            break
    return out


def plate(group, tag, pf, s0, s1, sgn=1, te_cut=0.0, kmax=4, **_):
    """平面形の [s0, s1] を板にする。te_cut は後縁から舵面ぶん削る弦長（m）。"""
    poly = [(s0, pf.zle(s0)), (s1, pf.zle(s1)), (s1, pf.zte(s1) + te_cut), (s0, pf.zte(s0) + te_cut)]
    t0 = pf.thick((s0 + s1) / 2)
    for k, (c, u, length, depth) in enumerate(cover_rects(poly, kmax=kmax)):
        if u[0] < 0 or (abs(u[0]) < 1e-9 and u[1] < 0):
            u = -u
        ang = math.atan2(u[1], u[0])                     # (s, z) 面での向き、z が前
        t = max(0.04, t0 - 0.025 * k)
        _plate_cap(group, tag, pf, sgn, c[0], c[1], length, depth, t, ang)


def hinge_surface(parent, name, tag, pf, sgn, a, b, chord, pivot_y, t):
    """後縁の舵面。ボーンの X 軸を蝶番の線に合わせる（Ry で振る）ので、AircraftModel の rotateX が
    蝶番回りの回転になる。中身はボーンの回転前の座標で、蝶番の内端から外へ x、後ろへ +z。"""
    za = pf.zte(a) + chord
    zb = pf.zte(b) + chord
    ang = math.atan((zb - za) / (b - a))          # 外へ行くと前へ出る角（前進翼の後縁は正）
    g = Group(name, (sgn * a, pivot_y, za), (0, sgn * math.degrees(ang), 0), parent)
    length = math.hypot(b - a, zb - za) * U
    depth = chord * math.cos(ang) * U
    p = g.origin
    x0, x1 = (p[0], p[0] + length) if sgn > 0 else (p[0] - length, p[0])
    Cube(g, tag, [x0, p[1] - t * U / 2, p[2]], [x1, p[1] + t * U / 2, p[2] + depth], plan=("surface", sgn))
    return g


# ---------------------------------------------------------------------------------------------
# 機体（ADFX-01/02 Morgan）
#
# 寸法: 全長 23.9 m、幅 15.7 m、高さ 4.6 m（脚上げ）/ 5.7 m（脚下げ）。平面形は三面図、上下の位置関係と
# 塗りはキットとゲーム画面の写真から読んだ: 細い機首と単座のキャノピー、チャインで広がる前胴の上のカナード、
# 翼の下に吊られた 2 本の太いナセル（甲板の下に取り入れ口）、後縁が強く前へ出る前進翼、ナセルの外側の
# 下寄りから生えて内へ傾く長い垂直尾翼（後ろから A の字）、水平尾翼は無い（ピッチはカナード）、背の上に
# 支柱で載るレーザーポッド。塗りは白に黒い前縁と機首、ナセル後部は焼けた灰。MORGAN_PIXY=1 で右翼が赤い。
#
# s は機首からの距離（m）、Z(s) が機体座標の z（機首が +）。

LENGTH = 23.9
Z0 = 11.6


def Z(s):
    return Z0 - s


YC = 2.60          # ナセルの中心の高さ（＝ノズルの軸）
UP = 0.75          # 胴体・翼はナセルより上にある（ナセルは翼の下に吊られる）

root = Group("AllBody")
body = root

# 操縦席まわりの塗りの基準（Su-47 由来の寸法を上へ CDY、前へ CDZ ずらす）
CDY, CDZ = 0.22 + UP, 0.70


# ---------------------------------------------------------------------------------------------
# 形の道具（v5）: 上下で別の超楕円の断面を 12 角で張る殻と、翼型を持つ翼（前縁・稜線・後縁の 4 面）


def se_points(xc, hw, yb, ym, yt, pt, pb, n=12):
    """断面の頂点。上半分は高さ yt-ym・指数 pt、下半分は ym-yb・pb の超楕円（2 で楕円、大きいほど角張る）。
    頂点 0 と 1 の間の面が真上に来る。"""
    pts = []
    for k in range(n):
        th = math.pi / 2 - math.pi / n + 2 * math.pi * k / n
        c, s = math.cos(th), math.sin(th)
        p, h = (pt, yt - ym) if s >= 0 else (pb, ym - yb)
        x = hw * math.copysign(abs(c) ** (2 / p), c)
        y = h * math.copysign(abs(s) ** (2 / p), s)
        pts.append((xc + x, ym + y))
    return pts


def row_at(rows, z):
    R = np.array(sorted(rows, key=lambda r: r[0]), dtype=float)
    return [float(np.interp(z, R[:, 0], R[:, j])) for j in range(1, R.shape[1])]


def surface_y(rows, z, x):
    """断面の上面の高さ（中心からの横位置 x で）。"""
    hw, yb, ym, yt, pt, pb = row_at(rows, z)
    f = max(0.0, 1 - (abs(x) / hw) ** pt) if hw > 1e-6 else 0.0
    return ym + (yt - ym) * f ** (1 / pt)


def loft(group, tag, rows, z_from, z_to, xc=0.0, n=12, t=0.07, keep=None, open_top=None, open_half=45,
         inner_tag=None, hit=None, extra=()):
    """rows: (z, 半幅, 下, 胴の最も広い高さ, 上, 上の指数, 下の指数)。z_from（前）から z_to（後）まで、
    行の z（と extra）で区切り、面ごとに傾けた板 1 枚。keep(φ) が偽の面（φ は面の向き、90 が真上）は張らない。"""
    zs = sorted({z_from, z_to} | {r[0] for r in rows if z_to < r[0] < z_from} |
                {z for z in extra if z_to < z < z_from}, reverse=True)
    for za, zb in zip(zs[:-1], zs[1:]):
        A, B = row_at(rows, za), row_at(rows, zb)
        PA, PB = se_points(xc, *A, n=n), se_points(xc, *B, n=n)
        zm = (za + zb) / 2
        axis = np.array([xc, (A[2] + B[2]) / 2, zm])
        opened = open_top is not None and open_top[1] - 1e-6 <= zm <= open_top[0] + 1e-6
        for i in range(n):
            phi = (90 + 360 * i / n) % 360
            if keep is not None and not keep(phi):
                continue
            if opened and abs(((phi - 90 + 180) % 360) - 180) < open_half:
                continue
            j = (i + 1) % n
            a0 = np.array([PA[i][0], PA[i][1], za])
            a1 = np.array([PA[j][0], PA[j][1], za])
            b0 = np.array([PB[i][0], PB[i][1], zb])
            b1 = np.array([PB[j][0], PB[j][1], zb])
            u = ((a1 - a0) + (b1 - b0)) / 2
            lv = ((b0 - a0) + (b1 - a1)) / 2
            width, length = float(np.linalg.norm(u)), float(np.linalg.norm(lv))
            if width < 0.012 or length < 0.012:
                continue
            nrm = np.cross(lv, u)
            nrm /= np.linalg.norm(nrm)
            mid = (a0 + a1 + b0 + b1) / 4
            if nrm @ (mid - axis) < 0:
                nrm = -nrm
            ft = {"down": inner_tag} if (inner_tag and opened) else {}
            obox(group, tag, mid - nrm * t / 2, u, nrm, (width, t, length + t), face_tags=ft, name=f"{tag}_{i}")
        if hit is not None:
            SEG_BOXES.append((hit, xc, za, zb, max(A[0], B[0]), min(A[1], B[1]), max(A[3], B[3])))


def lcap(group, tag, z, xc, rows_or_row, face, face_tag=None, depth=0.05):
    """殻の端の蓋（重ねた 3 枚。塗りは位置で決まるので重なっても同じ色）。"""
    row = rows_or_row if not isinstance(rows_or_row[0], (list, tuple)) else row_at(rows_or_row, z)
    hw, yb, ym, yt = row[0], row[1], row[2], row[3]
    z0, z1 = (z - depth, z) if face == "north" else (z, z + depth)
    for fx, fy in ((0.98, 0.62), (0.62, 0.98), (0.86, 0.86)):
        cb = box(group, tag, xc - hw * fx, xc + hw * fx, ym - (ym - yb) * fy, ym + (yt - ym) * fy, z0, z1,
                 face_tags={face: face_tag or tag})
        cb.sec = (xc, hw, yb, yt, 0.0)


def quad_plates(group, tag, P, out_hint, t=0.025, kmax=2, plan=None):
    """3D の四角形（ほぼ平面）を、その面の中の大きな長方形で覆う。out_hint の側が外。"""
    P = [np.asarray(p, dtype=float) for p in P]
    C = sum(P) / len(P)
    _, _, vt = np.linalg.svd(np.array([p - C for p in P]))
    nrm = vt[2]
    if nrm @ np.asarray(out_hint, float) < 0:
        nrm = -nrm
    e1 = P[1] - P[0]
    e1 = e1 - nrm * (e1 @ nrm)
    e1 /= np.linalg.norm(e1)
    e2 = np.cross(nrm, e1)
    poly = [((p - C) @ e1, (p - C) @ e2) for p in P]
    for k, (c2, u2, L, d) in enumerate(cover_rects(poly, kmax=kmax)):
        u3 = u2[0] * e1 + u2[1] * e2
        ctr = C + c2[0] * e1 + c2[1] * e2 - nrm * (t / 2 + 0.008 * k)
        obox(group, tag, ctr, u3, nrm, (L, t, d), plan=plan, name=f"{tag}_skin")


HIT_PLATES = []     # 当たり判定: 平らな平面形を覆う長方形（ヨーだけ）


def foil(group, tag, pf, s0, s1, sgn=1, te_cut=0.0, tip_te=None, ridge=0.38, kmax=2):
    """翼型を持つ翼の一区間。前縁と後縁は厚み 0、稜線（弦の ridge の位置）で厚み pf.thick。上下それぞれ前と後ろの
    2 面 = 4 面。tip_te を渡すと翼端の後縁がその s に来る（斜めに切った翼端）。"""
    def P(sz, d):
        s, z = sz
        if pf.axis == "x":
            return np.array([sgn * s, pf.base[1] + d, z])
        return np.array([pf.base[0] + d, pf.base[1] + s, z])
    LE0, LE1 = (s0, pf.zle(s0)), (s1, pf.zle(s1))
    TE0 = (s0, pf.zte(s0) + te_cut)
    TE1 = (tip_te, pf.zte(tip_te) + te_cut) if tip_te is not None else (s1, pf.zte(s1) + te_cut)
    R0 = (LE0[0] + ridge * (TE0[0] - LE0[0]), LE0[1] + ridge * (TE0[1] - LE0[1]))
    R1 = (LE1[0] + ridge * (TE1[0] - LE1[0]), LE1[1] + ridge * (TE1[1] - LE1[1]))
    h0, h1 = pf.thick(s0) / 2, pf.thick(s1) / 2
    up = np.array([0.0, 1.0, 0.0]) if pf.axis == "x" else np.array([1.0, 0.0, 0.0])
    for side in (1, -1):
        quad_plates(group, tag, [P(LE0, 0), P(LE1, 0), P(R1, side * h1), P(R0, side * h0)], up * side, plan=(pf, sgn),
                    kmax=kmax)
        quad_plates(group, tag, [P(R0, side * h0), P(R1, side * h1), P(TE1, 0), P(TE0, 0)], up * side, plan=(pf, sgn),
                    kmax=kmax)
    if pf.axis == "x":
        poly = [LE0, LE1, TE1, TE0]
        for (c, u, L, d) in cover_rects(poly, kmax=3):
            if u[0] < 0 or (abs(u[0]) < 1e-9 and u[1] < 0):
                u = -u
            ang = math.degrees(math.atan2(u[1], u[0]))
            HIT_PLATES.append(dict(offset=[round(sgn * c[0], 3), round(pf.base[1], 3), round(c[1], 3)],
                                   size=[round(L, 3), round(pf.thick((s0 + s1) / 2), 3), round(d, 3)],
                                   rotation=[0.0, round(-sgn * ang, 3), 0.0], name=("lwing" if sgn < 0 else "rwing")))


def face_ring(group, tag, z, outer_pts, xc, yc, r_in, face="north", depth=0.06):
    """殻の前の面を、外の多角形から内の円まで塞ぐ枠（レンズの周り）。"""
    n = len(outer_pts)
    hint = (0, 0, 1) if face == "north" else (0, 0, -1)
    zc = z - depth / 2 if face == "north" else z + depth / 2
    for i in range(n):
        j = (i + 1) % n
        o0, o1 = np.array(outer_pts[i]), np.array(outer_pts[j])
        d0 = (o0 - [xc, yc]) / np.linalg.norm(o0 - [xc, yc])
        d1 = (o1 - [xc, yc]) / np.linalg.norm(o1 - [xc, yc])
        i0, i1 = np.array([xc, yc]) + d0 * r_in, np.array([xc, yc]) + d1 * r_in
        Q = [np.array([q[0], q[1], zc]) for q in (o0, o1, i1, i0)]
        quad_plates(group, tag, Q, hint, t=depth, kmax=2)


# ---------------------------------------------------------------------------------------------
# 胴体。寸法はキットの真上の写真（参考画像 3）の幅の分布に合わせた（dev/drafts/adfx_01 の silhouette 比較）。
# 行: s（機首から）, 半幅, 下, 最も広い高さ, 上, 上の指数, 下の指数。上は丸く、下は平たい
def frow(s, hw, yb, ym, yt, pt, pb):
    return (Z(s), hw, yb, ym, yt, pt, pb)


FUSE = [frow(0.0, 0.05, 3.17, 3.22, 3.27, 2.0, 2.0), frow(0.4, 0.20, 3.02, 3.20, 3.38, 2.0, 2.0),
        frow(1.0, 0.36, 2.88, 3.18, 3.52, 2.2, 2.2), frow(2.0, 0.56, 2.76, 3.17, 3.70, 2.2, 2.4),
        frow(3.0, 0.62, 2.72, 3.20, 3.86, 2.4, 2.6), frow(4.0, 0.67, 2.70, 3.30, 3.98, 3.0, 2.6),
        frow(5.5, 0.68, 2.68, 3.40, 4.03, 4.0, 2.6), frow(6.5, 0.77, 2.67, 3.40, 4.03, 3.5, 2.8),
        frow(7.0, 1.02, 2.66, 3.38, 4.02, 3.0, 3.0), frow(9.0, 1.30, 2.63, 3.35, 4.00, 2.6, 3.2),
        frow(12.0, 1.42, 2.60, 3.35, 3.97, 2.4, 3.4), frow(15.0, 1.28, 2.60, 3.30, 3.90, 2.4, 3.4),
        frow(17.5, 0.95, 2.65, 3.25, 3.80, 2.2, 3.0), frow(18.5, 0.75, 2.73, 3.22, 3.70, 2.2, 2.6),
        frow(19.3, 0.55, 2.85, 3.22, 3.60, 2.0, 2.0)]
COCKPIT = (7.43, 4.93)     # 殻の上を抜く範囲（キャノピーの下、目 z 5.83 の前 1.6・後ろ 0.9）
TUB_FLOOR = 2.50 + CDY
TAIL_END = Z(19.3)

loft(body, "body", FUSE, Z(0.0), Z(18.3), open_top=COCKPIT, inner_tag="tub", hit="hull", extra=COCKPIT)
loft(body, "tailcone", FUSE, Z(18.3), TAIL_END, hit="hull")
lcap(body, "tailcone", TAIL_END, 0.0, FUSE, "south")
# 操縦席の床と後ろの壁（殻の上を抜いた所）
_w = row_at(FUSE, COCKPIT[0])[0] - 0.12
box(body, "tub", -_w, _w, TUB_FLOOR - 0.04, TUB_FLOOR, COCKPIT[1], COCKPIT[0])
box(body, "tub", -_w, _w, TUB_FLOOR, row_at(FUSE, COCKPIT[1])[3] - 0.02, COCKPIT[1] - 0.03, COCKPIT[1] + 0.03)

# 背の盛り上がり（キャノピーの後ろから尾まで。ポッドの下は高くして隙間を詰める）
UPPER = lambda phi: phi <= 180.0 + 1e-6 or phi >= 360.0 - 1e-6     # noqa: E731  上半分の面だけ
SPINE = [frow(6.6, 0.50, 3.90, 3.95, 4.66, 2.2, 3.0), frow(8.0, 0.50, 3.90, 3.95, 4.50, 2.2, 3.0),
         frow(10.5, 0.50, 3.85, 3.92, 4.32, 2.2, 3.0), frow(13.0, 0.56, 3.85, 3.90, 4.26, 2.4, 3.0),
         frow(17.5, 0.50, 3.75, 3.80, 4.16, 2.4, 3.0), frow(19.2, 0.28, 3.60, 3.62, 3.80, 2.2, 3.0)]
loft(body, "spine", SPINE, Z(6.6), Z(19.2), keep=UPPER)
lcap(body, "spine", Z(19.2), 0.0, SPINE, "south")

# エンジンナセル（翼の下に吊られる）。前は角張り、後ろへ丸くなる。内側は胴体の脇に重なって繋がる
NAC_X = 2.55
NAC_FRONT = 13.9
NACELLE = [frow(13.9, 0.42, 2.10, 2.75, 3.30, 2.4, 2.4), frow(14.6, 0.85, 1.35, 2.55, 3.48, 2.6, 2.8),
           frow(15.4, 1.05, 1.18, 2.50, 3.58, 2.8, 3.0),
           frow(16.5, 1.13, 1.25, 2.55, 3.65, 2.6, 2.8), frow(19.5, 1.10, 1.48, 2.58, 3.65, 2.2, 2.4),
           frow(22.0, 1.04, 1.56, 2.60, 3.64, 2.0, 2.0)]
NOZ_Y = YC
NOZ_RING = Z(23.25)
NAC_DARK = Z(19.0)   # これより後ろのナセルは焼けた濃い灰
for sgn in (-1, 1):
    hitname = "engine_left" if sgn < 0 else "engine_right"
    loft(body, "nacelle", NACELLE, Z(NAC_FRONT), Z(22.0), xc=sgn * NAC_X, hit=hitname)
    lcap(body, "nacelle", Z(NAC_FRONT), sgn * NAC_X, NACELLE, "north")

# 胴体とナセルの間を下から埋める芯（谷の底）
box(body, "body", -1.50, 1.50, 2.70, 3.40, Z(18.8), Z(12.8))

# 機首の後ろのチャイン（前胴の脇の縁）と、その後ろの甲板（主翼の付け根へ流れる前縁。キットの幅に合わせた）
CHINE_Y = 3.30
CHINE = Planform("x", (0, CHINE_Y, 0), le=((0.6, Z(6.9)), (1.6, Z(8.9))), te=((0.0, Z(12.3)), (1.6, Z(12.3))),
                 root=0.0, tip=1.6, t_root=0.30, t_tip=0.22)
DECK_Y = 3.43
DECK = Planform("x", (0, DECK_Y, 0), le=((1.6, Z(11.5)), (3.5, Z(14.7))), te=((0.0, Z(19.6)), (3.5, Z(19.6))),
                root=0.0, tip=3.5, t_root=0.28, t_tip=0.20)
for sgn in (-1, 1):
    plate(body, "deck", CHINE, 0.0, 1.6, sgn)
    plate(body, "deck", DECK, 0.0, 3.5, sgn)

# ---- 主翼（前進翼。キットの真上の写真: 前縁はほぼ真横、後縁が強く前へ出る。翼幅 16.4、翼端は斜めに切る）
WING_Y = 3.40
WING_TIP = 8.20
WING = Planform("x", (0, WING_Y, 0), le=((3.5, Z(14.6)), (WING_TIP, Z(14.3))), te=((3.5, Z(19.9)), (WING_TIP, Z(15.2))),
                root=3.5, tip=WING_TIP, t_root=0.34, t_tip=0.07, stations=(4.8, 6.0, 7.1),
                hinges=((3.8, 5.9, 0.85), (5.9, 7.7, 0.60)))
FLAP = (3.8, 5.9, 0.85)
AIL = (5.9, 7.7, 0.60)
for sgn in (-1, 1):
    foil(body, "wing", WING, 3.5, FLAP[0], sgn, kmax=3)
    foil(body, "wing", WING, FLAP[0], FLAP[1], sgn, te_cut=FLAP[2], kmax=3)
    foil(body, "wing", WING, AIL[0], AIL[1], sgn, te_cut=AIL[2], kmax=3)
    foil(body, "wing", WING, AIL[1], WING_TIP, sgn, tip_te=WING_TIP - 0.30, kmax=3)

# ---- カナード（全遊動。水平尾翼が無いので昇降舵の役）。上反角 10 度。位置はキットの幅に合わせて 0.3 m 後ろ
CANARD_Y = 3.55
CANARD_DIHEDRAL = 10.0
CANARD = Planform("x", (0, CANARD_Y, 0), le=((1.4, Z(9.0)), (3.3, Z(10.7))), te=((1.4, Z(12.05)), (3.3, Z(11.45))),
                  root=1.4, tip=3.3, t_root=0.16, t_tip=0.05, stations=(2.3,))
for sgn, name in ((-1, "LeftCanard"), (1, "RightCanard")):
    g = Group(name, (sgn * 1.5, CANARD_Y, Z(10.6)), (0, 0, sgn * CANARD_DIHEDRAL), parent=root)
    foil(g, "canard", CANARD, 1.4, 3.3, sgn)

# ---- 舵面
FLAP_T = 0.12
AIL_T = 0.08
surfaces = {}
for sgn, side in ((-1, "Left"), (1, "Right")):
    surfaces[side + "Flap"] = hinge_surface(root, side + "Flap", "surface", WING, sgn, FLAP[0], FLAP[1], FLAP[2],
                                            WING_Y, FLAP_T)
    surfaces[side + "Aileron"] = hinge_surface(root, side + "Aileron", "surface", WING, sgn, AIL[0], AIL[1], AIL[2],
                                               WING_Y, AIL_T)

# ---- 垂直尾翼。ナセルの外側の下寄りから生え、翼を貫いて内へ 28 度傾く（後ろから見て A の字）。翼型を持つ板
FIN_X, FIN_Y = 3.70, 2.10
FIN_CANT = 28.0
FIN_SPAN = 4.00
FIN_TE = Z(21.3)
RUDDER = (1.70, 3.70, 0.70)
for sgn, side in ((-1, "Left"), (1, "Right")):
    fin = Planform("y", (sgn * FIN_X, FIN_Y, 0), le=((0.0, Z(18.0)), (FIN_SPAN, Z(20.0))),
                   te=((0.0, FIN_TE), (FIN_SPAN, FIN_TE)), root=0.0, tip=FIN_SPAN, t_root=0.22, t_tip=0.07,
                   stations=(1.4, 2.7), hinges=((RUDDER[0], RUDDER[1], RUDDER[2]),))
    g = Group(side + "Fin", (sgn * FIN_X, FIN_Y, Z(19.6)), (0, 0, sgn * FIN_CANT), parent=root)
    foil(g, "fin", fin, 0.0, RUDDER[0], sgn)
    foil(g, "fin", fin, RUDDER[0], RUDDER[1], sgn, te_cut=RUDDER[2])
    foil(g, "fin", fin, RUDDER[1], FIN_SPAN, sgn)
    r = Group(side + "Rudder", (sgn * FIN_X, FIN_Y + RUDDER[0], FIN_TE + RUDDER[2]), parent=g)
    t = 0.07
    box(r, "surface", sgn * FIN_X - t / 2, sgn * FIN_X + t / 2, FIN_Y + RUDDER[0], FIN_Y + RUDDER[1],
        FIN_TE, FIN_TE + RUDDER[2], plan=("surface", sgn))
    surfaces[side + "Rudder"] = r

# ---- レーザーポッド（Zoisite TLS）。参考画像 2・9・10: 前端は機体の中ほど、丸い胴が前で膨らみ後ろへ絞れる。
# 前は角張った覆いがレンズを囲み、覆いは後ろへ細って胴に溶ける。背の上に縦の支柱 2 組（足に覆い）。外すならこのグループごと
POD_S0, POD_S1 = 12.3, 20.6
POD_Y = 5.42
pod = Group("LaserPod", (0, POD_Y, Z((POD_S0 + POD_S1) / 2)), parent=root)


def prow(s, r, pt=2.0, pb=2.3):
    return (Z(s), r, POD_Y - r, POD_Y, POD_Y + r, pt, pb)


POD = [prow(12.3, 0.62), prow(12.7, 0.74), prow(13.4, 0.80), prow(16.2, 0.79), prow(18.8, 0.70),
       prow(19.9, 0.50), prow(20.6, 0.26)]
loft(pod, "pod", POD, Z(12.3), Z(20.6), hit="pod")
lcap(pod, "pod", Z(12.3) - 0.10, 0.0, POD, "north", "lens")
# 前の覆い: 角張った断面（指数 4）でレンズを囲み、前の面はレンズの縁まで枠で塞ぐ
SHROUD = [(Z(12.15), 1.00, POD_Y - 0.86, POD_Y - 0.04, POD_Y + 0.84, 4.0, 4.0),
          (Z(13.3), 1.04, POD_Y - 0.92, POD_Y - 0.04, POD_Y + 0.90, 4.0, 4.0),
          (Z(15.8), 0.83, POD_Y - 0.80, POD_Y, POD_Y + 0.82, 2.6, 2.8)]
loft(pod, "pod", SHROUD, Z(12.15), Z(15.8), hit="pod")
face_ring(pod, "pod", Z(12.15), se_points(0.0, *row_at(SHROUD, Z(12.15))), 0.0, POD_Y - 0.04, 0.64)
# 支柱: 背から縦に 2 本ずつ 2 組。足は背の上の小さな覆い、頭はポッドの下に差し込む
for s_ in (POD_S0 + 1.7, POD_S1 - 2.0):
    zc = Z(s_)
    y_bot = surface_y(SPINE, zc, 0.0) - 0.04
    y_top = row_at(POD, zc)[1] + 0.10
    for sgn in (-1, 1):
        for dz in (-0.14, 0.14):
            box(pod, "strut_dark", sgn * 0.36 - 0.05, sgn * 0.36 + 0.05, y_bot, y_top, zc + dz - 0.05, zc + dz + 0.05)
        box(pod, "pod", sgn * 0.36 - 0.13, sgn * 0.36 + 0.13, y_bot - 0.05, y_bot + 0.12, zc - 0.36, zc + 0.36)

# ---------------------------------------------------------------------------------------------
# エンジン回りと操縦席回りの部品。寸法の比は同梱の戦闘機 9 機（F-22・Su-57・MiG-29・JAS 39・F/A-18E・
# Su-30SM・Su-33・MiG-31・Su-34）の平均に合わせた（2026-11-07 に測った。Su-27・F-15・F-14 は箱 UV で測れず外した）:
#   ノズル   外殻は軸の周りに回した板 16 枚（濃淡を交互）、長さは出口直径の約 1.1 倍で出口へ少し絞る。出口に厚い縁、
#            中は半径の約 1.2 倍の深さの黒い筒で、奥に保炎器の輪 2 つと中心の円錐（1 本あたり 70〜80 キューブ）
#   取り入れ口 断面の 6〜7 割の口、1 テクセルの明るい縁、黒いダクトの奥にエンジンの正面（Su-57・MiG-31）
#   キャノピー 目の前 1.71・後ろ 1.23・上 0.26、幅 0.95。厚み 0 のガラスの帯を回して張り（平均 22 枚）、
#            細い枠（0.05〜0.1 m、平均 7 本）。内装は F-22 の雛形 cockpit を目に合わせて実寸で据える


def poly_shell(group, tag, xc, yc, z0, z1, r0, r1, n=16, t=0.07, phase=0.5, hit=None):
    """軸 (xc, yc) の正 n 角の錐台を、面ごとに回した板で張る。r は中心から面までの距離。z0 が前。"""
    made = []
    half = math.pi / n
    for k in range(n):
        a = 2 * math.pi * (k + phase) / n
        d = np.array([math.cos(a), math.sin(a), 0.0])
        tang = np.array([-math.sin(a), math.cos(a), 0.0])
        p0 = np.array([xc, yc, z0]) + d * r0
        p1 = np.array([xc, yc, z1]) + d * r1
        lv = p1 - p0
        nrm = np.cross(tang, lv)
        nrm /= np.linalg.norm(nrm)
        if nrm @ d < 0:
            nrm = -nrm
        width = (r0 + r1) * math.tan(half)
        centre = (p0 + p1) / 2 - nrm * t / 2
        made.append(obox(group, tag, centre, tang, nrm, (width, t, float(np.linalg.norm(lv)) + t),
                         name=f"{tag}_{k}"))
    if hit is not None:
        SEG_BOXES.append((hit, xc, z0, z1, max(r0, r1), yc - max(r0, r1), yc + max(r0, r1)))
    return made


def annulus(group, tag, xc, yc, z, r_out, r_in, n=16, depth=0.08, phase=0.5, face="north"):
    """z の面に置く正 n 角の輪（外の面までの距離 r_out、内 r_in）。face の側が見える面。"""
    made = []
    half = math.pi / n
    zc = z - depth / 2 if face == "north" else z + depth / 2
    for k in range(n):
        a = 2 * math.pi * (k + phase) / n
        d = np.array([math.cos(a), math.sin(a), 0.0])
        tang = np.array([-math.sin(a), math.cos(a), 0.0])
        rm = (r_out + r_in) / 2
        width = 2 * rm * math.tan(half)
        centre = np.array([xc, yc, zc]) + d * rm
        # 局所 x = 接線、局所 y = 機軸（前）、局所 z = 外向き
        made.append(obox(group, tag, centre, tang, (0, 0, 1), (width, depth, r_out - r_in), name=f"{tag}_{k}"))
    return made


def oct_ring(group, tag, z, xc, outer, inner, chamfer, depth=0.06):
    """八角形の殻の前端を縁取る輪。outer / inner は (半幅, 下, 上)。"""
    PO, _ = octagon(xc, outer[0], outer[1], outer[2], chamfer)
    PI, _ = octagon(xc, inner[0], inner[1], inner[2], chamfer)
    made = []
    for i in range(8):
        j = (i + 1) % 8
        o0, o1 = np.array(PO[i]), np.array(PO[j])
        i0, i1 = np.array(PI[i]), np.array(PI[j])
        u = ((o1 - o0) + (i1 - i0)) / 2
        L = float(np.linalg.norm(u))
        if L < 0.02:
            continue
        mid = (o0 + o1 + i0 + i1) / 4
        radial = float(np.linalg.norm((o0 + o1) / 2 - (i0 + i1) / 2))
        tang = np.array([u[0], u[1], 0.0])
        made.append(obox(group, tag, (mid[0], mid[1], z - depth / 2), tang, (0, 0, 1), (L + radial * 0.8, depth, radial),
                         name=f"{tag}_{i}"))
    return made


# ---- 取り入れ口とノズル
LIP = 0.09                  # 縁の幅（1.5 テクセル）
DUCT = 1.60                 # ダクトの深さ（エンジンの正面まで）
INLET_X, INLET_S0, INLET_S1 = 1.70, 11.8, 13.9
NOZ_FRONT = Z(22.0)
NOZ_EXIT = Z(LENGTH)
NOZ_R0, NOZ_R1 = 1.00, 0.80
RIM = 0.14                  # 出口の縁（半径の 0.19）
RECESS = 1.00               # 出口から奥の壁まで（半径の 1.2 倍）
for sgn in (-1, 1):
    xc = sgn * NAC_X
    hitname = "engine_left" if sgn < 0 else "engine_right"
    xi = sgn * INLET_X
    INLET = [(Z(INLET_S0), 0.45, 1.75, 3.25), (Z(INLET_S0 + 1.0), 0.48, 1.60, 3.25), (Z(INLET_S1), 0.50, 1.55, 3.25)]
    shell(body, "inlet", INLET, Z(INLET_S0), Z(INLET_S1), xc=xi, chamfer=0.16, hit=hitname)
    zf = Z(INLET_S0)
    w0, b0, t0 = profile(INLET, zf)
    inner = (w0 - LIP, b0 + LIP, t0 - LIP)
    oct_ring(body, "lip", zf, xi, (w0, b0, t0), inner, 0.16)
    DUCT_T = [(zf, *inner), (zf - DUCT, inner[0] - 0.05, inner[1] + 0.05, inner[2] - 0.05)]
    shell(body, "duct", DUCT_T, zf, zf - DUCT, xc=xi, chamfer=0.16, t=0.03)
    cap(body, "duct", zf - DUCT, xi, *profile(DUCT_T, zf - DUCT), 0.16, "north", "fan")
    # ノズル: 外殻 16 枚、出口の縁、奥の筒、保炎器の輪 2 つ、中心の円錐、奥の壁
    poly_shell(body, "nozzle", xc, NOZ_Y, NOZ_FRONT, NOZ_EXIT, NOZ_R0, NOZ_R1, n=16, t=0.07, hit=hitname)
    annulus(body, "rim", xc, NOZ_Y, NOZ_EXIT, NOZ_R1, NOZ_R1 - RIM, n=16, depth=0.12, face="south")
    poly_shell(body, "noz_inner", xc, NOZ_Y, NOZ_EXIT + RECESS, NOZ_EXIT + 0.12, NOZ_R1 - RIM - 0.02,
               NOZ_R1 - RIM, n=16, t=0.04)
    for ro, ri in ((0.47, 0.40), (0.27, 0.21)):
        annulus(body, "holder", xc, NOZ_Y, NOZ_EXIT + 0.72, ro, ri, n=8, depth=0.05, face="south")
    poly_shell(body, "cone", xc, NOZ_Y, NOZ_EXIT + RECESS, NOZ_EXIT + 0.50, 0.20, 0.05, n=8, t=0.04)
    cap(body, "noz_back", NOZ_EXIT + RECESS, xc, NOZ_R1 - RIM, NOZ_Y - (NOZ_R1 - RIM), NOZ_Y + (NOZ_R1 - RIM), 0.30,
        "south")

# ---- キャノピー（目からの比で決める）。下の縁は胴体の表面の高さに置き、上半分の 12 角で張る（突き出さない）
EYE = np.array([0.0, 4.59, 5.83])
ex_, ey_, ez_ = EYE


def grow(z, hw, top=None):
    yb = surface_y(FUSE, z, hw)
    return (z, hw, yb - 0.01, yb, yb + 0.03 if top is None else top, 2.2, 2.0)


GLASS = [grow(ez_ + 1.71, 0.30), grow(ez_ + 1.00, 0.45, ey_ + 0.17), grow(ez_ + 0.30, 0.48, ey_ + 0.26),
         grow(ez_ - 0.45, 0.47, ey_ + 0.25), grow(ez_ - 1.23, 0.34, ey_ + 0.04)]
SILL = surface_y(FUSE, ez_, 0.48)
canopy = Group("CockpitHatch", (0, SILL, ez_ - 1.0), parent=root)
loft(canopy, "glass", GLASS, GLASS[0][0], GLASS[-1][0], t=0.0, keep=UPPER,
     extra=(ez_ + 1.35, ez_ + 0.65, ez_ - 0.08, ez_ - 0.85))
# 枠: 風防の弓（上半分の 7 面）と、左右の敷居（ガラスの下の縁に沿う）
zb = ez_ + 1.00
_r = row_at(GLASS, zb)
FR = [(zb + 0.04, _r[0] + 0.015, _r[1], _r[2], _r[3] + 0.015, _r[4], _r[5]),
      (zb - 0.04, _r[0] + 0.015, _r[1], _r[2], _r[3] + 0.015, _r[4], _r[5])]
loft(canopy, "frame", FR, zb + 0.04, zb - 0.04, t=0.05, keep=UPPER)
for s_ in (-1, 1):
    for ga, gb in zip(GLASS[:-1], GLASS[1:]):
        pa = np.array([s_ * ga[1], ga[3], ga[0]])
        pb = np.array([s_ * gb[1], gb[3], gb[0]])
        obox(canopy, "frame", (pa + pb) / 2, pb - pa, (0, 1, 0), (float(np.linalg.norm(pb - pa)) + 0.04, 0.06, 0.07))

# ---- 操縦席の中: F-22 の雛形 cockpit（95 キューブ）を目に合わせて実寸で据える。画素は F-22 のシートから写す
sys.path.insert(0, "F:/Java/AshVehicles/drafts/cockpit_template")
sys.path.insert(0, "F:/Java/AshVehicles/drafts/paint_lib")
from transplant import template as _tpl_template, place as _tpl_place   # noqa: E402

_T = _tpl_template()
_els, _grps = _tpl_place(_T, np.array([EYE[0] * U, EYE[1] * U, -EYE[2] * U]), 1.0)
_TEX = _T["tex"]
TPL_GROUPS = {}
for name in ("cockpit", "stick", "throttle"):
    g = _grps[name]
    parent = root if name == "cockpit" else TPL_GROUPS["cockpit"]
    G = Group(name, parent=parent)
    G.origin = [float(v) for v in g["origin"]]
    G.rot = [float(v) for v in g["rotation"]]
    TPL_GROUPS[name] = G
owner = {}
for name in ("cockpit", "stick", "throttle"):
    for i in _grps[name]["kids"]:
        owner[i] = name
for i, e in enumerate(_els):
    c = Cube(TPL_GROUPS[owner.get(i, "cockpit")], "tpl", e["from"], e["to"], origin=list(e["origin"]),
             rot=list(e.get("rotation", [0, 0, 0])), name=e.get("name", "cube"))
    c.tpl = {}
    for f, fd in e["faces"].items():
        u1, v1, u2, v2 = fd["uv"]
        x0, x1 = sorted((u1, u2))
        y0, y1 = sorted((v1, v2))
        X0, Y0 = int(x0), int(y0)
        X1, Y1 = max(X0 + 1, int(math.ceil(x1))), max(Y0 + 1, int(math.ceil(y1)))
        crop = _TEX[Y0:Y1, X0:X1].copy()
        if u1 > u2:
            crop = crop[:, ::-1]
        if v1 > v2:
            crop = crop[::-1]
        c.tpl[f] = (crop, fd.get("rotation"))
SEAT_POINT = [0.0, round(EYE[1] - 1.446, 3), round(EYE[2] - 0.10, 3)]     # F-22 の目と座席の点の差


# ---- 降着装置。脚は出た姿勢、扉は開いた姿勢で作る（gear_up が畳む）


def wheel(group, x, y, z, r, width):
    for k in range(4):
        rbox(group, "wheel", (x, y, z), (width * U, 2 * r * U, 0.82 * r * U), (45 * k, 0, 0))
    rbox(group, "hub", (x, y, z), ((width + 0.02) * U, 0.9 * r * U, 0.9 * r * U), (0, 0, 0))


NOSE_Z, NOSE_R, NOSE_PIVOT = Z(6.0), 0.35, 2.35 + UP
fg = Group("FGear", (0, NOSE_PIVOT, NOSE_Z), parent=root)
box(fg, "strut", -0.08, 0.08, 0.66, NOSE_PIVOT, NOSE_Z - 0.08, NOSE_Z + 0.08)
box(fg, "strut", -0.16, 0.16, 0.66, 0.76, NOSE_Z - 0.06, NOSE_Z + 0.06)
for s in (-1, 1):
    box(fg, "strut", s * 0.16 - 0.03, s * 0.16 + 0.03, NOSE_R - 0.04, 0.74, NOSE_Z - 0.05, NOSE_Z + 0.05)
box(fg, "strut", -0.05, 0.05, 1.10, 1.45, NOSE_Z + 0.08, NOSE_Z + 0.18)
fw = Group("FWheel", (0, NOSE_R, NOSE_Z), parent=fg)
wheel(fw, 0, NOSE_R, NOSE_Z, NOSE_R, 0.22)

MAIN_X, MAIN_Z, MAIN_R, MAIN_PIVOT = INLET_X, Z(12.8), 0.46, 2.25
for sgn, side in ((-1, "L"), (1, "R")):
    g = Group(side + "Gear", (sgn * MAIN_X, MAIN_PIVOT, MAIN_Z), parent=root)
    x = sgn * MAIN_X
    box(g, "strut", x - 0.09, x + 0.09, MAIN_R + 0.05, MAIN_PIVOT, MAIN_Z - 0.09, MAIN_Z + 0.09)
    box(g, "strut", x - 0.05, x + 0.05, MAIN_R + 0.10, MAIN_R + 0.70, MAIN_Z + 0.09, MAIN_Z + 0.21)
    box(g, "strut", x - 0.42, x + 0.42, MAIN_R - 0.05, MAIN_R + 0.05, MAIN_Z - 0.05, MAIN_Z + 0.05)
    a_ = np.array([x, MAIN_R + 0.85, MAIN_Z])
    b_ = np.array([x - sgn * 0.40, MAIN_PIVOT - 0.12, MAIN_Z])
    obox(g, "strut", (a_ + b_) / 2, b_ - a_, (0, 0, 1), (float(np.linalg.norm(b_ - a_)), 0.08, 0.08))
    w = Group(side + "Wheel", (x, MAIN_R, MAIN_Z), parent=g)
    for dx in (-0.25, 0.25):
        wheel(w, x + dx, MAIN_R, MAIN_Z, MAIN_R, 0.24)

# 扉。前脚は脚室の左右に 2 枚（外の縁が蝶番）、主脚はナセルの下に 1 枚（内の縁が蝶番）
NOSE_BAY = (NOSE_Z + 0.35, NOSE_Z - (NOSE_PIVOT - NOSE_R) - 0.40)
NOSE_DOOR_W = 0.30
doors = {}
for sgn, side in ((-1, "L"), (1, "R")):
    hx = sgn * NOSE_DOOR_W
    hy = 1.93 + UP
    g = Group("FGearDoor" + side, (hx, hy, (NOSE_BAY[0] + NOSE_BAY[1]) / 2), parent=root)
    box(g, "door", hx - 0.015, hx + 0.015, hy - NOSE_DOOR_W, hy, NOSE_BAY[1], NOSE_BAY[0],
        face_tags={"east" if sgn < 0 else "west": "bay"})
    doors["FGearDoor" + side] = (g, sgn * 90.0)

MAIN_BAY = (MAIN_Z + 0.35, MAIN_Z - (MAIN_PIVOT - MAIN_R) - 0.45)
MAIN_DOOR_W = 0.85
for sgn, side in ((-1, "L"), (1, "R")):
    hx = sgn * (INLET_X - 0.45)
    hy = 1.55
    g = Group(side + "GearDoor", (hx, hy, (MAIN_BAY[0] + MAIN_BAY[1]) / 2), parent=root)
    box(g, "door", hx - 0.015, hx + 0.015, hy - MAIN_DOOR_W, hy, MAIN_BAY[1], MAIN_BAY[0],
        face_tags={"west" if sgn < 0 else "east": "bay"})
    doors[side + "GearDoor"] = (g, sgn * 90.0)

# 胴体下の倉（画像 2 で脚を出すと開いて中の黄色が見える）。扉は縁が蝶番で垂れ、gear_up で内へ閉じる
BAY_S = (11.6, 15.2)
BAY_W = 0.55
BAY_Y = row_at(FUSE, Z(13.0))[1]
for sgn, side in ((-1, "L"), (1, "R")):
    hx = sgn * BAY_W
    g = Group("BayDoor" + side, (hx, BAY_Y, Z(sum(BAY_S) / 2)), parent=root)
    box(g, "door", hx - 0.015, hx + 0.015, BAY_Y - BAY_W, BAY_Y, Z(BAY_S[1]), Z(BAY_S[0]),
        face_tags={"east" if sgn < 0 else "west": "bay_yellow"})
    doors["BayDoor" + side] = (g, -sgn * 90.0)

# 脚の畳み方（アニメーションの値。x と y は bbmodel の回転と符号が逆、z は同じ）
GEAR_UP = {
    "FGear": (90.0, 0.0, 0.0),     # 前脚は後ろへ
    "LGear": (90.0, 0.0, 0.0),     # 主脚も後ろへ（ナセルの中へ）
    "RGear": (90.0, 0.0, 0.0),
}
for name, (g, a) in doors.items():
    GEAR_UP[name] = (0.0, 0.0, a)
GEAR_UP["FGearDoorL"] = (0.0, 0.0, 90.0)
GEAR_UP["FGearDoorR"] = (0.0, 0.0, -90.0)
DOOR_NAMES = [n for n in GEAR_UP if "Door" in n]
LEG_NAMES = ["FGear", "LGear", "RGear"]


RADOME_Z = Z(2.4)

# ---------------------------------------------------------------------------------------------
# 変換と面

FACES = ("north", "east", "south", "west", "up", "down")
NORMALS = {"north": (0, 0, -1), "south": (0, 0, 1), "east": (1, 0, 0), "west": (-1, 0, 0), "up": (0, 1, 0),
           "down": (0, -1, 0)}
INTERIOR = {"tub", "panel", "glare", "console", "hud", "seat", "headrest", "handle", "black"}


def all_cubes(g=root):
    for c in g.children:
        if isinstance(c, Cube):
            yield c
        else:
            yield from all_cubes(c)


def all_groups(g=root):
    yield g
    for c in g.children:
        if isinstance(c, Group):
            yield from all_groups(c)


parents = {}
for g in all_groups():
    for c in g.children:
        parents[id(c)] = g


def face_tag(c, f):
    return c.face_tags.get(f, c.tag)


def face_density(c, f):
    t = face_tag(c, f)
    if t in INTERIOR:
        return 4.0
    if t in ("frame", "strut", "hub"):
        return 2.0
    return 1.0


def face_size(c, f):
    if hasattr(c, "tpl"):
        crop = c.tpl[f][0]
        return crop.shape[1], crop.shape[0]
    d = face_density(c, f)
    sx, sy, sz = (c.to[i] - c.frm[i] for i in range(3))
    if f in ("north", "south"):
        a, b = sx, sy
    elif f in ("east", "west"):
        a, b = sz, sy
    else:
        a, b = sx, sz
    return max(1, int(round(a * d))), max(1, int(round(b * d)))


def face_points(c, f, S, T):
    """面上の点（回転前のキューブ座標、bb）。S は u 方向、T は v 方向（上から下）で 0..1。"""
    (fx, fy, fz), (tx, ty, tz) = c.frm, c.to
    one = np.ones_like(S)
    if f == "north":
        return np.stack([tx + (fx - tx) * S, ty + (fy - ty) * T, fz * one], -1)
    if f == "south":
        return np.stack([fx + (tx - fx) * S, ty + (fy - ty) * T, tz * one], -1)
    if f == "east":
        return np.stack([tx * one, ty + (fy - ty) * T, tz + (fz - tz) * S], -1)
    if f == "west":
        return np.stack([fx * one, ty + (fy - ty) * T, fz + (tz - fz) * S], -1)
    if f == "up":
        return np.stack([fx + (tx - fx) * S, ty * one, fz + (tz - fz) * T], -1)
    return np.stack([fx + (tx - fx) * S, fy * one, tz + (fz - tz) * T], -1)


def cube_transform(c, pts, normal, pose=None, groups=True):
    R = rot_matrix(c.rot)
    o = np.array(c.origin)
    p = (pts - o) @ R.T + o
    n = R @ np.array(normal, dtype=float)
    if groups:
        g = parents[id(c)]
        while g is not None:
            r = list(g.rot)
            if pose and g.name in pose:
                a = pose[g.name]
                r = [r[0] - a[0], r[1] - a[1], r[2] + a[2]]
            if any(abs(v) > 1e-9 for v in r):
                Rg = rot_matrix(r)
                og = np.array(g.origin)
                p = (p - og) @ Rg.T + og
                n = Rg @ n
            g = g.parent
    return p, n


def to_aircraft(p):
    return np.stack([p[..., 0] / U, p[..., 1] / U, -p[..., 2] / U], -1)


# ---------------------------------------------------------------------------------------------
# UV の割り付け

rects = []
for c in all_cubes():
    for f in FACES:
        w, h = face_size(c, f)
        rects.append((h, w, c, f))
rects.sort(key=lambda r: (-r[0], -r[1]))


def pack(width):
    x = y = shelf = 0
    out = []
    for h, w, c, f in rects:
        if x + w > width:
            x, y, shelf = 0, y + shelf, 0
        out.append((c, f, x, y, w, h))
        x += w
        shelf = max(shelf, h)
    return out, y + shelf


for TEX in (1024, 2048):
    placed, used = pack(TEX)
    if used <= TEX:
        break
print(f"cubes {sum(1 for _ in all_cubes())}, faces {len(rects)}, sheet {TEX}x{TEX}, used height {used}")
for c, f, x, y, w, h in placed:
    c.uv[f] = (x, y, w, h)

# ---------------------------------------------------------------------------------------------
# 塗り

TOP = np.array([222, 224, 224])
BOTTOM = np.array([204, 206, 208])
RADOME = np.array([30, 30, 32])
ANTIGLARE = np.array([118, 122, 126])
TRIM = np.array([34, 34, 37])          # 前縁の黒い帯
HOT = np.array([88, 90, 95])           # ナセル後部の焼けた灰
POD_GREY = np.array([46, 48, 53])      # レーザーポッド
PIXY_RED = np.array([196, 40, 36])     # Pixy 機の右翼
YELLOW = np.array([232, 196, 40])
NOZZLE_A = np.array([150, 152, 156])
NOZZLE_B = np.array([126, 128, 132])
BLACK = np.array([18, 18, 20])
LIP = np.array([150, 156, 162])
BAY = np.array([126, 140, 104])
STRUT = np.array([196, 198, 190])
TYRE = np.array([30, 30, 32])
HUB = np.array([150, 150, 146])
FRAME = np.array([46, 51, 58])
FRAME_EDGE = np.array([150, 196, 214])
STREAK = np.array([182, 222, 238])
TUB = np.array([64, 64, 64])         # F-22 の雛形の床と壁
TUB_RIM = np.array([89, 89, 89])
PANEL = np.array([96, 100, 104])
MFD = np.array([20, 32, 72])
CYAN = np.array([80, 220, 230])
CREAM = np.array([226, 220, 188])
SEAT = np.array([86, 96, 70])
RED = np.array([196, 34, 34])
WHITE = np.array([236, 236, 232])
BLUE = np.array([38, 70, 160])
WALK = np.array([170, 44, 40])

T = 1.0 / 16.0   # 1 テクセル（外板）

FUSE_RINGS = (9.20, 7.95, 5.05, 3.00, 1.00, -1.00, -3.00, -5.00, -7.00)
NAC_RINGS = (-1.90, -3.40, -4.90, -6.40, -7.90, -9.40, -10.60)

FONT = {
    "0": ["111", "101", "101", "101", "111"],
    "1": ["010", "110", "010", "010", "111"],
}


def text_mask(text, tx, ty, dot=2):
    """3×5 のドット文字。tx, ty はテクセル（文字列の左上が 0）。白、縁取り、外の 3 値。"""
    inside = np.zeros(tx.shape, bool)
    for k, ch in enumerate(text):
        rows = FONT[ch]
        cx = tx - k * (3 * dot + 2)
        for r, row in enumerate(rows):
            for q, bit in enumerate(row):
                if bit == "1":
                    inside |= (cx >= q * dot) & (cx < (q + 1) * dot) & (ty >= r * dot) & (ty < (r + 1) * dot)
    return inside


def star_inside(u, v, r):
    """五芒星（上向き）。u 右、v 上（m）。"""
    ang = np.arctan2(u, v)
    rad = np.hypot(u, v)
    # 72 度ごとに畳み、頂点 (r, 0) と内の頂点 (inner, 36 度) を結ぶ辺の原点側を内とする
    k = np.abs((ang % (2 * math.pi / 5)) - math.pi / 5)
    k = math.pi / 5 - k
    inner = r * 0.382
    x1, y1 = r, 0.0
    x2, y2 = inner * math.cos(math.pi / 5), inner * math.sin(math.pi / 5)
    px = rad * np.cos(k)
    py = rad * np.sin(k)
    cross = (x2 - x1) * (py - y1) - (y2 - y1) * (px - x1)
    return cross >= 0


def shade(col, f):
    return np.clip(col * f, 0, 255)


def paint_face(c, f, w, h):
    tag = face_tag(c, f)
    tpl_face = c.tpl[f] if hasattr(c, "tpl") else None
    I, J = np.meshgrid(np.arange(w), np.arange(h))
    S = (I + 0.5) / w
    Tt = (J + 0.5) / h
    pts = face_points(c, f, S, Tt)
    p, n = cube_transform(c, pts, NORMALS[f], groups=False)
    A = to_aircraft(p)
    x, y, z = A[..., 0], A[..., 1], A[..., 2]
    nx, ny, nz = n[0], n[1], -n[2]
    rgb = np.zeros((h, w, 3))
    alpha = np.full((h, w), 255, np.uint8)

    edge_px = (I == 0) | (J == 0) | (I == w - 1) | (J == h - 1)

    if tpl_face is not None:
        crop = tpl_face[0]
        rgb[:] = crop[..., :3]
        alpha[:] = crop[..., 3]
        return rgb, alpha

    if tag == "glass":
        # 同梱機のガラス: ほぼ透明で、映り込みの淡い点と斜めの筋だけが残る
        alpha[:] = 0
        s = (z - EYE[2]) + 0.7 * (y - EYE[1])
        # F-22 と同じ: 帯の縁に 1 テクセルの淡い線、面の中はまばらな点
        # 画像のガラスは濃いスモーク。cutout では半透明にできないので、暗い斜めの帯と縁で濃く見せる
        # 屋根の帯（上を向く面）は不透明の濃い色に映り込みの線 1 本、横の帯は抜いて縁だけ（横から操縦者が見える）
        rgb[:] = np.array([40, 44, 52])
        if f in ("up", "down") and ny > 0.75:
            alpha[:] = 255
            hl = np.abs((z - EYE[2]) + 0.5 * (I / max(w, 1)) - 0.55) < 0.05
            rgb[hl] = np.array([150, 160, 172])
            return rgb, alpha
        streak = (I == 0) | (I == w - 1)
        if f not in ("up", "down"):
            streak[:] = False
        alpha[streak] = 255
        return rgb, alpha

    if tag == "frame":
        rgb[:] = np.array([48, 50, 56])
        rgb[edge_px] = np.array([70, 72, 78])
        return rgb, alpha
    if tag == "inlet":
        rgb[:] = np.array([30, 30, 34])
        rgb[edge_px] = np.array([46, 46, 52])
        if ny > 0.3:
            rgb[:] = shade(rgb, 1.15)
        return rgb, alpha
    if tag == "strut_dark":
        rgb[:] = np.array([52, 54, 58])
        return rgb, alpha
    if tag == "bay_yellow":
        rgb[:] = np.array([196, 180, 92])
        rgb[edge_px] = np.array([150, 136, 66])
        return rgb, alpha
    if tag == "lip":
        rgb[:] = np.array([120, 122, 126])
        return rgb, alpha
    if tag in ("duct", "noz_back"):
        rgb[:] = np.array([16, 16, 18]) if tag == "duct" else np.array([28, 22, 20])
        return rgb, alpha
    if tag == "fan":
        xc_ = c.sec[0]
        yc_ = (c.sec[2] + c.sec[3]) / 2
        rr = np.hypot(x - xc_, y - yc_)
        ang = np.arctan2(y - yc_, x - xc_)
        blade = (np.floor((ang + math.pi) / (2 * math.pi) * 18) % 2) == 0
        rgb[:] = np.where(blade[..., None], np.array([86, 88, 92]), np.array([52, 54, 58]))
        rgb[rr < 0.20] = np.array([120, 122, 126])
        rgb[rr < 0.08] = np.array([40, 40, 44])
        return rgb, alpha
    if tag == "rim":
        rgb[:] = np.array([178, 180, 184])
        rgb[edge_px] = np.array([140, 142, 146])
        return rgb, alpha
    if tag == "noz_inner":
        rgb[:] = np.array([44, 40, 38])
        rgb[(I % 4) == 0] = np.array([34, 30, 28])
        return rgb, alpha
    if tag == "holder":
        rgb[:] = np.array([104, 98, 92])
        return rgb, alpha
    if tag == "cone":
        rgb[:] = np.array([70, 66, 62])
        return rgb, alpha

    if tag in ("tub",):
        rgb[:] = TUB
        if ny > 0.5:
            rgb[:] = TUB if y.mean() < TUB_FLOOR + 0.02 else TUB_RIM
        rgb[edge_px] = TUB_RIM
        return rgb, alpha

    if tag == "panel":
        y = y - CDY
        rgb[:] = PANEL
        if nz < -0.5:   # 操縦者の方を向く面（機体の後ろ向き）
            for xc in (-0.26, 0.26):
                m = (np.abs(x - xc) < 0.12) & (y > 2.64) & (y < 2.90)
                rgb[m] = MFD
                cross = m & ((np.abs(x - xc) < 0.008) | (np.abs(y - 2.77) < 0.008))
                rgb[cross] = CYAN
                ring = (np.abs(x - xc) < 0.15) & (y > 2.61) & (y < 2.93) & ~m
                dots = ring & (((I // 3) + (J // 3)) % 2 == 0)
                rgb[dots] = np.where(((I[dots] // 3) % 3 == 0)[:, None], CREAM, np.array([150, 200, 210]))
            m = (np.abs(x) < 0.08) & (y > 2.92) & (y < 3.08)
            rgb[m] = np.array([24, 26, 30])
            rgb[(np.abs(x) < 0.08) & (np.abs(y - 3.0) < 0.006)] = np.array([90, 200, 90])
        rgb[edge_px] = shade(PANEL, 1.25)
        return rgb, alpha

    if tag == "glare":
        rgb[:] = np.array([26, 26, 30])
        return rgb, alpha
    if tag == "hud":
        rgb[:] = np.array([40, 44, 50])
        inner = (I > 1) & (I < w - 2) & (J > 1)
        alpha[inner] = 0
        return rgb, alpha
    if tag == "console":
        rgb[:] = np.array([88, 93, 98])
        if ny > 0.5:
            btn = ((I % 6) < 2) & ((J % 6) < 2)
            kind = ((I // 6) * 7 + (J // 6) * 3) % 9
            col = np.where((kind == 0)[..., None], np.array([214, 130, 130]),
                           np.where((kind == 4)[..., None], np.array([140, 200, 140]), np.array([170, 172, 176])))
            rgb[btn] = col[btn]
        rgb[edge_px] = np.array([120, 126, 132])
        return rgb, alpha
    if tag == "seat":
        rgb[:] = SEAT
        if ny > 0.5:
            chk = ((I // 4) + (J // 4)) % 2 == 0
            rgb[chk] = np.array([120, 122, 118])
        rgb[edge_px] = shade(SEAT, 0.7)
        return rgb, alpha
    if tag == "headrest":
        rgb[:] = np.array([40, 42, 44])
        return rgb, alpha
    if tag == "handle":
        stripe = ((I + J) // 3) % 2 == 0
        rgb[:] = np.array([20, 20, 20])
        rgb[stripe] = np.array([230, 196, 40])
        return rgb, alpha
    if tag == "black":
        rgb[:] = np.array([22, 22, 24])
        return rgb, alpha

    if tag in ("strut", "hub"):
        rgb[:] = STRUT if tag == "strut" else HUB
        rgb[edge_px] = shade(rgb[edge_px], 0.8)
        return rgb, alpha
    if tag == "wheel":
        rgb[:] = TYRE
        return rgb, alpha
    if tag == "bay":
        rgb[:] = BAY
        rgb[edge_px] = shade(BAY, 0.75)
        return rgb, alpha

    if tag == "lens":
        rr = np.hypot(x, y - POD_Y)
        rgb[:] = np.array([40, 40, 46])
        rgb[rr < 0.50] = np.array([70, 24, 92])
        rgb[rr < 0.38] = np.array([150, 60, 180])
        rgb[rr < 0.22] = np.array([226, 150, 240])
        rgb[(rr < 0.12) & (x - rr * 0 > 0.0) & (y > POD_Y)] = np.array([250, 230, 255])
        rgb[(rr > 0.50) & (rr < 0.55)] = np.array([150, 152, 156])
        return rgb, alpha
    if tag == "intake":
        # 取り入れ口の正面。輪切りの外形を 2 テクセル縮めた内側が暗く、縁は金属のリップ。重なる 2 つの箱が
        # 同じ点で同じ色になるよう、箱の縁ではなく輪切りの形から決める
        xc, sw, yb, yt, cc = c.sec
        dx = np.abs(x - xc)
        ym, hh = (yb + yt) / 2, (yt - yb) / 2
        dy = np.abs(y - ym)
        inner = (dx < sw - 4 * T) & (dy < hh - 4 * T) & (dx + dy < sw + hh - cc - 6 * T)
        rgb[:] = LIP
        rgb[inner] = BLACK
        return rgb, alpha
    if tag == "nozzle_end":
        cy = NOZ_Y
        cx = math.copysign(NAC_X, x.mean())
        rr = np.hypot(x - cx, y - cy)
        rgb[:] = BLACK
        rgb[(rr > 0.62)] = NOZZLE_B
        rgb[(rr > 0.40) & (rr < 0.50)] = np.array([60, 40, 34])
        return rgb, alpha
    if tag == "nozzle":
        cy = NOZ_Y
        cx = math.copysign(NAC_X, x.mean())
        ang = np.arctan2(y - cy, x - cx)
        sector = np.floor((ang + math.pi) / (2 * math.pi) * 16).astype(int)
        rgb[:] = np.where((sector % 2 == 0)[..., None], NOZZLE_A, NOZZLE_B)
        gap = np.abs(((ang + math.pi) / (2 * math.pi) * 16) % 1.0 - 0.0) < 0.06
        rgb[gap] = np.array([96, 98, 102])
        for zr in (NOZ_RING, NOZ_FRONT - 0.15, NOZ_EXIT + 0.25):
            rgb[np.abs(z - zr) < T * 0.6] = np.array([88, 88, 92])
        return rgb, alpha

    # ---------------- 外板
    if ny > 0.3:
        base = np.broadcast_to(TOP, (h, w, 3)).copy()
    elif ny < -0.3:
        base = np.broadcast_to(BOTTOM, (h, w, 3)).copy()
    else:
        upper = y > WING_Y - 0.06
        base = np.where(upper[..., None], TOP, BOTTOM).astype(float)
    if tag == "door":
        base[:] = BOTTOM
    if tag in ("nacelle", "nozzle") or (tag == "door" and abs(x.mean()) > 1.0):
        base[z < NAC_DARK] = HOT
    if tag == "pod":
        base[:] = POD_GREY if ny > -0.3 else shade(POD_GREY, 0.85)
    rgb[:] = base
    # 前縁の黒い帯（主翼・カナード・チャインと甲板・垂直尾翼）
    trim = np.zeros((h, w), bool)
    if tag in ("wing", "canard", "fin", "deck") and isinstance(c.plan, tuple) and isinstance(c.plan[0], Planform):
        pf_, _ = c.plan
        s_ = np.abs(x) if pf_.axis == "x" else None
        if s_ is not None:
            band = {"wing": 0.32, "canard": 0.22, "deck": 0.26}[tag]
            trim = (pf_.zle(s_) - z) * math.cos(math.atan(pf_.slope(pf_.le))) < band
    pixy = PIXY and x.mean() > 0 and (tag == "wing" or (tag == "surface" and abs(y.mean() - WING_Y) < 0.3))
    dark = np.zeros((h, w), bool)
    light = np.zeros((h, w), bool)
    rivet = np.zeros((h, w), bool)

    if tag in ("body", "tailcone", "spine", "deck", "nacelle", "pod", "door"):
        rings = NAC_RINGS if tag == "nacelle" else FUSE_RINGS
        if abs(nz) < 0.7:
            for zl in rings:
                d = z - zl
                dark |= np.abs(d) < T * 0.5
                light |= (d < -T * 0.5) & (d > -T * 1.5)
                rivet |= (d < -T * 2.5) & (d > -T * 3.5) & ((I + J) % 3 == 0)
        if abs(nx) > 0.5 and tag in ("body", "nacelle"):
            for yl in (3.00, 3.70) if tag == "body" else (1.90, 3.30):
                d = y - yl
                dark |= np.abs(d) < T * 0.5
                light |= (d > T * 0.5) & (d < T * 1.5)
        if ny > 0.5 and tag in ("body", "spine"):
            for xl in (-0.36, 0.36):
                dark |= np.abs(x - xl) < T * 0.5
        if tag == "deck" and ny > 0.5:
            # 赤い破線の歩行帯
            for xl in ():
                walk = (np.abs(x - xl) < T * 0.6) & (z < 2.3) & (z > -2.2) & (np.floor(z * 16) % 5 < 3)
                rgb[walk] = WALK
                corner = (np.abs(np.abs(x - xl) - np.abs(z - 2.3)) < T * 0.6) & (np.abs(x - xl) < T * 2.5)
                rgb[corner] = WALK
            for xl in (-1.15, 1.15, -3.45, 3.45):
                dark |= np.abs(x - xl) < T * 0.5
        if tag == "nacelle" and abs(nx) > 0.5:
            # 点検口: 枠と四隅のネジ
            for (za, zb, ya, yb) in ((-4.2, -5.3, 1.95, 2.45), (-6.8, -7.6, 1.80, 2.35), (-8.6, -9.4, 1.95, 2.45)):
                inside = (z < za) & (z > zb) & (y > ya) & (y < yb)
                frame = inside & ((z > za - T) | (z < zb + T) | (y < ya + T) | (y > yb - T))
                dark |= frame
                for zz in (za - 2 * T, zb + 2 * T):
                    for yy in (ya + 2 * T, yb - 2 * T):
                        rivet |= (np.abs(z - zz) < T * 0.5) & (np.abs(y - yy) < T * 0.5)
            # 縞の通気口
            vent = (z < -2.0) & (z > -2.5) & (y > 3.0) & (y < 3.2) & (np.floor(z * 16) % 2 == 0)
            rgb[vent] = np.array([30, 32, 36])
        if tag in ("body", "nacelle") and ny < -0.5:
            # 脚の収納部（扉の間に見える）
            well = ((np.abs(np.abs(x) - INLET_X) < 0.40) & (z < MAIN_BAY[0]) & (z > MAIN_BAY[1])) | \
                   ((np.abs(x) < NOSE_DOOR_W) & (z < NOSE_BAY[0]) & (z > NOSE_BAY[1]))
            rgb[well] = BAY
            dark &= ~well
            light &= ~well
            rivet &= ~well
        if tag == "body" and ny < -0.5:
            inbay = (np.abs(x) < BAY_W) & (z < Z(BAY_S[0])) & (z > Z(BAY_S[1]))
            rgb[inbay] = np.array([196, 180, 92])
            dark &= ~inbay
            light &= ~inbay
            rivet &= ~inbay
        if PIXY and tag in ("nacelle", "deck") and ny > 0.5:
            # Pixy 機はポッドの周りのナセル上面が黒い（画像 9）
            blk = (z < Z(15.0)) & (z > Z(18.8)) & (np.abs(x) > 1.40) & (np.abs(x) < 1.95)
            rgb[blk] = TRIM
        if tag == "body" and abs(nx) > 0.5:
            # 機首の横の黄色い逆三角（画像 9）
            u = z - Z(3.9)
            v = y - 3.35
            hh, ww = 0.40, 0.45
            k = (v + hh / 2) / hh
            outer = (k >= 0) & (k <= 1) & (np.abs(u) <= k * ww / 2)
            k2 = (v + hh / 2 - 2.5 * T) / (hh - 4 * T)
            inner_ = (k2 >= 0) & (k2 <= 1) & (np.abs(u) <= k2 * (ww / 2 - 2 * T))
            rgb[outer] = TRIM
            rgb[inner_] = YELLOW
            dark &= ~outer
            light &= ~outer
            rivet &= ~outer
        if tag in ("body",) and z.max() > RADOME_Z - 1e-6:
            r = z > RADOME_Z
            rgb[r] = RADOME
            dark &= ~r | (np.abs(z - RADOME_Z) < T * 0.5)
            light &= ~r
            rivet &= ~r
        if tag == "body" and ny > 0.3:
            ag = (z < RADOME_Z) & (z > COCKPIT[0]) & (np.abs(x) < 0.42)
            rgb[ag] = ANTIGLARE
    elif tag in ("wing", "canard", "tail", "fin") and c.plan is not None:
        pf, sgn = c.plan
        if pf.axis == "x":
            s, thick_axis = np.abs(x), ny
        else:
            s, thick_axis = y - pf.base[1], nx
        if abs(thick_axis) > 0.5:
            zle, zte = pf.zle(s), pf.zte(s)
            cle = math.cos(math.atan(pf.slope(pf.le)))
            cte = math.cos(math.atan(pf.slope(pf.te)))
            dle = (zle - z) * cle
            dte = (z - zte) * cte
            light |= dle < T
            dark |= (dle >= 3 * T) & (dle < 4 * T)
            light |= dte < T
            light |= (pf.tip - s) < T
            chord = zle - zte
            spar = z - (zte + 0.45 * chord)
            dark |= np.abs(spar) < T * 0.5
            light |= (spar > T * 0.5) & (spar < T * 1.5)
            for st in pf.stations:
                d = s - st
                dark |= (np.abs(d) < T * 0.5) & (dle > 4 * T)
                light |= (d > T * 0.5) & (d < T * 1.5) & (dle > 4 * T)
            for (h0, h1, cc) in pf.hinges:
                m = (s >= h0) & (s <= h1)
                dark |= m & (np.abs(z - (zte + cc)) < T * 0.6)
            if PIXY and tag == "wing" and sgn < 0 and ny > 0.5:
                rgb[(dte > 0.25) & (dte < 0.80)] = np.array([112, 114, 118])
            if tag == "wing" and ny > 0.5:
                # 翼根の歩行帯の角と、翼の上の「×」
                xmark = (np.abs(np.abs(s - 4.6) - np.abs(z + 4.6)) < T * 0.6) & (np.abs(s - 4.6) < T * 2.5)
                rgb[xmark] = WALK
            if tag == "fin" and abs(nx) > 0.5:
                # 前縁の黒い帯と、外側の面の黄色い逆三角（黒縁）
                trim = dle < 0.26
                if True:
                    u = z - Z(20.55)
                    v = s - 3.05
                    hh, ww = 0.62, 0.70
                    k = (v + hh / 2) / hh                      # 0 が下の頂点、1 が上の辺
                    outer = (k >= 0) & (k <= 1) & (np.abs(u) <= k * ww / 2)
                    k2 = (v + hh / 2 - 2.5 * T) / (hh - 4 * T)
                    inner = (k2 >= 0) & (k2 <= 1) & (np.abs(u) <= k2 * (ww / 2 - 2 * T))
                    rgb[outer] = TRIM
                    rgb[inner] = YELLOW
                    dark &= ~outer
                    light &= ~outer
        else:
            rgb[:] = shade(rgb, 1.12)
    elif tag == "surface":
        dark |= edge_px

    if pixy:
        rgb[:] = PIXY_RED
        rgb[edge_px & (tag == "surface")] = shade(PIXY_RED, 0.7)
    else:
        rgb[trim] = TRIM
    rgb[light] = shade(rgb[light], 1.12 if tag != "pod" else 1.3)
    rgb[dark] = shade(rgb[dark], 0.72)
    rgb[rivet & ~dark] = shade(rgb[rivet & ~dark], 1.18)

    # 機番「01」: ナセルの外側の側面、カナードの下
    if tag == "fin" and abs(nx) > 0.5 and c.plan is not None and c.plan[1] * nx > 0:
        sgn_ = c.plan[1]
        z_aft, z_fore, y_top = -8.95, -7.55, c.plan[0].base[1] + 2.30
        tx = ((z - z_aft) if sgn_ > 0 else (z_fore - z)) * 16
        ty = (y_top - y) * 16
        txi, tyi = np.floor(tx).astype(int), np.floor(ty).astype(int)
        ins = text_mask("011", txi - 1, tyi - 1)
        rgb[ins] = np.array([44, 46, 50])
    return rgb, alpha


sheet = np.zeros((TEX, TEX, 4), np.uint8)
for c in all_cubes():
    for f in FACES:
        x0, y0, w, h = c.uv[f]
        rgb, a = paint_face(c, f, w, h)
        sheet[y0:y0 + h, x0:x0 + w, :3] = np.clip(rgb, 0, 255).astype(np.uint8)
        sheet[y0:y0 + h, x0:x0 + w, 3] = a

img = Image.fromarray(sheet, "RGBA")
img.save(os.path.join(HERE, NAME + ".png"))
buf = io.BytesIO()
img.save(buf, "PNG", optimize=True)
png64 = base64.b64encode(buf.getvalue()).decode()

# ---------------------------------------------------------------------------------------------
# bbmodel


def r5(v):
    return [round(float(a), 5) for a in v]


def element(c):
    faces = {}
    for f in FACES:
        x, y, w, h = c.uv[f]
        faces[f] = {"uv": [x, y, x + w, y + h], "texture": 0}
        if hasattr(c, "tpl") and c.tpl[f][1]:
            faces[f]["rotation"] = c.tpl[f][1]
    return {"name": c.name, "box_uv": False, "rescale": False, "locked": False, "render_order": "default",
            "allow_mirror_modeling": True, "from": r5(c.frm), "to": r5(c.to), "autouv": 0, "color": 0,
            "rotation": r5(c.rot), "origin": r5(c.origin), "faces": faces, "type": "cube", "uuid": c.uuid}


def outline(g):
    kids = []
    for c in g.children:
        kids.append(outline(c) if isinstance(c, Group) else c.uuid)
    return {"name": g.name, "origin": r5(g.origin), "rotation": r5(g.rot), "color": 0, "uuid": g.uuid,
            "export": True, "mirror_uv": False, "isOpen": False, "locked": False, "visibility": True, "autouv": 0,
            "children": kids}


group_by_name = {g.name: g for g in all_groups()}


def keyframe(t, v):
    return {"channel": "rotation", "data_points": [{"x": f"{v[0]:g}", "y": f"{v[1]:g}", "z": f"{v[2]:g}"}],
            "uuid": uid(), "time": t, "color": -1, "interpolation": "linear"}


def animation(name, frames):
    animators = {}
    for bone, keys in frames.items():
        g = group_by_name[bone]
        animators[g.uuid] = {"name": bone, "type": "bone", "keyframes": [keyframe(t, v) for t, v in keys]}
    return {"uuid": uid(), "name": name, "loop": "hold", "override": False, "length": 1.0, "snapping": 20,
            "selected": False, "anim_time_update": "", "blend_weight": "", "start_delay": "", "loop_delay": "",
            "animators": animators}


ZERO = (0.0, 0.0, 0.0)
up_frames, down_frames = {}, {}
for n in LEG_NAMES:
    up_frames[n] = [(0.0, ZERO), (0.7, GEAR_UP[n]), (1.0, GEAR_UP[n])]
    down_frames[n] = [(0.0, GEAR_UP[n]), (0.3, GEAR_UP[n]), (1.0, ZERO)]
for n in DOOR_NAMES:
    up_frames[n] = [(0.0, ZERO), (0.7, ZERO), (1.0, GEAR_UP[n])]
    down_frames[n] = [(0.0, GEAR_UP[n]), (0.3, ZERO), (1.0, ZERO)]

model = {
    "meta": {"format_version": "4.5", "model_format": "animated_entity_model", "box_uv": False},
    "name": "adfx_01",
    "model_identifier": "adfx_01",
    "visible_box": [26, 8, 3],
    "variable_placeholders": "",
    "variable_placeholder_buttons": [],
    "timeline_setups": [],
    "unhandled_root_fields": {},
    "resolution": {"width": TEX, "height": TEX},
    "elements": [element(c) for c in all_cubes()],
    "outliner": [outline(root)],
    "textures": [{"path": "", "name": NAME + ".png", "folder": "", "namespace": "", "id": "0", "group": "",
                  "width": TEX, "height": TEX, "uv_width": TEX, "uv_height": TEX, "particle": False,
                  "use_as_default": False, "layers_enabled": False, "sync_to_project": "", "render_mode": "default",
                  "render_sides": "auto", "pbr_channel": "color", "frame_time": 1, "frame_order_type": "loop",
                  "frame_order": "", "frame_interpolate": False, "visible": True, "internal": True,
                  "saved": False, "uuid": uid(), "source": "data:image/png;base64," + png64}],
    "animations": [animation("gear_down", down_frames), animation("gear_up", up_frames)],
}
with open(os.path.join(HERE, NAME + ".bbmodel"), "w", encoding="utf-8") as fh:
    json.dump(model, fh, ensure_ascii=False, separators=(",", ":"))

# ---------------------------------------------------------------------------------------------
# 当たり判定の箱と定義（下書き。MOD に入れるときは dev/tool/pylons・dev/tool/gear・dev/tool/seats・dev/tool/mfd を通す）

STRUCT = {"deck", "canard", "fin", "surface"}     # 殻（胴体・ナセル・ポッド）は SEG_BOXES、主翼は HIT_PLATES から
boxes = []
names = {}
for c in all_cubes():
    if c.tag not in STRUCT:
        continue
    rots = [c.rot]
    gg = parents[id(c)]
    while gg is not None:
        rots.append(gg.rot)
        gg = gg.parent
    yaw_only = all(abs(r[0]) < 1e-9 and abs(r[2]) < 1e-9 for r in rots)
    total_yaw = sum(r[1] for r in rots)
    size = np.array([c.to[i] - c.frm[i] for i in range(3)]) / U
    if c.tag in ("nacelle", "nozzle"):
        base = "engine_left" if c.origin[0] < 0 else "engine_right"
    elif c.tag in ("wing", "surface"):
        base = "lwing" if c.origin[0] < 0 else "rwing"
    elif c.tag == "fin":
        base = "tail"
    elif c.tag == "canard":
        base = "canard"
    elif c.tag == "pod":
        base = "pod"
    else:
        base = "hull"
    k = names.get(base, 0)
    names[base] = k + 1
    name = base if k == 0 else f"{base}_{k + 1}"
    if not yaw_only:
        cs = np.array(np.meshgrid([c.frm[0], c.to[0]], [c.frm[1], c.to[1]], [c.frm[2], c.to[2]])).reshape(3, -1).T
        p, _ = cube_transform(c, cs, (0, 1, 0))
        a = to_aircraft(p)
        lo, hi = a.min(0), a.max(0)
        entry = {"name": name, "offset": r5((lo + hi) / 2), "size": r5(hi - lo)}
    else:
        centre_bb = [(c.frm[i] + c.to[i]) / 2 for i in range(3)]
        p, _ = cube_transform(c, np.array([centre_bb]), (0, 1, 0))
        centre = to_aircraft(p)[0]
        entry = {"name": name, "offset": r5(centre), "size": r5(size)}
        if abs(total_yaw) > 1e-9:
            entry["rotation"] = [0.0, round(-total_yaw, 3), 0.0]
    entry["offset"] = [round(v, 3) for v in entry["offset"]]
    entry["size"] = [round(v, 3) for v in entry["size"]]
    boxes.append(entry)


for hp in HIT_PLATES:
    k = names.get(hp["name"], 0)
    names[hp["name"]] = k + 1
    boxes.append(dict(hp, name=hp["name"] if k == 0 else f'{hp["name"]}_{k + 1}'))
for base, xc, za, zb, w, yb, yt in SEG_BOXES:
    k = names.get(base, 0)
    names[base] = k + 1
    boxes.append({"name": base if k == 0 else f"{base}_{k + 1}",
                  "offset": [round(xc, 3), round((yb + yt) / 2, 3), round((za + zb) / 2, 3)],
                  "size": [round(2 * w, 3), round(yt - yb, 3), round(abs(za - zb), 3)]})


def wing_bottom(s):
    return WING_Y - WING.thick(s) / 2


def wing_mid(s):
    return (WING.zle(s) + WING.zte(s)) / 2


hardpoints = []
for i, s in enumerate((4.7, 6.0), start=1):
    for sgn, side in ((-1, "left"), (1, "right")):
        hardpoints.append({"name": f"pylon{i}_{side}", "pos": [round(sgn * s, 3), round(wing_bottom(s) - 0.42, 3),
                                                                 round(wing_mid(s), 3)], "kind": "weapon"})
for sgn, side in ((-1, "left"), (1, "right")):
    hardpoints.append({"name": f"wingtip_{side}", "pos": [round(sgn * 8.05, 3), round(wing_bottom(8.05) - 0.28, 3),
                                                            round(wing_mid(8.05), 3)], "wingtip": True,
                       "kind": "weapon"})
for sgn, side in ((-1, "left"), (1, "right")):
    hardpoints.append({"name": f"nacelle_{side}", "pos": [round(sgn * NAC_X, 3), round(1.30 - 0.42, 3), Z(18.5)],
                       "kind": "weapon"})
hardpoints.append({"name": "centre", "pos": [0.0, round(1.85 - 0.42, 3), Z(13.5)], "kind": "weapon"})
hardpoints.append({"name": "sensor", "pos": [0.0, round(1.88 - 0.2, 3), Z(9.5)], "kind": "special"})
hardpoints.append({"name": "gun", "pos": [0.9, 2.9, Z(8.5)], "fixed": "ashvehicles:m61",
                   "ammunition": ["ashvehicles:autocannon_apfsds", "ashvehicles:autocannon_he",
                                  "ashvehicles:autocannon_heat"]})

# 速度: マッハ 2.0（2450 km/h）を艦隊の曲線へ（60.24 × 実値^0.35）
REAL_KMH = 2450.0
v_kmh = min(REAL_KMH, 60.24 * REAL_KMH ** 0.35)
v = v_kmh / 72.0
MAX_THRUST = 0.0280
AB = 1.5
STALL = 1.55
STALL_ANGLE = 20
LIFT_SLOPE = 5.2
lift = 0.02453 / (STALL ** 2 * LIFT_SLOPE * math.radians(STALL_ANGLE))
drag = MAX_THRUST * AB / v ** 2
SEAT = SEAT_POINT

definition = {
    "hitbox": {"width": 7, "height": 4, "tracking_range": 12, "boxes": boxes},
    "model": {
        "scale": 1.0,
        "bones": {
            "elevator_left": "LeftCanard", "elevator_right": "RightCanard",
            "aileron_left": "LeftAileron", "aileron_right": "RightAileron",
            "flap_left": "LeftFlap", "flap_right": "RightFlap",
            "rudder_left": "LeftRudder", "rudder_right": "RightRudder",
            "nose_gear": "FGear", "left_gear": "LGear", "right_gear": "RGear",
            "nose_gear_door": "FGearDoorL", "left_gear_door": "LGearDoor", "right_gear_door": "RGearDoor",
            "nose_wheel": "FWheel", "left_wheel": "LWheel", "right_wheel": "RWheel",
            "stick": "stick", "throttle": "throttle",
        },
    },
    "engine": {"max_thrust": MAX_THRUST, "throttle_rate": 0.012, "spool_rate": 0.085, "sea_level_density": 1,
               "afterburner": {"thrust": AB, "light_rate": 0.24, "heat": 5,
                               "nozzles": [[-NAC_X, NOZ_Y, Z(LENGTH)], [NAC_X, NOZ_Y, Z(LENGTH)]]}},
    "wing": {"max_speed": round(v, 2), "stall_speed": STALL, "lift": round(lift, 5), "lift_slope": LIFT_SLOPE,
             "stall_angle": STALL_ANGLE, "drag": round(drag, 7), "induced_drag": 0.00035, "lateral_drag": 0.15,
             "ground_effect": 0.3, "span": 16.4},
    "handling": {"pitch_rate": 1.3, "roll_rate": 3.2, "yaw_rate": 1.3, "control_lag": 0.15, "weathervane": 2.6,
                 "alpha_limit": 1, "aero_damping": 0.05},
    "airframe": {"nation": "de", "cost": 360, "mass": 19600, "payload": 8000, "health": 340, "crash_speed": 2.5,
                 "explosion_power": 3.5, "seats": [SEAT], "max_g": 9, "ejection": {"speed": 1.5, "canopy": 22}},
    "landing_gear": {"cycle_ticks": 40, "drag_penalty": 0.6, "rolling_friction": 0.999, "brake_friction": 0.986,
                     "lateral_friction": 0.5, "steer_rate": 1, "steer_fade": 1.3},
    "flaps": {"cycle_ticks": 20, "drag_penalty": 0.5, "lift_bonus": 0.45},
    "camera": {"pos": [0.0, 5.0, -18.0], "cockpit": [round(float(v), 3) for v in EYE]},
    "sound": {"volume": 1, "idle_volume": 0.35, "pitch_min": 0.7, "pitch_max": 1.25, "range": 1024},
    "radar": {"range": 4000, "arc": 70, "sweep_ticks": 10, "warning_range": 4500},
    "signature": {"radar": 0.8, "store": 0.3},
    "countermeasures": {"flares": 96, "chaff": 96, "salvo": 2, "spread": 100},
    "hardpoints": hardpoints,
}
with open(os.path.join(HERE, "adfx_01.json"), "w", encoding="utf-8") as fh:
    json.dump(definition, fh, ensure_ascii=False, indent=2)
print(f"top speed {v_kmh:.0f} km/h ({v:.2f} b/t), drag {drag:.7f}, lift {lift:.5f}, boxes {len(boxes)}")

# ---------------------------------------------------------------------------------------------
# 確認用レンダー（bb 座標は右手系なので right = forward × up）


def render(name, forward, up, pose=None, px_per_m=48, margin=1.0):
    f = np.array(forward, float)
    f /= np.linalg.norm(f)
    u = np.array(up, float)
    u -= f * (u @ f)
    u /= np.linalg.norm(u)
    r = np.cross(f, u)
    light = np.array([-0.4, 0.8, -0.45])
    light /= np.linalg.norm(light)
    pts_all, col_all = [], []
    for c in all_cubes():
        for fc in FACES:
            x0, y0, w, h = c.uv[fc]
            tex = sheet[y0:y0 + h, x0:x0 + w]
            d = face_density(c, fc)
            sx, sy, sz = (c.to[i] - c.frm[i] for i in range(3))
            k = max(2, int(math.ceil(px_per_m / U / d * 1.3)))
            ns, nt = w * k, h * k
            S, Tt = np.meshgrid((np.arange(ns) + 0.5) / ns, (np.arange(nt) + 0.5) / nt)
            P = face_points(c, fc, S, Tt).reshape(-1, 3)
            p, n = cube_transform(c, P, NORMALS[fc], pose=pose)
            texel = tex[np.minimum((Tt * h).astype(int), h - 1), np.minimum((S * w).astype(int), w - 1)].reshape(-1, 4)
            keep = texel[:, 3] > 0
            lam = 0.62 + 0.38 * abs(float(n @ light))
            pts_all.append(p[keep])
            col_all.append(texel[keep, :3] * lam)
    P = np.concatenate(pts_all) / U
    C = np.concatenate(col_all)
    sx, sy, depth = P @ r, P @ u, P @ f
    lo_x, hi_x, lo_y, hi_y = sx.min() - margin, sx.max() + margin, sy.min() - margin, sy.max() + margin
    W = int((hi_x - lo_x) * px_per_m)
    H = int((hi_y - lo_y) * px_per_m)
    ix = ((sx - lo_x) * px_per_m).astype(int)
    iy = ((hi_y - sy) * px_per_m).astype(int)
    order = np.argsort(-depth)
    idx = iy[order] * W + ix[order]
    img = np.full((H * W, 3), 236, np.uint8)
    img[idx] = np.clip(C[order], 0, 255).astype(np.uint8)
    out = img.reshape(H, W, 3)
    Image.fromarray(out).save(os.path.join(HERE, f"preview_{name}{'_pixy' if PIXY else ''}.png"))


GEAR_UP_POSE = {n: GEAR_UP[n] for n in GEAR_UP}
if os.environ.get("MORGAN_PREVIEW", "1") == "1":
    render("top", (0, -1, 0), (0, 0, -1), px_per_m=40)
    render("side", (1, 0, 0), (0, 1, 0), px_per_m=40)
    render("front", (0, 0, 1), (0, 1, 0), px_per_m=60)
    render("three_quarter", (0.62, -0.42, 0.66), (0, 1, 0), px_per_m=40)
    render("gear_up_side", (1, 0, 0), (0, 1, 0), pose=GEAR_UP_POSE, px_per_m=40)
    render("gear_up_front", (0, 0, 1), (0, 1, 0), pose=GEAR_UP_POSE, px_per_m=60)
