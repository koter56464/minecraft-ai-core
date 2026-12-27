package dev.mcaicore.fabric;

import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.item.Items;

/**
 * Positive recovery controls for the walking planner (NEON-97).
 * Ensures unreachable-target pruning never causes premature abandonment when a real detour
 * alternative or a back-side elevation-changing passage exists.
 */
public final class PlannerRecoveryGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        String scene = System.getProperty("mcaicore.planner.scene", "detour_alternative");
        boolean[] picked = {false};
        double[] maxX = {0};
        double[] maxZ = {0};
        int[] peakY = {145};
        int[] ticks = {0};
        try {
            WalkReturnGameTest.run(ctx, 461549679033722408L, "0,145,0,-90", p -> {
                ticks[0]++;
                maxX[0] = Math.max(maxX[0], p.getX());
                maxZ[0] = Math.max(maxZ[0], Math.abs(p.getZ()));
                peakY[0] = Math.max(peakY[0], p.getBlockY());
                picked[0] |= p.getInventory().countItem(Items.OAK_LOG) > 0;
            }, c -> build(c, scene));
        } finally {
            System.out.println("PLANNER_RECOVERY scene=" + scene + " ticks=" + ticks[0]
                    + " picked=" + picked[0] + " maxX=" + maxX[0] + " maxAbsZ=" + maxZ[0]
                    + " peakY=" + peakY[0]);
        }
        if (!picked[0]) throw new AssertionError("Did not pick up oak_log in " + scene);
        if (scene.equals("detour_alternative") && maxX[0] < 24) {
            throw new AssertionError("Did not reach detour alternative log");
        }
        if (scene.equals("backside_passage") && (maxX[0] < 16 || maxZ[0] < 4)) {
            throw new AssertionError("Did not take backside detour passage");
        }
    }

    private static void build(Consumer<String> c, String scene) {
        c.accept("fill -6 145 -9 34 156 9 air");
        c.accept("fill -6 140 -9 34 144 9 stone");
        // Enclosed arena walls
        c.accept("fill -6 145 -9 34 155 -9 stone");
        c.accept("fill -6 145 9 34 155 9 stone");
        c.accept("fill -6 145 -8 -6 155 8 stone");
        c.accept("fill 34 145 -8 34 155 8 stone");
        switch (scene) {
            case "detour_alternative" -> {
                // Close oak log sealed in a solid stone cage (front/sides/top closed).
                c.accept("fill 10 145 -2 14 148 2 stone");
                c.accept("setblock 12 145 0 oak_log");
                // Dividing wall forcing a detour around the south side (z=5..8) to a reachable log.
                c.accept("fill 20 145 -8 20 152 4 stone");
                c.accept("setblock 28 145 0 oak_log");
            }
            case "backside_passage" -> {
                // Single target log shielded from the front and both near flanks; only open
                // entrance is on the far (+X) side past a raised stone step (Y=146).
                c.accept("fill 8 145 -4 15 151 -1 stone");
                c.accept("fill 8 145 1 15 151 4 stone");
                c.accept("fill 8 145 0 13 151 0 stone");
                // Leave 2-block headroom over (14..15, 145, 0) so the player can step in to pick up.
                c.accept("fill 14 147 0 15 151 0 stone");
                c.accept("setblock 14 145 0 oak_log");
                // Slight elevated shelf on the back-side detour to require Y change (145->146->145).
                c.accept("fill 19 145 -8 21 145 8 stone");
            }
            default -> throw new IllegalArgumentException("Unknown planner scene " + scene);
        }
    }
}
