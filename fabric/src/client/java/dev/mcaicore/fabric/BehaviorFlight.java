package dev.mcaicore.fabric;

import dev.mcaicore.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;

/** NavFlightRecorder v2. State here belongs only to diagnostics on the render thread. */
final class BehaviorFlight implements Flight.Sink {
    private final Thread producer = Thread.currentThread();
    private final FlightJournal journal;
    private final boolean persistent;
    private java.util.function.Consumer<FlightJournal.Event> observer;
    private final AtomicLong faults = new AtomicLong();
    private final ObservedWorld view = new ObservedWorld();
    private long seq, tick, worldTick, revision, observation, generation, life, session;
    private long mission, task, token, epoch, route, nextId, goal, decision, action, bind;
    private long captureNs, observationNs;
    private String owner = "UNKNOWN";
    private boolean connected, dead, refresh = true;
    private CoreEngine.Token bound;
    private final Map<Long,Long> attacks = new LinkedHashMap<>();
    private final Map<UUID,Long> drops = new LinkedHashMap<>();
    private long plannedBlock, lastRule;
    private net.minecraft.world.phys.Vec3 lastPosition;
    private net.minecraft.core.BlockPos lastMiningTarget;
    private long lastStopTick = -1;
    private double lastFailureDistance;
    private int switches;
    private double distance;
    private String movementReason;
    private boolean blockAction;
    private long lastFailure, repeats;
    private String previousFailure, leaseSource;

    BehaviorFlight(Path root) { this(root, true); }

    BehaviorFlight(Path root, boolean persistent) {
        this.persistent = persistent;
        journal = new FlightJournal(root, FlightJournal.Limits.configured());
    }

    void open(AiCoreConfig config) {
        if (persistent) journal.start();
        Flight.attach(this);
        Flight.event("RunStarted", "NavFlightRecorder",
                "baseline", BuildMetadata.gitRevision(),
                "gitCommit", BuildMetadata.gitCommit(),
                "buildHash", BuildMetadata.buildHash(),
                "minecraft", "26.3",
                "baritone", "5bb372ef", "policy", 1, "autonomy", config.autonomyEnabled(),
                "background", config.backgroundAutonomy(), "protection", config.protectStructures(),
                "autoEat", config.autoEatEnabled());
    }

    String warning() {
        if (journal.failure != null) return "Recorder: " + journal.failure;
        return journal.dropped == 0 ? null : "Recorder: lost " + journal.dropped;
    }

    void close() {
        disconnect();
        Flight.event("RecordingClosed", "client", "dropped", journal.dropped, "faults", faults.get());
        Flight.attach(null);
        if (persistent) {
            journal.close();
            if (!journal.await(2000) || journal.failure != null)
                System.err.println("MCAICORE Flight close incomplete: " + journal.failure);
        }
    }

    void observe(java.util.function.Consumer<FlightJournal.Event> listener) {
        observer = listener;
        refresh = true;
    }

    void disconnect() {
        if (connected) {
            Flight.event("Disconnect", "client", "active", task != 0, "dead", dead);
            connected = false;
            reset();
        }
    }

    private void reset() {
        task = token = goal = mission = bind = action = decision = route = observation = revision = 0;
        bound = null;
        refresh = true;
        owner = "UNKNOWN";
        view.reset();
        attacks.clear();
        drops.clear();
        lastRule = routeStart = goalEnd = 0;
        lastPosition = null;
        movementReason = null;
    }

    void sample(Minecraft c, long now, boolean changed, boolean newLife, boolean alive,
                StatusSnapshot status, boolean manual, boolean ready) {
        long start = System.nanoTime();
        try {
            tick = now;
            worldTick = status.activeWorldTick();
            lastRule = decision = action = 0;
            if (!connected || changed) {
                session++;
                generation++;
                life++;
                reset();
                connected = true;
                dead = false;
            } else if (alive && (dead || newLife)) {
                life++;
                reset();
            }
            if (!alive && !dead) Flight.event("Death", "player", "active", task != 0);
            dead = !alive;
            if (epoch != status.controlEpoch() || !owner.equals(status.owner().name())) {
                Flight.event("OwnershipChanged", "sample", "to", status.owner().name(), "epoch", status.controlEpoch());
            }
            long missed = faults.getAndSet(0);
            if (missed > 0) {
                refresh = true;
                Flight.event("RecordingGap", "capture", "count", missed, "reason", "UNAVAILABLE");
            }
            if (task != 0 && c.player != null && !manual && alive) {
                var here = c.player.position();
                if (lastPosition != null) {
                    double step = here.distanceTo(lastPosition);
                    if (step > 0) {
                        distance += step;
                        Flight.event("Movement", "player", "distance", step, "taskDistance", distance,
                                "reason", movementReason == null ? "NO_ACTIVE_ROUTE" : movementReason);
                    }
                }
                lastPosition = here;
            } else {
                lastPosition = null;
            }
            boolean key = refresh || tick % 200 == 0;
            refresh = false;
            revision++;
            Object[] fields = view.snapshot(c, key, revision, manual, ready);
            long frame = Flight.event(key ? "WorldKeyframe" : "WorldDelta", "player", fields);
            observation = Flight.linked("Observed", "client", frame, "ready", ready, "manual", manual,
                    "alive", alive, "paused", status.paused(), "hold", status.hold(),
                    "pathing", status.baritone().pathing(), "leaseTicks", status.leaseExpiresInTicks());
        } catch (RuntimeException ignored) {
            fault();
            refresh = true;
        } finally {
            observationNs = System.nanoTime() - start;
        }
    }

