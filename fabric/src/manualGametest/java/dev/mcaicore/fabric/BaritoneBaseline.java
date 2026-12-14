package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.GoalBlock;
import com.google.gson.GsonBuilder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import org.slf4j.LoggerFactory;

/** Controlled comparison. Direct Baritone runs exist only in the isolated GameTest client. */
final class BaritoneBaseline {
    record Frame(long tick, double x, double y, double z, double speed, boolean ground, boolean sprint,
                 int pathStep, List<List<Integer>> path) {}
    record Run(String mode, String scenario, int repeat, Map<String,Boolean> settings, boolean reached, List<Frame> frames) {}

    static void run(ClientGameTestContext ctx, ManualTestRunner runner) throws Exception {
        var integrated = ctx.computeOnClient(c -> c.getSingleplayerServer());
        var playerId = ctx.computeOnClient(c -> c.player.getUUID());
        var identity = ctx.computeOnClient(c -> ManualTestFixture.read(c));
        var runs = new ArrayList<Run>();
        var baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        var settings = BaritoneAPI.getSettings();
        var scope = new BaritoneSettingsScope(new BaritoneSettingsScope.BaritoneSettingsAccess(settings));
        for (String id : List.of("NAV/PARKOUR", "NAV/ASCENT_CONTROL")) {
            var scenario = runner.scenarios().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
            var start = scenario.route().start();
            var goal = scenario.route().target();
            var target = new BlockPos(goal.x(),goal.y(),goal.z());
            for (int repeat = 1; repeat <= 3; repeat++) {
                var oneSetting = id.equals("NAV/PARKOUR") ? "PARKOUR_ONLY" : "ASCENT_SPRINT_ONLY";
                for (String mode : List.of("BARITONE_DEFAULT", oneSetting, "BARITONE_SCOPED")) {
                    var ready = integrated.submit(() -> {
                        var player = ManualTestFixture.authorizedPlayer(integrated,identity,playerId);
                        return player != null && ManualTestFixture.prepare(integrated,player,scenario, () -> true);
                    });
                    ctx.waitFor(c -> ready.isDone() && c.player.onGround()
                            && c.player.blockPosition().equals(new BlockPos(start.x(),start.y(),start.z())), 120);
                    if (!ready.join()) throw new AssertionError("Baseline fixture prepare failed");
                    ctx.waitTicks(4);
                    boolean originalParkour = settings.allowParkour.value;
                    boolean originalSprintAscends = settings.sprintAscends.value;
                    var profile = ctx.computeOnClient(c -> {
                        c.gui.setScreen(null);
                        if ("BARITONE_SCOPED".equals(mode) && !scope.acquireForC4Native(false, id.equals("NAV/PARKOUR"))) {
                            throw new AssertionError("C4 settings profile unavailable");
                        }
                        if ("PARKOUR_ONLY".equals(mode)) settings.allowParkour.value = true;
                        if ("ASCENT_SPRINT_ONLY".equals(mode)) settings.sprintAscends.value = true;
                        var config = Map.of("allowSprint", settings.allowSprint.value, "allowParkour", settings.allowParkour.value,
                                "sprintAscends", settings.sprintAscends.value, "allowBreak", settings.allowBreak.value,
                                "allowPlace", settings.allowPlace.value);
                        baritone.getCustomGoalProcess().setGoalAndPath(new GoalBlock(target));
                        return config;
                    });
                    var frames = new ArrayList<Frame>();
                    try {
                        ctx.waitFor(c -> {
                            long tick = c.level.getGameTime();
                            if (frames.isEmpty() || frames.getLast().tick() != tick) {
                                var p = c.player;
                                var executor = baritone.getPathingBehavior().getCurrent();
                                frames.add(new Frame(tick,p.getX(),p.getY(),p.getZ(),
                                        p.getDeltaMovement().horizontalDistance(),p.onGround(),p.isSprinting(),
                                        executor == null ? -1 : executor.getPosition(),
                                        executor == null ? List.of() : executor.getPath().positions().stream().limit(32)
                                                .map(q -> List.of(q.getX(),q.getY(),q.getZ())).toList()));
                            }
                            return frames.size() >= 95 || c.player.blockPosition().equals(target) && c.player.onGround();
                        }, 140);
                    } finally {
                        ctx.runOnClient(c -> {
                            baritone.getPathingBehavior().cancelEverything();
                            scope.restoreIfOwnedByC4();
                            settings.allowParkour.value = originalParkour;
                            settings.sprintAscends.value = originalSprintAscends;
                        });
                    }
                    boolean reached = ctx.computeOnClient(c -> c.player.blockPosition().equals(target) && c.player.onGround());
                    runs.add(new Run(mode,id,repeat,profile,reached,List.copyOf(frames)));
                    LoggerFactory.getLogger(BaritoneBaseline.class).info("BASELINE {} {} #{} reached={} samples={}",
                            mode,id,repeat,reached,frames.size());
                    ctx.waitTicks(6);
                }
            }
        }
        ctx.runOnClient(c -> runner.openCatalog());
        var file = ctx.computeOnClient(c -> c.gameDirectory.toPath().resolve("baritone-baselines.json"));
        Files.writeString(file, new GsonBuilder().setPrettyPrinting().create().toJson(runs));
    }
}
