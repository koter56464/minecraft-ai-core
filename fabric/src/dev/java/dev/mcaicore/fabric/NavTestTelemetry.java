package dev.mcaicore.fabric;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import net.minecraft.util.Util;

/**
 * Bounded test-scoped telemetry capture for normal and abnormal navigation trials.
 * Reuses {@link NavFlightRecorder.Snapshot} without altering production recorder limits.
 */
final class NavTestTelemetry {
    static final int MAX_TRIAL_FRAMES = 160;
    static final long MAX_TRIAL_BYTES = 128L * 1024L;

    record Summary(
            String scenarioId,
            String trialId,
            String artifactVersion,
            String fixtureId,
            String geometrySha256,
            double initialX, double initialY, double initialZ,
            double initialVelX, double initialVelY, double initialVelZ,
            double entrySpeed,
            double lateralOffset,
            double landingHorizontalDist,
            int groundedRecoveryTicks,
            double maxNormalizedYawJump,
            int yawFlipCount,
            int moveBackTicks,
            boolean effectiveBackwardProgress,
            String terminalResult,
            String failureReason,
            boolean ownershipAcquired,
            long epochBefore,
            long epochAfter,
            boolean inputsClearedOnExit,
            int frameCount
    ) { }

    private final Path outputDir;
    private final Executor ioExecutor;
    private final NavFlightRecorder.Snapshot[] buffer = new NavFlightRecorder.Snapshot[MAX_TRIAL_FRAMES];

    private NavTestFixture.Scenario activeScenario;
    private String trialId;
    private String artifactVersion;
    private long epochBefore;
    private double initX, initY, initZ;
    private double initVx, initVy, initVz;
    private int frameCount;
    private boolean active;

    private boolean entryCaptured;
    private int entryFrameIndex = -1;
    private double entrySpeed = Double.NaN;
    private double lateralOffset = Double.NaN;
    private boolean landingCaptured;
    private double landingHorizontalDist = Double.NaN;
    private int groundedRecoveryTicks = -1;
    private double maxNormalizedYawJump;
    private int yawFlipCount;
    private int moveBackTicks;
    private double prevMoveBackProgress = Double.NaN;
    private boolean effectiveBackwardProgress;

    NavTestTelemetry(Path outputDir) {
        this(outputDir, Util.nonCriticalIoPool());
    }

    NavTestTelemetry(Path outputDir, Executor ioExecutor) {
        this.outputDir = outputDir;
        this.ioExecutor = ioExecutor != null ? ioExecutor : Util.nonCriticalIoPool();
        for (int i = 0; i < MAX_TRIAL_FRAMES; i++) {
            this.buffer[i] = new NavFlightRecorder.Snapshot();
        }
    }

    void beginTrial(NavTestFixture.Scenario scenario, String trialId, String artifactVersion,
                    long epochBefore, double initX, double initY, double initZ,
                    double vx, double vy, double vz) {
        this.activeScenario = scenario;
        this.trialId = sanitizeId(trialId);
        this.artifactVersion = artifactVersion != null ? artifactVersion : "UNKNOWN";
        this.epochBefore = epochBefore;
        this.initX = initX;
        this.initY = initY;
        this.initZ = initZ;
        this.initVx = vx;
        this.initVy = vy;
        this.initVz = vz;
        this.frameCount = 0;
        this.entryCaptured = false;
        this.entryFrameIndex = -1;
        this.entrySpeed = Double.NaN;
        this.lateralOffset = Double.NaN;
        this.landingCaptured = false;
        this.landingHorizontalDist = Double.NaN;
        this.groundedRecoveryTicks = -1;
        this.maxNormalizedYawJump = 0.0;
        this.yawFlipCount = 0;
        this.moveBackTicks = 0;
        this.prevMoveBackProgress = Double.NaN;
        this.effectiveBackwardProgress = false;
        this.active = scenario != null;
    }

