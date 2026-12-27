"""Replay the three audit fixtures on fresh loopback-only Paper instances (Windows)."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess as sp
import time

TOOLS = Path(__file__).resolve().parent
SERVER = "2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364"
SCENARIOS = dict(PaperSmoke=None, PaperRollback="AuditDeny", PaperOther="AuditOther")


def setup(source, dest, plugin):
    dest.mkdir(parents=True, exist_ok=False)
    if "eula=true" not in (source/"eula.txt").read_text().splitlines():
        raise ValueError("Requires the existing EULA-accepted disposable audit lab")
    jar = source/"paper-curl.jar"
    if hashlib.sha256(jar.read_bytes()).hexdigest() != SERVER:
        raise ValueError("unexpected Paper artifact")
    for f in ("paper-curl.jar","eula.txt","whitelist.json"):
        shutil.copy(source/f, dest/f)
    if [u["name"] for u in json.loads((dest/"whitelist.json").read_text())] != ["Player0"]:
        raise ValueError("expected isolated Player0 allowlist")
    for d in ("cache","versions","libraries"):
        shutil.copytree(source/d, dest/d)
    (dest/"server.properties").write_text(
        "server-ip=127.0.0.1\nserver-port=25843\nonline-mode=false\nwhite-list=true\n"
        "enable-rcon=false\nenable-query=false\nmanagement-server-enabled=false\n"
        "level-seed=1729\nview-distance=6\nsimulation-distance=5\nspawn-protection=16\n")
    if plugin:
        classes = dest/"fixture"
        classes.mkdir()
        (dest/"plugins").mkdir()
        (classes/"plugin.yml").write_text(f"name: {plugin}\nversion: 1.0\nmain: lab.{plugin}\napi-version: '1.21'\n")
        cp = os.pathsep.join(str(p) for p in (dest/"libraries").rglob("*.jar"))
        sp.run(["javac","-proc:none","-cp",cp,"-d",classes,TOOLS/"paper"/(plugin+".java")],check=True)
        sp.run(["jar","cf",dest/"plugins"/(plugin+".jar"),"-C",classes,"."],check=True)


def run(case, root, source):
    dest = root/(case+"-server")
    setup(source, dest, SCENARIOS[case])
    with socket.socket() as test:
        test.bind(("127.0.0.1",25843))
    log = dest/"oracle.log"
    with log.open("w",encoding="utf8") as out:
        server = sp.Popen(["java","-Xmx1400M","-jar","paper-curl.jar","--nogui"],
                          cwd=dest,stdin=sp.PIPE,stdout=out,stderr=sp.STDOUT,text=True)
        def command(s):
            print(s,file=server.stdin,flush=True)
        try:
            deadline = time.monotonic()+120
            while "Done (" not in log.read_text(encoding="utf8",errors="replace"):
                if server.poll() is not None or time.monotonic()>deadline:
                    raise RuntimeError(f"server unavailable, inspect {log}")
                time.sleep(.5)
            command("forceload add -32 -32 32 32")
            time.sleep(5)
            command("kill @e[type=husk]")
            if server.poll() is not None:
                raise RuntimeError("local lab stopped")
            client = sp.Popen(["pwsh","-NoProfile","-File",TOOLS/"run.ps1","-Label",case,
                               "-Evidence",root,"-Cases",case],env=dict(os.environ,LAB_PAPER=str(dest)))
            deadline = time.monotonic()+260
            while client.poll() is None and server.poll() is None and time.monotonic()<deadline:
                for signal in ("prepare","spawn","allow"):
                    file = dest/signal
                    if not file.exists():
                        continue
                    file.unlink()
                    if signal=="prepare":
                        cmds=["difficulty normal","gamerule minecraft:spawn_mobs false","gamemode survival @a",
                              "fill -18 179 -18 18 182 18 air"]
                        if case=="PaperSmoke":
                            cmds+=["fill -3 179 -3 3 179 3 obsidian","tp @a 0.5 180 0.5",
                                   "item replace entity @a hotbar.2 with diamond_sword"]
                        else:
                            cmds+=["fill -10 179 -10 10 179 10 stone","tp @a 0.5 180 0.5","clear @a",
                                   "item replace entity @a hotbar.2 with diamond_axe","setblock 2 180 0 oak_log"]
                        for cmd in cmds:
                            command(cmd)
                    elif signal=="spawn":
                        command("summon minecraft:husk 2.5 180 0.5 {NoAI:1b,Invulnerable:1b,PersistenceRequired:1b}")
                    else:
                        command("data merge entity @e[type=husk,limit=1] {Invulnerable:0b}")
                time.sleep(.05)
            result=client.wait(timeout=30)
            print(case,result,flush=True)
            return result
        finally:
            if server.poll() is None:
                command("stop")
                try:
                    server.wait(timeout=60)
                except sp.TimeoutExpired:
                    server.terminate()
                    server.wait(timeout=20)


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("audit_paper", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--case",choices=SCENARIOS)
    args=parser.parse_args()
    results=[run(c,args.output.resolve(),args.audit_paper.resolve()) for c in ([args.case] if args.case else SCENARIOS)]
    raise SystemExit(int(any(results)))
