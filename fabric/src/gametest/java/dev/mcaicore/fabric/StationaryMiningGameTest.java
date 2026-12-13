package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import baritone.api.utils.input.Input;
import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager.HumanHold;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

/** Disposable survival worlds. Separate the breaking interval from pickup and HOME travel. */
public final class StationaryMiningGameTest implements FabricClientGameTest {
    private enum Case { EDGE, SIX, COLUMN, WALL, VEIN, SEAM, CHANGED, HUMAN, F8, SINGLE, MODE_TOOL }

    @Override public void runTest(ClientGameTestContext ctx) {
        List<String> failures = new ArrayList<>();
        try {
            for (Case test : Case.values()) {
                try {
                    run(ctx, test);
                } catch (AssertionError | RuntimeException e) {
                    LoggerFactory.getLogger(getClass()).error("P01_FAIL {}", test, e);
                    failures.add(test + " " + e);
                }
            }
        } finally {
            ctx.restoreDefaultGameOptions();
        }
        check(failures.isEmpty(), failures.toString());
    }

    private static void run(ClientGameTestContext ctx, Case test) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.PEACEFUL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -6 99 -6 29 99 6 stone");
            server.runCommand("fill -6 100 -6 29 108 6 air");
            List<BlockPos> targets = new ArrayList<>();
            switch (test) {
                case EDGE -> targets.add(new BlockPos(5, 101, 0));
                case COLUMN -> {
                    for (int y = 100; y < 106; y++) targets.add(new BlockPos(3, y, 0));
                }
                case WALL -> {
                    targets.add(new BlockPos(3, 101, 0));
                    server.runCommand("fill 2 100 0 2 103 0 bedrock");
                }
                case SEAM -> {
                    for (int x = 2; x <= 16; x++) targets.add(new BlockPos(x, 101, 0));
                }
                case VEIN -> {
                    for (int x : new int[]{2, 12, 22}) targets.add(new BlockPos(x, 101, 0));
                }
                default -> {
                    for (int y = 100; y <= 101; y++) {
                        for (int z = -1; z <= 1; z++) targets.add(new BlockPos(2, y, z));
                    }
                }
            }
            for (var p : targets) server.runCommand("setblock " + xyz(p) + " coal_ore");
            server.runCommand("tp @p 0.6 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with diamond_pickaxe");
            ctx.waitFor(c -> c.player.onGround() && c.player.getBlockY() == 100
                    && c.player.getMainHandItem().is(Items.DIAMOND_PICKAXE)
                    && targets.stream().allMatch(p -> c.level.getBlockState(p).is(Blocks.COAL_ORE)), 120);
            if (test == Case.MODE_TOOL) {
                // Reach alone cannot authorize an adventure-mode break. Then restore survival
                // with two equivalent tools and the second one already in hand.
                server.runCommand("gamemode adventure @p");
                ctx.waitFor(c -> c.gameMode.getPlayerMode() == GameType.ADVENTURE, 40);
                check(ctx.computeOnClient(c -> ((FabricWorldPort) read(core, "world")).miningHit(targets.getFirst())
                        == null), "adventure restriction ignored");
                server.runCommand("gamemode survival @p");
                server.runCommand("item replace entity @p hotbar.1 with diamond_pickaxe");
                ctx.waitFor(c -> c.gameMode.getPlayerMode() == GameType.SURVIVAL
                        && c.player.getInventory().getItem(1).is(Items.DIAMOND_PICKAXE), 40);
                ctx.runOnClient(c -> c.player.getInventory().setSelectedSlot(1));
            }
            if (test == Case.WALL || test == Case.EDGE) {
                check(ctx.computeOnClient(c -> {
                    var p = targets.getFirst();
                    var eye = c.player.getEyePosition();
                    double reach = c.player.blockInteractionRange();
                    if (test == Case.WALL) return eye.distanceTo(Vec3.atCenterOf(p)) < reach
                            && ((FabricWorldPort) read(core, "world")).miningHit(p) == null;
                    var hit = ((FabricWorldPort) read(core, "world")).miningHit(p);
                    return hit != null && eye.distanceTo(Vec3.atCenterOf(p)) > reach
                            && eye.distanceTo(hit.getLocation()) <= reach && eye.distanceTo(hit.getLocation()) > reach - .25;
                }), "fixture geometry");
            }
            var m = ctx.computeOnClient(c -> new Metrics(c, core));
            int amount = test == Case.SINGLE ? 1 : test == Case.CHANGED ? 2 : targets.size();
            GameplayTestSupport.command(ctx, "mcaicore goal coal " + amount + (test == Case.VEIN ? " 32" : " 16"));
            ctx.waitFor(c -> core.universalGoal().active(), 40);
            if (test == Case.HUMAN || test == Case.F8 || test == Case.CHANGED) {
                ctx.waitFor(c -> {
                    m.sample(c, targets, amount, core);
                    return m.prepared() != null && c.gameMode.isDestroying();
                }, 80);
                check(m.routes == 0 && m.move == 0 && m.jump == 0 && m.sneak == 0 && m.distance < .001,
                        "preview moved player");
                if (test != Case.CHANGED) {
                    takeover(ctx, core, test, m, targets);
                    return;
                }
                BlockPos stale = ctx.computeOnClient(c -> m.prepared());
                server.runCommand("setblock " + xyz(stale) + " stone");
                ctx.waitFor(c -> c.level.getBlockState(stale).is(Blocks.STONE), 10);
                m.stale = stale;
            }
            for (int i = 0; i < 540; i++) {
                ctx.waitTick();
                if (ctx.computeOnClient(c -> m.sample(c, targets, amount, core))) break;
            }
            LoggerFactory.getLogger(StationaryMiningGameTest.class).info("P01_METRIC {} {}", test, m);
            check(m.breaks.size() == amount, "breaks " + m.breaks);
            world.getConnection().waitForServerboundPackets();
            server.waitFor(s -> targets.stream().filter(p ->
                    s.getPlayerList().getPlayers().getFirst().level().getBlockState(p).isAir()).count() == amount, 20);
            if (test == Case.SEAM) {
                check(m.positions >= 3 && m.distance > 10 && m.distance < 24, "seam travel");
            } else if (test == Case.WALL || test == Case.VEIN) {
                check(m.approaches >= (test == Case.WALL ? 1 : 2) && m.distance > (test == Case.WALL ? 0.6 : 15),
                        "required movement missing");
                if (test == Case.WALL) check(ctx.computeOnClient(c -> c.level.getBlockState(
                        new BlockPos(2, 101, 0)).is(Blocks.BEDROCK)), "obstacle damaged");
            } else {
                check(m.distance < 0.001 && m.routes == 0 && m.move == 0 && m.jump == 0 && m.sneak == 0
                        && m.switches == 0, "unnecessary actions");
                check(m.breaks.getLast() <= 20 * amount + 15, "slow mining");
                for (int i = 1; i < amount; i++) {
                    int interval = m.breaks.get(i) - m.breaks.get(i - 1);
                    check(interval >= 17 && interval <= 20, "unexpected vanilla cadence " + interval);
                }
            }
            if (test == Case.CHANGED) check(ctx.computeOnClient(c -> c.level.getBlockState(m.stale).is(Blocks.STONE)),
                    "replaced block attacked");
            if (test == Case.SINGLE) {
                ctx.waitFor(c -> !core.universalGoal().active(), 300);
                check(ctx.computeOnClient(c -> core.universalGoal().state().phase() == Phase.SUCCEEDED), "mission failed");
                ctx.waitTicks(60);
                check(ctx.computeOnClient(c -> core.taskSnapshot().activeTaskId() == null && !core.universalGoal().active()
                        && !c.gameMode.isDestroying() && !m.nav.isActive() && m.prepared() == null
                        && targets.stream().filter(p -> c.level.getBlockState(p).isAir()).count() == 1), "auto-start");
            }
        }
    }

    private static void takeover(ClientGameTestContext ctx, MinecraftAiCoreClient core, Case test,
                                 Metrics m, List<BlockPos> targets) {
        boolean stop = test == Case.F8;
        var input = ctx.getInput();
        input.pressKey(stop ? InputConstants.KEY_F8 : InputConstants.KEY_W);
        ctx.waitTick();
        var snap = ctx.computeOnClient(c -> core.taskSnapshot());
        check(snap.owner() == ControlOwner.HUMAN && snap.hold() == (stop ? HumanHold.EMERGENCY_STOP : HumanHold.CANCELLED),
                "takeover " + snap);
        ctx.waitTicks(15);
        input.pressKey(InputConstants.KEY_F9);
        ctx.waitTicks(25);
        check(ctx.computeOnClient(c -> core.taskSnapshot().hold() == HumanHold.NONE
                && !core.universalGoal().active() && m.prepared() == null && !m.nav.isActive()
                && !c.gameMode.isDestroying() && targets.stream().allMatch(p -> c.level.getBlockState(p).is(Blocks.COAL_ORE))),
                "stale action after takeover");
        LoggerFactory.getLogger(StationaryMiningGameTest.class).info("P01_METRIC {} prepared=true postBreaks=0", test);
    }

    private static String xyz(BlockPos p) { return p.getX() + " " + p.getY() + " " + p.getZ(); }
    private static void check(boolean ok, String reason) { if (!ok) throw new AssertionError(reason); }

    // Read-only probes keep the same fixture executable on the baseline, without control hooks.
    static Object read(Object object, String name) {
        try {
            var field = object.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(object);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static final class Metrics {
        final Object executor;
        final NativeBaritoneNavigator nav;
        final int start;
        final long initialLeg;
        final List<Integer> breaks = new ArrayList<>();
        Vec3 last, lastMiningPosition;
        int positions;
        BlockPos stale;
        double distance;
        long routes, lastLeg;
        int approaches;
        int move, jump, sneak, slot, switches;

        Metrics(Minecraft c, MinecraftAiCoreClient core) {
            executor = read(core, "universalGoalExec");
            nav = (NativeBaritoneNavigator) read(executor, "nativeNav");
            initialLeg = (long) read(nav, "nextLegId");
            start = c.player.tickCount;
            last = c.player.position();
            slot = c.player.getInventory().getSelectedSlot();
        }
        BlockPos prepared() {
            Object hint = read(executor, "preparedNextBlock");
            if (hint == null || hint instanceof BlockPos) return (BlockPos) hint;
            return (BlockPos) read(hint, "pos");
        }

        boolean sample(Minecraft c, List<BlockPos> targets, int amount, MinecraftAiCoreClient core) {
            var here = c.player.position();
            distance += last.distanceTo(here);
            last = here;
            var input = BaritoneAPI.getProvider().getPrimaryBaritone().getInputOverrideHandler();
            var o = c.options;
            if (input.isInputForcedDown(Input.MOVE_FORWARD) || input.isInputForcedDown(Input.MOVE_BACK)
                    || input.isInputForcedDown(Input.MOVE_LEFT) || input.isInputForcedDown(Input.MOVE_RIGHT)
                    || o.keyUp.isDown() || o.keyDown.isDown() || o.keyLeft.isDown() || o.keyRight.isDown()) move++;
            if (input.isInputForcedDown(Input.JUMP) || o.keyJump.isDown()) jump++;
            if (input.isInputForcedDown(Input.SNEAK) || o.keyShift.isDown()) sneak++;
            if (slot != c.player.getInventory().getSelectedSlot()) switches++;
            slot = c.player.getInventory().getSelectedSlot();
            var leg = nav.activeLeg();
            if (leg != null && leg.legId() != lastLeg) {
                lastLeg = leg.legId();
                if (leg.purpose().equals("GOAL_ORE_APPROACH")) approaches++;
            }
            routes = (long) read(nav, "nextLegId") - initialLeg;
            if (stale != null) check(!stale.equals(read(executor, "targetBlock")), "stale target");
            long count = targets.stream().filter(p -> c.level.getBlockState(p).isAir()).count();
            while (breaks.size() < count) {
                breaks.add(c.player.tickCount - start);
                if (lastMiningPosition == null || lastMiningPosition.distanceTo(here) > 1) {
                    positions++;
                    lastMiningPosition = here;
                }
            }
            return count >= amount || !core.universalGoal().active();
        }

        @Override public String toString() {
            return String.format(Locale.ROOT, "breaks=%s distance=%.4f routes=%d approaches=%d positions=%d move=%d jump=%d sneak=%d slots=%d end=%s",
                    breaks, distance, routes, approaches, positions, move, jump, sneak, switches, last);
        }
    }
}
