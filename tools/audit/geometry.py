"""Within-leg detour and sequence-level zigzag markers, never a feasibility oracle."""
from pathlib import Path
import math, json, gzip

def measure(root, start, end):
    events=[]
    for path in root.rglob("*.jsonl.gz"):
        with gzip.open(path, "rt", encoding="utf-8") as stream:
            for line in stream:
                if not any(k in line for k in ('"WorldDelta"', '"WorldKeyframe"', '"RouteRequested"', '"RouteCancelled"')): continue
                e=json.loads(line)
                if e["worldTick"]>end: continue
                events.append((e["seq"],e["worldTick"],e["kind"],e["payload"]))
    pos={}; active=None; legs=[]; prev=None
    for _,tick,k,v in sorted(events):
        if k in ("WorldDelta","WorldKeyframe"):
            pos.update((a,v[a]) for a in "xyz" if a in v)
            if len(pos)!=3: continue
            here=tuple(pos[a] for a in "xyz")
            if active and prev:
                active["walk"]+=math.dist(here,prev)
                active["end"]=here
            prev=here
        if not prev or tick<=start: continue
        if k=="RouteRequested":
            active=dict(id=v.get("leg"),purpose=v.get("purpose","unknown"),begin=prev,end=prev,walk=0)
        if k=="RouteCancelled" and active:
            active["chord"]=math.dist(active["begin"],active["end"])
            active["reason"]=v.get("reason")
            legs.append(active)
            active=None
    stair=[]; runs=[]
    for leg in legs+[dict(purpose="end")]:
        if leg["purpose"]=="GOAL_EXCAVATION_STEP":
            stair.append(leg)
        elif stair:
            if len(stair)>1:
                runs.append(dict(n=len(stair),walk=sum(x["walk"] for x in stair),
                                 links=sum(x["chord"] for x in stair),
                                 chord=math.dist(stair[0]["begin"],stair[-1]["end"]),
                                 gaps=sum(math.dist(a["end"],b["begin"]) for a,b in zip(stair,stair[1:]))))
            stair=[]
    missed={"CALC_FAILED","PLANNING_TIMEOUT","STALLED","DRIFTED_DURING_SETTLE","STOPPED_WITHOUT_VERIFIED_ARRIVAL"}
    return dict(legs=legs, runs=runs,
        cancelledMeters=round(sum(x["walk"] for x in legs if x["reason"] in missed),1),
        full=round(sum(x["walk"] for x in runs),1), links=round(sum(x["links"] for x in runs),1),
        chord=round(sum(x["chord"] for x in runs),1), gaps=round(sum(x["gaps"] for x in runs),1))
