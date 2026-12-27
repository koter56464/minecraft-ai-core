package dev.mcaicore.research.reachability;

/**
 * Pure read-only local terrain view for M2 LocalReachabilityCertifier and baselines.
 *
 * <p>Uses only client-visible loaded block information; unloaded chunks are explicitly marked
 * via {@link #isLoaded(int, int, int)} and NEVER assumed passable or permanently solid.
 */
public interface ReachabilityWorldView {

    double PLAYER_HEIGHT = 1.8;

    enum ToolTier {
        NONE(0),
        WOOD(1),
        STONE(2),
        IRON(3),
        DIAMOND(4),
        UNBREAKABLE(Integer.MAX_VALUE);

        private final int rank;

        ToolTier(int rank) { this.rank = rank; }

        public int rank() { return rank; }

        public boolean canMine(ToolTier required) {
            return required != UNBREAKABLE && this.rank >= required.rank;
        }
    }

    /** True iff chunk containing (x, y, z) is loaded on the client. */
    boolean isLoaded(int x, int y, int z);

    /** True iff (x, y, z) lies within active policy travel bounds (e.g. home/exploration tether). */
    boolean isWithinTravelBounds(int x, int y, int z);

    /** True iff (x, y, z) is protected (spawn/home/claim) and cannot be dug or placed into. */
    boolean isProtected(int x, int y, int z);

    /** True iff (x, y, z) is free of damage hazards (lava, fire, magma, cactus, berry bush). */
    boolean isHazardFreeSpace(int x, int y, int z);

    /** True iff (x, y, z) contains water or other swimmable liquid. */
    boolean isLiquid(int x, int y, int z);

    /**
     * Local top surface height inside block (x, y, z) in [0, 1], or {@link Double#NaN} if no floor support.
     * Examples: air -> NaN, bottom slab -> 0.5, full block / top slab -> 1.0.
     */
    double supportTopY(int x, int y, int z);

    /**
     * Lowest solid collision face inside block (x, y, z) in [0, 1]; 1.0 means completely open space.
     * Examples: air -> 1.0, top slab -> 0.5, full block or bottom slab -> 0.0.
     */
    double ceilingBottomY(int x, int y, int z);

    /** True iff (x, y, z) is a non-air solid obstacle that could potentially be mined. */
    boolean isSolidBlock(int x, int y, int z);

    /** Minimum pickaxe/tool tier needed to break block (x, y, z), or UNBREAKABLE if bedrock/protected/unloaded. */
    ToolTier requiredToolTierToMine(int x, int y, int z);

    /** Stable compact state token for witness-change verification at a single voxel. */
    int voxelStateCode(int x, int y, int z);

    /**
     * Exact Minecraft standing surface Y for feet inside cell (x, y, z), or {@link Double#NaN}
     * if unloaded, out of bounds, hazardous, liquid (when !allowSwimming), unsupported, or lacking 1.8m clearance.
     */
    default double standingSurfaceY(int x, int y, int z, boolean allowSwimming) {
        if (!isLoaded(x, y, z) || !isLoaded(x, y - 1, z) || !isLoaded(x, y + 1, z)) {
            return Double.NaN;
        }
        if (!isWithinTravelBounds(x, y, z)) {
            return Double.NaN;
        }
        double inCellSupport = supportTopY(x, y, z);
        double surfaceY;
        if (!Double.isNaN(inCellSupport) && inCellSupport <= 0.6) {
            surfaceY = y + inCellSupport; // bottom slab / low step inside (x, y, z)
        } else if (Double.isNaN(inCellSupport)) {
            double belowSupport = supportTopY(x, y - 1, z);
            if (Double.isNaN(belowSupport) || belowSupport < 0.99) {
                return Double.NaN;
            }
            surfaceY = y;
        } else {
            return Double.NaN; // full solid block occupies feet cell
        }

        if (!hasHeadroomUpTo(x, z, surfaceY, surfaceY + PLAYER_HEIGHT, allowSwimming)) {
            return Double.NaN;
        }
        return surfaceY;
    }

    /** True iff column (x, z) is loaded, hazard-free, and unobstructed over [fromY, headTopY). */
    default boolean hasHeadroomUpTo(int x, int z, double fromY, double headTopY, boolean allowSwimming) {
        int yStart = (int) Math.floor(fromY + 1e-4);
        int yEnd = (int) Math.floor(headTopY - 1e-4);
        for (int cy = yStart; cy <= yEnd; cy++) {
            if (!isLoaded(x, cy, z) || !isHazardFreeSpace(x, cy, z)) {
                return false;
            }
            if (!allowSwimming && isLiquid(x, cy, z)) {
                return false;
            }
            double supp = supportTopY(x, cy, z);
            double ceil = ceilingBottomY(x, cy, z);
            if (!Double.isNaN(supp)) {
                double solidBot = (ceil < 1.0) ? (cy + ceil) : cy;
                double solidTop = cy + supp;
                if (solidBot < headTopY - 1e-4 && solidTop > fromY + 1e-4) {
                    return false;
                }
            } else if (ceil < 1.0 && cy + ceil < headTopY - 1e-4) {
                return false;
            }
        }
        return true;
    }

    /** True iff any block in the vertical span [fromY, headTopY) at (x, z) is unloaded. */
    default boolean touchesUnloadedColumn(int x, int z, double fromY, double headTopY) {
        int yStart = (int) Math.floor(fromY) - 1;
        int yEnd = (int) Math.floor(headTopY) + 1;
        for (int cy = yStart; cy <= yEnd; cy++) {
            if (!isLoaded(x, cy, z)) {
                return true;
            }
        }
        return false;
    }
}
