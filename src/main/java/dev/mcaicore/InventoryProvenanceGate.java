package dev.mcaicore;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Fail-closed inventory-event gate for the trusted Fabric adapter. This is NOT an
 * event source: an unverified pickup is never passed off as mined. Requires a
 * reliable BEFORE-pickup count and independently verified provenance.
 */
public final class InventoryProvenanceGate {
    public enum Attribution { CREDITED, NON_MINING, ATTRIBUTED_CONSUMPTION, UNTRUSTED_DELTA, NO_ACTIVE_TASK }
    private final CoreEngine engine;
    private final WorldPort port;
    private final Map<String, Integer> baseline = new HashMap<>();
    private final Set<String> consumedProofIds = new HashSet<>();

    public InventoryProvenanceGate(CoreEngine engine, WorldPort port) {
        this.engine = Objects.requireNonNull(engine);
        this.port = Objects.requireNonNull(port);
    }

    /** Must run immediately after a task has been accepted, before any pickup. */
    public void onTaskAccepted() {
        baseline.clear();
        consumedProofIds.clear();
        baseline.putAll(port.inventorySnapshot());
    }

    public Attribution onNonMiningChange(String itemId) {
        Objects.requireNonNull(itemId);
        int now = port.inventoryCount(itemId);
        engine.onVerifiedNonMiningInventoryChange(itemId);
        baseline.put(itemId, now);
        return Attribution.NON_MINING;
    }

    /**
     * Server-verified item consumption (finish-using-item + exact -1 delta).
     * Fail-closed & atomic: on ANY validation failure, does NOT update baseline
     * and does NOT call engine.onVerifiedNonMiningInventoryChange().
     */
    public Attribution onVerifiedConsumption(String proofId, String itemId,
                                             int expectedSlot, int actualSlot,
                                             long expectedGeneration, long actualGeneration,
                                             long ageTicks,
                                             int slotBefore, int slotAfter,
                                             int countBefore, int countAfter,
                                             String returnItemId, int returnDelta) {
        if (proofId == null || proofId.isBlank() || consumedProofIds.contains(proofId)) {
            return Attribution.UNTRUSTED_DELTA;
        }
        if (itemId == null || itemId.isBlank()) return Attribution.UNTRUSTED_DELTA;
        if (expectedSlot < 0 || actualSlot != expectedSlot) return Attribution.UNTRUSTED_DELTA;
        if (expectedGeneration <= 0 || actualGeneration != expectedGeneration) return Attribution.UNTRUSTED_DELTA;
        if (ageTicks < 0 || ageTicks > 40) return Attribution.UNTRUSTED_DELTA;
        if (slotBefore < 1 || slotAfter != slotBefore - 1) return Attribution.UNTRUSTED_DELTA;

        int now = port.inventoryCount(itemId);
        int expected = baseline.getOrDefault(itemId, 0);
        if (countBefore < 1 || countAfter != countBefore - 1
                || expected != countBefore || now != countAfter) {
            return Attribution.UNTRUSTED_DELTA;
        }

        boolean hasReturn = (returnItemId != null && !returnItemId.isBlank()) || returnDelta != 0;
        int nowRet = 0;
        if (hasReturn) {
            if (returnItemId == null || returnItemId.isBlank() || returnDelta <= 0) {
                return Attribution.UNTRUSTED_DELTA;
            }
            nowRet = port.inventoryCount(returnItemId);
            int expRet = baseline.getOrDefault(returnItemId, 0);
            if ((long) nowRet - expRet != returnDelta) {
                return Attribution.UNTRUSTED_DELTA;
            }
        }

        // All checks passed: atomic commit.
        consumedProofIds.add(proofId);
        engine.onVerifiedNonMiningInventoryChange(itemId);
        baseline.put(itemId, now);
        if (hasReturn) {
            engine.onVerifiedNonMiningInventoryChange(returnItemId);
            baseline.put(returnItemId, nowRet);
        }
        return Attribution.ATTRIBUTED_CONSUMPTION;
    }

    /**
     * This call is reserved for a locally verified mined pickup (never bridge data).
     * A mismatch caused by an unreported chest/craft/drop is quarantined in full.
     * Deliberately favors undercounting over false completion.
     */
    public Attribution onVerifiedMiningPickup(String itemId, int countBefore, int verifiedQuantity) {
        Objects.requireNonNull(itemId);
        if (engine.status() != CoreEngine.Status.RUNNING || engine.guardMode() != CoreEngine.GuardMode.NONE) {
            return Attribution.NO_ACTIVE_TASK;
        }
        int now = port.inventoryCount(itemId);
        int expected = baseline.getOrDefault(itemId, 0);
        if (countBefore < 0 || verifiedQuantity <= 0 || expected != countBefore
                || (long) now - countBefore != verifiedQuantity) {
            engine.onVerifiedNonMiningInventoryChange(itemId);
            baseline.put(itemId, now);
            return Attribution.UNTRUSTED_DELTA;
        }
        engine.onVerifiedMiningPickup(itemId);
        baseline.put(itemId, now);
        return Attribution.CREDITED;
    }

    /**
     * Classifies an exact, locally observed menu movement as non-mining. This performs the
     * same baseline reset as ordinary drift detection and never grants any pickup credit.
     * Pending server receipts must be reconciled first by the adapter.
     */
    public boolean observeContainerChange(String item, int before, int after) {
        if (!engine.isActiveGoal() || item == null || item.isBlank() || before == after || after < 0
                || baseline.getOrDefault(item, 0) != before || port.inventoryCount(item) != after) return false;
        onNonMiningChange(item);
        return true;
    }

    /** Polling mismatch detection: unknown changes can ONLY reset baseline, never count as mining. */
    public int reconcileUnattributedChanges() { return reconcileUnattributedChanges(java.util.Set.of()); }

    /**
     * A trusted server pickup can precede the matching client inventory packet.
     * Defer ONLY explicitly pending item types, never count them optimistically.
     * Call the unfiltered overload when pending proof expires, to quarantine drift.
     */
    public int reconcileUnattributedChanges(java.util.Set<String> pendingServerProofItems) {
        Objects.requireNonNull(pendingServerProofItems);
        int quarantinedItems = 0;
        Map<String, Integer> inventory = port.inventorySnapshot();
        for (String item : inventory.keySet()) {
            if (pendingServerProofItems.contains(item)) continue;
            int current = inventory.get(item);
            if (current != baseline.getOrDefault(item, 0)) {
                engine.onVerifiedNonMiningInventoryChange(item);
                baseline.put(item, current);
                quarantinedItems++;
            }
        }
        for (String item : Map.copyOf(baseline).keySet()) {
            if (pendingServerProofItems.contains(item)) continue;
            if (!inventory.containsKey(item) && baseline.get(item) != 0) {
                engine.onVerifiedNonMiningInventoryChange(item);
                baseline.put(item, 0);
                quarantinedItems++;
            }
        }
        return quarantinedItems;
    }
}
