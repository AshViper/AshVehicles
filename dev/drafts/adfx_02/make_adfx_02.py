"""ADFX-02 Morgan（Pixy 機）の模型（キューブだけで組む）。MOD にはまだ入れない。

dev/drafts/adfx_01/make_adfx_01.py の写しに、同梱の固定翼 38 機を測った「作りの手本」
（G:/AI/3dmodel/samples/style_profile.json）を当てたもの。違いは STYLE の節と mosaic を見ること。

    python dev/drafts/adfx_02/make_adfx_02.py

を回すと、この横に次を書く:

- adfx_02.bbmodel  模型・テクスチャ（埋め込み）・脚の出し入れのアニメーション。Blockbench でそのまま開ける
- adfx_02.json     機体定義の下書き（data/ashvehicles/ashvehicles/aircraft/ に置けば読める形）
- adfx_02.png      テクスチャ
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
PIXY = True          # ADFX-02 は Pixy 機（右翼が赤い）
NAME = "adfx_02"
U = 16.0
NS = uuid.UUID("5b1f4e0a-47b0-4e2d-9a47-0000adf00002")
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
            ft = {"down": inner_tag} if inner_tag and open_top and open_top[1] - 1e-6 <= zm <= open_top[0] + 1e-6 else {}
            # 絞る面も縁が隣と合うように、台形を縁に載せた長方形で覆う（_cover_facet。2026-11-22）
            _cover_facet(group, tag, [a0, a1, b1, b0], axis, t, ft, f"{tag}_{name}")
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
# 機体（ADFX-02 Morgan）。s は機首からの距離（m）、Z(s) が機体座標の z（機首が +）。形の表は下の「形」の節

LENGTH = 23.9
Z0 = 12.0


def Z(s):
    return Z0 - s


# ---- 同梱機の作りの手本（固定翼 38 機の中央値、全長に対する比）
STYLE = {"skin_t": 0.0062, "seg_len": 0.0742, "facet_w": 0.0159, "wing_t": 0.0086, "strip_w": 0.07}
SKIN_T = round(STYLE["skin_t"] * LENGTH, 3)        # 外板の厚み 0.148 m
SEG_LEN = STYLE["seg_len"] * LENGTH                # 外板の帯の長さの中央値 1.77 m（形の表の行の間隔の目安。0.4〜3 m で置いてある）
WING_T = round(STYLE["wing_t"] * LENGTH, 3)        # 主翼の板の厚み 0.206 m（他の翼面は 0.75 倍）
STRIP_W = 1.05                                     # 流れ方向の帯の幅（手本は全長の 7% = 1.67 m。舵面の区間を 2 本に割る幅にした）

root = Group("AllBody")
body = root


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


def loft(group, tag, rows, z_from, z_to, xc=0.0, n=12, t=None, keep=None, open_top=None, open_half=45,
         inner_tag=None, hit=None, extra=(), fan=False, smooth=True):
    """rows: (z, 半幅, 下, 胴の最も広い高さ, 上, 上の指数, 下の指数)。z_from（前）から z_to（後）まで、
    行の z（と extra）で区切り、面ごとに傾けた板 1 枚。keep(φ) が偽の面（φ は面の向き、90 が真上）は張らない。
    smooth（既定）は _loft_runs: 面の列ごとに平らに続く区間を 1 枚の面にまとめ、その台形を縁に載せた長方形で覆う。
    smooth=False は区間ごとに平均幅の板 1 枚（fan で細い板の重ね）。キャノピーのガラスと枠はこちら。"""
    if t is None:
        t = SKIN_T
    zs = sorted({z_from, z_to} | {r[0] for r in rows if z_to < r[0] < z_from} |
                {z for z in extra if z_to < z < z_from}, reverse=True)
    if smooth and t > 0:
        _loft_runs(group, tag, rows, zs, xc, n, t, keep, open_top, open_half, inner_tag, hit)
        return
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
            wa_, wb_ = float(np.linalg.norm(a1 - a0)), float(np.linalg.norm(b1 - b0))
            if fan and max(wa_, wb_) > 1.3 * min(wa_, wb_) and max(wa_, wb_) - min(wa_, wb_) > 0.05:
                # 強く絞る面は、同梱の Su-57・Su-30SM の機首と同じく、同じ面の上に長さの違う細い板を重ねる: 細い端から
                # j/k の位置で測った幅の板を、そこから太い端まで。どの板も台形の中に収まり、太い端で角まで届く
                (n0, n1), (w0, w1) = ((a0, a1), (b0, b1)) if wa_ < wb_ else ((b0, b1), (a0, a1))
                k = int(min(5, max(2, math.ceil((max(wa_, wb_) - min(wa_, wb_)) / 0.07))))
                for j in range(k):
                    fj = j / k if (j or min(wa_, wb_) > 0.03) else 0.5 / k
                    p0, p1 = n0 + (w0 - n0) * fj, n1 + (w1 - n1) * fj
                    start = (n0 + n1) / 2 + ((w0 + w1) / 2 - (n0 + n1) / 2) * (j / k)
                    lj = (w0 + w1) / 2 - start
                    wj = float(np.linalg.norm(p1 - p0))
                    if wj < 0.012:
                        continue
                    obox(group, tag, start + lj / 2 - nrm * t / 2, p1 - p0, nrm, (wj, t, float(np.linalg.norm(lj)) + t / 2),
                         face_tags=ft, name=f"{tag}_{i}")
                continue
            obox(group, tag, mid - nrm * t / 2, u, nrm, (width, t, length + t), face_tags=ft, name=f"{tag}_{i}")
        if hit is not None:
            SEG_BOXES.append((hit, xc, za, zb, max(A[0], B[0]), min(A[1], B[1]), max(A[3], B[3])))


SMOOTH_TOL = 0.03    # 面をまとめるときに許す形のずれ（m）。1 テクセル（0.0625 m）の半分


def _loft_runs(group, tag, rows, zs, xc, n, t, keep, open_top, open_half, inner_tag, hit):
    """loft の滑らかな張り方（2026-11-22、ユーザー指摘「cube の作り方が滑らかになっていない」）。
    区間ごとに平均幅の長方形を 1 枚置くと、絞る面では太い端に切り欠き・細い端にはみ出しが出て、隣の面の縁と
    合わない。加えて区間ごとに面の向きが少しずつ変わり、継ぎ目ごとに段と陰の市松が出ていた。ここでは:
    1. 面の列ごとに、間の行の頂点が両端を結ぶ線から SMOOTH_TOL 以内で、4 隅がほぼ 1 平面にある限り区間をつなぐ
       （同梱の Su-57 のように長く平らな面になる。形のずれは SMOOTH_TOL 以内）
    2. つないだ面（台形）は、その平面の中で台形の辺に 1 辺を載せた長方形 1〜3 枚で覆う（cover_rects）。
       板はどれも台形の中に収まり、面の長い縁が台形の縁そのものになるので、隣の面と縁が一直線に合う
    外面は面の上、厚み t は内側へ。重なる板は 8 mm ずつ内へずらしてちらつかせない。"""
    if len(zs) < 2:
        return
    R = [row_at(rows, z) for z in zs]
    V = [se_points(xc, *r, n=n) for r in R]
    opened = []
    for za, zb in zip(zs[:-1], zs[1:]):
        zm = (za + zb) / 2
        opened.append(open_top is not None and open_top[1] - 1e-6 <= zm <= open_top[0] + 1e-6)
    nseg = len(zs) - 1

    def vtx(k, i):
        return np.array([V[k][i][0], V[k][i][1], zs[k]])

    def planar_err(P):
        C = sum(P) / 4
        _, _, vt = np.linalg.svd(np.array([p - C for p in P]))
        return max(abs(float((p - C) @ vt[2])) for p in P)

    def straight(i, p, q):
        # 間の行の頂点（両方の縁）が p〜q の直線から外れる量
        e = 0.0
        for k in range(p + 1, q):
            f = (zs[k] - zs[p]) / (zs[q] - zs[p])
            for ii in (i, (i + 1) % n):
                e = max(e, float(np.linalg.norm(vtx(k, ii) - (vtx(p, ii) + (vtx(q, ii) - vtx(p, ii)) * f))))
        return e

    for i in range(n):
        phi = (90 + 360 * i / n) % 360
        if keep is not None and not keep(phi):
            continue
        cut = abs(((phi - 90 + 180) % 360) - 180) < open_half
        j = (i + 1) % n
        p = 0
        while p < nseg:
            if opened[p] and cut:
                p += 1
                continue
            q = p + 1
            while (q < nseg and opened[q] == opened[p] and not (opened[q] and cut)
                   and straight(i, p, q + 1) <= SMOOTH_TOL
                   and planar_err([vtx(p, i), vtx(p, j), vtx(q + 1, j), vtx(q + 1, i)]) <= SMOOTH_TOL):
                q += 1
            P = [vtx(p, i), vtx(p, j), vtx(q, j), vtx(q, i)]
            ft = {"down": inner_tag} if (inner_tag and opened[p]) else {}
            _cover_facet(group, tag, P, np.array([xc, (R[p][2] + R[q][2]) / 2, (zs[p] + zs[q]) / 2]), t, ft,
                         f"{tag}_{i}")
            p = q
    if hit is not None:
        for k in range(nseg):
            A, B = R[k], R[k + 1]
            SEG_BOXES.append((hit, xc, zs[k], zs[k + 1], max(A[0], B[0]), min(A[1], B[1]), max(A[3], B[3])))


def _cover_facet(group, tag, P, axis, t, face_tags, name):
    """殻の 1 面（4 隅、ほぼ平面の台形）を板で覆う。外は axis から離れる側。"""
    C = sum(P) / 4
    wa, wb = float(np.linalg.norm(P[1] - P[0])), float(np.linalg.norm(P[2] - P[3]))
    L = float(np.linalg.norm((P[3] + P[2]) / 2 - (P[0] + P[1]) / 2))
    if max(wa, wb) < 0.012 or L < 0.012:
        return
    _, _, vt = np.linalg.svd(np.array([p - C for p in P]))
    nrm = vt[2]
    if nrm @ (C - axis) < 0:
        nrm = -nrm
    if abs(wa - wb) <= max(0.03, 0.08 * max(wa, wb)):
        # 幅がほぼ同じ面は平均幅の板 1 枚（長さは両端の行まで。縁の差は 1.5 cm 以内）
        u = (P[1] - P[0]) + (P[2] - P[3])
        u -= nrm * (u @ nrm)
        obox(group, tag, C - nrm * t / 2, u, nrm, ((wa + wb) / 2, t, L), face_tags=face_tags, name=name)
        return
    e1 = P[3] - P[0] + P[2] - P[1]                 # 機軸に沿う向き
    e1 -= nrm * (e1 @ nrm)
    e1 /= np.linalg.norm(e1)
    e2 = np.cross(nrm, e1)
    poly = [((p - C) @ e1, (p - C) @ e2) for p in P]
    k_ = 3 if abs(wa - wb) > 0.25 else 2
    for k, (c2, u2, Lr, d) in enumerate(cover_rects(poly, kmax=k_, res=min(0.03, max(0.008, min(wa, wb, L) / 6)))):
        u3 = u2[0] * e1 + u2[1] * e2
        ctr = C + c2[0] * e1 + c2[1] * e2 - nrm * (t / 2 + 0.008 * k)
        obox(group, tag, ctr, u3, nrm, (Lr, t, d), face_tags=face_tags, name=name)


def lcap(group, tag, z, xc, rows_or_row, face, face_tag=None, depth=0.05):
    """殻の端の蓋（重ねた 3 枚。塗りは位置で決まるので重なっても同じ色）。"""
    row = rows_or_row if not isinstance(rows_or_row[0], (list, tuple)) else row_at(rows_or_row, z)
    hw, yb, ym, yt = row[0], row[1], row[2], row[3]
    z0, z1 = (z - depth, z) if face == "north" else (z, z + depth)
    # 3 枚の隅は断面（指数 2 の楕円）の中に収める。外へ出ると殻の端の外に蓋の角が見える（2026-11-22）
    for fx, fy in ((0.95, 0.31), (0.31, 0.95), (0.75, 0.66)):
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


def hit_trapezoid(pf, s0, s1, sgn, te_cut=0.0, tip_te=None):
    """主翼の一区間の当たり判定（台形を覆う長方形）。"""
    te1 = (tip_te, pf.zte(tip_te) + te_cut) if tip_te is not None else (s1, pf.zte(s1) + te_cut)
    poly = [(s0, pf.zle(s0)), (s1, pf.zle(s1)), te1, (s0, pf.zte(s0) + te_cut)]
    for (c, u, L, d) in cover_rects(poly, kmax=3):
        if u[0] < 0 or (abs(u[0]) < 1e-9 and u[1] < 0):
            u = -u
        ang = math.degrees(math.atan2(u[1], u[0]))
        HIT_PLATES.append(dict(offset=[round(sgn * c[0], 3), round(pf.base[1], 3), round(c[1], 3)],
                               size=[round(L, 3), round(pf.thick((s0 + s1) / 2), 3), round(d, 3)],
                               rotation=[0.0, round(-sgn * ang, 3), 0.0], name=("lwing" if sgn < 0 else "rwing")))


def mosaic(group, tag, pf, sgn, s0, s1, te=None, must=(), strip_w=None, root_w=None):
    """同梱機の翼面の組み方（F-22・MiG-29・F-16 の上面図を色分けして確かめたもの）:
    1. 流れ方向（回さない）の帯をスパン方向に並べる。帯の前は区間で一番後ろの前縁、後ろは一番前の後縁（帯は必ず外形の中）
    2. 前縁に沿って回した板: 向きのそろう区間ごとに 1 枚。帯の前と前縁の間の三角形を埋める
    3. 後縁に沿って回した板: 同じく帯の後ろと後縁（舵面の所は蝶番の線）の間
    te(s) は後縁の z（舵面ぶん削った線。段があってよい）、must は帯の境に必ず入れる s（舵面の端）。
    板は自分の縁の線から内へ伸びるので、線の端では隣の帯の中へはみ出す。付け根の帯だけは root_w で細くして、
    付け根の外へ出る分を小さくできる（胴体に隠れない垂直尾翼の付け根）。"""
    sw = strip_w or STRIP_W
    wle = lambda u: Z0 - pf.zle(u)                                   # noqa: E731  機首からの距離
    wte = (lambda u: Z0 - te(u)) if te else (lambda u: Z0 - pf.zte(u))   # noqa: E731
    if pf.axis == "x":
        P = lambda u, w: np.array([sgn * u, pf.base[1], Z(w)])       # noqa: E731
        up, span = (0.0, 1.0, 0.0), (float(sgn), 0.0, 0.0)
    else:
        P = lambda u, w: np.array([pf.base[0], pf.base[1] + u, Z(w)])  # noqa: E731
        up, span = (1.0, 0.0, 0.0), (0.0, 1.0, 0.0)
    fixed = sorted({s0, s1} | {m for m in must if s0 + 1e-6 < m < s1 - 1e-6})
    if root_w:
        fixed = sorted(set(fixed) | {s0 + root_w})
    bnd = []
    for a, b in zip(fixed[:-1], fixed[1:]):
        k = max(1, int(round((b - a) / sw)))
        bnd += list(np.linspace(a, b, k + 1)[:-1])
    bnd.append(s1)
    eps = lambda a, b: min(1e-3, (b - a) * 0.01)                     # noqa: E731
    smp = lambda a, b, f: [f(u) for u in np.linspace(a + eps(a, b), b - eps(a, b), 9)]     # noqa: E731
    fronts, backs = [], []
    for a, b in zip(bnd[:-1], bnd[1:]):
        fr, bk = max(smp(a, b, wle)), min(smp(a, b, wte))
        fronts.append(fr)
        backs.append(bk)
        if bk - fr < 0.03:
            continue
        um, wm = (a + b) / 2, (fr + bk) / 2
        obox(group, tag, P(um, wm), span, up, (b - a, pf.thick(um), bk - fr), plan=(pf, sgn), name=f"{tag}_strip")

    def edge_plates(edge, fill, sign, dt):
        ang = [math.atan2(edge(b - eps(a, b)) - edge(a + eps(a, b)), b - a) for a, b in zip(bnd[:-1], bnd[1:])]
        i = 0
        while i < len(ang):
            j = i
            while (j + 1 < len(ang) and abs(ang[j + 1] - ang[i]) < math.radians(6)
                   and abs(edge(bnd[j + 1] + 1e-4) - edge(bnd[j + 1] - 1e-4)) < 0.02
                   and not (root_w and j == 0)):
                j += 1
            a, b = bnd[i], bnd[j + 1]
            A = np.array([a, edge(a + eps(a, bnd[i + 1]))])
            B = np.array([b, edge(b - eps(bnd[j], b))])
            d = B - A
            Ld = float(np.linalg.norm(d))
            d /= Ld
            nv = np.array([-d[1], d[0]])
            if nv[1] * sign < 0:
                nv = -nv
            depth = 0.0
            for k in range(i, j + 1):
                for u in np.linspace(bnd[k] + eps(bnd[k], bnd[k + 1]), bnd[k + 1] - eps(bnd[k], bnd[k + 1]), 7):
                    depth = max(depth, float((np.array([u, fill[k]]) - A) @ nv))
            if depth > 0.03:
                depth += 0.04                                        # 帯に少し重ねる
                c2 = (A + B) / 2 + nv * depth / 2
                ex = P(B[0], B[1]) - P(A[0], A[1])
                obox(group, tag, P(c2[0], c2[1]), ex, up, (Ld, pf.thick(float(c2[0])) + dt, depth), plan=(pf, sgn),
                     name=f"{tag}_edge")
            i = j + 1

    edge_plates(wle, fronts, +1, 0.02)       # 前縁の板（帯より少し厚くしてちらつかせない）
    edge_plates(wte, backs, -1, 0.01)        # 後縁の板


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
# 形（2026-11-20 に 0 から読み直した）
#
# 出典: pixiv の ANCIENT 氏の三面図「ADFX-01/02 モルガン」（上面・側面・正面と TLS の三面）に 1 m の格子を重ねて
# 座標を読んだ（全長 23.9 m を 669 画素に当てた。翼幅は図で 15.9 m）。立体の付き方と色は Ace Combat Wiki の
# 「ADFX-02 Morgan -Pixy-」の画像（斜め前上から）で確かめた。
#
# 図どうしの食い違いと、どちらを採ったか:
# - 側面図は正面図より胴体が 0.4 m 高い（ナセルが深い）。全高が公表の 4.6 m に合う正面図の高さを採り、側面図の高さは
#   ナセルの下端以外を 0.4 m 下げて使った
# - ナセルの中心は上面図で 2.25 m、正面図で 2.05 m。間の 2.15 m
#
# 高さは「ナセルの下端から」で書き、Y() で地面からに直す（脚を出すとナセルの下端は地面から YB）。

YB = 1.10                  # 脚を出したときのナセルの下端（全高 5.7 − 4.6）


def Y(h):
    return YB + h


NAC_X = 2.15               # ナセル（とノズル）の中心
EYE = np.array([0.0, Y(2.47), Z(5.1)])        # 操縦者の目。キャノピーの頂（s 5.0、高さ 2.75）の 0.26 下
CDY, CDZ = 0.97 + (float(EYE[1]) - 4.59), 0.70


def frow(s, hw, yb, ym, yt, pt, pb):
    """行: 機首から s、半幅、下、最も広い高さ、上、上の指数、下の指数。"""
    return (Z(s), hw, Y(yb), Y(ym), Y(yt), pt, pb)


# ---- 胴体。機首は半径 0.5 の円（正面図）、下面は高さ 0.6 で平ら、s 6.5 から後ろはチャインの内側で半幅 1.0〜1.15。
# 双ナセルの間を s 20.2 まで延びて切れる（上面図）
# 機首は Wiki の画像のとおり尖った先端から、脇に稜線（チャイン）の通る菱形寄りの断面（指数 1.6）。稜線は最も広い高さ
# （ym）を通り、機首の 1.05 から s 6.4 のチャインの板の高さ 1.42 へ上がってつながる
# 作りは同梱の Su-57 の機首に倣う: 面は大きく平らに、頂点が真横に来る多角形で脇の稜線を出し、絞る面は長さの違う
# 細い板を重ねる（loft の fan）。区間を 2 つにすると s 1.2 で肩に見えたので、三面図の丸みに沿って 4 つ
FUSE = [frow(0.0, 0.04, 1.01, 1.05, 1.09, 1.6, 1.6), frow(0.5, 0.21, 0.86, 1.07, 1.31, 1.6, 1.6),
        frow(1.2, 0.41, 0.69, 1.12, 1.58, 1.6, 1.6), frow(2.1, 0.50, 0.61, 1.19, 1.77, 1.7, 1.7),
        frow(3.3, 0.55, 0.58, 1.28, 1.92, 1.8, 1.8), frow(5.0, 0.56, 0.58, 1.36, 2.02, 2.6, 2.2),
        frow(6.7, 0.60, 0.58, 1.42, 2.05, 2.8, 2.4), frow(8.0, 0.95, 0.58, 1.42, 2.05, 2.6, 3.0),
        frow(10.0, 1.05, 0.58, 1.42, 2.05, 2.4, 3.2), frow(12.0, 1.15, 0.60, 1.40, 2.05, 2.4, 3.2),
        frow(14.0, 1.12, 0.62, 1.30, 2.00, 2.4, 3.2), frow(17.0, 1.00, 0.70, 1.30, 1.95, 2.2, 3.0),
        frow(19.4, 0.90, 0.90, 1.32, 1.80, 2.2, 2.6), frow(20.2, 0.85, 1.00, 1.35, 1.70, 2.0, 2.2)]
COCKPIT = (float(EYE[2]) + 1.6, float(EYE[2]) - 0.9)     # 殻の上を抜く範囲（目の前 1.6・後ろ 0.9）
TUB_FLOOR = float(EYE[1]) - 1.12
TAIL_END = Z(20.2)

# 前胴（s 6.7 まで）は 10 角: 頂点が真横に来るので脇の稜線が出て、上の 3 面を抜くと操縦席の口になる。先端は外板を薄くする
FORE_END = Z(6.7)
loft(body, "body", FUSE, Z(0.0), Z(1.2), n=10, t=0.08, hit="hull", fan=True)
lcap(body, "body", Z(0.0), 0.0, FUSE, "north")
loft(body, "body", FUSE, Z(1.2), Z(3.3), n=10, t=0.12, hit="hull", fan=True)
loft(body, "body", FUSE, Z(3.3), FORE_END, n=10, open_top=COCKPIT, inner_tag="tub", hit="hull", extra=COCKPIT)
loft(body, "body", FUSE, FORE_END, Z(18.5), hit="hull")
loft(body, "tailcone", FUSE, Z(18.5), TAIL_END, hit="hull", fan=True)
lcap(body, "tailcone", TAIL_END, 0.0, FUSE, "south")
_w = row_at(FUSE, COCKPIT[0])[0] - 0.12
box(body, "tub", -_w, _w, TUB_FLOOR - 0.04, TUB_FLOOR, COCKPIT[1], COCKPIT[0])
box(body, "tub", -_w, _w, TUB_FLOOR, row_at(FUSE, COCKPIT[1])[3] - 0.02, COCKPIT[1] - 0.03, COCKPIT[1] + 0.03)

# 背（キャノピーの後ろから下がりながら s 14.5 で胴体に溶ける。側面図の上の線）
UPPER = lambda phi: phi <= 180.0 + 1e-6 or phi >= 360.0 - 1e-6     # noqa: E731  上半分の面だけ
SPINE = [frow(6.8, 0.34, 1.90, 1.95, 2.56, 2.2, 3.0), frow(7.5, 0.45, 1.90, 1.95, 2.58, 2.2, 3.0),
         frow(9.0, 0.48, 1.90, 1.95, 2.55, 2.2, 3.0), frow(10.5, 0.50, 1.90, 1.95, 2.45, 2.2, 3.0),
         frow(12.0, 0.50, 1.90, 1.95, 2.30, 2.4, 3.0), frow(14.5, 0.45, 1.85, 1.90, 2.02, 2.4, 3.0)]
loft(body, "spine", SPINE, Z(6.8), Z(14.5), keep=UPPER)

# ---- エンジンナセル。下半分は角張った箱（正面図の台形、下端が高さ 0）、上は主翼の面より上へ丸く盛り上がる（正面図の
# 半円、頂 2.3〜2.45）。前端は s 15.4、ノズルの付け根は s 22.2
NACELLE = [frow(15.4, 0.96, 0.03, 1.15, 1.62, 2.2, 3.2), frow(16.4, 1.00, 0.00, 1.25, 2.22, 2.0, 3.2),
           frow(18.2, 1.00, 0.00, 1.30, 2.50, 2.0, 3.2), frow(20.0, 1.00, 0.12, 1.32, 2.42, 2.0, 3.0),
           frow(21.2, 0.96, 0.25, 1.25, 2.20, 2.0, 2.6), frow(22.2, 0.88, 0.35, 1.20, 2.05, 2.0, 2.0)]
NAC_FRONT = 15.4
NOZ_Y = Y(1.20)
NOZ_RING = Z(23.1)
NAC_DARK = Z(20.6)   # これより後ろのナセルは焼けた濃い灰
for sgn in (-1, 1):
    hitname = "engine_left" if sgn < 0 else "engine_right"
    loft(body, "nacelle", NACELLE, Z(NAC_FRONT), Z(22.2), xc=sgn * NAC_X, hit=hitname)
    lcap(body, "nacelle", Z(NAC_FRONT), sgn * NAC_X, NACELLE, "north")

# 胴体とナセルの間を埋める芯
box(body, "body", -1.60, 1.60, Y(0.95), Y(1.40), Z(19.8), Z(13.6))

# ---- チャイン（s 6.4 から広がる前胴の縁）と肩（チャインの端から主翼の付け根へ斜めに広がり、ナセルの上を覆う）
CHINE_Y = Y(1.45)
CH1 = Planform("x", (0, CHINE_Y, 0), le=((0.55, Z(6.4)), (1.30, Z(9.0))), te=((0.0, Z(12.6)), (1.30, Z(12.6))),
               root=0.0, tip=1.30, t_root=0.26, t_tip=0.22)
CH2 = Planform("x", (0, CHINE_Y, 0), le=((1.30, Z(9.0)), (1.65, Z(12.4))), te=((1.30, Z(12.6)), (1.65, Z(12.6))),
               root=1.30, tip=1.65, t_root=0.22, t_tip=0.20)
DECK_Y = Y(1.42)
DECK = Planform("x", (0, DECK_Y, 0), le=((1.65, Z(12.4)), (3.50, Z(15.4))), te=((1.15, Z(22.2)), (3.50, Z(22.2))),
                root=1.15, tip=3.50, t_root=0.26, t_tip=0.22)
for sgn in (-1, 1):
    plate(body, "deck", CH1, 0.30, 1.30, sgn)
    plate(body, "deck", CH2, 1.30, 1.65, sgn, kmax=2)
    plate(body, "deck", DECK, 1.15, 3.50, sgn)

# ---- 主翼。細長い前進翼: 前縁は付け根 (3.5, s 15.4) から翼端 (7.6, s 13.55) へ 24 度、後縁は (3.25, s 19.2) から
# (7.97, s 14.3) へ 46 度前進する。翼端は斜めに切れる。高さは正面図の 1.42 でほぼ水平
WING_Y = Y(1.42)
WING_TIP = 7.60
WING = Planform("x", (0, WING_Y, 0), le=((3.5, Z(15.4)), (WING_TIP, Z(13.55))), te=((3.25, Z(19.2)), (7.97, Z(14.3))),
                root=3.3, tip=WING_TIP, t_root=WING_T, t_tip=round(WING_T * 0.8, 3), stations=(4.6, 5.9, 6.9),
                hinges=((3.3, 5.4, 0.85), (5.4, 7.5, 0.62)))
FLAP = (3.3, 5.4, 0.85)     # 内端は肩の板の中まで入れる（斜めの蝶番の端の三角を隠す）
AIL = (5.4, 7.5, 0.62)


def wing_te(s):
    cut = FLAP[2] if FLAP[0] <= s <= FLAP[1] else AIL[2] if AIL[0] < s <= AIL[1] else 0.0
    return WING.zte(s) + cut


for sgn, side in ((-1, "L"), (1, "R")):
    wg = Group(side + "Wing", (sgn * 3.5, WING_Y, Z(17.0)), parent=root)
    mosaic(wg, "wing", WING, sgn, 3.3, WING_TIP, te=wing_te, must=(FLAP[1], AIL[1]))
    # 翼端: 斜めの縁 (7.6, s 13.55)〜(7.97, s 14.3) に載せた板 1 枚（内へ 0.42 m）
    _e = np.array([7.97 - WING_TIP, Z(14.3) - Z(13.55)])
    _l = float(np.linalg.norm(_e))
    _n = np.array([-0.897, -0.443])
    _c = np.array([(WING_TIP + 7.97) / 2, (Z(13.55) + Z(14.3)) / 2]) + _n * 0.21
    _plate_cap(wg, "wing", WING, sgn, _c[0], _c[1], _l, 0.42, WING.thick(WING_TIP) - 0.012, math.atan2(_e[1], _e[0]))
    hit_trapezoid(WING, FLAP[0], FLAP[1], sgn, te_cut=FLAP[2])
    hit_trapezoid(WING, AIL[0], AIL[1], sgn, te_cut=AIL[2])

# ---- カナード（全遊動。水平尾翼が無いので昇降舵の役）。小さい: 半幅 2.88、前縁 45 度、後縁は 2.15 で折れる。上反角 15 度
CANARD_Y = Y(1.50)
CANARD_DIHEDRAL = 15.0
CANARD = Planform("x", (0, CANARD_Y, 0), le=((1.45, Z(9.2)), (2.88, Z(10.6))), te=((1.45, Z(10.9)), (2.88, Z(11.0))),
                  root=1.2, tip=2.88, t_root=round(WING_T * 0.75, 3), t_tip=round(WING_T * 0.6, 3), stations=(2.1,))


def canard_te(s):
    return Z(10.9 + (s - 1.65) * 0.70) if s <= 2.15 else Z(11.25 - (s - 2.15) * 0.342)


for sgn, name in ((-1, "FLFlap"), (1, "FRFlap")):
    g = Group(name, (sgn * 1.3, CANARD_Y, Z(10.2)), (0, 0, sgn * CANARD_DIHEDRAL), parent=root)
    mosaic(g, "canard", CANARD, sgn, 1.2, 2.88, te=canard_te, must=(2.15,), strip_w=0.6)

# ---- 舵面（補助翼 LFlap / RFlap、フラップ LFlap2 / RFlap2: F-22 の命名）
FLAP_T = round(WING_T * 0.7, 3)
AIL_T = round(WING_T * 0.6, 3)
surfaces = {}
for sgn, side in ((-1, "L"), (1, "R")):
    surfaces[side + "Flap2"] = hinge_surface(root, side + "Flap2", "surface", WING, sgn, FLAP[0], FLAP[1], FLAP[2],
                                             WING_Y, FLAP_T)
    surfaces[side + "Flap"] = hinge_surface(root, side + "Flap", "surface", WING, sgn, AIL[0], AIL[1], AIL[2],
                                            WING_Y, AIL_T)

# ---- 垂直尾翼。肩の外寄り (3.25, 高さ 1.45) から立ち、内へ 25 度倒れる（正面図: 付け根 ±3.3、翼端 ±1.85・高さ 4.6）。
# 前縁は s 17.3 から 20.1 へ後退、後縁は s 22.3 から 21.1 へ前進する（側面図）。方向舵は後縁に沿う帯
FIN_X, FIN_Y = 3.25, Y(1.45)
FIN_CANT = 25.0
FIN_SPAN = 3.45
FIN_TE0, FIN_TE1 = 22.3, 21.1
RUDDER = (0.5, 2.9, 0.60)
for sgn, side in ((-1, "L"), (1, "R")):
    fin = Planform("y", (sgn * FIN_X, FIN_Y, 0), le=((0.0, Z(17.3)), (FIN_SPAN, Z(20.1))),
                   te=((0.0, Z(FIN_TE0)), (FIN_SPAN, Z(FIN_TE1))), root=0.0, tip=FIN_SPAN,
                   t_root=round(WING_T * 0.75, 3), t_tip=round(WING_T * 0.6, 3), stations=(1.2, 2.4))
    g = Group("VerticalTail" + side, (sgn * FIN_X, FIN_Y, Z(20.0)), (0, 0, sgn * FIN_CANT), parent=root)
    mosaic(g, "fin", fin, sgn, -0.12, FIN_SPAN, must=(RUDDER[0], RUDDER[1]), strip_w=0.95, root_w=0.25,
           te=lambda s_: fin.zte(s_) + (RUDDER[2] if RUDDER[0] <= s_ <= RUDDER[1] else 0.0))
    um = (RUDDER[0] + RUDDER[1]) / 2
    slope = (FIN_TE0 - FIN_TE1) / FIN_SPAN                     # 上へ 1 m で後縁が前へ進む量
    s_te = FIN_TE0 - slope * um
    cosr = 1.0 / math.hypot(1.0, slope)
    r = Group("VB" + side + "Flap", (sgn * FIN_X, FIN_Y + um, Z(s_te - RUDDER[2])), parent=g)
    obox(r, "surface", (sgn * FIN_X, FIN_Y + um, Z(s_te - RUDDER[2] / 2)), (0.0, 1.0, slope), (1.0, 0.0, 0.0),
         ((RUDDER[1] - RUDDER[0]) / cosr + 0.06, round(WING_T * 0.5, 3), RUDDER[2] * cosr), plan=("surface", sgn))
    surfaces["VB" + side + "Flap"] = r

# ---- レーザーポッド（TLS）。図の TLS の三面: 全長 7.4 m、太さ 1.1 m の筒（前がレンズ、後ろ 1.6 m は円錐）と、
# その両脇の下に付く幅 2.7 m の平たい台。Wiki の画像では背の上、尾翼の間に支柱で載る。外すならこのグループごと
POD_S0, POD_S1 = 12.8, 20.2
POD_Y = Y(3.30)
POD_R = 0.55
pod = Group("LaserPod", (0, POD_Y, Z((POD_S0 + POD_S1) / 2)), parent=root)


def prow(s, r, pt=2.0, pb=2.0):
    return (Z(s), r, POD_Y - r, POD_Y, POD_Y + r, pt, pb)


POD = [prow(12.8, 0.46), prow(13.15, POD_R), prow(18.6, POD_R), prow(19.6, 0.36), prow(20.2, 0.10)]
loft(pod, "pod", POD, Z(POD_S0), Z(POD_S1), hit="pod", fan=True)
lcap(pod, "pod", Z(POD_S0) - 0.08, 0.0, POD, "north", "lens")
for sgn in (-1, 1):
    CRADLE = [(Z(15.0), 0.26, POD_Y - 0.52, POD_Y - 0.08), (Z(15.6), 0.36, POD_Y - 0.60, POD_Y + 0.00),
              (Z(19.3), 0.36, POD_Y - 0.60, POD_Y + 0.00), (Z(20.0), 0.22, POD_Y - 0.50, POD_Y - 0.10)]
    shell(pod, "pod", CRADLE, Z(15.0), Z(20.0), xc=sgn * 0.95, chamfer=0.30, hit="pod")
    cap(pod, "pod", Z(15.0), sgn * 0.95, *profile(CRADLE, Z(15.0)), 0.30, "north")
    cap(pod, "pod", Z(20.0), sgn * 0.95, *profile(CRADLE, Z(20.0)), 0.30, "south")
box(pod, "pod", -0.95, 0.95, POD_Y - 0.52, POD_Y - 0.22, Z(19.5), Z(15.4))
# 支柱: 台の下から背へ 2 組
for s_ in (15.9, 18.9):
    zc = Z(s_)
    for sgn in (-1, 1):
        for dz in (-0.14, 0.14):
            box(pod, "strut_dark", sgn * 0.95 - 0.05, sgn * 0.95 + 0.05, Y(1.70), POD_Y - 0.55, zc + dz - 0.05,
                zc + dz + 0.05)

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
# 取り入れ口は肩の下の斜めの口（側面図: 上の縁が前、下の縁が後ろへ傾く。上面図: 上の縁は肩の前縁と平行に後退する）。
# 口の面を黒い板 1 面で張り、上下の縁に明るい縁を置く
LIP = 0.09
INLET_X = NAC_X             # 主脚の収納部の塗りが読む
for sgn in (-1, 1):
    A = np.array([sgn * 1.25, Y(1.28), Z(12.9)])       # 上の縁の内
    B = np.array([sgn * 3.15, Y(1.28), Z(15.0)])       # 上の縁の外
    C = np.array([sgn * 1.30, Y(0.05), Z(15.42)])      # 下の縁の内
    D = np.array([sgn * 3.00, Y(0.05), Z(15.42)])      # 下の縁の外
    quad_plates(body, "duct", [A, B, D, C], (0.0, -1.0, 1.0), t=0.05, kmax=4)
    nrm = np.cross(B - A, C - A)
    nrm /= np.linalg.norm(nrm)
    if nrm @ np.array([0.0, -1.0, 1.0]) < 0:
        nrm = -nrm
    for P0, P1 in ((A, B), (C, D)):
        obox(body, "lip", (P0 + P1) / 2 + nrm * 0.02, P1 - P0, nrm, (float(np.linalg.norm(P1 - P0)) + 0.05, LIP, LIP))
    for P0, P1 in ((A, C), (B, D)):
        obox(body, "lip", (P0 + P1) / 2 + nrm * 0.02, P1 - P0, nrm, (float(np.linalg.norm(P1 - P0)), LIP, LIP))

# ノズル（上面図: 付け根の幅 1.7、出口 1.1。側面図: 軸の高さ 1.2）
NOZ_FRONT = Z(22.2)
NOZ_EXIT = Z(LENGTH)
NOZ_R0, NOZ_R1 = 0.85, 0.58
RIM = 0.11                  # 出口の縁（半径の 0.19）
RECESS = 0.72               # 出口から奥の壁まで（半径の 1.2 倍）
for sgn in (-1, 1):
    xc = sgn * NAC_X
    hitname = "engine_left" if sgn < 0 else "engine_right"
    # 外殻 16 枚、出口の縁、奥の筒、保炎器の輪 2 つ、中心の円錐、奥の壁
    poly_shell(body, "nozzle", xc, NOZ_Y, NOZ_FRONT, NOZ_EXIT, NOZ_R0, NOZ_R1, n=16, t=0.07, hit=hitname)
    annulus(body, "rim", xc, NOZ_Y, NOZ_EXIT, NOZ_R1, NOZ_R1 - RIM, n=16, depth=0.12, face="south")
    poly_shell(body, "noz_inner", xc, NOZ_Y, NOZ_EXIT + RECESS, NOZ_EXIT + 0.12, NOZ_R1 - RIM - 0.02,
               NOZ_R1 - RIM, n=16, t=0.04)
    for ro, ri in ((0.34, 0.29), (0.20, 0.155)):
        annulus(body, "holder", xc, NOZ_Y, NOZ_EXIT + 0.52, ro, ri, n=8, depth=0.05, face="south")
    poly_shell(body, "cone", xc, NOZ_Y, NOZ_EXIT + RECESS, NOZ_EXIT + 0.36, 0.15, 0.04, n=8, t=0.04)
    cap(body, "noz_back", NOZ_EXIT + RECESS, xc, NOZ_R1 - RIM, NOZ_Y - (NOZ_R1 - RIM), NOZ_Y + (NOZ_R1 - RIM), 0.30,
        "south")

# ---- キャノピー。側面図の外形（s 3.4 から 6.95、頂は s 5.0 で高さ 2.75）と上面図の半幅 0.45〜0.48 の、継ぎ目の無い
# 長い涙滴形（Wiki の画像は枠の無い一体のキャノピー）。下の縁は胴体の表面の高さに置き、上半分の 12 角で張る
ex_, ey_, ez_ = EYE


def grow(s, hw, top=None):
    z = Z(s)
    yb = surface_y(FUSE, z, hw)
    return (z, hw, yb - 0.01, yb, yb + 0.03 if top is None else Y(top), 2.2, 2.0)


# 作りは同梱の Su-30SM・Su-57 のキャノピーに倣う: ガラスは区間ごとに 5 面（頂・斜め 2・横 2）、風防は平らな 1 区間、
# ガラスは透明で帯の縁に淡い細線、枠は風防の後ろと頭の後ろの濃い弓と、左右の敷居
GLASS = [grow(3.40, 0.28), grow(4.50, 0.47, 2.68), grow(5.30, 0.48, 2.75), grow(6.10, 0.45, 2.66),
         grow(6.95, 0.30, 2.56)]
WINDSCREEN = Z(4.5)
SILL = surface_y(FUSE, ez_, 0.48)
canopy = Group("CockpitHatch", (0, SILL, ez_ - 1.0), parent=root)
loft(canopy, "glass", GLASS, GLASS[0][0], GLASS[-1][0], n=8, t=0.0, keep=UPPER, smooth=False)      # 4 区間 × 5 面 = 20 枚
for zb, wd in ((WINDSCREEN, 0.06), (Z(6.10), 0.05)):
    _r = row_at(GLASS, zb)
    FR = [(zb + wd, _r[0] + 0.015, _r[1], _r[2], _r[3] + 0.015, _r[4], _r[5]),
          (zb - wd, _r[0] + 0.015, _r[1], _r[2], _r[3] + 0.015, _r[4], _r[5])]
    loft(canopy, "frame", FR, zb + wd, zb - wd, n=8, t=0.07, keep=UPPER, smooth=False)
for s_ in (-1, 1):
    for ga, gb in zip(GLASS[:-1], GLASS[1:]):
        pa = np.array([s_ * ga[1], ga[3], ga[0]])
        pb = np.array([s_ * gb[1], gb[3], gb[0]])
        obox(canopy, "frame", (pa + pb) / 2, pb - pa, (0, 1, 0), (float(np.linalg.norm(pb - pa)) + 0.02, 0.06, 0.07))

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


# ---- 降着装置。三面図は脚上げなので、位置は置いた: 前脚は操縦席の後ろの胴体下、主脚はナセルの下（2 輪並び）。
# 脚は出た姿勢、扉は開いた姿勢で作る（gear_up が畳む）。どちらも後ろへ畳んで胴体・ナセルの中へ入る


def wheel(group, x, y, z, r, width):
    for k in range(4):
        rbox(group, "wheel", (x, y, z), (width * U, 2 * r * U, 0.82 * r * U), (45 * k, 0, 0))
    rbox(group, "hub", (x, y, z), ((width + 0.02) * U, 0.9 * r * U, 0.9 * r * U), (0, 0, 0))


NOSE_Z, NOSE_R, NOSE_PIVOT = Z(6.4), 0.33, Y(0.75)
fg = Group("FGear", (0, NOSE_PIVOT, NOSE_Z), parent=root)
box(fg, "strut", -0.08, 0.08, 0.64, NOSE_PIVOT, NOSE_Z - 0.08, NOSE_Z + 0.08)
box(fg, "strut", -0.16, 0.16, 0.64, 0.74, NOSE_Z - 0.06, NOSE_Z + 0.06)
for s in (-1, 1):
    box(fg, "strut", s * 0.16 - 0.03, s * 0.16 + 0.03, NOSE_R - 0.04, 0.72, NOSE_Z - 0.05, NOSE_Z + 0.05)
box(fg, "strut", -0.05, 0.05, 1.05, 1.40, NOSE_Z + 0.08, NOSE_Z + 0.18)
fw = Group("FWheel", (0, NOSE_R, NOSE_Z), parent=fg)
wheel(fw, 0, NOSE_R, NOSE_Z, NOSE_R, 0.22)

MAIN_X, MAIN_Z, MAIN_R, MAIN_PIVOT = NAC_X, Z(16.8), 0.45, Y(0.30)
for sgn, side in ((-1, "L"), (1, "R")):
    g = Group(side + "Gear", (sgn * MAIN_X, MAIN_PIVOT, MAIN_Z), parent=root)
    x = sgn * MAIN_X
    box(g, "strut", x - 0.09, x + 0.09, MAIN_R + 0.05, MAIN_PIVOT, MAIN_Z - 0.09, MAIN_Z + 0.09)
    box(g, "strut", x - 0.05, x + 0.05, MAIN_R + 0.10, MAIN_R + 0.55, MAIN_Z + 0.09, MAIN_Z + 0.21)
    box(g, "strut", x - 0.42, x + 0.42, MAIN_R - 0.05, MAIN_R + 0.05, MAIN_Z - 0.05, MAIN_Z + 0.05)
    w = Group(side + "Wheel", (x, MAIN_R, MAIN_Z), parent=g)
    for dx in (-0.25, 0.25):
        wheel(w, x + dx, MAIN_R, MAIN_Z, MAIN_R, 0.24)

# 扉。前脚は脚室の左右に 2 枚（外の縁が蝶番）、主脚はナセルの下に 1 枚（内の縁が蝶番）
NOSE_BAY = (NOSE_Z + 0.35, NOSE_Z - (NOSE_PIVOT - NOSE_R) - 0.40)
NOSE_DOOR_W = 0.28
doors = {}
for sgn, side in ((-1, "L"), (1, "R")):
    hx = sgn * NOSE_DOOR_W
    hy = Y(0.60)
    g = Group("F" + side + "GearHatch", (hx, hy, (NOSE_BAY[0] + NOSE_BAY[1]) / 2), parent=root)
    box(g, "door", hx - 0.015, hx + 0.015, hy - NOSE_DOOR_W, hy, NOSE_BAY[1], NOSE_BAY[0],
        face_tags={"east" if sgn < 0 else "west": "bay"})
    doors["F" + side + "GearHatch"] = (g, sgn * 90.0)

MAIN_BAY = (MAIN_Z + 0.35, MAIN_Z - (MAIN_PIVOT - MAIN_R) - 0.45)
MAIN_DOOR_W = 0.55
for sgn, side in ((-1, "L"), (1, "R")):
    hx = sgn * (NAC_X - 0.45)
    hy = Y(0.02)
    g = Group(side + "GearHatch", (hx, hy, (MAIN_BAY[0] + MAIN_BAY[1]) / 2), parent=root)
    box(g, "door", hx - 0.015, hx + 0.015, hy - MAIN_DOOR_W, hy, MAIN_BAY[1], MAIN_BAY[0],
        face_tags={"west" if sgn < 0 else "east": "bay"})
    doors[side + "GearHatch"] = (g, sgn * 90.0)

# 胴体下の倉は三面図にも画像にも無いので作らない（塗りの式が読むので幅 0 で残す）
BAY_S = (11.6, 15.2)
BAY_W = 0.0

# 脚の畳み方（アニメーションの値。x と y は bbmodel の回転と符号が逆、z は同じ）
GEAR_UP = {
    "FGear": (90.0, 0.0, 0.0),     # 前脚は後ろへ
    "LGear": (90.0, 0.0, 0.0),     # 主脚も後ろへ（ナセルの中へ）
    "RGear": (90.0, 0.0, 0.0),
}
for name, (g, a) in doors.items():
    GEAR_UP[name] = (0.0, 0.0, a)
GEAR_UP["FLGearHatch"] = (0.0, 0.0, 90.0)
GEAR_UP["FRGearHatch"] = (0.0, 0.0, -90.0)
DOOR_NAMES = [n for n in GEAR_UP if "Hatch" in n]
LEG_NAMES = ["FGear", "LGear", "RGear"]


RADOME_Z = Z(2.6)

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

FUSE_RINGS = tuple(Z(v) for v in (2.6, 3.3, 5.0, 7.0, 9.0, 11.0, 13.0, 15.0, 17.0, 19.0))
NAC_RINGS = tuple(Z(v) for v in (16.4, 17.8, 19.2, 20.6, 21.6))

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
        alpha[:] = 0
        # 同梱の Su 系と同じ: ガラスは透明で、帯の片方の長い縁に 1 テクセルの淡い線だけ（両縁や濃い線は檻に見えた）
        if f in ("up", "down"):
            rgb[:] = np.array([176, 196, 206])
            alpha[I == 0] = 255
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
        rgb[rr < 0.34] = np.array([70, 24, 92])
        rgb[rr < 0.26] = np.array([150, 60, 180])
        rgb[rr < 0.15] = np.array([226, 150, 240])
        rgb[(rr < 0.08) & (x - rr * 0 > 0.0) & (y > POD_Y)] = np.array([250, 230, 255])
        rgb[(rr > 0.34) & (rr < 0.39)] = np.array([150, 152, 156])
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
            band = 0.0      # 前縁の黒い帯は Wiki の Pixy 機の画像に無いので描かない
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
            for yl in (Y(0.90), Y(1.60)) if tag == "body" else (Y(0.45), Y(1.25)):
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
            for xl in (-NAC_X, NAC_X):
                dark |= np.abs(x - xl) < T * 0.5
        if tag == "nacelle" and abs(nx) > 0.5:
            # 点検口: 枠と四隅のネジ
            for (za, zb, ya, yb) in ((Z(16.2), Z(17.3), Y(0.35), Y(0.85)), (Z(18.4), Z(19.2), Y(0.30), Y(0.80)), (Z(20.0), Z(20.7), Y(0.50), Y(0.95))):
                inside = (z < za) & (z > zb) & (y > ya) & (y < yb)
                frame = inside & ((z > za - T) | (z < zb + T) | (y < ya + T) | (y > yb - T))
                dark |= frame
                for zz in (za - 2 * T, zb + 2 * T):
                    for yy in (ya + 2 * T, yb - 2 * T):
                        rivet |= (np.abs(z - zz) < T * 0.5) & (np.abs(y - yy) < T * 0.5)
            # 縞の通気口
            vent = (z < Z(16.6)) & (z > Z(17.1)) & (y > Y(1.50)) & (y < Y(1.70)) & (np.floor(z * 16) % 2 == 0)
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
        if False and PIXY and tag in ("nacelle", "deck") and ny > 0.5:
            # Pixy 機はポッドの周りのナセル上面が黒い（画像 9）
            blk = (z < Z(15.0)) & (z > Z(18.8)) & (np.abs(x) > 1.40) & (np.abs(x) < 1.95)
            rgb[blk] = TRIM
        if tag == "body" and abs(nx) > 0.5:
            # 操縦席の横の逆三角（Wiki の画像の機首の脇にある）
            u = z - Z(4.7)
            v = y - Y(1.50)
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
            if False and PIXY and tag == "wing" and sgn < 0 and ny > 0.5:
                rgb[(dte > 0.25) & (dte < 0.80)] = np.array([112, 114, 118])
            if tag == "wing" and ny > 0.5:
                # 翼根の歩行帯の角と、翼の上の「×」
                xmark = (np.abs(np.abs(s - 4.6) - np.abs(z + 4.6)) < T * 0.6) & (np.abs(s - 4.6) < T * 2.5)
                pass
            if tag == "fin" and abs(nx) > 0.5:
                # 前縁の黒い帯と、外側の面の黄色い逆三角（黒縁）
                trim = dle < 0.0
                if False:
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
        pass      # ADFX-02 の機番は資料が無いので描かない（ADFX-01 は 011）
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
    "name": "adfx_02",
    "model_identifier": "adfx_02",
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
for i, s in enumerate((4.6, 5.9), start=1):
    for sgn, side in ((-1, "left"), (1, "right")):
        hardpoints.append({"name": f"pylon{i}_{side}", "pos": [round(sgn * s, 3), round(wing_bottom(s) - 0.42, 3),
                                                                 round(wing_mid(s), 3)], "kind": "weapon"})
for sgn, side in ((-1, "left"), (1, "right")):
    hardpoints.append({"name": f"wingtip_{side}", "pos": [round(sgn * 7.55, 3), round(wing_bottom(7.55) - 0.28, 3),
                                                            round(wing_mid(7.55), 3)], "wingtip": True,
                       "kind": "weapon"})
for sgn, side in ((-1, "left"), (1, "right")):
    hardpoints.append({"name": f"nacelle_{side}", "pos": [round(sgn * NAC_X, 3), round(Y(0.0) - 0.42, 3), Z(18.5)],
                       "kind": "weapon"})
hardpoints.append({"name": "centre", "pos": [0.0, round(Y(0.62) - 0.42, 3), Z(13.5)], "kind": "weapon"})
hardpoints.append({"name": "sensor", "pos": [0.0, round(Y(0.58) - 0.2, 3), Z(9.5)], "kind": "special"})
hardpoints.append({"name": "gun", "pos": [0.8, round(Y(1.30), 3), Z(8.5)], "fixed": "ashvehicles:m61",
                   "ammunition": ["ashvehicles:autocannon_apfsds", "ashvehicles:autocannon_he",
                                  "ashvehicles:autocannon_heat"]})

# 背中の TLS は固定兵装 ashvehicles:tls（type: laser、蓄電は自分で戻る）。点はレンズの少し前
hardpoints.append({"name": "tls", "pos": [0.0, round(POD_Y, 3), round(Z(POD_S0) + 0.05, 3)], "fixed": "ashvehicles:tls"})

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
            "elevator_left": "FLFlap", "elevator_right": "FRFlap",
            "aileron_left": "LFlap", "aileron_right": "RFlap",
            "flap_left": "LFlap2", "flap_right": "RFlap2",
            "rudder_left": "VBLFlap", "rudder_right": "VBRFlap",
            "nose_gear": "FGear", "left_gear": "LGear", "right_gear": "RGear",
            "nose_gear_door": "FLGearHatch", "left_gear_door": "LGearHatch", "right_gear_door": "RGearHatch",
            "nose_wheel": "FWheel", "left_wheel": "LWheel", "right_wheel": "RWheel",
            "stick": "stick", "throttle": "throttle",
        },
    },
    "engine": {"max_thrust": MAX_THRUST, "throttle_rate": 0.012, "spool_rate": 0.085, "sea_level_density": 1,
               "afterburner": {"thrust": AB, "light_rate": 0.24, "heat": 5,
                               "nozzles": [[-NAC_X, NOZ_Y, Z(LENGTH)], [NAC_X, NOZ_Y, Z(LENGTH)]]}},
    "wing": {"max_speed": round(v, 2), "stall_speed": STALL, "lift": round(lift, 5), "lift_slope": LIFT_SLOPE,
             "stall_angle": STALL_ANGLE, "drag": round(drag, 7), "induced_drag": 0.00035, "lateral_drag": 0.15,
             "ground_effect": 0.3, "span": 15.9},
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
with open(os.path.join(HERE, "adfx_02.json"), "w", encoding="utf-8") as fh:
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
    Image.fromarray(out).save(os.path.join(HERE, f"preview_{name}.png"))


GEAR_UP_POSE = {n: GEAR_UP[n] for n in GEAR_UP}
if os.environ.get("MORGAN_PREVIEW", "1") == "1":
    render("top", (0, -1, 0), (0, 0, -1), px_per_m=40)
    render("side", (1, 0, 0), (0, 1, 0), px_per_m=40)
    render("front", (0, 0, 1), (0, 1, 0), px_per_m=60)
    render("three_quarter", (0.62, -0.42, 0.66), (0, 1, 0), px_per_m=40)
    render("gear_up_side", (1, 0, 0), (0, 1, 0), pose=GEAR_UP_POSE, px_per_m=40)
    render("gear_up_front", (0, 0, 1), (0, 1, 0), pose=GEAR_UP_POSE, px_per_m=60)
    if os.environ.get("MORGAN_CLOSE") == "1":
        render("close", (0.75, -0.45, 0.45), (0, 1, 0), px_per_m=130)
        render("close_rear", (-0.3, -0.25, -0.9), (0, 1, 0), px_per_m=90)
    render("rear_quarter", (-0.55, -0.35, -0.75), (0, 1, 0), px_per_m=40)
    render("below", (0.5, 0.6, 0.62), (0, 1, 0), pose=GEAR_UP_POSE, px_per_m=40)

# ---------------------------------------------------------------------------------------------
# 三面図との重ね合わせ（形を直すときの確認）。三面図は pixiv の ANCIENT 氏の「ADFX-01/02 モルガン」
# （https://www.pixiv.net/artworks/4717689）を原寸 1200x757 で写した 2 枚のタイル。他人の絵なのでリポジトリには
# 置かない: MORGAN_REFS にタイルのあるフォルダを渡したときだけ overlay_*.png を書く。赤が模型（脚上げ、ポッド抜き）


def overlay(refs):
    PXM = 669.0 / 23.9
    K = 3
    pts = []
    for c in all_cubes():
        g, in_pod = parents[id(c)], False
        while g is not None:
            in_pod |= g.name == "LaserPod"
            g = g.parent
        if in_pod:
            continue
        for fc in FACES:
            sx, sy, sz = (abs(c.to[i] - c.frm[i]) for i in range(3))
            a, b = {"north": (sx, sy), "south": (sx, sy), "east": (sz, sy), "west": (sz, sy)}.get(fc, (sx, sz))
            ns, nt = max(2, int(a / U * PXM * K * 1.5) + 2), max(2, int(b / U * PXM * K * 1.5) + 2)
            S, Tt = np.meshgrid(np.linspace(0, 1, ns), np.linspace(0, 1, nt))
            p, _ = cube_transform(c, face_points(c, fc, S, Tt).reshape(-1, 3), NORMALS[fc], pose=GEAR_UP_POSE)
            pts.append(to_aircraft(p))
    A = np.concatenate(pts)
    s_, lat, hh = Z0 - A[:, 2], A[:, 0], A[:, 1] - YB
    views = {
        # 名前: (タイル, 切り出し, 横の画素, 縦の画素)
        "top": ("tile_b.jpg", (110, 15, 790, 476), 115 + s_ * PXM, 245.5 - lat * PXM),
        "side": ("tile_b.jpg", (118, 488, 800, 650), 123 + s_ * PXM, 641 - (hh + 0.4) * PXM),
        "front": ("tile_a.jpg", (5, 150, 465, 292), 234.5 + lat * PXM, 285 - hh * PXM),
    }
    for name, (tile, (x0, y0, x1, y1), px, py) in views.items():
        ref = Image.open(os.path.join(refs, tile)).convert("RGB").crop((x0, y0, x1, y1))
        ref = ref.resize((ref.width * K, ref.height * K), Image.LANCZOS)
        W, H = ref.size
        ix = np.round((px - x0) * K).astype(int)
        iy = np.round((py - y0) * K).astype(int)
        ok = (ix >= 0) & (ix < W) & (iy >= 0) & (iy < H)
        m = np.zeros((H, W), bool)
        m[iy[ok], ix[ok]] = True
        edge = m & ~(np.roll(m, 1, 0) & np.roll(m, -1, 0) & np.roll(m, 1, 1) & np.roll(m, -1, 1))
        for _ in range(1):
            edge = edge | np.roll(edge, 1, 0) | np.roll(edge, 1, 1)
        out = np.array(ref).astype(float)
        out[m] = out[m] * 0.72 + np.array([255, 60, 40]) * 0.28
        out[edge] = np.array([230, 0, 0])
        Image.fromarray(out.astype(np.uint8)).save(os.path.join(HERE, f"overlay_{name}.png"))


if os.environ.get("MORGAN_REFS"):
    overlay(os.environ["MORGAN_REFS"])
