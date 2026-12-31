# Errors left if the client side is left out: the milestone before rendering. Run from the repo root.
import glob, re, sys
sys.argv = ["port.py", "neoforge26"]
sys.path.insert(0, "tool")
import port

staged = port.stage()
cp = open("neoforge26/build/compile-classpath.txt").read().splitlines()
cp += [p for p in glob.glob("neoforge26/build/moddev/artifacts/*.jar") if "sources" not in p]
ported = set(open("neoforge26/ported.txt").read().split())
server = [p for r, (p, module) in staged.items() if module == "own" or r in ported
          or not re.search(r"/mixin/|/loader/|/client/|/devtest/|/sable/|/jei/|AshVehiclesClient", r)]
code, err = port.compile_files(sorted(server), cp)
open("build/server-errors.txt", "w", encoding="utf-8").write(err)
print(len(server), "files,", sum(": error:" in line for line in err.splitlines()), "errors: build/server-errors.txt")
