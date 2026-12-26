"""Lay the MFDs of machines whose committed screens sat on the old panel afresh on the template's screen cubes,
with dev/tool/mfd/place.py's own build and splice (the tool keeps a file's committed screens, so they go first).

    python remfd.py OUTDIR id ...     /     python remfd.py --apply id ...
"""
import sys, os, json
sys.path.insert(0, 'F:/Java/AshVehicles/tool/mfd')
import place as MP

args = sys.argv[1:]
apply = args[0] == '--apply'
for aid in args[1:]:
    path = os.path.join(MP.ROOT, aid + '.json')
    text = MP.without(MP.source(aid), 'displays')
    d = json.loads(text)
    displays, gc, notes = MP.build(aid, d)
    new = MP.splice(text, displays, gc)
    after = json.loads(new)
    assert MP.without_screens(after) == MP.without_screens(json.load(open(path, encoding='utf-8')))
    print(f'== {aid}: {len(displays)} screens', *notes, sep='\n  ')
    for s in displays:
        print('   ', s.get('seat', '-'), s['page'], [round(v, 3) for v in s['pos']], 'support', round(s['support'], 2), 'buttons', len(s['buttons']))
    if apply:
        MP.write_beside(path, new)
    else:
        os.makedirs(args[0], exist_ok=True)
        open(os.path.join(args[0], aid + '.json'), 'w', encoding='utf-8', newline='\n').write(new)
