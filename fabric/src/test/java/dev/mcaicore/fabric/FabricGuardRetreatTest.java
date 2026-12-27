package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.HostileThreatPolicy.HostileObservation;
import java.util.List;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FabricGuardRetreatTest {

    @Test void preferLocalHomeOnlyWhenOpeningAwayFromVisibleRangedThreats() {
        var skeleton = new HostileObservation("minecraft:skeleton", 19, false, false, true);
        var husk = new HostileObservation("minecraft:husk", 8, false, false, true);
        var anchor = PLAYER.west(20);
        assertTrue(FabricWorldPort.preferRangedHome(PLAYER, anchor, List.of(skeleton), .2));
        assertFalse(FabricWorldPort.preferRangedHome(PLAYER, anchor, List.of(skeleton), -.2));
        assertFalse(FabricWorldPort.preferRangedHome(PLAYER, anchor, List.of(skeleton, husk), 1));
        assertFalse(FabricWorldPort.preferRangedHome(PLAYER, anchor.above(12), List.of(skeleton), 1));
    }


    @Test void visiblePursuitOutlastsFuseButDoesNotFollowThroughCover() {
        var visible = new HostileObservation("minecraft:creeper", 25, true, false, true);
        var hidden = new HostileObservation("minecraft:creeper", 25, true, false, false);
        var clear = new HostileObservation("minecraft:creeper", 65, true, false, true);
        assertTrue(FabricWorldPort.keepCreeperDistance(List.of(visible)));
        assertFalse(FabricWorldPort.keepCreeperDistance(List.of(hidden, clear)));
    }


    @Test void corneredDefenseCanStrikeTheFrontOfAPackButNeverChaseOrIgnoreACreeper() {
        var front = new HostileObservation("minecraft:husk", 1, false, false, true);
        var second = new HostileObservation("minecraft:zombie", 4, false, false, true);
        var hidden = new HostileObservation("minecraft:husk", .25, false, false, false);
        var far = new HostileObservation("minecraft:husk", 13, false, false, true);
        var fuse = new HostileObservation("minecraft:creeper", 9, true, true, true);
        assertEquals(front, FabricWorldPort.corneredTarget(List.of(second, hidden, front)));
        assertNull(FabricWorldPort.corneredTarget(List.of(front, fuse)));
        assertNull(FabricWorldPort.corneredTarget(List.of(hidden, far)));
    }

    private static final BlockPos PLAYER = new BlockPos(66, 72, 644);

    @Test void onlyExactFreshAnchorMaySkipDuplicateTerrainProbe() {
        assertTrue(FabricWorldPort.validatedAnchor(PLAYER, PLAYER, p -> { throw new AssertionError(); }));
        assertFalse(FabricWorldPort.validatedAnchor(PLAYER, null, p -> false));
        assertFalse(FabricWorldPort.validatedAnchor(PLAYER, PLAYER.north(), p -> false));
        assertFalse(FabricWorldPort.validatedAnchor(null, null, p -> true));
    }

    @Test
    void recoveryMustReachTheDryCellEvenWhenTheNormalRadiusAlreadyMatches() {
        BlockPos shore = PLAYER.east(3);
        assertTrue(FabricWorldPort.retreatArrival(PLAYER, shore, false));
        assertFalse(FabricWorldPort.retreatArrival(PLAYER, shore, true));
        assertFalse(FabricWorldPort.retreatArrival(shore.below(), shore, true));
        assertTrue(FabricWorldPort.retreatArrival(shore, shore, true));
    }

    @Test
    void corneredBlastBarrierUsesLowRayAndSkipsDeniedOrOccupiedCells() {
        var feet = net.minecraft.world.phys.Vec3.atBottomCenterOf(PLAYER);
        var source = feet.add(-2.2, .1, 2.2);
        var low = PLAYER.offset(-1, 0, 1);
        assertEquals(low, FabricWorldPort.blastBarrier(feet, source, p -> true));
        assertEquals(low.above(), FabricWorldPort.blastBarrier(feet, source, low.above()::equals));
        assertNull(FabricWorldPort.blastBarrier(feet, source, p -> false));
        assertNull(FabricWorldPort.blastBarrier(feet, feet.add(0, 3, 0), p -> true));
    }

    @Test
    void localShelterCannotShortCircuitAnIssuedHomeRetreat() {
        var home = PLAYER.west(10);
        assertTrue(FabricWorldPort.retainRetreat(home, home, true, 80));
        assertTrue(FabricWorldPort.retainRetreat(PLAYER, home, false, 80));
        assertTrue(FabricWorldPort.retainRetreat(PLAYER, home, true, 8));
        assertFalse(FabricWorldPort.retainRetreat(PLAYER, home, true, 80));
    }

    @Test
    void steepRecentEscapeMustBeScreenedAndRevalidated() {
        var stair = PLAYER.above(9).north(9);
        var trail = List.of(PLAYER.north(3), PLAYER.north(14), stair, PLAYER.above(25));
        assertEquals(stair, FabricWorldPort.recentExit(PLAYER, trail, stair::equals));
        assertNull(FabricWorldPort.recentExit(PLAYER, trail, p -> false));
        assertNull(FabricWorldPort.recentExit(PLAYER, List.of(PLAYER, PLAYER.above(25)), p -> true));
    }

    @Test
    void activeRetreatCannotIssueAnAlreadyReachedGoal() {
        assertNull(FabricWorldPort.selectRetreatAnchor(PLAYER, PLAYER.offset(3, 0, 0),
                PLAYER, true, position -> true));
    }

    @Test
    void activeRetreatCanFallBackToADistantVerifiedAnchor() {
        BlockPos remembered = PLAYER.offset(4, 0, 0);
        assertEquals(remembered, FabricWorldPort.selectRetreatAnchor(PLAYER, PLAYER,
                remembered, true, remembered::equals));
        assertNull(FabricWorldPort.selectRetreatAnchor(PLAYER, PLAYER,
                remembered, true, position -> false));
    }

    @Test
    void waterGuardPrefersDryShoreAndDetectsWaterStuck() {
        assertTrue(FabricWorldPort.shouldPreferDryShoreInWater(true, true));
        assertFalse(FabricWorldPort.shouldPreferDryShoreInWater(false, true));
        assertFalse(FabricWorldPort.shouldPreferDryShoreInWater(true, false));

        assertFalse(FabricWorldPort.isWaterStuck(34));
        assertTrue(FabricWorldPort.isWaterStuck(35));
    }

    @Test
    void rangedTacticalCoverAndNarrowCaveSealRespectPlacementPolicy() {
        assertTrue(FabricWorldPort.isRangedHostile("minecraft:skeleton"));
        assertTrue(FabricWorldPort.isRangedHostile("minecraft:stray"));
        assertFalse(FabricWorldPort.isRangedHostile("minecraft:zombie"));

        assertTrue(FabricWorldPort.shouldDeployTacticalCover(true, 64.0, false, false, 0));
        assertTrue(FabricWorldPort.shouldDeployTacticalCover(true, 64.0, true, true, 2));
        assertFalse(FabricWorldPort.shouldDeployTacticalCover(true, 4.0, true, false, 20));
        assertFalse(FabricWorldPort.shouldDeployTacticalCover(false, 64.0, true, false, 20));

        // Skeleton to the east (+X): selects 1-block cover at PLAYER.east() and PLAYER.east().above()
        List<BlockPos> cover = FabricWorldPort.selectTacticalCoverCells(
                PLAYER, PLAYER.getX() + 8.5, PLAYER.getY(), PLAYER.getZ() + 0.5, pos -> true);
        assertEquals(List.of(PLAYER.east(), PLAYER.east().above()), cover);

        // Protected cells must not be selected
        List<BlockPos> denied = FabricWorldPort.selectTacticalCoverCells(
                PLAYER, PLAYER.getX() + 8.5, PLAYER.getY(), PLAYER.getZ() + 0.5, pos -> false);
        assertTrue(denied.isEmpty());

        // Narrow east-west cave corridor (walls on north and south of sealBase = PLAYER.east(2))
        BlockPos sealBase = PLAYER.east(2);
        List<BlockPos> seal = FabricWorldPort.selectCaveSealCells(
                PLAYER, PLAYER.getX() + 8.5, PLAYER.getY(), PLAYER.getZ() + 0.5,
                true, 64.0,
                pos -> pos.equals(sealBase.north()) || pos.equals(sealBase.south()),
                pos -> true);
        assertEquals(List.of(sealBase, sealBase.above()), seal);

        // Open sky or open cavern without narrow walls must not seal
        assertTrue(FabricWorldPort.selectCaveSealCells(
                PLAYER, PLAYER.getX() + 8.5, PLAYER.getY(), PLAYER.getZ() + 0.5,
                false, 64.0, pos -> true, pos -> true).isEmpty());
        assertTrue(FabricWorldPort.selectCaveSealCells(
                PLAYER, PLAYER.getX() + 8.5, PLAYER.getY(), PLAYER.getZ() + 0.5,
                true, 64.0, pos -> false, pos -> true).isEmpty());
    }

    @Test
    void blastOcclusionBypassAndRangedWeaponCooldownChecks() {
        var feet = net.minecraft.world.phys.Vec3.atBottomCenterOf(PLAYER);
        var creeper = feet.add(2.5, 0, 0);
        assertTrue(FabricWorldPort.blastRaysBlocked(creeper, feet, (a, b) -> true));
        // Only feet blocked while torso & eyes open is not full blast occlusion.
        assertFalse(FabricWorldPort.blastRaysBlocked(creeper, feet, (a, b) -> b.y < feet.y + 0.5));
        // Open flanks make a 1-block barrier bypassable; walled flanks do not.
        assertTrue(FabricWorldPort.barrierBypassable(PLAYER.east(), creeper, feet, p -> true));
        assertFalse(FabricWorldPort.barrierBypassable(PLAYER.east(), creeper, feet, p -> false));

        // Close low-HP skeleton (0.5 HP vs 4 dmg pickaxe): preserve weapon instead of swapping to block.
        assertTrue(FabricWorldPort.preserveWeaponOverBlock(9.0, 0.5f, 4.0, 0.3f, false));
        // Charged weapon close up against 8 HP target: preserve weapon.
        assertTrue(FabricWorldPort.preserveWeaponOverBlock(9.0, 8.0f, 4.0, 0.7f, false));
        // Distant full-HP skeleton with single angle: allow cover swap.
        assertFalse(FabricWorldPort.preserveWeaponOverBlock(64.0, 20.0f, 4.0, 0.9f, false));
        // Second ranged angle (crossfire): do not swap to a 1-block pillar facing only one shooter.
        var skelEast = new HostileObservation("minecraft:skeleton", 49, false, false, true, 1, PLAYER.getX() + 7, PLAYER.getY(), PLAYER.getZ(), false, 0);
        var skelSouth = new HostileObservation("minecraft:skeleton", 49, false, false, true, 2, PLAYER.getX(), PLAYER.getY(), PLAYER.getZ() + 7, false, 0);
        assertTrue(FabricWorldPort.hasSecondRangedAngle(skelEast, List.of(skelEast, skelSouth), PLAYER.getX(), PLAYER.getZ()));
        assertTrue(FabricWorldPort.preserveWeaponOverBlock(64.0, 20.0f, 4.0, 0.9f, true));
    }

    @Test
    void detectsRealRearHitBehindCameraAndIgnoresFrontalOrUnhurtMobs() {
        var behind = new HostileObservation("minecraft:husk", 4.0, false, false, true, 11, 8.0, 100.0, 0.5, false, 0);
        var front = new HostileObservation("minecraft:husk", 4.0, false, false, true, 12, 12.0, 100.0, 0.5, false, 0);
        // Facing +X (lookX=1, lookZ=0) at x=10: behind is at x=8 (dot=-1.0), front is at x=12 (dot=+1.0).
        assertNull(FabricWorldPort.detectRearHit(20f, 20f, 0, 1.0, 0.0, 10.0, 0.5, List.of(behind)));
        assertEquals(behind, FabricWorldPort.detectRearHit(20f, 17f, 10, 1.0, 0.0, 10.0, 0.5, List.of(front, behind)));
        assertNull(FabricWorldPort.detectRearHit(20f, 17f, 10, 1.0, 0.0, 10.0, 0.5, List.of(front)));
    }

    @Test
    void guardPlacementRejectsUnfinishedMiningCellsAndInitialHomePrefersOpenSkyClearing() {
        assertTrue(FabricWorldPort.canPlaceGuardAtCell(true, false, false, true, true, true));
        assertFalse(FabricWorldPort.canPlaceGuardAtCell(true, false, true, true, true, true));
        assertFalse(FabricWorldPort.canPlaceGuardAtCell(true, true, false, true, true, true));

        // Open sky clearing 2 blocks away beats cramped leaf-covered hole 1 block away.
        double cramped = UniversalGoalExecution.initialHomeScore(1, false, false, 1);
        double openClearing = UniversalGoalExecution.initialHomeScore(4, true, true, 4);
        assertTrue(openClearing > cramped);
    }
}
