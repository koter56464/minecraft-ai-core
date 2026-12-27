package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;

/** Reproduce three recorded resting positions of the same drop on a wooded slope. */
public final class BankPickupGameTest implements FabricClientGameTest {
    private static volatile boolean armed, far, offset;
    private static volatile int count;

    public static void placeDrop(Entity entity) {
        if (!armed || !(entity instanceof ItemEntity item) || !item.getItem().is(Items.OAK_LOG)) return;
        if (++count != 1 || !item.blockPosition().equals(new BlockPos(46, 79, -39))) {
            count = -100;
            return;
        }
        if (far) item.setPos(45.7741, 79, -39.4477);
        else if (offset) item.setPos(46.8672, 79, -39.0491);
        else item.setPos(47.5053, 79, -39.0532);
        item.setDeltaMovement(0, 0, 0);
    }

    @Override public void runTest(ClientGameTestContext ctx) {
        far = Boolean.getBoolean("mcaicore.bank.far");
        offset = Boolean.getBoolean("mcaicore.bank.offset");
        count = 0;
        armed = true;
        try {
            int[] ticks = {0};
            WalkReturnGameTest.run(ctx, 4221162537540313289L, "4,75,9", player -> {
                if (count == 1 && player.getInventory().countItem(Items.OAK_LOG) == 0) ticks[0]++;
            });
            System.out.println("BANK_PICKUP far=" + far + " ticks=" + ticks[0]);
            if (!far && ticks[0] > 120) throw new AssertionError("Long detour to reachable shelf: " + ticks[0]);
            if (count != 1) throw new AssertionError("Missing original drop: " + count);
        } finally {
            armed = false;
        }
    }
}
