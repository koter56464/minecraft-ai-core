package dev.mcaicore;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Accounts for verified oak logs once per world session, independently of other resource goals. */
public final class C4SessionCredit {
    private static final int MAX_RECEIPTS = 65_536;

    /**
     * One entity can be picked up in portions. The frozen receipt has no event ID,
     * so indistinguishable inventory transitions are ambiguous even across tokens.
     */
    public record Receipt(UUID entity, String item, int before, int after) { }

    private final Set<Receipt> seen = new HashSet<>();
    private String session;
    private long total;
    private boolean available = true;

    void observeSession(String session) {
        if (session == null || session.equals(this.session)) return;
        this.session = session;
        seen.clear();
        total = 0;
        available = true;
    }

    public void record(String session, InventoryProvenanceGate.Attribution attribution,
                       List<Receipt> batch, int quantity) {
        if (attribution != InventoryProvenanceGate.Attribution.CREDITED) return;
        observeSession(session);
        if (session == null || !available) return;
        // Batches are homogeneous by item. A coal or cobblestone pickup cannot fund C4.
        if (batch.stream().anyMatch(r -> !C4OakMission.OAK.equals(r.item()))) return;
        Set<Receipt> distinct = new HashSet<>(batch);
        long units = 0;
        for (var receipt : batch) {
            if (receipt.entity() == null || receipt.item() == null || receipt.before() < 0
                    || receipt.after() <= receipt.before()) {
                available = false;
                return;
            }
            units += (long) receipt.after() - receipt.before();
        }
        if (units != quantity || quantity <= 0 || seen.size() + distinct.size() > MAX_RECEIPTS
                || distinct.size() != batch.size() || distinct.stream().anyMatch(seen::contains)) {
            available = false;
            return;
        }
        seen.addAll(distinct);
        total += quantity;
    }

    long total() { return total; }

    boolean available() { return available; }
}
