package dev.mcaicore.autonomy;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Formal execution contracts for composable autonomous skills:
 * <ul>
 *   <li>{@link FailureCausalChain}: preserves primary vs secondary/terminal failure causality
 *       across multi-stage fallbacks (e.g., drop fall loss followed by frontier exhaustion).</li>
 *   <li>{@link LyapunovProgressMonitor}: potential-function progress observer replacing arbitrary
 *       step caps and blind timers with observable progress guarantees and resource-floor bounds.</li>
 *   <li>{@link SuspensionRecoveryClock}: hierarchical preemption clock distinguishing active,
 *       progressing survival recovery (retreat movement, eating/regeneration, food foraging)
 *       from unproductive stalled suspension.</li>
 * </ul>
 */
public final class ExecutionContract {
    private ExecutionContract() {}

    public enum FailureSeverity {
        ADVISORY_LOCAL,
        RECOVERABLE_STEP,
        PRIMARY_STEP_BLOCKER,
        TERMINAL_EXHAUSTION,
        INVARIANT_ABORT
    }

    public record FailureEvent(
            String code,
            String subsystem,
            String detail,
            FailureSeverity severity,
            long tick) {
        public FailureEvent {
            Objects.requireNonNull(code, "code");
            subsystem = subsystem == null ? "core" : subsystem;
            detail = detail == null ? "" : detail;
            severity = severity == null ? FailureSeverity.PRIMARY_STEP_BLOCKER : severity;
        }
    }

    /**
     * Preserves primary failure cause separately from secondary fallback exhaustion causes.
     */
    public static final class FailureCausalChain {
        private FailureEvent first;
        private FailureEvent lastBlocker;
        private FailureEvent terminal;
        private final List<FailureEvent> history = new ArrayList<>(8);

        public void clear() {
            first = null;
            lastBlocker = null;
            terminal = null;
            history.clear();
        }

        /** Marks a step as cleanly completed so an earlier recovered step blocker cannot pollute later steps. */
        public void clearStepBlocker() {
            lastBlocker = null;
        }

        public void record(String code, String subsystem, String detail, FailureSeverity severity, long tick) {
            if (code == null || code.isBlank()) return;
            FailureEvent ev = new FailureEvent(code, subsystem, detail, severity, tick);
            if (history.size() < 16) {
                history.add(ev);
            }
            if (first == null && severity.ordinal() >= FailureSeverity.RECOVERABLE_STEP.ordinal()) {
                first = ev;
            }
            if (severity.ordinal() >= FailureSeverity.RECOVERABLE_STEP.ordinal()
                    && severity != FailureSeverity.TERMINAL_EXHAUSTION) {
                if (lastBlocker == null
                        || severity.ordinal() >= lastBlocker.severity().ordinal()) {
                    lastBlocker = ev;
                }
            }
            terminal = ev;
        }

        public void recordPrimaryBlocker(String code, String subsystem, String detail, long tick) {
            record(code, subsystem, detail, FailureSeverity.PRIMARY_STEP_BLOCKER, tick);
        }

        public void recordTerminal(String code, String subsystem, String detail, long tick) {
            record(code, subsystem, detail, FailureSeverity.TERMINAL_EXHAUSTION, tick);
        }

        public boolean hasPrimary() {
            return lastBlocker != null || first != null;
        }

        public FailureEvent primary() {
            return lastBlocker != null ? lastBlocker : first;
        }

        public FailureEvent first() {
            return first;
        }

        public FailureEvent lastBlocker() {
            return lastBlocker;
        }

        public FailureEvent terminal() {
            return terminal;
        }

        public String firstCode() {
            return first != null ? first.code() : terminalCode();
        }

        public String lastBlockerCode() {
            return lastBlocker != null ? lastBlocker.code() : null;
        }

        public String primaryCode() {
            if (lastBlocker != null) return lastBlocker.code();
            if (terminal != null) return terminal.code();
            return first != null ? first.code() : null;
        }

        public String terminalCode() {
            return terminal != null ? terminal.code() : (lastBlocker != null ? lastBlocker.code() : null);
        }

        public List<FailureEvent> events() {
            return List.copyOf(history);
        }

        /**
         * Formats diagnostic string preserving terminal code prefix for existing callers
         * while explicitly attaching {@code [PRIMARY=<code...>]} whenever primary != terminal.
         */
        public String formatDiagnostic(String fallbackTerminalCode) {
            String term = fallbackTerminalCode != null ? fallbackTerminalCode : terminalCode();
            if (term == null) return primaryCode();
            FailureEvent p = primary();
            if (p == null || p.code().equals(term)) {
                return term;
            }
            return term + " [PRIMARY=" + p.code()
                    + (p.detail().isEmpty() ? "" : "(" + p.detail() + ")") + "]";
        }
    }

