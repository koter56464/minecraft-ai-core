"""Offline v2 flight reader. Standard library only, no game or network access."""
import argparse
import collections
import gzip
import hashlib
import json
import math
import re
import secrets
from pathlib import Path


def check(ok, message):
    if not ok:
        raise ValueError(message)


def read(path):
    manifest = json.loads((path / "manifest.json").read_text(encoding="utf8"))
    check(manifest["schemaVersion"] == 2, "unsupported manifest")
    return manifest


def events(path, manifest):
    expected, mono = 1, -1
    for part in manifest["segments"]:
        name = part["file"]
        check(re.fullmatch(r"[1-9]\d*\.jsonl\.gz", name), "invalid segment name")
        file = path / name
        check(not file.is_symlink() and file.stat().st_size == part["size"], "missing or truncated segment")
        with file.open("rb") as stream:
            check(hashlib.file_digest(stream, "sha256").hexdigest() == part["sha256"], f"SHA mismatch {name}")
        check(part["first"] == expected, "missing segment")
        with gzip.open(file, "rt", encoding="utf8") as stream:
            for line in stream:
                row = json.loads(line)
                check(row["runId"] == manifest["runId"] and row["schemaVersion"] == 2, "mixed runs")
                check(row["seq"] == expected and row["monoNs"] >= mono, f"order at {expected}")
                mono = row["monoNs"]
                if row.get("parentSeq"):
                    check(0 < row["parentSeq"] < expected, "non-causal parent")
                through = row["payload"].get("through", expected) if row["kind"] == "RecordingGap" else expected
                check(through >= expected, "invalid gap")
                expected = through + 1
                yield row
        check(expected == part["last"] + 1, "index range mismatch")
    if manifest["closed"]:
        check(manifest["lastSeq"] == expected - 1, "missing tail")


class State:
    def __init__(self):
        self.world = self.rev = self.values = None

    def apply(self, row):
        kind, p = row["kind"], row["payload"]
        s = row.get("scope", {})
        world = (s.get("sessionRef"), s.get("generation"), s.get("life"))
        if kind in ("Disconnect", "RecordingGap") or self.world != world:
            self.values = self.rev = None
        self.world = world
        if kind == "WorldKeyframe":
            check(p["baseRevision"] == 0, "invalid keyframe")
            self.values = {}
        elif kind == "WorldDelta":
            if self.values is None:
                return None
            check(self.rev == p["baseRevision"] == row["revision"] - 1, "broken revision")
        else:
            return self.values
        self.values.update((k, v) for k, v in p.items() if k != "baseRevision")
        self.rev = row["revision"]
        return self.values


def guard(p, s):
    if s["lava"] or s["fire"]:
        return "ESCAPE_LAVA" if s["anchor"] else "HALT_AND_ALERT"
    if s["airLatch"]:
        return "SEEK_AIR"
    if p["enabled"]:
        if p["retreat"] and s["blast"]:
            return "RETREAT"
        if (s.get("localShelter", False) and p["eat"] and s["hasFood"]
                and s["food"] < 18 and s["health"] <= p["lowHealth"] + 4
                and not s["hostile"] and not s["blast"]):
            return "EAT_FOOD"
        if (s["health"] <= p["lowHealth"] or
                (not p["proactive"] and s["food"] <= 6 and not s["hasFood"]) or
                (p["retreat"] and s["hostile"])):
            return "RETREAT" if s["anchor"] else "HALT_AND_ALERT"
        if p["eat"] and s["food"] <= p["lowFood"] and s["hasFood"]:
            return "EAT_FOOD"
        if p["protectTool"] and s["criticalTool"]:
            return "PROTECT_TOOL"
    if s["returnRequested"] and not s["atHome"]:
        return "RETURN_HOME" if s["home"] else "HALT_AND_ALERT"
    return "NONE"


def food(p):
    hungry = not p["hasClean"] and (p["food"] <= p["threshold"] or
                                   p["food"] < 20 and p["health"] <= p["lowHealth"] + 4)
    if p["score"] >= max(1, p["minReserve"], p["targetReserve"]) and not hungry:
        return "RESERVE_SATISFIED"
    if p["cooldown"]:
        return "ACQUISITION_COOLDOWN"
    if p["eating"] or p["danger"]:
        return "YIELD_TO_EATING" if p["eating"] else "YIELD_TO_DANGER"
    if hungry:
        return "HUNGRY_NO_FOOD"
    if p["score"] < max(0, p["minReserve"]):
        return "BELOW_MIN_RESERVE"
    return "REPLENISH_RESERVE" if p["latched"] else "FOOD_SUFFICIENT"


