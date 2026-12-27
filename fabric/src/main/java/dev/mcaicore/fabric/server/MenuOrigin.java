package dev.mcaicore.fabric.server;

import dev.mcaicore.CoreEngine.Token;
import java.util.ArrayDeque;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.FurnaceMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** Ordered, integrated-only record of the bot's vanilla result clicks. No packet is modified. */
public final class MenuOrigin {
    private MenuOrigin() { }

    private static final ScopedValue<Boolean> AUTOMATED = ScopedValue.newInstance();
    private record Sent(int container, int state, short slot, byte button, Token token) { }
    private static final ArrayDeque<Sent> pending = new ArrayDeque<>();
    private static Object server;
    private static UUID player;
    private static boolean overflow;

    public static void automated(Runnable click) {
        ScopedValue.where(AUTOMATED, true).run(click);
    }

    public static boolean candidate(ServerboundContainerClickPacket packet) {
        return packet.containerInput() == ContainerInput.QUICK_MOVE
                && (packet.slotNum() == 0 || packet.slotNum() == AbstractFurnaceMenu.RESULT_SLOT);
    }

    public static synchronized void disconnect() {
        pending.clear();
        server = null;
        player = null;
        overflow = false;
    }

    public static void sent(Object integratedServer, UUID local, ServerboundContainerClickPacket packet) {
        // Acquire the global provenance lock before the queue lock, never in the opposite order.
        Token lease = AUTOMATED.isBound() ? IntegratedServerProvenance.menuLease(local) : null;
        synchronized (MenuOrigin.class) {
            if (server != integratedServer || !local.equals(player)) {
                disconnect();
                server = integratedServer;
                player = local;
            }
            if (overflow) return;
            if (pending.size() >= 256) {
                pending.clear();
                overflow = true;
                return;
            }
            pending.addLast(new Sent(packet.containerId(), packet.stateId(), packet.slotNum(), packet.buttonNum(), lease));
        }
    }

    private static synchronized Token received(ServerPlayer owner, ServerboundContainerClickPacket packet) {
        if (owner.level().getServer() != server || !owner.getUUID().equals(player)) return null;
        Sent first = pending.pollFirst();
        if (first == null || first.container != packet.containerId() || first.state != packet.stateId()
                || first.slot != packet.slotNum() || first.button != packet.buttonNum()) {
            overflow = true; // Lost order. Fail closed until reconnect.
            pending.clear();
            return null;
        }
        return first.token;
    }

    public static void handle(ServerPlayer owner, ServerboundContainerClickPacket packet, Runnable click) {
        Token token = received(owner, packet);
        AbstractContainerMenu menu = owner.containerMenu;
        int slot = packet.slotNum();
        boolean result = (slot == 0 && (menu instanceof InventoryMenu || menu instanceof CraftingMenu))
                || (slot == AbstractFurnaceMenu.RESULT_SLOT && menu instanceof FurnaceMenu);
        if (token == null || !result || menu.containerId != packet.containerId()
                || !token.equals(IntegratedServerProvenance.menuLease(owner.getUUID()))) {
            click.run();
            return;
        }
        ItemStack output = menu.getSlot(slot).getItem().copy();
        if (output.isEmpty()) {
            click.run();
            return;
        }
        int before = count(owner, output.getItem());
        click.run();
        if (owner.containerMenu != menu || !menu.getSlot(slot).getItem().isEmpty()) return;
        int gained = count(owner, output.getItem()) - before;
        if (gained == output.getCount()) {
            IntegratedServerProvenance.resultTransferred(token, owner.getUUID(),
                    BuiltInRegistries.ITEM.getKey(output.getItem()).toString(), gained);
        }
    }

    private static int count(ServerPlayer owner, Item item) {
        int count = 0;
        for (var stack : owner.getInventory().getNonEquipmentItems()) if (stack.is(item)) count += stack.getCount();
        return count;
    }
}
