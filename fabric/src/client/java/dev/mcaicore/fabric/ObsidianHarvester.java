package dev.mcaicore.fabric;

import static dev.mcaicore.fabric.PickupTerrain.toPoint;

import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.Flight;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Casts obsidian by pouring a water bucket beside an exposed stationary lava source, waiting for
 * conversion, and scooping the water back into the bucket. Never enters lava or protected cells.
 */
final class ObsidianHarvester {
    enum Outcome { RUNNING, CAST_COMPLETE, NO_SOURCE, FAILED }

    private enum Phase { IDLE, FILL_BUCKET, MOVE_TO_POUR, POUR_WATER, WAIT_CONVERT, SCOOP_WATER, WAIT_DRAIN }

    private static final int MAX_ATTEMPTS = 6;
    private static final int CONVERT_WAIT_TICKS = 30;
    private static final int DRAIN_WAIT_TICKS = 24;

    private final Minecraft client;
    private final FabricWorldPort world;
    private final ClientWorldProtection protection;
    private final NativeBaritoneNavigator nav;
    private final ClientCraftingExecutor hands;
    private final Predicate<BlockPos> permitted;
    private final Logger log;

    private final Set<BlockPos> failedLava = new HashSet<>();
    private Phase phase = Phase.IDLE;
    private BlockPos lavaPos;
    private BlockPos pourTarget;
    private BlockPos waterSourcePos;
    private BlockPos stance;
    private long waitSince;
    private int attempts;

    ObsidianHarvester(Minecraft client, FabricWorldPort world, ClientWorldProtection protection,
                      NativeBaritoneNavigator nav, ClientCraftingExecutor hands,
                      Predicate<BlockPos> permitted, Logger log) {
        this.client = client;
        this.world = world;
        this.protection = protection;
        this.nav = nav;
        this.hands = hands;
        this.permitted = permitted;
        this.log = log;
    }

    void reset() {
        phase = Phase.IDLE;
        lavaPos = pourTarget = waterSourcePos = stance = null;
        failedLava.clear();
        waitSince = 0;
        attempts = 0;
    }

    boolean active() {
        return phase != Phase.IDLE;
    }

    boolean canTry() {
        if (client.player == null || attempts >= MAX_ATTEMPTS) return false;
        return hands.countItemInInventory("minecraft:water_bucket") > 0
                || hands.countItemInInventory("minecraft:bucket") > 0;
    }

