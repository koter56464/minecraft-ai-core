package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GatherScanSliceTest {
    @Test void acrossRepeatedCallsChargeOnlyScanTimeAndKeepOvershoot() {
        var slice = new GatherScanSlice();
        assertEquals(300010L, slice.deadline(1,10));
        assertEquals(210000L, slice.record(10,210010));
        assertEquals(990000L, slice.deadline(1,900000));
        slice.record(900000,991000);
        assertEquals(1100000L, slice.deadline(1,1100000));
        assertEquals(1400000L, slice.deadline(2,1100000));
    }

    @Test void pruneOnlyUnreachableCubesIncludingAtNegativeCoordinates() {
        var eye = new Vec3(-.5, 3.25, .75);
        for (var p : BlockPos.betweenClosed(-7,-3,-6,6,9,7))
            assertEquals(new AABB(p).distanceToSqr(eye) <= 4.5*4.5, GatherScanSlice.inRange(eye,p,4.5));
        assertTrue(GatherScanSlice.inRange(eye, new BlockPos(-6,3,0),4.5));
    }
}
