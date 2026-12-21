package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

public final class CloseCreeperGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        DefenseTrial.run(context, DefenseTrial.Scene.CREEPER);
    }
}
