package dev.mcaicore.fabric;

import java.util.List;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TravelLookTest {
    @Test void lowerGoalBehindLeavesUsesOnlyAnUnambiguousObservedOpening() {
        var target = new dev.mcaicore.C4SegmentedRoute.Point(4, 66, 1);
        for (int side : List.of(-1, 1)) {
            var bearing = TravelLook.departure(List.of(target), .5, 68, .5, p ->
                    p.x() == 0 && p.y() == 68 || p.x() == 1 && p.y() == 67 && p.z() == 2 * side);
            assertEquals(side < 0 ? 180f : 0f, Math.abs(bearing));
        }
        var direct = TravelLook.departure(List.of(target), .5, 68, .5, p -> true);
        assertEquals(direct, TravelLook.departure(List.of(target), .5, 68, .5, p -> p.z() != 0));
        assertEquals(direct, TravelLook.departure(List.of(target), .5, 68, .5, p -> false));
    }

    @Test void anticipatesBothSwitchbackDirectionsBeforeLandingWithoutTurningIntoTheWallEarly() {
        var p = BlockPos.ZERO;
        for (int sign : List.of(-1, 1)) {
            var path = List.of(p.west(), p, p.east().above(), p.offset(0, 2, sign));
            float yaw = -90;
            assertEquals(yaw, TravelLook.walk(path, 1, .5, .5, yaw, 0, .1, 0).yaw());
            for (double x : new double[] { .75, .81, .88, .97, 1.04, 1.13, 1.21 }) {
                float turned = TravelLook.walk(path, 1, x, .5, yaw, -3, .11, 0).yaw();
                assertTrue((turned - yaw) * sign >= 0 && Math.abs(turned - yaw) <= 16);
                yaw = turned;
            }
            assertTrue((yaw + 90) * sign > 30 && (yaw + 90) * sign <= 54);
        }
        var reverse = List.of(p.west(), p, p.east(), p);
        assertEquals(-90, TravelLook.walk(reverse, 1, .9, .5, -90, 0, .08, 0).yaw());
    }

    @Test void rearmOnlyAfterRealPathProgressNeverByRepeatedPlanningAtRest() {
        var window = new WalkStartProcess.Window();
        var p = BlockPos.ZERO;
        assertTrue(window.atFirstStep(p, 0, 90));
        assertTrue(window.atFirstStep(p, 0, 100));
        assertFalse(window.atFirstStep(p, 0, 101));
        assertFalse(window.atFirstStep(p.east(8), 0, 102));
        assertFalse(window.atFirstStep(p, 2, 103));
        assertFalse(window.atFirstStep(p.east(), 0, 104));
        assertFalse(window.atFirstStep(p.east(8), 0, 105));
        assertFalse(window.atFirstStep(p.east(), 6, 106));
        assertTrue(window.atFirstStep(p.east(8), 0, 110));
        assertFalse(window.atFirstStep(p.east(8), 0, 121));
        assertFalse(window.atFirstStep(p.east(8), 0, 99));
    }

    @Test void launchAlongFirstEdgeBeforeLeadingTheSecondOne() {
        var p = BlockPos.ZERO;
        var bend = List.of(p, p.east(), p.east().north().below());
        assertEquals(-90, TravelLook.walk(bend, 0, .5, .5, -90, 0, 0, 0).yaw());
        assertTrue(TravelLook.walk(bend, 0, 1.25, .5, -90, 0, .14, 0).yaw() < -90);
        var straight = List.of(p, p.north(), p.north(2));
        // A player offset to the left must move diagonally into the corridor.
        assertTrue(TravelLook.walk(straight, 0, .04, .5, 180, 0, 0, 0).yaw() > 180);
        assertEquals(180, TravelLook.walk(straight, 0, .5, .5, 180, 0, 0, 0).yaw());
    }

    @Test void shorelineNeedsDryCoreAndObservedShallowsAcrossTheFullCoast() {
        java.util.function.Predicate<BlockPos> ground = p -> p.getY() == 70 && p.getX() >= 0;
        java.util.function.Predicate<BlockPos> shallow = p -> p.getY() == 70 && p.getX() == -1;
        assertTrue(FabricWorldPort.stableFooting(.24, 71, .5, -.03, 0, ground, shallow));
        assertFalse(FabricWorldPort.stableFooting(.24, 71, .5, -.03, 0, ground, p -> false));
        assertFalse(FabricWorldPort.stableFooting(.24, 71, .5, -.06, 0, ground, shallow));
        assertFalse(FabricWorldPort.stableFooting(.02, 71, .5, 0, 0, ground, shallow));
        assertFalse(FabricWorldPort.stableFooting(-.12, 71, .5, 0, 0, ground, shallow));
        assertFalse(FabricWorldPort.stableFooting(.24, 71, .5, 0, 0, p -> false, p -> true));
    }

    @Test void turnTowardMotionWhenTheExecutorLeavesItsOldTangent() {
        var p = BlockPos.ZERO;
        var north = List.of(p, p.north(), p.north(2));
        // Facing NW and running west, while the stale path still points north.
        var moving = TravelLook.walk(north, 0, .5, .5, 145, 0, -.16, 0);
        assertTrue(moving.yaw() < 145 && moving.yaw() >= 129);
        assertTrue(TravelLook.walk(north, 0, .5, .5, 145, 0, 0, 0).yaw() > 145);
        assertEquals(-179, Math.IEEEremainder(TravelLook.walkingHeading(-179, -.01, -.2), 360), 1e-5);
        assertEquals(110, TravelLook.walkingHeading(110, -.2, 0), 1e-5);
        assertEquals(170, TravelLook.walkingHeading(170, -.02, 0), 1e-5);
    }

    @Test void lookAlongAnIsolatedLedgeOnlyWhenTheOpeningIsUnambiguous() {
        var high = new dev.mcaicore.C4SegmentedRoute.Point(4, 82, -13);
        assertEquals(90f, TravelLook.departure(List.of(high), .5, 40, .5, p -> p.x() < 0));
        assertNull(TravelLook.departure(List.of(high), .5, 40, .5, p -> p.x() != 0));
        assertNull(TravelLook.departure(List.of(high), .5, 40, .5, p -> false));
    }

    @Test void anticipateUphillOnlyAcrossAnOpenLevelCorner() {
        var high = new dev.mcaicore.C4SegmentedRoute.Point(-12, 73, -12);
        var shaft = new dev.mcaicore.C4SegmentedRoute.Point(0, 73, 4);
        assertEquals(135f, TravelLook.departure(List.of(high), .5, 45, .5, p -> true));
        assertNull(TravelLook.departure(List.of(high), .5, 45, .5, p -> p.x() != 0));
        assertNull(TravelLook.departure(List.of(high), .5, 45, .5, p -> p.z() != 0));
        assertNull(TravelLook.departure(List.of(high), .5, 45, .5, p -> p.x() == 0 || p.z() == 0));
        assertNull(TravelLook.departure(List.of(shaft), .5, 45, .5, p -> true));
    }

    @Test void turnOnShallowStepOnlyWhileContactSurvivesCoasting() {
        java.util.function.Predicate<BlockPos> step = p -> p.getY() == (p.getX() >= 0 ? 70 : 69);
        assertTrue(FabricWorldPort.stableFooting(-.18, 71, .5, -.015, 0, step));
        assertFalse(FabricWorldPort.stableFooting(-.18, 71, .5, -.055, 0, step));
        assertFalse(FabricWorldPort.stableFooting(-.18, 71, .5, -.015, 0,
                p -> p.getY() == 70 && p.getX() >= 0));
        assertFalse(FabricWorldPort.stableFooting(-.32, 71, .5, 0, 0, step));
    }

    @Test void aGroundedFootOverAnEdgeStillNeedsImmediateMovement() {
        var floor = new BlockPos(-2, 70, -5);
        assertTrue(FabricWorldPort.stableFooting(-1.5, 71, -4.5, 0, 0, floor::equals));
        assertFalse(FabricWorldPort.stableFooting(-1.5, 71, -5.17, 0, -.05, floor::equals));
        assertFalse(FabricWorldPort.stableFooting(-1.5, 71, -4.6, 0, -.07, floor::equals));
        assertFalse(FabricWorldPort.stableFooting(-1.5, 71, -4.5, .15, 0, p -> true));
        assertFalse(FabricWorldPort.stableFooting(-1.5, 70.5, -4.5, 0, 0, p -> true));
    }

    @Test void tracksRealDetourAndLeadsCornersWithoutLookingBackAtPassedNodes() {
        var p = BlockPos.ZERO;
        var detour = List.of(p, p.west(), p.west(2), p.west(2).north(), p.north(), p.east().north());
        assertEquals(16, TravelLook.walk(detour, 0, .5, .5, 0, 6, 0, 0).yaw());
        var corner = TravelLook.walk(detour, 1, -1.3, .5, 90, 6, 0, 0);
        assertTrue(corner.yaw() > 90 && corner.yaw() <= 106);
        assertNull(TravelLook.walk(List.of(p, p.west()), 0, -.7, .5, 90, 6, 0, 0));
        assertNull(TravelLook.walk(List.of(p, p.above()), 0, .5, .5, 90, 6, 0, 0));
        assertEquals(6, TravelLook.walk(detour, 0, .5, .5, 0, 6, 0, 0).pitch());
    }

    @Test void anticipatesCoherentTravelWithoutAimingThroughDeepShaftsOrPickingArbitrarySides() {
        var north = new dev.mcaicore.C4SegmentedRoute.Point(0, 64, -8);
        var south = new dev.mcaicore.C4SegmentedRoute.Point(0, 64, 10);
        var deep = new dev.mcaicore.C4SegmentedRoute.Point(0, 42, 4);
        var near = new dev.mcaicore.C4SegmentedRoute.Point(0, 64, 2);
        assertNull(TravelLook.departure(List.of(north, south), .5, 64, .5, p -> true));
        assertNull(TravelLook.departure(List.of(deep), .5, 64, .5, p -> true));
        assertNull(TravelLook.departure(List.of(near), .5, 64, .5, p -> true));
        assertEquals(180f, Math.abs(TravelLook.departure(List.of(north), .5, 64, .5, p -> true)));
        var look = TravelLook.align(0, 78, 180);
        assertEquals(16f, look.yaw());
        assertEquals(70f, look.pitch());
        assertEquals(179f, TravelLook.align(179, 6, -180).yaw());
    }

    @Test void shelfAlignmentFinishesOnTheShortArcWithoutPitchDriftOrAnEasingTail() {
        var look = new TravelLook(-151, 13);
        for (float yaw : new float[]{-159, -167, -175, -180, -180}) {
            look = TravelLook.shelf(look.yaw(), look.pitch(), 180);
            assertEquals(new TravelLook(yaw, 13), look);
        }
        assertEquals(180, TravelLook.shelf(179, 6, -180).yaw());
        assertEquals(8, TravelLook.shelf(0, 0, 90).yaw());
    }

    @Test void boundedTurnsAndStableVerticalAim() {
        var back = TravelLook.toward(0,0,0,0,-1,42);
        assertEquals(42f,Math.abs(back.yaw()));
        assertEquals(123f,TravelLook.toward(123,0,0,-2,0,28).yaw());
        assertEquals(180f,TravelLook.toward(179,0,0,0,-1,28).yaw());
        assertNull(TravelLook.sample(List.of(BlockPos.ZERO,BlockPos.ZERO.east()),0,2.1,0,.5,90,0));
    }
    @Test void onlyReserveTheActualOpponentDuringRecovery() {
        var state = new ContactEpisode();
        state.struck(7,40);
        assertTrue(state.exchanging(48,7,12));
        assertFalse(state.exchanging(48,8,12));
        assertFalse(state.exchanging(48,7,18));
        assertFalse(state.exchanging(51,7,12));
    }
    @Test void explorationPrefersClosingDistanceToLoadedWood() {
        var p = BlockPos.ZERO;
        assertTrue(UniversalGoalExecution.frontierCost(p,p.east(24),p.east(52))
                < UniversalGoalExecution.frontierCost(p,p.west(8),p.east(52)));
        assertTrue(UniversalGoalExecution.frontierCost(p,p.east(24),null)
                > UniversalGoalExecution.frontierCost(p,p.west(8),null));
    }
    @Test void avoidsCrossingTheLastChaseWhenChoosingAnAlternativeTree() {
        var here = BlockPos.ZERO;
        var mob = here.east(15);
        assertTrue(UniversalGoalExecution.crossesChase(here, here.east(30), mob));
        assertFalse(UniversalGoalExecution.crossesChase(here, here.west(20), mob));
        assertFalse(UniversalGoalExecution.crossesChase(here, here.east(5), mob));
        assertFalse(UniversalGoalExecution.crossesChase(here, here.east(30), mob.above(10)));
        assertFalse(UniversalGoalExecution.crossesChase(here, here.east(30), null));
    }

    @Test void takesShortArcAndLevelsPitchWithoutSnapping() {
        var path = List.of(BlockPos.ZERO, BlockPos.ZERO.north(), BlockPos.ZERO.north(2));
        var look = TravelLook.sample(path, 0, .45, 0, .5, 179, 60);
        assertTrue(look.yaw() > 179 && look.yaw() < 182);
        assertEquals(52, look.pitch());
        assertEquals(16, Math.abs(TravelLook.sample(path, 0, .5, 0, .5, 0, 0).yaw()));
        // Moderate 22-degree bend stays below 5 deg/tick (smooth visual sweep, no jerky snap).
        var gentle = TravelLook.sample(path, 0, .5, 0, .5, 158, 0);
        assertTrue(Math.abs(gentle.yaw() - 158) > 2.0 && Math.abs(gentle.yaw() - 158) < 5.0);
    }

    @Test void looksUpStairsButDoesNotCutCornerOrTurnAfterArrival() {
        var path = List.of(BlockPos.ZERO, new BlockPos(0, 1, 1), new BlockPos(1, 1, 1));
        var look = TravelLook.sample(path, 0, .5, 0, .5, 0, 0);
        assertEquals(0, look.yaw());
        assertTrue(look.pitch() < 0);
        assertNull(TravelLook.sample(path, 2, 1.5, 1, 1.5, 0, 0));
    }

    @Test void doesNotTradeUnansweredHitsOrWaitThroughBlockedAim() {
        assertTrue(FabricWorldPort.abandonDuel(true, false, 0, 0));
        assertTrue(FabricWorldPort.abandonDuel(false, false, 4, 0));
        assertTrue(FabricWorldPort.abandonDuel(false, false, 0, 8));
        assertFalse(FabricWorldPort.abandonDuel(false, false, 0, 5));
        assertFalse(FabricWorldPort.abandonDuel(true, true, 0, 0));
    }
}
