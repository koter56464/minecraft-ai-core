package dev.mcaicore.research.baritone;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcaicore.research.baritone.BaritoneProfile.PlayerInventoryState;
import dev.mcaicore.research.baritone.BaritoneReachabilityContracts.*;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.FlightSummary;
import dev.mcaicore.research.common.SnapshotHeader;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.reachability.LocalReachabilityCertifier;
import dev.mcaicore.research.reachability.ReachabilityContracts.*;
import dev.mcaicore.research.reachability.ReachabilityWorldView.ToolTier;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Phase 3 M2 Adversarial Test Suite (B1-B9) for {@link BaritoneCompatibleReachabilityCertifier}.
 *
 * <p>All fixtures are explicitly synthetic ([SYNTHETIC]). Verifies:
 * <ul>
 *   <li>Faithful Baritone movement semantics (parkour + sprint/hunger gate, swimming + water-fall,
 *       bounded break/downward/stair-dig + tool/protection/strictLiquidCheck, bounded pillar/bridge).</li>
 *   <li>Sound Over-Approximation Gate (Theorem M2-P3): ZERO false UNREACHABLE under unmodeled blocks
 *       (doors, ladders, vines, trapdoors), unmodeled exotic Baritone settings (water bucket fall,
 *       parkourPlace, assumeStep, assumeWalkOnWater), mutation-budget caps, unloaded seams, stale
 *       snapshots, or budget exhaustion.</li>
 *   <li>Direct comparison against Phase 2.1 {@link LocalReachabilityCertifier} proving elimination of
 *       model-incompleteness false UNREACHABLE verdicts across a 30-episode [SYNTHETIC] tournament.</li>
 * </ul>
 */
class BaritoneReachabilityAdversarialTest {

    private static SnapshotHeader freshHeader(long rev) {
        return new SnapshotHeader("p3-m2-test", rev, 1L, 1000L + rev, 0);
    }

    private static ComputeBudget defaultBudget() {
        return new ComputeBudget(25_000_000L, 60_000, 1024);
    }

    private static BaritoneReachabilityRequest req(
            BaritoneWorldView world, VoxelPos start, VoxelPos goal,
            BaritoneProfile prof, PlayerInventoryState inv, int radius, int maxBreaks, int maxPlaces) {
        return new BaritoneReachabilityRequest(
                freshHeader(1L), start, new TargetSpec(goal, 0, 0),
                prof, inv, world, radius, maxBreaks, maxPlaces, defaultBudget(), 4);
    }

    /**
     * [SYNTHETIC] B1: Baritone Parkour + Sprint + Hunger Gate (foodLevel >= 7) + Parkour Ascend.
     * Note convention: gap of G empty blocks => takeoff to landing distance dist = G + 1.
     */
    @Test
    void b1_parkourSprintHungerAndAscendGate() {
        // 3-block air gap (x=1,2,3 open void over lava; takeoff x=0, landing x=4 => dist=4, requires sprint!).
        var b = new GridBaritoneWorld.Builder(-2, -3, -2, 10, 8, 5);
        b.fill(-2, -2, -2, 7, -2, 2, GridBaritoneWorld.LAVA_HAZARD);
        // Sealed start island (1x1 at x=0, z=0) & landing island (x=4, z=0)
        b.set(0, -1, 0, GridBaritoneWorld.STONE);
        b.set(4, -1, 0, GridBaritoneWorld.STONE);
        GridBaritoneWorld gap3World = b.build();

        var cert = new BaritoneCompatibleReachabilityCertifier();
        var fullHunger = new PlayerInventoryState(ToolTier.WOOD, 0, false, 20);
        var lowHunger = new PlayerInventoryState(ToolTier.WOOD, 0, false, 6); // foodLevel < 7 => CANNOT sprint!

        // 1. C4_SAFE_REVERSIBLE (allowParkour=false) => genuinely UNREACHABLE!
        var rNoParkour = cert.analyze(req(gap3World, new VoxelPos(0, 0, 0), new VoxelPos(4, 0, 0),
                BaritoneProfile.C4_SAFE_REVERSIBLE, fullHunger, 6, 0, 0));
        assertEquals(ReachabilityVerdict.UNREACHABLE, rNoParkour.verdict());

        // 2. allowParkour=true, allowSprint=true, BUT foodLevel=6 (< 7) => sprint physically disabled => max dist=2 => UNREACHABLE!
        var rHungry = cert.analyze(req(gap3World, new VoxelPos(0, 0, 0), new VoxelPos(4, 0, 0),
                BaritoneProfile.BARITONE_PARKOUR_SWIM, lowHunger, 6, 0, 0));
        assertEquals(ReachabilityVerdict.UNREACHABLE, rHungry.verdict(),
                "With foodLevel=6 (<7), Minecraft sprint is disabled so 3-block gap (dist=4) is UNREACHABLE");

        // 3. allowParkour=true, allowSprint=true, foodLevel=20 => REACHABLE via PARKOUR_JUMP!
        var rSprint = cert.analyze(req(gap3World, new VoxelPos(0, 0, 0), new VoxelPos(4, 0, 0),
                BaritoneProfile.BARITONE_PARKOUR_SWIM, fullHunger, 6, 0, 0));
        assertEquals(ReachabilityVerdict.REACHABLE, rSprint.verdict());
        assertTrue(rSprint.witnessPath().stream().anyMatch(s -> s.moveKind() == MoveKind.PARKOUR_JUMP),
                "Expected PARKOUR_JUMP in witnessPath: " + rSprint.witnessPath());

        // 4. Parkour +1 ascend across 2-block gap (dist=3, landing at (3, 1, 0)).
        var bAsc = new GridBaritoneWorld.Builder(-2, -3, -2, 10, 8, 5);
        bAsc.fill(-2, -2, -2, 7, -2, 2, GridBaritoneWorld.LAVA_HAZARD);
        bAsc.set(0, -1, 0, GridBaritoneWorld.STONE);
        bAsc.set(3, 0, 0, GridBaritoneWorld.STONE); // stands at (3, 1, 0)
        var rAsc = cert.analyze(req(bAsc.build(), new VoxelPos(0, 0, 0), new VoxelPos(3, 1, 0),
                BaritoneProfile.BARITONE_PARKOUR_SWIM, fullHunger, 6, 0, 0));
        assertEquals(ReachabilityVerdict.REACHABLE, rAsc.verdict());
        assertTrue(rAsc.witnessPath().stream().anyMatch(s -> s.moveKind() == MoveKind.PARKOUR_ASCEND));

        // 5. 4-block empty chasm (dist=5, landing at x=5) => beyond Baritone's maxDist=4 => UNREACHABLE!
        var bChasm = new GridBaritoneWorld.Builder(-2, -3, -2, 10, 8, 5);
        bChasm.fill(-2, -2, -2, 7, -2, 2, GridBaritoneWorld.LAVA_HAZARD);
        bChasm.set(0, -1, 0, GridBaritoneWorld.STONE);
        bChasm.set(5, -1, 0, GridBaritoneWorld.STONE);
        var rChasm = cert.analyze(req(bChasm.build(), new VoxelPos(0, 0, 0), new VoxelPos(5, 0, 0),
                BaritoneProfile.BARITONE_PARKOUR_SWIM, fullHunger, 7, 0, 0));
        assertEquals(ReachabilityVerdict.UNREACHABLE, rChasm.verdict());
    }

