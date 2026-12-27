package dev.mcaicore.research.tactical;

import dev.mcaicore.research.blast.BlastEscapeContracts.PlayerKinematics;
import dev.mcaicore.research.blast.BlastWorldView;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.FlightSummary;
import dev.mcaicore.research.common.SnapshotHeader;
import dev.mcaicore.research.common.VoxelPos;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable contracts for Phase 3 M3 Universal Tactical Survival Planner.
 *
 * <p>Strictly separates:
 * <ol>
 *   <li><b>Hard Constraints</b> ({@link HardConstraintPolicy} / {@link ConstraintVerdict}): non-negotiable vetoes
 *       (HUMAN/F8 priority, lethality, protected structure collateral, shield warmup/durability/cone, unloaded/stale).</li>
 *   <li><b>Utility Scoring</b> ({@link UtilityWeights} / {@link UtilityBreakdown}): joint multi-threat risk + cost
 *       minimization across ALL hostiles simultaneously.</li>
 *   <li><b>Reward Evaluation</b> ({@link RewardWeights} / {@link RewardBreakdown}): tactical upside (blast collateral
 *       on other hostiles, creeper kill/knockback cancellation, run-through goal progress) gated strictly on
 *       Hard-Constraint-feasible plans.</li>
 * </ol>
 * Pure analysis-only: never executes actions or creates a competing motion controller.
 */
public final class TacticalContracts {
    private TacticalContracts() {}

    /** Vanilla Minecraft 1.20+/26.3 shield activation delay before blocking takes effect. */
    public static final int SHIELD_WARMUP_TICKS = 5;
    /** Vanilla Minecraft shield-disable duration when struck by an axe-wielding mob (e.g. vindicator). */
    public static final int SHIELD_AXE_DISABLE_TICKS = 100;
    /** Conservative forward-hemisphere cosine threshold (~81 deg half-angle) for shield yaw jitter safety. */
    public static final double SHIELD_CONE_MIN_COS = 0.15;

    public enum HostileKind {
        CREEPER,
        SKELETON,
        ZOMBIE,
        SPIDER,
        VINDICATOR,
        OTHER
    }

    /** Client-observable hostile entity snapshot (Paper-compatible: no server AI memory required). */
    public record HostileEntity(
            int entityId,
            HostileKind kind,
            double x, double y, double z,
            double vx, double vy, double vz,
            double health,
            double maxSpeedPerTick,
            double meleeDamage,
            double meleeReach,
            double rangedDamage,
            double rangedRange,
            int attackCooldownTicks,     // ticks until next melee swing or arrow release
            boolean disablesShield,      // true for vindicator / axe mobs
            // Blast-specific fields (relevant when kind == CREEPER)
            boolean ignitedOrSwelling,
            boolean newlyObservedLit,    // MUST force effectiveMinFuse = 0!
            double blastPower,           // 3.0 normal, 6.0 charged
            int minFuseTicks,
            int maxFuseTicks) {

        public double blastRadius() { return blastPower * 2.0; }
        public double terrainDestructionRadius() { return blastPower * 1.35; } // ~4.05 normal, ~8.1 charged

        public int effectiveMinFuse(int snapshotAgeTicks, int lagMarginTicks) {
            if (kind != HostileKind.CREEPER) return Integer.MAX_VALUE;
            if (!ignitedOrSwelling) return 24; // unignited creeper requires proximity ignition + fuse
            if (newlyObservedLit) return 0;    // NEVER trust nominal fuse on newly seen lit creeper!
            return Math.max(0, minFuseTicks - snapshotAgeTicks - lagMarginTicks);
        }

        public int effectiveMaxFuse(int snapshotAgeTicks) {
            if (kind != HostileKind.CREEPER) return Integer.MAX_VALUE;
            if (!ignitedOrSwelling) return 30;
            return Math.max(0, maxFuseTicks - snapshotAgeTicks);
        }

        public static HostileEntity creeper(int id, double x, double y, double z, double hp,
                                            boolean lit, boolean newlyLit, int minF, int maxF, double speed) {
            return new HostileEntity(id, HostileKind.CREEPER, x, y, z, 0, 0, 0, hp, speed,
                    0, 0, 0, 0, 0, false, lit, newlyLit, 3.0, minF, maxF);
        }

        public static HostileEntity skeleton(int id, double x, double y, double z, double hp,
                                             int bowReleaseTicks, double speed) {
            return new HostileEntity(id, HostileKind.SKELETON, x, y, z, 0, 0, 0, hp, speed,
                    2.0, 1.5, 4.0, 15.0, bowReleaseTicks, false, false, false, 0, 0, 0);
        }

        public static HostileEntity zombie(int id, double x, double y, double z, double hp,
                                           int swingCooldown, double speed) {
            return new HostileEntity(id, HostileKind.ZOMBIE, x, y, z, 0, 0, 0, hp, speed,
                    4.0, 2.0, 0, 0, swingCooldown, false, false, false, 0, 0, 0);
        }

        public static HostileEntity vindicator(int id, double x, double y, double z, double hp,
                                               int swingCooldown, double speed) {
            return new HostileEntity(id, HostileKind.VINDICATOR, x, y, z, 0, 0, 0, hp, speed,
                    13.0, 2.2, 0, 0, swingCooldown, true, false, false, 0, 0, 0);
        }
    }

