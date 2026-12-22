package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

public final class TightCaveCombatGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        DefenseTrial.run(context, DefenseTrial.Scene.TIGHT_CAVE);
    }
}
