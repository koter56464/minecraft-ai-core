package dev.mcaicore.fabric;

import baritone.api.IBaritone;
import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.C4OakMission.Step;
import dev.mcaicore.fabric.server.IntegratedServerProvenance.OakDropLink;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static dev.mcaicore.C4OakMission.Phase.MINING;
import static dev.mcaicore.C4OakMission.Phase.SELECTING_TARGET;

final class C4PickupTest {
    @Test void shelfContactRequiresVanillaOverlapBeforeTheWall() {
        var shelf = new PickupTerrain.Shelf(new Point(0, 0, 0), net.minecraft.core.Direction.NORTH);
        var body = new AABB(.2, 0, .2, .8, 1.8, .8);
        var drop = new AABB(.375, 1, -1.175, .625, 1.25, -.925);
        assertTrue(shelf.reachable(body, drop));
        assertTrue(shelf.reachable(body, drop.move(-.64, 0, 0)));
        assertFalse(shelf.reachable(body, drop.move(-1.3, 0, 0)));
        assertFalse(shelf.reachable(body, drop.move(0, 0, -.1)));
        assertTrue(shelf.reachable(body, drop.move(0, 0, .22)));
        assertFalse(shelf.reachable(body, drop.move(0, 0, .4)));
        assertFalse(shelf.reachable(body, drop.move(0, 2, 0)));
        assertFalse(shelf.reachable(body, drop.move(2, 0, 0)));
    }

    @Test void soleShelfGoalCanStopJustOutsidePickupRangeDespiteCentreOverlap() {
        var shelf = new PickupTerrain.Shelf(new Point(46, 78, -40), net.minecraft.core.Direction.SOUTH);
        var centre = new AABB(46.2, 78, -39.8, 46.8, 79.8, -39.2);
        var drop = new AABB(45.610, 79, -38.295, 45.860, 79.25, -38.045);
        var stopped = centre.move(0, 0, -.11);
        assertTrue(C4FabricExecution.canTouch(centre, drop));
        assertFalse(C4FabricExecution.canTouch(stopped, drop));
        assertTrue(shelf.reachable(centre, drop));
        assertTrue(C4FabricExecution.canTouch(stopped.move(0, 0, .09), drop));
        assertFalse(shelf.reachable(centre, drop.move(0, 0, .4)));
    }

    @Test void canopyContactNeedsAnInwardStepAndNeverRenewsItsBudget() {
        var feet = new BlockPos(14, 84, -23);
        var body = new AABB(14.35, 84, -22.95, 14.95, 85.8, -22.35);
        var drop = new AABB(12.9984, 84, -21.4615, 13.2484, 84.25, -21.2115);
        assertTrue(PickupTerrain.shortContact(body, drop, feet, 49));
        assertFalse(PickupTerrain.shortContact(body, drop, feet, -49));
        assertFalse(PickupTerrain.shortContact(body, drop.move(-.2, 0, 0), feet, 49));
        assertFalse(PickupTerrain.shortContact(body.move(-.2, 0, 0), drop, feet, 49));
        var pending = new GatherDrops.Pending(feet, 0, 0);
        assertFalse(pending.canAlignForContact(1));
        pending.recordLocalFailure("STOPPED_WITHOUT_VERIFIED_ARRIVAL", 2);
        assertTrue(pending.canAlignForContact(10));
        assertFalse(pending.canAlignForContact(26));
        pending.contactStepIssued(27);
        assertTrue(pending.waitingForContact(feet, 28));
        assertFalse(pending.canAlignForContact(40));
    }

    private static final Point START = new Point(0, 64, 0);
    private static final Point NEAR_SIDE = new Point(1, 64, 0);
    private static final Point OTHER_SIDE = new Point(1, 64, 1);
    private static final Vec3 PLAYER_FEET = new Vec3(.5, 64, .5);
    private static final AABB PLAYER = new AABB(.2, 64, .2, .8, 65.8, .8);
    private static final AABB OFFSET_DROP = new AABB(2.5, 64, .85, 2.75, 64.25, 1.1);

    @Test
    void selectsReachableCellForOffsetDropAndRetriesFromAnotherCell() {
        var pickup = new C4FabricExecution.Pickup(new Point(0, 67, 0), 100);
        assertTrue(pickup.beginAttempt(101));
        assertTrue(pickup.cellCanTouch(NEAR_SIDE, PLAYER, PLAYER_FEET, OFFSET_DROP));
        pickup.failedAt(NEAR_SIDE, "NO_PICKUP_AT_CELL");
        assertTrue(pickup.beginAttempt(122));
        assertFalse(pickup.cellCanTouch(NEAR_SIDE, PLAYER, PLAYER_FEET, OFFSET_DROP));
        assertTrue(pickup.cellCanTouch(OTHER_SIDE, PLAYER, PLAYER_FEET, OFFSET_DROP));
        pickup.failedAt(OTHER_SIDE, "NO_PICKUP_AT_CELL");
        assertFalse(pickup.beginAttempt(143));
    }

