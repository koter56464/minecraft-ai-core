package dev.mcaicore;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Stage C1 control arbitration layer. Pure domain code: no Minecraft, Fabric or
 * Baritone types, no background workers of any kind.
 *
 * <p>Authority hierarchy: {@code HUMAN > GUARD > AGENT > BARITONE}. BARITONE is
 * the subordinate executor tier: it never holds a lease and only moves on
 * behalf of the current owner, so any higher tier preempts it.
 *
 * <p>Single epoch source: {@link #controlEpoch()} IS
 * {@code CoreEngine.report().controlEpoch()}. This class never keeps its own
 * counter; it advances the epoch only through CoreEngine methods
 * ({@code tryStartMining}, {@code onLocalUserEmergencyStop},
 * {@code onLocalUserClearEmergencyStop}, {@code revokeTaskControl}) while the
 * Guard advances it through its existing soft-pause/handoff/release paths.
 *
 * <p>Confinement: the CoreEngine passed to this manager must only be mutated
 * while holding this manager's lock, i.e. through the methods of this class
 * or inside {@link #runLocked}/{@link #tick}. Every public method is atomic
 * with respect to every other one, so a stale {@link #dispatch} from any thread
 * and a {@link #humanCancel} on the client tick thread are linearizable: a
 * command either executes entirely before the revocation or is rejected.
 */
public final class ControlManager {

    /** Ordered by rank: a higher ordinal always preempts a lower one. */
    public enum Authority {
        NONE, BARITONE, AGENT, GUARD, HUMAN;

        public boolean outranks(Authority other) {
            return ordinal() > Objects.requireNonNull(other).ordinal();
        }
    }

    /** Why a human currently holds control. Only an explicit human release clears it. */
    public enum HumanHold { NONE, CANCELLED, EMERGENCY_STOP }

    public enum Verdict {
        ACCEPTED, NO_LEASE, FOREIGN_SESSION, STALE_EPOCH, LEASE_EXPIRED,
        HUMAN_OWNS_CONTROL, GUARD_OWNS_CONTROL
    }

    public enum AcquireOutcome { GRANTED, REJECTED_HUMAN_HOLD, REJECTED_GUARD, REJECTED_BUSY }

    public enum ReleaseOutcome { RELEASED, NOT_HELD, STALE_EPOCH, FOREIGN_SESSION }

    public enum TransitionKind {
        HUMAN_OVERRIDE, HUMAN_CANCEL, HUMAN_STOP, HUMAN_RELEASE, AGENT_RELEASE,
        GUARD_REVOKE, GUARD_ACQUIRE, GUARD_RELEASE, NOOP
    }

    /** Control lease handed to the agent/orchestrator. Bound to one manager instance. */
    public record Lease(UUID session, Authority holder, CoreEngine.Token token) {
        public Lease {
            Objects.requireNonNull(session, "session");
            Objects.requireNonNull(holder, "holder");
            Objects.requireNonNull(token, "token");
        }
        public long controlEpoch() { return token.controlEpoch(); }
        public UUID taskId() { return token.taskId(); }
    }

    public record AcquireResult(AcquireOutcome outcome, Lease lease, long controlEpoch) {
        public boolean granted() { return outcome == AcquireOutcome.GRANTED; }
    }

    public record Dispatch<T>(Verdict verdict, T value, long controlEpoch) {
        public boolean executed() { return verdict == Verdict.ACCEPTED; }
    }

    public record Transition(TransitionKind kind, Authority from, Authority to,
                             long epochBefore, long epochAfter, boolean taskStopped,
                             String reason) {
        public Transition {
            if (Flight.enabled() && kind != TransitionKind.NOOP) {
                Flight.event("OwnershipChanged", "control", "to", to.name(), "epoch", epochAfter,
                        "from", from, "previousEpoch", epochBefore, "branch", kind, "stopped", taskStopped);
                if (to == Authority.HUMAN) Flight.event("HumanOverride", "control", "branch", kind);
            }
        }
        public boolean epochAdvanced() { return epochAfter > epochBefore; }
    }

    public record Snapshot(Authority owner, HumanHold hold, long controlEpoch,
                           CoreEngine.Status status, CoreEngine.GuardMode guardMode,
                           Lease agentLease) { }

    @FunctionalInterface
    public interface Command<T> {
        /** Runs under the manager lock, only after the lease was validated. */
        T execute(Lease validatedLease);
    }

    /** Baritone chat verbs that are treated as a human cancel of agent work. */
    private static final Set<String> BARITONE_CANCEL_VERBS =
            Set.of("stop", "cancel", "forcecancel", "pause");

    private final Object lock = new Object();
    private final UUID session = UUID.randomUUID();
    private final CoreEngine engine;
    private final WorldPort world;
    /** Task granted through acquire (alive, or parked behind the Guard). */
    private UUID leasedTaskId;
    /** Epoch of the last observed live lease, to detect lease end without an epoch bump. */
    private long lastLeaseEpoch = -1;

    public ControlManager(CoreEngine engine, WorldPort world) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.world = Objects.requireNonNull(world, "world");
        synchronized (lock) { reconcileLocked(); }
    }

    // ------------------------------------------------------------------ agent

    /** Explicit new ownership request. The only way for an agent to obtain a lease. */
    public AcquireResult acquireMining(String itemId, int goalCount, int tickBudget) {
        synchronized (lock) {
            try {
                if (engine.humanHold() != HumanHold.NONE) {
                    return new AcquireResult(AcquireOutcome.REJECTED_HUMAN_HOLD, null, epochLocked());
                }
                if (engine.guardMode() != CoreEngine.GuardMode.NONE) {
                    return new AcquireResult(AcquireOutcome.REJECTED_GUARD, null, epochLocked());
                }
                CoreEngine.StartResult start = engine.tryStartMining(itemId, goalCount, tickBudget);
                if (start.outcome() != CoreEngine.StartOutcome.ACCEPTED) {
                    return new AcquireResult(AcquireOutcome.REJECTED_BUSY, null, epochLocked());
                }
                leasedTaskId = start.token().taskId();
                lastLeaseEpoch = start.token().controlEpoch();
                return new AcquireResult(AcquireOutcome.GRANTED,
                        new Lease(session, Authority.AGENT, start.token()), epochLocked());
            } finally {
                reconcileLocked();
            }
        }
    }

    public Verdict validate(Lease lease) {
        synchronized (lock) { return validateLocked(lease); }
    }

    /**
     * Validate-then-execute as one atomic step. A rejected command is never
     * invoked and has no side effects on the engine, the world or the epoch.
     */
    public <T> Dispatch<T> dispatch(Lease lease, Command<T> command) {
        Objects.requireNonNull(command, "command");
        synchronized (lock) {
            long planned = Flight.plan("control.dispatch");
            Verdict verdict = validateLocked(lease);
            if (verdict != Verdict.ACCEPTED) {
                Flight.linked("ActionDenied", "control.dispatch", planned, "authorization", verdict);
                return new Dispatch<>(verdict, null, epochLocked());
            }
            long attempt = Flight.linked("ActionAttempt", "control.dispatch", planned, "authorization", verdict);
            T value;
            try {
                value = command.execute(lease);
                Flight.returned("control.dispatch", attempt);
            } finally {
                reconcileLocked();
            }
            return new Dispatch<>(Verdict.ACCEPTED, value, epochLocked());
        }
    }

    /** Voluntary agent release. Idempotent: an absent/ended lease is NOT_HELD, no side effects. */
    public ReleaseOutcome release(Lease lease) {
        synchronized (lock) {
            if (lease == null) return ReleaseOutcome.NOT_HELD;
            if (!session.equals(lease.session())) return ReleaseOutcome.FOREIGN_SESSION;
            if (lease.controlEpoch() != epochLocked()) return ReleaseOutcome.STALE_EPOCH;
            if (validateLocked(lease) != Verdict.ACCEPTED) return ReleaseOutcome.NOT_HELD;
            try {
                engine.revokeTaskControl("AGENT_RELEASED");
                leasedTaskId = null;
                lastLeaseEpoch = -1;
                return ReleaseOutcome.RELEASED;
            } finally {
                reconcileLocked();
            }
        }
    }

    /** Current agent lease, or null unless the agent owns control right now. */
    public Lease currentLease() {
        synchronized (lock) { return currentLeaseLocked(); }
    }

    // ------------------------------------------------------------------ human

    /** Physical/local user input took over while the agent was driving. Latches HUMAN. */
    public Transition humanOverride(String reason) {
        return humanRevoke(TransitionKind.HUMAN_OVERRIDE, reason);
    }

    /** Human cancel of agent work (e.g. Baritone #stop). Latches HUMAN; Guard stays independent. */
    public Transition humanCancel(String reason) {
        return humanRevoke(TransitionKind.HUMAN_CANCEL, reason);
    }

    /**
     * Local emergency stop (F8 or fail-closed sensor containment): delegates to
     * {@link CoreEngine#onLocalUserEmergencyStop()}, which cancels ALL movement.
     * Idempotent once {@link HumanHold#EMERGENCY_STOP} is already latched on an
     * {@link CoreEngine.Status#EMERGENCY_STOPPED} engine: repeated calls do not
     * inflate {@code controlEpoch}.
     */
    public Transition humanStop(String reason) {
        Objects.requireNonNull(reason, "reason");
        synchronized (lock) {
            Authority from = ownerLocked();
            long before = epochLocked();
            if (engine.humanHold() == HumanHold.EMERGENCY_STOP
                    && engine.status() == CoreEngine.Status.EMERGENCY_STOPPED) {
                return new Transition(TransitionKind.NOOP, from, from,
                        before, before, false, reason);
            }
            boolean hadTask = engine.hasRunningOrParkedTask();
            try {
                engine.onLocalUserEmergencyStop();
            } finally {
                reconcileLocked();
            }
            return new Transition(TransitionKind.HUMAN_STOP, from, ownerLocked(),
                    before, epochLocked(), hadTask, reason);
        }
    }

    /**
     * Explicit human release of a human hold. Advances the epoch, but never
     * grants anything: the agent must call {@link #acquireMining} again.
     * A second explicit F9 acknowledges neutral AWAITING_EXPLICIT_COMMAND.
     */
    public Transition humanRelease(String reason) {
        Objects.requireNonNull(reason, "reason");
        synchronized (lock) {
            Authority from = ownerLocked();
            long before = epochLocked();
            if (from == Authority.NONE && engine.status() == CoreEngine.Status.AWAITING_EXPLICIT_COMMAND) {
                engine.clearAwaitingExplicitCommand();
            } else if (from == Authority.HUMAN
                    || (from == Authority.NONE && engine.status() == CoreEngine.Status.BLOCKED)) {
                engine.resetLocalControl();
            } else {
                return new Transition(TransitionKind.NOOP, from, from, before, before, false, reason);
            }
            reconcileLocked();
            return new Transition(TransitionKind.HUMAN_RELEASE, from, ownerLocked(),
                    before, epochLocked(), false, reason);
        }
    }

    /** Alias for {@link #humanOverride(String)} matching Stage C1 contract naming. */
    public Transition revokeByHuman(String reason) {
        return humanOverride(reason);
    }

    /** Alias for {@link #humanCancel(String)} matching Stage C1 contract naming. */
    public Transition cancel(String reason) {
        return humanCancel(reason);
    }

    /** Alias for {@link #humanStop(String)} matching Stage C1 contract naming. */
    public Transition stop(String reason) {
        return humanStop(reason);
    }

    /** Alias for {@link #release(Lease)} matching Stage C1 contract naming. */
    public ReleaseOutcome releaseControl(Lease lease) {
        return release(lease);
    }

    /** Alias for {@link #humanRelease(String)} matching Stage C1 contract naming. */
    public Transition releaseControl(String reason) {
        return humanRelease(reason);
    }

    public boolean isHumanOverrideAvailable(boolean baritoneDriving) {
        synchronized (lock) {
            return canHumanOverrideLocked(baritoneDriving);
        }
    }

    /**
     * Physical input overrides SurvivalGuard and active external tasks.
     * A legacy accounting task is overridden only while Baritone is driving.
     */
    public Transition onHumanInput(boolean manualMovementInput, boolean baritoneDriving) {
        synchronized (lock) {
            if (manualMovementInput && canHumanOverrideLocked(baritoneDriving)) {
                return humanOverride("HUMAN_MANUAL_INPUT");
            }
            return noopLocked("NO_TAKEOVER");
        }
    }

    /**
     * A human typed a Baritone chat command. Stop/cancel/forcecancel/pause
     * revoke agent work (alive or parked behind the Guard). Without agent work
     * Baritone handles its own command and no human hold is latched.
     */
    public Transition onHumanBaritoneCommand(String message, String prefix) {
        String verb = baritoneCancelVerb(message, prefix);
        synchronized (lock) {
            if (verb == null) return noopLocked("NOT_A_CANCEL_COMMAND");
            if (!engine.hasRunningOrParkedTask() && ownerLocked() != Authority.GUARD) {
                return noopLocked("NO_AGENT_WORK");
            }
            return humanCancel("HUMAN_BARITONE_" + verb.toUpperCase(Locale.ROOT));
        }
    }

    Transition acquireSurvivalGuard(String reason) {
        synchronized (lock) {
            Authority from = ownerLocked();
            if (from == Authority.GUARD || from == Authority.HUMAN) return noopLocked(reason);
            long before = epochLocked();
            boolean hadTask = from == Authority.AGENT;
            try {
                engine.acquireSurvivalGuard(reason);
            } finally {
                reconcileLocked();
            }
            return new Transition(hadTask ? TransitionKind.GUARD_REVOKE : TransitionKind.GUARD_ACQUIRE,
                    from, Authority.GUARD, before, epochLocked(), hadTask, reason);
        }
    }

    Transition releaseSurvivalGuard(String reason) {
        synchronized (lock) {
            if (engine.guardMode() != CoreEngine.GuardMode.ACTIVE) return noopLocked(reason);
            long before = epochLocked();
            engine.releaseSurvivalGuard(false, reason);
            return new Transition(TransitionKind.GUARD_RELEASE, Authority.GUARD, Authority.NONE,
                    before, epochLocked(), false, reason);
        }
    }

    void worldDisconnected() {
        runLocked(() -> {
            if (engine.guardMode() == CoreEngine.GuardMode.ACTIVE) {
                releaseSurvivalGuard("WORLD_DISCONNECTED");
            } else if (engine.hasRunningOrParkedTask()) {
                engine.revokeTaskControl("WORLD_DISCONNECTED", TaskOutcome.CANCELLED_BY_DISCONNECT);
            }
        });
    }

    /** Returns the cancel verb (lower case) if {@code message} is a Baritone cancel command. */
    public static String baritoneCancelVerb(String message, String prefix) {
        if (message == null || prefix == null || prefix.isEmpty()) return null;
        String trimmed = message.strip();
        if (!trimmed.startsWith(prefix)) return null;
        String rest = trimmed.substring(prefix.length()).strip();
        if (rest.isEmpty()) return null;
        int space = rest.indexOf(' ');
        String verb = (space < 0 ? rest : rest.substring(0, space)).toLowerCase(Locale.ROOT);
        return BARITONE_CANCEL_VERBS.contains(verb) ? verb : null;
    }

    // ------------------------------------------------------------- tick/locks

    /** Runs the Guard/engine tick under the monitor and reconciles ownership afterwards. */
    public <T> T tick(Supplier<T> guardTick) {
        Objects.requireNonNull(guardTick, "guardTick");
        synchronized (lock) {
            try {
                return guardTick.get();
            } finally {
                reconcileLocked();
            }
        }
    }

    /** Any other engine-mutating adapter code (provenance, disconnect) must run here. */
    public void runLocked(Runnable action) {
        Objects.requireNonNull(action, "action");
        synchronized (lock) {
            try {
                action.run();
            } finally {
                reconcileLocked();
            }
        }
    }

    // ---------------------------------------------------------------- queries

    public Authority owner() { synchronized (lock) { return ownerLocked(); } }
    public HumanHold hold() { synchronized (lock) { return engine.humanHold(); } }
    public long controlEpoch() { synchronized (lock) { return epochLocked(); } }
    public UUID session() { return session; }

    public Snapshot snapshot() {
        synchronized (lock) {
            return new Snapshot(ownerLocked(), engine.humanHold(), epochLocked(), engine.report().status(),
                    engine.guardMode(), currentLeaseLocked());
        }
    }

    // ---------------------------------------------------------------- private

    private Transition humanRevoke(TransitionKind kind, String reason) {
        Objects.requireNonNull(reason, "reason");
        synchronized (lock) {
            Authority from = ownerLocked();
            long before = epochLocked();
            if (engine.humanHold() != HumanHold.NONE && !engine.hasRunningOrParkedTask()) {
                return new Transition(TransitionKind.NOOP, from, from, before, before, false, reason);
            }
            boolean stopped;
            try {
                if (engine.humanHold() != HumanHold.EMERGENCY_STOP) engine.setHumanHold(HumanHold.CANCELLED);
                if (from == Authority.GUARD) {
                    stopped = engine.hasRunningOrParkedTask();
                    engine.releaseSurvivalGuard(true, reason);
                } else {
                    stopped = engine.revokeTaskControl(reason, TaskOutcome.CANCELLED_BY_HUMAN);
                    if (!stopped && engine.guardMode() == CoreEngine.GuardMode.NONE
                            && engine.status() != CoreEngine.Status.EMERGENCY_STOPPED) {
                        world.stopTaskMovement();
                    }
                }
                leasedTaskId = null;
                lastLeaseEpoch = -1;
            } finally {
                reconcileLocked();
            }
            return new Transition(kind, from, ownerLocked(), before, epochLocked(), stopped, reason);
        }
    }

    private Transition noopLocked(String reason) {
        Authority owner = ownerLocked();
        long now = epochLocked();
        return new Transition(TransitionKind.NOOP, owner, owner, now, now, false, reason);
    }

    private long epochLocked() { return engine.report().controlEpoch(); }

    private Authority ownerLocked() {
        return switch (engine.controlOwner()) {
            case HUMAN -> Authority.HUMAN;
            case GUARD -> Authority.GUARD;
            case AGENT -> Authority.AGENT;
            case NONE -> Authority.NONE;
        };
    }

    private boolean canHumanOverrideLocked(boolean baritoneDriving) {
        Authority owner = ownerLocked();
        return (owner == Authority.AGENT && (baritoneDriving || engine.hasExternalTask() || engine.hasSequenceLease()))
                || owner == Authority.GUARD;
    }

    private Lease currentLeaseLocked() {
        if (ownerLocked() != Authority.AGENT) return null;
        CoreEngine.Token live = engine.currentToken();
        return live == null ? null : new Lease(session, Authority.AGENT, live);
    }

    private Verdict validateLocked(Lease lease) {
        if (lease == null) return Verdict.NO_LEASE;
        if (!session.equals(lease.session())) return Verdict.FOREIGN_SESSION;
        if (lease.holder() != Authority.AGENT) return Verdict.NO_LEASE;
        if (lease.controlEpoch() != epochLocked()) return Verdict.STALE_EPOCH;
        if (engine.humanHold() != HumanHold.NONE) return Verdict.HUMAN_OWNS_CONTROL;
        if (engine.guardMode() != CoreEngine.GuardMode.NONE) return Verdict.GUARD_OWNS_CONTROL;
        CoreEngine.Token live = engine.currentToken();
        if (live == null || !live.equals(lease.token())) return Verdict.LEASE_EXPIRED;
        return Verdict.ACCEPTED;
    }

    /**
     * Restores invariants after any engine mutation:
     * (1) EMERGENCY_STOPPED always means a human hold;
     * (2) no live agent task may exist under a human hold;
     * (3) an agent lease that ended inside CoreEngine without an epoch change
     *     (COMPLETED, TIMEOUT, BLOCKED) still advances the epoch.
     */
    private void reconcileLocked() {
        CoreEngine.Status status = engine.status();
        CoreEngine.Token live = engine.currentToken();
        if (live != null && engine.humanHold() != HumanHold.NONE) {
            engine.revokeTaskControl("HUMAN_HOLD_ACTIVE", TaskOutcome.CANCELLED_BY_HUMAN);
            leasedTaskId = null;
            lastLeaseEpoch = -1;
            return;
        }
        if (live != null) {
            leasedTaskId = live.taskId();
            lastLeaseEpoch = live.controlEpoch();
            return;
        }
        if (leasedTaskId == null) return;
        boolean parked = engine.hasRunningOrParkedTask()
                && leasedTaskId.equals(engine.report().taskId());
        if (parked) return;
        if (!engine.hasSequenceLease() && epochLocked() == lastLeaseEpoch) {
            engine.revokeTaskControl("AGENT_LEASE_ENDED_" + status);
        }
        leasedTaskId = null;
        lastLeaseEpoch = -1;
    }
}
