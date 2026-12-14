package dev.mcaicore.fabric;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipFile;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

public final class ManualTestRunnerGameTest implements FabricClientGameTest {
    private static final String REMARK = "Manual controller integration remark";
    private static final BlockPos MARK = new BlockPos(55, 71, 3);

    @Override public void runTest(ClientGameTestContext context) {
        var core = FabricLoader.getInstance().getEntrypoints("client", ClientModInitializer.class).stream()
                .filter(MinecraftAiCoreClient.class::isInstance).map(MinecraftAiCoreClient.class::cast).findFirst().orElseThrow();
        var input = context.getInput();
        try (var normal = context.worldBuilder().create()) {
            normal.getConnection().waitForChunksDownload();
            context.waitFor(c -> c.player != null && core.taskSnapshot() != null && core.taskSnapshot().inWorld(), 250);
            input.pressKey(InputConstants.KEY_J);
            context.waitTicks(4);
            context.runOnClient(c -> {
                if (c.gui.screen() instanceof ManualTestScreen || ManualTestFixture.hasController(c.player)) {
                    throw new AssertionError("Controller leaked into an unmarked world");
                }
            });
        }

        context.clickScreenButton("Test Controller");
        context.waitFor(c -> c.player != null && core.taskSnapshot() != null && core.taskSnapshot().inputReady()
                && ManualTestFixture.hasController(c.player), 400);
        var server = context.computeOnClient(c -> c.getSingleplayerServer());

        try {
            var root = context.computeOnClient(c -> c.gameDirectory.toPath().resolve("mcaicore-manual-tests")
                    .resolve(ManualTestFixture.read(c).id().toString()));
            input.pressKey(InputConstants.KEY_J);
            context.waitForScreen(ManualTestScreen.class);
            if (Boolean.getBoolean("mcaicore.exercisePlaytests")) {
                exercise(context);
                return;
            }
            context.clickScreenButton("Close");
            context.runOnClient(c -> {
                for (int i = 0; i < 9; i++) {
                    if (ManualTestFixture.isController(c.player.getInventory().getItem(i))) {
                        c.player.getInventory().setSelectedSlot(i);
                        return;
                    }
                }
                throw new AssertionError("Controller item missing from hotbar");
            });
            input.pressMouse(3);
            context.waitForScreen(ManualTestScreen.class);
            // The fourth entry is the existing flat route, with other choices left in catalog order.
            for (int i = 0; i < 3; i++) context.clickScreenButton("Next test");
            clickEnabled(context, "Start");
            var auto = awaitFile(context, root.resolve("attempts"), "attempt.json", "\"automatic\":\"PASS\"", 280);
            awaitFile(context, auto.getParent(), "attempt.json", "\"restored\":\"RESTORED\"", 200);
            input.pressKey(InputConstants.KEY_J);
            context.waitForScreen(ManualTestScreen.class);
            context.clickScreenButton("FAIL"); // The recorded automated pass must survive a different manual verdict.
            awaitFile(context, auto.getParent(), "attempt.json", "\"manual\":\"FAIL\"", 60);
            if (!Files.readString(auto).contains("\"automatic\":\"PASS\"")) throw new AssertionError("Verdicts were coupled");
            context.clickScreenButton("Next test"); // Ascent control.
            context.clickScreenButton("Next test"); // Parkour.
            for (int i=0; i<=Playtest.values().length; i++) context.clickScreenButton("Next test");
            clickEnabled(context, "Start");
            var manual = awaitFile(context, root.resolve("attempts"), "attempt.json", "\"phase\":\"RUNNING\"", 200);
            var changed = context.computeOnClient(c -> server.submit(
                    () -> server.overworld().setBlockAndUpdate(MARK, Blocks.GOLD_BLOCK.defaultBlockState())));
            context.waitFor(c -> changed.isDone(), 100);
            if (!changed.join()) throw new AssertionError("Could not place the fixture marker");
            long preRoll = System.nanoTime() + TimeUnit.SECONDS.toNanos(16);
            context.waitFor(c -> System.nanoTime() >= preRoll, 500);

            AtomicInteger cancelled = new AtomicInteger();
            AtomicInteger received = new AtomicInteger();
            ClientSendMessageEvents.CHAT_CANCELED.register(message -> {
                if (REMARK.equals(message)) cancelled.incrementAndGet();
            });
            ServerMessageEvents.CHAT_MESSAGE.register((message, player, bound) -> {
                if (REMARK.equals(message.signedContent())) received.incrementAndGet();
            });
            context.runOnClient(c -> c.getConnection().sendChat(REMARK));
            context.waitTicks(4);
            if (cancelled.get() != 1 || received.get() != 0) throw new AssertionError("Remark was not local-only");

            input.pressKey(InputConstants.KEY_J);
            context.waitForScreen(ManualTestScreen.class);
            input.pressKey(InputConstants.KEY_F8);
            context.waitFor(c -> core.taskSnapshot().hold() == ControlManager.HumanHold.EMERGENCY_STOP, 40);
            context.clickScreenButton("Stop");
            awaitFile(context, manual.getParent(), "attempt.json", "\"phase\":\"STOPPED\"", 60);
            if (context.computeOnClient(c -> core.taskSnapshot().hold()) != ControlManager.HumanHold.EMERGENCY_STOP) {
                throw new AssertionError("Controller released F8 hold");
            }
            context.clickScreenButton("Close");
            input.pressKey(InputConstants.KEY_F9);
            awaitFile(context, manual.getParent(), "attempt.json", "\"restored\":\"RESTORED\"", 200);
            var wasReset = context.computeOnClient(c -> server.submit(
                    () -> server.overworld().getBlockState(MARK).isAir()));
            context.waitFor(c -> wasReset.isDone(), 100);
            if (!wasReset.join()) {
                throw new AssertionError("Fixture reset did not remove the marker block");
            }
            input.pressKey(InputConstants.KEY_J);
            context.waitForScreen(ManualTestScreen.class);
            clickEnabled(context, "Repeat");
            awaitFile(context, root.resolve("attempts"), "attempt.json", "\"phase\":\"RUNNING\"", 200);
            input.pressKey(InputConstants.KEY_J);
            context.waitForScreen(ManualTestScreen.class);
            context.clickScreenButton("SKIP");
            awaitFile(context, root.resolve("attempts"), "attempt.json", "\"manual\":\"SKIP\"", 60);
            awaitFile(context, manual.getParent(), "note.json", "\"after\":\"CAPTURING\"", 40);
            context.clickScreenButton("Export ZIP");
            var note = awaitFile(context, manual.getParent(), "note.json", "\"after\":\"COMPLETE\"", 520);
            Path[] exported = {null};
            context.waitFor(c -> {
                try (var files=Files.list(root.resolve("exports"))) {
                    for (var path:files.filter(f->f.toString().endsWith(".zip")).toList()) {
                        try (var z=new ZipFile(path.toFile())) {
                            if (z.getEntry(root.relativize(note).toString().replace((char)92,'/'))!=null) {
                                exported[0]=path;
                                return true;
                            }
                        }
                    }
                } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                return false;
            },200);
            var zip=exported[0];
            try (var archive = new ZipFile(zip.toFile())) {
                String notePath = root.relativize(note).toString().replace('\\', '/');
                var metadata = JsonParser.parseString(new String(archive.getInputStream(archive.getEntry(notePath)).readAllBytes()))
                        .getAsJsonObject();
                if (!REMARK.equals(metadata.get("text").getAsString())
                        || !metadata.has("worldGameTick") || !metadata.has("bot")
                        || !metadata.get("beforeComplete").getAsBoolean()
                        || archive.getEntry("sources/STAGE_B_IN_GAME_CHECKLIST.md") == null
                        || !archive.stream().anyMatch(e -> e.getName().endsWith("/navigation.json"))
                        || !archive.stream().anyMatch(e -> e.getName().contains("/notes/") && e.getName().endsWith(".jsonl.gz"))) {
                    throw new AssertionError("ZIP missing expected evidence");
                }
            }
            LoggerFactory.getLogger(getClass()).info("MANUAL_TEST_CONTROLLER_SMOKE_PASSED {}", zip);
        } catch (Exception failure) {
            throw new AssertionError("Manual Test Runner integration failed", failure);
        } finally {
            context.runOnClient(c -> c.disconnect(new TitleScreen(), false));
            context.waitForScreen(TitleScreen.class);
        }
    }

