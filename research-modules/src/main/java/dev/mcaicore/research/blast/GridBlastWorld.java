package dev.mcaicore.research.blast;

import java.util.Arrays;

/**
 * Pure-Java immutable 3D voxel fixture world for deterministic adversarial testing & benchmarking of M3.
 * Supports full blocks, bottom slabs, top slabs, hazards, unloaded chunks, protection zones, and travel bounds.
 */
public final class GridBlastWorld implements BlastWorldView {

    public static final byte AIR = 0;
    public static final byte SOLID = 1;
    public static final byte BOTTOM_SLAB = 2; // [0.0 .. 0.5]
    public static final byte TOP_SLAB = 3;    // [0.5 .. 1.0]
    public static final byte HAZARD = 4;      // lava/fire/cactus/portal
    public static final byte UNLOADED = 5;    // chunk absent
    public static final byte THIN_WALL = 6;   // [0.375..0.625] x [0..1] x [0..1] thin pane/wall
    public static final byte THIN_POST = 7;   // [0.375..0.625] x [0..1] x [0.375..0.625] thin fence post
    public static final byte OBSIDIAN = 8;    // blast-resistant full solid block (survives creeper crater)

    private final int minX, minY, minZ;
    private final int sizeX, sizeY, sizeZ;
    private final byte[] blocks;
    private final boolean[] protectedMask;
    private final int boundCenterX, boundCenterZ, boundRadiusSq;

    private GridBlastWorld(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ,
                           byte[] blocks, boolean[] protectedMask,
                           int boundCenterX, int boundCenterZ, int boundRadius) {
        this.minX = minX; this.minY = minY; this.minZ = minZ;
        this.sizeX = sizeX; this.sizeY = sizeY; this.sizeZ = sizeZ;
        this.blocks = blocks.clone();
        this.protectedMask = protectedMask.clone();
        this.boundCenterX = boundCenterX;
        this.boundCenterZ = boundCenterZ;
        this.boundRadiusSq = boundRadius * boundRadius;
    }

    private int index(int x, int y, int z) {
        int ix = x - minX, iy = y - minY, iz = z - minZ;
        if (ix < 0 || ix >= sizeX || iy < 0 || iy >= sizeY || iz < 0 || iz >= sizeZ) return -1;
        return (iy * sizeZ + iz) * sizeX + ix;
    }

    private byte blockAt(int x, int y, int z) {
        int idx = index(x, y, z);
        return idx < 0 ? UNLOADED : blocks[idx];
    }

    @Override
    public boolean isLoaded(int x, int y, int z) {
        int idx = index(x, y, z);
        return idx >= 0 && blocks[idx] != UNLOADED;
    }

    @Override
    public boolean isWithinBounds(int x, int y, int z) {
        long dx = (long) x - boundCenterX;
        long dz = (long) z - boundCenterZ;
        return dx * dx + dz * dz <= boundRadiusSq;
    }

    @Override
    public boolean isProtectedForTravel(int x, int y, int z) {
        int idx = index(x, y, z);
        return idx >= 0 && protectedMask[idx];
    }

    @Override
    public boolean isBlastResistant(int x, int y, int z) {
        return blockAt(x, y, z) == OBSIDIAN || isProtectedForTravel(x, y, z);
    }

    @Override
    public double supportTopY(int x, int y, int z) {
        return switch (blockAt(x, y, z)) {
            case SOLID, OBSIDIAN, TOP_SLAB, THIN_WALL, THIN_POST -> 1.0;
            case BOTTOM_SLAB -> 0.5;
            case AIR -> 0.0;
            default -> Double.NaN; // HAZARD or UNLOADED
        };
    }

    @Override
    public double ceilingBottomY(int x, int y, int z) {
        return switch (blockAt(x, y, z)) {
            case AIR, BOTTOM_SLAB -> 1.0; // bottom slab does not block overhead headroom above 0.5
            case TOP_SLAB -> 0.5;
            case SOLID, OBSIDIAN, THIN_WALL, THIN_POST -> 0.0;
            default -> Double.NaN; // HAZARD or UNLOADED
        };
    }

