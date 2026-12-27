package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.GoalBlock;
import com.google.gson.Gson;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import org.slf4j.LoggerFactory;

/** Separate candidate choice from path calculation on the water-edge fixture. */
public final class WaterEdgeBaritoneStressGameTest implements FabricClientGameTest {
    private static final Gson JSON = new Gson();
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(WaterEdgeBaritoneStressGameTest.class);
    private static final BlockPos HOME = new BlockPos(0,100,0);
    private static final BlockPos STANCE = new BlockPos(14,100,-2);

    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        var baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        var settings = BaritoneAPI.getSettings();
        var scope = new BaritoneSettingsScope(new BaritoneSettingsScope.BaritoneSettingsAccess(settings));
        try (var world = ctx.worldBuilder().adjustSettings(s -> {
            s.setSeed("6118970154");
            s.setDifficulty(Difficulty.NORMAL);
        }).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            ResourceTerrainStressGameTest.observe(ctx,world,core,"WATER_EDGE",-1);
            for (boolean openTravel : new boolean[]{false,true}) {
                world.getServer().runCommand("tp @p 0.5 100 0.5 -90 0");
                ctx.waitFor(c -> c.player.onGround() && c.player.blockPosition().equals(HOME),120);
                ctx.waitTicks(8);
                var frames = new ArrayList<List<Integer>>();
                var mode = ctx.computeOnClient(c -> {
                    if (!scope.acquireForC4Native(true,openTravel)) throw new AssertionError("Profile unavailable");
                    var cfg = Map.of("allowSwimming", settings.allowSwimming.value,
                            "allowBreak",settings.allowBreak.value, "allowPlace",settings.allowPlace.value,
                            "allowSprint",settings.allowSprint.value, "strictLiquidCheck",settings.strictLiquidCheck.value);
                    baritone.getCustomGoalProcess().setGoalAndPath(new GoalBlock(STANCE));
                    return cfg;
                });
                int tick;
                boolean reached = false;
                try {
                    for (tick=0; tick<300; tick++) {
                        reached = ctx.computeOnClient(c -> {
                            var route = baritone.getPathingBehavior().getCurrent();
                            if (frames.isEmpty() && route != null) {
                                for (var p : route.getPath().positions()) frames.add(List.of(p.getX(),p.getY(),p.getZ()));
                            }
                            return c.player.onGround() && c.player.blockPosition().equals(STANCE);
                        });
                        if (reached) break;
                        ctx.waitTick();
                    }
                } finally {
                    ctx.runOnClient(c -> {
                        baritone.getPathingBehavior().cancelEverything();
                        scope.restoreIfOwnedByC4();
                    });
                }
                LOG.info("WATER_DIRECT {}",JSON.toJson(Map.of("seed",6118970154L,"openTravel",openTravel,
                        "stance",STANCE.toShortString(),"reached",reached,"ticks",tick,"settings",mode,"path",frames)));
            }
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }
}
