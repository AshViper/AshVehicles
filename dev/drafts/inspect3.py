import sys, json
sys.path.insert(0, r'F:\Java\AshVehicles\drafts\paint_lib')
import numpy as np, bb
for mid in sys.argv[1:]:
    m = bb.Model(r'F:\Java\AshVehicles\src\main\resources\assets\ashvehicles\bbmodel\entity\%s.bbmodel' % mid)
    tex = m.texture()
    tex.save(r'F:\Java\AshVehicles\drafts\%s\old_sheet.png' % mid)
    allP = []
    rows = {}
    for idx, e in enumerate(m.elements):
        ch = [g['name'] for g in m.chain(e)]
        last = ch[-1] if ch else ''
        (x1,y1,z1),(x2,y2,z2) = e['from'], e['to']
        C = m.to_world(e, np.array([[x,y,z] for x in (x1,x2) for y in (y1,y2) for z in (z1,z2)], float))
        allP.append(C)
        r = rows.setdefault(last, [0, set(), np.full(3, 1e9), np.full(3, -1e9), 0])
        r[0] += 1; r[1].add(e.get('color')); r[2] = np.minimum(r[2], C.min(0)); r[3] = np.maximum(r[3], C.max(0)); r[4] += bool(e.get('box_uv'))
    A = np.concatenate(allP)
    print(mid, 'bounds', A.min(0).round(1), A.max(0).round(1), 'tex', tex.size)
    for k, (n, cols, lo, hi, bx) in rows.items():
        print('  %-12s n=%3d col=%s box=%d lo=%s hi=%s' % (k, n, sorted(c for c in cols if c is not None), bx, lo.round(1), hi.round(1)))
    bb.sheet(m, tex, r'F:\Java\AshVehicles\drafts\%s\old_views.png' % mid, scale=2.2)
