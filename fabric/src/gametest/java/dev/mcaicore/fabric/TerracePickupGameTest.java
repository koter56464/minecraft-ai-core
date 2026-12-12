package dev.mcaicore.fabric;

import dev.mcaicore.ControlOwner;
import dev.mcaicore.autonomy.UniversalGoalMission;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

public final class TerracePickupGameTest implements FabricClientGameTest {
    private static volatile boolean armed;
    private static volatile UUID displaced;

    // Test source set only. Preserve the vanilla break, loot count and UUID. Change the spawn before tracking.
    public static void displace(Entity entity) {
        if (!armed || !(entity instanceof ItemEntity item) || !item.getItem().is(Items.OAK_LOG)
                || !item.blockPosition().equals(new BlockPos(3, 101, 0))) return;
        armed = false;
        item.setPos(4.5, 100.5, .5);
        item.setDeltaMovement(Vec3.ZERO);
        displaced = item.getUUID();
    }

    @Override public void runTest(ClientGameTestContext ctx) {
        try {
            terrace(ctx);
            food(ctx, "farmland");
            food(ctx, "water");
        } finally {
            armed = false;
            ctx.restoreDefaultGameOptions();
        }
    }

    private void terrace(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -6 99 -5 2 99 5 stone");
            server.runCommand("fill 3 95 -5 12 95 5 stone");
            for (int i = 0; i < 3; i++)
                server.runCommand("fill " + (3+i) + " 96 2 " + (3+i) + " " + (98-i) + " 4 stone");
            server.runCommand("setblock 3 101 0 oak_log");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("item replace entity @p hotbar.0 with diamond_axe");
            server.runCommand("item replace entity @p hotbar.1 with cooked_beef 8");
            var home = new BlockPos(0, 100, 0);
            ctx.waitFor(c -> c.player.onGround() && home.equals(c.player.blockPosition())
                    && c.player.getInventory().countItem(Items.COOKED_BEEF) == 8, 100);
            displaced = null;
            armed = true;
            GameplayTestSupport.command(ctx, "mcaicore goal oak_log 1 16");
            ctx.waitFor(c -> displaced != null && c.level.getEntity(displaced) instanceof ItemEntity, 240);
            long epoch = ctx.computeOnClient(c -> core.taskSnapshot().controlEpoch());
            server.runOnServer(s -> {
                var food = s.getPlayerList().getPlayers().getFirst().getFoodData();
                food.setSaturation(0);
                food.setFoodLevel(8);
            });
            ctx.waitFor(c -> core.universalGoal().suspended() && core.taskSnapshot().owner() == ControlOwner.GUARD, 40);
            ctx.waitFor(c -> c.level.getEntity(displaced) instanceof ItemEntity item && item.onGround()
                    && item.getBlockY() == 96, 40);
            ctx.waitFor(c -> core.universalGoal().owns(core.taskSnapshot()) && core.taskSnapshot().controlEpoch() > epoch
                    && c.player.getFoodData().getFoodLevel() > 12, 160);
            ctx.waitFor(c -> !core.universalGoal().active(), 600);
            var state = ctx.computeOnClient(c -> core.universalGoal().state());
            if (state.phase() != UniversalGoalMission.Phase.SUCCEEDED || !server.computeOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                return p.blockPosition().equals(home) && p.getInventory().countItem(Items.OAK_LOG) == 1
                        && s.overworld().getEntity(displaced) == null;
            })) throw new AssertionError("Displaced loot and Guard recovery " + state);
            LoggerFactory.getLogger(getClass()).info("TERRACE_RECOVERY_PASS offsetXZ=1 fall=4.5 home={}", home);
        } finally {
            armed = false;
        }
    }

    private void food(ClientGameTestContext ctx, String floor) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -5 99 -5 13 99 5 stone");
            server.runCommand("tp @p 0.5 100 0.5");
            boolean wet = floor.equals("water");
            if (wet) {
                // Contain the pool. Flowing water on an open platform is not walkable in Baritone.
                server.runCommand("fill 7 98 -1 9 98 1 stone");
                server.runCommand("fill 7 99 -1 9 99 1 water");
            } else server.runCommand("fill 7 99 -1 9 99 1 farmland[moisture=7]");
            ctx.waitFor(c -> c.player.getBlockY() == 100 && c.player.onGround(), 80);
            UUID id = server.computeOnServer(s -> {
                var item = new ItemEntity(s.overworld(), 8.5, wet ? 99.2 : 99.94, .5,
                        new ItemStack(Items.COOKED_BEEF, 5));
                item.setDeltaMovement(Vec3.ZERO);
                s.overworld().addFreshEntity(item);
                return item.getUUID();
            });
            ctx.waitFor(c -> c.level.getEntity(id) instanceof ItemEntity item && (wet ? item.isInWater()
                    : item.onGround() && item.getBlockY() == 99), 80);
            server.runOnServer(s -> {
                var food = s.getPlayerList().getPlayers().getFirst().getFoodData();
                food.setSaturation(0);
                food.setFoodLevel(8);
            });
            ctx.waitFor(c -> core.foodSurvival().active(), 80);
            ctx.waitFor(c -> c.player.getInventory().countItem(Items.COOKED_BEEF) > 0, 220);
            if (!server.computeOnServer(s -> s.overworld().getEntity(id) == null
                    && s.getPlayerList().getPlayers().getFirst().getInventory().countItem(Items.COOKED_BEEF) > 0))
                throw new AssertionError("Unconfirmed food pickup");
            LoggerFactory.getLogger(getClass()).info("FOOD_SURFACE_PASS surface={}", floor);
        }
    }
}
