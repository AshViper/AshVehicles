"""Mix the tank reload parts for three eras from CC0 recordings in cc0/.

client/sound/ReloadSounds plays X.open on the shot, X.load half way through
the reload and X.close one second before the gun is ready, where X is the
vehicle's sound.reload. Nothing is time-stretched. This writes the nine clips,
their sounds.json entries and sound.reload into every tank (tree role armor
with a slow main gun), picked by tree rank.

Run it again after any vehicle build.py rewrites a tank definition.

Usage: python dev/tool/reload/era.py
"""

import array
import json
import os
import re
import subprocess

import build

HERE = os.path.dirname(os.path.abspath(__file__))
CC0 = os.path.join(HERE, 'cc0')
RECIPES = os.path.join(build.ROOT, 'common', 'src', 'main', 'resources', 'data', 'ashvehicles', 'recipe')
RATE = build.RATE
# the seating slam was too loud next to the other parts at full scale
LOAD_PEAK = 14500

CASING = '210102.mp3'
SHELL = '773860.mp3'
MORTAR = '854481.mp3'


def layer(name, at, gain=1.0, pitch=1.0, start=0.0, length=None):
    return (name, at, gain, pitch, start, length)


# era -> part -> layers. pitch below 1 makes a small object sound big.
CLIPS = {
    'ww2': {
        'open': [layer('lock_open_01.ogg', 0.0, 0.9, 0.7), layer('metal_slam_01.ogg', 0.15, 0.5, 0.8),
                 layer(SHELL, 0.45, 1.0, 0.5), layer(CASING, 0.75, 2.5, 0.55, 3.9, 1.1)],
        'load': [layer(MORTAR, 0.1, 1.0, 0.8),
                 layer('metal_slam_01.ogg', 0.45, 1.4, 0.55), layer('clank1.wav', 0.48, 0.5, 0.6)],
        'close': [layer('mechanical1.wav', 0.0, 0.6, 0.85), layer('metal_slam_01.ogg', 0.2, 1.0, 0.7)],
    },
    'coldwar': {
        'open': [layer('mechanical1.wav', 0.0, 0.8, 0.9), layer('metal_open_01.ogg', 0.1, 0.6, 0.9),
                 layer(SHELL, 0.35, 0.9, 0.65), layer(CASING, 0.65, 2.2, 0.7, 3.9, 1.1)],
        'load': [layer(MORTAR, 0.1, 1.0, 0.8),
                 layer('metal_slam_01.ogg', 0.45, 1.3, 0.7), layer('metal_hit_03.ogg', 0.48, 0.5, 0.7)],
        'close': [layer('clank1.wav', 0.0, 0.5, 0.9), layer('metal_close_01.ogg', 0.12, 1.0, 0.85)],
    },
    'modern': {
        # the case burns; only the stub base comes out, so it is light and short
        'open': [layer('mechanical2.wav', 0.0, 2.0), layer('metal_interaction2.wav', 0.15, 0.7),
                 layer(SHELL, 0.4, 0.7, 0.9)],
        'load': [layer('mechanical2.wav', 0.0, 1.2, 0.8), layer(MORTAR, 0.25, 1.0, 0.8),
                 layer('metal_slam_01.ogg', 0.6, 1.1, 0.75), layer('metal_close_01.ogg', 0.62, 0.7, 0.75)],
        'close': [layer('metal_button_press2.wav', 0.0, 0.8), layer('metal_close_01.ogg', 0.2, 0.9, 1.1)],
    },
}


def era(rank):
    return 'ww2' if rank == 1 else 'coldwar' if rank <= 3 else 'modern'


def read(name, pitch, start, length):
    """Mono samples at RATE with the pitch shifted by resampling."""
    raw = subprocess.run(['ffmpeg', '-v', 'error', '-i', os.path.join(CC0, name), '-ac', '1',
                          '-ar', str(int(RATE / pitch)), '-f', 's16le', '-'], check=True, capture_output=True).stdout
    samples = array.array('h', raw)
    rate = RATE / pitch
    end = len(samples) if length is None else int((start + length) * rate)
    return samples[int(start * rate):end]


