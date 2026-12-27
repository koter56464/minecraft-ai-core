package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;

/** Horizontal mission envelope. Chunk availability is a separate condition. */
final class ExecutionBounds {
    static final int RADIUS = 96;
    private ExecutionBounds() {}

    static boolean contains(BlockPos anchor, BlockPos cell) {
        if (anchor == null) return true;
        long x = (long) cell.getX() - anchor.getX();
        long z = (long) cell.getZ() - anchor.getZ();
        return x*x + z*z <= RADIUS*RADIUS;
    }

    // PickupTerrain enumerates contact columns within one cell of the item.
    static boolean possibleContact(BlockPos anchor, BlockPos block) {
        if (contains(anchor, block)) return true;
        return contains(anchor, block.offset(Integer.compare(anchor.getX(), block.getX()), 0,
                Integer.compare(anchor.getZ(), block.getZ())));
    }

    static String reject(String reason, BlockPos anchor, BlockPos position) {
        dev.mcaicore.Flight.event("RouteRejected", "bounds", "reason", reason,
                "anchor", anchor == null ? position : anchor, "cell", position);
        return reason;
    }
}
