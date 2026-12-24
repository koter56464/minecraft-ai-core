import unittest

from walking import analyze


def row(t, kind, owner="AGENT", mission=3, leg=1, **payload):
    return dict(kind=kind, worldTick=t, revision=t + 1,
                scope=dict(sessionRef=1, generation=1, life=1, missionId=mission,
                           routeLeg=leg, owner=owner), payload=payload)


def pose(t, z, yaw=0, **kwargs):
    return row(t, "WorldKeyframe", baseRevision=0, x=0, y=64, z=z, yaw=yaw, **kwargs)


class WalkingTests(unittest.TestCase):
    def test_timing_authority_and_backwards_distance(self):
        report = analyze([row(0, "LeaseBound"), row(0, "RouteRequested", purpose="GOAL_RETURN_HOME"),
                          pose(0, 0), pose(1, -.2), pose(2, -.4), pose(3, -.7, owner="GUARD"),
                          row(4, "LeaseBound"), pose(4, -.9, -180), pose(5, -1.1, 540),
                          row(5, "MissionEnded", executor="SUCCEEDED")])
        mission = report["missions"][0]
        self.assertEqual(5, mission["elapsed"])
        walk = mission["owners"]["AGENT"]
        self.assertEqual(4, walk["movingTicks"])
        self.assertEqual(.4, walk["backwardsXZ"])
        self.assertEqual([dict(first=1, last=2, leg=1, purpose="GOAL_RETURN_HOME")], walk["intervals"])
        self.assertEqual(1, mission["owners"]["GUARD"]["over90"])

    def test_gap_and_subthreshold_motion_never_create_a_step(self):
        report = analyze([row(0, "LeaseBound"), pose(0, 0), row(1, "RecordingGap"),
                          pose(2, -40), pose(3, -40.05), pose(5, -60), pose(6, -60)])
        self.assertEqual(1, report["recordingGaps"])
        m = report["missions"][0]
        self.assertIsNone(m["elapsed"])
        self.assertEqual(0, m["owners"]["AGENT"]["movingTicks"])
        self.assertIsNone(m["owners"]["AGENT"]["mean"])

    def test_deltas_stalls_and_verified_receipts(self):
        report = analyze([row(0, "LeaseBound"), pose(0, 0), row(1, "Observed", pathing=True),
                          row(1, "WorldDelta", baseRevision=1, z=.3), pose(2, .3), row(2, "Observed", pathing=True),
                          pose(3, .3), row(3, "Observed", pathing=True),
                          pose(4, .3, mining=True), row(4, "Observed", pathing=True),
                          pose(5, .3, yaw=30), row(5, "Observed", pathing=True),
                          row(5, "Receipt", item="minecraft:oak_log", count=1, attribution="UNCERTAIN"),
                          row(6, "Receipt", item="minecraft:oak_log", count=1, attribution="CONFIRMED",
                              executor="CREDITED")])
        m = report["missions"][0]
        self.assertEqual(6, m["firstLog"])
        self.assertEqual(2, m["owners"]["AGENT"]["longestStillPathTicks"])
        self.assertEqual(1, m["owners"]["AGENT"]["movingTicks"])

    def test_pathing_cannot_leak_into_idle_ticks_or_another_leg(self):
        gap = row(6, "RecordingGap")
        del gap["scope"]
        report = analyze([row(0, "LeaseBound"), pose(0, 0), pose(1, .2),
                          row(1, "Observed", pathing=True), pose(2, .2),
                          row(2, "Observed", pathing=False), pose(3, .2),
                          row(3, "Observed", leg=2, pathing=True), pose(4, .2), gap])
        self.assertEqual(0, report["missions"][0]["owners"]["AGENT"]["longestStillPathTicks"])
        self.assertEqual(1, report["recordingGaps"])

    def test_unrelated_sessions_do_not_share_motion(self):
        report = analyze([row(0, "LeaseBound"), pose(0, 0), pose(1, .2), row(1, "MissionEnded"),
                          row(4, "LeaseBound", mission=4), pose(4, -10, mission=4), pose(5, -9.9, mission=4)])
        self.assertEqual([0, 0], [m["owners"]["AGENT"]["over90"] for m in report["missions"]])
