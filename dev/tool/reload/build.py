"""Fit the main-gun reload recording to each gun's reload time.

The game starts the reload sound on the tick a main gun fires
(client/sound/ReloadSounds), and the recording is meant to last exactly as
long as the reload does: the work is heard from the shot to the moment the
gun is ready. Reload times differ by gun -- 6.65 s for the 120 mm, 7.7 s for
the 125 mm, 16.65 s for the 28 cm -- while the recording has one length, so
this script makes one copy per gun, stretched in time with the pitch kept
(ffmpeg's rubberband filter), and points weapon.<gun>.reload at it. That
event is already in ReloadSounds' lookup chain, ahead of reload.default.

What it reads:
  * dev/tool/reload/source.ogg -- the recording as it was handed over. Kept
    untouched so every copy is made from the original, never from a copy.
  * the vehicle and weapon definitions, to find which guns reload (the same
    rule as ReloadSounds.loads: main gun, not hull.crewed, reload of at
    least 40 ticks) and how long the reload is (BuiltInGun.ticksFor:
    round(20 / rounds_per_second) ticks).

What it writes:
  * sounds/breechsound.ogg -- the source in mono, unstretched: the
    reload.default fallback for anything without its own copy.
  * sounds/reload_<gun>.ogg -- one per gun, mono, exactly the reload long.
  * sounds.json -- a weapon.<gun>.reload entry per gun. Entries it made
    before are removed first, so a gun that no longer qualifies drops out.

Everything is mono because Minecraft does not attenuate or place a stereo
sound: another tank's reload would play as if inside your own turret.

Run it again whenever a main gun's rounds_per_second changes, or a new
vehicle with a slow main gun is added.

Usage: python dev/tool/reload/build.py [--missing]
"""

import glob
import json
import math
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
SOURCE = os.path.join(ROOT, 'dev', 'tool', 'reload', 'source.ogg')
DEFS = os.path.join(ROOT, 'common', 'src', 'main', 'resources', 'data', 'ashvehicles', 'ashvehicles')
ASSETS = os.path.join(ROOT, 'common', 'src', 'main', 'resources', 'assets', 'ashvehicles')
SOUNDS = os.path.join(ASSETS, 'sounds')
SOUNDS_JSON = os.path.join(ASSETS, 'sounds.json')

RATE = 48000
# ReloadSounds.MIN_RELOAD_TICKS
MIN_RELOAD_TICKS = 40


def java_round(x):
    """Math.round: half up, not Python's half to even."""
    return int(math.floor(x + 0.5))


def reload_ticks(rps):
    """BuiltInGun.ticksFor."""
    return 1 if rps <= 0 else max(1, java_round(20.0 / rps))


def guns():
    """Main guns that get a reload sound, with their reload time in ticks."""
    found = {}
    for path in sorted(glob.glob(os.path.join(DEFS, 'vehicle', '*.json'))):
        with open(path, encoding='utf-8') as f:
            vehicle = json.load(f)
        main = (vehicle.get('armament') or {}).get('main')
        if not main or (vehicle.get('hull') or {}).get('crewed', False):
            continue
        namespace, _, name = main.rpartition(':')
        if namespace not in ('', 'ashvehicles'):
            continue
        with open(os.path.join(DEFS, 'weapon', name + '.json'), encoding='utf-8') as f:
            weapon = json.load(f)
        ticks = reload_ticks((weapon.get('firing') or {}).get('rounds_per_second', 0.0))
        if ticks >= MIN_RELOAD_TICKS:
            found[name] = ticks
    return found


def duration(path):
    out = subprocess.run(['ffprobe', '-v', 'error', '-show_entries', 'format=duration',
                          '-of', 'default=nw=1:nk=1', path],
                         check=True, capture_output=True, text=True).stdout
    return float(out.strip())


def encode(target_seconds, out_path, source_seconds):
    """Mono, stretched to target_seconds (pitch kept), cut or padded to the exact sample."""
    samples = int(round(target_seconds * RATE))
    chain = ['aformat=channel_layouts=mono', 'aresample=%d' % RATE]
    if target_seconds is not None and abs(target_seconds - source_seconds) > 1e-3:
        tempo = source_seconds / target_seconds
        if b'rubberband' in subprocess.run(['ffmpeg', '-v', 'quiet', '-filters'], capture_output=True).stdout:
            chain.append('rubberband=tempo=%.6f:pitchq=quality:transients=crisp' % tempo)
        else:  # atempo takes 0.5 and up per step, so slow reloads chain it
            while tempo < 0.5:
                chain.append('atempo=0.5')
                tempo /= 0.5
            chain.append('atempo=%.6f' % tempo)
    chain += ['apad', 'atrim=end_sample=%d' % samples]
    subprocess.run(['ffmpeg', '-v', 'error', '-y', '-i', SOURCE, '-af', ','.join(chain),
                    '-c:a', 'libvorbis', '-q:a', '6', out_path], check=True)


def entry_name(gun):
    return 'weapon.%s.reload' % gun


def rewrite_sounds_json(names):
    with open(SOUNDS_JSON, encoding='utf-8') as f:
        text = f.read()
    # drop entries this script wrote before (two lines each)
    text = re.sub(r'\n  "weapon\.[a-z0-9_]+\.reload": \{[^\n]*\n[^\n]*\},', '', text)
    anchor = re.search(r'  "reload\.default": \{[^\n]*\n[^\n]*\},', text)
    if not anchor:
        raise SystemExit('sounds.json has no reload.default entry to put the copies after')
    block = ''.join('\n  "%s": { "subtitle": "subtitles.ashvehicles.reload",\n    "sounds": ["ashvehicles:reload_%s"] },'
                    % (entry_name(gun), gun) for gun in names)
    text = text[:anchor.end()] + block + text[anchor.end():]
    json.loads(text)
    with open(SOUNDS_JSON, 'w', encoding='utf-8', newline='') as f:
        f.write(text)


def main():
    source_seconds = duration(SOURCE)
    # --missing keeps the recordings already there and only writes the new guns'.
    missing = '--missing' in sys.argv
    if not missing:
        encode(source_seconds, os.path.join(SOUNDS, 'breechsound.ogg'), source_seconds)
    print('%-16s %6.2f s  (reload.default, unstretched)' % ('breechsound', source_seconds))

    found = guns()
    for old in glob.glob(os.path.join(SOUNDS, 'reload_*.ogg')):
        if os.path.basename(old)[len('reload_'):-len('.ogg')] not in found:
            os.remove(old)
    for gun, ticks in sorted(found.items()):
        seconds = ticks / 20.0
        out = os.path.join(SOUNDS, 'reload_%s.ogg' % gun)
        if missing and os.path.exists(out):
            continue
        encode(seconds, out, source_seconds)
        print('%-16s %6.2f s  (%d ticks, x%.2f)  -> %.3f s'
              % (gun, seconds, ticks, seconds / source_seconds, duration(out)))
    rewrite_sounds_json(sorted(found))


if __name__ == '__main__':
    main()
