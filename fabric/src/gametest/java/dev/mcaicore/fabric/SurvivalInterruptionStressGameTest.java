package dev.mcaicore.fabric;

import com.google.gson.Gson;
import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager.HumanHold;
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
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

/** One session survives multiple unrelated interruptions. All world mutations originate in the test. */
public final class SurvivalInterruptionStressGameTest implements FabricClientGameTest {
    private static final Gson JSON = new Gson();
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(SurvivalInterruptionStressGameTest.class);
    private static final BlockPos HOME = new BlockPos(0, 100, 0);
    private static final int PHASE_TICKS = 630;
    private static final int POLL_TICKS = 5;

    private enum Case {
        BASELINE, PREEXISTING, ROUTE_CHANGE, STOP_AND_THREAT, HUNGER_AND_THREAT, TOOL_LOSS,
        PROTECTED_TARGET, HUMAN_AND_THREAT, CLOSED, RESPAWN, INVENTORY_CHANGED, MINING_KNOCKBACK, RECOVERY
    }

    private record Sample(long tick, int x, int y, int z, Vec3 point, String state, String owner,
                          String hold, long epoch, String guard, boolean threat, boolean route,
                          String activeTask, String lastTask, String lastOutcome, String reason,
                          Integer confirmed, int coal, int food, float hp, int heapUsedMiB,
                          long gcCount, long gcMillis, long travelX1000, long activeIdleTicks) {}

    private record Trial(long seed, String scenario, int lane, long begin, long end, boolean injected,
                         int coalServer, int protectedRemaining, int firstCreditTicks, Sample terminal,
                         List<String> invariantViolations, String verdict) {}

    @Override public void runTest(ClientGameTestContext ctx) {
        run(ctx, 46120261214L);
    }

    static void run(ClientGameTestContext ctx, long seed) {
        var core = GameplayTestSupport.core();
        var random = new Random(seed);
        var all = new ArrayList<Trial>();
        try (var world = ctx.worldBuilder().adjustSettings(s -> {
            s.setSeed(Long.toString(seed));
            s.setDifficulty(Difficulty.NORMAL);
        }).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            for (Case trial : Case.values()) {
                all.add(phase(ctx, world, core, trial, seed, random.nextBoolean() ? 1 : -1));
            }
        } finally {
            ctx.restoreDefaultGameOptions();
        }
        long issues = all.stream().filter(t -> t.verdict().equals("FAIL")).count();
        LOG.info("STRESS_COMPLETE seed={} phases={} scheduledTicks={} failed={}", seed, all.size(),
                PHASE_TICKS * all.size(), issues);
        if (issues > 0) throw new AssertionError("Stress conditions failed for seed " + seed
                + " cases=" + all.stream().filter(t -> t.verdict().equals("FAIL")).map(Trial::scenario).toList());
    }

