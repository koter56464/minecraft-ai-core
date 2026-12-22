package dev.mcaicore.fabric;

import java.util.List;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TravelLookTest {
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
