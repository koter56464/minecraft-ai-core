package dev.mcaicore.fabric;

import com.google.gson.Gson;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

/** Fixed-seed, one-run-per-topology supplement to the long compound session. */
public final class ResourceTerrainStressGameTest implements FabricClientGameTest {
    private static final long SEED = 6118970154L;
    private static final BlockPos HOME = new BlockPos(0,100,0);
    private static final Gson JSON = new Gson();
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(ResourceTerrainStressGameTest.class);
    private static final List<String> TOPOLOGIES = List.of("FOREST", "RIDGE", "NARROW", "WATER_EDGE",
            "CLOSED_NEAR_OPEN_FAR", "OLD_DROPS", "SPLIT_HEIGHTS");

    record Result(long seed, String topology, int mirrored, int worldTicks, String state, String reason,
                  int serverCoal, int remainingOre, boolean atHome, boolean passGoal, String firstCut,
                  long firstCutTick, long clientInventoryByTick, int lastConfirmedDelta, String capability) {}

    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        var random = new Random(SEED);
        var results = new ArrayList<Result>();
        try (var world = ctx.worldBuilder().adjustSettings(s -> {
            s.setSeed(Long.toString(SEED));
            s.setDifficulty(Difficulty.NORMAL);
        }).create()) {
            GameplayTestSupport.ready(ctx,world,core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            for (String topology : TOPOLOGIES) {
                results.add(observe(ctx,world,core,topology,random.nextBoolean() ? 1 : -1));
            }
        } finally {
            ctx.restoreDefaultGameOptions();
        }
        LOG.info("TERRAIN_COMPLETE seed={} cases={} reached={}", SEED, results.size(),
                results.stream().filter(Result::passGoal).count());
    }

