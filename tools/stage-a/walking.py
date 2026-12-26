"""Measure actual travel in one v2 Flight journal. No game, video or network required."""
import argparse
from collections import defaultdict
import json
import math
from pathlib import Path

import replay


def summary(samples):
    angles = sorted(s["angle"] for s in samples)
    # Intervals are kept in tick order for seeking in the original recording.
    intervals = []
    for sample in samples:
        if sample["angle"] <= 90:
            continue
        tick = sample["tick"]
        if not intervals or intervals[-1]["last"] + 1 != tick or intervals[-1]["leg"] != sample["leg"]:
            intervals.append(dict(first=tick, leg=sample["leg"], purpose=sample["purpose"]))
        intervals[-1]["last"] = tick
    return dict(movingTicks=len(samples), over60=sum(a > 60 for a in angles),
                over90=sum(a > 90 for a in angles), over100=sum(a > 100 for a in angles),
                mean=round(sum(angles) / len(angles), 2) if angles else None,
                p90=round(angles[int(.9 * (len(angles) - 1))], 2) if angles else None,
                backwardsXZ=round(sum(s["back"] for s in samples), 3),
                intervals=intervals)


def fluid_holds(samples, minimum=20):
    """Find slow horizontal travel even when bobbing breaks the stationary test.

    Require some direct fluid contact. A fluid cell under a dry player alone
    doesn't establish contact. These intervals are review cues, not failures.
    """
    spans = []
    for tick, leg, epoch, purpose, distance, y, wet in samples:
        if not spans or spans[-1]["last"] + 1 != tick or (leg, epoch) != (spans[-1]["leg"], spans[-1]["epoch"]):
            spans.append(dict(first=tick, leg=leg, epoch=epoch, purpose=purpose,
                              pathXZ=0, low=y, high=y, fluidTicks=0))
        span = spans[-1]
        span["last"] = tick
        span["pathXZ"] += distance
        span["low"] = min(span["low"], y)
        span["high"] = max(span["high"], y)
        span["fluidTicks"] += int(wet)
    return [dict(first=s["first"], last=s["last"], leg=s["leg"], purpose=s["purpose"],
                 pathXZ=round(s["pathXZ"], 3), rangeY=round(s["high"] - s["low"], 3),
                 fluidTicks=s["fluidTicks"])
            for s in spans if s["fluidTicks"] and s["last"] - s["first"] + 1 >= minimum]


def landing_alert(view, target, previous, launch_y, crossed_target, tick, leg, purpose):
    """Review a touchdown over air or across the lip of an exact step.

    Vanilla can report ground contact with only the edge of the player's
    box supported. Only classify integer-height landings with direct evidence.
    """
    x, y, z = (view[k] for k in ("x", "y", "z"))
    px, py, pz = previous
    if not (y == math.floor(y) and 0 < py - y < 1):
        return None
    cells = view.get("cells", {}).get("rows", ())
    over_air = any(c.get("block") == "air" and c.get("collision") is False
                   and c.get("fluid") is False and (c["dx"], c["dy"], c["dz"]) == (0, -1, 0)
                   for c in cells)
    miss = None
    if target and y == target[1] and (crossed_target or (math.floor(px), math.floor(pz)) == (target[0], target[2])):
        tx, _, tz = target
        if (math.floor(x), math.floor(z)) != (tx, tz):
            miss = round(math.hypot(max(tx - x, 0, x - tx - 1), max(tz - z, 0, z - tz - 1)), 4)
    # When climbing a staircase the front of the box commonly reaches
    # the next tread one tick before the center. That is normal.
    if miss is not None or (over_air and launch_y is not None and y < launch_y):
        return dict(tick=tick, leg=leg, purpose=purpose, overAir=over_air, stepMissXZ=miss)
    return None


