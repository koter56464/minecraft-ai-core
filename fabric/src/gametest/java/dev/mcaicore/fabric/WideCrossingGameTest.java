package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

/**
 * Reproduces wider/inland/sloped open-water surface crossings beyond WideWaterGameTest's
 * 20-block / 4-block-inland / same-Y corridor:
 * - inland20: 20-block river with dry shore at x=23, oak log 10 blocks inland (x=32).
 * - hill18: 18-block river with dry shore at x=21 (y=145), stepping up to oak log at x=26 (y=148).
 * - wide26: 26-block open river (x=3..28), dry shore at x=29, oak log at x=32 (exceeds 220t).
 */
public final class WideCrossingGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        String scene = System.getProperty("mcaicore.water.scene", "inland20");
        int[] wet = {0};
        int[] contact = {0}, longestContact = {0};
        int[] minAir = {300};
        double[] maxAbsZ = {0.0};

        WalkReturnGameTest.run(ctx, 461549679033722408L, "0,145,0,-90", player -> {
            minAir[0] = Math.min(minAir[0], player.getAirSupply());
            if (player.isInWater() && player.horizontalCollision) {
                longestContact[0] = Math.max(longestContact[0], ++contact[0]);
            } else {
                contact[0] = 0;
            }
            if (player.isInWater()) {
                wet[0]++;
                maxAbsZ[0] = Math.max(maxAbsZ[0], Math.abs(player.getZ() - 0.5));
            }
            if (player.getAirSupply() < player.getMaxAirSupply()) {
                throw new AssertionError("Lost air in open crossing scene=" + scene + " air=" + player.getAirSupply());
            }
        }, command -> {
            command.accept("fill -6 145 -10 40 156 10 air");
            command.accept("fill -5 141 -8 38 144 8 stone");
            command.accept("fill -5 145 -9 38 148 -9 stone");
            command.accept("fill -5 145 9 38 148 9 stone");

            switch (scene) {
                case "inland20" -> {
                    // 20-block river x=3..22, dry bank starts at x=23, oak log 10 blocks inland at x=32.
                    command.accept("fill 3 142 -8 22 144 8 water");
                    command.accept("setblock 32 145 0 oak_log");
                }
                case "hill18" -> {
                    // 18-block river x=3..20, dry bank at x=21..22 (y=145), stairs up x=23 (146), x=24 (147), x=25..30 (148).
                    command.accept("fill 3 142 -8 20 144 8 water");
                    command.accept("fill 23 145 -8 30 145 8 stone");
                    command.accept("fill 24 146 -8 30 146 8 stone");
                    command.accept("fill 25 147 -8 30 147 8 stone");
                    command.accept("setblock 27 148 0 oak_log");
                }
                case "pocket" -> {
                    // Only one off-axis exit between two protruding walls. After the
                    // landing there is a second step with room to stand on the first.
                    command.accept("fill 3 142 -8 22 144 8 water");
                    command.accept("fill 21 142 -8 23 147 1 stone");
                    command.accept("fill 21 142 3 23 147 8 stone");
                    command.accept("fill 25 145 -8 38 145 8 stone");
                    command.accept("setblock 29 146 2 oak_log");
                }
                case "wide26" -> {
                    // 26-block open river x=3..28, dry bank at x=29, oak log at x=32.
                    command.accept("fill 3 142 -8 28 144 8 water");
                    command.accept("setblock 32 145 0 oak_log");
                }
                default -> throw new IllegalArgumentException("Unknown wide crossing scene: " + scene);
            }
        });

        System.out.println("WIDE_CROSSING_METRICS scene=" + scene
                + " maxWetContact=" + longestContact[0]
                + " wet=" + wet[0]
                + " minAir=" + minAir[0]
                + " maxAbsZ=" + String.format(java.util.Locale.ROOT, "%.2f", maxAbsZ[0]));
        if ("pocket".equals(scene) && (wet[0] == 0 || longestContact[0] >= 20)) {
            throw new AssertionError("Expected pocket crossing without a sustained wall contact");
        }
        if (maxAbsZ[0] > 4.0) {
            throw new AssertionError("Premature WATER_EXIT detour in scene=" + scene + " maxAbsZ=" + maxAbsZ[0]);
        }
    }
}