    private static Result observe(ClientGameTestContext ctx, TestSingleplayerContext world, MinecraftAiCoreClient core,
                                  String topology, int mirror) {
        var server = world.getServer();
        server.runCommand("kill @e[tag=terrain_stress]");
        server.runCommand("gamerule minecraft:spawn_mobs false");
        server.runCommand("fill -6 99 -8 28 99 8 stone");
        server.runCommand("fill -6 100 -8 28 107 8 air");
        server.runCommand("fill -6 108 -8 28 108 8 stone");
        server.runCommand("fill 28 100 -7 28 107 7 barrier");
        server.runCommand("fill -6 100 -7 -6 107 7 barrier");
        server.runCommand("fill -6 100 -8 28 107 -8 barrier");
        server.runCommand("fill -6 100 8 28 107 8 barrier");
        server.runCommand("gamemode survival @p");
        server.runCommand("clear @p");
        server.runCommand("tp @p 0.5 100 0.5 -90 0");
        server.runCommand("item replace entity @p hotbar.0 with iron_pickaxe");
        server.runCommand("item replace entity @p hotbar.1 with cooked_beef 16");

        var ore = new ArrayList<BlockPos>();
        ore.add(new BlockPos(15,100,2*mirror));
        ore.add(new BlockPos(18,100,4*mirror));
        switch (topology) {
            case "FOREST" -> {
                for (int i=0; i<6; i++) {
                    int x = 4+2*i;
                    int z = (i%2 == 0 ? 1 : -2)*mirror;
                    server.runCommand("fill "+x+" 100 "+z+" "+x+" 104 "+z+" oak_log");
                    server.runCommand("fill "+(x-1)+" 103 "+(z-1)+" "+(x+1)+" 105 "+(z+1)+" oak_leaves[persistent=true] replace air");
                }
            }
            case "RIDGE" -> {
                server.runCommand("fill 7 100 -7 20 100 7 stone");
                server.runCommand("fill 9 101 -7 20 101 7 stone");
                ore.set(0,ore.getFirst().above(2));
                ore.set(1,ore.getLast().above(2));
            }
            case "NARROW" -> {
                server.runCommand("fill 7 100 -7 14 103 -1 stone");
                server.runCommand("fill 7 100 1 14 103 7 stone");
                server.runCommand("fill 7 102 0 14 102 0 stone");
            }
            case "WATER_EDGE" -> {
                server.runCommand("fill 6 99 -7 12 99 7 stone");
                server.runCommand("fill 6 100 -6 12 100 5 water");
            }
            case "CLOSED_NEAR_OPEN_FAR" -> {
                server.runCommand("fill 3 100 -1 5 102 1 barrier");
                ore.add(new BlockPos(4,101,0));
            }
            case "OLD_DROPS" -> server.runCommand("summon item 1 100 0.5 {Item:{id:\"minecraft:coal\",count:2},PickupDelay:30s,Tags:[terrain_stress]}");
            case "SPLIT_HEIGHTS" -> {
                server.runCommand("fill 15 100 3 20 100 6 stone");
                ore.set(1,new BlockPos(18,101,4));
            }
            default -> throw new IllegalArgumentException(topology);
        }
        for (var point : ore) server.runCommand("setblock "+point.getX()+" "+point.getY()+" "+point.getZ()+" coal_ore");
        ctx.waitFor(c -> c.player.blockPosition().equals(HOME) && c.player.onGround()
                && c.player.getInventory().getItem(0).is(Items.IRON_PICKAXE)
                && ore.stream().allMatch(p -> c.level.getBlockState(p).is(Blocks.COAL_ORE)),140);
        ctx.getInput().pressKey(com.mojang.blaze3d.platform.InputConstants.KEY_1);
        ctx.waitTicks(28);
        long begin = ctx.computeOnClient(c -> c.level.getGameTime());
        LOG.info("TERRAIN_BEGIN seed={} topology={} lane={} worldTick={} ore={}", SEED,topology,mirror,begin,ore);
        GameplayTestSupport.command(ctx, "mcaicore goal coal 2 24");
        ctx.waitTicks(6);
        long first = -1;
        String cut = null;
        long firstInventory = -1;
        for (int i=0; i<600; i+=2) {
            var cutNow = ctx.computeOnClient(c -> ore.stream().filter(p -> c.level.getBlockState(p).isAir()).findFirst().orElse(null));
            if (cut == null && cutNow != null) {
                cut = cutNow.toShortString();
                first = ctx.computeOnClient(c -> c.level.getGameTime())-begin;
            }
            if (firstInventory < 0 && ctx.computeOnClient(c -> c.player.getInventory().countItem(Items.COAL) > 0)) {
                firstInventory = ctx.computeOnClient(c -> c.level.getGameTime())-begin;
            }
            if (ctx.computeOnClient(c -> !core.universalGoal().active()
                    && (core.universalGoal().state().phase().name().matches("SUCCEEDED|FAILED|CANCELLED")))) break;
            ctx.waitTicks(2);
        }
        var state = ctx.computeOnClient(c -> core.universalGoal().state());
        var snap = ctx.computeOnClient(c -> core.taskSnapshot());
        int count = server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().getInventory().countItem(Items.COAL));
        int left = server.computeOnServer(s -> (int)ore.stream().filter(p -> s.overworld().getBlockState(p).is(Blocks.COAL_ORE)).count());
        boolean atHome = server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().blockPosition().equals(HOME));
        int elapsed = (int)(ctx.computeOnClient(c -> c.level.getGameTime()) - begin);
        boolean pass = state.phase().name().equals("SUCCEEDED") && count == 2 && atHome;
        String label = topology.equals("WATER_EDGE") ? "OPTIONAL_WATER_OR_DRY_ROUTE" : "SUPPORTED_GOAL";
        Result result = new Result(SEED,topology,mirror,elapsed,state.phase().name(),state.reason(),count,left,atHome,
                pass, cut,first,firstInventory,snap.lastTaskConfirmedDelta() == null ? 0 : snap.lastTaskConfirmedDelta(),label);
        LOG.info("TERRAIN_RESULT {}", JSON.toJson(result));
        ctx.runOnClient(c -> { if(core.universalGoal().active()) core.guiController().cancelMission(); });
        ctx.waitTicks(30);
        return result;
    }
}
