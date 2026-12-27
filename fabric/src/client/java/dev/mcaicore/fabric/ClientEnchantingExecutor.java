package dev.mcaicore.fabric;

import static dev.mcaicore.fabric.PickupTerrain.toPoint;

import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.Flight;
import dev.mcaicore.autonomy.EnchantingPolicy;
import dev.mcaicore.autonomy.RecipeCatalog;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EnchantingTableBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Automates enchanting table discovery/placement, valid bookshelf ring placement, and vanilla
 * {@link EnchantmentMenu} interaction (modeled after {@link ClientSmeltingExecutor}).
 */
final class ClientEnchantingExecutor {
    static final String NEED_XP_PREFIX = "NEED_XP:";

    private enum Phase {
        FIND_OR_PLACE_TABLE,
        PLACE_BOOKSHELVES,
        APPROACH_TABLE,
        OPEN_MENU,
        LOAD_ITEM,
        LOAD_LAPIS,
        WAIT_COSTS,
        CLICK_ENCHANT,
        WAIT_ENCHANTED,
        COLLECT_OUTPUT,
        DONE
    }

    private final Minecraft client;
    private final FabricWorldPort world;
    private final ClientWorldProtection protection;
    private final NativeBaritoneNavigator nav;
    private final ClientCraftingExecutor clicks;
    private final Predicate<BlockPos> permitted;
    private final Logger log;

    private Phase phase = Phase.FIND_OR_PLACE_TABLE;
    private EnchantmentMenu menu;
    private BlockPos tablePos;
    private BlockPos pendingShelfPos;
    private String targetItem;
    private int minEnchantLevel;
    private boolean active;
    private boolean paused;
    private long nextAction;
    private long phaseStarted;
    private int sourceSlot = -1;
    private final Set<BlockPos> skippedShelfOffsets = new HashSet<>();

    ClientEnchantingExecutor(Minecraft client, FabricWorldPort world, ClientWorldProtection protection,
                             NativeBaritoneNavigator nav, ClientCraftingExecutor clicks,
                             Predicate<BlockPos> permitted, Logger log) {
        this.client = client;
        this.world = world;
        this.protection = protection;
        this.nav = nav;
        this.clicks = clicks;
        this.permitted = permitted;
        this.log = log;
    }

    boolean active() {
        return active;
    }

    boolean ownsScreen() {
        if (!active || paused || !(client.gui.screen() instanceof EnchantmentScreen screen)) return false;
        return client.player != null && screen.getMenu() == client.player.containerMenu
                && (menu == null || screen.getMenu() == menu);
    }

    void releaseMenuToPlayer() {
        menu = null;
        active = false;
        paused = false;
    }

    boolean pause() {
        if (!active) return false;
        if (ownsScreen()) {
            long c = Flight.attempt("ClientEnchantingExecutor.closeContainer");
            client.player.closeContainer();
            Flight.returned("ClientEnchantingExecutor.closeContainer", c);
        }
        paused = true;
        menu = null;
        return true;
    }

    void stop() {
        pause();
        releaseMenuToPlayer();
        phase = Phase.FIND_OR_PLACE_TABLE;
        pendingShelfPos = null;
        targetItem = null;
        sourceSlot = -1;
        skippedShelfOffsets.clear();
    }

    void resetMission() {
        stop();
        tablePos = null;
    }

    boolean hasNearbyTable() {
        if (client.player == null || client.level == null) return false;
        BlockPos home = world.recordedHome() != null ? world.recordedHome() : client.player.blockPosition();
        return findBestExistingTable(home, client.player.blockPosition(), 12) != null;
    }

    int nearbyValidBookshelves() {
        if (client.player == null || client.level == null) return 0;
        BlockPos home = world.recordedHome() != null ? world.recordedHome() : client.player.blockPosition();
        BlockPos best = findBestExistingTable(home, client.player.blockPosition(), 12);
        return best == null ? 0 : countValidBookshelves(best);
    }

