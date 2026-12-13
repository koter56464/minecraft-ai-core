package dev.mcaicore.fabric;

import java.util.List;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class MiningReturnTest {
    @Test void previousQuarryTripIsNotPartOfTheNextReturn() {
        var home = new BlockPos(0, 77, 0);
        var quarry = home.west(48);
        var table = home.east(3);
        assertEquals(3, UniversalGoalExecution.returnDistance(home, List.of(quarry), table));
        assertEquals(0, UniversalGoalExecution.returnDistance(home, List.of(quarry), home));
        assertEquals(35, UniversalGoalExecution.returnDistance(home,
                List.of(quarry, table, table.north(12)), table.north(12).below(20)));
    }
}
