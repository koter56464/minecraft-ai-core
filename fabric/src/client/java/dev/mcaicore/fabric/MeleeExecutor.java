package dev.mcaicore.fabric;

import dev.mcaicore.Flight;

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
    private long aimEpoch;
    private int aimTick;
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
        for (int slot = 0; slot < 9; slot++) {
            var stack = inv.getItem(slot);
            if (stack.is(ItemTags.SWORDS)) return slot;
            if (axe < 0 && stack.is(ItemTags.AXES)) axe = slot;
        }
        return axe >= 0 ? axe : inv.getSelectedSlot();
    }

    private ItemStack weapon() {
        return client.player.getInventory().getItem(weaponSlot());
    }

    double followDistance() {
        var player = client.player;
        return Math.max(1, player.getAttackRangeWith(weapon()).effectiveMaxRange(player) - 1.25);
    }

    boolean reachable(LivingEntity target) {
        var player = client.player;
        return player.isWithinAttackRange(weapon(), target.getBoundingBox(), 0)
                && player.hasLineOfSight(target);
    }

    private boolean valid(LivingEntity target, UUID id, Authority owner, long epoch) {
        var p = client.player;
        if (p == null || client.level == null || client.gameMode == null || !p.isAlive()
                || p.isSpectator() || p.isUsingItem() || client.gameMode.isDestroying()
                || !ready.test(owner) || world.isManualInputDown() || world.isBaritoneDriving()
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
        tryAttack(target, target.getUUID(), Authority.GUARD, control.controlEpoch());
    }

    void tryAttack(LivingEntity target, UUID id, Authority owner, long epoch) {
        control.runLocked(() -> attackLocked(target, id, owner, epoch));
    }

    private void attackLocked(LivingEntity target, UUID id, Authority owner, long epoch) {
        long intent = Flight.plan("melee.check", "owner", owner, "epoch", epoch);
        if (!valid(target, id, owner, epoch) || !reachable(target)) {
            Flight.linked("ActionDenied", "melee.check", intent, "reason", "INVALID_OR_UNREACHABLE");
            return;
        }
        var p = client.player;
        int now = p.tickCount;
        int slot = weaponSlot();
        if (p.getInventory().getSelectedSlot() != slot) {
            long call1 = Flight.attempt("MeleeExecutor.setSelectedSlot", "slot", slot);
            p.getInventory().setSelectedSlot(slot);
            Flight.returned("MeleeExecutor.setSelectedSlot", call1);
            switchedAt = now;
            aimed = null;
            trace("selected", target);
            return;
        }
        ItemStack held = p.getMainHandItem();
        if (held.has(DataComponents.PIERCING_WEAPON) || !held.isItemEnabled(client.level.enabledFeatures())) return;
        // Let vanilla apply new hand attributes, then allow a full recharge for the new item.
        if (now - switchedAt < p.getCurrentItemAttackStrengthDelay() || p.getAttackStrengthScale(.5f) < .95f
                || p.cannotAttackWithItem(held, 0) || p.getCooldowns().isOnCooldown(held)) return;
        if (pending == target && now - attemptedAt < 10) return;
        boolean prepared = aimed == target && aimEpoch == epoch && aimTick == now - 1;
        aimed = target;
        aimEpoch = epoch;
        aimTick = now;
        long call2 = Flight.attempt("MeleeExecutor.lookAt");
        p.lookAt(Anchor.EYES, target.getBoundingBox().getCenter());
        Flight.returned("MeleeExecutor.lookAt", call2);
        if (!prepared || !(client.hitResult instanceof EntityHitResult hit) || hit.getEntity() != target
                || !p.getAttackRangeWith(held).isInRange(p, hit.getLocation())
                || !valid(target, id, owner, epoch) || !reachable(target)) return;
        if (pending != null && !damageObserved) trace("unconfirmed", pending);
        damageObserved = false;
        pending = target;
        attemptedItem = held.getItem().toString();
        health = target.getHealth();
        attemptedAt = now;
        aimed = null;
        var animation = held.getAttackAnimation();
        Flight.plan("melee.attack", "prepared", prepared, "slot", slot, "health", health,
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
