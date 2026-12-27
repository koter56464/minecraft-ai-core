package dev.mcaicore.fabric;

import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.ControlManager;
import dev.mcaicore.TaskOutcome;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;

final class MilestoneSupport {
    static boolean released(MinecraftAiCoreClient core) {
        var s = core.taskSnapshot();
        return !core.expeditionBusy() && s.activeTaskId() == null && s.owner() == ControlOwner.NONE
                && s.hold() == ControlManager.HumanHold.NONE && !s.guardActive() && !s.baritone().goalActive() && !s.baritone().pathing()
                && !s.baritone().issued() && (s.status() == CoreEngine.Status.IDLE
                || s.status() == CoreEngine.Status.AWAITING_EXPLICIT_COMMAND);
    }

    static ChestBlockEntity cache(ServerLevel level, BlockPos cell, String title) {
        level.setBlockAndUpdate(cell, Blocks.CHEST.defaultBlockState());
        var chest = (ChestBlockEntity)level.getBlockEntity(cell);
        var named = new ItemStack(net.minecraft.world.item.Items.CHEST);
        named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, Component.literal(title));
        chest.applyComponentsFromItemStack(named);
        chest.setChanged();
        return chest;
    }

    static void stack(ChestBlockEntity chest, int slot, Item item, int count) {
        chest.setItem(slot, new ItemStack(item, count));
        chest.setChanged();
    }

    static void run(ClientGameTestContext ctx, MinecraftAiCoreClient core, List<ExpeditionOrder> orders, int budget) {
        ctx.waitFor(c -> c.player.onGround() && core.taskSnapshot().inputReady() && released(core), 100);
        if (!ctx.computeOnClient(c -> core.submitExpedition(orders))) throw new AssertionError("Order rejected " + core.taskSnapshot());
        ctx.waitFor(c -> !core.expeditionBusy() || !c.player.isAlive(), budget);
        ctx.waitTicks(22);
        if (!ctx.computeOnClient(c -> c.player.isAlive() && c.player.onGround()
                && c.player.containerMenu == c.player.inventoryMenu && c.gui.screen() == null
                && !c.player.isUsingItem() && released(core)
                && core.taskSnapshot().lastTaskOutcome() == TaskOutcome.COMPLETED_CONFIRMED
                && Integer.valueOf(orders.getLast().count()).equals(core.taskSnapshot().lastTaskConfirmedDelta())))
            throw new AssertionError("Expedition unconfirmed " + core.universalGoal().state() + " " + core.taskSnapshot());
    }
}
