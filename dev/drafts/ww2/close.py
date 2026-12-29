import sys
sys.path.insert(0, r'F:\Java\AshVehicles\drafts\paint_lib')
import bb
from PIL import Image
path, out = sys.argv[1], sys.argv[2]
views = [tuple(map(float, v.split(','))) for v in sys.argv[3:]]   # yaw,pitch,cx,cy,cz,scale
m = bb.Model(path); tex = m.texture()
ims = [bb.render(m, tex, y, p, scale=s, centre=(cx, cy, cz), size=(700, 450), step=0.2, light=(0.4, 0.8, -0.45)) for y, p, cx, cy, cz, s in views]
W = Image.new('RGB', (1400, 450 * ((len(ims) + 1) // 2)))
for i, im in enumerate(ims): W.paste(im, ((i % 2) * 700, (i // 2) * 450))
W.save(out)
