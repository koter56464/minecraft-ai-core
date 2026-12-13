package dev.mcaicore.fabric;

import dev.mcaicore.Flight;

import dev.mcaicore.autonomy.ItemRecipe;
import dev.mcaicore.autonomy.RecipeCatalog;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.FurnaceScreen;
import net.minecraft.core.BlockPos;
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
    private BlockPos furnace;
    private boolean paused;
    private boolean validating;
    private long started;
    private long nextAction;
    private int batch;
    private int initialCount;
    private int inputLoaded;
    private int fuelLoaded;
    private int fuelBudget;
    private int sourceSlot = -1;
    private int targetSlot;
    private int taken;

    ClientSmeltingExecutor(Minecraft client, ClientCraftingExecutor clicks, Logger log) {
        this.client = client;
        this.clicks = clicks;
        this.log = log;
    }

    boolean ownsScreen() {
        if (recipe == null || paused || !(client.gui.screen() instanceof FurnaceScreen screen)) return false;
        return client.player != null && screen.getMenu() == client.player.containerMenu
                && (menu == null || screen.getMenu() == menu);
    }

    void releaseMenuToPlayer() {
        menu = null;
        recipe = null;
        furnace = null;
        paused = false;
    }

    boolean suspended() {
        return paused;
    }

    boolean resume(BlockHitResult hit, long tick) {
        return paused && begin(recipe, batch, hit, tick);
    }

    boolean begin(ItemRecipe nextRecipe, int amount, BlockHitResult hit, long tick) {
        if (client.gui.screen() != null || client.player.containerMenu != client.player.inventoryMenu
                || !client.player.containerMenu.getCarried().isEmpty()) return false;
        if (paused) {
            if (!furnace.equals(hit.getBlockPos()) || !recipe.equals(nextRecipe) || amount != batch) return false;
        } else {
            furnace = hit.getBlockPos().immutable();
            recipe = nextRecipe;
            batch = amount;
            fuelBudget = RecipeCatalog.fuelForBatch(recipe.slots().get(1), batch);
            initialCount = clicks.countItemInInventory(recipe.outputItem());
            inputLoaded = fuelLoaded = taken = 0;
        }
        validating = true;
        paused = false;
        started = nextAction = tick;
        sourceSlot = -1;
        long call1 = Flight.attempt("ClientSmeltingExecutor.lookAt");
        clicks.lookAt(hit.getLocation());
        Flight.returned("ClientSmeltingExecutor.lookAt", call1);
        long call2 = Flight.attempt("ClientSmeltingExecutor.useItemOn", "block", hit.getBlockPos());
        client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND, hit);
        Flight.returned("ClientSmeltingExecutor.useItemOn", call2);
        return true;
    }

    StepTickResult tick(long tick) {
        if (paused || recipe == null) return StepTickResult.failed("FURNACE_BATCH_INACTIVE");
        if (menu == null) {
            // Opening the UI and receiving its initial contents are separate packets on Paper.
            if (ownsScreen() && client.player.containerMenu instanceof FurnaceMenu opened && opened.getStateId() > 0) {
                menu = opened;
            } else {
                if (tick - started <= 40) return StepTickResult.RUNNING;
                return inputLoaded > 0 ? StepTickResult.failed("FURNACE_RESUME_TIMEOUT")
                        : StepTickResult.replan("FURNACE_OPEN_TIMEOUT");
            }
        }
        if (!ownsScreen()) return StepTickResult.replan("FURNACE_MENU_CHANGED");
        if (tick - started > 200L * batch + 240) return StepTickResult.failed("SMELTING_TIMEOUT");
        if (tick < nextAction) return StepTickResult.RUNNING;

        var input = menu.getSlot(AbstractFurnaceMenu.INGREDIENT_SLOT).getItem();
        var fuel = menu.getSlot(AbstractFurnaceMenu.FUEL_SLOT).getItem();
        var result = menu.getSlot(AbstractFurnaceMenu.RESULT_SLOT).getItem();
        if (!matchesBatch(recipe, inputLoaded, fuelLoaded, taken,
                ClientCraftingExecutor.itemIdOf(input), input.getCount(),
                ClientCraftingExecutor.itemIdOf(fuel), fuel.getCount(),
                ClientCraftingExecutor.itemIdOf(result), result.getCount())) {
            if (validating) return StepTickResult.failed("FURNACE_NOT_EMPTY");
            // The input and result updates can be delivered in consecutive ticks.
            if (mismatchAt < 0) mismatchAt = tick;
            return tick - mismatchAt < 10 ? StepTickResult.RUNNING : StepTickResult.failed("FURNACE_CONTENT_CHANGED");
        }
        mismatchAt = -1;
        if (validating && inputLoaded > 0) {
            log.info("MCAICORE autonomy_smelting_resume furnace={} input={} result={} collected={} fuelLoaded={}",
                    furnace, input.getCount(), result.getCount(), taken, fuelLoaded);
        }
        validating = false;
        if (sourceSlot >= 0 && menu.getCarried().isEmpty()) sourceSlot = -1;
        if (sourceSlot >= 0) return placeCarried(tick);
        if (!menu.getCarried().isEmpty()) return StepTickResult.failed("FURNACE_CURSOR_CHANGED");
        if (inputLoaded < batch) return pickSource(AbstractFurnaceMenu.INGREDIENT_SLOT, tick);
        if (fuelLoaded < fuelBudget && !input.isEmpty()) return pickSource(AbstractFurnaceMenu.FUEL_SLOT, tick);

        if (!result.isEmpty()) {
            int count = result.getCount();
            click(AbstractFurnaceMenu.RESULT_SLOT, 0, ContainerInput.QUICK_MOVE, tick);
            int moved = count - menu.getSlot(AbstractFurnaceMenu.RESULT_SLOT).getItem().getCount();
            if (moved <= 0) return StepTickResult.failed("INVENTORY_FULL");
            taken += moved;
            return StepTickResult.RUNNING;
        }
        if (taken < batch) return StepTickResult.RUNNING;
        if (clicks.countItemInInventory(recipe.outputItem()) < initialCount + batch) {
            return StepTickResult.replanAfterTransfer("SMELTING_OUTPUT_UNCONFIRMED", taken);
        }
        if (menu.getSlot(AbstractFurnaceMenu.FUEL_SLOT).hasItem()) {
            click(AbstractFurnaceMenu.FUEL_SLOT, 0, ContainerInput.QUICK_MOVE, tick);
        }
        log.info("MCAICORE autonomy_smelting_complete item={} collected={} fuelLoaded={} furnace={}",
                recipe.outputItem(), taken, fuelLoaded, furnace);
        return StepTickResult.COMPLETED;
    }

    private long mismatchAt = -1;

    // At first open all three counters are zero, so even a matching foreign stack is rejected.
    // On resume the input may already have cooked, but items cannot appear or disappear.
    static boolean matchesBatch(ItemRecipe recipe, int inputLoaded, int fuelLoaded, int taken,
                                String inputId, int input, String fuelId, int fuel, String resultId, int result) {
        return (input == 0 || recipe.slots().get(0).equals(inputId))
                && (fuel == 0 || recipe.slots().get(1).equals(fuelId))
                && (result == 0 || recipe.outputItem().equals(resultId))
                && input + result + taken == inputLoaded && fuel <= fuelLoaded;
    }

    private StepTickResult pickSource(int target, long tick) {
        targetSlot = target;
        String item = recipe.slots().get(target);
        sourceSlot = clicks.findItemSlot(menu, AbstractFurnaceMenu.SLOT_COUNT, menu.slots.size(), item);
        if (sourceSlot < 0) {
            return inputLoaded > 0 ? StepTickResult.failed("MISSING_SMELTING_INPUT:" + item)
                    : StepTickResult.replan("MISSING_SMELTING_INPUT:" + item);
        }
        click(sourceSlot, 0, ContainerInput.PICKUP, tick);
        return StepTickResult.RUNNING;
    }

    private StepTickResult placeCarried(long tick) {
        boolean fuel = targetSlot == AbstractFurnaceMenu.FUEL_SLOT;
        if (fuel ? fuelLoaded == fuelBudget : inputLoaded == batch) {
            if (menu.getSlot(sourceSlot).hasItem()) return StepTickResult.failed("FURNACE_SOURCE_CHANGED");
            click(sourceSlot, 0, ContainerInput.PICKUP, tick);
            sourceSlot = -1;
            return StepTickResult.RUNNING;
        }
        String item = recipe.slots().get(targetSlot);
        if (!item.equals(ClientCraftingExecutor.itemIdOf(menu.getCarried()))
                || !menu.getSlot(targetSlot).mayPlace(menu.getCarried())) {
            return StepTickResult.failed("FURNACE_REJECTED_INPUT:" + item);
        }
        int before = menu.getCarried().getCount();
        click(targetSlot, 1, ContainerInput.PICKUP, tick);
        if (menu.getCarried().getCount() != before - 1) return StepTickResult.failed("FURNACE_INPUT_NOT_MOVED");
        if (fuel) fuelLoaded++;
        else inputLoaded++;
        return StepTickResult.RUNNING;
    }

    boolean pause() {
        if (recipe == null) return false;
        if (ownsScreen()) {
            long call3 = Flight.attempt("ClientSmeltingExecutor.closeContainer");
            client.player.closeContainer();
            Flight.returned("ClientSmeltingExecutor.closeContainer", call3);
        }
        paused = true;
        menu = null;
        return true;
    }

    void stop() {
        pause();
        releaseMenuToPlayer();
    }

    private void click(int slot, int button, ContainerInput input, long tick) {
        nextAction = tick + 2;
        clicks.click(menu, slot, button, input, tick);
    }
}
