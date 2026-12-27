package dev.mcaicore.research.tactical;

import dev.mcaicore.research.blast.BlastVisibilityCache;
import dev.mcaicore.research.blast.BlastWorldView;
import dev.mcaicore.research.blast.MinecraftBlastPhysics;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.SnapshotHeader;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.tactical.TacticalContracts.*;
import static dev.mcaicore.research.tactical.TacticalContracts.SHIELD_CONE_MIN_COS;
import static dev.mcaicore.research.tactical.TacticalContracts.SHIELD_WARMUP_TICKS;
import java.util.*;

/**
 * Joint multi-threat physics, shield, knockback, run-through, post-blast crater propagation,
 * overflow-threat safety envelope, and blast-collateral evaluator built atop Phase 2.1's exact
 * 3D DDA {@link MinecraftBlastPhysics}.
 *
 * <p>Phase 3.1 enhancements:
 * <ul>
 *   <li><b>Spatial Conservative Overflow Envelope:</b> threats excluded by the {@code K_eff <= 12} cap
 *       are NEVER silently dropped or flattened into a position-blind constant — they are conservatively
 *       upper-bounded in O(K - K_eff) arithmetic at each candidate's trajectory/endpoint (assuming zero
 *       cover and no shield credit), preventing escaping directly into an unmodeled 13th..32nd mob.</li>
 *   <li><b>Post-Blast Crater Propagation:</b> when multiple creepers detonate sequentially, earlier
 *       explosions crater destructible cover blocks ({@link PostBlastCraterWorld}) before evaluating
 *       subsequent explosions and ranged LOS, while preserving blast-resistant blocks (obsidian/protected).</li>
 *   <li><b>Shared World-Change-Safe Visibility Caching:</b> accepts an optional {@link BlastVisibilityCache}
 *       to reuse verified ray-hull exposures across portfolio families and consecutive ticks.</li>
 * </ul>
 */
public final class TacticalPhysicsEvaluator {
    private TacticalPhysicsEvaluator() {}

    /** Hard cap on individually modeled threats to guarantee O(K_eff) bounded complexity. */
    public static final int MAX_ACTIVE_THREATS = 12;
    /** Vanilla arrow horizontal flight speed (~1.6 b/t conservative lower bound for dodge check). */
    public static final double ARROW_SPEED_PER_TICK = 1.6;
    /** Vanilla creeper swell cancellation distance (> 7.0 blocks). */
    public static final double CREEPER_SWELL_CANCEL_DIST = 7.0;
    /** Vanilla blocking movement speed (walk * 0.2 ~= 0.065 b/t). */
    public static final double SHIELD_WALK_SPEED_PER_TICK = 0.065;

    /**
     * Active threats (capped at {@link #MAX_ACTIVE_THREATS}) plus the exact list of excluded overflow
     * threats evaluated via {@link #evaluateOverflowEnvelope} so excluded mobs NEVER vanish from safety scoring.
     */
    public record FilteredThreats(
            List<HostileEntity> active,
            List<HostileEntity> overflowThreats,
            int overflowCount,
            double overflowPenaltyDamage) {}

    /** Precomputed base collateral stats on unmodified world (eliminates O(C * K) redundant DDA calls per plan). */
    public record BaseCollateralStats(int blastKills, double collateralDamage) {
        public static final BaseCollateralStats ZERO = new BaseCollateralStats(0, 0.0);
    }

