package dev.mcaicore;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure adapter-side safety & rescue helpers shared by FabricWorldPort and Java 21 tests.
 * Keeps frozen domain contracts (SafetyReading, GuardV1, GuardRoutePolicy) untouched.
 */
public final class FabricAdapterPolicy {
    public enum SeekAirStep { KEEP_WAITING, ISSUE_OR_RETRY, ALERT_UNRESOLVED }
    public enum ConnectionCapability { INTEGRATED_SERVER, CLIENT_ONLY }
    public enum SeekAirEscalation {
        NONE, VERTICAL_ASCENT, RESCAN_KEEPING_ROUTE, RESCAN_CANCEL_ROUTE,
        KEEP_PROGRESSING_EXHAUSTED, EXHAUSTED
    }
    public static final int MAX_EAT_TICKS = 60;
    public static final int STALLED_FALLING_AIR_TICKS = 20;
    public static final int SEEK_AIR_RESCAN_COOLDOWN_TICKS = 20;

    /** Bounded diagnostic ring buffer for Stage B offline reproduction (never logs unboundedly). */
    public static final class BoundedDiagnosticTrace {
        private final int capacity;
        private final ArrayDeque<String> entries = new ArrayDeque<>();

        public BoundedDiagnosticTrace(int capacity) {
            if (capacity < 1) throw new IllegalArgumentException("capacity");
            this.capacity = capacity;
        }

        public static String format(int rawAir, int mappedAir, float health, int food,
                                    boolean headInWater, GuardPlan plan, long controlEpoch,
                                    String baritoneRouteState) {
            return String.format(java.util.Locale.ROOT,
                    "rawAir=%d mappedAir=%d health=%.1f food=%d headInWater=%s plan=%s:%s:%s controlEpoch=%d baritone=%s",
                    rawAir, mappedAir, health, food, headInWater,
                    plan.mode(), plan.action(), plan.reason(), controlEpoch, baritoneRouteState);
        }

        public void guardEvent(long tick, String event, String detail) {
            record("tick=" + tick + " guard=" + event + " " + detail);
        }

        public void record(String entry) {
            if (entries.size() >= capacity) entries.removeFirst();
            entries.addLast(entry);
        }

        public List<String> recent(int maxCount) {
            List<String> all = new ArrayList<>(entries);
            int from = Math.max(0, all.size() - maxCount);
            return List.copyOf(all.subList(from, all.size()));
        }

        public int size() { return entries.size(); }
    }

    private FabricAdapterPolicy() { }

    public static int sanitizeAir(int rawAir) {
        return Math.max(0, rawAir);
    }

    public static int sanitizeMaxAir(int rawMaxAir) {
        return Math.max(0, rawMaxAir);
    }

    public static int sanitizeFood(int rawFood) {
        return Math.clamp(rawFood, 0, 20);
    }

    /**
     * Traversable cells for air escape: passable feet+head, no lava, and supported
     * either by water (swimming) or by a solid floor below (no mid-air floating).
     */
    public static boolean isTraversableAirEscapeCell(
            boolean chunksLoaded,
            boolean lavaAtFeet,
            boolean lavaAtHead,
            boolean feetCollisionEmpty,
            boolean headCollisionEmpty,
            boolean feetWater,
            boolean floorSolid) {
        return chunksLoaded
                && !lavaAtFeet
                && !lavaAtHead
                && feetCollisionEmpty
                && headCollisionEmpty
                && (feetWater || floorSolid);
    }

    /**
     * Breathable targets for air escape: head must be clear of fluid and solid blocks,
     * feet not in lava, and supported either by water (surface breathing) or solid floor (dry cavity).
     */
    public static boolean isBreathableAirEscapeCell(
            boolean chunksLoaded,
            boolean feetCollisionEmpty,
            boolean headCollisionEmpty,
            boolean feetWater,
            boolean feetLava,
            boolean headFluidEmpty,
            boolean floorSolid) {
        return chunksLoaded
                && feetCollisionEmpty
                && headCollisionEmpty
                && !feetLava
                && headFluidEmpty
                && (feetWater || floorSolid);
    }

