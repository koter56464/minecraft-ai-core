package dev.mcaicore;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Isolated domain prototype. No Fabric/Baritone runtime is linked in Stage A/B. */
public final class CoreEngine {
    public enum Status {
        IDLE, RUNNING, GUARD_PAUSED, GUARD_HANDOFF,
        COMPLETED, TIMEOUT_STOPPED, BLOCKED, EMERGENCY_STOPPED,
        GUARD_ACTIVE, AWAITING_EXPLICIT_COMMAND, PLANNING, FINALIZING_DROPS
    }
    public enum StopResult {
        ACCEPTED, STALE_COMMAND, GUARD_OWNS_CONTROL, NO_ACTIVE_TASK
    }
    public enum StartOutcome { ACCEPTED, BUSY }
    public enum GuardMode { NONE, SOFT_PAUSE, HARD_HANDOFF, ACTIVE, OVERRIDDEN }
    public record Token(UUID taskId, long controlEpoch) { }
    public record StartResult(StartOutcome outcome, Token token, Status status) { }
    public record TaskReport(UUID taskId, Status status, String targetItem,
                             int targetCount, int confirmedTargetCount, int elapsedTicks,
                             String blockReason, long controlEpoch, GuardMode guardMode) { }

    public static final int BOOTSTRAP_MIN_TICKS = 20;
    public static final int PLANNING_TIMEOUT = 120;
    public static final int STUCK_TIMEOUT = 60;
    public static final int LEASE_TICKS = 600;
    public static final int SETTLE_TICKS = 20;
    public static final int MAX_SETTLE_TICKS = 100;
    private static final int FINALIZING_DROPS_REPLICATION_GRACE_TICKS = 4;
    public static final int FINALIZING_DROPS_TIMEOUT = 15;
    public static final int TASK_ID_HISTORY_SIZE = 64;

    public enum Rejection {
        REJECTED_SESSION_MISMATCH, REJECTED_STALE_EPOCH, REJECTED_DUPLICATE_COMMAND,
        REJECTED_WRONG_OWNER, REJECTED_BLOCKED_AWAITING_RESET, REJECTED_PAUSED,
        REJECTED_NOT_READY, REJECTED_HUMAN_INPUT_ACTIVE, REJECTED_PREVIOUS_TASK_SETTLING,
        REJECTED_BARITONE_BUSY_EXTERNAL,
        REJECTED_DUPLICATE_TASK_ID, REJECTED_TASK_MISMATCH, REJECTED_LEASE_EXPIRED,
        REJECTED_INVALID_TARGET, REJECTED_INVALID_PARAMS
    }

    public record CommandResult(Rejection rejection, boolean retryable) {
        private static final CommandResult ACCEPTED = new CommandResult(null, false);
        public boolean accepted() { return rejection == null; }
        public String requires() {
            return rejection == Rejection.REJECTED_BLOCKED_AWAITING_RESET ? "LOCAL_EXPLICIT_RESET" : null;
        }
    }

    /** The adapter supplies focus/GUI readiness and the current local game state once per tick. */
    public record WorldTick(boolean inWorld, boolean paused, boolean localInputReady,
                            boolean playerReady, boolean worldReady, boolean baritoneReady,
                            boolean threatPresent, boolean manualMovementActive,
                            StatusSnapshot.BaritoneStatus baritone) {
        public static final WorldTick NOT_IN_WORLD = new WorldTick(false, false, false, false, false,
                false, false, false, StatusSnapshot.BaritoneStatus.INACTIVE);

        public WorldTick { Objects.requireNonNull(baritone, "baritone"); }
    }

    /** Inventory count is the raw observation for the task's target drop, not a proof count. */
    public record ProgressSample(boolean executing, double x, double y, double z,
                                 double miningProgress, String targetBlockKey,
                                 int targetInventoryCount, boolean pathStepUpdated) {
        public ProgressSample {
            if (targetInventoryCount < 0) throw new IllegalArgumentException("Negative inventory count");
        }
    }

    public record DropObservation(int brokenTargetBlocks, int targetInventoryCount, boolean relevantDropsNearby) {
        public DropObservation {
            if (brokenTargetBlocks < 0 || targetInventoryCount < 0) {
                throw new IllegalArgumentException("Negative drop observation");
            }
        }
    }

    private enum Command { START, RENEW, STOP }

    private final WorldPort world;
    private final ExternalTaskState external;
    private final Map<String, Integer> observedInventory = new HashMap<>();
    private final Map<String, Integer> confirmedMined = new HashMap<>();
    private Status status = Status.IDLE;
    private Status preGuardStatus = Status.IDLE;
    private GuardMode guardMode = GuardMode.NONE;
    private String blockReason;
    private UUID taskId;
    private long epoch;
    // An authority epoch spans task-token rotation. Any epoch change revokes the sequence.
    private boolean sequenceLease;
    private boolean sequenceTask;
    private boolean strictSettle;
    private BooleanSupplier sequenceQuota = () -> false;
    private BooleanSupplier breakClear = () -> false;
    private int elapsedTicks;
    private int maxTicks;
    private String targetItem;
    private int goal;
    private ControlManager.HumanHold humanHold = ControlManager.HumanHold.NONE;

    public CoreEngine(WorldPort world) {
        this.world = Objects.requireNonNull(world);
        external = null;
    }

    public CoreEngine(WorldPort world, BaritonePort baritone, BlockValidationPort blocks) {
        this(world, baritone, blocks, PLANNING_TIMEOUT);
    }

    public CoreEngine(WorldPort world, BaritonePort baritone, BlockValidationPort blocks, int planningTimeout) {
        this(world, baritone, blocks, planningTimeout, C3TaskReceipts.NONE);
    }

    public CoreEngine(WorldPort world, BaritonePort baritone, BlockValidationPort blocks, int planningTimeout,
                      C3TaskReceipts receipts) {
        if (planningTimeout <= 0) throw new IllegalArgumentException("Non-positive planning timeout");
        this.world = Objects.requireNonNull(world);
        external = new ExternalTaskState(Objects.requireNonNull(baritone), Objects.requireNonNull(blocks),
                planningTimeout, Objects.requireNonNull(receipts));
    }

    // Local mining only. Never replay a token across tasks, takeover or authority rotation.
    // C3 commands have independent session/epoch validation and lease semantics.
    private final java.util.LinkedHashMap<String, Token> localStarts = new java.util.LinkedHashMap<>();

