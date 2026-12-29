"""Compile BakeCheck against the game's classpath (as dev/tool/ai/check/run_checks.py builds it) and run it.

    python run.py file.bbmodel ...
"""
import sys, os, glob, subprocess
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, 'F:/Java/AshVehicles/tool/ai/check')
import run_checks as RC

javac, java = RC.find_jdk()
path = RC.classpath()
# the mod's own classes: compile BbModelFile from source so the check uses the working tree
src = 'F:/Java/AshVehicles/src/main/java/com/ashvehicles/client/model/bbmodel/BbModelFile.java'
out = os.path.join(HERE, 'classes')
os.makedirs(out, exist_ok=True)
cp = os.pathsep.join(path)
r = subprocess.run([javac, '-J-Duser.language=en', '-proc:none', '-nowarn', '-encoding', 'UTF-8', '-d', out, '-cp', cp,
                    src, os.path.join(HERE, 'BakeCheck.java')])
if r.returncode:
    sys.exit('compile failed')
r = subprocess.run([java, '-cp', out + os.pathsep + cp, 'BakeCheck'] + sys.argv[1:])
sys.exit(r.returncode)
