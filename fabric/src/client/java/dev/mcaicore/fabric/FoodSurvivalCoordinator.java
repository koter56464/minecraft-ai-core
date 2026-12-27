package dev.mcaicore.fabric;

import dev.mcaicore.C4OakMission;
import dev.mcaicore.ControlManager.HumanHold;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.Flight;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.FoodChainPolicy;
import dev.mcaicore.autonomy.FoodPolicy;
import dev.mcaicore.autonomy.UniversalGoalMission;
import dev.mcaicore.autonomy.UniversalGoalMission.StepOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import org.slf4j.Logger;

/**
 * Autonomous food acquisition and replenishment coordinator modeled on AltoClef's
 * {@code FoodChain}, operating independently of any current mission under
 * {@link CoreEngine} lease and {@link dev.mcaicore.ControlManager} authority rules.
 */
final class FoodSurvivalCoordinator {
    private static final int RECOVERY_CLEAR_TICKS = 4;
    private static final int MAX_SUSPENDED_TICKS = 1200;

    enum Phase { IDLE, ACQUIRING, SUSPENDED }

    /** Minimal client world adapter for deterministic unit testing and Fabric execution. */
    interface Port {
        boolean isEatingFood();
        default boolean recentlyThreatened() { return false; }
        default boolean inWater() { return false; }
        default boolean rejoining() { return false; }
        int foodLevel();
        float health();
        int cleanFoodScore();
        void begin(long tick);
        default boolean hasLocalSupply(long tick, int target) { return false; }
        default void localSupplyOnly(boolean local) {}
        default void partialReserveFloor(int minimum) {}
        default boolean away() { return false; }
        default StepTickResult returnHome(long tick) { return StepTickResult.COMPLETED; }
        StepTickResult tick(long tick, int targetFoodUnits);
        void pause();
        void stop();
        default String activityLabel() { return "Acquiring"; }
        default String targetLabel() { return "food"; }
    }

    private final CoreEngine engine;
    private final Port port;
    private final Supplier<AiCoreConfig> configSupplier;
    private final BooleanSupplier canInterruptActiveMission;
    private final Runnable onTaskAccepted;
    // A small partial pickup can disappear at the very next hunger interruption.
    // Recheck local offers on the ordinary travel cadence before the reserve reaches zero.
    static boolean lowTravelReserve(int cleanScore) { return cleanScore < 4; }

    private int travelReserve;
    private long nextTravelSupplyCheck;
    private final IntSupplier minReserveSupplier;
    private final IntSupplier targetReserveSupplier;
    private final Logger log;
    private final FoodChainPolicy policy = new FoodChainPolicy();

    private boolean standalone, returning;
    private long supplyStarted;
    private Phase phase = Phase.IDLE;
    private String session;
    private String taskId;
    private long epoch;
    private long renewAt;
    private long suspendedAt;
    private long clearSince = -1;
    private int minFoodReserveOverride = -1;
    private int targetFoodReserveOverride = -1;
    private int lastTargetReserve = FoodChainPolicy.DEFAULT_TARGET_FOOD_RESERVE;
    private String lastTerminalReason;

    String lastTerminalReason() { return lastTerminalReason; }

    FoodSurvivalCoordinator(CoreEngine engine, Port port, Supplier<AiCoreConfig> configSupplier,
                            BooleanSupplier canInterruptActiveMission, Runnable onTaskAccepted, Logger log) {
        this(engine, port, configSupplier, canInterruptActiveMission, onTaskAccepted,
                () -> FoodChainPolicy.DEFAULT_MIN_FOOD_RESERVE,
                () -> FoodChainPolicy.DEFAULT_TARGET_FOOD_RESERVE,
                log);
    }

