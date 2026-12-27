package dev.mcaicore.fabric;

import dev.mcaicore.Flight;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.tags.BlockTags;

/** Value snapshots only. Missing cells and entities outside this bounded sample are unknown. */
final class ObservedWorld {
    record Stack(int slot, String item, int count, int damage, int maxDamage) {}
    record Effect(String effect, int amplifier, int ticks) {}
    record Cell(int dx, int dy, int dz, String block, boolean collision, double top,
                boolean fluid, boolean fire, boolean support) {}
    record Actor(int id, String type, double x, double y, double z, double vx, double vy, double vz, Stack drop) {}
    record Values(List<?> rows, boolean truncated) {
        Values { rows = List.copyOf(rows); }
        int weight() { return 64 + 640 * rows.size(); }
    }

    private Map<String,Object> last = Map.of();
    private int keys;
    private double x, y, z;
    void reset() { last = Map.of(); keys = 0; }

    Values relative(BlockPos pos) {
        return new Values(List.of(pos.getX()-(int)x, pos.getY()-(int)y, pos.getZ()-(int)z), false);
    }

    private static Stack stack(int slot, ItemStack stack) {
        return new Stack(slot, BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                stack.getCount(), stack.getDamageValue(), stack.getMaxDamage());
    }

    Object[] snapshot(Minecraft c, boolean key, long revision, boolean manual, boolean ready) {
        var p = c.player;
        var level = c.level;
        if (last.isEmpty()) {
            x = Math.floor(p.getX());
            y = Math.floor(p.getY());
            z = Math.floor(p.getZ());
        }
        var state = new LinkedHashMap<String,Object>();
        var velocity = p.getDeltaMovement();
        state.put("x", p.getX()-x);
        state.put("y", p.getY()-y);
        state.put("z", p.getZ()-z);
        state.put("vx", velocity.x);
        state.put("vy", velocity.y);
        state.put("vz", velocity.z);
        state.put("yaw", p.getYRot());
        state.put("pitch", p.getXRot());
        state.put("ground", p.onGround());
        state.put("sprint", p.isSprinting());
        state.put("mining", c.gameMode != null && c.gameMode.isDestroying());
        state.put("using", p.isUsingItem());
        state.put("health", p.getHealth());
        state.put("air", p.getAirSupply());
        state.put("food", p.getFoodData().getFoodLevel());
        state.put("saturation", p.getFoodData().getSaturationLevel());
        state.put("focus", c.isWindowActive());
        state.put("screen", c.gui == null || c.gui.screen() == null ? "NONE" :
                p.containerMenu != p.inventoryMenu ? "CONTAINER" : "SCREEN");
        state.put("menu", p.containerMenu.containerId);
        state.put("menuRevision", p.containerMenu.getStateId());
        state.put("manual", manual);
        state.put("ready", ready);
        state.put("rain", level.isRaining());
        state.put("time", level.getGameTime());
        state.put("dimension", level.dimension().identifier().toString());
        var opt = c.options;
        int pressed = (opt.keyUp.isDown() ? 1 : 0) | (opt.keyDown.isDown() ? 2 : 0)
                | (opt.keyLeft.isDown() ? 4 : 0) | (opt.keyRight.isDown() ? 8 : 0)
                | (opt.keyJump.isDown() ? 16 : 0) | (opt.keyShift.isDown() ? 32 : 0)
                | (opt.keyAttack.isDown() ? 64 : 0) | (opt.keyUse.isDown() ? 128 : 0)
                | (opt.keySprint.isDown() ? 256 : 0);
        state.put("keys", pressed);
        var inv = p.getInventory();
        state.put("selected", inv.getSelectedSlot());
        var stacks = new ArrayList<Stack>();
        for (int i = 0; i < Math.min(inv.getContainerSize(), 64); i++) {
            var item = inv.getItem(i);
            if (!item.isEmpty()) stacks.add(stack(i, item));
        }
        if (!p.containerMenu.getCarried().isEmpty()) stacks.add(stack(-1, p.containerMenu.getCarried()));
        state.put("inventory", new Values(stacks, inv.getContainerSize() > 64));
        var effects = new ArrayList<Effect>();
        for (var e : p.getActiveEffects()) {
            if (effects.size() >= 32) break;
            effects.add(new Effect(BuiltInRegistries.MOB_EFFECT.getKey(e.getEffect().value()).toString(),
                    e.getAmplifier(), e.getDuration()));
        }
        state.put("effects", new Values(effects, p.getActiveEffects().size() > 32));
        state.put("cells", cells(c));
        var entities = new ArrayList<Actor>();
        int checked = 0;
        for (var e : level.entitiesForRendering()) {
            if (++checked > 128 || entities.size() >= 24) break;
            if (e == p || e.isInvisible() || e.distanceToSqr(p) > 256 || !p.hasLineOfSight(e)) continue;
            var v = e.getDeltaMovement();
            entities.add(new Actor(e.getId(), BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString(),
                    e.getX()-x, e.getY()-y, e.getZ()-z, v.x, v.y, v.z,
                    e instanceof ItemEntity item ? stack(-1, item.getItem()) : null));
        }
        state.put("entities", new Values(entities, checked > 128 || entities.size() == 24));
        if (keys != pressed) {
            Flight.event(keys == 0 ? "InputBegin" : pressed == 0 ? "InputEnd" : "InputDelta",
                    "effective", "before", keys, "after", pressed);
            keys = pressed;
        }
        var changes = new ArrayList<Object>(80);
        changes.add("baseRevision");
        changes.add(key ? 0L : revision-1);
        state.forEach((k,v) -> {
            if (key || !Objects.equals(last.get(k), v)) {
                changes.add(k);
                changes.add(v);
            }
        });
        last = state;
        return changes.toArray();
    }

    private Values cells(Minecraft c) {
        var level = c.level;
        BlockPos feet = c.player.blockPosition();
        var rows = new ArrayList<Cell>(11);
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            if (dx != 0 && dz != 0) continue;
            for (int dy = dx == 0 && dz == 0 ? 1 : 0; dy >= -1; dy--) {
                BlockPos pos = feet.offset(dx, dy, dz);
                if (!level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) break;
                var b = level.getBlockState(pos);
                var shape = b.getCollisionShape(level, pos);
                boolean solid = !shape.isEmpty();
                String block = b.is(Blocks.CRAFTING_TABLE) ? "crafting_table" : b.is(Blocks.FURNACE) ?
                        "furnace" : b.isAir() ? "air" : solid ? "solid" : "other";
                rows.add(new Cell(dx, dy, dz, block, solid, solid ? shape.bounds().maxY : 0,
                        !b.getFluidState().isEmpty(), b.is(BlockTags.FIRE) || b.is(Blocks.LAVA),
                        solid && dy == -1));
                if (solid && (dx != 0 || dz != 0)) break;
            }
        }
        return new Values(rows, true);
    }
}
