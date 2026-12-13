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

    int liveQuota(Map<String, Integer> inventory) {
        if (ingredientDemand < 0) return step.targetAmount();
        return Math.max(0, ingredientDemand - inventory.getOrDefault(step.outputItem(), 0));
    }
}
