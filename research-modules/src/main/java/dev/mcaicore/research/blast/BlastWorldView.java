package dev.mcaicore.research.blast;

/**
 * Immutable read-only 3D world geometry view for blast escape analysis.
 * Zero Minecraft/Fabric dependencies; models full blocks, slabs/stairs, ceilings,
 * hazards, bounds, protection zones, and unloaded chunk uncertainty.
 */
public interface BlastWorldView {

    /** True iff chunk containing (x, y, z) is loaded in the client snapshot. */
    boolean isLoaded(int x, int y, int z);

    /** True iff (x, y, z) lies inside mission ExecutionBounds / travel limits. */
    boolean isWithinBounds(int x, int y, int z);

    /** True iff traversal through (x, y, z) is forbidden by ClientWorldProtection. */
    boolean isProtectedForTravel(int x, int y, int z);

    /**
     * True iff the block at (x, y, z) resists creeper explosion destruction (e.g. obsidian, bedrock,
     * waterlogged indestructible barrier, or protected structure). Destructible blocks (dirt, wood,
     * stone, cobblestone) return false and may be cratered by an earlier detonation in multi-blast sequences.
     */
    default boolean isBlastResistant(int x, int y, int z) {
        return isProtectedForTravel(x, y, z);
    }

    /**
     * Top collision surface height in [0.0, 1.0] for a support block at (x, y, z):
     * 1.0 for full solid block, 0.5 for bottom slab, 0.0 for air/non-solid,
     * Double.NaN if unloaded or hazardous floor (lava, magma, fire, cactus, portal, void).
     */
    double supportTopY(int x, int y, int z);

    /**
     * Lowest solid collision height in [0.0, 1.0] for an overhead/headroom block at (x, y, z):
     * 1.0 for completely open air (no obstruction in this voxel), 0.5 for top slab,
     * 0.0 for full solid block, Double.NaN if unloaded or hazardous space.
     */
    double ceilingBottomY(int x, int y, int z);

    int OCCLUDER_NONE = 0;
    int OCCLUDER_FULL = 1;
    int OCCLUDER_BOTTOM_SLAB = 2;
    int OCCLUDER_TOP_SLAB = 3;
    int OCCLUDER_CUSTOM_BOX = 4;

    /**
     * True iff the exact world point (wx, wy, wz) lies inside a loaded, solid blast-occluding collision box.
     * Unloaded blocks conservatively return false (never assume unknown terrain provides blast cover).
     */
    boolean occludesBlastRay(double wx, double wy, double wz);

    /**
     * Fast per-voxel blast occluder classification for exact 3D DDA ray traversal.
     * Unloaded and hazardous/air voxels MUST return {@link #OCCLUDER_NONE}.
     */
    default int blastOccluderType(int bx, int by, int bz) {
        if (!isLoaded(bx, by, bz)) return OCCLUDER_NONE;
        boolean bot = occludesBlastRay(bx + 0.5, by + 0.25, bz + 0.5);
        boolean top = occludesBlastRay(bx + 0.5, by + 0.75, bz + 0.5);
        if (bot && top) return OCCLUDER_FULL;
        if (bot) return OCCLUDER_BOTTOM_SLAB;
        if (top) return OCCLUDER_TOP_SLAB;
        return OCCLUDER_NONE;
    }

    /**
     * Exact ray-segment intersection test inside voxel (bx, by, bz) over parameter range [tEnter, tExit]
     * for {@link #OCCLUDER_CUSTOM_BOX} shapes (thin panes, posts, walls, stairs).
     */
    default boolean occludesRaySegmentInVoxel(int bx, int by, int bz,
                                              double x0, double y0, double z0,
                                              double dx, double dy, double dz,
                                              double tEnter, double tExit) {
        double tMid = 0.5 * (tEnter + tExit);
        return occludesBlastRay(x0 + dx * tMid, y0 + dy * tMid, z0 + dz * tMid);
    }

    /**
     * Stable integer geometry token for voxel (bx, by, bz) used by world-change-safe visibility caches.
     * Any change to occlusion geometry or loaded status MUST change this token.
     */
    default int voxelGeometryToken(int bx, int by, int bz) {
        return isLoaded(bx, by, bz) ? blastOccluderType(bx, by, bz) : -1;
    }

