package dev.mcaicore.fabric;

import dev.mcaicore.Flight;

import dev.mcaicore.autonomy.ItemRecipe;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.FurnaceScreen;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.FurnaceMenu;
import net.minecraft.world.phys.BlockHitResult;
import org.slf4j.Logger;

/** Loads and collects a bounded batch through a vanilla furnace menu opened by this task. */
final class ClientSmeltingExecutor {
    private final Minecraft client;
    private final ClientCraftingExecutor clicks;
    private final Logger log;
    private FurnaceMenu menu;
    private ItemRecipe recipe;
    private long started;
    private long nextAction;
    private int batch;
    private int initialCount;
    private int loaded;
    private int sourceSlot = -1;
    private boolean loadingFuel;
    private int taken;

    ClientSmeltingExecutor(Minecraft client, ClientCraftingExecutor clicks, Logger log) {
        this.client = client;
        this.clicks = clicks;
        this.log = log;
    }

    boolean ownsScreen() {
        if (recipe == null || !(client.gui.screen() instanceof FurnaceScreen screen)) return false;
        return client.player != null && screen.getMenu() == client.player.containerMenu
                && (menu == null || screen.getMenu() == menu);
    }

    void releaseMenuToPlayer() {
        menu = null;
        recipe = null;
    }

    boolean begin(ItemRecipe nextRecipe, int amount, BlockHitResult hit, long tick) {
        if (client.gui.screen() != null || client.player.containerMenu != client.player.inventoryMenu
                || !client.player.containerMenu.getCarried().isEmpty()) return false;
        recipe = nextRecipe;
        batch = amount;
        started = nextAction = tick;
        initialCount = clicks.countItemInInventory(recipe.outputItem());
        loaded = taken = 0;
        sourceSlot = -1;
        loadingFuel = false;
        long call1 = Flight.attempt("ClientSmeltingExecutor.lookAt");
        clicks.lookAt(hit.getLocation());
        Flight.returned("ClientSmeltingExecutor.lookAt", call1);
        long call2 = Flight.attempt("ClientSmeltingExecutor.useItemOn", "block", hit.getBlockPos());
        client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND, hit);
        Flight.returned("ClientSmeltingExecutor.useItemOn", call2);
        return true;
    }

    StepTickResult tick(long tick) {
        if (menu == null) {
            if (ownsScreen() && client.player.containerMenu instanceof FurnaceMenu opened) {
                menu = opened;
                for (int slot = 0; slot < AbstractFurnaceMenu.SLOT_COUNT; slot++) {
                    if (menu.getSlot(slot).hasItem()) return StepTickResult.failed("FURNACE_NOT_EMPTY");
                }
            } else {
                return tick - started > 40 ? StepTickResult.replan("FURNACE_OPEN_TIMEOUT") : StepTickResult.RUNNING;
            }
        }
        if (!ownsScreen()) return StepTickResult.replan("FURNACE_MENU_CHANGED");
        if (tick - started > 200L * batch + 240) return StepTickResult.failed("SMELTING_TIMEOUT");
        if (tick < nextAction) return StepTickResult.RUNNING;

        if (!loadingFuel || loaded < batch || sourceSlot >= 0) {
            int targetSlot = loadingFuel ? AbstractFurnaceMenu.FUEL_SLOT : AbstractFurnaceMenu.INGREDIENT_SLOT;
            String item = recipe.slots().get(loadingFuel ? 1 : 0);
            if (sourceSlot >= 0 && (loaded == batch || menu.getCarried().isEmpty())) {
                if (!menu.getCarried().isEmpty()) click(sourceSlot, 0, ContainerInput.PICKUP, tick);
                sourceSlot = -1;
            } else if (loaded == batch) {
                loadingFuel = true;
                loaded = 0;
            } else if (sourceSlot < 0) {
                sourceSlot = clicks.findItemSlot(menu, AbstractFurnaceMenu.SLOT_COUNT, menu.slots.size(), item);
                if (sourceSlot < 0) return StepTickResult.replan("MISSING_SMELTING_INPUT:" + item);
                click(sourceSlot, 0, ContainerInput.PICKUP, tick);
            } else {
                if (!menu.getSlot(targetSlot).mayPlace(menu.getCarried())) {
                    return StepTickResult.failed("FURNACE_REJECTED_INPUT:" + item);
                }
                int before = menu.getCarried().getCount();
                click(targetSlot, 1, ContainerInput.PICKUP, tick);
                if (menu.getCarried().getCount() != before - 1) return StepTickResult.failed("FURNACE_INPUT_NOT_MOVED");
                loaded++;
            }
            return StepTickResult.RUNNING;
        }

        var result = menu.getSlot(AbstractFurnaceMenu.RESULT_SLOT).getItem();
        if (!result.isEmpty()) {
            if (!recipe.outputItem().equals(ClientCraftingExecutor.itemIdOf(result))) {
                return StepTickResult.failed("UNEXPECTED_SMELTING_RESULT");
            }
            int count = result.getCount();
            click(AbstractFurnaceMenu.RESULT_SLOT, 0, ContainerInput.QUICK_MOVE, tick);
            taken += count - menu.getSlot(AbstractFurnaceMenu.RESULT_SLOT).getItem().getCount();
            return StepTickResult.RUNNING;
        }
        if (taken < batch || clicks.countItemInInventory(recipe.outputItem()) < initialCount + batch) {
            return StepTickResult.RUNNING;
        }
        if (menu.getSlot(AbstractFurnaceMenu.FUEL_SLOT).hasItem()) {
            click(AbstractFurnaceMenu.FUEL_SLOT, 0, ContainerInput.QUICK_MOVE, tick);
        }
        log.info("MCAICORE autonomy_smelting_complete item={} collected={}", recipe.outputItem(), taken);
        return StepTickResult.COMPLETED;
    }

    void stop() {
        if (ownsScreen()) {
            long call3 = Flight.attempt("ClientSmeltingExecutor.closeContainer");
            client.player.closeContainer();
            Flight.returned("ClientSmeltingExecutor.closeContainer", call3);
        }
        releaseMenuToPlayer();
    }

    private void click(int slot, int button, ContainerInput input, long tick) {
        nextAction = tick + 2;
        clicks.click(menu, slot, button, input, tick);
    }
}
