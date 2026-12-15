package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipFile;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

public final class ManualTestRunnerGameTest implements FabricClientGameTest {
    private static final String REMARK = "Manual controller integration remark";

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
        if (!label(context, "title").equals("Контроллер испытаний")) throw new AssertionError("Controller default was not Russian");
        open(context, "title");
        context.waitFor(c -> c.player != null && core.taskSnapshot().inputReady()
                && ManualTestFixture.hasController(c.player), 400);
        try {
            var root = context.computeOnClient(c -> c.gameDirectory.toPath().resolve("mcaicore-manual-tests")
                    .resolve(ManualTestFixture.read(c).id().toString()));
            input.pressKey(InputConstants.KEY_J);
            context.waitForScreen(ManualTestScreen.class);
            if (Boolean.getBoolean("mcaicore.exercisePlaytests")) {
                exercise(context);
                return;
            }
            var runner = context.computeOnClient(c -> ((ManualTestScreen)c.gui.screen()).runner);
            if (Boolean.getBoolean("mcaicore.navBaseline")) BaritoneBaseline.run(context, runner);
            context.runOnClient(c -> {
                if (c.options.tutorialStep != net.minecraft.client.tutorial.TutorialSteps.NONE) {
                    throw new AssertionError("Tutorial enabled in the fixture");
                }
                var screen = (ManualTestScreen)c.gui.screen();
                for (int[] size : new int[][] {{480,270},{320,200},{240,180}}) {
                    screen.resize(size[0], size[1]);
                    var list = catalogList(screen);
                    if (list.children().size() != 17 || !list.mouseScrolled(list.getX()+8, list.getY()+8, 0, -4)
                            || list.scrollAmount() <= 0) throw new AssertionError("Runnable list or scrolling at " + size[0]);
                    for (var widget : net.fabricmc.fabric.api.client.screen.v1.Screens.getWidgets(screen)) {
                        if (widget.visible && (widget.getX() < 0 || widget.getX()+widget.getWidth() > size[0]
                                || widget.getY()+widget.getHeight() > size[1]
                                || widget instanceof net.minecraft.client.gui.components.Button
                                && c.font.width(widget.getMessage()) > widget.getWidth()-4)) {
                            throw new AssertionError("Clipped widget " + widget.getMessage().getString());
                        }
                    }
                }
                screen.resize(c.getWindow().getGuiScaledWidth(), c.getWindow().getGuiScaledHeight());
            });
            open(context, "button.archive");
            context.runOnClient(c -> {
                if (catalogList((ManualTestScreen)c.gui.screen()).children().size() <= 17) {
                    throw new AssertionError("Archived specifications missing");
                }
            });
            open(context, "button.diagnostics");
            open(context, "button.language");
            if (!label(context, "title").equals("Test Controller")) throw new AssertionError("English switch failed");
            open(context, "button.language");
            open(context, "button.tests");
            open(context, "button.sequence");
            context.waitFor(c -> c.gui.screen() == null && runner.activeScenario() != null, 130);
            context.waitForScreen(ManualTestReview.class);
            awaitFile(context, root.resolve("attempts"), "attempt.json", "\"automatic\":\"PASS\"", 280);
            open(context, "button.PASS");
            context.waitFor(c -> c.gui.screen() == null && runner.activeScenario() != null
                    && runner.activeScenario().id().equals("NAV/CORNER_DESCENT"), 200);
            context.waitForScreen(ManualTestReview.class);
            open(context, "button.tests");

            open(context, "button.close");
            var idle = context.computeOnClient(c -> core.taskSnapshot());
            var position = context.computeOnClient(c -> c.player.position());
            input.pressKey(InputConstants.KEY_F6);
            context.waitFor(c -> c.gameRenderer.mainCamera().isDetached(), 50);
            input.pressKey(InputConstants.KEY_END);
            context.waitFor(c -> c.gameRenderer.mainCamera().position().y - c.player.getEyeY() > 5, 50);
            input.pressKey(InputConstants.KEY_HOME);
            var view = context.computeOnClient(c -> c.gameRenderer.mainCamera().position());
            input.holdKey(InputConstants.KEY_UP);
            context.waitFor(c -> c.gameRenderer.mainCamera().position().distanceTo(view) > .3, 60);
            input.releaseKey(InputConstants.KEY_UP);
            context.runOnClient(c -> {
                var state = core.taskSnapshot();
                if (state.controlEpoch() != idle.controlEpoch() || state.manualMovementActive()
                        || state.activeTaskId() != null || c.player.position().distanceTo(position) > .01
                        || c.getCameraEntity() != c.player) throw new AssertionError("Observer sent gameplay input");
            });
            input.pressKey(InputConstants.KEY_J);
            context.waitForScreen(ManualTestScreen.class);
            choose(context, "PLAY/HUMAN");
            open(context, "button.start");
            context.waitFor(c -> core.taskSnapshot().baritone().pathing(), 160);
            var running = context.computeOnClient(c -> core.taskSnapshot());
            input.pressKey(InputConstants.KEY_F6);
            context.waitFor(c -> c.gameRenderer.mainCamera().isDetached(), 50);
            context.runOnClient(c -> {
                var state = core.taskSnapshot();
                if (state.controlEpoch() != running.controlEpoch() || state.manualMovementActive()
                        || !running.activeTaskId().equals(state.activeTaskId())) {
                    throw new AssertionError("Observer interrupted an active route");
                }
            });
            input.pressKey(InputConstants.KEY_F8);
            context.waitFor(c -> core.taskSnapshot().hold() == ControlManager.HumanHold.EMERGENCY_STOP, 60);
            long epoch = context.computeOnClient(c -> core.taskSnapshot().controlEpoch());
            input.pressKey(InputConstants.KEY_F9);
            context.waitForScreen(ManualTestReview.class);
            context.runOnClient(c -> {
                var state = core.taskSnapshot();
                if (state.controlEpoch() <= epoch || state.baritone().pathing() || state.activeTaskId() != null
                        || c.gameRenderer.mainCamera().isDetached()) {
                    throw new AssertionError("F9 resurrected the route");
                }
            });
            open(context, "button.tests");
            String previousAttempt = context.computeOnClient(c -> runner.selectedAttempt().id);
            choose(context, "PLAY/HAND");
            open(context, "button.diagnostics");
            open(context, "button.reports");
            open(context, "button.previous_note");
            open(context, "button.tests");
            choose(context, "PLAY/HAND");
            open(context, "button.start");
            context.waitFor(c -> runner.activeScenario() != null && runner.selectedAttempt().phase
                    == ManualTestEvidence.Phase.RUNNING, 180);
            AtomicInteger cancelled = new AtomicInteger();
            ClientSendMessageEvents.CHAT_CANCELED.register(message -> {
                if (REMARK.equals(message)) cancelled.incrementAndGet();
            });
            context.runOnClient(c -> c.getConnection().sendChat(REMARK));
            context.waitForScreen(ManualTestReview.class);
            if (cancelled.get() != 1) throw new AssertionError("Remark was not local-only");
            open(context, "button.PASS");
            open(context, "button.repeat");
            context.waitFor(c -> c.gui.screen() == null && runner.activeScenario() != null, 180);
            context.waitForScreen(ManualTestReview.class);
            open(context, "button.SKIP");
            open(context, "button.next");
            context.waitFor(c -> runner.activeScenario() != null && runner.activeScenario().id().equals("PLAY/PICKUP"), 160);
            var note = awaitFile(context, root.resolve("attempts").resolve(previousAttempt), "note.json", REMARK, 600);
            Path[] exported = {null};
            context.waitFor(c -> {
                if (!Files.isDirectory(root.resolve("exports"))) return false;
                try (var files=Files.list(root.resolve("exports"))) {
                    for (var path : files.filter(f -> f.toString().endsWith(".zip")).toList()) {
                        try (var zip = new ZipFile(path.toFile())) {
                            if (zip.getEntry(root.relativize(note).toString().replace((char)92,'/')) != null
                                    && zip.stream().anyMatch(e -> e.getName().endsWith("/metrics.json"))) {
                                exported[0] = path;
                                return true;
                            }
                        }
                    }
                } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                return false;
            }, 620);
            context.waitForScreen(ManualTestReview.class);
            open(context, "button.tests");
            open(context, "button.diagnostics");
            open(context, "button.reports");
            open(context, "button.copy_zip");
            context.runOnClient(c -> {
                var copied = Path.of(c.keyboardHandler.getClipboard());
                if (!copied.startsWith(root.resolve("exports")) || !Files.isRegularFile(copied)) {
                    throw new AssertionError("Wrong ZIP path on clipboard");
                }
            });
            open(context, "button.close");
            input.pressKey(InputConstants.KEY_F6);
            context.waitFor(c -> c.gameRenderer.mainCamera().isDetached(), 50);
            var priorLife = context.computeOnClient(c -> c.player);
            context.runOnClient(c -> {
                var server = c.getSingleplayerServer();
                var id = c.player.getUUID();
                server.execute(() -> {
                    var player = server.getPlayerList().getPlayer(id);
                    if (player != null) player.kill(server.overworld());
                });
            });
            context.waitFor(c -> !c.player.isAlive(), 60);
            context.runOnClient(c -> c.player.respawn());
            context.waitFor(c -> c.player != priorLife && c.player.isAlive()
                    && !c.gameRenderer.mainCamera().isDetached() && c.getCameraEntity() == c.player, 100);
            LoggerFactory.getLogger(getClass()).info("MANUAL_TEST_CONTROLLER_UX_PASSED {}", exported[0]);
        } catch (Exception failure) {
            throw new AssertionError("Manual Test Runner UX failed", failure);
        } finally {
            context.runOnClient(c -> c.disconnect(new TitleScreen(), false));
            context.waitForScreen(TitleScreen.class);
        }
    }

    private static String label(ClientGameTestContext context, String key) {
        return context.computeOnClient(c -> ManualTestRunner.ui(key).getString());
    }

    private static void open(ClientGameTestContext context, String key) {
        String name = label(context, key);
        context.waitFor(c -> c.gui.screen() != null && net.fabricmc.fabric.api.client.screen.v1.Screens
                .getWidgets(c.gui.screen()).stream().anyMatch(w -> w.active && w.visible
                        && w.getMessage().getString().equals(name)), 200);
        context.clickScreenButton(name);
    }

    private static ObjectSelectionList<?> catalogList(ManualTestScreen screen) {
        return (ObjectSelectionList<?>)screen.children().stream().filter(ObjectSelectionList.class::isInstance)
                .findFirst().orElseThrow();
    }

    private static void choose(ClientGameTestContext context, String id) {
        context.runOnClient(c -> {
            var screen = (ManualTestScreen)c.gui.screen();
            var box = screen.children().stream().filter(EditBox.class::isInstance)
                    .map(EditBox.class::cast).findFirst().orElseThrow();
            var scenario = screen.runner.scenarios().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
            box.setValue(scenario.title().getString());
            var entry = (ObjectSelectionList.Entry<?>)catalogList(screen).children().getFirst();
            if (!screen.mouseClicked(new MouseButtonEvent(entry.getContentX() + 2, entry.getContentYMiddle(),
                    new MouseButtonInfo(0, 0)), false) || !screen.runner.selected().id().equals(id)) {
                throw new AssertionError("Failed to select " + id + " via search list");
            }
        });
    }

    private static void exercise(ClientGameTestContext ctx) {
        var runner=ctx.computeOnClient(c->((ManualTestScreen)c.gui.screen()).runner);
        var scenarios=ctx.computeOnClient(c->runner.scenarios().stream().filter(s->s.id().startsWith("PLAY/")
                || s.id().equals("NAV/PARKOUR")).toList());
        if (scenarios.size()!=12) throw new AssertionError("Missing playtests");
        var core = FabricLoader.getInstance().getEntrypoints("client", ClientModInitializer.class).stream()
                .filter(MinecraftAiCoreClient.class::isInstance).map(MinecraftAiCoreClient.class::cast).findFirst().orElseThrow();
        for (var trial:scenarios) {
            ctx.runOnClient(c->runner.select(trial));
            ctx.waitFor(c->!runner.restoring() && runner.canStart(),400);
            ctx.runOnClient(c->runner.start());
            ctx.waitFor(c->runner.latest(trial) != null
                    && runner.latest(trial).phase!=ManualTestEvidence.Phase.PREPARING,400);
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
                        ctx.waitFor(c->!runner.restoring() && runner.canStart(),300);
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
                if (a.phase==ManualTestEvidence.Phase.INTERRUPTED && !trial.automated() && !a.scenario.equals("PLAY/HUMAN"))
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