def mix(layers, out_path, peak=29000):
    total = []
    for name, at, gain, pitch, start, length in layers:
        samples = read(name, pitch, start, length)
        assert samples, name
        offset = int(at * RATE)
        total.extend([0.0] * (offset + len(samples) - len(total)))
        for i, value in enumerate(samples):
            total[offset + i] += value * gain
    scale = peak / max(map(abs, total))
    pcm = array.array('h', (int(v * scale) for v in total)).tobytes()
    subprocess.run(['ffmpeg', '-v', 'error', '-y', '-f', 's16le', '-ar', str(RATE), '-ac', '1', '-i', '-',
                    '-c:a', 'libvorbis', '-q:a', '5', out_path], input=pcm, check=True)
    return len(total) / RATE


def register():
    with open(build.SOUNDS_JSON, encoding='utf-8') as f:
        text = f.read()
    text = re.sub(r'\n  "reload\.(ww2|coldwar|modern)\.[a-z]+": \{[^\n]*\n[^\n]*\},', '', text)
    block = ''.join('\n  "reload.%s.%s": { "subtitle": "subtitles.ashvehicles.reload",\n'
                    '    "sounds": ["ashvehicles:reload_%s_%s"] },' % (e, p, e, p)
                    for e, parts in CLIPS.items() for p in parts)
    anchor = re.search(r'  "reload\.default": \{[^\n]*\n[^\n]*\},', text)
    text = text[:anchor.end()] + block + text[anchor.end():]
    json.loads(text)
    with open(build.SOUNDS_JSON, 'w', encoding='utf-8', newline='') as f:
        f.write(text)


def assign():
    slow = build.guns()
    done = []
    folder = os.path.join(build.DEFS, 'vehicle')
    for file in sorted(os.listdir(folder)):
        name = file[:-len('.json')]
        path = os.path.join(folder, file)
        with open(path, encoding='utf-8', newline='') as f:
            text = f.read()
        gun = (json.loads(text).get('armament') or {}).get('main', '').split(':')[-1]
        recipe = os.path.join(RECIPES, file)
        if gun not in slow or not os.path.exists(recipe):
            continue
        with open(recipe, encoding='utf-8') as f:
            tree = json.load(f).get('tree') or {}
        if tree.get('role') != 'armor':
            continue
        value = '"reload": "ashvehicles:reload.%s"' % era(tree['rank'])
        if '"reload": "ashvehicles:reload.' in text:
            new = re.sub(r'"reload": "ashvehicles:reload\.\w+"', value, text)
        elif re.search(r'"sound"\s*:\s*\{\s*\}', text):
            new = re.sub(r'("sound"\s*:\s*)\{\s*\}', r'\1{ %s }' % value, text)
        elif re.search(r'"sound"\s*:\s*\{', text):
            new = re.sub(r'("sound"\s*:\s*\{)(\s*)', lambda m: m[1] + m[2] + value + ',' + (m[2] or ' '), text, count=1)
        else:
            newline = '\r\n' if '\r\n' in text else '\n'
            new = text.replace('{', '{%s  "sound": { %s },' % (newline, value), 1)
        assert json.loads(new)['sound']['reload'].endswith(era(tree['rank'])), name
        with open(path, 'w', encoding='utf-8', newline='') as f:
            f.write(new)
        done.append('%s:%s' % (name, era(tree['rank'])))
    return done


if __name__ == '__main__':
    for e, parts in CLIPS.items():
        for part, layers in parts.items():
            seconds = mix(layers, os.path.join(build.SOUNDS, 'reload_%s_%s.ogg' % (e, part)),
                          LOAD_PEAK if part == 'load' else 29000)
            # close is started one second before the gun is ready
            assert part != 'close' or seconds <= 1.2, (e, seconds)
            print(e, part, round(seconds, 2))
    register()
    print(*assign())
