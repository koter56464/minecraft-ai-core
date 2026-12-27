"""Index the existing natural GameTest result without weakening its success condition."""
from pathlib import Path
import collections
import json
import re
import sys


def analyze(log):
    lines = log.read_text(encoding="utf8",errors="replace").splitlines()
    start = next(i for i,s in enumerate(lines) if "goal_started target=minecraft:diamond_pickaxe count=1 steps=23 radius=48" in s)
    rows = []
    failures = collections.Counter()
    result = "INCOMPLETE"
    for i,line in enumerate(lines[start:],start+1):
        for tag in ("autonomy_pickup_observed item=minecraft:diamond ", "guard_mode=ACTIVE action=PROTECT_TOOL",
                    "mission_resumed","food_acquisition_started","food_acquisition_finished","goal_terminal",
                    "autonomy_craft_complete item=minecraft:diamond_pickaxe", "NATURAL_DIAMOND_PICKAXE_PASSED",
                    "NaturalDiamondPickaxeGameTest.java:37", "java.lang.AssertionError:"):
            if tag not in line:
                continue
            row = {"line":i, "event":tag}
            for key,pattern in (("food",r"foodLevel=(\d+)"), ("clean",r"cleanScore=(\d+)"),
                                ("reason",r"reason=([A-Z_]+)"), ("total",r"total=(\d+)")):
                match = re.search(pattern, line)
                if match:
                    row[key] = match[1]
            rows.append(row)
            if tag=="food_acquisition_finished" and "PATH_FAILED" in line:
                failures[row.get("reason","UNKNOWN")]+=1
            if tag=="NATURAL_DIAMOND_PICKAXE_PASSED":
                result="PASS"
            if "AssertionError" in tag or "GameTest.java" in tag:
                result="FAIL"
        if result=="PASS" or "NaturalDiamondPickaxeGameTest.java:" in line:
            break
    return dict(result=result, startLine=start+1, foodFailures=failures, timeline=rows)


if __name__=="__main__":
    report=analyze(Path(sys.argv[1]))
    print(json.dumps(report,indent=2))
    raise SystemExit(0 if report["result"]=="PASS" else 1)
