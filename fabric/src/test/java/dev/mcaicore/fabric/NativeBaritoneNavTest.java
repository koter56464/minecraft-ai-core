package dev.mcaicore.fabric;

import baritone.api.IBaritone;
import baritone.api.behavior.IPathingBehavior;
import baritone.api.event.events.PathEvent;
import baritone.api.pathing.calc.IPath;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.path.IPathExecutor;
import baritone.api.process.ICustomGoalProcess;
import baritone.api.process.IMineProcess;
import baritone.api.utils.BetterBlockPos;
import baritone.api.utils.IInputOverrideHandler;
import baritone.api.utils.input.Input;
import dev.mcaicore.BlockValidationPort;
import dev.mcaicore.C4OakMission;
import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.ControlManager;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.GuardPlan;
import dev.mcaicore.GuardPort;
import dev.mcaicore.SafetyReading;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.SurvivalGuard;
import dev.mcaicore.TaskOutcome;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.slf4j.helpers.NOPLogger;

import static org.junit.jupiter.api.Assertions.*;

final class NativeBaritoneNavTest {
    @Test void cancellingTableApproachIsNotALandingOrPermissionToCancelAnotherGoal() {
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
        var world = new FakeWorldAccess();
        var token = new CoreEngine.Token(UUID.randomUUID(), 1L);
        var nav = new NativeBaritoneNavigator(port, world, () -> token, () -> { }, NOPLogger.NOP_LOGGER);
        var target = new Point(2, 63, -1);
        assertTrue(nav.startLeg("GOAL_RECLAIM_TABLE", List.of(target), target::equals, 1, 40));
        assertFalse(nav.settledAfterCancel());
        nav.cancelSafe("TABLE_STEP_CONTACT");
        var calls = List.copyOf(env.calls);
        env.pathing = true;
        assertFalse(nav.settledAfterCancel());
        env.pathing = false;
        env.calculating = true;
        assertFalse(nav.settledAfterCancel());
        env.calculating = false;
        env.customGoalActive = true;
        assertFalse(nav.settledAfterCancel());
        env.customGoalActive = false;
        env.currentPath = FakeBaritoneEnv.pathOf(BlockPos.ZERO);
        assertFalse(nav.settledAfterCancel());
        env.currentPath = null;
        var cell = new Point(1, 63, 0);
        world.player = new NativeBaritoneNavigator.PlayerState(cell, 1.6, 63.1, .5, 0, -.2, 0, false);
        assertFalse(nav.settledAfterCancel());
        world.player = new NativeBaritoneNavigator.PlayerState(cell, 1.6, 63, .5, .12, 0, 0, true);
        assertFalse(nav.settledAfterCancel());
        world.player = new NativeBaritoneNavigator.PlayerState(cell, 1.6, 63, .5, .01, 0, 0, true);
        world.nonStandable.add(cell);
        assertFalse(nav.settledAfterCancel());
        world.nonStandable.clear();
        assertTrue(nav.settledAfterCancel());
        assertEquals(calls, env.calls);
    }

    @Test void lowCeilingAboveALowerStanceCannotBeUsedAsADirectExitCue() {
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
        var world = new FakeWorldAccess();
        world.nonStandable.addAll(List.of(new Point(1,64,0), new Point(1,64,1),
                new Point(1,64,-1), new Point(0,64,2)));
        var token = new CoreEngine.Token(UUID.randomUUID(), 1L);
        var nav = new NativeBaritoneNavigator(port, world, () -> token, () -> { }, NOPLogger.NOP_LOGGER);
        var angles = new ArrayList<Float>();
        port.departureLook = (heading, epoch) -> {
            angles.add(heading);
            return NativeBaritoneNavigator.Alignment.TURNING;
        };
        var target = new Point(4, 62, 1);
        assertTrue(nav.startLeg("GOAL_ORE_APPROACH", List.of(target), target::equals, 1, 120));
        assertEquals(List.of(-180f), angles);
        assertFalse(env.customGoalActive);
        nav.cancelHard("DONE");
    }