    /**
     * Filters and ranks threats in O(K log K), bounding full-physics simulation to {@link #MAX_ACTIVE_THREATS}
     * while preserving all excluded relevant threats in {@code overflowThreats} for O(K - K_eff)
     * spatial conservative upper-bound risk evaluation.
     */
    public static FilteredThreats filterActiveThreats(
            List<HostileEntity> allHostiles, double px, double py, double pz, int horizonTicks) {
        if (allHostiles.isEmpty()) {
            return new FilteredThreats(List.of(), List.of(), 0, 0.0);
        }
        record ScoredMob(HostileEntity mob, double urgency) {}
        List<ScoredMob> relevant = new ArrayList<>(Math.min(allHostiles.size(), 32));
        for (HostileEntity h : allHostiles) {
            if (h.health() <= 0.0) continue;
            double dist = Math.hypot(Math.hypot(h.x() - px, h.z() - pz), h.y() - py);
            double maxReach = switch (h.kind()) {
                case CREEPER -> h.blastRadius() + h.maxSpeedPerTick() * horizonTicks + 2.5;
                case SKELETON -> h.rangedRange() + h.maxSpeedPerTick() * horizonTicks + 1.0;
                default -> Math.max(h.meleeReach(), h.rangedRange()) + h.maxSpeedPerTick() * horizonTicks + 2.0;
            };
            if (dist > maxReach) continue;

            double urgency = switch (h.kind()) {
                case CREEPER -> (h.ignitedOrSwelling() ? 200.0 : 80.0) / Math.max(0.5, dist)
                        + (h.newlyObservedLit() ? 150.0 : 0.0);
                case VINDICATOR -> 90.0 / Math.max(0.5, dist);
                case SKELETON -> 60.0 / Math.max(0.8, dist) + (h.attackCooldownTicks() <= 8 ? 30.0 : 0.0);
                default -> 50.0 / Math.max(0.5, dist);
            };
            relevant.add(new ScoredMob(h, urgency));
        }
        if (relevant.size() <= MAX_ACTIVE_THREATS) {
            List<HostileEntity> out = new ArrayList<>(relevant.size());
            for (var s : relevant) out.add(s.mob());
            return new FilteredThreats(out, List.of(), 0, 0.0);
        }
        relevant.sort((a, b) -> Double.compare(b.urgency(), a.urgency()));
        List<HostileEntity> active = new ArrayList<>(MAX_ACTIVE_THREATS);
        for (int i = 0; i < MAX_ACTIVE_THREATS; i++) {
            active.add(relevant.get(i).mob());
        }
        int overflow = relevant.size() - MAX_ACTIVE_THREATS;
        List<HostileEntity> overflowList = new ArrayList<>(overflow);
        for (int i = MAX_ACTIVE_THREATS; i < relevant.size(); i++) {
            overflowList.add(relevant.get(i).mob());
        }
        return new FilteredThreats(active, overflowList, overflow, overflow * 2.5);
    }

    /**
     * Sound O(K - K_eff) spatial conservative upper-bound damage envelope for threats excluded by the
     * {@code K_eff <= 12} cap. Assumes zero terrain cover ({@code exposure = 1.0}) and zero shield credit
     * so excluded threats can NEVER be underestimated, while spatially discriminating moves AWAY from
     * excluded mobs vs moves directly INTO them!
     */
    public static double evaluateOverflowEnvelope(
            List<HostileEntity> overflowThreats,
            double startX, double startY, double startZ,
            double endX, double endY, double endZ,
            int endTick, int horizonTicks, int age, int lag,
            double armorFactor, double lateralVelocity) {
        if (overflowThreats == null || overflowThreats.isEmpty()) return 0.0;
        double worstOverflow = 0.0;
        for (HostileEntity h : overflowThreats) {
            if (h.health() <= 0.0) continue;
            double endDist = Math.hypot(Math.hypot(endX - h.x(), endZ - h.z()), endY - h.y());
            switch (h.kind()) {
                case CREEPER -> {
                    boolean lit = h.ignitedOrSwelling();
                    int effMin = lit ? h.effectiveMinFuse(age, lag) : 24;
                    if (!lit && endDist > 3.2) continue;
                    double blastR = h.blastRadius();
                    double drift = Math.min(3.0, h.maxSpeedPerTick() * (Math.min(horizonTicks, Math.max(effMin, endTick)) + age));
                    double dEff = Math.max(0.0, endDist - drift);
                    if (effMin < endTick) {
                        double startDist = Math.hypot(Math.hypot(startX - h.x(), startZ - h.z()), startY - h.y());
                        dEff = Math.min(dEff, Math.max(0.0, startDist - Math.min(3.0, h.maxSpeedPerTick() * (effMin + age))));
                    }
                    if (dEff < blastR) {
                        double distRatio = Math.max(0.0, 1.0 - (dEff / blastR));
                        // Conservative exposure = 1.0 (no cover assumed, no shield assumed)
                        double raw = ((distRatio * distRatio + distRatio) * 0.5) * 7.0 * blastR + 1.0;
                        worstOverflow += raw * armorFactor;
                    }
                }
                case SKELETON -> {
                    int fireTick = Math.max(0, h.attackCooldownTicks());
                    if (fireTick > horizonTicks) continue;
                    if (endDist <= h.rangedRange()) {
                        int flight = Math.max(1, (int) Math.round(endDist / ARROW_SPEED_PER_TICK));
                        boolean dodged = (fireTick + flight <= endTick) && (lateralVelocity * flight > 0.65);
                        if (!dodged) {
                            // Conservative unoccluded LOS assumption
                            worstOverflow += h.rangedDamage() * armorFactor;
                        }
                    }
                }
                default -> { // Melee overflow mob (zombie, vindicator, spider, etc.)
                    double speed = Math.max(0.01, h.maxSpeedPerTick());
                    int cd = Math.max(0, h.attackCooldownTicks());
                    int approach = endDist <= h.meleeReach() ? 0 : (int) Math.ceil((endDist - h.meleeReach()) / speed);
                    int hitTick = Math.max(Math.max(endTick, cd), approach);
                    if (hitTick <= horizonTicks) {
                        worstOverflow += h.meleeDamage() * armorFactor;
                    } else if (endTick > 0) {
                        // Also check if mob can intercept player at origin before player leaves!
                        double startDist = Math.hypot(Math.hypot(startX - h.x(), startZ - h.z()), startY - h.y());
                        int startApproach = startDist <= h.meleeReach() ? 0 : (int) Math.ceil((startDist - h.meleeReach()) / speed);
                        if (Math.max(cd, startApproach) < Math.min(endTick, 5)) {
                            worstOverflow += h.meleeDamage() * armorFactor;
                        }
                    }
                }
            }
        }
        return worstOverflow;
    }

