package dev.mcaicore.autonomy;

import dev.mcaicore.autonomy.ItemRecipe.GatherSource;
import dev.mcaicore.autonomy.ItemRecipe.MobDropSource;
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
    /** Optional immutable distance snapshot. Exact item requirements still go through acquire. */
    public record ObservedLogs(Map<String, Double> distances) implements Predicate<GatherSource> {
        public ObservedLogs { distances = Map.copyOf(distances); }

        @Override public boolean test(GatherSource source) {
            return !source.isTreeLog() || distances.containsKey(source.itemId());
        }
    }

    public static final int MAX_DEPTH = 12;
    public static final int MAX_STEPS = 96;
    public static final int MAX_TARGET_COUNT = 64;

    public enum StepKind {
        GATHER_BLOCK,
        HUNT_MOB,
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
            GatherSource gatherSource,
            MobDropSource mobDropSource) {
        public PlanStep(StepKind kind, String outputItem, int targetAmount,
                        ItemRecipe recipe, GatherSource gatherSource) {
            this(kind, outputItem, targetAmount, recipe, gatherSource, null);
        }

        public String summary() {
            String shortItem = outputItem == null ? "table" : outputItem.replace("minecraft:", "");
            return switch (kind) {
                case GATHER_BLOCK -> "Gather " + targetAmount + "x " + shortItem;
                case HUNT_MOB -> "Hunt " + targetAmount + "x " + shortItem;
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
                double bestDistance = Double.POSITIVE_INFINITY;
                String lastErr = null;

                for (ItemRecipe recipe : candidates) {
                    Context branch = copyContext(ctx);
                    String err = planCraft(recipe, deficit, branch, stack, depth);
                    if (err == null) {
                        int cost = branch.steps.size() - ctx.steps.size();
                        int gatherWeight = 0;
                        double distance = 0;
                        for (int i = ctx.steps.size(); i < branch.steps.size(); i++) {
                            if (branch.steps.get(i).kind() == StepKind.GATHER_BLOCK) {
                                var gather = branch.steps.get(i);
                                gatherWeight += gather.targetAmount() * 3;
                                if (ctx.available instanceof ObservedLogs logs && gather.gatherSource().isTreeLog())
                                    distance += logs.distances().get(gather.outputItem());
                            }
                        }
                        int score = cost * 10 + gatherWeight;
                        if (score < bestCost || (score == bestCost && distance < bestDistance)) {
                            bestDistance = distance;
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
                // Fall back to direct world gathering or mob hunting if crafting wasn't satisfiable.
                var gatherOpt = catalog.gatherSourceFor(itemId);
                var mobOpt = catalog.mobDropSourceFor(itemId);
                if (gatherOpt.isEmpty() && mobOpt.isEmpty()) {
                    return lastErr != null ? lastErr : "UNSATISFIABLE_RECIPE:" + itemId;
                }
            }

            // 2. Direct world gathering.
            var sourceOpt = catalog.gatherSourceFor(itemId);
            if (sourceOpt.isEmpty()) {
                var mobOpt = catalog.mobDropSourceFor(itemId);
                if (mobOpt.isEmpty()) {
                    return "NO_ACQUISITION_PATH:" + itemId;
                }
                MobDropSource mob = mobOpt.get();
                int remaining = deficit;
                while (remaining > 0) {
                    if (ctx.steps.size() >= MAX_STEPS) return "MAX_PLAN_STEPS_EXCEEDED";
                    int chunk = Math.min(remaining, MAX_TARGET_COUNT);
                    ctx.steps.add(new PlanStep(StepKind.HUNT_MOB, itemId, chunk, null, null, mob));
                    remaining -= chunk;
                }
                ctx.inv.merge(itemId, deficit, Integer::sum);
                return null;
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
            int remaining = deficit;
            while (remaining > 0) {
                if (ctx.steps.size() >= MAX_STEPS) return "MAX_PLAN_STEPS_EXCEEDED";
                int chunk = Math.min(remaining, MAX_TARGET_COUNT);
                ctx.steps.add(new PlanStep(StepKind.GATHER_BLOCK, itemId, chunk, null, source));
                remaining -= chunk;
            }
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

        // Acquire portable inputs first. Equal-cost dependencies retain recipe order.
        // Debit in this private branch immediately: neither siblings nor a nested
        // workstation may spend the same unit. A failed branch is discarded wholesale.
        var inputs = new ArrayList<>(needed.entrySet());
        // Held units are fungible. Let earlier prerequisites claim them first.
        inputs.sort(java.util.Comparator.comparingInt(e ->
                ctx.inv.getOrDefault(e.getKey(), 0) >= e.getValue() ? 2 : portableInput(e.getKey()) ? 0 : 1));
        for (var entry : inputs) {
            String id = entry.getKey();
            int amount = entry.getValue();
            int missing = amount - ctx.inv.getOrDefault(id, 0);
            if (missing > 0) {
                String err = acquire(id, missing, ctx, stack, depth + 1);
                if (err != null) return err;
            }
            int left = ctx.inv.getOrDefault(id, 0) - amount;
            if (left < 0) return "SIMULATION_UNDERFLOW:" + id;
            if (left == 0) ctx.inv.remove(id);
            else ctx.inv.put(id, left);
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

        if (ctx.steps.size() >= MAX_STEPS) return "MAX_PLAN_STEPS_EXCEEDED";
        int produced = crafts * recipe.outputCount();
        StepKind kind = recipe.requiresFurnace() ? StepKind.SMELT
                : recipe.requiresCraftingTable() ? StepKind.CRAFT_3X3 : StepKind.CRAFT_2X2;
        ctx.steps.add(new PlanStep(kind, recipe.outputItem(), produced, recipe, null));
        ctx.inv.merge(recipe.outputItem(), produced, Integer::sum);
        return null;
    }

    private boolean portableInput(String id) {
        return catalog.gatherSourceFor(id).map(s -> s.requiredPickaxeTier() == ToolTier.NONE)
                .orElseGet(() -> catalog.recipesFor(id).stream().anyMatch(r -> r.gridSize() == 2));
    }

    private static Context copyContext(Context src) {
        var copy = new Context(new HashMap<>(src.inv), src.tableReady, src.furnaceReady, src.available);
        copy.steps.addAll(src.steps);
        return copy;
    }

    private static List<PlanStep> coalesceGatherSteps(List<PlanStep> raw) {
        // Combine repeated visits to the same tool-free source inside a portable
        // crafting segment. Do not cross a station, a tool gate or a different source.
        List<PlanStep> merged = new ArrayList<>();
        int portable = -1;
        for (PlanStep step : raw) {
            if (step.kind() == StepKind.GATHER_BLOCK && step.gatherSource().requiredPickaxeTier() == ToolTier.NONE) {
                if (portable >= 0) {
                    var first = merged.get(portable);
                    if (first.outputItem().equals(step.outputItem())
                            && first.targetAmount() + step.targetAmount() <= MAX_TARGET_COUNT) {
                        merged.set(portable, new PlanStep(first.kind(), first.outputItem(),
                                first.targetAmount() + step.targetAmount(), null, first.gatherSource()));
                        continue;
                    }
                }
                portable = merged.size();
            } else if (step.kind() != StepKind.CRAFT_2X2) {
                portable = -1;
            }
            if (!merged.isEmpty() && step.kind() == StepKind.GATHER_BLOCK) {
                PlanStep prev = merged.getLast();
                if (prev.kind() == StepKind.GATHER_BLOCK
                        && Objects.equals(prev.outputItem(), step.outputItem())
                        && prev.targetAmount() + step.targetAmount() <= MAX_TARGET_COUNT) {
                    if (portable >= 0) portable = merged.size() - 1;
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
