package dev.mcaicore.research.baritone;

import java.util.Arrays;

/**
 * Immutable 3D voxel grid implementing {@link BaritoneWorldView} for Phase 3 M2 adversarial tests
 * and JMH benchmarks. Supports all Phase 2 block types plus interactive doors, trapdoors, ladders/vines.
 */
public final class GridBaritoneWorld implements BaritoneWorldView {

    public static final byte AIR = 0;
    public static final byte DIRT = 1;
    public static final byte STONE = 2;
    public static final byte IRON_ORE = 3;
    public static final byte OBSIDIAN = 4;
    public static final byte BEDROCK = 5;
    public static final byte BOTTOM_SLAB = 6;
    public static final byte TOP_SLAB = 7;
    public static final byte LAVA_HAZARD = 8;
    public static final byte WATER_LIQUID = 9;
    public static final byte UNLOADED = 10;
    public static final byte PROTECTED_STONE = 11;
    public static final byte PROTECTED_AIR = 12;
    public static final byte OUT_OF_BOUNDS = 13;
    public static final byte DOOR_INTERACTIVE = 14;
    public static final byte LADDER_OR_VINE = 15;
    public static final byte TRAPDOOR_INTERACTIVE = 16;

    private final int minX, minY, minZ, sizeX, sizeY, sizeZ;
    private final byte[] blocks;
    private final byte outsideDefault;

    private GridBaritoneWorld(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ,
                              byte[] blocks, byte outsideDefault) {
        this.minX = minX; this.minY = minY; this.minZ = minZ;
        this.sizeX = sizeX; this.sizeY = sizeY; this.sizeZ = sizeZ;
        this.blocks = blocks;
        this.outsideDefault = outsideDefault;
    }

    private byte getBlock(int x, int y, int z) {
        int ix = x - minX, iy = y - minY, iz = z - minZ;
        if (ix < 0 || ix >= sizeX || iy < 0 || iy >= sizeY || iz < 0 || iz >= sizeZ) return outsideDefault;
        return blocks[(iy * sizeZ + iz) * sizeX + ix];
    }

    @Override public boolean isLoaded(int x, int y, int z) { return getBlock(x, y, z) != UNLOADED; }
    @Override public boolean isWithinTravelBounds(int x, int y, int z) { return getBlock(x, y, z) != OUT_OF_BOUNDS; }
    @Override public boolean isProtected(int x, int y, int z) {
        byte b = getBlock(x, y, z);
        return b == PROTECTED_STONE || b == PROTECTED_AIR;
    }
    @Override public boolean isHazardFreeSpace(int x, int y, int z) {
        byte b = getBlock(x, y, z);
        return b != LAVA_HAZARD && b != UNLOADED;
    }
    @Override public boolean isLiquid(int x, int y, int z) { return getBlock(x, y, z) == WATER_LIQUID; }
    @Override public boolean isUnmodeledInteractiveBlock(int x, int y, int z) {
        byte b = getBlock(x, y, z);
        return b == DOOR_INTERACTIVE || b == LADDER_OR_VINE || b == TRAPDOOR_INTERACTIVE;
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
            case DIRT, STONE, IRON_ORE, OBSIDIAN, BEDROCK, PROTECTED_STONE,
                 DOOR_INTERACTIVE, TRAPDOOR_INTERACTIVE -> 0.0;
            case TOP_SLAB -> 0.5;
            default -> 1.0;
        };
    }

    @Override
    public boolean isSolidBlock(int x, int y, int z) {
        return switch (getBlock(x, y, z)) {
            case DIRT, STONE, IRON_ORE, OBSIDIAN, BEDROCK, BOTTOM_SLAB, TOP_SLAB, PROTECTED_STONE,
                 DOOR_INTERACTIVE, TRAPDOOR_INTERACTIVE -> true;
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

    @Override public int voxelStateCode(int x, int y, int z) { return getBlock(x, y, z); }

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
            this.blocks = blocks; this.outsideDefault = outsideDefault;
        }

        public Builder outsideDefault(byte kind) { this.outsideDefault = kind; return this; }
        public Builder fillAll(byte kind) { Arrays.fill(blocks, kind); return this; }

        public Builder set(int x, int y, int z, byte kind) {
            int ix = x - minX, iy = y - minY, iz = z - minZ;
            if (ix >= 0 && ix < sizeX && iy >= 0 && iy < sizeY && iz >= 0 && iz < sizeZ) {
                blocks[(iy * sizeZ + iz) * sizeX + ix] = kind;
            }
            return this;
        }

        public Builder fill(int x0, int y0, int z0, int x1, int y1, int z1, byte kind) {
            for (int y = Math.min(y0, y1); y <= Math.max(y0, y1); y++)
                for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++)
                    for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++)
                        set(x, y, z, kind);
            return this;
        }

        public GridBaritoneWorld build() {
            return new GridBaritoneWorld(minX, minY, minZ, sizeX, sizeY, sizeZ, blocks.clone(), outsideDefault);
        }
    }
}