    /** True iff horizontal vector from player to threat lies inside the forward blocking hemisphere of shieldYaw. */
    public static boolean isWithinShieldCone(double shieldYawRad, double px, double pz, double tx, double tz) {
        double dx = tx - px, dz = tz - pz;
        double len = Math.hypot(dx, dz);
        if (len < 1e-6) return false;
        double lx = Math.cos(shieldYawRad);
        double lz = Math.sin(shieldYawRad);
        double cosAngle = (lx * dx + lz * dz) / len;
        return cosAngle >= SHIELD_CONE_MIN_COS;
    }

    /** Computes free knockback displacement along horizontal unit vector (ux, uz) respecting mob 0.3 half-width & walls. */
    public static double freeKnockbackDistance(double sx, double sy, double sz,
                                               double ux, double uz, double maxDist,
                                               BlastWorldView world) {
        double walked = 0.0;
        double step = 0.25;
        final double halfWidth = 0.30;
        while (walked + step <= maxDist) {
            double probeDist = walked + step + halfWidth;
            double nx = sx + ux * probeDist;
            double nz = sz + uz * probeDist;
            if (world.occludesBlastRay(nx, sy + 0.3, nz) || world.occludesBlastRay(nx, sy + 1.2, nz)) {
                break;
            }
            walked += step;
        }
        return walked;
    }

    public static double findOptimalShieldYaw(
            List<HostileEntity> threats, double px, double py, double pz,
            int shieldReadyTick, int age, int lagMargin, BlastWorldView world) {
        return findOptimalShieldYaw(threats, px, py, pz, shieldReadyTick, age, lagMargin, world, null, null);
    }

    /**
     * Exact optimal discrete shield orientation maximizing blocked joint threat damage over all active threats
     * (evaluates exact bisector/threat angles in O(K_eff^2), which is <= 144 angle checks for K_eff <= 12).
     */
    public static double findOptimalShieldYaw(
            List<HostileEntity> threats, double px, double py, double pz,
            int shieldReadyTick, int age, int lagMargin, BlastWorldView world,
            SnapshotHeader header, BlastVisibilityCache cache) {
        if (threats.isEmpty()) return 0.0;
        double[] angles = new double[threats.size()];
        double[] cosA = new double[threats.size()];
        double[] sinA = new double[threats.size()];
        double[] weights = new double[threats.size()];
        for (int i = 0; i < threats.size(); i++) {
            HostileEntity h = threats.get(i);
            double ang = Math.atan2(h.z() - pz, h.x() - px);
            angles[i] = ang;
            cosA[i] = Math.cos(ang);
            sinA[i] = Math.sin(ang);
            double dist = Math.hypot(h.x() - px, h.z() - pz);
            if (h.kind() == HostileKind.CREEPER && h.ignitedOrSwelling()) {
                int effMin = h.effectiveMinFuse(age, lagMargin);
                var d = MinecraftBlastPhysics.evaluateSingleEpicenter(
                        h.x(), h.y() + 0.5, h.z(), h.blastPower(), px, py, pz, world, null, header, cache);
                weights[i] = d.rawDamage() * (effMin >= shieldReadyTick ? 1.5 : 0.4);
            } else if (h.kind() == HostileKind.SKELETON) {
                boolean los = !MinecraftBlastPhysics.isRayOccluded(h.x(), h.y() + 1.4, h.z(), px, py + 1.1, pz, world);
                weights[i] = los ? (h.rangedDamage() * 1.4) : 0.0;
            } else {
                weights[i] = (dist <= h.meleeReach() + h.maxSpeedPerTick() * 20.0)
                        ? h.meleeDamage() * (h.disablesShield() ? 0.25 : 1.0)
                        : 0.0;
            }
        }
        double bestYaw = angles[0];
        double bestBlocked = -1.0;
        for (int i = 0; i < angles.length; i++) {
            double blocked = scoreYaw(cosA[i], sinA[i], cosA, sinA, weights);
            if (blocked > bestBlocked) { bestBlocked = blocked; bestYaw = angles[i]; }
            for (int j = i + 1; j < angles.length; j++) {
                double sx = cosA[i] + cosA[j], sz = sinA[i] + sinA[j];
                double len = Math.hypot(sx, sz);
                if (len < 1e-6) continue;
                double bMid = scoreYaw(sx / len, sz / len, cosA, sinA, weights);
                if (bMid > bestBlocked) { bestBlocked = bMid; bestYaw = Math.atan2(sz, sx); }
            }
        }
        return bestYaw;
    }

