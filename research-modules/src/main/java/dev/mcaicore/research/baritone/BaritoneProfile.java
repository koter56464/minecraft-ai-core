package dev.mcaicore.research.baritone;

import dev.mcaicore.research.reachability.ReachabilityWorldView.ToolTier;
import java.util.Objects;

/**
 * Exact pure-Java mirror of pinned Baritone 1.20.x movement capabilities from
 * {@code BaritoneSettingsScope.SettingsAccess} plus player inventory/hunger preconditions.
 */
public record BaritoneProfile(
        String id,
        boolean allowBreak,
        boolean allowPlace,
        boolean allowParkour,
        boolean allowParkourAscend,
        boolean allowParkourPlace,
        boolean allowSprint,
        boolean sprintAscends,
        boolean allowSwimming,
        boolean allowDownward,
        boolean allowVines,
        boolean allowWaterBucketFall,
        boolean assumeWalkOnWater,
        boolean assumeStep,
        boolean strictLiquidCheck,
        int maxFallHeightNoWater,
        int maxFallHeightBucket) {

    public BaritoneProfile {
        Objects.requireNonNull(id, "id");
        if (maxFallHeightNoWater < 0 || maxFallHeightBucket < 0) {
            throw new IllegalArgumentException("maxFallHeight < 0");
        }
    }

    /** Matches BaritoneSettingsScope C4_NATIVE reversible travel profile. */
    public static final BaritoneProfile C4_SAFE_REVERSIBLE = new BaritoneProfile(
            "C4_SAFE_REVERSIBLE",
            false, false, false, false, false,
            true, false, false, false, false, false, false, false, true, 1, 3);

    /** Matches BaritoneSettingsScope C4_NATIVE non-reversible / Guard profile (drops up to 3). */
    public static final BaritoneProfile C4_SAFE_NONREVERSIBLE = new BaritoneProfile(
            "C4_SAFE_NONREVERSIBLE",
            false, false, false, false, false,
            true, false, false, false, false, false, false, false, true, 3, 3);

    /** Baritone parkour + sprint + swimming enabled, no terrain modification. */
    public static final BaritoneProfile BARITONE_PARKOUR_SWIM = new BaritoneProfile(
            "BARITONE_PARKOUR_SWIM",
            false, false, true, true, false,
            true, true, true, false, false, false, false, false, true, 3, 3);

    /** Full Baritone survival profile (break + place + parkour + sprint + swim). */
    public static final BaritoneProfile BARITONE_FULL_SURVIVAL = new BaritoneProfile(
            "BARITONE_FULL_SURVIVAL",
            true, true, true, true, false,
            true, true, true, true, false, false, false, false, true, 3, 3);

    /** Player inventory & physiological preconditions governing actual Baritone execution. */
    public record PlayerInventoryState(
            ToolTier bestToolTier,
            int disposableScaffoldBlocks,
            boolean hasWaterBucket,
            int foodLevel) { // Minecraft sprint requires foodLevel >= 7!
        public PlayerInventoryState {
            Objects.requireNonNull(bestToolTier, "bestToolTier");
            if (disposableScaffoldBlocks < 0) throw new IllegalArgumentException("disposableScaffoldBlocks < 0");
        }

        public boolean canPhysicallySprint() {
            return foodLevel >= 7;
        }
    }
}