    StepTickResult tick(String itemId, int minLevel, long tick) {
        var player = client.player;
        if (player == null || client.level == null || client.gameMode == null) {
            return StepTickResult.failed("CLIENT_NOT_READY");
        }
        if (!active || paused || !itemId.equals(targetItem) || minLevel != minEnchantLevel) {
            active = true;
            paused = false;
            targetItem = itemId;
            minEnchantLevel = minLevel;
            phase = Phase.FIND_OR_PLACE_TABLE;
            phaseStarted = tick;
            nextAction = tick;
            sourceSlot = -1;
            menu = null;
            pendingShelfPos = null;
            skippedShelfOffsets.clear();
        }
        if (tick < nextAction) return StepTickResult.RUNNING;

        BlockPos home = world.recordedHome() != null ? world.recordedHome() : player.blockPosition();
        int requiredShelves = EnchantingPolicy.requiredBookshelves(minEnchantLevel);

        switch (phase) {
            case FIND_OR_PLACE_TABLE -> {
                if (tablePos == null || !client.level.hasChunkAt(tablePos)
                        || !client.level.getBlockState(tablePos).is(Blocks.ENCHANTING_TABLE)) {
                    tablePos = findBestExistingTable(home, player.blockPosition(), 12);
                }
                if (tablePos != null) {
                    phase = Phase.PLACE_BOOKSHELVES;
                    phaseStarted = tick;
                    return StepTickResult.RUNNING;
                }
                if (clicks.countItemInInventory(RecipeCatalog.ENCHANTING_TABLE) <= 0) {
                    return StepTickResult.failed("MISSING_ENCHANTING_TABLE");
                }
                BlockPos site = findTableSite(home, player.blockPosition(), requiredShelves);
                if (site == null) {
                    return StepTickResult.failed("NO_ENCHANTING_SITE");
                }
                if (player.blockPosition().distSqr(site) > 12 || player.blockPosition().equals(site)) {
                    if (nav.isActive()) {
                        var res = nav.tick(tick);
                        if (res == NativeBaritoneNavigator.Result.FAILED && nav.fatalFailure() != null) {
                            return StepTickResult.failed(nav.fatalFailure());
                        }
                        return StepTickResult.RUNNING;
                    }
                    BlockPos stand = standBeside(site, home, 2, 3);
                    if (stand == null || !nav.startLeg("GOAL_APPROACH", List.of(toPoint(stand)),
                            toPoint(stand)::equals, tick, 100)) {
                        return StepTickResult.failed("NO_ENCHANTING_STAND");
                    }
                    return StepTickResult.RUNNING;
                }
                if (nav.isActive()) nav.cancelSafe("PLACE_ENCHANTING_TABLE");
                if (clicks.selectOrSwapToHotbar(RecipeCatalog.ENCHANTING_TABLE, 7) < 0) {
                    return StepTickResult.failed("MISSING_ENCHANTING_TABLE");
                }
                placeBlockAt(site);
                tablePos = site.immutable();
                nextAction = tick + 4;
                phase = Phase.PLACE_BOOKSHELVES;
                phaseStarted = tick;
                return StepTickResult.RUNNING;
            }

            case PLACE_BOOKSHELVES -> {
                if (!client.level.getBlockState(tablePos).is(Blocks.ENCHANTING_TABLE)) {
                    if (tick - phaseStarted < 20) return StepTickResult.RUNNING;
                    tablePos = null;
                    phase = Phase.FIND_OR_PLACE_TABLE;
                    return StepTickResult.RUNNING;
                }
                int valid = countValidBookshelves(tablePos);
                if (valid >= requiredShelves || clicks.countItemInInventory(RecipeCatalog.BOOKSHELF) <= 0) {
                    phase = Phase.APPROACH_TABLE;
                    phaseStarted = tick;
                    return StepTickResult.RUNNING;
                }
                if (pendingShelfPos != null && client.level.getBlockState(pendingShelfPos).is(Blocks.BOOKSHELF)) {
                    pendingShelfPos = null;
                }
                if (pendingShelfPos == null) {
                    pendingShelfPos = findNextBookshelfPos(tablePos);
                }
                if (pendingShelfPos == null) {
                    phase = Phase.APPROACH_TABLE;
                    phaseStarted = tick;
                    return StepTickResult.RUNNING;
                }
                double distSq = player.blockPosition().distSqr(pendingShelfPos);
                boolean overlapping = player.blockPosition().equals(pendingShelfPos)
                        || player.blockPosition().above().equals(pendingShelfPos);
                if (distSq > 12 || overlapping) {
                    if (nav.isActive()) {
                        var res = nav.tick(tick);
                        if (res == NativeBaritoneNavigator.Result.FAILED) {
                            skippedShelfOffsets.add(pendingShelfPos);
                            pendingShelfPos = null;
                        }
                        return StepTickResult.RUNNING;
                    }
                    BlockPos stand = standBeside(pendingShelfPos, home, 1, 3);
                    if (stand == null || !nav.startLeg("GOAL_APPROACH", List.of(toPoint(stand)),
                            toPoint(stand)::equals, tick, 100)) {
                        skippedShelfOffsets.add(pendingShelfPos);
                        pendingShelfPos = null;
                    }
                    return StepTickResult.RUNNING;
                }
                if (nav.isActive()) nav.cancelSafe("PLACE_BOOKSHELF");
                if (clicks.selectOrSwapToHotbar(RecipeCatalog.BOOKSHELF, 7) < 0) {
                    phase = Phase.APPROACH_TABLE;
                    return StepTickResult.RUNNING;
                }
                placeBlockAt(pendingShelfPos);
                pendingShelfPos = null;
                nextAction = tick + 4;
                return StepTickResult.RUNNING;
            }

            case APPROACH_TABLE -> {
                if (player.blockPosition().distSqr(tablePos) <= 12 && world.miningHit(tablePos) != null) {
                    if (nav.isActive()) nav.cancelSafe("AT_ENCHANTING_TABLE");
                    phase = Phase.OPEN_MENU;
                    phaseStarted = tick;
                    return StepTickResult.RUNNING;
                }
                if (nav.isActive()) {
                    var res = nav.tick(tick);
                    if (res == NativeBaritoneNavigator.Result.FAILED && nav.fatalFailure() != null) {
                        return StepTickResult.failed(nav.fatalFailure());
                    }
                    return StepTickResult.RUNNING;
                }
                List<Point> goals = nav.interactionGoals(toPoint(tablePos), player.getEyeHeight(), 3.4,
                        pt -> {
                            BlockPos bp = PickupTerrain.blockPos(pt);
                            return bp.distSqr(tablePos) <= 12 && inside(home, bp);
                        });
                if (goals.isEmpty()) {
                    return StepTickResult.failed("ENCHANTING_TABLE_UNREACHABLE");
                }
                if (!nav.startLeg("GOAL_APPROACH", goals,
                        pt -> player.blockPosition().distSqr(tablePos) <= 12 && world.miningHit(tablePos) != null,
                        tick, 120)) {
                    return StepTickResult.failed(nav.lastFailure());
                }
                return StepTickResult.RUNNING;
            }

            case OPEN_MENU -> {
                if (ownsScreen() && player.containerMenu instanceof EnchantmentMenu opened && opened.getStateId() > 0) {
                    menu = opened;
                    phase = Phase.LOAD_ITEM;
                    phaseStarted = tick;
                    return StepTickResult.RUNNING;
                }
                if (tick == phaseStarted || (client.gui.screen() == null && tick - phaseStarted == 20)) {
                    BlockHitResult hit = world.miningHit(tablePos);
                    if (hit == null) {
                        phase = Phase.APPROACH_TABLE;
                        return StepTickResult.RUNNING;
                    }
                    long c1 = Flight.attempt("ClientEnchantingExecutor.lookAt");
                    clicks.lookAt(hit.getLocation());
                    Flight.returned("ClientEnchantingExecutor.lookAt", c1);
                    long c2 = Flight.attempt("ClientEnchantingExecutor.useItemOn", "block", tablePos);
                    client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
                    Flight.returned("ClientEnchantingExecutor.useItemOn", c2);
                }
                if (tick - phaseStarted > 40) {
                    return StepTickResult.failed("ENCHANT_MENU_OPEN_TIMEOUT");
                }
                return StepTickResult.RUNNING;
            }

            case LOAD_ITEM -> {
                if (!ownsScreen()) return failAndClose("ENCHANT_MENU_LOST");
                ItemStack slot0 = menu.getSlot(0).getItem();
                if (!slot0.isEmpty()) {
                    if (targetItem.equals(ClientCraftingExecutor.itemIdOf(slot0)) && !slot0.isEnchanted()) {
                        sourceSlot = -1;
                        phase = Phase.LOAD_LAPIS;
                        phaseStarted = tick;
                        return StepTickResult.RUNNING;
                    }
                    click(0, 0, ContainerInput.QUICK_MOVE, tick);
                    return StepTickResult.RUNNING;
                }
                if (!menu.getCarried().isEmpty()) {
                    if (targetItem.equals(ClientCraftingExecutor.itemIdOf(menu.getCarried()))
                            && !menu.getCarried().isEnchanted()) {
                        click(0, 0, ContainerInput.PICKUP, tick);
                    } else if (sourceSlot >= 0) {
                        click(sourceSlot, 0, ContainerInput.PICKUP, tick);
                        sourceSlot = -1;
                    } else {
                        return failAndClose("ENCHANT_CURSOR_BUSY");
                    }
                    return StepTickResult.RUNNING;
                }
                int invSlot = findUnenchantedSlot(menu, targetItem);
                if (invSlot < 0) {
                    return failAndClose("MISSING_UNENCHANTED_ITEM:" + targetItem);
                }
                sourceSlot = invSlot;
                click(invSlot, 0, ContainerInput.PICKUP, tick);
                return StepTickResult.RUNNING;
            }

            case LOAD_LAPIS -> {
                if (!ownsScreen()) return failAndClose("ENCHANT_MENU_LOST");
                int needLapis = Math.max(1, EnchantingPolicy.requiredLapisForLevel(minEnchantLevel));
                if (menu.getGoldCount() >= needLapis) {
                    sourceSlot = -1;
                    phase = Phase.WAIT_COSTS;
                    phaseStarted = tick;
                    return StepTickResult.RUNNING;
                }
                if (!menu.getCarried().isEmpty()) {
                    if (RecipeCatalog.LAPIS_LAZULI.equals(ClientCraftingExecutor.itemIdOf(menu.getCarried()))) {
                        click(1, 0, ContainerInput.PICKUP, tick);
                    } else {
                        return failAndClose("ENCHANT_CURSOR_BUSY");
                    }
                    return StepTickResult.RUNNING;
                }
                int lapisSlot = clicks.findItemSlot(menu, 2, menu.slots.size(), RecipeCatalog.LAPIS_LAZULI);
                if (lapisSlot < 0) {
                    return failAndClose("MISSING_LAPIS_LAZULI");
                }
                sourceSlot = lapisSlot;
                click(lapisSlot, 0, ContainerInput.PICKUP, tick);
                return StepTickResult.RUNNING;
            }

            case WAIT_COSTS -> {
                if (!ownsScreen()) return failAndClose("ENCHANT_MENU_LOST");
                if (menu.costs[0] > 0 || menu.costs[1] > 0 || menu.costs[2] > 0) {
                    phase = Phase.CLICK_ENCHANT;
                    phaseStarted = tick;
                    return StepTickResult.RUNNING;
                }
                if (tick - phaseStarted > 30) {
                    return failAndClose("ENCHANT_COSTS_TIMEOUT");
                }
                return StepTickResult.RUNNING;
            }

            case CLICK_ENCHANT -> {
                if (!ownsScreen()) return failAndClose("ENCHANT_MENU_LOST");
                int lapis = menu.getGoldCount();
                int button = EnchantingPolicy.chooseButton(menu.costs, player.experienceLevel, lapis, minEnchantLevel);
                if (button < 0) {
                    int maxCost = Math.max(menu.costs[0], Math.max(menu.costs[1], menu.costs[2]));
                    if (maxCost >= minEnchantLevel && player.experienceLevel < maxCost) {
                        closeCleanly();
                        return StepTickResult.failed(NEED_XP_PREFIX + maxCost);
                    }
                    if (maxCost < minEnchantLevel) {
                        return failAndClose("ENCHANT_LEVEL_UNAVAILABLE:" + maxCost + "<" + minEnchantLevel);
                    }
                    return failAndClose("ENCHANT_NOT_AFFORDABLE:lvl=" + player.experienceLevel + ",lapis=" + lapis);
                }
                log.info("MCAICORE autonomy_enchant_click item={} button={} cost={} playerLvl={} lapis={}",
                        targetItem, button, menu.costs[button], player.experienceLevel, lapis);
                long c = Flight.attempt("ClientEnchantingExecutor.button", "button", button, "cost", menu.costs[button]);
                client.gameMode.handleInventoryButtonClick(menu.containerId, button);
                Flight.returned("ClientEnchantingExecutor.button", c);
                nextAction = tick + 3;
                phaseStarted = tick;
                phase = Phase.WAIT_ENCHANTED;
                return StepTickResult.RUNNING;
            }

            case WAIT_ENCHANTED -> {
                if (!ownsScreen()) return failAndClose("ENCHANT_MENU_LOST");
                ItemStack out = menu.getSlot(0).getItem();
                if (out.isEnchanted()) {
                    log.info("MCAICORE autonomy_enchant_complete item={} enchants={}",
                            targetItem, out.getEnchantments());
                    phase = Phase.COLLECT_OUTPUT;
                    phaseStarted = tick;
                    return StepTickResult.RUNNING;
                }
                if (tick - phaseStarted > 30) {
                    return failAndClose("ENCHANT_CONFIRM_TIMEOUT");
                }
                return StepTickResult.RUNNING;
            }

            case COLLECT_OUTPUT -> {
                if (!ownsScreen()) return failAndClose("ENCHANT_MENU_LOST");
                if (menu.getSlot(0).hasItem()) {
                    click(0, 0, ContainerInput.QUICK_MOVE, tick);
                    return StepTickResult.RUNNING;
                }
                if (menu.getSlot(1).hasItem()) {
                    click(1, 0, ContainerInput.QUICK_MOVE, tick);
                    return StepTickResult.RUNNING;
                }
                closeCleanly();
                phase = Phase.DONE;
                return StepTickResult.COMPLETED;
            }

            case DONE -> {
                return StepTickResult.COMPLETED;
            }
        }
        return StepTickResult.RUNNING;
    }