def inventory(v):
    result = collections.Counter()
    if v:
        for i in v["inventory"]["rows"]:
            if i["slot"] >= 0:
                result[i["item"]] += i["count"]
    return result


def confirmed(row):
    s, p = row["scope"], row["payload"]
    return (row["kind"] == "Receipt" and row["source"] == "integrated"
            and s["owner"] == "AGENT" and p.get("token") and p["token"] == s["taskTokenId"]
            and p["attribution"] == "CONFIRMED" and p["executor"] == "CREDITED")


class ProofLedger:
    """Require the same lease, an unbroken proof batch and the applied inventory match.
    A recorded integrated pickup proves credit, not a particular click's authorship.
    """
    def __init__(self):
        self.reset()

    def reset(self):
        self.active = None
        self.proofs = {}
        self.pending = {}

    @staticmethod
    def key(row):
        s = row["scope"]
        return tuple(s[k] for k in ("sessionRef", "generation", "life", "missionId",
                                    "taskId", "taskTokenId", "epoch"))

    def feed(self, row):
        k, p = row["kind"], row["payload"]
        if k in {"RecordingGap","Disconnect","Death","LeaseEnded","LeaseBound"}:
            self.reset()
            if k == "LeaseBound":
                key = self.key(row)
                if key[4:6] == (p["task"], p["token"]) and all(key[4:6]):
                    self.active = key
            return
        if k not in {"ProofObserved","Receipt","Reconciled"} or self.active != self.key(row):
            return
        if k == "ProofObserved" and row["source"] == "integrated":
            self.proofs[row["seq"]] = p
        elif k == "Receipt" and confirmed(row):
            ref = row["parentSeq"]
            end = p["before"] + p["count"]
            if p["count"] <= 0 or not 0 < p["links"] <= len(self.proofs):
                return
            for _ in range(p["links"]):
                proof = self.proofs.pop(ref, None)
                if (not proof or proof["count"] <= 0 or proof["after"] != end
                        or end - proof["before"] != proof["count"]):
                    return
                end, ref = proof["before"], proof["previous"]
            if end == p["before"] and not ref:
                self.pending[row["seq"]] = row
        elif k == "Reconciled" and row["source"] == "inventory":
            receipt = self.pending.pop(row["parentSeq"], None)
            if receipt and p["matches"]:
                batch = receipt["payload"]
                if p["observed"] == batch["before"] + batch["count"]:
                    return receipt


def percentiles(values):
    if not values:
        return None
    data = sorted(values)
    return dict(n=len(data), **{k: round(data[math.ceil(q*len(data))-1] / 1e6, 6)
                               for k, q in zip(("p50", "p95", "p99", "max"), (.5, .95, .99, 1))})


def mission():
    return dict(leases=[], terminal=None, inventoryDelta=collections.Counter(),
                verifiedMining=collections.Counter(), uncertainCredit=collections.Counter(),
                routeEnds=collections.Counter(), waits=collections.Counter(), actions=0, idle=[], phases=[], alternatives=collections.Counter())


