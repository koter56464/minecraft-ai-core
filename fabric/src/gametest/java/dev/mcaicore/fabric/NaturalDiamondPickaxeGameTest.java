package dev.mcaicore.fabric;

import dev.mcaicore.ControlOwner;
import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.LoggerFactory;

/** Natural terrain. Report Fabric's consistent fixture separately from ordinary Survival rules. */
public final class NaturalDiamondPickaxeGameTest implements FabricClientGameTest {
    private static final long SEED = 5567601237584859178L;
    private static final int BUDGET = 18_000;

    @Override public void runTest(ClientGameTestContext context) {
        run(context, SEED, Boolean.getBoolean("mcaicore.test.ordinarySurvival"),
                Boolean.getBoolean("mcaicore.test.observeAfterLimit"));
    }

    static void run(ClientGameTestContext context, long seed, boolean ordinary, boolean observeLate) {
        run(context, seed, ordinary, observeLate, null);
    }

    static void run(ClientGameTestContext context, long seed, boolean ordinary, boolean observeLate,
                    MobTrialGameTest trial) {
        var difficulty = trial != null && Boolean.getBoolean("mcaicore.trial.hard")
                ? Difficulty.HARD : Difficulty.NORMAL;
        var core = GameplayTestSupport.core();
        var log = LoggerFactory.getLogger(NaturalDiamondPickaxeGameTest.class);
        try (var world = context.worldBuilder().setUseConsistentSettings(!ordinary).adjustSettings(settings -> {
            settings.setWorldType(settings.getNormalPresetList().stream()
                    .filter(entry -> entry.preset() != null && entry.preset().is(WorldPresets.NORMAL))
                    .findFirst().orElseThrow());
            settings.setSeed(Long.toString(seed));
            settings.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
            settings.setDifficulty(difficulty);
            settings.setBonusChest(false);
        }).create(); var video = trial == null ? new TrialVideo("natural") : null) {
            GameplayTestSupport.ready(context, world, core);
            world.getConnection().waitForChunksDownload();
            context.waitFor(c -> c.player.onGround(), 240);
            context.waitTicks(12);
            context.runOnClient(c -> core.guiController().resetDefaults());
            if (!world.getServer().computeOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                var options = s.getWorldGenSettings().options();
                var rules = s.getGameRules();
                boolean time = rules.get(GameRules.ADVANCE_TIME);
                boolean weather = rules.get(GameRules.ADVANCE_WEATHER);
                boolean mobs = rules.get(GameRules.SPAWN_MOBS);
                log.info("NATURAL_FIXTURE ordinary={} seed={} start={} mode={} difficulty={} empty={} bonus={} "
                                + "structures={} time={} weather={} mobs={} spawnRadius={}",
                        ordinary, s.overworld().getSeed(), p.blockPosition(), p.gameMode(), s.getWorldData().getDifficulty(),
                        p.getInventory().isEmpty(), options.generateBonusChest(), options.generateStructures(),
                        time, weather, mobs, rules.get(GameRules.RESPAWN_RADIUS));
                return p.getInventory().isEmpty() && p.gameMode() == GameType.SURVIVAL
                        && s.getWorldData().getDifficulty() == difficulty && s.overworld().getSeed() == seed
                        && !options.generateBonusChest() && options.generateStructures() == ordinary
                        && time == ordinary && weather == ordinary && mobs == ordinary;
            })) {
                throw new AssertionError("Unexpected Survival fixture");
            }
            GameplayTestSupport.command(context, "mcaicore goal diamond_pickaxe 1 48");
            context.waitFor(c -> core.universalGoal().active()
                    || core.universalGoal().state().phase() == UniversalGoalMission.Phase.FAILED, 100);
            long start = context.computeOnClient(c -> core.taskSnapshot().activeWorldTick());
            BlockPos[] firstHome = {null};
            long[] sampled = {-200};
            long[] lastEpoch = {-1};
            boolean[] exceeded = {false};
            boolean[] firstLog = {false};
            context.waitFor(c -> {
                var snap = core.taskSnapshot();
                long elapsed = snap.activeWorldTick() - start;
                if (trial != null) trial.tick(c, elapsed, core.recordedMissionHome());
                if (video != null) video.sample(c, elapsed);
                if (!firstLog[0] && c.player != null && c.player.getInventory().contains(
                        stack -> stack.is(net.minecraft.tags.ItemTags.LOGS))) {
                    firstLog[0] = true;
                    log.info("NATURAL_FIRST_LOG spawnTicks={} elapsed={} worldTick={}",
                            c.player.tickCount, elapsed, snap.activeWorldTick());
                }
                var home = core.recordedMissionHome();
                if (firstHome[0] == null) firstHome[0] = home;
                if (firstHome[0] != null && !firstHome[0].equals(home)) throw new AssertionError("HOME changed");
                boolean done = !core.universalGoal().active();
                if (elapsed >= BUDGET && !done && !exceeded[0]) {
                    exceeded[0] = true;
                    log.warn("NATURAL_BUDGET_EXCEEDED elapsed={} state={}", elapsed, core.universalGoal().state());
                }
                if (done || elapsed - sampled[0] >= 200 || lastEpoch[0] != snap.controlEpoch()) {
                    sampled[0] = elapsed;
                    lastEpoch[0] = snap.controlEpoch();
                    log.info("NATURAL_PROGRESS elapsed={} epoch={} pos={} home={} food={} reserve={} foodPhase={} state={}",
                            elapsed, snap.controlEpoch(), c.player.blockPosition(), home, c.player.getFoodData().getFoodLevel(),
                            core.foodSurvival().cleanFoodScore(), core.foodSurvival().phase(), core.universalGoal().state());
                }
                return done;
            }, observeLate ? BUDGET * 2 : BUDGET);
            var state = context.computeOnClient(c -> core.universalGoal().state());
            var home = context.computeOnClient(c -> core.recordedMissionHome());
            var snap = context.computeOnClient(c -> core.taskSnapshot());
            long elapsed = snap.activeWorldTick() - start;
            boolean inventoryAndHome = world.getServer().computeOnServer(s -> {
                var player = s.getPlayerList().getPlayers().getFirst();
                var inventory = player.getInventory();
                int iron = inventory.countItem(Items.IRON_PICKAXE);
                int diamond = inventory.countItem(Items.DIAMOND_PICKAXE);
                int raw = inventory.countItem(Items.RAW_IRON);
                log.info("NATURAL_SERVER elapsed={} pos={} home={} onGround={} alive={} ironPicks={} diamondPicks={} "
                                + "rawIron={} diamonds={} food={} outcome={} delta={}",
                        elapsed, player.blockPosition(), home, player.onGround(), player.isAlive(), iron, diamond, raw,
                        inventory.countItem(Items.DIAMOND), player.getFoodData().getFoodLevel(),
                        snap.lastTaskOutcome(), snap.lastTaskConfirmedDelta());
                return player.isAlive() && player.onGround() && player.blockPosition().equals(home)
                        && iron == 1 && diamond == 1 && raw == 0;
            });
            if (state.phase() != UniversalGoalMission.Phase.SUCCEEDED
                    || !"GOAL_REACHED_AT_HOME".equals(state.reason())
                    || state.currentCount() != 1 || home == null || !home.equals(firstHome[0]) || !inventoryAndHome
                    || snap.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED
                    || !Integer.valueOf(1).equals(snap.lastTaskConfirmedDelta())
                    || snap.activeTaskId() != null || snap.owner() != ControlOwner.NONE
                    || snap.baritone().issued() || snap.baritone().pathing()
                    || exceeded[0] || elapsed > BUDGET) {
                throw new AssertionError("Natural survival diamond goal failed elapsed=" + elapsed + " " + state);
            }
            log.info("NATURAL_DIAMOND_PICKAXE_PASSED ordinary={} elapsed={} {}", ordinary, elapsed, state);
        } finally {
            context.restoreDefaultGameOptions();
        }
    }

    /**
     * Generic natural ordinary-Survival validator for diverse composite missions
     * (e.g. iron_pickaxe, furnace, stone_pickaxe) on unseen seeds with full return-to-HOME proof.
     */
    static void runGoal(
            ClientGameTestContext context,
            long seed,
            boolean ordinary,
            String goalItem,
            int count,
            int radius,
            int budget,
            net.minecraft.world.item.Item expectedItem) {
        var core = GameplayTestSupport.core();
        var log = LoggerFactory.getLogger(NaturalDiamondPickaxeGameTest.class);
        try (var world = context.worldBuilder().setUseConsistentSettings(!ordinary).adjustSettings(settings -> {
            settings.setWorldType(settings.getNormalPresetList().stream()
                    .filter(entry -> entry.preset() != null && entry.preset().is(WorldPresets.NORMAL))
                    .findFirst().orElseThrow());
            settings.setSeed(Long.toString(seed));
            settings.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
            settings.setDifficulty(Difficulty.NORMAL);
            settings.setBonusChest(false);
        }).create()) {
            GameplayTestSupport.ready(context, world, core);
            world.getConnection().waitForChunksDownload();
            context.waitFor(c -> c.player.onGround(), 240);
            context.waitTicks(12);
            context.runOnClient(c -> core.guiController().resetDefaults());
            if (!world.getServer().computeOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                var options = s.getWorldGenSettings().options();
                var rules = s.getGameRules();
                boolean time = rules.get(GameRules.ADVANCE_TIME);
                boolean weather = rules.get(GameRules.ADVANCE_WEATHER);
                boolean mobs = rules.get(GameRules.SPAWN_MOBS);
                log.info("NATURAL_GOAL_FIXTURE goal={} count={} ordinary={} seed={} start={} empty={} mobs={}",
                        goalItem, count, ordinary, s.overworld().getSeed(), p.blockPosition(),
                        p.getInventory().isEmpty(), mobs);
                return p.getInventory().isEmpty() && p.gameMode() == GameType.SURVIVAL
                        && s.getWorldData().getDifficulty() == Difficulty.NORMAL && s.overworld().getSeed() == seed
                        && !options.generateBonusChest() && options.generateStructures() == ordinary
                        && time == ordinary && weather == ordinary && mobs == ordinary;
            })) {
                throw new AssertionError("Unexpected Survival fixture for " + goalItem);
            }
            GameplayTestSupport.command(context, "mcaicore goal " + goalItem + " " + count + " " + radius);
            context.waitFor(c -> core.universalGoal().active()
                    || core.universalGoal().state().phase() == UniversalGoalMission.Phase.FAILED, 100);
            long start = context.computeOnClient(c -> core.taskSnapshot().activeWorldTick());
            BlockPos[] firstHome = {null};
            long[] sampled = {-200};
            long[] lastEpoch = {-1};
            context.waitFor(c -> {
                var snap = core.taskSnapshot();
                long elapsed = snap.activeWorldTick() - start;
                var home = core.recordedMissionHome();
                if (firstHome[0] == null) firstHome[0] = home;
                if (firstHome[0] != null && !firstHome[0].equals(home)) throw new AssertionError("HOME changed");
                boolean done = !core.universalGoal().active();
                if (done || elapsed - sampled[0] >= 200 || lastEpoch[0] != snap.controlEpoch()) {
                    sampled[0] = elapsed;
                    lastEpoch[0] = snap.controlEpoch();
                    log.info("NATURAL_PROGRESS goal={} elapsed={} epoch={} pos={} home={} food={} reserve={} state={}",
                            goalItem, elapsed, snap.controlEpoch(), c.player.blockPosition(), home,
                            c.player.getFoodData().getFoodLevel(), core.foodSurvival().cleanFoodScore(),
                            core.universalGoal().state());
                }
                return done;
            }, budget);
            var state = context.computeOnClient(c -> core.universalGoal().state());
            var home = context.computeOnClient(c -> core.recordedMissionHome());
            var snap = context.computeOnClient(c -> core.taskSnapshot());
            long elapsed = snap.activeWorldTick() - start;
            boolean ok = world.getServer().computeOnServer(s -> {
                var player = s.getPlayerList().getPlayers().getFirst();
                int actual = player.getInventory().countItem(expectedItem);
                log.info("NATURAL_GOAL_SERVER goal={} elapsed={} pos={} home={} onGround={} alive={} actual={} outcome={} delta={}",
                        goalItem, elapsed, player.blockPosition(), home, player.onGround(), player.isAlive(),
                        actual, snap.lastTaskOutcome(), snap.lastTaskConfirmedDelta());
                return player.isAlive() && player.onGround() && player.blockPosition().equals(home) && actual >= count;
            });
            if (state.phase() != UniversalGoalMission.Phase.SUCCEEDED
                    || !"GOAL_REACHED_AT_HOME".equals(state.reason())
                    || state.currentCount() < count || home == null || !home.equals(firstHome[0]) || !ok
                    || snap.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED
                    || snap.lastTaskConfirmedDelta() == null || snap.lastTaskConfirmedDelta() < count
                    || snap.activeTaskId() != null || snap.owner() != ControlOwner.NONE
                    || snap.baritone().issued() || snap.baritone().pathing()
                    || elapsed > budget) {
                throw new AssertionError("Natural survival goal=" + goalItem + " failed elapsed=" + elapsed + " " + state);
            }
            log.info("NATURAL_GOAL_PASSED goal={} seed={} ordinary={} elapsed={} {}", goalItem, seed, ordinary, elapsed, state);
        } finally {
            context.restoreDefaultGameOptions();
        }
    }
}