    @Test
    void standablePickupGeometryDoesNotMakeBlockedOrElevatedDropReachable() {
        var pickup = new C4FabricExecution.Pickup(new Point(0, 67, 0), 0);
        assertTrue(pickup.cellCanTouch(NEAR_SIDE, PLAYER, PLAYER_FEET, OFFSET_DROP));
        assertFalse(pickup.cellCanTouch(START, PLAYER, PLAYER_FEET, OFFSET_DROP));
        assertFalse(pickup.cellCanTouch(NEAR_SIDE, PLAYER, PLAYER_FEET, OFFSET_DROP.move(0, 3, 0)));
    }

    @Test
    void deadlineDoesNotResetOnRetry() {
        var pickup = new C4FabricExecution.Pickup(new Point(0, 67, 0), 100);
        assertTrue(pickup.beginAttempt(101));
        pickup.failedAt(null, "NO_SAFE_PATH");
        assertFalse(pickup.expired(219));
        assertTrue(pickup.expired(220));
        assertFalse(pickup.beginAttempt(220));
    }

    @Test
    void lateLinkAfterFailedApproachGetsPickupBeforeExactlyOneExclusion() {
        var events = new ArrayList<String>();
        var actor = actor(events);
        var link = historicalLink();
        assertEquals(MINING, actor.miningStep(100, null, ignored -> fail(), () ->
                actor.deferTreeExit(100, C4FabricExecution.TreeExit.UNREACHABLE),
                ignored -> fail("Tree excluded immediately")).phase());
        for (int tick = 101; tick < 103; tick++) {
            assertEquals(MINING, actor.miningStep(tick, null, ignored -> fail(),
                    () -> fail("Mining resumed during deferral"), ignored -> fail("Excluded before link")).phase());
        }
        Function<OakDropLink, C4FabricExecution.PickupView> absent = committed -> {
            assertEquals(link, committed);
            return null;
        };
        for (int tick = 103; tick < 123; tick++) {
            assertEquals(MINING, actor.miningStep(tick, link, absent, () -> fail("Mining resumed during pickup"),
                    ignored -> fail("Excluded before visibility deadline")).phase());
        }
        assertEquals(SELECTING_TARGET, actor.miningStep(123, link, absent, () -> fail("Resumed failed route"), exit -> {
            assertEquals(C4FabricExecution.TreeExit.UNREACHABLE, exit);
            events.add("TARGET_EXCLUDED");
            return new Step(SELECTING_TARGET, null);
        }).phase());
        actor.miningStep(124, link, ignored -> fail("Queued the same break again"),
                () -> new Step(MINING, null), ignored -> fail("Excluded twice"));
        assertEquals(List.of("pickup_skipped", "TARGET_EXCLUDED"), events);
    }

    @Test
    void ordinaryBreakStartsOnePickupAndLateClientEntityGetsItsOwnVisibilityWindow() {
        var events = new ArrayList<String>();
        var actor = actor(events);
        var link = historicalLink();
        assertEquals(MINING, actor.miningStep(100, null, ignored -> fail(), () -> {
            actor.observedRemoval(new Point(116, 69, 104), 100);
            return new Step(MINING, null);
        }, ignored -> fail()).phase());
        actor.miningStep(118, link, ignored -> null, () -> fail(), ignored -> fail());
        actor.miningStep(121, link, ignored -> null, () -> fail("Used the local break's visibility deadline"),
                ignored -> fail());
        var item = new C4FabricExecution.PickupView(link.entities().getFirst(), new Vec3(.7, 64, .6),
                new AABB(.6, 64, .5, .8, 64.25, .7), PLAYER_FEET, PLAYER);
        actor.miningStep(137, link, ignored -> item, () -> fail("Didn't try the visible drop"), ignored -> fail());
        actor.miningStep(138, link, ignored -> item, () -> fail(), ignored -> fail());
        var closed = new OakDropLink(link.breakId(), link.block(), List.of());
        actor.miningStep(139, closed, ignored -> fail(), () -> new Step(MINING, null), ignored -> fail());
        actor.miningStep(140, closed, ignored -> fail(), () -> new Step(MINING, null), ignored -> fail());
        assertEquals(List.of("pickup_attempt", "pickup_link_closed"), events);
    }

