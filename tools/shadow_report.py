"""Neon §8.4 diagnostics from Test Controller ZIPs. Never grants an activation."""
import argparse
import collections
import gzip
import json
import math
import statistics
import zipfile


def read_events(paths):
    rows = {}
    attempts = {}
    for path in paths:
        with zipfile.ZipFile(path) as archive:
            for name in archive.namelist():
                if name.endswith("/attempt.json"):
                    a = json.loads(archive.read(name))
                    attempts[a["id"]] = a
                # Notes and next attempts can contain overlapping pre-roll.
                if "/flight/" not in name or not name.endswith(".jsonl.gz"):
                    continue
                with archive.open(name) as src, gzip.GzipFile(fileobj=src) as data:
                    for raw in data:
                        e = json.loads(raw)
                        rows[e["runId"], e["seq"]] = e
    return [rows[k] for k in sorted(rows)], list(attempts.values())


def quantiles(rows, key="elapsedUs"):
    values = sorted(x[key] for x in rows if x.get(key) is not None)
    if not values:
        return None
    return {f"p{q}": values[math.ceil(q * len(values) / 100) - 1] for q in (50, 95, 99)}


def summarize(events, attempts):
    nav, combat, routes, windows = [], [], [], []
    goals, forecasts = {}, {}
    held = False
    during_hold = 0
    yields = errors = gaps = 0
    for e in events:
        k, p = e["kind"], e["payload"]
        key = e["runId"], p.get("controlEpoch")
        if k == "shadow.yield":
            yields += 1
            during_hold += p["ops"]
            held = key
        if k == "shadow.error":
            errors += 1
        if k == "RecordingGap":
            gaps += 1
        if k.endswith(".prediction") and (held == key or e.get("scope", {}).get("owner") == "HUMAN"):
            during_hold += 1
        if k == "shadow.m2.prediction":
            goals[key, p["goalId"]] = p
            nav.append(p)
        if k == "shadow.m2.baritone_outcome":
            pred = goals.pop((key, p["goalId"]), None)
            if pred:
                routes.append((pred, p))
        if k == "shadow.m3.prediction":
            forecasts[key, p["predictionId"]] = p
            combat.append(p)
        if k == "shadow.m3.outcome":
            pred = forecasts.pop((key, p["predictionId"]), None)
            if pred:
                windows.append((pred, p))
    matched = [(a, b) for a, b in windows if b["actionMatchedShadow"] and b["complete"] and a["feasible"]]
    under = sum(b["actualTotalDmg"] > a["predWorstDmg"] + 1 for a, b in matched)
    false = sum(a["verdict"] == "UNREACHABLE" and b["goalReached"] for a, b in routes)
    core = [p["blastCoreUs"] for p in combat if p.get("blastCoreUs") is not None]
    return {
        "activation": "LOCKED",
        "attempts": len(attempts),
        "trials": collections.Counter(a["scenario"] for a in attempts),
        "deaths": [a["scenario"] for a in attempts if a.get("reason") == "PLAYER_DIED"],
        "capture": {"gaps": gaps, "dropped": sum(a.get("eventsDropped", 0) for a in attempts),
                    "errors": errors, "yieldTransitions": yields, "humanPredictionOrOps": during_hold},
        "m2": {
            "predictions": len(nav), "paired": len(routes), "falseUnreachable": false,
            "reached": sum(b["goalReached"] for _, b in routes),
            "verdicts": collections.Counter(p["verdict"] for p in nav),
            "profiles": collections.Counter(p["profileId"] for p in nav),
            "causes": collections.Counter(p["incompletenessCause"] for p in nav if p["verdict"] == "UNKNOWN"),
            "reachableNoPath": sum(a["verdict"] == "REACHABLE" and b["baritoneStatus"] == "NO_PATH" for a, b in routes),
            "elapsedUs": quantiles(nav), "moves": collections.Counter(b["baritoneMovesUsed"] for _, b in routes)
        },
        "m3": {
            "calls": len(combat), "windows": len(windows), "matched": len(matched),
            "matchedActions": collections.Counter(a["recommendedAction"] for a, _ in matched),
            "underestimated": under, "rate": under / len(matched) if matched else None,
            "unexpectedFatalMatched": sum(b["playerDied"] and a["predWorstDmg"] < a["hp"] - 4 for a, b in matched),
            "mae": statistics.mean(abs(a["predExpDmg"] - b["actualTotalDmg"]) for a, b in matched) if matched else None,
            "abstained": sum(p["budgetExhausted"] for p in combat),
            "expiredRecommendations": sum(p["budgetExhausted"] and p["feasible"] for p in combat),
            "elapsedUs": quantiles(combat), "worldLookupUs": quantiles(combat,"worldLookupUs"),
            "blastCoreUs": quantiles(combat,"blastCoreUs"),
            "blastMeasured": len(core), "blastWithin850": sum(t <= 850 for t in core),
            "feasibleProtectedRisk": sum(p["feasible"] and p.get("predProtectedRisk", False) for p in combat)
        },
        "limits": "Windows are not independent encounters. Protection, movement parity, physical input and replay require separate review."
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("zip", nargs="+")
    print(json.dumps(summarize(*read_events(parser.parse_args().zip)), indent=2))