    Outcome tick(int radius, long tick) {
        var player = client.player;
        if (player == null || client.level == null || client.gameMode == null) return Outcome.FAILED;
        BlockPos home = world.recordedHome();

        if (phase == Phase.IDLE) {
            if (attempts >= MAX_ATTEMPTS) return Outcome.NO_SOURCE;
            boolean hasWater = hands.countItemInInventory("minecraft:water_bucket") > 0;
            boolean hasEmpty = hands.countItemInInventory("minecraft:bucket") > 0;
            if (!hasWater && !hasEmpty) return Outcome.NO_SOURCE;

            if (!hasWater) {
                BlockPos water = findNearbySource(player.blockPosition(), home, Math.min(radius, 24), true);
                if (water == null) return Outcome.NO_SOURCE;
                waterSourcePos = water;
                stance = findDryStance(water, home, 2, 4);
                if (stance == null) return Outcome.NO_SOURCE;
                phase = Phase.FILL_BUCKET;
                return Outcome.RUNNING;
            }

            if (!selectCastSite(player.blockPosition(), home, Math.min(radius, 32))) {
                return Outcome.NO_SOURCE;
            }
            attempts++;
            phase = Phase.MOVE_TO_POUR;
            return Outcome.RUNNING;
        }

        if (phase == Phase.FILL_BUCKET) {
            if (hands.countItemInInventory("minecraft:water_bucket") > 0) {
                phase = Phase.IDLE;
                return Outcome.RUNNING;
            }
            if (player.blockPosition().distSqr(waterSourcePos) > 16) {
                if (nav.isActive()) {
                    var res = nav.tick(tick);
                    if (res == NativeBaritoneNavigator.Result.FAILED) {
                        phase = Phase.IDLE;
                        return Outcome.NO_SOURCE;
                    }
                    return Outcome.RUNNING;
                }
                Point st = toPoint(stance);
                if (!nav.startLeg("GOAL_APPROACH", List.of(st), st::equals, tick, 120)) {
                    phase = Phase.IDLE;
                    return Outcome.NO_SOURCE;
                }
                return Outcome.RUNNING;
            }
            if (nav.isActive()) nav.cancelSafe("FILL_BUCKET");
            if (hands.selectOrSwapToHotbar("minecraft:bucket", 6) < 0) return Outcome.NO_SOURCE;
            BlockHitResult hit = rayHitFluidOrSupport(waterSourcePos);
            if (hit == null) {
                phase = Phase.IDLE;
                return Outcome.NO_SOURCE;
            }
            long c1 = Flight.attempt("ObsidianHarvester.fillLook");
            hands.lookAt(Vec3.atCenterOf(waterSourcePos));
            Flight.returned("ObsidianHarvester.fillLook", c1);
            long c2 = Flight.attempt("ObsidianHarvester.useBucket");
            client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
            Flight.returned("ObsidianHarvester.useBucket", c2);
            phase = Phase.IDLE;
            return Outcome.RUNNING;
        }

        if (phase == Phase.MOVE_TO_POUR) {
            if (!client.level.getBlockState(lavaPos).is(Blocks.LAVA)) {
                phase = Phase.IDLE;
                return Outcome.CAST_COMPLETE;
            }
            if (player.blockPosition().equals(stance) || player.blockPosition().distSqr(stance) <= 1) {
                if (nav.isActive()) nav.cancelSafe("AT_POUR_STANCE");
                phase = Phase.POUR_WATER;
                return Outcome.RUNNING;
            }
            if (nav.isActive()) {
                var res = nav.tick(tick);
                if (res == NativeBaritoneNavigator.Result.FAILED) {
                    failedLava.add(lavaPos);
                    phase = Phase.IDLE;
                }
                return Outcome.RUNNING;
            }
            Point st = toPoint(stance);
            if (!nav.startLeg("GOAL_APPROACH", List.of(st), st::equals, tick, 120)) {
                failedLava.add(lavaPos);
                phase = Phase.IDLE;
            }
            return Outcome.RUNNING;
        }

        if (phase == Phase.POUR_WATER) {
            if (hands.selectOrSwapToHotbar("minecraft:water_bucket", 6) < 0) {
                phase = Phase.IDLE;
                return Outcome.NO_SOURCE;
            }
            BlockPos floor = pourTarget.below();
            Vec3 faceCenter = new Vec3(floor.getX() + 0.5, floor.getY() + 1.0, floor.getZ() + 0.5);
            long c1 = Flight.attempt("ObsidianHarvester.pourLook");
            hands.lookAt(faceCenter);
            Flight.returned("ObsidianHarvester.pourLook", c1);
            long c2 = Flight.attempt("ObsidianHarvester.pourWater", "pos", pourTarget);
            client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
            Flight.returned("ObsidianHarvester.pourWater", c2);
            log.info("MCAICORE obsidian_pour_water lava={} pour={} stance={} held={}",
                    lavaPos.toShortString(), pourTarget.toShortString(), player.blockPosition().toShortString(),
                    ClientCraftingExecutor.itemIdOf(player.getMainHandItem()));
            waitSince = tick;
            phase = Phase.WAIT_CONVERT;
            return Outcome.RUNNING;
        }

        if (phase == Phase.WAIT_CONVERT) {
            boolean converted = client.level.getBlockState(lavaPos).is(Blocks.OBSIDIAN);
            if (converted || tick - waitSince >= CONVERT_WAIT_TICKS) {
                phase = Phase.SCOOP_WATER;
            }
            return Outcome.RUNNING;
        }

        if (phase == Phase.SCOOP_WATER) {
            if (hands.countItemInInventory("minecraft:bucket") > 0
                    && client.level.getFluidState(pourTarget).is(FluidTags.WATER)) {
                hands.selectOrSwapToHotbar("minecraft:bucket", 6);
                long c1 = Flight.attempt("ObsidianHarvester.scoopLook");
                hands.lookAt(Vec3.atCenterOf(pourTarget));
                Flight.returned("ObsidianHarvester.scoopLook", c1);
                long c2 = Flight.attempt("ObsidianHarvester.scoopWater");
                client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
                Flight.returned("ObsidianHarvester.scoopWater", c2);
            }
            waitSince = tick;
            phase = Phase.WAIT_DRAIN;
            return Outcome.RUNNING;
        }

        if (phase == Phase.WAIT_DRAIN) {
            boolean anyLavaObsidian = client.level.getBlockState(lavaPos).is(Blocks.OBSIDIAN);
            boolean residualWater = !client.level.getFluidState(pourTarget).isEmpty();
            if (!residualWater || tick - waitSince >= DRAIN_WAIT_TICKS) {
                if (anyLavaObsidian) {
                    log.info("MCAICORE obsidian_cast_complete pos={} pour={}", lavaPos.toShortString(), pourTarget.toShortString());
                    phase = Phase.IDLE;
                    return Outcome.CAST_COMPLETE;
                }
                failedLava.add(lavaPos);
                phase = Phase.IDLE;
            }
            return Outcome.RUNNING;
        }
        return Outcome.NO_SOURCE;
    }

