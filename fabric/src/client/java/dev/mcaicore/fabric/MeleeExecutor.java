package dev.mcaicore.fabric;

import dev.mcaicore.Flight;
import baritone.api.IBaritone;
import baritone.api.utils.RotationUtils;

import dev.mcaicore.ControlManager;
import dev.mcaicore.ControlManager.Authority;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.arguments.EntityAnchorArgument.Anchor;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Synchronous, client-thread melee. Preparation grants no authority on a later tick. */
final class MeleeExecutor {
    private final Minecraft client;
    private final FabricWorldPort world;
    private final ControlManager control;
    private final Predicate<Authority> ready;
    private LivingEntity aimed;
    private UUID aimedUuid;
    private Authority aimedOwner;
    private NativeBaritoneNavigator aimedHunt;
    private IBaritone aimedBaritone;
    private long aimEpoch;
    private int aimTick;
    private int preAimTick = -1;
    private int switchedAt = -100;
    private LivingEntity pending;
    private String attemptedItem;
    private float health;
    private int attemptedAt;
    private boolean damageObserved;

    MeleeExecutor(Minecraft client, FabricWorldPort world, ControlManager control, Predicate<Authority> ready) {
        this.client = client;
        this.world = world;
        this.control = control;
        this.ready = ready;
    }

