package dev.mcaicore.fabric;

import java.util.List;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TravelLookTest {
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
        assertEquals(16, TravelLook.walk(detour, 0, .5, .5, 0, 6).yaw());
        var corner = TravelLook.walk(detour, 1, -1.3, .5, 90, 6);
        assertTrue(corner.yaw() > 90 && corner.yaw() <= 106);
        assertNull(TravelLook.walk(List.of(p, p.west()), 0, -.7, .5, 90, 6));
        assertNull(TravelLook.walk(List.of(p, p.above()), 0, .5, .5, 90, 6));
        assertEquals(6, TravelLook.walk(detour, 0, .5, .5, 0, 6).pitch());
    }

    @Test void anticipatesCoherentTravelWithoutAimingThroughDeepShaftsOrPickingArbitrarySides() {
        var north = new dev.mcaicore.C4SegmentedRoute.Point(0, 64, -8);
        var south = new dev.mcaicore.C4SegmentedRoute.Point(0, 64, 10);
        var deep = new dev.mcaicore.C4SegmentedRoute.Point(0, 42, 4);
        var near = new dev.mcaicore.C4SegmentedRoute.Point(0, 64, 2);
        assertNull(TravelLook.departure(List.of(north, south), .5, 64, .5));
        assertNull(TravelLook.departure(List.of(deep), .5, 64, .5));
        assertNull(TravelLook.departure(List.of(near), .5, 64, .5));
        assertEquals(180f, Math.abs(TravelLook.departure(List.of(north), .5, 64, .5)));
        var look = TravelLook.align(0, 78, 180);
        assertEquals(16f, look.yaw());
        assertEquals(70f, look.pitch());
        assertEquals(179f, TravelLook.align(179, 6, -180).yaw());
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
