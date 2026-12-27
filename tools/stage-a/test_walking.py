import unittest

from walking import analyze


def row(t, kind, owner="AGENT", mission=3, leg=1, **payload):
    return dict(kind=kind, worldTick=t, revision=t + 1,
                scope=dict(sessionRef=1, generation=1, life=1, missionId=mission,
                           routeLeg=leg, owner=owner), payload=payload)


def pose(t, z, yaw=0, **kwargs):
    return row(t, "WorldKeyframe", baseRevision=0, x=0, y=64, z=z, yaw=yaw, **kwargs)


class WalkingTests(unittest.TestCase):
    @staticmethod
    def landing(z=-13.98571576, block="air", y=68, **opts):
        events = [row(100, "LeaseBound"),
                  row(100, "RouteRequested", purpose="GOAL_EXCAVATION_STEP", goals=opts.get("goals", 1)),
                  row(100, "RouteCandidate", candidate=0,
                      destination=dict(rows=[22, 68, -15], truncated=opts.get("truncated", False))),
                  row(100, "WorldKeyframe", baseRevision=0, x=22.55, y=opts.get("start", 69),
                      z=-14.4, yaw=0, ground=True),
                  row(101, "WorldKeyframe", baseRevision=0, x=22.53, y=68.23, z=-14.08, yaw=0, ground=False)]
        if opts.get("gap"):
            events.append(row(101, "RecordingGap"))
        if opts.get("cancel"):
            events.append(row(101, "RouteCancelled"))
        events.append(row(102, "WorldKeyframe", baseRevision=0, x=22.52, y=y, z=z, yaw=0,
                          leg=opts.get("leg", 1), ground=opts.get("ground", True),
                          cells=dict(rows=[dict(dx=0, dy=-1, dz=0, block=block,
                                                collision=block == "solid", fluid=block == "water")])))
        if opts.get("epoch"):
            events[-1]["scope"]["epoch"] = 2
        mission, = analyze(events)["missions"]
        return mission["owners"].get("AGENT", {}).get("landingAlerts", [])

    def test_exact_step_and_center_support_are_separate_signals(self):
        alert, = self.landing()
        self.assertEqual(dict(tick=2, leg=1, purpose="GOAL_EXCAVATION_STEP",
                              overAir=True, stepMissXZ=.0143), alert)
        alert, = self.landing(block="solid")
        self.assertFalse(alert["overAir"])
        self.assertEqual(.0143, alert["stepMissXZ"])
        self.assertEqual([], self.landing(z=-14.3, block="solid"))
        alert, = self.landing(leg=0)
        self.assertTrue(alert["overAir"])
        self.assertIsNone(alert["stepMissXZ"])
        self.assertIsNone(alert["purpose"])

    def test_landing_does_not_infer_a_step_through_gaps_or_ambiguous_routes(self):
        for case in (dict(gap=True), dict(epoch=True), dict(ground=False), dict(y=68.125)):
            self.assertEqual([], self.landing(**case), case)
        for case in (dict(cancel=True), dict(truncated=True), dict(goals=2), dict(leg=2)):
            self.assertEqual([], self.landing(block="solid", **case), case)
        for material in ("water", "unknown", None):
            self.assertEqual([], self.landing(block=material, z=-14.5))
        for height in (67, 68):
            self.assertEqual([], self.landing(start=height, leg=0))

    def test_landing_continuity_across_multitick_overshoot_fluid_and_missing_ground(self):
        # Crossing the step lip one tick before touchdown still reports stepMissXZ.
        events = [row(100, "LeaseBound"),
                  row(100, "RouteRequested", purpose="GOAL_EXCAVATION_STEP", goals=1),
                  row(100, "RouteCandidate", candidate=0, destination=dict(rows=[22, 68, -15], truncated=False)),
                  row(100, "WorldKeyframe", baseRevision=0, x=22.55, y=69, z=-15.4, yaw=0, ground=True),
                  row(101, "WorldKeyframe", baseRevision=0, x=22.54, y=68.7, z=-14.6, yaw=0, ground=False),
                  row(102, "WorldKeyframe", baseRevision=0, x=22.53, y=68.3, z=-13.95, yaw=0, ground=False),
                  row(103, "WorldKeyframe", baseRevision=0, x=22.52, y=68, z=-13.85, yaw=0, ground=True,
                      cells=dict(rows=[dict(dx=0, dy=-1, dz=0, block="solid", collision=True, fluid=False)]))]
        alert, = analyze(events)["missions"][0]["owners"]["AGENT"]["landingAlerts"]
        self.assertEqual(dict(tick=3, leg=1, purpose="GOAL_EXCAVATION_STEP", overAir=False, stepMissXZ=.15), alert)

        # Swimming breaks launch height so climbing out of water onto a lower bank is not a descent alert.
        swim = [row(100, "LeaseBound"),
                row(100, "WorldKeyframe", baseRevision=0, x=0, y=69, z=0, yaw=0, ground=True),
                row(101, "WorldKeyframe", baseRevision=0, x=0, y=63.2, z=1, yaw=0, ground=False,
                    cells=dict(rows=[dict(dx=0, dy=0, dz=0, block="water", collision=False, fluid=True)])),
                row(102, "WorldKeyframe", baseRevision=0, x=0, y=64.3, z=2, yaw=0, ground=False),
                row(103, "WorldKeyframe", baseRevision=0, x=0, y=64, z=2.2, yaw=0, ground=True,
                    cells=dict(rows=[dict(dx=0, dy=-1, dz=0, block="air", collision=False, fluid=False)]))]
        self.assertEqual([], analyze(swim)["missions"][0]["owners"]["AGENT"]["landingAlerts"])

        # A missing ground flag mid-air breaks descending over-air continuity.
        unknown = [row(100, "LeaseBound"),
                   row(100, "WorldKeyframe", baseRevision=0, x=0, y=69, z=0, yaw=0, ground=True),
                   row(101, "WorldKeyframe", baseRevision=0, x=0, y=68.7, z=0.4, yaw=0, ground=False),
                   row(102, "WorldKeyframe", baseRevision=0, x=0, y=68.3, z=0.8, yaw=0),
                   row(103, "WorldKeyframe", baseRevision=0, x=0, y=68, z=1.1, yaw=0, ground=True,
                       cells=dict(rows=[dict(dx=0, dy=-1, dz=0, block="air", collision=False, fluid=False)]))]
        self.assertEqual([], analyze(unknown)["missions"][0]["owners"]["AGENT"]["landingAlerts"])

    @staticmethod
    def water_run(**options):
        events = [row(0, "LeaseBound"), row(0, "RouteRequested", purpose="GOAL_RETURN_HOME")]
        for t in range(31):
            leg = 2 if t >= 15 and options.get("switch") else 1
            wet = t % 2 == 0 and not options.get("dry")
            cells = dict(rows=[dict(dx=0, dz=0, dy=0 if wet else -1, fluid=True)])
            if t == 15 and options.get("gap"):
                events.append(row(t, "RecordingGap"))
            events.append(row(t, "WorldKeyframe", baseRevision=0, x=0, y=62.8 if wet else 63.2,
                              z=t * options.get("speed", .001), yaw=0, cells=cells, leg=leg))
            if t == 15 and options.get("missing"):
                continue
            events.append(row(t, "Observed", leg=leg, pathing=True, paused=t == 15 and options.get("pause")))
            if t >= 15 and options.get("epoch"):
                for event in events[-2:]:
                    event["scope"]["epoch"] = 2
        return analyze(events)["missions"][0]["owners"]["AGENT"]

    def test_bobbing_is_not_stationary_but_loses_horizontal_progress(self):
        result = self.water_run()
        self.assertEqual(0, result["longestStillPathTicks"])
        self.assertEqual([dict(first=1, last=30, leg=1, purpose="GOAL_RETURN_HOME", pathXZ=.03,
                               rangeY=.4, fluidTicks=15)], result["fluidHolds"])

    def test_water_requires_contact_slow_motion_and_continuous_path_evidence(self):
        for case in ("switch", "gap", "missing", "pause", "epoch", "dry", "speed"):
            with self.subTest(case=case):
                self.assertEqual([], self.water_run(**{case: .1 if case == "speed" else True})["fluidHolds"])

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

    def test_still_path_requires_continuous_authority_and_unpaused_observations(self):
        events = [row(0, "LeaseBound"), pose(0, 0)]
        for tick in range(1, 10):
            position = pose(tick, 0)
            observed = row(tick, "Observed", pathing=True, paused=tick == 2,
                           hold="HUMAN" if tick == 4 else "NONE")
            position["scope"]["epoch"] = 1 if tick < 6 else 2
            observed["scope"]["epoch"] = 1 if tick < 6 or tick == 8 else 2
            events.extend([position, observed])
        events[1]["scope"]["epoch"] = 1
        mission, = analyze(events)["missions"]
        self.assertEqual(1, mission["owners"]["AGENT"]["longestStillPathTicks"])

    def test_falling_is_not_a_stall_and_still_intervals_are_seekable(self):
        events = [row(100, "LeaseBound"), row(100, "RouteRequested", purpose="GOAL_PICKUP")]
        for i, y in enumerate([69, 68.7, 68.3, 68, 68, 68, 68]):
            events.append(row(100+i, "WorldKeyframe", baseRevision=0, x=0, y=y, z=0, yaw=0))
            events.append(row(100+i, "Observed", pathing=True))
        mission, = analyze(events)["missions"]
        agent = mission["owners"]["AGENT"]
        self.assertEqual(3, agent["longestStillPathTicks"])
        self.assertEqual([dict(first=4, last=6, leg=1, epoch=None, purpose="GOAL_PICKUP")],
                         agent["stillPathIntervals"])

    def test_food_end_after_lease_restores_parent_scope(self):
        # The recorder switches back to GOAL at LeaseEnded, before FOOD reports its result.
        rows = [dict(row(0, "LeaseBound"), source="GOAL"), pose(0, 0), pose(1, .2),
                row(1, "LeaseEnded"), dict(row(2, "LeaseBound", mission=9), source="FOOD"),
                pose(2, 1, mission=9), pose(3, 1.2, mission=9),
                row(3, "LeaseEnded", mission=9),
                dict(row(3, "MissionEnded", reason="FOOD_REPLENISHED"), source="FOOD"),
                dict(row(4, "LeaseBound"), source="GOAL"), pose(4, 2), pose(5, 1.8),
                dict(row(6, "MissionEnded", reason="HOME"), source="GOAL")]
        goal, food = analyze(rows)["missions"]
        self.assertEqual((6, "HOME"), (goal["elapsed"], goal["reason"]))
        self.assertEqual(2, goal["owners"]["AGENT"]["movingTicks"])
        self.assertEqual(1, goal["owners"]["AGENT"]["over90"])
        self.assertEqual((1, "FOOD_REPLENISHED"), (food["elapsed"], food["reason"]))
        self.assertEqual(1, food["owners"]["AGENT"]["movingTicks"])

    def test_food_outside_goal_can_end_without_current_mission(self):
        rows = [dict(row(0, "LeaseBound", mission=7), source="FOOD"), pose(0, 0, mission=7),
                pose(1, .2, mission=7), row(2, "LeaseEnded", mission=7),
                dict(row(2, "MissionEnded", mission=0, reason="FOOD_DONE"), source="FOOD")]
        food, = analyze(rows)["missions"]
        self.assertEqual((2, "FOOD_DONE"), (food["elapsed"], food["reason"]))

    def test_unrelated_sessions_do_not_share_motion(self):
        report = analyze([row(0, "LeaseBound"), pose(0, 0), pose(1, .2), row(1, "MissionEnded"),
                          row(4, "LeaseBound", mission=4), pose(4, -10, mission=4), pose(5, -9.9, mission=4)])
        self.assertEqual([0, 0], [m["owners"]["AGENT"]["over90"] for m in report["missions"]])
