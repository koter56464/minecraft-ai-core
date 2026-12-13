package dev.mcaicore.fabric;

import dev.mcaicore.Flight;
import dev.mcaicore.InventoryProvenanceGate;

import dev.mcaicore.autonomy.ItemRecipe;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Paper-compatible client-side vanilla container crafting & crafting-table placement executor.
 *
 * <p>Uses exclusively vanilla {@link net.minecraft.client.multiplayer.MultiPlayerGameMode#handleContainerInput}
 * and {@code useItemOn}, paces container actions across ticks, verifies output through observed
 * inventory counts, and cleans up crafting grids cleanly on completion or interruption.
 */
final class ClientCraftingExecutor {
    private static final int STEP_TIMEOUT_TICKS = 220;
    private static final int CLICK_COOLDOWN_TICKS = 2;

    private enum CraftPhase {
        OPEN_TABLE,
        CLEAR_CARRIED,
        CLEAR_GRID,
        PICK_INGREDIENT,
        PLACE_ONE_IN_GRID,
        RETURN_REMAINDER,
        WAIT_RESULT,
        TAKE_RESULT,
        CLEANUP_AND_VERIFY
    }

    private final Minecraft client;
    private final Logger log;

    private ItemRecipe activeRecipe;
    private int craftsRemaining;
    private int transferredOutput;
    private int expectedMinOutput;
    private BlockPos tablePos;
    private BlockHitResult tableHit;
    private CraftPhase phase;
    private int gridCursor;
    private int sourceMenuSlot = -1;
    private int ticksInPhase;
    private long startTick;
    private long lastClickTick = -100;
    private CraftingMenu openedTable;
    private boolean openingTable;
    private record InventoryChange(String item, int before, int after, int playerTick) { }
    private InventoryChange changed;

    private void observeChange(String item, int before) {
        int after = countItemInInventory(item);
        if (before != after) changed = new InventoryChange(item, before, after, client.player.tickCount);
    }

    void reconcileContainerChanges(InventoryProvenanceGate gate, Set<String> pending) {
        var change = changed;
        changed = null;
        if (change == null || client.player == null || pending.contains(change.item)) return;
        int age = client.player.tickCount - change.playerTick;
        if (age >= 0 && age <= 2 && gate.observeContainerChange(change.item, change.before, change.after)) {
            Flight.event("Reconciled", "goal.container", "item", change.item, "before", change.before,
                    "after", change.after, "attribution", "NON_MINING");
        }
    }

    ClientCraftingExecutor(Minecraft client, Logger log) {
        this.client = Objects.requireNonNull(client, "client");
        this.log = Objects.requireNonNull(log, "log");
    }

    void beginCraft(ItemRecipe recipe, int targetOutputAmount, BlockHitResult hit, long tick) {
        this.activeRecipe = Objects.requireNonNull(recipe, "recipe");
        this.craftsRemaining = Math.max(1, (targetOutputAmount + recipe.outputCount() - 1) / recipe.outputCount());
        this.expectedMinOutput = countItemInInventory(recipe.outputItem()) + targetOutputAmount;
        this.transferredOutput = 0;
        this.tableHit = hit;
        this.tablePos = hit == null ? null : hit.getBlockPos().immutable();
        this.phase = recipe.requiresCraftingTable() ? CraftPhase.OPEN_TABLE : CraftPhase.CLEAR_CARRIED;
        this.gridCursor = 0;
        this.sourceMenuSlot = -1;
        this.ticksInPhase = 0;
        this.startTick = tick;
        this.lastClickTick = -100;
        this.openedTable = null;
        this.openingTable = false;
    }

    boolean ownsScreen() {
        return openingTable && client.player != null && client.gui.screen() instanceof CraftingScreen screen
                && screen.getMenu() == client.player.containerMenu
                && (openedTable == null || openedTable == screen.getMenu());
    }

    void releaseMenuToPlayer() {
        activeRecipe = null;
        phase = null;
        sourceMenuSlot = -1;
        openedTable = null;
        openingTable = false;
        tableHit = null;
        tablePos = null;
    }

    void stop() {
        if (activeRecipe == null) return;
        if (client.player != null && client.gameMode != null) {
            try {
                AbstractContainerMenu menu = client.player.containerMenu;
                if (ownsScreen()) {
                    long call1 = Flight.attempt("ClientCraftingExecutor.closeContainer");
                    client.player.closeContainer();
                    Flight.returned("ClientCraftingExecutor.closeContainer", call1);
                } else if (!activeRecipe.requiresCraftingTable() && menu instanceof InventoryMenu invMenu) {
                    if (!invMenu.getCarried().isEmpty()) {
                        int free = findFreeStorageSlot(invMenu, InventoryMenu.INV_SLOT_START, InventoryMenu.USE_ROW_SLOT_END);
                        if (free >= 0) {
                            long call2 = Flight.attempt("ClientCraftingExecutor.handleContainerInput", "slot", free, "button", 0, "operation", ContainerInput.PICKUP);
                            client.gameMode.handleContainerInput(invMenu.containerId, free, 0, ContainerInput.PICKUP, client.player);
                            Flight.returned("ClientCraftingExecutor.handleContainerInput", call2);
                        }
                    }
                    for (int s = InventoryMenu.CRAFT_SLOT_START; s < InventoryMenu.CRAFT_SLOT_END; s++) {
                        if (!invMenu.getSlot(s).getItem().isEmpty()) {
                            long call3 = Flight.attempt("ClientCraftingExecutor.handleContainerInput", "slot", s, "button", 0, "operation", ContainerInput.QUICK_MOVE);
                            client.gameMode.handleContainerInput(invMenu.containerId, s, 0, ContainerInput.QUICK_MOVE, client.player);
                            Flight.returned("ClientCraftingExecutor.handleContainerInput", call3);
                        }
                    }
                }
            } catch (RuntimeException ignored) { }
        }
        releaseMenuToPlayer();
    }

    StepTickResult tickCraft(long tick) {
        if (activeRecipe == null || client.player == null || client.gameMode == null || client.level == null) {
            return StepTickResult.failed("CRAFT_ENV_UNAVAILABLE");
        }
        if (!activeRecipe.requiresCraftingTable() && client.player.containerMenu != client.player.inventoryMenu) {
            return StepTickResult.failed("INVENTORY_MENU_IN_USE");
        }
        if (tick - startTick > STEP_TIMEOUT_TICKS) {
            stop();
            return StepTickResult.replan("CRAFT_TIMEOUT");
        }
        ticksInPhase++;

        if (activeRecipe.requiresCraftingTable()) {
            if (phase == CraftPhase.OPEN_TABLE) {
                if (tablePos == null || !client.level.getBlockState(tablePos).is(Blocks.CRAFTING_TABLE)) {
                    stop();
                    return StepTickResult.replan("CRAFTING_TABLE_MISSING");
                }
                if (ownsScreen() && client.player.containerMenu instanceof CraftingMenu opened) {
                    openedTable = opened;
                    phase = CraftPhase.CLEAR_CARRIED;
                    ticksInPhase = 0;
                    return StepTickResult.RUNNING;
                }
                if (!openingTable) {
                    if (client.gui.screen() != null || client.player.containerMenu != client.player.inventoryMenu
                            || !client.player.containerMenu.getCarried().isEmpty()) {
                        return StepTickResult.failed("CRAFTING_MENU_BUSY");
                    }
                    long aimCall = Flight.attempt("ClientCraftingExecutor.lookAt");
                    lookAt(tableHit.getLocation());
                    Flight.returned("ClientCraftingExecutor.lookAt", aimCall);
                    openingTable = true;
                    long call4 = Flight.attempt("ClientCraftingExecutor.useItemOn", "block", tableHit.getBlockPos());
                    client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND, tableHit);
                    Flight.returned("ClientCraftingExecutor.useItemOn", call4);
                }
                if (ticksInPhase > 30) {
                    stop();
                    return StepTickResult.replan("CRAFTING_TABLE_OPEN_TIMEOUT");
                }
                return StepTickResult.RUNNING;
            }
            if (!ownsScreen()) {
                stop();
                return StepTickResult.replan("CRAFTING_MENU_CLOSED");
            }
        }

        AbstractContainerMenu menu = activeRecipe.requiresCraftingTable()
                ? client.player.containerMenu
                : client.player.inventoryMenu;
        if (tick - lastClickTick < CLICK_COOLDOWN_TICKS) {
            return StepTickResult.RUNNING;
        }
        int craftStart = activeRecipe.requiresCraftingTable() ? 1 : InventoryMenu.CRAFT_SLOT_START;
        int craftCount = activeRecipe.requiresCraftingTable() ? 9 : InventoryMenu.CRAFT_SLOT_COUNT;
        int invStart = activeRecipe.requiresCraftingTable() ? 10 : InventoryMenu.INV_SLOT_START;
        int invEnd = activeRecipe.requiresCraftingTable() ? 46 : InventoryMenu.USE_ROW_SLOT_END;
        int resultSlot = 0;

        // Skip zero-click no-op CLEAR_CARRIED / CLEAR_GRID transitions in the same tick.
        if (phase == CraftPhase.CLEAR_CARRIED && menu.getCarried().isEmpty()) {
            phase = CraftPhase.CLEAR_GRID;
            ticksInPhase = 0;
        }
        if (phase == CraftPhase.CLEAR_GRID) {
            boolean gridEmpty = true;
            for (int i = 0; i < craftCount; i++) {
                if (!menu.getSlot(craftStart + i).getItem().isEmpty()) {
                    gridEmpty = false;
                    break;
                }
            }
            if (gridEmpty) {
                gridCursor = 0;
                phase = CraftPhase.PICK_INGREDIENT;
                ticksInPhase = 0;
            }
        }

        switch (phase) {
            case CLEAR_CARRIED -> {
                if (!menu.getCarried().isEmpty()) {
                    int free = findFreeStorageSlot(menu, invStart, invEnd);
                    if (free < 0) return StepTickResult.failed("INVENTORY_FULL_FOR_CRAFT");
                    click(menu, free, 0, ContainerInput.PICKUP, tick);
                    return StepTickResult.RUNNING;
                }
                phase = CraftPhase.CLEAR_GRID;
                ticksInPhase = 0;
                return StepTickResult.RUNNING;
            }
            case CLEAR_GRID -> {
                for (int i = 0; i < craftCount; i++) {
                    if (!menu.getSlot(craftStart + i).getItem().isEmpty()) {
                        click(menu, craftStart + i, 0, ContainerInput.QUICK_MOVE, tick);
                        return StepTickResult.RUNNING;
                    }
                }
                gridCursor = 0;
                phase = CraftPhase.PICK_INGREDIENT;
                ticksInPhase = 0;
                return StepTickResult.RUNNING;
            }
            case PICK_INGREDIENT -> {
                while (gridCursor < craftCount && activeRecipe.slots().get(gridCursor) == null) {
                    gridCursor++;
                }
                if (gridCursor >= craftCount) {
                    if (!menu.getCarried().isEmpty()) {
                        int returnSlot = (sourceMenuSlot >= 0 && menu.getSlot(sourceMenuSlot).getItem().isEmpty())
                                ? sourceMenuSlot : findFreeStorageSlot(menu, invStart, invEnd);
                        if (returnSlot < 0) return StepTickResult.failed("INVENTORY_FULL_FOR_CRAFT");
                        click(menu, returnSlot, 0, ContainerInput.PICKUP, tick);
                        sourceMenuSlot = -1;
                        return StepTickResult.RUNNING;
                    }
                    phase = CraftPhase.WAIT_RESULT;
                    ticksInPhase = 0;
                    return StepTickResult.RUNNING;
                }
                String neededItem = activeRecipe.slots().get(gridCursor);
                if (!menu.getCarried().isEmpty()) {
                    if (neededItem.equals(itemIdOf(menu.getCarried()))) {
                        // Reuse carried stack across identical recipe slots without redundant drop/pickup packets.
                        click(menu, craftStart + gridCursor, 1, ContainerInput.PICKUP, tick);
                        gridCursor++;
                        ticksInPhase = 0;
                        return StepTickResult.RUNNING;
                    }
                    int returnSlot = (sourceMenuSlot >= 0 && menu.getSlot(sourceMenuSlot).getItem().isEmpty())
                            ? sourceMenuSlot : findFreeStorageSlot(menu, invStart, invEnd);
                    if (returnSlot < 0) return StepTickResult.failed("INVENTORY_FULL_FOR_CRAFT");
                    click(menu, returnSlot, 0, ContainerInput.PICKUP, tick);
                    sourceMenuSlot = -1;
                    return StepTickResult.RUNNING;
                }
                int slot = findItemSlot(menu, invStart, invEnd, neededItem);
                if (slot < 0) {
                    log.warn("MCAICORE craft_replan reason=MISSING_INGREDIENT item={} cursor={} carried={} g1={} g2={} g3={} g4={} res={}",
                            neededItem, gridCursor, menu.getCarried(),
                            menu.getSlot(craftStart).getItem(), menu.getSlot(craftStart + 1).getItem(),
                            menu.getSlot(craftStart + 2).getItem(), menu.getSlot(craftStart + 3).getItem(),
                            menu.getSlot(resultSlot).getItem());
                    stop();
                    return StepTickResult.replan("MISSING_INGREDIENT:" + neededItem);
                }
                sourceMenuSlot = slot;
                click(menu, slot, 0, ContainerInput.PICKUP, tick);
                phase = CraftPhase.PLACE_ONE_IN_GRID;
                ticksInPhase = 0;
                return StepTickResult.RUNNING;
            }
            case PLACE_ONE_IN_GRID -> {
                if (menu.getCarried().isEmpty()) {
                    phase = CraftPhase.PICK_INGREDIENT;
                    return StepTickResult.RUNNING;
                }
                // Right-click places exactly 1 item from carried stack into the target crafting slot.
                click(menu, craftStart + gridCursor, 1, ContainerInput.PICKUP, tick);
                gridCursor++;
                phase = CraftPhase.PICK_INGREDIENT;
                ticksInPhase = 0;
                return StepTickResult.RUNNING;
            }
            case RETURN_REMAINDER -> {
                phase = CraftPhase.PICK_INGREDIENT;
                ticksInPhase = 0;
                return StepTickResult.RUNNING;
            }
            case WAIT_RESULT -> {
                ItemStack res = menu.getSlot(resultSlot).getItem();
                if (!res.isEmpty() && itemIdOf(res).equals(activeRecipe.outputItem())) {
                    phase = CraftPhase.TAKE_RESULT;
                    ticksInPhase = 0;
                    return StepTickResult.RUNNING;
                }
                if (ticksInPhase > 20) {
                    log.warn("MCAICORE craft_replan reason=CRAFT_RESULT_NOT_READY target={} carried={} g1={} g2={} g3={} g4={} res={}",
                            activeRecipe.outputItem(), menu.getCarried(),
                            menu.getSlot(craftStart).getItem(), menu.getSlot(craftStart + 1).getItem(),
                            menu.getSlot(craftStart + 2).getItem(), menu.getSlot(craftStart + 3).getItem(),
                            menu.getSlot(resultSlot).getItem());
                    stop();
                    return StepTickResult.replan("CRAFT_RESULT_NOT_READY");
                }
                return StepTickResult.RUNNING;
            }
            case TAKE_RESULT -> {
                ItemStack res = menu.getSlot(resultSlot).getItem();
                if (!res.isEmpty() && itemIdOf(res).equals(activeRecipe.outputItem())) {
                    int amount = res.getCount();
                    click(menu, resultSlot, 0, ContainerInput.QUICK_MOVE, tick);
                    if (menu.getSlot(resultSlot).getItem().isEmpty()) {
                        transferredOutput += amount;
                        craftsRemaining--;
                    }
                }
                phase = CraftPhase.CLEANUP_AND_VERIFY;
                ticksInPhase = 0;
                return StepTickResult.RUNNING;
            }
            case CLEANUP_AND_VERIFY -> {
                // Verify grid is empty before either starting the next craft or finishing.
                for (int i = 0; i < craftCount; i++) {
                    if (!menu.getSlot(craftStart + i).getItem().isEmpty()) {
                        click(menu, craftStart + i, 0, ContainerInput.QUICK_MOVE, tick);
                        return StepTickResult.RUNNING;
                    }
                }
                int observed = countItemInInventory(activeRecipe.outputItem());
                if (craftsRemaining <= 0 && observed >= expectedMinOutput) {
                    log.info("MCAICORE autonomy_craft_complete item={} observedCount={} expectedMin={}",
                            activeRecipe.outputItem(), observed, expectedMinOutput);
                    stop();
                    return StepTickResult.COMPLETED;
                }
                if (craftsRemaining <= 0) {
                    if (ticksInPhase <= 10) {
                        return StepTickResult.RUNNING;
                    }
                    log.warn("MCAICORE craft_replan reason=CRAFT_OUTPUT_UNCONFIRMED target={} observed={} expectedMin={} carried={} res={}",
                            activeRecipe.outputItem(), observed, expectedMinOutput, menu.getCarried(),
                            menu.getSlot(resultSlot).getItem());
                    stop();
                    return StepTickResult.replanAfterTransfer("CRAFT_OUTPUT_UNCONFIRMED", transferredOutput);
                }
                gridCursor = 0;
                phase = CraftPhase.PICK_INGREDIENT;
                ticksInPhase = 0;
                return StepTickResult.RUNNING;
            }
            default -> {
                return StepTickResult.RUNNING;
            }
        }
    }

    /**
     * Moves an item matching {@code itemId} into a hotbar slot (preferring existing hotbar slot)
     * using vanilla {@link ContainerInput#SWAP} when needed, and selects it.
     * Returns selected hotbar slot (0..8) or -1 if absent.
     */
    int selectOrSwapToHotbar(String itemId, int preferredHotbarSlot) {
        return selectOrSwapToHotbar(stack -> !stack.isEmpty() && itemId.equals(itemIdOf(stack)), preferredHotbarSlot);
    }

    int selectOrSwapToHotbar(Predicate<ItemStack> matches, int preferredHotbarSlot) {
        if (client.player == null || client.gameMode == null) return -1;
        var inv = client.player.getInventory();
        for (int s = 0; s < 9; s++) {
            if (matches.test(inv.getItem(s))) {
                long call5 = Flight.attempt("ClientCraftingExecutor.setSelectedSlot", "slot", s);
                inv.setSelectedSlot(s);
                Flight.returned("ClientCraftingExecutor.setSelectedSlot", call5);
                return s;
            }
        }
        if (client.player.containerMenu != client.player.inventoryMenu) return -1;
        for (int slot = InventoryMenu.INV_SLOT_START; slot < InventoryMenu.INV_SLOT_END; slot++) {
            if (!matches.test(client.player.inventoryMenu.getSlot(slot).getItem())) continue;
            int targetHotbar = chooseNonEssentialHotbarSlot(preferredHotbarSlot);
            long call6 = Flight.attempt("ClientCraftingExecutor.handleContainerInput", "slot", slot, "button", targetHotbar, "operation", ContainerInput.SWAP);
            client.gameMode.handleContainerInput(client.player.inventoryMenu.containerId, slot, targetHotbar, ContainerInput.SWAP, client.player);
            Flight.returned("ClientCraftingExecutor.handleContainerInput", call6);
            long call7 = Flight.attempt("ClientCraftingExecutor.setSelectedSlot", "slot", targetHotbar);
            inv.setSelectedSlot(targetHotbar);
            Flight.returned("ClientCraftingExecutor.setSelectedSlot", call7);
            return targetHotbar;
        }
        return -1;
    }

    void placeWorkstation(Block block, BlockHitResult hit) {
        String item = BuiltInRegistries.BLOCK.getKey(block).toString();
        int slot = selectOrSwapToHotbar(item, 7);
        if (slot < 0) return;
        long aimCall = Flight.attempt("ClientCraftingExecutor.lookAt");
        lookAt(hit.getLocation());
        Flight.returned("ClientCraftingExecutor.lookAt", aimCall);
        placeSelectedBlock(hit);
    }

    net.minecraft.world.InteractionResult placeSelectedBlock(BlockHitResult hit) {
        String item = itemIdOf(client.player.getMainHandItem());
        int before = countItemInInventory(item);
        long call = Flight.attempt("ClientCraftingExecutor.useItemOn", "block", hit.getBlockPos());
        var result = client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND, hit);
        Flight.returned("ClientCraftingExecutor.useItemOn", call);
        if (result.consumesAction()) observeChange(item, before);
        return result;
    }

    void lookAt(Vec3 target) {
        if (client.player == null || target == null) return;
        Vec3 eye = client.player.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) (-Math.toDegrees(Math.atan2(dy, horiz)));
        long call9 = Flight.attempt("ClientCraftingExecutor.setYRot", "yaw", yaw);
        client.player.setYRot(yaw);
        Flight.returned("ClientCraftingExecutor.setYRot", call9);
        long call10 = Flight.attempt("ClientCraftingExecutor.setXRot", "pitch", Math.clamp(pitch, -90.0f, 90.0f));
        client.player.setXRot(Math.clamp(pitch, -90.0f, 90.0f));
        Flight.returned("ClientCraftingExecutor.setXRot", call10);
    }

    private int chooseNonEssentialHotbarSlot(int preferred) {
        var inv = client.player.getInventory();
        for (int s = 0; s < 9; s++) {
            if (inv.getItem(s).isEmpty()) return s;
        }
        int clamped = Math.clamp(preferred, 0, 8);
        if (!inv.getItem(clamped).isDamageableItem()) return clamped;
        for (int s = 8; s >= 0; s--) {
            if (!inv.getItem(s).isDamageableItem()) return s;
        }
        return clamped;
    }

    void click(AbstractContainerMenu menu, int slot, int button, ContainerInput input, long tick) {
        lastClickTick = tick;
        var source = menu.getSlot(slot).getItem();
        String item = itemIdOf(source.isEmpty() ? menu.getCarried() : source);
        int before = countItemInInventory(item);
        long call11 = Flight.attempt("ClientCraftingExecutor.handleContainerInput", "slot", slot, "button", button, "operation", input);
        if (input == ContainerInput.QUICK_MOVE && client.getSingleplayerServer() != null) {
            dev.mcaicore.fabric.server.MenuOrigin.automated(
                    () -> client.gameMode.handleContainerInput(menu.containerId, slot, button, input, client.player));
        } else {
            client.gameMode.handleContainerInput(menu.containerId, slot, button, input, client.player);
        }
        Flight.returned("ClientCraftingExecutor.handleContainerInput", call11);
        observeChange(item, before);
    }

    int findItemSlot(AbstractContainerMenu menu, int startInclusive, int endExclusive, String itemId) {
        for (int i = startInclusive; i < endExclusive && i < menu.slots.size(); i++) {
            ItemStack stack = menu.getSlot(i).getItem();
            if (!stack.isEmpty() && itemId.equals(itemIdOf(stack))) return i;
        }
        return -1;
    }

    private int findFreeStorageSlot(AbstractContainerMenu menu, int startInclusive, int endExclusive) {
        for (int i = startInclusive; i < endExclusive && i < menu.slots.size(); i++) {
            if (menu.getSlot(i).getItem().isEmpty()) return i;
        }
        return -1;
    }

    int countItemInInventory(String itemId) {
        if (client.player == null || itemId == null) return 0;
        var inv = client.player.getInventory();
        int total = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && itemId.equals(itemIdOf(s))) total += s.getCount();
        }
        return total;
    }

    static String itemIdOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }
}