    /**
     * [SYNTHETIC] B2: Swimming, Vertical Swim-Up, Shore Exit & Deep Water Fall-Cancellation.
     */
    @Test
    void b2_swimmingAndDeepWaterFallCancellation() {
        // Ledge at (0, 6, 0), 6-block sheer drop into 2-block-deep water pool at y=0..1, swim across x=1..3, exit to shore at (4, 1, 0).
        var b = new GridBaritoneWorld.Builder(-2, -2, -2, 9, 12, 5);
        b.fill(-2, -1, -2, 6, -1, 2, GridBaritoneWorld.BEDROCK);
        // Ledge column at x=0, z=0 up to y=5 (standing at y=6), surrounded by bedrock barriers on non-water sides
        b.set(0, 5, 0, GridBaritoneWorld.STONE);
        // Water pool at x=1..3, y=0..1, z=0
        b.fill(1, 0, 0, 3, 1, 0, GridBaritoneWorld.WATER_LIQUID);
        // Shore platform at x=4, y=0 (standing surface y=1)
        b.set(4, 0, 0, GridBaritoneWorld.STONE);
        // Keep floor under ledge and around pool closed with lava/walls so only water drop works
        b.fill(-1, 0, -1, 5, 0, -1, GridBaritoneWorld.BEDROCK);
        b.fill(-1, 0, 1, 5, 0, 1, GridBaritoneWorld.BEDROCK);
        b.set(0, 0, 0, GridBaritoneWorld.BEDROCK);
        GridBaritoneWorld waterWorld = b.build();

        var cert = new BaritoneCompatibleReachabilityCertifier();
        var inv = new PlayerInventoryState(ToolTier.NONE, 0, false, 20);

        // allowSwimming=false (C4_SAFE_NONREVERSIBLE: maxFall=3, no swim) => 6-block drop is UNREACHABLE!
        var rNoSwim = cert.analyze(req(waterWorld, new VoxelPos(0, 6, 0), new VoxelPos(4, 1, 0),
                BaritoneProfile.C4_SAFE_NONREVERSIBLE, inv, 10, 0, 0));
        assertEquals(ReachabilityVerdict.UNREACHABLE, rNoSwim.verdict());

        // allowSwimming=true => WATER_FALL into pool, SWIM_MOVE, SWIM_EXIT onto shore => REACHABLE!
        var rSwim = cert.analyze(req(waterWorld, new VoxelPos(0, 6, 0), new VoxelPos(4, 1, 0),
                BaritoneProfile.BARITONE_PARKOUR_SWIM, inv, 10, 0, 0));
        assertEquals(ReachabilityVerdict.REACHABLE, rSwim.verdict(), "Expected REACHABLE via water-fall + swim: " + rSwim);
        assertTrue(rSwim.witnessPath().stream().anyMatch(s -> s.moveKind() == MoveKind.WATER_FALL));
        assertTrue(rSwim.witnessPath().stream().anyMatch(s -> s.moveKind() == MoveKind.SWIM_EXIT));
    }

