package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** Shared allowance for repeated ore and material scans in one active tick. */
final class GatherScanSlice {
    private static final long ALLOWANCE = 300_000L;
    private long epoch = Long.MIN_VALUE;
    private long spent;

    long deadline(long tick, long now) {
        if (epoch != tick) {
            epoch = tick;
            spent = 0;
        }
        return now + Math.max(0, ALLOWANCE - spent);
    }

    long record(long start, long end) {
        spent += end - start;
        return end - start;
    }

    // Same unit cube as the final miningHit check. Never reject a reachable face by centre distance.
    static boolean inRange(Vec3 eye, BlockPos cell, double range) {
        double x = eye.x - Math.clamp(eye.x, cell.getX(), cell.getX() + 1);
        double y = eye.y - Math.clamp(eye.y, cell.getY(), cell.getY() + 1);
        double z = eye.z - Math.clamp(eye.z, cell.getZ(), cell.getZ() + 1);
        return x*x + y*y + z*z <= range*range;
    }
}
