"""What the pilot sees, before and after: python eyeview.py <id> <a.bbmodel> <b.bbmodel> <out.png>"""
import sys, os, json
sys.path.insert(0, 'F:/Java/AshVehicles/drafts/cockpit_template'); sys.path.insert(0, 'F:/Java/AshVehicles/drafts/paint_lib')
import numpy as np, bb
from PIL import Image, ImageDraw
from persp import render
from transplant import eyes_of
n, a, b, out = sys.argv[1:5]
d = json.load(open('F:/Java/AshVehicles/src/main/resources/data/ashvehicles/ashvehicles/aircraft/%s.json' % n, encoding='utf-8'))
eye = eyes_of(d)[0]
U = 16 / d['model']['scale']
imgs = []
for p in (a, b):
    m = bb.Model(p)
    m.elements = [e for e in m.elements if np.linalg.norm(m.to_world(e, np.array([e['from'], e['to']], float)).mean(0) - eye) < 4 * U]
    tex = m.texture()
    imgs += [render(m, tex, eye, 0, -18, step=0.18), render(m, tex, eye, 0, -55, fov=90, step=0.18)]
W = Image.new('RGB', (1280, 960))
for i, im in enumerate(imgs): W.paste(im, ((i % 2) * 640, (i // 2) * 480))
ImageDraw.Draw(W).text((6, 6), n + ' before / after', fill=(255, 255, 0))
W.save(out)
