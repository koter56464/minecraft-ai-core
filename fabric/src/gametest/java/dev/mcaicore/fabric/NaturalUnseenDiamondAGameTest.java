package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

/** Independent unseen natural ordinary-Survival seed A for diamond pickaxe end-to-end validation. */
public final class NaturalUnseenDiamondAGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        NaturalDiamondPickaxeGameTest.run(context, 2468013579L, true, false);
    }
}
