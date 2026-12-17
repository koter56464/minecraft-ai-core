package dev.mcaicore.fabric;

import dev.mcaicore.CoreEngine;
import dev.mcaicore.Flight;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.ChestType;
import static dev.mcaicore.fabric.ClientCraftingExecutor.itemIdOf;

/** One opening per grant. A title alone never authorizes a transfer. */
final class AuthorizedDepot {
    private final Minecraft client;
    private final FabricWorldPort world;
    private final ExpeditionOrder.Depot grant;
    private final ChestBlockEntity chest;
    private final Supplier<CoreEngine.Token> owner;
    private final Predicate<BlockPos> permitted;
    private final Map<String,Integer> moved = new HashMap<>();
    private CoreEngine.Token bound;
    private ChestMenu opened;
    private long started = -1, observeAt;
    private int deposited;
    private String pendingItem;
    private int expected;
    private boolean released;

    AuthorizedDepot(Minecraft client, FabricWorldPort world, ExpeditionOrder.Depot grant,
                    Supplier<CoreEngine.Token> owner, Predicate<BlockPos> permitted) {
        this.client = client;
        this.world = world;
        this.grant = grant;
        this.owner = owner;
        this.permitted = permitted;
        chest = client.level != null && permitted.test(grant.cell())
                && client.level.getBlockEntity(grant.cell()) instanceof ChestBlockEntity c ? c : null;
    }

    boolean valid() {
        var p = grant.cell();
        return !released && chest != null && client.level != null && client.player != null
                && client.level == chest.getLevel() && !chest.isRemoved() && permitted.test(p)
                && client.level.getBlockEntity(p) == chest && client.level.getBlockState(p).is(Blocks.CHEST)
                && client.level.getBlockState(p).getValue(ChestBlock.TYPE) == ChestType.SINGLE
                && world.recordedHome() != null && world.recordedHome().distSqr(p) <= 64
                && client.level.getWorldBorder().isWithinBounds(p) && world.miningHit(p) != null;
    }

    boolean ownsScreen() {
        return !released && started >= 0 && client.player != null
                && client.gui.screen() instanceof ContainerScreen screen
                && screen.getMenu() == client.player.containerMenu
                && screen.getMenu().getContainer().getContainerSize() == 27
                && screen.getTitle().getString().equals(grant.title())
                && (opened == null || opened == screen.getMenu());
    }

    void close(boolean human) {
        if (!human && ownsScreen() && client.player.containerMenu.getCarried().isEmpty()) {
            long call = Flight.attempt("AuthorizedDepot.closeContainer");
            client.player.closeContainer();
            Flight.returned("AuthorizedDepot.closeContainer", call);
        }
        released = true;
    }

    StepTickResult tick(long tick, String output) {
        var token = owner.get();
        if (token == null || token.taskId() == null || !valid() || client.gameMode == null
                || !client.player.onGround() || client.player.isUsingItem() || world.isManualInputDown())
            return StepTickResult.failed("DEPOT_AUTHORITY_LOST");
        var p = client.player;
        if (started < 0) {
            if (client.gui.screen() != null || p.containerMenu != p.inventoryMenu || !p.inventoryMenu.getCarried().isEmpty())
                return StepTickResult.failed("DEPOT_MENU_BUSY");
            var hit = world.miningHit(grant.cell());
            if (hit == null || !hit.getBlockPos().equals(grant.cell())) return StepTickResult.failed("DEPOT_OUT_OF_REACH");
            started = tick;
            bound = token;
            p.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, hit.getLocation());
            long call = Flight.attempt("AuthorizedDepot.useItemOn", "block", hit.getBlockPos());
            client.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, hit);
            Flight.returned("AuthorizedDepot.useItemOn", call);
            return StepTickResult.RUNNING;
        }
        if (!token.equals(bound) || tick - started > 160) return StepTickResult.failed("DEPOT_EXPIRED");
        if (!ownsScreen()) return opened == null && client.gui.screen() == null && tick - started <= 30
                ? StepTickResult.RUNNING : StepTickResult.failed("DEPOT_MENU_MISMATCH");
        opened = (ChestMenu)p.containerMenu;
        if (!opened.getCarried().isEmpty()) return StepTickResult.failed("DEPOT_CURSOR_CHANGED");
        if (opened.getStateId() <= 0 || tick < observeAt) return StepTickResult.RUNNING;
        if (pendingItem != null) {
            if (world.inventoryCount(pendingItem) != expected) return StepTickResult.failed("DEPOT_DELTA_MISMATCH");
            pendingItem = null;
        }
        if (deposited < grant.depositSlots()) {
            for (int i = 9; i < 36; i++) {
                ItemStack stack = p.getInventory().getItem(i);
                if (stack.isEmpty()) continue;
                String id = itemIdOf(stack);
                if (grant.withdraw().containsKey(id) || !GatherSpace.disposable(i, id, output,
                        stack.getComponentsPatch().isEmpty(), p.getInventory().countItem(stack.getItem()) - stack.getCount()))
                    continue;
                int menuIndex = 27 + i - 9;
                if (!ItemStack.matches(opened.getSlot(menuIndex).getItem(), stack))
                    return StepTickResult.failed("DEPOT_SLOT_CHANGED");
                deposited++;
                return transfer(menuIndex, id, -stack.getCount(), tick);
            }
            return StepTickResult.failed("NO_REDUNDANT_STACK");
        }
        for (int i = 0; i < 27; i++) {
            var stack = opened.getSlot(i).getItem();
            if (stack.isEmpty()) continue;
            String id = itemIdOf(stack);
            if (id.equals(output) || !grant.permits(id, stack.getCount(), moved.getOrDefault(id, 0))) continue;
            moved.merge(id, stack.getCount(), Integer::sum);
            return transfer(i, id, stack.getCount(), tick);
        }
        if (!moved.equals(grant.withdraw())) return StepTickResult.failed("DEPOT_SHORTFALL");
        close(false);
        return StepTickResult.COMPLETED;
    }

    private StepTickResult transfer(int slot, String item, int delta, long tick) {
        expected = world.inventoryCount(item) + delta;
        pendingItem = item;
        observeAt = tick + 5;
        long call = Flight.attempt("AuthorizedDepot.handleContainerInput", "slot", slot,
                "button", 0, "operation", ContainerInput.QUICK_MOVE);
        client.gameMode.handleContainerInput(opened.containerId, slot, 0, ContainerInput.QUICK_MOVE, client.player);
        Flight.returned("AuthorizedDepot.handleContainerInput", call);
        return StepTickResult.RUNNING;
    }
}