    private void closeCleanly() {
        if (ownsScreen() && client.player != null) {
            client.player.closeContainer();
        }
        menu = null;
        active = false;
        paused = false;
    }

    private StepTickResult failAndClose(String reason) {
        closeCleanly();
        return StepTickResult.failed(reason);
    }

    private void click(int slot, int button, ContainerInput input, long tick) {
        nextAction = tick + 2;
        clicks.click(menu, slot, button, input, tick);
    }

    private int findUnenchantedSlot(EnchantmentMenu m, String itemId) {
        for (int i = 2; i < m.slots.size(); i++) {
            ItemStack st = m.getSlot(i).getItem();
            if (!st.isEmpty() && itemId.equals(ClientCraftingExecutor.itemIdOf(st)) && !st.isEnchanted()) {
                return i;
            }
        }
        return -1;
    }

    private int countValidBookshelves(BlockPos table) {
        int count = 0;
        for (BlockPos offset : EnchantingTableBlock.BOOKSHELF_OFFSETS) {
            if (EnchantingTableBlock.isValidBookShelf(client.level, table, offset)) {
                count++;
            }
        }
        return count;
    }

    private BlockPos findNextBookshelfPos(BlockPos table) {
        List<BlockPos> candidates = new ArrayList<>();
        for (BlockPos offset : EnchantingTableBlock.BOOKSHELF_OFFSETS) {
            if (EnchantingTableBlock.isValidBookShelf(client.level, table, offset)) continue;
            BlockPos shelf = table.offset(offset);
            if (skippedShelfOffsets.contains(shelf)) continue;
            BlockPos gap = table.offset(offset.getX() / 2, offset.getY(), offset.getZ() / 2);
            if (!client.level.hasChunkAt(shelf) || !client.level.hasChunkAt(gap)) continue;
            if (!client.level.getBlockState(shelf).canBeReplaced()) continue;
            if (!client.level.getBlockState(gap).isAir()) continue;
            if (protection.isProtectedForTravel(shelf)) continue;
            if (!client.level.getBlockState(shelf.below()).isFaceSturdy(client.level, shelf.below(), Direction.UP)
                    && offset.getY() == 0) continue;
            candidates.add(shelf.immutable());
        }
        // Place lower layer (offset Y==0) before upper layer (offset Y==1) so upper shelves sit on lower ones.
        candidates.sort((a, b) -> {
            int cmpY = Integer.compare(a.getY(), b.getY());
            if (cmpY != 0) return cmpY;
            return Double.compare(client.player.blockPosition().distSqr(a),
                    client.player.blockPosition().distSqr(b));
        });
        return candidates.isEmpty() ? null : candidates.getFirst();
    }

