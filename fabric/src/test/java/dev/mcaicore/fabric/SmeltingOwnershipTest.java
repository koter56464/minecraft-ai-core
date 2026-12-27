package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.ItemRecipe;
import dev.mcaicore.autonomy.RecipeCatalog;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SmeltingOwnershipTest {
    private static final String RAW = RecipeCatalog.RAW_IRON;
    private static final String FUEL = RecipeCatalog.COAL;
    private static final String OUTPUT = RecipeCatalog.IRON_INGOT;
    private static final ItemRecipe RECIPE = ItemRecipe.smelting(OUTPUT, RAW, FUEL);

    @Test void foreignOrUnexplainedContentsAreRejectedBeforeAnyClick() {
        assertTrue(ClientSmeltingExecutor.matchesBatch(RECIPE, 0, 0, 0, "", 0, "", 0, "", 0));
        assertFalse(ClientSmeltingExecutor.matchesBatch(RECIPE, 0, 0, 0, RAW, 1, "", 0, "", 0));
        assertFalse(ClientSmeltingExecutor.matchesBatch(RECIPE, 0, 0, 0, "", 0, FUEL, 1, "", 0));
        assertFalse(ClientSmeltingExecutor.matchesBatch(RECIPE, 0, 0, 0, "", 0, "", 0, OUTPUT, 1));
        assertFalse(ClientSmeltingExecutor.matchesBatch(RECIPE, 3, 1, 0, "minecraft:beef", 3, FUEL, 1, "", 0));
        assertFalse(ClientSmeltingExecutor.matchesBatch(RECIPE, 3, 1, 0, RAW, 3, "minecraft:charcoal", 1, "", 0));
        assertFalse(ClientSmeltingExecutor.matchesBatch(RECIPE, 3, 1, 0, RAW, 2, "", 0, OUTPUT, 2));
        assertFalse(ClientSmeltingExecutor.matchesBatch(RECIPE, 3, 1, 1, RAW, 1, "", 0, "minecraft:gold_ingot", 1));
    }

    @Test void resumedBatchAccountsForPartiallyLoadedCookedAndCollectedItems() {
        assertTrue(ClientSmeltingExecutor.matchesBatch(RECIPE, 2, 0, 0, RAW, 2, "", 0, "", 0));
        assertTrue(ClientSmeltingExecutor.matchesBatch(RECIPE, 3, 1, 0, RAW, 3, FUEL, 1, "", 0));
        assertTrue(ClientSmeltingExecutor.matchesBatch(RECIPE, 3, 1, 1, RAW, 1, "", 0, OUTPUT, 1));
        assertTrue(ClientSmeltingExecutor.matchesBatch(RECIPE, 3, 1, 1, "", 0, "", 0, OUTPUT, 2));
        assertTrue(ClientSmeltingExecutor.matchesBatch(RECIPE, 3, 1, 3, "", 0, "", 0, "", 0));
    }
}
