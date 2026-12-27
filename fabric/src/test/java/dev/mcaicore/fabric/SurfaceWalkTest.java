package dev.mcaicore.fabric;

import dev.mcaicore.C4SegmentedRoute.Point;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class SurfaceWalkTest {
    @Test void directLogSurveyIgnoresOtherSpeciesButCraftingRetainsAlternatives() {
        var recipes = dev.mcaicore.autonomy.RecipeCatalog.standard();
        var oak = recipes.gatherSourceFor("minecraft:oak_log").orElseThrow();
        var stone = recipes.gatherSourceFor("minecraft:cobblestone").orElseThrow();
        assertTrue(UniversalGoalExecution.acceptsLog(oak, "minecraft:oak_log"));
        assertFalse(UniversalGoalExecution.acceptsLog(oak, "minecraft:spruce_log"));
        assertTrue(UniversalGoalExecution.acceptsLog(null, "minecraft:spruce_log"));
        assertTrue(UniversalGoalExecution.acceptsLog(stone, "minecraft:spruce_log"));
    }

    @Test void coastOnlyBeforeSharpChangesOfHeadingAndNeverExtendTheWindow() {
        var walk = new SurfaceWalk();
        var reverse = new BlockPos(-16, 64, 0);
        walk.arrived(10);
        assertFalse(walk.brakeForTurn(11, .5, .5, .15, 0, new BlockPos(16, 64, 4)));
        assertTrue(walk.brakeForTurn(11, .5, .5, .15, 0, new BlockPos(0, 64, 16)));
        assertTrue(walk.brakeForTurn(12, .5, .5, .09, 0, reverse));
        assertFalse(walk.brakeForTurn(13, .5, .5, .04, 0, reverse));
        assertFalse(walk.brakeForTurn(14, .5, .5, .15, 0, reverse));
        walk.clear();
        assertFalse(walk.brakeForTurn(11, .5, .5, .15, 0, reverse));
    }

    @Test void narrowLipAlsoOffersTheValidatedStepAboveIt() {
        var lip = new Point(4, 65, 4);
        var above = new Point(4, 66, 3);
        var goals = new ArrayList<>(List.of(lip));
        SurfaceWalk.addLandings(new BlockPos(4, 72, -10), new ChunkPos(0, 0), goals, above::equals);
        assertEquals(List.of(lip, above), goals);
    }

    @Test void progressesIntoNewTerrainInsteadOfShuttlingAcrossAChunkBorder() {
        var walk = new SurfaceWalk();
        var p = new BlockPos(-7, 74, 13);
        walk.observe(p, 0);
        assertTrue(walk.cost(p, p.south(22)) < walk.cost(p, p.north(18)));
        assertTrue(walk.cost(p, p.south(22)) < walk.cost(p, p.south(7)));
        var q = p.east(15).below(3);
        walk.observe(q, 90); // The camera is looking back.
        assertTrue(walk.cost(q, q.east(24)) < walk.cost(q, q.south(12)));
        assertTrue(walk.cost(q, q.south(16)) < walk.cost(q, q.west(16)));
        walk.observe(q.west(), 90);
        assertTrue(walk.cost(q, q.east(18)) < walk.cost(q, q.west(18)));
        walk.clear();
        walk.observe(q, 90);
        assertTrue(walk.cost(q, q.west(18)) < walk.cost(q, q.east(18)));
    }

    @Test void downhillRunoutIsAnExactPrecheckedCellNotARadius() {
        var ledge = new Point(-12, 72, 4);
        var edge = new Point(-16, 72, 8);
        var blocked = new Point(-12, 72, 12);
        var high = new Point(-8, 77, 6);
        var goals = new ArrayList<>(List.of(ledge, edge, blocked, high));
        SurfaceWalk.addLandings(new BlockPos(4, 76, 8), new ChunkPos(-1, 0), goals, p -> p.z() != 12);
        assertEquals(List.of(ledge, edge, blocked, high, new Point(-13, 72, 4)), goals);
    }

    @Test void noExtraDestinationsWhenThereIsNoSafeLanding() {
        var goals = new ArrayList<>(List.of(new Point(6, 70, 5), new Point(6, 70, 6)));
        SurfaceWalk.addLandings(new BlockPos(6, 72, 19), new ChunkPos(0, 0), goals, p -> false);
        assertEquals(2, goals.size());
    }

    @Test void perimeterTurnPrefersFreshLateralChunkOverParallelReversal() {
        // Reproduces walkanti82dj L21->L22 geometry: walking East along z=-36..-40,
        // hitting the home ring at (52, 127, -40) with prior stops at (20,-36) and (36,-36).
        var walk = new SurfaceWalk();
        walk.observe(new BlockPos(20, 128, -36), -90);
        walk.observe(new BlockPos(36, 128, -36), -90);
        var edge = new BlockPos(52, 127, -40);
        walk.observe(edge, -90);
        var freshSouth = new BlockPos(56, 127, -24);     // 89 deg right turn into unexplored East
        var reverseParallel = new BlockPos(40, 127, -56); // 113 deg reversal parallel to prior trail
        assertTrue(walk.cost(edge, freshSouth) < walk.cost(edge, reverseParallel),
                "Fresh lateral turn must beat a >100 deg parallel reversal");
    }

    @Test void forestCanopyStaysOnSurfaceWhileCavesAndWaterStayOffSurface() {
        // Under tree leaves: canSeeSky=false, but MOTION_BLOCKING_NO_LEAVES equals feetY.
        assertTrue(SurfaceWalk.onSurface(false, false, false, 70, 70));
        assertTrue(SurfaceWalk.onSurface(false, false, false, 68, 70));
        // Open sky always counts as dry surface unless underground/in water.
        assertTrue(SurfaceWalk.onSurface(false, false, true, 64, 70));
        // Negative controls: real cave roof, underground ore mode, or in water.
        assertFalse(SurfaceWalk.onSurface(false, false, false, 52, 70));
        assertFalse(SurfaceWalk.onSurface(true, false, true, 70, 70));
        assertFalse(SurfaceWalk.onSurface(false, true, true, 70, 70));
    }

    @Test void traversedDrySurfaceChunksAreMarkedWhileUndergroundAirAndWaterAreNot() {
        var explored = new java.util.HashSet<ChunkPos>();
        assertTrue(SurfaceWalk.recordTraversedChunk(false, true, false, new BlockPos(35, 70, 20), explored));
        assertTrue(explored.contains(new ChunkPos(2, 1)));
        // Duplicate chunk returns false without side effects.
        assertFalse(SurfaceWalk.recordTraversedChunk(false, true, false, new BlockPos(40, 70, 22), explored));
        // Negative controls: underground, airborne, or in water must not mark chunks explored.
        assertFalse(SurfaceWalk.recordTraversedChunk(true, true, false, new BlockPos(50, 40, 20), explored));
        assertFalse(SurfaceWalk.recordTraversedChunk(false, false, false, new BlockPos(66, 70, 20), explored));
        assertFalse(SurfaceWalk.recordTraversedChunk(false, true, true, new BlockPos(82, 62, 20), explored));
        assertEquals(1, explored.size());
    }

    @Test void penalizesElevationRidgesCrossedExploredChunksAndEnclosedPockets() {
        var walk = new SurfaceWalk();
        var start = new BlockPos(164, 80, 356);
        walk.observe(start, -90);
        var flat = new BlockPos(184, 80, 356);
        // Positive: intervening ridge (midSurfaceY=94) or steep climb (targetSurfaceY=100) costs more than level ground.
        assertTrue(walk.cost(start, flat, 80, 80, 0, 1) < walk.cost(start, flat, 100, 90, 0, 1));
        assertTrue(walk.cost(start, flat, 80, 80, 0, 1) < walk.cost(start, flat, 76, 94, 0, 1));
        // Positive: crossing an already-explored chunk or entering a 3-sided interior pocket is penalized.
        assertTrue(walk.cost(start, flat, 80, 80, 0, 2) < walk.cost(start, flat, 80, 80, 1, 2));
        assertTrue(walk.cost(start, flat, 80, 80, 0, 2) < walk.cost(start, flat, 80, 80, 0, 3));
        // Negative control: normal gentle slope (<=4 blocks) and <=2 explored neighbors add zero terrain/pocket penalty.
        assertEquals(walk.cost(start, flat, 80, 80, 0, 0), walk.cost(start, flat, 84, 82, 0, 2), 1e-6);
    }

    @Test void countsCrossedExploredChunksAndCardinalsAndFiltersCliffUndercuts() {
        var explored = new java.util.HashSet<>(List.of(
                new ChunkPos(10, 22), new ChunkPos(10, 21), new ChunkPos(8, 21), new ChunkPos(9, 22)));
        assertEquals(0, SurfaceWalk.crossedExploredChunks(new ChunkPos(10, 22), new ChunkPos(11, 22), explored));
        assertEquals(1, SurfaceWalk.crossedExploredChunks(new ChunkPos(11, 22), new ChunkPos(9, 21), explored));
        assertEquals(3, SurfaceWalk.exploredCardinalNeighbors(new ChunkPos(9, 21), explored));
        assertEquals(1, SurfaceWalk.exploredCardinalNeighbors(new ChunkPos(11, 21), explored));
        // Cliff undercut (y=76 under y=100 surface) rejected on dry surface, allowed underground.
        assertFalse(SurfaceWalk.isSurfaceGoal(true, 76, 100));
        assertTrue(SurfaceWalk.isSurfaceGoal(true, 96, 100));
        assertTrue(SurfaceWalk.isSurfaceGoal(false, 76, 100));
        // Excessive detour threshold triggers only when both travel > min(72, max(48, 1.9*init)) and remaining > 10.
        assertTrue(SurfaceWalk.excessiveSurveyDetour(53.0, 27.0, 18.0));
        assertTrue(SurfaceWalk.excessiveSurveyDetour(74.0, 43.0, 18.0));
        assertFalse(SurfaceWalk.excessiveSurveyDetour(47.8, 25.0, 18.0));
        assertFalse(SurfaceWalk.excessiveSurveyDetour(52.6, 42.0, 18.0));
        assertFalse(SurfaceWalk.excessiveSurveyDetour(74.0, 43.0, 8.0));
    }

    @Test void surveyDetourThresholdsKeepTheFinalTenBlocksAndBoundLongLegs() {
        assertFalse(SurfaceWalk.excessiveSurveyDetour(48, 15, 11));
        assertTrue(SurfaceWalk.excessiveSurveyDetour(49, 15, 11));
        assertFalse(SurfaceWalk.excessiveSurveyDetour(143, 27, 10));
        assertTrue(SurfaceWalk.excessiveSurveyDetour(73, 60, 12));
    }

    @Test void cliffFilterDoesNotRejectInteriorResourceGoals() {
        assertTrue(SurfaceWalk.isSurfaceGoal(false, 79, 104));
        assertFalse(SurfaceWalk.isSurfaceGoal(true, 79, 104));
        assertTrue(SurfaceWalk.isSurfaceGoal(true, 100, 104));
    }
}
