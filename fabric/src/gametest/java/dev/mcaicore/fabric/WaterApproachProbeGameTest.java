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
public final class WaterApproachProbeGameTest implements FabricClientGameTest {
    private static final Gson JSON = new Gson();
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(WaterApproachProbeGameTest.class);
    private static final BlockPos HOME = new BlockPos(0,100,0);
    private record Probe(String name, BlockPos target, boolean column) {}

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
            ctx.waitTicks(45);
            for (Probe probe : List.of(
                    new Probe("original",new BlockPos(14,100,-2),false),
                    new Probe("column",new BlockPos(14,100,-2),true),
                    new Probe("otherSide",new BlockPos(16,100,-2),false),
                    new Probe("near",new BlockPos(2,100,0),false),
                    new Probe("dryStart",new BlockPos(14,100,-2),false),
                    new Probe("contained",new BlockPos(14,100,-2),false))) {
                if (probe.name.equals("contained")) {
                    world.getServer().runCommand("fill -5 100 -7 27 100 7 air replace water");
                    world.getServer().runCommand("fill 6 99 -6 12 99 5 water");
                    ctx.waitTicks(30);
                }
                BlockPos stance=probe.target;
                BlockPos start=probe.name.equals("dryStart") ? new BlockPos(-4,100,0) : HOME;
                for (boolean openTravel : new boolean[]{false,true}) {
                world.getServer().runCommand("tp @p "+(start.getX()+.5)+" 100 0.5 -90 0");
                ctx.waitFor(c -> c.player.onGround() && c.player.blockPosition().equals(start),120);
                ctx.waitTicks(8);
                var frames = new ArrayList<List<Integer>>();
                var mode = ctx.computeOnClient(c -> {
                    if (!scope.acquireForC4Native(true,openTravel)) throw new AssertionError("Profile unavailable");
                    int wet=0, flowing=0;
                    for (int z=-7;z<=7;z++) for (int x=-5;x<=27;x++) {
                        var state=c.level.getFluidState(new BlockPos(x,100,z));
                        if (!state.isEmpty()) { wet++; if (!state.isSource()) flowing++; }
                    }
                    LOG.info("WATER_MAP case={} wet={} flowing={} start={} goal={} startInWater={} goalWalkable={}",
                            probe.name,wet,flowing,c.level.getFluidState(start).getAmount(),
                            c.level.getFluidState(stance).getAmount(),c.player.isInWater(),
                            c.level.getBlockState(stance).getCollisionShape(c.level,stance).isEmpty());
                    var cfg = Map.of("allowSwimming", settings.allowSwimming.value,
                            "allowBreak",settings.allowBreak.value, "allowPlace",settings.allowPlace.value,
                            "allowSprint",settings.allowSprint.value, "strictLiquidCheck",settings.strictLiquidCheck.value);
                    baritone.getCustomGoalProcess().setGoalAndPath(probe.column ? new baritone.api.pathing.goals.GoalXZ(stance.getX(),stance.getZ()) : new GoalBlock(stance));
                    return cfg;
                });
                int tick;
                boolean reached = false;
                try {
                    for (tick=0; tick<120; tick++) {
                        reached = ctx.computeOnClient(c -> {
                            var route = baritone.getPathingBehavior().getCurrent();
                            if (frames.isEmpty() && route != null) {
                                for (var p : route.getPath().positions()) frames.add(List.of(p.getX(),p.getY(),p.getZ()));
                            }
                            return c.player.onGround() && c.player.blockPosition().equals(stance);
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
                LOG.info("WATER_DIRECT {}",JSON.toJson(Map.of("case",probe.name,"seed",6118970154L,"openTravel",openTravel,
                        "stance",stance.toShortString(),"reached",reached,"ticks",tick,"settings",mode,"path",frames)));
                }
            }
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }
}