    FoodSurvivalCoordinator(CoreEngine engine, Port port, Supplier<AiCoreConfig> configSupplier,
                            BooleanSupplier canInterruptActiveMission, Runnable onTaskAccepted,
                            IntSupplier minReserveSupplier, IntSupplier targetReserveSupplier, Logger log) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.port = Objects.requireNonNull(port, "port");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.canInterruptActiveMission = canInterruptActiveMission != null ? canInterruptActiveMission : () -> false;
        this.onTaskAccepted = onTaskAccepted != null ? onTaskAccepted : () -> { };
        this.minReserveSupplier = minReserveSupplier;
        this.targetReserveSupplier = targetReserveSupplier;
        this.log = Objects.requireNonNull(log, "log");
    }

    boolean active() {
        return phase == Phase.ACQUIRING || phase == Phase.SUSPENDED;
    }

    boolean isBusy() {
        return active() || policy.needsFood();
    }

    boolean suspended() {
        return phase == Phase.SUSPENDED;
    }

    Phase phase() {
        return phase;
    }

    int cleanFoodScore() {
        return port.cleanFoodScore();
    }

    int targetReserve() {
        return Math.max(1, lastTargetReserve);
    }

    String hudSummary() {
        if (phase == Phase.IDLE) return null;
        int score = port.cleanFoodScore();
        int target = targetReserve();
        if (phase == Phase.SUSPENDED) {
            return HudText.text("food_suspended", score, target);
        }
        String activity = port.activityLabel();
        String targetId = port.targetLabel();
        String label = switch (targetId) {
            case "food", "drops" -> HudText.text("food_target." + targetId);
            default -> HudText.name(switch (activity) {
                case "Hunting" -> "entity";
                case "Harvesting" -> "block";
                default -> "item";
            }, targetId);
        };
        return HudText.text("food", HudText.state(activity), label, score, target);
    }

    boolean owns(StatusSnapshot snapshot) {
        return phase == Phase.ACQUIRING && taskId != null && snapshot != null
                && taskId.equals(snapshot.activeTaskId())
                && Objects.equals(session, snapshot.sessionId())
                && epoch == snapshot.controlEpoch();
    }

    boolean canAcquireFood(long tick) {
        AiCoreConfig cfg = configSupplier.get();
        return cfg != null && cfg.autonomyEnabled() && cfg.autoEatEnabled() && !policy.isInCooldown(tick);
    }

    void setReserveOverridesForTest(int minReserve, int targetReserve) {
        this.minFoodReserveOverride = minReserve;
        this.targetFoodReserveOverride = targetReserve;
    }

    void suspendForGuard(String revokedTask, String why) {
        if (phase != Phase.ACQUIRING || taskId == null || !taskId.equals(revokedTask)) return;
        port.pause();
        taskId = null;
        clearSince = -1;
        suspendedAt = engine.statusSnapshot().activeWorldTick();
        phase = Phase.SUSPENDED;
        log.info("MCAICORE food_acquisition_suspended reason={}", why);
    }

    void cancel(String why) {
        if (!active()) {
            policy.reset();
            return;
        }
        try {
            port.stop();
        } finally {
            phase = Phase.IDLE;
            taskId = null;
            session = null;
            clearSince = -1;
            lastTerminalReason = why;
            policy.reset();
            log.info("MCAICORE food_acquisition_cancelled reason={}", why);
        }
    }

    void tick(long clientTick, UniversalGoalMission universalGoal,
              boolean stopPressed, boolean bridgeStopApplied, boolean clearPressed) {
        StatusSnapshot snapshot = engine.statusSnapshot();
        if (!snapshot.inWorld() || stopPressed || bridgeStopApplied || clearPressed) {
            return;
        }
        AiCoreConfig cfg = configSupplier.get();
        boolean enabled = cfg != null && cfg.autonomyEnabled() && cfg.autoEatEnabled();
        if (!enabled) {
            if (active()) finishOrCancel("FOOD_ACQUISITION_DISABLED");
            else policy.reset();
            return;
        }

        int minReserve = minFoodReserveOverride >= 0 ? minFoodReserveOverride : minReserveSupplier.getAsInt();
        int targetReserve = targetFoodReserveOverride >= 0 ? targetFoodReserveOverride : targetReserveSupplier.getAsInt();
        // The mission publishes this only between steps, after HOME is known.
        // Leave ordinary hunger, explicit minimums and short tasks unchanged.
        int cleanScore = port.cleanFoodScore();
        int requested = universalGoal == null ? 0 : universalGoal.departureReserve();
        if (universalGoal == null || !universalGoal.suspended()) travelReserve = 0;
        if (requested == 0 && universalGoal != null) {
            if (travelReserve > 0) requested = travelReserve;
            else if (clientTick >= nextTravelSupplyCheck && universalGoal.onSurfaceSearch()
                    && lowTravelReserve(cleanScore)) {
                nextTravelSupplyCheck = clientTick + 120;
                requested = 14;
            }
        }
        // Eating existing food is still allowed. Reserve shopping must not interrupt a disengagement.
        boolean deferReserve = deferReserve(port.recentlyThreatened() || port.rejoining(), port.inWater(),
                port.foodLevel(), cfg.autoEatFoodThreshold());
        if (deferReserve) minReserve = targetReserve = 0;
        boolean localSupply = !deferReserve && requested > 0 && minReserve == 0
                && port.foodLevel() > cfg.autoEatFoodThreshold()
                && port.health() > cfg.lowHealthRetreatThreshold() + 4
                && (universalGoal.suspended() || (universalGoal.owns(snapshot)
                    && snapshot.inputReady() && !snapshot.paused() && !snapshot.threatPresent()
                    && !snapshot.manualMovementActive() && !policy.isInCooldown(clientTick)
                    && port.hasLocalSupply(clientTick, requested)));
        if (localSupply && universalGoal.departureReserve() == 0) travelReserve = requested;
        if (localSupply) minReserve = targetReserve = requested;
        this.lastTargetReserve = Math.max(1, targetReserve);

        var reading = new FoodChainPolicy.Observation(
                snapshot.inWorld(),
                true,
                snapshot.threatPresent() && !port.isEatingFood(),
                port.isEatingFood(),
                port.foodLevel(),
                port.health(),
                cfg.autoEatFoodThreshold(),
                cfg.lowHealthRetreatThreshold(),
                cleanScore,
                cleanScore > 0,
                minReserve,
                targetReserve,
                clientTick);
        var decision = evaluateSupply(policy, reading, deferReserve);
        if (Flight.enabled()) Flight.plan("food.evaluate", "phase", phase, "food", reading.foodLevel(),
                "health", reading.health(), "score", reading.cleanFoodScore(), "hasClean", reading.hasCleanFood(),
                "danger", reading.inDanger(), "eating", reading.eatingActive(), "minReserve", minReserve,
                "targetReserve", targetReserve, "threshold", reading.autoEatFoodThreshold(),
                "lowHealth", reading.lowHealthThreshold(), "latched", decision.needsFoodLatched(),
                "cooldown", decision.inCooldown(), "branch", decision.shouldAcquire(), "reason", decision.reason());

        port.localSupplyOnly(localSupply);
        if (phase == Phase.SUSPENDED) {
            tickSuspended(snapshot, decision, clientTick, targetReserve);
            return;
        }
        if (phase == Phase.ACQUIRING) {
            long budget = acquisitionBudgetTicks(localSupply, standalone, port.foodLevel(),
                    cfg.autoEatFoodThreshold(), cleanScore);
            if (owns(snapshot) && !snapshot.paused()
                    && snapshot.activeWorldTick() - supplyStarted >= budget && decision.shouldAcquire()) {
                policy.noteExhausted(clientTick, FoodChainPolicy.DEFAULT_EXHAUSTION_COOLDOWN_TICKS);
                finish(TaskOutcome.PATH_FAILED, localSupply ? "LOCAL_SUPPLY_TIMEOUT" : "FOOD_REPLENISH_BUDGET_REACHED");
                return;
            }
            tickAcquiring(snapshot, decision, clientTick, targetReserve);
            return;
        }

        // IDLE: start proactively if policy requests food acquisition.
        if (!decision.shouldAcquire()) return;
        if (!snapshot.inputReady() || snapshot.paused() || snapshot.hold() != HumanHold.NONE
                || snapshot.manualMovementActive()) {
            return;
        }
        if (snapshot.owner() == ControlOwner.GUARD) return;
        if (snapshot.owner() == ControlOwner.AGENT) {
            if (universalGoal != null && universalGoal.owns(snapshot) && canInterruptActiveMission.getAsBoolean()) {
                String preemptedTask = snapshot.activeTaskId();
                var stopped = engine.stopExternalTask(snapshot.sessionId(), snapshot.controlEpoch(),
                        UUID.randomUUID().toString(), preemptedTask, "SURVIVAL_FOOD_PREEMPT");
                if (stopped.accepted()) {
                    universalGoal.suspendForSurvival(preemptedTask, "SURVIVAL_FOOD_PREEMPT");
                    log.info("MCAICORE food_preempted_goal taskId={} reason={}", preemptedTask, decision.reason());
                }
            }
            return;
        }
        if (snapshot.owner() != ControlOwner.NONE || snapshot.activeTaskId() != null) return;
        standalone = universalGoal == null || !universalGoal.active();
        port.partialReserveFloor(standalone ? Math.max(1, minReserve) : Math.max(4, minReserve));
        returning = false;
        tryStartLease(snapshot, clientTick, decision.reason());
    }

    private void tickSuspended(StatusSnapshot snapshot, FoodChainPolicy.Decision decision,
                               long clientTick, int targetReserve) {
        if (!Objects.equals(session, snapshot.sessionId()) || !snapshot.inWorld()
                || snapshot.hold() != HumanHold.NONE || snapshot.manualMovementActive()) {
            cancel("CONTROL_REVOKED_WHILE_SUSPENDED");
            return;
        }
        if (port.cleanFoodScore() >= targetReserve && !decision.needsFoodLatched() && !(standalone && port.away())) {
            port.stop();
            phase = Phase.IDLE;
            taskId = null;
            clearSince = -1;
            log.info("MCAICORE food_acquisition_satisfied_while_suspended");
            return;
        }
        if (snapshot.activeWorldTick() - suspendedAt > MAX_SUSPENDED_TICKS) {
            cancel("SUSPENDED_TIMEOUT");
            policy.noteExhausted(clientTick, FoodChainPolicy.DEFAULT_EXHAUSTION_COOLDOWN_TICKS);
            return;
        }
        if (snapshot.owner() != ControlOwner.NONE || snapshot.activeTaskId() != null
                || snapshot.paused() || !snapshot.inputReady() || snapshot.threatPresent()
                || (!decision.shouldAcquire() && !returning && !(standalone && port.away() && port.cleanFoodScore() >= targetReserve))) {
            clearSince = -1;
            return;
        }
        long now = snapshot.activeWorldTick();
        if (clearSince < 0) clearSince = now;
        if (now - clearSince < RECOVERY_CLEAR_TICKS) return;
        tryStartLease(snapshot, clientTick, "RESUME_" + decision.reason());
    }

    private void tickAcquiring(StatusSnapshot snapshot, FoodChainPolicy.Decision decision,
                               long clientTick, int targetReserve) {
        if (!owns(snapshot) || snapshot.owner() != ControlOwner.AGENT) {
            cancel("CONTROL_REVOKED");
            return;
        }
        if (snapshot.paused()) {
            port.pause();
            return;
        }
        if (snapshot.leaseExpiresInTicks() <= 0) {
            finish(TaskOutcome.TASK_LEASE_EXPIRED, "TASK_LEASE_EXPIRED");
            return;
        }
        if (!snapshot.inputReady() || snapshot.threatPresent() || snapshot.manualMovementActive()) {
            finish(TaskOutcome.CANCELLED_BY_STOP, "CONTROL_UNAVAILABLE");
            return;
        }
        long now = snapshot.activeWorldTick();
        if (now >= renewAt) {
            var renewed = engine.renewExternalTask(session, epoch, UUID.randomUUID().toString(), taskId);
            if (!renewed.accepted()) {
                if (owns(engine.statusSnapshot())) finish(TaskOutcome.CANCELLED_BY_STOP, "LEASE_RENEWAL_REJECTED");
                else cancel("LEASE_RENEWAL_REJECTED");
                return;
            }
            renewAt = now + C4OakMission.RENEW_INTERVAL;
        }

        boolean supplied = port.cleanFoodScore() >= targetReserve && !decision.needsFoodLatched();
        StepTickResult res = returning || supplied ? StepTickResult.COMPLETED : port.tick(clientTick, Math.max(1, targetReserve));
        if (standalone && res.outcome() == StepOutcome.STEP_COMPLETED && (returning || port.away())) {
            if (!returning) port.pause();
            returning = true;
            res = port.returnHome(clientTick);
        }
        if (res.outcome() == StepOutcome.STEP_COMPLETED) {
            finish(TaskOutcome.COMPLETED_CONFIRMED, "FOOD_REPLENISHED");
        } else if (res.outcome() == StepOutcome.FAILED) {
            policy.noteExhausted(clientTick, FoodChainPolicy.DEFAULT_EXHAUSTION_COOLDOWN_TICKS);
            finish(TaskOutcome.PATH_FAILED, res.detail() != null ? res.detail() : "FOOD_UNAVAILABLE");
        }
    }

    private void tryStartLease(StatusSnapshot snapshot, long clientTick, String reason) {
        Flight.plan("food.acquire", "reason", reason);
        String nextTask = "food-" + UUID.randomUUID();
        var result = engine.startAutonomousLease(snapshot.sessionId(), snapshot.controlEpoch(),
                nextTask, "mcaicore:food_reserve", 16, 32, CoreEngine.DiagnosticSource.FOOD);
        if (!result.accepted()) {
            return;
        }
        session = snapshot.sessionId();
        taskId = nextTask;
        epoch = engine.statusSnapshot().controlEpoch();
        renewAt = snapshot.activeWorldTick() + C4OakMission.RENEW_INTERVAL;
        clearSince = -1;
        lastTerminalReason = null;
        boolean resume = phase == Phase.SUSPENDED;
        phase = Phase.ACQUIRING;
        onTaskAccepted.run();
        if (!resume) {
            supplyStarted = snapshot.activeWorldTick();
            port.begin(clientTick);
        }
        log.info("MCAICORE food_acquisition_started taskId={} reason={} foodLevel={} cleanScore={}",
                taskId, reason, port.foodLevel(), port.cleanFoodScore());
    }

    private void finishOrCancel(String reason) {
        if (phase == Phase.ACQUIRING && owns(engine.statusSnapshot())) {
            finish(TaskOutcome.CANCELLED_BY_STOP, reason);
        } else {
            cancel(reason);
        }
    }

    private void finish(TaskOutcome outcome, String reason) {
        try {
            port.stop();
        } finally {
            boolean closed = engine.finishExternalTask(taskId, epoch, outcome, reason);
            Flight.event("MissionEnded", "FOOD", "executor", closed ? engine.statusSnapshot().lastTaskOutcome() : outcome,
                    "reason", Flight.code(reason), "mode", engine.provenanceMode(), "proof", "UNCONFIRMED");
            phase = Phase.IDLE;
            taskId = null;
            clearSince = -1;
            if (outcome == TaskOutcome.COMPLETED_CONFIRMED) {
                lastTerminalReason = null;
                policy.reset();
            } else {
                lastTerminalReason = reason;
            }
            log.info("MCAICORE food_acquisition_finished outcome={} reason={} cleanScore={}",
                    closed ? engine.statusSnapshot().lastTaskOutcome() : outcome, reason, port.cleanFoodScore());
        }
    }

    /** Adapter wiring {@link FoodSurvivalExecutor} and {@link FabricWorldPort} to {@link Port}. */
    static FoodChainPolicy.Decision evaluateSupply(FoodChainPolicy policy, FoodChainPolicy.Observation reading,
                                                   boolean reserveDeferred) {
        // The coordinator already zeroed both reserve targets. FoodChainPolicy
        // normally latches a previous hunt until at least one item is obtained.
        // Re-evaluate current hunger without that optional job, preserving backoff.
        if (reserveDeferred && policy.needsFood() && !policy.isInCooldown(reading.tick())) policy.reset();
        return policy.evaluate(reading);
    }

    static long acquisitionBudgetTicks(boolean localSupply, boolean standalone,
                                       int foodLevel, int eatThreshold, int cleanFoodScore) {
        if (localSupply) return 600L;
        if (standalone) return Long.MAX_VALUE;
        if (foodLevel > eatThreshold) return 800L;
        // Under a suspended mission, always bound foraging well below MAX_SUSPENDED_TICKS (2400)
        // so partial hunger progress (e.g. food 6 -> 9 in sparse snow biomes) returns control cleanly.
        if (foodLevel > 6 && (cleanFoodScore >= 4 || foodLevel >= 10)) return 900L;
        if (foodLevel > 6) return 1300L;
        return 1700L;
    }

    static boolean deferReserve(boolean recovering, boolean wet, int food, int threshold) {
        return (recovering || wet) && food > threshold;
    }

    static Port fabricPort(net.minecraft.client.Minecraft client, FabricWorldPort world, FoodSurvivalExecutor exec,
                           BooleanSupplier rejoining) {
        return new Port() {
            @Override public boolean rejoining() { return rejoining.getAsBoolean(); }
            @Override public boolean recentlyThreatened() { return world.recoveringFromContact(); }
            @Override public boolean inWater() { return client.player != null && client.player.isInWater(); }
            @Override public boolean isEatingFood() { return world.isEatingFood(); }
            @Override public int foodLevel() {
                return client.player != null ? client.player.getFoodData().getFoodLevel() : 20;
            }
            @Override public float health() {
                return client.player != null ? client.player.getHealth() : 20.0f;
            }
            @Override public int cleanFoodScore() {
                return FoodPolicy.calculateCleanFoodScore(world.collectPlayerFoodCandidates());
            }
            @Override public boolean hasLocalSupply(long tick, int target) { return exec.hasLocalSupply(tick, target); }
            @Override public void localSupplyOnly(boolean local) { exec.localSupplyOnly(local); }
            @Override public void partialReserveFloor(int minimum) { exec.partialReserveFloor(minimum); }
            @Override public boolean away() {
                return world.recordedHome() != null && client.player != null
                        && (!world.recordedHome().equals(client.player.blockPosition()) || !client.player.onGround());
            }
            @Override public StepTickResult returnHome(long tick) { return exec.returnHome(tick); }
            @Override public void begin(long tick) { exec.begin(tick); }
            @Override public StepTickResult tick(long tick, int targetFoodUnits) {
                return exec.tick(tick, targetFoodUnits);
            }
            @Override public void pause() { exec.pause(); }
            @Override public void stop() { exec.stop(); }
            @Override public String activityLabel() { return exec.activityLabel(); }
            @Override public String targetLabel() { return exec.targetLabel(); }
        };
    }
}
