package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;

public final class DiamondRaceGameTest extends DiamondTrial {
    private MinecraftAiCoreClient core;
    @Override String side() { return "core"; }
    @Override void start(ClientGameTestContext ctx) {
        core = GameplayTestSupport.core();
        ctx.runOnClient(c -> core.guiController().resetDefaults());
        GameplayTestSupport.command(ctx, "mcaicore goal diamond 1 48");
    }
    @Override boolean step(Minecraft c, int tick) {
        if (tick < 40 || core.universalGoal().active()) return false;
        System.out.println("DUEL_GOAL "+core.universalGoal().state());
        return true;
    }
}