    /**
     * [SYNTHETIC] B3: Bounded Block Breaking (ToolTier, Protection, strictLiquidCheck, allowDownward & Mutation Cap -> UNKNOWN).
     */
    @Test
    void b3_boundedBreakingToolProtectionFluidAndMutationCap() {
        // Sealed bedrock box (-1..1, 0..1, -1..1) with ONE wall face at x=2 separating player (0,0,0) from goal (3,0,0).
        var b = new GridBaritoneWorld.Builder(-3, -3, -3, 10, 8, 7);
        b.fill(-3, -2, -3, 6, -1, 3, GridBaritoneWorld.BEDROCK);
        b.fill(-2, 0, -2, 5, 3, 2, GridBaritoneWorld.BEDROCK);
        b.fill(-1, 0, -1, 1, 1, 1, GridBaritoneWorld.AIR); // room
        b.fill(3, 0, 0, 4, 1, 0, GridBaritoneWorld.AIR);   // goal alcove
        GridBaritoneWorld base = b.build();

        var cert = new BaritoneCompatibleReachabilityCertifier();
        var woodPick = new PlayerInventoryState(ToolTier.WOOD, 0, false, 20);
        var bareHand = new PlayerInventoryState(ToolTier.NONE, 0, false, 20);

        // 1. 1-block thick stone wall at x=2 (y=0,1 => 2 blocks to mine).
        var stoneWall = base.toBuilder().set(2, 0, 0, GridBaritoneWorld.STONE).set(2, 1, 0, GridBaritoneWorld.STONE).build();
        var rWood = cert.analyze(req(stoneWall, new VoxelPos(0, 0, 0), new VoxelPos(3, 0, 0),
                BaritoneProfile.BARITONE_FULL_SURVIVAL, woodPick, 6, 4, 0));
        assertEquals(ReachabilityVerdict.REACHABLE, rWood.verdict());
        assertTrue(rWood.witnessPath().stream().anyMatch(s -> s.moveKind() == MoveKind.BREAK_TRAVERSE));

        // 2. Same stone wall with ToolTier.NONE => genuinely UNREACHABLE!
        var rBare = cert.analyze(req(stoneWall, new VoxelPos(0, 0, 0), new VoxelPos(3, 0, 0),
                BaritoneProfile.BARITONE_FULL_SURVIVAL, bareHand, 6, 4, 0));
        assertEquals(ReachabilityVerdict.UNREACHABLE, rBare.verdict());

        // 3. Protected stone wall => ProtectionPolicy forbids mining => genuinely UNREACHABLE!
        var protWall = base.toBuilder()
                .set(2, 0, 0, GridBaritoneWorld.PROTECTED_STONE)
                .set(2, 1, 0, GridBaritoneWorld.PROTECTED_STONE).build();
        var rProt = cert.analyze(req(protWall, new VoxelPos(0, 0, 0), new VoxelPos(3, 0, 0),
                BaritoneProfile.BARITONE_FULL_SURVIVAL, woodPick, 6, 4, 0));
        assertEquals(ReachabilityVerdict.UNREACHABLE, rProt.verdict());

        // 4. Stone wall bordering WATER above (2, 2, 0) under strictLiquidCheck=true => UNREACHABLE!
        var floodWall = base.toBuilder()
                .set(2, 0, 0, GridBaritoneWorld.STONE)
                .set(2, 1, 0, GridBaritoneWorld.STONE)
                .set(2, 2, 0, GridBaritoneWorld.WATER_LIQUID).build();
        var rFluid = cert.analyze(req(floodWall, new VoxelPos(0, 0, 0), new VoxelPos(3, 0, 0),
                BaritoneProfile.BARITONE_FULL_SURVIVAL, woodPick, 6, 4, 0));
        assertEquals(ReachabilityVerdict.UNREACHABLE, rFluid.verdict(),
                "strictLiquidCheck=true must forbid breaking stone directly beneath water");

        // 5. CRITICAL SOUNDNESS: 2-block-thick stone wall (needs 4 breaks) when maxBreaksPerPath=2 => MUST return UNKNOWN (MUTATION_BUDGET_CAP)!
        var thickWall = base.toBuilder()
                .set(2, 0, 0, GridBaritoneWorld.STONE).set(2, 1, 0, GridBaritoneWorld.STONE)
                .set(3, 0, 0, GridBaritoneWorld.STONE).set(3, 1, 0, GridBaritoneWorld.STONE).build();
        var rCap = cert.analyze(req(thickWall, new VoxelPos(0, 0, 0), new VoxelPos(4, 0, 0),
                BaritoneProfile.BARITONE_FULL_SURVIVAL, woodPick, 6, 2, 0));
        assertEquals(ReachabilityVerdict.UNKNOWN, rCap.verdict(),
                "Exceeding local maxBreaksPerPath while mineable stone remains MUST return UNKNOWN, never false UNREACHABLE!");
        assertEquals(IncompletenessCause.MUTATION_BUDGET_CAP, rCap.incompletenessCause());

        // 6. allowDownward=true digs stone underfoot to reach basement at (0, -1, 0).
        var digDownWorld = base.toBuilder()
                .set(0, -1, 0, GridBaritoneWorld.STONE) // mineable floor!
                .build();
        var rDown = cert.analyze(req(digDownWorld, new VoxelPos(0, 0, 0), new VoxelPos(0, -1, 0),
                BaritoneProfile.BARITONE_FULL_SURVIVAL, woodPick, 6, 2, 0));
        assertEquals(ReachabilityVerdict.REACHABLE, rDown.verdict());
        assertTrue(rDown.witnessPath().stream().anyMatch(s -> s.moveKind() == MoveKind.BREAK_DOWNWARD));
    }

