package dev.mcaicore.fabric;

import dev.mcaicore.BaritonePort;
import dev.mcaicore.BlockValidationPort;
import dev.mcaicore.C4OakMission;
import dev.mcaicore.ControlManager;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.GuardPlan;
import dev.mcaicore.GuardPort;
import dev.mcaicore.SafetyReading;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.SurvivalGuard;
import dev.mcaicore.WorldPort;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

import static org.junit.jupiter.api.Assertions.*;

final class AiCoreConfigAndGuiTest {

    private static final class FakeBaritoneSettings implements BaritoneSettingsScope.SettingsAccess {
        boolean allowBreak = true, allowPlace = true, allowPlaceInFluidsSource = true,
                allowPlaceInFluidsFlow = true, backfill = true, autoTool = true,
                allowInventory = true, rightClickContainerOnArrival = true, enterPortal = true,
                disconnectOnArrival = true, chatControl = true, chatControlAnyway = true,
                allowParkour = true, allowParkourAscend = true, allowParkourPlace = true,
                allowWaterBucketFall = true, allowDownward = true, allowVines = true,
                allowSprint = true, sprintAscends = false, sprintInWater = false, sprintJumping = false,
                allowSwimming = true, assumeWalkOnWater = true, assumeWalkOnLava = true,
                assumeStep = true, assumeSafeWalk = true, strictLiquidCheck = false,
                replantCrops = true, replantNetherWart = true, mineScanDroppedItems = true;
        int maxFallHeightNoWater = 3;
        int maxFallHeightBucket = 3;

