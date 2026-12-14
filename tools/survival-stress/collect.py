"""Build comparable benchmark rows from exact GameTest markers and sealed FlightJournal segments."""
import argparse
import collections
import csv
import json
import math
from pathlib import Path
import re
import sys
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "stage-a"))
import replay

START_DONE = re.compile(r"MCAICORE_TEST (START|DONE) ([\w.]+)")
SAMPLE = re.compile(r"STRESS_SAMPLE (\d+) (\w+) (\{.*\})")
INJECT = re.compile(r"STRESS_INJECT scenario=(\w+) tick=(\d+) epoch=(\d+) task=(\S+)")
NATURAL = re.compile(r"NATURAL_FIXTURE .*ordinary=(\w+) seed=(-?\d+) start=(.*?) mode=")
RESULT = re.compile(
    r"NATURAL_SERVER elapsed=(\d+) pos=(.*?) home=(.*?) onGround=(\w+) alive=(\w+) "
    r"ironPicks=(\d+) diamondPicks=(\d+) rawIron=(\d+) diamonds=(\d+) food=(\d+) outcome=(\w+)"
)
PROGRESS = re.compile(r"NATURAL_PROGRESS elapsed=(\d+).*reason=([\w]+)\]")
PROGRESS_TICK = re.compile(r"NATURAL_PROGRESS elapsed=(\d+)")

def decode_at(line, marker):
    tail = line.split(marker, 1)
    return json.loads(tail[1]) if len(tail) == 2 else None

def quantile(values, q):
    data = sorted(values)
    return data[math.ceil(q * len(data)) - 1] if data else None

def segments(path):
    manifest = replay.read(path)
    rows = list(replay.events(path, manifest))
    largest = max((x["size"] for x in manifest["segments"]), default=0)
    return rows, {
        "closed": manifest["closed"], "segments": len(manifest["segments"]),
        "dropped": manifest.get("dropped"), "highEvents": manifest.get("highEvents"),
        "highBytes": manifest.get("highBytes"), "largestSegmentBytes": largest,
        "failure": manifest.get("failure"), "events": len(rows),
    }

def shadow_runs(output, suite_rows):
    results = {}
    for mode, stem in (("SHADOW", "Shadow-on"), ("OFF", "Shadow-off")):
        report = output / f"{stem}.json"
        archive = output / f"{stem}.zip"
        if not report.exists() or not archive.exists():
            continue
        result = json.loads(report.read_text(encoding="utf-8-sig"))
        results[mode] = result
        for module, count in (("m2", "predictions"), ("m3", "calls")):
            stats = result[module]
            times = stats["elapsedUs"]
            suite_rows.append({
                "run": stem, "test": module.upper(), "verdict": mode,
                "shadow_samples": stats[count],
                "shadow_p99_ms": times["p99"] / 1000 if times else None,
            })
        with zipfile.ZipFile(archive) as evidence:
            for name in evidence.namelist():
                if not name.endswith("/attempt.json"):
                    continue
                attempt = json.loads(evidence.read(name))
                if attempt["scenario"] != "NAV/PARKOUR":
                    continue
                prefix = name.removesuffix("attempt.json")
                nav = json.loads(evidence.read(prefix + "navigation.json"))
                frames = nav["frames"]
                takeoff = next((i for i in range(1, len(frames))
                                if frames[i - 1]["ground"] and not frames[i]["ground"]), None)
                before = [] if takeoff is None else frames[max(0, takeoff - 3):takeoff]
                speed = [round(math.hypot(frame["vel"][0], frame["vel"][2]), 5) for frame in before]
                suite_rows.append({
                    "run": stem, "test": "NAV/PARKOUR", "verdict": attempt["automatic"],
                    "attempt_id": attempt["id"], "elapsed_ticks": nav["frameCount"],
                    "takeoff_frame": frames[takeoff]["t"] if takeoff is not None else None,
                    "pre_jump_velocity_blocks_per_tick": "/".join(map(str, speed)),
                    "geometry_sha256": nav["geometrySha256"],
                })
    return results