def summarize(path, manifest, calls=None):
    state = State()
    ledger = ProofLedger()
    unresolved = {}
    missions = collections.defaultdict(mission)
    counts, attempts, checks, reasons = [collections.Counter() for _ in range(4)]
    prior, timings, fps, gaps, issues, pending = {}, [], [], [], [], {}
    sensed, last, chain = None, None, {}
    waits, last_frame = {}, None
    recovery, binds = None, {}
    samples, hooks = [], []
    def finish_tick():
        if not last_frame:
            return
        tick, mid, stationary = last_frame
        if mid and stationary:
            label = waits.get(tick, "UNEXPLAINED")
            series = missions[mid]["idle"]
            if series and series[-1][1] == tick - 1 and series[-1][2] == label:
                series[-1][1] = tick
            else:
                series.append([tick, tick, label])
    for row in events(path, manifest):
        k, src, p, seq = row["kind"], row["source"], row["payload"], row["seq"]
        tick, scope = row["tick"], row.get("scope", {})
        mid, tok = scope.get("missionId"), scope.get("taskTokenId")
        last = k
        verified = ledger.feed(row)
        if verified:
            proof = verified["payload"]
            missions[mid]["verifiedMining"][proof["item"]] += proof["count"]
            unresolved.pop(verified["seq"])
        counts[k] += 1
        if k == "RecordingGap":
            gaps.append([seq, p.get("through", seq), p.get("reason")])
            recovery = seq
            sensed = last_frame = None
            prior.clear()
        v = state.apply(row)
        if k == "RecordingClosed" and p.get("faults"):
            gaps.append([seq,seq,"CAPTURE_FAULTS",p["faults"]])
        if k == "LeaseBound":
            check(tok and scope["taskId"] and tok not in binds, "bad lease")
            binds[tok] = seq
            missions[mid]["leases"].append([seq, src, scope["taskId"], tok, scope["epoch"]])
            if v:
                prior[mid] = (inventory(v), None)
        if k in ("WorldKeyframe", "WorldDelta"):
            finish_tick()
            last_frame = None
            if v is not None:
                if recovery is not None:
                    gaps[-1].append(seq)
                    recovery = None
                if mid:
                    before, prev = prior.get(mid, (None, None))
                    now = inventory(v)
                    if before is not None:
                        diff = now.copy()
                        diff.subtract(before)
                        missions[mid]["inventoryDelta"].update(diff)
                    xyz = (v["x"], v["y"], v["z"])
                    last_frame = (tick, mid, prev is not None and math.dist(prev, xyz) < .01 and not v["mining"])
                    prior[mid] = (now, xyz)
        elif k == "Perceived" and src == "guard":
            sensed = (seq, p)
        elif k == "DecisionPlanned":
            chain[seq] = src
            if len(chain) > 1024:
                del chain[next(iter(chain))]
            if src == "guard.evaluate" and sensed and row["parentSeq"] == sensed[0]:
                checks["guard"] += 1
                if guard(p, sensed[1]) != p["branch"]:
                    issues.append([seq, "guard branch"])
            if src == "food.evaluate":
                checks["food"] += 1
                if food(p) != p["reason"]:
                    issues.append([seq, "food branch"])
            if src == "C4.tick":
                checks["C4"] += 1
                checks["C4.miningTicks"] += int(p["phase"] == "MINING")
                if mid:
                    phases = missions[mid]["phases"]
                    if not phases or phases[-1][2:] != [p["phase"], p["credit"]]:
                        phases.append([tick, seq, p["phase"], p["credit"]])
                if p["credit"] < 0:
                    issues.append([seq, "negative credit"])
            if mid and src.startswith("food.") and "found" in p:
                missions[mid]["alternatives"][src + (".found" if p["found"] else ".absent")] += 1
            if src == "ResourceDependencyPlanner" and mid:
                missions[mid]["target"] = p["target"]
        elif k == "Rejected" and mid:
            missions[mid]["alternatives"][src + "." + p["reason"]] += 1
        elif k == "ActionAttempt":
            attempts[src] += 1
            if mid:
                missions[mid]["actions"] += 1
            if chain.get(row["decisionId"]) != src or row["decisionId"] >= seq:
                issues.append([seq, "missing pre-effect decision"])
            pending[seq] = src
        elif k == "ActionEnded":
            if pending.pop(row["actionId"], None) != src:
                issues.append([seq, "orphan return"])
        elif k == "Wait":
            if mid:
                missions[mid]["waits"][p["reason"]] += 1
            waits[tick] = ("CONFIRM:" if p["confirmation"] else "WAIT:") + p["reason"]
        elif k == "RouteCancelled":
            reasons[p["reason"]] += 1
            if mid:
                missions[mid]["routeEnds"][p["reason"]] += 1
        elif k == "Receipt" and mid:
            unresolved[seq] = (mid, p, confirmed(row))
        elif k == "MissionEnded" and mid:
            missions[mid]["terminal"] = dict(seq=seq, **p)
        elif k == "CaptureTiming":
            samples.append(p["snapshotNs"])
            hooks.append(p["hooksNs"])
            timings.append(samples[-1]+hooks[-1])
            fps.append(p["fps"])
    finish_tick()
    for seq,(mid,p,claimed) in unresolved.items():
        missions[mid]["uncertainCredit"][p["item"]] += p["count"]
        if claimed:
            issues.append([seq, "integrated receipt without complete proof and inventory chain"])
    for m in missions.values():
        m["inventoryDelta"] = {k:v for k,v in m["inventoryDelta"].items() if v}
        m["rewardV1"] = dict(verifiedMiningUnits=sum(m["verifiedMining"].values()),
                             executorSucceeded=(m["terminal"] or {}).get("executor") in ("SUCCEEDED","COMPLETED_CONFIRMED"))
    independent = None
    if calls:
        counts_by_site = {k:int(n) for k,n in (line.split() for line in calls.read_text().splitlines())}
        recorded = {k:v for k,v in attempts.items() if k.split(".")[0] in ACTION_CLASSES}
        # The audit ASM method-name probe also counts a private C4 phase dispatcher.
        # Its (JI)Step descriptor returns progress and may only wait. Separate it from
        # FabricBaritonePort.mine and compare it to the recorded pre-dispatch phase.
        phase_calls = counts_by_site.pop("C4FabricExecution.mine", 0)
        independent = dict(phaseCalls=phase_calls, phaseDecisions=checks["C4.miningTicks"],
                           phaseAgrees=phase_calls == checks["C4.miningTicks"], invocations=sum(counts_by_site.values()), recorded=sum(recorded.values()),
                           differences={k:[counts_by_site.get(k,0),recorded.get(k,0)]
                                        for k in sorted(recorded.keys() | counts_by_site.keys())
                                        if counts_by_site.get(k,0) != recorded.get(k,0)})
    complete = manifest["closed"] and not manifest["failure"] and last == "RecordingClosed" and not manifest["dropped"] and not gaps
    return dict(complete=bool(complete), writerFailure=manifest["failure"], gaps=gaps, unknownTail=not manifest["closed"],
                events=counts, attempts=attempts, independent=independent, policyChecks=checks,
                issues=issues, unfinishedAttempts=pending, missions=missions, routeEnds=reasons,
                queue=dict(dropped=manifest["dropped"], highBytes=manifest["highBytes"], highEvents=manifest["highEvents"]),
                compressedBytes=sum(s["size"] for s in manifest["segments"]), captureMs=percentiles(timings),
                snapshotMs=percentiles(samples), hooksMs=percentiles(hooks), fps=sum(fps)/len(fps) if fps else None)


