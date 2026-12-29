import json, base64, io, sys
import numpy as np
from PIL import Image
d = json.load(open(sys.argv[1], encoding='utf-8'))
a = np.asarray(Image.open(io.BytesIO(base64.b64decode(d['textures'][0]['source'].split(',', 1)[1]))).convert('RGBA')).astype(int)
op = a[..., 3] > 127
rgb = a[..., :3][op]
_, counts = np.unique(rgb[:, 0] << 16 | rgb[:, 1] << 8 | rgb[:, 2], return_counts=True)
counts = np.sort(counts)[::-1]
both = op[:, 1:] & op[:, :-1]
diff = np.abs(a[:, 1:, :3] - a[:, :-1, :3]).sum(-1)
changed = (diff > 0) & both
print('colours', len(counts), 'top8 %.1f%% top32 %.1f%%' % (100 * counts[:8].sum() / counts.sum(), 100 * counts[:32].sum() / counts.sum()),
      'neighbour-change %.1f%% mean diff %.0f' % (100 * changed.sum() / both.sum(), diff[changed].mean()),
      'semi-transparent', int(((a[..., 3] > 0) & (a[..., 3] < 255)).sum()))
