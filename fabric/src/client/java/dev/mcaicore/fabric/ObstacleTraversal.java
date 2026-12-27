package dev.mcaicore.fabric;

/**
 * Pure cost-based selector for crossing 1-block-tall solid obstacles on level ground.
 * Evaluates lateral detour overhead against a single direct hurdle jump or step-over
 * without any arena-specific assumptions.
 */
final class ObstacleTraversal {
    static final int HURDLE_OVERHEAD_TICKS = 4;
    static final int STEP_OVER_OVERHEAD_TICKS = 10;
    static final int DETOUR_TICKS_PER_SIDE_BLOCK = 6;

    enum Strategy {
        NONE,
        DIRECT_HURDLE,
        STEP_OVER
    }

    private ObstacleTraversal() {}

    /**
     * Chooses the lowest-cost safe traversal strategy across a blocking 1-block-tall cell.
     *
     * @param detourHalfWidth   minimum perpendicular offset (in blocks, {@code >= 1}) required
     *                          to walk around the barrier on the same level ({@code 1} = 1×1 pillar)
     * @param canDirectHurdle   whether physics & safety preconditions allow a clean sprint-jump
     *                          directly over the obstacle without landing on top
     * @param canStepOver       whether standing on top of the obstacle and stepping down is safe
     * @param directHurdleTried whether a direct hurdle was already attempted at this barrier
     */
    static Strategy chooseStrategy(int detourHalfWidth, boolean canDirectHurdle,
                                   boolean canStepOver, boolean directHurdleTried) {
        if (detourHalfWidth <= 1) {
            return Strategy.NONE;
        }
        int detourOverhead = detourHalfWidth * DETOUR_TICKS_PER_SIDE_BLOCK;
        if (canDirectHurdle && !directHurdleTried && HURDLE_OVERHEAD_TICKS < detourOverhead) {
            return Strategy.DIRECT_HURDLE;
        }
        if (canStepOver && STEP_OVER_OVERHEAD_TICKS < detourOverhead) {
            return Strategy.STEP_OVER;
        }
        return Strategy.NONE;
    }

    /**
     * Computes signed horizontal distance from player center to the near face of a 1-block
     * obstacle along a cardinal axis ({@code dx, dz} in {@code {-1, 0, 1}}, one non-zero).
     * Positive means player center is still in front of the near face.
     */
    static double distanceToNearFace(double px, double pz, int wallX, int wallZ, int dx, int dz) {
        if (dx > 0) return wallX - px;
        if (dx < 0) return px - (wallX + 1.0);
        if (dz > 0) return wallZ - pz;
        return pz - (wallZ + 1.0);
    }

    /**
     * Computes signed horizontal progress past the far face of the obstacle.
     * Positive means player center has cleared the far face.
     */
    static double distancePastFarFace(double px, double pz, int wallX, int wallZ, int dx, int dz) {
        if (dx > 0) return px - (wallX + 1.0);
        if (dx < 0) return wallX - px;
        if (dz > 0) return pz - (wallZ + 1.0);
        return wallZ - pz;
    }

    /** Perpendicular lateral deviation from the obstacle center line. */
    static double lateralOffset(double px, double pz, int wallX, int wallZ, int dx, int dz) {
        return dx != 0 ? Math.abs(pz - (wallZ + 0.5)) : Math.abs(px - (wallX + 0.5));
    }
}