    /** Replay window covers the last 64 accepted local starts in this engine. */
    public StartResult startMiningIdempotent(String commandId, String itemId, int goalCount, int tickBudget) {
        if (commandId == null || commandId.isBlank() || commandId.length() > 256)
            throw new IllegalArgumentException("Invalid command ID");
        Token previous = localStarts.get(commandId);
        if (previous != null) {
            if (controlOwner() == ControlOwner.AGENT && previous.equals(currentToken())
                    && Objects.equals(itemId, targetItem) && goalCount == goal && tickBudget == maxTicks)
                return new StartResult(StartOutcome.ACCEPTED, previous, status);
            return new StartResult(StartOutcome.BUSY, null, status);
        }
        StartResult result = tryStartMining(itemId, goalCount, tickBudget);
        if (result.outcome() == StartOutcome.ACCEPTED) {
            if (localStarts.size() >= 64) localStarts.pollFirstEntry();
            localStarts.put(commandId, result.token());
        }
        return result;
    }

    /** Preferred API for the AI bridge: BUSY is a typed outcome, never an exception. */
    public StartResult tryStartMining(String itemId, int goalCount, int tickBudget) {
        if (controlOwner() != ControlOwner.NONE) {
            return new StartResult(StartOutcome.BUSY, null, status);
        }
        if (itemId == null || itemId.isBlank() || goalCount <= 0 || tickBudget <= 0) {
            throw new IllegalArgumentException("Invalid task");
        }
        beginTask(itemId, goalCount, tickBudget, Status.RUNNING, true);
        return new StartResult(StartOutcome.ACCEPTED, new Token(taskId, epoch), status);
    }

    private Map<String, Integer> beginTask(String itemId, int goalCount, int tickBudget, Status initialStatus, boolean acquireAuthority) {
        // Snapshot first: an invalid adapter must not destroy the previous report.
        Map<String, Integer> initial = Map.copyOf(
                Objects.requireNonNull(world.inventorySnapshot(), "inventorySnapshot"));
        taskId = UUID.randomUUID();
        if (acquireAuthority) advanceEpoch();
        elapsedTicks = 0;
        maxTicks = tickBudget;
        targetItem = itemId;
        goal = goalCount;
        blockReason = null;
        observedInventory.clear();
        confirmedMined.clear();
        observedInventory.putAll(initial);
        status = initialStatus;
        return initial;
    }

    /** When shared with ControlManager, invoke the C3 entry points under its existing lock. */
    public CommandResult startExternalTask(String sessionId, long controlEpoch, String commandId,
                                           String taskId, String targetBlockId, int targetCount, int maxRadius) {
        return startExternalTask(sessionId, controlEpoch, commandId, taskId, targetBlockId, targetCount, maxRadius, false, false, DiagnosticSource.EXTERNAL);
    }

    public enum ProvenanceMode { STRICT_INTEGRATED, HEURISTIC_MULTIPLAYER }
    public enum ProofLevel { SERVER_VERIFIED, HEURISTIC_CLIENT_CORRELATED, UNCONFIRMED }

    /** Read-only evidence. A stable goal ID is never an authority token. */
    public interface GoalProofs {
        void bind(UUID mission, Token lease, String item);
        int verified(UUID mission);
        void close(UUID mission);
    }

    private ProvenanceMode provenanceMode = ProvenanceMode.HEURISTIC_MULTIPLAYER;
    private ProofLevel lastProof = ProofLevel.UNCONFIRMED;
    private GoalProofs goalProofs;
    private UUID goalId;
    private int correlatedOutput;
    private boolean goalFinalizationOnly;
    private DiagnosticSource leaseSource;
    private Token foodHandoff;
    private Token unsettled;

    public void configureProvenance(ProvenanceMode mode) {
        if (hasExternalTask()) throw new IllegalStateException("Active lease");
        provenanceMode = Objects.requireNonNull(mode);
    }

    public void configureGoalProofs(GoalProofs source) {
        if (hasExternalTask()) throw new IllegalStateException("Active lease");
        goalProofs = Objects.requireNonNull(source);
    }

    public ProvenanceMode provenanceMode() { return provenanceMode; }
    boolean isActiveGoal() { return hasExternalTask() && leaseSource == DiagnosticSource.GOAL && goalId != null; }
    public String proofLevel() { return lastProof.name(); }

    /** A terminal drain may discard outstanding receipts before the next lease checks pending(). */
    public void noteUnsettledReceipts(Token token) {
        if (token != null && token.equals(currentToken())) unsettled = token;
    }

    /** Resume binds a fresh token to the original requested deficit, never to a later inventory guess. */
    public CommandResult startGoalLease(String session, long expectedEpoch, String task,
            String item, int deficit, int radius, UUID mission) {
        Objects.requireNonNull(mission);
        var result = startAutonomousLease(session, expectedEpoch, task, item, deficit, radius, DiagnosticSource.GOAL);
        if (result.accepted()) {
            goalId = mission;
            goalFinalizationOnly = false;
            if (provenanceMode == ProvenanceMode.STRICT_INTEGRATED && goalProofs != null) {
                goalProofs.bind(mission, currentToken(), item);
            }
        }
        return result;
    }

    /** Binds a lease strictly for enchanting/equipping an item already owned in inventory (0 credited output). */
    public CommandResult startGoalFinalizationLease(String session, long expectedEpoch, String task,
            String item, int radius, UUID mission) {
        Objects.requireNonNull(mission);
        var result = startAutonomousLease(session, expectedEpoch, task, item, 1, radius, DiagnosticSource.GOAL);
        if (result.accepted()) {
            goalId = mission;
            goalFinalizationOnly = true;
        }
        return result;
    }

    public int verifiedGoalOutput(UUID mission) {
        if (mission == null || !mission.equals(goalId) || !hasExternalTask() || leaseSource != DiagnosticSource.GOAL
                || provenanceMode != ProvenanceMode.STRICT_INTEGRATED) return 0;
        // The adapter aggregates the same server receipts across leases. Never sum the two streams.
        return goalProofs == null ? confirmedDelta(external.active) : goalProofs.verified(mission);
    }

    public void forgetGoal(UUID mission) {
        if (goalProofs != null && mission != null) goalProofs.close(mission);
        if (Objects.equals(goalId, mission)) goalId = null;
    }

    /** Only the goal coordinator can attest client-correlated step output at HOME. */
    public boolean completeGoalAtHome(String task, long taskEpoch, UUID mission, int correlated) {
        if (taskEpoch != epoch || !matchesActiveTask(externalState(), task)
                || mission == null || !mission.equals(goalId) || leaseSource != DiagnosticSource.GOAL) return false;
        correlatedOutput = Math.max(0, Math.min(correlated, external.active.count));
        return finishExternalTask(task, taskEpoch, TaskOutcome.COMPLETED_CONFIRMED, "GOAL_REACHED_AT_HOME");
    }

