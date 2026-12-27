package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

public final class NaturalSecondSeedStressGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        NaturalDiamondPickaxeGameTest.run(context, 4242424242L, true, false);
    }
}
