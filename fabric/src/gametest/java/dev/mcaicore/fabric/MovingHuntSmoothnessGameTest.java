package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.item.Items;
import org.slf4j.LoggerFactory;

public final class MovingHuntSmoothnessGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -6 99 -6 22 99 6 stone");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("item replace entity @p hotbar.2 with diamond_sword");
            server.runCommand("summon cow 10.5 100 0.5 {NoAI:1b,PersistenceRequired:1b}");
            ctx.waitFor(c -> c.player.onGround() && c.player.getBlockY() == 100
                    && !c.level.getEntitiesOfClass(Cow.class, c.player.getBoundingBox().inflate(15)).isEmpty(), 100);
            var cow = ctx.computeOnClient(c -> c.level.getEntitiesOfClass(Cow.class,
                    c.player.getBoundingBox().inflate(15)).getFirst());
            server.runOnServer(s -> {
                var food = s.getPlayerList().getPlayers().getFirst().getFoodData();
                food.setSaturation(0);
                food.setFoodLevel(8);
            });
            int start = ctx.computeOnClient(c -> c.player.tickCount);
            var process = BaritoneAPI.getProvider().getPrimaryBaritone().getCustomGoalProcess();
            ctx.waitFor(c -> c.player.getX() > 2 && c.player.getMainHandItem().is(Items.DIAMOND_SWORD)
                    && process.getGoal() instanceof FoodSurvivalExecutor.GoalFollowEntity, 60);
            server.runCommand("tp @e[type=cow] 14.5 100 0.5");
            double[] minSpeed = {Double.POSITIVE_INFINITY};
            ctx.waitFor(c -> {
                var p = c.player;
                if (p.distanceTo(cow) < 4.5) {
                    minSpeed[0] = Math.min(minSpeed[0], Math.hypot(p.getX() - p.xo, p.getZ() - p.zo));
                }
                return core.guiController().snapshot().recentTrace().stream().anyMatch(line ->
                        line.contains("melee attempt entity=" + cow.getId() + " "));
            }, 110);
            if (!Double.isFinite(minSpeed[0]) || minSpeed[0] < .001)
                throw new AssertionError("Stopped before first attack, min speed " + minSpeed[0]);
            ctx.waitFor(c -> cow.isDeadOrDying(), 80);
            int elapsed = ctx.computeOnClient(c -> c.player.tickCount) - start;
            if (elapsed >= 160) throw new AssertionError("Slow hunt " + elapsed);
            LoggerFactory.getLogger(getClass()).info("MOVING_HUNT_SMOOTH_PASS ticks={} minSpeed={}", elapsed, minSpeed[0]);
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }
}
