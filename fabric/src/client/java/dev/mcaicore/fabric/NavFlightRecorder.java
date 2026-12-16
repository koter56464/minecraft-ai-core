package dev.mcaicore.fabric;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.util.Util;

/**
 * Bounded navigation flight recorder for diagnosing descent yaw oscillation.
 *
 * <p>Disabled by default; enable with {@code -Dmcaicore.navTelemetry=true}.
 * When disabled, callers observe a single boolean flag check with zero allocations.
 * When enabled, preallocated ring/incident buffers capture at most 64 pre-trigger ticks,
 * 1 trigger tick, and 32 post-trigger ticks, up to 8 incidents and 2 MiB total output
 * per Minecraft session, serialized asynchronously off game tick threads.
 */
public final class NavFlightRecorder {
    private static volatile BehaviorFlight behavior;

    static BehaviorFlight startBehavior(Path gameDirectory, AiCoreConfig config, boolean manualTests) {
        boolean persistent = Boolean.getBoolean("mcaicore.flight");
        if (!persistent && !manualTests) return null;
        try {
            behavior = new BehaviorFlight(gameDirectory.resolve("mcaicore-flight"), persistent);
            behavior.open(config);
            return behavior;
        } catch (RuntimeException unavailable) {
            dev.mcaicore.Flight.attach(null);
            return null;
        }
    }

    static boolean observeBehavior(java.util.function.Consumer<FlightJournal.Event> observer) {
        if (behavior == null) return false;
        behavior.observe(observer);
        return true;
    }

    static String warning() { return behavior == null ? null : behavior.warning(); }

    static synchronized void stopAll() {
        BehaviorFlight current = behavior;
        behavior = null;
        if (current != null) current.close();
        if (globalInstance != null) globalInstance.closeAndDrain(500);
    }

    public static final int SCHEMA_VERSION = 1;
    public static final int PRE_TRIGGER_CAPACITY = 64;
    public static final int POST_TRIGGER_CAPACITY = 32;
    public static final int MAX_INCIDENT_FRAMES = PRE_TRIGGER_CAPACITY + 1 + POST_TRIGGER_CAPACITY;
    public static final int MAX_INCIDENTS_PER_SESSION = 8;
    public static final long MAX_SESSION_BYTES = 2L * 1024L * 1024L;
    public static final int LANDING_RECOVERY_WINDOW_TICKS = 8;
    public static final int RECENT_DESCENT_WINDOW_TICKS = 32;
    public static final double YAW_JUMP_TRIGGER_DEGREES = 90.0;

    private static final boolean PROPERTY_ENABLED = Boolean.getBoolean("mcaicore.navTelemetry");
    private static volatile NavFlightRecorder globalInstance;

    public enum TriggerReason {
        DESCENT_OVERSHOOT_BLOCKED,
        DESCENT_YAW_JUMP_90,
        DESCENT_STALL_OR_RECOVERY
    }

    public enum RecoveryReason {
        NONE,
        PATH_FAILED,
        CHUNK_UNAVAILABLE,
        STALLED,
        PLAN_PATH_FAILED
    }

    public enum Decision {
        NONE,
        PLANNING,
        STEER,
        WAYPOINT_ADVANCED,
        SEGMENT_REACHED,
        RECOVER,
        FAILED,
        ROUTE_REACHED
    }

    public interface Sink {
        void write(int incidentId, String fileName, byte[] utf8Payload) throws IOException;
    }

    public static final class Snapshot {
        public long routeTickIndex;
        public long tickArg;
        public long gameTick = -1L;

        public String taskId = "UNAVAILABLE";
        public long controlEpoch = -1L;
        public String purpose = "UNAVAILABLE";
        public int segmentId;

        public int edgeIndex = -1;
        public int waypointIndex = -1;
        public int stepCount;

        public boolean hasPrevWaypoint;
        public int prevWaypointX, prevWaypointY, prevWaypointZ;
        public boolean hasTargetWaypoint;
        public int targetWaypointX, targetWaypointY, targetWaypointZ;
        public boolean hasNextWaypoint;
        public int nextWaypointX, nextWaypointY, nextWaypointZ;

        public double playerX, playerY, playerZ;
        public double velX, velY, velZ;
        public boolean onGround;
        public boolean horizontalCollision;
        public boolean verticalCollision;

