package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;

/** Reproduce the final resting position of the first real log under the canopy. */
public final class CanopyContactGameTest implements FabricClientGameTest {
    private static volatile boolean armed;
    private static volatile int logs;

    public static void placeDrop(Entity entity) {
        if (!armed || !(entity instanceof ItemEntity item) || !item.getItem().is(Items.OAK_LOG)) return;
        if (++logs != 1) return;
        System.out.println("CANOPY_CONTACT origin=" + item.position());
        if (item.position().distanceToSqr(13.1234, 84, -21.3365) > 9) throw new AssertionError("Wrong source tree");
        item.setPos(13.1234, 84, -21.3365);
        item.setDeltaMovement(0, 0, 0);
    }

    @Override public void runTest(ClientGameTestContext ctx) {
        logs = 0;
        armed = true;
        try {
            WalkReturnGameTest.run(ctx, 1720523473536388211L, "9,84,-18,-135", player -> {});
            System.out.println("CANOPY_CONTACT logs=" + logs);
            if (logs != 1) throw new AssertionError("Expected delivery from the first tree, logs=" + logs);
        } finally {
            armed = false;
        }
    }
}
