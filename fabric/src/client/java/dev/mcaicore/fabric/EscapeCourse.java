package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.HostileThreatPolicy;
import dev.mcaicore.autonomy.HostileThreatPolicy.Snapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.function.Function;
import net.minecraft.core.BlockPos;

/** Short-lived, per-world evidence for choosing and finishing an escape. */
final class EscapeCourse {
    private static final int[] LENGTHS = {26, 18, 12};
    private static final long MEMORY_TICKS = 20 * 60;
    private static final int HEADINGS = 16;
    private static final int PROBES = 12;
    private long issued = -1;
    private double ux, uz;
    private final int[] packIds = new int[6];
    private int count;
    private long packUntil = -1, sidestepUntil = -1, nextIntercept = -1;
    private int shooter = -1;
    private long watchUntil = -1;

    // Keep only IDs, never a hidden entity's position. A route may be
    // resumed while one member of a scattered pack is still pursuing.
    void rememberPack(Snapshot snapshot) {
        if (snapshot.crowded()) return;
        int n = 0;
        for (var m : snapshot.observations()) {
            if (m.entityId() >= 0 && m.hasLineOfSight() && !m.creeper()
                    && !HostileThreatPolicy.isRangedHostile(m.entityType()) && m.distanceSq() <= 49) n++;
        }
        if (n < 2) return;
        count = 0;
        for (var m : snapshot.observations()) {
            if (m.entityId() >= 0 && m.hasLineOfSight() && !m.creeper()
                    && !HostileThreatPolicy.isRangedHostile(m.entityType()) && m.distanceSq() <= 49) {
                packIds[count++] = m.entityId();
                if (count == packIds.length) break;
            }
        }
        packUntil = snapshot.tick() + MEMORY_TICKS;
    }

    boolean known(int id, long now) {
        if (now > packUntil || id < 0) return false;
        for (int i = 0; i < count; i++) if (id == packIds[i]) return true;
        return false;
    }

    boolean intercept(Snapshot previous, Snapshot current) {
        long now = current.tick();
        if (count == 0 || now > packUntil || now < nextIntercept || current.crowded()
                || previous.tick() != now - 1) return false;
        for (var m : current.observations()) {
            if (!m.hasLineOfSight() || m.creeper() || HostileThreatPolicy.isRangedHostile(m.entityType())
                    || m.distanceSq() > HostileThreatPolicy.RANGED_RADIUS_SQ
                    || m.distanceSq() <= HostileThreatPolicy.MELEE_CLOSE_RADIUS_SQ
                    || !known(m.entityId(), now)) continue;
            for (var prior : previous.observations()) {
                if (prior.entityId() == m.entityId() && prior.hasLineOfSight()
                        && Math.sqrt(prior.distanceSq()) - Math.sqrt(m.distanceSq()) > .05) {
                    packUntil = now + MEMORY_TICKS;
                    sidestepUntil = now + 16;
                    nextIntercept = now + 100;
                    return true;
                }
            }
        }
        return false;
    }

    private boolean tracking(int id, long tick) {
        return shooter >= 0 && shooter == id && tick <= watchUntil;
    }

    // A three-block arrival radius can stop the player on the exposed side of
    // a corner. Only an active retreat to a recent selected exit needs this.
    boolean needsLanding(long tick) {
        return shooter(tick) >= 0 || issued >= 0 && tick >= issued && tick - issued <= 120;
    }

    int shooter(long tick) {
        return tracking(shooter, tick) ? shooter : -1;
    }

    // Only reacquire an already identified ranged pursuer. Crossing the
    // initial detection radius is not proof that its firing lane is broken.
    boolean exposed(Snapshot threats) {
        double closest = HostileThreatPolicy.RANGED_RADIUS_SQ;
        boolean visible = false;
        for (var m : threats.observations()) {
            if (m.entityId() < 0 || !m.hasLineOfSight()
                    || !HostileThreatPolicy.isRangedHostile(m.entityType())) continue;
            if (m.distanceSq() <= closest) {
                closest = m.distanceSq();
                shooter = m.entityId();
                watchUntil = threats.tick() + 80;
                visible = true;
            } else if (tracking(m.entityId(), threats.tick()) && m.distanceSq() <= RANGED_EXIT_SQ) {
                visible = true;
            }
        }
        return visible;
    }

