package dev.mcaicore;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** C4 owns one renewable external task from accepted START through the HOME terminal. */
public final class C4OakMission {
    public static final String OAK = "minecraft:oak_log";
    public static final int REQUIRED = 16;
    public static final int RENEW_INTERVAL = 200;

    public enum Phase { IDLE, PLANNING, SELECTING_TARGET, ROUTE, MINING, RETURNING_HOME, SUCCEEDED, FAILED, CANCELLED }
    public enum Plan { NEAR, WIDE, ABORT }

    public record Home(String dimension, double x, double y, double z) {
        public boolean contains(Home position) {
            double dx = x - position.x, dy = y - position.y, dz = z - position.z;
            return dimension.equals(position.dimension) && Math.abs(dy) <= 1.0 && dx * dx + dy * dy + dz * dz <= 4.0;
        }
    }

    public record State(Phase phase, Home home, int confirmed, int planNumber, String ticket, String reason) { }
    public record Step(Phase phase, String reason) { }

    public interface Game {
        Home safeHome(Consumer<String> rejection);
        void begin(Home home, int radius, int discoveryLimit, long tick);
        void miningAccepted();
        Step tick(Phase phase, long tick, int confirmed);
        default void pause() { stop(); }
        void stop();
    }

    private final CoreEngine engine;
    private final Game game;
    private final Consumer<String> startRejection;
    private Phase phase = Phase.IDLE;
    private Home home;
    private String session;
    private String task;
    private long epoch;
    private long renewAt;
    private long planDeadline;
    private String ticket;
    private String reason;
    private int confirmed;
    private int planNumber;
    private LongSupplier sessionCredit;

    public C4OakMission(CoreEngine engine, Game game, Consumer<String> startRejection) {
        this.engine = Objects.requireNonNull(engine);
        this.game = Objects.requireNonNull(game);
        this.startRejection = Objects.requireNonNull(startRejection);
    }

    public State state() { return new State(phase, home, confirmed, planNumber, ticket, reason); }

    public boolean active() {
        return switch (phase) {
            case PLANNING, SELECTING_TARGET, ROUTE, MINING, RETURNING_HOME -> true;
            default -> false;
        };
    }

    public boolean owns(StatusSnapshot snapshot) {
        return active() && task != null && task.equals(snapshot.activeTaskId())
                && session.equals(snapshot.sessionId()) && epoch == snapshot.controlEpoch();
    }

    public boolean mining() { return phase == Phase.MINING; }

    public boolean start(String requestedSession, long requestedEpoch, boolean externalPlanner, int radius) {
        return start(requestedSession, requestedEpoch, UUID.randomUUID().toString(), null, externalPlanner, radius, null);
    }

    boolean startSequenced(String session, long epoch, String command, String task, int radius,
                           LongSupplier creditSinceArm) {
        return start(session, epoch, task, command, false, radius, creditSinceArm);
    }

    private boolean start(String requestedSession, long requestedEpoch, String nextTask, String command,
                          boolean externalPlanner, int radius, LongSupplier creditSinceArm) {
        if (active()) {
            startRejection.accept("check=MISSION reason=MISSION_ACTIVE phase=" + phase);
            return false;
        }
        var snapshot = engine.statusSnapshot();
        String failed = null;
        if (!snapshot.inputReady()) failed = "INPUT_NOT_READY";
        else if (snapshot.paused()) failed = "PAUSED";
        else if (snapshot.threatPresent()) failed = "THREAT_PRESENT";
        else if (snapshot.manualMovementActive()) failed = "HUMAN_INPUT_ACTIVE";
        else if (requestedEpoch != snapshot.controlEpoch()) failed = "STALE_EPOCH";
        else if (!Objects.equals(requestedSession, snapshot.sessionId())) failed = "SESSION_MISMATCH";
        if (failed != null) {
            startRejection.accept("check=MISSION reason=" + failed + " inputReady=" + snapshot.inputReady()
                    + " paused=" + snapshot.paused() + " threatPresent=" + snapshot.threatPresent()
                    + " manualMovementActive=" + snapshot.manualMovementActive()
                    + " activeWorldTick=" + snapshot.activeWorldTick()
                    + " requestedEpoch=" + requestedEpoch + " epoch=" + snapshot.controlEpoch());
            return false;
        }
        Home candidate = game.safeHome(startRejection);
        if (candidate == null) return false;
        if (radius > C4OakDiscovery.MAX_RADIUS) {
            startRejection.accept("check=MISSION reason=RADIUS_RANGE radius=" + radius);
            return false;
        }
        int discoveryLimit = C4OakDiscovery.limit(radius, !externalPlanner && creditSinceArm == null);
        var result = creditSinceArm == null
                ? engine.startPrototypeOakTask(requestedSession, requestedEpoch, nextTask, REQUIRED, discoveryLimit)
                : engine.startSequencedOakTask(requestedSession, requestedEpoch, command, nextTask, radius,
                        () -> creditSinceArm.getAsLong() >= REQUIRED);
        if (!result.accepted()) {
            startRejection.accept("check=ENGINE reason=" + result.rejection() + " retryable=" + result.retryable());
            return false;
        }
        sessionCredit = creditSinceArm;
        home = candidate;
        session = requestedSession;
        task = nextTask;
        epoch = engine.statusSnapshot().controlEpoch();
        renewAt = snapshot.activeWorldTick() + RENEW_INTERVAL;
        planDeadline = snapshot.activeWorldTick() + 300;
        confirmed = 0;
        reason = externalPlanner ? "INITIAL" : null;
        planNumber = 1;
        phase = externalPlanner ? Phase.PLANNING : Phase.SELECTING_TARGET;
        ticket = externalPlanner ? UUID.randomUUID().toString() : null;
        game.begin(home, radius, discoveryLimit, snapshot.activeWorldTick());
        game.miningAccepted();
        return true;
    }

