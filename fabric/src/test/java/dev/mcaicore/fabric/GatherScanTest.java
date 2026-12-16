package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class GatherScanTest {
    @Test void cursorCoversTheVerticalBandOnceEvenInNegativeChunks() {
        var seen = new java.util.HashSet<net.minecraft.core.BlockPos>();
        var chunk = new net.minecraft.world.level.ChunkPos(-2, 1);
        for (int i = 0; i < 15 * 256; i++) {
            var p = UniversalGoalExecution.scanCell(chunk, -4, i);
            assertTrue(p.getY() >= -10 && p.getY() <= 4);
            assertEquals(chunk, new net.minecraft.world.level.ChunkPos(p));
            assertTrue(seen.add(p));
        }
    }
}
