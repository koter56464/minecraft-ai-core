package dev.mcaicore.fabric;

import dev.mcaicore.ControlOwner;
import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public final class MiningDepartureGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        try {
            exercise(ctx, false);
            exercise(ctx, true);
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }

    private static void exercise(ClientGameTestContext ctx, boolean worn) {
        var core = GameplayTestSupport.core();
        var home = new BlockPos(0, 100, 0);
        var ore = home.east(3);
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -10 99 -6 10 99 6 stone");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("setblock 3 100 0 diamond_ore");
            server.runCommand("item replace entity @p hotbar.0 with iron_pickaxe");
            if (worn) {
                server.runCommand("setblock 0 100 3 crafting_table");
                server.runCommand("give @p iron_ingot 3");
                server.runCommand("give @p stick 2");
                server.runOnServer(s -> {
                    var pick = s.getPlayerList().getPlayers().getFirst().getInventory().getItem(0);
                    pick.setDamageValue(pick.getMaxDamage() - 6);
                });
            } else {
                server.runOnServer(s -> {
                    var food = new ItemEntity(s.overworld(), -5.5, 100, .5, new ItemStack(Items.COOKED_BEEF, 2));
                    food.setDeltaMovement(Vec3.ZERO);
                    s.overworld().addFreshEntity(food);
                });
            }
            ctx.waitFor(c -> c.player.onGround() && home.equals(c.player.blockPosition())
                    && c.level.getBlockState(ore).is(Blocks.DIAMOND_ORE)
                    && c.player.getInventory().getItem(0).is(Items.IRON_PICKAXE)
                    && (!worn || c.player.getInventory().getItem(0).getDamageValue() > 0), 120);
            ctx.waitTicks(22);
            GameplayTestSupport.command(ctx, "mcaicore goal diamond 1 48");
            ctx.waitFor(c -> core.universalGoal().active(), 80);
            if (!worn) {
                ctx.waitFor(c -> core.foodSurvival().owns(core.taskSnapshot()) && core.universalGoal().suspended(), 100);
                ctx.runOnClient(c -> {
                    if (c.player.getFoodData().getFoodLevel() < 18 || !c.level.getBlockState(ore).is(Blocks.DIAMOND_ORE)
                            || c.gameMode.isDestroying() || !home.equals(core.recordedMissionHome()))
                        throw new AssertionError("Expected proactive supply before first cut");
                });
            }
            ctx.waitFor(c -> !core.universalGoal().active(), 1000);
            var snap = ctx.computeOnClient(c -> core.taskSnapshot());
            var state = ctx.computeOnClient(c -> core.universalGoal().state());
            if (state.phase() != Phase.SUCCEEDED || snap.owner() != ControlOwner.NONE
                    || snap.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED || snap.lastTaskConfirmedDelta() != 1
                    || !server.computeOnServer(s -> {
                        var p = s.getPlayerList().getPlayers().getFirst();
                        return p.onGround() && p.blockPosition().equals(home) && p.getInventory().countItem(Items.DIAMOND) == 1
                                && p.getInventory().countItem(Items.IRON_PICKAXE) == (worn ? 2 : 1)
                                && (worn || p.getInventory().countItem(Items.COOKED_BEEF) == 2);
                    })) throw new AssertionError("Departure worn=" + worn + " " + state + " " + snap);
            System.out.println("DEPARTURE_PASS worn=" + worn);
        }
    }
}