    private BlockPos findBestExistingTable(BlockPos home, BlockPos origin, int radius) {
        BlockPos best = null;
        int bestShelves = -1;
        double bestDist = Double.POSITIVE_INFINITY;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = -6; dy <= 6; dy++) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    if (!client.level.hasChunkAt(p) || !inside(home, p)) continue;
                    if (!client.level.getBlockState(p).is(Blocks.ENCHANTING_TABLE)) continue;
                    int shelves = countValidBookshelves(p);
                    double dist = origin.distSqr(p);
                    if (shelves > bestShelves || (shelves == bestShelves && dist < bestDist)) {
                        bestShelves = shelves;
                        bestDist = dist;
                        best = p.immutable();
                    }
                }
            }
        }
        return best;
    }

    private BlockPos findTableSite(BlockPos home, BlockPos origin, int requiredShelves) {
        BlockPos best = null;
        double bestDist = Double.POSITIVE_INFINITY;
        int minClear = Math.min(requiredShelves, 15);
        for (int dx = -8; dx <= 8; dx++) {
            for (int dz = -8; dz <= 8; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    if (!client.level.hasChunkAt(p) || !inside(home, p)) continue;
                    if (!client.level.getBlockState(p).canBeReplaced()) continue;
                    if (!client.level.getBlockState(p.below()).isFaceSturdy(client.level, p.below(), Direction.UP)) continue;
                    if (!client.level.getFluidState(p).isEmpty()) continue;
                    int clearSlots = 0;
                    for (BlockPos offset : EnchantingTableBlock.BOOKSHELF_OFFSETS) {
                        BlockPos shelf = p.offset(offset);
                        BlockPos gap = p.offset(offset.getX() / 2, offset.getY(), offset.getZ() / 2);
                        if (client.level.hasChunkAt(shelf) && client.level.hasChunkAt(gap)
                                && !protection.isProtectedForTravel(shelf)
                                && client.level.getBlockState(shelf).canBeReplaced()
                                && client.level.getBlockState(gap).isAir()
                                && (offset.getY() > 0 || client.level.getBlockState(shelf.below()).isFaceSturdy(
                                        client.level, shelf.below(), Direction.UP))) {
                            clearSlots++;
                        }
                    }
                    if (clearSlots < minClear) continue;
                    double d = home.distSqr(p);
                    if (d < bestDist) {
                        bestDist = d;
                        best = p.immutable();
                    }
                }
            }
        }
        return best;
    }

    private BlockPos standBeside(BlockPos target, BlockPos home, int minDist, int maxDist) {
        BlockPos best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int dx = -maxDist; dx <= maxDist; dx++) {
            for (int dz = -maxDist; dz <= maxDist; dz++) {
                int distSq = dx * dx + dz * dz;
                if (distSq < minDist * minDist || distSq > maxDist * maxDist) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos p = target.offset(dx, dy, dz);
                    if (!inside(home, p) || !PickupTerrain.walkable(client, toPoint(p))) continue;
                    double score = distSq + Math.abs(dy) * 2.0;
                    if (score < bestScore) {
                        bestScore = score;
                        best = p.immutable();
                    }
                }
            }
        }
        return best;
    }

    private void placeBlockAt(BlockPos target) {
        BlockPos support = target.below();
        Vec3 hitVec = new Vec3(support.getX() + 0.5, support.getY() + 1.0, support.getZ() + 0.5);
        BlockHitResult hit = new BlockHitResult(hitVec, Direction.UP, support, false);
        long c1 = Flight.attempt("ClientEnchantingExecutor.placeLook");
        clicks.lookAt(hitVec);
        Flight.returned("ClientEnchantingExecutor.placeLook", c1);
        long c2 = Flight.attempt("ClientEnchantingExecutor.place", "pos", target);
        client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND, hit);
        Flight.returned("ClientEnchantingExecutor.place", c2);
    }

    private boolean inside(BlockPos home, BlockPos pos) {
        return pos != null && ExecutionBounds.contains(home, pos) && permitted.test(pos);
    }
}