    private static void exercise(ClientGameTestContext ctx) {
        var runner=ctx.computeOnClient(c->((ManualTestScreen)c.gui.screen()).runner);
        var scenarios=ctx.computeOnClient(c->runner.scenarios().stream().filter(s->s.id().startsWith("PLAY/")
                || s.id().equals("NAV/PARKOUR")).toList());
        if (scenarios.size()!=12) throw new AssertionError("Missing playtests");
        for (var trial:scenarios) {
            ctx.waitFor(c->runner.canStart(),300);
            ctx.runOnClient(c->{runner.select(trial);runner.start();});
            ctx.waitFor(c->runner.selectedAttempt().phase!=ManualTestEvidence.Phase.PREPARING,400);
            var core = FabricLoader.getInstance().getEntrypoints("client", ClientModInitializer.class).stream()
                    .filter(MinecraftAiCoreClient.class::isInstance).map(MinecraftAiCoreClient.class::cast).findFirst().orElseThrow();
            if (trial.id().equals("PLAY/PICKUP") || trial.id().equals("PLAY/HAND") || trial.id().equals("PLAY/ORE")) {
                var previous=ctx.computeOnClient(c->runner.selectedAttempt().initialState.lastTaskId());
                ctx.waitFor(c->{
                    var state=core.taskSnapshot();
                    return state.activeTaskId()==null && !java.util.Objects.equals(previous,state.lastTaskId())
                            && state.lastTaskOutcome()==dev.mcaicore.TaskOutcome.COMPLETED_CONFIRMED
                            && "GOAL_REACHED_AT_HOME".equals(state.lastTaskReason());
                }, 300);
            } else if (!trial.id().equals("PLAY/HUMAN")) ctx.waitTicks(85);
            if (trial.id().equals("PLAY/HUMAN")) {
                for (int i=0;i<10;i++) {
                    if (i>0) {
                        ctx.waitFor(c->runner.canStart(),300);
                        ctx.runOnClient(c->runner.start());
                    }
                    ctx.waitFor(c->core.taskSnapshot().owner()==dev.mcaicore.ControlOwner.AGENT
                            && core.taskSnapshot().baritone().pathing(),160);
                    long epoch=ctx.computeOnClient(c->core.taskSnapshot().controlEpoch());
                    ctx.getInput().pressKey(InputConstants.KEY_F8);
                    ctx.waitFor(c->core.taskSnapshot().hold()==ControlManager.HumanHold.EMERGENCY_STOP,40);
                    ctx.waitTicks(2);
                    ctx.getInput().pressKey(InputConstants.KEY_F9);
                    ctx.waitFor(c->core.taskSnapshot().hold()==ControlManager.HumanHold.NONE,40);
                    ctx.runOnClient(c->{
                        var status=core.taskSnapshot();
                        if (status.activeTaskId()!=null || status.baritone().pathing() || status.controlEpoch()<=epoch)
                            throw new AssertionError("Stale resume after F9");
                        runner.stop("SAMPLE_END");
                    });
                }
            }
            ctx.runOnClient(c->{
                var a=runner.selectedAttempt();
                if (trial.id().equals("NAV/PARKOUR")) {
                    var terrain=new ShadowTerrain(c.level,new ClientWorldProtection(c,null),null,null,
                            System.nanoTime()+100_000_000L);
                    var route=terrain.new RouteView();
                    if (!Double.isNaN(route.standingSurfaceY(40,69,0,false))
                            || route.standingSurfaceY(40,69,4,false)!=69 || terrain.supportTopY(40,69,0)!=0)
                        throw new AssertionError("M2 must not treat air over a gap as a walkable surface");
                }
                var inv=c.player.getInventory();
                int damage=-1,iron=0,dirt=0;
                for (int i=0;i<36;i++) {
                    var st=inv.getItem(i);
                    if (st.is(net.minecraft.world.item.Items.IRON_PICKAXE)) damage=st.getDamageValue();
                    if (st.is(net.minecraft.world.item.Items.RAW_IRON)) iron+=st.getCount();
                    if (st.is(net.minecraft.world.item.Items.DIRT)) dirt+=st.getCount();
                }
                LoggerFactory.getLogger(ManualTestRunnerGameTest.class).info(
                    "PLAYTEST {} {} {} {} pos={} hp={} pickDamage={} iron={} dirt={}",a.scenario,a.phase,
                    a.automatic,a.reason,c.player.blockPosition(),c.player.getHealth(),damage,iron,dirt);
                if (a.phase==ManualTestEvidence.Phase.INTERRUPTED && !trial.automated())
                    throw new AssertionError("Playtest interrupted "+a.reason);
                if (a.scenario.equals("NAV/PARKOUR") && a.automatic != ManualTestEvidence.Automatic.PASS
                        || a.scenario.equals("PLAY/ORE") && (iron != 1 || damage != 1
                            || !c.level.getBlockState(new BlockPos(57,69,0)).isAir()
                            || !c.level.getBlockState(new BlockPos(61,69,2)).is(Blocks.IRON_ORE))
                        || a.scenario.equals("PLAY/HAND") && (damage!=0 || dirt!=2)
                        || a.scenario.equals("PLAY/PICKUP") && iron!=3)
                    throw new AssertionError("Playtest behavior mismatch "+a.scenario);
                runner.stop("SAMPLE_END");
                if (!c.player.isAlive()) c.player.respawn();
            });
            ctx.waitTicks(10);
            ctx.runOnClient(c->{if (c.player!=null && c.player.isAlive() && c.gui.screen() instanceof net.minecraft.client.gui.screens.DeathScreen) c.gui.setScreen(null);});
        }
        ctx.runOnClient(c->runner.export());
        ctx.waitTicks(50);
        LoggerFactory.getLogger(ManualTestRunnerGameTest.class).info("PLAYTEST_FIXTURES_COMPLETE");
    }

    private static void clickEnabled(ClientGameTestContext context, String label) {
        context.waitFor(c -> c.gui.screen() instanceof ManualTestScreen screen
                && net.fabricmc.fabric.api.client.screen.v1.Screens.getWidgets(screen).stream()
                        .anyMatch(w -> w.active && w.getMessage().getString().equals(label)), 160);
        context.clickScreenButton(label);
    }

    private static Path awaitFile(ClientGameTestContext context, Path root, String suffix, String marker, int ticks)
            throws java.io.IOException {
        Path[] found = {null};
        context.waitFor(c -> {
            if (!Files.isDirectory(root)) return false;
            try (var entries = Files.walk(root)) {
                for (Path file : entries.filter(p -> p.getFileName().toString().endsWith(suffix)).toList()) {
                    if (marker.isEmpty() || Files.readString(file).contains(marker)) {
                        found[0] = file;
                        return true;
                    }
                }
                return false;
            } catch (java.io.IOException read) {
                throw new java.io.UncheckedIOException(read);
            }
        }, ticks);
        return found[0];
    }
}