    private static double damage(ItemStack stack) {
        return stack.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY)
                .compute(Attributes.ATTACK_DAMAGE, 1, EquipmentSlot.MAINHAND);
    }

    // Prefer a quick knockback with good sustained damage. Do not spend the last uses of a tool.
    static double weaponScore(double damage, double speed) {
        return damage * (.6 + .4 * Math.clamp(speed, .2, 2.0));
    }

    private int weaponSlot() {
        var inv = client.player.getInventory();
        int best = inv.getSelectedSlot();
        double score = 0;
        for (int slot = 0; slot < 9; slot++) {
            var stack = inv.getItem(slot);
            if (stack.isEmpty() || !stack.isItemEnabled(client.level.enabledFeatures())
                    || !UniversalGoalExecution.canKeepMining(stack)
                    || stack.has(DataComponents.PIERCING_WEAPON) || client.player.getCooldowns().isOnCooldown(stack))
                continue;
            if (!stack.is(ItemTags.SWORDS) && !stack.is(ItemTags.AXES)
                    && !stack.is(ItemTags.PICKAXES) && !stack.is(ItemTags.SHOVELS)) continue;
            var mods = stack.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY);
            double candidate = weaponScore(damage(stack), mods.compute(Attributes.ATTACK_SPEED, 4, EquipmentSlot.MAINHAND));
            if (candidate > score || (candidate == score && slot == inv.getSelectedSlot())) {
                best = slot;
                score = candidate;
            }
        }
        return best;
    }

    private ItemStack weapon() {
        return client.player.getInventory().getItem(weaponSlot());
    }

    double estimatedWeaponDamage() {
        return client.player == null ? 1 : damage(weapon());
    }

    double followDistance() {
        var player = client.player;
        return Math.max(1.0, player.getAttackRangeWith(weapon()).effectiveMaxRange(player) - 1.85);
    }

    boolean reachable(LivingEntity target) {
        var player = client.player;
        return player.isWithinAttackRange(weapon(), target.getBoundingBox(), 0)
                && player.hasLineOfSight(target);
    }

    // A collision ray alone misses grass and other selectable outlines. Try an exposed
    // part of this same hitbox. Only the real client pick can authorize the strike.
    private Vec3 aimPoint(LivingEntity target) {
        var box = target.getBoundingBox();
        Vec3 center = box.getCenter();
        if (clearPick(center)) return center;
        Vec3 eyes = target.getEyePosition();
        if (box.contains(eyes) && clearPick(eyes)) return eyes;
        Vec3 side = center.subtract(client.player.getEyePosition()).cross(new Vec3(0, 1, 0))
                .normalize().scale(Math.min(box.getXsize(), box.getZsize()) * .35);
        Vec3 upper = center.add(0, box.getYsize() * .28, 0);
        if (clearPick(upper.add(side))) return upper.add(side);
        if (clearPick(upper.subtract(side))) return upper.subtract(side);
        return center;
    }

    private boolean clearPick(Vec3 point) {
        return client.level.clip(new ClipContext(client.player.getEyePosition(), point,
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, client.player)).getType() == HitResult.Type.MISS;
    }

    boolean withinPreAimRange(LivingEntity target) {
        var player = client.player;
        double range = player.getAttackRangeWith(weapon()).effectiveMaxRange(player) + 1.5;
        return target.getBoundingBox().distanceToSqr(player.getEyePosition()) <= range * range
                && player.hasLineOfSight(target);
    }

    /**
     * Runs at {@code START_CLIENT_TICK} under {@code ControlManager.lock} (before {@code LocalPlayer.tick()}
     * and {@code GameRenderer.pick()}) so {@code client.hitResult} and Baritone {@code LookBehavior}
     * are synchronized on the same tick without waiting for a 2-tick aim cycle.
     */
    void onStartClientTick() {
        if (aimed == null || client.player == null || client.level == null) return;
        if (!valid(aimed, aimedUuid, aimedOwner, aimEpoch, aimedHunt) || !withinPreAimRange(aimed)) {
            aimed = null;
            return;
        }
        var p = client.player;
        var center = aimPoint(aimed);
        if (aimedHunt != null && aimedBaritone != null && aimedHunt.ownsHunt(aimEpoch)) {
            var rotation = RotationUtils.calcRotationFromVec3d(p.getEyePosition(), center,
                    aimedBaritone.getPlayerContext().playerRotations());
            aimedBaritone.getLookBehavior().updateTarget(rotation, true);
        }
        if (aimedOwner == Authority.GUARD) track(center);
        else p.lookAt(Anchor.EYES, center);
        preAimTick = p.tickCount;
    }

    private boolean valid(LivingEntity target, UUID id, Authority owner, long epoch, NativeBaritoneNavigator hunt) {
        var p = client.player;
        if (p == null || client.level == null || client.gameMode == null || !p.isAlive()
                || p.isSpectator() || p.isUsingItem() || client.gameMode.isDestroying()
                || !ready.test(owner) || world.isManualInputDown()
                || (world.isBaritoneDriving() && (owner != Authority.AGENT || hunt == null || !hunt.ownsHunt(epoch)))
                || control.owner() != owner || control.controlEpoch() != epoch
                || target.level() != client.level || client.level.getEntity(target.getId()) != target
                || !target.getUUID().equals(id) || !target.isAlive() || target.isRemoved()
                || target instanceof Creeper || !target.isAttackable()) return false;
        if (owner == Authority.GUARD) {
            return target instanceof Enemy && client.isWindowActive() && !world.isGuiOpen();
        }
        return owner == Authority.AGENT && !(target instanceof Enemy)
                && (!world.isGuiOpen() || world.isAutonomousScreen());
    }

    private void track(net.minecraft.world.phys.Vec3 center) {
        var p = client.player;
        var delta = center.subtract(p.getEyePosition());
        var look = TravelLook.toward(p.getYRot(), p.getXRot(), delta.x, delta.y, delta.z, 42);
        p.setYRot(look.yaw());
        p.setXRot(look.pitch());
    }

    boolean hasAim(int tick) {
        return aimed != null && tick - aimTick <= 1;
    }

    enum Attempt { BLOCKED, PREPARING, COOLING, STRUCK }

    Attempt defend(LivingEntity target) {
        return control.tick(() -> attackLocked(target, target.getUUID(), Authority.GUARD,
                control.controlEpoch(), null, null));
    }

    Attempt hunt(LivingEntity target, UUID id, long epoch, NativeBaritoneNavigator hunt, IBaritone baritone) {
        return control.tick(() -> attackLocked(target, id, Authority.AGENT, epoch, hunt, baritone));
    }

    private Attempt attackLocked(LivingEntity target, UUID id, Authority owner, long epoch,
                              NativeBaritoneNavigator hunt, IBaritone baritone) {
        long intent = Flight.plan("melee.check", "owner", owner, "epoch", epoch);
        if (!valid(target, id, owner, epoch, hunt) || (owner == Authority.GUARD
                && !reachable(target) && !withinPreAimRange(target))) {
            Flight.linked("ActionDenied", "melee.check", intent, "reason", "INVALID_OR_UNREACHABLE");
            return Attempt.BLOCKED;
        }
        var p = client.player;
        int now = p.tickCount;
        if (!prepareWeapon(target, now)) return Attempt.PREPARING;
        boolean inPreAim = withinPreAimRange(target);
        boolean inReach = reachable(target);
        if (!inPreAim && !inReach) return Attempt.BLOCKED;
        int slot = p.getInventory().getSelectedSlot();
        ItemStack held = p.getMainHandItem();
        if (held.has(DataComponents.PIERCING_WEAPON) || !held.isItemEnabled(client.level.enabledFeatures())) return Attempt.BLOCKED;
        boolean readyToHit = now - switchedAt >= p.getCurrentItemAttackStrengthDelay()
                && p.getAttackStrengthScale(.5f) >= .95f && !p.cannotAttackWithItem(held, 0)
                && !p.getCooldowns().isOnCooldown(held) && (pending != target || now - attemptedAt >= 10);
        if (owner == Authority.GUARD && !readyToHit && !inPreAim) return Attempt.BLOCKED;
        boolean prepared = aimed == target && aimEpoch == epoch && (aimTick == now - 1 || preAimTick == now);
        aimed = target;
        aimedUuid = id;
        aimedOwner = owner;
        aimedHunt = hunt;
        aimedBaritone = baritone;
        aimEpoch = epoch;
        aimTick = now;
        var center = aimPoint(target);
        if (hunt != null && hunt.ownsHunt(epoch)) {
            var rotation = RotationUtils.calcRotationFromVec3d(p.getEyePosition(), center,
                    baritone.getPlayerContext().playerRotations());
            long look = Flight.attempt("MeleeExecutor.updateTarget");
            baritone.getLookBehavior().updateTarget(rotation, true);
            Flight.returned("MeleeExecutor.updateTarget", look);
        }
        long call2 = Flight.attempt("MeleeExecutor.lookAt");
        if (owner == Authority.GUARD) {
            if (preAimTick != now && preAimTick != now - 1) track(center);
        } else p.lookAt(Anchor.EYES, center);
        Flight.returned("MeleeExecutor.lookAt", call2);
        if (!inReach) return owner == Authority.GUARD && inPreAim ? Attempt.PREPARING : Attempt.BLOCKED;
        if (!readyToHit) return Attempt.COOLING;
        if (!prepared) return Attempt.PREPARING;
        if (owner == Authority.GUARD && !(client.hitResult instanceof EntityHitResult aligned
                && aligned.getEntity() == target)) return Attempt.PREPARING;
        if (!(client.hitResult instanceof EntityHitResult hit) || hit.getEntity() != target
                || !p.getAttackRangeWith(held).isInRange(p, hit.getLocation())
                || !valid(target, id, owner, epoch, hunt) || !reachable(target)) return Attempt.BLOCKED;
        if (owner == Authority.AGENT && hunt.isActive()) {
            double range = p.getAttackRangeWith(held).effectiveMaxRange(p) - .15;
            if (target.getBoundingBox().distanceToSqr(p.getEyePosition()) > range * range) return Attempt.BLOCKED;
        }
        strike(target, slot, held);
        return Attempt.STRUCK;
    }

    private boolean prepareWeapon(LivingEntity target, int now) {
        var p = client.player;
        int slot = weaponSlot();
        if (p.getInventory().getSelectedSlot() != slot) {
            long call1 = Flight.attempt("MeleeExecutor.setSelectedSlot", "slot", slot);
            p.getInventory().setSelectedSlot(slot);
            Flight.returned("MeleeExecutor.setSelectedSlot", call1);
            switchedAt = now;
            aimed = null;
            trace("selected", target);
            return false;
        }
        return true;
    }

    private void strike(LivingEntity target, int slot, ItemStack held) {
        var p = client.player;
        if (pending != null && !damageObserved) trace("unconfirmed", pending);
        damageObserved = false;
        pending = target;
        attemptedItem = held.getItem().toString();
        health = target.getHealth();
        attemptedAt = p.tickCount;
        aimed = null;
        var animation = held.getAttackAnimation();
        Flight.plan("melee.attack", "prepared", true, "slot", slot, "health", health,
                "target", target.getId(), "authorization", "VALIDATED");
        lastAttack = Flight.attempt("MeleeExecutor.attack", "authorization", "VALIDATED", "target", target.getId());
        client.gameMode.attack(p, target);
        Flight.returned("MeleeExecutor.attack", lastAttack);
        long call4 = Flight.attempt("MeleeExecutor.swing");
        p.swing(InteractionHand.MAIN_HAND, animation, false);
        Flight.returned("MeleeExecutor.swing", call4);
        if (control.owner() == Authority.GUARD) world.noteDefensiveStrike(target.getId());
        trace("attempt", target);
    }

    // Only observed target state is reported. Disappearance never grants a kill or a pickup.
    void observe() {
        if (aimed != null && (aimed.level() != client.level || aimEpoch != control.controlEpoch()
                || client.player.tickCount - aimTick > 1)) aimed = null;
        if (pending == null) return;
        if (pending.level() != client.level || client.level.getEntity(pending.getId()) != pending) {
            if (!damageObserved) trace("unconfirmed", pending);
        } else {
            if (pending.getHealth() < health) {
                damageObserved = true;
                health = pending.getHealth();
                trace("damage_observed", pending);
            }
            if (pending.isDeadOrDying()) {
                world.noteDefensiveKill(pending.getId());
                trace("death_confirmed", pending);
            }
            else if (client.player.tickCount - attemptedAt < 12) return;
            else if (!damageObserved) trace("unconfirmed", pending);
        }
        pending = null;
    }

    void reset() {
        aimed = pending = null;
        aimedUuid = null;
        aimedOwner = null;
        aimedHunt = null;
        aimedBaritone = null;
        preAimTick = -1;
        switchedAt = -100;
    }

    private long lastAttack;
    private void trace(String event, LivingEntity target) {
        if (!event.equals("selected") && !event.equals("attempt") && Flight.enabled())
            Flight.linked("Reconciled", "melee", lastAttack, "result", event,
                    "health", target.getHealth(), "authorship", "UNKNOWN");
        var item = event.equals("selected") ? client.player.getMainHandItem().getItem().toString() : attemptedItem;
        world.traceThreat("melee", event + " entity=" + target.getId() + " hp=" + target.getHealth()
                + " item=" + item + " playerTick=" + client.player.tickCount);
    }
}
