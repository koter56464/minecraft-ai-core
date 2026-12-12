"""Nearest-rank timing analysis of the audit agent and paired oak trials."""
import collections
import csv
import json
import math
from pathlib import Path
import random
import re
import statistics
import sys
import replay as reader


def profile(csv_path):
    methods = collections.defaultdict(list)
    with csv_path.open(encoding="utf8") as file:
        for record in csv.DictReader(file):
            methods[record["method"]].append(int(record["ns"]))
    return {k:reader.percentiles(v) for k,v in methods.items()}


def missions(trace, log):
    completed = re.findall(r"Native HOME mission passed task=(\S+) delta=(\d+)", log.read_text(encoding="utf8"))
    by_task = collections.defaultdict(list)
    for line in trace.read_text(encoding="utf8").splitlines():
        row=json.loads(line)
        by_task[row["task"]].append(row)
    reader.check(len(completed)==len(by_task)==4,"expected four original HOME test completions")
    result=[]
    for task,delta in completed:
        rows=by_task[task]
        reader.check(len(rows)>1 and all(b["tick"]==a["tick"]+1 for a,b in zip(rows,rows[1:])), "missing active tick")
        seconds=(rows[-1]["ns"]-rows[0]["ns"])/1e9
        stopped=sum(math.hypot(b["x"]-a["x"], b["z"]-a["z"])<.01 and not b["mining"]
                    for a,b in zip(rows,rows[1:]))
        result.append(dict(ticks=len(rows),seconds=seconds,logs=int(delta),logsPerMin=int(delta)*60/seconds,
                           stationary=stopped,manual=sum(r["human"] for r in rows),
                           meanFps=statistics.mean(r["fps"] for r in rows),
                           focus=sum(r.get("focus",False) for r in rows) if "focus" in rows[0] else None,
                           resolutions=sorted(set((r.get("width"),r.get("height")) for r in rows))))
    return result


def oak(path):
    trials=missions(path/"ticks.csv.jsonl",path/"client.log")
    data=dict(trials=trials, timing=profile(path/"ticks.csv"),
              video=(path/"video.txt").read_text().splitlines() if (path/"video.txt").exists() else [])
    if (path/"recordings").exists():
        runs=list((path/"recordings").iterdir())
        reader.check(len(runs)==1,"run isolation")
        run=runs[0]
        manifest=reader.read(run)
        summary=reader.summarize(run,manifest,path/"ticks.csv.calls")
        data["recorder"]={k:summary[k] for k in ("complete","queue","captureMs","snapshotMs","hooksMs",
                            "independent","policyChecks","issues","compressedBytes","unfinishedAttempts")}
        ledger=[]
        for m in summary["missions"].values():
            if m["leases"] and m["leases"][0][1]=="C4":
                ledger.append(dict(terminal=m["terminal"],verified=m["verifiedMining"].get("minecraft:oak_log",0),
                                   observed=m["inventoryDelta"].get("minecraft:oak_log",0),waits=m["waits"],
                                   idleTicks=sum(b-a+1 for a,b,_ in m["idle"]),
                                   unexplainedTicks=sum(b-a+1 for a,b,reason in m["idle"] if reason=="UNEXPLAINED")))
        data["ledger"]=ledger
        data["agrees"]=len(ledger)==4 and all(l["terminal"] and l["terminal"]["executor"]=="COMPLETED_CONFIRMED"
                    and l["observed"]==l["verified"]==t["logs"] for l,t in zip(ledger,trials))
    else:
        data["recorder"]=None
    return data


def paired(values):
    rng=random.Random(1729)
    boot=sorted(statistics.mean(rng.choices(values,k=len(values))) for _ in range(5000))
    return dict(n=len(values),mean=statistics.mean(values),bootstrap95=[boot[124],boot[4874]])


def series(root):
    runs={k:oak(root/k) for k in "A1 B1 B2 A2 A3 B3".split() if (root/k/"exit.txt").exists()}
    for k,data in runs.items():
        reader.check((data["recorder"] is None)==k.startswith("A"),"flag isolation")
    pairs=[(runs["A"+i],runs["B"+i]) for i in "123" if "A"+i in runs and "B"+i in runs]
    comparisons={}
    if pairs:
        for field in ("seconds","meanFps","logsPerMin"):
            comparisons[field]=paired([on[field]-off[field] for a,b in pairs for off,on in zip(a["trials"],b["trials"])])
        for method in ("MinecraftAiCoreClient.connectedTick","Minecraft.runTick"):
            comparisons[method]={q:paired([b["timing"][method][q]-a["timing"][method][q] for a,b in pairs])
                                 for q in ["p50","p95","p99","max"]}
    return dict(runs=runs,enabledMinusDisabled=comparisons)


if __name__=="__main__":
    print(json.dumps(series(Path(sys.argv[1])),indent=2))