    private boolean selectCastSite(BlockPos origin, BlockPos home, int radius) {
        BlockPos bestLava = null;
        BlockPos bestPour = null;
        BlockPos bestStance = null;
        double bestDist = Double.POSITIVE_INFINITY;
        int r = Math.min(radius, 20);
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                for (int dy = -6; dy <= 6; dy++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (failedLava.contains(pos) || !client.level.hasChunkAt(pos)) continue;
                    if (!ExecutionBounds.contains(home, pos) || protection.isProtectedForTravel(pos)) continue;
                    BlockState st = client.level.getBlockState(pos);
                    if (!st.is(Blocks.LAVA) || !st.getFluidState().isSource()) continue;
                    if (!client.level.getBlockState(pos.above()).isAir()) continue;
                    for (Direction dir : Direction.Plane.HORIZONTAL) {
                        for (int dyPour = 0; dyPour <= 1; dyPour++) {
                            BlockPos pour = pos.relative(dir).above(dyPour);
                            if (!client.level.hasChunkAt(pour) || !ExecutionBounds.contains(home, pour)
                                    || protection.isProtectedForTravel(pour)) continue;
                            if (!client.level.getBlockState(pour).isAir()) continue;
                            BlockPos under = pour.below();
                            if (!client.level.getBlockState(under).isFaceSturdy(client.level, under, Direction.UP)) continue;
                            BlockPos stand = findDryStance(pour, home, 2, 4);
                            if (stand == null) continue;
                            double d = origin.distSqr(stand);
                            if (d < bestDist) {
                                bestDist = d;
                                bestLava = pos.immutable();
                                bestPour = pour.immutable();
                                bestStance = stand.immutable();
                            }
                        }
                    }
                }
            }
        }
        if (bestLava == null) return false;
        lavaPos = bestLava;
        pourTarget = bestPour;
        stance = bestStance;
        return true;
    }

    private BlockPos findNearbySource(BlockPos origin, BlockPos home, int radius, boolean wantWater) {
        BlockPos best = null;
        double bestDist = Double.POSITIVE_INFINITY;
        int r = Math.min(radius, 16);
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                for (int dy = -4; dy <= 4; dy++) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    if (!client.level.hasChunkAt(p) || !ExecutionBounds.contains(home, p)
                            || protection.isProtectedForTravel(p)) continue;
                    BlockState st = client.level.getBlockState(p);
                    boolean match = wantWater
                            ? st.is(Blocks.WATER) && st.getFluidState().isSource()
                            : st.is(Blocks.LAVA) && st.getFluidState().isSource();
                    if (!match) continue;
                    double d = origin.distSqr(p);
                    if (d < bestDist) {
                        bestDist = d;
                        best = p.immutable();
                    }
                }
            }
        }
        return best;
    }

    private BlockPos findDryStance(BlockPos target, BlockPos home, int minDist, int maxDist) {
        BlockPos best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int dx = -maxDist; dx <= maxDist; dx++) {
            for (int dz = -maxDist; dz <= maxDist; dz++) {
                int distSq = dx * dx + dz * dz;
                if (distSq < minDist * minDist || distSq > maxDist * maxDist) continue;
                for (int dy = -1; dy <= 2; dy++) {
                    BlockPos p = target.offset(dx, dy, dz);
                    if (!client.level.hasChunkAt(p) || !ExecutionBounds.contains(home, p) || !permitted.test(p)) continue;
                    if (!client.level.getFluidState(p).isEmpty()) continue;
                    if (!PickupTerrain.walkable(client, toPoint(p))) continue;
                    // Never stand directly adjacent to lava.
                    boolean lavaNear = false;
                    for (Direction d : Direction.values()) {
                        if (client.level.getBlockState(p.relative(d)).is(Blocks.LAVA)) {
                            lavaNear = true;
                            break;
                        }
                    }
                    if (lavaNear) continue;
                    double score = distSq + Math.abs(dy) * 2.0;
                    if (score < bestScore) {
                        bestScore = score;
                        best = p.immutable();
                    }
                }
            }
        }
        return best;
    }

    private BlockHitResult rayHitFluidOrSupport(BlockPos pos) {
        Vec3 eye = client.player.getEyePosition();
        Vec3 center = Vec3.atCenterOf(pos);
        var hit = client.level.clip(new ClipContext(eye, center,
                ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, client.player));
        return hit.getType() == HitResult.Type.BLOCK ? hit : null;
    }
}
