package dev.mcaicore.research.tactical;

import dev.mcaicore.research.blast.BlastEscapeContracts.PlayerKinematics;
import dev.mcaicore.research.blast.GridBlastWorld;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.FlightSummary;
import dev.mcaicore.research.common.SnapshotHeader;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.tactical.TacticalContracts.*;
import java.util.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Headless adversarial test suite for Phase 3 M3 Universal Tactical Survival Planner.
 * All scenarios are explicitly marked [SYNTHETIC].
 */
final class TacticalSurvivalAdversarialTest {

    private static final ComputeBudget TEST_BUDGET = new ComputeBudget(50_000_000L, 60_000, 512);
    private static final TacticalPlanner SINGLE_GREEDY = new NaiveTacticalBaseline(NaiveTacticalBaseline.Mode.SINGLE_THREAT_GREEDY);
    private static final TacticalPlanner BLAST_ONLY = new NaiveTacticalBaseline(NaiveTacticalBaseline.Mode.BLAST_ESCAPE_ONLY);
    private static final TacticalPlanner TACTICAL = new TacticalSurvivalPlanner();

    private static SnapshotHeader hdr(long rev) {
        return new SnapshotHeader("sess-p3-m3", 10L, rev, 5000L + rev, 0);
    }

    private static GridBlastWorld openFlatWorld() {
        return new GridBlastWorld.Builder(-14, -2, -14, 29, 6, 29)
                .fill(-14, -1, -14, 14, -1, 14, GridBlastWorld.SOLID)
                .build();
    }