    /** Local actuators provide an output item, not a mineable block identifier. */
    public CommandResult startAutonomousLease(String session, long expectedEpoch, String task,
            String item, int count, int radius, DiagnosticSource source) {
        if ((source != DiagnosticSource.GOAL && source != DiagnosticSource.FOOD)
                || item == null || !item.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
            return rejected(Rejection.REJECTED_INVALID_TARGET);
        }
        return startExternalTask(session, expectedEpoch, task, task, item, count, radius, true, false, source);
    }

    public enum DiagnosticSource { EXTERNAL, C4, GOAL, FOOD }

    /** C4 drives selection, routing and fixed-block mining under the ordinary external lease. */
    public CommandResult startPrototypeOakTask(String sessionId, long controlEpoch, String taskId,
                                               int targetCount, int searchRadius) {
        return startPrototypeOakTask(sessionId, controlEpoch, taskId, targetCount, searchRadius, DiagnosticSource.C4);
    }

    public CommandResult startPrototypeOakTask(String sessionId, long controlEpoch, String taskId,
                                               int targetCount, int searchRadius, DiagnosticSource source) {
        return startExternalTask(sessionId, controlEpoch, taskId, taskId, C4OakMission.OAK, targetCount, searchRadius,
                true, false, source);
    }

    void sequenceBreakSensor(BooleanSupplier sensor) {
        breakClear = Objects.requireNonNull(sensor);
    }

    boolean hasSequenceLease() { return sequenceLease; }

    WorldTick sequenceWorldReading() {
        return externalState().world;
    }

    boolean sequenceControlReady() {
        var reading = externalState().world;
        return reading.inWorld() && reading.playerReady() && reading.worldReady() && reading.baritoneReady();
    }

    CommandResult openOakSequence(String session, long expectedEpoch, String command,
                                  Consumer<C4Sequence.OpenRejection> trace) {
        var error = validateExternal(Command.START, session, expectedEpoch, command, false, trace);
        if (error != null) return error;
        var state = externalState();
        if (state.world.threatPresent()) {
            return traceOpenRejection(trace, "openOakSequence", "!threatPresent", command, expectedEpoch,
                    new CommandResult(Rejection.REJECTED_NOT_READY, true));
        }
        if (state.baritone.isExternalBusy()) {
            return traceOpenRejection(trace, "openOakSequence", "!externalBaritoneBusy", command, expectedEpoch,
                    new CommandResult(Rejection.REJECTED_BARITONE_BUSY_EXTERNAL, true));
        }
        advanceEpoch();
        sequenceLease = true;
        return CommandResult.ACCEPTED;
    }

    /** Non-mutating admission preview. Commit and receipt disposal stay in previousTaskSettled. */
    public boolean pendingSettlement() {
        var state = externalState();
        var prior = state.settling;
        if (prior == null) return false;
        long age = state.activeWorldTick - prior.terminalTick();
        return age < SETTLE_TICKS || ((strictSettle || age < MAX_SETTLE_TICKS)
                && state.receipts.pending(prior.token()) > 0);
    }

    boolean sequenceSettled() { return previousTaskSettled(externalState(), true); }

    boolean sequenceBaritoneBusy() { return externalState().baritone.isExternalBusy(); }

    boolean closeOakSequence(long expectedEpoch, String reason) {
        if (!sequenceLease || epoch != expectedEpoch) return false;
        if (sequenceTask && hasExternalTask()) {
            return finishExternalTask(external.active.id, epoch, TaskOutcome.CANCELLED_BY_STOP, reason);
        }
        advanceEpoch();
        return true;
    }

    CommandResult startSequencedOakTask(String session, long expectedEpoch, String command, String task, int radius,
                                       BooleanSupplier quota) {
        var result = startExternalTask(session, expectedEpoch, command, task, C4OakMission.OAK, C4OakMission.REQUIRED,
                radius, true, true, DiagnosticSource.C4);
        if (result.accepted()) sequenceQuota = quota;
        return result;
    }

    private CommandResult startExternalTask(String sessionId, long controlEpoch, String commandId, String taskId,
                                            String targetBlockId, int targetCount, int maxRadius, boolean prototype, boolean sequenced, DiagnosticSource source) {
        ExternalTaskState state = externalState();
        CommandResult error = validateExternal(Command.START, sessionId, controlEpoch, commandId, sequenced);
        if (error != null) return error;
        if (state.world.threatPresent()) return new CommandResult(Rejection.REJECTED_NOT_READY, true);
        var prior = state.settling;
        if (source == DiagnosticSource.FOOD && prior != null && prior.token().equals(foodHandoff)
                && !strictSettle && !state.world.paused() && breakClear.getAsBoolean()
                && state.receipts.pending(prior.token()) == 0) {
            state.receipts.settleDecision(prior.token(), state.activeWorldTick, 0, "CLEAN_FOOD_HANDOFF");
            state.settling = null;
            foodHandoff = null;
        }
        if (!previousTaskSettled(state, sequenced)) {
            return new CommandResult(Rejection.REJECTED_PREVIOUS_TASK_SETTLING, true);
        }
        if (state.baritone.isExternalBusy()) {
            return new CommandResult(Rejection.REJECTED_BARITONE_BUSY_EXTERNAL, true);
        }
        if (blank(taskId)) return rejected(Rejection.REJECTED_INVALID_PARAMS);
        if (state.hasTaskId(taskId)) return rejected(Rejection.REJECTED_DUPLICATE_TASK_ID);
        if (targetCount < 1 || targetCount > 64 || maxRadius < 1 || maxRadius > 64) {
            return rejected(Rejection.REJECTED_INVALID_PARAMS);
        }
        if (blank(targetBlockId) || targetBlockId.equals("minecraft:air")
                || targetBlockId.equals("minecraft:cave_air") || targetBlockId.equals("minecraft:void_air")) {
            return rejected(Rejection.REJECTED_INVALID_TARGET);
        }
        boolean itemLease = prototype && (source == DiagnosticSource.GOAL || source == DiagnosticSource.FOOD);
        BlockValidationPort.Block block = itemLease ? null : state.blocks.lookup(targetBlockId);
        if (!itemLease && (block == null || block.isAir() || !Float.isFinite(block.destroySpeed()) || block.destroySpeed() < 0)) {
            return rejected(Rejection.REJECTED_INVALID_TARGET);
        }
        leaseSource = source;
        goalId = null;
        goalFinalizationOnly = false;
        correlatedOutput = 0;
        unsettled = null;
        String targetItemId = itemLease || blank(block.targetItemId()) ? targetBlockId : block.targetItemId();
        Map<String, Integer> initial = beginTask(targetItemId, targetCount, 0, prototype ? Status.RUNNING : Status.PLANNING,
                !sequenced);
        sequenceTask = sequenced;
        state.rememberTaskId(taskId);
        state.active = new ExternalTaskState.Task(taskId, targetBlockId, targetCount, maxRadius,
                state.activeWorldTick, initial.getOrDefault(targetItemId, 0), report().confirmedTargetCount());
        if (Flight.enabled()) Flight.event("LeaseBound", source.name(), "task", taskId,
                "token", new Token(this.taskId, epoch), "leaseCount", targetCount, "radius", maxRadius,
                "sequence", sequenced, "item", targetItemId, "mode", provenanceMode);
        try {
            if (!prototype) state.baritone.startMine(targetBlockId, maxRadius);
        } catch (RuntimeException failure) {
            finishExternalTask(taskId, epoch, TaskOutcome.PATH_FAILED, "START_MINE_FAILED");
        }
        return CommandResult.ACCEPTED;
    }

