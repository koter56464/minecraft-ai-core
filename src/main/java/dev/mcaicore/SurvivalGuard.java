package dev.mcaicore;

import java.util.Objects;
import java.util.function.Supplier;

/** Client-tick safety policy. All sensor decisions and actions share the control lock. */
public final class SurvivalGuard {
    public static final int MAX_SEEK_AIR_TICKS = 100;
    private static final int RECOVERY_TICKS = 2;

    public record Policy(boolean enabled, boolean autoEatEnabled, int autoEatFoodThreshold,
                         int lowHealthRetreatThreshold, int lowAirThreshold, boolean protectCriticalTool,
                         boolean hostileThreatRetreat, boolean allowProactiveFoodAcquisition) {
        public static final Policy DEFAULT = new Policy(true, true, 12, 6, 120, true, true, false);

        public Policy(boolean enabled, boolean autoEatEnabled, int autoEatFoodThreshold,
                      int lowHealthRetreatThreshold, int lowAirThreshold, boolean protectCriticalTool,
                      boolean hostileThreatRetreat) {
            this(enabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                    lowAirThreshold, protectCriticalTool, hostileThreatRetreat, false);
        }

        public Policy {
            autoEatFoodThreshold = Math.clamp(autoEatFoodThreshold, 2, 19);
            lowHealthRetreatThreshold = Math.clamp(lowHealthRetreatThreshold, 2, 16);
            lowAirThreshold = Math.clamp(lowAirThreshold, 30, 150);
        }
    }

    public record Reading(SafetyReading safety, boolean burning, boolean submerged,
                          float health, boolean criticalMiningTool, boolean imminentHostileThreat,
                          boolean imminentBlast) {
        public Reading(SafetyReading safety, boolean burning, boolean submerged, float health,
                       boolean criticalMiningTool, boolean imminentHostileThreat) {
            this(safety, burning, submerged, health, criticalMiningTool, imminentHostileThreat, false);
        }

        public Reading(SafetyReading safety, boolean burning, boolean submerged,
                       float health, boolean criticalMiningTool) {
            this(safety, burning, submerged, health, criticalMiningTool, false);
        }
    }

    public record TickResult(GuardPlan plan, boolean threatPresent,
                             ControlManager.Transition transition) { }

    private final ControlManager control;
    private final GuardPort world;
    private final Supplier<Reading> read;
    private final Supplier<Policy> policySupplier;
    private GuardPlan appliedPlan = GuardPlan.SAFE;
    private boolean seekAirLatch;
    private boolean lowHealthForagingPermitted;
    private int airRecoveryTicks;
    private int seekAirTicks;
    private int safeTicks;

    public SurvivalGuard(ControlManager control, GuardPort world, Supplier<Reading> read) {
        this(control, world, read, () -> Policy.DEFAULT);
    }

    public SurvivalGuard(ControlManager control, GuardPort world, Supplier<Reading> read,
                         Supplier<Policy> policySupplier) {
        this.control = Objects.requireNonNull(control);
        this.world = Objects.requireNonNull(world);
        this.read = Objects.requireNonNull(read);
        this.policySupplier = Objects.requireNonNull(policySupplier);
    }

    public TickResult tick(Runnable tickTask, boolean humanMovement) {
        return control.tick(() -> tickLocked(tickTask, humanMovement));
    }

