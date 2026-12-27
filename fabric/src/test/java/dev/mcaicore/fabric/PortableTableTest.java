package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.ItemRecipe.ToolTier;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class PortableTableTest {
    // A one-step descent followed immediately by a second, deeper drop.
    // Positions are from the natural return trial, before the take receipt.
    private static final BlockPos START = new BlockPos(21, 70, -16);
    private static final BlockPos STEP = START.east().below();
    private static final Vec3 CONTACT = new Vec3(22.296846, 70, -15.496134);
    private static final Vec3 MOTION = new Vec3(.112136, -.0784, .000347);
    private static final AABB ITEM = new AABB(23.554, 69.72, -16.61, 23.804, 69.97, -16.36);

    private static AABB body(Vec3 p) {
        return new AABB(p.x - .3, p.y, p.z - .3, p.x + .3, p.y + 1.8, p.z + .3);
    }

    private static boolean brake(Vec3 position, Vec3 motion, AABB item) {
        return UniversalGoalExecution.brakeAtTableStep(START, position, motion, body(position), item,
                Set.of(START, STEP)::contains, p -> true);
    }

    @Test void brakeAtTheFirstObservedOverlapBeforeTheTakePacket() {
        assertFalse(brake(new Vec3(22.091468, 70, -15.496769), MOTION, ITEM));
        assertTrue(brake(CONTACT, MOTION, ITEM));
        assertTrue(brake(new Vec3(22.506972, 70, -15.494425), MOTION, ITEM));
        assertFalse(brake(new Vec3(22.85544, 69.766368, -15.49486), MOTION, ITEM));
    }

    @Test void aNormalStairOrABlockedReturnDoesNotQualify() {
        for (var blocked : Set.of(STEP.above(2), STEP.east(), STEP.east().below(), STEP.east().below(2))) {
            assertFalse(UniversalGoalExecution.brakeAtTableStep(START, CONTACT, MOTION, body(CONTACT), ITEM,
                    Set.of(START, STEP)::contains, p -> !p.equals(blocked)));
        }
        for (var missing : Set.of(START, STEP)) {
            assertFalse(UniversalGoalExecution.brakeAtTableStep(START, CONTACT, MOTION, body(CONTACT), ITEM,
                    p -> !p.equals(missing), p -> true));
        }
    }

    @Test void rejectUnsupportedOrOutOfReachDropsAndRequireForwardMotion() {
        assertFalse(brake(CONTACT, MOTION, ITEM.move(0, 2, 0)));
        assertFalse(brake(CONTACT, MOTION, ITEM.move(0, -1, 0)));
        assertFalse(brake(CONTACT, MOTION, ITEM.move(0, 0, -1)));
        assertFalse(brake(CONTACT, MOTION.scale(-1), ITEM));
        assertFalse(brake(CONTACT, new Vec3(-.1, 0, 0), ITEM));
        assertFalse(brake(CONTACT, new Vec3(.01, 0, .1), ITEM));
        assertFalse(brake(CONTACT, Vec3.ZERO, ITEM));
    }

    @Test void groundedTableCanBeReachedByDescendingAfterATurn() {
        var resting = ITEM.move(0, -.72, 0);
        var support = Set.of(START, STEP, new BlockPos(23, 69, -17));
        assertFalse(C4FabricExecution.canTouch(body(CONTACT), resting));
        assertTrue(UniversalGoalExecution.brakeAtTableStep(START, CONTACT, MOTION, body(CONTACT),
                resting, support::contains, p -> true));
        assertFalse(brake(CONTACT, MOTION, resting));
        assertFalse(UniversalGoalExecution.brakeAtTableStep(START, CONTACT, MOTION, body(CONTACT),
                resting.move(0, -.2, 0), support::contains, p -> true));
        assertFalse(UniversalGoalExecution.brakeAtTableStep(START, CONTACT, MOTION, body(CONTACT),
                resting.move(.3, 0, 0), support::contains, p -> true));
    }

    @Test void levelRunoutRequiresBrakingOnlyForAnExactStep() {
        var level = Set.of(START, STEP, STEP.east());
        var floor = STEP.east().below();
        assertTrue(UniversalGoalExecution.brakeAtExcavationStep(START, STEP, CONTACT,
                MOTION, body(CONTACT), level::contains, p -> !p.equals(floor)));
        assertFalse(UniversalGoalExecution.brakeAtTableStep(START, CONTACT, MOTION, body(CONTACT),
                ITEM, level::contains, p -> !p.equals(floor)));
        assertFalse(UniversalGoalExecution.brakeAtExcavationStep(START, STEP, CONTACT,
                MOTION, body(CONTACT), level::contains, p -> !p.equals(STEP.east())));
    }

    @Test void diagonalDescentAtTheHomeBoundaryBrakesBeforeTheTakePacket() {
        var home = new BlockPos(4, 75, 9);
        var start = new BlockPos(-50, 76, 86);
        var pos = new Vec3(-50.2614, 76, 87.065);
        var motion = new Vec3(-.1057, -.0784, .0374);
        var table = new AABB(-50.245, 75, 87.515, -49.995, 75.25, 87.765);
        var landing = new BlockPos(-51, 75, 87);
        assertTrue(ExecutionBounds.contains(home, landing));
        assertFalse(ExecutionBounds.contains(home, landing.west()));
        assertTrue(UniversalGoalExecution.brakeAtHomeEdge(home, start, pos, motion, body(pos), table, landing::equals));
        assertFalse(UniversalGoalExecution.brakeAtHomeEdge(home.west(), start, pos, motion, body(pos), table, landing::equals));
        assertFalse(UniversalGoalExecution.brakeAtHomeEdge(home, start, pos, motion, body(pos), table, p -> false));
        assertFalse(UniversalGoalExecution.brakeAtHomeEdge(home, start, pos, motion, body(pos), table.move(3,0,0), landing::equals));
        assertFalse(UniversalGoalExecution.brakeAtHomeEdge(home, start, pos, motion.scale(.1), body(pos), table, landing::equals));
        assertFalse(UniversalGoalExecution.brakeAtHomeEdge(home, start, pos, motion.scale(-1), body(pos), table, landing::equals));
    }

    @Test void brakingWorksInEveryCardinalDirection() {
        for (var direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            var landing = START.relative(direction).below();
            var p = Vec3.atBottomCenterOf(landing.above());
            var v = new Vec3(direction.getStepX() * .1, 0, direction.getStepZ() * .1);
            assertTrue(UniversalGoalExecution.brakeAtExcavationStep(START, landing, p, v, body(p),
                    Set.of(START, landing)::contains, cell -> true));
            assertTrue(UniversalGoalExecution.brakeAtTableStep(START, p, v, body(p),
                    new AABB(p.x - .125, 69.5, p.z - .125, p.x + .125, 69.75, p.z + .125),
                    Set.of(START, landing)::contains, cell -> true));
        }
    }

    @Test void coastOnlyOnceTheTrailingEdgeCanClearTheLipOfThePlannedStep() {
        // The next descent in the same natural world, one tick apart.
        var start = new BlockPos(22, 69, -16);
        var landing = start.south().below();
        var dry = Set.of(start, landing);
        var early = new Vec3(22.58665, 69, -14.868);
        var ready = new Vec3(22.57227, 69, -14.66313);
        var motion = new Vec3(-.00785, -.0784, .11186);
        assertFalse(UniversalGoalExecution.brakeAtExcavationStep(start, landing, early,
                new Vec3(-.00711, -.0784, .10714), body(early), dry::contains, p -> true));
        assertTrue(UniversalGoalExecution.brakeAtExcavationStep(start, landing, ready,
                motion, body(ready), dry::contains, p -> true));
        assertFalse(UniversalGoalExecution.brakeAtExcavationStep(null, landing, ready,
                motion, body(ready), dry::contains, p -> true));
        assertFalse(UniversalGoalExecution.brakeAtExcavationStep(start, landing.east(), ready,
                motion, body(ready), dry::contains, p -> true));
        assertFalse(UniversalGoalExecution.brakeAtExcavationStep(start, landing, ready,
                motion, body(ready).move(.3, 0, 0), dry::contains, p -> true));
        assertFalse(UniversalGoalExecution.brakeAtExcavationStep(start, landing, ready,
                motion, body(ready), dry::contains, p -> !p.equals(landing.south().below())));
    }

    @Test void previousContactIsOnlyAnApproachToTheSameOwnedTableFromASafeCell() {
        var table = net.minecraft.core.BlockPos.ZERO;
        var contact = new UniversalGoalExecution.TableContact(table, table.east());
        assertTrue(contact.applicable(table, table.west(), true, table.east()::equals));
        assertFalse(contact.applicable(table, table.west(), true, p -> false));
        assertFalse(contact.applicable(table, table.west(), false, p -> true));
        assertFalse(contact.applicable(table.north(), table.west(), true, p -> true));
        assertFalse(contact.applicable(table, table.east(), true, p -> true));
    }

    @Test void stationsNeverBlockTheOnlyWayOutOfANarrowGallery() {
        var site = net.minecraft.core.BlockPos.ZERO;
        var floors = java.util.Set.of(site.below());
        assertTrue(WorkstationManager.blocksPassage(site, floors, p -> p.getZ() == 0));
        assertTrue(WorkstationManager.blocksPassage(site.above(), floors, p -> false));
        assertFalse(WorkstationManager.blocksPassage(site, floors, p -> true));
        assertFalse(WorkstationManager.blocksPassage(site.north(), floors, p -> false));
    }

    @Test void packBeforeLongStoneSearchButNeverDisplaceInventoryOrTakeDuplicates() {
        assertTrue(UniversalGoalExecution.packTable(ToolTier.WOOD, 32, false, 0, true));
        assertTrue(UniversalGoalExecution.packTable(ToolTier.STONE, 12, true, 0, true));
        assertFalse(UniversalGoalExecution.packTable(ToolTier.NONE, 48, false, 0, true));
        assertFalse(UniversalGoalExecution.packTable(ToolTier.WOOD, 16, false, 0, true));
        assertFalse(UniversalGoalExecution.packTable(ToolTier.IRON, 48, true, 1, true));
        assertFalse(UniversalGoalExecution.packTable(ToolTier.IRON, 48, true, 0, false));
    }
}
