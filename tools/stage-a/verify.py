"""Independent structural checks on sealed v2 rows. Prints failures, never repairs data."""
import collections
import json
from pathlib import Path
import sys
import replay as reader


def verify(run):
    manifest = reader.read(run)
    schema = json.loads(Path(__file__).with_name("event-v2.schema.json").read_text(encoding="utf8"))
    types = set(schema["properties"]["kind"]["enum"])
    required = set(schema["required"])
    common = set(schema["allOf"][0]["else"]["required"])
    parents, opened, bindings = {}, {}, {}
    counts, per_tick, by_owner = collections.Counter(), collections.Counter(), collections.Counter()
    errors = []
    ledger = reader.ProofLedger()
    unmatched = set()
    def expect(ok, label):
        if not ok:
            errors.append([seq,label])
    revision = None
    for row in reader.events(run,manifest):
        k, seq, p = row["kind"], row["seq"], row["payload"]
        receipt = ledger.feed(row)
        if receipt:
            unmatched.remove(receipt["seq"])
            counts["confirmedQuantity"]+=receipt["payload"]["count"]
        s = row.get("scope",{})
        expect(k in types and required <= row.keys(), "envelope")
        if k=="RecordingGap":
            errors.append([seq,"coverage lost"])
            revision=None
            continue
        expect(common <= row.keys(), "missing v2 fields")
        expect(set(schema["$defs"]["scope"]["required"]) <= s.keys(), "missing scope")
        world = (s["sessionRef"],s["generation"],s["life"])
        parent = row["parentSeq"]
        if parent:
            expect(parent in parents and parents[parent][1]==world, "missing or cross-world parent")
        if k=="WorldKeyframe":
            expect(p["baseRevision"]==0, "keyframe base")
            revision=(world,row["revision"])
        if k=="WorldDelta":
            expect(revision==(world,p["baseRevision"]) and row["revision"]==p["baseRevision"]+1, "delta base")
            revision=(world,row["revision"])
        if k=="LeaseBound":
            pair=(s["taskId"],s["taskTokenId"])
            expect(pair==(p["task"],p["token"]) and 0 not in pair and pair not in bindings, "lease")
            bindings[pair]=seq
        if k=="ActionAttempt":
            expect(row["decisionId"]==parent and parents.get(parent,())[:1]==("DecisionPlanned",), "decision")
            expect(row["actionId"]==row["attemptId"]==seq, "attempt identity")
            expect(revision==(world,row["revision"]), "action without world revision")
            expect(parents.get(row["observationId"],())[:2]==("Observed",world), "missing observation")
            expect("authorization" in p, "unknown authorization encoding")
            per_tick[row["tick"]]+=1
            by_owner[s["owner"]]+=1
            opened[seq]=row["source"]
        if k=="ActionEnded":
            expect(opened.pop(parent,None)==row["source"], "attempt pairing")
        if k=="Receipt":
            if reader.confirmed(row):
                expect((s["taskId"],s["taskTokenId"]) in bindings and parents.get(parent,())[:1]==("ProofObserved",), "unbound proof")
                unmatched.add(seq)
            elif p["attribution"]=="CONFIRMED":
                errors.append([seq,"unsafe attribution"])
        parents[seq]=(k,world)
        counts[k]+=1
        if k == "RecordingClosed":
            expect(not p["faults"] and not p["dropped"], "reported loss")
    for seq in sorted(unmatched):
        errors.append([seq, "unreconciled credit"])
    return dict(events=sum(v for k,v in counts.items() if k in types), violations=errors,
                openCalls=opened, sealedAndClosed=manifest["closed"] and not manifest["failure"] and not manifest["dropped"]
                and counts["RecordingClosed"]==1 and k=="RecordingClosed",
                attempts=counts["ActionAttempt"], owners=by_owner, multiAttemptTicks=sum(n>1 for n in per_tick.values()),
                maxAttemptsInTick=max(per_tick.values(),default=0), bindings=len(bindings),
                confirmedUnits=counts["confirmedQuantity"])


if __name__=="__main__":
    result=verify(Path(sys.argv[1]))
    print(json.dumps(result,indent=2))
    raise SystemExit(1 if result["violations"] or result["openCalls"] or not result["sealedAndClosed"] else 0)
