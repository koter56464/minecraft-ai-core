package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

/** A surface crossing longer than the 140-tick shore check, with no land bypass. */
public final class WideWaterGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        int[] wet = {0};
        WalkReturnGameTest.run(ctx, 461549679033722408L, "0,145,0,-90", player -> {
            if (player.isInWater()) {
                wet[0]++;
                // A premature shore search previously diverted the player seven blocks sideways.
                if (Math.abs(player.getZ() - .5) > 4) throw new AssertionError("Crossing detour at " + player.position());
            }
            if (player.getAirSupply() < player.getMaxAirSupply()) throw new AssertionError("Lost air");
        }, command -> {
            command.accept("fill -5 141 -8 30 144 8 stone");
            command.accept("fill 3 142 -8 22 144 8 water");
            command.accept("setblock 26 145 0 oak_log");
        });
        if (wet[0] < 280) throw new AssertionError("Missing wide crossing: " + wet[0]);
    }
}
