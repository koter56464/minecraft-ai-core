"""Summarize one isolated worker. The exclusive partition uses active-world ticks (start, end]."""
from pathlib import Path
from collections import defaultdict, Counter
import math, gzip, json, sys, re

def stats(values):
    if not values: return None
    a = sorted(values)
    return dict(n=len(a), p50=a[int(.5*(len(a)-1))], p95=a[int(.95*(len(a)-1))],
                p99=a[int(.99*(len(a)-1))], maximum=a[-1], total=round(sum(a),3))

def analyze(root):
    events = defaultdict(list)
    starts, ends, capture, connected = [], [], [], []
    for path in root.rglob('*.jsonl.gz'):
        with gzip.open(path,'rt',encoding='utf-8') as stream:
            for line in stream:
                e=json.loads(line)
                k,p,w=e['kind'],e['payload'],e['worldTick']
                if k=='CaptureTiming': capture.append((p['snapshotNs']+p['hooksNs'])/1e6)
                if k=='ExecutionTiming': connected.append(p['connectedNs']/1e6)
                if k=='LeaseBound': starts.append(w)
                if k=='MissionEnded': ends.append(w)
                if k in ('WorldKeyframe','WorldDelta'):
                    p={field:p[field] for field in ('x','y','z','using','mining') if field in p}
                events[w].append((e['seq'], k, e['source'], p))
    log=(root/'client.log').read_text(encoding='utf8',errors='replace')
    server=re.findall(r'NATURAL_SERVER elapsed=(\d+).*',log)
    if not starts or not ends: return dict(status='incomplete',capture=stats(capture),connected=stats(connected))
    start,end=min(starts),max(ends)
    view={}; prev=None; last=None; seen=set(); path=0; up=down=0
    visits=0; purpose=''; useful=[]; categories=Counter(); overlap=Counter(); routes=Counter()
    cancels=Counter(); failures=Counter(); time=Counter(); stepTime=Counter(); goal=None; lastFailed=None
    nextFailures=Counter(); advisory=Counter(); samples=Counter(); receipts=Counter(); distance=Counter(); identical=0; subset=0; closed=None; phase=''
    gcfile=root/'run/gc.log'
    pauses=[float(x) for x in re.findall(r'Pause .*? ([0-9.]+)ms',gcfile.read_text())] if gcfile.exists() else []
    suspended=False
    nextFailMotion=Counter(); slow=Counter(); broken=Counter(); byItem=Counter()
    gaps=0; row=None; segments=[]; actualActive=[]
    for w in sorted(events):
        actions=set(); flags=set(); step=''; item=''; motion=0; current=purpose
        for seq,k,source,p in sorted(events[w]):
            if k in ('WorldDelta','WorldKeyframe'): view.update(p)
            if k=='RecordingClosed': closed=p
            if k=='MissionEnded': outcome=p
            if w<=start or w>end: continue
            if k=='LeaseEnded' and p.get('executor')=='CANCELLED_BY_GUARD': suspended=True
            if k=='LeaseBound': suspended=False
            if k=='RecordingGap': gaps+=1
            if k=='ExecutionTiming':
                actualActive.append(p['connectedNs']/1e6)
                if p['connectedNs']>1500000: slow[p.get('step') or p.get('phase') or 'idle']+=1
            if k=='Observed': samples[w]+=1
            if k=='ExecutionTiming': phase=p['phase']
            if k=='ActionAttempt': actions.add(source)
            if k=='DecisionPlanned' and source=='goal.execute': step=p.get('step','');item=p.get('item','')
            if k=='RouteRequested':
                row=dict(tick=w-start,purpose=p.get('purpose','unknown'),goals=p.get('goals'),nextFail=0,meters=0)
                segments.append(row)
                current=purpose=p.get('purpose','unknown');routes[purpose]+=1
                goal=(purpose,set(),tuple(math.floor(view[a]) for a in 'xyz'))
            if k=='RouteCandidate' and goal: goal[1].add(tuple(p['destination']['rows']))
            if k=='RouteState' and p.get('calculating',''): flags.add('calc')
            if k=='RouteState' and 'event' in p: advisory[p['event']]+=1
            if k=='RouteState' and p.get('event')=='NEXT_CALC_FAILED':
                nextFailures[current]+=1
                flags.add('nextFail')
                if row: row['nextFail']+=1
            if k=='RoutePublished' and p.get('status','')=='RETRY': flags.add('retry')
            if k=='RouteCancelled':
                reason=p.get('reason','unknown'); cancels[reason]+=1
                if row: row.update(reason=reason,duration=w-start-row['tick']+1)
                if goal and lastFailed and goal[0]==lastFailed[0] and goal[2]==lastFailed[2] and goal[1]:
                    if goal[1]<=lastFailed[1]: subset+=1
                    if goal[1]==lastFailed[1]: identical+=1
                lastFailed=goal if reason=='CALC_FAILED' else None
                purpose='';goal=None
            if k=='Failure': failures[p.get('primaryFailure','?')]+=1
            if k=='Receipt': receipts[p.get('item','?')]+=1;flags.add('receipt')
            if k=='PlacementAttempt': flags.add('place')
            if k=='Wait': flags.add('wait')
            if k=='DecisionTrace' and p.get('action')=='COLLECT': flags.add('pickup')
            if k=='ActionDenied': flags.add('denied')
            if k=='RouteRequested' and lastFailed: flags.add('retry')
        if not all(a in view for a in 'xyz'): continue
        pos=tuple(view[a] for a in 'xyz')
        if start<w<=end:
            cell=tuple(map(math.floor,pos))
            if last!=cell:
                visits+=cell in seen;seen.add(cell);last=cell
            if prev:
                motion=math.dist(prev,pos)
                path+=motion;up+=max(0,pos[1]-prev[1]);down+=max(0,prev[1]-pos[1])
                distance[current or 'off_route']+=motion
            if current and row:
                row['meters']=round(row['meters']+motion,4)
            if 'nextFail' in flags: nextFailMotion['moving' if motion>.001 else 'still']+=1
            home='RETURN' in current and 'SCAFFOLD' not in current
            mining=any(a.endswith(('.clickBlock','.onPlayerDamageBlock')) for a in actions)
            if mining: broken[item or 'none']+=1
            byItem[item or 'none']+=motion
            craft=step.startswith('CRAFT') or any('CraftingExecutor.handleContainerInput' in a for a in actions)
            pickup='PICKUP' in current or 'pickup' in flags or 'receipt' in flags
            combat=any(a.startswith('MeleeExecutor.') for a in actions)
            recover='REJOIN' in current or suspended or phase=='SUSPENDED' or 'ESCAPE' in current
            checks=[('place','place' in flags),('combat',combat),('eat/use',view.get('using')),
                    ('break',mining),('smelt',step=='SMELT'),('craft',craft),('pickup',pickup),
                    ('return',home),('recovery',recover),('move',motion>.001),
                    ('replan','retry' in flags),('plan','calc' in flags or phase=='PLANNING'),
                    ('wait','wait' in flags or bool(current)),('other',True)]
            categories[next(k for k,v in checks if v)]+=1
            overlap.update(k for k,v in checks[:-1] if v)
            time[current or 'off_route']+=1
            stepTime[item or 'none']+=1
            if mining or 'place' in flags or 'receipt' in flags or any(a.endswith(('.handleContainerInput','.attack')) for a in actions):
                useful.append(w)
        prev=pos
    assert sum(categories.values())==end-start, (start,end,categories)
    return dict(gc=stats(pauses),activeCore=stats(actualActive),slowTicks=slow,gaps=gaps,
                nextFailMotion=nextFailMotion,breakByItem=broken,metersByItem={k:round(v,1) for k,v in byItem.items()},
                segments=segments,start=start,end=end,ticks=end-start,server=server,closed=closed,observed=len(samples),
                outcome=outcome,advisory=advisory,nextFailures=nextFailures,capture=stats(capture),connected=stats(connected),exclusive=categories,
                overlap=overlap,meters=round(path,2),up=round(up,1),down=round(down,1),cells=len(seen),
                revisits=visits,requests=sum(routes.values()),routes=routes,time=time,items=stepTime,
                metersByRoute={k:round(v,1) for k,v in distance.items()},cancels=cancels,
                repeatedAfterCalcFailure=identical,subsetAfterCalcFailure=subset,failures=failures,receipts=receipts,
                usefulFraction=round(len(useful)/(end-start),4),gap=stats([b-a for a,b in zip(useful,useful[1:])]))
if __name__=='__main__':
    print(json.dumps(analyze(Path(sys.argv[1])),indent=2))