    /** Player combat, shield, weapon, and inventory state at snapshot tick. */
    public record PlayerCombatState(
            PlayerKinematics kinematics,
            double health,
            double maxHealth,
            double armorDamageReduction, // fraction in [0.0, 0.80]
            boolean hasShield,
            int shieldDurability,
            int shieldRaisedTicks,       // >= 5 means already blocking; 0 means lowered
            int shieldCooldownTicks,     // > 0 means disabled (e.g. axe hit)
            double lookYawRadians,       // current horizontal look angle (0 = +X, pi/2 = +Z)
            double meleeAttackDamage,    // e.g. 6.0 stone sword, 7.0 iron sword
            int meleeAttackCooldownTicks,// ticks until next full-strength swing (e.g. 12 sword)
            int ticksUntilWeaponReady,   // 0 if ready immediately
            double baseKnockbackBlocks,  // ~2.0 normal, ~3.8 sprint-hit
            int disposableCoverBlocks,
            boolean humanOrF8Preempted) {

        public PlayerCombatState {
            Objects.requireNonNull(kinematics, "kinematics");
        }

        public boolean canRaiseShield() {
            return hasShield && shieldDurability > 0 && shieldCooldownTicks <= 0;
        }

        /** Ticks still needed before shield actually blocks incoming hits. */
        public int ticksUntilShieldActive() {
            if (!canRaiseShield()) return Integer.MAX_VALUE;
            return Math.max(0, SHIELD_WARMUP_TICKS - shieldRaisedTicks);
        }
    }

    /** Protected player-built structure or village zone (mirrors ProtectionPolicy / ClientWorldProtection). */
    public record ProtectedZone(
            String id,
            VoxelPos center,
            int radiusBlocks,
            double protectionPriority) {
        public boolean overlapsBlast(double cx, double cy, double cz, double destructionRadius) {
            double dx = Math.abs(cx - (center.x() + 0.5)) - radiusBlocks;
            double dy = Math.abs(cy - (center.y() + 0.5)) - radiusBlocks;
            double dz = Math.abs(cz - (center.z() + 0.5)) - radiusBlocks;
            double ox = Math.max(0.0, dx), oy = Math.max(0.0, dy), oz = Math.max(0.0, dz);
            return (ox * ox + oy * oy + oz * oz) <= destructionRadius * destructionRadius;
        }

        public boolean containsBlock(VoxelPos p) {
            return Math.abs(p.x() - center.x()) <= radiusBlocks
                    && Math.abs(p.y() - center.y()) <= radiusBlocks
                    && Math.abs(p.z() - center.z()) <= radiusBlocks;
        }
    }

    /** Layer 1: Non-negotiable hard constraints. */
    public record HardConstraintPolicy(
            double minSurvivableHpMargin,     // reject lethal plans (netDmg >= health - margin) if any survivable plan exists
            double safeDamageThreshold,       // <= this counts as clean zero/near-zero damage
            boolean forbidProtectedBlastBait, // NEVER intentionally bait detonation overlapping protected structures
            boolean forbidProtectedBlockEdit, // NEVER place/break cover inside protected zones
            int maxFreshSnapshotAgeTicks,
            int lagMarginTicks) {
        public static final HardConstraintPolicy DEFAULT =
                new HardConstraintPolicy(2.0, 0.5, true, true, 4, 2);
    }

    /** Layer 2: Multi-threat utility weights (risk & cost minimization). */
    public record UtilityWeights(
            double worstCaseDamageWeight,
            double expectedDamageWeight,
            double timeCostWeight,
            double shieldDurabilityCostWeight,
            double environmentDestructionWeight,
            double protectedCollateralPenalty) {
        public static final UtilityWeights DEFAULT =
                new UtilityWeights(6.0, 3.0, 0.12, 0.04, 1.5, 100.0);
    }

    /** Layer 3: Tactical upside reward weights (applied ONLY to Hard-Constraint-feasible plans!). */
    public record RewardWeights(
            double hostileKillReward,
            double hostileDamageRewardPerHp,
            double creeperCancelledReward,
            double goalProgressRewardPerBlock,
            double runThroughZeroDmgBonus) {
        public static final RewardWeights DEFAULT =
                new RewardWeights(4.5, 0.18, 2.5, 0.85, 3.0);
    }

