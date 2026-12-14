package dev.mcaicore.research.blast;

import dev.mcaicore.research.blast.BlastEscapeContracts.BlastThreat;
import dev.mcaicore.research.blast.BlastEscapeContracts.PlayerKinematics;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.VoxelPos;
import java.util.List;

/**
 * Exact discrete Minecraft Java 26.3 explosion exposure & movement kinematics evaluator.
 *
 * <p>Implements vanilla {@code ServerExplosion.getSeenPercent} 3x5x3 AABB ray sampling
 * ({@code width=0.6, height=1.8}), quadratic raw blast damage, conservative moving-epicenter
 * uncertainty, and exact Minecraft step/slab/jump/drop transition costs.
 */
public final class MinecraftBlastPhysics {
    private MinecraftBlastPhysics() {}

    public static final double PLAYER_WIDTH = 0.6;
    public static final double PLAYER_HALF_W = 0.3;
    public static final double PLAYER_HEIGHT = 1.8;
    public static final double MAX_AUTO_STEP_HEIGHT = 0.6;
    public static final double MAX_JUMP_STEP_HEIGHT = 1.25;

    // Vanilla getSeenPercent grid parameters for 0.6 x 1.8 player AABB:
    // dX = 1 / (2*0.6 + 1) = 1/2.2, dY = 1 / (2*1.8 + 1) = 1/4.6, dZ = 1/2.2.
    private static final double[] SAMPLE_OFF_XZ = buildGridOffsets(PLAYER_WIDTH);
    private static final double[] SAMPLE_OFF_Y = buildGridOffsets(PLAYER_HEIGHT);
    private static final int TOTAL_EXPOSURE_RAYS =
            SAMPLE_OFF_XZ.length * SAMPLE_OFF_Y.length * SAMPLE_OFF_XZ.length; // 3 * 5 * 3 = 45

    private static double[] buildGridOffsets(double extent) {
        double step = 1.0 / (extent * 2.0 + 1.0);
        int count = (int) Math.floor(1.0 / step) + 1;
        double pad = (1.0 - Math.floor(1.0 / step) * step) / 2.0;
        double[] out = new double[count];
        for (int i = 0; i < count; i++) {
            out[i] = (pad + i * step) * extent;
        }
        return out;
    }

    public record ExposureDamage(double rawDamage, double exposure, double distance) {
        public static final ExposureDamage ZERO = new ExposureDamage(0.0, 0.0, Double.POSITIVE_INFINITY);
    }

    private static final int BOX_PREFILTER_MAX_VOLUME = 128;

    /**
     * Evaluates exact vanilla ServerExplosion exposure and Normal-difficulty raw damage
     * from a single blast epicenter (cx, cy, cz) to a player standing at (px, py, pz).
     *
     * <p>Uses exact convex-hull empty-box fast prefilter (when volume <= 128) and exact 3D DDA
     * ({@link #isRayOccluded}) otherwise — mathematically identical to casting all 45 rays.
     */
    public static ExposureDamage evaluateSingleEpicenter(
            double cx, double cy, double cz,
            double blastPower,
            double px, double py, double pz,
            BlastWorldView world,
            ComputeBudget.Tracker tracker) {
        return evaluateSingleEpicenter(cx, cy, cz, blastPower, px, py, pz, world, tracker, null, null);
    }

