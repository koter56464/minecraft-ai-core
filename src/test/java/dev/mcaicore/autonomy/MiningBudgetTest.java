package dev.mcaicore.autonomy;

import dev.mcaicore.autonomy.ItemRecipe.ToolTier;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.PlanStep;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.StepKind;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class MiningBudgetTest {
    @Test void turnBackBeforeSpendingTheRemainingFoodOnAnotherSearch() {
        var b = MiningBudget.estimate(ToolTier.STONE, 1, true, 48, 36, 14, 129, 149, 15, 12, 0);
        assertTrue(b.missingExitFood());
        assertTrue(b.shouldTurnBack());
        assertFalse(MiningBudget.estimate(ToolTier.STONE, 1, true, 48, 36, 14, 129, 149, 12, 12, 0)
                .shouldTurnBack());
        assertFalse(MiningBudget.estimate(ToolTier.STONE, 1, true, 48, 36, 14, 129, 149, 15, 12, 8)
                .shouldTurnBack());
        // Healthy underground miner on a winding trail (food=17, trail=171, climb=31) can still turn back.
        var winding = MiningBudget.estimate(ToolTier.IRON, 3, true, 48, 171, 31, 248, 310, 17, 12, 0);
        assertTrue(winding.missingExitFood());
        assertTrue(winding.shouldTurnBack());
    }

    @org.junit.jupiter.api.Test void surfaceOreLegCanSupplyLaterDeepWork() {
        var b = MiningBudget.estimate(ItemRecipe.ToolTier.STONE, 3, true, 48, 20, 2, 100, 100, 20, 12, 0);
        org.junit.jupiter.api.Assertions.assertEquals(14, b.departureTarget(true));
        org.junit.jupiter.api.Assertions.assertEquals(b.reserveTarget(), b.departureTarget(false));
    }
    @Test void provisionBeforeLeavingADistantSurfaceQuarryOnlyForDeepWork() {
        var remote = MiningBudget.estimate(ToolTier.WOOD,3,false,48,90,0,40,40,18,12,0);
        assertEquals(14, remote.departureTarget(true));
        assertEquals(0, remote.departureTarget(false));
        assertEquals(0, MiningBudget.estimate(ToolTier.WOOD,3,false,48,8,0,40,40,18,12,0).departureTarget(true));
        assertEquals(0, MiningBudget.estimate(ToolTier.WOOD,3,false,48,90,24,40,40,18,12,0).departureTarget(true));
    }

    @Test void shortWorkHasNoExpeditionMinimum() {
        var near = MiningBudget.estimate(ToolTier.IRON, 3, true, 12, 0, 0, 3, 3, 20, 12, 0);
        assertEquals(0, near.reserveTarget());
        assertFalse(near.missingTool());
        assertFalse(near.missingExitFood());
    }

    @Test void tierAndRouteHaveIndependentBudgets() {
        var worn = MiningBudget.estimate(ToolTier.IRON, 3, true, 48, 0, 0, 4, 4, 20, 12, 0);
        assertTrue(worn.missingTool());
        assertTrue(worn.reserveTarget() > 0);
        var spare = MiningBudget.estimate(ToolTier.IRON, 3, true, 48, 0, 0, 4, 104, 20, 12, 4);
        assertFalse(spare.missingTool());
        var wrongTier = MiningBudget.estimate(ToolTier.IRON, 3, true, 48, 0, 0, 2, 102, 20, 12, 4);
        assertTrue(wrongTier.missingTool());
        var deep = MiningBudget.estimate(ToolTier.IRON, 3, true, 48, 96, 40, 4, 104, 16, 12, 0);
        assertTrue(deep.reserveTarget() > spare.reserveTarget());
        assertTrue(deep.missingExitFood());
        assertTrue(deep.exitUses() > spare.exitUses());
    }

    @Test void laterBatchOnlyFundsLaterRecipes() {
        var catalog = RecipeCatalog.standard();
        var stone = RecipeCatalog.COBBLESTONE;
        var source = catalog.gatherSourceFor(stone).orElseThrow();
        var early = new PlanStep(StepKind.GATHER_BLOCK, stone, 3, null, source);
        var late = new PlanStep(StepKind.GATHER_BLOCK, stone, 8, null, source);
        var pick = new PlanStep(StepKind.CRAFT_3X3, "minecraft:stone_pickaxe", 1,
                catalog.recipesFor("stone_pickaxe").getFirst(), null);
        var furnace = new PlanStep(StepKind.CRAFT_3X3, RecipeCatalog.FURNACE, 1,
                catalog.recipesFor("furnace").getFirst(), null);
        var steps = List.of(early, pick, late, furnace);
        assertEquals(2, StepPreparation.at(steps, 0, "target").liveQuota(Map.of(stone, 1)));
        assertEquals(0, StepPreparation.at(steps, 2, "target").liveQuota(Map.of(stone, 23)));
        assertEquals(8, StepPreparation.at(steps, 2, stone).liveQuota(Map.of(stone, 23)));
        var joined = List.of(early, pick, furnace);
        assertEquals(3, StepPreparation.at(joined, 0, "target").liveQuota(Map.of(stone, 8)));
    }

    @Test void sparseTrailAt8257AndVerifiedLocalReturn() {
        var recorded = MiningBudget.estimate(ToolTier.IRON, 3, true, 48, 264, 0, 248, 392, 16, 12, 0);
        assertEquals(8, recorded.returnFood());
        assertEquals(12, recorded.reserveTarget());
        assertTrue(recorded.missingExitFood());
        var local = MiningBudget.estimate(ToolTier.IRON, 3, true, 48, 24, 0, 248, 392, 16, 12, 0);
        assertEquals(2, local.returnFood());
        assertFalse(local.missingExitFood());
        var full = MiningBudget.estimate(ToolTier.IRON, 3, true, 48, 264, 0, 248, 392, 16, 12, 0, 20);
        assertTrue(full.missingExitFood());
        assertEquals(4, recorded.workFood() - full.workFood());
    }
}
