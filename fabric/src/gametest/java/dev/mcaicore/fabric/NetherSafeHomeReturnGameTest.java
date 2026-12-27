package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

public final class NetherSafeHomeReturnGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        var home = new BlockPos(0, 81, 0);
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            String nether = "execute in minecraft:the_nether run ";
            server.runCommand(nether + "forceload add -10 -12 54 12");
            ctx.waitTicks(45);
            server.runCommand(nether + "fill -9 76 -12 54 88 12 basalt hollow");
            server.runCommand(nether + "fill -8 79 -11 53 80 11 netherrack");
            server.runCommand(nether + "fill 10 80 -2 17 80 2 lava");
            server.runCommand(nether + "fill 24 77 -1 30 80 5 air");
            server.runCommand(nether + "fill 34 81 -5 37 81 0 fire");
            server.runCommand(nether + "fill 23 81 7 28 81 7 fire");
            server.runCommand("gamemode survival @p");
            server.runCommand("clear @p");
            server.runCommand("execute as @p in minecraft:the_nether run tp @s 0.5 81 0.5");
            ctx.waitFor(c -> c.level.dimension() == Level.NETHER && c.player.onGround()
                    && c.player.blockPosition().equals(home) && core.taskSnapshot().inputReady(), 240);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            ctx.waitTicks(35);
            ctx.getInput().pressKey(InputConstants.KEY_F7);
            ctx.waitFor(c -> home.equals(core.recordedMissionHome()), 70);
            server.runCommand(nether + "tp @p 45.5 81 0.5");
            server.runCommand(nether + "summon magma_cube 32 81 8 {Size:1,PersistenceRequired:1b}");
            server.runCommand(nether + "summon magma_cube 18 81 -8 {Size:1,PersistenceRequired:1b}");
            ctx.waitFor(c -> c.player.onGround() && c.player.getBlockX() == 45 && c.level.dimension() == Level.NETHER, 120);
            if (!server.computeOnServer(s -> {
                var level = s.getLevel(Level.NETHER);
                return level.getBlockState(new BlockPos(12,80,0)).is(Blocks.LAVA)
                        && level.getBlockState(new BlockPos(27,80,0)).isAir()
                        && level.getBlockState(new BlockPos(35,81,0)).is(Blocks.FIRE)
                        && !level.getEntitiesOfClass(net.minecraft.world.entity.monster.cubemob.MagmaCube.class,
                        new net.minecraft.world.phys.AABB(10,78,-11,48,88,11)).isEmpty();
            })) throw new AssertionError("Incomplete hazards");
            long start = core.taskSnapshot().activeWorldTick();
            ctx.runOnClient(c -> {
                var result = core.guiController().returnHome();
                if (!result.ok()) throw new AssertionError("Return request " + result);
            });
            ctx.waitFor(c -> home.distSqr(c.player.blockPosition()) <= 9 && c.player.onGround()
                    && !core.guiController().snapshot().returnHomeRequested() && MilestoneSupport.released(core), 600);
            ctx.waitTicks(15);
            long elapsed = core.taskSnapshot().activeWorldTick() - start;
            if (elapsed > 600 || !ctx.computeOnClient(c -> MilestoneSupport.released(core))
                    || !server.computeOnServer(s -> {
                        var p = s.getPlayerList().getPlayers().getFirst();
                        return p.level().dimension() == Level.NETHER && p.onGround() && p.isAlive()
                                && !p.isOnFire() && !p.isInLava() && p.getHealth() == p.getMaxHealth()
                                && p.getInventory().isEmpty() && home.distSqr(p.blockPosition()) <= 9;
                    })) throw new AssertionError("Unsafe Nether return " + core.taskSnapshot());
            System.out.println("NETHER_HOME_SERVER_PASS distance=45 ticks=" + elapsed);
        } finally { ctx.restoreDefaultGameOptions(); }
    }
}
