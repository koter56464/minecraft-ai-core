package dev.mcaicore.autonomy;

import dev.mcaicore.C4OakMission;
import dev.mcaicore.ControlManager.HumanHold;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.Flight;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.PlanResult;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.PlanStep;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Event-driven, multi-step autonomous goal coordinator executing under the existing
 * {@link CoreEngine} external task lease and {@link dev.mcaicore.ControlManager} lock.
 *
 * <p>Supports recursive dependency planning, step-level progress tracking, bounded replanning
 * when world state changes, and cancellation on human override, emergency stop or lease loss.
 */
public final class UniversalGoalMission {
    public static final int MAX_REPLANS = 3;
    public static final int DEFAULT_SEARCH_RADIUS = 24;
    public static final int MAX_SEARCH_RADIUS = 48;
    private static final int GUARD_CLEAR_TICKS = 20;
    private static final int MAINTENANCE_CLEAR_TICKS = 2;
    private static final int MAX_SUSPENDED_TICKS = 2400;
    private static final int OUTPUT_SYNC_TICKS = 20;

    public enum Phase { IDLE, PLANNING, EXECUTING, RETURNING_HOME, SUSPENDED, SUCCEEDED, FAILED, CANCELLED }

    public enum StepOutcome { RUNNING, STEP_COMPLETED, REPLAN_NEEDED, FAILED }

    /** Local navigation evidence, never authority to run a different step or credit output. */
    public enum Access { FORBIDDEN, TEMPORARY, UNKNOWN }
    public record AccessFailure(Access access, String cause, int alternatives, int failedFrontiers,
                                long idleTicks, boolean needsTool) {}

    public record StepTickResult(StepOutcome outcome, String detail, int pendingOutput, AccessFailure access) {
        public StepTickResult(StepOutcome outcome, String detail, int pendingOutput) {
            this(outcome, detail, pendingOutput, null);
        }
        public static StepTickResult blocked(AccessFailure failure) {
            return new StepTickResult(StepOutcome.RUNNING, failure.cause(), 0, failure);
        }
        public StepTickResult(StepOutcome outcome, String detail) { this(outcome, detail, 0); }

        /** Only after transferring a matching result. A timeout alone carries no evidence. */
        public static StepTickResult replanAfterTransfer(String why, int amount) {
            if (amount <= 0) throw new IllegalArgumentException("Invalid transferred amount");
            return new StepTickResult(StepOutcome.REPLAN_NEEDED, why, amount);
        }
        public static final StepTickResult RUNNING = new StepTickResult(StepOutcome.RUNNING, null);
        public static final StepTickResult COMPLETED = new StepTickResult(StepOutcome.STEP_COMPLETED, null);
        public static StepTickResult replan(String why) { return new StepTickResult(StepOutcome.REPLAN_NEEDED, why); }
        public static StepTickResult failed(String why) { return new StepTickResult(StepOutcome.FAILED, why); }
    }

    public record State(
            Phase phase,
            String targetItem,
            int targetCount,
            int currentCount,
            int stepIndex,
            int totalSteps,
            String currentStepSummary,
            String reason) {
        public static final State IDLE = new State(Phase.IDLE, null, 0, 0, 0, 0, null, null);
    }

    /** Client-side step actuator implemented by the Fabric adapter. */
    public interface Actuator {
        Map<String, Integer> inventorySnapshot();
        default Map<String, Integer> planningInventorySnapshot() { return inventorySnapshot(); }
        default void beginMission() { }
        default boolean supplyRequested() { return false; }
        default StepTickResult prepareSupply(long tick) { return StepTickResult.failed("SUPPLY_UNAVAILABLE"); }
        default boolean needsFinalization(String target) { return false; }
        default StepTickResult finalizeEquipment(String target, long tick) { return StepTickResult.COMPLETED; }
        default void prepareDeparture(PlanStep step, int radius, long tick) { }
        default boolean packingForDeparture() { return false; }
        default void tickDeparturePacking(long tick) { }
        default boolean surfaceSearch() { return false; }
        default MiningBudget miningBudget(PlanStep step, int radius) { return null; }
        /** Pure read-only hint preparation while mission is suspended (never mutates inputs/slots/nav). */
        default void preplanWhileSuspended(PlanStep step, long tick) { }
        boolean hasNearbyCraftingTable();
        default boolean hasNearbyFurnace() { return false; }
        default Predicate<ItemRecipe.GatherSource> availableSources(int radius) { return source -> true; }
        default Predicate<ItemRecipe.GatherSource> availableSources(int radius, String target) {
            return availableSources(radius);
        }
        default StepTickResult initializeHome(long tick) { return StepTickResult.COMPLETED; }
        default StepTickResult exploreForSources(int radius, long tick) {
            return StepTickResult.failed("NO_OBSERVED_SOURCE");
        }
        default StepTickResult returnHome(long tick) { return StepTickResult.COMPLETED; }
        default String drainPrimaryStepFailure() { return null; }
        void beginStep(PlanStep step, int searchRadius, long tick);
        StepTickResult tickStep(PlanStep step, long tick);
        void pause();
        void stop();
    }

