package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.ReachableComponentSolver;
import dev.mcaicore.autonomy.ReachableComponentSolver.Grid;
import dev.mcaicore.autonomy.ReachableComponentSolver.Status;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ReachableComponentSolverTest {

    private record Cell(int x, int y, int z) { }

    /** Minimal voxel test grid (default: stone below y=0, air at y>=0). */
    private static final class MapGrid implements Grid {
        final Set<Cell> solids = new HashSet<>();
        final Set<Cell> water = new HashSet<>();
        final Set<Cell> unsupported = new HashSet<>();
        final Set<Cell> unloaded = new HashSet<>();
        final Set<Cell> protectedCells = new HashSet<>();
        int minX = -32, maxX = 32, minZ = -32, maxZ = 32;

        void wallX(int x, int minZ, int maxZ, int minY, int maxY) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int y = minY; y <= maxY; y++) solids.add(new Cell(x, y, z));
            }
        }

        void wallZ(int z, int minX, int maxX, int minY, int maxY) {
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) solids.add(new Cell(x, y, z));
            }
        }

        void floor(int minX, int maxX, int minZ, int maxZ, int y) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) solids.add(new Cell(x, y, z));
            }
        }

        void clearAir(int minX, int maxX, int minZ, int maxZ, int minY, int maxY) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    for (int y = minY; y <= maxY; y++) {
                        solids.remove(new Cell(x, y, z));
                        water.remove(new Cell(x, y, z));
                    }
                }
            }
        }

        void fillWater(int minX, int maxX, int minZ, int maxZ, int minY, int maxY) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    for (int y = minY; y <= maxY; y++) {
                        solids.remove(new Cell(x, y, z));
                        water.add(new Cell(x, y, z));
                    }
                }
            }
        }

        @Override public boolean isLoaded(int x, int y, int z) {
            return !unloaded.contains(new Cell(x, y, z));
        }

        @Override public boolean isWithinBounds(int x, int y, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }

        @Override public boolean isProtected(int x, int y, int z) {
            return protectedCells.contains(new Cell(x, y, z));
        }

        @Override public boolean isWater(int x, int y, int z) {
            return water.contains(new Cell(x, y, z));
        }

        @Override public boolean isPassableDry(int x, int y, int z) {
            Cell c = new Cell(x, y, z);
            return !solids.contains(c) && !water.contains(c);
        }

        @Override public boolean isStandableDry(int x, int y, int z) {
            return isPassableDry(x, y, z)
                    && isPassableDry(x, y + 1, z)
                    && solids.contains(new Cell(x, y - 1, z));
        }

        @Override public boolean isOpenWaterSurface(int x, int y, int z) {
            return water.contains(new Cell(x, y, z))
                    && isPassableDry(x, y + 1, z)
                    && isPassableDry(x, y + 2, z);
        }

        @Override public boolean isUnsupportedBlock(int x, int y, int z) {
            return unsupported.contains(new Cell(x, y, z));
        }
    }

    private static Status runToCompletion(ReachableComponentSolver solver, Grid grid) {
        long deadline = System.nanoTime() + 5_000_000_000L;
        Status st = solver.status();
        while (st == Status.BUILDING) {
            st = solver.step(grid, deadline);
        }
        return st;
    }

    private static MapGrid enclosedDryRoom(int minX, int maxX, int minZ, int maxZ) {
        MapGrid g = new MapGrid();
        g.floor(minX - 2, maxX + 2, minZ - 2, maxZ + 2, 144);
        g.wallX(minX - 1, minZ - 1, maxZ + 1, 145, 148);
        g.wallX(maxX + 1, minZ - 1, maxZ + 1, 145, 148);
        g.wallZ(minZ - 1, minX - 1, maxX + 1, 145, 148);
        g.wallZ(maxZ + 1, minX - 1, maxX + 1, 145, 148);
        return g;
    }

    @Test void enclosedDryArenaClosesAndSeparatesInternalFromExternalTargets() {
        MapGrid g = enclosedDryRoom(-3, 3, -3, 3);
        var solver = new ReachableComponentSolver();
        solver.start(0, 145, 0);
        assertEquals(Status.CLOSED, runToCompletion(solver, g));
        assertEquals(49, solver.visitedSize());
        assertTrue(solver.contains(3, 145, -3));
        assertFalse(solver.contains(5, 145, 0));
    }

    @Test void sealedWaterOverhangClosesWhileSingleOpenBypassReachesFarBank() {
        MapGrid g = new MapGrid();
        g.floor(-2, 10, -4, 4, 143);
        // Dry banks x=-2..1 and x=6..10 at y=145
        g.floor(-2, 1, -4, 4, 144);
        g.floor(6, 10, -4, 4, 144);
        // Open water x=2..5, y=144
        g.fillWater(2, 5, -4, 4, 144, 144);
        // Perimeter walls
        g.wallX(-3, -5, 5, 144, 148);
        g.wallX(11, -5, 5, 144, 148);
        g.wallZ(-5, -3, 11, 144, 148);
        g.wallZ(5, -3, 11, 144, 148);
        // Full low ceiling at waterTop+2 (y=146) across x=3..4, z=-4..4
        g.floor(3, 4, -4, 4, 146);

        var sealed = new ReachableComponentSolver();
        sealed.start(0, 145, 0);
        assertEquals(Status.CLOSED, runToCompletion(sealed, g));
        assertTrue(sealed.contains(2, 144, 0));
        assertFalse(sealed.contains(3, 144, 0));
        assertFalse(sealed.contains(8, 145, 0));

        // Opening one side lane at z=4 lets open-surface water bypass reach the far bank.
        g.solids.remove(new Cell(3, 146, 4));
        g.solids.remove(new Cell(4, 146, 4));
        var openLane = new ReachableComponentSolver();
        openLane.start(0, 145, 0);
        assertEquals(Status.CLOSED, runToCompletion(openLane, g));
        assertTrue(openLane.contains(8, 145, 0));
    }

    @Test void failsOpenOnUnloadedBoundary() {
        MapGrid g = enclosedDryRoom(-2, 2, -2, 2);
        g.unloaded.add(new Cell(3, 145, 0));
        var solver = new ReachableComponentSolver();
        solver.start(0, 145, 0);
        assertEquals(Status.OPEN, runToCompletion(solver, g));
        assertEquals("UNLOADED", solver.openReason());
    }

    @Test void failsOpenOnNodeLimit() {
        MapGrid g = enclosedDryRoom(-5, 5, -5, 5); // 121 cells
        var solver = new ReachableComponentSolver(32, 8);
        solver.start(0, 145, 0);
        assertEquals(Status.OPEN, runToCompletion(solver, g));
        assertEquals("NODE_LIMIT", solver.openReason());
    }

    @Test void failsOpenOnSliceLimitAndSupportsMultiSliceCompletion() {
        MapGrid g = enclosedDryRoom(-3, 3, -3, 3);
        var tooFewSlices = new ReachableComponentSolver(2048, 1);
        tooFewSlices.start(0, 145, 0);
        // Immediate past deadline stops after first slice without exhausting queue.
        assertEquals(Status.BUILDING, tooFewSlices.step(g, System.nanoTime() - 1));
        assertEquals(Status.OPEN, tooFewSlices.step(g, System.nanoTime() + 1_000_000_000L));
        assertEquals("SLICE_LIMIT", tooFewSlices.openReason());

        var sliced = new ReachableComponentSolver(2048, 8);
        sliced.start(0, 145, 0);
        assertEquals(Status.BUILDING, sliced.step(g, System.nanoTime() - 1));
        assertEquals(Status.CLOSED, sliced.step(g, System.nanoTime() + 1_000_000_000L));
        assertTrue(sliced.slicesUsed() >= 2);
    }

    @Test void failsOpenOnParkourGap() {
        MapGrid g = new MapGrid();
        g.floor(-2, 0, -2, 2, 144);
        g.floor(2, 4, -2, 2, 144);
        g.floor(-2, 4, -2, 2, 138); // pit bottom below gap (x=1 is 1-block gap)
        g.wallX(-3, -3, 3, 139, 148);
        g.wallX(5, -3, 3, 139, 148);
        g.wallZ(-3, -3, 5, 139, 148);
        g.wallZ(3, -3, 5, 139, 148);

        var solver = new ReachableComponentSolver();
        solver.start(0, 145, 0);
        assertEquals(Status.OPEN, runToCompletion(solver, g));
        assertEquals("PARKOUR_GAP", solver.openReason());
    }

    @Test void failsOpenOnDeepWaterDrop() {
        MapGrid g = new MapGrid();
        g.floor(-2, 0, -2, 2, 149); // elevated ledge y=150
        g.floor(1, 3, -2, 2, 140);
        g.fillWater(1, 3, -2, 2, 141, 144); // 6-block drop from y=150 to water y=144
        g.wallX(-3, -3, 3, 141, 154);
        g.wallX(4, -3, 3, 141, 154);
        g.wallZ(-3, -3, 4, 141, 154);
        g.wallZ(3, -3, 4, 141, 154);

        var solver = new ReachableComponentSolver();
        solver.start(0, 150, 0);
        assertEquals(Status.OPEN, runToCompletion(solver, g));
        assertEquals("DEEP_WATER_DROP", solver.openReason());
    }

    @Test void failsOpenOnUnsupportedBlockCardinalAndDiagonal() {
        MapGrid gCardinal = enclosedDryRoom(-2, 2, -2, 2);
        gCardinal.unsupported.add(new Cell(3, 145, 0)); // e.g. door in wall
        var s1 = new ReachableComponentSolver();
        s1.start(0, 145, 0);
        assertEquals(Status.OPEN, runToCompletion(s1, gCardinal));
        assertEquals("UNSUPPORTED_BLOCK", s1.openReason());

        MapGrid gDiag = enclosedDryRoom(-2, 2, -2, 2);
        gDiag.unsupported.add(new Cell(2, 147, 2)); // above diagonal corner step-up check
        var s2 = new ReachableComponentSolver();
        s2.start(0, 145, 0);
        assertEquals(Status.OPEN, runToCompletion(s2, gDiag));
        assertEquals("UNSUPPORTED_BLOCK", s2.openReason());
    }

    @Test void failsOpenOnDeepOrLowCeilingWaterStart() {
        MapGrid g = new MapGrid();
        g.floor(-2, 2, -2, 2, 142);
        g.fillWater(-2, 2, -2, 2, 143, 145); // player at y=144 is submerged (y+1 is water)
        var solver = new ReachableComponentSolver();
        solver.start(0, 144, 0);
        assertEquals(Status.OPEN, runToCompletion(solver, g));
        assertEquals("DEEP_OR_FLOW_WATER", solver.openReason());
    }

    @Test void safeThreeBlockDropIsReachableInsideClosedComponent() {
        MapGrid g = new MapGrid();
        g.floor(-2, 0, -2, 2, 147); // stand y=148
        g.floor(1, 3, -2, 2, 144);  // stand y=145 (drop = 3)
        g.wallX(-3, -3, 3, 145, 152);
        g.wallX(4, -3, 3, 145, 152);
        g.wallZ(-3, -3, 4, 145, 152);
        g.wallZ(3, -3, 4, 145, 152);

        var solver = new ReachableComponentSolver();
        solver.start(0, 148, 0);
        assertEquals(Status.CLOSED, runToCompletion(solver, g));
        assertTrue(solver.contains(2, 145, 0));
    }
}
