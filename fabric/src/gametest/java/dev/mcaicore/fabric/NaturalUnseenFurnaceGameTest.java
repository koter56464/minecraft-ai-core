package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.item.Items;

/** Unseen natural ordinary-Survival seed testing wood, pickaxe, cobblestone, crafting table, furnace, and return HOME. */
public final class NaturalUnseenFurnaceGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        NaturalDiamondPickaxeGameTest.runGoal(
                context, 1357924680L, true, "furnace", 1, 48, 8_000, Items.FURNACE);
    }
}
