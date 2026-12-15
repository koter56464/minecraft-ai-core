package dev.mcaicore.fabric;

import dev.mcaicore.StatusSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.player.LocalPlayer;

/** Measurements belong to one attempt. A route result and a tactical result are different facts. */
final class ManualTestMetrics {
    record Mark(long tick, String action, Long ticksSinceStopPacket, Long ticksSinceConfirmedPickup) {}
    record Jump(long tick, List<Double> runUpSpeeds, double takeoffSpeed) {}
    record Summary(String automaticGoalResult, String coreTaskOutcome, String coreTaskReason, int samples, int sprintTicks, double distanceBlocks,
                   List<Jump> jumps, List<Mark> transitions, boolean truncated,
                   String tacticalActions, Map<String, String> modules) {}

    private static final int LIMIT = 256;
    private final List<Jump> jumps = new ArrayList<>();
    private final List<Mark> marks = new ArrayList<>();
    private net.minecraft.world.phys.Vec3 previous;
    private long lastTick = -1, stop = -1, pickup = -1;
    private boolean wasGround, truncated;
    private final java.util.ArrayDeque<Double> runUp = new java.util.ArrayDeque<>();
    private int samples, sprintTicks;
    private double distance;

    void sample(long tick, LocalPlayer player, StatusSnapshot status) {
        if (tick == lastTick || status.manualMovementActive() || status.hold() != dev.mcaicore.ControlManager.HumanHold.NONE) return;
        var pos = player.position();
        double speed = player.getDeltaMovement().horizontalDistance();
        if (previous != null && tick == lastTick + 1) {
            double step = pos.subtract(previous).horizontalDistance();
            if (step < 2) distance += step;
            if (wasGround && !player.onGround() && pos.y - previous.y > 0.1) {
                if (jumps.size() < LIMIT) jumps.add(new Jump(tick, List.copyOf(runUp), speed));
                else truncated = true;
            }
        }
        if (tick != lastTick + 1 || !player.onGround()) runUp.clear();
        if (player.onGround()) {
            if (runUp.size() == 8) runUp.removeFirst();
            runUp.addLast(speed);
        }
        wasGround = player.onGround();
        previous = pos;
        lastTick = tick;
        samples++;
        if (player.isSprinting()) sprintTicks++;
    }

    void observe(FlightJournal.Event event) {
        var scope = event.scope();
        String kind = event.kind();
        String source = event.source();
        long tick = event.worldTick();
        if (tick < 0 || scope == null || scope.taskId() == 0) return;
        if ("Prediction".equals(kind) && "outgoing".equals(source)
                && "STOP_DESTROY_BLOCK".equals(String.valueOf(field(event, "packet")))) {
            stop = tick;
            mark(tick, "STOP_DESTROY_BLOCK_PACKET");
        } else if ("Receipt".equals(kind) && "integrated".equals(source)
                && "CONFIRMED".equals(String.valueOf(field(event, "attribution")))
                && "CREDITED".equals(String.valueOf(field(event, "executor")))) {
            pickup = tick;
            mark(tick, "SERVER_CONFIRMED_PICKUP");
        } else if ("RouteRequested".equals(kind)) {
            Object purpose = field(event, "purpose");
            if (purpose != null) mark(tick, "ROUTE_" + purpose);
        } else if ("ActionSpan".equals(kind) && "mining".equals(source) && field(event, "clickTick") != null) {
            mark(tick, "NEXT_MINING_CLICK");
        } else if ("DecisionTrace".equals(kind) && "goal.mine".equals(source) && "MINE".equals(field(event, "action"))) {
            mark(tick, "MINE_TARGET");
        }
    }

    private static Object field(FlightJournal.Event event, String key) {
        var fields = event.fields();
        for (int i = 0; i + 1 < fields.length; i += 2) {
            if (key.equals(fields[i])) return fields[i + 1];
        }
        return null;
    }

    private void mark(long tick, String action) {
        if (marks.size() == LIMIT) { truncated = true; return; }
        marks.add(new Mark(tick, action, since(stop, tick), since(pickup, tick)));
    }

    private static Long since(long from, long tick) { return from < 0 || from > tick ? null : tick - from; }

    Summary finish(ManualTestEvidence.Attempt attempt, StatusSnapshot status, boolean goalSubmitted) {
        boolean hasGoalResult = goalSubmitted && status.lastTaskId() != null
                && !java.util.Objects.equals(attempt.initialState.lastTaskId(), status.lastTaskId());
        return new Summary(attempt.automatic.name(), hasGoalResult ? String.valueOf(status.lastTaskOutcome()) : null,
                hasGoalResult ? status.lastTaskReason() : null, samples, sprintTicks, distance, List.copyOf(jumps), List.copyOf(marks),
                truncated, "NOT_VERIFIED_BY_SURVIVAL", moduleModes());
    }

    static Map<String,String> moduleModes() {
        return Map.of("M2", mode("m2"), "M3", mode("m3"));
    }

    private static String mode(String id) {
        return Boolean.parseBoolean(System.getProperty("mcaicore.shadow." + id, "true")) ? "SHADOW" : "OFF";
    }
}
