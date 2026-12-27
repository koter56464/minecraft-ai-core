package dev.mcaicore.fabric;

import static org.junit.jupiter.api.Assertions.*;

import baritone.api.pathing.calc.IPath;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.path.IPathExecutor;
import baritone.api.utils.BetterBlockPos;
import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.CoreEngine;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.slf4j.helpers.NOPLogger;

class WaterOverhangBypassTest {

    private static final int DRY_Y = 145;
    private static final int WATER_Y = 144;

    private static final class SyntheticGrid implements WaterOverhangBypass.Grid {
        final Set<BlockPos> lowCeilings = new HashSet<>();
        final Set<BlockPos> unloaded = new HashSet<>();
        final Set<BlockPos> blockedDry = new HashSet<>();
        int minX = -5, maxX = 24, minZ = -8, maxZ = 8;
        int waterMinX = 3, waterMaxX = 14;

        void fillCeiling(int x1, int y, int z1, int x2, int z2) {
            for (int x = x1; x <= x2; x++) {
                for (int z = z1; z <= z2; z++) {
                    lowCeilings.add(new BlockPos(x, y, z));
                }
            }
        }

        @Override public boolean isLoaded(BlockPos pos) { return !unloaded.contains(pos); }

        @Override public boolean isAllowed(BlockPos pos) {
            return pos.getX() >= minX && pos.getX() <= maxX
                    && pos.getZ() >= minZ && pos.getZ() <= maxZ;
        }

        @Override public boolean isStandable(BlockPos pos) {
            if (!isAllowed(pos) || pos.getY() != DRY_Y) return false;
            if (pos.getX() >= waterMinX && pos.getX() <= waterMaxX) return false;
            return !blockedDry.contains(pos) && !lowCeilings.contains(pos) && !lowCeilings.contains(pos.above());
        }

        @Override public boolean isWaterSurface(BlockPos pos) {
            return isAllowed(pos) && pos.getY() == WATER_Y
                    && pos.getX() >= waterMinX && pos.getX() <= waterMaxX;
        }

        @Override public boolean hasLowWaterCeiling(BlockPos pos) {
            return lowCeilings.contains(pos);
        }

        @Override public boolean isOpenWaterSurface(BlockPos pos) {
            return isWaterSurface(pos)
                    && !hasLowWaterCeiling(pos.above())
                    && !hasLowWaterCeiling(pos.above(2));
        }
    }

    private static List<BlockPos> straightCrossingPath(int z) {
        List<BlockPos> path = new ArrayList<>();
        for (int x = 0; x <= 2; x++) path.add(new BlockPos(x, DRY_Y, z));
        for (int x = 3; x <= 14; x++) path.add(new BlockPos(x, WATER_Y, z));
        for (int x = 15; x <= 17; x++) path.add(new BlockPos(x, DRY_Y, z));
        return path;
    }

    @Test void openWaterAndAdjacentSideOverhangHaveNoViolation() {
        var grid = new SyntheticGrid();
        var path = straightCrossingPath(0);
        assertNull(WaterOverhangBypass.findViolation(path, 0, grid));

        // Negative control: low ceiling at z=1..5 does not intersect a straight cardinal path along z=0.
        grid.fillCeiling(6, WATER_Y + 2, 1, 11, 5);
        assertNull(WaterOverhangBypass.findViolation(path, 0, grid));
    }

    @Test void low2CeilingDetectedAndBypassedViaOpenSideLane() {
        var grid = new SyntheticGrid();
        grid.fillCeiling(6, WATER_Y + 2, -3, 11, 3);
        var path = straightCrossingPath(0);

        var violation = WaterOverhangBypass.findViolation(path, 0, grid);
        assertNotNull(violation);
        assertEquals(new BlockPos(6, WATER_Y, 0), violation.firstBadPos());
        assertEquals(6, violation.firstBadIndex());
        assertEquals(11, violation.lastBadIndex());

        var plan = WaterOverhangBypass.plan(new BlockPos(0, DRY_Y, 0), path, violation,
                List.of(new Point(17, DRY_Y, 0)), grid);
        assertEquals(WaterOverhangBypass.Status.BYPASS_FOUND, plan.status());
        assertFalse(plan.waypoints().isEmpty());
        assertTrue(plan.waypoints().stream().anyMatch(wp -> Math.abs(wp.z()) >= 4),
                "Expected bypass waypoint in open lane |z|>=4, got " + plan.waypoints());
        for (Point wp : plan.waypoints()) {
            BlockPos bp = new BlockPos(wp.x(), wp.y(), wp.z());
            assertFalse(grid.isWaterSurface(bp) && grid.hasLowWaterCeiling(bp.above(2)),
                    "Waypoint must not sit under low ceiling: " + wp);
        }
    }

