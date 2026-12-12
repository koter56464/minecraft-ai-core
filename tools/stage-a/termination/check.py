"""Launch a synthetic, isolated writer JVM, then verify its interrupted flight."""
from pathlib import Path
import json
import os
import subprocess
import sys
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import replay


def check(mod, gson, output):
    output.mkdir()
    cp = os.pathsep.join(map(str,[output,mod,gson]))
    subprocess.run(["javac","-proc:none","-cp",cp,"-d",str(output),
                    str(Path(__file__).with_name("InterruptedWriter.java"))],check=True,timeout=30)
    child=subprocess.run(["java","-cp",cp,"dev.mcaicore.fabric.InterruptedWriter",
                          "--disposable-child",str(output/"runs")],timeout=15)
    replay.check(child.returncode==29,"fixture did not reach termination")
    run, = (output/"runs").iterdir()
    manifest = replay.read(run)
    rows=list(replay.events(run,manifest))
    result=replay.summarize(run,manifest)
    replay.check([r["kind"] for r in rows]==["RunStarted","HumanOverride"],"unexpected sealed prefix")
    replay.check(not result["complete"] and result["unknownTail"] and (run/"3.jsonl.gz.partial").exists(),
                 "tail incorrectly trusted")
    return dict(exit=child.returncode,partial=True,**result)


if __name__=="__main__":
    print(json.dumps(check(*map(Path,sys.argv[1:])),indent=2))
