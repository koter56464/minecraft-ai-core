package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

/** Opt-in natural mission. Add hostiles only where the existing terrain allows it. */
public final class MobTrialGameTest implements FabricClientGameTest {
    private TrialVideo video;
    private DefenseTrial.Scene scene;
    private boolean underground;
    private boolean finished;
    private long next = 450;

    @Override public void runTest(ClientGameTestContext context) {
        long seed = Long.parseLong(System.getProperty("mcaicore.test.seed"));
        scene = DefenseTrial.Scene.valueOf(System.getProperty("mcaicore.trial.scene"));
        try (var capture = new TrialVideo("field" + scene.name())) {
            video = capture;
            NaturalDiamondPickaxeGameTest.run(context, seed, true, false, this);
            if (!underground) throw new AssertionError("No suitable site for " + scene);
        }
    }

    void tick(Minecraft c, long elapsed, BlockPos home) {
        video.sample(c, elapsed);
        if (finished || elapsed < next || home == null || c.player == null || c.level == null
                || !c.player.onGround() || c.player.isInWater() || c.gui.screen() != null) return;
        var feet = c.player.blockPosition();
        boolean cave = underground;
        if (cave && (feet.getY() > Math.min(50, home.getY() - 24) || c.level.canSeeSky(feet))) return;
        next = elapsed + 10;
        int count = !cave && scene == DefenseTrial.Scene.GROUP ? 3 : 1;
        var sites = new java.util.ArrayList<BlockPos>();
        var look = c.player.getLookAngle();
        var facing = new Vec3(look.x, 0, look.z).normalize();
        for (var raw : BlockPos.betweenClosed(feet.offset(-4, -2, -4), feet.offset(4, 2, 4))) {
            var pos = raw.immutable();
            var center = Vec3.atBottomCenterOf(pos);
            var delta = center.subtract(c.player.position());
            if (delta.length() < 2.4 || delta.length() > (cave || count > 1 ? 4.25 : 3.35)
                    || (!cave && Math.abs(pos.getY() - feet.getY()) > (count > 1 ? 1 : 0))
                    || (!cave && scene == DefenseTrial.Scene.REAR && delta.dot(facing) > -1.9)
                    || (cave && c.level.canSeeSky(pos))
                    || !c.level.getBlockState(pos).getCollisionShape(c.level, pos).isEmpty()
                    || !c.level.getFluidState(pos).isEmpty() || !c.level.isEmptyBlock(pos.above())
                    || !c.level.getBlockState(pos.below()).isFaceSturdy(c.level, pos.below(), Direction.UP)
                    || sites.stream().anyMatch(other -> other.distSqr(pos) < 3)) continue;
            if (c.level.clip(new ClipContext(c.player.getEyePosition(), center.add(0, 1.55, 0),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, c.player)).getType() != HitResult.Type.MISS) continue;
            sites.add(pos);
            if (sites.size() == count) break;
        }
        if (sites.size() != count) return;
        var server = c.getSingleplayerServer();
        server.execute(() -> {
            var level = server.overworld();
            var player = server.getPlayerList().getPlayers().getFirst();
            for (var site : sites) {
                var kind = cave ? EntityTypes.ZOMBIE
                        : scene == DefenseTrial.Scene.CREEPER ? EntityTypes.CREEPER : EntityTypes.HUSK;
                var mob = kind.spawn(level, site, EntitySpawnReason.COMMAND);
                LoggerFactory.getLogger(MobTrialGameTest.class).info(
                        "FIELD_ENCOUNTER cave={} elapsed={} player={} spawn={} entity={} type={}",
                        cave, elapsed, player.position(), site, mob == null ? -1 : mob.getId(), kind);
            }
        });
        finished = cave;
        underground = true;
        next = elapsed + 600;
    }
}
