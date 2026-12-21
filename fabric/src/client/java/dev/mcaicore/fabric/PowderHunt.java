package dev.mcaicore.fabric;

import dev.mcaicore.CoreEngine;
import dev.mcaicore.Flight;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/** Optional local provisioning. Never pursue a mob or approach a contested drop. */
final class PowderHunt {
    private final Minecraft client;
    private final FabricWorldPort world;
    private final ClientWorldProtection protection;
    private final NativeBaritoneNavigator nav;
    private final ClientCraftingExecutor hands;
    private final Predicate<BlockPos> permitted;
    private final Logger log;
    private final Map<UUID,Integer> attempts = new HashMap<>();
    private final Map<Integer,Long> obstructed = new HashMap<>();
    private long started = -1, next, idleSince = -1;
    private ItemEntity pickup;
    private Creeper target;
    private record Observation(long tick, double range) {}
    private final Map<Integer,Observation> ranges = new HashMap<>();
    private int retreats;

    static double interceptRange(double range, double previous, long elapsed) {
        // Rank a closing pursuer ahead of a stationary crowd before drawing.
        if (range < 8 || elapsed <= 0 || elapsed > 60) return range;
        double closing = Math.clamp((previous - range) / elapsed, 0.0, .25);
        return Math.max(8, range - 30 * closing);
    }

    static boolean safeSeparation(BlockPos step, BlockPos origin, BlockPos threat, int length) {
        // Distant enemies can block every lateral escape if each must recede.
        // Never close on a nearby one or enter another one's ten-block buffer.
        return openingGap(step, origin, threat, length)
                || (origin.distSqr(threat) >= 100 && step.distSqr(threat) >= 100);
    }
    private boolean retreating;

    static boolean openingGap(BlockPos step, BlockPos origin, BlockPos threat, int length) {
        return step.distSqr(threat) >= origin.distSqr(threat) + length * length;
    }

