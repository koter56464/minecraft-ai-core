package dev.mcaicore.fabric;

import dev.mcaicore.BaritonePort;
import dev.mcaicore.BlockValidationPort;
import dev.mcaicore.ControlManager;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.GuardPlan;
import dev.mcaicore.GuardPort;
import dev.mcaicore.SafetyReading;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.SurvivalGuard;
import dev.mcaicore.autonomy.FoodPolicy;
import dev.mcaicore.autonomy.HostileThreatPolicy;
import dev.mcaicore.autonomy.ProtectionPolicy;
import dev.mcaicore.autonomy.RecipeCatalog;
import dev.mcaicore.autonomy.ResourceDependencyPlanner;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.PlanStep;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.StepKind;
import dev.mcaicore.autonomy.UniversalGoalMission;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

import static org.junit.jupiter.api.Assertions.*;

final class AutonomyCapabilitiesTest {

    // ------------------------------------------------------------------ Planner

    @Test
    void plannerBuildsCompleteStonePickaxeChainFromEmptyInventoryWithSurplusReuse() {
        var planner = new ResourceDependencyPlanner();
        var plan = planner.plan("stone_pickaxe", 1, Map.of(), false);
        assertTrue(plan.ok(), "Expected valid stone_pickaxe plan: " + plan.failureReason());
        assertEquals("minecraft:stone_pickaxe", plan.targetItem());
        assertFalse(plan.steps().isEmpty());

        // Must gather oak_log, craft planks, craft sticks & crafting_table, ensure table,
        // craft wooden_pickaxe (tool prerequisite!), gather cobblestone, and craft stone_pickaxe.
        List<String> outputs = plan.steps().stream().map(s -> s.kind() + ":" + s.outputItem()).toList();
        assertTrue(outputs.contains("GATHER_BLOCK:minecraft:oak_log"), "steps=" + outputs);
        assertTrue(outputs.contains("CRAFT_2X2:minecraft:oak_planks"), "steps=" + outputs);
        assertTrue(outputs.contains("CRAFT_2X2:minecraft:crafting_table"), "steps=" + outputs);
        assertTrue(outputs.contains("ENSURE_CRAFTING_TABLE:minecraft:crafting_table"), "steps=" + outputs);
        assertTrue(outputs.contains("CRAFT_3X3:minecraft:wooden_pickaxe"), "steps=" + outputs);
        assertTrue(outputs.contains("GATHER_BLOCK:minecraft:cobblestone"), "steps=" + outputs);
        assertEquals("CRAFT_3X3:minecraft:stone_pickaxe", outputs.getLast());

        // Ordering: wooden_pickaxe must precede cobblestone gathering, which precedes stone_pickaxe.
        int woodPickIdx = outputs.indexOf("CRAFT_3X3:minecraft:wooden_pickaxe");
        int cobbleIdx = outputs.indexOf("GATHER_BLOCK:minecraft:cobblestone");
        int stonePickIdx = outputs.indexOf("CRAFT_3X3:minecraft:stone_pickaxe");
        assertTrue(woodPickIdx < cobbleIdx && cobbleIdx < stonePickIdx, "Bad order: " + outputs);

        // Surplus plank reuse: total oak_log gathered should be 3 logs (=12 planks, enough for table 4 +
        // 4 sticks 2 + wooden_pickaxe 3 = 9 planks with surplus sticks reused for stone_pickaxe!).
        int totalLogs = plan.steps().stream()
                .filter(s -> s.kind() == StepKind.GATHER_BLOCK && "minecraft:oak_log".equals(s.outputItem()))
                .mapToInt(PlanStep::targetAmount).sum();
        assertEquals(3, totalLogs, "Surplus plank/stick accounting should require only 3 logs, steps=" + plan.steps());
    }

