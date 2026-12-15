package dev.mcaicore.research.tactical;

import dev.mcaicore.research.blast.BlastWorldView;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.tactical.TacticalContracts.ProtectedZone;
import java.util.List;
import java.util.Objects;

/**
 * Zero-copy read-only {@link BlastWorldView} overlay modeling world geometry destruction
 * caused by one or more earlier creeper explosions in a multi-blast sequence.
 *
 * <p>Conservative Minecraft crater model:
 * <ul>
 *   <li>Any destructible block ({@code !delegate.isBlastResistant(x,y,z)} and outside protected zones)
 *       whose voxel center lies within {@code craterRadius = blastPower * 0.95} of an earlier
 *       epicenter is converted to open air ({@link BlastWorldView#OCCLUDER_NONE}) for all subsequent
 *       explosions and ranged LOS checks.</li>
 *   <li>Blast-resistant blocks (e.g. obsidian, bedrock, protected structures) survive intact.</li>
 *   <li>Overrides {@link #voxelGeometryToken} so {@code BlastVisibilityCache} boxGeometryHash
 *       automatically distinguishes pre-crater vs post-crater geometry with zero stale reuse.</li>
 * </ul>
 */
public final class PostBlastCraterWorld implements BlastWorldView {

    /** Conservative crater destruction radius multiplier (~2.85 blocks for power 3.0 creeper). */
    public static final double CRATER_RADIUS_FACTOR = 0.95;

    public record Crater(double cx, double cy, double cz, double radiusSq) {}

    private final BlastWorldView delegate;
    private final Crater[] craters;
    private final List<ProtectedZone> protectedZones;

    public PostBlastCraterWorld(BlastWorldView delegate, Crater[] craters, List<ProtectedZone> protectedZones) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.craters = Objects.requireNonNull(craters, "craters");
        this.protectedZones = protectedZones == null ? List.of() : protectedZones;
    }

    public static PostBlastCraterWorld withAddedCrater(
            BlastWorldView base, double cx, double cy, double cz, double blastPower,
            List<ProtectedZone> protectedZones) {
        double r = blastPower * CRATER_RADIUS_FACTOR;
        Crater added = new Crater(cx, cy, cz, r * r);
        if (base instanceof PostBlastCraterWorld existing) {
            Crater[] next = new Crater[existing.craters.length + 1];
            System.arraycopy(existing.craters, 0, next, 0, existing.craters.length);
            next[existing.craters.length] = added;
            return new PostBlastCraterWorld(existing.delegate, next,
                    existing.protectedZones.isEmpty() ? protectedZones : existing.protectedZones);
        }
        return new PostBlastCraterWorld(base, new Crater[]{added}, protectedZones);
    }

    /** True iff voxel (bx, by, bz) was destroyed (turned to air) by an earlier explosion crater. */
    public boolean isCratered(int bx, int by, int bz) {
        double vx = bx + 0.5, vy = by + 0.5, vz = bz + 0.5;
        boolean inAny = false;
        for (Crater c : craters) {
            double dx = vx - c.cx(), dy = vy - c.cy(), dz = vz - c.cz();
            if (dx * dx + dy * dy + dz * dz <= c.radiusSq()) {
                inAny = true;
                break;
            }
        }
        if (!inAny) return false;
        if (delegate.isBlastResistant(bx, by, bz)) return false;
        if (!protectedZones.isEmpty()) {
            VoxelPos vp = new VoxelPos(bx, by, bz);
            for (ProtectedZone pz : protectedZones) {
                if (pz.containsBlock(vp)) return false;
            }
        }
        return true;
    }

    @Override public boolean isLoaded(int x, int y, int z) { return delegate.isLoaded(x, y, z); }
    @Override public boolean isWithinBounds(int x, int y, int z) { return delegate.isWithinBounds(x, y, z); }
    @Override public boolean isProtectedForTravel(int x, int y, int z) { return delegate.isProtectedForTravel(x, y, z); }
    @Override public boolean isBlastResistant(int x, int y, int z) { return delegate.isBlastResistant(x, y, z); }
    @Override public boolean isHazardFreeSpace(int x, int y, int z) { return isCratered(x, y, z) || delegate.isHazardFreeSpace(x, y, z); }

    @Override
    public double supportTopY(int x, int y, int z) {
        return isCratered(x, y, z) ? 0.0 : delegate.supportTopY(x, y, z);
    }

    @Override
    public double ceilingBottomY(int x, int y, int z) {
        return isCratered(x, y, z) ? 1.0 : delegate.ceilingBottomY(x, y, z);
    }

    @Override
    public boolean occludesBlastRay(double wx, double wy, double wz) {
        int bx = (int) Math.floor(wx), by = (int) Math.floor(wy), bz = (int) Math.floor(wz);
        if (isCratered(bx, by, bz)) return false;
        return delegate.occludesBlastRay(wx, wy, wz);
    }

    @Override
    public int blastOccluderType(int bx, int by, int bz) {
        if (isCratered(bx, by, bz)) return OCCLUDER_NONE;
        return delegate.blastOccluderType(bx, by, bz);
    }

    @Override
    public boolean occludesRaySegmentInVoxel(int bx, int by, int bz,
                                             double x0, double y0, double z0,
                                             double dx, double dy, double dz,
                                             double tEnter, double tExit) {
        if (isCratered(bx, by, bz)) return false;
        return delegate.occludesRaySegmentInVoxel(bx, by, bz, x0, y0, z0, dx, dy, dz, tEnter, tExit);
    }

    @Override
    public int voxelGeometryToken(int bx, int by, int bz) {
        if (isCratered(bx, by, bz)) return 0x43524154; // distinct cratered-air token for cache safety!
        return delegate.voxelGeometryToken(bx, by, bz);
    }
}