def main(output):
    suite_rows, evidence_rows, issues = [], [], []
    for path in sorted(output.glob("*/worker-*/client.log")):
        worker = path.parent
        name = path.parents[1].name
        summary_file = path.parents[1] / "summary.json"
        summary = json.loads(summary_file.read_text(encoding="utf-8-sig")) if summary_file.exists() else {}
        entry = next((r for r in summary.get("workerResults", []) if f'worker-{r["worker"]}' == worker.name), {})
        manifests = sorted(worker.glob("run/mcaicore-flight/*/manifest.json"))
        journal, integrity = [], []
        for m in manifests:
            try:
                seq, state = segments(m.parent)
                journal.extend(seq)
                integrity.append(state)
            except (OSError, ValueError, KeyError) as error:
                issues.append({"file": str(m.relative_to(output)), "error": str(error)})
        world_index = collections.defaultdict(list)
        for e in journal:
            if "worldTick" in e:
                world_index[e["worldTick"]].append(e)
        samples = collections.defaultdict(list)
        injections = {}
        starts, passes, trials, natural, probe, terrain, water = [], [], [], [], [], [], []
        n = {}
        current = None
        for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
            match = START_DONE.search(line)
            if match:
                marker, klass = match.groups()
                klass = klass.rsplit(".", 1)[-1]
                if marker == "START":
                    current = klass
                    starts.append(klass)
                else:
                    passes.append(klass)
                    if n:
                        natural.append(n)
                        n = {}
            if match := SAMPLE.search(line):
                seed, scenario, sample = match.groups()
                samples[int(seed), scenario].append(json.loads(sample))
            if match := INJECT.search(line):
                scenario, tick, epoch, task = match.groups()
                injections[scenario] = {"tick": int(tick), "epoch": int(epoch), "task": task}
            if trial := decode_at(line, "STRESS_RESULT "):
                trials.append(trial)
            if result := decode_at(line, "TERRAIN_RESULT "):
                terrain.append(result)
            if direct := decode_at(line, "WATER_DIRECT "):
                water.append(direct)
            if match := NATURAL.search(line):
                ordinary, seed, start = match.groups()
                n = {"scenario": current, "ordinary": ordinary == "true", "seed": int(seed), "start": start}
            if n and (match := PROGRESS_TICK.search(line)):
                n["lastObservedTicks"] = int(match[1])
            if n and (match := PROGRESS.search(line)):
                n["reason"] = match[2]
            if n and (match := RESULT.search(line)):
                ticks, position, home, grounded, alive, iron, diamond, raw_iron, diamonds, food, outcome = match.groups()
                n.update(ticks=int(ticks), position=position, home=home, grounded=grounded == "true",
                         alive=alive == "true", ironPicks=int(iron), diamondPicks=int(diamond),
                         rawIron=int(raw_iron), diamonds=int(diamonds), food=int(food), outcome=outcome)
            if "EXIT_PROBE_" in line:
                probe.append(line.split("EXIT_PROBE_", 1)[1])
        if n:
            natural.append(n)
        for klass in entry.get("expected", starts):
            normal = next((r for r in natural if r.get("scenario") == klass), None)
            suite_rows.append({"run": name, "worker": worker.name, "test": klass,
                               "verdict": "PASS" if klass in passes else "FAIL_OR_INCOMPLETE" if klass in starts else "NOT_RUN",
                               "seed": normal.get("seed") if normal else None,
                               "elapsed_ticks": normal.get("ticks") if normal else None,
                               "terminal_reason": normal.get("reason") if normal else None,
                               "last_observed_ticks": normal.get("lastObservedTicks") if normal else None,
                               "server_raw_iron": normal.get("rawIron") if normal else None,
                               "server_diamonds": normal.get("diamonds") if normal else None,
                               "worker_rss_mb": entry.get("peakRssMb"), "worker_wall_s": entry.get("durationSeconds")})
        for trial in terrain:
            suite_rows.append({"run":name,"worker":worker.name,"test":trial["topology"],"seed":trial["seed"],
                               "verdict":"GOAL_CONFIRMED" if trial["passGoal"] else "GOAL_NOT_CONFIRMED",
                               "elapsed_ticks":trial["worldTicks"],"terminal_reason":trial.get("reason"),
                               "inventory_coal":trial["serverCoal"],
                               "first_observed_cut_ticks":trial["firstCutTick"],
                               "first_client_inventory_ticks":trial["clientInventoryByTick"],
                               "worker_rss_mb":entry.get("peakRssMb"),"worker_wall_s":entry.get("durationSeconds")})
        for control in water:
            suite_rows.append({
                "run": name, "worker": worker.name, "test": "BARITONE_WATER_CONTROL",
                "verdict": "REACHED" if control["reached"] else "NO_ROUTE_OBSERVED",
                "seed": control["seed"], "elapsed_ticks": control["ticks"],
                "baritone_open_travel": control["openTravel"],
                "worker_rss_mb": entry.get("peakRssMb"), "worker_wall_s": entry.get("durationSeconds"),
            })
        for trial in trials:
            seed, scenario = trial["seed"], trial["scenario"]
            terminal = trial["terminal"]
            timeline = [e for t in range(trial["begin"],trial["end"]+1) for e in world_index.get(t, [])]
            timeline.sort(key=lambda e: (e.get("runId",""),e["seq"]))
            ticks_with_move = [e for e in timeline if e["kind"] == "Movement"]
            timing = [e["payload"]["snapshotNs"] / 1e6 for e in timeline if e["kind"] == "CaptureTiming"]
            candidates = [e for e in timeline if e["kind"] == "RouteCandidate"]
            route = [e for e in timeline if e["kind"] == "RouteRequested"]
            linked = [e for e in timeline if e["kind"] == "Receipt" and e["source"] == "integrated"
                      and e["payload"].get("executor") == "CREDITED"]
            first_credit = min((e["worldTick"] - trial["begin"] for e in linked), default=None)
            own = [e for e in timeline if e["kind"] == "OwnershipChanged"]
            plan = [e for e in timeline if e["kind"] == "DecisionPlanned" and e["source"] == "ResourceDependencyPlanner"]
            cancellations = collections.Counter(e["payload"].get("reason","?") for e in timeline if e["kind"] == "RouteCancelled")
            timings = samples[seed, scenario]
            incomplete = any(not x["closed"] or x.get("dropped") or x.get("failure") for x in integrity)
            suite_rows.append({
                "run": name,"worker": worker.name,"test": scenario,"verdict": trial["verdict"],"seed": seed,
                "elapsed_ticks": trial["end"]-trial["begin"],"terminal_reason": terminal.get("reason"),
                "first_pickup_receipt_ticks": first_credit,"sampled_first_terminal_credit_ticks": trial["firstCreditTicks"],
                "inventory_coal": trial["coalServer"],"route_requests": len(route),"route_candidates":len(candidates),
                "ownership_changes":len(own),"short_distance_blocks": round(terminal["travelX1000"]/1000,3),
                "flight_distance_blocks": round(sum(e["payload"].get("distance",0) for e in ticks_with_move),3),
                "sampled_active_stationary_ticks": terminal["activeIdleTicks"],
                "snapshot_p99_ms": quantile(timing,.99),"capture_samples":len(timing),"partial_recording":incomplete,
                "heap_min_mib": min((s["heapUsedMiB"] for s in timings),default=None),
                "heap_max_mib": max((s["heapUsedMiB"] for s in timings),default=None),
                "gc_millis": terminal["gcMillis"]-(timings[0]["gcMillis"] if timings else terminal["gcMillis"]),
                "worker_rss_mb": entry.get("peakRssMb"), "worker_wall_s": entry.get("durationSeconds"),
            })
            trial.update(injection=injections.get(scenario), routeCancelReasons=dict(cancellations),
                         routePurposes=dict(collections.Counter(e["payload"].get("purpose","?") for e in route)),
                         journalPlannedEvents=len(plan), journalPickupReceipts=len(linked), samples=timings)
        compact = [{"tick": e["worldTick"], "kind": e["kind"], "source": e["source"], "payload": e["payload"]}
                   for e in journal if natural and e["kind"] in {"LeaseEnded","MissionEnded","RouteRequested","RouteCandidate","RouteCancelled","Receipt"}]
        evidence_rows.append({"run":name,"worker":worker.name,"integrity":integrity,
                              "natural":natural,"exitProbe":probe,"trials":trials,"terrain":terrain,"waterControl":water,"naturalTimeline":compact})
    shadow = shadow_runs(output, suite_rows)
    fields = list(dict.fromkeys(k for row in suite_rows for k in row))
    with (output / "BENCHMARKS.csv").open("w",encoding="utf-8-sig",newline="") as stream:
        writer=csv.DictWriter(stream,fieldnames=fields)
        if fields:
            writer.writeheader()
            writer.writerows(suite_rows)
    (output / "EVIDENCE.json").write_text(json.dumps({"workers":evidence_rows,"shadow":shadow,"validationErrors":issues},indent=2),
                                          encoding="utf-8")
    print(f"{len(suite_rows)} benchmark rows, {len(evidence_rows)} workers, {len(issues)} journal validation errors")

if __name__ == "__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("output",type=Path)
    main(parser.parse_args().output)
