package dev.mcaicore.autonomy;

import dev.mcaicore.Flight;
import java.util.List;
import java.util.Locale;

/**
 * Low-overhead structured decision, span, and RLE idle diagnostics built directly
 * on top of {@link Flight} / {@code FlightJournal} v2.
 *
 * <p>Zero allocations when {@link Flight#enabled()} is {@code false}. All field
 * strings are strictly bounded to {@code <= 128} characters to obey the
 * {@code BehaviorFlight} contract.
 */
public final class DecisionDiagnostics {
    private DecisionDiagnostics() {}

    /** Contiguous idle-reason taxonomy for run-length encoded idle tracking. */
    public enum IdleReason {
        NONE,
        CHUNK_SCAN_SLICE,
        PICKUP_VANILLA_DELAY,
        PICKUP_SPAWN_GRACE,
        DROP_FALLING,
        ARRIVAL_SETTLE,
        HANDOFF_YIELD,
        PREEMPT_SETTLE,
        BARITONE_CALC,
        WEAPON_RECHARGE,
        AIM_HITRESULT_GATE,
        FOLLOW_RESTART_COOLDOWN,
        PATH_STALL,
        GUARD_RECOVERY,
        UNKNOWN
    }

    /** Action lifecycle phase for {@code ActionSpan} timing. */
    public enum SpanPhase {
        SCAN, PLAN, MOVE, SETTLE, EXECUTE, CONFIRM, PICKUP, CLIMB_BACK
    }

    /** Compact cost breakdown in equivalent client ticks. */
    public record CostBreakdown(
            double travel,
            double interact,
            double loot,
            double returnCost,
            double risk,
            double pSuccess,
            double clusterBonus,
            double total) {
        public String compact() {
            return String.format(Locale.ROOT,
                    "tot=%.1f(tr=%.1f,in=%.1f,lt=%.1f,rt=%.1f,rk=%.1f,p=%.2f,cl=%.1f)",
                    total, travel, interact, loot, returnCost, risk, pSuccess, clusterBonus);
        }
    }

    /** Evaluated candidate alternative with its cost breakdown and optional rejection reason. */
    public record CandidateEval(String target, CostBreakdown cost, String rejectReason) {
        public String compact() {
            String base = target + ":" + (cost != null ? String.format(Locale.ROOT, "%.1f", cost.total()) : "NA")
                    + (rejectReason != null ? "(" + rejectReason + ")" : "(OK)");
            return clamp(base);
        }
    }

    /**
     * Records a target/action selection decision together with up to 5 top alternatives
     * and a compact world-context digest. No-op if {@link Flight#enabled()} is false.
     */
    public static long recordDecision(String domain, String chosenTarget, CostBreakdown chosenCost,
                                      String rationale, String worldDigest,
                                      List<CandidateEval> alternatives) {
        if (!Flight.enabled()) return 0L;
        long id = Flight.event("DecisionTrace", clamp(domain),
                "chosen", clamp(chosenTarget),
                "cost", chosenCost != null ? clamp(chosenCost.compact()) : "NA",
                "rationale", clamp(rationale),
                "world", clamp(worldDigest),
                "considered", alternatives == null ? 0 : alternatives.size());
        if (alternatives != null) {
            int limit = Math.min(alternatives.size(), 5);
            for (int i = 0; i < limit; i++) {
                CandidateEval alt = alternatives.get(i);
                Flight.linked("DecisionAlternative", clamp(domain), id,
                        "rank", i,
                        "target", clamp(alt.target()),
                        "cost", alt.cost() != null ? clamp(alt.cost().compact()) : "NA",
                        "reject", alt.rejectReason() == null ? "NONE" : clamp(alt.rejectReason()));
            }
        }
        return id;
    }

    /** Records an explicit target switch with hysteresis cost comparison. */
    public static void recordTargetSwitch(String domain, String fromTarget, String toTarget,
                                          double oldCost, double newCost, String reason) {
        if (!Flight.enabled()) return;
        Flight.event("TargetSwitch", clamp(domain),
                "from", clamp(fromTarget),
                "to", clamp(toTarget),
                "oldCost", Math.round(oldCost * 10.0) / 10.0,
                "newCost", Math.round(newCost * 10.0) / 10.0,
                "reason", clamp(reason));
    }

    /** Records a completed action phase span with expected vs actual outcome. */
    public static void recordActionSpan(String domain, SpanPhase phase, long startTick, long endTick,
                                        String expected, String actual, String outcome) {
        if (!Flight.enabled()) return;
        long duration = Math.max(0L, endTick - startTick);
        Flight.event("ActionSpan", clamp(domain),
                "phase", phase,
                "startTick", startTick,
                "endTick", endTick,
                "ticks", duration,
                "expected", clamp(expected),
                "actual", clamp(actual),
                "outcome", clamp(outcome));
    }

    /**
     * Client-thread run-length encoded idle tracker.
     * Emits zero events while working or inside an ongoing idle streak; flushes
     * exactly one {@code IdleTickSummary} event when an idle streak ends.
     */
    public static final class IdleTracker {
        private final String domain;
        private IdleReason currentReason = IdleReason.NONE;
        private String currentDetail = "";
        private long streakStartTick = -1L;
        private long streakTicks = 0L;

        public IdleTracker(String domain) {
            this.domain = clamp(domain);
        }

        public void active(long tick) {
            if (currentReason != IdleReason.NONE) {
                flush(tick);
            }
        }

        public void idle(long tick, IdleReason reason, String detail) {
            if (reason == null || reason == IdleReason.NONE) {
                active(tick);
                return;
            }
            String normDetail = detail == null ? "" : detail;
            if (currentReason == reason && currentDetail.equals(normDetail) && streakStartTick >= 0) {
                streakTicks++;
                return;
            }
            if (currentReason != IdleReason.NONE) {
                flush(tick);
            }
            currentReason = reason;
            currentDetail = normDetail;
            streakStartTick = tick;
            streakTicks = 1L;
        }

        public void flush(long endTick) {
            if (currentReason != IdleReason.NONE && streakTicks > 0 && Flight.enabled()) {
                Flight.event("IdleTickSummary", domain,
                        "reason", currentReason,
                        "startTick", streakStartTick,
                        "endTick", endTick,
                        "ticks", streakTicks,
                        "detail", clamp(currentDetail));
            }
            currentReason = IdleReason.NONE;
            currentDetail = "";
            streakStartTick = -1L;
            streakTicks = 0L;
        }

        public IdleReason currentReason() {
            return currentReason;
        }

        public long currentStreakTicks() {
            return streakTicks;
        }
    }

    static String clamp(String value) {
        if (value == null || value.isEmpty()) return "NONE";
        return value.length() <= 120 ? value : value.substring(0, 120);
    }
}
