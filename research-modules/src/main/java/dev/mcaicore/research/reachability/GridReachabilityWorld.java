package dev.mcaicore.research.reachability;

import java.util.Arrays;

/**
 * Immutable voxel grid implementing {@link ReachabilityWorldView} for headless tests and JMH benchmarks.
 * Supports full blocks with specific mining ToolTiers, slabs, ceilings, liquids, hazards,
 * protected zones, travel bounds, unloaded chunks, and snapshotted {@link #toBuilder()} mutation.
 */
public final class GridReachabilityWorld implements ReachabilityWorldView {

    public static final byte AIR = 0;
    public static final byte DIRT = 1;           // solid, ToolTier.NONE
    public static final byte STONE = 2;          // solid, ToolTier.WOOD
    public static final byte IRON_ORE = 3;       // solid, ToolTier.STONE
    public static final byte OBSIDIAN = 4;       // solid, ToolTier.DIAMOND
    public static final byte BEDROCK = 5;        // solid, UNBREAKABLE
    public static final byte BOTTOM_SLAB = 6;    // half-height 0.5, ToolTier.WOOD
    public static final byte TOP_SLAB = 7;       // upper-half 0.5..1.0, ToolTier.WOOD
    public static final byte LAVA_HAZARD = 8;    // hazard, unwalkable
    public static final byte WATER_LIQUID = 9;   // liquid (blocked when !allowSwimming)
    public static final byte UNLOADED = 10;      // unloaded chunk sentinel
    public static final byte PROTECTED_STONE = 11; // protected full block
    public static final byte PROTECTED_AIR = 12;   // protected air (cannot place scaffold)
    public static final byte OUT_OF_BOUNDS = 13;   // travel-bounds sentinel

    private final int minX, minY, minZ;
    private final int sizeX, sizeY, sizeZ;
    private final byte[] blocks;
    private final byte outsideDefault;

    private GridReachabilityWorld(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ,
                                  byte[] blocks, byte outsideDefault) {
        this.minX = minX; this.minY = minY; this.minZ = minZ;
        this.sizeX = sizeX; this.sizeY = sizeY; this.sizeZ = sizeZ;
        this.blocks = blocks;
        this.outsideDefault = outsideDefault;
    }

    private byte getBlock(int x, int y, int z) {
        int ix = x - minX, iy = y - minY, iz = z - minZ;
        if (ix < 0 || ix >= sizeX || iy < 0 || iy >= sizeY || iz < 0 || iz >= sizeZ) {
            return outsideDefault;
        }
        return blocks[(iy * sizeZ + iz) * sizeX + ix];
    }

    @Override
    public boolean isLoaded(int x, int y, int z) {
        return getBlock(x, y, z) != UNLOADED;
    }

    @Override
    public boolean isWithinTravelBounds(int x, int y, int z) {
        return getBlock(x, y, z) != OUT_OF_BOUNDS;
    }

    @Override
    public boolean isProtected(int x, int y, int z) {
        byte b = getBlock(x, y, z);
        return b == PROTECTED_STONE || b == PROTECTED_AIR;
    }

    @Override
    public boolean isHazardFreeSpace(int x, int y, int z) {
        byte b = getBlock(x, y, z);
        return b != LAVA_HAZARD && b != UNLOADED;
    }

    @Override
    public boolean isLiquid(int x, int y, int z) {
        return getBlock(x, y, z) == WATER_LIQUID;
    }

    @Override
    public double supportTopY(int x, int y, int z) {
        return switch (getBlock(x, y, z)) {
            case DIRT, STONE, IRON_ORE, OBSIDIAN, BEDROCK, TOP_SLAB, PROTECTED_STONE -> 1.0;
            case BOTTOM_SLAB -> 0.5;
            default -> Double.NaN;
        };
    }

    @Override
    public double ceilingBottomY(int x, int y, int z) {
        return switch (getBlock(x, y, z)) {
            case DIRT, STONE, IRON_ORE, OBSIDIAN, BEDROCK, PROTECTED_STONE -> 0.0;
            case TOP_SLAB -> 0.5;
            default -> 1.0; // AIR and BOTTOM_SLAB have open upper half; bottom slab floor is enforced by supportTopY
        };
    }

    @Override
    public boolean isSolidBlock(int x, int y, int z) {
        return switch (getBlock(x, y, z)) {
            case DIRT, STONE, IRON_ORE, OBSIDIAN, BEDROCK, BOTTOM_SLAB, TOP_SLAB, PROTECTED_STONE -> true;
            default -> false;
        };
    }

    @Override
    public ToolTier requiredToolTierToMine(int x, int y, int z) {
        return switch (getBlock(x, y, z)) {
            case DIRT -> ToolTier.NONE;
            case STONE, BOTTOM_SLAB, TOP_SLAB -> ToolTier.WOOD;
            case IRON_ORE -> ToolTier.STONE;
            case OBSIDIAN -> ToolTier.DIAMOND;
            case BEDROCK, PROTECTED_STONE, UNLOADED, OUT_OF_BOUNDS -> ToolTier.UNBREAKABLE;
            default -> ToolTier.NONE;
        };
    }

    @Override
    public int voxelStateCode(int x, int y, int z) {
        return getBlock(x, y, z);
    }

    public Builder toBuilder() {
        return new Builder(minX, minY, minZ, sizeX, sizeY, sizeZ, blocks.clone(), outsideDefault);
    }

    public static final class Builder {
        private final int minX, minY, minZ, sizeX, sizeY, sizeZ;
        private final byte[] blocks;
        private byte outsideDefault = AIR;

        public Builder(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ) {
            this(minX, minY, minZ, sizeX, sizeY, sizeZ, new byte[sizeX * sizeY * sizeZ], AIR);
        }

        private Builder(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ,
                        byte[] blocks, byte outsideDefault) {
            this.minX = minX; this.minY = minY; this.minZ = minZ;
            this.sizeX = sizeX; this.sizeY = sizeY; this.sizeZ = sizeZ;
            this.blocks = blocks;
            this.outsideDefault = outsideDefault;
        }

        public Builder outsideDefault(byte kind) {
            this.outsideDefault = kind;
            return this;
        }

        public Builder fillAll(byte kind) {
            Arrays.fill(blocks, kind);
            return this;
        }

        public Builder set(int x, int y, int z, byte kind) {
            int ix = x - minX, iy = y - minY, iz = z - minZ;
            if (ix >= 0 && ix < sizeX && iy >= 0 && iy < sizeY && iz >= 0 && iz < sizeZ) {
                blocks[(iy * sizeZ + iz) * sizeX + ix] = kind;
            }
            return this;
        }

        public Builder fill(int x0, int y0, int z0, int x1, int y1, int z1, byte kind) {
            for (int y = Math.min(y0, y1); y <= Math.max(y0, y1); y++) {
                for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++) {
                    for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++) {
                        set(x, y, z, kind);
                    }
                }
            }
            return this;
        }

        public GridReachabilityWorld build() {
            return new GridReachabilityWorld(minX, minY, minZ, sizeX, sizeY, sizeZ,
                    blocks.clone(), outsideDefault);
        }
    }
}