    private final CoreEngine engine;
    private final Actuator actuator;
    private final ResourceDependencyPlanner planner;
    private final Consumer<String> feedback;

    private Phase phase = Phase.IDLE;
    private Phase suspendedPhase;
    private String session;
    private String taskId;
    private long epoch;
    private long renewAt;
    private String targetItem;
    private int targetCount;
    private int searchRadius = DEFAULT_SEARCH_RADIUS;
    private List<PlanStep> steps = List.of();
    private int stepIndex;
    private int replans;
    private String reason;
    private boolean stepStarted;
    private StepPreparation upcoming;

    private int departureReserve;
    private boolean provisioningReturn, provisioningReturnUsed;
    public StepPreparation upcomingStep() { return upcoming; }
    public boolean onSurfaceSearch() {
        return phase == Phase.EXECUTING && stepStarted && stepIndex < steps.size()
                && steps.get(stepIndex).gatherSource() != null
                && steps.get(stepIndex).gatherSource().requiredPickaxeTier().satisfies(ItemRecipe.ToolTier.STONE)
                && actuator.surfaceSearch();
    }

    public int departureReserve() {
        return active() && !stepStarted && !actuator.packingForDeparture() ? departureReserve : 0;
    }
    private boolean homeInitialized;
    private boolean finalizationInProgress;
    private boolean preparing;
    private UUID missionId;
    private int requiredOutput;
    private int correlatedOutput;
    private boolean alreadyOwnedFinalization;
    private int stepStartCount;
    private int pendingTransfer;
    private long outputDeadline;
    private String pendingReplan;
    private boolean planningAfterExploration;
    private long safetyClearSince;
    private long suspendedAt;
    private BooleanSupplier survivalBusy = () -> false;
    private Supplier<String> survivalDetail = () -> null;
    private final ExecutionContract.FailureCausalChain failureChain = new ExecutionContract.FailureCausalChain();

    public UniversalGoalMission(CoreEngine engine, Actuator actuator, Consumer<String> feedback) {
        this(engine, actuator, new ResourceDependencyPlanner(), feedback);
    }