    public CommandResult renewExternalTask(String sessionId, long controlEpoch, String commandId, String taskId) {
        return renewExternalTask(sessionId, controlEpoch, commandId, taskId, false);
    }

    CommandResult renewSequenceTask(String session, long expectedEpoch, String command, String task) {
        return renewExternalTask(session, expectedEpoch, command, task, true);
    }

    private CommandResult renewExternalTask(String sessionId, long controlEpoch, String commandId,
                                            String taskId, boolean sequenced) {
        ExternalTaskState state = externalState();
        CommandResult error = validateExternal(Command.RENEW, sessionId, controlEpoch, commandId, sequenced);
        if (error != null) return error;
        if (!matchesActiveTask(state, taskId)) return rejected(Rejection.REJECTED_TASK_MISMATCH);
        if (leaseExpired(state)) {
            finishExternalTask(taskId, epoch, TaskOutcome.TASK_LEASE_EXPIRED, "TASK_LEASE_EXPIRED");
            return rejected(Rejection.REJECTED_LEASE_EXPIRED);
        }
        state.commandIds.add(commandId);
        state.active.leaseDeadline = state.activeWorldTick + LEASE_TICKS;
        return CommandResult.ACCEPTED;
    }

    public CommandResult stopExternalTask(String sessionId, long controlEpoch, String commandId,
                                          String taskId, String reason) {
        ExternalTaskState state = externalState();
        CommandResult error = validateExternal(Command.STOP, sessionId, controlEpoch, commandId, false);
        if (error != null) return error;
        if (!matchesActiveTask(state, taskId)) return rejected(Rejection.REJECTED_TASK_MISMATCH);
        finishExternalTask(taskId, epoch, TaskOutcome.CANCELLED_BY_STOP, reason);
        return CommandResult.ACCEPTED;
    }

    private CommandResult validateExternal(Command command, String sessionId, long controlEpoch, String commandId,
                                           boolean sequenced) {
        return validateExternal(command, sessionId, controlEpoch, commandId, sequenced, null);
    }

    private static CommandResult traceOpenRejection(Consumer<C4Sequence.OpenRejection> trace, String branch,
                                                    String predicate, String commandId, long epoch, CommandResult result) {
        if (trace != null) {
            trace.accept(new C4Sequence.OpenRejection("CoreEngine." + branch, predicate, commandId, epoch,
                    result.rejection().name()));
        }
        return result;
    }

    private CommandResult validateExternal(Command command, String sessionId, long controlEpoch, String commandId,
                                           boolean sequenced, Consumer<C4Sequence.OpenRejection> trace) {
        ExternalTaskState state = externalState();
        // Step 3 precedes every command cache check.
        if (sessionId == null || !sessionId.equals(state.sessionId)) {
            return traceOpenRejection(trace, "validateExternal", "session matches", commandId, controlEpoch,
                    rejected(Rejection.REJECTED_SESSION_MISMATCH));
        }
        if (controlEpoch != epoch) {
            return traceOpenRejection(trace, "validateExternal", "epoch matches", commandId, controlEpoch,
                    rejected(Rejection.REJECTED_STALE_EPOCH));
        }
        // Step 4: only renew participates in the same-epoch replay cache.
        if (blank(commandId)) {
            return traceOpenRejection(trace, "validateExternal", "commandId present", commandId, controlEpoch,
                    rejected(Rejection.REJECTED_INVALID_PARAMS));
        }
        if (command == Command.RENEW && state.commandIds.contains(commandId)) {
            return rejected(Rejection.REJECTED_DUPLICATE_COMMAND);
        }
        // Steps 5 and 6.
        boolean starting = command == Command.START;
        if (sequenceLease != sequenced
                || controlOwner() != (starting && !sequenced ? ControlOwner.NONE : ControlOwner.AGENT)) {
            return traceOpenRejection(trace, "validateExternal", "sequenceLease matches && expected owner", commandId, controlEpoch,
                    rejected(Rejection.REJECTED_WRONG_OWNER));
        }
        if (starting && status == Status.BLOCKED) {
            return traceOpenRejection(trace, "validateExternal", "status != BLOCKED", commandId, controlEpoch,
                    rejected(Rejection.REJECTED_BLOCKED_AWAITING_RESET));
        }
        boolean allowedStatus = starting ? status == Status.IDLE || status == Status.AWAITING_EXPLICIT_COMMAND
                : activeTaskStatus();
        if (!allowedStatus) {
            return traceOpenRejection(trace, "validateExternal", "startable status", commandId, controlEpoch,
                    new CommandResult(Rejection.REJECTED_NOT_READY, command != Command.STOP));
        }
        // Steps 7 and 8: stop remains available during pause and manual input.
        if (command != Command.STOP) {
            if (starting && state.world.paused()) {
                return traceOpenRejection(trace, "validateExternal", "!paused", commandId, controlEpoch,
                        new CommandResult(Rejection.REJECTED_PAUSED, true));
            }
            if (state.world.paused() || !state.inputReady()) {
                return traceOpenRejection(trace, "validateExternal", "!paused && inputReady", commandId, controlEpoch,
                        new CommandResult(Rejection.REJECTED_NOT_READY, true));
            }
            if (state.world.manualMovementActive()) {
                return traceOpenRejection(trace, "validateExternal", "!manualMovementActive", commandId, controlEpoch,
                    new CommandResult(Rejection.REJECTED_HUMAN_INPUT_ACTIVE, starting));
            }
        }
        return null;
    }

    private static CommandResult rejected(Rejection code) { return new CommandResult(code, false); }
    private static boolean blank(String value) { return value == null || value.isBlank(); }

    private static boolean matchesActiveTask(ExternalTaskState state, String taskId) {
        return state.active != null && state.active.id.equals(taskId);
    }

    private static boolean leaseExpired(ExternalTaskState state) {
        return state.activeWorldTick >= state.active.leaseDeadline;
    }