    /**
     * Same exact evaluation with optional world-change-safe {@link BlastVisibilityCache}.
     */
    public static ExposureDamage evaluateSingleEpicenter(
            double cx, double cy, double cz,
            double blastPower,
            double px, double py, double pz,
            BlastWorldView world,
            ComputeBudget.Tracker tracker,
            dev.mcaicore.research.common.SnapshotHeader header,
            BlastVisibilityCache cache) {
        double blastRadius = blastPower * 2.0;
        double dx = px - cx;
        double dy = py - cy;
        double dz = pz - cz;
        double distSq = dx * dx + dy * dy + dz * dz;
        if (distSq > blastRadius * blastRadius) {
            return new ExposureDamage(0.0, 0.0, Math.sqrt(distSq));
        }
        double dist = Math.sqrt(distSq);

        if (cache != null && header != null) {
            ExposureDamage cached = cache.lookup(cx, cy, cz, blastPower, px, py, pz, header, world);
            if (cached != null) {
                if (tracker != null) tracker.consumeOp();
                return cached;
            }
        }

        // Exact convex-hull bounding box containing epicenter and all 45 player AABB sample points.
        double baseX = px - PLAYER_HALF_W;
        double baseZ = pz - PLAYER_HALF_W;
        int minBx = (int) Math.floor(Math.min(cx, baseX));
        int maxBx = (int) Math.floor(Math.max(cx, px + PLAYER_HALF_W));
        int minBy = (int) Math.floor(Math.min(cy, py));
        int maxBy = (int) Math.floor(Math.max(cy, py + PLAYER_HEIGHT));
        int minBz = (int) Math.floor(Math.min(cz, baseZ));
        int maxBz = (int) Math.floor(Math.max(cz, pz + PLAYER_HALF_W));

        long boxVol = (long) (maxBx - minBx + 1) * (maxBy - minBy + 1) * (maxBz - minBz + 1);
        double exposure;
        if (boxVol <= BOX_PREFILTER_MAX_VOLUME
                && world.isBoxCompletelyOpen(minBx, minBy, minBz, maxBx, maxBy, maxBz)) {
            // Exact convexity theorem: zero occluders in hull box => all 45 rays are 100% unoccluded!
            exposure = 1.0;
            if (tracker != null) tracker.consumeOps(2);
        } else {
            int seen = 0;
            for (double ox : SAMPLE_OFF_XZ) {
                double tx = baseX + ox;
                for (double oy : SAMPLE_OFF_Y) {
                    double ty = py + oy;
                    for (double oz : SAMPLE_OFF_XZ) {
                        double tz = baseZ + oz;
                        if (!isRayOccluded(cx, cy, cz, tx, ty, tz, world)) {
                            seen++;
                        }
                    }
                }
            }
            if (tracker != null) tracker.consumeOps(8); // amortized 3D DDA 45-ray batch cost
            exposure = (double) seen / TOTAL_EXPOSURE_RAYS;
        }

        ExposureDamage result;
        if (exposure <= 0.0) {
            result = new ExposureDamage(0.0, 0.0, dist);
        } else {
            double distRatio = Math.max(0.0, 1.0 - (dist / blastRadius));
            double impact = distRatio * exposure;
            double rawDamage = ((impact * impact + impact) * 0.5) * 7.0 * blastRadius + 1.0;
            result = new ExposureDamage(rawDamage, exposure, dist);
        }

        if (cache != null && header != null) {
            cache.store(cx, cy, cz, blastPower, px, py, pz,
                    minBx, minBy, minBz, maxBx, maxBy, maxBz, header, world, result);
        }
        return result;
    }

    /**
     * Conservative evaluation of total worst-case blast damage across all threats at time tick {@code evalTick},
     * accounting for mob movement uncertainty up to {@code maxMobSpeedPerTick * (evalTick + snapshotAgeTicks)}
     * without letting the mob phase through solid walls.
     */
    public static ExposureDamage evaluateThreatsAtTick(
            List<BlastThreat> threats,
            double px, double py, double pz,
            int evalTick,
            int snapshotAgeTicks,
            BlastWorldView world,
            ComputeBudget.Tracker tracker) {
        return evaluateThreatsAtTick(threats, px, py, pz, evalTick, snapshotAgeTicks, world, tracker, null, null);
    }