    /**
     * Discrete-event Lyapunov potential monitor for multi-step physical operations
     * (such as staircase excavation or multi-segment return).
     *
     * <p>Operation continues while potential {@code V} decreases by at least {@code minDelta}
     * within {@code maxNonImprovingSteps} steps, subject to a hard resource budget floor
     * and an absolute safety ceiling {@code hardMaxSteps} preventing infinite descending tunnels.
     */
    public static final class LyapunovProgressMonitor {
        public enum Verdict {
            PROGRESSING,
            BOUNDED_DETOUR,
            STALLED_NO_PROGRESS,
            RESOURCE_FLOOR_REACHED,
            HARD_SAFETY_CEILING
        }

        private final double minImprovement;
        private final int maxNonImprovingSteps;
        private final int hardSafetyCeiling;

        private Object currentTarget;
        private double bestPotential = Double.POSITIVE_INFINITY;
        private int nonImprovingSteps;
        private int totalSteps;

        public LyapunovProgressMonitor(double minImprovement, int maxNonImprovingSteps, int hardSafetyCeiling) {
            if (minImprovement <= 0.0 || !Double.isFinite(minImprovement)) {
                throw new IllegalArgumentException("minImprovement must be positive");
            }
            if (maxNonImprovingSteps < 1 || hardSafetyCeiling < maxNonImprovingSteps) {
                throw new IllegalArgumentException("Invalid step bounds");
            }
            this.minImprovement = minImprovement;
            this.maxNonImprovingSteps = maxNonImprovingSteps;
            this.hardSafetyCeiling = hardSafetyCeiling;
        }

        public void reset() {
            currentTarget = null;
            bestPotential = Double.POSITIVE_INFINITY;
            nonImprovingSteps = 0;
            totalSteps = 0;
        }

        public Verdict observeStep(Object targetIdentity, double potential, int remainingResourceBudget, int minRequiredReserve) {
            if (remainingResourceBudget < minRequiredReserve) {
                return Verdict.RESOURCE_FLOOR_REACHED;
            }
            if (totalSteps >= hardSafetyCeiling) {
                return Verdict.HARD_SAFETY_CEILING;
            }
            totalSteps++;
            if (!Objects.equals(currentTarget, targetIdentity)) {
                currentTarget = targetIdentity;
                bestPotential = potential;
                nonImprovingSteps = 0;
                return Verdict.PROGRESSING;
            }
            if (potential + minImprovement <= bestPotential) {
                bestPotential = potential;
                nonImprovingSteps = 0;
                return Verdict.PROGRESSING;
            }
            nonImprovingSteps++;
            if (nonImprovingSteps >= maxNonImprovingSteps) {
                return Verdict.STALLED_NO_PROGRESS;
            }
            return Verdict.BOUNDED_DETOUR;
        }

        public int totalSteps() {
            return totalSteps;
        }

        public int nonImprovingSteps() {
            return nonImprovingSteps;
        }

        public double bestPotential() {
            return bestPotential;
        }
    }

    /**
     * Hierarchical preemption clock for suspended missions.
     *
     * <p>Separates unproductive idle/stuck suspension from active survival work
     * (e.g. active food foraging or active health regeneration after reaching anchor),
     * while enforcing both an unproductive timeout and an absolute episode ceiling.
     */
    public static final class SuspensionRecoveryClock {
        private final long maxUnproductiveTicks;
        private final long maxTotalEpisodeTicks;

        private long episodeStartTick = -1;
        private long lastTick = -1;
        private long unproductiveTicks;

        public SuspensionRecoveryClock(long maxUnproductiveTicks, long maxTotalEpisodeTicks) {
            if (maxUnproductiveTicks <= 0 || maxTotalEpisodeTicks < maxUnproductiveTicks) {
                throw new IllegalArgumentException("Invalid recovery timeout bounds");
            }
            this.maxUnproductiveTicks = maxUnproductiveTicks;
            this.maxTotalEpisodeTicks = maxTotalEpisodeTicks;
        }

        public void begin(long tick) {
            episodeStartTick = tick;
            lastTick = tick;
            unproductiveTicks = 0;
        }

        public void clear() {
            episodeStartTick = -1;
            lastTick = -1;
            unproductiveTicks = 0;
        }

        public boolean isActive() {
            return episodeStartTick >= 0;
        }

        /**
         * Advances the suspension clock and returns true iff the recovery episode has timed out.
         *
         * @param tick current active world tick
         * @param activeSubtaskProgressing true when an authorized preemption sub-task (e.g., active
         *                                 food acquisition or active post-eat health regeneration)
         *                                 is legitimately executing
         */
        public boolean checkTimedOut(long tick, boolean activeSubtaskProgressing) {
            if (episodeStartTick < 0) {
                begin(tick);
                return false;
            }
            long dt = Math.max(0L, tick - lastTick);
            lastTick = tick;
            if (!activeSubtaskProgressing) {
                unproductiveTicks += dt;
            }
            long totalElapsed = Math.max(0L, tick - episodeStartTick);
            return unproductiveTicks > maxUnproductiveTicks || totalElapsed > maxTotalEpisodeTicks;
        }

        public long unproductiveTicks() {
            return unproductiveTicks;
        }

        public long totalElapsed(long tick) {
            return episodeStartTick < 0 ? 0L : Math.max(0L, tick - episodeStartTick);
        }
    }
}