    void onSnapshot(NavFlightRecorder.Snapshot snap) {
        if (!active || snap == null) return;
        if (frameCount < MAX_TRIAL_FRAMES) {
            buffer[frameCount].copyFrom(snap);
        }
        int idx = frameCount++;
        boolean onDescent = snap.hasEdgeMetrics && (snap.edgeDy < 0
                || (activeScenario.descentEdgeIndex() >= 0 && snap.edgeIndex == activeScenario.descentEdgeIndex()));

        if (onDescent && !entryCaptured) {
            entryCaptured = true;
            entryFrameIndex = idx;
            entrySpeed = Math.hypot(snap.velX, snap.velZ);
            if (snap.hasPrevWaypoint && snap.hasTargetWaypoint) {
                int edx = snap.targetWaypointX - snap.prevWaypointX;
                int edz = snap.targetWaypointZ - snap.prevWaypointZ;
                if (edx != 0) {
                    lateralOffset = snap.playerZ - (snap.prevWaypointZ + 0.5);
                } else if (edz != 0) {
                    lateralOffset = snap.playerX - (snap.prevWaypointX + 0.5);
                }
            }
        }

        double absYawJump = Math.abs(snap.yawDelta);
        if (absYawJump > maxNormalizedYawJump) maxNormalizedYawJump = absYawJump;
        if (onDescent && absYawJump >= NavFlightRecorder.YAW_JUMP_TRIGGER_DEGREES) {
            yawFlipCount++;
        }

        if (snap.moveBack) {
            moveBackTicks++;
            if (!Double.isNaN(snap.signedEdgeProgress)) {
                if (!Double.isNaN(prevMoveBackProgress) && snap.signedEdgeProgress < prevMoveBackProgress - 1e-4) {
                    effectiveBackwardProgress = true;
                }
                prevMoveBackProgress = snap.signedEdgeProgress;
            }
        }

        if (entryCaptured && !landingCaptured && snap.onGround && snap.hasTargetWaypoint
                && Math.abs(snap.playerY - snap.targetWaypointY) <= 0.18) {
            landingCaptured = true;
            landingHorizontalDist = snap.horizontalDist;
            groundedRecoveryTicks = idx - entryFrameIndex;
        }
    }

    Summary endTrial(String terminalResult, String failureReason, boolean ownershipAcquired,
                     long epochAfter, boolean inputsClearedOnExit) {
        if (!active) return null;
        active = false;
        int captured = Math.min(frameCount, MAX_TRIAL_FRAMES);
        Summary summary = new Summary(
                activeScenario.id().name(),
                trialId,
                artifactVersion,
                NavTestFixture.FIXTURE_ID,
                NavTestFixture.geometrySha256(),
                initX, initY, initZ,
                initVx, initVy, initVz,
                entrySpeed,
                lateralOffset,
                landingHorizontalDist,
                groundedRecoveryTicks,
                maxNormalizedYawJump,
                yawFlipCount,
                moveBackTicks,
                effectiveBackwardProgress,
                terminalResult != null ? terminalResult : "NONE",
                failureReason != null ? failureReason : "NONE",
                ownershipAcquired,
                epochBefore,
                epochAfter,
                inputsClearedOnExit,
                captured
        );
        if (outputDir != null) {
            byte[] payload = serializeJson(summary, captured);
            if (payload.length <= MAX_TRIAL_BYTES) {
                String fileName = trialId + ".json";
                ioExecutor.execute(() -> writeSafe(outputDir.resolve(fileName), payload));
            }
        }
        return summary;
    }