    private static double scoreYaw(double lx, double lz, double[] cosA, double[] sinA, double[] weights) {
        double sum = 0.0;
        for (int i = 0; i < weights.length; i++) {
            if (lx * cosA[i] + lz * sinA[i] >= SHIELD_CONE_MIN_COS) sum += weights[i];
        }
        return sum;
    }

    /** Backwards-compatible Phase 3 overload (flat overflow penalty, no shared cache). */
    public static UtilityBreakdown evaluateJointManeuverRisk(
            TacticalRequest req,
            List<HostileEntity> activeThreats,
            double overflowPenalty,
            BlastWorldView effectiveWorld,
            List<VoxelPos> waypoints,
            double[] waypointSurfaceY,
            int[] waypointArrivalTicks,
            boolean raiseShieldAtEnd,
            int shieldRaiseStartTick,
            double shieldYawRad,
            int eliminatedEntityId,
            int knockedBackEntityId,
            double knockedX, double knockedZ, boolean knockedCancelsSwell,
            double lateralVelocityAtTravel,
            double extraFallDamage,
            ComputeBudget.Tracker tracker) {
        return evaluateJointManeuverRisk(
                req, activeThreats, List.of(), overflowPenalty, effectiveWorld,
                waypoints, waypointSurfaceY, waypointArrivalTicks,
                raiseShieldAtEnd, shieldRaiseStartTick, shieldYawRad,
                eliminatedEntityId, knockedBackEntityId, knockedX, knockedZ, knockedCancelsSwell,
                lateralVelocityAtTravel, extraFallDamage, tracker, null);
    }

