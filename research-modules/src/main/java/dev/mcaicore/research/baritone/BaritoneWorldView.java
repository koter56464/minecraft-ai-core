package dev.mcaicore.research.baritone;

import dev.mcaicore.research.reachability.ReachabilityWorldView;

/**
 * Extended read-only voxel view for Phase 3 M2 Baritone-Compatible Reachability Certification.
 * Explicitly models special interactive/climbable blocks (doors, trapdoors, ladders, vines) so
 * unmodeled Baritone traversal mechanics ALWAYS trigger conservative {@code UNKNOWN} rather than
 * false {@code UNREACHABLE}.
 */
public interface BaritoneWorldView extends ReachabilityWorldView {

    /**
     * True iff (x, y, z) contains an interactive or exotic climbable/traversable block not fully
     * simulated by the local movement graph (e.g. door, fence gate, trapdoor, ladder, vine,
     * scaffolding, soul sand, bubble column, boat, piston).
     */
    boolean isUnmodeledInteractiveBlock(int x, int y, int z);

    /** True iff (x, y, z) is a water source or flowing water block where swimming / fall-cancellation applies. */
    default boolean isWater(int x, int y, int z) {
        return isLiquid(x, y, z) && isHazardFreeSpace(x, y, z);
    }

    /** True iff (x, y, z) is safe to break under Baritone's {@code strictLiquidCheck} (no adjacent lava/water flood). */
    default boolean hasAdjacentDangerousFluid(int x, int y, int z, boolean strictLiquidCheck) {
        int[][] adj = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] d : adj) {
            int ax = x + d[0], ay = y + d[1], az = z + d[2];
            if (!isLoaded(ax, ay, az)) return true; // conservative: unknown fluid behind block!
            if (!isHazardFreeSpace(ax, ay, az)) return true; // lava!
            if (strictLiquidCheck && isLiquid(ax, ay, az)) return true;
        }
        return false;
    }

    /**
     * Returns true iff a player can occupy water cell (x, y, z) while swimming
     * (loaded, within bounds, hazard-free, water at feet or head, unobstructed 2-block vertical span).
     */
    default boolean canSwimIn(int x, int y, int z) {
        if (!isLoaded(x, y, z) || !isLoaded(x, y + 1, z)) return false;
        if (!isWithinTravelBounds(x, y, z)) return false;
        if (!isHazardFreeSpace(x, y, z) || !isHazardFreeSpace(x, y + 1, z)) return false;
        if (isSolidBlock(x, y, z) || isSolidBlock(x, y + 1, z)) return false;
        return isWater(x, y, z) || isWater(x, y + 1, z);
    }
}