    List<NavFlightRecorder.Snapshot> frames() {
        int n = Math.min(frameCount, MAX_TRIAL_FRAMES);
        List<NavFlightRecorder.Snapshot> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            NavFlightRecorder.Snapshot copy = new NavFlightRecorder.Snapshot();
            copy.copyFrom(buffer[i]);
            out.add(copy);
        }
        return List.copyOf(out);
    }

    private void writeSafe(Path file, byte[] payload) {
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, payload, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException ignored) {
            // Isolate test telemetry I/O errors.
        }
    }

    byte[] serializeJson(Summary s, int captured) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\n");
        sb.append("  \"scenarioId\": \"").append(s.scenarioId()).append("\",\n");
        sb.append("  \"trialId\": \"").append(s.trialId()).append("\",\n");
        sb.append("  \"artifactVersion\": \"").append(escape(s.artifactVersion())).append("\",\n");
        sb.append("  \"fixtureId\": \"").append(s.fixtureId()).append("\",\n");
        sb.append("  \"geometrySha256\": \"").append(s.geometrySha256()).append("\",\n");
        sb.append(String.format(Locale.ROOT, "  \"initialPos\": [%.6f, %.6f, %.6f],\n", s.initialX(), s.initialY(), s.initialZ()));
        sb.append(String.format(Locale.ROOT, "  \"initialVel\": [%.6f, %.6f, %.6f],\n", s.initialVelX(), s.initialVelY(), s.initialVelZ()));
        sb.append("  \"entrySpeed\": ").append(num(s.entrySpeed())).append(",\n");
        sb.append("  \"lateralOffset\": ").append(num(s.lateralOffset())).append(",\n");
        sb.append("  \"landingHorizontalDist\": ").append(num(s.landingHorizontalDist())).append(",\n");
        sb.append("  \"groundedRecoveryTicks\": ").append(s.groundedRecoveryTicks()).append(",\n");
        sb.append("  \"maxNormalizedYawJump\": ").append(num(s.maxNormalizedYawJump())).append(",\n");
        sb.append("  \"yawFlipCount\": ").append(s.yawFlipCount()).append(",\n");
        sb.append("  \"moveBackTicks\": ").append(s.moveBackTicks()).append(",\n");
        sb.append("  \"effectiveBackwardProgress\": ").append(s.effectiveBackwardProgress()).append(",\n");
        sb.append("  \"terminalResult\": \"").append(escape(s.terminalResult())).append("\",\n");
        sb.append("  \"failureReason\": \"").append(escape(s.failureReason())).append("\",\n");
        sb.append("  \"ownershipAcquired\": ").append(s.ownershipAcquired()).append(",\n");
        sb.append("  \"epochBefore\": ").append(s.epochBefore()).append(",\n");
        sb.append("  \"epochAfter\": ").append(s.epochAfter()).append(",\n");
        sb.append("  \"inputsClearedOnExit\": ").append(s.inputsClearedOnExit()).append(",\n");
        sb.append("  \"frameCount\": ").append(captured).append(",\n");
        sb.append("  \"frames\": [\n");
        for (int i = 0; i < captured; i++) {
            NavFlightRecorder.Snapshot f = buffer[i];
            sb.append("    {");
            sb.append("\"t\": ").append(f.routeTickIndex);
            sb.append(", \"edge\": ").append(f.edgeIndex);
            sb.append(", \"wp\": ").append(f.waypointIndex);
            sb.append(String.format(Locale.ROOT, ", \"pos\": [%.5f, %.5f, %.5f]", f.playerX, f.playerY, f.playerZ));
            sb.append(String.format(Locale.ROOT, ", \"vel\": [%.5f, %.5f, %.5f]", f.velX, f.velY, f.velZ));
            sb.append(", \"ground\": ").append(f.onGround);
            sb.append(", \"hCol\": ").append(f.horizontalCollision);
            sb.append(", \"vCol\": ").append(f.verticalCollision);
            sb.append(", \"prog\": ").append(num(f.signedEdgeProgress));
            sb.append(", \"hDist\": ").append(num(f.horizontalDist));
            sb.append(", \"yawB\": ").append(num(f.yawBefore));
            sb.append(", \"yawD\": ").append(num(f.desiredYaw));
            sb.append(", \"yawA\": ").append(num(f.yawAfter));
            sb.append(", \"yawDelta\": ").append(num(f.yawDelta));
            sb.append(", \"fwd\": ").append(f.moveForward);
            sb.append(", \"back\": ").append(f.moveBack);
            sb.append(", \"jmp\": ").append(f.jump);
            sb.append(", \"wpAdv\": ").append(f.waypointAdvanced);
            sb.append(", \"stall\": ").append(f.stallTriggered);
            sb.append(", \"rec\": \"").append(f.recoveryReason.name()).append("\"");
            sb.append(", \"dec\": \"").append(f.decision.name()).append("\"");
            sb.append(", \"res\": \"").append(escape(f.routeResult)).append("\"");
            sb.append("}").append(i + 1 < captured ? "," : "").append("\n");
        }
        sb.append("  ]\n}\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String num(double v) {
        return Double.isFinite(v) ? String.format(Locale.ROOT, "%.6f", v) : "null";
    }

    private static String sanitizeId(String s) {
        if (s == null || s.isBlank()) return "trial";
        return s.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