    /**
     * Monitors SEEK_AIR Baritone route progress so a stopped/failed GoalBlock
     * does not leave guardRouteIssued stuck true forever.
     */
    public static SeekAirStep seekAirRouteAction(
            boolean routeIssued,
            boolean reachedDestination,
            boolean baritoneActiveOrPathing,
            int attempts,
            int maxAttempts) {
        if (!routeIssued || reachedDestination || !baritoneActiveOrPathing) {
            return attempts >= maxAttempts
                    ? SeekAirStep.ALERT_UNRESOLVED
                    : SeekAirStep.ISSUE_OR_RETRY;
        }
        return SeekAirStep.KEEP_WAITING;
    }

    public static int selectHotbarFoodSlot(boolean[] hotbarEdible) {
        if (hotbarEdible == null) return -1;
        for (int i = 0; i < hotbarEdible.length; i++) {
            if (hotbarEdible[i]) return i;
        }
        return -1;
    }

    public static boolean hasHotbarFood(boolean[] hotbarEdible) {
        return selectHotbarFoodSlot(hotbarEdible) >= 0;
    }

    public static boolean shouldAbortEat(int eatTicks) {
        return eatTicks >= MAX_EAT_TICKS;
    }

    /** Distinguishes normalizable negative air from untrusted/corrupted sensor readings. */
    public static boolean isReliableReading(int rawMaxAir, int rawFood, float health) {
        return rawMaxAir > 0 && rawFood >= 0 && rawFood <= 20 && Float.isFinite(health) && health >= 0.0f;
    }

    /** Physical progress is required; Baritone isPathing=true alone does not reset stall. */
    public static int updateFallingAirStalledTicks(int currentTicks, boolean submerged,
                                                   int air, int prevAir, boolean physicallyMoved) {
        if (submerged && air < prevAir && !physicallyMoved) {
            return currentTicks + 1;
        }
        return 0;
    }

    public static boolean shouldEscalateSeekAir(int air, int fallingAirStalledTicks,
                                                int attempts, int maxAttempts) {
        return air <= 0 || fallingAirStalledTicks >= STALLED_FALLING_AIR_TICKS || attempts >= maxAttempts;
    }

    public static boolean isRouteProgressing(boolean routeActive, boolean moved,
                                             boolean distanceToTargetDecreased) {
        return routeActive && (moved || distanceToTargetDecreased);
    }

    /**
     * P0-1 escalation:
     * - progressing + attempts>=max => KEEP_PROGRESSING_EXHAUSTED (no HALT, hold latch)
     * - air<=0 + progressing + blocked ascent => RESCAN_KEEPING_ROUTE (20t cooldown, no cancel)
     * - cancel only on (critical && verticalExitAvailable) or !progressing
     */
    public static SeekAirEscalation decideSeekAirEscalation(
            int air, int fallingAirStalledTicks, int attempts, int maxAttempts,
            boolean progressing, boolean verticalExitAvailable, boolean breathableCellFound,
            int rescanCooldownRemaining) {
        boolean criticalAir = air <= 0;
        boolean stalled = !progressing && fallingAirStalledTicks >= STALLED_FALLING_AIR_TICKS;
        if (progressing) {
            if (criticalAir && verticalExitAvailable && attempts < maxAttempts) {
                return SeekAirEscalation.VERTICAL_ASCENT;
            }
            if (attempts >= maxAttempts) {
                return SeekAirEscalation.KEEP_PROGRESSING_EXHAUSTED;
            }
            if (criticalAir && !verticalExitAvailable && rescanCooldownRemaining <= 0) {
                return SeekAirEscalation.RESCAN_KEEPING_ROUTE;
            }
            return SeekAirEscalation.NONE;
        }
        if (!criticalAir && !stalled && attempts < maxAttempts) {
            return SeekAirEscalation.NONE;
        }
        if (attempts >= maxAttempts) {
            if (!verticalExitAvailable && !breathableCellFound) {
                return SeekAirEscalation.EXHAUSTED;
            }
            if (verticalExitAvailable) {
                return SeekAirEscalation.VERTICAL_ASCENT;
            }
            return rescanCooldownRemaining <= 0
                    ? SeekAirEscalation.RESCAN_CANCEL_ROUTE
                    : SeekAirEscalation.NONE;
        }
        if (verticalExitAvailable) {
            return SeekAirEscalation.VERTICAL_ASCENT;
        }
        if (rescanCooldownRemaining <= 0) {
            return SeekAirEscalation.RESCAN_CANCEL_ROUTE;
        }
        return SeekAirEscalation.NONE;
    }

