package dev.mcaicore.fabric;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.mcaicore.CoreEngine;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;

final class GameplayTestSupport {
    private GameplayTestSupport() {}

    static MinecraftAiCoreClient core() {
        return FabricLoader.getInstance().getEntrypoints("client", ClientModInitializer.class).stream()
                .filter(MinecraftAiCoreClient.class::isInstance).map(MinecraftAiCoreClient.class::cast)
                .findFirst().orElseThrow();
    }

    static BlockPos ready(ClientGameTestContext context, TestSingleplayerContext world, MinecraftAiCoreClient core) {
        world.getConnection().waitForChunksDownload();
        context.waitFor(c -> c.player != null && c.level != null && c.player.onGround()
                && core.taskSnapshot() != null && core.taskSnapshot().inputReady()
                && core.taskSnapshot().activeWorldTick() >= CoreEngine.BOOTSTRAP_MIN_TICKS, 160);
        return context.computeOnClient(c -> c.player.blockPosition());
    }

    static void recordMiningHome(ClientGameTestContext context, TestSingleplayerContext world,
                                 MinecraftAiCoreClient core, net.minecraft.world.level.block.Block floor) {
        BlockPos start = new BlockPos(0, 100, 0);
        world.getServer().runCommand("tp @p 0.5 100 0.5");
        world.getServer().runCommand("gamemode survival @p");
        world.getServer().runCommand("clear @p");
        world.getServer().runCommand("item replace entity @p hotbar.0 with minecraft:stone_pickaxe");
        context.runOnClient(c -> core.guiController().resetDefaults());
        // A teleport can briefly inherit the grounded flag of the old
        // position. Require the floor packet and both sides of the move.
        context.waitFor(c -> c.player.onGround() && start.equals(c.player.blockPosition())
                && c.level.getBlockState(start.below()).is(floor)
                && c.player.getInventory().countItem(net.minecraft.world.item.Items.STONE_PICKAXE) == 1, 120);
        int remaining = 120;
        while (!world.getServer().computeOnServer(s -> {
            var player = s.getPlayerList().getPlayers().getFirst();
            return player.onGround() && start.equals(player.blockPosition());
        })) {
            if (--remaining == 0) throw new AssertionError("Server has not settled at fixture HOME");
            context.waitTicks(1);
        }
        context.waitTicks(1);
        context.waitFor(c -> c.player.onGround() && start.equals(c.player.blockPosition()), 40);
        context.getInput().pressKey(com.mojang.blaze3d.platform.InputConstants.KEY_F7);
        context.waitFor(c -> start.equals(core.recordedMissionHome()), 40);
    }

    static void command(ClientGameTestContext context, String command) {
        context.runOnClient(c -> {
            var dispatcher = ClientCommands.getActiveDispatcher();
            if (dispatcher == null) throw new AssertionError("Client command dispatcher unavailable");
            try {
                int result = dispatcher.execute(command,
                        (FabricClientCommandSource) c.getConnection().getSuggestionsProvider());
                if (result != 1) throw new AssertionError("Client command did not queue");
            } catch (CommandSyntaxException ex) {
                throw new AssertionError("Client command failed", ex);
            }
        });
    }
}
