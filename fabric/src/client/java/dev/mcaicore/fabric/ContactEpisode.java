package dev.mcaicore.fabric;

/** Session-local history. Neither a route change nor surfacing to breathe is a new encounter. */
final class ContactEpisode {
    private long seen = -1, progress = -1, retry, lastTick = -1;
    private double x, z;
    private int failures;
    private boolean engaged;
    private int opponent = -1;
    private static final int WATCH_TICKS = 55;
    private static final int DUEL_TICKS = 26;
    private long watchUntil = -1;
    private long separationTick = -1;
    private int separated;
    private double lastRange;

    // Unknown or occluded is not evidence of separation. Require consecutive
    // observations on solid ground, with the opponent outside melee and receding.
    void checkSeparation(long now, int id, double range, boolean safe) {
        if (!watching(now) || id != opponent || !safe || range < 4.25) {
            separated = 0;
            return;
        }
        if (now == separationTick) return;
        separated = now == separationTick + 1 && range >= lastRange ? separated + 1 : 1;
        lastRange = range;
        separationTick = now;
        if (separated >= 6) {
            watchUntil = -1;
            engaged = false;
            progress = -1;
            retry = failures = 0;
        }
    }

    void struck(int id, long now) {
        separated = 0;
        opponent = id;
        watchUntil = now + WATCH_TICKS;
    }

    void confirmedDead(int id) {
        if (opponent == id) {
            opponent = -1;
            watchUntil = -1;
        }
    }

    // A hit knocks a zombie out of reach for roughly one weapon cooldown.
    // Wait for that same visible opponent only. Never chase down the slope.
    boolean continueDuel(long now, int id, double distanceSq, float hp, int nearby,
                         boolean dryGround, boolean zombie, boolean hurt) {
        return dryGround && zombie && !hurt && hp >= 14 && nearby == 1
                && id == opponent && watching(now) && now >= watchUntil - WATCH_TICKS
                && now <= watchUntil - WATCH_TICKS + DUEL_TICKS && distanceSq <= 4.5 * 4.5;
    }

    // Only keep the weapon for the current exchange, even when knockback
    // momentarily opens a space where a wall could be built.
    boolean keepWeapon(long now, int id, double distanceSq, float hp, float remaining, double damage) {
        return id == opponent && watching(now) && now >= watchUntil - WATCH_TICKS
                && now <= watchUntil - WATCH_TICKS + DUEL_TICKS && distanceSq <= 16
                && hp >= 14 && damage >= 3 && remaining > 0 && remaining <= damage * .75;
    }

    boolean exchanging(long now, int id, double distanceSq) {
        return watching(now) && id == opponent && distanceSq <= 16
                && now >= watchUntil - WATCH_TICKS && now - (watchUntil - WATCH_TICKS) <= 10;
    }

    boolean watching(long now) {
        return opponent >= 0 && now <= watchUntil;
    }

    void clear() {
        separated = 0;
        separationTick = -1;
        seen = progress = lastTick = -1;
        engaged = false;
        opponent = -1;
        watchUntil = -1;
        failures = 0;
        retry = 0;
    }

    boolean observe(long now, boolean contact, boolean wet, boolean grounded, double px, double pz) {
        if (now < lastTick || now - lastTick > 60) clear();
        lastTick = now;
        if (contact) {
            seen = now;
            engaged = true;
        }
        // Keep the reserve cooldown, but a completed dry retreat cannot restart
        // just because we later enter water (and the wet timeout is longer).
        if (!engaged) return false;
        if (!watching(now) && now - seen >= (wet ? 120 : grounded ? 12 : 25)) {
            engaged = false;
            progress = -1;
            failures = 0;
            retry = 0;
            return false;
        }
        if (progress < 0 || Math.hypot(px - x, pz - z) >= 1.25) {
            progress = now;
            x = px;
            z = pz;
            failures = 0;
            retry = 0;
        }
        return true;
    }

    boolean recovering(long now) {
        return seen >= 0 && now >= seen && now - seen < 80;
    }

    void failed(long now) {
        failures++;
        retry = now + Math.min(40, 4L * failures);
    }

    boolean routeDue(long now) { return now >= retry; }
    boolean stalled(long now) { return failures >= 2 || (progress >= 0 && now - progress >= 18); }
}
