package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

public final class RealRearHitGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        DefenseTrial.run(context, DefenseTrial.Scene.REAL_REAR);
    }
}
