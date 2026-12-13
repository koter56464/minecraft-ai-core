package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager.HumanHold;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Live Minecraft 26.3 P0 Acceptance & Regression Suite (Scenarios V1-V8).
 * Emits P0_METRIC lines directly comparable to 8a4e891 and a331ffb baselines and enforces
 * strict acceptance assertions without weakening any gameplay or safety invariant.
 */
public final class P0AcceptanceGameTest implements FabricClientGameTest {
    private static final Logger LOG = LoggerFactory.getLogger(P0AcceptanceGameTest.class);

    @Override
    public void runTest(ClientGameTestContext ctx) {
        List<String> failures = new ArrayList<>();
        try {
            runCheck(failures, "V1A_CAMP_FURNACE", () -> scenarioV1ACampFurnace(ctx));
            runCheck(failures, "V1B_STICKY_LOCK", () -> scenarioV1BStickyLock(ctx));
            runCheck(failures, "V2_PENNED_VS_OPEN", () -> scenarioV2PennedVsOpen(ctx));
            runCheck(failures, "V3A_UPPER_LOGS", () -> scenarioV3AUpperLogs(ctx));
            runCheck(failures, "V3B_POST_BREAK_PAUSES", () -> scenarioV3BPostBreakPauses(ctx));
            runCheck(failures, "V4_SCATTERED_ORES", () -> scenarioV4ScatteredOres(ctx));
            runCheck(failures, "V5A_PLATFORM_2B_SCAFFOLD", () -> scenarioV5APlatform2bScaffold(ctx));
            runCheck(failures, "V5B_PLATFORM_4B_FAIL_FAST", () -> scenarioV5BPlatform4bFailFast(ctx));
            runCheck(failures, "V5C_FOOD_PICKUP_2B_DESCENT", () -> scenarioV5CFoodPickup2b(ctx));
            runCheck(failures, "V6_SMOOTH_CHASE_MELEE", () -> scenarioV6SmoothChase(ctx));
            runCheck(failures, "V7_SUSTAINED_THROUGHPUT", () -> scenarioV7SustainedThroughput(ctx));
            runCheck(failures, "V8_HUMAN_F8_F9", () -> scenarioV8HumanF8F9(ctx));
        } finally {
            ctx.runOnClient(c -> BaritoneAPI.getSettings().freeLook.value = true);
            ctx.restoreDefaultGameOptions();
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("P0AcceptanceGameTest failures (" + failures.size() + "): " + failures);
        }
        LOG.info("P0_ACCEPTANCE_ALL_PASSED count=12");
    }

    private static void runCheck(List<String> failures, String name, Runnable r) {
        try {
            LOG.info("P0_CHECK_START {}", name);
            r.run();
            LOG.info("P0_CHECK_PASS {}", name);
        } catch (Throwable t) {
            LOG.error("P0_CHECK_FAIL {} err={}", name, t.getMessage());
            failures.add(name + ": " + t.getMessage());
        }
    }

