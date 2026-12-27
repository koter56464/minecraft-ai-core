package dev.mcaicore.autonomy;

import dev.mcaicore.autonomy.ResourceDependencyPlanner.PlanStep;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.StepKind;
import java.util.List;
import java.util.Map;

/**
 * Pure domain policy for expedition logistics, workstation portability, and local quarry strategy.
 *
 * <p>Addresses two systemic root causes observed in natural Survival missions:
 * <ol>
 *   <li><b>Workstation Orphaning:</b> Descending into deep caves ({@code Y = -50..40}) while leaving
 *       the only {@code crafting_table} and all wood on the surface ({@code Y = 70..115}), causing
 *       hundreds of {@code CALC_FAILED} queries or underground tree searches.</li>
 *   <li><b>Surface-Cliff Stone Trekking:</b> Marching 60–95 blocks to hazardous cliff ledges to find
 *       exposed {@code stone} instead of opening a safe 2–4 block overburden staircase quarry near {@code HOME}.</li>
 * </ol>
 */
public final class ExpeditionLogisticsPolicy {
    private ExpeditionLogisticsPolicy() {}

    private static final List<String> LOG_IDS = List.of(
            "minecraft:oak_log", "minecraft:spruce_log", "minecraft:birch_log",
            "minecraft:jungle_log", "minecraft:acacia_log", "minecraft:dark_oak_log",
            "minecraft:mangrove_log", "minecraft:cherry_log");

    private static final List<String> PLANK_IDS = List.of(
            "minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:birch_planks",
            "minecraft:jungle_planks", "minecraft:acacia_planks", "minecraft:dark_oak_planks",
            "minecraft:mangrove_planks", "minecraft:cherry_planks");

    public record LogisticsStatus(
            boolean hasPortableCraftingTable,
            int totalLogs,
            int totalPlanks,
            int totalSticks,
            boolean canCraftTableIn2x2,
            boolean needsTableLaterInPlan,
            boolean shouldReclaimSurfaceTableBeforeDeparting) {
    }

    /**
     * Evaluates whether the agent has portable workstation capability before embarking on
     * a subterranean or distant mining step, or whether it should reclaim its own nearby
     * bot-placed crafting table first.
     */
    public static LogisticsStatus evaluateBeforeStep(
            List<PlanStep> plan,
            int stepIndex,
            Map<String, Integer> inventory,
            boolean ownsReclaimableTableInReachOrLocal) {
        if (plan == null || stepIndex < 0 || stepIndex >= plan.size() || inventory == null) {
            return new LogisticsStatus(false, 0, 0, 0, false, false, false);
        }
        PlanStep current = plan.get(stepIndex);
        boolean hasTableItem = inventory.getOrDefault(RecipeCatalog.CRAFTING_TABLE, 0) >= 1;
        int logs = LOG_IDS.stream().mapToInt(id -> inventory.getOrDefault(id, 0)).sum();
        int planks = PLANK_IDS.stream().mapToInt(id -> inventory.getOrDefault(id, 0)).sum();
        int sticks = inventory.getOrDefault(RecipeCatalog.STICK, 0);
        boolean canMakeTable = hasTableItem || logs >= 1
                || PLANK_IDS.stream().anyMatch(id -> inventory.getOrDefault(id, 0) >= 4);

        boolean needs3x3Later = false;
        for (int i = stepIndex + 1; i < plan.size(); i++) {
            StepKind k = plan.get(i).kind();
            if (k == StepKind.CRAFT_3X3 || k == StepKind.ENSURE_CRAFTING_TABLE) {
                needs3x3Later = true;
                break;
            }
        }

        boolean departingForMining = current.kind() == StepKind.GATHER_BLOCK
                && current.gatherSource() != null
                && !current.gatherSource().isTreeLog()
                && current.gatherSource().requiredPickaxeTier() != ItemRecipe.ToolTier.NONE;

        boolean reclaim = departingForMining
                && needs3x3Later
                && !canMakeTable
                && ownsReclaimableTableInReachOrLocal;

        return new LogisticsStatus(hasTableItem, logs, planks, sticks, canMakeTable, needs3x3Later, reclaim);
    }

    /**
     * Decides whether a cobblestone gather step should open a safe local overburden quarry near
     * {@code HOME} rather than trekking to a distant cliff/ravine exposure.
     *
     * @param itemId target gather item
     * @param nearestSafeExposedStoneDistSq squared horizontal distance to nearest non-ledge exposed stone,
     *                                      or {@code Double.POSITIVE_INFINITY} if none exists locally
     * @param playerDistFromHomeSq squared horizontal distance of player from {@code HOME}
     */
    public static boolean shouldOpenLocalStoneQuarry(
            String itemId,
            double nearestSafeExposedStoneDistSq,
            double playerDistFromHomeSq) {
        if (!RecipeCatalog.COBBLESTONE.equals(itemId)) {
            return false;
        }
        // If safe flat/supported stone is already within 20 blocks, mine it directly;
        // otherwise open a clean 1-4 step dirt overburden quarry near HOME (within 24 blocks of HOME)
        // instead of walking 40-90 blocks to hazardous cliff overhangs!
        return nearestSafeExposedStoneDistSq > 20.0 * 20.0 && playerDistFromHomeSq <= 24.0 * 24.0;
    }
}
