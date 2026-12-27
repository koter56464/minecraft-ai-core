package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

final class OreApproachTest {
    @Test void boundFlatCavityBypassIndependentlyOfChangingVeinHints() {
        var feet = BlockPos.ZERO;
        var level = List.of(feet.north(), feet.north(2), feet.east(), feet.east(2));
        assertTrue(OreApproach.skirtingCavity(feet, feet.below(20), level));
        assertFalse(OreApproach.skirtingCavity(feet, feet.below(2), level));
        assertFalse(OreApproach.skirtingCavity(feet, feet.below(20), level.subList(0, 3)));
        assertFalse(OreApproach.skirtingCavity(feet, feet.below(20),
                List.of(feet.north(), feet.north(2), feet.above(), feet.east())));
    }

    @Test void neverExcavateAnotherUphillBranchToReachDeepOre() {
        var feet = BlockPos.ZERO;
        var deep = feet.below(20);
        assertFalse(OreApproach.productiveStep(feet, feet.above().east(), deep));
        assertTrue(OreApproach.productiveStep(feet, feet.east(), deep));
        assertTrue(OreApproach.productiveStep(feet, feet.below().east(), deep));
        assertTrue(OreApproach.productiveStep(feet, feet.above().east(), feet.above(4)));
    }

    @Test void preferACompactVeinOverDeepSinglesAndFilterDeniedCellsAcrossSlices() {
        var start = BlockPos.ZERO;
        var cluster = start.offset(12, -55, 0);
        Set<BlockPos> hints = new HashSet<>(List.of(start.below(53), cluster, cluster.east(), cluster.north()));
        for (int i = 1; i < 500; i++) hints.add(start.offset(i, -1, 0));
        var scan = new OreApproach(start, hints, 3);
        assertFalse(scan.advance(p -> p.getY() < -1, p -> false, 0));
        while (!scan.advance(p -> p.getY() < -1, p -> false, Long.MAX_VALUE)) {}
        assertEquals(cluster, scan.ranked().getFirst());
        assertEquals(4, scan.ranked().size());
    }

    @Test void longApproachPrefersEnoughOreAndRepricesAfterPartialPickup() {
        var feet = BlockPos.ZERO;
        var pair = feet.below(55);
        var vein = feet.below(64).north(3);
        var hints = Set.of(pair, pair.east(), vein, vein.east(), vein.west());
        assertTrue(OreApproach.estimate(feet, vein, hints, 3) < OreApproach.estimate(feet, pair, hints, 3));
        assertTrue(OreApproach.estimate(feet, pair, hints, 2) < OreApproach.estimate(feet, vein, hints, 2));
    }

    @Test void avoidDropShaftBeforeDiggingButKeepTheOnlyAvailableRoute() {
        var shaft = BlockPos.ZERO.below(46);
        var solid = shaft.below(10);
        var scan = new OreApproach(BlockPos.ZERO, Set.of(shaft, solid), 1);
        assertTrue(scan.advance(p -> true, shaft::equals, Long.MAX_VALUE));
        assertEquals(List.of(solid, shaft), scan.ranked());
        var fallback = new OreApproach(BlockPos.ZERO, Set.of(shaft, solid), 1);
        assertTrue(fallback.advance(shaft::equals, shaft::equals, Long.MAX_VALUE));
        assertEquals(List.of(shaft), fallback.ranked());
    }

    @Test void bypassDeepExposedTargetsButKeepShortLocalAlternatives() {
        var feet = BlockPos.ZERO;
        assertTrue(OreApproach.preferCut(feet, List.of(feet.below(30)), 0));
        assertFalse(OreApproach.preferCut(feet, List.of(feet.east(15)), 0));
        assertTrue(OreApproach.preferCut(feet, List.of(feet.east(15)), 2));
        assertFalse(OreApproach.preferCut(feet, List.of(feet.east(5)), 2));
    }

    @Test void maintainDescentInsteadOfCirclingAboveTheFocus() {
        var feet = BlockPos.ZERO;
        var focus = feet.below(40);
        double down = OreApproach.landingCost(feet, feet.east().below(), focus, feet.west().above());
        assertTrue(down < OreApproach.landingCost(feet, feet.north().below(), focus, feet.west().above()));
        assertTrue(down < OreApproach.landingCost(feet, feet.east(), focus, feet.west().above()));
    }
}
