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
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.EntityHitResult;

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

    private int weaponSlot() {
        var inv = client.player.getInventory();
        int axe = -1;
        int pickaxe = -1;
        int shovel = -1;
        for (int slot = 0; slot < 9; slot++) {
            var stack = inv.getItem(slot);
            if (stack.is(ItemTags.SWORDS)) return slot;
            if (axe < 0 && stack.is(ItemTags.AXES)) axe = slot;
            if (stack.is(ItemTags.PICKAXES) && UniversalGoalExecution.canKeepMining(stack)
                    && (pickaxe < 0 || stack.getMaxDamage() > inv.getItem(pickaxe).getMaxDamage()))
                pickaxe = slot;
            if (shovel < 0 && stack.is(ItemTags.SHOVELS)) shovel = slot;
        }
        if (axe >= 0) return axe;
        if (pickaxe >= 0) return pickaxe;
        return shovel >= 0 ? shovel : inv.getSelectedSlot();
    }

    private ItemStack weapon() {
        return client.player.getInventory().getItem(weaponSlot());
    }

    double estimatedWeaponDamage() {
        if (client.player == null) return 4.0;
        ItemStack stack = weapon();
        if (stack.is(ItemTags.SWORDS)) return 6.0;
        if (stack.is(ItemTags.AXES)) return 7.0;
        if (stack.is(net.minecraft.world.item.Items.IRON_PICKAXE)) return 4.0;
        if (stack.is(net.minecraft.world.item.Items.STONE_PICKAXE)) return 3.0;
        return 2.0;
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

    private boolean withinPreAimRange(LivingEntity target) {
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
        var center = aimed.getBoundingBox().getCenter();
        if (aimedHunt != null && aimedBaritone != null && aimedHunt.ownsHunt(aimEpoch)) {
            var rotation = RotationUtils.calcRotationFromVec3d(p.getEyePosition(), center,
                    aimedBaritone.getPlayerContext().playerRotations());
            aimedBaritone.getLookBehavior().updateTarget(rotation, true);
        }
        p.lookAt(Anchor.EYES, center);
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

    void defend(LivingEntity target) {
        control.runLocked(() -> attackLocked(target, target.getUUID(), Authority.GUARD,
                control.controlEpoch(), null, null));
    }

    void hunt(LivingEntity target, UUID id, long epoch, NativeBaritoneNavigator hunt, IBaritone baritone) {
        control.runLocked(() -> attackLocked(target, id, Authority.AGENT, epoch, hunt, baritone));
    }

    private void attackLocked(LivingEntity target, UUID id, Authority owner, long epoch,
                              NativeBaritoneNavigator hunt, IBaritone baritone) {
        long intent = Flight.plan("melee.check", "owner", owner, "epoch", epoch);
        if (!valid(target, id, owner, epoch, hunt) || (owner == Authority.GUARD && !reachable(target))) {
            Flight.linked("ActionDenied", "melee.check", intent, "reason", "INVALID_OR_UNREACHABLE");
            return;
        }
        var p = client.player;
        int now = p.tickCount;
        if (!prepareWeapon(target, now)) return;
        boolean inPreAim = withinPreAimRange(target);
        boolean inReach = reachable(target);
        if (!inPreAim && !inReach) return;
        int slot = p.getInventory().getSelectedSlot();
        ItemStack held = p.getMainHandItem();
        if (held.has(DataComponents.PIERCING_WEAPON) || !held.isItemEnabled(client.level.enabledFeatures())) return;
        boolean readyToHit = now - switchedAt >= p.getCurrentItemAttackStrengthDelay()
                && p.getAttackStrengthScale(.5f) >= .95f && !p.cannotAttackWithItem(held, 0)
                && !p.getCooldowns().isOnCooldown(held) && (pending != target || now - attemptedAt >= 10);
        if (owner == Authority.GUARD && !readyToHit && !inPreAim) return;
        boolean prepared = aimed == target && aimEpoch == epoch && (aimTick == now - 1 || preAimTick == now);
        aimed = target;
        aimedUuid = id;
        aimedOwner = owner;
        aimedHunt = hunt;
        aimedBaritone = baritone;
        aimEpoch = epoch;
        aimTick = now;
        var center = target.getBoundingBox().getCenter();
        if (hunt != null && hunt.ownsHunt(epoch)) {
            var rotation = RotationUtils.calcRotationFromVec3d(p.getEyePosition(), center,
                    baritone.getPlayerContext().playerRotations());
            long look = Flight.attempt("MeleeExecutor.updateTarget");
            baritone.getLookBehavior().updateTarget(rotation, true);
            Flight.returned("MeleeExecutor.updateTarget", look);
        }
        long call2 = Flight.attempt("MeleeExecutor.lookAt");
        p.lookAt(Anchor.EYES, center);
        Flight.returned("MeleeExecutor.lookAt", call2);
        if (!inReach || !readyToHit || !prepared || !(client.hitResult instanceof EntityHitResult hit) || hit.getEntity() != target
                || !p.getAttackRangeWith(held).isInRange(p, hit.getLocation())
                || !valid(target, id, owner, epoch, hunt) || !reachable(target)) return;
        if (owner == Authority.AGENT && hunt.isActive()) {
            double range = p.getAttackRangeWith(held).effectiveMaxRange(p) - .15;
            if (target.getBoundingBox().distanceToSqr(p.getEyePosition()) > range * range) return;
        }
        strike(target, slot, held);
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
            if (pending.isDeadOrDying()) trace("death_confirmed", pending);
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