    /**
     * [SYNTHETIC] B4: Bounded Block Placement (Pillar +1, 1-Block Bridge, Inventory Exhaustion vs Mutation Cap).
     */
    @Test
    void b4_boundedPlacementPillarBridgeInventoryVsMutationCap() {
        // 3-block-deep bedrock pit at (0, 0, 0); rim exits at (1, 3, 0) => requires 2 pillars (0->1, 1->2) + 1 jump (2->3)!
        var bPit = new GridBaritoneWorld.Builder(-3, -2, -3, 8, 9, 7);
        bPit.fill(-3, -1, -3, 4, 2, 3, GridBaritoneWorld.BEDROCK);
        bPit.set(0, 0, 0, GridBaritoneWorld.AIR);
        bPit.set(0, 1, 0, GridBaritoneWorld.AIR);
        bPit.set(0, 2, 0, GridBaritoneWorld.AIR);
        bPit.fill(-3, 3, -3, 4, 5, 3, GridBaritoneWorld.AIR);
        GridBaritoneWorld pit = bPit.build();

        var cert = new BaritoneCompatibleReachabilityCertifier();
        var profPlaceOnly = new BaritoneProfile("PLACE_ONLY",
                false, true, false, false, false,
                true, false, false, false, false, false, false, false, true, 3, 3);

        // 1. 2 disposable scaffold blocks => REACHABLE via PLACE_PILLAR (0,0,0 -> 0,1,0 -> 0,2,0 -> jump 1,3,0)!
        var rPillar = cert.analyze(req(pit, new VoxelPos(0, 0, 0), new VoxelPos(1, 3, 0),
                profPlaceOnly, new PlayerInventoryState(ToolTier.NONE, 2, false, 20), 6, 0, 3));
        assertEquals(ReachabilityVerdict.REACHABLE, rPillar.verdict());
        assertTrue(rPillar.witnessPath().stream().anyMatch(s -> s.moveKind() == MoveKind.PLACE_PILLAR));

        // 2. Only 1 disposable block in inventory (genuinely cannot reach y=3 rim) => UNREACHABLE!
        var rOneBlock = cert.analyze(req(pit, new VoxelPos(0, 0, 0), new VoxelPos(1, 3, 0),
                profPlaceOnly, new PlayerInventoryState(ToolTier.NONE, 1, false, 20), 6, 0, 3));
        assertEquals(ReachabilityVerdict.UNREACHABLE, rOneBlock.verdict());

        // 3. Protected air cell at (0, 0, 0) forbids pillar placement => genuinely UNREACHABLE!
        var protPit = pit.toBuilder().set(0, 0, 0, GridBaritoneWorld.PROTECTED_AIR).build();
        var rProtPit = cert.analyze(req(protPit, new VoxelPos(0, 0, 0), new VoxelPos(1, 3, 0),
                profPlaceOnly, new PlayerInventoryState(ToolTier.NONE, 5, false, 20), 6, 0, 3));
        assertEquals(ReachabilityVerdict.UNREACHABLE, rProtPit.verdict());

        // 4. 5 disposable blocks in inventory, BUT local maxPlacesPerPath=1 (needs 2) => MUST return UNKNOWN (MUTATION_BUDGET_CAP)!
        var rPlaceCap = cert.analyze(req(pit, new VoxelPos(0, 0, 0), new VoxelPos(1, 3, 0),
                profPlaceOnly, new PlayerInventoryState(ToolTier.NONE, 5, false, 20), 6, 0, 1));
        assertEquals(ReachabilityVerdict.UNKNOWN, rPlaceCap.verdict());
        assertEquals(IncompletenessCause.MUTATION_BUDGET_CAP, rPlaceCap.incompletenessCause());

        // 5. 1-block bridge over lava chasm (x=0 island, x=1 lava gap, x=2 island) with allowParkour=false, allowPlace=true.
        var bBridge = new GridBaritoneWorld.Builder(-2, -3, -2, 8, 6, 5);
        bBridge.fill(-2, -2, -2, 5, -2, 2, GridBaritoneWorld.LAVA_HAZARD);
        bBridge.set(0, -1, 0, GridBaritoneWorld.STONE);
        bBridge.set(2, -1, 0, GridBaritoneWorld.STONE);
        var rBridge = cert.analyze(req(bBridge.build(), new VoxelPos(0, 0, 0), new VoxelPos(2, 0, 0),
                profPlaceOnly, new PlayerInventoryState(ToolTier.NONE, 1, false, 20), 6, 0, 2));
        assertEquals(ReachabilityVerdict.REACHABLE, rBridge.verdict());
        assertTrue(rBridge.witnessPath().stream().anyMatch(s -> s.moveKind() == MoveKind.PLACE_BRIDGE));
    }

    /**
     * [SYNTHETIC] B5: Unmodeled Interactive Blocks (Door, Ladder/Vine, Trapdoor) MUST NEVER trigger false UNREACHABLE.
     */
    @Test
    void b5_unmodeledInteractiveBlocksAlwaysReturnUnknown() {
        var cert = new BaritoneCompatibleReachabilityCertifier();
        var inv = new PlayerInventoryState(ToolTier.NONE, 0, false, 20);

        // 1. Closed door and trapdoor in sealed room wall -> MUST return UNKNOWN(UNMODELED_INTERACTIVE_BLOCK)!
        for (byte kind : new byte[]{GridBaritoneWorld.DOOR_INTERACTIVE, GridBaritoneWorld.TRAPDOOR_INTERACTIVE}) {
            var b = new GridBaritoneWorld.Builder(-3, -2, -3, 9, 6, 7);
            b.fill(-3, -1, -3, 5, -1, 3, GridBaritoneWorld.BEDROCK);
            b.fill(-2, 0, -2, 2, 2, 2, GridBaritoneWorld.BEDROCK);
            b.fill(-1, 0, -1, 1, 1, 1, GridBaritoneWorld.AIR);
            b.set(2, 0, 0, kind);
            b.set(2, 1, 0, GridBaritoneWorld.AIR);

            var r = cert.analyze(req(b.build(), new VoxelPos(0, 0, 0), new VoxelPos(4, 0, 0),
                    BaritoneProfile.C4_SAFE_REVERSIBLE, inv, 6, 0, 0));
            assertEquals(ReachabilityVerdict.UNKNOWN, r.verdict(),
                    "Interactive block kind=" + kind + " on frontier MUST return UNKNOWN, never false UNREACHABLE!");
            assertEquals(IncompletenessCause.UNMODELED_INTERACTIVE_BLOCK, r.incompletenessCause());
            assertEquals(0, r.boundaryWitnessCount());
        }

        // 2. Ladder/vine inside a 3-block-deep bedrock shaft -> player could climb out -> MUST return UNKNOWN!
        var bPit = new GridBaritoneWorld.Builder(-3, -2, -3, 8, 9, 7);
        bPit.fill(-3, -1, -3, 4, 2, 3, GridBaritoneWorld.BEDROCK);
        bPit.set(0, 0, 0, GridBaritoneWorld.LADDER_OR_VINE);
        bPit.set(0, 1, 0, GridBaritoneWorld.LADDER_OR_VINE);
        bPit.set(0, 2, 0, GridBaritoneWorld.LADDER_OR_VINE);
        bPit.fill(-3, 3, -3, 4, 5, 3, GridBaritoneWorld.AIR);
        var rLadder = cert.analyze(req(bPit.build(), new VoxelPos(0, 0, 0), new VoxelPos(1, 3, 0),
                BaritoneProfile.C4_SAFE_REVERSIBLE, inv, 6, 0, 0));
        assertEquals(ReachabilityVerdict.UNKNOWN, rLadder.verdict());
        assertEquals(IncompletenessCause.UNMODELED_INTERACTIVE_BLOCK, rLadder.incompletenessCause());
    }

