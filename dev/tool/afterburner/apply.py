"""Writes engine.afterburner.nozzles: x and y read off views.py by eye (below), z measured on the model.

    python dev/tool/afterburner/apply.py && python dev/tool/afterburner/views.py

z is the aftmost cube surface above and below the nozzle centre (the sides are skipped, the tailplanes cross there).
"""
import os, re, sys
import numpy as np

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
sys.path.insert(0, os.path.join(REPO, 'dev', 'tool', 'gear'))
from model import Model

# aircraft: (|x| of each engine pair, or 0 for a single/centre engine; height)
NOZZLES = {
    'adfx_02': ([2.15], 2.3), 'b_1': ([4.31, 2.7], 2.29), 'eurofighter': ([0.5], 1.9), 'f_100d': ([0], 2.37),
    'f_104g': ([0], 1.88), 'f_111': ([0.78], 2.0), 'f_14': ([1.47], 1.9), 'f_15': ([0.74], 1.98), 'f_16': ([0], 1.87),
    'f_16xl': ([0], 2.05), 'f_2': ([0], 1.92), 'f_22': ([0.77], 2.01), 'f_35b': ([0], 2.35), 'f_4': ([0.7], 2.3),
    'fa_18e': ([0.55], 1.9), 'j_20': ([0.63], 1.6), 'j_36': ([1.45, 0], 2.45), 'jas_39': ([0], 1.6),
    'kfir': ([0], 2.0), 'mig_19s': ([0.29], 1.54), 'mig_21mf': ([0], 1.53), 'mig_23': ([0], 2.02), 'mig_29': ([0.86], 1.85),
    'mig_35': ([0.94], 1.42),
    'mig_31': ([0.85], 2.2), 'mirage_2000': ([0], 2.0), 'rafale': ([0.54], 1.9), 'sr_71': ([4.17], 2.67),
    'sr_72': ([2.75], 2.6), 'su_24': ([0.67], 2.2), 'su_27': ([1.11], 1.97), 'su_30sm': ([1.23], 2.11),
    'su_33': ([1.19], 2.1), 'su_34': ([1.2], 2.2), 'su_47': ([0.66], 2.33), 'su_57': ([1.39], 2.2),
    'su_75': ([0], 2.45), 'tornado': ([0.55], 2.13),
}


# the measurement catches a fin behind the nozzle: z given by eye
Z = {'mig_19s': -5.34}


def exit_z(points, x, y):
    dx, dy = points[:, 0] - x, points[:, 1] - y
    r = np.hypot(dx, dy)
    ring = (r > 0.15) & (r < 0.5) & (np.abs(dy) > 1.2 * np.abs(dx)) & (points[:, 2] < 0)
    return float(points[ring, 2].min())


def main():
    for aid, (xs, y) in NOZZLES.items():
        model = Model(aid)
        points = model.points([g.name for g in model.roots])
        nozzles = []
        for x in [s * a for s in (1, -1) for a in xs if a] + [0] * (0 in xs):
            z = Z.get(aid) or exit_z(points, x, y)
            nozzles.append(f'[{x}, {y}, {round(z, 2)}]')
        path = os.path.join(model.path.split('assets')[0], 'data', 'ashvehicles', 'ashvehicles', 'aircraft',
                            aid + '.json')
        text = open(path, encoding='utf-8', newline='').read()
        start = re.search(r'"nozzles"\s*:\s*\[', text).end()
        depth, end = 1, start
        while depth:
            depth += {'[': 1, ']': -1}.get(text[end], 0)
            end += 1
        text = text[:start] + ', '.join(nozzles) + text[end - 1:]
        open(path, 'w', encoding='utf-8', newline='').write(text)
        print(aid, ', '.join(nozzles))


if __name__ == '__main__':
    main()
