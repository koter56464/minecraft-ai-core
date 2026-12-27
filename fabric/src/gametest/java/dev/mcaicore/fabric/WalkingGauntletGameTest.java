package dev.mcaicore.fabric;

import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.item.Items;

/**
 * Opt-in Hard round trips. Geometry is built only before the goal. No guidance,
 * recovery commands or gear during the run. Quality metrics never terminate a walk.
 * dry / ice / ridge / weave / drop / pool are delivery cases. The flood and
 * isolated probes intentionally request a hazardous cut. A refusal must not
 * be counted as a delivery. Keep their negative evidence separate.
 */
public final class WalkingGauntletGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        String requested = System.getProperty("mcaicore.gauntlet.scene", "ridge");
        // Same plug and walls, but a background with no competing forest.
        boolean isolated = requested.equals("isolated");
        String scene = isolated ? "flood" : requested;
        long seed = isolated ? 1646787697271590550L : 461549679033722408L;
        int[] air = {300}, wet = {0}, hits = {0}, contact = {0}, longest = {0}, high = {145};
        double[] reach = {0};
        boolean[] picked = {false}, flooded = {false};
        try {
            String start = scene.equals("drop") ? "0,148,0,-90" : "0,145,0,-90";
            WalkReturnGameTest.run(ctx, seed, start, p -> {
                if (scene.equals("flood") && p.getX() > 29 && p.level().getFluidState(
                        new net.minecraft.core.BlockPos(36, 145, 0)).is(net.minecraft.tags.FluidTags.WATER)) {
                    flooded[0] = true;
                }
                air[0] = Math.min(air[0], p.getAirSupply());
                if (p.isInWater()) wet[0]++;
                if (p.horizontalCollision) hits[0]++;
                contact[0] = p.horizontalCollision ? contact[0] + 1 : 0;
                longest[0] = Math.max(longest[0], contact[0]);
                high[0] = Math.max(high[0], p.getBlockY());
                reach[0] = Math.max(reach[0], p.getX());
                picked[0] |= p.getInventory().countItem(Items.OAK_LOG) > 0;
            }, c -> build(c, scene));
        } finally {
            System.out.println("GAUNTLET scene=" + requested + " reach=" + reach[0] + " picked=" + picked[0]
                    + " flooded=" + flooded[0] + " wet=" + wet[0] + " minAir=" + air[0] + " contacts=" + hits[0]
                    + " longestContact=" + longest[0] + " peak=" + high[0]);
        }
        if (!picked[0] || reach[0] < 33) throw new AssertionError("Did not reach the test log");
        if (scene.equals("flood") && !flooded[0]) throw new AssertionError("Log did not release water");
        if (scene.equals("weave") && wet[0] == 0) throw new AssertionError("Missed water");
        if (scene.equals("ridge") && high[0] < 151) throw new AssertionError("Missed ridge");
        if (air[0] < 180) throw new AssertionError("Dangerous air loss");
    }

    private static void build(Consumer<String> c, String scene) {
        c.accept("fill -4 145 -9 40 157 9 air");
        c.accept("fill -4 140 -9 40 144 9 stone");
        c.accept("fill -4 145 -9 40 155 -9 stone");
        c.accept("fill -4 145 9 40 155 9 stone");
        c.accept("fill -4 145 -8 -4 155 8 stone");
        c.accept("fill 40 145 -8 40 155 8 stone");
        switch (scene) {
            case "dry", "ice" -> {
                // Identical gates on stone and ice. One-cell openings alternate
                // by ten blocks. The target stays on a dry landing.
                if (scene.equals("ice")) c.accept("fill 3 144 -8 32 144 8 blue_ice");
                gate(c, 7, 5);
                gate(c, 17, -5);
                gate(c, 27, 5);
            }
            case "ridge" -> {
                for (int i = 1; i <= 6; i++) {
                    c.accept("fill " + (4 + i) + " " + (144 + i) + " -8 "
                            + (32 - i) + " " + (144 + i) + " 8 stone");
                }
                gate(c, 11, -5);
                gate(c, 24, 5);
                // Two blocks of clearance over the upper landing.
                c.accept("fill 13 153 -8 22 153 8 stone");
            }
            case "drop" -> {
                // The straight drop has no reverse jump. Steps are offset by
                // seven blocks. Both approaches remain open throughout.
                c.accept("fill -3 145 -8 9 147 8 stone");
                c.accept("fill 10 145 6 10 146 7 stone");
                c.accept("fill 11 145 6 11 145 7 stone");
                gate(c, 19, -5);
                gate(c, 28, 4);
            }
            case "pool", "flood" -> {
                gate(c, 9, -4);
                gate(c, 20, 4);
                // Matched geometry. A side source would cause a flood, while
                // a one-deep recessed source below the log is contained.
                c.accept("fill 30 145 -1 38 147 -1 stone");
                c.accept("fill 30 145 1 38 147 1 stone");
                c.accept("fill 38 145 0 38 147 0 stone");
                c.accept("setblock 36 145 0 oak_log");
                if (scene.equals("pool")) c.accept("setblock 36 144 0 water");
                else c.accept("setblock 37 145 0 water");
                return;
            }
            case "weave" -> {
                // Two independent channels. Open lanes are on opposite banks.
                c.accept("fill 3 141 -8 15 144 8 water");
                c.accept("fill 20 141 -8 32 144 8 water");
                c.accept("fill 7 145 -8 11 149 3 stone");
                c.accept("fill 24 145 -3 28 149 8 stone");
            }
            default -> throw new IllegalArgumentException("Unknown scene " + scene);
        }
        c.accept("setblock 36 145 0 oak_log");
    }

    private static void gate(Consumer<String> c, int x, int z) {
        c.accept("fill " + x + " 145 -8 " + x + " 155 " + (z - 1) + " stone");
        c.accept("fill " + x + " 145 " + (z + 1) + " " + x + " 155 8 stone");
    }
}