    @Test
    void cancellingAdapterStopsPickupAndDropsDeferredExclusion() {
        var events = new ArrayList<String>();
        var actor = actor(events);
        var link = historicalLink();
        actor.deferTreeExit(100, C4FabricExecution.TreeExit.UNREACHABLE);
        var item = new C4FabricExecution.PickupView(link.entities().getFirst(), new Vec3(2.6, 64, 1),
                OFFSET_DROP, PLAYER_FEET, PLAYER);
        actor.miningStep(103, link, ignored -> item, () -> fail(), ignored -> fail());
        assertEquals(List.of("pickup_attempt"), events);

        var nav = new FabricBaritonePort(null, stubBaritone(IBaritone.class, events));
        nav.onPrototypeCancel(actor::stop);
        nav.cancelBaritoneRoute();
        assertTrue(events.containsAll(List.of("cancelEverything", "cancel", "onLostControl", "clearAllKeys")));
        assertEquals(MINING, actor.miningStep(150, link, ignored -> fail("Stale pickup after stop"),
                () -> new Step(MINING, null), ignored -> fail("Stale exclusion after stop")).phase());
    }

    @Test
    void airborneDropWaitsToLandBeforeBurningAttemptsAndUnreachableClassificationPreventsRequeue() {
        var events = new ArrayList<String>();
        var actor = actor(events);
        var link1 = new OakDropLink(UUID.randomUUID(), new BlockPos(10, 68, 10), List.of(UUID.randomUUID()));
        var link2 = new OakDropLink(UUID.randomUUID(), new BlockPos(10, 66, 10), List.of(UUID.randomUUID()));
        var falling = new C4FabricExecution.PickupView(link1.entities().getFirst(), new Vec3(.7, 64.5, .6),
                new AABB(.6, 64.4, .5, .8, 64.65, .7), PLAYER_FEET, PLAYER, true);

        // Crossing the pickup volume mid-flight must not consume a routing attempt.
        for (int tick = 100; tick < 110; tick++) {
            assertEquals(MINING, actor.miningStep(tick, link1, ignored -> falling,
                    () -> fail("Mining resumed while waiting for airborne drop"), ignored -> fail()).phase());
        }
        assertTrue(events.isEmpty(), "Airborne drop must not burn pickup attempts while falling");

        // Once landed within touch range, attempt 1 starts cleanly and completes when server closes link.
        var landed = new C4FabricExecution.PickupView(link1.entities().getFirst(), new Vec3(.7, 64, .6),
                new AABB(.6, 64, .5, .8, 64.25, .7), PLAYER_FEET, PLAYER, false);
        assertEquals(MINING, actor.miningStep(110, link1, ignored -> landed, () -> fail(), ignored -> fail()).phase());
        assertEquals(List.of("pickup_attempt"), events);

        var closed1 = new OakDropLink(link1.breakId(), link1.block(), List.of());
        assertEquals(MINING, actor.miningStep(111, closed1, ignored -> fail(),
                () -> new Step(MINING, null), ignored -> fail()).phase());
        assertEquals(List.of("pickup_attempt", "pickup_link_closed"), events);

        // Second task-owned drop is selected from activeDrops and classified UNREACHABLE after visibility timeout.
        assertEquals(link2, actor.selectActiveDropLink(List.of(link2), closed1));
        for (int tick = 112; tick < 132; tick++) {
            assertEquals(MINING, actor.miningStep(tick, link2, ignored -> null,
                    () -> fail("Mining resumed during second drop pickup"), ignored -> fail()).phase());
        }
        assertEquals(MINING, actor.miningStep(132, link2, ignored -> null,
                () -> new Step(MINING, null), ignored -> fail()).phase());
        assertEquals(List.of("pickup_attempt", "pickup_link_closed", "pickup_skipped"), events);
        // Once classified UNREACHABLE, link2 is no longer selected from activeDrops.
        assertNull(actor.selectActiveDropLink(List.of(link2), link2));
    }

    private static OakDropLink historicalLink() {
        return new OakDropLink(UUID.fromString("222a0e5f-892f-4598-b650-89c1184dc75c"),
                new BlockPos(116, 69, 104),
                List.of(UUID.fromString("d3613428-5fdc-4549-98c0-89574679b610")));
    }

    private static C4FabricExecution actor(List<String> events) {
        var logger = (Logger) Proxy.newProxyInstance(Logger.class.getClassLoader(), new Class<?>[]{Logger.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("info") && args[0] instanceof String message
                            && message.startsWith("MCAICORE C4 pickup_")) events.add(message.split(" ")[2]);
                    return null;
                });
        return new C4FabricExecution(null, null, null, () -> { }, () -> null, logger);
    }

    private static <T> T stubBaritone(Class<T> type, List<String> events) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            events.add(method.getName());
            if (method.getReturnType() == boolean.class) return method.getName().equals("cancelEverything");
            if (method.getReturnType().isInterface() && method.getName().endsWith("Process")
                    || method.getName().equals("getPathingBehavior")
                    || method.getName().equals("getInputOverrideHandler")) return stubBaritone(method.getReturnType(), events);
            return null;
        }));
    }

}
