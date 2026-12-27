package dev.mcaicore.fabric;
import java.util.List;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ContactEpisodeTest {
    @Test void confirmedSeparationReleasesWatchButPreservesFoodCooldown() {
        var c = new ContactEpisode();
        c.observe(10,true,false,true,0,0);
        c.struck(7,10);
        for (int i=11; i<16; i++) c.checkSeparation(i,7,4.5,true);
        c.checkSeparation(16,7,4.4,true);
        c.checkSeparation(17,7,4.6,false);
        c.checkSeparation(18,9,5,true);
        assertTrue(c.watching(18));
        for (int i=19; i<=24; i++) c.checkSeparation(i,7,4.5,true);
        assertFalse(c.observe(24,false,false,true,0,0));
        assertTrue(c.recovering(24));
        assertTrue(c.observe(25,true,false,true,0,0));
    }
    @Test void costOfReturningIncludesHorizontalDistanceAndAvailableWood() {
        assertTrue(WorkstationManager.cheaperLocalTable(1, 38, 4, 0));
        assertTrue(WorkstationManager.cheaperLocalTable(13, 9, 0, 1));
        assertFalse(WorkstationManager.cheaperLocalTable(13, 9, 3, 0));
        assertFalse(WorkstationManager.cheaperLocalTable(2, 4, 4, 0));
    }
    @Test void noCaveSealDuringFinalCooldownEvenAfterKnockbackOnStairs() {
        var c = new ContactEpisode();
        c.struck(1014,6764);
        assertTrue(c.keepWeapon(6771,1014,2.71 * 2.71,17,.571f,4));
        assertFalse(c.keepWeapon(6771,1014,7,10,.571f,4));
        assertFalse(c.keepWeapon(6771,1014,7,17,5,4));
        assertFalse(c.keepWeapon(6771,1020,7,17,.571f,4));
        assertFalse(c.keepWeapon(6791,1014,7,17,.571f,4));
        c.confirmedDead(1014);
        assertFalse(c.keepWeapon(6772,1014,7,17,.571f,4));
    }

    @Test void backstepRequiresFacingTheMobAndClearBrakingSpace() {
        var floor = new dev.mcaicore.autonomy.LocalEscape.Terrain() {
            public boolean canWalk(double x, double y, double z) { return z >= 0 && z <= 3; }
            public boolean screened(dev.mcaicore.autonomy.HostileThreatPolicy.HostileObservation mob,
                                    double x, double y, double z) { return false; }
        };
        assertTrue(FabricWorldPort.backstepClear(floor,0,20,1,0,0,3));
        assertFalse(FabricWorldPort.backstepClear(floor,0,20,.75,0,0,2));
        assertFalse(FabricWorldPort.backstepClear(floor,0,20,1,180,0,3));
        assertFalse(FabricWorldPort.backstepClear(floor,0,20,1,0,0,4));
    }

    @Test void onlyWaitOneCooldownForTheSameVisibleLoneZombieOnDryGround() {
        var c = new ContactEpisode();
        c.struck(571, 2511);
        assertTrue(c.continueDuel(2529,571,16,20,1,true,true,false));
        assertFalse(c.continueDuel(2538,571,16,20,1,true,true,false));
        assertFalse(c.continueDuel(2529,572,16,20,1,true,true,false));
        assertFalse(c.continueDuel(2529,571,25,20,1,true,true,false));
        assertFalse(c.continueDuel(2529,571,16,12,1,true,true,false));
        assertFalse(c.continueDuel(2529,571,16,20,2,true,true,false));
        assertFalse(c.continueDuel(2529,571,16,20,1,false,true,false));
        assertFalse(c.continueDuel(2529,571,16,20,1,true,false,false));
        assertFalse(c.continueDuel(2529,571,16,20,1,true,true,true));
        c.confirmedDead(571);
        assertFalse(c.continueDuel(2529,571,16,20,1,true,true,false));
    }

    @Test void surfacingMustNotTriggerSupplyHuntWhileStillInWater() {
        assertTrue(FoodSurvivalCoordinator.deferReserve(false, true, 20, 12));
        assertTrue(FoodSurvivalCoordinator.deferReserve(true, false, 20, 12));
        assertFalse(FoodSurvivalCoordinator.deferReserve(false, false, 20, 12));
        assertFalse(FoodSurvivalCoordinator.deferReserve(false, true, 12, 12));
    }
    @Test void surfacingAndReplacingRoutesCannotHideAStall() {
        var c = new ContactEpisode();
        for (int i=0; i<200; i++) {
            assertTrue(c.observe(i, i%25 == 0, true, false, 26.3,95.3));
            if (i%4 == 0) c.failed(i);
        }
        assertTrue(c.stalled(199));
        assertFalse(c.routeDue(199));
        c.observe(200,true,true,false,28,95.3);
        assertFalse(c.stalled(200));
        assertTrue(c.routeDue(200));
    }
    @Test void foodWaitsLongerThanDryDisengagementAndLifeResetClearsHistory() {
        var c = new ContactEpisode();
        assertTrue(c.observe(100,true,false,true,0,0));
        assertTrue(c.observe(101,false,false,true,1,1));
        assertFalse(c.observe(112,false,false,true,2,2));
        assertTrue(c.recovering(112));
        assertFalse(c.recovering(180));
        c.clear();
        assertFalse(c.recovering(113));
    }
    @Test void rankWeaponsByDamageAndSpeed() {
        assertTrue(MeleeExecutor.weaponScore(6,1.6) > MeleeExecutor.weaponScore(4,1.2));
        assertTrue(MeleeExecutor.weaponScore(5,1.6) > MeleeExecutor.weaponScore(5,.9));
    }

    @Test void shortOcclusionAfterKnockbackDoesNotReleaseControl() {
        var c = new ContactEpisode();
        c.observe(5542, true, false, true, 19, 85);
        c.struck(800,5542);
        c.confirmedDead(365);
        assertTrue(c.observe(5575,false,false,true,19,85));
        assertTrue(c.observe(5591,false,false,true,19,85));
        assertFalse(c.observe(5598,false,false,true,19,85));
        c.observe(5671,true,false,true,19,85);
        c.struck(800,5671);
        c.confirmedDead(800);
        assertFalse(c.observe(5684,false,false,true,19,85));
    }

    @Test void unreachableSurfaceAnchorIsNotACaveExit() {
        var here = new BlockPos(19,48,85);
        assertFalse(FabricWorldPort.localCombatAnchor(here, new BlockPos(68,86,52)));
        assertFalse(FabricWorldPort.localCombatAnchor(here, new BlockPos(27,63,89)));
        assertTrue(FabricWorldPort.localCombatAnchor(here, new BlockPos(23,51,86)));
    }

    @Test void distantTableIsStillNeededWhenNoWoodRemains() {
        assertFalse(WorkstationManager.preferLocalCraft(51,3,0));
        assertFalse(WorkstationManager.preferLocalCraft(4,4,0));
        assertTrue(WorkstationManager.preferLocalCraft(51,0,1));
        assertTrue(WorkstationManager.preferLocalCraft(51,4,0));
    }

    @Test void waterEntryAfterDeadHuskCannotReviveTheEncounter() {
        var c = new ContactEpisode();
        c.observe(1348,true,false,true,26,95);
        c.struck(359,1348);
        c.confirmedDead(359);
        for (int tick=1349; tick<=1469; tick++) {
            boolean wet = tick>=1464;
            assertEquals(tick < 1360,c.observe(tick,false,wet,!wet,26,95));
        }
        assertTrue(c.observe(1470,true,true,false,26,95));
    }

    @Test void looksAlongAlternatingDescent() {
        var path = List.of(BlockPos.ZERO, new BlockPos(0,-1,1), new BlockPos(1,-1,1),
                new BlockPos(1,-2,2),new BlockPos(2,-2,2),new BlockPos(2,-3,3),new BlockPos(3,-3,3));
        var look = TravelLook.sample(path,0,.5,0,.5,-45,15);
        assertTrue(Math.abs(look.yaw()+45)<4);
        assertTrue(look.pitch()>15);
    }
}
