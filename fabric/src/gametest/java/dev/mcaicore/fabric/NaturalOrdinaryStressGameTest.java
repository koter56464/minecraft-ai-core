package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

public final class NaturalOrdinaryStressGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        NaturalDiamondPickaxeGameTest.run(context, 5567601237584859178L, true, false);
    }
}
