package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.GoalBlock;
import com.google.gson.Gson;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.LoggerFactory;

/** Localizes the first failure of the natural diamond mission to an oak-only experiment. */
public final class NaturalPickupExitProbeGameTest implements FabricClientGameTest {
    private static final long SEED = 5567601237584859178L;
    private static final Gson JSON = new Gson();
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(NaturalPickupExitProbeGameTest.class);

    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().setUseConsistentSettings(true).adjustSettings(s -> {
            s.setWorldType(s.getNormalPresetList().stream()
                    .filter(e -> e.preset() != null && e.preset().is(WorldPresets.NORMAL)).findFirst().orElseThrow());
            s.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
            s.setDifficulty(Difficulty.NORMAL);
            s.setSeed(Long.toString(SEED));
            s.setBonusChest(false);
        }).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var start = new BlockPos(0,77,0);
            world.getServer().runCommand("tp @p 0.5 77 0.5 0 0");
            ctx.waitFor(c -> c.player.onGround() && c.player.blockPosition().equals(start),120);
            ctx.waitTicks(8);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            ctx.waitTicks(12);
            GameplayTestSupport.command(ctx, "mcaicore goal oak_log 1 48");
            ctx.waitFor(c -> core.universalGoal().active(), 100);
            ctx.waitFor(c -> !core.universalGoal().active(), 500);
            var outcome = ctx.computeOnClient(c -> core.universalGoal().state());
            var actual = ctx.computeOnClient(c -> c.player.blockPosition());
            var drops = ctx.computeOnClient(c -> c.level.getEntitiesOfClass(ItemEntity.class,
                    c.player.getBoundingBox().inflate(12), e -> e.getItem().is(Items.OAK_LOG)).stream()
                    .map(e -> e.blockPosition().immutable()).distinct().toList());
            LOG.info("EXIT_PROBE_INITIAL seed={} start={} final={} status={} reason={} drops={}",
                    SEED, start, actual, outcome.phase(), outcome.reason(), drops);
            // The original FlightJournal encodes this landing relative to HOME
            // (3,-2,-2). A separate oak-only success uses a different drop.
            boolean exactDrop = actual.equals(start) && drops.contains(start.offset(3,-2,-2));
            if (!actual.equals(start)) {
                world.getServer().runCommand("tp @p 0.5 77 0.5 0 0");
                ctx.waitFor(c -> c.player.onGround() && start.equals(c.player.blockPosition()), 100);
            }
            var goal = start.offset(3,-2,-2);
            var cells = ctx.computeOnClient(c -> {
                var out = new ArrayList<String>();
                for (var p : BlockPos.betweenClosed(start.offset(-2,-4,-4), start.offset(5,1,2))) {
                    var state = c.level.getBlockState(p);
                    if (!state.isAir()) out.add(p.toShortString() + " " + state.getBlock());
                }
                return out;
            });
            LOG.info("EXIT_PROBE_GRID {}", JSON.toJson(Map.of("center",start.toShortString(),"cells",cells,
                    "exactObservedDrop",exactDrop,"sampleDestination",goal.toShortString())));
            var baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
            var settings = BaritoneAPI.getSettings();
            var scope = new BaritoneSettingsScope(new BaritoneSettingsScope.BaritoneSettingsAccess(settings));
            ctx.waitTicks(30);
            var path = new ArrayList<List<Integer>>();
            ctx.runOnClient(c -> {
                if (!scope.acquireForC4Native(false, false)) throw new AssertionError("Could not read safe travel scope");
                LOG.info("EXIT_PROBE_SCOPE allowBreak={} allowPlace={} allowParkour={} dropLimit={}",
                        settings.allowBreak.value, settings.allowPlace.value, settings.allowParkour.value,
                        settings.maxFallHeightNoWater.value);
                baritone.getCustomGoalProcess().setGoalAndPath(new GoalBlock(goal));
            });
            try {
                for (int i=0; i<140; i++) {
                    if (ctx.computeOnClient(c -> {
                        var route = baritone.getPathingBehavior().getCurrent();
                        if (path.isEmpty() && route != null) {
                            for (BlockPos p : route.getPath().positions()) path.add(List.of(p.getX(),p.getY(),p.getZ()));
                        }
                        return c.player.blockPosition().equals(goal);
                    })) break;
                    ctx.waitTick();
                }
                var pos = ctx.computeOnClient(c -> c.player.blockPosition());
                int oak = ctx.computeOnClient(c -> c.player.getInventory().countItem(Items.OAK_LOG));
                LOG.info("EXIT_PROBE_RAW {}", JSON.toJson(Map.of("seed",SEED, "input","recreated seed; matching drop tracked separately",
                        "destination", List.of(goal.getX(),goal.getY(),goal.getZ()), "arrived", pos.equals(goal),
                        "inventoryOak",oak,"path",path)));
                if (pos.equals(goal)) {
                    var homePath = new ArrayList<List<Integer>>();
                    ctx.runOnClient(c -> {
                        baritone.getPathingBehavior().cancelEverything();
                        baritone.getCustomGoalProcess().setGoalAndPath(new GoalBlock(start));
                    });
                    for (int i=0; i<140; i++) {
                        if (ctx.computeOnClient(c -> {
                            var route = baritone.getPathingBehavior().getCurrent();
                            if (homePath.isEmpty() && route != null) {
                                for (BlockPos p : route.getPath().positions()) homePath.add(List.of(p.getX(),p.getY(),p.getZ()));
                            }
                            return c.player.blockPosition().equals(start) && c.player.onGround();
                        })) break;
                        ctx.waitTick();
                    }
                    LOG.info("EXIT_PROBE_RETURN {}", JSON.toJson(Map.of("arrived",ctx.computeOnClient(c -> c.player.blockPosition().equals(start)),
                            "path",homePath)));
                }
            } finally {
                ctx.runOnClient(c -> {
                    baritone.getPathingBehavior().cancelEverything();
                    scope.restoreIfOwnedByC4();
                });
            }
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }
}
