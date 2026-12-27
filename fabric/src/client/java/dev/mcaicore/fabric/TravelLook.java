package dev.mcaicore.fabric;

import dev.mcaicore.C4SegmentedRoute.Point;
import java.util.List;
import net.minecraft.core.BlockPos;

/** Visual steering only. The path executor retains ownership of movement and action targets. */
record TravelLook(float yaw, float pitch) {
    // Route, block and combat steering share short-arc yaw and pitch limits.
    // Avoid a half-turn when the next target is directly underfoot.
    static TravelLook toward(float yaw, float pitch, double dx, double dy, double dz, float speed) {
        double horizontal = Math.hypot(dx, dz);
        double turn = horizontal < .025 ? 0 : Math.IEEEremainder(Math.toDegrees(Math.atan2(-dx, dz)) - yaw, 360);
        double tilt = -Math.toDegrees(Math.atan2(dy, horizontal)) - pitch;
        return new TravelLook(yaw + (float)Math.clamp(turn, -speed, speed),
                pitch + (float)Math.clamp(tilt, -speed*.75, speed*.75));
    }

    // Only anticipate a fixed destination when all legal stances agree
    // on a bearing. The actual path takes over as soon as it is issued.
    static Float departure(List<Point> goals, double x, double y, double z,
                           java.util.function.Predicate<Point> levelStep) {
        if (goals.isEmpty()) return null;
        boolean uphill = false;
        double dx = 0, dz = 0;
        for (Point goal : goals) {
            double gx = goal.x() + .5 - x, gz = goal.z() + .5 - z;
            double range = Math.hypot(gx, gz);
            double rise = goal.y() - y;
            if (range < 2.5 || -rise > Math.max(2, range * .55) || (rise > 2 * range && range < 8)) return null;
            uphill |= rise > Math.max(2, range * .55);
            dx += gx / range;
            dz += gz / range;
        }
        double length = Math.hypot(dx, dz);
        if (length < goals.size() * .90) return null;
        for (Point goal : goals) {
            double gx = goal.x() + .5 - x, gz = goal.z() + .5 - z;
            if (gx * dx + gz * dz < .8 * length * Math.hypot(gx, gz)) return null;
        }
        // A lower stance can sit behind a wall of leaves. A bearing to
        // the block points into that wall. Prefer the one clear side of
        // the corridor when it opens toward the stance within two steps.
        if (!uphill && goals.size() == 1 && goals.getFirst().y() < y) {
            var start = BlockPos.containing(x, y, z);
            var here = new Point(start.getX(), start.getY(), start.getZ());
            int sx = (int) Math.round(dx / length), sz = (int) Math.round(dz / length);
            if ((sx == 0 || sz == 0) && !levelStep.test(here.offset(sx, 0, sz))
                    && !levelStep.test(here.offset(sx, -1, sz))) {
                boolean left = opensToward(here, sx, sz, sz, -sx, levelStep);
                boolean right = opensToward(here, sx, sz, -sz, sx, levelStep);
                if (left != right) {
                    int side = left ? 1 : -1;
                    return (float) Math.toDegrees(Math.atan2(-(double) side * sz, -side * sx));
                }
            }
        }
        // From a valley floor the goal can be far above the horizon.
        // Anticipate its azimuth only across an observed, level opening.
        // For diagonal exits require both sides of the corner to be clear.
        if (uphill) {
            var start = BlockPos.containing(x, y, z);
            int sx = (int) Math.round(dx / length), sz = (int) Math.round(dz / length);
            var here = new Point(start.getX(), start.getY(), start.getZ());
            if (!levelStep.test(here.offset(sx, 0, sz)) || (sx != 0 && sz != 0
                    && (!levelStep.test(here.offset(sx, 0, 0)) || !levelStep.test(here.offset(0, 0, sz))))) {
                // A wall blocks the direct view. Look along the ledge
                // only when there is a single unambiguous level exit.
                Float exit = null;
                for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    if (!levelStep.test(here.offset(dir.getStepX(), 0, dir.getStepZ()))) continue;
                    if (exit != null) return null;
                    exit = (float) Math.toDegrees(Math.atan2(-dir.getStepX(), dir.getStepZ()));
                }
                return exit;
            }
        }
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    private static boolean opensToward(Point from, int sx, int sz, int tx, int tz,
                                       java.util.function.Predicate<Point> levelStep) {
        for (int i = 1; i <= 2; i++) {
            var side = from.offset(tx * i, 0, tz * i);
            if (!levelStep.test(side)) return false;
            if (levelStep.test(side.offset(sx, 0, sz)) || levelStep.test(side.offset(sx, -1, sz))) return true;
        }
        return false;
    }