    @Test
    void plannerAddsFurnaceAndOrderedDiamondPrerequisites() {
        var plan = new ResourceDependencyPlanner().plan("diamond_pickaxe", 1, Map.of(), false);
        assertTrue(plan.ok(), plan.failureReason());
        var steps = plan.steps().stream().map(PlanStep::summary).toList();
        int stone = steps.indexOf("Craft(3x3) 1x stone_pickaxe");
        int ironOre = steps.indexOf("Gather 3x raw_iron");
        int furnace = steps.indexOf("Ensure furnace");
        int smelt = steps.indexOf("Smelt 3x iron_ingot");
        int iron = steps.indexOf("Craft(3x3) 1x iron_pickaxe");
        int diamondOre = steps.indexOf("Gather 3x diamond");
        assertTrue(stone >= 0 && stone < ironOre && furnace >= 0 && furnace < smelt && ironOre < smelt
                && smelt < iron && iron < diamondOre && diamondOre < steps.size() - 1, steps.toString());
        assertEquals("Craft(3x3) 1x diamond_pickaxe", steps.getLast());

        var equipped = new ResourceDependencyPlanner().plan("diamond_pickaxe", 1,
                Map.of("iron_pickaxe", 1, "stick", 2), true);
        assertEquals(List.of(StepKind.GATHER_BLOCK, StepKind.CRAFT_3X3),
                equipped.steps().stream().map(PlanStep::kind).toList());

        var birch = new ResourceDependencyPlanner().plan("diamond_pickaxe", 1, Map.of(), false,
                source -> !source.isTreeLog() || source.itemId().equals("minecraft:birch_log"));
        assertTrue(birch.ok(), birch.failureReason());
        assertTrue(birch.steps().stream().anyMatch(step -> step.outputItem().equals("minecraft:birch_log")));
    }

    @Test
    void plannerPrunesOwnedMaterialsAndNearbyCraftingTable() {
        var planner = new ResourceDependencyPlanner();
        // Already owns cobblestone x3, stick x2, and has a nearby crafting table.
        var plan = planner.plan("minecraft:stone_pickaxe", 1,
                Map.of("minecraft:cobblestone", 3, "minecraft:stick", 2), true);
        assertTrue(plan.ok());
        assertEquals(1, plan.steps().size());
        assertEquals(StepKind.CRAFT_3X3, plan.steps().getFirst().kind());
        assertEquals("minecraft:stone_pickaxe", plan.steps().getFirst().outputItem());

        // Already satisfied goal returns empty plan.
        var satisfied = planner.plan("stone_pickaxe", 1, Map.of("minecraft:stone_pickaxe", 1), false);
        assertTrue(satisfied.ok());
        assertTrue(satisfied.steps().isEmpty());
    }

    @Test
    void plannerSupportsCommonUtilityRecipesAndFailsClosedOnUnknownItems() {
        var planner = new ResourceDependencyPlanner();
        var torchPlan = planner.plan("torch", 4, Map.of("minecraft:coal", 1, "minecraft:oak_planks", 2), false);
        assertTrue(torchPlan.ok());
        assertEquals("minecraft:torch", torchPlan.steps().getLast().outputItem());

        var chestPlan = planner.plan("chest", 1, Map.of("minecraft:oak_log", 3), false);
        assertTrue(chestPlan.ok());
        assertTrue(chestPlan.steps().stream().anyMatch(s -> s.kind() == StepKind.ENSURE_CRAFTING_TABLE));

        var unknown = planner.plan("minecraft:nether_star", 1, Map.of(), false);
        assertFalse(unknown.ok());
        assertNotNull(unknown.failureReason());
        assertFalse(unknown.failureReason().isBlank());

        var badCount = planner.plan("oak_planks", 0, Map.of(), false);
        assertFalse(badCount.ok());
    }

    // ------------------------------------------------------------------ Protection