def analyze(events):
    """Report each mission separately. Use snapshot scope, never infer authority from a missing change event."""
    state = replay.State()
    starts, ends, first_log, legs = {}, {}, {}, {}
    food_missions = {}
    samples, lengths, holds = defaultdict(list), defaultdict(float), defaultdict(list)
    previous = None
    gaps = 0
    stationary = None
    slow = None
    fluid = defaultdict(list)
    landings = defaultdict(list)
    steps = {}
    launch_y = None
    saw_step = None
    for event in events:
        k, p, tick = (event[key] for key in ("kind", "payload", "worldTick"))
        scope = event.get("scope") or {}
        mission = scope.get("missionId")
        if k in ("RecordingGap", "Disconnect"):
            steps.clear()
            slow = None
            state.apply(event)
            gaps += int(k == "RecordingGap")
            previous = stationary = launch_y = saw_step = None
            continue
        world = tuple(scope.get(i) for i in ("sessionRef", "generation", "life"))
        if event.get("source") == "FOOD":
            if k == "LeaseBound" and mission:
                food_missions[world] = mission
            elif k == "MissionEnded":
                # BehaviorFlight restores the parent GOAL (or 0) on LeaseEnded,
                # before the food coordinator emits its own terminal event.
                mission = food_missions.pop(world, None)
        if not mission:
            if k in ("WorldKeyframe", "WorldDelta"):
                slow = None
                state.apply(event)
                previous = stationary = launch_y = saw_step = None
            continue
        key = (world, mission)
        leg = scope.get("routeLeg", 0)
        if k == "LeaseBound":
            starts.setdefault(key, tick)
        if k == "MissionEnded":
            ends[key] = (tick, p.get("executor"), p.get("reason"))
        if k == "RouteRequested":
            legs[key, leg] = p.get("purpose")
        if (k == "Receipt" and p.get("attribution") == "CONFIRMED" and p.get("executor") == "CREDITED"
                and p.get("count", 0) > 0 and str(p.get("item")).endswith("_log")):
            first_log.setdefault(key, tick)
        # Observed follows the snapshot. Never carry the previous tick's
        # pathing flag across cancellation, mission handoff or a lost record.
        group = (key, scope.get("owner", "UNKNOWN"))
        route = (group, leg, scope.get("epoch"))
        if k == "RouteRequested" and p.get("purpose") == "GOAL_EXCAVATION_STEP" and p.get("goals") == 1:
            steps[route] = None
        if k == "RouteCandidate" and route in steps and p.get("candidate") == 0:
            dest = p.get("destination") or {}
            coords = dest.get("rows", [])
            if not dest.get("truncated") and len(coords) == 3 and all(isinstance(v, int) for v in coords):
                steps[route] = tuple(coords)
        if k == "RouteCancelled":
            steps.pop(route, None)
        if k == "Observed":
            driving = p.get("pathing") and not p.get("paused") and p.get("hold", "NONE") == "NONE"
            if driving and slow and slow[:2] == (route, tick):
                fluid[group].append((tick - starts[key], leg, route[2], legs.get((key, leg)), *slow[2:]))
            if driving and stationary == (route, tick):
                elapsed = tick - starts[key]
                if not holds[group] or holds[group][-1][1] != elapsed - 1 or holds[group][-1][2] != route:
                    holds[group].append([elapsed, elapsed, route])
                holds[group][-1][1] = elapsed
            slow = stationary = None
        if k not in ("WorldKeyframe", "WorldDelta"):
            continue
        stationary = slow = None
        view = state.apply(event)
        if view is None or key not in starts or key in ends:
            previous = launch_y = saw_step = None
            continue
        x, y, z, yaw = (view[i] for i in ("x", "y", "z", "yaw"))
        now_ground = view.get("ground")
        before, previous = previous, (key, tick, x, y, z, yaw, route, now_ground)
        if not before or before[:2] != (key, tick - 1):
            launch_y = saw_step = None
            continue
        _, _, px, py, pz, old_yaw, old_route, grounded = before
        dx, dz = x - px, z - pz
        distance = math.hypot(dx, dz)
        lengths[group] += distance
        elapsed = tick - starts[key]
        levels = {c["dy"] for c in view.get("cells", {}).get("rows", ())
                  if c.get("fluid") and c["dx"] == c["dz"] == 0}
        if old_route[0] != group or old_route[2] != route[2] or grounded is None or now_ground is None:
            launch_y = saw_step = None
        elif grounded:
            if now_ground is False and 0 not in levels:
                launch_y = py
                target = steps.get(route) if route == old_route else None
                saw_step = route if target and (math.floor(x), math.floor(z)) == (target[0], target[2]) else None
            else:
                launch_y = saw_step = None
        elif now_ground is True:
            target = steps.get(route) if route == old_route else None
            alert = landing_alert(view, target, (px, py, pz), launch_y, saw_step == route,
                                  elapsed, leg, legs.get((key, leg)))
            if alert:
                landings[group].append(alert)
            launch_y = saw_step = None
        elif 0 in levels:
            launch_y = saw_step = None
        elif route != old_route:
            saw_step = None
        else:
            target = steps.get(route)
            if target and (math.floor(x), math.floor(z)) == (target[0], target[2]):
                saw_step = route
        if (leg and route == old_route and distance < .02
                and not (view.get("mining") or view.get("using"))):
            # At the crest of a bob the feet cell changes to air.
            if 0 in levels or -1 in levels:
                slow = (route, tick, distance, y, 0 in levels)
        if (leg and route == old_route and distance < .02 and abs(y - py) < .02
                and abs(math.remainder(yaw - old_yaw, 360)) < 2
                and not (view.get("mining") or view.get("using"))):
            stationary = (route, tick)
        if distance >= .08:
            course = math.degrees(math.atan2(-dx, dz))
            angle = abs(math.remainder(course - yaw, 360))
            samples[group].append(dict(tick=elapsed, leg=leg, purpose=legs.get((key, leg)),
                                       angle=angle, back=max(0, -distance * math.cos(math.radians(angle)))))
    missions = []
    for key, start in starts.items():
        end, result, reason = ends.get(key, (None, None, None))
        owners = {}
        for group, dist in lengths.items():
            if group[0] != key:
                continue
            paused = max((b - a + 1 for a, b, _ in holds[group]), default=0)
            still = [dict(first=a, last=b, leg=r[1], epoch=r[2], purpose=legs.get((key, r[1])))
                     for a, b, r in holds[group] if b - a + 1 >= 3]
            owners[group[1]] = dict(**summary(samples[group]), totalXZ=round(dist, 2),
                                    longestStillPathTicks=paused, stillPathIntervals=still,
                                    fluidHolds=fluid_holds(fluid[group]),
                                    landingAlerts=landings[group])
        missions.append(dict(missionId=key[1], start=start, elapsed=end - start if end is not None else None,
                             result=result, reason=reason, firstLog=first_log[key] - start if key in first_log else None,
                             owners=owners))
    return dict(recordingGaps=gaps, missions=missions)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("journal", type=Path, help="directory containing a Flight manifest.json")
    args = parser.parse_args()
    manifest = replay.read(args.journal)
    replay.check(manifest["closed"], "journal still open")
    print(json.dumps(analyze(replay.events(args.journal, manifest)), indent=2))