    // The wall bearing is fixed and movement must wait for it. Avoid the
    // long easing tail of path tracking without pitching away from the drop.
    static TravelLook shelf(float yaw, float pitch, float heading) {
        double error = Math.IEEEremainder((double) heading - yaw, 360);
        return new TravelLook(yaw + (float) Math.clamp(error, -8, 8), pitch);
    }

    static TravelLook align(float yaw, float pitch, float heading) {
        double error = Math.IEEEremainder((double) heading - yaw, 360);
        return new TravelLook(yaw + turn(error, 16), pitch + turn(6 - pitch, 8));
    }

    // Aim down the next two blocks of the polyline. A distant endpoint
    // can lie on the other side of a wall. Use terrain height instead of
    // eye height so every jump does not throw the view up and down.
    static TravelLook walk(List<? extends BlockPos> path, int cursor, double x, double z,
                           float yaw, float pitch, double vx, double vz) {
        if (cursor < 0 || cursor + 1 >= path.size()) return null;
        var start = path.get(cursor);
        double dx = 0, dz = 0, length = 0, rise = 0, bend = 0;
        for (int i = cursor; i + 1 < path.size() && i < cursor + 4 && length < 2; i++) {
            var a = path.get(i);
            var b = path.get(i + 1);
            double sx = b.getX() - a.getX(), sz = b.getZ() - a.getZ();
            double d = Math.hypot(sx, sz);
            if (d == 0) break;
            if (sx * dx + sz * dz < 0) {
                // In a switchback the next step points behind the current one.
                // Begin looking into the turn on the last block of the approach.
                // Never choose a side for an ambiguous straight reversal.
                double side = dx * sz - dz * sx;
                if (i == cursor + 1 && length < 1 && Math.abs(side) > 1e-5)
                    bend = Math.copySign(54 * Math.min(1, (1 - length) * 2), side);
                break;
            }
            double remaining = d;
            if (i == cursor) {
                double along = ((x - start.getX() - .5) * sx + (z - start.getZ() - .5) * sz) / d;
                remaining -= Math.clamp(along, 0, d);
            }
            double take = Math.min(remaining, 2 - length);
            dx += sx * take / d;
            dz += sz * take / d;
            rise += (b.getY() - a.getY()) * take / d;
            length += take;
        }
        if (length < .35 && bend == 0) return null;
        double heading = Math.toDegrees(Math.atan2(-dx, dz));
        if (cursor == 0) {
            // The first step can run perpendicular to the rest of the path.
            // Look at its actual centre, including an off-centre pickup start,
            // then blend into the longer tangent as the player accelerates.
            var next = path.get(1);
            double tx = next.getX() + .5 - x, tz = next.getZ() + .5 - z;
            double along = tx * (next.getX() - start.getX()) + tz * (next.getZ() - start.getZ());
            if (along > 0) {
                double weight = Math.clamp((Math.hypot(tx, tz) - .25) / .4, 0, 1)
                        * Math.clamp((.16 - Math.hypot(vx, vz)) / .10, 0, 1);
                double first = Math.toDegrees(Math.atan2(-tx, tz));
                heading += weight * Math.IEEEremainder(first - heading, 360);
            }
        }
        double desired = walkingHeading(heading + bend, vx, vz, Math.max(30, Math.abs(bend)));
        double error = Math.IEEEremainder(desired - yaw, 360);
        double slope = Math.clamp(-rise * 22 / Math.max(1.5, length), -18, 22);
        return new TravelLook(yaw + turn(error, 16), pitch + turn(6 + slope - pitch, 8));
    }

