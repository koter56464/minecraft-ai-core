package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlOwner;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.monster.Creeper;
import org.slf4j.LoggerFactory;

public final class CreeperEscapeGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        var core = GameplayTestSupport.core();
        try (var world = context.worldBuilder().adjustSettings(settings ->
                settings.setDifficulty(Difficulty.NORMAL)).create()) {
            var home = GameplayTestSupport.ready(context, world, core);
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamerule minecraft:natural_health_regeneration false");
            server.runCommand("gamemode survival @p");
            server.runCommand("execute at @p run fill ~-18 ~19 ~-18 ~18 ~19 ~18 minecraft:stone");
            server.runCommand("execute at @p run tp @p " + (home.getX() + .5) + " " + (home.getY() + 20)
                    + " " + (home.getZ() + .5));
            context.waitTicks(12);
            int y = home.getY() + 20;
            int x = home.getX(), z = home.getZ();
            for (String scenario : new String[]{"corner", "open", "dead_end", "charged", "multiple", "dangerous_home", "timed_route", "f8", "manual", "mission"}) {
                server.runCommand("kill @e[type=minecraft:creeper]");
                server.runCommand("fill " + (x-16) + " " + (y-1) + " " + (z-16) + " "
                        + (x+16) + " " + (y-1) + " " + (z+16) + " minecraft:obsidian");
                server.runCommand("fill " + (x-16) + " " + y + " " + (z-16) + " "
                        + (x+16) + " " + (y+3) + " " + (z+16) + " minecraft:air");
                server.runCommand("tp @p " + (x+.5) + " " + y + " " + (z+.5));
                server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().setHealth(20));
                context.waitTicks(12);
                if (scenario.equals("dangerous_home")) {
                    context.runOnClient(c -> {
                        if (!core.guiController().setHome().ok()) throw new AssertionError("HOME setup failed");
                    });
                }
                if (scenario.equals("corner")) server.runCommand("execute at @p run fill ~2 ~ ~-1 ~2 ~2 ~1 obsidian");
                if (scenario.equals("dead_end")) {
                    server.runCommand("execute at @p run fill ~-1 ~ ~-1 ~1 ~2 ~1 obsidian hollow");
                    server.runCommand("execute at @p run fill ~ ~ ~ ~ ~1 ~ air");
                }
                context.waitTicks(3);
                var start = context.computeOnClient(c -> c.player.position());
                boolean mission = scenario.equals("mission");
                if (mission) {
                    server.runCommand("execute at @p run setblock ~8 ~ ~ oak_log");
                    GameplayTestSupport.command(context, "mcaicore goal oak_planks 32 24");
                    context.waitFor(c -> core.universalGoal().owns(core.taskSnapshot()), 80);
                }
                var lease = context.computeOnClient(c -> core.taskSnapshot());
                long spawn = server.computeOnServer(s -> s.overworld().getGameTime());
                boolean charged = scenario.equals("charged");
                boolean timed = scenario.equals("timed_route");
                if (timed) {
                    server.runCommand("execute at @p run summon creeper ~5.5 ~ ~ {NoAI:1b}");
                    context.waitTicks(6);
                    spawn = server.computeOnServer(s -> s.overworld().getGameTime());
                    server.runCommand("data merge entity @e[type=creeper,limit=1,sort=nearest] {ignited:1b}");
                } else {
                    server.runCommand("execute at @p run summon creeper ~" + (charged ? 8 : 4)
                            + " ~ ~ {NoAI:1b,ignited:1b,powered:" + (charged ? 1 : 0) + "b}");
                }
                if (scenario.equals("multiple")) server.runCommand("execute at @p run summon creeper ~ ~ ~4 {NoAI:1b,ignited:1b}");
                context.waitFor(c -> core.taskSnapshot().owner() == ControlOwner.GUARD, 30);
                long reaction = context.computeOnClient(c -> c.level.getGameTime()) - spawn;
                if (scenario.equals("corner") && context.computeOnClient(c -> c.level.getEntitiesOfClass(Creeper.class,
                        c.player.getBoundingBox().inflate(6), e -> e.isIgnited() && !c.player.hasLineOfSight(e)).isEmpty()))
                    throw new AssertionError("Missing hidden threat");
                if (scenario.equals("dangerous_home") && context.computeOnClient(c ->
                        core.guiController().snapshot().recentTrace().stream().noneMatch(s -> s.contains("home exposed"))))
                    throw new AssertionError("Dangerous HOME was not rejected");
                if (timed && !context.computeOnClient(c -> core.guiController().snapshot().baritoneIssued()))
                    throw new AssertionError("Observed ignition with a clear corridor did not issue a route");
                if (mission && !context.computeOnClient(c -> core.universalGoal().suspended()))
                    throw new AssertionError("Creeper did not suspend original mission");
                boolean takeover = scenario.equals("f8") || scenario.equals("manual");
                if (takeover) {
                    context.waitTicks(2);
                    context.getInput().pressKey(scenario.equals("f8") ? InputConstants.KEY_F8 : InputConstants.KEY_D);
                    context.runOnClient(c -> {
                        if (core.taskSnapshot().owner() != ControlOwner.HUMAN || c.options.keyUp.isDown()
                                || core.guiController().snapshot().baritoneIssued())
                            throw new AssertionError("Guard input survived takeover in " + scenario);
                    });
                    server.runCommand("kill @e[type=creeper]");
                    context.getInput().pressKey(InputConstants.KEY_F9);
                    context.waitTicks(55);
                    continue;
                }
                context.waitTicks(12);
                double moved = context.computeOnClient(c -> c.player.position().distanceTo(start));
                context.waitTicks(32);
                float hp = server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().getHealth());
                LoggerFactory.getLogger(getClass()).info("GUARD_SCENE {} startTick={} guardLatency={} moved12={} hpLoss={}",
                        scenario, spawn, reaction, moved, 20-hp);
                if (!scenario.equals("dead_end") && moved < .25) throw new AssertionError("No retreat in " + scenario);
                if (scenario.equals("dead_end") && moved > .15) throw new AssertionError("Moved in sealed cell");
                if (mission) {
                    context.waitFor(c -> core.universalGoal().owns(core.taskSnapshot()), 220);
                    var resumed = context.computeOnClient(c -> core.taskSnapshot());
                    if (resumed.controlEpoch() <= lease.controlEpoch() || lease.activeTaskId().equals(resumed.activeTaskId()))
                        throw new AssertionError("Interrupted mission reused its lease");
                    LoggerFactory.getLogger(getClass()).info("GUARD_MISSION recovered epoch {} -> {}",
                            lease.controlEpoch(), resumed.controlEpoch());
                }
                if (hp <= 0) throw new AssertionError("Player died in " + scenario);
            }
        } finally {
            context.restoreDefaultGameOptions();
        }
    }
}