    @Test void bypassPrefersCloserSideMatchingPlayerOffset() {
        var grid = new SyntheticGrid();
        grid.fillCeiling(6, WATER_Y + 2, -3, 11, 3);
        var path = straightCrossingPath(-2);

        var violation = WaterOverhangBypass.findViolation(path, 0, grid);
        assertNotNull(violation);
        var plan = WaterOverhangBypass.plan(new BlockPos(3, WATER_Y, -2), path, violation,
                List.of(new Point(17, DRY_Y, 0)), grid);
        assertEquals(WaterOverhangBypass.Status.BYPASS_FOUND, plan.status());
        assertTrue(plan.waypoints().stream().allMatch(wp -> wp.z() <= -3),
                "Expected bypass on negative-Z side closest to player, got " + plan.waypoints());
    }

    @Test void diagonalBankLeavesCornerClipIsDetectedAndBypassed() {
        var grid = new SyntheticGrid();
        // Leaves overhang x=14..15, y=146, z=-2..2 (exact bank scene geometry)
        grid.fillCeiling(14, WATER_Y + 2, -2, 15, 2);

        // Baritone's diagonal step (13,144,-2) -> (14,144,-3) sweeps corner (14,146,-2)
        List<BlockPos> path = List.of(
                new BlockPos(12, WATER_Y, -2),
                new BlockPos(13, WATER_Y, -2),
                new BlockPos(14, WATER_Y, -3),
                new BlockPos(15, DRY_Y, -3),
                new BlockPos(16, DRY_Y, -2),
                new BlockPos(17, DRY_Y, 0));

        var violation = WaterOverhangBypass.findViolation(path, 0, grid);
        assertNotNull(violation, "Diagonal corner leaf clip must be detected");
        assertEquals(2, violation.firstBadIndex());

        var plan = WaterOverhangBypass.plan(new BlockPos(12, WATER_Y, -2), path, violation,
                List.of(new Point(17, DRY_Y, 0)), grid);
        assertEquals(WaterOverhangBypass.Status.BYPASS_FOUND, plan.status());
        assertFalse(plan.waypoints().isEmpty());
        // Verify bypass avoids diagonal step into (14,144,-3) from z=-2 by stepping to z=-3 before x=14.
        assertTrue(plan.waypoints().stream().anyMatch(wp -> wp.z() <= -3),
                "Expected clean z<=-3 shore alignment waypoint, got " + plan.waypoints());

        // Also verify from far start (0,145,0) that string-pulling emits an alignment waypoint at x<=13, z<=-3
        // before entering (14,144,-3), so Baritone cannot re-enter via diagonal (13,144,-2) -> (14,144,-3).
        List<BlockPos> farPath = new ArrayList<>();
        for (int x = 0; x <= 2; x++) farPath.add(new BlockPos(x, DRY_Y, 0));
        for (int x = 3; x <= 11; x++) farPath.add(new BlockPos(x, WATER_Y, 0));
        farPath.add(new BlockPos(12, WATER_Y, -1));
        farPath.add(new BlockPos(13, WATER_Y, -2));
        farPath.add(new BlockPos(14, WATER_Y, -3));
        farPath.add(new BlockPos(15, DRY_Y, -3));
        farPath.add(new BlockPos(16, DRY_Y, -1));
        farPath.add(new BlockPos(17, DRY_Y, 0));
        var farViolation = WaterOverhangBypass.findViolation(farPath, 0, grid);
        assertNotNull(farViolation);
        var farPlan = WaterOverhangBypass.plan(new BlockPos(0, DRY_Y, 0), farPath, farViolation,
                List.of(new Point(17, DRY_Y, 0)), grid);
        assertEquals(WaterOverhangBypass.Status.BYPASS_FOUND, farPlan.status());
        assertTrue(farPlan.waypoints().stream().anyMatch(wp -> wp.x() <= 13 && wp.z() <= -3),
                "Expected pre-alignment waypoint at x<=13, z<=-3, got " + farPlan.waypoints());
    }

