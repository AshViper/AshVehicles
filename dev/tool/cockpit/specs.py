"""The flight decks built with kit.py, one function per aircraft.

    python dev/tool/cockpit/specs.py [id ...] [--out DIR]     (default: rewrite the bundled .bbmodel)

Each reads the bundled model as committed (git HEAD) when `--from-head` is given, so running a
spec twice does not stack kits; otherwise it reads the working tree and replaces an earlier
`flightdeck` bone. The eyes passed to write() only decide which faces get texels of their own;
seats and eyes in the definition files are set afterwards by dev/tool/seats/place.py, which measures
the new seats.
"""
import sys, os, json, subprocess, argparse
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from kit import Kit, REPO, BBMODELS


def head_copy(aid, tmpdir):
    rel = f'common/src/main/resources/assets/ashvehicles/bbmodel/entity/{aid}.bbmodel'
    data = subprocess.run(['git', 'show', f'HEAD:{rel}'], cwd=REPO, capture_output=True, check=True).stdout
    p = os.path.join(tmpdir, aid + '.head.bbmodel')
    open(p, 'wb').write(data)
    return p


def b_21(kit):
    """Two pilots side by side under the small windscreen. The model's own interior was a slab of a
    panel at eye height, two seat outlines on the floor and a 1.3-tall centre box: all of the
    `cokpit` bone but the rear bulkhead goes. The seats move in to x +-0.6 and back to put the
    eyes over the window sill (the frame bar across the nose, top 2.98 at z 5.7)."""
    kit.remove(lambda i, e, path: path and path[-1] == 'cokpit'
               and not (abs(abs(e['to'][0] - e['from'][0]) - 2.36 * kit.k) < 0.5 and abs(e['to'][1] - e['from'][1] - 1.21 * kit.k) < 0.5))
    floor = 2.0
    for x in (-0.6, 0.6):
        kit.seat(x, pan_top=2.2, back_z=4.08, depth=0.52, width=0.58, back_h=0.95, floor=floor)
        kit.stick(x, floor, 4.78, 2.62)
    t = kit.panel(-1.38, 1.38, 2.42, 2.95, 4.95, tilt=15, glare=0.3)
    for x, page in ((-0.6, 'pfd'), (0.6, 'pfd')):
        kit.screen(x, 2.70, 4.95, 0.62, 0.36, tilt=15, page=page, panel_y0=2.42)
    kit.screen(0.0, 2.70, 4.95, 0.34, 0.34, tilt=15, page='eng', panel_y0=2.42)
    for x, page in ((-1.12, 'map'), (1.12, 'sms')):
        kit.screen(x, 2.70, 4.95, 0.3, 0.3, tilt=15, page=page, panel_y0=2.42)
    kit.console(-0.26, 0.26, 2.5, 3.75, 4.95, floor, kind='pedestal')
    kit.lever(0.0, 2.5, 4.55, n=2, spread=0.1)
    kit.console(-1.42, -0.94, 2.45, 3.75, 4.9, floor)
    kit.console(0.94, 1.42, 2.45, 3.75, 4.9, floor)
    return [(-0.6, 3.27, 4.32), (0.6, 3.27, 4.32)]


def is_size(kit, e, sx, sy, tol=0.03):
    k = kit.k
    return abs(abs(e['to'][0] - e['from'][0]) - sx * k) < tol * k and abs(abs(e['to'][1] - e['from'][1]) - sy * k) < tol * k


def b_2(kit):
    """Pilot left, mission commander right, on the floor slab (top 3.2) under a roof that leaves no
    room for a raised seat. The `cokpit` bone was a black slab of a panel with four teal squares,
    a 2.7-long box between the seats and two thick seats at -0.47 and +0.54; all of it but the
    rear bulkhead (2.5 x 1.42) goes. The seats come to +-0.5 and the panel goes under the sill of
    the four front windows (bottom 3.75 at z 8.9)."""
    kit.remove(lambda i, e, path: path and path[-1] == 'cokpit' and not is_size(kit, e, 2.5, 1.42))
    floor = 3.2
    for x in (-0.5, 0.5):
        kit.seat(x, pan_top=3.3, back_z=6.82, depth=0.5, width=0.56, back_h=0.95, floor=None)
        kit.stick(x, floor, 7.42, 3.78)
    y0, y1, z = 3.55, 3.95, 7.75
    kit.panel(-1.15, 1.15, y0, y1, z, tilt=15, glare=0.26)
    for x, page in ((-0.67, 'pfd'), (-0.33, 'map'), (0.33, 'map'), (0.67, 'pfd')):
        kit.screen(x, 3.76, z, 0.3, 0.3, tilt=15, page=page, panel_y0=y0)
    kit.screen(0.0, 3.76, z, 0.26, 0.3, tilt=15, page='eng', panel_y0=y0)
    for x in (-0.98, 0.98):
        kit.screen(x, 3.76, z, 0.2, 0.24, tilt=15, page='sms', buttons=False, panel_y0=y0)
    kit.console(-0.19, 0.19, 3.62, 6.35, z, floor, kind='pedestal')
    kit.lever(0.0, 3.62, 7.35, n=4, spread=0.07)
    kit.console(-1.2, -0.82, 3.55, 6.45, 7.7, floor)
    kit.console(0.82, 1.2, 3.55, 6.45, 7.7, floor)
    return [(-0.5, 4.37, 7.05), (0.5, 4.37, 7.05)]


