"""usage: python preview.py model.bbmodel out_views.png [out_close.png]"""
import sys, os
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'paint_lib'))
import bb
from PIL import Image
m = bb.Model(sys.argv[1]); tex = m.texture()
bb.sheet(m, tex, sys.argv[2], views=((0, 90), (0, -90), (90, 0), (-90, 0), (35, 25), (215, 20)), scale=1.6, centre=(0, 40, 40))
if len(sys.argv) > 3:
    ims = [bb.render(m, tex, y, p, scale=5, size=(900, 600), centre=c, step=0.2)
           for y, p, c in ((60, 15, (0, 35, -60)), (-120, 20, (0, 40, 100)), (150, 30, (0, 30, -40)), (20, 60, (0, 60, 20)))]
    out = Image.new('RGB', (1800, 1200))
    for i, im in enumerate(ims):
        out.paste(im, ((i % 2) * 900, (i // 2) * 600))
    out.save(sys.argv[3])
