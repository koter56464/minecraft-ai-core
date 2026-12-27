package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

/** Walk from a treetop to a safe home, then gather and return without snapping to a leaf. */
public final class CanopyTurnGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        boolean[] sawCut = {false};
        float[] previous = {Float.NaN, Float.NaN};
        WalkReturnGameTest.run(ctx, 1720523473536388211L, "-7,90,-6", player -> {
            float yaw = player.getYRot(), pitch = player.getXRot();
            if (core.recordedMissionHome() == null && Float.isFinite(previous[0])) {
                var gameMode = net.minecraft.client.Minecraft.getInstance().gameMode;
                sawCut[0] |= gameMode != null && gameMode.isDestroying();
                double turn = Math.abs(Math.IEEEremainder(yaw - previous[0], 360));
                double tilt = Math.abs(pitch - previous[1]);
                if (turn > 28.01 || tilt > 21.01) {
                    throw new AssertionError("Abrupt home search turn: yaw=" + turn + " pitch=" + tilt);
                }
            }
            previous[0] = yaw;
            previous[1] = pitch;
        });
        if (!sawCut[0]) throw new AssertionError("Home search never exercised pruning");
    }
}