    /** Immutable tactical survival request handed identically to baselines and Phase 3 planner. */
    public record TacticalRequest(
            SnapshotHeader header,
            PlayerCombatState player,
            List<HostileEntity> hostiles,
            List<ProtectedZone> protectedZones,
            BlastWorldView world,
            VoxelPos desiredGoal,              // nullable: mission destination for run-through progress scoring
            int horizonTicks,
            HardConstraintPolicy constraints,
            UtilityWeights utilityWeights,
            RewardWeights rewardWeights,
            ComputeBudget budget) {

        public TacticalRequest {
            Objects.requireNonNull(header, "header");
            Objects.requireNonNull(player, "player");
            hostiles = hostiles == null ? List.of() : List.copyOf(hostiles);
            protectedZones = protectedZones == null ? List.of() : List.copyOf(protectedZones);
            Objects.requireNonNull(world, "world");
            Objects.requireNonNull(constraints, "constraints");
            Objects.requireNonNull(utilityWeights, "utilityWeights");
            Objects.requireNonNull(rewardWeights, "rewardWeights");
            Objects.requireNonNull(budget, "budget");
            if (horizonTicks < 1) throw new IllegalArgumentException("horizonTicks < 1");
        }
    }

    public enum TacticalActionType {
        YIELD_TO_HUMAN,
        HOLD_SAFE,
        EVADE_3D,
        EVADE_AND_SHIELD,
        RUN_THROUGH,
        SHIELD_HOLD,
        KNOCKBACK_CREEPER,
        KILL_CREEPER,
        PLACE_COVER_AND_HOLD,
        BAIT_BLAST_COLLATERAL,
        FALLBACK_EMERGENCY
    }

    /** Layer 1 evaluation output. */
    public record ConstraintVerdict(
            boolean feasible,
            boolean lethalRisk,
            boolean protectedStructureViolated,
            boolean shieldTimingInvalid,
            String vetoReason) {
        public static final ConstraintVerdict OK = new ConstraintVerdict(true, false, false, false, "NONE");
    }

    /** Layer 2 evaluation output (joint across ALL active hostiles). */
    public record UtilityBreakdown(
            double jointWorstCaseNetDamage,
            double jointExpectedNetDamage,
            double blastDamageComponent,
            double meleeDamageComponent,
            double rangedDamageComponent,
            int shieldDurabilityUsed,
            boolean shieldBroken,
            int environmentBlocksAtRisk,
            boolean protectedZoneAtRisk,
            int executionTicks,
            double totalRiskCost) {}

    /** Layer 3 evaluation output (gated strictly on ConstraintVerdict.feasible). */
    public record RewardBreakdown(
            int hostilesEliminatedByBlast,
            int hostilesEliminatedByMelee,
            double hostileCollateralDamage,
            boolean creeperDetonationPrevented,
            double goalProgressBlocks,
            double totalReward) {
        public static final RewardBreakdown ZERO = new RewardBreakdown(0, 0, 0.0, false, 0.0, 0.0);
    }

    /** Advisory tactical plan returned by a planner (never executed directly). */
    public record TacticalPlanResult(
            String algorithm,
            SnapshotHeader header,
            TacticalActionType actionType,
            List<VoxelPos> advisoryWaypoints,
            VoxelPos advisoryPlaceBlock,       // nullable
            int targetEntityId,                // -1 if none
            double advisoryShieldYawRadians,   // NaN if shield not raised
            ConstraintVerdict constraints,
            UtilityBreakdown utility,
            RewardBreakdown reward,
            double netScore,                   // reward.totalReward - utility.totalRiskCost (or -INF if vetoed)
            int totalHostilesObserved,
            int activeHostilesEvaluated,
            boolean snapshotStale,
            boolean budgetExhausted,
            boolean fallbackUsed,
            int nodesExpanded,
            int opsConsumed,
            long elapsedNanos,
            String reason) {

        public TacticalPlanResult {
            Objects.requireNonNull(algorithm, "algorithm");
            Objects.requireNonNull(header, "header");
            Objects.requireNonNull(actionType, "actionType");
            advisoryWaypoints = advisoryWaypoints == null ? List.of() : List.copyOf(advisoryWaypoints);
            Objects.requireNonNull(constraints, "constraints");
            Objects.requireNonNull(utility, "utility");
            Objects.requireNonNull(reward, "reward");
            reason = FlightSummary.clamp(reason);
        }

        public FlightSummary toFlightSummary() {
            String detail = String.format(Locale.ROOT,
                    "act=%s dmg=%.1f/%.1f rew=%.1f mob=%d/%d fb=%s r=%s",
                    actionType.name(), utility.jointWorstCaseNetDamage(), utility.jointExpectedNetDamage(),
                    reward.totalReward(), activeHostilesEvaluated, totalHostilesObserved, fallbackUsed, reason);
            return new FlightSummary(
                    "research.m3.tactical", algorithm, actionType.name(),
                    header.controlEpoch(), header.snapshotRevision(), detail,
                    Map.of(
                            "worstDmg", Math.round(utility.jointWorstCaseNetDamage() * 100.0) / 100.0,
                            "expDmg", Math.round(utility.jointExpectedNetDamage() * 100.0) / 100.0,
                            "reward", Math.round(reward.totalReward() * 100.0) / 100.0,
                            "feasible", constraints.feasible(),
                            "hostiles", activeHostilesEvaluated,
                            "fallback", fallbackUsed,
                            "ops", opsConsumed));
        }
    }

    public interface TacticalPlanner {
        String name();
        TacticalPlanResult plan(TacticalRequest request);
    }
}
