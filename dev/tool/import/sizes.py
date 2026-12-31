"""The smallest enlargement (up to the 1.46 of the AIModel decision) at which no head goes through the canopy.

    python dev/tool/import/sizes.py      writes sizes.json, read by build.py. Rewrites seats on the way: run
                                     build.py and the rest of the pipeline afterwards.
"""
import json, os, subprocess, sys

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(os.path.dirname(HERE)))
sys.path.insert(0, HERE)
from build import DEFS, MACHINES, dump, load

FACTORS = [1.0, 1.1, 1.2, 1.3, 1.38, 1.464]


def scaled(v, f):
    return [round(n * f, 3) for n in v]


def tool(*args):
    return subprocess.run([sys.executable, *args], cwd=REPO, capture_output=True, text=True,
                          encoding='utf-8', errors='replace').stdout


if __name__ == '__main__':
    paths = {a: f'{DEFS}/aircraft/{a}.json' for a in MACHINES}
    base = {a: load(p) for a, p in paths.items()}
    best, left = {}, list(MACHINES)
    for f in FACTORS:
        for a in left:
            d = json.loads(json.dumps(base[a]))
            d['model']['scale'] = round(d['model']['scale'] * f, 3)
            d['airframe']['seats'] = [{k: scaled(v, f) for k, v in s.items()} if isinstance(s, dict) else scaled(s, f)
                                      for s in d['airframe']['seats']]
            d['camera']['cockpit'] = scaled(d['camera']['cockpit'], f)
            for b in d['hitbox']['boxes']:
                b['offset'], b['size'] = scaled(b['offset'], f), scaled(b['size'], f)
            dump(paths[a], d)
        tool('dev/tool/seats/place.py', '--apply', *left)
        heads = {line.split()[0] for line in tool('dev/tool/seats/audit.py', *left).splitlines()
                 if 'HEAD' in line and ' cabin ' not in line}
        for a in left:
            best[a] = f
        left = [a for a in left if a in heads]
        print(f, 'still through the canopy:', left, flush=True)
        if not left:
            break
    dump(os.path.join(HERE, 'sizes.json'), best)