    private TickResult tickLocked(Runnable tickTask, boolean humanMovement) {
        ControlManager.Transition transition = null;
        if (humanMovement && control.owner() == ControlManager.Authority.GUARD) {
            transition = control.onHumanInput(true, false);
        }
        Reading reading = read.get();
        if (!reading.safety().connected()) return new TickResult(GuardPlan.SAFE, false, transition);
        Policy policy = policySupplier.get();
        if (policy == null) policy = Policy.DEFAULT;
        updateAirLatch(reading, policy);
        GuardPlan plan = evaluate(reading, policy);
        if (Flight.enabled()) {
            var s = reading.safety();
            long sensed = Flight.event("Perceived", "guard", "lava", s.inLava(), "fire", reading.burning(),
                    "submerged", reading.submerged(), "air", s.air(), "maxAir", s.maximumAir(),
                    "airLatch", seekAirLatch, "anchor", s.safeAnchorKnown(), "health", reading.health(),
                    "food", s.food(), "hasFood", s.hasFood(), "criticalTool", reading.criticalMiningTool(),
                    "blast", reading.imminentBlast(), "hostile", reading.imminentHostileThreat(),
                    "home", s.homeKnown(), "atHome", s.atHome(), "returnRequested", s.returnHomeRequested());
            Flight.linked("DecisionPlanned", "guard.evaluate", sensed, "enabled", policy.enabled(),
                    "retreat", policy.hostileThreatRetreat(), "eat", policy.autoEatEnabled(),
                    "lowHealth", policy.lowHealthRetreatThreshold(), "lowAir", policy.lowAirThreshold(),
                    "lowFood", policy.autoEatFoodThreshold(), "protectTool", policy.protectCriticalTool(),
                    "proactive", policy.allowProactiveFoodAcquisition(), "manual", humanMovement,
                    "branch", plan.action(), "reason", plan.reason(), "safeTicks", safeTicks);
        }
        boolean threatPresent = plan.action() != GuardPlan.Action.NONE;
        var owner = control.owner();
        if (owner == ControlManager.Authority.HUMAN) {
            appliedPlan = GuardPlan.SAFE;
            safeTicks = 0;
            return new TickResult(plan, threatPresent, transition);
        }

        if (threatPresent) {
            safeTicks = 0;
            if (owner != ControlManager.Authority.GUARD) {
                if (humanMovement) return new TickResult(plan, true, null);
                seekAirTicks = 0;
                transition = control.acquireSurvivalGuard(plan.reason());
                appliedPlan = GuardPlan.SAFE;
            }
        } else if (owner == ControlManager.Authority.GUARD) {
            if (!policy.enabled()) {
                safeTicks = 0;
                transition = control.releaseSurvivalGuard("GUARD_DISABLED");
                appliedPlan = GuardPlan.SAFE;
                return new TickResult(plan, false, transition);
            }
            safeTicks++;
            if (safeTicks >= RECOVERY_TICKS) {
                transition = control.releaseSurvivalGuard("SAFETY_RESTORED");
                appliedPlan = GuardPlan.SAFE;
                return new TickResult(plan, false, transition);
            }
        } else {
            tickTask.run();
            return new TickResult(plan, false, null);
        }

        if (plan.action() == GuardPlan.Action.SEEK_AIR) {
            if (seekAirTicks >= MAX_SEEK_AIR_TICKS) {
                plan = active(GuardPlan.Action.HALT_AND_ALERT, "SEEK_AIR_TICK_LIMIT");
            } else {
                seekAirTicks++;
            }
        }
        world.setSafetyRestored(false);
        if (!plan.equals(appliedPlan)) {
            world.setGuardPlan(plan);
            appliedPlan = plan;
        }
        // On recovery, the existing action is left in a safe adapter state.
        if (threatPresent) {
            long effect = Flight.attempt("guard.perform", "branch", plan.action(), "reason", plan.reason());
            world.performGuardStep();
            Flight.returned("guard.perform", effect);
        }
        return new TickResult(plan, threatPresent, transition);
    }

    public void worldDisconnected() {
        control.runLocked(() -> {
            appliedPlan = GuardPlan.SAFE;
            seekAirLatch = false;
            lowHealthForagingPermitted = false;
            airRecoveryTicks = 0;
            seekAirTicks = 0;
            safeTicks = 0;
            control.worldDisconnected();
        });
    }

    public boolean isSeekAirLatchActive() { return seekAirLatch; }

    private void updateAirLatch(Reading reading, Policy policy) {
        SafetyReading safety = reading.safety();
        if (reading.submerged() && safety.maximumAir() > 0
                && safety.air() <= Math.min(policy.lowAirThreshold(), safety.maximumAir() / 2)) {
            seekAirLatch = true;
            airRecoveryTicks = 0;
        } else if (seekAirLatch) {
            if (!reading.submerged() && safety.maximumAir() > 0 && safety.air() >= safety.maximumAir()) {
                if (++airRecoveryTicks >= RECOVERY_TICKS) {
                    seekAirLatch = false;
                    seekAirTicks = 0;
                }
            } else {
                airRecoveryTicks = 0;
            }
        }
    }

