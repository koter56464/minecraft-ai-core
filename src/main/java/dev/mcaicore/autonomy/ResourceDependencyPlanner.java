package dev.mcaicore.autonomy;

import dev.mcaicore.autonomy.ItemRecipe.GatherSource;
import dev.mcaicore.autonomy.ItemRecipe.ToolTier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Recursive, inventory-aware resource dependency planner (AltoClef-style DAG resolution).
 *
 * <p>Simulates inventory consumption and surplus yields across steps, prunes already-owned
 * ingredients, inserts required pickaxe prerequisites before mining stone/ore blocks, and
 * inserts {@link StepKind#ENSURE_CRAFTING_TABLE} before the first 3x3 craft if no table is nearby.
 * Pure Java 21, deterministic, cycle-safe, and bounded.
 */
public final class ResourceDependencyPlanner {
    public static final int MAX_DEPTH = 12;
    public static final int MAX_STEPS = 64;
    public static final int MAX_TARGET_COUNT = 64;

    public enum StepKind {
        GATHER_BLOCK,
        CRAFT_2X2,
        ENSURE_CRAFTING_TABLE,
        CRAFT_3X3,
        ENSURE_FURNACE,
        SMELT
    }

    public record PlanStep(
            StepKind kind,
            String outputItem,
            int targetAmount,
            ItemRecipe recipe,
            GatherSource gatherSource) {
        public String summary() {
            String shortItem = outputItem == null ? "table" : outputItem.replace("minecraft:", "");
            return switch (kind) {
                case GATHER_BLOCK -> "Gather " + targetAmount + "x " + shortItem;
                case CRAFT_2X2 -> "Craft(2x2) " + targetAmount + "x " + shortItem;
                case ENSURE_CRAFTING_TABLE -> "Ensure crafting_table";
                case CRAFT_3X3 -> "Craft(3x3) " + targetAmount + "x " + shortItem;
                case ENSURE_FURNACE -> "Ensure furnace";
                case SMELT -> "Smelt " + targetAmount + "x " + shortItem;
            };
        }
    }

    public record PlanResult(
            boolean ok,
            String failureReason,
            String targetItem,
            int targetCount,
            List<PlanStep> steps) {
        public PlanResult {
            steps = List.copyOf(steps == null ? List.of() : steps);
        }

        public static PlanResult success(String targetItem, int targetCount, List<PlanStep> steps) {
            return new PlanResult(true, null, targetItem, targetCount, steps);
        }

        public static PlanResult failure(String targetItem, int targetCount, String reason) {
            return new PlanResult(false, Objects.requireNonNullElse(reason, "PLAN_FAILED"),
                    targetItem, targetCount, List.of());
        }
    }

    private final RecipeCatalog catalog;

    public ResourceDependencyPlanner() {
        this(RecipeCatalog.standard());
    }

    public ResourceDependencyPlanner(RecipeCatalog catalog) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
    }

    public PlanResult plan(String rawTargetItem, int desiredTotalCount,
                           Map<String, Integer> currentInventory, boolean craftingTableNearby) {
        return plan(rawTargetItem, desiredTotalCount, currentInventory, craftingTableNearby, source -> true);
    }

    public PlanResult plan(String rawTargetItem, int desiredTotalCount, Map<String, Integer> currentInventory,
                           boolean craftingTableNearby, Predicate<GatherSource> available) {
        return plan(rawTargetItem, desiredTotalCount, currentInventory, craftingTableNearby, false, available);
    }

    public PlanResult plan(String rawTargetItem, int desiredTotalCount, Map<String, Integer> currentInventory,
                           boolean craftingTableNearby, boolean furnaceNearby, Predicate<GatherSource> available) {
        String targetItem = RecipeCatalog.normalizeItemId(rawTargetItem);
        if (targetItem == null) {
            return PlanResult.failure(rawTargetItem, desiredTotalCount, "INVALID_ITEM_ID");
        }
        if (desiredTotalCount < 1 || desiredTotalCount > MAX_TARGET_COUNT) {
            return PlanResult.failure(targetItem, desiredTotalCount, "INVALID_TARGET_COUNT");
        }
        Map<String, Integer> simInv = new HashMap<>();
        if (currentInventory != null) {
            for (var entry : currentInventory.entrySet()) {
                String k = RecipeCatalog.normalizeItemId(entry.getKey());
                if (k != null && entry.getValue() != null && entry.getValue() > 0) {
                    simInv.merge(k, entry.getValue(), Integer::sum);
                }
            }
        }
        int alreadyHave = simInv.getOrDefault(targetItem, 0);
        if (alreadyHave >= desiredTotalCount) {
            return PlanResult.success(targetItem, desiredTotalCount, List.of());
        }

        var ctx = new Context(simInv, craftingTableNearby, furnaceNearby, available);
        String err = acquire(targetItem, desiredTotalCount - alreadyHave, ctx, new HashSet<>(), 0);
        if (err != null) {
            return PlanResult.failure(targetItem, desiredTotalCount, err);
        }
        return PlanResult.success(targetItem, desiredTotalCount, coalesceGatherSteps(ctx.steps));
    }

    private static final class Context {
        final Map<String, Integer> inv;
        boolean tableReady;
        boolean furnaceReady;
        final Predicate<GatherSource> available;
        final List<PlanStep> steps = new ArrayList<>();

        Context(Map<String, Integer> inv, boolean tableReady, boolean furnaceReady, Predicate<GatherSource> available) {
            this.inv = inv;
            this.tableReady = tableReady;
            this.furnaceReady = furnaceReady;
            this.available = available;
        }
    }

    private String acquire(String itemId, int deficit, Context ctx, Set<String> stack, int depth) {
        if (deficit <= 0) return null;
        if (depth > MAX_DEPTH) return "MAX_DEPENDENCY_DEPTH_EXCEEDED";
        if (ctx.steps.size() >= MAX_STEPS) return "MAX_PLAN_STEPS_EXCEEDED";
        if (!stack.add(itemId)) return "RECIPE_CYCLE:" + itemId;

        try {
            // 1. Prefer crafting if a recipe exists whose ingredients are already present or resolvable.
            List<ItemRecipe> candidates = catalog.recipesFor(itemId);
            if (!candidates.isEmpty()) {
                // Score recipes so we prefer variants whose ingredients are already in inventory
                // (e.g. birch_planks if player holds birch logs/planks, charcoal vs coal for torches).
                ItemRecipe best = null;
                Context bestResult = null;
                int bestCost = Integer.MAX_VALUE;
                String lastErr = null;

                for (ItemRecipe recipe : candidates) {
                    Context branch = copyContext(ctx);
                    String err = planCraft(recipe, deficit, branch, stack, depth);
                    if (err == null) {
                        int cost = branch.steps.size() - ctx.steps.size();
                        int gatherWeight = 0;
                        for (int i = ctx.steps.size(); i < branch.steps.size(); i++) {
                            if (branch.steps.get(i).kind() == StepKind.GATHER_BLOCK) {
                                gatherWeight += branch.steps.get(i).targetAmount() * 3;
                            }
                        }
                        int score = cost * 10 + gatherWeight;
                        if (score < bestCost) {
                            bestCost = score;
                            best = recipe;
                            bestResult = branch;
                        }
                    } else {
                        lastErr = err;
                    }
                }
                if (best != null && bestResult != null) {
                    ctx.inv.clear();
                    ctx.inv.putAll(bestResult.inv);
                    ctx.tableReady = bestResult.tableReady;
                    ctx.furnaceReady = bestResult.furnaceReady;
                    ctx.steps.clear();
                    ctx.steps.addAll(bestResult.steps);
                    return null;
                }
                // Fall back to direct world gathering if crafting wasn't satisfiable (e.g. coal or raw blocks).
                var gatherOpt = catalog.gatherSourceFor(itemId);
                if (gatherOpt.isEmpty()) {
                    return lastErr != null ? lastErr : "UNSATISFIABLE_RECIPE:" + itemId;
                }
            }

            // 2. Direct world gathering.
            var sourceOpt = catalog.gatherSourceFor(itemId);
            if (sourceOpt.isEmpty()) {
                return "NO_ACQUISITION_PATH:" + itemId;
            }
            GatherSource source = sourceOpt.get();
            if (!ctx.available.test(source)) return "NO_OBSERVED_SOURCE:" + itemId;
            if (!catalog.highestPickaxeTier(ctx.inv).satisfies(source.requiredPickaxeTier())) {
                String neededPickaxe = catalog.pickaxeItemForTier(source.requiredPickaxeTier());
                if (neededPickaxe == null) {
                    return "UNSATISFIABLE_TOOL_TIER:" + source.requiredPickaxeTier();
                }
                String toolErr = acquire(neededPickaxe, 1, ctx, stack, depth + 1);
                if (toolErr != null) return toolErr;
            }
            if (ctx.steps.size() >= MAX_STEPS) return "MAX_PLAN_STEPS_EXCEEDED";
            ctx.steps.add(new PlanStep(StepKind.GATHER_BLOCK, itemId, deficit, null, source));
            ctx.inv.merge(itemId, deficit, Integer::sum);
            return null;
        } finally {
            stack.remove(itemId);
        }
    }

    static Map<String, Integer> ingredients(ItemRecipe recipe, int crafts) {
        var needed = recipe.ingredientCounts();
        needed.replaceAll((item, perCraft) -> perCraft * crafts);
        if (recipe.requiresFurnace()) {
            String fuel = recipe.slots().get(1);
            needed.put(fuel, RecipeCatalog.fuelForBatch(fuel, crafts));
        }
        return needed;
    }

    private String planCraft(ItemRecipe recipe, int deficit, Context ctx, Set<String> stack, int depth) {
        int crafts = (deficit + recipe.outputCount() - 1) / recipe.outputCount();
        Map<String, Integer> needed = ingredients(recipe, crafts);

        // Acquire surface/wood ingredients before smelted underground outputs (*_ingot)
        // and reserve them across nested tool-tier prerequisites so sticks/planks are
        // crafted on the surface once instead of triggering a mid-cave surface climb.
        var orderedNeeded = orderedIngredients(needed);
        Map<String, Integer> reservedWood = new HashMap<>();
        for (var entry : orderedNeeded) {
            String ing = entry.getKey();
            int totalRequired = entry.getValue();
            int have = ctx.inv.getOrDefault(ing, 0);
            if (have < totalRequired) {
                String err = acquire(ing, totalRequired - have, ctx, stack, depth + 1);
                if (err != null) return err;
            }
            if (ingredientOrderPriority(ing) == 0 && needsSmeltedIngredient(needed)) {
                int nowHave = ctx.inv.getOrDefault(ing, 0);
                if (nowHave >= totalRequired) {
                    int rem = nowHave - totalRequired;
                    if (rem == 0) ctx.inv.remove(ing);
                    else ctx.inv.put(ing, rem);
                    reservedWood.put(ing, totalRequired);
                }
            }
        }

        // Ensure a 3x3 crafting table is available before 3x3 crafts.
        if (recipe.requiresCraftingTable() && !ctx.tableReady) {
            if (ctx.inv.getOrDefault(RecipeCatalog.CRAFTING_TABLE, 0) < 1) {
                String tableErr = acquire(RecipeCatalog.CRAFTING_TABLE, 1, ctx, stack, depth + 1);
                if (tableErr != null) return tableErr;
            }
            if (ctx.steps.size() >= MAX_STEPS) return "MAX_PLAN_STEPS_EXCEEDED";
            ctx.steps.add(new PlanStep(StepKind.ENSURE_CRAFTING_TABLE, RecipeCatalog.CRAFTING_TABLE, 1, null, null));
            // Consumes one crafting table item from inventory if placed (if already in world, tableReady was true).
            int tables = ctx.inv.getOrDefault(RecipeCatalog.CRAFTING_TABLE, 0);
            if (tables > 0) ctx.inv.put(RecipeCatalog.CRAFTING_TABLE, tables - 1);
            ctx.tableReady = true;
        }

        if (recipe.requiresFurnace() && !ctx.furnaceReady) {
            if (ctx.inv.getOrDefault(RecipeCatalog.FURNACE, 0) < 1) {
                String furnaceErr = acquire(RecipeCatalog.FURNACE, 1, ctx, stack, depth + 1);
                if (furnaceErr != null) return furnaceErr;
            }
            if (ctx.steps.size() >= MAX_STEPS) return "MAX_PLAN_STEPS_EXCEEDED";
            ctx.steps.add(new PlanStep(StepKind.ENSURE_FURNACE, RecipeCatalog.FURNACE, 1, null, null));
            ctx.inv.merge(RecipeCatalog.FURNACE, -1, Integer::sum);
            ctx.furnaceReady = true;
        }

        // Restore wood reserved for this recipe before post-workstation checks & consumption.
        reservedWood.forEach((ing, qty) -> ctx.inv.merge(ing, qty, Integer::sum));

        // A workstation craft may have consumed some ingredients reserved for this step.
        for (var entry : orderedNeeded) {
            String ing = entry.getKey();
            int totalRequired = entry.getValue();
            int have = ctx.inv.getOrDefault(ing, 0);
            if (have < totalRequired) {
                String err = acquire(ing, totalRequired - have, ctx, stack, depth + 1);
                if (err != null) return err;
            }
        }

        // Consume ingredients and credit full output yield (preserving surplus for subsequent steps!).
        for (var entry : needed.entrySet()) {
            String ing = entry.getKey();
            int totalRequired = entry.getValue();
            int remaining = ctx.inv.getOrDefault(ing, 0) - totalRequired;
            if (remaining < 0) return "SIMULATION_UNDERFLOW:" + ing;
            if (remaining == 0) ctx.inv.remove(ing);
            else ctx.inv.put(ing, remaining);
        }

        if (ctx.steps.size() >= MAX_STEPS) return "MAX_PLAN_STEPS_EXCEEDED";
        int produced = crafts * recipe.outputCount();
        StepKind kind = recipe.requiresFurnace() ? StepKind.SMELT
                : recipe.requiresCraftingTable() ? StepKind.CRAFT_3X3 : StepKind.CRAFT_2X2;
        ctx.steps.add(new PlanStep(kind, recipe.outputItem(), produced, recipe, null));
        ctx.inv.merge(recipe.outputItem(), produced, Integer::sum);
        return null;
    }

    private static List<Map.Entry<String, Integer>> orderedIngredients(Map<String, Integer> needed) {
        var list = new ArrayList<>(needed.entrySet());
        // Stable sort: only pull surface wood (stick/planks/log) ahead of deep-mined/smelted
        // outputs (*_ingot, diamond, emerald, ancient_debris), while preserving raw_iron -> coal
        // order for existing GoalProofContractTest & StageBArchitectureExperimentsTest contracts.
        list.sort(java.util.Comparator.comparingInt(e -> ingredientOrderPriority(e.getKey())));
        return list;
    }

    private static boolean needsSmeltedIngredient(Map<String, Integer> needed) {
        for (String ing : needed.keySet()) {
            if (ingredientOrderPriority(ing) == 2) return true;
        }
        return false;
    }

    private static int ingredientOrderPriority(String itemId) {
        if (itemId == null) return 1;
        if (itemId.equals("minecraft:stick") || itemId.endsWith("_planks") || itemId.endsWith("_log")) {
            return 0;
        }
        if (itemId.endsWith("_ingot")) {
            return 2;
        }
        return 1;
    }

    private static Context copyContext(Context src) {
        var copy = new Context(new HashMap<>(src.inv), src.tableReady, src.furnaceReady, src.available);
        copy.steps.addAll(src.steps);
        return copy;
    }

    private static List<PlanStep> coalesceGatherSteps(List<PlanStep> raw) {
        List<PlanStep> merged = new ArrayList<>();
        for (PlanStep step : raw) {
            if (!merged.isEmpty() && step.kind() == StepKind.GATHER_BLOCK) {
                PlanStep prev = merged.getLast();
                if (prev.kind() == StepKind.GATHER_BLOCK && Objects.equals(prev.outputItem(), step.outputItem())) {
                    merged.set(merged.size() - 1, new PlanStep(
                            StepKind.GATHER_BLOCK,
                            prev.outputItem(),
                            prev.targetAmount() + step.targetAmount(),
                            null,
                            prev.gatherSource()));
                    continue;
                }
            }
            merged.add(step);
        }
        return merged;
    }
}