    @Test
    void protectionPolicyProtectsVillagesStructuresPortalsAndBeehivesWithoutBlockingWilderness() {
        assertFalse(ProtectionPolicy.evaluate(ProtectionPolicy.Observation.NATURAL).protectedCell());

        var portal = ProtectionPolicy.evaluate(new ProtectionPolicy.Observation(
                true, false, false, 0, 0, 0, 0, 0, 0, 0));
        assertTrue(portal.protectedCell());
        assertEquals("PORTAL_CELL", portal.reason());

        var userZone = ProtectionPolicy.evaluate(new ProtectionPolicy.Observation(
                false, true, false, 0, 0, 0, 0, 0, 0, 0));
        assertTrue(userZone.protectedCell());
        assertEquals("USER_PROTECTED_ZONE", userZone.reason());

        var beehive = ProtectionPolicy.evaluate(new ProtectionPolicy.Observation(
                false, false, true, 0, 0, 0, 0, 0, 0, 0));
        assertTrue(beehive.protectedCell());
        assertEquals("BEEHIVE_PROTECTED", beehive.reason());

        var village = ProtectionPolicy.evaluate(new ProtectionPolicy.Observation(
                false, false, false, 1, 0, 0, 0, 0, 0, 0));
        assertTrue(village.protectedCell());
        assertEquals("VILLAGE_ENTITY_NEARBY", village.reason());

        var chest = ProtectionPolicy.evaluate(new ProtectionPolicy.Observation(
                false, false, false, 0, 1, 0, 0, 0, 0, 0));
        assertTrue(chest.protectedCell());
        assertEquals("STORAGE_CONTAINER_NEARBY", chest.reason());

        var houseCluster = ProtectionPolicy.evaluate(new ProtectionPolicy.Observation(
                false, false, false, 0, 0, 0, 0, 2, 2, 1));
        assertTrue(houseCluster.protectedCell());
        assertEquals("MAN_MADE_STRUCTURE_CLUSTER", houseCluster.reason());

        // Single stray torch or plank below threshold should not falsely protect natural forest.
        var stray = ProtectionPolicy.evaluate(new ProtectionPolicy.Observation(
                false, false, false, 0, 0, 0, 0, 0, 1, 1));
        assertFalse(stray.protectedCell());
    }

    // ------------------------------------------------------------------ Food Policy

    @Test
    void foodPolicyPrefersCleanFoodSwapsFromMainInventoryAndAvoidsHarmfulUnlessStarving() {
        var candidates = List.of(
                new FoodPolicy.FoodCandidate(0, true, "minecraft:rotten_flesh", 4, 0.8f, true),
                new FoodPolicy.FoodCandidate(1, true, "minecraft:golden_apple", 4, 9.6f, false),
                new FoodPolicy.FoodCandidate(14, false, "minecraft:cooked_beef", 8, 12.8f, false)
        );
        var chosen = FoodPolicy.selectBestFood(candidates, 10);
        assertTrue(chosen.found());
        assertEquals(14, chosen.slot());
        assertFalse(chosen.inHotbar());
        assertEquals("INVENTORY_CLEAN_FOOD_SWAP", chosen.reason());

        // If only rotten flesh is present and hunger is 10 (not starving), refuse to eat it.
        var onlyRotten = List.of(new FoodPolicy.FoodCandidate(0, true, "minecraft:rotten_flesh", 4, 0.8f, true));
        assertFalse(FoodPolicy.selectBestFood(onlyRotten, 10).found());

        // Emergency starvation (food <= 4): allow harmful food as last resort.
        var emergency = FoodPolicy.selectBestFood(onlyRotten, 4);
        assertTrue(emergency.found());
        assertTrue(emergency.emergencyFallback());
        assertEquals(0, emergency.slot());

        // Clean hotbar food beats main-inventory food without unnecessary swap.
        var hotbarBread = List.of(
                new FoodPolicy.FoodCandidate(2, true, "minecraft:bread", 5, 6.0f, false),
                new FoodPolicy.FoodCandidate(15, false, "minecraft:apple", 4, 2.4f, false));
        var best = FoodPolicy.selectBestFood(hotbarBread, 10);
        assertTrue(best.found());
        assertEquals(2, best.slot());
        assertTrue(best.inHotbar());
    }

    // ------------------------------------------------------------------ Hostile Threat & SurvivalGuard