    @Override
    public boolean occludesBlastRay(double wx, double wy, double wz) {
        int bx = (int) Math.floor(wx), by = (int) Math.floor(wy), bz = (int) Math.floor(wz);
        byte b = blockAt(bx, by, bz);
        double fx = wx - bx, fy = wy - by, fz = wz - bz;
        return switch (b) {
            case SOLID, OBSIDIAN -> true;
            case BOTTOM_SLAB -> fy <= 0.5;
            case TOP_SLAB -> fy >= 0.5;
            case THIN_WALL -> fx >= 0.375 && fx <= 0.625;
            case THIN_POST -> fx >= 0.375 && fx <= 0.625 && fz >= 0.375 && fz <= 0.625;
            default -> false; // AIR, HAZARD, UNLOADED never count as solid cover!
        };
    }

    @Override
    public int blastOccluderType(int bx, int by, int bz) {
        return switch (blockAt(bx, by, bz)) {
            case SOLID, OBSIDIAN -> OCCLUDER_FULL;
            case BOTTOM_SLAB -> OCCLUDER_BOTTOM_SLAB;
            case TOP_SLAB -> OCCLUDER_TOP_SLAB;
            case THIN_WALL, THIN_POST -> OCCLUDER_CUSTOM_BOX;
            default -> OCCLUDER_NONE;
        };
    }

    @Override
    public boolean occludesRaySegmentInVoxel(int bx, int by, int bz,
                                             double x0, double y0, double z0,
                                             double dx, double dy, double dz,
                                             double tEnter, double tExit) {
        byte b = blockAt(bx, by, bz);
        if (b == THIN_WALL) {
            return intersectsSubAabb(x0, y0, z0, dx, dy, dz, tEnter, tExit,
                    bx + 0.375, by, bz, bx + 0.625, by + 1.0, bz + 1.0);
        }
        if (b == THIN_POST) {
            return intersectsSubAabb(x0, y0, z0, dx, dy, dz, tEnter, tExit,
                    bx + 0.375, by, bz + 0.375, bx + 0.625, by + 1.0, bz + 0.625);
        }
        return false;
    }

    /** Exact Kay-Kajiya slab-method ray-segment vs AABB intersection over [tEnter, tExit]. */
    public static boolean intersectsSubAabb(
            double x0, double y0, double z0, double dx, double dy, double dz,
            double tMin, double tMax,
            double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        // X slab
        if (Math.abs(dx) < 1e-12) {
            if (x0 < minX || x0 > maxX) return false;
        } else {
            double inv = 1.0 / dx;
            double t1 = (minX - x0) * inv;
            double t2 = (maxX - x0) * inv;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            if (t1 > tMin) tMin = t1;
            if (t2 < tMax) tMax = t2;
            if (tMin > tMax + 1e-9) return false;
        }
        // Y slab
        if (Math.abs(dy) < 1e-12) {
            if (y0 < minY || y0 > maxY) return false;
        } else {
            double inv = 1.0 / dy;
            double t1 = (minY - y0) * inv;
            double t2 = (maxY - y0) * inv;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            if (t1 > tMin) tMin = t1;
            if (t2 < tMax) tMax = t2;
            if (tMin > tMax + 1e-9) return false;
        }
        // Z slab
        if (Math.abs(dz) < 1e-12) {
            if (z0 < minZ || z0 > maxZ) return false;
        } else {
            double inv = 1.0 / dz;
            double t1 = (minZ - z0) * inv;
            double t2 = (maxZ - z0) * inv;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            if (t1 > tMin) tMin = t1;
            if (t2 < tMax) tMax = t2;
            if (tMin > tMax + 1e-9) return false;
        }
        return tMax >= tMin - 1e-9;
    }

    @Override
    public int voxelGeometryToken(int bx, int by, int bz) {
        return blockAt(bx, by, bz);
    }