    @Test void sealedOverhangReportsSealedWhenLoadedAndBounded() {
        var grid = new SyntheticGrid();
        grid.fillCeiling(6, WATER_Y + 2, -8, 11, 8);
        var path = straightCrossingPath(0);

        var violation = WaterOverhangBypass.findViolation(path, 0, grid);
        assertNotNull(violation);

        var plan = WaterOverhangBypass.plan(new BlockPos(0, DRY_Y, 0), path, violation,
                List.of(new Point(17, DRY_Y, 0)), grid);
        assertEquals(WaterOverhangBypass.Status.SEALED, plan.status());
        assertTrue(plan.waypoints().isEmpty());
    }

    @Test void unloadedBoundaryReportsUnresolvedInsteadOfSealed() {
        var grid = new SyntheticGrid();
        grid.fillCeiling(6, WATER_Y + 2, -8, 11, 8);
        // Mark an edge column unloaded so BFS cannot prove the basin is sealed.
        grid.unloaded.add(new BlockPos(5, WATER_Y, 8));
        var path = straightCrossingPath(0);

        var violation = WaterOverhangBypass.findViolation(path, 0, grid);
        assertNotNull(violation);

        var plan = WaterOverhangBypass.plan(new BlockPos(0, DRY_Y, 0), path, violation,
                List.of(new Point(17, DRY_Y, 0)), grid);
        assertEquals(WaterOverhangBypass.Status.UNRESOLVED, plan.status());
    }

    // --------------------------------------------------------- Navigator integration tests

    private static IPathExecutor mockExecutor(Goal goal, List<BlockPos> positions, int cursor) {
        List<BetterBlockPos> better = positions.stream()
                .map(p -> new BetterBlockPos(p.getX(), p.getY(), p.getZ()))
                .toList();
        IPath path = (IPath) Proxy.newProxyInstance(
                WaterOverhangBypassTest.class.getClassLoader(),
                new Class<?>[]{IPath.class},
                (p, m, args) -> switch (m.getName()) {
                    case "positions" -> better;
                    case "getGoal" -> goal;
                    default -> null;
                });
        return (IPathExecutor) Proxy.newProxyInstance(
                WaterOverhangBypassTest.class.getClassLoader(),
                new Class<?>[]{IPathExecutor.class},
                (p, m, args) -> switch (m.getName()) {
                    case "getPath" -> path;
                    case "getPosition" -> cursor;
                    default -> null;
                });
    }

    private static final class StubPort implements NativeBaritoneNavigator.Port {
        Goal customGoal;
        Goal pathingGoal;
        boolean pathing;
        boolean calculating;
        boolean customActive;
        IPathExecutor current;
        final List<Goal> startedGoals = new ArrayList<>();
        int cancels;

        @Override public boolean isClientThread() { return true; }
        @Override public boolean acquireNativeSettings() { return true; }
        @Override public void restoreNativeSettings() { }
        @Override public void startNativeGoal(Goal goal) {
            startedGoals.add(goal);
            customGoal = goal;
            customActive = true;
            // Simulate Baritone delay: pathingGoal updates on next Baritone tick, not immediately.
        }
        @Override public boolean ownsCustomGoal(Goal goal) { return customActive && customGoal == goal; }
        @Override public void refreshNativeGoal(Goal goal) { customGoal = goal; }
        @Override public void cancelNativeGoal(boolean hard, String reason) {
            cancels++;
            customGoal = null;
            pathingGoal = null;
            pathing = false;
            customActive = false;
            current = null;
        }
        @Override public Goal activeGoal() { return pathingGoal; }
        @Override public boolean isPathing() { return pathing; }
        @Override public boolean isCalcInProgress() { return calculating; }
        @Override public boolean isCustomGoalActive() { return customActive; }
        @Override public IPathExecutor currentPath() { return current; }
        @Override public IPathExecutor nextPath() { return null; }
    }

    private static final class StubWorld implements NativeBaritoneNavigator.WorldAccess {
        final SyntheticGrid grid;
        boolean inWater;
        NativeBaritoneNavigator.PlayerState player = new NativeBaritoneNavigator.PlayerState(
                new Point(0, DRY_Y, 0), 0.5, DRY_Y, 0.5, 0.0, 0.0, 0.0, true);

        StubWorld(SyntheticGrid grid) { this.grid = grid; }

        void moveTo(int x, int y, int z, boolean onGround) {
            player = new NativeBaritoneNavigator.PlayerState(
                    new Point(x, y, z), x + 0.5, y, z + 0.5, 0.1, 0.0, 0.0, onGround);
        }