ACTION_CLASSES = set("C4FabricExecution UniversalGoalExecution FoodSurvivalExecutor ClientCraftingExecutor ClientSmeltingExecutor MeleeExecutor FabricWorldPort FabricBaritonePort".split())


def causal(path, manifest, seq):
    # Store only links on pass one. Follow exact parents, never time proximity.
    parents = {}
    for r in events(path, manifest):
        parents[r["seq"]] = r.get("parentSeq")
    wanted = set()
    while seq:
        check(seq in parents, f"unavailable parent {seq}")
        wanted.add(seq)
        seq = parents[seq]
    result = []
    for r in events(path, manifest):
        if r["seq"] in wanted:
            result.append(r)
    return result


def at(path, manifest, seq):
    state = State()
    for r in events(path, manifest):
        v = state.apply(r)
        if r["seq"] == seq:
            return dict(row=r, revision=state.rev, observed=v if v else "UNKNOWN")
    raise ValueError("unavailable sequence")


# Export is a positive projection. Unknown fields and free text never pass through.
KEYS = set("""schemaVersion runId seq tick worldTick monoNs kind source scope revision observationId parentSeq decisionId actionId
attemptId payload sessionRef generation life missionId taskId taskTokenId epoch owner routeLeg baseRevision x y z vx vy vz
yaw pitch ground sprint mining using health air food saturation focus screen menu menuRevision manual ready rain time
dimension keys selected inventory effects cells entities rows truncated slot item count damage maxDamage amplifier ticks
effect dx dy dz block collision top fluid fire support id type drop target face input binding after before branch reason
authorization result attribution executor basis origin authorship task token sequence leaseCount radius active alive dead
previousEpoch stopped from to destination purpose follow limit leg goals unloaded bounds considered valid protected pathing
calculating sameGoal goalActive targetSatisfied quiet within stable fallback confirmed status matches observed links previous
protocolSequence position phase credit required remaining sinceProgress hit breaking stage attempt touch candidate logs score found
confirmation sourceCategory connected lava submerged maxAir airLatch anchor hasFood criticalTool blast hostile home atHome localShelter
returnRequested enabled retreat eat lowHealth lowAir lowFood protectTool proactive safeTicks hasClean danger eating
minReserve targetReserve threshold latched cooldown potential step initial resolved steps paused hold leaseTicks state
button operation prepared hard credited count through fps snapshotNs hooksNs queueHigh trigger revalidated known stale
attemptMatch event pickedUp autonomy background protection autoEat policy fault dropped faults jump routeTickIndex tickArg gameTick segmentId
edgeIndex waypointIndex stepCount velX velY velZ frameCount frames startNs endNs""".split())
VOCAB = set("""RunStarted LeaseBound LeaseEnded WorldKeyframe WorldDelta Observed Perceived DecisionPlanned Rejected
ActionAttempt ActionDenied ActionEnded InputBegin InputDelta InputEnd RouteRequested RoutePublished RouteCancelled RouteCandidate
OwnershipChanged HumanOverride Prediction ServerFact Correction Receipt Reconciled MissionEnded Death Disconnect
RecordingClosed RecordingGap Incident Wait CaptureTiming RouteState DropLinked ProofObserved guard player effective
physical client engine control sample native station position blockUpdate slot menuContent menuClose inventory take ack
integrated outgoing queue capture C4 GOAL FOOD EXTERNAL EXCLUDED PROTECTED NO_OAK melee NavFlightRecorder ResourceDependencyPlanner
advisory consumption goal.execute C4.start POSITION_WITHIN_LEASE LONG_CAPTURE guard.evaluate guard.perform guard.hostile goal.pickup goal.step goal.excavation food.evaluate food.acquire food.conversion
food.hay food.drop food.crop food.prey food.berry C4.tick C4.mine C4.tree C4.pickup C4.home native.start native.settle
native.cancel native.candidates melee.attack melee.check control.dispatch routeLoop nav.v1 AttackBlockCallback
AGENT GUARD HUMAN BARITONE NONE UNKNOWN SAFE UNAVAILABLE INDETERMINATE CONFIRMED CREDITED VALIDATED ACCEPTED
RETURNED IDLE SUCCEEDED FAILED EXECUTING SELECTING_TARGET PLANNING ACQUIRING SUSPENDED MINING RETURNING_HOME ROUTE
COMPLETED_CONFIRMED COMPLETED_UNCONFIRMED EMERGENCY_STOP HUMAN_STOP HUMAN_OVERRIDE HUMAN_RELEASE GUARD_ACQUIRE
GUARD_REVOKE GUARD_RELEASE TAKEN SUBMITTED ATTACK USE FORWARD BACK LEFT RIGHT JUMP SNEAK OTHER CONTAINER SCREEN
LINK VISIBILITY TAKE AIRBORNE ARRIVAL ARRIVED_VERIFIED CALC_FAILED TREE_APPROACH FIXED_TREE_APPROACH PICKUP HOME
NO_REACHABLE_FOOD_FRONTIER NO_REACHABLE_FOOD NO_REACHABLE_EXPLORATION_FRONTIER GOAL_REACHED_AT_HOME CONFIRMED_DROPS
TAKE_AND_BLOCK_ABSENT LOADED_CHUNK_UNFILTERED UNFILTERED_ORE_HINT UNFILTERED_ENTITY_INPUT
RESERVE_SATISFIED ACQUISITION_COOLDOWN YIELD_TO_DANGER YIELD_TO_EATING HUNGRY_NO_FOOD REPLENISH_RESERVE
BELOW_MIN_RESERVE FOOD_SUFFICIENT SURVIVAL_BUSY LAVA_OR_FIRE LOW_AIR LOW_FOOD LOW_HEALTH HOSTILE_THREAT
CRITICAL_TOOL_DURABILITY RETREAT ESCAPE_LAVA PROTECT_TOOL RETURN_HOME EAT_FOOD HALT_AND_ALERT SEEK_AIR
START_DESTROY_BLOCK STOP_DESTROY_BLOCK ABORT_DESTROY_BLOCK UP DOWN NORTH SOUTH WEST EAST QUICK_MOVE SWAP
solid air other furnace crafting_table GOAL_PICKUP GOAL_ORE_APPROACH GOAL_EXCAVATION_STEP FOOD_EXPLORE
GOAL_RETURN_HOME GOAL_GATHER_APPROACH PATH_FAILED GATHER_BLOCK CRAFT_2X2 CRAFT_3X3 damage_observed
unconfirmed death_confirmed OVERFLOW""".split())
EFFECTS = set("""clickBlock onPlayerDamageBlock resetBlockRemoving setSelectedSlot setYRot setXRot setDown useItemOn
useItem handleContainerInput closeContainer attack swing lookAt setGoalAndPath mine cancelEverything forceCancel
clearAllKeys onLostControl cancel releaseUsingItem setInputForceState stopDestroyBlock setPaused hold release""".split())
VOCAB.update(f"{c}.{m}" for c in ACTION_CLASSES for m in EFFECTS)


