"""Make the track loop from source.mp3 (CC0, https://freesound.org/s/849062/, hq preview).

The tail is cross-faded into the head so it loops, and the length is a
multiple of 256 samples so Vorbis adds no gap at the seam.

Usage: python dev/tool/tracks/build.py
"""

import array
import os
import subprocess

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, '..', '..', '..', 'common', 'src', 'main', 'resources', 'assets', 'ashvehicles',
                   'sounds', 'tracksound.ogg')
RATE = 48000
FADE = RATE * 3 // 10

raw = subprocess.run(['ffmpeg', '-v', 'error', '-i', os.path.join(HERE, 'source.mp3'), '-ac', '1', '-ar', str(RATE),
                      '-f', 's16le', '-'], check=True, capture_output=True).stdout
samples = array.array('h', raw)
length = (len(samples) - FADE) // 256 * 256
loop = [float(v) for v in samples[:length]]
for i in range(FADE):
    t = i / FADE
    # equal power: the two halves are unrelated noise
    loop[i] = loop[i] * t ** 0.5 + samples[length + i] * (1 - t) ** 0.5
scale = 24000 / max(map(abs, loop))
subprocess.run(['ffmpeg', '-v', 'error', '-y', '-f', 's16le', '-ar', str(RATE), '-ac', '1', '-i', '-',
                '-c:a', 'libvorbis', '-q:a', '6', OUT],
               input=array.array('h', (int(v * scale) for v in loop)).tobytes(), check=True)
print(length / RATE, 's')