        @Override public NativeBaritoneNavigator.PlayerState player() { return player; }
        @Override public boolean isPlayerInWater() { return inWater; }
        @Override public boolean isChunkLoaded(BlockPos pos) { return grid.isLoaded(pos); }
        @Override public boolean isStandable(Point pos) { return grid.isStandable(new BlockPos(pos.x(), pos.y(), pos.z())); }
        @Override public boolean isWithinTravelBounds(BlockPos pos) { return grid.isAllowed(pos); }
        @Override public boolean isProtected(BlockPos pos) { return false; }
        @Override public boolean isWaterSurface(BlockPos pos) { return grid.isWaterSurface(pos); }
        @Override public boolean hasLowWaterCeiling(BlockPos pos) { return grid.hasLowWaterCeiling(pos); }
        @Override public boolean isOpenWaterSurface(BlockPos pos) { return grid.isOpenWaterSurface(pos); }
    }

    @Test void navigatorSteersThroughBypassWaypointsAndRestoresOriginalGoalWithoutForeignGoalError() {
        var grid = new SyntheticGrid();
        grid.fillCeiling(6, WATER_Y + 2, -3, 11, 3);
        var port = new StubPort();
        var world = new StubWorld(grid);
        var token = new CoreEngine.Token(UUID.randomUUID(), 1L);
        var nav = new NativeBaritoneNavigator(port, world, () -> token, () -> { }, NOPLogger.NOP_LOGGER);

        Point target = new Point(17, DRY_Y, 0);
        assertTrue(nav.startLeg("GOAL_APPROACH", List.of(target), target::equals, 10L, 40));
        Goal originalGoal = nav.activeLeg().goal();

        // Baritone produces straight path through low2 overhang.
        port.pathingGoal = originalGoal;
        port.pathing = true;
        port.current = mockExecutor(originalGoal, straightCrossingPath(0), 0);

        // Tick 11: navigator detects low2 overhang and switches Baritone to first bypass waypoint.
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(11L));
        assertEquals(2, port.startedGoals.size());
        Goal wp1Goal = port.customGoal;
        assertNotSame(originalGoal, wp1Goal);
        assertInstanceOf(GoalBlock.class, wp1Goal);
        BlockPos wp1 = ((GoalBlock) wp1Goal).getGoalPos();