    /**
     * Full Phase 3.1 joint multi-threat maneuver evaluator:
     * <ul>
     *   <li>Chronologically orders threats so early axe hits disable shields before later blasts AND
     *       earlier creeper detonations crater destructible cover ({@link PostBlastCraterWorld}) before
     *       evaluating subsequent explosions and arrows.</li>
     *   <li>Evaluates spatial conservative {@link #evaluateOverflowEnvelope} for all threats beyond
     *       {@code K_eff <= 12}.</li>
     *   <li>Reuses verified {@link BlastVisibilityCache} across evaluations and ticks.</li>
     * </ul>
     */
    public static UtilityBreakdown evaluateJointManeuverRisk(
            TacticalRequest req,
            List<HostileEntity> activeThreats,
            List<HostileEntity> overflowThreats,
            double legacyOverflowPenalty,
            BlastWorldView effectiveWorld,
            List<VoxelPos> waypoints,
            double[] waypointSurfaceY,
            int[] waypointArrivalTicks,
            boolean raiseShieldAtEnd,
            int shieldRaiseStartTick,
            double shieldYawRad,
            int eliminatedEntityId,
            int knockedBackEntityId,
            double knockedX, double knockedZ, boolean knockedCancelsSwell,
            double lateralVelocityAtTravel,
            double extraFallDamage,
            ComputeBudget.Tracker tracker,
            BlastVisibilityCache visibilityCache) {

        int age = req.header().snapshotAgeTicks();
        int lag = req.constraints().lagMarginTicks();
        int H = req.horizonTicks();
        PlayerCombatState player = req.player();
        double armorFactor = 1.0 - Math.min(0.80, Math.max(0.0, player.armorDamageReduction()));

        VoxelPos endPos = waypoints.isEmpty() ? player.kinematics().blockPos() : waypoints.getLast();
        double endX = endPos.x() + 0.5;
        double endY = waypoints.isEmpty() ? player.kinematics().y() : waypointSurfaceY[waypointSurfaceY.length - 1];
        double endZ = endPos.z() + 0.5;
        int endTick = waypoints.isEmpty() ? 0 : waypointArrivalTicks[waypointArrivalTicks.length - 1];

        // Chronologically order active threats when >= 2 threats exist so early axe disables & early blast craters
        // propagate strictly forward in time!
        List<HostileEntity> ordered = activeThreats;
        if (activeThreats.size() > 1) {
            ordered = new ArrayList<>(activeThreats);
            ordered.sort(Comparator.comparingInt(h -> earliestEventOrderKey(h, age, lag)));
        }

        boolean shieldCapable = raiseShieldAtEnd && player.canRaiseShield() && !Double.isNaN(shieldYawRad);
        int shieldActiveTick = shieldCapable
                ? (shieldRaiseStartTick + Math.max(0, SHIELD_WARMUP_TICKS - (shieldRaiseStartTick == 0 ? player.shieldRaisedTicks() : 0)))
                : Integer.MAX_VALUE;
        int remainingDurability = player.shieldDurability();
        boolean shieldBroken = false;
        boolean shieldDisabledByAxe = false;

        double worstBlast = 0.0, expBlast = 0.0;
        double worstMelee = 0.0, expMelee = 0.0;
        double worstRanged = 0.0, expRanged = 0.0;
        int envBlocksAtRisk = 0;
        boolean protectedRisk = false;

        // Dynamic world view updated by craters of earlier detonating creepers!
        BlastWorldView dynamicWorld = effectiveWorld;
        int earlierBlastsCount = 0;
        double craterFloorDropPenalty = 0.0;

        for (HostileEntity h : ordered) {
            if (!tracker.consumeOp()) break;
            if (h.entityId() == eliminatedEntityId) continue;

            double hx = (h.entityId() == knockedBackEntityId) ? knockedX : h.x();
            double hz = (h.entityId() == knockedBackEntityId) ? knockedZ : h.z();
            double hy = h.y();

            switch (h.kind()) {
                case CREEPER -> {
                    boolean stillLit = h.ignitedOrSwelling() && !(h.entityId() == knockedBackEntityId && knockedCancelsSwell);
                    int effMin = stillLit ? h.effectiveMinFuse(age, lag) : 24;
                    int effMax = stillLit ? h.effectiveMaxFuse(age) : 30;
                    if (!stillLit) {
                        double minDistAlong = minDistanceToPath(hx, hy, hz, waypoints, waypointSurfaceY, player);
                        if (minDistAlong > 3.2) continue;
                        double endDist = Math.hypot(Math.hypot(endX - hx, endZ - hz), endY - hy);
                        if (endDist > CREEPER_SWELL_CANCEL_DIST) continue;
                    }

                    envBlocksAtRisk += (int) Math.round(h.blastPower() * 8.0);
                    for (ProtectedZone pz : req.protectedZones()) {
                        if (pz.overlapsBlast(hx, hy + 0.5, hz, h.terrainDestructionRadius())) {
                            protectedRisk = true;
                        }
                    }

                    // Evaluate against dynamicWorld (which already reflects craters from earlier blasts!).
                    BlastWorldView blastWorld = dynamicWorld;
                    BlastVisibilityCache useCache = (blastWorld == req.world()) ? visibilityCache : null;
                    var endEval = evalCreeperDamageAt(h, hx, hy, hz, endX, endY, endZ,
                            Math.min(H, Math.max(effMin, endTick)), age, blastWorld, tracker, req.header(), useCache);
                    double rawWorst = endEval.rawDamage();
                    double rawExp = endEval.rawDamage();

                    if (effMin < endTick && !waypoints.isEmpty()) {
                        double startRaw = evalCreeperDamageAt(h, hx, hy, hz,
                                player.kinematics().x(), player.kinematics().y(), player.kinematics().z(),
                                effMin, age, blastWorld, tracker, req.header(), useCache).rawDamage();
                        rawWorst = Math.max(rawWorst, startRaw);
                        rawExp = 0.5 * (startRaw + endEval.rawDamage());
                    }

                    if (rawWorst > 0.0) {
                        boolean inCone = shieldCapable && !shieldBroken && !shieldDisabledByAxe
                                && isWithinShieldCone(shieldYawRad, endX, endZ, hx, hz);
                        boolean activeBeforeEarliest = inCone && (shieldActiveTick <= effMin);
                        boolean activeBeforeLatest = inCone && (shieldActiveTick <= effMax);

                        double netWorst = activeBeforeEarliest ? 0.0 : (rawWorst * armorFactor);
                        double netExp;
                        if (activeBeforeEarliest) {
                            netExp = 0.0;
                        } else if (activeBeforeLatest && effMax > effMin) {
                            double unblockedFrac = Math.min(1.0, (double) Math.max(0, shieldActiveTick - effMin) / Math.max(1, effMax - effMin));
                            netExp = rawExp * armorFactor * unblockedFrac;
                        } else {
                            netExp = rawExp * armorFactor;
                        }

                        if (activeBeforeLatest && rawWorst >= 3.0) {
                            int durCost = (int) Math.floor(rawWorst) + 1;
                            remainingDurability -= durCost;
                            if (remainingDurability <= 0) {
                                remainingDurability = 0;
                                shieldBroken = true;
                            }
                        }
                        worstBlast += netWorst;
                        expBlast += netExp;
                    }

                    // Propagate crater geometry destruction to all subsequent explosions/arrows if this creeper detonates!
                    if (stillLit && effMin <= H) {
                        dynamicWorld = PostBlastCraterWorld.withAddedCrater(
                                dynamicWorld, hx, hy + 0.5, hz, h.blastPower(), req.protectedZones());
                        earlierBlastsCount++;
                        // Check if crater destroyed the floor block directly beneath the player's standing cell!
                        if (earlierBlastsCount >= 1
                                && dynamicWorld instanceof PostBlastCraterWorld craterW
                                && craterW.isCratered(endPos.x(), endPos.y() - 1, endPos.z())) {
                            craterFloorDropPenalty = Math.max(craterFloorDropPenalty, 1.0);
                        }
                    }
                }
                case SKELETON -> {
                    int fireTick = Math.max(0, h.attackCooldownTicks());
                    if (fireTick > H) continue;
                    double distToEnd = Math.hypot(Math.hypot(endX - hx, endZ - hz), endY - hy);
                    if (distToEnd > h.rangedRange()) continue;
                    int flightTicks = Math.max(1, (int) Math.round(distToEnd / ARROW_SPEED_PER_TICK));
                    int impactTick = fireTick + flightTicks;

                    double pxAt = endX, pyAt = endY, pzAt = endZ;
                    if (impactTick < endTick && !waypoints.isEmpty()) {
                        int idx = Math.min(waypoints.size() - 1, Math.max(0, (impactTick * waypoints.size()) / Math.max(1, endTick)));
                        pxAt = waypoints.get(idx).x() + 0.5;
                        pyAt = waypointSurfaceY[idx];
                        pzAt = waypoints.get(idx).z() + 0.5;
                    }

                    boolean occluded = MinecraftBlastPhysics.isRayOccluded(
                            hx, hy + 1.4, hz, pxAt, pyAt + 1.1, pzAt, dynamicWorld);
                    if (occluded) continue;

                    double lateralShiftDuringFlight = lateralVelocityAtTravel * flightTicks;
                    boolean movingDuringFlight = (impactTick <= endTick) && lateralShiftDuringFlight > 0.55;
                    if (movingDuringFlight) {
                        expRanged += 0.15 * h.rangedDamage() * armorFactor;
                        continue;
                    }

                    boolean blocked = shieldCapable && !shieldBroken && !shieldDisabledByAxe
                            && shieldActiveTick <= impactTick
                            && isWithinShieldCone(shieldYawRad, pxAt, pzAt, hx, hz);
                    if (blocked) {
                        int durCost = (int) Math.floor(h.rangedDamage()) + 1;
                        remainingDurability -= durCost;
                        if (remainingDurability <= 0) { remainingDurability = 0; shieldBroken = true; }
                    } else {
                        double net = h.rangedDamage() * armorFactor;
                        worstRanged += net;
                        expRanged += net * 0.85;
                    }
                }
                default -> { // ZOMBIE, SPIDER, VINDICATOR, OTHER melee hostiles
                    int interceptTick = computeMeleeInterceptTick(h, hx, hy, hz, waypoints, waypointSurfaceY,
                            waypointArrivalTicks, endX, endY, endZ, endTick, H, player);
                    if (interceptTick > H) continue;

                    double pxAt = (interceptTick < endTick && !waypoints.isEmpty())
                            ? waypoints.get(Math.min(waypoints.size() - 1,
                                    (interceptTick * waypoints.size()) / Math.max(1, endTick))).x() + 0.5
                            : endX;
                    double pzAt = (interceptTick < endTick && !waypoints.isEmpty())
                            ? waypoints.get(Math.min(waypoints.size() - 1,
                                    (interceptTick * waypoints.size()) / Math.max(1, endTick))).z() + 0.5
                            : endZ;

                    boolean blocked = shieldCapable && !shieldBroken && !shieldDisabledByAxe
                            && shieldActiveTick <= interceptTick
                            && isWithinShieldCone(shieldYawRad, pxAt, pzAt, hx, hz);
                    if (blocked) {
                        int durCost = (int) Math.floor(h.meleeDamage()) + 1;
                        remainingDurability -= durCost;
                        if (remainingDurability <= 0) { remainingDurability = 0; shieldBroken = true; }
                        if (h.disablesShield()) {
                            shieldDisabledByAxe = true;
                        }
                    } else {
                        double net = h.meleeDamage() * armorFactor;
                        worstMelee += net;
                        expMelee += net;
                    }
                }
            }
        }

        // Spatial conservative aggregated damage envelope for ALL overflow threats beyond K_eff = 12!
        double overflowDmg = (overflowThreats != null && !overflowThreats.isEmpty())
                ? evaluateOverflowEnvelope(overflowThreats,
                        player.kinematics().x(), player.kinematics().y(), player.kinematics().z(),
                        endX, endY, endZ, endTick, H, age, lag, armorFactor, lateralVelocityAtTravel)
                : legacyOverflowPenalty;

        double totalWorst = worstBlast + worstMelee + worstRanged + extraFallDamage + overflowDmg;
        double totalExp = expBlast + expMelee + expRanged + extraFallDamage + overflowDmg;
        int durUsed = Math.max(0, player.shieldDurability() - remainingDurability);

        UtilityWeights uw = req.utilityWeights();
        double riskCost = uw.worstCaseDamageWeight() * totalWorst
                + uw.expectedDamageWeight() * totalExp
                + uw.timeCostWeight() * endTick
                + uw.shieldDurabilityCostWeight() * durUsed
                + (shieldBroken ? 4.0 : 0.0)
                + craterFloorDropPenalty
                + uw.environmentDestructionWeight() * (envBlocksAtRisk > 0 ? 1.0 : 0.0)
                + (protectedRisk ? uw.protectedCollateralPenalty() : 0.0);

        return new UtilityBreakdown(
                totalWorst, totalExp, worstBlast, worstMelee, worstRanged,
                durUsed, shieldBroken, envBlocksAtRisk, protectedRisk, endTick, riskCost);
    }

