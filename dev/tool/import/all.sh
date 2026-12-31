# The whole import: definitions, then everything measured from the models. Run from the repository root
# (dev/tool/import/sizes.py first when a model changed).
set -e
ids=$(python -c "import json;print(' '.join(json.load(open('dev/tool/import/spec.json'))))" | tr -d '\r')
legs=$(python -c "import json;print(' '.join(k for k in json.load(open('dev/tool/import/spec.json')) if k not in ('ju_87d','mh_6','ch_47','cr_42','a_129')))" | tr -d '\r')
pylons=$(python -c "import json;print(' '.join(k for k,v in json.load(open('dev/tool/import/spec.json')).items() if v['update'] or v['pairs'] or v['centre'] or v['tips']))" | tr -d '\r')
python dev/tool/import/build.py
node dev/tool/import/boxes.js $ids
python dev/tool/pylons/apply_layouts.py --apply $pylons > /dev/null
python dev/tool/seats/place.py --apply $ids > /dev/null
python dev/tool/gear/solve.py --json dev/tool/import/gear.json $legs > /dev/null
python dev/tool/gear/apply.py dev/tool/import/gear.json > /dev/null
python dev/tool/import/gearhide.py
rm dev/tool/import/gear.json
python dev/tool/mfd/place.py --apply $ids
# the troop seats of the Chinook are no crew stations: no screens of their own
python - <<'P'
import json
p = 'common/src/main/resources/data/ashvehicles/ashvehicles/aircraft/ch_47.json'
d = json.load(open(p))
d['camera']['displays'] = [s for s in d['camera'].get('displays', []) if s.get('seat', 0) < 2]
json.dump(d, open(p, 'w', newline=chr(10)), indent=2)
P