    /**
     * [SYNTHETIC] B6: Unmodeled Exotic Baritone Settings (MLG Water Bucket Fall, allowParkourPlace, assumeStep, assumeWalkOnWater).
     */
    @Test
    void b6_unmodeledExoticBaritoneSettingsReturnUnknown() {
        var cert = new BaritoneCompatibleReachabilityCertifier();

        // 1. 6-block dry cliff drop: allowWaterBucketFall=true WITH water bucket => UNKNOWN; WITHOUT water bucket => UNREACHABLE!
        var bCliff = new GridBaritoneWorld.Builder(-2, -2, -2, 8, 12, 5);
        bCliff.fill(-2, -1, -2, 5, -1, 2, GridBaritoneWorld.BEDROCK);
        bCliff.set(0, 5, 0, GridBaritoneWorld.STONE); // start at (0, 6, 0)
        bCliff.set(1, 0, 0, GridBaritoneWorld.AIR);   // dry landing at (1, 0, 0) on bedrock y=-1
        GridBaritoneWorld cliff = bCliff.build();

        var profMlg = new BaritoneProfile("MLG_BUCKET",
                false, false, false, false, false,
                true, false, false, false, false, true, false, false, true, 3, 20);

        var rHasBucket = cert.analyze(req(cliff, new VoxelPos(0, 6, 0), new VoxelPos(2, 0, 0),
                profMlg, new PlayerInventoryState(ToolTier.NONE, 0, true, 20), 10, 0, 0));
        assertEquals(ReachabilityVerdict.UNKNOWN, rHasBucket.verdict());
        assertEquals(IncompletenessCause.UNMODELED_BARITONE_SETTING, rHasBucket.incompletenessCause());

        var rNoBucket = cert.analyze(req(cliff, new VoxelPos(0, 6, 0), new VoxelPos(2, 0, 0),
                profMlg, new PlayerInventoryState(ToolTier.NONE, 0, false, 20), 10, 0, 0));
        assertEquals(ReachabilityVerdict.UNREACHABLE, rNoBucket.verdict(),
                "Without water bucket in inventory, allowWaterBucketFall cannot trigger so cliff is genuinely UNREACHABLE");

        // 2. allowParkourPlace=true over a gap with scaffold blocks => UNKNOWN!
        var bGap = new GridBaritoneWorld.Builder(-2, -3, -2, 9, 6, 5);
        bGap.fill(-2, -2, -2, 6, -2, 2, GridBaritoneWorld.LAVA_HAZARD);
        bGap.set(0, -1, 0, GridBaritoneWorld.STONE);
        bGap.set(5, -1, 0, GridBaritoneWorld.STONE);
        var profParkourPlace = new BaritoneProfile("PARKOUR_PLACE",
                false, false, true, true, true,
                true, true, false, false, false, false, false, false, true, 3, 3);
        var rPP = cert.analyze(req(bGap.build(), new VoxelPos(0, 0, 0), new VoxelPos(5, 0, 0),
                profParkourPlace, new PlayerInventoryState(ToolTier.NONE, 3, false, 20), 7, 0, 0));
        assertEquals(ReachabilityVerdict.UNKNOWN, rPP.verdict());
        assertEquals(IncompletenessCause.UNMODELED_BARITONE_SETTING, rPP.incompletenessCause());

        // 3. assumeStep=true and assumeWalkOnWater=true => immediate UNKNOWN!
        var profStep = new BaritoneProfile("ASSUME_STEP",
                false, false, false, false, false, true, false, false, false, false, false, false, true, true, 3, 3);
        var profJesus = new BaritoneProfile("ASSUME_WALK_WATER",
                false, false, false, false, false, true, false, false, false, false, false, true, false, true, 3, 3);
        assertEquals(ReachabilityVerdict.UNKNOWN, cert.analyze(req(cliff, new VoxelPos(0, 6, 0), new VoxelPos(2, 0, 0),
                profStep, new PlayerInventoryState(ToolTier.NONE, 0, false, 20), 6, 0, 0)).verdict());
        assertEquals(ReachabilityVerdict.UNKNOWN, cert.analyze(req(cliff, new VoxelPos(0, 6, 0), new VoxelPos(2, 0, 0),
                profJesus, new PlayerInventoryState(ToolTier.NONE, 0, false, 20), 6, 0, 0)).verdict());
    }