def sanitize(value, salt, key=""):
    if isinstance(value, dict):
        return {k:sanitize(v, salt, k) for k,v in value.items() if k in KEYS}
    if isinstance(value, list):
        return [sanitize(v, salt, key) for v in value]
    if key in {"runId", "id"}:
        return hashlib.blake2s(str(value).encode(), key=salt, digest_size=8).hexdigest()
    if isinstance(value, str):
        if value in VOCAB or key in ("item", "effect", "dimension", "type", "target") and re.fullmatch(r"minecraft:[a-z_0-9]{1,60}", value):
            return value
        return "UNAVAILABLE"
    return value


def export(path, manifest, center, dest, before=None, after=None):
    anchor = at(path, manifest, center)["row"]["monoNs"]
    low = anchor - (manifest["limits"]["before"] if before is None else before)*10**9
    high = anchor + (manifest["limits"]["after"] if after is None else after)*10**9
    state, salt, first = State(), secrets.token_bytes(32), True
    with dest.open("x", encoding="utf8") as file:
        for r in events(path, manifest):
            v = state.apply(r)
            if low <= r["monoNs"] <= high:
                if first:
                    header = dict(exportVersion=1, center=center, baseState=sanitize(v, salt) if v else "UNKNOWN",
                                  baseRevision=state.rev, sourceClosed=manifest["closed"],
                                  note="Base includes first row. External references may be unavailable.")
                    print(json.dumps(header, separators=(",",":")), file=file)
                    first = False
                print(json.dumps(sanitize(r, salt), separators=(",",":")), file=file)