    private static PlayerCombatState standardPlayer(VoxelPos pos, boolean hasShield, int shieldDur,
                                                    int shieldRaisedTicks, int coverBlocks) {
        var kin = new PlayerKinematics(pos, pos.x() + 0.5, pos.y(), pos.z() + 0.5,
                0, 0, 0, true, true, 3, false);
        return new PlayerCombatState(kin, 20.0, 20.0, 0.20,
                hasShield, shieldDur, shieldRaisedTicks, 0, 0.0,
                7.0, 12, 0, 3.8, coverBlocks, false);
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T1: Multi-Threat Crossfire

    @Test
    void syntheticT1_multiThreatCrossfire_jointEvaluationBeatsSingleThreatGreedy() {
        // [SYNTHETIC] Creeper lit at (+3, 0, 0) [east], Skeleton at (-6, 0, 0) [west, fires at t=4],
        // Zombie at (-2.2, 0, 0) [west, approaching!]. Solid pillar cover at (0, 0..1, -2) [north].
        // Shielding east toward creeper exposes back to BOTH skeleton arrow + zombie melee!
        var w = openFlatWorld().toBuilder()
                .fill(0, 0, -2, 1, 2, -2, GridBlastWorld.SOLID) // cover wall north
                .build();
        List<HostileEntity> mobs = List.of(
                HostileEntity.creeper(1, 3.2, 0.0, 0.5, 20, true, false, 16, 20, 0.08),
                HostileEntity.skeleton(2, -5.5, 0.0, 0.5, 20, 4, 0.08),
                HostileEntity.zombie(3, -2.0, 0.0, 0.5, 20, 4, 0.12)
        );
        var req = new TacticalRequest(hdr(1), standardPlayer(new VoxelPos(0, 0, 0), true, 200, 0, 2),
                mobs, List.of(), w, null, 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);

        var rGreedy = SINGLE_GREEDY.plan(req);
        var rBlast = BLAST_ONLY.plan(req);
        var rTac = TACTICAL.plan(req);
        printComparison("[SYNTHETIC] T1: Creeper(+X) + Skeleton(-X) + Zombie(-X) Crossfire",
                List.of(rGreedy, rBlast, rTac));

        // Single-threat greedy shields east toward creeper and takes backstab damage from west skeleton + zombie!
        assertTrue(rGreedy.utility().meleeDamageComponent() + rGreedy.utility().rangedDamageComponent() > 3.0,
                "Single-threat shield toward creeper must suffer unblocked backstab from west hostiles");
        assertTrue(rTac.constraints().feasible());
        assertTrue(rTac.utility().jointWorstCaseNetDamage() < rGreedy.utility().jointWorstCaseNetDamage(),
                "Joint tactical planner must strictly reduce multi-threat crossfire damage vs single-threat greedy");
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T2: Shield Mechanics (Warmup, Cone, Durability, Axe Disable)

    @Test
    void syntheticT2_shieldWarmupConeDurabilityAndAxeDisable() {
        var w = openFlatWorld();
        var tracker = new ComputeBudget.Tracker(TEST_BUDGET);

        // A. 5-tick warmup: creeper effMinFuse = 3 (5 - 2 lag) < 5t warmup when shield is lowered (raisedTicks=0)!
        var imminentCreeper = HostileEntity.creeper(10, 2.0, 0.0, 0.5, 20, true, false, 5, 8, 0.0);
        var pLowered = standardPlayer(new VoxelPos(0, 0, 0), true, 200, 0, 0);
        var pAlreadyRaised = standardPlayer(new VoxelPos(0, 0, 0), true, 200, 5, 0);

        var reqLowered = new TacticalRequest(hdr(2), pLowered, List.of(imminentCreeper), List.of(), w, null, 12,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var uLowered = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                reqLowered, List.of(imminentCreeper), 0.0, w, List.of(), new double[0], new int[0],
                true, 0, 0.0, -1, -1, 0, 0, false, 0.0, 0.0, tracker);
        assertTrue(uLowered.jointWorstCaseNetDamage() > 10.0,
                "Lowered shield (5t warmup) CANNOT guarantee blocking detonation at effMinFuse=3!");

        var reqRaised = new TacticalRequest(hdr(2), pAlreadyRaised, List.of(imminentCreeper), List.of(), w, null, 12,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var uRaised = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                reqRaised, List.of(imminentCreeper), 0.0, w, List.of(), new double[0], new int[0],
                true, 0, 0.0, -1, -1, 0, 0, false, 0.0, 0.0, tracker);
        assertEquals(0.0, uRaised.jointWorstCaseNetDamage(), 1e-6,
                "Already-raised shield facing creeper must block 100% of blast damage");
        assertTrue(uRaised.shieldDurabilityUsed() >= 10, "Blocking blast must consume shield durability");

        // B. Optimal cone bisector: two creepers at +X and +Z (90 deg apart) CAN both be blocked by 45 deg bisector!
        var cEast = HostileEntity.creeper(11, 2.5, 0.0, 0.5, 20, true, false, 14, 18, 0.0);
        var cSouth = HostileEntity.creeper(12, 0.5, 0.0, 2.5, 20, true, false, 14, 18, 0.0);
        double optYaw = TacticalPhysicsEvaluator.findOptimalShieldYaw(
                List.of(cEast, cSouth), 0.5, 0.0, 0.5, 0, 0, 2, w);
        var reqTwo = new TacticalRequest(hdr(3), pAlreadyRaised, List.of(cEast, cSouth), List.of(), w, null, 20,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var uTwo = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                reqTwo, List.of(cEast, cSouth), 0.0, w, List.of(), new double[0], new int[0],
                true, 0, optYaw, -1, -1, 0, 0, false, 0.0, 0.0, tracker);
        assertEquals(0.0, uTwo.jointWorstCaseNetDamage(), 1e-6,
                "Optimal bisector yaw (~45 deg) must block BOTH +X and +Z creepers simultaneously");

        // C. Low shield durability (5): breaks on first creeper blast, second creeper deals full damage!
        var pFragile = standardPlayer(new VoxelPos(0, 0, 0), true, 5, 5, 0);
        var reqFragile = new TacticalRequest(hdr(4), pFragile, List.of(cEast, cSouth), List.of(), w, null, 20,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var uFragile = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                reqFragile, List.of(cEast, cSouth), 0.0, w, List.of(), new double[0], new int[0],
                true, 0, optYaw, -1, -1, 0, 0, false, 0.0, 0.0, tracker);
        assertTrue(uFragile.shieldBroken(), "5-durability shield must break on first creeper hit");
        assertTrue(uFragile.jointWorstCaseNetDamage() > 10.0,
                "Second creeper must deal full damage after fragile shield breaks");

        // D. Vindicator axe hit disables shield -> subsequent creeper blast bypasses shield!
        var vind = HostileEntity.vindicator(13, 1.8, 0.0, 0.5, 24, 2, 0.14);
        var reqAxe = new TacticalRequest(hdr(5), pAlreadyRaised, List.of(vind, cEast), List.of(), w, null, 20,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var uAxe = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                reqAxe, List.of(vind, cEast), 0.0, w, List.of(), new double[0], new int[0],
                true, 0, 0.0, -1, -1, 0, 0, false, 0.0, 0.0, tracker);
        assertTrue(uAxe.blastDamageComponent() > 10.0,
                "Vindicator axe hit must disable shield so subsequent creeper explosion is unblocked!");
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T3: Kill / Knockback Creeper + Wall-Backed Counterexample

    @Test
    void syntheticT3_killAndKnockbackCreeper_andWallBackedKnockbackCounterexample() {
        var w = openFlatWorld();

        // A. Low-HP lit creeper (HP=6, effMinFuse=14) right next to protected storage chest!
        // Iron sword (7 dmg) kills it in 1 hit BEFORE detonation -> 0 dmg, 0 terrain destruction!
        var lowHpCreeper = HostileEntity.creeper(20, 2.5, 0.0, 0.5, 6.0, true, false, 16, 20, 0.0);
        var homeChest = new ProtectedZone("home-chest", new VoxelPos(3, 0, 0), 2, 100.0);
        var reqKill = new TacticalRequest(hdr(6), standardPlayer(new VoxelPos(0, 0, 0), true, 200, 0, 0),
                List.of(lowHpCreeper), List.of(homeChest), w, null, 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var rKill = TACTICAL.plan(reqKill);
        assertEquals(TacticalActionType.KILL_CREEPER, rKill.actionType(),
                "1-hit killable creeper next to protected chest must be killed before detonation");
        assertTrue(rKill.reward().creeperDetonationPrevented());
        assertEquals(0.0, rKill.utility().jointWorstCaseNetDamage(), 1e-6);

        // B. Full-HP lit creeper at dist=3.3 with open space behind it -> sprint knockback (3.8) pushes > 7.0 blocks, cancelling swell!
        var kbCreeper = HostileEntity.creeper(21, 3.8, 0.0, 0.5, 20.0, true, false, 16, 20, 0.0);
        var reqKb = new TacticalRequest(hdr(7), standardPlayer(new VoxelPos(0, 0, 0), false, 0, 0, 0),
                List.of(kbCreeper), List.of(homeChest), w, null, 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var rKb = TACTICAL.plan(reqKb);
        assertEquals(TacticalActionType.KNOCKBACK_CREEPER, rKb.actionType(),
                "Sprint-knockback pushing creeper beyond 7.0 blocks cancels swell & protects structure");
        assertTrue(rKb.reward().creeperDetonationPrevented());

        // C. Wall-backed counterexample: solid wall directly behind creeper at x=3 prevents knockback!
        var walled = w.toBuilder().fill(3, 0, -2, 3, 3, 2, GridBlastWorld.SOLID).build();
        var pinnedCreeper = HostileEntity.creeper(22, 2.5, 0.0, 0.5, 20.0, true, false, 16, 20, 0.0);
        assertEquals(0.0, TacticalPhysicsEvaluator.freeKnockbackDistance(2.5, 0.0, 0.5, 1.0, 0.0, 3.8, walled), 1e-6,
                "Wall directly behind creeper must block knockback displacement");
        var reqPinned = new TacticalRequest(hdr(8), standardPlayer(new VoxelPos(0, 0, 0), true, 200, 0, 2),
                List.of(pinnedCreeper), List.of(), walled, null, 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var rPinned = TACTICAL.plan(reqPinned);
        assertNotEquals(TacticalActionType.KNOCKBACK_CREEPER, rPinned.actionType(),
                "Planner must NOT hallucinate knockback through solid wall behind creeper");
        assertTrue(rPinned.utility().jointWorstCaseNetDamage() <= 0.5);
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T4: Combined Place-Cover & Evade+Shield

    @Test
    void syntheticT4_placeCoverInSealedAlcove_beatsPureEscapeAndSingleThreat() {
        // [SYNTHETIC] Small sealed 3x1 alcove: walls at x=-1, z=-1, z=+1; creeper at (2.5, 0, 0.5) blocking +X exit!
        // Player at (0,0,0) has NO shield, NO knockback room (wall at x=4), 20 HP creeper, and 2 disposable blocks!
        // Placing a 2-tall cover wall at (1,0..1,0) cuts blast damage from >15 HP down to 0.0 HP!
        var b = new GridBlastWorld.Builder(-3, -2, -3, 10, 6, 7).fillAll(GridBlastWorld.SOLID);
        b.fill(0, 0, 0, 3, 2, 0, GridBlastWorld.AIR);
        var alcove = b.build();

        var creeper = HostileEntity.creeper(30, 2.5, 0.0, 0.5, 20.0, true, false, 14, 18, 0.0);
        var req = new TacticalRequest(hdr(9), standardPlayer(new VoxelPos(0, 0, 0), false, 0, 0, 2),
                List.of(creeper), List.of(), alcove, null, 20,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);

        var rBlast = BLAST_ONLY.plan(req);
        var rTac = TACTICAL.plan(req);
        printComparison("[SYNTHETIC] T4: Sealed Alcove — 1-Block Tactical Cover Placement vs Pure Escape",
                List.of(rBlast, rTac));

        assertTrue(rBlast.utility().jointWorstCaseNetDamage() > 10.0,
                "Pure blast-escape has nowhere to run inside sealed alcove");
        assertEquals(TacticalActionType.PLACE_COVER_AND_HOLD, rTac.actionType());
        assertEquals(new VoxelPos(1, 0, 0), rTac.advisoryPlaceBlock());
        assertEquals(0.0, rTac.utility().jointWorstCaseNetDamage(), 1e-6);
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T5: Blast-Collateral Wipe vs Protected-Structure Veto

    @Test
    void syntheticT5_safeBlastCollateralWipe_vsProtectedStructureHardVeto() {
        // [SYNTHETIC] Lit creeper at (2.5, 0, 0.5) (HP=6 so also killable!), surrounded by 3 zombies at dist ~1.0 from creeper!
        // Player at (0,0,0) has already-raised 200-durability shield.
        var w = openFlatWorld();
        List<HostileEntity> mobs = List.of(
                HostileEntity.creeper(40, 2.5, 0.0, 0.5, 6.0, true, false, 14, 18, 0.0),
                HostileEntity.zombie(41, 3.0, 0.0, 1.0, 18.0, 16, 0.05),
                HostileEntity.zombie(42, 3.0, 0.0, 0.0, 18.0, 16, 0.05),
                HostileEntity.zombie(43, 3.3, 0.0, 0.5, 18.0, 16, 0.05)
        );
        var player = standardPlayer(new VoxelPos(0, 0, 0), true, 200, 5, 0);

        // Case A: Wilderness (no protected structures) -> BAIT_BLAST_COLLATERAL wipes all 3 zombies safely with 0 player damage!
        var reqWild = new TacticalRequest(hdr(10), player, mobs, List.of(), w, null, 20,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var rWild = TACTICAL.plan(reqWild);
        assertEquals(TacticalActionType.BAIT_BLAST_COLLATERAL, rWild.actionType(),
                "In wilderness with safe shield, should leverage creeper blast to eliminate 3 clustered zombies");
        assertEquals(0.0, rWild.utility().jointWorstCaseNetDamage(), 1e-6);
        assertEquals(3, rWild.reward().hostilesEliminatedByBlast());

        // Case B: EXACT SAME mobs, EXCEPT a protected village/chest sits at (4, 0, 0) inside blast destruction radius!
        // Layer 1 Hard Constraint MUST veto BAIT_BLAST_COLLATERAL and instead KILL_CREEPER before detonation!
        var village = new ProtectedZone("village-hall", new VoxelPos(4, 0, 0), 2, 100.0);
        var reqVillage = new TacticalRequest(hdr(11), player, mobs, List.of(village), w, null, 20,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var rVillage = TACTICAL.plan(reqVillage);
        assertNotEquals(TacticalActionType.BAIT_BLAST_COLLATERAL, rVillage.actionType(),
                "Protected structure overlap MUST hard-veto intentional blast collateral bait!");
        assertEquals(TacticalActionType.KILL_CREEPER, rVillage.actionType(),
                "Killing 6-HP creeper saves protected structure from blast destruction");
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T6: Run-Through Zero-Damage Sprint

    @Test
    void syntheticT6_runThroughZeroDamageSprint_beatsFightingOrDetour() {
        // [SYNTHETIC] Player at (0,0,0), desiredGoal at (12, 0, 0) (+X).
        // Two slow zombies flanking at (3, 0, +4.2) and (3, 0, -4.2) (too slow to intercept a 0.27 b/t sprint!),
        // plus a skeleton at (4, 0, +8.0) perpendicular to the sprint lane (arrow dodged laterally!).
        var w = openFlatWorld();
        List<HostileEntity> mobs = List.of(
                HostileEntity.zombie(50, 3.5, 0.0, 4.7, 20, 4, 0.11),
                HostileEntity.zombie(51, 3.5, 0.0, -3.7, 20, 4, 0.11),
                HostileEntity.skeleton(52, 4.5, 0.0, 8.5, 20, 4, 0.08)
        );
        var req = new TacticalRequest(hdr(12), standardPlayer(new VoxelPos(0, 0, 0), true, 200, 0, 0),
                mobs, List.of(), w, new VoxelPos(12, 0, 0), 24,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);

        var rGreedy = SINGLE_GREEDY.plan(req);
        var rTac = TACTICAL.plan(req);
        printComparison("[SYNTHETIC] T6: Run-Through Goal Sprint vs Standing/Shielding",
                List.of(rGreedy, rTac));

        assertEquals(TacticalActionType.RUN_THROUGH, rTac.actionType(),
                "Zero-damage sprint straight past flanking zombies + lateral skeleton arrow should select RUN_THROUGH");
        assertEquals(0.0, rTac.utility().jointWorstCaseNetDamage(), 1e-6);
        assertTrue(rTac.reward().goalProgressBlocks() >= 4.0);
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T7: HUMAN / F8 Absolute Priority

    @Test
    void syntheticT7_humanOrF8PreemptionAlwaysWinsInstantly() {
        var w = openFlatWorld();
        var kin = new PlayerKinematics(new VoxelPos(0, 0, 0), 0.5, 0.0, 0.5, 0, 0, 0, true, true, 3, false);
        var preemptedPlayer = new PlayerCombatState(kin, 4.0, 20.0, 0.0, true, 200, 5, 0, 0.0, 7.0, 12, 0, 3.8, 4, true);
        List<HostileEntity> deadly = List.of(
                HostileEntity.creeper(60, 1.2, 0.0, 0.5, 20, true, true, 0, 4, 0.12),
                HostileEntity.creeper(61, -0.8, 0.0, 0.5, 20, true, true, 0, 4, 0.12)
        );
        var req = new TacticalRequest(hdr(13), preemptedPlayer, deadly, List.of(), w, null, 20,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);

        var r = TACTICAL.plan(req);
        assertEquals(TacticalActionType.YIELD_TO_HUMAN, r.actionType());
        assertEquals(0, r.nodesExpanded());
        assertEquals(0, r.activeHostilesEvaluated());
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T8: K=32 Swarm Scalability & Budget Fallback

    @Test
    void syntheticT8_swarmScalabilityCapAndBudgetExhaustionSafeFallback() {
        var w = openFlatWorld();
        List<HostileEntity> swarm = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            double ang = (2.0 * Math.PI * i) / 32.0;
            double dist = 2.5 + (i % 4) * 1.2;
            double mx = 0.5 + Math.cos(ang) * dist;
            double mz = 0.5 + Math.sin(ang) * dist;
            if (i % 8 == 0) swarm.add(HostileEntity.creeper(100 + i, mx, 0, mz, 20, true, false, 16, 22, 0.10));
            else if (i % 3 == 0) swarm.add(HostileEntity.skeleton(100 + i, mx, 0, mz, 20, 6, 0.08));
            else swarm.add(HostileEntity.zombie(100 + i, mx, 0, mz, 20, 6, 0.11));
        }

        // Normal budget: activeHostilesEvaluated MUST stay capped at <= 12 (no combinatorial blowup!).
        var reqSwarm = new TacticalRequest(hdr(14), standardPlayer(new VoxelPos(0, 0, 0), true, 200, 0, 2),
                swarm, List.of(), w, null, 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var rSwarm = TACTICAL.plan(reqSwarm);
        assertEquals(32, rSwarm.totalHostilesObserved());
        assertEquals(TacticalPhysicsEvaluator.MAX_ACTIVE_THREATS, rSwarm.activeHostilesEvaluated());
        assertTrue(rSwarm.opsConsumed() < 20_000, "K=32 swarm must remain strictly bounded in ops, got " + rSwarm.opsConsumed());

        // Tiny budget (1 ns timeout): MUST return safe fallback cleanly without throwing!
        var tinyBudget = new ComputeBudget(1L, 20, 8);
        var reqTimeout = new TacticalRequest(hdr(15), standardPlayer(new VoxelPos(0, 0, 0), true, 200, 0, 2),
                swarm, List.of(), w, null, 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, tinyBudget);
        var rTimeout = TACTICAL.plan(reqTimeout);
        assertTrue(rTimeout.budgetExhausted());
        assertTrue(rTimeout.fallbackUsed());
        FlightSummary fs = rTimeout.toFlightSummary();
        assertTrue(fs.detail().length() <= FlightSummary.MAX_STRING_LEN);
        assertEquals(10L, fs.controlEpoch());
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T9: 30-Seed Multi-Threat Tournament

    @Test
    void syntheticT9_30SeedMultiThreatAdversarialTournament() {
        Random rng = new Random(20261216L);
        List<TacticalPlanner> planners = List.of(SINGLE_GREEDY, BLAST_ONLY, TACTICAL);

        Map<String, Integer> feasibleCount = new LinkedHashMap<>();
        Map<String, Double> sumWorstDmg = new LinkedHashMap<>();
        Map<String, Double> sumNetScore = new LinkedHashMap<>();
        Map<String, Long> sumOps = new LinkedHashMap<>();
        for (var p : planners) {
            feasibleCount.put(p.name(), 0);
            sumWorstDmg.put(p.name(), 0.0);
            sumNetScore.put(p.name(), 0.0);
            sumOps.put(p.name(), 0L);
        }

        int trials = 30;
        for (int t = 0; t < trials; t++) {
            var wb = openFlatWorld().toBuilder();
            // Scatter 6 random cover pillars
            for (int p = 0; p < 6; p++) {
                int px = rng.nextInt(11) - 5, pz = rng.nextInt(11) - 5;
                if (Math.abs(px) <= 1 && Math.abs(pz) <= 1) continue;
                wb.fill(px, 0, pz, px, 2, pz, GridBlastWorld.SOLID);
            }
            var world = wb.build();

            int numMobs = 2 + rng.nextInt(6); // 2..7 mixed hostiles
            List<HostileEntity> mobs = new ArrayList<>();
            for (int m = 0; m < numMobs; m++) {
                double ang = rng.nextDouble() * 2.0 * Math.PI;
                double dist = 2.0 + rng.nextDouble() * 4.5;
                double mx = 0.5 + Math.cos(ang) * dist;
                double mz = 0.5 + Math.sin(ang) * dist;
                int roll = rng.nextInt(10);
                if (roll < 3) {
                    boolean newly = rng.nextInt(4) == 0;
                    mobs.add(HostileEntity.creeper(200 + m, mx, 0, mz, rng.nextBoolean() ? 6.0 : 20.0,
                            true, newly, 12 + rng.nextInt(8), 18 + rng.nextInt(6), rng.nextBoolean() ? 0.0 : 0.10));
                } else if (roll < 6) {
                    mobs.add(HostileEntity.skeleton(200 + m, mx, 0, mz, 20.0, 3 + rng.nextInt(10), 0.08));
                } else if (roll < 9) {
                    mobs.add(HostileEntity.zombie(200 + m, mx, 0, mz, 20.0, 2 + rng.nextInt(8), 0.11));
                } else {
                    mobs.add(HostileEntity.vindicator(200 + m, mx, 0, mz, 24.0, 4 + rng.nextInt(6), 0.13));
                }
            }
            List<ProtectedZone> zones = rng.nextInt(4) == 0
                    ? List.of(new ProtectedZone("base", new VoxelPos(2, 0, 2), 2, 100.0))
                    : List.of();
            VoxelPos goal = rng.nextBoolean() ? new VoxelPos(10, 0, 0) : null;
            var player = standardPlayer(new VoxelPos(0, 0, 0), rng.nextBoolean(), 120, rng.nextBoolean() ? 5 : 0, rng.nextInt(3));
            var req = new TacticalRequest(hdr(100 + t), player, mobs, zones, world, goal, 22,
                    HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);

            for (var p : planners) {
                var r = p.plan(req);
                if (r.constraints().feasible()) feasibleCount.merge(p.name(), 1, Integer::sum);
                sumWorstDmg.merge(p.name(), r.utility().jointWorstCaseNetDamage(), Double::sum);
                sumNetScore.merge(p.name(), r.netScore(), Double::sum);
                sumOps.merge(p.name(), (long) r.opsConsumed(), Long::sum);
            }
        }

        System.out.println("\n=== [SYNTHETIC] PHASE 3 M3 30-SEED MULTI-THREAT TOURNAMENT (seed=20261216) ===");
        System.out.printf(Locale.ROOT, "%-30s | Feasible | MeanWorstDmg | MeanOps%n", "Planner");
        for (var p : planners) {
            String k = p.name();
            System.out.printf(Locale.ROOT, "%-30s | %2d/%-5d | %12.2f | %7d%n",
                    k, feasibleCount.get(k), trials, sumWorstDmg.get(k) / trials, sumOps.get(k) / trials);
        }

        assertTrue(sumWorstDmg.get(TACTICAL.name()) < sumWorstDmg.get(SINGLE_GREEDY.name()),
                "Joint tactical planner must achieve strictly lower mean joint damage than single-threat greedy");
        assertTrue(sumWorstDmg.get(TACTICAL.name()) < sumWorstDmg.get(BLAST_ONLY.name()),
                "Joint tactical planner must achieve strictly lower mean joint damage than blast-only escape");
        assertTrue(feasibleCount.get(TACTICAL.name()) >= feasibleCount.get(SINGLE_GREEDY.name()));
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T10: T9 Trial-10 Forensic Proof

    @Test
    void syntheticT10_t9FatalSeedForensicProof_deathIsMathematicallyInevitable() {
        // Reproduces exact trial t=10 from T9 (seed=20261216L): no shield, 1 cover block,
        // newlyObservedLit Creeper #205 (effMin=0, 15.86 HP unavoidable at t=0) + Creeper #202 + Zombie #200 + Skeleton #201 + Vindicator #203.
        Random rng = new Random(20261216L);
        TacticalRequest trial10 = null;
        for (int t = 0; t <= 10; t++) {
            var wb = openFlatWorld().toBuilder();
            for (int p = 0; p < 6; p++) {
                int px = rng.nextInt(11) - 5, pz = rng.nextInt(11) - 5;
                if (Math.abs(px) <= 1 && Math.abs(pz) <= 1) continue;
                wb.fill(px, 0, pz, px, 2, pz, GridBlastWorld.SOLID);
            }
            var world = wb.build();
            int numMobs = 2 + rng.nextInt(6);
            List<HostileEntity> mobs = new ArrayList<>();
            for (int m = 0; m < numMobs; m++) {
                double ang = rng.nextDouble() * 2.0 * Math.PI;
                double dist = 2.0 + rng.nextDouble() * 4.5;
                double mx = 0.5 + Math.cos(ang) * dist, mz = 0.5 + Math.sin(ang) * dist;
                int roll = rng.nextInt(10);
                if (roll < 3) {
                    boolean newly = rng.nextInt(4) == 0;
                    mobs.add(HostileEntity.creeper(200 + m, mx, 0, mz, rng.nextBoolean() ? 6.0 : 20.0,
                            true, newly, 12 + rng.nextInt(8), 18 + rng.nextInt(6), rng.nextBoolean() ? 0.0 : 0.10));
                } else if (roll < 6) {
                    mobs.add(HostileEntity.skeleton(200 + m, mx, 0, mz, 20.0, 3 + rng.nextInt(10), 0.08));
                } else if (roll < 9) {
                    mobs.add(HostileEntity.zombie(200 + m, mx, 0, mz, 20.0, 2 + rng.nextInt(8), 0.11));
                } else {
                    mobs.add(HostileEntity.vindicator(200 + m, mx, 0, mz, 24.0, 4 + rng.nextInt(6), 0.13));
                }
            }
            List<ProtectedZone> zones = rng.nextInt(4) == 0
                    ? List.of(new ProtectedZone("base", new VoxelPos(2, 0, 2), 2, 100.0))
                    : List.of();
            VoxelPos goal = rng.nextBoolean() ? new VoxelPos(10, 0, 0) : null;
            var player = standardPlayer(new VoxelPos(0, 0, 0), rng.nextBoolean(), 120, rng.nextBoolean() ? 5 : 0, rng.nextInt(3));
            trial10 = new TacticalRequest(hdr(100 + t), player, mobs, zones, world, goal, 22,
                    HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        }

        // Exhaustive BFS over ALL reachable cells within 22 ticks proves 0 survivable (<18.0 HP) cells exist!
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
        record BfsNode(VoxelPos pos, double sy, int tick, List<VoxelPos> path, double[] sArr, int[] tArr) {}
        Queue<BfsNode> q = new ArrayDeque<>();
        Map<Long, Integer> bestT = new HashMap<>();
        q.add(new BfsNode(new VoxelPos(0, 0, 0), 0.0, 0, List.of(), new double[0], new int[0]));
        bestT.put(new VoxelPos(0, 0, 0).pack(), 0);
        int survivableCells = 0;
        double globalMinWorst = Double.POSITIVE_INFINITY;
        var tr = new ComputeBudget.Tracker(new ComputeBudget(200_000_000L, 2_000_000, 100_000));
        while (!q.isEmpty()) {
            var cur = q.poll();
            if (!cur.path().isEmpty()) {
                var u = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                        trial10, trial10.hostiles(), List.of(), 0.0, trial10.world(),
                        cur.path(), cur.sArr(), cur.tArr(), false, 0, Double.NaN,
                        -1, -1, 0, 0, false, 0.20, 0.0, tr, null);
                if (u.jointWorstCaseNetDamage() < 18.0) survivableCells++;
                if (u.jointWorstCaseNetDamage() < globalMinWorst) globalMinWorst = u.jointWorstCaseNetDamage();
            }
            for (int[] d : dirs) {
                var mv = dev.mcaicore.research.blast.MinecraftBlastPhysics.evaluateMove(
                        cur.pos(), cur.sy(), cur.pos().x() + d[0], cur.pos().y(), cur.pos().z() + d[1],
                        cur.tick() == 0, false, trial10.player().kinematics(), trial10.world());
                if (mv == null) continue;
                int nt = cur.tick() + mv.tickCost();
                if (nt > 22 || bestT.getOrDefault(mv.toCell().pack(), 999) <= nt) continue;
                bestT.put(mv.toCell().pack(), nt);
                var np = new ArrayList<>(cur.path()); np.add(mv.toCell());
                var ns = Arrays.copyOf(cur.sArr(), cur.sArr().length + 1); ns[ns.length - 1] = mv.toSurfaceY();
                var ntA = Arrays.copyOf(cur.tArr(), cur.tArr().length + 1); ntA[ntA.length - 1] = nt;
                q.add(new BfsNode(mv.toCell(), mv.toSurfaceY(), nt, np, ns, ntA));
            }
        }

        var rTac = TACTICAL.plan(trial10);
        var rGreedy = SINGLE_GREEDY.plan(trial10);
        var rBlast = BLAST_ONLY.plan(trial10);

        assertEquals(0, survivableCells, "Exhaustive BFS over all 84 reachable cells proves death is inevitable in T9 trial 10");
        assertTrue(globalMinWorst > 20.0, "Global minimax optimum exceeds 20 HP (" + globalMinWorst + ")");
        assertEquals(globalMinWorst, rTac.utility().jointWorstCaseNetDamage(), 0.25,
                "TacticalSurvivalPlanner must achieve the exact global minimax optimum on fatal T9 trial 10");
        assertTrue(rTac.utility().jointWorstCaseNetDamage() < rGreedy.utility().jointWorstCaseNetDamage());
        assertTrue(rTac.utility().jointWorstCaseNetDamage() < rBlast.utility().jointWorstCaseNetDamage());
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T11: Overflow Threats Beyond K_eff = 12

    @Test
    void syntheticT11_overflowThreatsBeyondK12NeverDisappear() {
        // [SYNTHETIC] K=16: 12 high-urgency mobs clustered on -X (taking all 12 active slots),
        // while 4 excluded overflow mobs (zombies & a vindicator at +3.5..+4.5 on +X!) guard the naive +X retreat!
        var w = openFlatWorld();
        List<HostileEntity> mobs = new ArrayList<>();
        // 12 highest-urgency threats on -X (2 lit creepers + 10 very close zombies at dist ~1.4..1.8 -> urgency > 27)
        mobs.add(HostileEntity.creeper(1, -2.2, 0, 0.5, 20, true, false, 16, 20, 0.08));
        mobs.add(HostileEntity.creeper(2, -2.4, 0, 1.0, 20, true, false, 16, 20, 0.08));
        for (int i = 0; i < 10; i++) {
            mobs.add(HostileEntity.zombie(10 + i, -0.9 - (i % 2) * 0.25, 0, 0.1 + (i % 5) * 0.2, 20, 4, 0.10));
        }
        // 4 lower-urgency (farther at x=+4.2..+4.6, urgency <= 24) overflow threats sitting directly on +X retreat lane!
        mobs.add(HostileEntity.vindicator(50, 4.4, 0, 0.5, 24, 2, 0.14));
        mobs.add(HostileEntity.zombie(51, 4.1, 0, 0.0, 20, 2, 0.12));
        mobs.add(HostileEntity.zombie(52, 4.1, 0, 1.0, 20, 2, 0.12));
        mobs.add(HostileEntity.zombie(53, 4.6, 0, 0.5, 20, 2, 0.12));

        var filtered = TacticalPhysicsEvaluator.filterActiveThreats(mobs, 0.5, 0.0, 0.5, 22);
        assertEquals(12, filtered.active().size());
        assertEquals(4, filtered.overflowThreats().size());

        // Spatial discrimination: retreating straight EAST (+3, 0, 0) into the 4 excluded mobs MUST incur massive overflow risk!
        double dmgIntoOverflow = TacticalPhysicsEvaluator.evaluateOverflowEnvelope(
                filtered.overflowThreats(), 0.5, 0.0, 0.5, 3.5, 0.0, 0.5, 12, 22, 0, 2, 0.80, 0.0);
        double dmgAwayNorth = TacticalPhysicsEvaluator.evaluateOverflowEnvelope(
                filtered.overflowThreats(), 0.5, 0.0, 0.5, 0.5, 0.0, -5.5, 16, 22, 0, 2, 0.80, 0.0);
        assertTrue(dmgIntoOverflow > 15.0,
                "Running directly into 4 excluded overflow mobs must incur >15 HP conservative damage, got " + dmgIntoOverflow);
        assertEquals(0.0, dmgAwayNorth, 1e-6,
                "Escaping perpendicular (North) away from overflow mobs reduces overflow envelope to 0.0 HP");

        var req = new TacticalRequest(hdr(210), standardPlayer(new VoxelPos(0, 0, 0), false, 0, 0, 0),
                mobs, List.of(), w, null, 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var r = TACTICAL.plan(req);
        assertEquals(16, r.totalHostilesObserved());
        assertEquals(12, r.activeHostilesEvaluated());
        // Planner must NOT end directly on top of the +X overflow ambush at (x >= 3, |z| <= 1)!
        if (!r.advisoryWaypoints().isEmpty()) {
            VoxelPos end = r.advisoryWaypoints().getLast();
            assertFalse(end.x() >= 3 && Math.abs(end.z()) <= 1,
                    "Overflow envelope must prevent escaping straight into the 4 excluded +X mobs, ended at " + end);
        }
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T12: K = 2, 4, 8, 16, 32 Diverse Matrix

    @Test
    void syntheticT12_scalingK2_4_8_16_32_multiDirectionFragileShieldKnockbackRunThrough() {
        var planner = new TacticalSurvivalPlanner();

        // 1. K = 2: Simultaneous OPPOSITE-DIRECTION blasts (+X and -X, 180 deg apart -> single shield CANNOT block both!).
        var wOpen = openFlatWorld();
        List<HostileEntity> k2Opp = List.of(
                HostileEntity.creeper(1, 2.5, 0, 0.5, 20, true, false, 14, 18, 0.0),
                HostileEntity.creeper(2, -1.5, 0, 0.5, 20, true, false, 14, 18, 0.0)
        );
        var rK2 = planner.plan(new TacticalRequest(hdr(220),
                standardPlayer(new VoxelPos(0, 0, 0), true, 200, 5, 2), k2Opp, List.of(), wOpen, null, 20,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET));
        assertNotEquals(TacticalActionType.SHIELD_HOLD, rK2.actionType(),
                "180-deg opposite creepers cannot be blocked simultaneously by SHIELD_HOLD; must evade or combine!");
        assertTrue(rK2.constraints().feasible(), "K=2 opposite blasts must find a survivable maneuver");

        // 2. K = 4: Fragile shield (durability = 10) vs Creeper + Vindicator + 2 Skeletons.
        List<HostileEntity> k4Fragile = List.of(
                HostileEntity.creeper(10, 2.5, 0, 0.5, 20, true, false, 14, 18, 0.05),
                HostileEntity.vindicator(11, 2.0, 0, 1.5, 24, 4, 0.12),
                HostileEntity.skeleton(12, -5.0, 0, 2.0, 20, 6, 0.08),
                HostileEntity.skeleton(13, -5.0, 0, -2.0, 20, 6, 0.08)
        );
        var rK4 = planner.plan(new TacticalRequest(hdr(221),
                standardPlayer(new VoxelPos(0, 0, 0), true, 10, 5, 2), k4Fragile, List.of(), wOpen, null, 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET));
        assertTrue(rK4.constraints().feasible(), "K=4 fragile-shield crossfire must find survivable action");
        assertTrue(rK4.utility().jointWorstCaseNetDamage() < SINGLE_GREEDY.plan(new TacticalRequest(hdr(221),
                standardPlayer(new VoxelPos(0, 0, 0), true, 10, 5, 2), k4Fragile, List.of(), wOpen, null, 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET))
                .utility().jointWorstCaseNetDamage() + 0.5);

        // 3. K = 8: Obstacle alley + knockbackable creeper + flanking skeletons/zombies.
        var wAlley = openFlatWorld().toBuilder()
                .fill(-2, 0, -2, -2, 2, 2, GridBlastWorld.SOLID)
                .fill(2, 0, 2, 2, 2, 3, GridBlastWorld.SOLID)
                .build();
        List<HostileEntity> k8 = new ArrayList<>();
        k8.add(HostileEntity.creeper(20, 3.2, 0, 0.5, 20, true, false, 16, 20, 0.08));
        k8.add(HostileEntity.creeper(21, 0.5, 0, -3.5, 20, true, false, 16, 20, 0.08));
        for (int i = 0; i < 6; i++) {
            double ang = (Math.PI * i) / 3.0;
            k8.add(i % 2 == 0
                    ? HostileEntity.skeleton(22 + i, 0.5 + Math.cos(ang) * 6.0, 0, 0.5 + Math.sin(ang) * 6.0, 20, 8, 0.08)
                    : HostileEntity.zombie(22 + i, 0.5 + Math.cos(ang) * 4.5, 0, 0.5 + Math.sin(ang) * 4.5, 20, 8, 0.10));
        }
        var rK8 = planner.plan(new TacticalRequest(hdr(222),
                standardPlayer(new VoxelPos(0, 0, 0), true, 120, 0, 2), k8, List.of(), wAlley, new VoxelPos(10, 0, 0), 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET));
        assertEquals(8, rK8.totalHostilesObserved());
        assertTrue(rK8.constraints().feasible());

        // 4. K = 16: Flanking horde (all 16 inside maxReach so active=12, overflow=4) with open +X RUN_THROUGH lane!
        List<HostileEntity> k16 = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            double x = 1.0 + (i % 4) * 0.9;
            double z = (i < 8 ? 4.6 : -3.8) + (i % 2) * 0.4;
            k16.add(i % 4 == 0
                    ? HostileEntity.skeleton(40 + i, x, 0, z + (i < 8 ? 3.2 : -3.2), 20, 5, 0.08)
                    : HostileEntity.zombie(40 + i, x, 0, z, 20, 5, 0.10));
        }
        var rK16 = planner.plan(new TacticalRequest(hdr(223),
                standardPlayer(new VoxelPos(0, 0, 0), true, 120, 0, 0), k16, List.of(), wOpen, new VoxelPos(12, 0, 0), 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET));
        assertEquals(16, rK16.totalHostilesObserved());
        assertEquals(12, rK16.activeHostilesEvaluated());
        assertEquals(TacticalActionType.RUN_THROUGH, rK16.actionType(),
                "K=16 flanking corridor with clear +X lane should pick zero-damage RUN_THROUGH");
        assertEquals(0.0, rK16.utility().jointWorstCaseNetDamage(), 1e-6);

        // 5. K = 32: Full 4-quadrant multi-creeper swarm + obstacles under 0.85 ms blast sub-budget.
        List<HostileEntity> k32 = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            double ang = (2.0 * Math.PI * i) / 32.0;
            double dist = 2.5 + (i % 4) * 1.2;
            double mx = 0.5 + Math.cos(ang) * dist, mz = 0.5 + Math.sin(ang) * dist;
            if (i % 8 == 0) k32.add(HostileEntity.creeper(100 + i, mx, 0, mz, 20, true, false, 16, 22, 0.10));
            else if (i % 3 == 0) k32.add(HostileEntity.skeleton(100 + i, mx, 0, mz, 20, 5, 0.08));
            else k32.add(HostileEntity.zombie(100 + i, mx, 0, mz, 20, 5, 0.11));
        }
        var rK32 = planner.plan(new TacticalRequest(hdr(224),
                standardPlayer(new VoxelPos(0, 0, 0), true, 200, 0, 2), k32, List.of(), wAlley, new VoxelPos(10, 0, 0), 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT,
                new ComputeBudget(5_000_000L, 60_000, 512)));
        assertEquals(32, rK32.totalHostilesObserved());
        assertEquals(12, rK32.activeHostilesEvaluated());
        assertNotNull(rK32.actionType());
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T13: Post-Blast Crater Destroys Cover Before 2nd Explosion

    @Test
    void syntheticT13_postBlastCraterDestroysCoverBeforeSecondExplosion_andCrossTickCacheSafety() {
        // [SYNTHETIC] Player at (0,0,0), thin 1-block cover wall at x=1 (y=0..2, z=-1..1).
        // Creeper #1 at (2.5, 0, 0.5) explodes FIRST at fuse [6, 8]; Creeper #2 at (3.0, 0, 0.5) explodes SECOND at fuse [16, 18]!
        List<HostileEntity> seqBlasts = List.of(
                HostileEntity.creeper(70, 2.5, 0, 0.5, 20, true, false, 8, 10, 0.0),
                HostileEntity.creeper(71, 3.0, 0, 0.5, 20, true, false, 18, 20, 0.0)
        );
        var noShieldPlayer = standardPlayer(new VoxelPos(0, 0, 0), false, 0, 0, 0);
        var tracker = new ComputeBudget.Tracker(TEST_BUDGET);

        // Case A: Destructible SOLID wall at x=1 -> Creeper #1 is blocked (0 HP) BUT destroys wall -> Creeper #2 penetrates (>15 HP)!
        var destructibleWorld = openFlatWorld().toBuilder()
                .fill(1, 0, -1, 1, 2, 1, GridBlastWorld.SOLID)
                .build();
        var reqDestr = new TacticalRequest(hdr(230), noShieldPlayer, seqBlasts, List.of(), destructibleWorld, null, 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var uHoldDestr = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                reqDestr, seqBlasts, List.of(), 0.0, destructibleWorld, List.of(), new double[0], new int[0],
                false, 0, Double.NaN, -1, -1, 0, 0, false, 0.0, 0.0, tracker, null);
        assertTrue(uHoldDestr.blastDamageComponent() > 12.0,
                "First explosion MUST crater destructible SOLID wall so second explosion deals >12 HP, got "
                        + uHoldDestr.blastDamageComponent());

        // Tactical planner MUST NOT naively HOLD_SAFE behind the doomed destructible wall; it must EVADE!
        var planner = new TacticalSurvivalPlanner();
        var rDestr = planner.plan(reqDestr);
        assertNotEquals(TacticalActionType.HOLD_SAFE, rDestr.actionType(),
                "Planner must detect cover destruction by 1st blast and NOT stand behind doomed wall!");
        assertTrue(rDestr.utility().jointWorstCaseNetDamage() < uHoldDestr.jointWorstCaseNetDamage(),
                "Evading away from cratered cover must reduce damage vs trusting destroyed wall");

        // Case B: Blast-resistant OBSIDIAN wall at x=1 -> survives 1st blast -> 2nd blast is ALSO blocked (0.0 HP)!
        var obsidianWorld = openFlatWorld().toBuilder()
                .fill(1, 0, -1, 1, 2, 1, GridBlastWorld.OBSIDIAN)
                .build();
        var reqObs = new TacticalRequest(hdr(231), noShieldPlayer, seqBlasts, List.of(), obsidianWorld, null, 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET);
        var uHoldObs = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                reqObs, seqBlasts, List.of(), 0.0, obsidianWorld, List.of(), new double[0], new int[0],
                false, 0, Double.NaN, -1, -1, 0, 0, false, 0.0, 0.0, tracker, null);
        assertEquals(0.0, uHoldObs.blastDamageComponent(), 1e-6,
                "Blast-resistant OBSIDIAN wall must survive 1st explosion and block 2nd explosion completely");

        // Case C: Safe cross-tick BlastVisibilityCache reuse + instant boxGeometryHash invalidation when wall is destroyed!
        planner.clearCache();
        var singleCreeper = List.of(HostileEntity.creeper(72, 2.5, 0, 0.5, 20, true, false, 16, 20, 0.0));
        // Tick 1 (rev 300): wall intact -> caches 0.0 exposure
        var rTick1 = planner.plan(new TacticalRequest(hdr(300), noShieldPlayer, singleCreeper, List.of(),
                destructibleWorld, null, 20, HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET));
        assertEquals(0.0, rTick1.utility().blastDamageComponent(), 1e-6);
        long hitsBefore = planner.visibilityCache().crossTickHits();

        // Tick 2 (rev 301): SAME world geometry -> safe cross-tick cache hits increment!
        var rTick2 = planner.plan(new TacticalRequest(hdr(301), noShieldPlayer, singleCreeper, List.of(),
                destructibleWorld, null, 20, HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET));
        assertEquals(0.0, rTick2.utility().blastDamageComponent(), 1e-6);
        assertTrue(planner.visibilityCache().crossTickHits() > hitsBefore,
                "Unchanged geometry across snapshotRevision bump must produce verified cross-tick cache hits");

        // Tick 3 (rev 302): Wall REMOVED (post-crater geometry!) -> boxGeometryHash MUST invalidate immediately!
        var brokenWorld = openFlatWorld();
        var uBroken = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                new TacticalRequest(hdr(302), noShieldPlayer, singleCreeper, List.of(), brokenWorld, null, 20,
                        HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, TEST_BUDGET),
                singleCreeper, List.of(), 0.0, brokenWorld, List.of(), new double[0], new int[0],
                false, 0, Double.NaN, -1, -1, 0, 0, false, 0.0, 0.0, tracker, planner.visibilityCache());
        assertTrue(uBroken.blastDamageComponent() > 15.0,
                "Destroying wall between ticks MUST invalidate cross-tick cache via boxGeometryHash!");
        assertTrue(planner.visibilityCache().hashInvalidations() > 0);
    }

    // ------------------------------------------------------------------ [SYNTHETIC] T14: Controlled Hard Budget Exhaustion & 0.85 ms Blast Sub-Budget

    @Test
    void syntheticT14_controlledHardBudgetExhaustionAndBlastSubBudgetSafeFallback() {
        var w = openFlatWorld().toBuilder()
                .fill(-3, 0, -2, -3, 2, -2, GridBlastWorld.SOLID)
                .fill(2, 0, 2, 2, 2, 3, GridBlastWorld.SOLID)
                .build();
        List<HostileEntity> swarm = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            double ang = (2.0 * Math.PI * i) / 32.0;
            double dist = 2.5 + (i % 4) * 1.2;
            double mx = 0.5 + Math.cos(ang) * dist, mz = 0.5 + Math.sin(ang) * dist;
            if (i % 8 == 0) swarm.add(HostileEntity.creeper(100 + i, mx, 0, mz, 20, true, false, 16, 22, 0.10));
            else if (i % 3 == 0) swarm.add(HostileEntity.skeleton(100 + i, mx, 0, mz, 20, 5, 0.08));
            else swarm.add(HostileEntity.zombie(100 + i, mx, 0, mz, 20, 5, 0.11));
        }

        var planner = new TacticalSurvivalPlanner();
        // Warm up JIT slightly
        for (int i = 0; i < 15; i++) {
            planner.clearCache();
            planner.plan(new TacticalRequest(hdr(400 + i), standardPlayer(new VoxelPos(0, 0, 0), true, 200, 0, 2),
                    swarm, List.of(), w, new VoxelPos(10, 0, 0), 22,
                    HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT,
                    new ComputeBudget(1_500_000L, 40_000, 512)));
        }

        // Exercise controlled exhaustion at escalating hard deadlines: 1 ns, 80 us, 300 us, 1500 us
        long[] hardDeadlinesNs = {1L, 80_000L, 300_000L, 1_500_000L};
        for (long dl : hardDeadlinesNs) {
            planner.clearCache();
            var req = new TacticalRequest(hdr(500), standardPlayer(new VoxelPos(0, 0, 0), true, 200, 0, 2),
                    swarm, List.of(), w, new VoxelPos(10, 0, 0), 22,
                    HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT,
                    new ComputeBudget(dl, 40_000, 512));
            var r = planner.plan(req);
            assertNotNull(r.actionType());
            FlightSummary fs = r.toFlightSummary();
            assertTrue(fs.detail().length() <= FlightSummary.MAX_STRING_LEN);
            if (dl <= 80_000L) {
                assertTrue(r.budgetExhausted(), "Hard deadline " + dl + " ns must trigger controlled budget exhaustion");
                assertTrue(r.fallbackUsed(), "Controlled exhaustion must explicitly set fallbackUsed=true");
            }
            // Verify blastEscapeCore respected sub-budget ceiling cleanly (even under 1.5 ms full run, never stalls > 1.3 ms)
            assertTrue(planner.lastBlastCoreNanos() < 1_500_000L,
                    "blastEscapeCore sub-budget runaway: " + planner.lastBlastCoreNanos() + " ns");
        }
    }

    private static void printComparison(String title, List<TacticalPlanResult> results) {
        System.out.println("\n--- " + title + " ---");
        System.out.printf(Locale.ROOT, "%-30s | %-22s | Feas | Worst | Blast | Melee | Rngd | Rew  | Ops%n",
                "Planner", "Action");
        for (var r : results) {
            var u = r.utility();
            System.out.printf(Locale.ROOT, "%-30s | %-22s | %-4s | %5.1f | %5.1f | %5.1f | %4.1f | %4.1f | %5d%n",
                    r.algorithm(), r.actionType(), r.constraints().feasible(),
                    u.jointWorstCaseNetDamage(), u.blastDamageComponent(), u.meleeDamageComponent(),
                    u.rangedDamageComponent(), r.reward().totalReward(), r.opsConsumed());
        }
    }
}