    @Test void turnBeforeAnAdjacentDescentOnlyFromRestWithAnUnchangedLanding() {
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
        var world = new FakeWorldAccess();
        var token = new CoreEngine.Token(UUID.randomUUID(), 1L);
        var nav = new NativeBaritoneNavigator(port, world, () -> token, () -> { }, NOPLogger.NOP_LOGGER);
        var calls = new ArrayList<Float>();
        port.departureLook = (heading, epoch) -> {
            calls.add(heading);
            return NativeBaritoneNavigator.Alignment.TURNING;
        };
        var adjacent = new Point(1, 63, 0);
        for (var point : List.of(new Point(1, 64, 0), new Point(1, 62, 0), new Point(1, 63, 1))) {
            assertTrue(nav.startLeg("GOAL_EXCAVATION_STEP", List.of(point), point::equals, 1, 120));
            assertTrue(env.customGoalActive);
            nav.cancelHard("DONE");
        }
        assertTrue(calls.isEmpty());
        assertTrue(nav.startLeg("GOAL_EXCAVATION_STEP", List.of(adjacent), adjacent::equals, 4, 120));
        assertEquals(List.of(-90f), calls);
        assertFalse(env.customGoalActive);
        world.nonStandable.add(adjacent);
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(12));
        assertEquals("NO_SAFE_GOAL", nav.lastFailure());
        assertFalse(env.customGoalActive);
        world.nonStandable.clear();
        world.player = new NativeBaritoneNavigator.PlayerState(new Point(0, 64, 0), .5, 64, .5, .15, 0, 0, true);
        calls.clear();
        assertTrue(nav.startLeg("GOAL_EXCAVATION_STEP", List.of(adjacent), adjacent::equals, 15, 120));
        assertTrue(calls.isEmpty());
        assertTrue(env.customGoalActive);
        nav.cancelHard("DONE");
    }

    @Test void shortDownhillTableApproachTurnsBeforePublishingAndRechecksTheStance() {
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
        var world = new FakeWorldAccess();
        var token = new CoreEngine.Token(UUID.randomUUID(), 1L);
        var nav = new NativeBaritoneNavigator(port, world, () -> token, () -> {}, NOPLogger.NOP_LOGGER);
        var bearings = new ArrayList<Float>();
        port.departureLook = (heading, epoch) -> {
            bearings.add(heading);
            return NativeBaritoneNavigator.Alignment.TURNING;
        };
        for (var point : List.of(new Point(2, 64, -1), new Point(2, 62, -1), new Point(3, 63, 0))) {
            assertTrue(nav.startLeg("GOAL_RECLAIM_TABLE", List.of(point), point::equals, 1, 40));
            assertTrue(env.customGoalActive);
            nav.cancelHard("DONE");
        }
        assertTrue(bearings.isEmpty());
        var target = new Point(2, 63, -1);
        assertTrue(nav.startLeg("GOAL_RECLAIM_TABLE", List.of(target), target::equals, 2, 40));
        assertFalse(env.customGoalActive);
        assertEquals(-116.565, bearings.getFirst(), .01);
        world.nonStandable.add(target);
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(10));
        assertFalse(env.customGoalActive);
    }

    @Test void turnBeforeAnAdjacentReturnJumpButNeverAimBlindlyAtAPickup() {
        var env = new FakeBaritoneEnv();
        var world = new FakeWorldAccess();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
        var token = new CoreEngine.Token(UUID.randomUUID(), 1L);
        var nav = new NativeBaritoneNavigator(port, world, () -> token, () -> {}, NOPLogger.NOP_LOGGER);
        var headings = new ArrayList<Float>();
        port.departureLook = (heading, epoch) -> {
            headings.add(heading);
            return NativeBaritoneNavigator.Alignment.TURNING;
        };
        var up = new Point(0, 65, -1);
        assertTrue(nav.startLeg("GOAL_PICKUP", List.of(up), up::equals, 1, 40));
        assertTrue(env.customGoalActive);
        nav.cancelHard("DONE");
        for (var point : List.of(new Point(1, 65, -1), new Point(0, 64, -1), new Point(0, 65, -2))) {
            assertTrue(nav.startLeg("GOAL_EXCAVATION_BACKTRACK", List.of(point), point::equals, 2, 40));
            assertTrue(env.customGoalActive);
            nav.cancelHard("DONE");
        }
        assertTrue(headings.isEmpty());
        assertTrue(nav.startLeg("GOAL_EXCAVATION_BACKTRACK", List.of(up), up::equals, 3, 40));
        assertFalse(env.customGoalActive);
        assertEquals(180f, Math.abs(headings.getFirst()));
        world.addProtectedBlock(new BlockPos(0, 65, -1));
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(11));
        assertEquals("GOAL_IN_PROTECTED_AREA", nav.lastFailure());
        assertFalse(env.customGoalActive);
    }

    private static final class Descent {
        final FakeBaritoneEnv env = new FakeBaritoneEnv();
        final FakeWorldAccess world = new FakeWorldAccess();
        final AtomicReference<CoreEngine.Token> token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 1L));
        final Point target = new Point(1, 63, 0);
        final NativeBaritoneNavigator nav;

        Descent() {
            var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
            nav = new NativeBaritoneNavigator(port, world, token::get, () -> {}, NOPLogger.NOP_LOGGER);
            assertTrue(nav.startLeg("GOAL_EXCAVATION_STEP", List.of(target), target::equals, 1, 120));
            world.player = new NativeBaritoneNavigator.PlayerState(
                    new Point(1, 64, 0), 1.34, 64, .5, .11, -.078, 0, true);
        }

        void brake() {
            world.brakeDescent = true;
            assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(2));
            assertFalse(env.pathing);
            assertTrue(nav.isActive());
        }
    }

    @Test void earlyBrakeNeedsTwoQuietGroundedSamplesOnTheCertifiedLanding() {
        var d = new Descent();
        d.brake();
        var calls = List.copyOf(d.env.calls);
        d.world.player = new NativeBaritoneNavigator.PlayerState(d.target, 1.52, 63.92, .5, .03, -.15, 0, false);
        assertEquals(NativeBaritoneNavigator.Result.MOVING, d.nav.tick(3));
        assertEquals(NativeBaritoneNavigator.Result.MOVING, d.nav.tick(4));
        d.world.player = new NativeBaritoneNavigator.PlayerState(d.target, 1.65, 63, .5, .02, -.078, 0, true);
        d.env.nextPath = FakeBaritoneEnv.pathOf(new BlockPos(1, 63, 0));
        assertEquals(NativeBaritoneNavigator.Result.MOVING, d.nav.tick(5));
        d.env.nextPath = null;
        assertEquals(NativeBaritoneNavigator.Result.MOVING, d.nav.tick(6));
        assertEquals(NativeBaritoneNavigator.Result.REACHED, d.nav.tick(7));
        assertFalse(d.nav.isActive());
        assertEquals(calls, d.env.calls);
    }

    @Test void onlyRepeatedFailuresOnTheSamePartialDownhillSurveyCanEndItEarly() {
        for (String scenario : List.of("deadEnd", "air", "next", "replaced", "finished", "flat", "home", "goal", "tail", "ore")) {
            var env = new FakeBaritoneEnv();
            var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
            var world = new FakeWorldAccess();
            var token = new CoreEngine.Token(UUID.randomUUID(), 1L);
            var nav = new NativeBaritoneNavigator(port, world, () -> token, () -> { }, NOPLogger.NOP_LOGGER);
            Point target = new Point(5, 61, 0);
            String purpose = scenario.equals("home") ? "GOAL_RETURN_HOME" : "GOAL_EXPLORE_CHUNK";
            if (scenario.equals("ore")) purpose = "GOAL_ORE_APPROACH";
            assertTrue(nav.startLeg(purpose, List.of(target), target::equals, 1, 120));
            BlockPos end = new BlockPos(scenario.equals("goal") ? 5 : 3, scenario.equals("flat") ? 64 : 61, 0);
            env.currentPath = scenario.equals("tail")
                    ? FakeBaritoneEnv.pathFor(env.goal, new BlockPos(5, 61, 0), end)
                    : FakeBaritoneEnv.pathFor(env.goal, end);
            nav.onPathEvent(PathEvent.NEXT_CALC_FAILED);
            nav.onPathEvent(PathEvent.NEXT_CALC_FAILED);
            assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(2), scenario);
            nav.onPathEvent(PathEvent.NEXT_CALC_FAILED);
            assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(3), scenario);
            switch (scenario) {
                case "next" -> env.nextPath = FakeBaritoneEnv.pathFor(env.goal, end);
                case "replaced" -> env.currentPath = FakeBaritoneEnv.pathFor(env.goal, end);
                case "finished" -> nav.onPathEvent(PathEvent.NEXT_SEGMENT_CALC_FINISHED);
                case "air" -> world.player = new NativeBaritoneNavigator.PlayerState(
                        new Point(0, 64, 0), .5, 64, .5, .15, -.1, 0, false);
            }
            nav.onPathEvent(PathEvent.NEXT_CALC_FAILED);
            nav.onPathEvent(PathEvent.NEXT_SEGMENT_CALC_STARTED);
            assertEquals(scenario.equals("deadEnd") ? NativeBaritoneNavigator.Result.FAILED
                    : NativeBaritoneNavigator.Result.MOVING, nav.tick(4), scenario);
            if (scenario.equals("deadEnd")) assertEquals("CALC_FAILED", nav.lastFailure());
        }
    }

    @Test void surveyBrakesBeforeALedgeAndAcceptsOnlyAnAdjacentSafeStopInTheVisitedChunk() {
        for (int x : List.of(5, 15)) {
            var env = new FakeBaritoneEnv();
            var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
            var world = new FakeWorldAccess();
            var token = new CoreEngine.Token(UUID.randomUUID(), 1L);
            var nav = new NativeBaritoneNavigator(port, world, () -> token, () -> { }, NOPLogger.NOP_LOGGER);
            Point target = new Point(x, 64, 0);
            world.nonStandable.add(new Point(x, 64, 1));
            assertTrue(nav.startLeg("GOAL_EXPLORE_CHUNK", List.of(target), target::equals, 1, 120));
            world.player = new NativeBaritoneNavigator.PlayerState(target, x + .97, 64, .80, .11, 0, .10, true);
            assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(2));
            assertFalse(env.pathing);
            world.player = new NativeBaritoneNavigator.PlayerState(
                    new Point(x + 1, 64, 0), x + 1.08, 64, .90, .02, 0, .02, true);
            if (x == 15) {
                assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(3));
                assertEquals("DRIFTED_DURING_SETTLE", nav.lastFailure());
            } else {
                assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(3));
                assertEquals(NativeBaritoneNavigator.Result.REACHED, nav.tick(4));
            }
        }
    }

    @Test void surveyDetourAbortAppliesOnlyToGroundedDryExploreLegs() {
        for (String scenario : List.of("explore", "home", "air", "water")) {
            var env = new FakeBaritoneEnv();
            var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
            var world = new FakeWorldAccess();
            world.travelRadius = 80;
            world.inWater = scenario.equals("water");
            var token = new CoreEngine.Token(UUID.randomUUID(), 1L);
            var nav = new NativeBaritoneNavigator(port, world, () -> token, () -> { }, NOPLogger.NOP_LOGGER);
            Point target = new Point(20, 64, 0);
            String purpose = scenario.equals("home") ? "GOAL_RETURN_HOME" : "GOAL_EXPLORE_CHUNK";
            assertTrue(nav.startLeg(purpose, List.of(target), target::equals, 1, 120));
            double x = 0.5, z = 0.5;
            NativeBaritoneNavigator.Result last = NativeBaritoneNavigator.Result.MOVING;
            for (int t = 2; t <= 62; t++) {
                z += 1.0; // Walk perpendicular (60 blocks) while staying >20 blocks from target.
                boolean grounded = !scenario.equals("air");
                world.player = new NativeBaritoneNavigator.PlayerState(
                        new Point((int) Math.floor(x), 64, (int) Math.floor(z)), x, 64, z, 0, 0, .15, grounded);
                last = nav.tick(t);
                if (last != NativeBaritoneNavigator.Result.MOVING) break;
            }
            if (scenario.equals("explore")) {
                assertEquals(NativeBaritoneNavigator.Result.FAILED, last, scenario);
                assertEquals("SURVEY_DETOUR_LIMIT", nav.lastFailure());
            } else {
                assertEquals(NativeBaritoneNavigator.Result.MOVING, last, scenario);
            }
        }
    }

    @Test void explorationHandsOffOnGroundedContactWithoutWaitingForBraking() {
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
        var world = new FakeWorldAccess();
        var token = new CoreEngine.Token(UUID.randomUUID(), 1L);
        var nav = new NativeBaritoneNavigator(port, world, () -> token, () -> { }, NOPLogger.NOP_LOGGER);
        Point target = new Point(5, 64, 0);
        assertTrue(nav.startLeg("GOAL_EXPLORE_CHUNK", List.of(target), target::equals, 1, 120));
        world.player = new NativeBaritoneNavigator.PlayerState(target, 5.3, 64.2, .5, .15, -.1, 0, false);
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(2));
        world.player = new NativeBaritoneNavigator.PlayerState(target, 5.5, 64, .5, .14, 0, 0, true);
        assertEquals(NativeBaritoneNavigator.Result.REACHED, nav.tick(3));
        assertFalse(nav.isActive());
        assertEquals(NativeBaritoneNavigator.InputOwner.NONE, nav.inputOwner());
    }

    @Test void ordinaryDescentKeepsFlowThroughAndNeverBrakesOnAirborneContact() {
        var d = new Descent();
        assertEquals(NativeBaritoneNavigator.Result.MOVING, d.nav.tick(2));
        assertTrue(d.env.pathing);
        d.world.brakeDescent = true;
        d.world.player = new NativeBaritoneNavigator.PlayerState(
                new Point(1, 64, 0), 1.34, 64, .5, .11, -.078, 0, false);
        assertEquals(NativeBaritoneNavigator.Result.MOVING, d.nav.tick(3));
        assertTrue(d.env.pathing);
        d.world.player = new NativeBaritoneNavigator.PlayerState(d.target, 1.65, 63, .5, .11, -.078, 0, true);
        assertEquals(NativeBaritoneNavigator.Result.REACHED, d.nav.tick(4));
    }

    @Test void brakingDoesNotPermitDriftTimeoutLostSupportOrAStaleToken() {
        for (String reason : List.of("DRIFTED_DURING_SETTLE", "ARRIVAL_SETTLE_TIMEOUT",
                "NO_SAFE_GOAL", "GOAL_IN_PROTECTED_AREA", "TOKEN_OR_EPOCH_INVALIDATED")) {
            var d = new Descent();
            d.brake();
            long tick = 3;
            switch (reason) {
                case "DRIFTED_DURING_SETTLE" -> d.world.player = new NativeBaritoneNavigator.PlayerState(
                        new Point(2, 63, 0), 2.01, 63, .5, .02, -.078, 0, true);
                case "ARRIVAL_SETTLE_TIMEOUT" -> tick = 2 + NativeBaritoneNavigator.SETTLE_TIMEOUT_TICKS;
                case "NO_SAFE_GOAL" -> d.world.nonStandable.add(d.target);
                case "GOAL_IN_PROTECTED_AREA" -> d.world.addProtectedBlock(new BlockPos(1, 63, 0));
                case "TOKEN_OR_EPOCH_INVALIDATED" -> d.token.set(null);
            }
            assertEquals(NativeBaritoneNavigator.Result.FAILED, d.nav.tick(tick));
            assertEquals(reason, d.nav.lastFailure());
            assertFalse(d.nav.isActive());
        }
    }

    @Test void newAuthorityNeedsAnotherInitialTurnButRelaysDoNot() {
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
        var token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 1L));
        var nav = new NativeBaritoneNavigator(port, new FakeWorldAccess(), token::get, () -> { }, NOPLogger.NOP_LOGGER);
        var epochs = new ArrayList<Long>();
        port.departureLook = (heading, epoch) -> {
            epochs.add(epoch);
            return NativeBaritoneNavigator.Alignment.READY;
        };
        var target = new Point(0, 64, -8);
        for (long epoch : List.of(1L, 1L, 4L)) {
            if (token.get().controlEpoch() != epoch) token.set(new CoreEngine.Token(UUID.randomUUID(), epoch));
            assertTrue(nav.startLeg("GOAL_ORE_APPROACH", List.of(target), target::equals, 10, 120));
            nav.cancelHard("DONE");
        }
        assertEquals(List.of(1L, 4L), epochs);
    }

    @Test void turnOnlyTemporarilyPausesTheExactExecutorAtItsFirstStep() {
        var route = new baritone.api.pathing.goals.GoalBlock(1, 62, 3);
        var other = new baritone.api.pathing.goals.GoalBlock(1, 62, 3);
        assertTrue(WalkStartProcess.atStart(route, route, route, 0));
        assertFalse(WalkStartProcess.atStart(route, other, route, 0));
        assertFalse(WalkStartProcess.atStart(route, route, other, 0));
        assertFalse(WalkStartProcess.atStart(route, route, route, 1));
        assertFalse(WalkStartProcess.atStart(null, null, null, 0));
        var request = new java.util.concurrent.atomic.AtomicBoolean(true);
        var pause = new WalkStartProcess(request::get);
        assertTrue(pause.isActive());
        assertTrue(pause.isTemporary());
        var cmd = pause.onTick(false, true);
        assertEquals(baritone.api.process.PathingCommandType.REQUEST_PAUSE, cmd.commandType);
        assertNull(cmd.goal);
        request.set(false);
        assertFalse(pause.isActive());
    }

    @Test void turnsFromRestBeforeIssuingExactlyOneGoalAndNeverWritesKeys() {
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
        var world = new FakeWorldAccess();
        var tok = new CoreEngine.Token(UUID.randomUUID(), 1L);
        var nav = new NativeBaritoneNavigator(port, world, () -> tok, () -> { }, NOPLogger.NOP_LOGGER);
        var target = new Point(0, 64, -8);
        var calls = new AtomicInteger();
        port.departureLook = (heading, epoch) -> {
            assertEquals(1L, epoch);
            assertEquals(180f, Math.abs(heading));
            return calls.incrementAndGet() < 4 ? NativeBaritoneNavigator.Alignment.TURNING
                    : NativeBaritoneNavigator.Alignment.READY;
        };
        assertTrue(nav.startLeg("GOAL_RETURN_HOME", List.of(target), target::equals, 10, 120));
        for (int t = 10; t <= 12; t++) {
            assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(t));
            assertFalse(env.customGoalActive);
            assertFalse(env.inputHandler.isInputForcedDown(Input.MOVE_FORWARD));
        }
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(13));
        assertTrue(env.customGoalActive);
        assertEquals(1, java.util.Collections.frequency(env.calls, "setGoalAndPath"));
    }

    @Test void pendingTurnFailsClosedOnRevocationProtectionOrForeignPath() {
        for (int reason = 0; reason < 5; reason++) {
            var env = new FakeBaritoneEnv();
            var settings = new FakeSettings();
            var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(settings), () -> true);
            port.departureLook = (heading, epoch) -> NativeBaritoneNavigator.Alignment.TURNING;
            var world = new FakeWorldAccess();
            var token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 1L));
            var nav = new NativeBaritoneNavigator(port, world, token::get, () -> { }, NOPLogger.NOP_LOGGER);
            var target = new Point(0, 64, -8);
            assertTrue(nav.startLeg("GOAL_ORE_APPROACH", List.of(target), target::equals, 10, 120));
            switch (reason) {
                case 0 -> token.set(null);
                case 1 -> world.addProtectedBlock(new BlockPos(0, 64, -8));
                case 2 -> env.customGoalActive = true;
                case 3 -> nav.cancelHard("HUMAN");
                case 4 -> port.departureLook = (heading, epoch) -> NativeBaritoneNavigator.Alignment.DENIED;
            }
            assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(18));
            assertFalse(nav.isActive());
            assertFalse(env.calls.contains("setGoalAndPath"));
            assertFalse(env.calls.contains("onLostControl"));
            assertTrue(settings.allowBreak);
        }
    }


    @Test void onlyNearbyGroundedRelaysCanReopenTheHomeEndpoint() {
        var home = new BlockPos(-7, 42, 18);
        assertTrue(NativeBaritoneNavigator.nearHomeAfterRelay(home.east().north(), home, true));
        assertFalse(NativeBaritoneNavigator.nearHomeAfterRelay(home.below(), home, true));
        assertFalse(NativeBaritoneNavigator.nearHomeAfterRelay(home.east(4), home, true));
        assertFalse(NativeBaritoneNavigator.nearHomeAfterRelay(home.west(), home, false));
    }


    // --------------------------------------------------------- test doubles

    private static class FakeSettings implements BaritoneSettingsScope.SettingsAccess {
        boolean allowBreak = true, allowPlace = true, allowPlaceInFluidsSource = true,
                allowPlaceInFluidsFlow = true, backfill = true, autoTool = true,
                allowInventory = true, rightClickContainerOnArrival = true, enterPortal = true,
                disconnectOnArrival = true, chatControl = true, chatControlAnyway = true,
                allowParkour = true, allowParkourAscend = true, allowParkourPlace = true,
                allowWaterBucketFall = true, allowDownward = true, allowVines = true,
                allowSprint = true, sprintAscends = true, sprintInWater = true, sprintJumping = true,
                allowSwimming = true, assumeWalkOnWater = true, assumeWalkOnLava = true,
                assumeStep = true, assumeSafeWalk = true, strictLiquidCheck = false,
                replantCrops = true, replantNetherWart = true, mineScanDroppedItems = true;
        int maxFallHeightNoWater = 10;
        int maxFallHeightBucket = 20;

        @Override public boolean allowBreak() { return allowBreak; }
        @Override public void allowBreak(boolean v) { allowBreak = v; }
        @Override public boolean allowPlace() { return allowPlace; }
        @Override public void allowPlace(boolean v) { allowPlace = v; }
        @Override public boolean allowPlaceInFluidsSource() { return allowPlaceInFluidsSource; }
        @Override public void allowPlaceInFluidsSource(boolean v) { allowPlaceInFluidsSource = v; }
        @Override public boolean allowPlaceInFluidsFlow() { return allowPlaceInFluidsFlow; }
        @Override public void allowPlaceInFluidsFlow(boolean v) { allowPlaceInFluidsFlow = v; }
        @Override public boolean backfill() { return backfill; }
        @Override public void backfill(boolean v) { backfill = v; }
        @Override public boolean autoTool() { return autoTool; }
        @Override public void autoTool(boolean v) { autoTool = v; }
        @Override public boolean allowInventory() { return allowInventory; }
        @Override public void allowInventory(boolean v) { allowInventory = v; }
        @Override public boolean rightClickContainerOnArrival() { return rightClickContainerOnArrival; }
        @Override public void rightClickContainerOnArrival(boolean v) { rightClickContainerOnArrival = v; }
        @Override public boolean enterPortal() { return enterPortal; }
        @Override public void enterPortal(boolean v) { enterPortal = v; }
        @Override public boolean disconnectOnArrival() { return disconnectOnArrival; }
        @Override public void disconnectOnArrival(boolean v) { disconnectOnArrival = v; }
        @Override public boolean chatControl() { return chatControl; }
        @Override public void chatControl(boolean v) { chatControl = v; }
        @Override public boolean chatControlAnyway() { return chatControlAnyway; }
        @Override public void chatControlAnyway(boolean v) { chatControlAnyway = v; }
        private boolean allowDiagonalDescend;
        @Override public boolean allowDiagonalDescend() { return allowDiagonalDescend; }
        @Override public void allowDiagonalDescend(boolean v) { allowDiagonalDescend = v; }
        private boolean allowDiagonalAscend;
        @Override public boolean allowDiagonalAscend() { return allowDiagonalAscend; }
        @Override public void allowDiagonalAscend(boolean v) { allowDiagonalAscend = v; }
        @Override public boolean allowParkour() { return allowParkour; }
        @Override public void allowParkour(boolean v) { allowParkour = v; }
        @Override public boolean allowParkourAscend() { return allowParkourAscend; }
        @Override public void allowParkourAscend(boolean v) { allowParkourAscend = v; }
        @Override public boolean allowParkourPlace() { return allowParkourPlace; }
        @Override public void allowParkourPlace(boolean v) { allowParkourPlace = v; }
        @Override public boolean allowWaterBucketFall() { return allowWaterBucketFall; }
        @Override public void allowWaterBucketFall(boolean v) { allowWaterBucketFall = v; }
        @Override public boolean allowDownward() { return allowDownward; }
        @Override public void allowDownward(boolean v) { allowDownward = v; }
        @Override public boolean allowVines() { return allowVines; }
        @Override public void allowVines(boolean v) { allowVines = v; }
        @Override public boolean allowSprint() { return allowSprint; }
        @Override public void allowSprint(boolean v) { allowSprint = v; }
        @Override public boolean sprintAscends() { return sprintAscends; }
        @Override public void sprintAscends(boolean v) { sprintAscends = v; }
        @Override public boolean sprintInWater() { return sprintInWater; }
        @Override public void sprintInWater(boolean v) { sprintInWater = v; }
        @Override public boolean sprintJumping() { return sprintJumping; }
        @Override public void sprintJumping(boolean v) { sprintJumping = v; }
        @Override public boolean allowSwimming() { return allowSwimming; }
        @Override public void allowSwimming(boolean v) { allowSwimming = v; }
        @Override public boolean assumeWalkOnWater() { return assumeWalkOnWater; }
        @Override public void assumeWalkOnWater(boolean v) { assumeWalkOnWater = v; }
        @Override public boolean assumeWalkOnLava() { return assumeWalkOnLava; }
        @Override public void assumeWalkOnLava(boolean v) { assumeWalkOnLava = v; }
        @Override public boolean assumeStep() { return assumeStep; }
        @Override public void assumeStep(boolean v) { assumeStep = v; }
        @Override public boolean assumeSafeWalk() { return assumeSafeWalk; }
        @Override public void assumeSafeWalk(boolean v) { assumeSafeWalk = v; }
        @Override public boolean strictLiquidCheck() { return strictLiquidCheck; }
        @Override public void strictLiquidCheck(boolean v) { strictLiquidCheck = v; }
        @Override public boolean replantCrops() { return replantCrops; }
        @Override public void replantCrops(boolean v) { replantCrops = v; }
        @Override public boolean replantNetherWart() { return replantNetherWart; }
        @Override public void replantNetherWart(boolean v) { replantNetherWart = v; }
        @Override public boolean mineScanDroppedItems() { return mineScanDroppedItems; }
        @Override public void mineScanDroppedItems(boolean v) { mineScanDroppedItems = v; }
        @Override public int maxFallHeightNoWater() { return maxFallHeightNoWater; }
        @Override public void maxFallHeightNoWater(int v) { maxFallHeightNoWater = v; }
        @Override public int maxFallHeightBucket() { return maxFallHeightBucket; }
        @Override public void maxFallHeightBucket(int v) { maxFallHeightBucket = v; }
    }

    private static final class FakeBaritoneEnv {
        Goal goal;
        boolean pathing;
        boolean calculating;
        boolean customGoalActive;
        boolean mineActive;
        boolean cancelEverythingReturns = true;
        boolean throwOnSetGoalAndPath;
        IPathExecutor currentPath;
        IPathExecutor nextPath;
        final Map<Input, Boolean> forcedInputs = new EnumMap<>(Input.class);
        final List<String> calls = new ArrayList<>();

        final IInputOverrideHandler inputHandler = (IInputOverrideHandler) Proxy.newProxyInstance(
                FakeBaritoneEnv.class.getClassLoader(),
                new Class<?>[]{IInputOverrideHandler.class},
                (p, m, args) -> switch (m.getName()) {
                    case "setInputForceState" -> { forcedInputs.put((Input) args[0], (Boolean) args[1]); yield null; }
                    case "isInputForcedDown" -> forcedInputs.getOrDefault((Input) args[0], false);
                    case "clearAllKeys" -> { calls.add("clearAllKeys"); forcedInputs.clear(); yield null; }
                    default -> null;
                });

        final ICustomGoalProcess customGoalProcess = (ICustomGoalProcess) Proxy.newProxyInstance(
                FakeBaritoneEnv.class.getClassLoader(),
                new Class<?>[]{ICustomGoalProcess.class},
                (p, m, args) -> switch (m.getName()) {
                    case "setGoalAndPath" -> {
                        calls.add("setGoalAndPath");
                        if (throwOnSetGoalAndPath) throw new RuntimeException("simulated baritone fault");
                        goal = (Goal) args[0];
                        customGoalActive = true;
                        pathing = true;
                        yield null;
                    }
                    case "onLostControl" -> {
                        calls.add("onLostControl");
                        customGoalActive = false;
                        yield null;
                    }
                    case "isActive" -> customGoalActive;
                    case "getGoal", "mostRecentGoal" -> goal;
                    default -> null;
                });

        final IMineProcess mineProcess = (IMineProcess) Proxy.newProxyInstance(
                FakeBaritoneEnv.class.getClassLoader(),
                new Class<?>[]{IMineProcess.class},
                (p, m, args) -> switch (m.getName()) {
                    case "cancel" -> { calls.add("mineCancel"); mineActive = false; yield null; }
                    case "isActive" -> mineActive;
                    default -> null;
                });

        final IPathingBehavior pathingBehavior = (IPathingBehavior) Proxy.newProxyInstance(
                FakeBaritoneEnv.class.getClassLoader(),
                new Class<?>[]{IPathingBehavior.class},
                (p, m, args) -> switch (m.getName()) {
                    case "getGoal" -> goal;
                    case "isPathing" -> pathing;
                    case "getInProgress" -> calculating ? Optional.of(new Object()) : Optional.empty();
                    case "cancelEverything" -> {
                        calls.add("cancelEverything");
                        if (cancelEverythingReturns) {
                            pathing = false;
                            calculating = false;
                            customGoalActive = false;
                        }
                        yield cancelEverythingReturns;
                    }
                    case "forceCancel" -> {
                        calls.add("forceCancel");
                        pathing = false;
                        calculating = false;
                        customGoalActive = false;
                        yield null;
                    }
                    case "getCurrent" -> currentPath;
                    case "getNext" -> nextPath;
                    default -> null;
                });

        final IBaritone baritone = (IBaritone) Proxy.newProxyInstance(
                FakeBaritoneEnv.class.getClassLoader(),
                new Class<?>[]{IBaritone.class},
                (p, m, args) -> switch (m.getName()) {
                    case "getPathingBehavior" -> pathingBehavior;
                    case "getCustomGoalProcess" -> customGoalProcess;
                    case "getMineProcess" -> mineProcess;
                    case "getInputOverrideHandler" -> inputHandler;
                    default -> null;
                });

        static IPathExecutor pathOf(BlockPos... positions) {
            return pathFor(null, positions);
        }

        static IPathExecutor pathFor(Goal goal, BlockPos... positions) {
            List<BetterBlockPos> better = new ArrayList<>();
            for (BlockPos p : positions) better.add(new BetterBlockPos(p));
            IPath path = (IPath) Proxy.newProxyInstance(
                    FakeBaritoneEnv.class.getClassLoader(),
                    new Class<?>[]{IPath.class},
                    (p, m, args) -> switch (m.getName()) {
                        case "positions" -> better;
                        case "getGoal" -> goal;
                        default -> null;
                    });
            return (IPathExecutor) Proxy.newProxyInstance(
                    FakeBaritoneEnv.class.getClassLoader(),
                    new Class<?>[]{IPathExecutor.class},
                    (p, m, args) -> switch (m.getName()) {
                        case "getPath" -> path;
                        case "getPosition" -> 0;
                        default -> null;
                    });
        }
    }

    private static final class FakeWorldAccess implements NativeBaritoneNavigator.WorldAccess {
        boolean brakeDescent;
        @Override public boolean shouldBrakeDescent(Point landing) { return brakeDescent; }
        boolean pickupExit;
        @Override public boolean hasPickupExit(BlockPos landing, BlockPos departure) { return pickupExit; }
        boolean inWater;
        @Override public boolean isPlayerInWater() { return inWater; }
        NativeBaritoneNavigator.PlayerState player = new NativeBaritoneNavigator.PlayerState(
                new Point(0, 64, 0), 0.5, 64.0, 0.5, 0.0, 0.0, 0.0, true);
        int travelRadius = 20;
        final Set<BlockPos> protectedBlocks = new HashSet<>();
        long protectionRevision;
        final Set<BlockPos> unloadedBlocks = new HashSet<>();
        final Set<Point> nonStandable = new HashSet<>();
        final Set<BlockPos> waterSurface = new HashSet<>();
        final Set<BlockPos> openWaterSurface = new HashSet<>();
        final Set<BlockPos> lowWaterCeiling = new HashSet<>();
        final AtomicInteger waterCeilingQueries = new AtomicInteger();

        @Override public boolean isWaterSurface(BlockPos pos) { return waterSurface.contains(pos); }
        @Override public boolean isOpenWaterSurface(BlockPos pos) { return openWaterSurface.contains(pos); }
        @Override public boolean hasLowWaterCeiling(BlockPos pos) {
            waterCeilingQueries.incrementAndGet();
            return lowWaterCeiling.contains(pos);
        }

        void addProtectedBlock(BlockPos pos) {
            if (protectedBlocks.add(pos)) protectionRevision++;
        }

        @Override public NativeBaritoneNavigator.PlayerState player() { return player; }
        @Override public boolean isChunkLoaded(BlockPos pos) { return !unloadedBlocks.contains(pos); }
        @Override public boolean isStandable(Point pos) { return !nonStandable.contains(pos); }
        @Override public boolean isWithinTravelBounds(BlockPos pos) {
            return pos.distSqr(new BlockPos(0, 64, 0)) <= (double) travelRadius * travelRadius;
        }
        @Override public boolean isProtected(BlockPos pos) { return protectedBlocks.contains(pos); }
        @Override public long protectionRevision() { return protectionRevision; }
    }

    private static final class FakeGuardPort implements GuardPort {
        final Runnable onStopTask;
        final Runnable onStopAll;
        final Runnable onResume;
        final AtomicInteger guardSteps = new AtomicInteger();
        GuardPlan plan = GuardPlan.SAFE;
        boolean safetyRestored;

        FakeGuardPort(Runnable onStopTask, Runnable onStopAll, Runnable onResume) {
            this.onStopTask = onStopTask;
            this.onStopAll = onStopAll;
            this.onResume = onResume;
        }

        @Override public Map<String, Integer> inventorySnapshot() { return Map.of(); }
        @Override public int inventoryCount(String itemId) { return 0; }
        @Override public boolean hasUsablePickaxe() { return true; }
        @Override public SafetyReading readSafety() {
            return new SafetyReading(true, false, false, 300, 300, 20, true, true, false, true, true, true);
        }
        @Override public void setSafetyRestored(boolean restored) { safetyRestored = restored; }
        @Override public boolean isGuardSafetyRestored() { return safetyRestored; }
        @Override public void setGuardPlan(GuardPlan next) { plan = next; }
        @Override public void stopTaskMovement() { onStopTask.run(); }
        @Override public void pauseTaskMovement() { }
        @Override public void resumeOrReplanTaskMovement() { onResume.run(); }
        @Override public void stopAllMovement() { onStopAll.run(); }
        @Override public void performGuardStep() { guardSteps.incrementAndGet(); }
    }

    private static void primeEngine(CoreEngine engine, String sessionId) {
        var ready = new CoreEngine.WorldTick(true, false, true, true, true, true,
                false, false, new StatusSnapshot.BaritoneStatus(false, false, false));
        for (int i = 0; i <= CoreEngine.BOOTSTRAP_MIN_TICKS; i++) {
            engine.observeWorldTick(sessionId, ready);
        }
    }

    // --------------------------------------------------------- tests

    @Test void diagonalStepsAreScopedToDryTravel() {
        var settings = new FakeSettings();
        settings.allowDiagonalAscend(true);
        var scope = new BaritoneSettingsScope(settings);
        assertTrue(scope.acquireForC4Native(true, true, false));
        assertTrue(settings.allowDiagonalDescend() && settings.allowDiagonalAscend());
        assertEquals(1, settings.maxFallHeightNoWater());
        scope.preemptForGuard();
        assertTrue(scope.acquireForGuardTraversal());
        assertFalse(settings.allowDiagonalDescend() || settings.allowDiagonalAscend());
        scope.releaseGuard();
        assertFalse(settings.allowDiagonalDescend());
        assertTrue(settings.allowDiagonalAscend());
    }

    @Test void travelEnablesNonEditingMovesWithoutLeakingToGuard() {
        var settings = new FakeSettings();
        settings.allowParkour(false);
        var scope = new BaritoneSettingsScope(settings);
        assertTrue(scope.acquireForC4Native(true, true));
        assertTrue(settings.allowParkour() && settings.allowSwimming());
        assertFalse(settings.allowParkourAscend() || settings.allowParkourPlace());
        assertFalse(settings.allowBreak() || settings.allowPlace());
        assertEquals(1, settings.maxFallHeightNoWater());
        scope.preemptForGuard();
        assertTrue(scope.acquireForGuardTraversal());
        assertFalse(settings.allowParkour() || settings.allowSwimming());
        scope.releaseGuard();
        assertFalse(settings.allowParkour());
        assertTrue(settings.allowSwimming());
    }

    @Test
    void nativeSprintFollowsPreferenceAndRestoresSpecialMovementSettings() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);

        assertTrue(scope.acquireForC4Native());
        assertTrue(settings.allowSprint());
        assertFalse(settings.sprintAscends());
        assertFalse(settings.sprintInWater());
        assertFalse(settings.sprintJumping());
        assertFalse(settings.allowSwimming());
        assertTrue(scope.verifyApplied());

        scope.preemptForGuard();
        assertTrue(settings.sprintAscends());
        assertTrue(settings.sprintInWater());
        assertTrue(settings.sprintJumping());
        assertTrue(settings.allowSwimming());
        scope.releaseGuard();

        settings.allowSprint(false);
        assertTrue(scope.acquireForC4Native());
        assertFalse(settings.allowSprint());
        scope.restoreIfOwnedByC4();
        assertFalse(settings.allowSprint());
    }

    @Test
    void clientThreadIsEnforced() {

        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var env = new FakeBaritoneEnv();
        var onClientThread = new AtomicBoolean(false);
        var port = new FabricBaritonePort(null, env.baritone, scope, onClientThread::get);
        var world = new FakeWorldAccess();
        var token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 1L));
        var nav = new NativeBaritoneNavigator(port, world, token::get, () -> { }, NOPLogger.NOP_LOGGER);

        assertThrows(IllegalStateException.class, () ->
                nav.startLeg("HOME", List.of(new Point(5, 64, 0)), new Point(5, 64, 0)::equals, 1, 120));
        assertTrue(env.calls.isEmpty(), "Off-thread call must not mutate Baritone");
        assertFalse(scope.isScoped(), "Off-thread call must not mutate Baritone settings");
    }

    @Test
    void exclusiveInputOwnershipAndCleanHandoff() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, scope, () -> true);
        var world = new FakeWorldAccess();
        var token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 1L));
        var entryCleared = new AtomicInteger();

        // Simulate prior synthetic input from C4 before native handoff.
        env.inputHandler.setInputForceState(Input.MOVE_FORWARD, true);
        var nav = new NativeBaritoneNavigator(port, world, token::get, () -> {
            entryCleared.incrementAndGet();
            env.inputHandler.setInputForceState(Input.MOVE_FORWARD, false);
        }, NOPLogger.NOP_LOGGER);

        assertEquals(NativeBaritoneNavigator.InputOwner.NONE, nav.inputOwner());
        assertTrue(nav.startLeg("HOME", List.of(new Point(6, 64, 0)), new Point(6, 64, 0)::equals, 10, 120));
        assertEquals(1, entryCleared.get(), "Entry transition must clear C4 synthetic inputs");
        assertFalse(env.inputHandler.isInputForcedDown(Input.MOVE_FORWARD));
        assertEquals(NativeBaritoneNavigator.InputOwner.BARITONE_NATIVE, nav.inputOwner());


        // Exit transition clears synthetic keys and returns ownership to NONE.
        env.inputHandler.setInputForceState(Input.SPRINT, true);
        nav.cancelSafe("TEST_EXIT");
        assertEquals(NativeBaritoneNavigator.InputOwner.NONE, nav.inputOwner());
        assertFalse(nav.isActive());
        assertFalse(env.inputHandler.isInputForcedDown(Input.SPRINT));
        assertTrue(env.calls.contains("clearAllKeys"));
        assertFalse(scope.isScoped());
    }

    @Test
    void immediateHumanTakeoverDoesNotSuppressPhysicalInput() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var env = new FakeBaritoneEnv();
        env.cancelEverythingReturns = false; // Force hard-cancel path to require forceCancel()
        var port = new FabricBaritonePort(null, env.baritone, scope, () -> true);
        var world = new FakeWorldAccess();
        var physicalWHeld = new AtomicBoolean(true); // Physical HUMAN key state (never touched by clearAllKeys)
        AtomicReference<NativeBaritoneNavigator> navRef = new AtomicReference<>();

        var guardPort = new FakeGuardPort(
                () -> {
                    if (navRef.get() != null) navRef.get().cancelHard("STOP_TASK");
                    port.preemptNativeForGuard();
                },
                () -> {
                    if (navRef.get() != null) navRef.get().cancelHard("STOP_ALL");
                    port.preemptNativeForGuard();
                },
                port::releaseGuardSettingsOwnership);

        var engine = new CoreEngine(guardPort, port, id -> new BlockValidationPort.Block(false, 2.0f, id));
        var control = new ControlManager(engine, guardPort);
        primeEngine(engine, "sess-1");

        var nav = new NativeBaritoneNavigator(port, world, engine::currentToken, () -> { }, NOPLogger.NOP_LOGGER);
        navRef.set(nav);
        port.onPrototypeCancel(() -> nav.cancelHard("PROTOTYPE_CANCEL"));

        long epoch = engine.statusSnapshot().controlEpoch();
        assertTrue(engine.startPrototypeOakTask("sess-1", epoch, "task-1", 16, 16).accepted());
        assertTrue(nav.startLeg("TREE_APPROACH", List.of(new Point(8, 64, 0)), new Point(8, 64, 0)::equals, 1, 120));
        assertFalse(settings.allowBreak, "Safe settings should be active");

        // Physical HUMAN takeover while Baritone is driving.
        var transition = control.onHumanInput(physicalWHeld.get(), true);
        assertEquals(ControlManager.TransitionKind.HUMAN_OVERRIDE, transition.kind());
        assertEquals(ControlManager.Authority.HUMAN, control.owner());
        assertTrue(physicalWHeld.get(), "Physical HUMAN input must never be suppressed");
        assertTrue(env.calls.contains("forceCancel"), "Hard cancellation must not wait for safe boundary");
        assertTrue(env.calls.contains("clearAllKeys"));
        assertFalse(nav.isActive());
        assertTrue(settings.allowBreak, "Settings must be restored on HUMAN takeover");

        // Any subsequent tick fails closed because token/epoch is invalidated.
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(2));
    }

    @Test
    void f8StopAndF9ReleaseDoNotResumeCanceledMission() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var env = new FakeBaritoneEnv();
        env.cancelEverythingReturns = false;
        var port = new FabricBaritonePort(null, env.baritone, scope, () -> true);
        var world = new FakeWorldAccess();
        AtomicReference<NativeBaritoneNavigator> navRef = new AtomicReference<>();

        var guardPort = new FakeGuardPort(
                () -> { if (navRef.get() != null) navRef.get().cancelHard("STOP_TASK"); },
                () -> { if (navRef.get() != null) navRef.get().cancelHard("STOP_ALL"); },
                port::releaseGuardSettingsOwnership);

        var engine = new CoreEngine(guardPort, port, id -> new BlockValidationPort.Block(false, 2.0f, id));
        var control = new ControlManager(engine, guardPort);
        primeEngine(engine, "sess-2");

        var nav = new NativeBaritoneNavigator(port, world, engine::currentToken, () -> { }, NOPLogger.NOP_LOGGER);
        navRef.set(nav);
        port.onPrototypeCancel(() -> nav.cancelHard("PROTOTYPE_CANCEL"));

        var game = new C4OakMission.Game() {
            @Override public C4OakMission.Home safeHome(java.util.function.Consumer<String> rejection) {
                return new C4OakMission.Home("minecraft:overworld", 0.5, 64.0, 0.5);
            }
            @Override public void begin(C4OakMission.Home home, int radius, int discoveryLimit, long tick) { }
            @Override public void miningAccepted() { }
            @Override public C4OakMission.Step tick(C4OakMission.Phase phase, long tick, int confirmed) {
                if (!nav.isActive()) {
                    nav.startLeg("TREE_APPROACH", List.of(new Point(8, 64, 0)), new Point(8, 64, 0)::equals, tick, 120);
                }
                return new C4OakMission.Step(C4OakMission.Phase.ROUTE, null);
            }
            @Override public void stop() { nav.cancelHard("MISSION_STOP"); }
        };
        var mission = new C4OakMission(engine, game, r -> { });

        long epoch = engine.statusSnapshot().controlEpoch();
        assertTrue(mission.start("sess-2", epoch, false, 8));
        mission.tick(null, null);
        assertTrue(nav.isActive());

        // Separate assertion 1: F8 emergency stop.
        var f8 = control.humanStop("LOCAL_F8");
        mission.cancel("HUMAN_STOP");
        assertEquals(ControlManager.TransitionKind.HUMAN_STOP, f8.kind());
        assertEquals(ControlManager.HumanHold.EMERGENCY_STOP, control.hold());
        assertEquals(C4OakMission.Phase.CANCELLED, mission.state().phase());
        assertFalse(nav.isActive());
        assertTrue(env.calls.contains("forceCancel"));
        assertTrue(settings.allowBreak, "Settings must be restored on F8 stop");

        int setGoalCountAfterF8 = (int) env.calls.stream().filter("setGoalAndPath"::equals).count();

        // Separate assertion 2: F9 release clears hold without resuming canceled mission.
        var f9 = control.humanRelease("LOCAL_F9");
        assertEquals(ControlManager.TransitionKind.HUMAN_RELEASE, f9.kind());
        assertEquals(ControlManager.HumanHold.NONE, control.hold());
        mission.tick(null, null);
        assertEquals(C4OakMission.Phase.CANCELLED, mission.state().phase());
        assertFalse(mission.active());
        assertFalse(nav.isActive());
        assertEquals(setGoalCountAfterF8,
                (int) env.calls.stream().filter("setGoalAndPath"::equals).count(),
                "F9 release must never resume a canceled mission or restart Baritone");
    }

    @Test
    void guardArbitrationPreemptsNativeNavAndNeverPreemptsHuman() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, scope, () -> true);
        var world = new FakeWorldAccess();
        AtomicReference<NativeBaritoneNavigator> navRef = new AtomicReference<>();

        var guardPort = new FakeGuardPort(
                () -> {
                    if (navRef.get() != null) navRef.get().cancelHard("GUARD_PREEMPT");
                    port.preemptNativeForGuard();
                },
                () -> {
                    if (navRef.get() != null) navRef.get().cancelHard("STOP_ALL");
                    port.preemptNativeForGuard();
                },
                port::releaseGuardSettingsOwnership);

        var engine = new CoreEngine(guardPort, port, id -> new BlockValidationPort.Block(false, 2.0f, id));
        var control = new ControlManager(engine, guardPort);
        var threat = new AtomicBoolean(false);
        var guard = new SurvivalGuard(control, guardPort, () -> new SurvivalGuard.Reading(
                new SafetyReading(true, threat.get(), threat.get(), 300, 300, 20, true, true, false, true, false, true),
                threat.get(), false, 20f, false));

        primeEngine(engine, "sess-3");
        var nav = new NativeBaritoneNavigator(port, world, engine::currentToken, () -> { }, NOPLogger.NOP_LOGGER);
        navRef.set(nav);

        assertTrue(engine.startPrototypeOakTask("sess-3", engine.statusSnapshot().controlEpoch(), "task-g", 16, 16).accepted());
        assertTrue(nav.startLeg("HOME", List.of(new Point(5, 64, 0)), new Point(5, 64, 0)::equals, 1, 120));
        assertEquals(BaritoneSettingsScope.Owner.C4_NATIVE, scope.owner());

        // Threat triggers SurvivalGuard preemption.
        threat.set(true);
        var res = guard.tick(engine::tick, false);
        assertEquals(ControlManager.Authority.GUARD, control.owner());
        assertFalse(nav.isActive(), "Guard preemption must cancel native nav");
        assertTrue(settings.allowBreak, "C4 settings overrides must be restored before Guard acts");
        assertEquals(BaritoneSettingsScope.Owner.GUARD, scope.owner());
        assertTrue(guardPort.guardSteps.get() >= 1);

        // Native nav cannot acquire settings while Guard owns them.
        assertFalse(scope.acquireForC4Native());

        // HUMAN takes over from Guard; Guard must never preempt HUMAN afterwards.
        var humanTakeover = control.onHumanInput(true, true);
        assertEquals(ControlManager.Authority.HUMAN, control.owner());
        assertEquals(ControlManager.TransitionKind.HUMAN_OVERRIDE, humanTakeover.kind());
        int stepsBefore = guardPort.guardSteps.get();
        guard.tick(engine::tick, true);
        assertEquals(ControlManager.Authority.HUMAN, control.owner(), "Guard must never preempt HUMAN");
        assertEquals(stepsBefore, guardPort.guardSteps.get());
    }

    @Test
    void leaseAndEpochInvalidationFenceFurtherTicks() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, scope, () -> true);
        var world = new FakeWorldAccess();
        var taskId = UUID.randomUUID();
        var token = new AtomicReference<>(new CoreEngine.Token(taskId, 5L));
        var nav = new NativeBaritoneNavigator(port, world, token::get, () -> { }, NOPLogger.NOP_LOGGER);

        assertTrue(nav.startLeg("HOME", List.of(new Point(8, 64, 0)), new Point(8, 64, 0)::equals, 1, 120));
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(2));

        // Epoch advances -> next tick must fail closed and hard-cancel.
        token.set(new CoreEngine.Token(taskId, 6L));
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(3));
        assertEquals("TOKEN_OR_EPOCH_INVALIDATED", nav.lastFailure());
        assertFalse(nav.isActive());
        assertTrue(settings.allowBreak, "Settings must be restored on epoch invalidation");
    }

    @Test
    void stalePathEventsAreRejected() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, scope, () -> true);
        var world = new FakeWorldAccess();
        var token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 10L));
        var nav = new NativeBaritoneNavigator(port, world, token::get, () -> { }, NOPLogger.NOP_LOGGER);
        port.onNativePathEvent(nav::onPathEvent);

        // Start leg 1, then cancel it.
        assertTrue(nav.startLeg("TREE_APPROACH", List.of(new Point(4, 64, 0)), new Point(4, 64, 0)::equals, 1, 120));
        Goal leg1Goal = nav.activeLeg().goal();
        nav.cancelSafe("REPLAN");

        // Stale event while no leg is active is ignored.
        port.dispatchPathEvent(PathEvent.CALC_FAILED);
        assertNull(nav.lastAdvisoryEvent());

        // Start leg 2 with a distinct goal.
        assertTrue(nav.startLeg("TREE_APPROACH", List.of(new Point(7, 64, 0)), new Point(7, 64, 0)::equals, 2, 120));
        Goal leg2Goal = nav.activeLeg().goal();
        assertNotSame(leg1Goal, leg2Goal);

        // Simulate stale callback where Baritone's active goal is still leg1Goal (mismatch).
        env.goal = leg1Goal;
        port.dispatchPathEvent(PathEvent.CALC_FAILED);
        assertNull(nav.lastAdvisoryEvent(), "Mismatched goal callback must be rejected");

        // Restore leg2Goal; even a correlated AT_GOAL callback is advisory only and never completes leg.
        env.goal = leg2Goal;
        port.dispatchPathEvent(PathEvent.AT_GOAL);
        assertEquals(PathEvent.AT_GOAL, nav.lastAdvisoryEvent());
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(3),
                "AT_GOAL callback alone must never mark leg as REACHED while still pathing off target");
    }

    @Test
    void settingsSnapshotOnceAndRestoreIdempotentlyAcrossAllExitPaths() {
        var settings = new FakeSettings();
        settings.maxFallHeightNoWater = 2; // Already stricter than limit 3 -> must be preserved!
        settings.maxFallHeightBucket = 15; // Looser than limit 3 -> clamped to 3!
        var scope = new BaritoneSettingsScope(settings);

        assertTrue(scope.acquireForC4Native());
        assertFalse(settings.allowBreak);
        assertFalse(settings.allowPlace);
        assertFalse(settings.autoTool);
        assertFalse(settings.allowInventory);
        assertFalse(settings.rightClickContainerOnArrival);
        assertFalse(settings.enterPortal);
        assertFalse(settings.disconnectOnArrival);
        assertFalse(settings.chatControl);
        assertFalse(settings.chatControlAnyway);
        assertFalse(settings.allowParkour);
        assertFalse(settings.allowWaterBucketFall);
        assertFalse(settings.allowDownward);
        assertFalse(settings.allowVines);
        assertTrue(settings.strictLiquidCheck);
        assertEquals(2, settings.maxFallHeightNoWater, "Stricter existing hazard limit must be preserved");
        assertEquals(3, settings.maxFallHeightBucket);

        // Re-acquiring while already scoped must NOT overwrite the original snapshot.
        assertTrue(scope.acquireForC4Native());
        scope.restoreIfOwnedByC4();
        // Idempotent second restore.
        scope.restoreIfOwnedByC4();
        scope.restoreAll();

        assertTrue(settings.allowBreak);
        assertTrue(settings.allowPlace);
        assertTrue(settings.autoTool);
        assertTrue(settings.allowInventory);
        assertTrue(settings.rightClickContainerOnArrival);
        assertTrue(settings.enterPortal);
        assertTrue(settings.disconnectOnArrival);
        assertTrue(settings.chatControl);
        assertEquals(2, settings.maxFallHeightNoWater);
        assertEquals(15, settings.maxFallHeightBucket);

        // Exception during setGoalAndPath must still restore settings!
        var env = new FakeBaritoneEnv();
        env.throwOnSetGoalAndPath = true;
        var port = new FabricBaritonePort(null, env.baritone, scope, () -> true);
        var world = new FakeWorldAccess();
        var token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 1L));
        var nav = new NativeBaritoneNavigator(port, world, token::get, () -> { }, NOPLogger.NOP_LOGGER);

        assertThrows(RuntimeException.class, () ->
                nav.startLeg("HOME", List.of(new Point(3, 64, 0)), new Point(3, 64, 0)::equals, 1, 120));
        assertFalse(scope.isScoped(), "Exception on start must restore settings");
        assertTrue(settings.allowBreak);
        assertFalse(nav.isActive());
    }

    @Test void taskCancellationCannotClaimGuardSettings() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var port = new FabricBaritonePort(null, new FakeBaritoneEnv().baritone, scope, () -> true);
        assertTrue(port.acquireNativeSettings(false));
        port.cancelTaskNavigation();
        assertEquals(BaritoneSettingsScope.Owner.NONE, scope.owner());
        assertTrue(port.acquireGuardRouteSettings());
        port.cancelTaskNavigation();
        assertFalse(port.acquireNativeSettings(false));
        assertFalse(settings.allowBreak || settings.allowPlace || settings.enterPortal);
        port.releaseGuardSettingsOwnership();
        assertTrue(settings.allowBreak && settings.allowPlace && settings.enterPortal);
        assertTrue(port.acquireNativeSettings(false));
        port.cancelTaskNavigation();
    }

    @Test void horizontalHomeBoundaryAndDropAccess() {
        var anchor = new BlockPos(-500000, 15, 700000);
        assertTrue(ExecutionBounds.contains(anchor, anchor.east(95).above(180)));
        assertTrue(ExecutionBounds.contains(anchor, anchor.east(96)));
        assertFalse(ExecutionBounds.contains(anchor, anchor.east(96).north()));
        assertFalse(ExecutionBounds.contains(anchor, anchor.east(97)));
        assertTrue(ExecutionBounds.possibleContact(anchor, anchor.east(97)));
        assertFalse(ExecutionBounds.possibleContact(anchor, anchor.east(98)));
        assertFalse(ExecutionBounds.possibleContact(anchor, anchor.east(97).north(2)));
        assertTrue(NativeBaritoneNavigator.globalFailure("SETTINGS_OWNED_BY_GUARD"));
        assertFalse(NativeBaritoneNavigator.globalFailure("NO_SAFE_GOAL"));
    }

    @Test
    void travelBoundsAndProtectedWorldFailClosedBeforeAndDuringExecution() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, scope, () -> true);
        var world = new FakeWorldAccess();
        world.travelRadius = 10;
        var token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 1L));
        var nav = new NativeBaritoneNavigator(port, world, token::get, () -> { }, NOPLogger.NOP_LOGGER);

        // 1. Pre-execution rejection: goal outside travel bounds.
        assertFalse(nav.startLeg("TREE_APPROACH", List.of(new Point(25, 64, 0)), p -> true, 1, 120));
        assertEquals("GOAL_OUTSIDE_TRAVEL_BOUNDS", nav.lastFailure());
        assertTrue(env.calls.isEmpty(), "Must fail closed before setGoalAndPath");
        assertFalse(scope.isScoped());

        // 2. Pre-execution rejection: goal in protected area.
        world.protectedBlocks.add(new BlockPos(5, 64, 0));
        assertFalse(nav.startLeg("TREE_APPROACH", List.of(new Point(5, 64, 0)), p -> true, 2, 120));
        assertEquals("GOAL_IN_PROTECTED_AREA", nav.lastFailure());
        assertTrue(env.calls.isEmpty());

        // 3. During execution: Baritone planned path enters protected area -> immediate hard cancel.
        assertTrue(nav.startLeg("TREE_APPROACH", List.of(new Point(6, 64, 0)), new Point(6, 64, 0)::equals, 3, 120));
        env.currentPath = FakeBaritoneEnv.pathOf(new BlockPos(4, 64, 0), new BlockPos(5, 64, 0), new BlockPos(6, 64, 0));
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(4));
        assertEquals("PATH_IN_PROTECTED_AREA", nav.lastFailure());
        assertFalse(nav.isActive());
        assertTrue(settings.allowBreak, "Settings must be restored after protected-path violation");

        // 4. During execution: Baritone next path crosses travel bound -> immediate hard cancel.
        assertTrue(nav.startLeg("TREE_APPROACH", List.of(new Point(6, 64, 0)), new Point(6, 64, 0)::equals, 5, 120));
        env.currentPath = FakeBaritoneEnv.pathOf(new BlockPos(1, 64, 0), new BlockPos(2, 64, 0));
        env.nextPath = FakeBaritoneEnv.pathOf(new BlockPos(2, 64, 0), new BlockPos(15, 64, 0));
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(6));
        assertEquals("PATH_OUTSIDE_TRAVEL_BOUNDS", nav.lastFailure());
        assertFalse(nav.isActive());
    }

    @Test
    void newProtectedZoneOrPathChangeInvalidatesInspectPathCache() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, scope, () -> true);
        var world = new FakeWorldAccess();
        world.travelRadius = 20;
        var token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 1L));
        var nav = new NativeBaritoneNavigator(port, world, token::get, () -> { }, NOPLogger.NOP_LOGGER);

        // 1. Active path starts clean and is cached by inspectPath.
        assertTrue(nav.startLeg("TREE_APPROACH", List.of(new Point(8, 64, 0)), new Point(8, 64, 0)::equals, 1, 120));
        env.currentPath = FakeBaritoneEnv.pathOf(new BlockPos(1, 64, 0), new BlockPos(4, 64, 0), new BlockPos(8, 64, 0));
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(2));

        // Adding a new protected zone over the SAME active IPathExecutor must trigger proactive abort.
        world.addProtectedBlock(new BlockPos(4, 64, 0));
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(3));
        assertEquals("PATH_IN_PROTECTED_AREA", nav.lastFailure());
        assertFalse(nav.isActive());

        // 2. Replacing IPath inside the SAME IPathExecutor instance also invalidates inspectPath cache.
        var dynamicPath = new AtomicReference<IPath>(FakeBaritoneEnv.pathOf(
                new BlockPos(1, 64, 0), new BlockPos(2, 64, 0), new BlockPos(3, 64, 0)).getPath());
        IPathExecutor mutableExecutor = (IPathExecutor) Proxy.newProxyInstance(
                FakeBaritoneEnv.class.getClassLoader(),
                new Class<?>[]{IPathExecutor.class},
                (p, m, args) -> switch (m.getName()) {
                    case "getPath" -> dynamicPath.get();
                    case "getPosition" -> 0;
                    default -> null;
                });
        assertTrue(nav.startLeg("TREE_APPROACH", List.of(new Point(8, 64, 0)), new Point(8, 64, 0)::equals, 4, 120));
        env.currentPath = mutableExecutor;
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(5));

        dynamicPath.set(FakeBaritoneEnv.pathOf(
                new BlockPos(1, 64, 0), new BlockPos(4, 64, 0), new BlockPos(8, 64, 0)).getPath());
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(6));
        assertEquals("PATH_IN_PROTECTED_AREA", nav.lastFailure());
        assertFalse(nav.isActive());
    }

    @Test
    void subtaskCancelDoesNotAbortActiveGuardEvacuation() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, scope, () -> true);
        var world = new FakeWorldAccess();
        var taskId = UUID.randomUUID();
        var token = new AtomicReference<>(new CoreEngine.Token(taskId, 1L));
        var nav = new NativeBaritoneNavigator(port, world, token::get, () -> { }, NOPLogger.NOP_LOGGER);

        assertTrue(nav.startLeg("FOOD_HUNT_MOB", List.of(new Point(8, 64, 0)), new Point(8, 64, 0)::equals, 1, 120));
        // Guard preempts: epoch advances, Guard acquires settings scope and starts its own evacuation goal.
        token.set(new CoreEngine.Token(taskId, 2L));
        port.preemptNativeForGuard();
        assertTrue(port.acquireGuardRouteSettings());
        Goal guardGoal = new baritone.api.pathing.goals.GoalBlock(new BlockPos(-10, 64, 0));
        env.goal = guardGoal;
        env.pathing = true;
        env.customGoalActive = true;
        env.calls.clear();

        // Finishing/cancelling the preempted subtask must clear its local state WITHOUT cancelling Guard's route!
        nav.cancelHard("SUBTASK_CLEANUP");
        assertFalse(nav.isActive());
        assertFalse(env.calls.contains("cancelEverything"), "Subtask cancel must not abort Guard evacuation");
        assertFalse(env.calls.contains("forceCancel"), "Subtask cancel must not force-cancel Guard evacuation");
        assertEquals(BaritoneSettingsScope.Owner.GUARD, port.settingsScopeOwner());
    }

    @Test
    void longWorkingLegDoesNotTriggerFalsePlanningTimeoutOnMidLegRecalc() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, scope, () -> true);
        var world = new FakeWorldAccess();
        world.travelRadius = 80;
        var token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 1L));
        var nav = new NativeBaritoneNavigator(port, world, token::get, () -> { }, NOPLogger.NOP_LOGGER);

        // Start a leg with a 20-tick planning timeout.
        assertTrue(nav.startLeg("GOAL_ORE_APPROACH", List.of(new Point(40, 64, 0)), new Point(40, 64, 0)::equals, 1, 20));
        env.pathing = true;
        env.calculating = false;
        // Walk actively for 35 ticks (well past the 20-tick planningLimit from leg start).
        for (int t = 2; t <= 36; t++) {
            world.player = new NativeBaritoneNavigator.PlayerState(
                    new Point(t - 1, 64, 0), t - 0.5, 64.0, 0.5, 0.2, 0.0, 0.0, true);
            assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(t));
        }
        // Now Baritone pauses pathing to recalculate the next segment for 10 ticks -> must NOT timeout!
        env.pathing = false;
        env.calculating = true;
        for (int t = 37; t < 47; t++) {
            assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(t));
        }
        // Continuous non-pathing calculation reaching 20 ticks (tick 37 -> 57) must still fail with PLANNING_TIMEOUT.
        NativeBaritoneNavigator.Result res = NativeBaritoneNavigator.Result.MOVING;
        for (int t = 47; t <= 57; t++) {
            res = nav.tick(t);
            if (res == NativeBaritoneNavigator.Result.FAILED) break;
        }
        assertEquals(NativeBaritoneNavigator.Result.FAILED, res);
        assertEquals("PLANNING_TIMEOUT", nav.lastFailure());
    }

    @Test
    void independentArrivalValidationRequiresPredicateGroundedAndSettled() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, scope, () -> true);
        var world = new FakeWorldAccess();
        var token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 1L));
        var nav = new NativeBaritoneNavigator(port, world, token::get, () -> { }, NOPLogger.NOP_LOGGER);
        port.onNativePathEvent(nav::onPathEvent);

        Point target = new Point(5, 64, 0);
        assertTrue(nav.startLeg("HOME", List.of(target), target::equals, 1, 120));

        // Baritone fires AT_GOAL and stops while player is still at (4, 64, 0) -> must NOT succeed.
        world.player = new NativeBaritoneNavigator.PlayerState(new Point(4, 64, 0), 4.5, 64.0, 0.5, 0, 0, 0, true);
        port.dispatchPathEvent(PathEvent.AT_GOAL);
        env.pathing = false;
        env.customGoalActive = false;
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(2));
        assertEquals("STOPPED_WITHOUT_VERIFIED_ARRIVAL", nav.lastFailure());

        // Keep Baritone in control during the airborne portion of the final descent.
        assertTrue(nav.startLeg("HOME", List.of(target), target::equals, 10, 120));
        env.calls.clear();
        world.player = new NativeBaritoneNavigator.PlayerState(target, 5.5, 64.4, 0.5, 0.15, -0.1, 0.0, false);
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(11),
                "Keep executing the final movement until grounded");
        assertFalse(env.calls.contains("cancelEverything"), "An airborne target crossing must retain steering");

        // Landed, Baritone quiet, but still sliding horizontally > SETTLE_MAX_HORIZONTAL_SPEED.
        world.player = new NativeBaritoneNavigator.PlayerState(target, 5.5, 64.0, 0.5, 0.09, 0.0, 0.0, true);
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(12));

        // Grounded + settled tick 1 (need SETTLE_REQUIRED_TICKS = 2).
        world.player = new NativeBaritoneNavigator.PlayerState(target, 5.5, 64.0, 0.5, 0.01, 0.0, 0.0, true);
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(13));

        // Grounded + settled tick 2 -> REACHED and settings restored.
        assertEquals(NativeBaritoneNavigator.Result.REACHED, nav.tick(14));
        assertFalse(nav.isActive());
        assertEquals(NativeBaritoneNavigator.InputOwner.NONE, nav.inputOwner());
        assertTrue(settings.allowBreak, "Settings must be restored on verified arrival");
    }

    @Test
    void nativeDescentCanCorrectOneGroundedOvershoot() {
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
        var world = new FakeWorldAccess();
        var token = new CoreEngine.Token(UUID.randomUUID(), 1L);
        var nav = new NativeBaritoneNavigator(port, world, () -> token, () -> { }, NOPLogger.NOP_LOGGER);
        Point target = new Point(5, 64, 0);
        assertTrue(nav.startLeg("HOME", List.of(target), target::equals, 1, 120));
        var goal = nav.activeLeg().goal();
        env.pathing = env.customGoalActive = false;
        world.player = new NativeBaritoneNavigator.PlayerState(target, 5.95, 64.4, 0.5, 0.15, -0.1, 0, false);
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(2));
        world.player = new NativeBaritoneNavigator.PlayerState(new Point(6, 64, 0), 6.1, 64, 0.5, 0, 0, 0, true);
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(3));
        assertSame(goal, env.goal);
        assertTrue(env.customGoalActive);
        env.pathing = env.customGoalActive = false;
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(4));
    }

    @Test
    void programmaticSettingsVerifiedAfterBaritoneResetAndFailClosedIfUnapplied() {
        var resetDefaults = new FakeSettings();
        var scope = new BaritoneSettingsScope(resetDefaults);
        assertTrue(scope.acquireForC4Native());
        assertTrue(scope.verifyApplied(), "Required Baritone settings must be verified programmatically");
        scope.restoreIfOwnedByC4();
        assertFalse(scope.verifyApplied());

        // Simulate a broken settings adapter where allowBreak ignores programmatic writes -> fail closed.
        var stubborn = new FakeSettings() {
            @Override public void allowBreak(boolean v) { /* ignored */ }
        };
        var failingScope = new BaritoneSettingsScope(stubborn);
        assertFalse(failingScope.acquireForC4Native(), "Scope must fail closed when required settings do not apply");
        assertFalse(failingScope.isScoped());
        assertEquals(BaritoneSettingsScope.Owner.NONE, failingScope.owner());
    }

    @Test
    void onlySecondPickupWithExitRelaxesTheFallLimitAndRestoresIt() {
        var env = new FakeBaritoneEnv();
        var settings = new FakeSettings();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(settings), () -> true);
        var token = new CoreEngine.Token(UUID.randomUUID(), 1);
        var world = new FakeWorldAccess();
        var nav = new NativeBaritoneNavigator(port, world, () -> token, () -> {}, NOPLogger.NOP_LOGGER);
        for (String purpose : new String[]{"GOAL_PICKUP", "FOOD_PICKUP"}) {
            for (boolean scaffoldOverride : new boolean[]{false, true}) {
                for (boolean exit : new boolean[]{false, true}) {
                    world.pickupExit = exit;
                    assertTrue(nav.startLeg(purpose, List.of(new Point(2, 61, 0)), p -> false, 1, 40, scaffoldOverride));
                    assertEquals((exit || scaffoldOverride) ? 3 : 1, settings.maxFallHeightNoWater);
                    nav.cancelHard("TEST");
                    assertEquals(10, settings.maxFallHeightNoWater);
                }
            }
        }
    }

    @Test
    void onlyOwnedFoodFollowAuthorizesMovingAttacks() {
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
        var token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 7));
        var nav = new NativeBaritoneNavigator(port, new FakeWorldAccess(), token::get, () -> {}, NOPLogger.NOP_LOGGER);
        var goal = new FoodSurvivalExecutor.GoalFollowEntity(
                new FoodSurvivalExecutor.FollowTarget(2.5, 64.5, .5, 2, 64, 0, 1));
        assertTrue(nav.startFollowLeg("FOOD_HUNT_MOB", goal, cell -> false, 1, 40));
        assertTrue(nav.ownsHunt(7));
        assertFalse(nav.ownsHunt(8));
        env.mineActive = true;
        assertFalse(nav.ownsHunt(7));
        env.mineActive = false;
        env.goal = new baritone.api.pathing.goals.GoalBlock(new BlockPos(2, 64, 0));
        assertFalse(nav.ownsHunt(7));
        env.goal = goal;
        token.set(new CoreEngine.Token(UUID.randomUUID(), 7));
        assertFalse(nav.ownsHunt(7));
        nav.cancelHard("TEST");
        assertFalse(nav.ownsHunt(7));
    }

    @Test
    void idleFollowRetriesAreSpacedAndStopWithoutVerifiedProgress() {
        var env = new FakeBaritoneEnv();
        var settings = new FakeSettings();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(settings), () -> true);
        var token = new CoreEngine.Token(UUID.randomUUID(), 1L);
        var nav = new NativeBaritoneNavigator(port, new FakeWorldAccess(), () -> token, () -> { }, NOPLogger.NOP_LOGGER);
        var target = new baritone.api.pathing.goals.GoalBlock(new BlockPos(2, 64, 0));
        assertTrue(nav.startFollowLeg("FOLLOW", target, cell -> false, 1, 10));

        env.pathing = env.customGoalActive = false;
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(2));
        assertFalse(env.customGoalActive);
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(3));
        assertTrue(env.customGoalActive);
        assertSame(target, env.goal);

        env.pathing = env.customGoalActive = false;
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(11));
        assertEquals("FOLLOW_TARGET_UNREACHABLE", nav.lastFailure());
        assertFalse(nav.isActive());
        assertTrue(settings.allowBreak);
    }

    @Test void reachPrefilterMatchesTheEyeRayIncludingBoundaryAndExtendedReach() {
        assertTrue(NativeBaritoneNavigator.withinCenterReach(0, -5, 0, 1.62, 4.25));
        assertFalse(NativeBaritoneNavigator.withinCenterReach(4, -5, 0, 1.62, 4.25));
        assertTrue(NativeBaritoneNavigator.withinCenterReach(4, -5, 0, 1.62, 6));
        assertTrue(NativeBaritoneNavigator.withinCenterReach(3, -1, 0, 1.5, 3));
    }

    @Test
    void interactionGoalsExcludeUnsafeCellsBeforeLimitingCandidates() {
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
        var world = new FakeWorldAccess();
        var nav = new NativeBaritoneNavigator(port, world, () -> null, () -> { }, NOPLogger.NOP_LOGGER);
        Point target = new Point(2, 64, 0);
        Point reachable = new Point(4, 64, 0);
        world.protectedBlocks.add(new BlockPos(0, 64, 0));
        world.unloadedBlocks.add(new BlockPos(1, 64, 0));
        world.nonStandable.add(target);
        world.travelRadius = 4;
        assertEquals(List.of(reachable), nav.interactionGoals(target, 1.62, 4.25, cell -> cell.y() == 64 && cell.z() == 0
                && cell.x() >= 0 && cell.x() != 3));
    }

    @Test
    void arrivalDoesNotCompleteWhenStandingOnGoalCellWithoutLiveLineOfSight() {
        var settings = new FakeSettings();
        var scope = new BaritoneSettingsScope(settings);
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, scope, () -> true);
        var world = new FakeWorldAccess();
        var token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 1L));
        var nav = new NativeBaritoneNavigator(port, world, token::get, () -> { }, NOPLogger.NOP_LOGGER);
        var liveLosVerified = new AtomicBoolean(false);

        Point underTree = new Point(0, 64, 0);
        // Player is already standing on the candidate cell, but live eye LOS is blocked by leaves/branch.
        assertTrue(nav.startLeg("FIXED_TREE_APPROACH", List.of(underTree),
                p -> p.equals(underTree) && liveLosVerified.get(), 1, 120));
        // Even if Baritone stops immediately at goal, without live LOS verification it must NOT return REACHED.
        env.pathing = false;
        env.customGoalActive = false;
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(2));
        assertEquals("STOPPED_WITHOUT_VERIFIED_ARRIVAL", nav.lastFailure());

        // Once live LOS is verified and player is grounded + settled, arrival completes cleanly.
        liveLosVerified.set(true);
        assertTrue(nav.startLeg("FIXED_TREE_APPROACH", List.of(underTree),
                p -> p.equals(underTree) && liveLosVerified.get(), 10, 120));
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(11)); // settle tick 1
        assertEquals(NativeBaritoneNavigator.Result.REACHED, nav.tick(12)); // settle tick 2
    }

    @Test
    void sealedOverhangBarrierMemoryShortCircuitsExpiresAndClearsOnEpochChange() {
        var env = new FakeBaritoneEnv();
        var port = new FabricBaritonePort(null, env.baritone, new BaritoneSettingsScope(new FakeSettings()), () -> true);
        var world = new FakeWorldAccess();
        // Sealed chamber: dry x=0..1, z=-1..1 at y=64; surrounded by protected/non-standable walls at x=-1, z=+-2,
        // and low-ceiling water at x=2, y=64 (ceiling y=66). Goal sits beyond at (5,64,0).
        world.travelRadius = 10;
        BlockPos start = new BlockPos(0, 64, 0);
        BlockPos bad = new BlockPos(2, 64, 0);
        BlockPos farGoal = new BlockPos(5, 64, 0);
        for (int y = 60; y <= 68; y++) {
            for (int z = -2; z <= 2; z++) {
                world.addProtectedBlock(new BlockPos(-1, y, z));
                world.nonStandable.add(new Point(-1, y, z));
                world.nonStandable.add(new Point(2, y, z));
            }
            for (int x = -1; x <= 2; x++) {
                world.addProtectedBlock(new BlockPos(x, y, -2));
                world.addProtectedBlock(new BlockPos(x, y, 2));
                world.nonStandable.add(new Point(x, y, -2));
                world.nonStandable.add(new Point(x, y, 2));
            }
            for (int x = 0; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    if (y != 64) world.nonStandable.add(new Point(x, y, z));
                }
            }
        }
        for (int z = -2; z <= 2; z++) {
            world.waterSurface.add(new BlockPos(2, 64, z));
            world.lowWaterCeiling.add(new BlockPos(2, 66, z));
        }

        var token = new AtomicReference<>(new CoreEngine.Token(UUID.randomUUID(), 1L));
        var nav = new NativeBaritoneNavigator(port, world, token::get, () -> { }, NOPLogger.NOP_LOGGER);
        assertTrue(nav.startLeg("GOAL_ORE_APPROACH", List.of(new Point(5, 64, 0)),
                new Point(5, 64, 0)::equals, 1, 120));
        env.pathing = true;
        env.currentPath = FakeBaritoneEnv.pathFor(env.goal, start, new BlockPos(1, 64, 0), bad, farGoal);
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(2));
        assertEquals("WATER_OVERHANG_BLOCKED", nav.lastFailure());
        assertTrue(nav.hasSealedOverhangBarrier(bad, 2));
        assertEquals(1, nav.sealedOverhangBarrierCount(2));

        // Second leg crossing the same sealed barrier (different goal) short-circuits
        // before running WaterOverhangBypass.plan Dijkstra.
        int queriesAfterFirst = world.waterCeilingQueries.get();
        Point otherGoal = new Point(5, 64, 1);
        assertTrue(nav.startLeg("GOAL_ORE_APPROACH", List.of(otherGoal), otherGoal::equals, 10, 120));
        env.pathing = true;
        env.currentPath = FakeBaritoneEnv.pathFor(env.goal, start, new BlockPos(1, 64, 0), bad, new BlockPos(5, 64, 1));
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(11));
        assertEquals("WATER_OVERHANG_BLOCKED", nav.lastFailure());
        int queriesOnCached = world.waterCeilingQueries.get() - queriesAfterFirst;
        assertTrue(queriesOnCached <= 8, "Expected cached barrier short-circuit, got " + queriesOnCached + " queries");

        // Expires after 300 ticks.
        assertFalse(nav.hasSealedOverhangBarrier(bad, 303));
        assertEquals(0, nav.sealedOverhangBarrierCount(303));

        // Epoch change clears recorded barriers immediately (wait past loopTargets TTL at tick 311).
        assertTrue(nav.startLeg("GOAL_ORE_APPROACH", List.of(otherGoal), otherGoal::equals, 312, 120));
        env.pathing = true;
        env.currentPath = FakeBaritoneEnv.pathFor(env.goal, start, new BlockPos(1, 64, 0), bad, new BlockPos(5, 64, 1));
        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(313));
        assertTrue(nav.hasSealedOverhangBarrier(bad, 313));
        nav.observeWater(2L, 314);
        assertFalse(nav.hasSealedOverhangBarrier(bad, 314));
        assertEquals(0, nav.sealedOverhangBarrierCount(314));
    }
}