    public void cancel(String why) {
        if (!active()) return;
        try {
            game.stop();
        } finally {
            phase = Phase.CANCELLED;
            reason = why;
            ticket = null;
        }
    }

    public void tick(String replyTicket, Plan reply) {
        if (!active()) return;
        var snapshot = engine.statusSnapshot();
        if (!owns(snapshot) || snapshot.owner() != ControlOwner.AGENT) {
            cancel("CONTROL_REVOKED");
            return;
        }
        long now = snapshot.activeWorldTick();
        if (snapshot.paused()) {
            game.pause();
            return;
        }
        if (snapshot.leaseExpiresInTicks() <= 0) {
            end(Phase.CANCELLED, "TASK_LEASE_EXPIRED", TaskOutcome.TASK_LEASE_EXPIRED);
            return;
        }
        if (!snapshot.inputReady() || snapshot.threatPresent() || snapshot.manualMovementActive()) {
            end(Phase.CANCELLED, "CONTROL_UNAVAILABLE", TaskOutcome.CANCELLED_BY_STOP);
            return;
        }
        if (now >= renewAt) {
            String command = UUID.randomUUID().toString();
            var renewed = sessionCredit == null ? engine.renewExternalTask(session, epoch, command, task)
                    : engine.renewSequenceTask(session, epoch, command, task);
            if (!renewed.accepted()) {
                if (owns(engine.statusSnapshot())) end(Phase.CANCELLED, "LEASE_RENEWAL_REJECTED", TaskOutcome.CANCELLED_BY_STOP);
                else cancel("LEASE_RENEWAL_REJECTED");
                return;
            }
            renewAt = now + RENEW_INTERVAL;
        }
        if (phase == Phase.PLANNING) {
            if (now >= planDeadline) end(Phase.FAILED, "PLAN_TIMEOUT", TaskOutcome.PLANNING_TIMEOUT);
            else if (ticket.equals(replyTicket) && reply != null) {
                ticket = null;
                if (reply == Plan.ABORT) end(Phase.FAILED, "PLANNER_ABORT", TaskOutcome.CANCELLED_BY_STOP);
                else phase = Phase.SELECTING_TARGET;
            }
            return;
        }
        long credit = sessionCredit == null ? engine.report().confirmedTargetCount() : sessionCredit.getAsLong();
        if (credit < 0) {
            end(Phase.FAILED, "SESSION_PROOF_UNAVAILABLE", TaskOutcome.COMPLETED_UNCONFIRMED);
            return;
        }
        confirmed = engine.report().confirmedTargetCount();
        if (Flight.enabled()) Flight.plan("C4.tick", "phase", phase, "credit", credit, "required", REQUIRED);
        Step next = game.tick(phase, now, (int) Math.min(Integer.MAX_VALUE, credit));
        switch (next.phase()) {
            case SUCCEEDED -> {
                if (credit >= REQUIRED) end(next.phase(), next.reason(), TaskOutcome.COMPLETED_CONFIRMED);
                else end(Phase.FAILED, "PROOF_QUOTA_MISSING", TaskOutcome.COMPLETED_UNCONFIRMED);
            }
            case FAILED -> end(next.phase(), next.reason(), TaskOutcome.PATH_FAILED);
            default -> {
                phase = next.phase();
                reason = next.reason();
            }
        }
    }

    private void end(Phase terminal, String why, TaskOutcome outcome) {
        try {
            game.stop();
        } finally {
            engine.finishExternalTask(task, epoch, outcome, why);
        }
        var settled = engine.statusSnapshot();
        if (task.equals(settled.lastTaskId())) confirmed = settled.lastTaskConfirmedDelta();
        boolean downgraded = terminal == Phase.SUCCEEDED && settled.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED;
        phase = downgraded ? Phase.FAILED : terminal;
        reason = downgraded ? settled.lastTaskReason() : why;
        ticket = null;
    }
}
