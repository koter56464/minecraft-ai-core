package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import baritone.api.utils.input.Input;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;

/** Explicitly selected test fixtures only. No post-spawn aid, mob removal or scripted movement. */
final class DefenseTrial {
    enum Scene { FLAT, REAR, CREEPER, GROUP, REAL_REAR, TIGHT_CAVE, OPEN_CAVE }

    static void run(ClientGameTestContext ctx, Scene scene) {
        var core = GameplayTestSupport.core();
        try (var video = new TrialVideo(scene.name());
             var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx,world,core);
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            if (scene == Scene.TIGHT_CAVE) {
                server.runCommand("fill -8 99 -4 27 104 4 stone");
                server.runCommand("fill -4 100 -2 3 102 2 air");
                server.runCommand("fill 3 100 -1 25 102 1 air");
            } else if (scene == Scene.OPEN_CAVE) {
                server.runCommand("fill -11 99 -11 29 105 11 stone");
                server.runCommand("fill -9 100 -9 27 104 9 air");
                server.runCommand("fill 12 100 -3 12 104 -3 stone");
                server.runCommand("fill 14 100 3 14 104 3 stone");
            } else {
                server.runCommand("fill -36 99 -36 56 99 36 stone");
                server.runCommand("fill -36 100 -36 56 103 36 air");
            }
            server.runCommand("tp @p 0.5 100 0.5 -90 0");
            server.runCommand("item replace entity @p hotbar.0 with stone_pickaxe");
            server.runCommand("item replace entity @p hotbar.1 with iron_axe");
            server.runCommand("setblock 22 100 0 coal_ore");
            if (scene == Scene.CREEPER) {
                server.runCommand("fill 4 100 -2 17 102 -2 obsidian");
                server.runCommand("fill 4 100 2 17 102 2 obsidian");
            }
            var home = new BlockPos(0,100,0);
            ctx.waitFor(c -> home.equals(c.player.blockPosition()) && c.player.onGround()
                    && c.player.getInventory().getItem(1).is(Items.IRON_AXE),120);
            ctx.waitTicks(16);
            GameplayTestSupport.command(ctx, "mcaicore goal coal 1 32");
            ctx.waitFor(c -> {
                video.sample(c, core.taskSnapshot().activeWorldTick());
                return core.universalGoal().owns(core.taskSnapshot()) && c.player.getX() >= 9 && c.player.onGround();
            }, 360);
            var origin = ctx.computeOnClient(c -> c.player.position());
            var direction = ctx.computeOnClient(c -> c.player.getLookAngle());
            var epoch = ctx.computeOnClient(c -> core.taskSnapshot().controlEpoch());
            double side = (scene == Scene.FLAT || scene == Scene.TIGHT_CAVE || scene == Scene.OPEN_CAVE) ? 1 : -1;
            if (direction.x < .65) throw new AssertionError("Invalid approach " + direction);
            if (scene == Scene.CREEPER) {
                server.runCommand("execute at @p run summon creeper ~-3 ~ ~ {ignited:1b}");
            } else if (scene == Scene.REAL_REAR) {
                server.runCommand("item replace entity @p hotbar.1 with air");
                server.runCommand("execute at @p run summon husk ~-1.05 ~ ~ {PersistenceRequired:1b,Tags:[defense_trial]}");
            } else if (scene == Scene.OPEN_CAVE) {
                server.runCommand("execute at @p run summon husk ~3.0 ~ ~-2 {PersistenceRequired:1b,Tags:[defense_trial]}");
                server.runCommand("execute at @p run summon husk ~3.0 ~ ~2 {PersistenceRequired:1b,Tags:[defense_trial]}");
            } else {
                for (int z : scene == Scene.GROUP ? new int[]{0,2,-2} : new int[]{0}) {
                    server.runCommand("execute at @p run summon husk ~" + side * 2.8 + " ~ ~" + z
                            + " {PersistenceRequired:1b,Tags:[defense_trial]}");
                }
            }
            int expected = scene == Scene.GROUP ? 3 : scene == Scene.OPEN_CAVE ? 2 : 1;
            var enemies = server.computeOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                var list = s.overworld().getEntitiesOfClass(
                        net.minecraft.world.entity.monster.Monster.class,
                        p.getBoundingBox().inflate(6)).stream()
                        .filter(e -> e.isAlive() && (scene == Scene.CREEPER
                                ? e instanceof net.minecraft.world.entity.monster.Creeper
                                : e instanceof net.minecraft.world.entity.monster.zombie.Husk)).toList();
                if (scene == Scene.REAL_REAR) {
                    for (var e : list) e.setTarget(p);
                }
                return list;
            });
            int actual = enemies.size();
            if (actual != expected) throw new AssertionError("Invalid spawn " + actual);
            boolean[] guard = {false}, moved = {false}, resumed = {false};
            double[] furthest = {0};
            float[] low = {20};
            ctx.waitFor(c -> {
                var snap = core.taskSnapshot();
                video.sample(c, snap.activeWorldTick());
                if (!c.player.isAlive()) throw new AssertionError("Killed " + scene);
                low[0] = Math.min(low[0], c.player.getHealth());
                if (snap.owner() == ControlOwner.GUARD) {
                    guard[0] = true;
                    double distance = origin.distanceTo(c.player.position());
                    furthest[0] = Math.max(furthest[0], distance);
                    var baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
                    if (distance >= 7 && (snap.baritone().pathing()
                            || baritone.getInputOverrideHandler().isInputForcedDown(Input.MOVE_FORWARD))) moved[0] = true;
                } else if (guard[0] && snap.controlEpoch() > epoch && core.universalGoal().owns(snap)) resumed[0] = true;
                return !core.universalGoal().active();
            }, 2400);
            ctx.waitTicks(8);
            var state = ctx.computeOnClient(c -> core.universalGoal().state());
            var snap = ctx.computeOnClient(c -> core.taskSnapshot());
            boolean physical = server.computeOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                return p.isAlive() && p.onGround() && home.equals(p.blockPosition())
                        && p.getInventory().countItem(Items.COAL) == 1;
            });
            boolean clear = ctx.computeOnClient(c -> {
                var handler = BaritoneAPI.getProvider().getPrimaryBaritone().getInputOverrideHandler();
                for (var input : Input.values()) if (handler.isInputForcedDown(input)) return false;
                return true;
            });
            boolean hit = server.computeOnServer(s -> enemies.stream().anyMatch(e -> e.getHealth() < 20));
            System.out.println("DEFENSE_RESULT scene=" + scene + " guard=" + guard[0] + " distance=" + furthest[0]
                    + " hit=" + hit + " flee=" + moved[0] + " resumed=" + resumed[0] + " health=" + low[0] + " clear=" + clear
                    + " server=" + physical + " reason=" + state.reason());
            if (!guard[0] || !resumed[0] || !physical || !clear || snap.baritone().issued() || snap.baritone().pathing()
                    || snap.owner() != ControlOwner.NONE || snap.activeTaskId() != null
                    || snap.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED
                    || !Integer.valueOf(1).equals(snap.lastTaskConfirmedDelta())
                    || state.phase() != UniversalGoalMission.Phase.SUCCEEDED
                    || !"GOAL_REACHED_AT_HOME".equals(state.reason())
                    || ((scene == Scene.FLAT || scene == Scene.REAR || scene == Scene.REAL_REAR) && !hit)
                    || (scene == Scene.REAL_REAR && low[0] >= 20f)
                    || (scene == Scene.GROUP && !moved[0]) || (scene == Scene.CREEPER && furthest[0] < 4))
                throw new AssertionError("Defense trial failed " + scene + " " + state);
        } finally { ctx.restoreDefaultGameOptions(); }
    }
}
