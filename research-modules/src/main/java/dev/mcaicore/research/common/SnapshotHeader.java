package dev.mcaicore.research.common;

import java.util.Objects;

/**
 * Immutable fencing metadata copied from an authoritative client snapshot.
 * Research modules are strictly read-only and never bypass HUMAN/F8 or ControlManager authority.
 */
public record SnapshotHeader(
        String sessionId,
        long controlEpoch,
        long snapshotRevision,
        long worldTick,
        int snapshotAgeTicks) {

    public SnapshotHeader {
        sessionId = Objects.requireNonNull(sessionId, "sessionId");
        if (controlEpoch < 0) throw new IllegalArgumentException("controlEpoch < 0");
        if (snapshotAgeTicks < 0) throw new IllegalArgumentException("snapshotAgeTicks < 0");
    }

    public boolean isStale(int maxAllowedAgeTicks) {
        return snapshotAgeTicks > maxAllowedAgeTicks;
    }
}
