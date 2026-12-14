package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlOwner;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** Damage, brief close contact, then a loss of proximity during a live mining step. */
public final class GuardMiningRecoveryGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        var home = new BlockPos(0,100,0);
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx,world,core);
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("time set midnight");
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -6 99 -8 36 99 12 stone");
            server.runCommand("fill -6 100 -8 36 104 12 air");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("item replace entity @p hotbar.0 with wooden_pickaxe");
            server.runCommand("setblock 24 100 0 coal_ore");
            ctx.waitFor(c -> home.equals(c.player.blockPosition()) && c.player.onGround()
                    && c.player.getInventory().getItem(0).is(Items.WOODEN_PICKAXE),120);
            ctx.waitTicks(24);
            GameplayTestSupport.command(ctx,"mcaicore goal coal 1 32");
            ctx.waitFor(c -> core.universalGoal().active() && c.gameMode.isDestroying(),300);
            server.runCommand("execute at @p run summon skeleton ~ ~ ~2 {NoAI:1b,Tags:[probe],Silent:1b}");
            server.runCommand("damage @p 4 minecraft:generic");
            ctx.waitFor(c -> core.taskSnapshot().owner()==ControlOwner.GUARD && c.player.getHealth()<20,30);
            ctx.waitTicks(3);
            server.runCommand("execute at @p run tp @e[tag=probe] ~ ~ ~7");
            long epoch=ctx.computeOnClient(c -> core.taskSnapshot().controlEpoch());
            boolean arrived=false;
            for (int i=0;i<180;i++) {
                ctx.waitTicks(1);
                if (ctx.computeOnClient(c -> c.player.blockPosition().distSqr(home)<=9)) {
                    arrived=true;
                    break;
                }
                ctx.runOnClient(c -> {
                    var snap=core.taskSnapshot();
                    if (snap.owner()!=ControlOwner.GUARD || snap.controlEpoch()!=epoch || c.gameMode.isDestroying())
                        throw new AssertionError("Premature handoff at "+c.player.blockPosition()+" owner="+snap.owner());
                });
            }
            if (!arrived || !server.computeOnServer(s -> s.overworld().getBlockState(home.east(24)).is(Blocks.COAL_ORE)))
                throw new AssertionError("Expected retreat before continuing work");
            ctx.getInput().pressKey(InputConstants.KEY_F8);
            ctx.waitTicks(3);
            ctx.runOnClient(c -> {
                if (core.taskSnapshot().owner()!=ControlOwner.HUMAN || core.taskSnapshot().baritone().issued()
                        || c.gameMode.isDestroying()) throw new AssertionError("Stop after retreat");
            });
            ctx.getInput().pressKey(InputConstants.KEY_F9);
            ctx.waitTicks(8);
            System.out.println("GUARD_MINING_RETURN epoch="+epoch);
        } finally { ctx.restoreDefaultGameOptions(); }
    }
}
