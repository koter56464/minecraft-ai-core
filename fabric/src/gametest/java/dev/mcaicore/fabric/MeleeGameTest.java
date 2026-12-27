package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlOwner;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.monster.zombie.Husk;
import org.slf4j.LoggerFactory;

public final class MeleeGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -4 99 -4 4 99 4 stone");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("item replace entity @p hotbar.2 with iron_axe");
            ctx.waitTicks(15);
            server.runCommand("fill 1 100 -1 1 102 1 stone");
            server.runCommand("summon husk 2.5 100 0.5 {NoAI:1b,PersistenceRequired:1b}");
            ctx.waitTicks(26);
            assertUntouched(ctx);
            server.runCommand("tp @e[type=husk] 3.96 100 0.5");
            ctx.waitTicks(8);
            server.runCommand("fill 1 100 -1 1 102 1 air");
            ctx.waitTicks(28);
            assertUntouched(ctx);
            server.runCommand("setblock 6 99 0 stone");
            for (int key : new int[]{InputConstants.KEY_F8, InputConstants.KEY_D}) {
                server.runCommand("tp @e[type=husk] 2.5 100 0.5");
                ctx.waitFor(c -> c.player.getInventory().getSelectedSlot() == 2
                        && core.taskSnapshot().owner() == ControlOwner.GUARD, 60);
                if (key == InputConstants.KEY_D) ctx.waitTicks(15);
                ctx.getInput().pressKey(key);
                ctx.waitFor(c -> core.taskSnapshot().owner() == ControlOwner.HUMAN, 3);
                ctx.waitTicks(25);
                assertUntouched(ctx);
                server.runCommand("tp @e[type=husk] 6.5 100 0.5");
                ctx.waitTicks(10);
                ctx.getInput().pressKey(InputConstants.KEY_F9);
                ctx.waitTicks(5);
                ctx.runOnClient(c -> c.player.getInventory().setSelectedSlot(0));
            }
            server.runCommand("tp @e[type=husk] 2.5 100 0.5");
            ctx.waitFor(c -> c.player.getInventory().getSelectedSlot() == 2, 40);
            ctx.waitTicks(12);
            assertUntouched(ctx);
            server.runCommand("kill @e[type=husk]");
            ctx.waitTicks(25);
            if (ctx.computeOnClient(c -> core.guiController().snapshot().recentTrace().stream()
                    .anyMatch(line -> line.contains("melee attempt")))) throw new AssertionError("Unexpected attack");
            // Lose tracking during a fresh cooldown. The next husk must acquire its own aim.
            ctx.runOnClient(c -> c.player.getInventory().setSelectedSlot(0));
            server.runCommand("summon husk 2.5 100 0.5 {NoAI:1b,PersistenceRequired:1b}");
            ctx.waitFor(c -> c.player.getInventory().getSelectedSlot() == 2, 40);
            server.runCommand("tp @e[type=husk] 500 100 0");
            ctx.waitFor(c -> c.level.getEntitiesOfClass(Husk.class, c.player.getBoundingBox().inflate(8)).isEmpty(), 40);
            ctx.waitTicks(24);
            ctx.runOnClient(c -> c.player.getInventory().setSelectedSlot(0));
            server.runCommand("fill 3 100 -1 3 102 1 stone");
            server.runCommand("summon husk 2.5 100 0.5 {NoAI:1b,PersistenceRequired:1b}");
            ctx.waitFor(c -> c.player.getInventory().getSelectedSlot() == 2, 40);
            ctx.waitTicks(19);
            assertUntouched(ctx);
            ctx.waitFor(c -> core.guiController().snapshot().recentTrace().stream()
                    .anyMatch(line -> line.contains("death_confirmed")), 160);
            ctx.waitFor(c -> core.taskSnapshot().owner() == ControlOwner.NONE, 60);
            LoggerFactory.getLogger(getClass()).info("MELEE_DEFENCE_PASS");
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }

    private static void assertUntouched(ClientGameTestContext ctx) {
        ctx.runOnClient(c -> {
            var mobs = c.level.getEntitiesOfClass(Husk.class, c.player.getBoundingBox().inflate(6));
            if (mobs.size() != 1 || mobs.getFirst().getHealth() != 20)
                throw new AssertionError("Unexpected damage or missing husk " + mobs);
        });
    }
}