    public boolean acceptsExternalPickup(Token token) {
        return hasExternalTask() && token != null && token.equals(currentToken()) && !leaseExpired(external);
    }

    private boolean previousTaskSettled(ExternalTaskState state, boolean sequenced) {
        var settling = state.settling;
        boolean strict = strictSettle || sequenced;
        if (strict && (state.world.paused() || !breakClear.getAsBoolean())) return false;
        if (settling == null) return true;
        long elapsed = state.activeWorldTick - settling.terminalTick();
        int remaining = state.receipts.pending(settling.token());
        String reason;
        if (!strict && elapsed >= MAX_SETTLE_TICKS && remaining > 0) {
            state.receipts.discard(settling.token());
            reason = "TIMEOUT_DISCARDED";
        } else if (elapsed < SETTLE_TICKS) {
            reason = "MIN_INTERVAL";
        } else {
            reason = remaining == 0 ? "SETTLED" : "PENDING_RECEIPTS";
        }
        state.receipts.settleDecision(settling.token(), state.activeWorldTick, remaining, reason);
        if (reason.equals("SETTLED") || reason.equals("TIMEOUT_DISCARDED")) {
            state.settling = null;
            strictSettle = false;
        }
        return state.settling == null;
    }

    private ExternalTaskState externalState() {
        if (external == null) throw new IllegalStateException("C3 ports are not configured");
        return external;
    }

    /** Samples the clock before commands and terminal observations are processed for this tick. */
    public void observeWorldTick(String sessionId, WorldTick reading) {
        if (blank(sessionId)) throw new IllegalArgumentException("Missing session ID");
        Objects.requireNonNull(reading, "reading");
        ExternalTaskState state = externalState();
        if (!sessionId.equals(state.sessionId)) {
            try {
                disconnectExternalTask(state);
                if (state.sessionId != null) resetExternalSessionControl();
            } finally {
                state.resetSession(sessionId);
                strictSettle = false;
                lastProof = ProofLevel.UNCONFIRMED;
                state.world = reading;
            }
            return;
        }
        state.world = reading;
        if (!reading.inWorld()) disconnectExternalTask(state);
        else if (!reading.paused()) state.activeWorldTick++;
    }

    private void disconnectExternalTask(ExternalTaskState state) {
        if (state.active != null) {
            finishExternalTask(state.active.id, epoch, TaskOutcome.CANCELLED_BY_DISCONNECT, "WORLD_DISCONNECTED");
        }
    }

    /** Called by the local adapter when it observes a different player life or dimension. */
    public boolean revokeExternalForRespawn() {
        var state = externalState();
        if (state.active != null) {
            return finishExternalTask(state.active.id, epoch, TaskOutcome.CANCELLED_BY_RESPAWN, "PLAYER_LIFE_CHANGED");
        }
        if (sequenceLease) return closeOakSequence(epoch, "PLAYER_LIFE_CHANGED");
        var owner = controlOwner();
        if (owner == ControlOwner.HUMAN) {
            guardMode = GuardMode.NONE;
            preGuardStatus = Status.IDLE;
        }
        if (owner != ControlOwner.GUARD) return false;
        advanceEpoch();
        guardMode = GuardMode.NONE;
        status = Status.AWAITING_EXPLICIT_COMMAND;
        blockReason = null;
        return true;
    }

    /** A dimension replacement rotates the session but keeps the last terminal and its settle window. */
    public void rotateExternalDimension(String nextSession) {
        var state = externalState();
        if (blank(nextSession) || state.active != null) throw new IllegalStateException("Dimension still owns a task");
        var terminal = state.last;
        var settling = state.settling;
        long previousTick = state.activeWorldTick;
        state.resetSession(nextSession);
        state.world = WorldTick.NOT_IN_WORLD;
        state.last = terminal;
        if (settling != null) {
            state.settling = new ExternalTaskState.Settling(settling.token(), settling.terminalTick() - previousTick);
        }
    }

    /** Refreshes threat/route signals after Guard without spending another world tick. */
    public void refreshWorldReading(WorldTick reading) {
        externalState().world = Objects.requireNonNull(reading);
    }

    private void resetExternalSessionControl() {
        boolean hadOwner = controlOwner() != ControlOwner.NONE;
        if (hadOwner) advanceEpoch();
        humanHold = ControlManager.HumanHold.NONE;
        guardMode = GuardMode.NONE;
        preGuardStatus = Status.IDLE;
        status = Status.IDLE;
        taskId = null;
        blockReason = null;
        if (hadOwner) world.stopAllMovement();
    }

    public void tickExternalTask(ProgressSample progress) {
        tickExternalTask(progress, null);
    }

    public void tickExternalTask(ProgressSample progress, DropObservation drops) {
        ExternalTaskState state = externalState();
        var task = state.active;
        if (task == null || !state.world.inWorld() || state.world.paused()) return;
        if (state.world.manualMovementActive()) {
            finishExternalTask(task.id, epoch, TaskOutcome.CANCELLED_BY_HUMAN, "HUMAN_MANUAL_INPUT");
            return;
        }
        if (leaseExpired(state)) {
            finishExternalTask(task.id, epoch, TaskOutcome.TASK_LEASE_EXPIRED, "TASK_LEASE_EXPIRED");
            return;
        }
        long now = state.activeWorldTick;
        if (status == Status.FINALIZING_DROPS) {
            task.observe(progress, now);
            finishDrops(state, task, drops);
            return;
        }
        if (drops != null && drops.brokenTargetBlocks() >= task.count) {
            task.observe(progress, now);
            task.finalizingTick = now;
            task.entryInventoryTargetCount = drops.targetInventoryCount();
            task.pickupObservedDuringFinalization = task.mined > confirmedDelta(task);
            status = Status.FINALIZING_DROPS;
            state.baritone.cancelBaritoneRoute();
            finishDrops(state, task, null);
            return;
        }
        if (status == Status.PLANNING) {
            if (progress != null && progress.executing()) {
                status = Status.RUNNING;
                task.lastProgressTick = now;
            } else if (now - task.startTick >= state.planningTimeout) {
                finishExternalTask(task.id, epoch, TaskOutcome.PLANNING_TIMEOUT, "PLANNING_TIMEOUT");
                return;
            }
        }
        task.observe(progress, now);
        if (status == Status.RUNNING && now - task.lastProgressTick >= STUCK_TIMEOUT) {
            finishExternalTask(task.id, epoch, TaskOutcome.STUCK_TIMEOUT, "STUCK_TIMEOUT");
        }
    }

