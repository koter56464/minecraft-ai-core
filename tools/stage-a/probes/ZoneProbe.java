package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ZoneProbe {
    private static final String DIM = "minecraft:overworld";
    private final WorldKnowledgeStore store = new WorldKnowledgeStore(null,"lab",null);
    private void add(int x) {
        store.addProtectedZone(new WorldKnowledgeStore.ProtectedZone(DIM,new BlockPos(x,64,0),6,"manual"));
    }
    private boolean inside(int x) { return store.isInsideProtectedZone(DIM,new BlockPos(x,64,0)); }

    @Test void overlapPreservesEdge() {
        add(0);
        add(4);
        assertTrue(inside(10));
    }
    @Test void distanceDoesNotOverflow() {
        add(0);
        assertFalse(inside(65536));
    }
    @Test void manualZoneSurvivesCapacityPressure() {
        add(0);
        for (int i=1;i<=64;i++) add(20*i);
        assertTrue(inside(0));
    }
    @Test void distinctWorldsHaveDistinctKeys() {
        assertNotEquals(WorldKnowledgeStore.sanitizeWorldKey("sp_Дом_123"),
                        WorldKnowledgeStore.sanitizeWorldKey("sp_Мир_123"));
    }
}
