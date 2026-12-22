package dev.mcaicore.fabric;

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
