package dev.mcaicore.fabric;

import dev.mcaicore.BaritonePort;
import dev.mcaicore.BlockValidationPort;
import dev.mcaicore.ControlManager;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.GuardPort;
import dev.mcaicore.SafetyReading;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.autonomy.EnchantingPolicy;
import dev.mcaicore.autonomy.RecipeCatalog;
import dev.mcaicore.autonomy.ResourceDependencyPlanner;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.StepKind;
import dev.mcaicore.autonomy.UniversalGoalMission;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.entity.EquipmentSlot;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class EnchantingKitPlannerTest {

    @Test void plannerResolvesDiamondSwordBookTableAndChunkedBookshelves() {
        var planner = new ResourceDependencyPlanner();

        var sword = planner.plan(RecipeCatalog.DIAMOND_SWORD, 1, Map.of(), true, true, s -> true);
        assertTrue(sword.ok(), sword.failureReason());
        assertEquals(RecipeCatalog.DIAMOND_SWORD, sword.steps().getLast().outputItem());

        var book = planner.plan(RecipeCatalog.BOOK, 1, Map.of(), false, false, s -> true);
        assertTrue(book.ok(), book.failureReason());
        assertTrue(book.steps().stream().anyMatch(s -> s.kind() == StepKind.HUNT_MOB
                && RecipeCatalog.LEATHER.equals(s.outputItem())));
        assertTrue(book.steps().stream().anyMatch(s -> s.kind() == StepKind.GATHER_BLOCK
                && RecipeCatalog.SUGAR_CANE.equals(s.outputItem())));

        var table = planner.plan(RecipeCatalog.ENCHANTING_TABLE, 1,
                Map.of(RecipeCatalog.DIAMOND, 2, RecipeCatalog.OBSIDIAN, 4, RecipeCatalog.BOOK, 1),
                true, true, s -> true);
        assertTrue(table.ok(), table.failureReason());
        assertEquals(List.of(StepKind.CRAFT_3X3), table.steps().stream().map(ResourceDependencyPlanner.PlanStep::kind).toList());

        var tableFromRaw = planner.plan(RecipeCatalog.ENCHANTING_TABLE, 1,
                Map.of(RecipeCatalog.DIAMOND_PICKAXE, 1), false, false, s -> true);
        assertTrue(tableFromRaw.ok(), tableFromRaw.failureReason());
        assertTrue(tableFromRaw.steps().stream().anyMatch(s -> s.kind() == StepKind.GATHER_BLOCK
                && RecipeCatalog.OBSIDIAN.equals(s.outputItem()) && s.targetAmount() == 4));
        assertTrue(tableFromRaw.steps().stream().anyMatch(s -> s.kind() == StepKind.HUNT_MOB
                && RecipeCatalog.LEATHER.equals(s.outputItem())));

        var shelves = planner.plan(RecipeCatalog.BOOKSHELF, 15, Map.of(), true, true, s -> true);
        assertTrue(shelves.ok(), shelves.failureReason());
        for (var step : shelves.steps()) {
            if (step.kind() == StepKind.GATHER_BLOCK || step.kind() == StepKind.HUNT_MOB) {
                assertTrue(step.targetAmount() >= 1 && step.targetAmount() <= ResourceDependencyPlanner.MAX_TARGET_COUNT,
                        "Gather/hunt step exceeded MAX_TARGET_COUNT: " + step);
            }
        }
        int totalSugarCane = shelves.steps().stream()
                .filter(s -> s.kind() == StepKind.GATHER_BLOCK && RecipeCatalog.SUGAR_CANE.equals(s.outputItem()))
                .mapToInt(ResourceDependencyPlanner.PlanStep::targetAmount).sum();
        int totalLeather = shelves.steps().stream()
                .filter(s -> s.kind() == StepKind.HUNT_MOB && RecipeCatalog.LEATHER.equals(s.outputItem()))
                .mapToInt(ResourceDependencyPlanner.PlanStep::targetAmount).sum();
        assertEquals(135, totalSugarCane);
        assertEquals(45, totalLeather);

        var lapis = planner.plan(RecipeCatalog.LAPIS_LAZULI, 18, Map.of(), false, false, s -> true);
        assertTrue(lapis.ok(), lapis.failureReason());
        assertTrue(lapis.steps().stream().anyMatch(s -> s.kind() == StepKind.GATHER_BLOCK
                && RecipeCatalog.LAPIS_LAZULI.equals(s.outputItem())));
    }

    @Test void enchantingPolicyComputesShelvesLapisAndButtonSelection() {
        assertEquals(0, EnchantingPolicy.requiredBookshelves(0));
        assertEquals(0, EnchantingPolicy.requiredBookshelves(1));
        assertEquals(5, EnchantingPolicy.requiredBookshelves(10));
        assertEquals(10, EnchantingPolicy.requiredBookshelves(20));
        assertEquals(15, EnchantingPolicy.requiredBookshelves(30));

        assertEquals(0, EnchantingPolicy.requiredLapisForLevel(0));
        assertEquals(1, EnchantingPolicy.requiredLapisForLevel(1));
        assertEquals(2, EnchantingPolicy.requiredLapisForLevel(15));
        assertEquals(3, EnchantingPolicy.requiredLapisForLevel(30));

        int[] costs = {7, 15, 30};
        assertEquals(2, EnchantingPolicy.chooseButton(costs, 30, 3, 30));
        assertEquals(-1, EnchantingPolicy.chooseButton(costs, 29, 3, 30));
        assertEquals(-1, EnchantingPolicy.chooseButton(costs, 30, 2, 30));
        assertEquals(1, EnchantingPolicy.chooseButton(costs, 20, 2, 10));
        assertEquals(0, EnchantingPolicy.chooseBestAvailableButton(costs, 10, 1));
    }

    @Test void kitExpeditionsBuildFullOrderedSequence() {
        var full30 = KitExpeditions.build(EnchantingPolicy.KitType.DIAMOND_FULL, 30, 48);
        assertEquals(9, full30.size());
        assertEquals(RecipeCatalog.ENCHANTING_TABLE, full30.get(0).item());
        assertEquals(RecipeCatalog.BOOKSHELF, full30.get(1).item());
        assertEquals(15, full30.get(1).count());
        assertEquals(RecipeCatalog.LAPIS_LAZULI, full30.get(2).item());
        assertEquals(18, full30.get(2).count());
        assertEquals(RecipeCatalog.DIAMOND_PICKAXE, full30.get(3).item());
        assertNull(full30.get(3).equip());
        assertEquals(30, full30.get(3).minEnchantLevel());
        assertEquals(EquipmentSlot.HEAD, full30.get(5).equip());
        assertEquals(EquipmentSlot.CHEST, full30.get(6).equip());
        assertEquals(EquipmentSlot.LEGS, full30.get(7).equip());
        assertEquals(EquipmentSlot.FEET, full30.get(8).equip());

        var armor0 = KitExpeditions.build(EnchantingPolicy.KitType.DIAMOND_ARMOR, 0, 32);
        assertEquals(4, armor0.size());
        assertEquals("minecraft:diamond_helmet", armor0.get(0).item());
        assertEquals(0, armor0.get(0).minEnchantLevel());

        var existingRoom = KitExpeditions.build(EnchantingPolicy.KitType.DIAMOND_FULL, 30, 48, true, 15);
        assertEquals(7, existingRoom.size());
        assertEquals(RecipeCatalog.LAPIS_LAZULI, existingRoom.get(0).item());
        assertEquals(RecipeCatalog.DIAMOND_PICKAXE, existingRoom.get(1).item());
    }

    @Test void missionRunsFinalizationForAlreadyOwnedItemWhenRequired() {
        Map<String, Integer> inv = new HashMap<>();
        inv.put(RecipeCatalog.DIAMOND_PICKAXE, 1);
        AtomicInteger finalized = new AtomicInteger();

        GuardPort port = (GuardPort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{GuardPort.class}, (p, m, args) -> switch (m.getName()) {
                    case "inventorySnapshot" -> Map.copyOf(inv);
                    case "inventoryCount" -> inv.getOrDefault(args[0], 0);
                    case "hasUsablePickaxe", "isGuardSafetyRestored" -> true;
                    case "readSafety" -> new SafetyReading(true, false, false, 300, 300,
                            20, true, true, false, true, false, true);
                    default -> m.getReturnType() == boolean.class ? false : m.getReturnType() == int.class ? 0 : null;
                });
        BaritonePort baritone = (BaritonePort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{BaritonePort.class}, (p, m, args) ->
                        m.getReturnType() == boolean.class ? false : StatusSnapshot.BaritoneStatus.INACTIVE);

        var engine = new CoreEngine(port, baritone, id -> new BlockValidationPort.Block(false, 1.5f, id));
        new ControlManager(engine, port);
        for (int t = 0; t < CoreEngine.SETTLE_TICKS + 2; t++) {
            engine.observeWorldTick("s1", new CoreEngine.WorldTick(
                    true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
            engine.tick();
        }

        var actuator = new UniversalGoalMission.Actuator() {
            @Override public Map<String, Integer> inventorySnapshot() { return inv; }
            @Override public boolean hasNearbyCraftingTable() { return true; }
            @Override public boolean needsFinalization(String target) {
                return RecipeCatalog.DIAMOND_PICKAXE.equals(target) && finalized.get() == 0;
            }
            @Override public UniversalGoalMission.StepTickResult finalizeEquipment(String target, long tick) {
                finalized.incrementAndGet();
                return UniversalGoalMission.StepTickResult.COMPLETED;
            }
            @Override public void beginStep(ResourceDependencyPlanner.PlanStep step, int r, long tick) { }
            @Override public UniversalGoalMission.StepTickResult tickStep(ResourceDependencyPlanner.PlanStep step, long tick) {
                return UniversalGoalMission.StepTickResult.COMPLETED;
            }
            @Override public void pause() { }
            @Override public void stop() { }
        };

        var mission = new UniversalGoalMission(engine, actuator, msg -> { });
        var snap = engine.statusSnapshot();
        assertTrue(mission.start(snap.sessionId(), snap.controlEpoch(), RecipeCatalog.DIAMOND_PICKAXE, 1, 24));
        assertTrue(mission.active());
        assertEquals(UniversalGoalMission.Phase.RETURNING_HOME, mission.state().phase());
        mission.tick();
        assertEquals(1, finalized.get());
        assertEquals(UniversalGoalMission.Phase.SUCCEEDED, mission.state().phase());
        assertFalse(mission.active());
    }
}
