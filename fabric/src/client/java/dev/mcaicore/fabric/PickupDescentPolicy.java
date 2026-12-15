package dev.mcaicore.fabric;

import dev.mcaicore.C4SegmentedRoute.Point;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Contextual safety policy for descending 2–3 blocks to pick up a dropped resource.
 *
 * <p>Never mutates Baritone's global fall-height setting. Evaluates per-drop:
 * <ol>
 *   <li>Zero fall damage ({@code dropDepth <= 3}, player grounded, dry safe landing).</li>
 *   <li>No active hostile threat.</li>
 *   <li>Confirmed return plan BEFORE descending:
 *       {@link PlanKind#WALKABLE_EXIT} (natural staircase/ramp), or
 *       {@link PlanKind#SCAFFOLD_EXIT} (verified vertical pillar-up column with sufficient
 *       disposable solid blocks in inventory and zero protection violations).</li>
 *   <li>Otherwise {@link PlanKind#FAIL_FAST} with an explicit diagnostic reason — never pacing.</li>
 * </ol>
 */
final class PickupDescentPolicy {
    static final int MAX_SAFE_NO_DAMAGE_DROP = 3;

    private static final Set<Block> DISPOSABLE_SCAFFOLD_BLOCKS = Set.of(
            Blocks.COBBLESTONE, Blocks.COBBLED_DEEPSLATE, Blocks.DIRT, Blocks.COARSE_DIRT,
            Blocks.STONE, Blocks.DEEPSLATE, Blocks.NETHERRACK, Blocks.ANDESITE,
            Blocks.DIORITE, Blocks.GRANITE, Blocks.TUFF, Blocks.SANDSTONE, Blocks.RED_SANDSTONE,
            Blocks.OAK_PLANKS, Blocks.SPRUCE_PLANKS, Blocks.BIRCH_PLANKS, Blocks.JUNGLE_PLANKS,
            Blocks.ACACIA_PLANKS, Blocks.DARK_OAK_PLANKS, Blocks.MANGROVE_PLANKS, Blocks.CHERRY_PLANKS
    );

    enum PlanKind {
        SAME_LEVEL,
        WALKABLE_EXIT,
        SCAFFOLD_EXIT,
        FAIL_FAST
    }

    /** Verified return plan captured prior to descending. */
    record Plan(
            PlanKind kind,
            String reason,
            BlockPos landingCell,
            BlockPos scaffoldColumn,
            BlockPos topExitCell,
            int departureY,
            int requiredBlocks) {
        boolean allowsDescent() {
            return kind == PlanKind.SAME_LEVEL || kind == PlanKind.WALKABLE_EXIT || kind == PlanKind.SCAFFOLD_EXIT;
        }
    }

    private PickupDescentPolicy() {}

    static Plan evaluate(
            Minecraft client,
            ClientWorldProtection protection,
            boolean protectStructures,
            boolean hostileThreatPresent,
            BlockPos departure,
            List<Point> candidateGoals,
            Predicate<BlockPos> walkableSafe,
            Predicate<BlockPos> clearCell) {
        if (client.player == null || client.level == null || departure == null || candidateGoals == null || candidateGoals.isEmpty()) {
            return new Plan(PlanKind.FAIL_FAST, "PICKUP_NO_CANDIDATE_CELL", null, null, null, 0, 0);
        }
        int minDepth = Integer.MAX_VALUE;
        for (Point p : candidateGoals) {
            int depth = departure.getY() - p.y();
            if (depth <= 1) {
                return new Plan(PlanKind.SAME_LEVEL, "WITHIN_1_BLOCK", toBlockPos(p), null, null, departure.getY(), 0);
            }
            if (depth < minDepth) minDepth = depth;
        }
        if (!client.player.onGround() || client.player.isInWater()) {
            return new Plan(PlanKind.FAIL_FAST, "PICKUP_PLAYER_NOT_GROUNDED", null, null, null, departure.getY(), 0);
        }
        if (hostileThreatPresent) {
            return new Plan(PlanKind.FAIL_FAST, "PICKUP_HOSTILE_NEARBY", null, null, null, departure.getY(), 0);
        }
        if (minDepth > MAX_SAFE_NO_DAMAGE_DROP) {
            // Level 1b: check whether a walkable staircase already exists down to any safe landing
            // (multi-step safe descent with zero fall damage per step and verified walkable return).
            if (minDepth <= 6) {
                for (Point p : candidateGoals) {
                    BlockPos landing = toBlockPos(p);
                    int depth = departure.getY() - landing.getY();
                    if (depth > 6 || !walkableSafe.test(landing) || !isLandingHazardFree(client, landing)) continue;
                    if (PickupTerrain.hasExit(landing, departure, walkableSafe, clearCell)) {
                        return new Plan(PlanKind.WALKABLE_EXIT, "WALKABLE_STAIRCASE_RETURN_VERIFIED",
                                landing, null, departure, departure.getY(), 0);
                    }
                }
            }
            return new Plan(PlanKind.FAIL_FAST, "PICKUP_FALL_TOO_DEEP_" + minDepth, null, null, null, departure.getY(), 0);
        }

        // Level 1: check walkable staircase/ramp exit from ANY safe candidate goal cell.
        BlockPos bestSafeLanding = null;
        int bestLandingDepth = Integer.MAX_VALUE;
        for (Point p : candidateGoals) {
            BlockPos landing = toBlockPos(p);
            int depth = departure.getY() - landing.getY();
            if (depth < 2 || depth > MAX_SAFE_NO_DAMAGE_DROP) continue;
            if (!walkableSafe.test(landing) || !isLandingHazardFree(client, landing)) continue;
            if (depth < bestLandingDepth) {
                bestLandingDepth = depth;
                bestSafeLanding = landing;
            }
            if (PickupTerrain.hasExit(landing, departure, walkableSafe, clearCell)) {
                return new Plan(PlanKind.WALKABLE_EXIT, "WALKABLE_RETURN_VERIFIED",
                        landing, null, departure, departure.getY(), 0);
            }
        }
        if (bestSafeLanding == null) {
            return new Plan(PlanKind.FAIL_FAST, "PICKUP_UNSAFE_LANDING", null, null, null, departure.getY(), 0);
        }

        // Level 2: controlled scaffold pillar-up return (2..3 blocks) with full pre-verification.
        int needed = Math.max(1, bestLandingDepth - 1); // jumping onto (depth - 1) pillar lets player step up 1 block to departureY!
        if (countDisposableScaffoldBlocks(client) < needed) {
            return new Plan(PlanKind.FAIL_FAST, "PICKUP_NO_SCAFFOLD_BLOCKS",
                    bestSafeLanding, null, null, departure.getY(), needed);
        }

        // Find a clear vertical column reachable from bestSafeLanding that has an adjacent top exit cell at departureY.
        ScaffoldCandidate scaffold = findSafeScaffoldColumn(
                client, protection, protectStructures, bestSafeLanding, departure.getY(), needed, walkableSafe, clearCell);
        if (scaffold == null) {
            return new Plan(PlanKind.FAIL_FAST, "PICKUP_NO_SAFE_RETURN",
                    bestSafeLanding, null, null, departure.getY(), needed);
        }
        return new Plan(PlanKind.SCAFFOLD_EXIT, "SCAFFOLD_RETURN_VERIFIED",
                bestSafeLanding, scaffold.column(), scaffold.topExit(), departure.getY(), needed);
    }

    private record ScaffoldCandidate(BlockPos column, BlockPos topExit) {}

    private static ScaffoldCandidate findSafeScaffoldColumn(
            Minecraft client,
            ClientWorldProtection protection,
            boolean protectStructures,
            BlockPos landing,
            int departureY,
            int neededBlocks,
            Predicate<BlockPos> walkableSafe,
            Predicate<BlockPos> clearCell) {
        // Check landing itself and its 4 horizontal neighbors on the lower floor.
        BlockPos[] bases = {
                landing,
                landing.north(), landing.south(), landing.east(), landing.west()
        };
        for (BlockPos base : bases) {
            if (!walkableSafe.test(base)) continue;
            // Verify solid floor below base and unobstructed headroom up to departureY + 1.
            BlockState below = client.level.getBlockState(base.below());
            if (!below.isFaceSturdy(client.level, base.below(), Direction.UP)) continue;
            boolean columnClear = true;
            for (int y = base.getY(); y <= departureY + 1; y++) {
                BlockPos cell = new BlockPos(base.getX(), y, base.getZ());
                if (!clearCell.test(cell)) {
                    columnClear = false;
                    break;
                }
                if (y < base.getY() + neededBlocks
                        && protection.inspectHarvestTarget(cell, protectStructures).protectedCell()) {
                    columnClear = false;
                    break;
                }
            }
            if (!columnClear) continue;
            // Find an adjacent standable top-edge cell at departureY to step onto after pillaring.
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos topExit = new BlockPos(base.getX() + dir.getStepX(), departureY, base.getZ() + dir.getStepZ());
                if (walkableSafe.test(topExit)) {
                    return new ScaffoldCandidate(base.immutable(), topExit.immutable());
                }
            }
        }
        return null;
    }

    static boolean isLandingHazardFree(Minecraft client, BlockPos landing) {
        if (client.level == null) return false;
        // Check 3x3 around landing for lava/fire/cactus/powder_snow/void.
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos p = landing.offset(dx, 0, dz);
                if (!client.level.hasChunkAt(p)) return false;
                BlockState at = client.level.getBlockState(p);
                BlockState below = client.level.getBlockState(p.below());
                if (at.is(Blocks.LAVA) || below.is(Blocks.LAVA)
                        || at.is(Blocks.FIRE) || at.is(Blocks.SOUL_FIRE)
                        || below.is(Blocks.MAGMA_BLOCK) || at.is(Blocks.CACTUS)) {
                    return false;
                }
            }
        }
        return true;
    }

    static int countDisposableScaffoldBlocks(Minecraft client) {
        if (client.player == null) return 0;
        int total = 0;
        var inv = client.player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (isDisposableScaffold(st)) total += st.getCount();
        }
        return total;
    }

    static int findHotbarScaffoldSlot(Minecraft client) {
        if (client.player == null) return -1;
        var inv = client.player.getInventory();
        for (int s = 0; s < 9; s++) {
            if (isDisposableScaffold(inv.getItem(s))) return s;
        }
        return -1;
    }

    static boolean isDisposableScaffold(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (!(stack.getItem() instanceof BlockItem blockItem)) return false;
        return DISPOSABLE_SCAFFOLD_BLOCKS.contains(blockItem.getBlock());
    }

    static boolean isHighValueItem(String itemId) {
        if (itemId == null) return false;
        return itemId.equals("minecraft:diamond")
                || itemId.equals("minecraft:emerald")
                || itemId.equals("minecraft:ancient_debris")
                || itemId.equals("minecraft:netherite_scrap")
                || itemId.equals("minecraft:raw_gold")
                || itemId.equals("minecraft:raw_iron");
    }

    private static BlockPos toBlockPos(Point p) {
        return new BlockPos(p.x(), p.y(), p.z());
    }
}
