package dev.mcaicore.research.common;

/**
 * Hard computational resource limits enforced by every research analyzer.
 */
public record ComputeBudget(long maxTimeNanos, int maxOps, int maxNodes) {
    public ComputeBudget {
        if (maxTimeNanos <= 0 || maxOps <= 0 || maxNodes <= 0) {
            throw new IllegalArgumentException("All compute budget limits must be positive");
        }
    }

    public static final ComputeBudget DEFAULT_BLAST = new ComputeBudget(1_500_000L, 60_000, 512);
    public static final ComputeBudget DEFAULT_REACHABILITY = new ComputeBudget(1_500_000L, 40_000, 512);

    /** Single-call mutable tracker kept strictly local to one invocation. */
    public static final class Tracker {
        private final long deadlineNanos;
        private final int maxOps;
        private final int maxNodes;
        private final long startNanos;
        private int ops;
        private int nodes;
        private boolean exhausted;
        private String exhaustionReason = "NONE";

        public Tracker(ComputeBudget budget) {
            this.startNanos = System.nanoTime();
            this.deadlineNanos = this.startNanos + budget.maxTimeNanos();
            this.maxOps = budget.maxOps();
            this.maxNodes = budget.maxNodes();
        }

        public boolean consumeOp() {
            ops++;
            if (ops >= maxOps) {
                exhausted = true;
                exhaustionReason = "MAX_OPS";
                return false;
            }
            if ((ops & 15) == 0 && System.nanoTime() >= deadlineNanos) {
                exhausted = true;
                exhaustionReason = "MAX_TIME";
                return false;
            }
            return true;
        }

        public boolean consumeOps(int count) {
            ops += count;
            if (ops >= maxOps) {
                exhausted = true;
                exhaustionReason = "MAX_OPS";
                return false;
            }
            if (System.nanoTime() >= deadlineNanos) {
                exhausted = true;
                exhaustionReason = "MAX_TIME";
                return false;
            }
            return true;
        }

        public boolean consumeNode() {
            nodes++;
            if (nodes >= maxNodes) {
                exhausted = true;
                exhaustionReason = "MAX_NODES";
                return false;
            }
            if (System.nanoTime() >= deadlineNanos) {
                exhausted = true;
                exhaustionReason = "MAX_TIME";
                return false;
            }
            return consumeOp();
        }

        public long remainingNanos() {
            return Math.max(0L, deadlineNanos - System.nanoTime());
        }

        public boolean isExhausted() { return exhausted; }
        public int ops() { return ops; }
        public int nodes() { return nodes; }
        public String exhaustionReason() { return exhaustionReason; }
        public long elapsedNanos() { return System.nanoTime() - startNanos; }
    }
}