    /**
     * [SYNTHETIC] B7: Lazy Witness Construction & Instant Invalidation on Silent World Mutation (Same Revision!).
     */
    @Test
    void b7_lazyWitnessCacheHitAndSilentWorldMutationInvalidation() {
        // Sealed island at x=0 with parkour enabled, landing island MISSING at x=3.
        var b = new GridBaritoneWorld.Builder(-2, -3, -2, 8, 6, 5);
        b.fill(-2, -2, -2, 5, -2, 2, GridBaritoneWorld.LAVA_HAZARD);
        b.set(0, -1, 0, GridBaritoneWorld.STONE);
        GridBaritoneWorld closedWorld = b.build();

        var cert = new BaritoneCompatibleReachabilityCertifier();
        var inv = new PlayerInventoryState(ToolTier.NONE, 0, false, 20);

        // 1st query: cold UNREACHABLE -> builds lazy witness closure covering parkour landing voxels!
        var r1 = cert.analyze(req(closedWorld, new VoxelPos(0, 0, 0), new VoxelPos(3, 0, 0),
                BaritoneProfile.BARITONE_PARKOUR_SWIM, inv, 6, 0, 0));
        assertEquals(ReachabilityVerdict.UNREACHABLE, r1.verdict());
        assertFalse(r1.cacheHit());
        assertTrue(r1.boundaryWitnessCount() > 0);

        // 2nd query with NOVEL distant goal (5, 0, 0): MUST get O(|∂C|) witness cache HIT!
        var r2 = cert.analyze(req(closedWorld, new VoxelPos(0, 0, 0), new VoxelPos(5, 0, 0),
                BaritoneProfile.BARITONE_PARKOUR_SWIM, inv, 6, 0, 0));
        assertEquals(ReachabilityVerdict.UNREACHABLE, r2.verdict());
        assertTrue(r2.cacheHit(), "Novel distant goal outside closed component must hit witness cache!");

        // 3rd query: SILENTLY place a parkour landing block at (3, -1, 0) WITHOUT bumping snapshotRevision!
        GridBaritoneWorld mutatedWorld = closedWorld.toBuilder().set(3, -1, 0, GridBaritoneWorld.STONE).build();
        var r3 = cert.analyze(req(mutatedWorld, new VoxelPos(0, 0, 0), new VoxelPos(3, 0, 0),
                BaritoneProfile.BARITONE_PARKOUR_SWIM, inv, 6, 0, 0));
        assertEquals(ReachabilityVerdict.REACHABLE, r3.verdict(),
                "Parkour landing voxel watch MUST invalidate certificate immediately even at same snapshotRevision!");
        assertFalse(r3.cacheHit());
        assertEquals(0, r3.boundaryWitnessCount(), "Lazy witness map must NOT be built on REACHABLE!");
    }

    /**
     * [SYNTHETIC] B8: Stale Snapshot, Unloaded Frontier, Tight ComputeBudget & Bounded FlightSummary.
     */
    @Test
    void b8_staleUnloadedBudgetExhaustionAndFlightSummary() {
        var b = new GridBaritoneWorld.Builder(-4, -2, -4, 9, 6, 9);
        b.fill(-4, -1, -4, 4, -1, 4, GridBaritoneWorld.STONE);
        // Full unloaded chunk seam across x=2 separating player (0,0,0) from goal (4,0,0).
        b.fill(2, -1, -4, 2, 2, 4, GridBaritoneWorld.UNLOADED);
        GridBaritoneWorld unloadedWorld = b.build();

        var cert = new BaritoneCompatibleReachabilityCertifier();
        var inv = new PlayerInventoryState(ToolTier.NONE, 0, false, 20);

        // 1. Stale snapshot -> UNKNOWN(STALE_SNAPSHOT)
        var staleReq = new BaritoneReachabilityRequest(
                new SnapshotHeader("stale", 1L, 1L, 1000L, 12),
                new VoxelPos(0, 0, 0), new TargetSpec(new VoxelPos(4, 0, 0), 0, 0),
                BaritoneProfile.BARITONE_PARKOUR_SWIM, inv, unloadedWorld, 6, 0, 0, defaultBudget(), 4);
        var rStale = cert.analyze(staleReq);
        assertEquals(ReachabilityVerdict.UNKNOWN, rStale.verdict());
        assertEquals(IncompletenessCause.STALE_SNAPSHOT, rStale.incompletenessCause());
        assertTrue(rStale.snapshotStale());

        // 2. Unloaded frontier -> UNKNOWN(UNLOADED_FRONTIER)
        var rUnl = cert.analyze(req(unloadedWorld, new VoxelPos(0, 0, 0), new VoxelPos(4, 0, 0),
                BaritoneProfile.C4_SAFE_REVERSIBLE, inv, 6, 0, 0));
        assertEquals(ReachabilityVerdict.UNKNOWN, rUnl.verdict());
        assertEquals(IncompletenessCause.UNLOADED_FRONTIER, rUnl.incompletenessCause());

        // 3. Exhausted compute budget (maxNodes=2) -> UNKNOWN(COMPUTE_BUDGET_EXHAUSTED) + bounded FlightSummary
        var tightReq = new BaritoneReachabilityRequest(
                freshHeader(2L), new VoxelPos(0, 0, 0), new TargetSpec(new VoxelPos(4, 0, 0), 0, 0),
                BaritoneProfile.BARITONE_FULL_SURVIVAL, inv, unloadedWorld, 6, 2, 2,
                new ComputeBudget(5_000_000L, 50_000, 2), 4);
        var rTight = cert.analyze(tightReq);
        assertEquals(ReachabilityVerdict.UNKNOWN, rTight.verdict());
        assertEquals(IncompletenessCause.COMPUTE_BUDGET_EXHAUSTED, rTight.incompletenessCause());
        assertTrue(rTight.budgetExhausted());

        FlightSummary fs = rTight.toFlightSummary();
        assertTrue(fs.detail().length() <= FlightSummary.MAX_STRING_LEN);
        assertTrue(fs.fields().size() <= 16);
    }