    public static boolean shouldEmitServerProof(boolean isClientSide, boolean isServerPlayer) {
        return !isClientSide && isServerPlayer;
    }

    public static boolean canTrustServerProof(ConnectionCapability capability) {
        return capability == ConnectionCapability.INTEGRATED_SERVER;
    }

    /**
     * Preserves vanilla addFreshEntity() call count (exactly 1), return value, and
     * exceptions, while isolating provenance recording errors on the logical server.
     */
    public static boolean safeAddFreshEntityWithProvenance(
            boolean isClientSide,
            java.util.function.BooleanSupplier addFreshEntity,
            Runnable recordProvenance) {
        boolean added = addFreshEntity.getAsBoolean();
        if (added && !isClientSide && recordProvenance != null) {
            try {
                recordProvenance.run();
            } catch (RuntimeException ignored) {
                // Provenance failure must never block or duplicate vanilla drop spawn.
            }
        }
        return added;
    }

    public record SlotStack(String itemId, int count) { }

    public record ConsumptionDeltaResult(
            boolean valid, int slotBefore, int slotAfter,
            int totalBefore, int totalAfter,
            String returnItemId, int returnDelta, int returnSlot) {
        static final ConsumptionDeltaResult INVALID =
                new ConsumptionDeltaResult(false, 0, 0, 0, 0, null, 0, -1);
    }

    /**
     * Validates full per-slot server inventory delta-set for completeUsingItem().
     * Allows ONLY:
     * - exactly one -1 delta of consumedItemId in activeSlot
     * - optional +1 delta of expectedRemainderItemId (from server registry) in a valid slot
     * Any other negative or positive delta across ANY slot -> INVALID (fail-closed).
     */
    public static ConsumptionDeltaResult validateServerConsumptionDeltaSet(
            Map<Integer, SlotStack> before,
            Map<Integer, SlotStack> after,
            int activeSlot,
            String consumedItemId,
            String expectedRemainderItemId) {
        if (before == null || after == null || activeSlot < 0
                || consumedItemId == null || consumedItemId.isBlank()) {
            return ConsumptionDeltaResult.INVALID;
        }
        Set<Integer> allSlots = new HashSet<>(before.keySet());
        allSlots.addAll(after.keySet());

        int negSlot = -1;
        String negItem = null;
        int negDelta = 0;
        int posSlot = -1;
        String posItem = null;
        int posDelta = 0;
        int totalBefore = 0;
        int totalAfter = 0;

        for (int slot : allSlots) {
            SlotStack b = before.get(slot);
            SlotStack a = after.get(slot);
            String bId = (b != null && b.count() > 0) ? b.itemId() : null;
            int bCnt = (b != null && b.count() > 0) ? b.count() : 0;
            String aId = (a != null && a.count() > 0) ? a.itemId() : null;
            int aCnt = (a != null && a.count() > 0) ? a.count() : 0;

            if (consumedItemId.equals(bId)) totalBefore += bCnt;
            if (consumedItemId.equals(aId)) totalAfter += aCnt;

            if (bId == null && aId == null) continue;
            if (bId != null && bId.equals(aId)) {
                int d = aCnt - bCnt;
                if (d < 0) {
                    if (negSlot != -1) return ConsumptionDeltaResult.INVALID;
                    negSlot = slot; negItem = bId; negDelta = d;
                } else if (d > 0) {
                    if (posSlot != -1) return ConsumptionDeltaResult.INVALID;
                    posSlot = slot; posItem = aId; posDelta = d;
                }
            } else {
                if (bId != null) {
                    if (negSlot != -1) return ConsumptionDeltaResult.INVALID;
                    negSlot = slot; negItem = bId; negDelta = -bCnt;
                }
                if (aId != null) {
                    if (posSlot != -1) return ConsumptionDeltaResult.INVALID;
                    posSlot = slot; posItem = aId; posDelta = aCnt;
                }
            }
        }

        if (negSlot != activeSlot || !consumedItemId.equals(negItem) || negDelta != -1) {
            return ConsumptionDeltaResult.INVALID;
        }
        if (totalAfter != totalBefore - 1) {
            return ConsumptionDeltaResult.INVALID;
        }
        if (posSlot != -1) {
            if (expectedRemainderItemId == null || expectedRemainderItemId.isBlank()
                    || !expectedRemainderItemId.equals(posItem) || posDelta != 1 || posSlot < 0) {
                return ConsumptionDeltaResult.INVALID;
            }
        }

        SlotStack bActive = before.get(activeSlot);
        int slotBefore = bActive != null ? bActive.count() : 0;
        SlotStack aActive = after.get(activeSlot);
        int slotAfter = (aActive != null && consumedItemId.equals(aActive.itemId())) ? aActive.count() : 0;
        return new ConsumptionDeltaResult(
                true, slotBefore, slotAfter, totalBefore, totalAfter,
                posSlot != -1 ? posItem : null, posSlot != -1 ? posDelta : 0, posSlot);
    }