        public boolean hasEdgeMetrics;
        public double dx = Double.NaN;
        public double dz = Double.NaN;
        public double horizontalDist = Double.NaN;
        public double dy = Double.NaN;
        public double signedEdgeProgress = Double.NaN;
        public double edgeLength = Double.NaN;
        public int edgeDy;

        public float yawBefore;
        public float desiredYaw = Float.NaN;
        public float yawAfter;
        public float yawDelta;

        public boolean moveForward;
        public boolean jump;
        public boolean sprint;
        public boolean sneak;
        public boolean moveLeft;
        public boolean moveRight;
        public boolean moveBack;

        public boolean edgeValid;
        public boolean gateHorizontalOk;
        public boolean gateVerticalOk;
        public boolean gateOnGroundOk;
        public boolean waypointAdvanced;

        public boolean movementReleased;
        public boolean stallTriggered;
        public RecoveryReason recoveryReason = RecoveryReason.NONE;
        public Decision decision = Decision.NONE;
        public String routeResult = "NONE";
        public String failureReason = "NONE";

        public void reset() {
            routeTickIndex = 0L;
            tickArg = 0L;
            gameTick = -1L;
            taskId = "UNAVAILABLE";
            controlEpoch = -1L;
            purpose = "UNAVAILABLE";
            segmentId = 0;
            edgeIndex = -1;
            waypointIndex = -1;
            stepCount = 0;
            hasPrevWaypoint = false;
            prevWaypointX = prevWaypointY = prevWaypointZ = 0;
            hasTargetWaypoint = false;
            targetWaypointX = targetWaypointY = targetWaypointZ = 0;
            hasNextWaypoint = false;
            nextWaypointX = nextWaypointY = nextWaypointZ = 0;
            playerX = playerY = playerZ = 0.0;
            velX = velY = velZ = 0.0;
            onGround = false;
            horizontalCollision = false;
            verticalCollision = false;
            hasEdgeMetrics = false;
            dx = dz = horizontalDist = dy = signedEdgeProgress = edgeLength = Double.NaN;
            edgeDy = 0;
            yawBefore = 0f;
            desiredYaw = Float.NaN;
            yawAfter = 0f;
            yawDelta = 0f;
            moveForward = jump = sprint = sneak = moveLeft = moveRight = moveBack = false;
            edgeValid = gateHorizontalOk = gateVerticalOk = gateOnGroundOk = waypointAdvanced = false;
            movementReleased = stallTriggered = false;
            recoveryReason = RecoveryReason.NONE;
            decision = Decision.NONE;
            routeResult = "NONE";
            failureReason = "NONE";
        }

        public void copyFrom(Snapshot s) {
            this.routeTickIndex = s.routeTickIndex;
            this.tickArg = s.tickArg;
            this.gameTick = s.gameTick;
            this.taskId = s.taskId;
            this.controlEpoch = s.controlEpoch;
            this.purpose = s.purpose;
            this.segmentId = s.segmentId;
            this.edgeIndex = s.edgeIndex;
            this.waypointIndex = s.waypointIndex;
            this.stepCount = s.stepCount;
            this.hasPrevWaypoint = s.hasPrevWaypoint;
            this.prevWaypointX = s.prevWaypointX;
            this.prevWaypointY = s.prevWaypointY;
            this.prevWaypointZ = s.prevWaypointZ;
            this.hasTargetWaypoint = s.hasTargetWaypoint;
            this.targetWaypointX = s.targetWaypointX;
            this.targetWaypointY = s.targetWaypointY;
            this.targetWaypointZ = s.targetWaypointZ;
            this.hasNextWaypoint = s.hasNextWaypoint;
            this.nextWaypointX = s.nextWaypointX;
            this.nextWaypointY = s.nextWaypointY;
            this.nextWaypointZ = s.nextWaypointZ;
            this.playerX = s.playerX;
            this.playerY = s.playerY;
            this.playerZ = s.playerZ;
            this.velX = s.velX;
            this.velY = s.velY;
            this.velZ = s.velZ;
            this.onGround = s.onGround;
            this.horizontalCollision = s.horizontalCollision;
            this.verticalCollision = s.verticalCollision;
            this.hasEdgeMetrics = s.hasEdgeMetrics;
            this.dx = s.dx;
            this.dz = s.dz;
            this.horizontalDist = s.horizontalDist;
            this.dy = s.dy;
            this.signedEdgeProgress = s.signedEdgeProgress;
            this.edgeLength = s.edgeLength;
            this.edgeDy = s.edgeDy;
            this.yawBefore = s.yawBefore;
            this.desiredYaw = s.desiredYaw;
            this.yawAfter = s.yawAfter;
            this.yawDelta = s.yawDelta;
            this.moveForward = s.moveForward;
            this.jump = s.jump;
            this.sprint = s.sprint;
            this.sneak = s.sneak;
            this.moveLeft = s.moveLeft;
            this.moveRight = s.moveRight;
            this.moveBack = s.moveBack;
            this.edgeValid = s.edgeValid;
            this.gateHorizontalOk = s.gateHorizontalOk;
            this.gateVerticalOk = s.gateVerticalOk;
            this.gateOnGroundOk = s.gateOnGroundOk;
            this.waypointAdvanced = s.waypointAdvanced;
            this.movementReleased = s.movementReleased;
            this.stallTriggered = s.stallTriggered;
            this.recoveryReason = s.recoveryReason;
            this.decision = s.decision;
            this.routeResult = s.routeResult;
            this.failureReason = s.failureReason;
        }
    }