    /**
     * Exact convex-hull prefilter: returns true iff EVERY voxel in [minX..maxX] x [minY..maxY] x [minZ..maxZ]
     * has {@link #OCCLUDER_NONE}. When true, every straight ray contained in this box is guaranteed unoccluded.
     */
    default boolean isBoxCompletelyOpen(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    if (blastOccluderType(x, y, z) != OCCLUDER_NONE) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Computes a deterministic geometry hash over the closed voxel box [minX..maxX] x [minY..maxY] x [minZ..maxZ]
     * to detect in-place world mutations even when snapshotRevision is unchanged.
     */
    default long boxGeometryHash(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        long h = 0xcbf29ce484222325L;
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    h ^= (voxelGeometryToken(x, y, z) & 0xFFFFFFFFL);
                    h *= 0x100000001b3L;
                }
            }
        }
        return h;
    }

    /**
     * True iff the voxel (x, y, z) is safe non-hazardous space (no lava, fire, cactus, powder snow, portal, fluid).
     */
    boolean isHazardFreeSpace(int x, int y, int z);

    /**
     * Returns the exact standing Y surface coordinate if a 0.6 x 1.8 player can stand at column (x, z)
     * with integer feet block coordinate y (support may be in y-1 for full blocks, or in y for bottom slabs),
     * or Double.NaN if standing is illegal/unloaded/blocked by ceiling.
     */
    default double standingSurfaceY(int x, int y, int z) {
        if (!isLoaded(x, y, z) || !isLoaded(x, y - 1, z) || !isLoaded(x, y + 1, z)) return Double.NaN;
        if (!isWithinBounds(x, y, z) || isProtectedForTravel(x, y, z)) return Double.NaN;
        if (!isHazardFreeSpace(x, y, z) || !isHazardFreeSpace(x, y + 1, z)) return Double.NaN;

        // Case 1: bottom slab inside cell y itself (surface at y + 0.5).
        double inCellSupport = supportTopY(x, y, z);
        double surfaceY;
        if (Double.isNaN(inCellSupport)) return Double.NaN;
        if (inCellSupport > 0.0 && inCellSupport <= 0.6) {
            surfaceY = y + inCellSupport;
        } else if (inCellSupport > 0.6) {
            // Full solid block fills cell y -> cannot stand inside cell y.
            return Double.NaN;
        } else {
            // Case 2: cell y is open; check floor block at y - 1.
            double belowSupport = supportTopY(x, y - 1, z);
            if (Double.isNaN(belowSupport) || belowSupport <= 0.0) return Double.NaN;
            surfaceY = (y - 1) + belowSupport;
        }

        // Verify 1.8-block player hitbox vertical clearance above surfaceY.
        double headTop = surfaceY + 1.8;
        int firstCheckY = (int) Math.floor(surfaceY + 0.01);
        int lastCheckY = (int) Math.floor(headTop - 1e-6);
        for (int cy = firstCheckY; cy <= lastCheckY; cy++) {
            if (!isLoaded(x, cy, z) || !isHazardFreeSpace(x, cy, z)) return Double.NaN;
            // Skip the bottom slab we are standing on (already accounted for by surfaceY).
            if (cy == y && inCellSupport > 0.0 && inCellSupport <= 0.6) {
                double ceil = ceilingBottomY(x, cy, z);
                if (Double.isNaN(ceil) || (cy + ceil) < headTop && ceil < 1.0 && ceil > inCellSupport) {
                    return Double.NaN;
                }
                continue;
            }
            double ceil = ceilingBottomY(x, cy, z);
            if (Double.isNaN(ceil)) return Double.NaN;
            if (ceil < 1.0 && cy + ceil < headTop - 1e-6) return Double.NaN;
        }
        return surfaceY;
    }

    /** True iff a standing player at surfaceY has sufficient overhead clearance to jump by deltaY (up to +1.25). */
    default boolean hasHeadroomUpTo(int x, int z, double fromY, double maxHeadY) {
        int y0 = (int) Math.floor(fromY + 0.05);
        int y1 = (int) Math.floor(maxHeadY - 1e-6);
        for (int cy = y0; cy <= y1; cy++) {
            if (!isLoaded(x, cy, z) || !isHazardFreeSpace(x, cy, z)) return false;
            double ceil = ceilingBottomY(x, cy, z);
            if (Double.isNaN(ceil)) return false;
            // ceil == 1.0 means the voxel is open through its top (no solid ceiling inside this voxel).
            if (ceil < 1.0 && cy + ceil < maxHeadY - 1e-6) return false;
        }
        return true;
    }
}