    private GuardPlan evaluate(Reading reading, Policy policy) {
        SafetyReading safety = reading.safety();
        if (safety.inLava() || reading.burning()) {
            lowHealthForagingPermitted = false;
            return active(safety.safeAnchorKnown() ? GuardPlan.Action.ESCAPE_LAVA
                    : GuardPlan.Action.HALT_AND_ALERT, "LAVA_OR_FIRE");
        }
        if (seekAirLatch) {
            lowHealthForagingPermitted = false;
            return active(GuardPlan.Action.SEEK_AIR, "LOW_AIR");
        }
        if (policy.enabled()) {
            if (policy.hostileThreatRetreat() && (reading.imminentBlast() || reading.imminentHostileThreat())) {
                lowHealthForagingPermitted = false;
                return active(safety.safeAnchorKnown() || reading.imminentBlast()
                        ? GuardPlan.Action.RETREAT
                        : GuardPlan.Action.HALT_AND_ALERT, "HOSTILE_THREAT");
            }
            if (reading.health() <= policy.lowHealthRetreatThreshold()) {
                // Once safely at verified HOME with no hostile/lava/air threat:
                // 1) Eat up to vanilla natural health-regeneration threshold (food >= 18) if carrying food.
                // 2) If carrying no food and proactive foraging is enabled (not starving <= 6), latch
                //    lowHealthForagingPermitted so FoodSurvivalCoordinator can step outside HOME (>3 blocks)
                //    to acquire food without oscillating back into LOW_HEALTH retreat every 5 ticks.
                //    Any hostile threat, hazard, acquired food, or starvation immediately clears the latch.
                if (safety.atHome()) {
                    if (policy.autoEatEnabled() && safety.food() < 18 && safety.hasFood()) {
                        lowHealthForagingPermitted = false;
                        return active(GuardPlan.Action.EAT_FOOD, "LOW_FOOD");
                    }
                    if (policy.allowProactiveFoodAcquisition() && safety.food() < 18
                            && !safety.hasFood() && safety.food() > 6) {
                        lowHealthForagingPermitted = true;
                        return GuardPlan.SAFE;
                    }
                }
                if (lowHealthForagingPermitted && policy.allowProactiveFoodAcquisition()
                        && safety.food() < 18 && !safety.hasFood() && safety.food() > 6) {
                    return GuardPlan.SAFE;
                }
                lowHealthForagingPermitted = false;
                return active(safety.safeAnchorKnown() ? GuardPlan.Action.RETREAT
                        : GuardPlan.Action.HALT_AND_ALERT, "LOW_HEALTH");
            }
            lowHealthForagingPermitted = false;
            if (!policy.allowProactiveFoodAcquisition() && safety.food() <= 6 && !safety.hasFood()) {
                return active(safety.safeAnchorKnown() ? GuardPlan.Action.RETREAT
                        : GuardPlan.Action.HALT_AND_ALERT, "STARVING");
            }
            if (policy.autoEatEnabled() && safety.food() <= policy.autoEatFoodThreshold() && safety.hasFood()) {
                return active(GuardPlan.Action.EAT_FOOD, "LOW_FOOD");
            }
            if (policy.protectCriticalTool() && reading.criticalMiningTool()) {
                return active(GuardPlan.Action.PROTECT_TOOL, "CRITICAL_TOOL_DURABILITY");
            }
        }
        if (safety.returnHomeRequested() && !safety.atHome()) {
            return active(safety.homeKnown() ? GuardPlan.Action.RETURN_HOME
                    : GuardPlan.Action.HALT_AND_ALERT, "RETURN_HOME_REQUESTED");
        }
        return GuardPlan.SAFE;
    }

    private static GuardPlan active(GuardPlan.Action action, String reason) {
        return new GuardPlan(CoreEngine.GuardMode.ACTIVE, action, reason);
    }
}
