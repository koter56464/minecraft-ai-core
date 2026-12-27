package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class ObstacleTraversalTest {

    @Test
    void narrowSingleBlockPillarUsesNormalBaritoneDetour() {
        assertEquals(ObstacleTraversal.Strategy.NONE,
                ObstacleTraversal.chooseStrategy(1, true, true, false));
    }

    @Test
    void wideBarrierPrefersDirectHurdleOverStepOverAndDetour() {
        assertEquals(ObstacleTraversal.Strategy.DIRECT_HURDLE,
                ObstacleTraversal.chooseStrategy(2, true, true, false));
        assertEquals(ObstacleTraversal.Strategy.DIRECT_HURDLE,
                ObstacleTraversal.chooseStrategy(4, true, true, false));
    }

    @Test
    void fallsBackToStepOverWhenDirectHurdleUnavailableOrAlreadyTried() {
        assertEquals(ObstacleTraversal.Strategy.STEP_OVER,
                ObstacleTraversal.chooseStrategy(2, false, true, false));
        assertEquals(ObstacleTraversal.Strategy.STEP_OVER,
                ObstacleTraversal.chooseStrategy(2, true, true, true));
    }

    @Test
    void returnsNoneWhenNeitherHurdleNorStepOverIsSafe() {
        assertEquals(ObstacleTraversal.Strategy.NONE,
                ObstacleTraversal.chooseStrategy(3, false, false, false));
    }

    @Test
    void computesSignedDistancesAlongAllFourCardinalDirections() {
        assertEquals(1.25, ObstacleTraversal.distanceToNearFace(9.75, 8.5, 11, 8, 1, 0), 1e-6);
        assertEquals(0.40, ObstacleTraversal.distancePastFarFace(12.40, 8.5, 11, 8, 1, 0), 1e-6);
        assertEquals(1.25, ObstacleTraversal.distanceToNearFace(13.25, 8.5, 11, 8, -1, 0), 1e-6);
        assertEquals(0.40, ObstacleTraversal.distancePastFarFace(10.60, 8.5, 11, 8, -1, 0), 1e-6);
        assertEquals(0.20, ObstacleTraversal.lateralOffset(9.75, 8.7, 11, 8, 1, 0), 1e-6);
    }
}