    @Test
    void hostileThreatPolicyAndSurvivalGuardRetreatForImminentCreeperAndCloseHostile() {
        var ignitedCreeper = HostileThreatPolicy.evaluate(20.0f, List.of(
                new HostileThreatPolicy.HostileObservation("minecraft:creeper", 16.0, true, true, true)));
        assertTrue(ignitedCreeper.imminentThreat());
        assertEquals("CREEPER_IMMINENT", ignitedCreeper.reason());

        var closeZombieNoLos = HostileThreatPolicy.evaluate(20.0f, List.of(
                new HostileThreatPolicy.HostileObservation("minecraft:zombie", 9.0, false, false, false)));
        assertFalse(closeZombieNoLos.imminentThreat());

        var closeZombieLos = HostileThreatPolicy.evaluate(20.0f, List.of(
                new HostileThreatPolicy.HostileObservation("minecraft:zombie", 9.0, false, false, true)));
        assertTrue(closeZombieLos.imminentThreat());
        assertEquals("HOSTILE_PROXIMITY", closeZombieLos.reason());

        // Verify SurvivalGuard integration with hostileThreatRetreat policy toggle.
        var hostileImminent = new AtomicBoolean(true);
        var policyRef = new AtomicReference<>(AiCoreConfig.defaults().survivalPolicy());
        GuardPort port = (GuardPort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{GuardPort.class}, (p, m, args) -> switch (m.getName()) {
                    case "inventorySnapshot" -> Map.of();
                    case "hasUsablePickaxe", "isGuardSafetyRestored" -> true;
                    case "readSafety" -> new SafetyReading(true, false, false, 300, 300,
                            20, true, true, false, true, false, true);
                    default -> m.getReturnType() == boolean.class ? false : m.getReturnType() == int.class ? 0 : null;
                });
        BaritonePort baritone = (BaritonePort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{BaritonePort.class}, (p, m, args) ->
                        m.getReturnType() == boolean.class ? false : StatusSnapshot.BaritoneStatus.INACTIVE);

        var engine = new CoreEngine(port, baritone, id -> new BlockValidationPort.Block(false, 1.0f));
        var control = new ControlManager(engine, port);
        var guard = new SurvivalGuard(control, port,
                () -> new SurvivalGuard.Reading(port.readSafety(), false, false, 20.0f, false, hostileImminent.get()),
                policyRef::get);

        var r1 = guard.tick(engine::tick, false);
        assertEquals(GuardPlan.Action.RETREAT, r1.plan().action());
        assertEquals("HOSTILE_THREAT", r1.plan().reason());
        assertEquals(ControlManager.Authority.GUARD, control.owner());

        // Disabling hostileThreatRetreat releases Guard cleanly after the recovery hysteresis window.
        policyRef.set(AiCoreConfig.defaults().withHostileThreatRetreat(false).survivalPolicy());
        var r2 = guard.tick(engine::tick, false);
        assertEquals(GuardPlan.Action.NONE, r2.plan().action());
        var r3 = guard.tick(engine::tick, false);
        assertEquals(GuardPlan.Action.NONE, r3.plan().action());
        assertEquals(ControlManager.Authority.NONE, control.owner());
    }

    // ------------------------------------------------------------------ WorldKnowledgeStore & Config

