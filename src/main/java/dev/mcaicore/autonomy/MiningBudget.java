package dev.mcaicore.autonomy;

import dev.mcaicore.autonomy.ItemRecipe.ToolTier;

/** Estimates for a single mining departure. The search radius is a horizon, not a known path. */
public record MiningBudget(ToolTier tier, int cuts, int tierUses, int totalUses, int approachUses,
                           int exitUses, int workFood, int returnFood, int carriedFood, int margin,
                           int trail, int climb) {
    public static MiningBudget estimate(ToolTier tier, int cuts, boolean ore, int radius,
                                        int trail, int climb, int tierUses, int totalUses,
                                        int food, int threshold, int carriedFood) {
        return estimate(tier,cuts,ore,radius,trail,climb,tierUses,totalUses,food,threshold,carriedFood,0);
    }

    public static MiningBudget estimate(ToolTier tier, int cuts, boolean ore, int radius,
                                        int trail, int climb, int tierUses, int totalUses,
                                        int food, int threshold, int carriedFood, float saturation) {
        // Reversible travel normally costs no cuts. Allow a small contingency for
        // changes to the corridor, separate from the tier-specific harvest.
        boolean longLeg = ore && tier.satisfies(ToolTier.STONE)
                && (radius >= 24 || climb >= 12 || trail >= 48);
        int search = longLeg ? radius : 0;
        int approach = longLeg ? Math.ceilDiv(search, 2) : 0;
        int exit = longLeg ? Math.clamp(Math.ceilDiv(climb + search, 8), 2, 12) : 0;
        // Conservative nutrition points for a sprinting route with jumps.
        int home = longLeg ? Math.ceilDiv(trail + search + 3 * climb, 40) : 0;
        int work = longLeg ? 2 + Math.ceilDiv(search + cuts + approach, 20) : 0;
        // Saturation is spent first. Discount only outbound work, never exit food.
        work -= Math.clamp((int)saturation, 0, Math.min(4, Math.max(0, work-1)));
        return new MiningBudget(tier, cuts, tierUses, totalUses, approach, exit,
                work, home, carriedFood, food - threshold, trail, climb);
    }

    public int reserveTarget() {
        if (workFood == 0) return 0;
        return Math.clamp(workFood + returnFood - Math.max(0, margin) + 2, 3, 16);
    }

    /** Supply a long chain while still on the surface, even before its first ore leg. */
    public int departureTarget(boolean deepWorkAhead) {
        // A long search may already have consumed the surface approach before
        // the first ore leg. Use that last chance to provision near the starter quarry.
        boolean longSurfaceApproach = tier == ToolTier.WOOD && trail >= 48;
        return deepWorkAhead && climb <= 12 && (workFood > 0 || longSurfaceApproach)
                ? Math.max(14, reserveTarget()) : reserveTarget();
    }

    /** Return without charging future prospecting distance. This permits no mining. */
    public boolean shouldTurnBack() {
        if (!missingExitFood() || margin + carriedFood <= 0) return false;
        int directReturn = Math.ceilDiv(trail + 3 * climb, 40);
        // When strictly above the auto-eat threshold (margin > 0), reserve sprint headroom
        // below threshold (down to ~food 8) so a healthy miner returns for supplies instead
        // of aborting immediately on a winding trail.
        int returnHeadroom = margin > 0 ? margin + carriedFood + 4 : margin + carriedFood;
        return (trail >= 48 && climb <= 12) || directReturn <= returnHeadroom;
    }

    public boolean missingExitFood() {
        return returnFood > 0 && margin + carriedFood < returnFood;
    }

    public boolean missingTool() {
        return tierUses < cuts || totalUses < cuts + approachUses + exitUses;
    }
}