    public record SeekAirInput(
            int air,
            boolean submerged,
            boolean moved,
            boolean distanceToTargetDecreased,
            boolean routeIssued,
            boolean baritoneBusy,
            boolean verticalAscentViable,
            boolean breathableCellFound,
            boolean manualTakeover,
            boolean guiOpen,
            boolean playerDeadOrRespawned) { }

    public record SeekAirDecision(
            boolean releaseSwimUpFirst,
            boolean cancelBaritoneForVerticalEscalation,
            boolean cancelBaritoneForReroute,
            boolean issueBaritoneReroute,
            boolean holdSwimUp,
            boolean issueHaltAndAlert) { }

    /**
     * Stateful per-episode SEEK_AIR controller enforcing:
     * - edge-triggered ascent-mode (at most 1 seek_air_vertical_escalation cancel per episode)
     * - cancel-before-swim-up & release-swim-up-before-reroute (never simultaneous)
     * - phase-local stagnation counter (N=20 falling air; air==0 immediate critical escalation)
     * - single-shot HALT_AND_ALERT only on (!progressing && !verticalViable && !breathableFound)
     */
    public static final class SeekAirEpisode {
        private final int maxAttempts;
        private boolean episodeActive;
        private boolean ascentMode;
        private boolean verticalEscalationCancelled;
        private boolean haltAlertIssued;
        private boolean swimUpOverrideActive;
        private int attempts;
        private int phaseStagnationTicks;
        private int rescanCooldown;
        private int prevAir = 300;
        private int verticalCancelCount;
        private int haltCount;