    private void finishDrops(ExternalTaskState state, ExternalTaskState.Task task, DropObservation drops) {
        if (drops != null && drops.targetInventoryCount() > task.entryInventoryTargetCount) {
            task.pickupObservedDuringFinalization = true;
        }
        boolean confirmed = confirmedDelta(task) >= task.count;
        long finalizingTicks = state.activeWorldTick - task.finalizingTick;
        boolean timedOut = finalizingTicks >= FINALIZING_DROPS_TIMEOUT;
        boolean noPendingDrop = drops != null && finalizingTicks > FINALIZING_DROPS_REPLICATION_GRACE_TICKS
                && !drops.relevantDropsNearby() && !task.pickupObservedDuringFinalization;
        if (confirmed || timedOut || noPendingDrop) {
            TaskOutcome outcome = confirmed ? TaskOutcome.COMPLETED_CONFIRMED : TaskOutcome.COMPLETED_UNCONFIRMED;
            String reason = confirmed ? "CONFIRMED_DROPS" : timedOut ? "FINALIZING_DROPS_TIMEOUT" : "NO_PENDING_DROPS";
            finishExternalTask(task.id, epoch, outcome, reason);
        }
    }

    private int confirmedDelta(ExternalTaskState.Task task) {
        return report().confirmedTargetCount() - task.confirmedBaseline;
    }

    /** Trusted local lifecycle notification. The task ID and epoch fence delayed terminal events. */
    public boolean finishExternalTask(String taskId, long taskEpoch, TaskOutcome outcome, String reason) {
        ExternalTaskState state = externalState();
        if (taskEpoch != epoch || !matchesActiveTask(state, taskId)) return false;
        Objects.requireNonNull(outcome, "outcome");
        // Derived only from witnessed autonomous output. A caller cannot assert this outcome.
        if (outcome == TaskOutcome.COMPLETED_HEURISTIC) return false;
        if (outcome == TaskOutcome.CANCELLED_BY_GUARD) {
            acquireSurvivalGuard(reason);
            return true;
        }
        boolean keepSequence = sequenceTask && outcome == TaskOutcome.COMPLETED_CONFIRMED;
        closeExternalTask(outcome, reason, () -> {
            switch (outcome) {
                case CANCELLED_BY_HUMAN -> {
                    humanHold = ControlManager.HumanHold.CANCELLED;
                    status = Status.BLOCKED;
                }
                case TASK_LEASE_EXPIRED, CANCELLED_BY_RESPAWN -> status = Status.AWAITING_EXPLICIT_COMMAND;
                default -> status = Status.IDLE;
            }
            blockReason = status == Status.BLOCKED ? reason : null;
            this.taskId = null;
            if (!keepSequence) advanceEpoch();
        });
        return true;
    }

    private void closeExternalTask(TaskOutcome outcome, String reason, Runnable transition) {
        if (!hasExternalTask()) {
            transition.run();
            return;
        }
        var task = external.active;
        var token = new Token(taskId, epoch);
        boolean sequenced = sequenceTask;
        try {
            external.receipts.withTerminalFence(() -> {
                try {
                    external.receipts.drain(token, external.activeWorldTick, !leaseExpired(external));
                } finally {
                    int delta = confirmedDelta(task);
                    var terminal = outcome;
                    String terminalReason = reason;
                    if (sequenced && outcome == TaskOutcome.COMPLETED_CONFIRMED && !sequenceQuota.getAsBoolean()) {
                        terminal = TaskOutcome.COMPLETED_UNCONFIRMED;
                        terminalReason = "SESSION_PROOF_UNAVAILABLE";
                    }
                    lastProof = ProofLevel.UNCONFIRMED;
                    boolean completed = outcome == TaskOutcome.COMPLETED_CONFIRMED
                            || outcome == TaskOutcome.COMPLETED_UNCONFIRMED;
                    if (leaseSource == DiagnosticSource.GOAL) {
                        delta = goalFinalizationOnly ? 0 : Math.min(task.count, verifiedGoalOutput(goalId));
                        if (completed) {
                            if (goalFinalizationOnly) {
                                if (!"GOAL_REACHED_AT_HOME".equals(reason) || leaseExpired(external)) {
                                    terminal = TaskOutcome.COMPLETED_UNCONFIRMED;
                                    terminalReason = "GOAL_FINALIZATION_UNCONFIRMED";
                                } else if (provenanceMode == ProvenanceMode.HEURISTIC_MULTIPLAYER) {
                                    terminal = TaskOutcome.COMPLETED_HEURISTIC;
                                    lastProof = ProofLevel.HEURISTIC_CLIENT_CORRELATED;
                                } else {
                                    terminal = TaskOutcome.COMPLETED_CONFIRMED;
                                    lastProof = ProofLevel.SERVER_VERIFIED;
                                }
                            } else if (correlatedOutput < task.count || !"GOAL_REACHED_AT_HOME".equals(reason)
                                    || leaseExpired(external)) {
                                terminal = TaskOutcome.COMPLETED_UNCONFIRMED;
                                terminalReason = "GOAL_OUTPUT_UNCONFIRMED";
                            } else if (provenanceMode == ProvenanceMode.HEURISTIC_MULTIPLAYER) {
                                terminal = TaskOutcome.COMPLETED_HEURISTIC;
                                lastProof = ProofLevel.HEURISTIC_CLIENT_CORRELATED;
                            } else if (delta >= task.count) {
                                terminal = TaskOutcome.COMPLETED_CONFIRMED;
                                lastProof = ProofLevel.SERVER_VERIFIED;
                            } else {
                                terminal = TaskOutcome.COMPLETED_UNCONFIRMED;
                                terminalReason = "SERVER_PROOF_MISSING";
                            }
                        }
                    } else if (leaseSource == DiagnosticSource.FOOD && completed) {
                        // This is a nutritional reserve, not a counted mining drop.
                        terminal = TaskOutcome.COMPLETED_UNCONFIRMED;
                        delta = 0;
                    } else if (!sequenced && completed) {
                        if (delta >= task.count) {
                            terminal = TaskOutcome.COMPLETED_CONFIRMED;
                            terminalReason = "CONFIRMED_DROPS";
                        } else {
                            terminal = TaskOutcome.COMPLETED_UNCONFIRMED;
                            if (outcome == TaskOutcome.COMPLETED_CONFIRMED) terminalReason = "UNCONFIRMED_DROPS";
                        }
                    }
                    if (terminal == TaskOutcome.COMPLETED_CONFIRMED && provenanceMode == ProvenanceMode.STRICT_INTEGRATED)
                        lastProof = ProofLevel.SERVER_VERIFIED;
                    external.last = new ExternalTaskState.Finished(task.id, terminal,
                            blank(terminalReason) ? terminal.name() : terminalReason, task.mined, delta);
                    if (Flight.enabled()) Flight.event("LeaseEnded", "engine", "executor", terminal,
                            "reason", Flight.code(terminalReason), "credited", delta, "correlated", correlatedOutput,
                            "proof", lastProof, "mode", provenanceMode, "item", targetItem);
                    external.active = null;
                    foodHandoff = leaseSource == DiagnosticSource.GOAL && terminal == TaskOutcome.CANCELLED_BY_STOP
                            && "SURVIVAL_FOOD_PREEMPT".equals(terminalReason) && !token.equals(unsettled)
                            && external.receipts.pending(token) == 0 ? token : null;
                    if (sequenced) strictSettle = true;
                    if (sequenced || switch (terminal) {
                        case CANCELLED_BY_HUMAN, CANCELLED_BY_GUARD, CANCELLED_BY_STOP,
                                CANCELLED_BY_RESPAWN, CANCELLED_BY_DEATH -> true;
                        default -> false;
                    }) external.settling = new ExternalTaskState.Settling(token, external.activeWorldTick);
                    try {
                        transition.run();
                    } finally {
                        sequenceTask = false;
                        sequenceQuota = () -> false;
                        external.receipts.release(token);
                    }
                }
            });
        } finally {
            external.baritone.cancelBaritoneRoute();
        }
    }