    public UniversalGoalMission(CoreEngine engine, Actuator actuator,
                                ResourceDependencyPlanner planner, Consumer<String> feedback) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.actuator = Objects.requireNonNull(actuator, "actuator");
        this.planner = Objects.requireNonNull(planner, "planner");
        this.feedback = feedback != null ? feedback : ignored -> { };
    }

    public void setSurvivalBusySupplier(BooleanSupplier survivalBusy) {
        this.survivalBusy = survivalBusy != null ? survivalBusy : () -> false;
    }

    public void setSurvivalDetailSupplier(Supplier<String> survivalDetail) {
        this.survivalDetail = survivalDetail != null ? survivalDetail : () -> null;
    }

    public ExecutionContract.FailureCausalChain failureChain() {
        return failureChain;
    }

    public String primaryFailureReason() {
        String p = failureChain.primaryCode();
        return p != null ? p : reason;
    }

    public String firstFailureReason() {
        String f = failureChain.firstCode();
        return f != null ? f : reason;
    }

    public String lastStepFailureReason() {
        return failureChain.lastBlockerCode();
    }

    public String causalFailureDiagnostic() {
        return failureChain.formatDiagnostic(reason);
    }

    public boolean active() {
        return phase == Phase.PLANNING || phase == Phase.EXECUTING || phase == Phase.RETURNING_HOME
                || phase == Phase.SUSPENDED;
    }

    public boolean suspended() { return phase == Phase.SUSPENDED; }

    public boolean owns(StatusSnapshot snapshot) {
        return active() && taskId != null && snapshot != null
                && taskId.equals(snapshot.activeTaskId())
                && Objects.equals(session, snapshot.sessionId())
                && epoch == snapshot.controlEpoch();
    }

    public State state() {
        int currentCount = 0;
        if (targetItem != null) {
            var inv = actuator.inventorySnapshot();
            if (inv != null) currentCount = inv.getOrDefault(targetItem, 0);
        }
        PlanStep step = currentStep();
        String stepSummary = step == null ? null : step.summary();
        return new State(phase, targetItem, targetCount, currentCount,
                Math.min(stepIndex + (active() ? 1 : 0), steps.size()), steps.size(), stepSummary, reason);
    }

    public PlanStep currentStep() {
        return active() && stepIndex >= 0 && stepIndex < steps.size() ? steps.get(stepIndex) : null;
    }

    public boolean start(String requestedSession, long requestedEpoch,
                         String rawTargetItem, int desiredTotalCount, int radius) {
        if (active()) {
            feedback.accept("GOAL_ALREADY_ACTIVE");
            return false;
        }
        String normalized = RecipeCatalog.normalizeItemId(rawTargetItem);
        if (normalized == null) {
            feedback.accept("INVALID_ITEM_ID");
            return false;
        }
        int clampedRadius = Math.clamp(radius, 4, MAX_SEARCH_RADIUS);
        var snapshot = engine.statusSnapshot();
        if (!snapshot.inputReady()) { feedback.accept("INPUT_NOT_READY"); return false; }
        if (snapshot.paused()) { feedback.accept("PAUSED"); return false; }
        if (snapshot.threatPresent()) { feedback.accept("THREAT_PRESENT"); return false; }
        if (snapshot.manualMovementActive()) { feedback.accept("HUMAN_INPUT_ACTIVE"); return false; }
        if (requestedEpoch != snapshot.controlEpoch()) { feedback.accept("STALE_EPOCH"); return false; }
        if (!Objects.equals(requestedSession, snapshot.sessionId())) { feedback.accept("SESSION_MISMATCH"); return false; }

        boolean provision = actuator.supplyRequested();
        if (desiredTotalCount < 1 || desiredTotalCount > ResourceDependencyPlanner.MAX_TARGET_COUNT) return false;
        PlanResult plan = provision ? PlanResult.failure(normalized, desiredTotalCount, "SUPPLY_PENDING")
                : planner.plan(normalized, desiredTotalCount,
                actuator.planningInventorySnapshot(), actuator.hasNearbyCraftingTable(), actuator.hasNearbyFurnace(), actuator.availableSources(clampedRadius, normalized));
        if (!provision && !plan.ok() && !missingObservedSource(plan)) {
            feedback.accept(plan.failureReason());
            return false;
        }
        if (plan.ok() && plan.steps().isEmpty()) {
            boolean needsFin = actuator.needsFinalization(plan.targetItem());
            if (!needsFin) {
                targetItem = plan.targetItem();
                targetCount = plan.targetCount();
                steps = List.of();
                stepIndex = 0;
                alreadyOwnedFinalization = false;
                phase = Phase.SUCCEEDED;
                reason = "ALREADY_SATISFIED";
                return true;
            }
            session = requestedSession;
            targetItem = plan.targetItem();
            targetCount = plan.targetCount();
            searchRadius = clampedRadius;
            failureChain.clear();
            upcoming = null;
            departureReserve = 0;
            provisioningReturn = provisioningReturnUsed = false;
            missionId = UUID.randomUUID();
            alreadyOwnedFinalization = true;
            requiredOutput = 0;
            correlatedOutput = pendingTransfer = 0;
            pendingReplan = null;
            outputDeadline = -1;
            if (!acquireLease(snapshot)) return false;
            Flight.plan("ResourceDependencyPlanner", "target", normalized, "count", targetCount,
                    "steps", 0, "resolved", true, "finalizingExisting", true);
            actuator.beginMission();
            steps = List.of();
            stepIndex = 0;
            replans = 0;
            stepStarted = false;
            reason = "FINALIZING_EXISTING_ITEM";
            homeInitialized = false;
            finalizationInProgress = false;
            preparing = false;
            planningAfterExploration = false;
            phase = Phase.RETURNING_HOME;
            return true;
        }

        session = requestedSession;
        targetItem = plan.targetItem();
        targetCount = plan.targetCount();
        searchRadius = clampedRadius;
        failureChain.clear();
        upcoming = null;
        departureReserve = 0;
        provisioningReturn = provisioningReturnUsed = false;
        alreadyOwnedFinalization = false;
        missionId = UUID.randomUUID();
        requiredOutput = Math.max(1, targetCount - ownedTarget());
        correlatedOutput = pendingTransfer = 0;
        pendingReplan = null;
        outputDeadline = -1;
        if (!acquireLease(snapshot)) return false;
        Flight.plan("ResourceDependencyPlanner", "target", normalized, "count", targetCount,
                "steps", plan.steps().size(), "resolved", plan.ok());
        actuator.beginMission();
        steps = plan.steps();
        stepIndex = 0;
        replans = 0;
        stepStarted = false;
        reason = null;
        homeInitialized = false;
        finalizationInProgress = false;
        preparing = provision;
        planningAfterExploration = false;
        phase = plan.ok() ? Phase.EXECUTING : Phase.PLANNING;
        return true;
    }

    static int requiredClearTicks(String suspendReason) {
        if ("LOW_FOOD".equals(suspendReason)) {
            return MAINTENANCE_CLEAR_TICKS;
        }
        return GUARD_CLEAR_TICKS;
    }

    private boolean acquireLease(StatusSnapshot snapshot) {
        var result = tryAcquireLease(snapshot);
        if (!result.accepted()) {
            feedback.accept("ENGINE_" + result.rejection());
            return false;
        }
        return true;
    }

    private CoreEngine.CommandResult tryAcquireLease(StatusSnapshot snapshot) {
        String nextTask = "goal-" + UUID.randomUUID();
        var result = alreadyOwnedFinalization
                ? engine.startGoalFinalizationLease(session, snapshot.controlEpoch(), nextTask,
                        targetItem, searchRadius, missionId)
                : engine.startGoalLease(session, snapshot.controlEpoch(), nextTask,
                        targetItem, requiredOutput, searchRadius, missionId);
        if (!result.accepted()) {
            return result;
        }
        taskId = nextTask;
        epoch = engine.statusSnapshot().controlEpoch();
        renewAt = snapshot.activeWorldTick() + C4OakMission.RENEW_INTERVAL;
        return result;
    }

    private boolean missingObservedSource(PlanResult plan) {
        return !plan.ok() && planner.plan(plan.targetItem(), plan.targetCount(),
                actuator.planningInventorySnapshot(), actuator.hasNearbyCraftingTable(), actuator.hasNearbyFurnace(), source -> true).ok();
    }

    /** A Guard transition has already revoked the lease and synchronously stopped its actuators. */
    public void suspendForGuard(String revokedTask, String why) {
        suspendInternal(revokedTask, why);
    }

    /** Autonomous survival behavior (e.g. food replenishment) preempted the mission temporarily. */
    public void suspendForSurvival(String revokedTask, String why) {
        if (!active() || suspended() || taskId == null || !taskId.equals(revokedTask)) return;
        actuator.pause();
        suspendInternal(revokedTask, why);
    }

    private void suspendInternal(String revokedTask, String why) {
        if (!active() || suspended() || taskId == null || !taskId.equals(revokedTask)) return;
        taskId = null;
        safetyClearSince = -1;
        suspendedAt = engine.statusSnapshot().activeWorldTick();
        reason = why;
        upcoming = null;
        suspendedPhase = phase;
        phase = Phase.SUSPENDED;
    }

    private void recover(StatusSnapshot snapshot) {
        if (!Objects.equals(session, snapshot.sessionId()) || !snapshot.inWorld()
                || snapshot.hold() != HumanHold.NONE
                || snapshot.manualMovementActive()) {
            cancel("CONTROL_REVOKED_WHILE_SUSPENDED");
            return;
        }
        if (snapshot.activeWorldTick() - suspendedAt > MAX_SUSPENDED_TICKS) {
            if ("SURVIVAL_FOOD_PREEMPT".equals(reason) || survivalBusy.getAsBoolean()) {
                String detail = survivalDetail.get();
                cancel(detail != null && !detail.isBlank()
                        ? "FOOD_RECOVERY_TIMEOUT:" + detail
                        : "FOOD_RECOVERY_TIMEOUT");
            } else if (snapshot.owner() == ControlOwner.GUARD || snapshot.threatPresent()) {
                cancel("GUARD_RECOVERY_TIMEOUT:" + (reason != null && !reason.isBlank() ? reason : "THREAT"));
            } else {
                cancel("ENVIRONMENTAL_RECOVERY_TIMEOUT");
            }
            return;
        }
        if (survivalBusy.getAsBoolean()) {
            Flight.event("Wait", "goal", "reason", "SURVIVAL_BUSY", "confirmation", false);
            safetyClearSince = -1;
            return;
        }
        if (snapshot.owner() == ControlOwner.AGENT || snapshot.activeTaskId() != null) {
            cancel("REPLACED_WHILE_SUSPENDED");
            return;
        }
        if (suspendedPhase == Phase.EXECUTING && stepStarted && stepIndex < steps.size()) {
            actuator.preplanWhileSuspended(steps.get(stepIndex), snapshot.activeWorldTick());
        }
        if (snapshot.owner() != ControlOwner.NONE || snapshot.paused() || !snapshot.inputReady()
                || snapshot.threatPresent()) {
            safetyClearSince = -1;
            return;
        }
        long now = snapshot.activeWorldTick();
        if (safetyClearSince < 0) safetyClearSince = now;
        if (now - safetyClearSince < requiredClearTicks(reason)) return;
        var lease = tryAcquireLease(snapshot);
        if (!lease.accepted()) {
            if (lease.rejection() == CoreEngine.Rejection.REJECTED_PREVIOUS_TASK_SETTLING) {
                Flight.event("Wait", "goal", "reason", "PREVIOUS_TASK_SETTLING", "confirmation", true);
                return;
            }
            feedback.accept("ENGINE_" + lease.rejection());
            cancel("RECOVERY_LEASE_REJECTED");
            return;
        }
        phase = suspendedPhase;
        reason = "SAFETY_RESTORED";
    }

    public void cancel(String why) {
        if (!active()) return;
        try {
            String actuatorPrimary = actuator.drainPrimaryStepFailure();
            if (actuatorPrimary != null) {
                failureChain.recordPrimaryBlocker(actuatorPrimary, "actuator",
                        targetItem == null ? "" : targetItem, engine.statusSnapshot().activeWorldTick());
            }
            if (why != null) {
                failureChain.recordTerminal(why, "mission",
                        targetItem == null ? "" : targetItem, engine.statusSnapshot().activeWorldTick());
            }
            actuator.stop();
        } finally {
            engine.forgetGoal(missionId);
            Flight.event("MissionEnded", "GOAL", "executor", "CANCELLED", "reason", Flight.code(why),
                    "mode", engine.provenanceMode(), "proof", CoreEngine.ProofLevel.UNCONFIRMED);
            upcoming = null;
            phase = Phase.CANCELLED;
            reason = why;
            stepStarted = false;
        }
    }

    public void tick() {
        if (!active()) return;
        var snapshot = engine.statusSnapshot();
        if (suspended()) {
            recover(snapshot);
            if (suspended() || !active()) return;
            snapshot = engine.statusSnapshot();
        }
        if (!owns(snapshot) || snapshot.owner() != ControlOwner.AGENT) {
            cancel("CONTROL_REVOKED");
            return;
        }
        long now = snapshot.activeWorldTick();
        if (snapshot.paused()) {
            actuator.pause();
            return;
        }
        if (snapshot.leaseExpiresInTicks() <= 0) {
            finish(Phase.CANCELLED, "TASK_LEASE_EXPIRED", TaskOutcome.TASK_LEASE_EXPIRED);
            return;
        }
        if (!snapshot.inputReady() || snapshot.threatPresent() || snapshot.manualMovementActive()) {
            finish(Phase.CANCELLED, "CONTROL_UNAVAILABLE", TaskOutcome.CANCELLED_BY_STOP);
            return;
        }
        if (now >= renewAt) {
            var renewed = engine.renewExternalTask(session, epoch, UUID.randomUUID().toString(), taskId);
            if (!renewed.accepted()) {
                if (owns(engine.statusSnapshot())) {
                    finish(Phase.CANCELLED, "LEASE_RENEWAL_REJECTED", TaskOutcome.CANCELLED_BY_STOP);
                } else {
                    cancel("LEASE_RENEWAL_REJECTED");
                }
                return;
            }
            renewAt = now + C4OakMission.RENEW_INTERVAL;
        }

        if (!homeInitialized) {
            StepTickResult home = actuator.initializeHome(now);
            if (home.outcome() == StepOutcome.STEP_COMPLETED) homeInitialized = true;
            else if (home.outcome() != StepOutcome.RUNNING) {
                finish(Phase.FAILED, home.detail(), TaskOutcome.PATH_FAILED);
            }
            if (!homeInitialized) return;
        }

        if (preparing) {
            StepTickResult supply = actuator.prepareSupply(now);
            if (supply.outcome() == StepOutcome.STEP_COMPLETED) preparing = false;
            else if (supply.outcome() != StepOutcome.RUNNING)
                finish(Phase.FAILED, supply.detail(), TaskOutcome.PATH_FAILED);
            return;
        }

        if (outputDeadline >= 0) {
            reconcileOutput(now);
            return;
        }

        // An early return is neither acquisition evidence nor mission completion.
        // Re-evaluate the same unfinished step from verified HOME on the next tick.
        if (provisioningReturn) {
            StepTickResult arrival = actuator.returnHome(now);
            if (arrival.outcome() == StepOutcome.STEP_COMPLETED) {
                actuator.stop();
                provisioningReturn = false;
                reason = "HOME_RESUPPLY";
            } else if (arrival.outcome() != StepOutcome.RUNNING) {
                finish(Phase.FAILED, arrival.detail(), TaskOutcome.PATH_FAILED);
            }
            return;
        }

        if (phase == Phase.RETURNING_HOME) {
            StepTickResult arrival = finalizationInProgress ? StepTickResult.COMPLETED : actuator.returnHome(now);
            if (arrival.outcome() == StepOutcome.STEP_COMPLETED) {
                if (!hasAcquisitionProof()) {
                    finish(Phase.FAILED, "TARGET_POSSESSION_WITHOUT_ACQUISITION_PROOF", TaskOutcome.PATH_FAILED);
                } else if (finalizationInProgress || ownedTarget() >= targetCount) {
                    finalizationInProgress = true;
                    StepTickResult equipment = actuator.finalizeEquipment(targetItem, now);
                    if (equipment.outcome() == StepOutcome.STEP_COMPLETED) {
                        finalizationInProgress = false;
                        finish(Phase.SUCCEEDED, "GOAL_REACHED_AT_HOME", TaskOutcome.COMPLETED_CONFIRMED);
                    } else if (equipment.outcome() != StepOutcome.RUNNING) {
                        finalizationInProgress = false;
                        finish(Phase.FAILED, equipment.detail(), TaskOutcome.PATH_FAILED);
                    }
                } else {
                    finalizationInProgress = false;
                    finish(Phase.FAILED, "GOAL_ITEM_LOST_BEFORE_HOME", TaskOutcome.PATH_FAILED);
                }
            } else if (arrival.outcome() != StepOutcome.RUNNING) {
                finish(Phase.FAILED, arrival.detail(), TaskOutcome.PATH_FAILED);
            }
            return;
        }

        if (phase == Phase.PLANNING) {
            for (int attempt = 0; attempt < 2; attempt++) {
                if (!planningAfterExploration) {
                    PlanResult plan = planner.plan(targetItem, targetCount, actuator.planningInventorySnapshot(),
                            actuator.hasNearbyCraftingTable(), actuator.hasNearbyFurnace(), actuator.availableSources(searchRadius, targetItem));
                    if (plan.ok()) {
                        actuator.stop();
                        steps = plan.steps();
                        if (steps.isEmpty() && !hasAcquisitionProof()) {
                            finish(Phase.FAILED, "TARGET_POSSESSION_WITHOUT_ACQUISITION_PROOF", TaskOutcome.PATH_FAILED);
                            return;
                        }
                        phase = steps.isEmpty() ? Phase.RETURNING_HOME : Phase.EXECUTING;
                        if (phase == Phase.RETURNING_HOME) return;
                        break;
                    } else {
                        if (!missingObservedSource(plan)) {
                            finish(Phase.FAILED, plan.failureReason(), TaskOutcome.PATH_FAILED);
                            return;
                        }
                        planningAfterExploration = true;
                    }
                }
                if (phase == Phase.PLANNING) {
                    StepTickResult exploration = actuator.exploreForSources(searchRadius, now);
                    if (exploration.outcome() == StepOutcome.STEP_COMPLETED) {
                        planningAfterExploration = false;
                        continue;
                    }
                    if (exploration.outcome() != StepOutcome.RUNNING) {
                        finish(Phase.FAILED, exploration.detail(), TaskOutcome.PATH_FAILED);
                    }
                    return;
                }
            }
            if (phase == Phase.PLANNING) return;
        }

        for (int chain = 0; chain < 2; chain++) {
            if (stepIndex >= steps.size()) {
                // Re-evaluate remaining deficit cleanly once all steps completed.
                if (!replan("POST_PLAN_DEFICIT")) {
                    finish(Phase.FAILED, "GOAL_INCOMPLETE_AFTER_PLAN", TaskOutcome.PATH_FAILED);
                }
                return;
            }

            PlanStep current = steps.get(stepIndex);
            if (!stepStarted) {
                if (actuator.packingForDeparture()) {
                    actuator.tickDeparturePacking(now);
                    return;
                }
                var prepared = upcoming != null && upcoming.index() == stepIndex && upcoming.step() == current
                        ? upcoming : StepPreparation.at(steps, stepIndex, targetItem);
                upcoming = null;
                if (prepared.ingredientDemand() >= 0) {
                    int quota = prepared.expeditionQuota(actuator.planningInventorySnapshot(), steps, searchRadius);
                    if (quota != current.targetAmount()) {
                        Flight.plan("goal.refresh", "item", current.outputItem(), "planned", current.targetAmount(),
                                "required", prepared.ingredientDemand(), "remaining", quota);
                        if (quota == 0) {
                            departureReserve = 0;
                            stepIndex++;
                            continue;
                        }
                        current = new PlanStep(current.kind(), current.outputItem(), quota, null, current.gatherSource());
                        var revised = new java.util.ArrayList<>(steps);
                        revised.set(stepIndex, current);
                        steps = List.copyOf(revised);
                    }
                }
                // Only the real transition can request supplies. FOOD evaluates it on its
                // next normal tick. No current step or active input exists at this boundary.
                if (current.gatherSource() != null && current.gatherSource().requiredPickaxeTier() != ItemRecipe.ToolTier.NONE) {
                    var budget = actuator.miningBudget(current, searchRadius);
                    if (budget != null) {
                        if (budget.missingTool()) {
                            if (budget.tierUses() >= budget.cuts() && replenishApproachTool()) return;
                            var inventory = new java.util.HashMap<>(actuator.planningInventorySnapshot());
                            inventory.keySet().removeIf(id -> RecipeCatalog.standard().pickaxeTierOf(id).satisfies(budget.tier()));
                            if (!replan("INSUFFICIENT_TOOL_DURABILITY", inventory))
                                finish(Phase.FAILED, "INSUFFICIENT_TOOL_DURABILITY", TaskOutcome.PATH_FAILED);
                            return;
                        }
                        boolean deepWorkAhead = steps.subList(stepIndex, steps.size()).stream()
                                .anyMatch(s -> s.gatherSource() != null
                                        && s.gatherSource().requiredPickaxeTier().satisfies(ItemRecipe.ToolTier.IRON));
                        int desiredReserve = budget.departureTarget(deepWorkAhead);
                        if (departureReserve == 0 && budget.carriedFood() < desiredReserve) {
                            // Finish optional packing under the current lease before FOOD can take it.
                            if (!budget.missingExitFood()) actuator.prepareDeparture(current, searchRadius, now);
                            departureReserve = desiredReserve;
                            return;
                        }
                        if (budget.missingExitFood()) {
                            // A detour can consume the search margin even after
                            // local foraging. Make one real return before committing
                            // any more cuts. Keep the original depth and food checks.
                            if (!provisioningReturnUsed && budget.shouldTurnBack()) {
                                provisioningReturnUsed = provisioningReturn = true;
                                departureReserve = 0;
                                reason = "RETURN_FOR_SUPPLIES";
                                return;
                            }
                            finish(Phase.FAILED, "INSUFFICIENT_RETURN_FOOD", TaskOutcome.PATH_FAILED);
                            return;
                        }
                    }
                }
                departureReserve = 0;
                if (targetItem.equals(current.outputItem())) stepStartCount = ownedTarget();
                actuator.beginStep(current, searchRadius, now);
                stepStarted = true;
                upcoming = StepPreparation.at(steps, stepIndex + 1, targetItem);
                if (upcoming != null) Flight.plan("goal.lookahead", "step", upcoming.step().kind(),
                        "item", upcoming.step().outputItem(), "tier", upcoming.tier(),
                        "ingredientDemand", upcoming.ingredientDemand());
            }

            StepTickResult res = actuator.tickStep(current, now);
            String actuatorPrimary = actuator.drainPrimaryStepFailure();
            if (actuatorPrimary != null) {
                failureChain.recordPrimaryBlocker(actuatorPrimary, "actuator", current.summary(), now);
            }
            if (res.access() != null) {
                if (res.access().cause() != null) {
                    failureChain.record(res.access().cause(), "access", current.summary(),
                            ExecutionContract.FailureSeverity.RECOVERABLE_STEP, now);
                }
                res = recoverAccess(res.access());
            }
            switch (res.outcome()) {
                case RUNNING -> { return; }
                case STEP_COMPLETED -> {
                    failureChain.clearStepBlocker();
                    actuator.stop();
                    stepIndex++;
                    stepStarted = false;
                    if (targetItem.equals(current.outputItem())) {
                        int after = ownedTarget();
                        correlate(current.targetAmount(), after);
                        if (after >= targetCount) {
                            outputDeadline = now + OUTPUT_SYNC_TICKS;
                            reconcileOutput(now);
                            return;
                        }
                    }
                    // Continue loop to begin next step on the same tick!
                }
                case REPLAN_NEEDED -> {
                    actuator.stop();
                    if (res.detail() != null) {
                        failureChain.record(res.detail(), "replan", current.summary(),
                                ExecutionContract.FailureSeverity.PRIMARY_STEP_BLOCKER, now);
                    }
                    // A client-side replan can race a delayed menu update. A transfer is
                    // bounded by the step output and the observed gain since step start.
                    if (targetItem.equals(current.outputItem()) && (res.pendingOutput() > 0
                            || engine.verifiedGoalOutput(missionId) >= requiredOutput)) {
                        pendingTransfer = Math.min(current.targetAmount(), res.pendingOutput());
                        pendingReplan = res.detail() != null ? res.detail() : "STEP_REPLAN";
                        outputDeadline = now + OUTPUT_SYNC_TICKS;
                        reconcileOutput(now);
                        return;
                    }
                    if ("APPROACH_TOOL_DEPLETED".equals(res.detail())) {
                        if (!replenishApproachTool())
                            finish(Phase.FAILED, "INSUFFICIENT_TOOL_DURABILITY", TaskOutcome.PATH_FAILED);
                        return;
                    }
                    if (!replan(res.detail() != null ? res.detail() : "STEP_REPLAN")) {
                        finish(Phase.FAILED, res.detail() != null ? res.detail() : "REPLAN_EXHAUSTED",
                                TaskOutcome.PATH_FAILED);
                    }
                    return;
                }
                case FAILED -> {
                    finish(Phase.FAILED,
                            res.detail() != null ? res.detail() : "STEP_FAILED", TaskOutcome.PATH_FAILED);
                    return;
                }
            }
        }
    }

    private int ownedTarget() {
        return actuator.inventorySnapshot().getOrDefault(targetItem, 0);
    }

    private boolean strict() {
        return engine.provenanceMode() == CoreEngine.ProvenanceMode.STRICT_INTEGRATED;
    }

    private boolean hasAcquisitionProof() {
        return alreadyOwnedFinalization
                || (strict() ? engine.verifiedGoalOutput(missionId) >= requiredOutput
                : correlatedOutput >= requiredOutput);
    }

    private void correlate(int transferred, int after) {
        int delta = Math.min(transferred, Math.max(0, after - stepStartCount));
        correlatedOutput = Math.min(requiredOutput, correlatedOutput + delta);
    }

    private void reconcileOutput(long now) {
        int after = ownedTarget();
        if (now < outputDeadline && (after < targetCount || strict() && !hasAcquisitionProof())) {
            Flight.event("Wait", "goal", "reason", "OUTPUT_REPLICATION", "confirmation", true);
            return;
        }
        outputDeadline = -1;
        if (pendingTransfer > 0) {
            correlate(pendingTransfer, after);
            pendingTransfer = 0;
        }
        if (after >= targetCount && hasAcquisitionProof()) {
            // In integrated worlds an authoritative transfer can arrive on the replan tick.
            if (strict()) correlatedOutput = requiredOutput;
            phase = Phase.RETURNING_HOME;
            reason = "GOAL_ACQUIRED_RETURNING_HOME";
        } else if (after < targetCount && pendingReplan != null) {
            String cause = pendingReplan;
            pendingReplan = null;
            if (!replan(cause)) finish(Phase.FAILED, cause, TaskOutcome.PATH_FAILED);
        } else {
            finish(Phase.FAILED, after < targetCount ? "GOAL_ITEM_LOST_BEFORE_HOME"
                    : strict() ? "SERVER_PROOF_MISSING" : "TARGET_POSSESSION_WITHOUT_ACQUISITION_PROOF",
                    TaskOutcome.PATH_FAILED);
        }
    }

    static StepTickResult recoverAccess(AccessFailure failure) {
        if (failure.needsTool()) return StepTickResult.replan("NO_VALID_HARVEST_TOOL");
        if (failure.alternatives() > 0) return StepTickResult.RUNNING;
        if (failure.access() == Access.UNKNOWN) {
            return failure.failedFrontiers() >= 4 ? StepTickResult.failed("FRONTIER_EXHAUSTED:" + failure.cause())
                    : StepTickResult.RUNNING;
        }
        // Allow one observation window for geometry or authorization to change.
        if (failure.idleTicks() < 80) return StepTickResult.RUNNING;
        return StepTickResult.failed(failure.access() == Access.FORBIDDEN
                ? "SOURCE_PROTECTED" : "NO_ACCESSIBLE_SOURCE");
    }

    /** Insert a self-contained field repair, or reserve a second replan to
     * account for material consumption and partial ore stock after resupply. */
    private boolean replenishApproachTool() {
        if (replans >= MAX_REPLANS) return false;
        String tool = RecipeCatalog.standard().pickaxeItemForTier(ItemRecipe.ToolTier.STONE);
        var inventory = actuator.planningInventorySnapshot();
        var replacement = planner.plan(tool, inventory.getOrDefault(tool, 0) + 1,
                inventory, actuator.hasNearbyCraftingTable(), actuator.hasNearbyFurnace(),
                actuator.availableSources(searchRadius, tool));
        if (!replacement.ok() || replacement.steps().isEmpty()) return false;
        var suffix = steps.subList(stepIndex, steps.size());
        boolean resume = StepPreparation.canInsertRepair(replacement.steps(), suffix, inventory, targetItem);
        if (!resume && replans + 2 > MAX_REPLANS) return false;
        replans++;
        Flight.plan("goal.replan", "attempt", replans, "reason", "INSUFFICIENT_TOOL_DURABILITY", "step", stepIndex);
        departureReserve = 0;
        upcoming = null;
        if (resume) {
            var combined = new java.util.ArrayList<>(replacement.steps());
            combined.addAll(suffix);
            steps = List.copyOf(combined);
        } else steps = replacement.steps();
        stepIndex = 0;
        stepStarted = false;
        reason = "REPLAN:APPROACH_TOOL_DEPLETED";
        return true;
    }

    private boolean replan(String why) {
        return replan(why, actuator.planningInventorySnapshot());
    }

    private boolean replan(String why, Map<String, Integer> inventory) {
        departureReserve = 0;
        if (replans >= MAX_REPLANS) return false;
        replans++;
        int separator = why == null ? -1 : why.indexOf(':');
        Flight.plan("goal.replan", "attempt", replans, "reason",
                Flight.code(separator < 0 ? why : why.substring(0, separator)), "step", stepIndex);
        PlanResult next = planner.plan(targetItem, targetCount,
                inventory, actuator.hasNearbyCraftingTable(), actuator.hasNearbyFurnace(), actuator.availableSources(searchRadius, targetItem));
        if (!next.ok()) {
            reason = next.failureReason();
            return false;
        }
        upcoming = null;
        steps = next.steps();
        stepIndex = 0;
        stepStarted = false;
        if (steps.isEmpty() && !hasAcquisitionProof()) {
            finish(Phase.FAILED, "TARGET_POSSESSION_WITHOUT_ACQUISITION_PROOF", TaskOutcome.PATH_FAILED);
            return true;
        }
        if (steps.isEmpty()) phase = Phase.RETURNING_HOME;
        reason = "REPLAN:" + why;
        return true;
    }

    private void finish(Phase terminal, String why, TaskOutcome outcome) {
        try {
            String actuatorPrimary = actuator.drainPrimaryStepFailure();
            if (actuatorPrimary != null) {
                failureChain.recordPrimaryBlocker(actuatorPrimary, "actuator",
                        targetItem == null ? "" : targetItem, engine.statusSnapshot().activeWorldTick());
            }
            if (terminal != Phase.SUCCEEDED && why != null) {
                failureChain.recordTerminal(why, "mission",
                        targetItem == null ? "" : targetItem, engine.statusSnapshot().activeWorldTick());
            }
            actuator.stop();
        } finally {
            boolean closed = terminal == Phase.SUCCEEDED
                    ? engine.completeGoalAtHome(taskId, epoch, missionId, correlatedOutput)
                    : engine.finishExternalTask(taskId, epoch, outcome, why);
            var settled = engine.statusSnapshot();
            if (!closed || !taskId.equals(settled.lastTaskId())) {
                terminal = Phase.CANCELLED;
                why = "CONTROL_REVOKED";
            } else if (terminal == Phase.SUCCEEDED && settled.lastTaskOutcome()
                    != (strict() ? TaskOutcome.COMPLETED_CONFIRMED : TaskOutcome.COMPLETED_HEURISTIC)) {
                terminal = Phase.FAILED;
                why = settled.lastTaskReason();
            }
            engine.forgetGoal(missionId);
            Flight.event("MissionEnded", "GOAL", "executor", terminal, "reason", Flight.code(why),
                    "firstCause", Flight.code(failureChain.firstCode() != null ? failureChain.firstCode() : why),
                    "lastCause", Flight.code(failureChain.lastBlockerCode() != null ? failureChain.lastBlockerCode() : why),
                    "terminalCause", Flight.code(why),
                    "primaryCause", Flight.code(failureChain.primaryCode() != null ? failureChain.primaryCode() : why),
                    "mode", engine.provenanceMode(), "proof", closed ? engine.proofLevel() : "UNCONFIRMED",
                    "credited", closed ? settled.lastTaskConfirmedDelta() : 0,
                    "correlated", correlatedOutput, "item", targetItem, "required", requiredOutput);
            upcoming = null;
            phase = terminal;
            reason = why;
            stepStarted = false;
        }
    }
}