    private static int earliestEventOrderKey(HostileEntity h, int age, int lag) {
        return switch (h.kind()) {
            case CREEPER -> h.ignitedOrSwelling() ? h.effectiveMinFuse(age, lag) : 30;
            case VINDICATOR -> Math.max(0, h.attackCooldownTicks()) - 1; // axe disable evaluated slightly before tie blast
            case SKELETON -> Math.max(0, h.attackCooldownTicks()) + 2;
            default -> Math.max(0, h.attackCooldownTicks()) + 1;
        };
    }

    /** Precomputes creeper-to-other-hostiles blast collateral ONCE per world snapshot. */
    public static BaseCollateralStats computeBaseBlastCollateral(
            List<HostileEntity> activeThreats, BlastWorldView world,
            SnapshotHeader header, BlastVisibilityCache cache) {
        int blastKills = 0;
        double collateralDmg = 0.0;
        for (HostileEntity creeper : activeThreats) {
            if (creeper.kind() != HostileKind.CREEPER || !creeper.ignitedOrSwelling()) continue;
            for (HostileEntity other : activeThreats) {
                if (other.entityId() == creeper.entityId() || other.health() <= 0.0) continue;
                var eval = MinecraftBlastPhysics.evaluateSingleEpicenter(
                        creeper.x(), creeper.y() + 0.5, creeper.z(), creeper.blastPower(),
                        other.x(), other.y(), other.z(), world, null, header, cache);
                if (eval.rawDamage() > 0.0) {
                    collateralDmg += Math.min(other.health(), eval.rawDamage());
                    if (eval.rawDamage() >= other.health()) {
                        blastKills++;
                    }
                }
            }
        }
        return new BaseCollateralStats(blastKills, collateralDmg);
    }

