package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

public final class SurvivalInterruptionMirrorGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        SurvivalInterruptionStressGameTest.run(context, 46120261224L);
    }
}
