package dev.mcaicore.fabric;

import dev.mcaicore.C4OakMission;
import dev.mcaicore.ControlManager;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.StatusSnapshot;
import net.minecraft.client.Minecraft;

/**
 * Optional bridge for the dev-only navigation harness and manual test controller.
 * It requires the dev source set and an explicit JVM opt-in.
 */
interface DevNavHarnessBridge {
    void registerCommands();
    default void observeRoutes(FabricBaritonePort port, WorldKnowledgeStore knowledge,
                               java.util.function.Supplier<net.minecraft.core.BlockPos> home,
                               GoalSubmitter submit) {}
    interface GoalSubmitter { String submit(String item, int count, int radius); }
    default boolean recordsManualTests() { return false; }

    void onNewSession(Minecraft client, CoreEngine engine, ControlManager control,
                      C4FabricExecution execution, C4OakMission oakMission, C4Commands c4Commands, Runnable cancelMission);

    void onTick(long tick, StatusSnapshot snapshot, boolean integrated, boolean paused);

    void onControlRevoked(String reason);

    void onDisconnect();

    boolean isActive();
}