    private static final class ActiveIncident {
        final Snapshot[] frames = new Snapshot[MAX_INCIDENT_FRAMES];
        int incidentId;
        TriggerReason primaryTrigger;
        final List<TriggerReason> coalescedTriggers = new ArrayList<>(4);
        int frameCount;
        int preTriggerCount;
        int postTriggerCount;
        int postTriggerRemaining;
        long triggerRouteTick;
        String taskId = "UNAVAILABLE";
        long controlEpoch = -1L;
        String purpose = "UNAVAILABLE";
        boolean truncated;
        boolean sealedEarly;
        String sealReason = "COMPLETE";
        boolean open;

        ActiveIncident() {
            for (int i = 0; i < frames.length; i++) frames[i] = new Snapshot();
        }

        void reset() {
            incidentId = 0;
            primaryTrigger = null;
            coalescedTriggers.clear();
            frameCount = 0;
            preTriggerCount = 0;
            postTriggerCount = 0;
            postTriggerRemaining = 0;
            triggerRouteTick = 0L;
            taskId = "UNAVAILABLE";
            controlEpoch = -1L;
            purpose = "UNAVAILABLE";
            truncated = false;
            sealedEarly = false;
            sealReason = "COMPLETE";
            open = false;
        }
    }

    private record PendingWrite(int incidentId, String fileName, ActiveIncident sealed) { }

    private final boolean enabled;
    private final Path outputDirectory;
    private final Sink sink;
    private final boolean asyncWriterEnabled;
    private final String sessionTag;

    // Preallocated only when enabled == true.
    private final Snapshot[] preBuffer;
    private final Snapshot scratch;
    private ActiveIncident activeIncident;
    private final BlockingQueue<PendingWrite> writeQueue;
    private final Executor asyncExecutor;
    private final AtomicBoolean drainScheduled;
    private final Object drainLock = new Object();

    private int preHead;
    private int preCount;
    private int recentLandingTicksRemaining;
    private int recentDescentTicksRemaining;

    private String currentTaskId = "UNAVAILABLE";
    private long currentControlEpoch = -1L;
    private Object currentRouteToken;

    private int incidentsCreated;
    private final AtomicInteger droppedSessionCap = new AtomicInteger();
    private final AtomicInteger droppedByteCap = new AtomicInteger();
    private final AtomicInteger droppedWriterSaturated = new AtomicInteger();
    private final AtomicInteger droppedIoError = new AtomicInteger();
    private final AtomicInteger writtenIncidents = new AtomicInteger();
    private final AtomicLong writtenBytes = new AtomicLong();
    private volatile boolean closed;
    private volatile java.util.function.Consumer<Snapshot> trialObserver;
    private Snapshot trialScratch;