    private void scenarioV1ACampFurnace(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("time set day");
            server.runCommand("fill -4 99 -8 28 99 8 grass_block");
            server.runCommand("fill -4 100 -8 28 106 8 air");
            server.runCommand("setblock 4 100 4 furnace");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with diamond_sword");
            server.runCommand("summon cow 5.5 100 0.5 {NoAI:1b,PersistenceRequired:1b}");
            server.runCommand("summon cow 22.5 100 0.5 {NoAI:1b,PersistenceRequired:1b}");
            ctx.waitFor(c -> c.player.onGround() && c.player.getBlockY() == 100
                    && c.level.getEntitiesOfClass(Cow.class, c.player.getBoundingBox().inflate(30)).size() == 2, 100);
            int[] cowIds = ctx.computeOnClient(c -> {
                var cows = c.level.getEntitiesOfClass(Cow.class, c.player.getBoundingBox().inflate(30));
                cows.sort(Comparator.comparingDouble(e -> e.distanceToSqr(c.player)));
                return new int[]{cows.get(0).getId(), cows.get(1).getId()};
            });
            int nearId = cowIds[0], farId = cowIds[1];
            server.runOnServer(s -> {
                var fd = s.getPlayerList().getPlayers().getFirst().getFoodData();
                fd.setSaturation(0);
                fd.setFoodLevel(8);
            });
            int[] firstHit = {-1}, firstHitTick = {-1};
            double[] maxX = {0.5};
            int start = ctx.computeOnClient(c -> c.player.tickCount);
            for (int i = 0; i < 160; i++) {
                ctx.waitTick();
                boolean done = ctx.computeOnClient(c -> {
                    maxX[0] = Math.max(maxX[0], c.player.getX());
                    if (c.level.getEntity(nearId) instanceof Cow nc && nc.getHealth() < nc.getMaxHealth()) {
                        firstHit[0] = nearId; firstHitTick[0] = c.player.tickCount - start; return true;
                    }
                    if (c.level.getEntity(farId) instanceof Cow fc && fc.getHealth() < fc.getMaxHealth()) {
                        firstHit[0] = farId; firstHitTick[0] = c.player.tickCount - start; return true;
                    }
                    return false;
                });
                if (done) break;
            }
            String chosen = firstHit[0] == nearId ? "NEAR_5B" : (firstHit[0] == farId ? "FAR_22B" : "NONE");
            LOG.info("P0_METRIC scenario=D1A_CAMP_FURNACE chosen={} ticksToFirstHit={} maxXReached={}",
                    chosen, firstHitTick[0], String.format("%.2f", maxX[0]));
            if (!"NEAR_5B".equals(chosen)) throw new AssertionError("Expected NEAR_5B, got " + chosen);
        }
    }

    private void scenarioV1BStickyLock(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("time set day");
            server.runCommand("fill -4 99 -8 30 99 8 grass_block");
            server.runCommand("fill -4 100 -8 30 106 8 air");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with diamond_sword");
            server.runCommand("summon cow 25.5 100 0.5 {NoAI:1b,PersistenceRequired:1b}");
            ctx.waitFor(c -> c.player.onGround() && c.player.getBlockY() == 100
                    && c.level.getEntitiesOfClass(Cow.class, c.player.getBoundingBox().inflate(30)).size() == 1, 100);
            int farId = ctx.computeOnClient(c ->
                    c.level.getEntitiesOfClass(Cow.class, c.player.getBoundingBox().inflate(30)).getFirst().getId());
            server.runOnServer(s -> {
                var fd = s.getPlayerList().getPlayers().getFirst().getFoodData();
                fd.setSaturation(0);
                fd.setFoodLevel(8);
            });
            ctx.waitFor(c -> core.foodSurvival().active() && c.player.getX() > 1.2, 80);
            server.runCommand("summon cow 6.5 100 2.5 {NoAI:1b,PersistenceRequired:1b}");
            ctx.waitFor(c -> c.level.getEntitiesOfClass(Cow.class, c.player.getBoundingBox().inflate(32)).size() == 2, 40);
            int nearId = ctx.computeOnClient(c -> c.level.getEntitiesOfClass(Cow.class,
                    c.player.getBoundingBox().inflate(32)).stream()
                    .filter(e -> e.getId() != farId).findFirst().orElseThrow().getId());
            int[] firstHit = {-1};
            double[] minDist = {999.0};
            for (int i = 0; i < 180; i++) {
                ctx.waitTick();
                boolean done = ctx.computeOnClient(c -> {
                    if (c.level.getEntity(nearId) instanceof Cow nc) {
                        minDist[0] = Math.min(minDist[0], c.player.distanceTo(nc));
                        if (nc.getHealth() < nc.getMaxHealth()) { firstHit[0] = nearId; return true; }
                    }
                    if (c.level.getEntity(farId) instanceof Cow fc && fc.getHealth() < fc.getMaxHealth()) {
                        firstHit[0] = farId; return true;
                    }
                    return false;
                });
                if (done) break;
            }
            String outcome = firstHit[0] == nearId ? "SWITCHED_TO_NEAR" : (firstHit[0] == farId ? "STUCK_ON_FAR_25B" : "NONE");
            LOG.info("P0_METRIC scenario=D1B_STICKY_LOCK outcome={} minDistWalkedPastNear={}",
                    outcome, String.format("%.2f", minDist[0]));
            if (!"SWITCHED_TO_NEAR".equals(outcome)) throw new AssertionError("Expected SWITCHED_TO_NEAR, got " + outcome);
        }
    }

    private void scenarioV2PennedVsOpen(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("time set day");
            server.runCommand("fill -4 99 -8 24 99 8 grass_block");
            server.runCommand("fill -4 100 -8 24 106 8 air");
            // 3x3 enclosed oak fence pen around (5, 100, 0)
            server.runCommand("fill 4 100 -1 6 100 1 oak_fence");
            server.runCommand("setblock 5 100 0 air");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with diamond_sword");
            server.runCommand("summon cow 5.5 100 0.5 {NoAI:1b,PersistenceRequired:1b}");
            server.runCommand("summon cow 16.5 100 0.5 {NoAI:1b,PersistenceRequired:1b}");
            ctx.waitFor(c -> c.player.onGround() && c.level.getEntitiesOfClass(Cow.class, c.player.getBoundingBox().inflate(24)).size() == 2, 100);
            int[] ids = ctx.computeOnClient(c -> {
                var cows = c.level.getEntitiesOfClass(Cow.class, c.player.getBoundingBox().inflate(24));
                cows.sort(Comparator.comparingDouble(e -> e.distanceToSqr(c.player)));
                return new int[]{cows.get(0).getId(), cows.get(1).getId()};
            });
            int pennedId = ids[0], openId = ids[1];
            server.runOnServer(s -> {
                var fd = s.getPlayerList().getPlayers().getFirst().getFoodData();
                fd.setSaturation(0); fd.setFoodLevel(8);
            });
            int[] hitId = {-1};
            for (int i = 0; i < 160; i++) {
                ctx.waitTick();
                boolean done = ctx.computeOnClient(c -> {
                    if (c.level.getEntity(pennedId) instanceof Cow pc && pc.getHealth() < pc.getMaxHealth()) {
                        hitId[0] = pennedId; return true;
                    }
                    if (c.level.getEntity(openId) instanceof Cow oc && oc.getHealth() < oc.getMaxHealth()) {
                        hitId[0] = openId; return true;
                    }
                    return false;
                });
                if (done) break;
            }
            String chosen = hitId[0] == openId ? "FAR_OPEN" : (hitId[0] == pennedId ? "PENNED_VIOLATION" : "NONE");
            LOG.info("P0_METRIC scenario=V2_PENNED_VS_OPEN chosen={}", chosen);
            if (!"FAR_OPEN".equals(chosen)) throw new AssertionError("Expected FAR_OPEN (protect penned), got " + chosen);
        }
    }

    private static void assertGatherExit(ClientGameTestContext ctx, TestSingleplayerContext world, String scenario,
                                         String taskId, Item item, int amount, List<BlockPos> broken, BlockPos home) {
        var core = GameplayTestSupport.core();
        ctx.runOnClient(c -> {
            var state = core.universalGoal().state();
            var snap = core.taskSnapshot();
            int owned = c.player.getInventory().countItem(item);
            LOG.info("P01_EXIT {} phase={} reason={} lease={} confirmedDelta={} owned={} home={} player={} active={}",
                    scenario, state.phase(), state.reason(), snap.lastTaskOutcome(), snap.lastTaskConfirmedDelta(),
                    owned, home, c.player.blockPosition(), snap.activeTaskId() != null);
            // The generic task lease uses the oak ledger. A client goal is not a provenance claim.
            if (taskId == null || !taskId.equals(snap.lastTaskId()) || snap.activeTaskId() != null
                    || (snap.lastTaskOutcome() != TaskOutcome.COMPLETED_UNCONFIRMED
                        && snap.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED)
                    || state.phase() != Phase.SUCCEEDED || !"GOAL_REACHED_AT_HOME".equals(state.reason())
                    || state.targetCount() != amount || state.currentCount() != amount || owned != amount
                    || !home.equals(core.recordedMissionHome()) || !home.equals(c.player.blockPosition())
                    || !c.player.onGround() || c.gameMode.isDestroying() || snap.baritone().issued() || snap.baritone().pathing()
                    || !broken.stream().allMatch(pos -> c.level.getBlockState(pos).isAir())) {
                throw new AssertionError(scenario + " exit inconsistent with goal or world: " + state + " " + snap);
            }
        });
        world.getConnection().waitForServerboundPackets();
        world.getServer().waitFor(s -> {
            var p = s.getPlayerList().getPlayers().getFirst();
            return p.getInventory().countItem(item) == amount && home.equals(p.blockPosition()) && p.onGround()
                    && broken.stream().allMatch(pos -> p.level().getBlockState(pos).isAir());
        }, 20);
        LOG.info("P01_SERVER_VERIFIED {} blocks={} owned={} atHome=true", scenario, broken.size(), amount);
    }

    private void scenarioV3AUpperLogs(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("time set day");
            server.runCommand("fill -4 99 -6 20 99 6 stone");
            server.runCommand("fill -4 100 -6 20 108 6 air");
            for (int y = 100; y <= 104; y++) server.runCommand("setblock 5 " + y + " 0 oak_log");
            for (int y = 100; y <= 102; y++) server.runCommand("setblock 16 " + y + " 0 oak_log");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with diamond_axe");
            server.runCommand("item replace entity @p hotbar.1 with cooked_beef 16");
            server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getFoodData().setFoodLevel(20));
            ctx.waitFor(c -> c.player.onGround() && c.player.getMainHandItem().is(Items.DIAMOND_AXE), 100);

            int start = ctx.computeOnClient(c -> c.player.tickCount);
            GameplayTestSupport.command(ctx, "mcaicore goal oak_log 5 24");
            ctx.waitFor(c -> core.universalGoal().active(), 60);
            String task = ctx.computeOnClient(c -> core.taskSnapshot().activeTaskId());
            Map<BlockPos, Boolean> broken = new LinkedHashMap<>();
            for (int y = 100; y <= 104; y++) broken.put(new BlockPos(5, y, 0), false);
            for (int y = 100; y <= 102; y++) broken.put(new BlockPos(16, y, 0), false);
            List<String> order = new ArrayList<>();
            int[] firstBreak = {-1};
            int[] lastBreak = {-1};
            var initial = new Vec3(.5, 100, .5);
            for (int i = 0; i < 400; i++) {
                ctx.waitTick();
                boolean done = ctx.computeOnClient(c -> {
                    if (firstBreak[0] < 0 && c.player.position().distanceTo(initial) > .001)
                        throw new AssertionError("Moved before the reachable first log");
                    for (var e : broken.entrySet()) {
                        if (!e.getValue() && c.level.getBlockState(e.getKey()).isAir()) {
                            e.setValue(true);
                            int dt = c.player.tickCount - start;
                            if (firstBreak[0] < 0) firstBreak[0] = dt;
                            lastBreak[0] = dt;
                            order.add(e.getKey().getX() + "," + e.getKey().getY() + "@" + dt);
                        }
                    }
                    return !core.universalGoal().active();
                });
                if (done) break;
            }
            int near = (int) broken.entrySet().stream().filter(e -> e.getKey().getX() == 5 && e.getValue()).count();
            int far = (int) broken.entrySet().stream().filter(e -> e.getKey().getX() == 16 && e.getValue()).count();
            LOG.info("P0_METRIC scenario=D2_UPPER_LOGS nearBroken={}/5 farBroken={}/3 firstBreakTick={} order={}",
                    near, far, firstBreak[0], order);
            if (near != 5 || far != 0) throw new AssertionError("Expected near=5/5, far=0/3, got near=" + near + " far=" + far);
            if (lastBreak[0] > 89) throw new AssertionError("Slower than the reference five-log run: " + order);
            assertGatherExit(ctx, world, "D2", task, Items.OAK_LOG, 5,
                    broken.keySet().stream().filter(p -> p.getX() == 5).toList(), new BlockPos(0, 100, 0));
            server.waitFor(s -> broken.keySet().stream().filter(p -> p.getX() == 16).allMatch(p ->
                    s.overworld().getBlockState(p).is(net.minecraft.world.level.block.Blocks.OAK_LOG)), 20);
        }
    }

    private void scenarioV3BPostBreakPauses(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("time set day");
            server.runCommand("fill -4 99 -4 6 99 4 stone");
            server.runCommand("fill -4 100 -4 6 105 4 air");
            List<BlockPos> blocks = List.of(
                    new BlockPos(2, 100, -1), new BlockPos(2, 100, 0), new BlockPos(2, 100, 1),
                    new BlockPos(2, 101, -1), new BlockPos(2, 101, 0), new BlockPos(2, 101, 1));
            for (BlockPos p : blocks) server.runCommand("setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " coal_ore");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with diamond_pickaxe");
            server.runCommand("item replace entity @p hotbar.1 with cooked_beef 16");
            server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getFoodData().setFoodLevel(20));
            ctx.waitFor(c -> c.player.onGround() && c.player.getMainHandItem().is(Items.DIAMOND_PICKAXE), 100);

            int start = ctx.computeOnClient(c -> c.player.tickCount);
            GameplayTestSupport.command(ctx, "mcaicore goal coal 6 16");
            ctx.waitFor(c -> core.universalGoal().active(), 60);
            String task = ctx.computeOnClient(c -> core.taskSnapshot().activeTaskId());
            Map<BlockPos, Boolean> broken = new LinkedHashMap<>();
            for (BlockPos p : blocks) broken.put(p, false);
            List<Integer> breakTicks = new ArrayList<>();
            List<Integer> nextStartTicks = new ArrayList<>();
            boolean[] waitingNext = {false};
            int[] idleNoBreak = {0};
            for (int i = 0; i < 400; i++) {
                ctx.waitTick();
                boolean done = ctx.computeOnClient(c -> {
                    int rel = c.player.tickCount - start;
                    int stage = c.gameMode.getDestroyStage();
                    if (stage < 0) idleNoBreak[0]++;
                    if (waitingNext[0] && stage >= 0) {
                        nextStartTicks.add(rel);
                        waitingNext[0] = false;
                    }
                    for (var e : broken.entrySet()) {
                        if (!e.getValue() && c.level.getBlockState(e.getKey()).isAir()) {
                            e.setValue(true);
                            breakTicks.add(rel);
                            waitingNext[0] = true;
                        }
                    }
                    return !core.universalGoal().active() || breakTicks.size() == 6;
                });
                if (done) break;
            }
            // Wait for mission completion & pickup confirmation!
            ctx.waitFor(c -> !core.universalGoal().active(), 240);
            int coalOwned = ctx.computeOnClient(c -> c.player.getInventory().countItem(Items.COAL));
            List<Integer> gaps = new ArrayList<>();
            for (int i = 0; i < Math.min(breakTicks.size() - 1, nextStartTicks.size()); i++) {
                gaps.add(nextStartTicks.get(i) - breakTicks.get(i));
            }
            int elapsed = breakTicks.isEmpty() ? -1 : breakTicks.getLast();
            double bpm = elapsed > 0 ? (breakTicks.size() * 1200.0 / elapsed) : 0;
            LOG.info("P0_METRIC scenario=D3_POST_BREAK_PAUSES broken={}/6 coalOwned={} firstBreakTick={} breakTicks={} nextStartTicks={} idleGapsTicks={} totalElapsedTicks={} idleNoDestroyTicks={} blocksPerMin={}",
                    breakTicks.size(), coalOwned, breakTicks.isEmpty() ? -1 : breakTicks.getFirst(),
                    breakTicks, nextStartTicks, gaps, elapsed, idleNoBreak[0], String.format("%.1f", bpm));
            if (breakTicks.size() != 6 || coalOwned < 6) {
                throw new AssertionError("Expected 6/6 broken & >=6 coal, got broken=" + breakTicks.size() + " coal=" + coalOwned);
            }
            // Median gap must be dramatically below WP-3's 17t (<= 10t including vanilla 5t destroyDelay + cluster batch!)
            List<Integer> sortedGaps = new ArrayList<>(gaps);
            sortedGaps.sort(Integer::compareTo);
            int medianGap = sortedGaps.get(sortedGaps.size() / 2);
            if (medianGap > 10) throw new AssertionError("Post-break median gap too high: " + medianGap + "t gaps=" + gaps);
            var intervals = new ArrayList<Integer>();
            for (int i = 1; i < breakTicks.size(); i++) intervals.add(breakTicks.get(i) - breakTicks.get(i - 1));
            LOG.info("P01_D3 breakIntervals={} firstProgressGaps={}", intervals, gaps);
            if (gaps.size() != blocks.size() - 1 || gaps.stream().anyMatch(gap -> gap < 6 || gap > 7)
                    || intervals.stream().anyMatch(interval -> interval < 17 || interval > 18)) {
                throw new AssertionError("D3 cadence including final block: " + intervals + " progress=" + gaps);
            }
            assertGatherExit(ctx, world, "D3", task, Items.COAL, 6, blocks, new BlockPos(0, 100, 0));
        }
    }

    private void scenarioV4ScatteredOres(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("time set day");
            server.runCommand("fill -4 99 -6 18 99 6 stone");
            server.runCommand("fill -4 100 -6 18 106 6 air");
            // Solid 3-high wall blocking Vein A at (4, 100, 0)
            server.runCommand("fill 3 100 -3 3 102 3 stone");
            server.runCommand("setblock 4 100 0 coal_ore");
            // Open Vein B (2 adjacent blocks) at (-6, 100, 0) & (-6, 101, 0)
            server.runCommand("setblock -6 100 0 coal_ore");
            server.runCommand("setblock -6 101 0 coal_ore");
            // Open Vein C at (-12, 100, 0)
            server.runCommand("fill -14 99 -4 -5 99 4 stone");
            server.runCommand("fill -14 100 -4 -5 106 4 air");
            server.runCommand("setblock -6 100 0 coal_ore");
            server.runCommand("setblock -6 101 0 coal_ore");
            server.runCommand("setblock -12 100 0 coal_ore");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with diamond_pickaxe");
            server.runCommand("item replace entity @p hotbar.1 with cooked_beef 16");
            server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getFoodData().setFoodLevel(20));
            ctx.waitFor(c -> c.player.onGround() && c.player.getMainHandItem().is(Items.DIAMOND_PICKAXE), 100);

            GameplayTestSupport.command(ctx, "mcaicore goal coal 2 20");
            ctx.waitFor(c -> core.universalGoal().active(), 60);
            ctx.waitFor(c -> !core.universalGoal().active(), 360);
            boolean veinBBroken = ctx.computeOnClient(c ->
                    c.level.getBlockState(new BlockPos(-6, 100, 0)).isAir()
                            && c.level.getBlockState(new BlockPos(-6, 101, 0)).isAir());
            boolean veinCBroken = ctx.computeOnClient(c ->
                    c.level.getBlockState(new BlockPos(-12, 100, 0)).isAir());
            LOG.info("P0_METRIC scenario=V4_SCATTERED_ORES veinBBroken={} veinCBroken={}", veinBBroken, veinCBroken);
            if (!veinBBroken || veinCBroken) {
                throw new AssertionError("Expected open Vein B (2/2) mined without jumping to Vein C; B=" + veinBBroken + " C=" + veinCBroken);
            }
        }
    }

    private void scenarioV5APlatform2bScaffold(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("time set day");
            server.runCommand("fill -28 94 -6 10 105 6 air");
            server.runCommand("fill -3 99 -3 3 99 3 stone");
            server.runCommand("fill -26 99 -1 -4 99 1 stone");
            server.runCommand("fill 4 97 -4 10 97 4 stone"); // 2-block drop, NO stairs!
            server.runCommand("setblock 4 99 0 diamond_ore");
            server.runCommand("setblock -24 100 0 diamond_ore");
            server.runCommand("tp @p 1.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with diamond_pickaxe");
            server.runCommand("item replace entity @p hotbar.1 with cooked_beef 16");
            server.runCommand("item replace entity @p hotbar.2 with cobblestone 8"); // disposable scaffold blocks!
            server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getFoodData().setFoodLevel(20));
            ctx.waitFor(c -> c.player.onGround() && c.player.getBlockY() == 100
                    && c.player.getInventory().countItem(Items.COBBLESTONE) == 8, 100);

            GameplayTestSupport.command(ctx, "mcaicore goal diamond 1 32");
            ctx.waitFor(c -> core.universalGoal().active(), 60);
            int[] minY = {999};
            boolean[] ore2Broken = {false};
            for (int i = 0; i < 420; i++) {
                ctx.waitTick();
                boolean done = ctx.computeOnClient(c -> {
                    minY[0] = Math.min(minY[0], c.player.getBlockY());
                    if (c.level.getBlockState(new BlockPos(-24, 100, 0)).isAir()) ore2Broken[0] = true;
                    return !core.universalGoal().active();
                });
                if (done) break;
            }
            int diamonds = ctx.computeOnClient(c -> c.player.getInventory().countItem(Items.DIAMOND));
            int finalY = ctx.computeOnClient(c -> c.player.getBlockY());
            var phase = ctx.computeOnClient(c -> core.universalGoal().state().phase());
            boolean dropLeft = ctx.computeOnClient(c -> !c.level.getEntitiesOfClass(ItemEntity.class,
                    new AABB(2, 96, -5, 11, 100, 5), e -> e.isAlive() && e.getItem().is(Items.DIAMOND)).isEmpty());
            LOG.info("P0_METRIC scenario=D5A_PLATFORM_2B_NO_STAIRS minPlayerY={} finalY={} phase={} diamonds={} dropAbandoned={} walkedToFarOre2={}",
                    minY[0], finalY, phase, diamonds, dropLeft, ore2Broken[0]);
            if (minY[0] > 98 || finalY < 100 || phase != dev.mcaicore.autonomy.UniversalGoalMission.Phase.SUCCEEDED
                    || diamonds < 1 || dropLeft || ore2Broken[0]) {
                throw new AssertionError("Expected safe 2b descent, diamond pickup & climb-back SUCCEEDED: minY="
                        + minY[0] + " finalY=" + finalY + " phase=" + phase + " diamonds=" + diamonds
                        + " dropLeft=" + dropLeft + " ore2=" + ore2Broken[0]);
            }
        }
    }

    private void scenarioV5BPlatform4bFailFast(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("time set day");
            server.runCommand("fill -28 94 -6 10 105 6 air");
            server.runCommand("fill -3 99 -3 3 99 3 stone");
            server.runCommand("fill -26 99 -1 -4 99 1 stone");
            server.runCommand("fill 4 95 -4 10 95 4 stone"); // 4-block drop (fall damage!), no stairs!
            server.runCommand("setblock 4 99 0 diamond_ore");
            server.runCommand("setblock -24 100 0 diamond_ore");
            server.runCommand("tp @p 1.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with diamond_pickaxe");
            server.runCommand("item replace entity @p hotbar.1 with cooked_beef 16");
            server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getFoodData().setFoodLevel(20));
            ctx.waitFor(c -> c.player.onGround() && c.player.getBlockY() == 100, 100);

            int start = ctx.computeOnClient(c -> c.player.tickCount);
            GameplayTestSupport.command(ctx, "mcaicore goal diamond 1 32");
            ctx.waitFor(c -> core.universalGoal().active(), 60);
            String task = ctx.computeOnClient(c -> core.taskSnapshot().activeTaskId());
            int[] ore1Break = {-1}, leftPlatform = {-1}, xReversals = {0}, minY = {100};
            double[] prevDx = {0.0};
            for (int i = 0; i < 360; i++) {
                ctx.waitTick();
                boolean done = ctx.computeOnClient(c -> {
                    int rel = c.player.tickCount - start;
                    minY[0] = Math.min(minY[0], c.player.getBlockY());
                    if (ore1Break[0] < 0 && c.level.getBlockState(new BlockPos(4, 99, 0)).isAir()) ore1Break[0] = rel;
                    if (ore1Break[0] >= 0) {
                        if (leftPlatform[0] < 0 && c.player.getX() < -3.0) leftPlatform[0] = rel - ore1Break[0];
                        if (leftPlatform[0] < 0) {
                            double dx = c.player.getX() - c.player.xo;
                            if (c.player.getBlockY() == 100 && c.player.getX() > -3.0 && Math.abs(dx) > 0.04) {
                                if (prevDx[0] != 0.0 && Math.signum(dx) != Math.signum(prevDx[0])) xReversals[0]++;
                                prevDx[0] = dx;
                            }
                        }
                    }
                    return !core.universalGoal().active();
                });
                if (done) break;
            }
            int diamonds = ctx.computeOnClient(c -> c.player.getInventory().countItem(Items.DIAMOND));
            LOG.info("P0_METRIC scenario=D4B_PLATFORM_4B_FAIL_FAST ticksBeforeLeavingPlatform={} xReversals={} diamonds={}",
                    leftPlatform[0], xReversals[0], diamonds);
            if (xReversals[0] > 0 || diamonds < 1) {
                throw new AssertionError("Expected fail-fast with 0 reversals & recovery via ore2: reversals=" + xReversals[0] + " diamonds=" + diamonds);
            }
            if (ore1Break[0] < 0 || leftPlatform[0] < 0 || minY[0] < 100)
                throw new AssertionError("V5B did not safely leave the platform toward ore 2");
            assertGatherExit(ctx, world, "V5B", task, Items.DIAMOND, 1,
                    List.of(new BlockPos(4, 99, 0), new BlockPos(-24, 100, 0)), new BlockPos(1, 100, 0));
        }
    }

    private void scenarioV5CFoodPickup2b(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -5 95 -5 12 105 5 air");
            server.runCommand("fill -4 99 -4 2 99 4 stone"); // upper Y=100
            server.runCommand("fill 3 97 -4 8 97 4 stone"); // lower Y=98 (2-block drop!)
            server.runCommand("setblock 3 98 2 stone"); // 1-block return stair
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("clear @p");
            ctx.waitFor(c -> c.player.onGround() && c.player.getBlockY() == 100, 100);
            UUID dropId = server.computeOnServer(s -> {
                var item = new ItemEntity(s.overworld(), 5.5, 98.2, 0.5, new ItemStack(Items.COOKED_BEEF, 6));
                item.setDeltaMovement(Vec3.ZERO);
                s.overworld().addFreshEntity(item);
                return item.getUUID();
            });
            ctx.waitFor(c -> c.level.getEntity(dropId) instanceof ItemEntity, 60);
            server.runOnServer(s -> {
                var fd = s.getPlayerList().getPlayers().getFirst().getFoodData();
                fd.setSaturation(0); fd.setFoodLevel(8);
            });
            ctx.waitFor(c -> c.player.getInventory().countItem(Items.COOKED_BEEF) > 0, 200);
            int beef = ctx.computeOnClient(c -> c.player.getInventory().countItem(Items.COOKED_BEEF));
            LOG.info("P0_METRIC scenario=V5C_FOOD_PICKUP_2B_DESCENT beef={}", beef);
            if (beef <= 0) throw new AssertionError("Failed to descend 2 blocks for FOOD_PICKUP (WP-3 S4 regression)");
        }
    }

    private void scenarioV6SmoothChase(ClientGameTestContext ctx) {
        runV6Case(ctx, "D6A_SWITCH_WEAPON_FREELOOK_TRUE", true);
        runV6Case(ctx, "D6C_SWITCH_WEAPON_FREELOOK_FALSE", false);
    }

    private void runV6Case(ClientGameTestContext ctx, String label, boolean freeLook) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> {
                core.guiController().resetDefaults();
                BaritoneAPI.getSettings().freeLook.value = freeLook;
            });
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("time set day");
            server.runCommand("fill -4 99 -8 22 99 8 stone");
            server.runCommand("fill -4 100 -8 22 106 8 air");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with cobblestone 16");
            server.runCommand("item replace entity @p hotbar.2 with diamond_sword");
            server.runCommand("summon cow 12.5 100 2.5 {NoAI:1b,PersistenceRequired:1b}");
            ctx.waitFor(c -> c.player.onGround() && c.level.getEntitiesOfClass(Cow.class, c.player.getBoundingBox().inflate(20)).size() == 1, 100);
            int cowId = ctx.computeOnClient(c -> c.level.getEntitiesOfClass(Cow.class, c.player.getBoundingBox().inflate(20)).getFirst().getId());
            server.runOnServer(s -> {
                var fd = s.getPlayerList().getPlayers().getFirst().getFoodData();
                fd.setSaturation(0); fd.setFoodLevel(8);
            });
            int[] firstNear = {-1}, firstHit = {-1}, stopped = {0};
            double[] minSpeed = {999.0};
            int start = ctx.computeOnClient(c -> c.player.tickCount);
            for (int i = 0; i < 180; i++) {
                ctx.waitTick();
                boolean done = ctx.computeOnClient(c -> {
                    if (!(c.level.getEntity(cowId) instanceof Cow cow)) return true;
                    int rel = c.player.tickCount - start;
                    double dist = c.player.distanceTo(cow);
                    double speed = Math.hypot(c.player.getX() - c.player.xo, c.player.getZ() - c.player.zo);
                    if (dist < 4.0) {
                        if (firstNear[0] < 0) firstNear[0] = rel;
                        minSpeed[0] = Math.min(minSpeed[0], speed);
                        if (speed < 0.02) stopped[0]++;
                    }
                    if (cow.getHealth() < cow.getMaxHealth()) {
                        firstHit[0] = rel;
                        return true;
                    }
                    return false;
                });
                if (done) break;
            }
            int win = (firstNear[0] >= 0 && firstHit[0] >= 0) ? (firstHit[0] - firstNear[0]) : -1;
            LOG.info("P0_METRIC scenario={} freeLook={} ticksFrom4mToHit={} stoppedTicksBelow0.02={} minSpeedWithin4m={}",
                    label, freeLook, win, stopped[0], String.format("%.4f", minSpeed[0]));
            if (firstHit[0] < 0 || stopped[0] > 0 || minSpeed[0] < 0.12) {
                throw new AssertionError(label + " failed: win=" + win + " stopped=" + stopped[0] + " minSpeed=" + minSpeed[0]);
            }
        }
    }

    private void scenarioV7SustainedThroughput(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -4 99 -4 10 99 4 stone");
            server.runCommand("fill -4 100 -4 10 105 4 air");
            // 18 coal_ore in a 2-high, 3-wide, 3-deep vein right ahead
            server.runCommand("fill 2 100 -1 4 101 1 coal_ore");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with diamond_pickaxe");
            server.runCommand("item replace entity @p hotbar.1 with cooked_beef 16");
            server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getFoodData().setFoodLevel(20));
            ctx.waitFor(c -> c.player.onGround() && c.player.getMainHandItem().is(Items.DIAMOND_PICKAXE), 100);

            int start = ctx.computeOnClient(c -> c.player.tickCount);
            GameplayTestSupport.command(ctx, "mcaicore goal coal 18 16");
            ctx.waitFor(c -> core.universalGoal().active(), 60);
            ctx.waitFor(c -> !core.universalGoal().active(), 800);
            int elapsed = ctx.computeOnClient(c -> c.player.tickCount) - start;
            int coal = ctx.computeOnClient(c -> c.player.getInventory().countItem(Items.COAL));
            double itemsPerMin = elapsed > 0 ? (coal * 1200.0 / elapsed) : 0;
            LOG.info("P0_METRIC scenario=V7_SUSTAINED_18_COAL coal={} elapsedTicks={} itemsPerMin={}",
                    coal, elapsed, String.format("%.1f", itemsPerMin));
            if (coal < 18 || itemsPerMin < 45.0) {
                throw new AssertionError("Sustained throughput below target: coal=" + coal + " itemsPerMin=" + itemsPerMin);
            }
        }
    }

    private void scenarioV8HumanF8F9(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -4 99 -4 6 99 4 stone");
            server.runCommand("fill -4 100 -4 6 105 4 air");
            server.runCommand("fill 2 100 -1 3 101 1 coal_ore");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with diamond_pickaxe");
            server.runCommand("item replace entity @p hotbar.1 with cooked_beef 16");
            server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getFoodData().setFoodLevel(20));
            ctx.waitFor(c -> c.player.onGround() && c.player.getMainHandItem().is(Items.DIAMOND_PICKAXE), 100);

            GameplayTestSupport.command(ctx, "mcaicore goal coal 12 16");
            ctx.waitFor(c -> core.universalGoal().active() && c.gameMode.getDestroyStage() >= 0, 100);
            // Trigger F8 mid-mining!
            ctx.getInput().pressKey(InputConstants.KEY_F8);
            ctx.waitTick();
            var snap = ctx.computeOnClient(c -> core.taskSnapshot());
            if (snap.owner() != ControlOwner.HUMAN || snap.hold() != HumanHold.EMERGENCY_STOP) {
                throw new AssertionError("F8 did not grant HUMAN EMERGENCY_STOP: " + snap);
            }
            int remainingBefore = ctx.computeOnClient(c -> countCoalOres(c));
            ctx.waitTicks(20);
            int remainingAfter = ctx.computeOnClient(c -> countCoalOres(c));
            if (remainingAfter != remainingBefore || ctx.computeOnClient(c -> core.universalGoal().active())) {
                throw new AssertionError("Bot continued mining after F8! before=" + remainingBefore + " after=" + remainingAfter);
            }
            // Press F9 to release emergency stop — old goal MUST NOT revive!
            ctx.getInput().pressKey(InputConstants.KEY_F9);
            ctx.waitTicks(15);
            if (ctx.computeOnClient(c -> core.universalGoal().active() || countCoalOres(c) != remainingAfter)) {
                throw new AssertionError("Old goal revived after F9!");
            }
            LOG.info("P0_METRIC scenario=V8_HUMAN_F8_F9 f8Immediate=true postF8Breaks=0 postF9Revived=false");
        }
    }

    private static int countCoalOres(net.minecraft.client.Minecraft c) {
        int count = 0;
        for (int x = 2; x <= 3; x++)
            for (int y = 100; y <= 101; y++)
                for (int z = -1; z <= 1; z++)
                    if (!c.level.getBlockState(new BlockPos(x, y, z)).isAir()) count++;
        return count;
    }
}
