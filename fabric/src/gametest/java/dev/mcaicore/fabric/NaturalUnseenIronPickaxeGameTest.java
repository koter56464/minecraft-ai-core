package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.item.Items;

/** Unseen natural ordinary-Survival seed testing full iron pickaxe chain (gather, smelt, craft, return HOME). */
public final class NaturalUnseenIronPickaxeGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        NaturalDiamondPickaxeGameTest.runGoal(
                context, 9182736451L, true, "iron_pickaxe", 1, 48, 12_000, Items.IRON_PICKAXE);
    }
}