    public static NavFlightRecorder global(Path gameDirectory) {
        if (!PROPERTY_ENABLED) {
            if (globalInstance == null) {
                synchronized (NavFlightRecorder.class) {
                    if (globalInstance == null) {
                        globalInstance = new NavFlightRecorder(false, null, null, false);
                    }
                }
            }
            return globalInstance;
        }
        if (globalInstance == null) {
            synchronized (NavFlightRecorder.class) {
                if (globalInstance == null) {
                    Path base = gameDirectory != null ? gameDirectory : Path.of(".");
                    Path out = base.resolve("logs").resolve("mcaicore-nav-telemetry");
                    globalInstance = new NavFlightRecorder(true, out, null, true);
                }
            }
        }
        return globalInstance;
    }

    public static boolean isGlobalEnabled() {
        return PROPERTY_ENABLED;
    }

    NavFlightRecorder(boolean enabled, Path outputDirectory, Sink customSink, boolean asyncWriterEnabled) {
        this.enabled = enabled;
        this.outputDirectory = outputDirectory;
        this.asyncWriterEnabled = enabled && asyncWriterEnabled;
        this.sessionTag = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)
                .format(LocalDateTime.now()) + "-" + UUID.randomUUID().toString().substring(0, 6);
        if (!enabled) {
            this.sink = null;
            this.preBuffer = null;
            this.scratch = null;
            this.activeIncident = null;
            this.writeQueue = null;
            this.asyncExecutor = null;
            this.drainScheduled = null;
            return;
        }
        this.sink = customSink != null ? customSink : this::writeToDisk;
        this.preBuffer = new Snapshot[PRE_TRIGGER_CAPACITY];
        for (int i = 0; i < PRE_TRIGGER_CAPACITY; i++) this.preBuffer[i] = new Snapshot();
        this.scratch = new Snapshot();
        this.activeIncident = new ActiveIncident();
        if (this.asyncWriterEnabled) {
            this.writeQueue = new ArrayBlockingQueue<>(MAX_INCIDENTS_PER_SESSION);
            this.asyncExecutor = Util.nonCriticalIoPool();
            this.drainScheduled = new AtomicBoolean(false);
        } else {
            this.writeQueue = null;
            this.asyncExecutor = null;
            this.drainScheduled = null;
        }
    }

    public boolean isEnabled() {
        return enabled || trialObserver != null;
    }

    void setTrialObserver(java.util.function.Consumer<Snapshot> observer) {
        if (observer != null && trialScratch == null && !enabled) {
            trialScratch = new Snapshot();
        }
        this.trialObserver = observer;
    }

    public Path outputDirectory() {
        return outputDirectory;
    }

    /**
     * Returns the reusable scratch snapshot for the current tick.
     * Callers must check {@link #isEnabled()} before calling.
     */
    public Snapshot beginTick(Object routeToken, String taskId, long controlEpoch) {
        if (!enabled) {
            if (trialObserver == null) return null;
            if (trialScratch == null) trialScratch = new Snapshot();
            trialScratch.reset();
            trialScratch.taskId = taskId != null ? taskId : "UNAVAILABLE";
            trialScratch.controlEpoch = controlEpoch;
            return trialScratch;
        }
        String normalizedTask = taskId != null ? taskId : "UNAVAILABLE";
        if (currentRouteToken != routeToken
                || !normalizedTask.equals(currentTaskId)
                || controlEpoch != currentControlEpoch) {
            sealActive("CONTEXT_CHANGED");
            clearRingAndWindows();
            currentRouteToken = routeToken;
            currentTaskId = normalizedTask;
            currentControlEpoch = controlEpoch;
        }
        scratch.reset();
        scratch.taskId = normalizedTask;
        scratch.controlEpoch = controlEpoch;
        return scratch;
    }

    public void recordTick(Snapshot s) {
        if (s == null) return;
        java.util.function.Consumer<Snapshot> obs = trialObserver;
        if (!enabled && obs == null) return;
        try {
            s.yawDelta = normalizeAngleDegrees(s.yawAfter - s.yawBefore);
            if (obs != null) {
                try {
                    obs.accept(s);
                } catch (Exception ignored) {
                    // Isolate test observer failures from navigation and incident recording.
                }
            }
            if (!enabled) return;

            boolean descendingEdge = s.hasEdgeMetrics && s.edgeDy < 0;
            if (descendingEdge) {
                recentLandingTicksRemaining = LANDING_RECOVERY_WINDOW_TICKS;
                recentDescentTicksRemaining = RECENT_DESCENT_WINDOW_TICKS;
            }

            TriggerReason trigger = evaluateTrigger(s, descendingEdge);

            if (activeIncident.open) {
                if (trigger != null) {
                    activeIncident.coalescedTriggers.add(trigger);
                }
                if (activeIncident.frameCount < MAX_INCIDENT_FRAMES) {
                    activeIncident.frames[activeIncident.frameCount++].copyFrom(s);
                    activeIncident.postTriggerCount++;
                } else {
                    activeIncident.truncated = true;
                }
                activeIncident.postTriggerRemaining--;
                if (activeIncident.postTriggerRemaining <= 0) {
                    sealActive("POST_WINDOW_COMPLETE");
                }
            } else if (trigger != null) {
                if (incidentsCreated >= MAX_INCIDENTS_PER_SESSION) {
                    droppedSessionCap.incrementAndGet();
                } else {
                    openIncident(trigger, s);
                }
            } else {
                pushRing(s);
            }

            if (!descendingEdge) {
                if (recentLandingTicksRemaining > 0) recentLandingTicksRemaining--;
                if (recentDescentTicksRemaining > 0) recentDescentTicksRemaining--;
            }
        } catch (Exception ignored) {
            // Isolate ordinary telemetry failures from navigation.
        }
    }

    public void sealRoute(String reason) {
        if (!enabled) return;
        try {
            sealActive(reason != null ? reason : "ROUTE_TERMINATED");
            clearRingAndWindows();
            currentRouteToken = null;
        } catch (Exception ignored) {
            // Isolate ordinary telemetry failures from navigation.
        }
    }

    public void closeAndDrain(long timeoutMillis) {
        if (!enabled) return;
        if (activeIncident.open) sealActive("SHUTDOWN");
        if (asyncWriterEnabled && !writeQueue.isEmpty()) scheduleDrain();
        closed = true;
        if (!asyncWriterEnabled) return;
        if (timeoutMillis <= 0) return;
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        synchronized (drainLock) {
            while (drainScheduled.get() || !writeQueue.isEmpty()) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) break;
                try {
                    drainLock.wait(remainingNanos / 1_000_000L, (int) (remainingNanos % 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    /** Diagnostic yaw normalization into [-180.0, 180.0), separate from production steering. */
    public static float normalizeAngleDegrees(double degrees) {
        if (!Double.isFinite(degrees)) return Float.NaN;
        double wrapped = ((degrees % 360.0) + 540.0) % 360.0 - 180.0;
        return (float) wrapped;
    }

    public static double signedHorizontalProgress(double fromX, double fromZ,
                                                  double goalX, double goalZ,
                                                  double playerX, double playerZ) {
        double edgeDx = goalX - fromX;
        double edgeDz = goalZ - fromZ;
        double edgeLen = Math.hypot(edgeDx, edgeDz);
        if (edgeLen <= 1e-9) return 0.0;
        double relX = playerX - (fromX + 0.5);
        double relZ = playerZ - (fromZ + 0.5);
        return (relX * edgeDx + relZ * edgeDz) / edgeLen;
    }

    public int incidentsCreated() { return incidentsCreated; }
    public int writtenIncidents() { return writtenIncidents.get(); }
    public long writtenBytes() { return writtenBytes.get(); }
    public int droppedSessionCap() { return droppedSessionCap.get(); }
    public int droppedByteCap() { return droppedByteCap.get(); }
    public int droppedWriterSaturated() { return droppedWriterSaturated.get(); }
    public int droppedIoError() { return droppedIoError.get(); }

    private TriggerReason evaluateTrigger(Snapshot s, boolean descendingEdge) {
        if (descendingEdge
                && s.hasEdgeMetrics
                && Double.isFinite(s.signedEdgeProgress)
                && Double.isFinite(s.edgeLength)
                && s.signedEdgeProgress > s.edgeLength
                && !s.waypointAdvanced) {
            return TriggerReason.DESCENT_OVERSHOOT_BLOCKED;
        }
        if ((descendingEdge || recentLandingTicksRemaining > 0)
                && Float.isFinite(s.yawDelta)
                && Math.abs(s.yawDelta) >= YAW_JUMP_TRIGGER_DEGREES) {
            return TriggerReason.DESCENT_YAW_JUMP_90;
        }
        if ((s.stallTriggered || s.recoveryReason != RecoveryReason.NONE)
                && (activeIncident.open || descendingEdge || recentDescentTicksRemaining > 0)) {
            return TriggerReason.DESCENT_STALL_OR_RECOVERY;
        }
        return null;
    }

    private void openIncident(TriggerReason trigger, Snapshot triggerFrame) {
        activeIncident.reset();
        activeIncident.open = true;
        activeIncident.incidentId = ++incidentsCreated;
        activeIncident.primaryTrigger = trigger;
        activeIncident.triggerRouteTick = triggerFrame.routeTickIndex;
        activeIncident.taskId = triggerFrame.taskId;
        activeIncident.controlEpoch = triggerFrame.controlEpoch;
        activeIncident.purpose = triggerFrame.purpose;
        activeIncident.postTriggerRemaining = POST_TRIGGER_CAPACITY;

        int start = (preHead - preCount + PRE_TRIGGER_CAPACITY) % PRE_TRIGGER_CAPACITY;
        for (int i = 0; i < preCount; i++) {
            int idx = (start + i) % PRE_TRIGGER_CAPACITY;
            activeIncident.frames[activeIncident.frameCount++].copyFrom(preBuffer[idx]);
        }
        activeIncident.preTriggerCount = preCount;
        activeIncident.frames[activeIncident.frameCount++].copyFrom(triggerFrame);
        preCount = 0;
        preHead = 0;
    }

    private void pushRing(Snapshot s) {
        preBuffer[preHead].copyFrom(s);
        preHead = (preHead + 1) % PRE_TRIGGER_CAPACITY;
        if (preCount < PRE_TRIGGER_CAPACITY) preCount++;
    }

    private void clearRingAndWindows() {
        preHead = 0;
        preCount = 0;
        recentLandingTicksRemaining = 0;
        recentDescentTicksRemaining = 0;
    }

    private void sealActive(String reason) {
        if (!activeIncident.open) return;
        activeIncident.open = false;
        activeIncident.sealedEarly = !"POST_WINDOW_COMPLETE".equals(reason);
        activeIncident.sealReason = reason;

        ActiveIncident payload = activeIncident;
        dev.mcaicore.Flight.event("Incident", "nav.v1", "trigger", payload.primaryTrigger);
        String fileName = String.format(Locale.ROOT, "incident-%s-%03d-%s-t%d.json",
                sessionTag,
                activeIncident.incidentId,
                activeIncident.primaryTrigger.name().toLowerCase(Locale.ROOT),
                activeIncident.triggerRouteTick);
        int id = activeIncident.incidentId;
        activeIncident = new ActiveIncident();

        if (asyncWriterEnabled) {
            if (!writeQueue.offer(new PendingWrite(id, fileName, payload))) {
                droppedWriterSaturated.incrementAndGet();
            } else {
                scheduleDrain();
            }
        } else {
            flushOne(new PendingWrite(id, fileName, payload));
        }
    }

    private void scheduleDrain() {
        if (closed) return;
        if (drainScheduled.compareAndSet(false, true)) {
            try {
                asyncExecutor.execute(this::drainQueue);
            } catch (RuntimeException ex) {
                drainScheduled.set(false);
                droppedIoError.incrementAndGet();
                synchronized (drainLock) {
                    drainLock.notifyAll();
                }
            }
        }
    }

    private void drainQueue() {
        try {
            while (true) {
                PendingWrite item = writeQueue.poll();
                if (item == null) break;
                flushOne(item);
            }
        } catch (Exception ignored) {
            droppedIoError.incrementAndGet();
        } finally {
            drainScheduled.set(false);
            if (!writeQueue.isEmpty() && !closed) {
                scheduleDrain();
            }
            synchronized (drainLock) {
                drainLock.notifyAll();
            }
        }
    }

    private void flushOne(PendingWrite item) {
        byte[] utf8Payload = serializeIncident(item.sealed);
        long currentBytes = writtenBytes.get();
        if (currentBytes + utf8Payload.length > MAX_SESSION_BYTES) {
            droppedByteCap.incrementAndGet();
            return;
        }
        try {
            sink.write(item.incidentId, item.fileName, utf8Payload);
            writtenBytes.addAndGet(utf8Payload.length);
            writtenIncidents.incrementAndGet();
        } catch (Exception ignored) {
            droppedIoError.incrementAndGet();
        }
    }

    private void writeToDisk(int incidentId, String fileName, byte[] utf8Payload) throws IOException {
        Files.createDirectories(outputDirectory);
        Path target = outputDirectory.resolve(fileName);
        Files.write(target, utf8Payload, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    private byte[] serializeIncident(ActiveIncident inc) {
        StringBuilder sb = new StringBuilder(4096);
        long startTick = inc.frameCount > 0 ? inc.frames[0].routeTickIndex : inc.triggerRouteTick;
        long endTick = inc.frameCount > 0 ? inc.frames[inc.frameCount - 1].routeTickIndex : inc.triggerRouteTick;

        sb.append("{\n");
        sb.append("  \"schemaVersion\": ").append(SCHEMA_VERSION).append(",\n");
        sb.append("  \"incidentId\": ").append(inc.incidentId).append(",\n");
        sb.append("  \"triggerReason\": \"").append(inc.primaryTrigger.name()).append("\",\n");
        sb.append("  \"coalescedTriggers\": [");
        for (int i = 0; i < inc.coalescedTriggers.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append('"').append(inc.coalescedTriggers.get(i).name()).append('"');
        }
        sb.append("],\n");
        sb.append("  \"taskId\": \"").append(escapeJson(inc.taskId)).append("\",\n");
        sb.append("  \"controlEpoch\": ").append(inc.controlEpoch).append(",\n");
        sb.append("  \"purpose\": \"").append(escapeJson(inc.purpose)).append("\",\n");
        sb.append("  \"captureStartRouteTick\": ").append(startTick).append(",\n");
        sb.append("  \"triggerRouteTick\": ").append(inc.triggerRouteTick).append(",\n");
        sb.append("  \"captureEndRouteTick\": ").append(endTick).append(",\n");
        sb.append("  \"preTriggerCount\": ").append(inc.preTriggerCount).append(",\n");
        sb.append("  \"postTriggerCount\": ").append(inc.postTriggerCount).append(",\n");
        sb.append("  \"frameCount\": ").append(inc.frameCount).append(",\n");
        sb.append("  \"truncated\": ").append(inc.truncated).append(",\n");
        sb.append("  \"sealedEarly\": ").append(inc.sealedEarly).append(",\n");
        sb.append("  \"sealReason\": \"").append(escapeJson(inc.sealReason)).append("\",\n");
        sb.append("  \"droppedIncidents\": {\n");
        sb.append("    \"sessionCap\": ").append(droppedSessionCap.get()).append(",\n");
        sb.append("    \"byteCap\": ").append(droppedByteCap.get()).append(",\n");
        sb.append("    \"writerSaturated\": ").append(droppedWriterSaturated.get()).append(",\n");
        sb.append("    \"ioError\": ").append(droppedIoError.get()).append("\n");
        sb.append("  },\n");
        sb.append("  \"frames\": [\n");
        for (int i = 0; i < inc.frameCount; i++) {
            if (i > 0) sb.append(",\n");
            appendSnapshotJson(sb, inc.frames[i]);
        }
        sb.append("\n  ]\n");
        sb.append("}\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void appendSnapshotJson(StringBuilder sb, Snapshot s) {
        sb.append("    {");
        sb.append("\"routeTickIndex\":").append(s.routeTickIndex);
        sb.append(",\"tickArg\":").append(s.tickArg);
        sb.append(",\"gameTick\":").append(s.gameTick);
        sb.append(",\"taskId\":\"").append(escapeJson(s.taskId)).append('"');
        sb.append(",\"controlEpoch\":").append(s.controlEpoch);
        sb.append(",\"purpose\":\"").append(escapeJson(s.purpose)).append('"');
        sb.append(",\"segmentId\":").append(s.segmentId);
        sb.append(",\"edgeIndex\":").append(s.edgeIndex);
        sb.append(",\"waypointIndex\":").append(s.waypointIndex);
        sb.append(",\"stepCount\":").append(s.stepCount);
        appendWaypoint(sb, "prevWaypoint", s.hasPrevWaypoint, s.prevWaypointX, s.prevWaypointY, s.prevWaypointZ);
        appendWaypoint(sb, "targetWaypoint", s.hasTargetWaypoint, s.targetWaypointX, s.targetWaypointY, s.targetWaypointZ);
        appendWaypoint(sb, "nextWaypoint", s.hasNextWaypoint, s.nextWaypointX, s.nextWaypointY, s.nextWaypointZ);
        sb.append(",\"playerX\":").append(num(s.playerX));
        sb.append(",\"playerY\":").append(num(s.playerY));
        sb.append(",\"playerZ\":").append(num(s.playerZ));
        sb.append(",\"velX\":").append(num(s.velX));
        sb.append(",\"velY\":").append(num(s.velY));
        sb.append(",\"velZ\":").append(num(s.velZ));
        sb.append(",\"onGround\":").append(s.onGround);
        sb.append(",\"horizontalCollision\":").append(s.horizontalCollision);
        sb.append(",\"verticalCollision\":").append(s.verticalCollision);
        sb.append(",\"hasEdgeMetrics\":").append(s.hasEdgeMetrics);
        sb.append(",\"dx\":").append(num(s.dx));
        sb.append(",\"dz\":").append(num(s.dz));
        sb.append(",\"horizontalDist\":").append(num(s.horizontalDist));
        sb.append(",\"dy\":").append(num(s.dy));
        sb.append(",\"signedEdgeProgress\":").append(num(s.signedEdgeProgress));
        sb.append(",\"edgeLength\":").append(num(s.edgeLength));
        sb.append(",\"edgeDy\":").append(s.edgeDy);
        sb.append(",\"yawBefore\":").append(num(s.yawBefore));
        sb.append(",\"desiredYaw\":").append(num(s.desiredYaw));
        sb.append(",\"yawAfter\":").append(num(s.yawAfter));
        sb.append(",\"yawDelta\":").append(num(s.yawDelta));
        sb.append(",\"moveForward\":").append(s.moveForward);
        sb.append(",\"jump\":").append(s.jump);
        sb.append(",\"sprint\":").append(s.sprint);
        sb.append(",\"sneak\":").append(s.sneak);
        sb.append(",\"moveLeft\":").append(s.moveLeft);
        sb.append(",\"moveRight\":").append(s.moveRight);
        sb.append(",\"moveBack\":").append(s.moveBack);
        sb.append(",\"edgeValid\":").append(s.edgeValid);
        sb.append(",\"gateHorizontalOk\":").append(s.gateHorizontalOk);
        sb.append(",\"gateVerticalOk\":").append(s.gateVerticalOk);
        sb.append(",\"gateOnGroundOk\":").append(s.gateOnGroundOk);
        sb.append(",\"waypointAdvanced\":").append(s.waypointAdvanced);
        sb.append(",\"movementReleased\":").append(s.movementReleased);
        sb.append(",\"stallTriggered\":").append(s.stallTriggered);
        sb.append(",\"recoveryReason\":\"").append(s.recoveryReason.name()).append('"');
        sb.append(",\"decision\":\"").append(s.decision.name()).append('"');
        sb.append(",\"routeResult\":\"").append(escapeJson(s.routeResult)).append('"');
        sb.append(",\"failureReason\":\"").append(escapeJson(s.failureReason)).append('"');
        sb.append('}');
    }

    private static void appendWaypoint(StringBuilder sb, String name, boolean present, int x, int y, int z) {
        sb.append(",\"").append(name).append("\":");
        if (!present) {
            sb.append("null");
        } else {
            sb.append('[').append(x).append(',').append(y).append(',').append(z).append(']');
        }
    }

    private static String num(double v) {
        return Double.isFinite(v) ? Double.toString(v) : "null";
    }

    private static String escapeJson(String s) {
        if (s == null) return "null";
        StringBuilder out = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\' || c < 0x20) {
                if (out == null) {
                    out = new StringBuilder(s.length() + 8);
                    out.append(s, 0, i);
                }
                if (c == '"') out.append("\\\"");
                else if (c == '\\') out.append("\\\\");
                else out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            } else if (out != null) {
                out.append(c);
            }
        }
        return out == null ? s : out.toString();
    }
}