    void timing(int fps) {
        if (observationNs + captureNs >= 2_000_000L)
            Flight.event("Incident", "capture", "reason", "LONG_CAPTURE");
        Flight.event("CaptureTiming", "client", "snapshotNs", observationNs, "hooksNs", captureNs,
                "fps", fps, "queueHigh", journal.highEvents);
        observationNs = captureNs = 0;
    }

    @Override public void fault() { faults.incrementAndGet(); }

    @Override public long record(String kind, String source, long parent, Object[] fields) {
        if (Thread.currentThread() != producer) {
            fault();
            return 0;
        }
        long start = System.nanoTime();
        boolean sample = kind.startsWith("World") || kind.equals("Observed") || source.equals("effective")
                || source.equals("sample");
        try {
            if (kind.equals("Observed") || kind.equals("LeaseBound") || kind.equals("LeaseEnded")
                    || source.equals("food.evaluate") || source.equals("goal.step") || source.equals("C4.tick")
                    || source.equals("goal.execute")) lastRule = 0;
            if (kind.equals("LeaseBound")) {
                // Both values arrive together from startExternalTask. Never retain the external string.
                attacks.clear();
                drops.clear();
                lastMiningTarget = null;
                lastStopTick = -1;
                lastPosition = null;
                lastFailureDistance = 0;
                previousFailure = null;
                repeats = 0;
                switches = 0;
                distance = 0;
                movementReason = null;
                leaseSource = source;
                String external = (String)fields[1];
                bound = (CoreEngine.Token)fields[3];
                epoch = bound.controlEpoch();
                owner = "AGENT";
                task = ++nextId;
                token = ++nextId;
                fields[1] = task;
                fields[3] = token;
                mission = source.equals("GOAL") && goal != 0 ? goal : ++nextId;
                if (source.equals("GOAL")) { goal = mission; goalEnd = 0; }
                if (external == null) throw new IllegalArgumentException();
                decision = action = 0;
            }
            if (kind.equals("OwnershipChanged")) {
                owner = (String)fields[1];
                epoch = (long)fields[3];
            }
            if (kind.equals("RouteRequested")) {
                route = ++nextId;
                for (int i = 0; i + 1 < fields.length; i += 2)
                    if ("purpose".equals(fields[i])) movementReason = Flight.code(String.valueOf(fields[i + 1]));
            }
            if (kind.equals("RouteCancelled")) movementReason = null;
            if (task != 0 && kind.equals("Prediction") && source.equals("outgoing")
                    && fields.length >= 2 && "STOP_DESTROY_BLOCK".equals(String.valueOf(fields[1]))) {
                if (lastStopTick >= 0) Flight.event("ActionSpan", "mining",
                        "previousStopTick", lastStopTick, "stopTick", tick, "stopToStopTicks", tick - lastStopTick);
                lastStopTick = tick;
            }
            if (kind.equals("DecisionPlanned") && fields.length >= 2
                    && fields[1] instanceof net.minecraft.core.BlockPos block && source.endsWith(".clickBlock")) {
                if (lastStopTick >= 0) Flight.event("ActionSpan", "mining",
                        "previousStopTick", lastStopTick, "clickTick", tick, "breakToClickTicks", tick - lastStopTick);
                if (lastMiningTarget != null && !lastMiningTarget.equals(block)) Flight.event("TargetSwitch", "mining",
                        "from", lastMiningTarget, "to", block, "count", ++switches);
                lastMiningTarget = block.immutable();
            }
            if (kind.equals("Receipt") || kind.equals("Reconciled") || kind.equals("LeaseEnded")) {
                previousFailure = null;
                repeats = 0;
            }
            if (kind.equals("LeaseEnded") && "GOAL".equals(leaseSource)) goalEnd = seq + 1;
            if (kind.equals("MissionEnded") && source.equals("GOAL")) parent = goalEnd;
            if (kind.equals("Receipt") && source.equals("goal.pickup")) {
                var origin = (net.minecraft.core.BlockPos) fields[5];
                parent = attacks.getOrDefault(origin.asLong(), bind);
            }
            if (kind.equals("Receipt") && fields[0].equals("token")) {
                boolean same = bound != null && bound.equals(fields[1]);
                fields[1] = same ? token : 0L;
                if (!same) fields[3] = "INDETERMINATE";
            }
            if (kind.equals("DropLinked")) {
                var block = (net.minecraft.core.BlockPos) fields[1];
                var entity = (UUID) fields[3];
                if (drops.containsKey(entity)) return drops.get(entity);
                if (drops.size() >= 256) drops.remove(drops.keySet().iterator().next());
                drops.put(entity, seq+1);
                fields[3] = seq+1;
                parent = attacks.getOrDefault(block.asLong(), bind);
            }
            if (kind.equals("ProofObserved")) {
                long link = drops.getOrDefault((UUID) fields[1], 0L);
                fields[1] = link;
                parent = link == 0 ? bind : link;
            }
            int weight = 512;
            for (int i = 1; i < fields.length; i += 2) {
                Object value = fields[i];
                if (value instanceof net.minecraft.core.BlockPos pos) {
                    if (kind.equals("DecisionPlanned")) plannedBlock = pos.asLong();
                    fields[i] = view.relative(pos);
                    weight += 2048;
                } else if (value instanceof String text) {
                    if (text.length() > 128) throw new IllegalArgumentException();
                    weight += text.length() * 2;
                } else if (value instanceof ObservedWorld.Values v) {
                    weight += v.weight();
                } else if (value != null && !(value instanceof Integer || value instanceof Long
                        || value instanceof Boolean || value instanceof Float || value instanceof Double
                        || value instanceof Enum<?>)) throw new IllegalArgumentException();
                weight += 96;
            }
            long id = ++seq;
            if (kind.equals("LeaseBound")) bind = id;
            if (kind.equals("DecisionPlanned")) {
                decision = id;
                if (parent == 0) parent = lastRule == 0 ? observation : lastRule;
                if (source.equals("C4.tick") || source.equals("guard.evaluate") || source.equals("food.evaluate")
                        || source.equals("goal.step") || source.equals("goal.execute") || source.equals("C4.mine")
                        || source.equals("melee.attack") || source.equals("native.start")
                        || source.equals("native.cancel")) lastRule = id;
                blockAction = source.endsWith(".clickBlock") || source.endsWith(".onPlayerDamageBlock");
            }
            if (kind.equals("ActionAttempt") || kind.equals("ActionDenied")) {
                action = id;
                if (parent == 0) decision = 0;
            }
            boolean effect = kind.equals("ActionAttempt") || kind.equals("ActionDenied") || kind.equals("ActionEnded")
                    || kind.equals("Prediction");
            if (blockAction && kind.equals("ActionAttempt")) {
                if (attacks.size() >= 256) attacks.remove(attacks.keySet().iterator().next());
                attacks.put(plannedBlock, id);
            }
            if (parent == 0) parent = switch (kind) {
                case "Prediction" -> action;
                case "RouteRequested" -> lastRule == 0 ? observation : lastRule;
                case "RoutePublished", "RouteCancelled" -> routeStart;
                case "MissionEnded", "Receipt", "LeaseEnded" -> bind;
                case "Perceived", "Wait", "DecisionTrace", "ActionSpan", "IdleTickSummary", "TargetSwitch" -> observation;
                default -> 0;
            };
            if (kind.equals("RouteRequested")) routeStart = id;
            boolean priority = switch (kind) {
                case "LeaseBound", "LeaseEnded", "OwnershipChanged", "HumanOverride", "RecordingGap",
                        "Incident", "Death", "Disconnect", "RecordingClosed", "MissionEnded", "Receipt" -> true;
                default -> false;
            };
            var scope = new FlightJournal.Scope(session, generation, life, mission, task, token, epoch, owner, route);
            var e = new FlightJournal.Event(id, journal.time(), tick, worldTick, scope, revision,
                    kind.equals("Observed") ? id : observation, parent,
                    effect || kind.equals("DecisionPlanned") ? decision : 0,
                    effect ? (kind.equals("ActionEnded") ? parent : action) : 0, kind, source, fields, weight);
            if (observer != null) {
                try { observer.accept(e); }
                catch (RuntimeException failure) { fault(); }
            }
            if (persistent && !journal.offer(e, priority)) refresh = true;
            if (kind.equals("LeaseEnded")) {
                if ("C4".equals(leaseSource) || "EXTERNAL".equals(leaseSource))
                    Flight.linked("MissionEnded", leaseSource, id, fields);
                task = token = bind = action = 0;
                bound = null;
                mission = goal;
            }
            if (kind.equals("MissionEnded") && source.equals("GOAL")) goal = mission = 0;
            if (kind.equals("RouteCancelled")) route = routeStart = 0;
            if (kind.equals("ActionEnded") || kind.equals("ActionDenied")) action = 0;
            if (kind.equals("RouteCancelled") && fields.length >= 2 && fields[1] instanceof String reason
                    && !reason.equals("ARRIVED_VERIFIED") && !reason.equals("PICKUP_TOUCHED")) {
                repeats = reason.equals(previousFailure) && tick - lastFailure < 200
                        && distance - lastFailureDistance < .25 ? repeats + 1 : 1;
                lastFailureDistance = distance;
                previousFailure = reason;
                lastFailure = tick;
                if (repeats == 3) Flight.linked("Incident", "routeLoop", id, "reason", reason);
            }
            return id;
        } finally {
            if (!sample) captureNs += System.nanoTime() - start;
        }
    }

    private long routeStart, goalEnd;
}