        // Tick 12: simulate 1-tick Baritone lag where PathingBehavior still holds originalGoal!
        // Must NOT trigger FOREIGN_GOAL_DETECTED and must NOT re-trigger bypass on stale path.
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(12L));
        assertEquals(2, port.startedGoals.size());

        // Baritone updates to wp1Goal and walks player into wp1 column -> advances to wp2!
        port.pathingGoal = wp1Goal;
        port.current = mockExecutor(wp1Goal, List.of(new BlockPos(0, DRY_Y, 0), wp1), 0);
        world.moveTo(wp1.getX(), wp1.getY(), wp1.getZ(), false);
        assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(13L));
        assertTrue(port.startedGoals.size() >= 3);

        // Step through remaining bypass waypoints until originalGoal is restored.
        long t = 14L;
        while (port.customGoal != originalGoal && t < 25L) {
            Goal g = port.customGoal;
            port.pathingGoal = g;
            BlockPos bp = ((GoalBlock) g).getGoalPos();
            port.current = mockExecutor(g, List.of(bp), 0);
            world.moveTo(bp.getX(), bp.getY(), bp.getZ(), false);
            assertEquals(NativeBaritoneNavigator.Result.MOVING, nav.tick(t++));
        }
        assertSame(originalGoal, port.customGoal, "Original leg goal must be restored after bypass");

        // Cancel during leg cleans up cleanly.
        nav.cancelSafe("TEST_DONE");
        assertFalse(nav.isActive());
        assertEquals(1, port.cancels);
    }

    @Test void navigatorFailsCleanlyOnSealedOverhangAndDefersGoalUntilEpochChange() {
        var grid = new SyntheticGrid();
        grid.fillCeiling(6, WATER_Y + 2, -8, 11, 8);
        var port = new StubPort();
        var world = new StubWorld(grid);
        var epoch = new long[]{1L};
        UUID taskId = UUID.randomUUID();
        var nav = new NativeBaritoneNavigator(port, world,
                () -> new CoreEngine.Token(taskId, epoch[0]), () -> { }, NOPLogger.NOP_LOGGER);

        Point target = new Point(17, DRY_Y, 0);
        assertTrue(nav.startLeg("GOAL_APPROACH", List.of(target), target::equals, 10L, 40));
        Goal originalGoal = nav.activeLeg().goal();
        port.pathingGoal = originalGoal;
        port.pathing = true;
        port.current = mockExecutor(originalGoal, straightCrossingPath(0), 0);

        assertEquals(NativeBaritoneNavigator.Result.FAILED, nav.tick(11L));
        assertEquals("WATER_OVERHANG_BLOCKED", nav.lastFailure());
        assertFalse(nav.isActive());

        // Same goal is temporarily blocked in loopTargets during cooldown within same epoch.
        assertFalse(nav.startLeg("GOAL_APPROACH", List.of(target), target::equals, 20L, 40));
        assertEquals("NO_SAFE_GOAL", nav.lastFailure());

        // Epoch change clears the temporary deferral cleanly.
        epoch[0] = 2L;
        assertTrue(nav.startLeg("GOAL_APPROACH", List.of(target), target::equals, 21L, 40));
    }

    @Test void shoreCrossingExtensionSupportsInlandAndSlopedBankWhileRejectingTruncatedOrUnsafePaths() {
        var grid = new SyntheticGrid();
        grid.maxX = 40;
        grid.waterMinX = 3;
        grid.waterMaxX = 22;
        var port = new StubPort();
        var world = new StubWorld(grid);
        var token = new CoreEngine.Token(UUID.randomUUID(), 1L);
        var nav = new NativeBaritoneNavigator(port, world, () -> token, () -> { }, NOPLogger.NOP_LOGGER);

        // Inland oak log 9 blocks past dry shore (shore x=23, goal x=31)
        Point inlandTarget = new Point(31, DRY_Y, 0);
        assertTrue(nav.startLeg("GOAL_ORE_APPROACH", List.of(inlandTarget), inlandTarget::equals, 1L, 40));
        Goal goal = nav.activeLeg().goal();
        port.pathingGoal = goal;
        port.pathing = true;

        List<BlockPos> inlandPath = new ArrayList<>();
        for (int x = 3; x <= 22; x++) inlandPath.add(new BlockPos(x, WATER_Y, 0));
        for (int x = 23; x <= 31; x++) inlandPath.add(new BlockPos(x, DRY_Y, 0));
        port.current = mockExecutor(goal, inlandPath, 14);

        // Swim steadily for 140 ticks across the river toward x=23 shore
        world.inWater = true;
        for (int t = 10; t <= 150; t++) {
            double x = 3.0 + (t - 10) * 0.105;
            world.player = new NativeBaritoneNavigator.PlayerState(
                    new Point((int) Math.floor(x), WATER_Y, 0), x, WATER_Y + 0.5, 0.5, 0.0, 0.0, 0.0, false);
            nav.observeWater(1L, t);
        }
        // Even with velX==0 on tick 150 and goal 13+ blocks away, shore at x=23 is 5.8 blocks ahead -> keep going!
        assertFalse(nav.requestShore(150L, true));
        // Losing air / underwater immediately overrides extension!
        assertTrue(nav.requestShore(150L, false));

        // Truncated path ending in water (not reaching activeGoalPoints) must NOT be extended!
        world.inWater = false;
        world.moveTo(0, DRY_Y, 0, true);
        var token2 = new CoreEngine.Token(UUID.randomUUID(), 2L);
        var nav2 = new NativeBaritoneNavigator(port, world, () -> token2, () -> { }, NOPLogger.NOP_LOGGER);
        assertTrue(nav2.startLeg("GOAL_ORE_APPROACH", List.of(inlandTarget), inlandTarget::equals, 200L, 40));
        Goal goal2 = nav2.activeLeg().goal();
        port.pathingGoal = goal2;
        port.pathing = true;
        List<BlockPos> truncated = new ArrayList<>();
        for (int x = 3; x <= 20; x++) truncated.add(new BlockPos(x, WATER_Y, 0));
        port.current = mockExecutor(goal2, truncated, 14);
        world.inWater = true;
        for (int t = 210; t <= 350; t++) {
            double x = 3.0 + (t - 210) * 0.105;
            world.player = new NativeBaritoneNavigator.PlayerState(
                    new Point((int) Math.floor(x), WATER_Y, 0), x, WATER_Y + 0.5, 0.5, 0.1, 0.0, 0.0, false);
            nav2.observeWater(2L, t);
        }
        assertTrue(nav2.requestShore(350L, true));
    }
}
