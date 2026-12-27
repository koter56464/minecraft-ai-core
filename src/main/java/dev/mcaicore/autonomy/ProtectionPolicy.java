package dev.mcaicore.autonomy;

/**
 * Pure Java 21 client-side scoring policy for protecting villages and player-built structures.
 *
 * <p>Inspired by Borya's {@code HomeGuess}/{@code Сундуки}/{@code Trees} heuristics, redesigned
 * strictly for client-observable data so it works identically on Paper multiplayer servers without
 * server-side structure registries.
 */
public final class ProtectionPolicy {
    public static final double MAN_MADE_SCORE_THRESHOLD = 4.0;

    public record Observation(
            boolean portalAtCell,
            boolean insideUserProtectedZone,
            boolean beehiveAdjacent,
            int nearbyVillagersOrGolems,
            int nearbyStorageBlockEntities,
            int nearbyUtilityBlockEntities,
            int nearbyDecorEntities,
            int nearbyDoorsOrGlass,
            int nearbyCraftedBlocks,
            int nearbyLightFixtures) {
        public static final Observation NATURAL = new Observation(
                false, false, false, 0, 0, 0, 0, 0, 0, 0);
    }

    public record Verdict(boolean protectedCell, String reason, double score) {
        public static final Verdict SAFE = new Verdict(false, "NATURAL", 0.0);
    }

    private ProtectionPolicy() { }

    public static Verdict evaluate(Observation obs) {
        if (obs == null) return Verdict.SAFE;
        if (obs.portalAtCell()) {
            return new Verdict(true, "PORTAL_CELL", 100.0);
        }
        if (obs.insideUserProtectedZone()) {
            return new Verdict(true, "USER_PROTECTED_ZONE", 100.0);
        }
        if (obs.beehiveAdjacent()) {
            return new Verdict(true, "BEEHIVE_PROTECTED", 50.0);
        }
        if (obs.nearbyVillagersOrGolems() > 0) {
            return new Verdict(true, "VILLAGE_ENTITY_NEARBY", 20.0 * obs.nearbyVillagersOrGolems());
        }
        if (obs.nearbyStorageBlockEntities() > 0) {
            return new Verdict(true, "STORAGE_CONTAINER_NEARBY", 15.0 * obs.nearbyStorageBlockEntities());
        }
        if (obs.nearbyUtilityBlockEntities() > 0) {
            return new Verdict(true, "UTILITY_WORKSTATION_OR_BED_NEARBY", 12.0 * obs.nearbyUtilityBlockEntities());
        }
        if (obs.nearbyDecorEntities() > 0) {
            return new Verdict(true, "PLAYER_DECOR_OR_PET_NEARBY", 10.0 * obs.nearbyDecorEntities());
        }

        double score = obs.nearbyDoorsOrGlass() * 2.5
                + obs.nearbyLightFixtures() * 1.5
                + obs.nearbyCraftedBlocks() * 0.75;
        if (score >= MAN_MADE_SCORE_THRESHOLD) {
            return new Verdict(true, "MAN_MADE_STRUCTURE_CLUSTER", score);
        }
        return new Verdict(false, "NATURAL", score);
    }
}