    // When the executor cuts a corner or replaces a partial path, the
    // old tangent can point straight into a wall. Limit the visual lead
    // while moving. At rest the new path must be free to turn us around.
    static double walkingHeading(double heading, double vx, double vz) {
        return walkingHeading(heading, vx, vz, 30);
    }

    private static double walkingHeading(double heading, double vx, double vz, double limit) {
        if (Math.hypot(vx, vz) < .07) return heading;
        double course = Math.toDegrees(Math.atan2(-vx, vz));
        double lead = Math.IEEEremainder(heading - course, 360);
        return course + Math.clamp(lead, -limit, limit);
    }

    static TravelLook sample(List<? extends BlockPos> path, int cursor, double x, double y, double z,
                             float yaw, float pitch) {
        if (cursor < 0 || cursor + 1 >= path.size()) return null;
        var start = path.get(cursor);
        var next = path.get(cursor + 1);
        double ax = next.getX()-start.getX(), az = next.getZ()-start.getZ();
        // Follow the corridor, not every staircase edge. A pair of alternating X/Z steps
        // represents a diagonal descent; a sustained right turn is an actual corner.
        var aim = next;
        int aimIndex = cursor+1;
        for (int i = cursor+2; i < path.size() && i <= cursor+6; i++) {
            var step = path.get(i);
            double forward = (step.getX()-aim.getX())*ax + (step.getZ()-aim.getZ())*az;
            if (forward < 0) break;
            if (forward == 0) {
                if (i+1 >= path.size()) break;
                var after = path.get(i+1);
                if ((after.getX()-step.getX())*ax + (after.getZ()-step.getZ())*az <= 0) break;
            }
            double sx = step.getX()-start.getX(), sz = step.getZ()-start.getZ();
            double len = Math.hypot(sx,sz);
            boolean bend = false;
            for (int k = cursor+1; k < i; k++) {
                var cell = path.get(k);
                if (Math.abs((cell.getX()-start.getX())*sz-(cell.getZ()-start.getZ())*sx) > len*1.1) {
                    bend = true;
                    break;
                }
            }
            if (bend) break;
            aim = step;
            aimIndex = i;
        }
        double dx = aim.getX()+.5-x, dz = aim.getZ()+.5-z;
        double distance = Math.hypot(dx,dz);
        if (distance < .45 || dx*ax + dz*az < 0) return null;
        // Start looking into the next corner only as we approach its vertex.
        int bendIndex = aimIndex + 1;
        if (distance < 1.7 && aim.getY() == start.getY() && bendIndex > cursor && bendIndex < path.size()) {
            var beyond = path.get(bendIndex);
            double bx = beyond.getX()-aim.getX(), bz = beyond.getZ()-aim.getZ();
            if (bx*ax + bz*az == 0) {
                double lead = .45 * (1.7-distance);
                dx += lead*bx;
                dz += lead*bz;
            }
        }
        double error = Math.IEEEremainder(Math.toDegrees(Math.atan2(-dx, dz)) - yaw, 360);
        double slope = Math.clamp(Math.toDegrees(Math.atan2(y - aim.getY(), distance)), -22, 27);
        return new TravelLook(yaw + turn(error, 16), pitch + turn(6 + slope - pitch, 8));
    }

    private static float turn(double degrees, double limit) {
        double abs = Math.abs(degrees);
        if (abs < 2.0) return 0f;
        double gain;
        if (abs <= 24.0) {
            gain = 0.16;
        } else if (abs <= 60.0) {
            gain = 0.16 + (abs - 24.0) * (0.12 / 36.0);
        } else {
            gain = 0.35;
        }
        return (float) Math.clamp(gain * degrees, -limit, limit);
    }
}
