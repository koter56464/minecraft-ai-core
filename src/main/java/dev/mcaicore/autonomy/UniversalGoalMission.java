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
    private static final int MAX_SUSPENDED_TICKS = 2400;

    public enum Phase { IDLE, PLANNING, EXECUTING, RETURNING_HOME, SUSPENDED, SUCCEEDED, FAILED, CANCELLED }

    public enum StepOutcome { RUNNING, STEP_COMPLETED, REPLAN_NEEDED, FAILED }

    public record StepTickResult(StepOutcome outcome, String detail) {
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
        boolean hasNearbyCraftingTable();
        default Predicate<ItemRecipe.GatherSource> availableSources(int radius) { return source -> true; }
        default StepTickResult initializeHome(long tick) { return StepTickResult.COMPLETED; }
        default StepTickResult exploreForSources(int radius, long tick) {
            return StepTickResult.failed("NO_OBSERVED_SOURCE");
        }
        default StepTickResult returnHome(long tick) { return StepTickResult.COMPLETED; }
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
    private boolean homeInitialized;
    private boolean targetAcquisitionConfirmed;
    private boolean planningAfterExploration;
    private long safetyClearSince;
    private long suspendedAt;
    private BooleanSupplier survivalBusy = () -> false;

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

        PlanResult plan = planner.plan(normalized, desiredTotalCount,
                actuator.planningInventorySnapshot(), actuator.hasNearbyCraftingTable(), actuator.availableSources(clampedRadius));
        if (!plan.ok() && !missingObservedSource(plan)) {
            feedback.accept(plan.failureReason());
            return false;
        }
        if (plan.ok() && plan.steps().isEmpty()) {
            targetItem = plan.targetItem();
            targetCount = plan.targetCount();
            steps = List.of();
            stepIndex = 0;
            phase = Phase.SUCCEEDED;
            reason = "ALREADY_SATISFIED";
            return true;
        }

        session = requestedSession;
        targetItem = plan.targetItem();
        targetCount = plan.targetCount();
        searchRadius = clampedRadius;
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
        targetAcquisitionConfirmed = false;
        planningAfterExploration = false;
        phase = plan.ok() ? Phase.EXECUTING : Phase.PLANNING;
        return true;
    }

    private boolean acquireLease(StatusSnapshot snapshot) {
        String nextTask = "goal-" + UUID.randomUUID();
        var result = engine.startPrototypeOakTask(session, snapshot.controlEpoch(), nextTask,
                Math.clamp(targetCount, 1, 64), searchRadius, CoreEngine.DiagnosticSource.GOAL);
        if (!result.accepted()) {
            feedback.accept("ENGINE_" + result.rejection());
            return false;
        }
        taskId = nextTask;
        epoch = engine.statusSnapshot().controlEpoch();
        renewAt = snapshot.activeWorldTick() + C4OakMission.RENEW_INTERVAL;
        return true;
    }

    private boolean missingObservedSource(PlanResult plan) {
        return !plan.ok() && planner.plan(plan.targetItem(), plan.targetCount(),
                actuator.planningInventorySnapshot(), actuator.hasNearbyCraftingTable(), source -> true).ok();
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
        if (survivalBusy.getAsBoolean()) {
            Flight.event("Wait", "goal", "reason", "SURVIVAL_BUSY", "confirmation", false);
            safetyClearSince = -1;
            suspendedAt = snapshot.activeWorldTick();
            return;
        }
        if (snapshot.owner() == ControlOwner.AGENT || snapshot.activeTaskId() != null) {
            cancel("REPLACED_WHILE_SUSPENDED");
            return;
        }
        if (snapshot.activeWorldTick() - suspendedAt > MAX_SUSPENDED_TICKS) {
            cancel("ENVIRONMENTAL_RECOVERY_TIMEOUT");
            return;
        }
        if (snapshot.owner() != ControlOwner.NONE || snapshot.paused() || !snapshot.inputReady()
                || snapshot.threatPresent()) {
            safetyClearSince = -1;
            return;
        }
        long now = snapshot.activeWorldTick();
        if (safetyClearSince < 0) safetyClearSince = now;
        if (now - safetyClearSince < GUARD_CLEAR_TICKS) return;
        if (!acquireLease(snapshot)) {
            cancel("RECOVERY_LEASE_REJECTED");
            return;
        }
        phase = suspendedPhase;
        reason = "SAFETY_RESTORED";
    }

    public void cancel(String why) {
        if (!active()) return;
        try {
            actuator.stop();
        } finally {
            Flight.event("MissionEnded", "GOAL", "executor", "CANCELLED");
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
            return;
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

        if (phase == Phase.RETURNING_HOME) {
            StepTickResult arrival = actuator.returnHome(now);
            if (arrival.outcome() == StepOutcome.STEP_COMPLETED) {
                if (!targetAcquisitionConfirmed) {
                    finish(Phase.FAILED, "TARGET_POSSESSION_WITHOUT_ACQUISITION_PROOF", TaskOutcome.PATH_FAILED);
                } else if (actuator.inventorySnapshot().getOrDefault(targetItem, 0) >= targetCount) {
                    finish(Phase.SUCCEEDED, "GOAL_REACHED_AT_HOME", TaskOutcome.COMPLETED_CONFIRMED);
                } else {
                    finish(Phase.FAILED, "GOAL_ITEM_LOST_BEFORE_HOME", TaskOutcome.PATH_FAILED);
                }
            } else if (arrival.outcome() != StepOutcome.RUNNING) {
                finish(Phase.FAILED, arrival.detail(), TaskOutcome.PATH_FAILED);
            }
            return;
        }

        if (phase == Phase.PLANNING) {
            if (!planningAfterExploration) {
                PlanResult plan = planner.plan(targetItem, targetCount, actuator.planningInventorySnapshot(),
                        actuator.hasNearbyCraftingTable(), actuator.availableSources(searchRadius));
                if (plan.ok()) {
                    actuator.stop();
                    steps = plan.steps();
                    phase = steps.isEmpty() ? Phase.RETURNING_HOME : Phase.EXECUTING;
                    if (phase == Phase.RETURNING_HOME) return;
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
                if (exploration.outcome() == StepOutcome.STEP_COMPLETED) planningAfterExploration = false;
                else if (exploration.outcome() != StepOutcome.RUNNING) {
                    finish(Phase.FAILED, exploration.detail(), TaskOutcome.PATH_FAILED);
                }
                return;
            }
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
                actuator.beginStep(current, searchRadius, now);
                stepStarted = true;
            }

            StepTickResult res = actuator.tickStep(current, now);
            switch (res.outcome()) {
                case RUNNING -> { return; }
                case STEP_COMPLETED -> {
                    actuator.stop();
                    stepIndex++;
                    stepStarted = false;
                    int afterHave = actuator.inventorySnapshot().getOrDefault(targetItem, 0);
                    if (targetItem.equals(current.outputItem()) && afterHave >= targetCount) {
                        targetAcquisitionConfirmed = true;
                        phase = Phase.RETURNING_HOME;
                        reason = "GOAL_ACQUIRED_RETURNING_HOME";
                        return;
                    }
                    // Continue loop to begin next step on the same tick!
                }
                case REPLAN_NEEDED -> {
                    actuator.stop();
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

    private boolean replan(String why) {
        if (replans >= MAX_REPLANS) return false;
        replans++;
        PlanResult next = planner.plan(targetItem, targetCount,
                actuator.planningInventorySnapshot(), actuator.hasNearbyCraftingTable(), actuator.availableSources(searchRadius));
        if (!next.ok()) {
            reason = next.failureReason();
            return false;
        }
        steps = next.steps();
        stepIndex = 0;
        stepStarted = false;
        if (steps.isEmpty()) phase = Phase.RETURNING_HOME;
        reason = "REPLAN:" + why;
        return true;
    }

    private void finish(Phase terminal, String why, TaskOutcome outcome) {
        try {
            actuator.stop();
        } finally {
            engine.finishExternalTask(taskId, epoch, outcome, why);
            Flight.event("MissionEnded", "GOAL", "executor", terminal, "reason", Flight.code(why));
            phase = terminal;
            reason = why;
            stepStarted = false;
        }
    }
}