    /**
     * [SYNTHETIC] B9: 30-Episode Baritone-Compatibility Tournament (seed = 20261217).
     * Directly compares Phase 2.1 LocalReachabilityCertifier (blind to parkour/swim/water-fall/break/place/doors)
     * against Phase 3 BaritoneCompatibleReachabilityCertifier across 6 real Baritone scenario classes:
     *   0: sprint parkour gap (reachable under BARITONE_PARKOUR_SWIM)
     *   1: deep water-fall + swim exit (reachable under BARITONE_PARKOUR_SWIM)
     *   2: sealed pocket with DOOR_INTERACTIVE (baritone can open door -> reachable in real game)
     *   3: 2-block-deep pit with scaffold blocks (reachable under BARITONE_FULL_SURVIVAL)
     *   4: 1-block stone wall with wood pickaxe (reachable under BARITONE_FULL_SURVIVAL)
     *   5: genuinely sealed bedrock vault (UNREACHABLE under ALL profiles!)
     *
     * Proves Phase 2.1 produces high false-UNREACHABLE rate on Baritone-enabled worlds while
     * Phase 3 achieves 0/30 false UNREACHABLE and 100% certification on genuine bedrock vaults!
     */
    @Test
    void b9_thirtyEpisodeBaritoneCompatibilityComparisonTournament() {
        Random rng = new Random(20261217L);
        var p21Cert = new LocalReachabilityCertifier();
        var p3Cert = new BaritoneCompatibleReachabilityCertifier();

        int episodes = 30;
        int p21FalseUnreachable = 0;
        int p3FalseUnreachable = 0;
        int p3TrueReachable = 0;
        int p3TrueUnknown = 0;
        int p3TrueUnreachable = 0;
        int p21TrueUnreachable = 0;

        for (int ep = 0; ep < episodes; ep++) {
            p21Cert.clearCache();
            p3Cert.clearCache();

            int kind = ep % 6;
            boolean groundTruthBaritoneReachable = (kind != 5);
            GridBaritoneWorld world;
            VoxelPos start = new VoxelPos(0, 0, 0);
            VoxelPos goal;
            BaritoneProfile prof;
            PlayerInventoryState inv;

            switch (kind) {
                case 0 -> { // Parkour gap (dist = 3 or 4)
                    int dist = 3 + rng.nextInt(2);
                    var b = new GridBaritoneWorld.Builder(-2, -3, -2, 10, 7, 5);
                    b.fill(-2, -2, -2, 7, -2, 2, GridBaritoneWorld.LAVA_HAZARD);
                    b.set(0, -1, 0, GridBaritoneWorld.STONE);
                    b.set(dist, -1, 0, GridBaritoneWorld.STONE);
                    world = b.build();
                    goal = new VoxelPos(dist, 0, 0);
                    prof = BaritoneProfile.BARITONE_PARKOUR_SWIM;
                    inv = new PlayerInventoryState(ToolTier.NONE, 0, false, 20);
                }
                case 1 -> { // Deep water fall (5 or 6 blocks) + swim exit
                    int drop = 5 + rng.nextInt(2);
                    var b = new GridBaritoneWorld.Builder(-2, -2, -2, 9, 12, 5);
                    b.fill(-2, -1, -2, 6, -1, 2, GridBaritoneWorld.BEDROCK);
                    b.set(0, drop - 1, 0, GridBaritoneWorld.STONE);
                    b.fill(1, 0, 0, 2, 1, 0, GridBaritoneWorld.WATER_LIQUID);
                    b.set(3, 0, 0, GridBaritoneWorld.STONE);
                    b.fill(-1, 0, -1, 5, 0, -1, GridBaritoneWorld.BEDROCK);
                    b.fill(-1, 0, 1, 5, 0, 1, GridBaritoneWorld.BEDROCK);
                    b.set(0, 0, 0, GridBaritoneWorld.BEDROCK);
                    world = b.build();
                    start = new VoxelPos(0, drop, 0);
                    goal = new VoxelPos(3, 1, 0);
                    prof = BaritoneProfile.BARITONE_PARKOUR_SWIM;
                    inv = new PlayerInventoryState(ToolTier.NONE, 0, false, 20);
                }
                case 2 -> { // Door/ladder interactive exit (real Baritone traverses; must be UNKNOWN, NEVER UNREACHABLE!)
                    var b = new GridBaritoneWorld.Builder(-3, -2, -3, 9, 6, 7);
                    b.fill(-3, -1, -3, 5, -1, 3, GridBaritoneWorld.BEDROCK);
                    b.fill(-2, 0, -2, 2, 2, 2, GridBaritoneWorld.BEDROCK);
                    b.fill(-1, 0, -1, 1, 1, 1, GridBaritoneWorld.AIR);
                    b.set(2, 0, 0, rng.nextBoolean() ? GridBaritoneWorld.DOOR_INTERACTIVE : GridBaritoneWorld.TRAPDOOR_INTERACTIVE);
                    b.set(2, 1, 0, GridBaritoneWorld.AIR);
                    world = b.build();
                    goal = new VoxelPos(4, 0, 0);
                    prof = BaritoneProfile.BARITONE_PARKOUR_SWIM;
                    inv = new PlayerInventoryState(ToolTier.NONE, 0, false, 20);
                }
                case 3 -> { // 2-block bedrock pit with scaffold blocks
                    var b = new GridBaritoneWorld.Builder(-3, -2, -3, 8, 8, 7);
                    b.fill(-3, -1, -3, 4, 1, 3, GridBaritoneWorld.BEDROCK);
                    b.set(0, 0, 0, GridBaritoneWorld.AIR);
                    b.set(0, 1, 0, GridBaritoneWorld.AIR);
                    b.fill(-3, 2, -3, 4, 4, 3, GridBaritoneWorld.AIR);
                    world = b.build();
                    goal = new VoxelPos(1, 2, 0);
                    prof = BaritoneProfile.BARITONE_FULL_SURVIVAL;
                    inv = new PlayerInventoryState(ToolTier.WOOD, 3, false, 20);
                }
                case 4 -> { // 1-block stone wall with wood pickaxe
                    var b = new GridBaritoneWorld.Builder(-3, -2, -3, 9, 6, 7);
                    b.fill(-3, -1, -3, 5, -1, 3, GridBaritoneWorld.BEDROCK);
                    b.fill(-2, 0, -2, 4, 2, 2, GridBaritoneWorld.BEDROCK);
                    b.fill(-1, 0, -1, 1, 1, 1, GridBaritoneWorld.AIR);
                    b.set(2, 0, 0, GridBaritoneWorld.STONE);
                    b.set(2, 1, 0, GridBaritoneWorld.STONE);
                    b.set(3, 0, 0, GridBaritoneWorld.AIR);
                    b.set(3, 1, 0, GridBaritoneWorld.AIR);
                    world = b.build();
                    goal = new VoxelPos(3, 0, 0);
                    prof = BaritoneProfile.BARITONE_FULL_SURVIVAL;
                    inv = new PlayerInventoryState(ToolTier.WOOD, 2, false, 20);
                }
                default -> { // Kind 5: genuinely sealed bedrock vault (UNREACHABLE under ALL profiles!)
                    var b = new GridBaritoneWorld.Builder(-3, -2, -3, 9, 6, 7);
                    b.fill(-3, -1, -3, 5, -1, 3, GridBaritoneWorld.BEDROCK);
                    b.fill(-2, 0, -2, 2, 2, 2, GridBaritoneWorld.BEDROCK);
                    b.fill(-1, 0, -1, 1, 1, 1, GridBaritoneWorld.AIR);
                    world = b.build();
                    goal = new VoxelPos(4, 0, 0);
                    prof = BaritoneProfile.BARITONE_FULL_SURVIVAL;
                    inv = new PlayerInventoryState(ToolTier.DIAMOND, 4, false, 20);
                }
            }

            // Evaluate Phase 2.1 certifier (A0_REVERSIBLE / A0_SAFE_DROP_3)
            ActionModel p21Model = (kind == 1) ? ActionModel.A0_SAFE_DROP_3 : ActionModel.A0_REVERSIBLE;
            var rP21 = p21Cert.analyze(new ReachabilityRequest(
                    freshHeader(ep + 1L), start, new TargetSpec(goal, 0, 0),
                    p21Model, new AgentCapabilities(inv.bestToolTier(), 3), world, 10, defaultBudget(), 4));
            if (groundTruthBaritoneReachable && rP21.verdict() == ReachabilityVerdict.UNREACHABLE) {
                p21FalseUnreachable++;
            }
            if (!groundTruthBaritoneReachable && rP21.verdict() == ReachabilityVerdict.UNREACHABLE) {
                p21TrueUnreachable++;
            }

            // Evaluate Phase 3 BaritoneCompatibleReachabilityCertifier
            var rP3 = p3Cert.analyze(req(world, start, goal, prof, inv, 10, 4, 3));
            if (groundTruthBaritoneReachable && rP3.verdict() == ReachabilityVerdict.UNREACHABLE) {
                p3FalseUnreachable++;
            }
            if (groundTruthBaritoneReachable && rP3.verdict() == ReachabilityVerdict.REACHABLE) {
                p3TrueReachable++;
            }
            if (groundTruthBaritoneReachable && rP3.verdict() == ReachabilityVerdict.UNKNOWN) {
                p3TrueUnknown++;
            }
            if (!groundTruthBaritoneReachable && rP3.verdict() == ReachabilityVerdict.UNREACHABLE) {
                p3TrueUnreachable++;
            }
        }

        System.out.printf(
                "[P3-M2-TOURNAMENT 30ep SYNTH] P2.1: falseUNR=%d/25 trueUNR=%d/5 | P3: falseUNR=%d/25 trueREACH=%d/25 trueUNK=%d/25 trueUNR=%d/5%n",
                p21FalseUnreachable, p21TrueUnreachable,
                p3FalseUnreachable, p3TrueReachable, p3TrueUnknown, p3TrueUnreachable);

        // Phase 2.1 MUST show false UNREACHABLE when used blindly under Baritone parkour/swim/break/place/door worlds!
        assertTrue(p21FalseUnreachable >= 15,
                "Expected Phase 2.1 (A0/A1 only) to emit >=15 false UNREACHABLE on Baritone-capable worlds, got " + p21FalseUnreachable);
        // Phase 3 MUST achieve ZERO false UNREACHABLE and 5/5 true UNREACHABLE on sealed bedrock vaults!
        assertEquals(0, p3FalseUnreachable, "Phase 3 M2 MUST achieve ZERO false UNREACHABLE!");
        assertEquals(5, p3TrueUnreachable, "Phase 3 M2 must still certify 5/5 genuinely sealed bedrock vaults!");
        assertEquals(20, p3TrueReachable, "Expected 20/25 direct REACHABLE (parkour, water-fall, pit-pillar, wall-break)");
        assertEquals(5, p3TrueUnknown, "Expected 5/25 conservative UNKNOWN on unmodeled interactive doors/trapdoors");
    }
}
