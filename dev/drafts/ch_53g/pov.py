"""what the pilots see: python pov.py model.bbmodel out.png"""
import sys, os
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'cockpit_template'))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'paint_lib'))
import numpy as np
from PIL import Image
import bb, persp
m = bb.Model(sys.argv[1]); t = m.texture()
ims = [persp.render(m, t, np.array(e), yaw=y, pitch=p, size=(640, 480), step=0.2)
       for e, y, p in (((9.5, 41, -75), 0, -15), ((-9.5, 41, -75), 0, -15), ((9.5, 41, -75), -60, -20), ((0, 41, -55), 0, -10))]
o = Image.new('RGB', (1280, 960))
for i, im in enumerate(ims):
    o.paste(im, ((i % 2) * 640, (i // 2) * 480))
o.save(sys.argv[2])