    @Override
    public boolean isBoxCompletelyOpen(int x0, int y0, int z0, int x1, int y1, int z1) {
        int ix0 = Math.max(0, x0 - minX), ix1 = Math.min(sizeX - 1, x1 - minX);
        int iy0 = Math.max(0, y0 - minY), iy1 = Math.min(sizeY - 1, y1 - minY);
        int iz0 = Math.max(0, z0 - minZ), iz1 = Math.min(sizeZ - 1, z1 - minZ);
        if (ix0 > ix1 || iy0 > iy1 || iz0 > iz1) return true;
        final byte[] b = this.blocks;
        final int sx = this.sizeX, sz = this.sizeZ;
        for (int iy = iy0; iy <= iy1; iy++) {
            int yBase = iy * sz;
            for (int iz = iz0; iz <= iz1; iz++) {
                int row = (yBase + iz) * sx;
                for (int ix = ix0; ix <= ix1; ix++) {
                    byte v = b[row + ix];
                    if (v == SOLID || v == OBSIDIAN || v == BOTTOM_SLAB || v == TOP_SLAB || v == THIN_WALL || v == THIN_POST) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    @Override
    public long boxGeometryHash(int x0, int y0, int z0, int x1, int y1, int z1) {
        long h = 0xcbf29ce484222325L;
        final byte[] b = this.blocks;
        final int sx = this.sizeX, sy = this.sizeY, sz = this.sizeZ;
        final int mX = this.minX, mY = this.minY, mZ = this.minZ;
        for (int y = y0; y <= y1; y++) {
            int iy = y - mY;
            boolean yIn = iy >= 0 && iy < sy;
            int yBase = iy * sz;
            for (int z = z0; z <= z1; z++) {
                int iz = z - mZ;
                boolean yzIn = yIn && iz >= 0 && iz < sz;
                int row = (yBase + iz) * sx;
                for (int x = x0; x <= x1; x++) {
                    int ix = x - mX;
                    byte v = (yzIn && ix >= 0 && ix < sx) ? b[row + ix] : UNLOADED;
                    h ^= (v & 0xFFL);
                    h *= 0x100000001b3L;
                }
            }
        }
        return h;
    }

    @Override
    public boolean isHazardFreeSpace(int x, int y, int z) {
        byte b = blockAt(x, y, z);
        return b != HAZARD && b != UNLOADED;
    }

    /** Creates a mutable builder copy for world-change / mutation tests without mutating this snapshot. */
    public Builder toBuilder() {
        return new Builder(minX, minY, minZ, sizeX, sizeY, sizeZ, blocks, protectedMask,
                boundCenterX, boundCenterZ, (int) Math.sqrt(boundRadiusSq));
    }

    public static final class Builder {
        private final int minX, minY, minZ, sizeX, sizeY, sizeZ;
        private final byte[] blocks;
        private final boolean[] protectedMask;
        private int boundCenterX = 0, boundCenterZ = 0, boundRadius = 96;

        public Builder(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ) {
            this.minX = minX; this.minY = minY; this.minZ = minZ;
            this.sizeX = sizeX; this.sizeY = sizeY; this.sizeZ = sizeZ;
            this.blocks = new byte[sizeX * sizeY * sizeZ];
            this.protectedMask = new boolean[sizeX * sizeY * sizeZ];
        }

        private Builder(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ,
                        byte[] blocks, boolean[] protectedMask, int bx, int bz, int br) {
            this.minX = minX; this.minY = minY; this.minZ = minZ;
            this.sizeX = sizeX; this.sizeY = sizeY; this.sizeZ = sizeZ;
            this.blocks = blocks.clone();
            this.protectedMask = protectedMask.clone();
            this.boundCenterX = bx; this.boundCenterZ = bz; this.boundRadius = br;
        }

        public Builder bounds(int cx, int cz, int radius) {
            this.boundCenterX = cx; this.boundCenterZ = cz; this.boundRadius = radius;
            return this;
        }

        public Builder fill(int x0, int y0, int z0, int x1, int y1, int z1, byte type) {
            for (int y = y0; y <= y1; y++)
                for (int z = z0; z <= z1; z++)
                    for (int x = x0; x <= x1; x++)
                        set(x, y, z, type);
            return this;
        }

        public Builder set(int x, int y, int z, byte type) {
            int ix = x - minX, iy = y - minY, iz = z - minZ;
            if (ix >= 0 && ix < sizeX && iy >= 0 && iy < sizeY && iz >= 0 && iz < sizeZ) {
                blocks[(iy * sizeZ + iz) * sizeX + ix] = type;
            }
            return this;
        }

        public Builder protect(int x0, int y0, int z0, int x1, int y1, int z1) {
            for (int y = y0; y <= y1; y++)
                for (int z = z0; z <= z1; z++)
                    for (int x = x0; x <= x1; x++) {
                        int ix = x - minX, iy = y - minY, iz = z - minZ;
                        if (ix >= 0 && ix < sizeX && iy >= 0 && iy < sizeY && iz >= 0 && iz < sizeZ) {
                            protectedMask[(iy * sizeZ + iz) * sizeX + ix] = true;
                        }
                    }
            return this;
        }

        public Builder fillAll(byte type) {
            Arrays.fill(blocks, type);
            return this;
        }

        public GridBlastWorld build() {
            return new GridBlastWorld(minX, minY, minZ, sizeX, sizeY, sizeZ,
                    blocks, protectedMask, boundCenterX, boundCenterZ, boundRadius);
        }
    }
}