    private boolean backOff(Creeper mob, long tick) {
        if (retreats >= 5) return false;
        var origin = client.player.blockPosition();
        var enemies = client.level.getEntitiesOfClass(Creeper.class,
                client.player.getBoundingBox().inflate(15), Creeper::isAlive);
        BlockPos best = null;
        double gap = origin.distSqr(mob.blockPosition());
        for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            // Leave enough uninterrupted runway to gain distance on a pursuer.
            for (int i = 1; i <= 15; i++) {
                var cell = origin.relative(dir, i);
                var pt = new dev.mcaicore.C4SegmentedRoute.Point(cell.getX(), cell.getY(), cell.getZ());
                int length = i;
                if (!inside(cell) || !client.level.getFluidState(cell).isEmpty()
                        || !PickupTerrain.walkable(client, pt)
                        || !openingGap(cell, origin, mob.blockPosition(), length)
                        || enemies.stream().anyMatch(e -> !safeSeparation(cell, origin, e.blockPosition(), length))) break;
                double distance = cell.distSqr(mob.blockPosition());
                if (i >= 4 && distance > gap) {
                    best = cell;
                    gap = distance;
                }
            }
        }
        if (best == null) return false;
        var goal = new dev.mcaicore.C4SegmentedRoute.Point(best.getX(), best.getY(), best.getZ());
        if (!nav.startLeg("GOAL_HUNT_RETREAT", java.util.List.of(goal), goal::equals, tick, 20)) return false;
        retreating = true;
        retreats++;
        target = null;
        return true;
    }

    PowderHunt(Minecraft client, FabricWorldPort world, ClientWorldProtection protection,
               NativeBaritoneNavigator nav, ClientCraftingExecutor hands, Predicate<BlockPos> permitted, Logger log) {
        this.client = client;
        this.world = world;
        this.protection = protection;
        this.nav = nav;
        this.hands = hands;
        this.permitted = permitted;
        this.log = log;
    }

    static boolean outsideHuntRange(double range, int radius) {
        return range > Math.min(radius, 32);
    }

    static boolean safeShot(double range, float hp, int food, int armorUses) {
        return range >= 8 && range <= 32 && hp >= 14 && food >= 10 && armorUses >= 3;
    }

    static double compensation(double range) {
        double ticks = range / 2.9;
        return .025 * ticks * (ticks - 1);
    }

    private boolean inside(BlockPos cell) {
        return world.recordedHome() != null && ExecutionBounds.contains(world.recordedHome(), cell)
                && permitted.test(cell);
    }

    private boolean allowed(Creeper mob) {
        return mob.isAlive() && inside(mob.blockPosition()) && client.player.hasLineOfSight(mob)
                && !protection.inspectEntityTarget(mob, true).protectedCell();
    }

    private boolean clearShot(Creeper mob, Vec3 aim) {
        var eye = client.player.getEyePosition();
        Vec3 end = eye.add(aim.subtract(eye).scale(1.3));
        for (var entity : client.level.getEntitiesOfClass(LivingEntity.class, new AABB(eye, end).inflate(2))) {
            if (entity == client.player || entity == mob || !entity.isAlive()) continue;
            if (entity.getBoundingBox().inflate(0.9).clip(eye, end).isPresent()
                    && (!(entity instanceof Creeper other) || !allowed(other))) return false;
        }
        for (int i = 1; i < eye.distanceTo(end); i++)
            if (!inside(BlockPos.containing(eye.lerp(end, i / eye.distanceTo(end))))) return false;
        return true;
    }

    static boolean interruptPickup(boolean retreat, boolean visible, double range, int radius) {
        return !retreat && visible && range <= Math.min(radius, 28);
    }

    StepTickResult tick(int required, int radius, long tick, CoreEngine.Token token) {
        var p = client.player;
        if (started < 0) started = tick;
        if (p == null || client.level == null || token == null || token.taskId() == null
                || !inside(p.blockPosition()) || world.isManualInputDown() || client.gui.screen() != null
                || p.containerMenu != p.inventoryMenu || tick - started > 4800)
            return StepTickResult.failed("HUNT_CONTEXT_OR_TIMEOUT");
        int stock = p.getInventory().countItem(Items.GUNPOWDER);
        if (stock >= required) {
            world.releaseBow(false);
            if (nav.isActive()) nav.cancelSafe("STOCK_ACQUIRED");
            return StepTickResult.COMPLETED;
        }
        if (nav.isActive()) {
            if (retreating) nav.tick(tick);
            else if (pickup == null || !pickup.isAlive()) nav.cancelSafe("DROP_GONE");
            else if (!client.level.getEntitiesOfClass(Creeper.class, p.getBoundingBox().inflate(Math.min(radius, 28)),
                    m -> m.isAlive() && interruptPickup(retreating, p.hasLineOfSight(m), m.distanceTo(p), radius))
                    .isEmpty()) {
                // A corner can reveal an enemy that was hidden at dispatch.
                // Reassess fire or withdrawal from here before continuing the pickup.
                nav.cancelSafe("HUNT_CONTESTED_DROP");
                attempts.computeIfPresent(pickup.getUUID(), (id, count) -> Math.max(0, count - 1));
                pickup = null;
                next = tick + 1;
                return StepTickResult.RUNNING;
            } else nav.tick(tick);
            if (nav.fatalFailure() != null) return StepTickResult.failed(nav.fatalFailure());
            next = tick + 4;
            return StepTickResult.RUNNING;
        }
        retreating = false;
        if (tick < next || !p.onGround()) return StepTickResult.RUNNING;
        if (target == null || !target.isAlive() || !world.drawingBow()) {
            world.releaseBow(false);
            var box = p.getBoundingBox().inflate(Math.min(radius, 32));
            var mobs = client.level.getEntitiesOfClass(Creeper.class, box, m -> m.isAlive()
                    && !outsideHuntRange(m.distanceTo(p), radius) && p.hasLineOfSight(m));
            target = null;
            double best = Double.POSITIVE_INFINITY;
            for (var m : mobs) {
                double d = m.distanceTo(p);
                var prev = ranges.put(m.getId(), new Observation(tick, d));
                if (obstructed.getOrDefault(m.getId(), 0L) > tick) continue;
                double score = prev == null ? d : interceptRange(d, prev.range(), tick - prev.tick());
                if (score < best) {
                    best = score;
                    target = m;
                }
            }
            if (target == null && !mobs.isEmpty()) {
                next = tick + 5;
                return StepTickResult.RUNNING;
            }
            if (target == null) {
                pickup = client.level.getEntitiesOfClass(ItemEntity.class, box, i -> i.isAlive()
                        && i.getItem().is(Items.GUNPOWDER) && inside(i.blockPosition())
                        && attempts.getOrDefault(i.getUUID(),0) < 3).stream()
                        .min(Comparator.comparingDouble(i -> i.distanceToSqr(p))).orElse(null);
                if (pickup == null) {
                    if (idleSince < 0) idleSince = tick;
                    next = tick + 8;
                    return tick - idleSince < 80 ? StepTickResult.RUNNING
                            : StepTickResult.failed("NO_SAFE_POWDER_SOURCE:" + stock);
                }
                idleSince = -1;
                attempts.merge(pickup.getUUID(), 1, Integer::sum);
                var goals = PickupTerrain.goals(client, pickup).stream()
                        .filter(pt -> inside(PickupTerrain.blockPos(pt))).limit(1).toList();
                if (!goals.isEmpty()) nav.startLeg("GOAL_PICKUP", goals,
                        pt -> !pickup.isAlive() || PickupTerrain.touching(client, pickup), tick, 80);
                next = tick + 5;
                return StepTickResult.RUNNING;
            }
            idleSince = -1;
            if (!allowed(target)) return StepTickResult.failed("HUNT_PROTECTED");
            if (!p.getMainHandItem().is(Items.BOW)) {
                if (hands.selectOrSwapToHotbar("minecraft:bow", 0) < 0) return StepTickResult.failed("NO_BOW");
                next = tick + 2;
                return StepTickResult.RUNNING;
            }
        }
        int uses = Integer.MAX_VALUE;
        for (var slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            var part = p.getItemBySlot(slot);
            if (part.isDamageableItem()) uses = Math.min(uses, part.getMaxDamage() - part.getDamageValue());
        }
        double range = p.distanceTo(target);
        if (range < 8) {
            world.releaseBow(false);
            return backOff(target, tick) ? StepTickResult.RUNNING : StepTickResult.failed("HUNT_NO_SAFE_DISTANCE");
        }
        var bow = p.getMainHandItem();
        if (outsideHuntRange(range, radius)) {
            // A moving target may leave the acquisition radius during draw.
            // Cancel without firing. Keep the original expedition deadline.
            world.releaseBow(false);
            target = null;
            next = tick + 2;
            return StepTickResult.RUNNING;
        }
        if (!safeShot(range, p.getHealth(), p.getFoodData().getFoodLevel(), uses)
                || bow.getMaxDamage() - bow.getDamageValue() < 2 || p.getInventory().countItem(Items.ARROW) < 1)
            return StepTickResult.failed("HUNT_UNSAFE_OR_DEPLETED:" + range);
        // Aim at the upper torso from high ground, correcting for fall over horizontal flight.
        double horizontal = target.position().subtract(p.position()).horizontalDistance();
        var aim = target.position().add(0, target.getBbHeight() * .72 + compensation(horizontal), 0);
        long call = Flight.attempt("PowderHunt.lookAt");
        hands.lookAt(aim);
        Flight.returned("PowderHunt.lookAt", call);
        if (!world.drawingBow()) {
            if (!world.drawBow()) return StepTickResult.failed("BOW_USE_DENIED");
        } else if (p.getTicksUsingItem() >= 21) {
            if (!allowed(target) || !clearShot(target, aim)) {
                log.info("MCAICORE hunt_obstructed target={} pos={} visible={}", target.getId(),
                        target.blockPosition(), p.hasLineOfSight(target));
                obstructed.put(target.getId(), tick + 60);
                target = null;
                next = tick + 2;
                world.releaseBow(false);
                return StepTickResult.RUNNING;
            }
            world.releaseBow(true);
            log.info("MCAICORE hunt_shot target={} hp={} distance={} pos={}", target.getId(), target.getHealth(), range, target.blockPosition());
            next = tick + 8;
            target = null;
        }
        return StepTickResult.RUNNING;
    }
}