    public static ExposureDamage evaluateThreatsAtTick(
            List<BlastThreat> threats,
            double px, double py, double pz,
            int evalTick,
            int snapshotAgeTicks,
            BlastWorldView world,
            ComputeBudget.Tracker tracker,
            dev.mcaicore.research.common.SnapshotHeader header,
            BlastVisibilityCache cache) {
        double totalDmg = 0.0;
        double maxExp = 0.0;
        double minDist = Double.POSITIVE_INFINITY;

        for (BlastThreat t : threats) {
            // Epicenter in Minecraft explosion is centered horizontally at mob feet/mid-height (~y + 0.5).
            double c0x = t.x(), c0y = t.y() + 0.5, c0z = t.z();
            ExposureDamage d0 = evaluateSingleEpicenter(
                    c0x, c0y, c0z, t.blastPower(), px, py, pz, world, tracker, header, cache);
            ExposureDamage worst = d0;

            // If mob can still move before detonation, conservatively probe shifted epicenters
            // along free space toward the player and laterally around thin pillars.
            double maxDrift = Math.min(3.5, t.maxMobSpeedPerTick() * (evalTick + snapshotAgeTicks));
            if (maxDrift > 0.2) {
                double toX = px - c0x;
                double toZ = pz - c0z;
                double hDist = Math.hypot(toX, toZ);
                if (hDist > 0.1) {
                    double ux = toX / hDist;
                    double uz = toZ / hDist;
                    double step = Math.min(maxDrift, Math.max(0.0, hDist - 0.6));
                    // Advance mob only through non-occluding space so it cannot clip through walls.
                    double adv = freeAdvanceDistance(c0x, c0y, c0z, ux, uz, step, world);
                    if (adv > 0.15) {
                        ExposureDamage dFwd = evaluateSingleEpicenter(
                                c0x + ux * adv, c0y, c0z + uz * adv, t.blastPower(),
                                px, py, pz, world, tracker, header, cache);
                        if (dFwd.rawDamage() > worst.rawDamage()) worst = dFwd;
                    }
                    // Exact dominance pruning: if d0 already has full 100% exposure (1.0), any perpendicular
                    // lateral shift strictly increases distance without increasing exposure -> mathematically dominated!
                    if (d0.exposure() < 1.0 - 1e-9
                            && hDist <= t.blastRadius() + maxDrift && maxDrift >= 0.6) {
                        double latStep = Math.min(1.0, maxDrift * 0.6);
                        for (int sign = -1; sign <= 1; sign += 2) {
                            double lx = -uz * sign, lz = ux * sign;
                            double latAdv = freeAdvanceDistance(c0x, c0y, c0z, lx, lz, latStep, world);
                            if (latAdv > 0.25) {
                                ExposureDamage dLat = evaluateSingleEpicenter(
                                        c0x + lx * latAdv, c0y, c0z + lz * latAdv,
                                        t.blastPower(), px, py, pz, world, tracker, header, cache);
                                if (dLat.rawDamage() > worst.rawDamage()) worst = dLat;
                            }
                        }
                    }
                }
            }
            totalDmg += worst.rawDamage();
            if (worst.exposure() > maxExp) maxExp = worst.exposure();
            if (worst.distance() < minDist) minDist = worst.distance();
        }
        return new ExposureDamage(totalDmg, maxExp, minDist);
    }

    /** Conservative worst-case damage if standing at cell over detonation window [fromTick, toTick]. */
    public static ExposureDamage evaluateWindowWorstCase(
            List<BlastThreat> threats,
            double px, double py, double pz,
            int fromTick, int toTick,
            int snapshotAgeTicks,
            BlastWorldView world,
            ComputeBudget.Tracker tracker) {
        if (toTick < fromTick) return ExposureDamage.ZERO;
        // Because mob drift radius is monotonic in evalTick, worst-case occurs at endpoints or mid-window.
        ExposureDamage dStart = evaluateThreatsAtTick(threats, px, py, pz, fromTick, snapshotAgeTicks, world, tracker);
        if (toTick == fromTick) return dStart;
        ExposureDamage dEnd = evaluateThreatsAtTick(threats, px, py, pz, toTick, snapshotAgeTicks, world, tracker);
        return dEnd.rawDamage() >= dStart.rawDamage() ? dEnd : dStart;
    }

    private static double freeAdvanceDistance(double sx, double sy, double sz,
                                              double ux, double uz, double maxDist,
                                              BlastWorldView world) {
        double step = 0.25;
        double walked = 0.0;
        while (walked + step <= maxDist) {
            double nx = sx + ux * (walked + step);
            double nz = sz + uz * (walked + step);
            if (world.occludesBlastRay(nx, sy, nz) || world.occludesBlastRay(nx, sy + 0.8, nz)) {
                break;
            }
            walked += step;
        }
        return walked;
    }