def b_1(kit):
    """The B-1B's front office already is the C-130's kit (same seats, stick and throttle, the panel
    and screens): it stays. Behind the bulkhead (back face z 14.15) the offensive and defensive
    systems officers sit facing forward at their consoles, as in the real aircraft; the model had
    only the bare floor there (top 3.9, ending at z 13.2). The floor goes back to a new rear wall."""
    floor = 3.9
    kit.add('floor', (0, floor - 0.03, 12.97), (1.9, 0.06, 0.56))
    kit.add('wall', (0, (floor + 5.3) / 2, 12.67), (1.9, 5.3 - floor, 0.1))
    kit.add('wall', (0, 5.57, 12.67), (1.1, 0.54, 0.1))
    for x, pages in ((-0.45, ('radar', 'map')), (0.45, ('sms', 'eng'))):
        kit.seat(x, pan_top=4.3, back_z=13.27, depth=0.5, width=0.58, back_h=1.0, floor=floor)
        kit.console(x - 0.3, x + 0.3, 4.47, 13.88, 14.13, 4.41)
        for cy, page in zip((5.1, 4.73), pages):
            kit.screen(x, cy, 14.13, 0.44, 0.32, tilt=0, page=page)
    kit.panel(-1.0, 1.0, 4.45, 5.35, 14.13, tilt=0, glare=0.12)
    return [(-0.45, 5.37, 13.4), (0.45, 5.37, 13.4), (-0.35, 5.3, 15.34), (0.35, 5.3, 15.34)]


def tu_95(kit):
    """The Tu-95MS flight deck (pilots, yokes, dial panel) is the C-130's kit in turquoise and
    stays. Four of the other crew get stations behind its bulkhead (back face z 15.93), where the
    model was hollow down to the hull: navigator and navigator-operator facing a dial board on
    the bulkhead, flight engineer and radio operator behind them at a desk. The floor of the
    flight deck (top 4.115) goes back to a new wall at z 13.4. The roof is 5.6 inside, so the
    pans sit low, as the pilots' do."""
    floor = 4.115
    kit.add('floor', (0, floor - 0.03, 14.7), (2.3, 0.06, 2.5))
    kit.add('wall', (0, (floor + 4.7) / 2, 13.4), (2.4, 4.7 - floor, 0.1))
    kit.add('wall', (0, 5.15, 13.4), (1.6, 0.9, 0.1))
    for x, pages in ((-0.5, ('dials', 'map')), (0.5, ('dials', 'dials'))):
        kit.seat(x, pan_top=4.2, back_z=15.0, depth=0.5, width=0.56, back_h=0.95, floor=None)
        kit.console(x - 0.28, x + 0.28, 4.6, 15.6, 15.88, 4.54)
        for cy, page in zip((5.12, 4.82), pages):
            kit.screen(x, cy, 15.88, 0.46, 0.27, tilt=0, page=page, buttons=False)
    kit.panel(-1.1, 1.1, 4.62, 5.3, 15.88, tilt=0, glare=0.1)
    for x in (-0.5, 0.5):
        kit.seat(x, pan_top=4.2, back_z=13.75, depth=0.5, width=0.56, back_h=0.95, floor=None)
        kit.screen(x, 4.73, 14.64, 0.46, 0.26, tilt=0, page='dials', buttons=False)
    kit.console(-1.05, 1.05, 4.95, 14.64, 14.82, floor, face_buttons=False)
    return [(-0.5, 5.17, 15.13), (0.5, 5.17, 15.13), (-0.5, 5.17, 13.88), (0.5, 5.17, 13.88),
            (-0.555, 5.31, 17.345), (0.555, 5.31, 17.345)]


tu_95.palette = 'tu95'

SPECS = {'b_21': b_21, 'b_2': b_2, 'b_1': b_1, 'tu_95': tu_95}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('ids', nargs='*')
    ap.add_argument('--out')
    ap.add_argument('--from-head', action='store_true')
    a = ap.parse_args()
    for aid in a.ids or list(SPECS):
        src = None
        if a.from_head:
            src = head_copy(aid, a.out or os.environ.get('TEMP', '.'))
        kit = Kit(aid, palette=getattr(SPECS[aid], 'palette', 'c130'), src=src)
        eyes = SPECS[aid](kit)
        out = os.path.join(a.out, aid + '.bbmodel') if a.out else os.path.join(BBMODELS, aid + '.bbmodel')
        kit.write(eyes, out=out)


if __name__ == '__main__':
    main()
