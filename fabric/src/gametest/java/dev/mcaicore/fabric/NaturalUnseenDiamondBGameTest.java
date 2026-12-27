package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

/** Independent unseen natural ordinary-Survival seed B for diamond pickaxe end-to-end validation. */
public final class NaturalUnseenDiamondBGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        NaturalDiamondPickaxeGameTest.run(context, 8642097531L, true, false);
    }
}
