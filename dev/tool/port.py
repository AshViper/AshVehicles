#!/usr/bin/env python3
"""Which NeoForge 1.21.1 sources already compile for another version, and what still stops the rest.

    gradlew :<forge|neoforge26>:writeClasspath :<forge|neoforge26>:createMinecraftArtifacts
    python dev/tool/port.py <forge|neoforge26>     # rewrites <target>/ported.txt, prints the error summary

Applies <target>/rewrites.txt to common/ and neoforge/, lets <target>/overrides replace whole files, and
drops files with errors until javac accepts the rest (<target>/src is always compiled). The full error list is
left in build/<target>-port/errors.txt.
"""
import collections, glob, os, re, shutil, subprocess, sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
TARGET = sys.argv[1] if len(sys.argv) > 1 else "forge"
# 26.1 cannot take all of common/ either, so its list names those files too.
PORTED = ("neoforge", "override") + (("common",) if TARGET == "neoforge26" else ())
JDK = {"forge": "17", "neoforge26": "25"}[TARGET]
OUT = os.path.join(ROOT, "build", TARGET + "-port")


def javac():
    for base in (os.environ.get("JAVA%s_HOME" % JDK), *glob.glob("C:/Program Files/Eclipse Adoptium/jdk-%s*" % JDK),
                 *glob.glob(os.path.expanduser("~/.gradle/jdks/*-%s-*" % JDK)),
                 *glob.glob(os.path.expanduser("~/.jdks/*%s*" % JDK)), *glob.glob("/usr/lib/jvm/*%s*" % JDK)):
        if base and os.path.isdir(os.path.join(base, "bin")):
            return os.path.join(base, "bin", "javac")
    sys.exit("no JDK %s found (set JAVA%s_HOME)" % (JDK, JDK))


def rules():
    with open(os.path.join(ROOT, TARGET, "rewrites.txt"), encoding="utf-8") as f:
        for line in f.read().splitlines():
            if " => " in line and not line.startswith("#"):
                pattern, to = line.split(" => ", 1)
                yield re.compile(pattern, re.M), re.sub(r"\$(\d)", r"\\\1", to)


def stage():
    """rel path -> (staged file, module it came from)"""
    shutil.rmtree(OUT, ignore_errors=True)
    applied = list(rules())
    staged = {}
    for module, path_parts in (("neoforge", ("neoforge", "src", "main", "java")),  # later wins
                               ("common", ("common", "src", "main", "java")),
                               ("override", (TARGET, "overrides")),
                               ("own", (TARGET, "src", "main", "java"))):
        root = os.path.join(ROOT, *path_parts)
        for path in glob.glob(os.path.join(root, "**", "*.java"), recursive=True):
            rel = os.path.relpath(path, root).replace(os.sep, "/")
            with open(path, encoding="utf-8") as f:
                text = f.read()
            for pattern, to in (applied if module != "own" else []):  # <target>/src is written for it already
                text = pattern.sub(to, text)
            target = os.path.join(OUT, "src", rel)
            os.makedirs(os.path.dirname(target), exist_ok=True)
            with open(target, "w", encoding="utf-8") as f:
                f.write(text)
            staged[rel] = (target, module)
    return staged


def compile_files(files, classpath):
    quoted = lambda s: '"' + s.replace("\\", "/") + '"'
    args = os.path.join(OUT, "javac.args")
    with open(args, "w", encoding="utf-8") as f:
        f.write("\n".join(["-proc:none", "-nowarn", "-encoding", "UTF-8", "-Xmaxerrs", "100000",
                           "-XDshould-stop.at=FLOW", "-d", quoted(os.path.join(OUT, "classes")),
                           "-cp", quoted(os.pathsep.join(classpath))] + [quoted(s) for s in files]))
    run = subprocess.run([javac(), "-J-Duser.language=en", "@" + args], capture_output=True, cwd=OUT)
    return run.returncode, run.stderr.decode(errors="replace")


def main():
    listing = os.path.join(ROOT, TARGET, "build", "compile-classpath.txt")
    if not os.path.exists(listing):
        sys.exit("run: gradlew :%s:writeClasspath :%s:createMinecraftArtifacts" % (TARGET, TARGET))
    with open(listing, encoding="utf-8") as f:
        classpath = f.read().splitlines()
    classpath += [p for p in glob.glob(os.path.join(ROOT, TARGET, "build", "moddev", "artifacts", "*.jar"))
                  if "sources" not in p and "client-extra" not in p]

    staged = stage()
    wanted = {rel: path for rel, (path, _) in staged.items() if "/mixin/" not in rel and "/loader/" not in rel}
    first_errors = None
    while True:
        code, errors = compile_files(sorted(wanted.values()), classpath)
        first_errors = first_errors if first_errors is not None else errors
        if code == 0:
            break
        bad = {os.path.normcase(os.path.abspath(p)) for p in re.findall(r"^(.+?\.java):\d+: error:", errors, re.M)}
        kept = {rel: p for rel, p in wanted.items() if os.path.normcase(os.path.abspath(p)) not in bad}
        if len(kept) == len(wanted):
            sys.exit(errors[:3000])
        # Gradle always compiles <target>/src, so an error there breaks the build rather than skipping a file.
        own = [rel for rel in wanted if rel not in kept and staged[rel][1] == "own"]
        if own:
            sys.exit("errors in the target's own src: %s\n%s" % (", ".join(own),
                     "\n".join(l for l in errors.splitlines() if "error:" in l and own[0].split("/")[-1] in l)))
        wanted = kept

    ported = sorted(rel for rel in wanted if staged[rel][1] in PORTED)
    with open(os.path.join(ROOT, TARGET, "ported.txt"), "w", encoding="utf-8", newline="\n") as f:
        f.write("".join(rel + "\n" for rel in ported))
    with open(os.path.join(OUT, "errors.txt"), "w", encoding="utf-8") as f:
        f.write(first_errors)

    total = sum(1 for _, module in staged.values() if module in PORTED)
    found = re.findall(r"error: (.*)(?:\n(?!\S+\.java:).*){0,3}?(?:\n\s+symbol:\s+(.*))?$", first_errors, re.M)
    print("ported %d / %d NeoForge files, %d errors" % (len(ported), total, len(found)))
    for (message, symbol), count in collections.Counter((m.strip(), s.strip()) for m, s in found).most_common(30):
        print("%5d  %s  %s" % (count, message, symbol))


if __name__ == "__main__":
    main()
