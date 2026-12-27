package dev.mcaicore.autonomy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ObservedLogsTest {
    private static final String OAK = "minecraft:oak_log", BIRCH = "minecraft:birch_log";

    private String source(String item, Map<String, Double> logs) {
        var result = new ResourceDependencyPlanner().plan(item, 1, Map.of(), false,
                new ResourceDependencyPlanner.ObservedLogs(logs));
        assertTrue(result.ok(), result.failureReason());
        return result.steps().getFirst().outputItem();
    }

    @Test void distanceBreaksTiesOnlyAmongAvailableInterchangeableIngredients() {
        var nearBirch = Map.of(BIRCH, 3.0, OAK, 30.0);
        assertEquals(BIRCH, source("minecraft:stick", nearBirch));
        assertEquals(OAK, source("minecraft:stick", Map.of(BIRCH, 30.0, OAK, 3.0)));
        assertEquals(OAK, source("minecraft:stick", Map.of(OAK, 30.0)));
        assertEquals(OAK, source(OAK, nearBirch));
    }
}
