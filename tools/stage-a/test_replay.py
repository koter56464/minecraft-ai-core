import gzip
import hashlib
import json
from pathlib import Path
import re
import tempfile
import unittest
import replay as r
import verify


class ReplayTests(unittest.TestCase):
    def test_shelter_meal_requires_current_evidence(self):
        s=dict(lava=False,fire=False,airLatch=False,anchor=True,blast=False,hostile=False,
               health=8,food=15,hasFood=True,returnRequested=False)
        policy=dict(enabled=True,retreat=True,lowHealth=6,eat=True,lowFood=12,protectTool=False,proactive=True)
        self.assertEqual("NONE", r.guard(policy,s))
        s["localShelter"]=True
        self.assertEqual("EAT_FOOD", r.guard(policy,s))
        s["hostile"]=True
        self.assertEqual("RETREAT", r.guard(policy,s))

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.manifest = dict(schemaVersion=2,runId="raw-run",closed=True,lastSeq=2,limits=dict(before=10,after=5))
        self.rows = [
            dict(schemaVersion=2,seq=1,tick=1,monoNs=1,source="player",runId="raw-run",kind="WorldKeyframe",
                 revision=1,scope=dict(generation=1),payload=dict(baseRevision=0,x=1,keys=3)),
            dict(schemaVersion=2,seq=2,tick=2,monoNs=2,source="player",runId="raw-run",kind="WorldDelta",
                 revision=2,scope=dict(generation=1),payload=dict(baseRevision=1,x=2))]
        self.flush()

    def flush(self):
        blob=gzip.compress(b"".join((json.dumps(x)+"\n").encode() for x in self.rows))
        self.file=self.root/"1.jsonl.gz"
        self.file.write_bytes(blob)
        self.manifest["segments"]=[dict(file=self.file.name,first=1,last=len(self.rows),
                                        size=len(blob),sha256=hashlib.sha256(blob).hexdigest())]

    def test_v2_declares_literal_flight_events(self):
        here = Path(__file__).resolve().parent
        kinds = json.loads((here / "event-v2.schema.json").read_text(encoding="utf8"))["properties"]["kind"]["enum"]
        emitted = set()
        for folder in ["src/main/java", "fabric/src/client/java"]:
            sources = list((here.parents[1] / folder).rglob("*.java"))
            self.assertTrue(sources, folder)
            for path in sources:
                emitted.update(re.findall(r'\bFlight\.(?:event|linked)\(\s*"([^"]+)"', path.read_text(encoding="utf8")))
        self.assertIn("DecisionTrace", emitted)
        self.assertEqual(emitted - set(kinds), set())
        self.assertEqual(len(kinds), len(set(kinds)))

    def test_v2_unknown_kind_fails_verification(self):
        scope = dict(sessionRef=1, generation=1, life=1, missionId=0, taskId=0,
                     taskTokenId=0, epoch=1, owner="NONE", routeLeg=0)
        for row in self.rows:
            row.update(producer="client", scope=scope, worldTick=1, parentSeq=None, decisionId=None,
                       actionId=None, attemptId=None, observationId=None)
        self.rows[0].update(kind="UnregisteredEvent", payload={})
        self.rows[1].update(kind="RecordingClosed", payload=dict(dropped=0, faults=0))
        self.manifest.update(failure=None, dropped=0)
        self.flush()
        (self.root / "manifest.json").write_text(json.dumps(self.manifest), encoding="utf8")
        self.assertEqual(verify.verify(self.root)["violations"], [[1, "envelope"]])

    def test_loss_invalidates_state_until_keyframe(self):
        state=r.State()
        self.assertEqual(state.apply(self.rows[0])["x"],1)
        self.assertEqual(state.apply(self.rows[1])["keys"],3)
        self.assertIsNone(state.apply(dict(kind="RecordingGap",payload={})))
        self.assertIsNone(state.apply(self.rows[1]))
        self.assertEqual(state.apply(self.rows[0])["x"],1)

    def test_life_or_world_change_never_inherits_state(self):
        for key in ["generation","life","sessionRef"]:
            state=r.State()
            state.apply(self.rows[0])
            self.assertIsNone(state.apply(dict(self.rows[1],scope={key:2})))

    def test_integrity(self):
        self.assertEqual(len(list(r.events(self.root,self.manifest))),2)
        data=self.file.read_bytes()
        self.file.write_bytes(data[:-1]+bytes([data[-1]^1]))
        with self.assertRaisesRegex(ValueError,"SHA"):
            list(r.events(self.root,self.manifest))

    def test_order(self):
        self.rows[1]["seq"]=3
        self.flush()
        with self.assertRaisesRegex(ValueError,"order"):
            list(r.events(self.root,self.manifest))

    def test_export_projects_only_safe_fields(self):
        secrets=["secretText", "ownerName", "127.0.0.1:123", r"C:\Users\Private",
                 "1729-secret-seed","cab03210-1111-2222-3333-987654321abc","TOKEN123"]
        self.rows[0]["payload"].update(dict(zip(["chat","playerName","server","path","seed","uuid","token"],secrets)))
        self.rows[1]["source"]="ownerName"
        self.rows[1]["payload"]["reason"]="secretText"
        self.flush()
        out=self.root/"sanitized"
        r.export(self.root,self.manifest,1,out)
        text=out.read_text()
        for unsafe in secrets+["raw-run"]:
            self.assertNotIn(unsafe,text)
        self.assertEqual(len(text.splitlines()),3)
        with self.assertRaises(FileExistsError):
            r.export(self.root,self.manifest,1,out)

    def test_legacy(self):
        path=self.root/"legacy"
        path.write_text(json.dumps(dict(schemaVersion=1,frameCount=1,frames=[dict(taskId="private",playerX=512)])))
        r.legacy(path,self.root/"redacted")
        row=json.loads((self.root/"redacted").read_text())["frames"][0]
        self.assertEqual(row["x"],0)
        self.assertNotEqual(row["taskId"],"private")

    def test_integrated_batch_needs_lease_proofs_and_matching_inventory(self):
        s=dict(sessionRef=1,generation=1,life=1,missionId=1,taskId=2,taskTokenId=3,epoch=4,owner="AGENT")
        def row(n, kind, parent=0, src="integrated", **p):
            return dict(seq=n,source=src,kind=kind,scope=s,parentSeq=parent,payload=p)
        rows=[row(1,"LeaseBound",task=2,token=3),
              row(2,"ProofObserved",before=2,after=3,count=1,previous=0),
              row(3,"ProofObserved",before=3,after=5,count=2,previous=2),
              row(4,"Receipt",3,attribution="CONFIRMED",executor="CREDITED",before=2,count=3,links=2,token=3),
              row(5,"Reconciled",4,"inventory",matches=True,observed=5)]
        def replay(events):
            ledger=r.ProofLedger()
            return [hit for e in events if (hit:=ledger.feed(e))]
        self.assertEqual(replay(rows+rows[3:]),[rows[3]])
        for i in range(len(rows)):
            self.assertFalse(replay(rows[:i]+rows[i+1:]))
        for i in range(1,len(rows)):
            self.assertFalse(replay(rows[:i]+[row(6,"RecordingGap")]+rows[i:]))
        self.assertFalse(replay(rows[:-1]+[dict(rows[-1],payload=dict(matches=True,observed=4))]))
        self.assertFalse(replay(rows[:-1]+[dict(rows[-1],scope=dict(s,epoch=5))]))

    def test_executor_verdict_is_not_authorship(self):
        row=dict(scope=dict(owner="AGENT",taskTokenId=7),source="goal.pickup",kind="Receipt",
                 payload=dict(executor="CREDITED",attribution="CONFIRMED",token=7))
        self.assertFalse(r.confirmed(row))
        row["source"]="integrated"
        self.assertTrue(r.confirmed(row))
        row["scope"]["owner"]="HUMAN"
        self.assertFalse(r.confirmed(row))
        row["scope"].update(owner="AGENT",taskTokenId=8)
        self.assertFalse(r.confirmed(row))


if __name__=="__main__":
    unittest.main()