    public StatusSnapshot statusSnapshot() {
        return statusSnapshot(externalState().world.baritone());
    }

    public StatusSnapshot statusSnapshot(StatusSnapshot.BaritoneStatus baritone) {
        ExternalTaskState state = externalState();
        var active = state.active;
        var last = state.last;
        var reading = state.world;
        ControlOwner owner = controlOwner();
        return new StatusSnapshot(state.sessionId, epoch, owner, humanHold, status,
                reading.inWorld(), reading.paused(), state.inputReady(), state.activeWorldTick,
                owner == ControlOwner.GUARD, reading.threatPresent(), reading.manualMovementActive(),
                Objects.requireNonNull(baritone), active == null ? null : active.id, active == null ? null : active.block,
                active == null ? null : active.count, active == null ? null : active.radius,
                active == null ? null : active.mined,
                active == null ? null : Math.max(0L, active.leaseDeadline - state.activeWorldTick),
                last == null ? null : last.id(), last == null ? null : last.outcome(),
                last == null ? null : last.reason(), last == null ? null : last.mined(),
                last == null ? null : last.confirmedDelta());
    }

    private void advanceEpoch() {
        boolean idleSequence = sequenceLease && !sequenceTask;
        sequenceLease = false;
        epoch++;
        if (external != null) external.commandIds.clear();
        if (idleSequence && !hasExternalTask() && !external.baritone.isExternalBusy()) {
            external.baritone.cancelBaritoneRoute();
        }
    }

    ControlOwner controlOwner() {
        if (humanHold != ControlManager.HumanHold.NONE) return ControlOwner.HUMAN;
        if (guardMode != GuardMode.NONE) return ControlOwner.GUARD;
        return sequenceLease || currentToken() != null ? ControlOwner.AGENT : ControlOwner.NONE;
    }

    private boolean activeTaskStatus() {
        return status == Status.PLANNING || status == Status.RUNNING || status == Status.FINALIZING_DROPS;
    }

    ControlManager.HumanHold humanHold() { return humanHold; }
    void setHumanHold(ControlManager.HumanHold hold) { humanHold = hold; }

    /** Compatibility for Stage A callers. Use tryStartMining for typed rejection. */
    public Token startMining(String itemId, int goalCount, int tickBudget) {
        return tryStartMining(itemId, goalCount, tickBudget).token();
    }

    /**
     * Must be called ONLY for an independently verified mined-item pickup.
     * Chest transfers/crafting must use onVerifiedNonMiningInventoryChange.
     */
    public void onVerifiedMiningPickup(String itemId) {
        if (!canAcceptVerifiedPickups() || guardMode != GuardMode.NONE) return;
        Objects.requireNonNull(itemId, "itemId");
        int previous = observedInventory.getOrDefault(itemId, 0);
        int now = world.inventoryCount(itemId);
        if (now > previous) confirmedMined.merge(itemId, now - previous, Integer::sum);
        observedInventory.put(itemId, now);
        if (!hasExternalTask() && confirmedMined(targetItem) >= goal) {
            status = Status.COMPLETED;
            world.stopTaskMovement();
        }
    }

    /** Update observed inventory after verified non-mining changes: chest/craft/drop. */
    public void onVerifiedNonMiningInventoryChange(String itemId) {
        if (canAcceptVerifiedPickups() || guardMode != GuardMode.NONE) {
            observedInventory.put(Objects.requireNonNull(itemId), world.inventoryCount(itemId));
        }
    }

    public void tick() {
        if (hasExternalTask()) return;
        if (guardMode == GuardMode.ACTIVE || guardMode == GuardMode.OVERRIDDEN) return;
        if (guardMode != GuardMode.NONE) {
            world.performGuardStep();
            if (world.isGuardSafetyRestored()) releaseGuardAfterRevalidation();
            return;
        }
        if (status != Status.RUNNING) return;
        if (!world.hasUsablePickaxe()) {
            blockReason = "PICKAXE_BROKEN";
            status = Status.BLOCKED;
            world.stopTaskMovement();
            return;
        }
        elapsedTicks++;
        if (elapsedTicks >= maxTicks) {
            status = Status.TIMEOUT_STOPPED;
            world.stopTaskMovement();
        }
    }

    /** SOFT_PAUSE requires the WorldPort to send the actual navigation pause. */
    public void softPauseForGuard() {
        if (guardMode != GuardMode.NONE || humanHold != ControlManager.HumanHold.NONE) return;
        if (hasExternalTask()) {
            acquireSurvivalGuard("GUARD_SOFT_PAUSE");
            return;
        }
        preGuardStatus = status;
        guardMode = GuardMode.SOFT_PAUSE;
        advanceEpoch();
        status = Status.GUARD_PAUSED;
        world.pauseTaskMovement();
    }

    /** HARD_HANDOFF completely gives navigation control to safety Guard. */
    public void hardHandoffToGuard() {
        if (humanHold != ControlManager.HumanHold.NONE || guardMode == GuardMode.HARD_HANDOFF) return;
        if (hasExternalTask()) {
            acquireSurvivalGuard("GUARD_HARD_HANDOFF");
            return;
        }
        if (guardMode == GuardMode.NONE) preGuardStatus = status;
        guardMode = GuardMode.HARD_HANDOFF;
        advanceEpoch();
        status = Status.GUARD_HANDOFF;
        world.stopTaskMovement();
    }