    @Test
    void worldKnowledgePersistsReloadsEvictsStaleTablesAndRecoversCorruptFiles(@TempDir Path dir) throws IOException {
        var store = new WorldKnowledgeStore(dir, "Test World / #1", NOPLogger.NOP_LOGGER);
        var tableA = new BlockPos(10, 64, 10);
        var tableB = new BlockPos(20, 64, 20);
        store.rememberCraftingTable("minecraft:overworld", tableA);
        store.rememberCraftingTable("minecraft:overworld", tableB);
        store.rememberFurnace("minecraft:overworld", new BlockPos(12, 64, 10));
        store.rememberStorage("minecraft:overworld", new BlockPos(14, 64, 10));
        store.addProtectedZone(new WorldKnowledgeStore.ProtectedZone(
                "minecraft:overworld", new BlockPos(0, 64, 0), 10, "HOME_BASE"));
        store.save();

        var reloaded = new WorldKnowledgeStore(dir, "Test World / #1", NOPLogger.NOP_LOGGER);
        assertEquals(2, reloaded.summary().craftingTables());
        assertEquals(1, reloaded.summary().furnaces());
        assertEquals(1, reloaded.summary().storages());
        assertEquals(1, reloaded.summary().protectedZones());
        assertTrue(reloaded.isInsideProtectedZone("minecraft:overworld", new BlockPos(5, 65, 5)));
        assertFalse(reloaded.isInsideProtectedZone("minecraft:overworld", new BlockPos(25, 65, 25)));
        assertFalse(reloaded.isInsideProtectedZone("minecraft:the_nether", new BlockPos(5, 65, 5)));

        // Revalidation evicts stale tableA (no longer a table) and returns valid tableB.
        BlockPos found = reloaded.findNearestValidCraftingTable("minecraft:overworld",
                new BlockPos(11, 64, 10), 20, pos -> true, pos -> pos.equals(tableB));
        assertEquals(tableB, found);
        assertEquals(1, reloaded.summary().craftingTables());

        // Malformed file recovers safely to empty store without throwing.
        Path corrupt = dir.resolve("mcaicore-knowledge").resolve("corrupt_world.properties");
        Files.writeString(corrupt, "table.0=\\uZZZZ\n", StandardCharsets.UTF_8);
        var fresh = new WorldKnowledgeStore(dir, "corrupt_world", NOPLogger.NOP_LOGGER);
        assertEquals(0, fresh.summary().craftingTables());
    }

    @Test
    void configPersistsNewProtectionAndHostileRetreatToggles(@TempDir Path dir) throws IOException {
        var custom = AiCoreConfig.defaults()
                .withHostileThreatRetreat(false)
                .withProtectStructures(false);
        custom.save(dir, NOPLogger.NOP_LOGGER);
        var reloaded = AiCoreConfig.load(dir, NOPLogger.NOP_LOGGER);
        assertEquals(AiCoreConfig.LoadStatus.LOADED_CLEAN, reloaded.status());
        assertFalse(reloaded.config().hostileThreatRetreat());
        assertFalse(reloaded.config().protectStructures());
        assertFalse(reloaded.config().survivalPolicy().hostileThreatRetreat());

        var parsed = C3DevCommands.parseGoalArgs("stone_pickaxe 2 32");
        assertEquals("stone_pickaxe", parsed.itemId());
        assertEquals(2, parsed.count());
        assertEquals(32, parsed.radius());
        assertThrows(IllegalArgumentException.class, () -> C3DevCommands.parseGoalArgs(""));
        assertThrows(IllegalArgumentException.class, () -> C3DevCommands.parseGoalArgs("stone_pickaxe 0"));
    }

    // ------------------------------------------------------------------ UniversalGoalMission lifecycle

