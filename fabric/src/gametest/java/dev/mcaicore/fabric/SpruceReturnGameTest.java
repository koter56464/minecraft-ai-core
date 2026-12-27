package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.item.Items;

/** Positive control for the taiga oak-search failure. The oak trial stays separate. */
public final class SpruceReturnGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        WalkReturnGameTest.run(ctx, 900112233445566778L, "152,74,295",
                player -> {}, commands -> {}, Items.SPRUCE_LOG);
    }
}
