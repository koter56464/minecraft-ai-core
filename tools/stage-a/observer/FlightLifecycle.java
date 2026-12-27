package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.level.Level;

/** Disposable integrated worlds only. No production controller can read this fixture. */
public class FlightLifecycle implements FabricClientGameTest {
    public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var first = ctx.worldBuilder().create()) {
            GameplayTestSupport.ready(ctx, first, core);
            var server = first.getServer();
            server.runCommand("gamemode survival @p");
            server.runCommand("kill @p");
            ctx.waitFor(c -> c.player != null && c.player.isDeadOrDying(), 120);
            ctx.waitTicks(5);
            ctx.runOnClient(c -> c.player.respawn());
            ctx.waitFor(c -> c.player != null && c.player.isAlive(), 200);
            ctx.waitTicks(10);
            server.runCommand("gamemode creative @p");
            server.runCommand("execute in minecraft:the_nether run tp @p 0 135 0");
            ctx.waitFor(c -> c.level != null && c.level.dimension().equals(Level.NETHER), 500);
            ctx.waitTicks(12);
        }
        ctx.waitFor(c -> c.level == null, 200);
        try (var second = ctx.worldBuilder().create()) {
            GameplayTestSupport.ready(ctx, second, core);
            ctx.waitTicks(12);
        }
    }
}
