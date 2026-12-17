package dev.mcaicore;

import dev.mcaicore.autonomy.FoodChainPolicy;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.PlanStep;
import dev.mcaicore.autonomy.UniversalGoalMission;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class GoalProofContractTest {
    private static final String COAL = "minecraft:coal";
    private static final String PLANKS = "minecraft:oak_planks";
    private static final String COBBLE = "minecraft:cobblestone";

    @Test void provisionUnderLeaseCannotManufactureOutputOrBypassProof() {
        var f = new Fixture(true);
        f.provision = true;
        f.start("diamond", 1);
        assertEquals(0, f.steps);
        f.inventory.put("minecraft:diamond", 1);
        f.tick(4);
        assertEquals(Phase.FAILED, f.phase());
        assertEquals("TARGET_POSSESSION_WITHOUT_ACQUISITION_PROOF", f.mission.state().reason());
        assertEquals(0, f.receipts);
        assertNull(f.snapshot().activeTaskId());
    }

    @Test void exhaustedApproachBudgetReplacesStoneEvenWithAnOldPickAndResumesOriginalGoal() {
        var f = new Fixture(true);
        f.inventory.put("minecraft:stone_pickaxe", 1);
        f.inventory.put("minecraft:stick", 2);
        f.inventory.put(COBBLE, 3);
        f.inventory.put("minecraft:crafting_table", 1);
        f.start("diamond", 3);
        f.step = () -> {
            f.step = () -> StepTickResult.RUNNING;
            return StepTickResult.replan("APPROACH_TOOL_DEPLETED");
        };
        f.tick(2);
        assertEquals(3, f.snapshot().targetCount());
        assertEquals("minecraft:diamond", f.mission.state().targetItem());
        assertEquals("minecraft:crafting_table", f.mission.currentStep().outputItem());
        f.step = () -> { f.step = () -> StepTickResult.RUNNING; return StepTickResult.COMPLETED; };
        f.tick(1);
        assertEquals("minecraft:stone_pickaxe", f.mission.currentStep().outputItem());
        assertEquals(1, f.mission.currentStep().targetAmount());
        f.inventory.put("minecraft:stone_pickaxe", 2);
        f.step = () -> { f.step = () -> StepTickResult.RUNNING; return StepTickResult.COMPLETED; };
        f.tick(2);
        assertEquals("minecraft:diamond", f.mission.currentStep().outputItem());
        assertEquals(0, f.receipts);
    }

    @Test void ingredientRefreshUsesLiveStockButNeverShrinksGoalOrStartsLookahead() {
        for (int held : List.of(23, 5, 0)) {
            var f = new Fixture(true);
            f.start("furnace", 1);
            f.inventory.put(COBBLE, held);
            var token = f.engine.currentToken();
            f.tick(4);
            var current = f.mission.currentStep();
            if (held >= 8) {
                assertNotEquals(COBBLE, current.outputItem());
            } else {
                assertEquals(COBBLE, current.outputItem());
                assertEquals(8 - held, current.targetAmount());
            }
            assertNotNull(f.mission.upcomingStep());
            assertEquals(1, f.steps);
            assertEquals(1, f.bindings);
            assertEquals(token, f.engine.currentToken());
            assertEquals(0, f.walks);
            assertEquals(0, f.receipts);
            f.preempt();
            assertNull(f.mission.upcomingStep());
        }
        var goal = new Fixture(true);
        goal.start(COBBLE, 3);
        goal.inventory.put(COBBLE, 23);
        goal.tick(1);
        assertEquals(3, goal.mission.currentStep().targetAmount());
        assertEquals(3, goal.snapshot().targetCount());
        assertNull(goal.mission.upcomingStep());
    }

    @Test void inventoryChangesDuringCurrentStepInvalidateProjectedAmount() {
        var f = new Fixture(true);
        f.inventory.remove("minecraft:oak_log");
        f.inventory.remove("minecraft:iron_pickaxe");
        f.inventory.put("minecraft:stone_pickaxe", 1);
        f.inventory.put("minecraft:stick", 2);
        f.inventory.put("minecraft:crafting_table", 1);
        f.start("iron_pickaxe", 1);
        f.tick(1);
        assertEquals("minecraft:raw_iron", f.mission.currentStep().outputItem());
        var preview = f.mission.upcomingStep();
        assertNotNull(preview);
        assertEquals(COAL, preview.step().outputItem());
        assertEquals(1, preview.ingredientDemand());
        f.inventory.put(COAL, 1);
        f.inventory.put(COBBLE, 23);
        f.inventory.put("minecraft:raw_iron", 3);
        f.step = () -> { f.step = () -> StepTickResult.RUNNING; return StepTickResult.COMPLETED; };
        f.tick(3);
        assertEquals("minecraft:crafting_table", f.mission.currentStep().outputItem());
        assertEquals(2, f.steps);
    }

    @Test void paperNeedsObservedStepOutputAndNeverReportsServerCredit() {
        var f = new Fixture(false);
        f.inventory.put(COAL, 4);
        f.start(COAL, 6);
        assertEquals(COAL, f.snapshot().targetBlockId());
        assertEquals(2, f.snapshot().targetCount());
        f.step = () -> {
            f.inventory.put(COAL, 6);
            return StepTickResult.COMPLETED;
        };
        f.tick(2);
        assertEquals(Phase.SUCCEEDED, f.phase());
        assertEquals(TaskOutcome.COMPLETED_HEURISTIC, f.snapshot().lastTaskOutcome());
        assertEquals("GOAL_REACHED_AT_HOME", f.snapshot().lastTaskReason());
        assertEquals("HEURISTIC_CLIENT_CORRELATED", f.engine.proofLevel());
        assertEquals(0, f.snapshot().lastTaskConfirmedDelta());
        assertEquals(0, f.bindings);
        assertEquals(1, f.walks);
    }

    @Test void strictStoneDropsVerifyTheCobblestoneDeficitWithoutDoubleCounting() {
        var f = new Fixture(true);
        f.inventory.put(COBBLE, 2);
        f.start(COBBLE, 5);
        assertEquals(COBBLE, f.proofItem);
        assertEquals(COBBLE, f.engine.report().targetItem());
        assertTrue(f.mission.currentStep().gatherSource().blockIds().contains("minecraft:stone"));
        f.step = () -> {
            f.inventory.put(COBBLE, 5);
            f.engine.onVerifiedMiningPickup(COBBLE);
            f.receipts = 3;
            return StepTickResult.COMPLETED;
        };
        f.tick(2);
        assertEquals(Phase.SUCCEEDED, f.phase());
        assertEquals(TaskOutcome.COMPLETED_CONFIRMED, f.snapshot().lastTaskOutcome());
        assertEquals("SERVER_VERIFIED", f.engine.proofLevel());
        assertEquals(3, f.snapshot().lastTaskConfirmedDelta());
        assertEquals("GOAL_REACHED_AT_HOME", f.snapshot().lastTaskReason());
        assertNull(f.proofId);
    }

    @Test void strictClientPredictionAndPartialProofCannotSatisfyGoal() {
        var f = new Fixture(true);
        f.start(COAL, 2);
        f.step = () -> {
            f.inventory.put(COAL, 2);
            f.receipts = 1;
            return StepTickResult.COMPLETED;
        };
        f.tick(24);
        assertEquals(Phase.FAILED, f.phase());
        assertEquals("SERVER_PROOF_MISSING", f.snapshot().lastTaskReason());
        assertEquals(1, f.snapshot().lastTaskConfirmedDelta());
        assertEquals("UNCONFIRMED", f.engine.proofLevel());
        assertEquals(0, f.walks);
    }

    @Test void unrelatedGiveFailsBeforeWalkingHomeInBothModes() {
        for (boolean strict : List.of(true, false)) {
            var f = new Fixture(strict);
            f.start(PLANKS, 4);
            f.step = () -> {
                f.inventory.put(PLANKS, 4);
                return StepTickResult.replan("CRAFT_OUTPUT_UNCONFIRMED");
            };
            f.tick(1);
            assertEquals(Phase.FAILED, f.phase());
            assertEquals("TARGET_POSSESSION_WITHOUT_ACQUISITION_PROOF", f.mission.state().reason());
            assertEquals(0, f.snapshot().lastTaskConfirmedDelta());
            assertEquals(0, f.walks);
        }
    }

    @Test void transferredOutputCanArriveAfterReplanWithoutRepeatingCraft() {
        for (boolean strict : List.of(true, false)) {
            var f = new Fixture(strict);
            f.start(PLANKS, 4);
            f.step = () -> StepTickResult.replanAfterTransfer("CRAFT_OUTPUT_UNCONFIRMED", 4);
            f.tick(4);
            assertEquals(0, f.walks);
            f.inventory.put(PLANKS, 4);
            f.tick(1);
            if (strict) {
                assertEquals(Phase.EXECUTING, f.phase());
                f.receipts = 4;
            }
            f.tick(2);
            assertEquals(1, f.steps);
            assertEquals(1, f.walks);
            assertEquals(Phase.SUCCEEDED, f.phase());
            assertEquals(strict ? 4 : 0, f.snapshot().lastTaskConfirmedDelta());
        }
    }

    @Test void goalReceiptsPersistAcrossGuardWithoutRevivingTheOldLease() {
        var f = new Fixture(true);
        f.start(COAL, 2);
        f.tick(1);
        var token = f.engine.currentToken();
        var id = f.proofId;
        f.inventory.put(COAL, 1);
        f.receipts = 1;
        String oldTask = f.snapshot().activeTaskId();
        f.engine.acquireSurvivalGuard("THREAT");
        f.mission.suspendForGuard(oldTask, "THREAT");
        f.engine.releaseSurvivalGuard(false, "SAFE");
        f.tick(21);
        assertEquals(Phase.EXECUTING, f.phase());
        assertEquals(id, f.proofId);
        assertEquals(2, f.bindings);
        assertFalse(f.engine.acceptsExternalPickup(token));
        assertEquals(2, f.snapshot().targetCount());
        f.step = () -> {
            f.inventory.put(COAL, 2);
            f.receipts++;
            return StepTickResult.COMPLETED;
        };
        f.tick(2);
        assertEquals(Phase.SUCCEEDED, f.phase());
        assertEquals(2, f.snapshot().lastTaskConfirmedDelta());
        assertEquals(1, f.steps);
    }

    @Test void earlyReturnCannotCompleteTheGoalOrBypassTheExitBudget() {
        for (boolean restored : List.of(false, true)) {
            var f = new Fixture(true);
            f.enforceReserve = true;
            f.restoreAtHome = restored;
            f.start(COAL, 1);
            f.tick(12);
            assertEquals(1, f.walks);
            assertEquals(restored ? 1 : 0, f.steps);
            assertEquals(restored ? Phase.EXECUTING : Phase.FAILED, f.phase());
            assertEquals(0, f.receipts);
        }
    }

    @Test void cleanFoodHandoffIsImmediateAndNeverClearsC3OrDirtySettle() {
        var clean = new Fixture(true);
        clean.start(COAL, 1);
        clean.preempt();
        assertTrue(clean.food().accepted());
        assertEquals("CLEAN_FOOD_HANDOFF", clean.settle);
        for (String blocker : List.of("pending", "discarded", "breaking", "other")) {
            var f = new Fixture(true);
            f.breakClear = !blocker.equals("breaking");
            f.pending = blocker.equals("pending") ? 1 : 0;
            f.discarded = blocker.equals("discarded");
            if (blocker.equals("other")) {
                assertTrue(f.engine.startPrototypeOakTask("world", f.snapshot().controlEpoch(), "c4", 1, 16).accepted());
            } else f.start(COAL, 1);
            f.preempt();
            assertEquals(CoreEngine.Rejection.REJECTED_PREVIOUS_TASK_SETTLING, f.food().rejection(), blocker);
            f.pending = 0;
            f.tick(CoreEngine.SETTLE_TICKS);
            assertTrue(f.food().accepted(), blocker);
        }
    }

    @Test void survivalBusyDoesNotResetSuspensionDeadline() {
        var f = new Fixture(true);
        f.start(COAL, 1);
        f.mission.setSurvivalBusySupplier(() -> true);
        f.preempt();
        assertTrue(f.food().accepted());
        f.tick(2401);
        assertEquals(Phase.CANCELLED, f.phase());
        assertEquals("FOOD_RECOVERY_TIMEOUT", f.mission.state().reason());
        assertNull(f.proofId);
        assertEquals("food", f.snapshot().activeTaskId());
    }

    @Test void exhaustedSearchDoesNotPermitAFalseRecoveryOrResetTheOriginalDeadline() {
        var f = new Fixture(true);
        var food = new FoodChainPolicy();
        f.start(COAL, 1);
        f.mission.setSurvivalBusySupplier(food::needsFood);
        f.mission.setSurvivalDetailSupplier(() -> "NO_REACHABLE_FOOD");
        f.preempt();
        for (int tick = 0; tick <= 2400; tick++) {
            if (tick % 200 == 0) food.noteExhausted(tick, 200);
            var decision = food.evaluate(new FoodChainPolicy.Observation(
                    true, true, false, false, 8, 20, 12, 6, 0, false, 0, 16, tick));
            assertFalse(decision.shouldAcquire());
            f.tick(1);
            if (tick < 2400) assertEquals(Phase.SUSPENDED, f.phase());
        }
        assertEquals(1, f.bindings);
        assertEquals(Phase.CANCELLED, f.phase());
        assertEquals("FOOD_RECOVERY_TIMEOUT:NO_REACHABLE_FOOD", f.mission.state().reason());
        assertNull(f.proofId);
    }

    @Test void guardSuspensionTimeoutSeparatesGuardThreatFromFoodAndEnvironmentalTimeout() {
        var f = new Fixture(true);
        f.start(COAL, 1);
        String activeId = f.snapshot().activeTaskId();
        assertTrue(f.engine.stopExternalTask("world", f.snapshot().controlEpoch(),
                "guard-preempt", activeId, "HOSTILE_THREAT").accepted());
        f.mission.suspendForGuard(activeId, "HOSTILE_THREAT");
        // Threat remains active beyond MAX_SUSPENDED_TICKS.
        var threatTick = new CoreEngine.WorldTick(true, false, true, true, true, true,
                true, false, new StatusSnapshot.BaritoneStatus(false, false, false));
        for (int i = 0; i <= 2401; i++) {
            f.engine.observeWorldTick("world", threatTick);
            f.mission.tick();
        }
        assertEquals(Phase.CANCELLED, f.phase());
        assertEquals("GUARD_RECOVERY_TIMEOUT:HOSTILE_THREAT", f.mission.state().reason());
    }

    @Test void restoredHungerAllowsRecoveryDuringSearchCooldown() {
        var f = new Fixture(true);
        var food = new FoodChainPolicy();
        f.start(COAL, 1);
        f.mission.setSurvivalBusySupplier(food::needsFood);
        f.preempt();
        food.noteExhausted(0, 200);
        for (int tick = 0; tick < 70; tick++) {
            var decision = food.evaluate(new FoodChainPolicy.Observation(
                    true, true, false, false, tick < 40 ? 8 : 18, 20, 12, 6, 0, false, 0, 16, tick));
            assertFalse(decision.shouldAcquire());
            f.tick(1);
            if (tick < 40) assertEquals(Phase.SUSPENDED, f.phase());
        }
        assertTrue(f.mission.owns(f.snapshot()));
        assertEquals(2, f.bindings);
        assertEquals(Phase.EXECUTING, f.phase());
    }

    @Test void nonOakDropsDoNotFundSequencedOakTargets() {
        var credit = new C4SessionCredit();
        for (String item : List.of(COAL, COBBLE, C4OakMission.OAK)) {
            credit.record("world", InventoryProvenanceGate.Attribution.CREDITED,
                    List.of(new C4SessionCredit.Receipt(UUID.randomUUID(), item, 0, 3)), 3);
        }
        assertTrue(credit.available());
        assertEquals(3, credit.total());
    }

    private static final class Fixture implements UniversalGoalMission.Actuator, WorldPort,
            BaritonePort, CoreEngine.GoalProofs, C3TaskReceipts {
        final Map<String,Integer> inventory = new HashMap<>(Map.of(
                "minecraft:iron_pickaxe", 1, "minecraft:oak_log", 1));
        final CoreEngine engine = new CoreEngine(this, this, id -> new BlockValidationPort.Block(false, 1),
                CoreEngine.PLANNING_TIMEOUT, this);
        final UniversalGoalMission mission = new UniversalGoalMission(engine, this, null);
        UUID proofId;
        int receipts, bindings, walks, steps, pending;
        boolean provision, enforceReserve, restoreAtHome;
        @Override public dev.mcaicore.autonomy.MiningBudget miningBudget(PlanStep step, int radius) {
            if (!enforceReserve) return null;
            boolean supplied = walks > 0 && restoreAtHome;
            return dev.mcaicore.autonomy.MiningBudget.estimate(
                    dev.mcaicore.autonomy.ItemRecipe.ToolTier.STONE, 1, true, 48,
                    supplied ? 0 : 260, supplied ? 0 : 8, 160, 160, 18, 12, supplied ? 16 : 0);
        }
        @Override public boolean supplyRequested() { return provision; }
        @Override public StepTickResult prepareSupply(long tick) {
            assertNotNull(snapshot().activeTaskId());
            return StepTickResult.COMPLETED;
        }
        String proofItem, settle;
        boolean discarded, breakClear = true;
        Supplier<StepTickResult> step = () -> StepTickResult.RUNNING;

        Fixture(boolean strict) {
            engine.configureProvenance(strict ? CoreEngine.ProvenanceMode.STRICT_INTEGRATED
                    : CoreEngine.ProvenanceMode.HEURISTIC_MULTIPLAYER);
            engine.configureGoalProofs(this);
            engine.sequenceBreakSensor(() -> breakClear);
            tick(CoreEngine.BOOTSTRAP_MIN_TICKS + 1);
        }

        void start(String item, int count) {
            assertTrue(mission.start("world", snapshot().controlEpoch(), item, count, 16));
        }

        void tick(int n) {
            for (int i = 0; i < n; i++) {
                engine.observeWorldTick("world", new CoreEngine.WorldTick(true, false, true, true, true, true,
                        false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
                mission.tick();
            }
        }

        void preempt() {
            String id = snapshot().activeTaskId();
            assertTrue(engine.stopExternalTask("world", snapshot().controlEpoch(),
                    "preempt", id, "SURVIVAL_FOOD_PREEMPT").accepted());
            mission.suspendForSurvival(id, "SURVIVAL_FOOD_PREEMPT");
        }

        CoreEngine.CommandResult food() {
            return engine.startAutonomousLease("world", snapshot().controlEpoch(), "food",
                    "mcaicore:food_reserve", 16, 32, CoreEngine.DiagnosticSource.FOOD);
        }

        Phase phase() { return mission.state().phase(); }
        StatusSnapshot snapshot() { return engine.statusSnapshot(); }
        @Override public void bind(UUID id, CoreEngine.Token lease, String item) {
            assertEquals(engine.currentToken(), lease);
            proofId = id;
            bindings++;
            proofItem = item;
        }
        @Override public int verified(UUID id) { return id.equals(proofId) ? receipts : 0; }
        @Override public void close(UUID id) { if (id.equals(proofId)) proofId = null; }
        @Override public int pending(CoreEngine.Token token) { return pending; }
        @Override public void drain(CoreEngine.Token token, long tick, boolean valid) {
            if (discarded) engine.noteUnsettledReceipts(token);
        }
        @Override public void settleDecision(CoreEngine.Token token, long tick, int remaining, String reason) {
            settle = reason;
        }
        @Override public Map<String,Integer> inventorySnapshot() { return Map.copyOf(inventory); }
        @Override public int inventoryCount(String id) { return inventory.getOrDefault(id, 0); }
        @Override public boolean hasUsablePickaxe() { return true; }
        @Override public boolean isGuardSafetyRestored() { return true; }
        @Override public void stopTaskMovement() { }
        @Override public void pauseTaskMovement() { }
        @Override public void resumeOrReplanTaskMovement() { }
        @Override public void stopAllMovement() { }
        @Override public void performGuardStep() { }
        @Override public void startMine(String item, int radius) { fail("Unexpected MineProcess"); }
        @Override public void cancelBaritoneRoute() { }
        @Override public boolean hasNearbyCraftingTable() { return false; }
        @Override public void beginStep(PlanStep step, int radius, long tick) { steps++; }
        @Override public StepTickResult tickStep(PlanStep current, long tick) { return step.get(); }
        @Override public StepTickResult returnHome(long tick) { walks++; return StepTickResult.COMPLETED; }
        @Override public void pause() { }
        @Override public void stop() { }
    }
}