        public SeekAirEpisode(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public boolean isEpisodeActive() { return episodeActive; }
        public boolean isAscentMode() { return ascentMode; }
        public boolean isSwimUpOverrideActive() { return swimUpOverrideActive; }
        public void clearSwimUpOverride() { swimUpOverrideActive = false; }
        public int attempts() { return attempts; }
        public int phaseStagnationTicks() { return phaseStagnationTicks; }
        public int verticalCancelCount() { return verticalCancelCount; }
        public int haltCount() { return haltCount; }

        public void resetOnReleaseOrEmergency() {
            episodeActive = false;
            ascentMode = false;
            verticalEscalationCancelled = false;
            haltAlertIssued = false;
            swimUpOverrideActive = false;
            attempts = 0;
            phaseStagnationTicks = 0;
            rescanCooldown = 0;
            prevAir = 300;
            verticalCancelCount = 0;
            haltCount = 0;
        }

        /** Called on GuardAction change; resets full episode ONLY on confirmed I2 or hard abort. */
        public boolean onGuardActionExit(GuardPlan.Action nextAction, boolean safetyRestored) {
            boolean releasedSwimUp = swimUpOverrideActive;
            swimUpOverrideActive = false;
            ascentMode = false;
            if (safetyRestored || nextAction == GuardPlan.Action.RETREAT_TO_SAFE_ANCHOR
                    || nextAction == GuardPlan.Action.HALT_AND_ALERT) {
                resetOnReleaseOrEmergency();
            }
            return releasedSwimUp;
        }

        public SeekAirDecision step(SeekAirInput in) {
            if (!episodeActive) {
                episodeActive = true;
                prevAir = in.air();
            }
            if (in.playerDeadOrRespawned() || in.guiOpen() || in.manualTakeover()) {
                boolean rel = swimUpOverrideActive;
                swimUpOverrideActive = false;
                ascentMode = false;
                return new SeekAirDecision(rel, false, false, false, false, false);
            }

            if (rescanCooldown > 0) rescanCooldown--;

            boolean routeActive = in.routeIssued() && in.baritoneBusy();
            boolean progressingRoute = routeActive && (in.moved() || in.distanceToTargetDecreased());
            boolean criticalAir = in.air() <= 0;

            if (ascentMode && in.verticalAscentViable()) {
                phaseStagnationTicks = 0;
            } else if (progressingRoute) {
                phaseStagnationTicks = 0;
            } else if (in.submerged() && in.air() < prevAir) {
                phaseStagnationTicks++;
            } else if (!in.submerged() || in.air() > prevAir) {
                phaseStagnationTicks = 0;
            }
            prevAir = in.air();
            boolean stalled = phaseStagnationTicks >= STALLED_FALLING_AIR_TICKS;

            if (ascentMode) {
                if (in.verticalAscentViable()) {
                    swimUpOverrideActive = true;
                    return new SeekAirDecision(false, false, false, false, true, false);
                }
                ascentMode = false;
                boolean rel = swimUpOverrideActive;
                swimUpOverrideActive = false;
                phaseStagnationTicks = 0;

                if (in.breathableCellFound() && attempts < maxAttempts && (!in.routeIssued() || rescanCooldown <= 0)) {
                    attempts++;
                    rescanCooldown = SEEK_AIR_RESCAN_COOLDOWN_TICKS;
                    return new SeekAirDecision(rel, false, false, true, false, false);
                }
                if (!progressingRoute && !in.verticalAscentViable() && !in.breathableCellFound()
                        && (criticalAir || stalled || attempts >= maxAttempts)) {
                    boolean halt = !haltAlertIssued;
                    haltAlertIssued = true;
                    if (halt) haltCount++;
                    return new SeekAirDecision(rel, false, false, false, false, halt);
                }
                return new SeekAirDecision(rel, false, false, false, false, false);
            }

            if (progressingRoute) {
                if (criticalAir && in.verticalAscentViable() && !verticalEscalationCancelled) {
                    verticalEscalationCancelled = true;
                    verticalCancelCount++;
                    ascentMode = true;
                    phaseStagnationTicks = 0;
                    swimUpOverrideActive = true;
                    return new SeekAirDecision(false, true, false, false, true, false);
                }
                return new SeekAirDecision(false, false, false, false, false, false);
            }

            boolean baritoneStopped = !in.routeIssued() || !in.baritoneBusy();
            if (in.verticalAscentViable() && (criticalAir || stalled || baritoneStopped)) {
                if (in.routeIssued()) {
                    if (!verticalEscalationCancelled) {
                        verticalEscalationCancelled = true;
                        verticalCancelCount++;
                        ascentMode = true;
                        phaseStagnationTicks = 0;
                        swimUpOverrideActive = true;
                        return new SeekAirDecision(false, true, false, false, true, false);
                    }
                    // verticalEscalationCancelled already fired once in this episode:
                    // only transition to ascent if Baritone already stopped (no repeated cancel).
                    if (!in.baritoneBusy()) {
                        ascentMode = true;
                        phaseStagnationTicks = 0;
                        swimUpOverrideActive = true;
                        return new SeekAirDecision(false, false, false, false, true, false);
                    }
                } else {
                    ascentMode = true;
                    phaseStagnationTicks = 0;
                    swimUpOverrideActive = true;
                    return new SeekAirDecision(false, false, false, false, true, false);
                }
            }

            if (in.breathableCellFound() && attempts < maxAttempts
                    && (baritoneStopped || (stalled && rescanCooldown <= 0))) {
                boolean cancelOld = in.routeIssued();
                attempts++;
                phaseStagnationTicks = 0;
                rescanCooldown = SEEK_AIR_RESCAN_COOLDOWN_TICKS;
                return new SeekAirDecision(false, false, cancelOld, true, false, false);
            }

            if (!progressingRoute && !in.verticalAscentViable() && !in.breathableCellFound()
                    && (criticalAir || stalled || attempts >= maxAttempts || baritoneStopped)) {
                boolean halt = !haltAlertIssued;
                haltAlertIssued = true;
                if (halt) haltCount++;
                return new SeekAirDecision(false, false, in.routeIssued() && halt, false, false, halt);
            }

            return new SeekAirDecision(false, false, false, false, false, false);
        }
    }
}
