package dev.mcaicore.fabric;

import baritone.api.pathing.goals.Goal;
import baritone.api.process.IBaritoneProcess;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;

/** Yield a few ticks for an initial turn. Baritone retains its path and all movement inputs. */
record WalkStartProcess(BooleanSupplier turning) implements IBaritoneProcess {
    static final int MAX_AGE = 10;

    /** One turn per real departure. A splice can replace a path without
     * replacing its goal. Replanning at rest must never extend the pause. */
    static final class Window {
        private BlockPos origin;
        private int started;
        private boolean advanced;

        boolean atFirstStep(BlockPos source, int cursor, int tick) {
            if (cursor != 0) {
                if (cursor >= 2) advanced = true;
                return false;
            }
            if (origin == null || (advanced && origin.distSqr(source) >= 9)) {
                origin = source.immutable();
                started = tick;
            }
            advanced = false;
            int age = tick - started;
            return age >= 0 && age <= MAX_AGE;
        }
    }

    static boolean atStart(Goal departure, Goal active, Goal executing, int cursor) {
        return cursor == 0 && departure != null && departure == active && departure == executing;
    }

    @Override public boolean isActive() { return turning.getAsBoolean(); }
    @Override public PathingCommand onTick(boolean calcFailed, boolean safeToCancel) {
        return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
    }
    @Override public boolean isTemporary() { return true; }
    @Override public void onLostControl() { }
    @Override public double priority() { return DEFAULT_PRIORITY + 1; }
    @Override public String displayName0() { return "Minecraft AI Core initial turn"; }
}