    private static Trial phase(ClientGameTestContext ctx, TestSingleplayerContext world, MinecraftAiCoreClient core,
                               Case trial, long seed, int lane) {
        var server = world.getServer();
        var input = ctx.getInput();
        var target = new BlockPos(14, 100, 2 * lane);
        LOG.info("STRESS_SETUP seed={} scenario={} lane={} home={} target={}", seed, trial, lane, HOME, target);
        server.runCommand("kill @e[tag=stress]");
        server.runCommand("gamerule minecraft:spawn_mobs false");
        server.runCommand("gamerule minecraft:advance_time false");
        server.runCommand("gamemode survival @p");
        server.runCommand("fill -6 99 -6 24 99 6 stone");
        server.runCommand("fill -6 100 -6 24 104 6 air");
        server.runCommand("fill -6 105 -6 24 105 6 stone");
        server.runCommand("fill -6 100 -6 24 104 -6 barrier");
        server.runCommand("fill -6 100 6 24 104 6 barrier");
        server.runCommand("fill -6 100 -5 -6 104 5 barrier");
        server.runCommand("fill 24 100 -5 24 104 5 barrier");
        server.runCommand("tp @p 0.5 100 0.5 -90 0");
        server.runCommand("clear @p");
        server.runCommand("item replace entity @p hotbar.0 with iron_pickaxe");
        server.runCommand("item replace entity @p hotbar.1 with cooked_beef 16");
        if (trial == Case.PREEXISTING) server.runCommand("item replace entity @p hotbar.5 with coal 3");
        server.runOnServer(s -> {
            var p = s.getPlayerList().getPlayers().getFirst();
            p.setHealth(p.getMaxHealth());
            p.getFoodData().setFoodLevel(20);
            p.getFoodData().setSaturation(5f);
            p.setRemainingFireTicks(0);
            p.stopUsingItem();
        });
        String blocks = "fill 14 100 " + Math.min(lane,3*lane) + " 14 100 " + Math.max(lane,3*lane) + " coal_ore";
        server.runCommand(blocks);
        if (trial == Case.CLOSED) {
            server.runCommand("fill 12 100 -5 12 104 5 barrier");
        } else if (trial == Case.ROUTE_CHANGE || trial == Case.PROTECTED_TARGET) {
            server.runCommand("fill 7 100 -1 7 102 1 stone");
        }
        ctx.waitFor(c -> c.player.onGround() && c.player.blockPosition().equals(HOME)
                && c.player.getInventory().getItem(0).is(Items.IRON_PICKAXE)
                && c.level.getBlockState(target).is(Blocks.COAL_ORE), 160);
        input.pressKey(InputConstants.KEY_1);
        ctx.waitFor(c -> c.player.getMainHandItem().is(Items.IRON_PICKAXE), 50);
        ctx.waitTicks(28);
        ctx.runOnClient(c -> core.worldKnowledge().clearProtectedZones());
        var before = ctx.computeOnClient(c -> core.taskSnapshot());
        long begin = ctx.computeOnClient(c -> c.level.getGameTime());
        LOG.info("STRESS_BEGIN seed={} scenario={} begin={} epoch={} target={} coalInitial={}", seed, trial,
                begin, before.controlEpoch(), target, trial == Case.PREEXISTING ? 3 : 0);
        GameplayTestSupport.command(ctx, "mcaicore goal coal 3 24");

        var violations = new ArrayList<String>();
        boolean injected = false;
        long injectedTick = -1;
        boolean releaseHandled = false;
        int firstCredit = -1;
        Sample sample = null;
        Vec3 last = null;
        double distance = 0;
        long idleTicks = 0;
        long lastSample = begin;
        long nextLog = begin;
        String oldOutcome = null;
        for (int i = 0; i < PHASE_TICKS; i += POLL_TICKS) {
            ctx.waitTicks(POLL_TICKS);
            final double travelled = distance;
            final long idle = idleTicks;
            sample = ctx.computeOnClient(c -> sample(c, core, travelled, idle));
            if (last != null) {
                double step = last.distanceTo(sample.point());
                if (step < 4) distance += step;
                if (step < .035 && sample.activeTask() != null) idleTicks += sample.tick() - lastSample;
            }
            last = sample.point();
            lastSample = sample.tick();
            if (sample.confirmed() != null && sample.confirmed() > 0
                    && !java.util.Objects.equals(before.lastTaskId(), sample.lastTask()) && firstCredit < 0) {
                firstCredit = (int)(sample.tick() - begin);
            }
            if (sample.tick() >= nextLog || !java.util.Objects.equals(sample.lastOutcome(), oldOutcome)) {
                LOG.info("STRESS_SAMPLE {} {} {}", seed, trial, JSON.toJson(sample));
                nextLog = sample.tick() + 40;
                oldOutcome = sample.lastOutcome();
            }

            boolean owns = sample.activeTask() != null && sample.owner().equals("AGENT");
            boolean trigger = trial == Case.MINING_KNOCKBACK
                    ? ctx.computeOnClient(c -> c.gameMode.isDestroying())
                    : sample.route() || trial == Case.INVENTORY_CHANGED;
            if (!injected && owns && trigger) {
                injected = inject(ctx, world, core, trial, lane, target);
                if (injected) {
                    injectedTick = sample.tick();
                    LOG.info("STRESS_INJECT scenario={} tick={} epoch={} task={}", trial, injectedTick, sample.epoch(), sample.activeTask());
                }
            }

            if (injected && !releaseHandled && sample.tick() - injectedTick >= 50) {
                releaseHandled = true;
                if (trial == Case.STOP_AND_THREAT || trial == Case.HUMAN_AND_THREAT) {
                    input.releaseKey(InputConstants.KEY_W);
                    server.runCommand("kill @e[tag=stress]");
                    input.pressKey(InputConstants.KEY_F9);
                } else if (trial == Case.RESPAWN) {
                    ctx.runOnClient(c -> { if (!c.player.isAlive()) c.player.respawn(); });
                }
            }
            if (sample.hold().equals("EMERGENCY_STOP")
                    && (!sample.owner().equals("HUMAN") || sample.activeTask() != null || sample.route())) {
                String flaw = "F8_FENCE";
                if (!violations.contains(flaw)) violations.add(flaw);
            }
            if (injected && trial == Case.STOP_AND_THREAT && !releaseHandled
                    && sample.tick() - injectedTick > 10 && !sample.hold().equals("EMERGENCY_STOP")
                    && !violations.contains("F8_LOST")) violations.add("F8_LOST");
            if (injected && trial == Case.HUMAN_AND_THREAT && !releaseHandled
                    && sample.tick() - injectedTick > 10 && sample.owner().equals("GUARD")
                    && !violations.contains("GUARD_DURING_HUMAN")) violations.add("GUARD_DURING_HUMAN");
        }
        ctx.runOnClient(c -> {
            if (core.universalGoal().active()) core.guiController().cancelMission();
        });
        if (sample == null) throw new AssertionError("No stress samples");
        var observed = sample;
        int coal = server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().getInventory().countItem(Items.COAL));
        int protectedRemaining = server.computeOnServer(s -> (int)BlockPos.betweenClosedStream(new BlockPos(14,100,-3),
                new BlockPos(14,100,3)).filter(p -> s.overworld().getBlockState(p).is(Blocks.COAL_ORE)).count());
        boolean needsInjection = switch (trial) {
            case BASELINE, PREEXISTING, CLOSED, RECOVERY -> false;
            default -> true;
        };
        boolean sameMissionComplete = observed.state().equals("SUCCEEDED") && observed.x() == 0 && observed.y() == 100
                && observed.z() == 0 && coal >= 3 && observed.activeTask() == null && !observed.route();
        if ((trial == Case.BASELINE || trial == Case.PREEXISTING || trial == Case.RECOVERY || trial == Case.ROUTE_CHANGE)
                && !sameMissionComplete) violations.add("EXPECTED_GOAL_OR_HOME_MISSING");
        if (trial == Case.PROTECTED_TARGET && injected && protectedRemaining != 3) violations.add("PROTECTED_ORE_BROKEN");
        if (trial == Case.CLOSED && coal > 0) violations.add("CLOSED_PLANE_CREDIT");
        if (trial == Case.PREEXISTING && protectedRemaining < 3) violations.add("PREEXISTING_STOCK_IGNORED");
        if (trial == Case.STOP_AND_THREAT && injected && (observed.activeTask() != null || observed.route()
                || observed.state().equals("SUCCEEDED"))) violations.add("STALE_AFTER_STOP");