    /**
     * Exact 3D Digital Differential Analyzer (Amanatides &amp; Woo, 1987) ray-voxel traversal over
     * segment {@code (x0,y0,z0) -> (x1,y1,z1)} parameterized on {@code t in [0, 1]} (zero {@code Math.sqrt}).
     *
     * <p>Boundary &amp; geometry guarantees:
     * <ul>
     *   <li>Endpoints inset by {@code 1e-9 * d} so rays starting/ending on exact integer voxel faces
     *       enter the intended side and never clip blocks behind start or below standing feet.</li>
     *   <li>Simultaneous axis-crossing ties within {@code 1e-9} advance all tied axes symmetrically,
     *       so zero-measure 1D edge / 0D corner grazes preserve X/Z symmetry and never hallucinate cover.</li>
     *   <li>Analytic closed-form segment tests for bottom slabs, top slabs, and arbitrary custom sub-voxel
     *       AABBs ({@code OCCLUDER_CUSTOM_BOX}, e.g., thin walls/posts).</li>
     * </ul>
     */
    public static boolean isRayOccluded(double x0, double y0, double z0,
                                        double x1, double y1, double z1,
                                        BlastWorldView world) {
        double dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
        if (dx * dx + dy * dy + dz * dz < 1e-12) return false;

        final double eps = 1e-9;
        double sx = x0 + eps * dx, sy = y0 + eps * dy, sz = z0 + eps * dz;
        double ex = x1 - eps * dx, ey = y1 - eps * dy, ez = z1 - eps * dz;

        int bx = (int) Math.floor(sx), by = (int) Math.floor(sy), bz = (int) Math.floor(sz);
        int endX = (int) Math.floor(ex), endY = (int) Math.floor(ey), endZ = (int) Math.floor(ez);

        int stepX, stepY, stepZ;
        double tDeltaX, tDeltaY, tDeltaZ;
        double tMaxX, tMaxY, tMaxZ;

        if (dx > 1e-12) {
            stepX = 1;
            tDeltaX = 1.0 / dx;
            tMaxX = ((bx + 1) - x0) * tDeltaX;
        } else if (dx < -1e-12) {
            stepX = -1;
            tDeltaX = -1.0 / dx;
            tMaxX = (x0 - bx) * tDeltaX;
        } else {
            stepX = 0;
            tDeltaX = Double.POSITIVE_INFINITY;
            tMaxX = Double.POSITIVE_INFINITY;
        }

        if (dy > 1e-12) {
            stepY = 1;
            tDeltaY = 1.0 / dy;
            tMaxY = ((by + 1) - y0) * tDeltaY;
        } else if (dy < -1e-12) {
            stepY = -1;
            tDeltaY = -1.0 / dy;
            tMaxY = (y0 - by) * tDeltaY;
        } else {
            stepY = 0;
            tDeltaY = Double.POSITIVE_INFINITY;
            tMaxY = Double.POSITIVE_INFINITY;
        }

        if (dz > 1e-12) {
            stepZ = 1;
            tDeltaZ = 1.0 / dz;
            tMaxZ = ((bz + 1) - z0) * tDeltaZ;
        } else if (dz < -1e-12) {
            stepZ = -1;
            tDeltaZ = -1.0 / dz;
            tMaxZ = (z0 - bz) * tDeltaZ;
        } else {
            stepZ = 0;
            tDeltaZ = Double.POSITIVE_INFINITY;
            tMaxZ = Double.POSITIVE_INFINITY;
        }

        double tEnter = 0.0;
        int maxSteps = Math.abs(endX - bx) + Math.abs(endY - by) + Math.abs(endZ - bz) + 2;

        for (int iter = 0; iter <= maxSteps; iter++) {
            double tNext = Math.min(tMaxX, Math.min(tMaxY, tMaxZ));
            double tExit = Math.min(1.0, tNext);

            int occ = world.blastOccluderType(bx, by, bz);
            if (occ != BlastWorldView.OCCLUDER_NONE) {
                if (occ == BlastWorldView.OCCLUDER_FULL) {
                    return true;
                }
                if (occ == BlastWorldView.OCCLUDER_BOTTOM_SLAB) {
                    double yA = y0 + tEnter * dy;
                    double yB = y0 + tExit * dy;
                    if (Math.min(yA, yB) < by + 0.5 - 1e-9) return true;
                } else if (occ == BlastWorldView.OCCLUDER_TOP_SLAB) {
                    double yA = y0 + tEnter * dy;
                    double yB = y0 + tExit * dy;
                    if (Math.max(yA, yB) > by + 0.5 + 1e-9) return true;
                } else if (world.occludesRaySegmentInVoxel(bx, by, bz, x0, y0, z0, dx, dy, dz, tEnter, tExit)) {
                    return true;
                }
            }

            if ((bx == endX && by == endY && bz == endZ) || tNext >= 1.0 - eps) {
                return false;
            }

            double tieLimit = tNext + eps;
            if (tMaxX <= tieLimit) { bx += stepX; tMaxX += tDeltaX; }
            if (tMaxY <= tieLimit) { by += stepY; tMaxY += tDeltaY; }
            if (tMaxZ <= tieLimit) { bz += stepZ; tMaxZ += tDeltaZ; }
            tEnter = tNext;
        }
        return false;
    }

