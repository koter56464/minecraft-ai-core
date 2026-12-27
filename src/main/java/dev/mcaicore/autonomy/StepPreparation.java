package dev.mcaicore.autonomy;

import dev.mcaicore.autonomy.ResourceDependencyPlanner.PlanStep;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.StepKind;
import java.util.List;
import java.util.Map;

/** Immutable recipe lookahead. No engine, lease, world, inventory or actuator references. */
public record StepPreparation(int index, PlanStep step, Map<String, Integer> inputs,
                              ItemRecipe.ToolTier tier, int ingredientDemand) {
    public StepPreparation {
        inputs = Map.copyOf(inputs);
    }

    static StepPreparation at(List<PlanStep> steps, int index, String target) {
        if (index >= steps.size()) return null;
        PlanStep step = steps.get(index);
        var source = step.gatherSource();
        int demand = -1;
        if (step.kind() == StepKind.GATHER_BLOCK && !target.equals(step.outputItem())) {
            // Minimum stock needed before the suffix. A later gathering batch can
            // fund later recipes only, never ingredients committed before that batch.
            String item = step.outputItem();
            demand = 0;
            for (int i = steps.size() - 1; i > index; --i) {
                PlanStep later = steps.get(i);
                if (item.equals(later.outputItem())) demand = Math.max(0, demand - later.targetAmount());
                demand += inputsOf(later).getOrDefault(item, 0);
            }
        }
        return new StepPreparation(index, step, inputsOf(step),
                source == null ? ItemRecipe.ToolTier.NONE : source.requiredPickaxeTier(), demand);
    }

    private static Map<String, Integer> inputsOf(PlanStep step) {
        if (step.recipe() != null) return ResourceDependencyPlanner.ingredients(step.recipe(),
                Math.ceilDiv(step.targetAmount(), step.recipe().outputCount()));
        return switch (step.kind()) {
            case ENSURE_FURNACE, ENSURE_CRAFTING_TABLE -> Map.of(step.outputItem(), 1);
            default -> Map.of();
        };
    }

    // A field repair can keep the unfinished suffix only when its ingredients
    // are already surplus. All other cases require a fresh post-supply plan.
    static boolean canInsertRepair(List<PlanStep> repair, List<PlanStep> suffix,
                                   Map<String, Integer> inventory, String target) {
        if (suffix.isEmpty() || suffix.getFirst().gatherSource() == null
                || target.equals(suffix.getFirst().outputItem()) || repair.isEmpty()) return false;
        var demand = new java.util.HashMap<String, Integer>();
        for (var step : repair) {
            if (step.kind() != StepKind.ENSURE_CRAFTING_TABLE && step.kind() != StepKind.CRAFT_3X3)
                return false;
            if (step.kind() == StepKind.CRAFT_3X3 && target.equals(step.outputItem())) return false;
            inputsOf(step).forEach((item, count) -> demand.merge(item, count, Integer::sum));
        }
        for (var step : suffix) {
            inputsOf(step).forEach((item, count) -> demand.computeIfPresent(item, (k, n) -> n + count));
        }
        return demand.entrySet().stream().allMatch(e -> inventory.getOrDefault(e.getKey(), 0) >= e.getValue());
    }

    int expeditionQuota(Map<String, Integer> inventory, List<PlanStep> plan, int radius) {
        int base = liveQuota(inventory);
        if (ingredientDemand < 0 || base <= 0 || radius < 24 || step.gatherSource() == null || !step.gatherSource().isTreeLog()) return base;
        // Count actual handle commitments and yields, including tools after the last mine.
        // A deployed table need not be reclaimable (unsafe, out of reach or
        // protected). Don't spend the last replacement handles rebuilding it.
        int spare = inventory.getOrDefault(RecipeCatalog.STICK, 0);
        boolean deep = false;
        boolean deploysTable = false;
        int tools = 0;
        for (int i = index + 1; i < plan.size(); i++) {
            var next = plan.get(i);
            if (next.kind() == StepKind.ENSURE_CRAFTING_TABLE) deploysTable = true;
            if (next.gatherSource() != null
                    && next.gatherSource().requiredPickaxeTier().satisfies(ItemRecipe.ToolTier.IRON)) deep = true;
            if (RecipeCatalog.STICK.equals(next.outputItem())) spare += next.targetAmount();
            int handles = inputsOf(next).getOrDefault(RecipeCatalog.STICK, 0);
            spare -= handles;
            if (handles > 0) tools++;
        }
        if (!deep || tools < 2) return base;
        int handles = spare < 2 ? 1 : 0;
        int table = deploysTable && inventory.getOrDefault(RecipeCatalog.CRAFTING_TABLE, 0) < 2 ? 1 : 0;
        return base + handles + table;
    }

    int liveQuota(Map<String, Integer> inventory) {
        if (ingredientDemand < 0) return step.targetAmount();
        return Math.max(0, ingredientDemand - inventory.getOrDefault(step.outputItem(), 0));
    }
}
