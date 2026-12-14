package dev.mcaicore.research.common;

/** Immutable 3D integer voxel coordinate with compact bit-packing for bounded search maps. */
public record VoxelPos(int x, int y, int z) {
    public VoxelPos offset(int dx, int dy, int dz) {
        return new VoxelPos(x + dx, y + dy, z + dz);
    }

    public long distSqTo(VoxelPos other) {
        long dx = (long) x - other.x;
        long dy = (long) y - other.y;
        long dz = (long) z - other.z;
        return dx * dx + dy * dy + dz * dz;
    }

    public double distTo(VoxelPos other) {
        return Math.sqrt(distSqTo(other));
    }

    public int horizontalDistSq(VoxelPos other) {
        int dx = x - other.x;
        int dz = z - other.z;
        return dx * dx + dz * dz;
    }

    public int manhattanTo(VoxelPos other) {
        return Math.abs(x - other.x) + Math.abs(y - other.y) + Math.abs(z - other.z);
    }

    /** Packs coordinates in [-33554432..33554431] x [-2048..2047] x [-33554432..33554431] into a single long. */
    public long pack() {
        return (((long) x & 0x3FFFFFFL) << 38)
                | (((long) z & 0x3FFFFFFL) << 12)
                | ((long) y & 0xFFFL);
    }

    public static long pack(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38)
                | (((long) z & 0x3FFFFFFL) << 12)
                | ((long) y & 0xFFFL);
    }
}