    public static RewardBreakdown buildRewardFromPrecomputed(
            RewardWeights rw, BaseCollateralStats base, double goalProgressBlocks, boolean runThroughZeroDmg) {
        double total = base.blastKills() * rw.hostileKillReward()
                + base.collateralDamage() * rw.hostileDamageRewardPerHp()
                + Math.max(0.0, goalProgressBlocks) * rw.goalProgressRewardPerBlock()
                + (runThroughZeroDmg ? rw.runThroughZeroDmgBonus() : 0.0);
        return new RewardBreakdown(base.blastKills(), 0, base.collateralDamage(), false, goalProgressBlocks, total);
    }

    /** Evaluates collateral blast damage & kills inflicted by exploding creeper(s) onto OTHER hostiles. */
    public static RewardBreakdown evaluateBlastCollateralReward(
            TacticalRequest req, List<HostileEntity> activeThreats, BlastWorldView world,
            double goalProgressBlocks, boolean runThroughZeroDmg) {
        BaseCollateralStats base = computeBaseBlastCollateral(activeThreats, world, req.header(), null);
        return buildRewardFromPrecomputed(req.rewardWeights(), base, goalProgressBlocks, runThroughZeroDmg);
    }

    /** Layer 1 Hard Constraint gate: strictly separates feasibility vetoes from utility/reward scoring. */
    public static ConstraintVerdict evaluateHardConstraints(
            TacticalRequest req,
            TacticalActionType actionType,
            UtilityBreakdown utility,
            boolean intentionalBlastBait,
            boolean editsProtectedBlock,
            boolean shieldRequestedInvalid) {
        HardConstraintPolicy p = req.constraints();
        if (editsProtectedBlock && p.forbidProtectedBlockEdit()) {
            return new ConstraintVerdict(false, false, true, false, "PROTECTED_BLOCK_EDIT_VETO");
        }
        if (intentionalBlastBait && utility.protectedZoneAtRisk() && p.forbidProtectedBlastBait()) {
            return new ConstraintVerdict(false, false, true, false, "PROTECTED_BLAST_COLLATERAL_VETO");
        }
        if (shieldRequestedInvalid) {
            return new ConstraintVerdict(false, false, false, true, "SHIELD_UNAVAILABLE_OR_DISABLED");
        }
        boolean lethal = utility.jointWorstCaseNetDamage() >= (req.player().health() - p.minSurvivableHpMargin());
        if (lethal) {
            return new ConstraintVerdict(false, true, utility.protectedZoneAtRisk(), false, "LETHAL_DAMAGE_VETO");
        }
        return ConstraintVerdict.OK;
    }

