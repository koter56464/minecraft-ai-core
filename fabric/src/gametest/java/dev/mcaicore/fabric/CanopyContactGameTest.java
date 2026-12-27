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
    private static volatile boolean correctSource;

    public static void placeDrop(Entity entity) {
        if (!armed || !(entity instanceof ItemEntity item) || !item.getItem().is(Items.OAK_LOG)) return;
        if (++logs != 1) return;
        System.out.println("CANOPY_CONTACT origin=" + item.position());
        if (!item.blockPosition().equals(new net.minecraft.core.BlockPos(12, 84, -21))) {
            correctSource = false;
            return;
        }
        item.setPos(13.1234, 84, -21.3365);
        item.setDeltaMovement(0, 0, 0);
    }

    @Override public void runTest(ClientGameTestContext ctx) {
        logs = 0;
        correctSource = true;
        armed = true;
        try {
            WalkReturnGameTest.run(ctx, 1720523473536388211L, "9,84,-18,-135", player -> {}, command -> {
                // Pin the approach trench and the one open corner before spawning
                // the player. Natural tree variants otherwise select different logs.
                command.accept("fill 7 83 -26 16 89 -16 air");
                command.accept("fill 7 82 -26 16 82 -16 stone");
                command.accept("fill 7 83 -18 16 83 -16 grass_block");
                command.accept("fill 12 83 -26 16 83 -19 grass_block");
                command.accept("fill 12 85 -23 14 85 -21 oak_leaves[persistent=true]");
                command.accept("setblock 14 85 -23 air");
                command.accept("setblock 12 84 -21 oak_log");
                command.accept("kill @e[type=item]");
            });
            System.out.println("CANOPY_CONTACT logs=" + logs);
            if (!correctSource || logs != 1) throw new AssertionError("Expected delivery from the first tree, logs=" + logs);
        } finally {
            armed = false;
        }
    }
}
