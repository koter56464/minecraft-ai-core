package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

/** Isolated runner only. Ordinary Survival, fixed standard deadline and server assertions. */
public final class NaturalSeedGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        long seed = Long.parseLong(System.getProperty("mcaicore.test.seed"));
        NaturalDiamondPickaxeGameTest.run(context, seed, true, false);
    }
}