        @Override public boolean allowBreak() { return allowBreak; }
        @Override public void allowBreak(boolean v) { allowBreak = v; }
        @Override public boolean allowPlace() { return allowPlace; }
        @Override public void allowPlace(boolean v) { allowPlace = v; }
        @Override public boolean allowPlaceInFluidsSource() { return allowPlaceInFluidsSource; }
        @Override public void allowPlaceInFluidsSource(boolean v) { allowPlaceInFluidsSource = v; }
        @Override public boolean allowPlaceInFluidsFlow() { return allowPlaceInFluidsFlow; }
        @Override public void allowPlaceInFluidsFlow(boolean v) { allowPlaceInFluidsFlow = v; }
        @Override public boolean backfill() { return backfill; }
        @Override public void backfill(boolean v) { backfill = v; }
        @Override public boolean autoTool() { return autoTool; }
        @Override public void autoTool(boolean v) { autoTool = v; }
        @Override public boolean allowInventory() { return allowInventory; }
        @Override public void allowInventory(boolean v) { allowInventory = v; }
        @Override public boolean rightClickContainerOnArrival() { return rightClickContainerOnArrival; }
        @Override public void rightClickContainerOnArrival(boolean v) { rightClickContainerOnArrival = v; }
        @Override public boolean enterPortal() { return enterPortal; }
        @Override public void enterPortal(boolean v) { enterPortal = v; }
        @Override public boolean disconnectOnArrival() { return disconnectOnArrival; }
        @Override public void disconnectOnArrival(boolean v) { disconnectOnArrival = v; }
        @Override public boolean chatControl() { return chatControl; }
        @Override public void chatControl(boolean v) { chatControl = v; }
        @Override public boolean chatControlAnyway() { return chatControlAnyway; }
        @Override public void chatControlAnyway(boolean v) { chatControlAnyway = v; }
        private boolean allowDiagonalDescend;
        @Override public boolean allowDiagonalDescend() { return allowDiagonalDescend; }
        @Override public void allowDiagonalDescend(boolean v) { allowDiagonalDescend = v; }
        private boolean allowDiagonalAscend;
        @Override public boolean allowDiagonalAscend() { return allowDiagonalAscend; }
        @Override public void allowDiagonalAscend(boolean v) { allowDiagonalAscend = v; }
        @Override public boolean allowParkour() { return allowParkour; }
        @Override public void allowParkour(boolean v) { allowParkour = v; }
        @Override public boolean allowParkourAscend() { return allowParkourAscend; }
        @Override public void allowParkourAscend(boolean v) { allowParkourAscend = v; }
        @Override public boolean allowParkourPlace() { return allowParkourPlace; }
        @Override public void allowParkourPlace(boolean v) { allowParkourPlace = v; }
        @Override public boolean allowWaterBucketFall() { return allowWaterBucketFall; }
        @Override public void allowWaterBucketFall(boolean v) { allowWaterBucketFall = v; }
        @Override public boolean allowDownward() { return allowDownward; }
        @Override public void allowDownward(boolean v) { allowDownward = v; }
        @Override public boolean allowVines() { return allowVines; }
        @Override public void allowVines(boolean v) { allowVines = v; }
        @Override public boolean allowSprint() { return allowSprint; }
        @Override public void allowSprint(boolean v) { allowSprint = v; }
        @Override public boolean sprintAscends() { return sprintAscends; }
        @Override public void sprintAscends(boolean v) { sprintAscends = v; }
        @Override public boolean sprintInWater() { return sprintInWater; }
        @Override public void sprintInWater(boolean v) { sprintInWater = v; }
        @Override public boolean sprintJumping() { return sprintJumping; }
        @Override public void sprintJumping(boolean v) { sprintJumping = v; }
        @Override public boolean allowSwimming() { return allowSwimming; }
        @Override public void allowSwimming(boolean v) { allowSwimming = v; }
        @Override public boolean assumeWalkOnWater() { return assumeWalkOnWater; }
        @Override public void assumeWalkOnWater(boolean v) { assumeWalkOnWater = v; }
        @Override public boolean assumeWalkOnLava() { return assumeWalkOnLava; }
        @Override public void assumeWalkOnLava(boolean v) { assumeWalkOnLava = v; }
        @Override public boolean assumeStep() { return assumeStep; }
        @Override public void assumeStep(boolean v) { assumeStep = v; }
        @Override public boolean assumeSafeWalk() { return assumeSafeWalk; }
        @Override public void assumeSafeWalk(boolean v) { assumeSafeWalk = v; }
        @Override public boolean strictLiquidCheck() { return strictLiquidCheck; }
        @Override public void strictLiquidCheck(boolean v) { strictLiquidCheck = v; }
        @Override public boolean replantCrops() { return replantCrops; }
        @Override public void replantCrops(boolean v) { replantCrops = v; }
        @Override public boolean replantNetherWart() { return replantNetherWart; }
        @Override public void replantNetherWart(boolean v) { replantNetherWart = v; }
        @Override public boolean mineScanDroppedItems() { return mineScanDroppedItems; }
        @Override public void mineScanDroppedItems(boolean v) { mineScanDroppedItems = v; }
        @Override public int maxFallHeightNoWater() { return maxFallHeightNoWater; }
        @Override public void maxFallHeightNoWater(int v) { maxFallHeightNoWater = v; }
        @Override public int maxFallHeightBucket() { return maxFallHeightBucket; }
        @Override public void maxFallHeightBucket(int v) { maxFallHeightBucket = v; }
    }

    @Test
    void configDefaultsSaveAndReloadCleanly(@TempDir Path dir) throws IOException {
        var initial = AiCoreConfig.load(dir, NOPLogger.NOP_LOGGER);
        assertEquals(AiCoreConfig.LoadStatus.CREATED_DEFAULT, initial.status());
        assertEquals(AiCoreConfig.defaults(), initial.config());
        assertTrue(initial.recoveredKeys().isEmpty());

        AiCoreConfig custom = AiCoreConfig.defaults()
                .withUiMode(AiCoreConfig.UiMode.ADVANCED)
                .withAutonomyEnabled(false)
                .withBackgroundAutonomy(true)
                .withOpenScreenAutonomy(false)
                .withBaritoneAllowSprint(false)
                .withBaritoneSprintAscends(true)
                .withBaritoneSprintInWater(true)
                .withBaritoneSprintJumping(true)
                .withSurvivalGuardEnabled(false)
                .withAutoEatEnabled(false)
                .withAutoEatFoodThreshold(16)
                .withLowHealthRetreatThreshold(10)
                .withLowAirThreshold(180)
                .withProtectCriticalTool(false)
                .withEatTimeoutTicks(90)
                .withHudEnabled(false)
                .withHudPosition(AiCoreConfig.HudPosition.BOTTOM_RIGHT)
                .withHudDetailed(true)
                .withHudBackgroundOpacity(40);

        custom.save(dir, NOPLogger.NOP_LOGGER);
        var reloaded = AiCoreConfig.load(dir, NOPLogger.NOP_LOGGER);
        assertEquals(AiCoreConfig.LoadStatus.LOADED_CLEAN, reloaded.status());
        assertEquals(custom, reloaded.config());
        assertTrue(reloaded.recoveredKeys().isEmpty());
        assertEquals(new C4ExecutionSettings(true, false), C4ExecutionSettings.load(dir, NOPLogger.NOP_LOGGER));
    }

