"""Legs and gear doors disappear once fully retracted (and reappear as they start down).
    python dev/tool/import/gearhide.py [aircraft ...]      no names: every aircraft
"""
import glob, json, os, re, sys

RES = os.path.join(os.path.dirname(os.path.abspath(__file__)), '../../../common/src/main/resources')

imported = json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'spec.json')))

for aid in sys.argv[1:] or sorted(os.path.basename(f)[:-5] for f in glob.glob(f'{RES}/data/ashvehicles/ashvehicles/aircraft/*.json')):
    path = f'{RES}/assets/ashvehicles/bbmodel/entity/{aid}.bbmodel'
    if not os.path.exists(path):
        continue
    with open(f'{RES}/data/ashvehicles/ashvehicles/aircraft/{aid}.json', encoding='utf-8') as f:
        roles = json.load(f).get('model', {}).get('bones', {})
    roles = {roles.get(k) for k in ('nose_gear', 'left_gear', 'right_gear')}
    with open(path, encoding='utf-8') as f:
        text = f.read()
    model = json.loads(text)
    hidden = set()
    for anim in model.get('animations', []):
        kind = anim['name'].rsplit('.', 1)[-1]
        if kind not in ('gear_up', 'gear_down'):
            continue
        end = float(anim['length'])
        keys = [(0.0, 1), (end - 0.05, 1), (end, 0)] if kind == 'gear_up' else [(0.0, 0), (0.05, 1), (end, 1)]
        for an in anim['animators'].values():
            name = an['name']
            leg = not re.search('hatch|door|^LGD', name, re.I) and (name in roles or re.search('gear|tyre', name, re.I))
            own = keys
            if not leg and any(k['channel'] == 'rotation' for k in an['keyframes']) and aid in imported:
                continue  # a hinged door closes flush with the skin
            if not leg and aid in imported:
                # dev/tool/import/build.py's doors are modelled open: they shrink away over the whole travel
                own = [(0.0, 1), (end, 0)] if kind == 'gear_up' else [(0.0, 0), (end, 1)]
            elif not leg and any(k['channel'] == 'scale' and not k['uuid'].startswith(anim['name']) for k in an['keyframes']):
                continue  # a door that already shrinks away keeps its own timing
            hidden.add(name)
            an['keyframes'] = [k for k in an['keyframes'] if k['channel'] != 'scale'] + [
                {'channel': 'scale', 'time': t, 'interpolation': 'linear', 'uuid': f'{anim["name"]}-{name}-s{i}',
                 'data_points': [{c: str(v) for c in 'xyz'}]} for i, (t, v) in enumerate(own)]
    if not hidden:
        continue
    pretty = '\n' in text.strip()
    with open(path, 'w', encoding='utf-8', newline='') as f:
        json.dump(model, f, ensure_ascii=False, **({'indent': '\t'} if pretty else {'separators': (',', ':')}))
    print(aid, sorted(hidden))
