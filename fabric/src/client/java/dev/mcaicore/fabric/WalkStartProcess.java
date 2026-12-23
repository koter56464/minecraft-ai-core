package dev.mcaicore.fabric;

import baritone.api.pathing.goals.Goal;
import baritone.api.process.IBaritoneProcess;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import java.util.function.BooleanSupplier;

/** Yield a few ticks for an initial turn. Baritone retains its path and all movement inputs. */
record WalkStartProcess(BooleanSupplier turning) implements IBaritoneProcess {
    static final int MAX_AGE = 10;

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
