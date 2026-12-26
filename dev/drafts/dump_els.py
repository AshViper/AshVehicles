import sys
sys.path.insert(0, r'F:\Java\AshVehicles\drafts\paint_lib')
import numpy as np, bb
mid = sys.argv[1]
m = bb.Model(r'F:\Java\AshVehicles\src\main\resources\assets\ashvehicles\bbmodel\entity\%s.bbmodel' % mid)
T = np.asarray(m.texture(), np.float32)
th, tw = T.shape[:2]
for idx, e in enumerate(m.elements):
    ch = [g['name'] for g in m.chain(e)]
    last = ch[-1] if ch else ''
    (x1,y1,z1),(x2,y2,z2) = e['from'], e['to']
    C = m.to_world(e, np.array([[x,y,z] for x in (x1,x2) for y in (y1,y2) for z in (z1,z2)], float))
    cols = []; alph = []
    if not e.get('box_uv'):
        for f, fd in e['faces'].items():
            if fd.get('texture') is None or 'uv' not in fd: continue
            u1,v1,u2,v2 = fd['uv']
            a,b = sorted((u1,u2)); c,d = sorted((v1,v2))
            a=int(a*tw/m.res[0]); b=max(a+1,int(np.ceil(b*tw/m.res[0]))); c=int(c*th/m.res[1]); d=max(c+1,int(np.ceil(d*th/m.res[1])))
            blk = T[c:d, a:b].reshape(-1,4)
            cols.append(blk); 
    if cols:
        B = np.concatenate(cols); al = (B[:,3]>127).mean(); mc = B[B[:,3]>127,:3].mean(0) if al>0 else np.zeros(3)
        col = '#%02x%02x%02x a=%.2f' % (*mc.astype(int), al)
    else: col = 'boxuv'
    sz = np.abs(np.array(e['to'])-e['from'])
    print('%3d %-10s %-14s c=%s sz=%s rot=%s %s' % (idx, last, (e.get('name') or '')[:14], C.mean(0).round(1), sz.round(1), [round(r,1) for r in e.get('rotation',[0,0,0])], col))