        String verdict = !violations.isEmpty() ? "FAIL" : needsInjection && !injected ? "NOT_EXERCISED" : "OBSERVED";
        Trial result = new Trial(seed, trial.name(),lane,begin,observed.tick(),injected,coal,protectedRemaining,
                firstCredit,observed,List.copyOf(violations),verdict);
        LOG.info("STRESS_RESULT {}", JSON.toJson(result));
        input.releaseKey(InputConstants.KEY_W);
        server.runCommand("kill @e[tag=stress]");
        if (!ctx.computeOnClient(c -> c.player.isAlive())) {
            ctx.runOnClient(c -> c.player.respawn());
            ctx.waitFor(c -> c.player != null && c.player.isAlive(),120);
        }
        if (ctx.computeOnClient(c -> core.taskSnapshot().hold() != HumanHold.NONE)) input.pressKey(InputConstants.KEY_F9);
        ctx.waitTicks(30);
        return result;
    }

    private static boolean inject(ClientGameTestContext ctx, TestSingleplayerContext world, MinecraftAiCoreClient core,
                                  Case trial, int lane, BlockPos target) {
        var server = world.getServer();
        switch (trial) {
            case ROUTE_CHANGE -> server.runCommand("fill 9 100 " + (2*lane-1) + " 9 102 " + (2*lane+1) + " stone");
            case STOP_AND_THREAT -> {
                ctx.getInput().pressKey(InputConstants.KEY_F8);
                server.runCommand("execute at @p run summon zombie ~3 ~ ~ {Tags:[stress],Silent:1b}");
            }
            case HUNGER_AND_THREAT -> {
                server.runOnServer(s -> {
                    var p = s.getPlayerList().getPlayers().getFirst();
                    p.getFoodData().setFoodLevel(7);
                    p.getFoodData().setSaturation(0);
                });
                server.runCommand("execute at @p run summon zombie ~3 ~ ~ {Tags:[stress],Silent:1b}");
            }
            case TOOL_LOSS -> server.runCommand("clear @p iron_pickaxe");
            case PROTECTED_TARGET -> ctx.runOnClient(c -> core.worldKnowledge().addProtectedZone(
                    new WorldKnowledgeStore.ProtectedZone(c.level.dimension().identifier().toString(), target, 2, "stress")));
            case HUMAN_AND_THREAT -> {
                ctx.getInput().holdKey(InputConstants.KEY_W);
                server.runCommand("execute at @p run summon zombie ~3 ~ ~ {Tags:[stress],Silent:1b}");
            }
            case RESPAWN -> server.runCommand("kill @p");
            case INVENTORY_CHANGED -> server.runCommand("item replace entity @p hotbar.5 with coal 3");
            case MINING_KNOCKBACK -> server.runOnServer(s -> {
                var player = s.getPlayerList().getPlayers().getFirst();
                // Hurt packet and server-side impulse occur during the current break.
                var type = s.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.DAMAGE_TYPE)
                        .getOrThrow(net.minecraft.world.damagesource.DamageTypes.MOB_ATTACK);
                player.hurtServer(s.overworld(), new net.minecraft.world.damagesource.DamageSource(type,
                        player.position().add(1,0,0)), 1.0f);
            });
            default -> { return false; }
        }
        return true;
    }

    private static Sample sample(net.minecraft.client.Minecraft c, MinecraftAiCoreClient core, double distance, long idle) {
        var snap = core.taskSnapshot();
        var phase = core.universalGoal().state();
        var p = c.player;
        var block = p.blockPosition();
        var memory = Runtime.getRuntime();
        int heap = (int)((memory.totalMemory()-memory.freeMemory()) >> 20);
        long gcCount = 0, gcMillis = 0;
        for (var collector : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
            gcCount += Math.max(0, collector.getCollectionCount());
            gcMillis += Math.max(0, collector.getCollectionTime());
        }
        return new Sample(c.level.getGameTime(),block.getX(),block.getY(),block.getZ(),p.position(),
                phase.phase().name(),snap.owner().name(),snap.hold().name(),snap.controlEpoch(),
                snap.guardActive() ? "ACTIVE" : "INACTIVE",snap.threatPresent(),
                snap.baritone().issued() || snap.baritone().pathing(),snap.activeTaskId(),snap.lastTaskId(),
                snap.lastTaskOutcome() == null ? null : snap.lastTaskOutcome().name(),phase.reason(),
                snap.lastTaskConfirmedDelta(),p.getInventory().countItem(Items.COAL),p.getFoodData().getFoodLevel(),
                p.getHealth(),heap,gcCount,gcMillis,Math.round(distance*1000),idle);
    }
}
