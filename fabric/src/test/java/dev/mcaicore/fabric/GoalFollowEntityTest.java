package dev.mcaicore.fabric;

import dev.mcaicore.fabric.FoodSurvivalExecutor.FollowTarget;
import dev.mcaicore.fabric.FoodSurvivalExecutor.GoalFollowEntity;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class GoalFollowEntityTest {
    @Test
    void baritoneCanOnlyReachOnePublishedRecordOfPrimitives() {
        var fields = Arrays.stream(GoalFollowEntity.class.getDeclaredFields())
                .filter(field -> !Modifier.isStatic(field.getModifiers())).toList();
        assertEquals(1, fields.size());
        assertEquals(FollowTarget.class, fields.getFirst().getType());
        assertTrue(Modifier.isVolatile(fields.getFirst().getModifiers()));
        assertTrue(FollowTarget.class.isRecord());
        for (var component : FollowTarget.class.getRecordComponents()) {
            assertTrue(component.getType().isPrimitive(), component.getName());
        }
    }

    @Test
    void preservesContainingBlockAndInclusiveThreeDimensionalCenterDistance() {
        var goal = new GoalFollowEntity(new FollowTarget(-0.01, -1.99, -3.1, -1, -2, -4, 0.01));
        assertTrue(goal.isInGoal(-1, -2, -4));
        assertFalse(goal.isInGoal(0, -2, -4));
        goal.update(new FollowTarget(3.5, 64.5, 5.5, 3, 64, 5, 4));
        assertFalse(goal.isInGoal(-1, -2, -4));
        assertTrue(goal.isInGoal(3, 66, 5));
        assertFalse(goal.isInGoal(4, 66, 5));
        goal.update(new FollowTarget(3.5, 64.5, 5.5, 3, 64, 5, 1));
        assertFalse(goal.isInGoal(3, 66, 5));
    }

    @Test
    void onlyStalePathGetsFreshGoalIdentityForBaritoneRevalidation() {
        var end = new net.minecraft.core.BlockPos(0, 64, 0);
        var goal = new GoalFollowEntity(new FollowTarget(3, 64.5, .5, 3, 64, 0, 1));
        assertNull(goal.replacementIfStale(end));
        goal.update(new FollowTarget(3.1, 64.5, .5, 3, 64, 0, 1));
        var replacement = goal.replacementIfStale(end);
        assertNotNull(replacement);
        assertNotSame(goal, replacement);
        goal.update(new FollowTarget(8, 64, 0, 8, 64, 0, 1));
        assertTrue(replacement.isInGoal(3, 64, 0));
        assertFalse(replacement.isInGoal(8, 64, 0));
    }

    @Test
    void backgroundReaderNeverSeesCoordinatesFromDifferentTicks() throws Exception {
        var east = new FollowTarget(8.5, 64.5, 0.5, 8, 64, 0, 1);
        var south = new FollowTarget(0.5, 64.5, 8.5, 0, 64, 8, 1);
        var goal = new GoalFollowEntity(east);
        var started = new CountDownLatch(1);
        var reader = new FutureTask<Void>(() -> {
            assertTrue(goal.isInGoal(8, 64, 0));
            started.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            boolean sawSouth = false;
            for (int i = 0; i < 100_000 || !sawSouth; i++) {
                assertFalse(goal.isInGoal(0, 64, 0));
                assertFalse(goal.isInGoal(8, 64, 8));
                sawSouth |= goal.isInGoal(0, 64, 8);
                if (!sawSouth && System.nanoTime() >= deadline) fail("Worker never saw the updated goal");
            }
        }, null);
        net.minecraft.util.Util.backgroundExecutor().execute(reader);
        assertTrue(started.await(5, TimeUnit.SECONDS));
        for (int i = 0; i < 100_000; i++) goal.update((i & 1) == 0 ? east : south);
        reader.get(5, TimeUnit.SECONDS);
        assertTrue(goal.isInGoal(0, 64, 8));
        assertFalse(goal.isInGoal(8, 64, 0));
    }
}
