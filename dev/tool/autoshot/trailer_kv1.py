"""game0-2.mp4 と曲から KV-1 のトレーラーを組む。 usage: python dev/tool/autoshot/trailer_kv1.py <素材dir> <曲> <曲の開始秒>"""
import glob, json, os, re, subprocess, sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ff = glob.glob(os.environ["LOCALAPPDATA"] + "/Microsoft/WinGet/Packages/Gyan.FFmpeg*/ffmpeg-9.1*/bin/ffmpeg.exe")[0]
d, song, song_at = Path(sys.argv[1]), sys.argv[2], sys.argv[3]
A = Path("common/src/main/resources/assets/ashvehicles")

def text(name, title, sub="", black=False, size=150, y=520):
    img = Image.new("RGBA", (1920, 1080), (0, 0, 0, 255 if black else 0))
    g = ImageDraw.Draw(img)
    font = lambda s: ImageFont.truetype("C:/Windows/Fonts/yumindb.ttf", s)
    g.text((960, y), title, font=font(size), fill="white", anchor="mm", stroke_width=0 if black else 6, stroke_fill="black")
    if sub:
        g.text((960, y + size * 0.65), sub, font=font(54), fill=(255, 215, 130), anchor="mm", stroke_width=4, stroke_fill="black")
    img.save(d / name)

text("t1.png", "鋼鉄の巨人", black=True, size=120)
text("t2.png", "装甲、100mm", black=True, size=120)
text("t3.png", "撃て。", black=True, size=170)
text("t4.png", "KV-1", "AshVehicles", size=200, y=260)

# 発射時刻は台本のログから（game1 の頭 = "rec game1" の行）
log = Path("neoforge/run/autoshot/logs/latest.log").read_text(encoding="utf-8", errors="replace")
def stamps(step):
    return [int(h) * 3600 + int(m) * 60 + float(s) for h, m, s in
            re.findall(r"(\d\d):(\d\d):(\d\d\.\d+)\].*\[autoshot\] > " + step, log)]
shot1, shot2 = (s - stamps("rec game1")[0] for s in stamps("down key.attack"))
boom = stamps("/damage")[0] - stamps("rec game2")[0]

# (素材 or 黒地の文字, 開始秒, 長さ, 重ねる文字, 効果音の時刻=カット内の秒)
cuts = [("t1.png", 0, 1.6, None, None),
        (0, 0.6, 2.2, None, None),
        (0, 6.6, 1.8, None, None),
        ("t2.png", 0, 1.2, None, None),
        (1, 2.0, 1.8, None, None),
        (1, 4.6, 1.8, None, None),
        ("t3.png", 0, 0.9, None, None),
        (1, shot1 - 0.5, 2.0, None, 0.5),
        (1, shot2 - 0.4, 1.8, None, 0.4),
        (2, boom - 1.0, 4.6, None, 1.0),
        (0, 3.0, 4.0, "t4.png", None)]
args, graph, hits, t = [], [], [], 0.0
n = 0
for i, (src, start, length, over, hit) in enumerate(cuts):
    if isinstance(src, str):
        args += ["-loop", "1", "-framerate", "60", "-t", str(length), "-i", str(d / src)]
        graph.append(f"[{n}:v]format=yuv420p,setsar=1,fade=in:d=0.25[v{i}]")
        n += 1
    else:
        args += ["-ss", f"{max(start, 0):.3f}", "-t", str(length), "-i", str(d / f"game{src}.mp4")]
        chain = f"[{n}:v]scale=1920:1080,setsar=1,drawbox=y=0:h=110:color=black:t=fill,drawbox=y=ih-110:h=110:color=black:t=fill"
        n += 1
        if over:
            args += ["-i", str(d / over)]
            chain += f"[b{i}];[b{i}][{n}:v]overlay"
            n += 1
        graph.append(chain + f",fps=60,format=yuv420p,setpts=PTS-STARTPTS,fade=in:d=0.15:color=white[v{i}]")
    if hit is not None:
        hits.append((int((t + hit) * 1000), src == 2))
    t += length

sounds = json.loads((A / "sounds.json").read_text(encoding="utf-8"))
def sound(event):
    s = sounds[event]["sounds"][0]
    return str(A / "sounds" / ((s["name"] if isinstance(s, dict) else s).split(":")[-1] + ".ogg"))
explosion = next((k for k in sounds if "explosion" in k), "weapon.tank")

args += ["-ss", song_at, "-i", song]
music = n
n += 1
graph.append("".join(f"[v{i}]" for i in range(len(cuts))) + f"concat=n={len(cuts)}:v=1,fade=out:st={t-1}:d=1[v]")
graph.append(f"[{music}:a]atrim=0:{t},aresample=48000,volume=0.85,afade=in:d=0.4,afade=out:st={t-2}:d=2[m]")
for i, (ms, is_boom) in enumerate(hits):
    args += ["-i", sound(explosion if is_boom else "weapon.tank")]
    graph.append(f"[{n}:a]aresample=48000,aformat=channel_layouts=stereo,adelay={ms}:all=1,volume={1.6 if is_boom else 1.2}[s{i}]")
    n += 1
graph.append("[m]" + "".join(f"[s{i}]" for i in range(len(hits))) + f"amix=inputs={len(hits)+1}:duration=first:normalize=0,alimiter=limit=0.95[a]")
out = d / "kv1_trailer.mp4"
subprocess.run([ff, "-y", "-loglevel", "error", *args, "-filter_complex", ";".join(graph), "-map", "[v]", "-map", "[a]",
                "-c:v", "libx264", "-crf", "19", "-c:a", "aac", "-b:a", "192k", str(out)], check=True)
subprocess.run([ff, "-y", "-loglevel", "error", "-i", str(out), "-vf", "fps=1/1.3,scale=384:-1,tile=4x5", "-frames:v", "1", str(d / "final.jpg")], check=True)
print(out, round(t, 1), explosion, hits)
