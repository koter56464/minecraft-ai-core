package dev.mcaicore.research.tactical;

import dev.mcaicore.research.blast.BlastWorldView;
import dev.mcaicore.research.common.VoxelPos;
import java.util.Objects;

/**
 * Zero-copy immutable {@link BlastWorldView} decorator overlaying 1 or 2 virtually placed solid
 * cover blocks for exact Phase 2.1 3D DDA blast/LOS evaluation without cloning the voxel grid.
 */
public final class SingleBlockOverlayWorld implements BlastWorldView {

    private final BlastWorldView delegate;
    private final int x1, y1, z1;
    private final boolean hasSecond;
    private final int x2, y2, z2;

    public SingleBlockOverlayWorld(BlastWorldView delegate, VoxelPos block1) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        Objects.requireNonNull(block1, "block1");
        this.x1 = block1.x(); this.y1 = block1.y(); this.z1 = block1.z();
        this.hasSecond = false;
        this.x2 = 0; this.y2 = 0; this.z2 = 0;
    }

    public SingleBlockOverlayWorld(BlastWorldView delegate, VoxelPos block1, VoxelPos block2) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        Objects.requireNonNull(block1, "block1");
        Objects.requireNonNull(block2, "block2");
        this.x1 = block1.x(); this.y1 = block1.y(); this.z1 = block1.z();
        this.hasSecond = true;
        this.x2 = block2.x(); this.y2 = block2.y(); this.z2 = block2.z();
    }

    private boolean isPlaced(int x, int y, int z) {
        return (x == x1 && y == y1 && z == z1)
                || (hasSecond && x == x2 && y == y2 && z == z2);
    }

    @Override public boolean isLoaded(int x, int y, int z) { return isPlaced(x, y, z) || delegate.isLoaded(x, y, z); }
    @Override public boolean isWithinBounds(int x, int y, int z) { return delegate.isWithinBounds(x, y, z); }
    @Override public boolean isProtectedForTravel(int x, int y, int z) { return delegate.isProtectedForTravel(x, y, z); }
    @Override public double supportTopY(int x, int y, int z) { return isPlaced(x, y, z) ? 1.0 : delegate.supportTopY(x, y, z); }
    @Override public double ceilingBottomY(int x, int y, int z) { return isPlaced(x, y, z) ? 0.0 : delegate.ceilingBottomY(x, y, z); }
    @Override public boolean isHazardFreeSpace(int x, int y, int z) { return !isPlaced(x, y, z) && delegate.isHazardFreeSpace(x, y, z); }

    @Override
    public boolean occludesBlastRay(double wx, double wy, double wz) {
        int bx = (int) Math.floor(wx), by = (int) Math.floor(wy), bz = (int) Math.floor(wz);
        return isPlaced(bx, by, bz) || delegate.occludesBlastRay(wx, wy, wz);
    }

    @Override
    public int blastOccluderType(int bx, int by, int bz) {
        return isPlaced(bx, by, bz) ? OCCLUDER_FULL : delegate.blastOccluderType(bx, by, bz);
    }

    @Override
    public int voxelGeometryToken(int bx, int by, int bz) {
        return isPlaced(bx, by, bz) ? 0x7F01 : delegate.voxelGeometryToken(bx, by, bz);
    }

    @Override
    public boolean isBoxCompletelyOpen(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        if (x1 >= minX && x1 <= maxX && y1 >= minY && y1 <= maxY && z1 >= minZ && z1 <= maxZ) return false;
        if (hasSecond && x2 >= minX && x2 <= maxX && y2 >= minY && y2 <= maxY && z2 >= minZ && z2 <= maxZ) return false;
        return delegate.isBoxCompletelyOpen(minX, minY, minZ, maxX, maxY, maxZ);
    }
}