    static final double RANGED_EXIT_SQ = 17 * 17;

    void clear() {
        issued = -1;
        count = 0;
        packUntil = sidestepUntil = nextIntercept = -1;
        shooter = -1;
        watchUntil = -1;
    }

    void issued(BlockPos from, BlockPos to, long now) {
        double dx = to.getX() - from.getX(), dz = to.getZ() - from.getZ();
        double len = Math.hypot(dx, dz);
        if (len < 1) return;
        ux = dx / len;
        uz = dz / len;
        issued = now;
    }

    private record Option(BlockPos column, double score) {}

    /** A column is just a hint. Only the caller can certify a loaded anchor. */
    BlockPos select(BlockPos from, BlockPos home, Snapshot threats, boolean pack,
                    Function<BlockPos, BlockPos> verify) {
        if (threats.crowded()) return null;
        double nearest = Double.POSITIVE_INFINITY;
        int visible = 0;
        for (var m : threats.observations()) {
            if (m.urgent()) return null;
            if (!m.hasLineOfSight()) continue;
            if (m.creeper() || HostileThreatPolicy.isRangedHostile(m.entityType())) return null;
            if (known(m.entityId(), threats.tick())) pack = true;
            nearest = Math.min(nearest, m.distanceSq());
            visible++;
        }
        boolean sidestep = threats.tick() <= sidestepUntil && nearest >= 25;
        if (visible == 0 || !pack && visible < 2 && !sidestep) return null;
        boolean continuing = issued >= 0 && threats.tick() >= issued && threats.tick() - issued <= 120;
        // Room to turn once clear. Offset the return line instead of leading
        // the pursuers straight back along the route to the interrupted job.
        boolean flanking = continuing && nearest >= 16 * 16;
        var options = new ArrayList<Option>();
        double x = from.getX() + .5, z = from.getZ() + .5;
        for (int i = 0; i < HEADINGS; i++) {
            double angle = i * (2 * Math.PI / HEADINGS);
            double dx = Math.cos(angle), dz = Math.sin(angle);
            double alignment = continuing ? ux * dx + uz * dz : 0;
            double gain = threats.openingGain(x, z, x + dx * 2, z + dz * 2);
            if (gain < 0 || continuing && alignment < -.5) continue;
            for (int length : LENGTHS) {
                var cell = from.offset((int)Math.round(dx * length), 0, (int)Math.round(dz * length));
                if (!ExecutionBounds.contains(home, cell)) continue;
                // Keep a margin for a moving pursuer and for Baritone's arrival radius.
                double buffer = Double.POSITIVE_INFINITY;
                for (var m : threats.observations()) {
                    if (!m.hasLineOfSight()) continue;
                    buffer = Math.min(buffer, Math.hypot(cell.getX() + .5 - m.x(), cell.getZ() + .5 - m.z()));
                }
                if (buffer < 12) continue;
                double direction = flanking ? -Math.abs(alignment - .4) * 7 + gain
                        : gain * 4 + alignment * 4;
                // On renewed contact, opening at an angle clears the return
                // corridor. Keep some positive gain even against a lone straggler.
                if (sidestep) direction = 8 - Math.abs(gain - 1.45) * 7;
                // Gain enough room for a task handoff. Shorter options are
                // still considered where the terrain or mission radius binds.
                double range = flanking ? -Math.abs(length - 18) * .2 : (length - 12) * .20;
                double outward = home == null ? 0 : Math.max(0,
                        Math.hypot(cell.getX() - home.getX(), cell.getZ() - home.getZ()) - 48);
                options.add(new Option(cell, direction + range - outward * .30));
            }
        }
        options.sort(Comparator.comparingDouble(Option::score).reversed());
        for (int i = 0; i < Math.min(PROBES, options.size()); i++) {
            var accepted = verify.apply(options.get(i).column);
            if (accepted != null) return accepted;
        }
        return null;
    }
}