    private void releaseGuardAfterRevalidation() {
        // Called only from the Guard's own tick after the safety predicate is true.
        guardMode = GuardMode.NONE;
        advanceEpoch(); // Never revive a pre-handoff command token.
        if (preGuardStatus != Status.RUNNING) {
            status = preGuardStatus; // Don't resurrect finished, blocked or timed-out work.
            return;
        }
        if (!world.hasUsablePickaxe()) {
            status = Status.BLOCKED;
            blockReason = "PICKAXE_BROKEN";
            world.stopTaskMovement();
            return;
        }
        status = Status.RUNNING;
        world.resumeOrReplanTaskMovement();
    }

    /**
     * ONLY the physical/local user control adapter may call this method.
     * Never map it to an AI/MCP tool or untrusted network command.
     */
    public void onLocalUserEmergencyStop() {
        if (status == Status.EMERGENCY_STOPPED) return;
        String reason = "USER_EMERGENCY_STOP";
        try {
            boolean clearTask = hasExternalTask();
            closeExternalTask(TaskOutcome.CANCELLED_BY_HUMAN, reason, () -> {
                advanceEpoch();
                humanHold = ControlManager.HumanHold.EMERGENCY_STOP;
                guardMode = guardMode == GuardMode.ACTIVE || guardMode == GuardMode.OVERRIDDEN
                        ? GuardMode.OVERRIDDEN : GuardMode.NONE;
                status = Status.EMERGENCY_STOPPED;
                blockReason = reason;
                if (clearTask) taskId = null;
            });
        } finally {
            world.stopAllMovement();
        }
    }

    /** Local-user-only reset. An AI command cannot restart emergency-stopped work. */
    public void onLocalUserClearEmergencyStop() {
        if (status != Status.EMERGENCY_STOPPED) return;
        resetLocalControl();
    }

    void resetLocalControl() {
        advanceEpoch();
        humanHold = ControlManager.HumanHold.NONE;
        guardMode = GuardMode.NONE;
        status = Status.IDLE;
        blockReason = null;
        taskId = null;
    }

    /**
     * Stage C1 additive entry point, called ONLY by {@link ControlManager} under
     * its monitor. Advances controlEpoch (the single epoch source) so that every
     * previously issued Token becomes stale. A RUNNING task is stopped as BLOCKED
     * with {@code reason}; a task parked behind the Guard is re-marked BLOCKED so
     * that Guard release can never resume it. The Guard's own movement and an
     * EMERGENCY_STOPPED latch are preserved.
     *
     * @return true if a running or Guard-parked task was revoked
     */
    public boolean revokeTaskControl(String reason) {
        return revokeTaskControl(reason, TaskOutcome.CANCELLED_BY_STOP);
    }

    boolean revokeTaskControl(String reason, TaskOutcome outcome) {
        Objects.requireNonNull(reason, "reason");
        if (hasExternalTask()) {
            return finishExternalTask(external.active.id, epoch, outcome, reason);
        }
        advanceEpoch();
        if (guardMode == GuardMode.NONE) {
            if (status != Status.RUNNING) return false;
            status = Status.BLOCKED;
            blockReason = reason;
            world.stopTaskMovement();
            return true;
        }
        if (preGuardStatus != Status.RUNNING) return false;
        preGuardStatus = Status.BLOCKED;
        blockReason = reason;
        // SOFT_PAUSE only paused the task route: cancel it, or unpausing on Guard
        // release would let the old task navigation continue. HARD_HANDOFF has
        // already cancelled task movement and now runs the Guard's own route.
        if (guardMode == GuardMode.SOFT_PAUSE) world.stopTaskMovement();
        return true;
    }

    boolean hasRunningOrParkedTask() {
        return guardMode == GuardMode.NONE ? sequenceLease || activeTaskStatus() : preGuardStatus == Status.RUNNING;
    }

    boolean hasExternalTask() { return external != null && external.active != null; }

    void acquireSurvivalGuard(String reason) {
        try {
            closeExternalTask(TaskOutcome.CANCELLED_BY_GUARD, reason, () -> {
                advanceEpoch();
                taskId = null;
                preGuardStatus = Status.IDLE;
                guardMode = GuardMode.ACTIVE;
                status = Status.GUARD_ACTIVE;
                blockReason = reason;
            });
        } finally {
            world.stopAllMovement();
        }
    }

    void releaseSurvivalGuard(boolean humanOverride, String reason) {
        advanceEpoch();
        guardMode = humanOverride && guardMode == GuardMode.ACTIVE ? GuardMode.OVERRIDDEN : GuardMode.NONE;
        preGuardStatus = Status.IDLE;
        status = humanOverride ? Status.BLOCKED : Status.AWAITING_EXPLICIT_COMMAND;
        blockReason = humanOverride ? reason : null;
        world.stopAllMovement();
    }

    boolean clearAwaitingExplicitCommand() {
        if (status != Status.AWAITING_EXPLICIT_COMMAND || controlOwner() != ControlOwner.NONE) return false;
        advanceEpoch();
        status = Status.IDLE;
        return true;
    }

    public StopResult stopTask(Token token) {
        if (taskId == null) return StopResult.NO_ACTIVE_TASK;
        if (token == null || !taskId.equals(token.taskId()) || epoch != token.controlEpoch()) {
            return StopResult.STALE_COMMAND;
        }
        if (guardMode != GuardMode.NONE) return StopResult.GUARD_OWNS_CONTROL;
        if (hasExternalTask()) {
            finishExternalTask(external.active.id, epoch, TaskOutcome.CANCELLED_BY_STOP, "STOP_REQUESTED");
            return StopResult.ACCEPTED;
        }
        if (status != Status.RUNNING) return StopResult.NO_ACTIVE_TASK;
        status = Status.BLOCKED;
        blockReason = "STOP_REQUESTED";
        world.stopTaskMovement();
        return StopResult.ACCEPTED;
    }

    /** Issued only for a running task or a C3 task in planning. */
    public Token currentToken() {
        if (!activeTaskStatus() || guardMode != GuardMode.NONE || taskId == null) return null;
        return new Token(taskId, epoch);
    }

    public TaskReport report() {
        return new TaskReport(taskId, status, targetItem, goal, confirmedMined(targetItem),
                elapsedTicks, blockReason, epoch, guardMode);
    }
    /** Legacy Stage B attribution sees a live C3 task as RUNNING. */
    public Status status() { return canAcceptVerifiedPickups() ? Status.RUNNING : status; }
    private boolean canAcceptVerifiedPickups() { return activeTaskStatus(); }
    public String blockReason() { return blockReason; }
    public int confirmedMined(String itemId) { return confirmedMined.getOrDefault(itemId, 0); }
    public int elapsedTicks() { return elapsedTicks; }
    public boolean guardOwnsControl() {
        return guardMode == GuardMode.HARD_HANDOFF || guardMode == GuardMode.ACTIVE;
    }
    public GuardMode guardMode() { return guardMode; }
}