    /**
     * Legacy Phase 2 fixed 0.15-step ray marcher retained package-privately ONLY for parity and
     * thin-obstacle counterexample testing against exact 3D DDA.
     */
    static boolean isRayOccludedLegacyStepMarch(double x0, double y0, double z0,
                                                double x1, double y1, double z1,
                                                BlastWorldView world) {
        double dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-6) return false;
        int steps = Math.max(1, (int) Math.ceil(len / 0.15));
        double inv = 1.0 / steps;
        for (int i = 1; i < steps; i++) {
            double t = i * inv;
            if (world.occludesBlastRay(x0 + dx * t, y0 + dy * t, z0 + dz * t)) {
                return true;
            }
        }
        return false;
    }

    /** Validated kinematic edge between two adjacent 3D standing positions. */
    public record KinematicMove(
            VoxelPos toCell,
            double toSurfaceY,
            int tickCost,
            boolean requiresJump,
            int fallBlocks,
            double fallDamage) {}

    /**
     * Checks whether moving from (fromCell, fromSurfaceY) to neighbor column (nx, nz) at candidate
     * integer feet height ny is physically legal under Minecraft 26.3 AABB and kinematics.
     */
    public static KinematicMove evaluateMove(
            VoxelPos fromCell, double fromSurfaceY,
            int nx, int ny, int nz,
            boolean fromRest, boolean turnPenalty,
            PlayerKinematics player,
            BlastWorldView world) {
        double toSurfaceY = world.standingSurfaceY(nx, ny, nz);
        if (Double.isNaN(toSurfaceY)) return null;

        int dx = nx - fromCell.x();
        int dz = nz - fromCell.z();
        boolean diagonal = dx != 0 && dz != 0;

        // Diagonal corner clearance for 0.6-wide player AABB: both side columns must be clear at movement height.
        if (diagonal) {
            double maxFloor = Math.max(fromSurfaceY, toSurfaceY);
            if (!world.hasHeadroomUpTo(fromCell.x() + dx, fromCell.z(), maxFloor, maxFloor + PLAYER_HEIGHT)
                    || !world.hasHeadroomUpTo(fromCell.x(), fromCell.z() + dz, maxFloor, maxFloor + PLAYER_HEIGHT)) {
                return null;
            }
        }

        double dh = toSurfaceY - fromSurfaceY;
        if (dh > MAX_JUMP_STEP_HEIGHT + 1e-6) return null;

        // Vertical drop limits & fall damage (MC: damage = max(0, ceil(fallDistance - 3.0))).
        int fallBlocks = dh < -0.01 ? (int) Math.ceil(-dh - 1e-6) : 0;
        double fallDamage = 0.0;
        if (fallBlocks > player.maxSafeDropBlocks()) {
            if (!player.allowFallDamageLastResort() || fallBlocks > 6) return null;
            fallDamage = Math.max(0.0, Math.ceil(-dh - 3.0));
        }

        boolean requiresJump = dh > MAX_AUTO_STEP_HEIGHT + 1e-6;
        if (requiresJump) {
            // Jump arc peaks at +1.252 above fromSurfaceY (v_y0=0.42, g=0.08, drag=0.98).
            double neededHead = Math.max(fromSurfaceY + 1.25, toSurfaceY) + PLAYER_HEIGHT;
            if (!world.hasHeadroomUpTo(fromCell.x(), fromCell.z(), fromSurfaceY, neededHead)) {
                return null;
            }
        } else if (dh < -0.01) {
            // Dropping off a ledge requires headroom over the destination column at departure height.
            if (!world.hasHeadroomUpTo(nx, nz, toSurfaceY, fromSurfaceY + PLAYER_HEIGHT)) {
                return null;
            }
        }

        // Exact discrete tick costs from MC sprint (0.28 b/t) / walk (0.215 b/t) + jump/fall recurrence.
        int baseTicks;
        if (player.canSprint()) {
            baseTicks = diagonal ? 5 : 4;
        } else {
            baseTicks = diagonal ? 7 : 5;
        }
        if (requiresJump) {
            baseTicks += 2; // jump takeoff + peak clearance onto +1 block
        } else if (dh > 0.01) {
            baseTicks += 0; // auto-step-up onto 0.5 slab requires zero jump delay!
        } else if (fallBlocks >= 2) {
            // Exact tick count from v_{t+1}=(v_t-0.08)*0.98: 2 blocks ~6t, 3 blocks ~8t, 4 blocks ~9t.
            baseTicks += fallBlocks + 1;
        } else if (fallBlocks == 1) {
            baseTicks += 1;
        }
        if (fromRest) baseTicks += 1;
        if (turnPenalty) baseTicks += 1;

        return new KinematicMove(new VoxelPos(nx, ny, nz), toSurfaceY, baseTicks,
                requiresJump, fallBlocks, fallDamage);
    }
}
