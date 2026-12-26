package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;

/** Controlled Hard walk. Reproduce the log rolling downhill after a real break. */
public final class CornerPickupGameTest implements FabricClientGameTest {
    private static volatile boolean armed;
    private static volatile boolean dropped;

    public static void placeDrop(Entity entity) {
        if (!armed || !(entity instanceof ItemEntity item) || !item.getItem().is(Items.OAK_LOG)
                || !item.blockPosition().equals(new BlockPos(4, 69, -4))) return;
        armed = false;
        // Launch pose reconstructed from the field trace. Keep the original
        // stack, UUID, pickup delay and server-side acquisition checks.
        item.setPos(4.5894, 69.6267, -3.7495);
        item.setDeltaMovement(.0998, .1225, .0917);
        dropped = true;
    }

    private static final class Approach {
        double x, z;
        int moving, backwards;
        boolean tracking, collected;
        double low = Double.POSITIVE_INFINITY;

        void observe(LocalPlayer player) {
            if (!dropped || collected) return;
            double dx = player.getX() - x, dz = player.getZ() - z;
            x = player.getX();
            z = player.getZ();
            low = Math.min(low, player.getY());
            if (tracking && Math.hypot(dx, dz) >= .08) {
                moving++;
                double yaw = Math.toRadians(player.getYRot());
                if (dz * Math.cos(yaw) - dx * Math.sin(yaw) < 0) backwards++;
            }
            tracking = true;
            collected = player.getInventory().countItem(Items.OAK_LOG) > 0;
        }
    }

    @Override public void runTest(ClientGameTestContext ctx) {
        var approach = new Approach();
        dropped = false;
        armed = true;
        try {
            WalkReturnGameTest.run(ctx, 2353766765693102676L, "0,69,-5", approach::observe);
            System.out.println("CORNER_PICKUP moving=" + approach.moving + " backwards=" + approach.backwards
                    + " low=" + approach.low + " collected=" + approach.collected);
            if (!approach.collected || approach.low > 65 || approach.moving == 0 || approach.backwards != 0)
                throw new AssertionError("Expected a downhill pickup without backwards movement");
        } finally {
            armed = dropped = false;
        }
    }
}