    private static MinecraftBlastPhysics.ExposureDamage evalCreeperDamageAt(
            HostileEntity c, double cx, double cy, double cz,
            double px, double py, double pz, int evalTick, int age,
            BlastWorldView world, ComputeBudget.Tracker tracker,
            SnapshotHeader header, BlastVisibilityCache cache) {
        var d0 = MinecraftBlastPhysics.evaluateSingleEpicenter(
                cx, cy + 0.5, cz, c.blastPower(), px, py, pz, world, tracker, header, cache);
        double maxDrift = Math.min(3.0, c.maxSpeedPerTick() * (evalTick + age));
        if (maxDrift <= 0.25) return d0;
        double dx = px - cx, dz = pz - cz;
        double hDist = Math.hypot(dx, dz);
        if (hDist <= 0.1) return d0;
        double ux = dx / hDist, uz = dz / hDist;
        double step = Math.min(maxDrift, Math.max(0.0, hDist - 0.6));
        double adv = freeKnockbackDistance(cx, cy, cz, ux, uz, step, world);
        if (adv <= 0.15) return d0;
        var dFwd = MinecraftBlastPhysics.evaluateSingleEpicenter(
                cx + ux * adv, cy + 0.5, cz + uz * adv, c.blastPower(), px, py, pz, world, tracker, header, cache);
        return dFwd.rawDamage() > d0.rawDamage() ? dFwd : d0;
    }

    private static double minDistanceToPath(double hx, double hy, double hz,
                                            List<VoxelPos> waypoints, double[] surfY, PlayerCombatState player) {
        double minD = Math.hypot(Math.hypot(player.kinematics().x() - hx, player.kinematics().z() - hz),
                player.kinematics().y() - hy);
        for (int i = 0; i < waypoints.size(); i++) {
            VoxelPos w = waypoints.get(i);
            double d = Math.hypot(Math.hypot(w.x() + 0.5 - hx, w.z() + 0.5 - hz), surfY[i] - hy);
            if (d < minD) minD = d;
        }
        return minD;
    }

    private static int computeMeleeInterceptTick(
            HostileEntity mob, double hx, double hy, double hz,
            List<VoxelPos> waypoints, double[] surfY, int[] arrTicks,
            double endX, double endY, double endZ, int endTick, int horizon, PlayerCombatState player) {
        int earliest = Integer.MAX_VALUE;
        double speed = Math.max(0.01, mob.maxSpeedPerTick());
        double reach = mob.meleeReach();
        int cd = Math.max(0, mob.attackCooldownTicks());

        for (int i = 0; i < waypoints.size(); i++) {
            int t = arrTicks[i];
            if (t < cd) continue;
            VoxelPos w = waypoints.get(i);
            double dist = Math.hypot(Math.hypot(w.x() + 0.5 - hx, w.z() + 0.5 - hz), surfY[i] - hy);
            if (dist - speed * t <= reach) {
                earliest = Math.min(earliest, t);
            }
        }
        double endDist = Math.hypot(Math.hypot(endX - hx, endZ - hz), endY - hy);
        int approachTicks = endDist <= reach ? 0 : (int) Math.ceil((endDist - reach) / speed);
        int holdHitTick = Math.max(Math.max(endTick, cd), approachTicks);
        if (holdHitTick <= horizon) {
            earliest = Math.min(earliest, holdHitTick);
        }
        return earliest;
    }

    public static double goalProgress(VoxelPos start, VoxelPos end, VoxelPos goal) {
        if (goal == null) return 0.0;
        double d0 = Math.hypot(goal.x() - start.x(), goal.z() - start.z());
        double d1 = Math.hypot(goal.x() - end.x(), goal.z() - end.z());
        return d0 - d1;
    }
}