    @Test
    void universalGoalMissionCompletesMultiStepGoalReplansAndRespectsHumanOverride() {
        Map<String, Integer> inv = new HashMap<>();
        GuardPort port = (GuardPort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{GuardPort.class}, (p, m, args) -> switch (m.getName()) {
                    case "inventorySnapshot" -> Map.copyOf(inv);
                    case "hasUsablePickaxe" -> false; // Verify UniversalGoal works even without pickaxe!
                    case "isGuardSafetyRestored" -> true;
                    case "readSafety" -> new SafetyReading(true, false, false, 300, 300,
                            20, true, true, false, true, false, true);
                    default -> m.getReturnType() == boolean.class ? false : m.getReturnType() == int.class ? 0 : null;
                });
        BaritonePort baritone = (BaritonePort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{BaritonePort.class}, (p, m, args) ->
                        m.getReturnType() == boolean.class ? false : StatusSnapshot.BaritoneStatus.INACTIVE);

        var engine = new CoreEngine(port, baritone, id -> new BlockValidationPort.Block(false, 1.0f));
        var control = new ControlManager(engine, port);
        for (int t = 0; t < CoreEngine.SETTLE_TICKS + 2; t++) {
            engine.observeWorldTick("sess-1", new CoreEngine.WorldTick(
                    true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
            engine.tick();
        }

        List<String> executedSteps = new ArrayList<>();
        AtomicInteger replanOnce = new AtomicInteger(1);
        UniversalGoalMission.Actuator fakeActuator = new UniversalGoalMission.Actuator() {
            @Override public Map<String, Integer> inventorySnapshot() { return Map.copyOf(inv); }
            @Override public boolean hasNearbyCraftingTable() { return false; }
            @Override public void beginStep(PlanStep step, int radius, long tick) {
                executedSteps.add(step.kind() + ":" + step.outputItem());
            }
            @Override public StepTickResult tickStep(PlanStep step, long tick) {
                if (step.kind() == StepKind.CRAFT_2X2 && replanOnce.getAndDecrement() > 0) {
                    return StepTickResult.replan("SIMULATED_WORLD_CHANGE");
                }
                if (step.kind() == StepKind.GATHER_BLOCK) {
                    inv.merge(step.outputItem(), step.targetAmount(), Integer::sum);
                } else if (step.kind() == StepKind.CRAFT_2X2) {
                    inv.merge(step.outputItem(), step.targetAmount(), Integer::sum);
                }
                return StepTickResult.COMPLETED;
            }
            @Override public void pause() { }
            @Override public void stop() { }
        };

        var mission = new UniversalGoalMission(engine, fakeActuator, msg -> { });
        var snap = engine.statusSnapshot();
        assertTrue(mission.start(snap.sessionId(), snap.controlEpoch(), "oak_planks", 4, 16));
        assertTrue(mission.active());

        for (int t = 0; t < 15 && mission.active(); t++) {
            engine.observeWorldTick("sess-1", new CoreEngine.WorldTick(
                    true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
            mission.tick();
        }
        assertEquals(UniversalGoalMission.Phase.SUCCEEDED, mission.state().phase());
        assertEquals(4, inv.getOrDefault("minecraft:oak_planks", 0));
        assertTrue(executedSteps.contains("GATHER_BLOCK:minecraft:oak_log"));
        assertTrue(executedSteps.contains("CRAFT_2X2:minecraft:oak_planks"));

        // Second mission interrupted by Human Priority must cancel fail-closed and never auto-resume on F9!
        inv.clear();
        // Settle ticks after previous completion
        for (int t = 0; t < CoreEngine.SETTLE_TICKS + 2; t++) {
            engine.observeWorldTick("sess-1", new CoreEngine.WorldTick(
                    true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
            engine.tick();
        }
        var snap2 = engine.statusSnapshot();
        UniversalGoalMission.Actuator endlessActuator = new UniversalGoalMission.Actuator() {
            @Override public Map<String, Integer> inventorySnapshot() { return Map.copyOf(inv); }
            @Override public boolean hasNearbyCraftingTable() { return false; }
            @Override public void beginStep(PlanStep step, int radius, long tick) { }
            @Override public StepTickResult tickStep(PlanStep step, long tick) { return StepTickResult.RUNNING; }
            @Override public void pause() { }
            @Override public void stop() { }
        };
        var feedback2 = new ArrayList<String>();
        var mission2 = new UniversalGoalMission(engine, endlessActuator, feedback2::add);
        assertTrue(mission2.start(snap2.sessionId(), snap2.controlEpoch(), "oak_planks", 4, 16),
                "mission2 rejected: " + feedback2 + " snap=" + snap2);
        assertTrue(mission2.active());

        // Human emergency stop revokes control.
        control.humanStop("TEST_F8");
        mission2.tick();
        assertFalse(mission2.active());
        assertEquals(UniversalGoalMission.Phase.CANCELLED, mission2.state().phase());

        // Releasing F9 must NOT auto-resume the cancelled mission.
        control.humanRelease("TEST_F9");
        mission2.tick();
        assertFalse(mission2.active());
    }

    @Test
    void suspendedGoalPreservesPlanAndExplicitGoalReleaseFollowsManualInput() {
        GuardPort port = (GuardPort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{GuardPort.class}, (p, m, args) -> switch (m.getName()) {
                    case "inventorySnapshot" -> Map.of();
                    case "hasUsablePickaxe", "isGuardSafetyRestored" -> true;
                    case "readSafety" -> new SafetyReading(true, false, false, 300, 300,
                            20, true, true, false, true, false, true);
                    default -> m.getReturnType() == boolean.class ? false : m.getReturnType() == int.class ? 0 : null;
                });
        BaritonePort baritone = (BaritonePort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{BaritonePort.class}, (p, m, args) ->
                        m.getReturnType() == boolean.class ? false : StatusSnapshot.BaritoneStatus.INACTIVE);
        var engine = new CoreEngine(port, baritone, id -> new BlockValidationPort.Block(false, 1.0f));
        var control = new ControlManager(engine, port);
        for (int t = 0; t < CoreEngine.SETTLE_TICKS + 2; t++) {
            engine.observeWorldTick("sess-rec", new CoreEngine.WorldTick(
                    true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
            engine.tick();
        }
        var stopCount = new AtomicInteger();
        var beginStepCount = new AtomicInteger();
        UniversalGoalMission.Actuator actuator = new UniversalGoalMission.Actuator() {
            @Override public Map<String, Integer> inventorySnapshot() { return Map.of(); }
            @Override public boolean hasNearbyCraftingTable() { return false; }
            @Override public void beginStep(PlanStep step, int radius, long tick) { beginStepCount.incrementAndGet(); }
            @Override public StepTickResult tickStep(PlanStep step, long tick) { return StepTickResult.RUNNING; }
            @Override public void pause() { }
            @Override public void stop() { stopCount.incrementAndGet(); }
        };
        var feedback = new ArrayList<String>();
        var mission = new UniversalGoalMission(engine, actuator, feedback::add);
        var snap = engine.statusSnapshot();
        assertTrue(mission.start(snap.sessionId(), snap.controlEpoch(), "oak_planks", 4, 16));
        for (int t = 0; t < 3; t++) {
            engine.observeWorldTick("sess-rec", new CoreEngine.WorldTick(
                    true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
            engine.tick();
            mission.tick();
        }
        assertEquals(1, beginStepCount.get());
        int stepBeforeSuspend = mission.state().stepIndex();

        // Survival suspension preserves steps and resumes without calling actuator.stop() or re-beginning step.
        String taskId = engine.statusSnapshot().activeTaskId();
        engine.stopExternalTask(snap.sessionId(), engine.statusSnapshot().controlEpoch(), "stop-surv", taskId, "SURVIVAL_FOOD_PREEMPT");
        mission.suspendForSurvival(taskId, "SURVIVAL_FOOD_PREEMPT");
        assertTrue(mission.suspended());
        for (int t = 0; t < 30 && mission.suspended(); t++) {
            engine.observeWorldTick("sess-rec", new CoreEngine.WorldTick(
                    true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
            engine.tick();
            mission.tick();
        }
        assertEquals(UniversalGoalMission.Phase.EXECUTING, mission.state().phase());
        assertEquals(stepBeforeSuspend, mission.state().stepIndex());
        assertEquals(0, stopCount.get());
        assertEquals(1, beginStepCount.get());

        // HUMAN_MANUAL_INPUT latches CANCELLED; releasing CANCELLED for an explicit goal command succeeds,
        // whereas EMERGENCY_STOP remains blocked.
        control.onHumanInput(true, false);
        mission.tick();
        assertEquals(ControlManager.Authority.HUMAN, control.owner());
        assertEquals(ControlManager.HumanHold.CANCELLED, engine.statusSnapshot().hold());

        var release = control.humanRelease("EXPLICIT_GOAL_COMMAND");
        assertEquals(ControlManager.TransitionKind.HUMAN_RELEASE, release.kind());
        for (int t = 0; t < CoreEngine.SETTLE_TICKS + 2; t++) {
            engine.observeWorldTick("sess-rec", new CoreEngine.WorldTick(
                    true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
            engine.tick();
        }
        var snapAfter = engine.statusSnapshot();
        assertTrue(mission.start(snapAfter.sessionId(), snapAfter.controlEpoch(), "oak_planks", 4, 16),
                "Expected start after explicit release, got: " + feedback);
    }
}