def legacy(path, dest):
    raw = json.loads(path.read_text(encoding="utf8"))
    check(raw["schemaVersion"] == 1 and len(raw["frames"]) == raw["frameCount"], "invalid v1 incident")
    if dest:
        salt = secrets.token_bytes(32)
        frames = raw["frames"]
        cleaned = sanitize(raw, salt)
        for old, new in zip(frames, cleaned["frames"]):
            for axis in "XYZ":
                k = "player"+axis
                if isinstance(old.get(k), (int,float)) and isinstance(frames[0].get(k), (int,float)):
                    new[axis.lower()] = old[k]-frames[0][k]
            new["taskId"] = hashlib.blake2s(str(old.get("taskId")).encode(), key=salt, digest_size=8).hexdigest()
        with dest.open("x", encoding="utf8") as out:
            json.dump(cleaned, out)
    return dict(schemaVersion=1, frames=len(raw["frames"]), causalLinks="UNAVAILABLE")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    parser.add_argument("--chain", type=int)
    parser.add_argument("--at", type=int)
    parser.add_argument("--calls", type=Path)
    parser.add_argument("--export", type=Path)
    parser.add_argument("--center", type=int)
    parser.add_argument("--before", type=float)
    parser.add_argument("--after", type=float)
    parser.add_argument("--out", type=Path)
    args = parser.parse_args()
    if args.run.is_file():
        result = legacy(args.run, args.export)
    else:
        m = read(args.run)
        if args.export:
            if not args.center:
                parser.error("--export needs --center SEQ")
            export(args.run, m, args.center, args.export, args.before, args.after)
        if args.chain:
            result = causal(args.run, m, args.chain)
        elif args.at:
            result = at(args.run, m, args.at)
        else:
            result = summarize(args.run, m, args.calls)
    data = json.dumps(result, indent=2)
    if args.out:
        args.out.write_text(data+"\n", encoding="utf8")
    else:
        print(data)


if __name__ == "__main__":
    main()
