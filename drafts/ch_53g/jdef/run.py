import sys, os, subprocess
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, 'F:/Java/AshVehicles/tool/ai/check')
import run_checks as RC
javac, java = RC.find_jdk()
cp = os.pathsep.join(RC.classpath())
out = os.path.join(HERE, 'classes'); os.makedirs(out, exist_ok=True)
r = subprocess.run([javac, '-J-Duser.language=en', '-proc:none', '-nowarn', '-encoding', 'UTF-8', '-d', out, '-cp', cp,
                    '-sourcepath', 'F:/Java/AshVehicles/src/main/java', '-implicit:class', os.path.join(HERE, 'DefCheck.java')])
if r.returncode: sys.exit('compile failed')
sys.exit(subprocess.run([java, '-cp', out + os.pathsep + cp, 'DefCheck'] + sys.argv[1:]).returncode)