    @Test
    void legacyV1ConfigMigratesPreservingIndependentToggles(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve(AiCoreConfig.FILE_NAME),
                "backgroundAutonomy=true\nopenScreenAutonomy=false\n", StandardCharsets.UTF_8);

        var loaded = AiCoreConfig.loadAndRecover(dir, NOPLogger.NOP_LOGGER);
        assertEquals(AiCoreConfig.LoadStatus.MIGRATED_LEGACY, loaded.status());
        assertEquals(1, loaded.sourceVersion());
        assertTrue(loaded.config().backgroundAutonomy());
        assertFalse(loaded.config().openScreenAutonomy());
        assertTrue(loaded.config().autonomyEnabled());
        assertTrue(loaded.config().survivalGuardEnabled());
        assertEquals(AiCoreConfig.UiMode.SIMPLE, loaded.config().uiMode());

        // Subsequent load must be clean v2 without further migration.
        var after = AiCoreConfig.load(dir, NOPLogger.NOP_LOGGER);
        assertEquals(AiCoreConfig.LoadStatus.LOADED_CLEAN, after.status());
        assertEquals(AiCoreConfig.CURRENT_VERSION, after.sourceVersion());
        assertTrue(after.config().backgroundAutonomy());
        assertFalse(after.config().openScreenAutonomy());
    }

    @Test
    void invalidAndOutOfRangeValuesRecoverSafelyWithoutLosingValidKeys(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve(AiCoreConfig.FILE_NAME), """
                configVersion=99
                uiMode=INVALID_MODE
                autonomyEnabled=maybe
                backgroundAutonomy=true
                openScreenAutonomy=false
                baritone.allowSprint=notabool
                survivalGuard.autoEatFoodThreshold=42
                survivalGuard.lowHealthRetreatThreshold=-5
                survivalGuard.lowAirThreshold=abc
                survivalGuard.eatTimeoutTicks=999
                hud.position=CENTER
                hud.backgroundOpacity=150
                """, StandardCharsets.UTF_8);

        var loaded = AiCoreConfig.loadAndRecover(dir, NOPLogger.NOP_LOGGER);
        assertEquals(AiCoreConfig.LoadStatus.RECOVERED_INVALID_VALUES, loaded.status());
        assertTrue(loaded.recoveredKeys().containsAll(List.of(
                "configVersion", "uiMode", "autonomyEnabled", "baritone.allowSprint",
                "survivalGuard.autoEatFoodThreshold", "survivalGuard.lowHealthRetreatThreshold",
                "survivalGuard.lowAirThreshold", "survivalGuard.eatTimeoutTicks",
                "hud.position", "hud.backgroundOpacity")));

        AiCoreConfig cfg = loaded.config();
        // Valid sibling values preserved:
        assertTrue(cfg.backgroundAutonomy());
        assertFalse(cfg.openScreenAutonomy());
        // Invalid values safely defaulted / clamped:
        assertEquals(AiCoreConfig.UiMode.SIMPLE, cfg.uiMode());
        assertTrue(cfg.autonomyEnabled());
        assertTrue(cfg.baritoneAllowSprint());
        assertEquals(AiCoreConfig.MAX_EAT_FOOD_THRESHOLD, cfg.autoEatFoodThreshold());
        assertEquals(AiCoreConfig.MIN_LOW_HEALTH_THRESHOLD, cfg.lowHealthRetreatThreshold());
        assertEquals(AiCoreConfig.DEFAULT_LOW_AIR_THRESHOLD, cfg.lowAirThreshold());
        assertEquals(AiCoreConfig.MAX_EAT_TIMEOUT_TICKS, cfg.eatTimeoutTicks());
        assertEquals(AiCoreConfig.HudPosition.TOP_LEFT, cfg.hudPosition());
        assertEquals(AiCoreConfig.MAX_HUD_OPACITY, cfg.hudBackgroundOpacity());

        // Persisted repaired file now loads cleanly.
        assertEquals(AiCoreConfig.LoadStatus.LOADED_CLEAN, AiCoreConfig.load(dir, NOPLogger.NOP_LOGGER).status());
    }

    @Test
    void lowAirThresholdAbove150RecoversTo150AndReportsRecoveredKey(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve(AiCoreConfig.FILE_NAME),
                "configVersion=2\nsurvivalGuard.lowAirThreshold=200\n", StandardCharsets.UTF_8);

        var loaded = AiCoreConfig.loadAndRecover(dir, NOPLogger.NOP_LOGGER);
        assertEquals(AiCoreConfig.LoadStatus.RECOVERED_INVALID_VALUES, loaded.status());
        assertTrue(loaded.recoveredKeys().contains("survivalGuard.lowAirThreshold"));
        assertEquals(150, loaded.config().lowAirThreshold());
        assertEquals(150, loaded.config().survivalPolicy().lowAirThreshold());
    }

    @Test
    void systemPropertyOverridesDoNotLeakIntoPersistedConfig(@TempDir Path dir) throws IOException {
        Path file = dir.resolve(AiCoreConfig.FILE_NAME);
        Files.writeString(file, "backgroundAutonomy=false\nopenScreenAutonomy=true\n", StandardCharsets.UTF_8);
        System.setProperty(C4ExecutionSettings.BACKGROUND_PROPERTY, "true");
        try {
            var loaded = AiCoreConfig.loadAndRecover(dir, NOPLogger.NOP_LOGGER);
            assertEquals(AiCoreConfig.LoadStatus.MIGRATED_LEGACY, loaded.status());
            assertTrue(loaded.config().backgroundAutonomy());
            assertFalse(loaded.fileConfig().backgroundAutonomy());
            assertTrue(loaded.backgroundForced());
            assertFalse(loaded.openScreenForced());

            String persisted = Files.readString(file, StandardCharsets.UTF_8);
            assertTrue(persisted.contains("backgroundAutonomy=false"),
                    "Forced JVM override must not be written to disk: " + persisted);
            assertFalse(persisted.contains("backgroundAutonomy=true"));
        } finally {
            System.clearProperty(C4ExecutionSettings.BACKGROUND_PROPERTY);
        }
    }

    @Test
    void corruptPropertiesFileIsBackedUpAndRecoveredToSafeDefaults(@TempDir Path dir) throws IOException {
        Path file = dir.resolve(AiCoreConfig.FILE_NAME);
        Files.writeString(file, "backgroundAutonomy=\\uZZZZ\n", StandardCharsets.UTF_8);

        var loaded = AiCoreConfig.loadAndRecover(dir, NOPLogger.NOP_LOGGER);
        assertEquals(AiCoreConfig.LoadStatus.RECOVERED_CORRUPT_FILE, loaded.status());
        assertEquals(AiCoreConfig.defaults(), loaded.config());
        assertNotNull(loaded.backupPath());
        assertTrue(Files.exists(loaded.backupPath()));
        assertTrue(Files.readString(loaded.backupPath(), StandardCharsets.UTF_8).contains("\\uZZZZ"));

        var reloaded = AiCoreConfig.load(dir, NOPLogger.NOP_LOGGER);
        assertEquals(AiCoreConfig.LoadStatus.LOADED_CLEAN, reloaded.status());
        assertEquals(AiCoreConfig.defaults(), reloaded.config());
    }

    @Test
    void autonomyToggleGatesReadinessBreakRetentionAndCommandAdmissionWithoutBlockingHumanInput() {
        var disabled = C4InputReadiness.sample(10L, true, false, false, true,
                () -> true, () -> false, () -> false, () -> true);
        assertTrue(disabled.humanInputReady(), "Human input readiness must stay available when autonomy is OFF");
        assertFalse(disabled.autonomousReady(), "Autonomous readiness must fail closed when autonomy is OFF");

        assertFalse(MinecraftAiCoreClient.shouldRetainC4Break(
                true, true, true, false, false, true, false, false, false, false, true));
        assertTrue(MinecraftAiCoreClient.shouldRetainC4Break(
                true, true, true, true, false, true, false, false, false, false, true));

        var autonomyFlag = new AtomicBoolean(false);
        var commands = new C4Commands(() -> null, NOPLogger.NOP_LOGGER);
        commands.configureGuiHooks(autonomyFlag::get, () -> { });
        var dummySnap = new StatusSnapshot("sess", 1L, ControlOwner.NONE, ControlManager.HumanHold.NONE,
                CoreEngine.Status.IDLE, true, false, true, 50L, false, false, false,
                StatusSnapshot.BaritoneStatus.INACTIVE, null, null, null, null, null, null,
                null, null, null, null, null);
        assertEquals("AUTONOMY_DISABLED", commands.queue(dummySnap, false, 16));
        autonomyFlag.set(true);
        assertNull(commands.queue(dummySnap, false, 16));
    }

    @Test
    void baritoneSprintSettingsApplySafelyAcrossNoneC4NativeAndGuardScopes() {
        var settings = new FakeBaritoneSettings();
        var scope = new BaritoneSettingsScope(settings);

        // 1. NONE scope: all four sprint flags apply immediately.
        scope.applyUserSprintSettings(new BaritoneSettingsScope.SprintSettings(false, true, true, true));
        assertFalse(settings.allowSprint);
        assertTrue(settings.sprintAscends);
        assertTrue(settings.sprintInWater);
        assertTrue(settings.sprintJumping);

        // 2. C4_NATIVE scope: safe profile clamps sprint tricks off, preserves allowSprint=false.
        assertTrue(scope.acquireForC4Native());
        assertFalse(settings.allowSprint);
        assertFalse(settings.sprintAscends);
        assertFalse(settings.sprintInWater);
        assertFalse(settings.sprintJumping);
        assertTrue(scope.verifyApplied());

        // Live GUI change mid-mission: allowSprint=true applies immediately, tricks stay clamped
        // during C4 safe-nav leg, verifyApplied stays true, and restore preserves new user choices!
        scope.applyUserSprintSettings(new BaritoneSettingsScope.SprintSettings(true, false, true, false));
        assertTrue(settings.allowSprint);
        assertFalse(settings.sprintAscends);
        assertFalse(settings.sprintInWater);
        assertFalse(settings.sprintJumping);
        assertTrue(scope.verifyApplied(), "Live allowSprint change must preserve C4 safe-nav verification");

        scope.restoreIfOwnedByC4();
        assertTrue(settings.allowSprint);
        assertFalse(settings.sprintAscends);
        assertTrue(settings.sprintInWater);
        assertFalse(settings.sprintJumping);

        // 3. GUARD scope: mutations are deferred until Guard releases control.
        scope.preemptForGuard();
        scope.applyUserSprintSettings(new BaritoneSettingsScope.SprintSettings(false, true, false, true));
        assertTrue(settings.allowSprint, "Active Guard rescue must not be mutated mid-rescue");
        assertTrue(settings.sprintInWater);

        scope.releaseGuard();
        assertFalse(settings.allowSprint, "Deferred sprint settings must apply on Guard release");
        assertTrue(settings.sprintAscends);
        assertFalse(settings.sprintInWater);
        assertTrue(settings.sprintJumping);
    }

    @Test
    void survivalGuardPolicyControlsAutoEatThresholdsAndCleanReleaseOnDisable() {
        var food = new AtomicInteger(14);
        var air = new AtomicInteger(300);
        var inLava = new AtomicBoolean(false);
        var submerged = new AtomicBoolean(false);
        var health = new AtomicReference<>(20.0f);
        var returnHome = new AtomicBoolean(false);
        var policyRef = new AtomicReference<>(SurvivalGuard.Policy.DEFAULT);

        var lastPlan = new AtomicReference<>(GuardPlan.SAFE);
        GuardPort port = (GuardPort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{GuardPort.class}, (p, m, args) -> switch (m.getName()) {
                    case "inventorySnapshot" -> Map.of();
                    case "hasUsablePickaxe", "isGuardSafetyRestored" -> true;
                    case "readSafety" -> new SafetyReading(true, inLava.get(), inLava.get(), air.get(), 300,
                            food.get(), true, true, returnHome.get(), true, false, true);
                    case "setGuardPlan" -> { lastPlan.set((GuardPlan) args[0]); yield null; }
                    default -> m.getReturnType() == boolean.class ? false : m.getReturnType() == int.class ? 0 : null;
                });
        BaritonePort baritone = (BaritonePort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{BaritonePort.class}, (p, m, args) ->
                        m.getReturnType() == boolean.class ? false : StatusSnapshot.BaritoneStatus.INACTIVE);

        var engine = new CoreEngine(port, baritone, id -> new BlockValidationPort.Block(false, 1.0f));
        var control = new ControlManager(engine, port);
        var guard = new SurvivalGuard(control, port,
                () -> new SurvivalGuard.Reading(port.readSafety(), inLava.get(), submerged.get(), health.get(), false),
                policyRef::get);

        // Default auto-eat threshold is 12; food=14 is safe.
        var r1 = guard.tick(engine::tick, false);
        assertEquals(GuardPlan.Action.NONE, r1.plan().action());
        assertEquals(ControlManager.Authority.NONE, control.owner());

        // Raise threshold to 16 -> triggers EAT_FOOD at food=14.
        policyRef.set(AiCoreConfig.defaults().withAutoEatFoodThreshold(16).survivalPolicy());
        var r2 = guard.tick(engine::tick, false);
        assertEquals(GuardPlan.Action.EAT_FOOD, r2.plan().action());
        assertEquals(ControlManager.Authority.GUARD, control.owner());

        // Disable SurvivalGuard interventions while Guard owns control -> releases cleanly on next tick!
        policyRef.set(AiCoreConfig.defaults().withSurvivalGuardEnabled(false).survivalPolicy());
        var r3 = guard.tick(engine::tick, false);
        assertEquals(GuardPlan.Action.NONE, r3.plan().action());
        assertEquals(ControlManager.Authority.NONE, control.owner());
        assertEquals(ControlManager.TransitionKind.GUARD_RELEASE, r3.transition().kind());

        // With interventions disabled, low food must NOT trigger EAT_FOOD,
        // while life-critical lava and drowning hazards MUST still acquire Guard!
        food.set(8);
        var rLowFoodDisabled = guard.tick(engine::tick, false);
        assertEquals(GuardPlan.Action.NONE, rLowFoodDisabled.plan().action());
        assertEquals(ControlManager.Authority.NONE, control.owner());

        inLava.set(true);
        var rLava = guard.tick(engine::tick, false);
        assertEquals(GuardPlan.Action.ESCAPE_LAVA, rLava.plan().action());
        assertEquals("LAVA_OR_FIRE", rLava.plan().reason());
        assertEquals(ControlManager.Authority.GUARD, control.owner());
        inLava.set(false);
        guard.tick(engine::tick, false);
        guard.tick(engine::tick, false);
        assertEquals(ControlManager.Authority.NONE, control.owner());

        submerged.set(true);
        air.set(80);
        var rAir = guard.tick(engine::tick, false);
        assertEquals(GuardPlan.Action.SEEK_AIR, rAir.plan().action());
        assertEquals(ControlManager.Authority.GUARD, control.owner());
        submerged.set(false);
        air.set(300);
        guard.tick(engine::tick, false);
        guard.tick(engine::tick, false);
        assertEquals(ControlManager.Authority.NONE, control.owner());
        food.set(14);

        // Explicit Return HOME still works even when automatic SurvivalGuard interventions are disabled!
        returnHome.set(true);
        var r4 = guard.tick(engine::tick, false);
        assertEquals(GuardPlan.Action.RETURN_HOME, r4.plan().action());
        assertEquals(ControlManager.Authority.GUARD, control.owner());
        returnHome.set(false);

        // Re-enable SurvivalGuard with Auto-Eat disabled: food=10 must NOT trigger EAT_FOOD,
        // while custom lowHealthRetreatThreshold=10 MUST trigger RETREAT at health=9!
        guard.tick(engine::tick, false);
        guard.tick(engine::tick, false);
        assertEquals(ControlManager.Authority.NONE, control.owner());
        food.set(10);
        policyRef.set(AiCoreConfig.defaults().withAutoEatEnabled(false).withLowHealthRetreatThreshold(10).survivalPolicy());
        var r5 = guard.tick(engine::tick, false);
        assertEquals(GuardPlan.Action.NONE, r5.plan().action());

        health.set(9.0f);
        var r6 = guard.tick(engine::tick, false);
        assertEquals(GuardPlan.Action.RETREAT, r6.plan().action());
        assertEquals("LOW_HEALTH", r6.plan().reason());
    }

    @Test
    void hudLinesReflectCompactDetailedHoldAndMissionProgress() {
        HudTestLanguage.withEnglish(this::assertHudLines);
    }

    @Test
    void hudUsesSelectedLanguageForProgressAndWarnings() {
        HudTestLanguage.withLanguage("ru_ru", () -> {
            assertEquals("AI Core [ВКЛ]  Управление: Игрок",
                    HudText.text("header", HudText.toggle(true), HudText.state(ControlOwner.HUMAN)));
            assertEquals(" (Мало воздуха)", HudText.reasonSuffix("LOW_AIR"));
            assertEquals("Еда [Охота] еда 2/16",
                    HudText.text("food", HudText.state("Hunting"), HudText.text("food_target.food"), 2, 16));
        });
    }

    private void assertHudLines() {
        var snap = new AiCoreGuiController.LiveSnapshot(
                true, ControlOwner.AGENT, ControlManager.HumanHold.NONE, 7L,
                CoreEngine.Status.RUNNING, CoreEngine.GuardMode.NONE, GuardPlan.Action.NONE, "NONE",
                false, false, false, true, true, true, true, true, false, "INTEGRATED_SERVER", false,
                true, true, true, true, "C4_NATIVE",
                "task-oak-1", "minecraft:oak_log", 9, 16, C4OakMission.Phase.MINING, null,
                false, null, 0, 9L, true, null, null, "NONE",
                "10, 64, -5", true, false, false, List.of("trace-1"), false, true, true, null, null);

        var compact = AiCoreHudOverlay.buildLines(AiCoreConfig.defaults().withHudDetailed(false), snap);
        assertTrue(compact.stream().anyMatch(l -> l.text().contains("AI Core [ON]")));
        assertTrue(compact.stream().anyMatch(l -> l.text().contains("9/16")));
        assertFalse(compact.stream().anyMatch(l -> l.text().contains("Epoch:")));

        var detailed = AiCoreHudOverlay.buildLines(AiCoreConfig.defaults().withHudDetailed(true), snap);
        assertTrue(detailed.stream().anyMatch(l -> l.text().contains("Epoch: 7")));
        assertTrue(detailed.stream().anyMatch(l -> l.text().contains("Scope: C4_NATIVE")));
        assertTrue(detailed.stream().anyMatch(l -> l.text().contains("Prot: ON")));
        assertTrue(detailed.stream().anyMatch(l -> l.text().contains("Home: 10, 64, -5 (safe)")));

        var goalSnap = new AiCoreGuiController.LiveSnapshot(
                true, ControlOwner.AGENT, ControlManager.HumanHold.NONE, 8L,
                CoreEngine.Status.RUNNING, CoreEngine.GuardMode.NONE, GuardPlan.Action.NONE, "NONE",
                false, false, false, true, true, true, true, true, false, "INTEGRATED_SERVER", false,
                true, true, true, true, "C4_NATIVE",
                "goal-1", null, 0, 1, C4OakMission.Phase.IDLE, null,
                false, null, 0, 0L, true, null, null, "NONE",
                "10, 64, -5", true, false, false, List.of(), false, true, true,
                "Goal stone_pickaxe 0/1 [2/5 CRAFT_2X2]", "Know: T=1 F=0 S=0 Z=1");
        assertEquals("Goal stone_pickaxe 0/1 [2/5 CRAFT_2X2]", goalSnap.missionSummary());
        var goalLines = AiCoreHudOverlay.buildLines(AiCoreConfig.defaults().withHudDetailed(false), goalSnap);
        assertTrue(goalLines.stream().anyMatch(l -> l.text().contains("Goal stone_pickaxe 0/1 [2/5 CRAFT_2X2]")));
    }
}
