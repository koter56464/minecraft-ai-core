package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.TaskOutcome;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** A real Guard route through a protected strip, followed by a normal mining lease. */
public final class GuardTraversalGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            var home = new BlockPos(0,100,0);
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -6 99 -5 22 99 5 stone");
            server.runCommand("tp @p 0.5 100 0.5");
            ctx.waitFor(c -> home.equals(c.player.blockPosition()) && c.player.onGround(), 160);
            ctx.waitTicks(24);
            GameplayTestSupport.command(ctx, "mcaicore home set");
            if (ctx.computeOnClient(c -> core.worldKnowledge().summary().protectedZones()) != 0)
                throw new AssertionError("Unexpected pre-existing protection in Guard fixture");
            try {
                ctx.runOnClient(c -> {
                    if (!home.equals(core.recordedMissionHome()) || !core.worldKnowledge().addProtectedZone(
                            new WorldKnowledgeStore.ProtectedZone("minecraft:overworld",home.east(9),3,"walk")))
                        throw new AssertionError("Setup failed");
                });
                server.runCommand("tp @p 18.5 100 0.5");
                ctx.waitFor(c -> home.east(18).equals(c.player.blockPosition()) && c.player.onGround(), 80);
                ctx.waitTicks(24);
                ctx.getInput().pressKey(InputConstants.KEY_F10);
                ctx.waitFor(c -> core.taskSnapshot().owner()==ControlOwner.GUARD
                        && core.taskSnapshot().baritone().issued(), 80);
                ctx.waitFor(c -> {
                    var s = BaritoneAPI.getSettings();
                    if (s.allowBreak.value || !s.allowBreakAnyway.value.isEmpty() || s.allowPlace.value
                            || s.enterPortal.value || c.gameMode.isDestroying()) throw new AssertionError("Unsafe Guard");
                    return core.worldKnowledge().isInsideProtectedZone("minecraft:overworld",c.player.blockPosition());
                }, 160);
                ctx.waitFor(c -> core.taskSnapshot().owner()==ControlOwner.NONE && c.player.blockPosition().distSqr(home)<=9,160);
                if (!server.computeOnServer(s -> BlockPos.betweenClosedStream(6,99,-3,12,101,3)
                        .allMatch(p -> p.getY()==99 ? s.overworld().getBlockState(p).is(Blocks.STONE)
                                : s.overworld().getBlockState(p).isAir()))) throw new AssertionError("Protected strip changed");
                System.out.println("P02_GUARD_TRAVERSAL_PASS");
                ctx.waitTicks(24);
                server.runCommand("item replace entity @p hotbar.0 with diamond_pickaxe");
                server.runCommand("enchant @p silk_touch");
                server.runCommand("item replace entity @p inventory.5 with iron_pickaxe");
                server.runCommand("setblock -4 100 0 coal_ore");
                ctx.waitFor(c -> c.player.getInventory().getItem(0).isEnchanted()
                        && c.player.getInventory().countItem(Items.IRON_PICKAXE)==1,60);
                GameplayTestSupport.command(ctx,"mcaicore goal coal 1 12");
                ctx.waitFor(c -> core.universalGoal().active(),40);
                ctx.waitFor(c -> !core.universalGoal().active(),350);
                ctx.runOnClient(c -> {
                    if (core.taskSnapshot().lastTaskOutcome()!=TaskOutcome.COMPLETED_CONFIRMED
                            || core.taskSnapshot().lastTaskConfirmedDelta()!=1 || c.player.getInventory().countItem(Items.COAL)!=1
                            || !home.equals(c.player.blockPosition())) throw new AssertionError(core.taskSnapshot());
                });
                System.out.println("P02_SILK_SWITCH_PASS");
            } finally {
                ctx.runOnClient(c -> core.worldKnowledge().clearProtectedZones());
            }
        }
    }
}
