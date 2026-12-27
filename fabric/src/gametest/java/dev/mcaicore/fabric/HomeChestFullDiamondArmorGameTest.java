package dev.mcaicore.fabric;

import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;

public final class HomeChestFullDiamondArmorGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        var home = new BlockPos(0, 100, 0);
        var gems = home.offset(-2, 0, -2);
        var wood = home.offset(-2, 0, 2);
        var privateCell = home.west(2);
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            server.runCommand("fill -10 100 -12 23 107 12 air");
            server.runCommand("fill -10 98 -12 23 99 12 stone");
            server.runCommand("fill -4 100 -4 4 104 4 oak_planks hollow");
            server.runCommand("fill -3 100 -3 3 100 3 air");
            server.runCommand("fill 4 100 -1 4 102 1 air");
            server.runCommand("setblock 10 100 -6 crafting_table");
            server.runCommand("setblock -3 103 0 sea_lantern");
            server.runCommand("fill 11 100 -2 11 100 0 iron_ore");
            server.runCommand("setblock 11 100 2 coal_ore");
            server.runCommand("fill 14 100 -4 14 102 3 diamond_ore");
            server.runCommand("setblock 14 102 3 air");
            server.runOnServer(s -> {
                var a = MilestoneSupport.cache(s.overworld(), gems, "Minerals");
                var b = MilestoneSupport.cache(s.overworld(), wood, "Lumber");
                var other = MilestoneSupport.cache(s.overworld(), privateCell, "Private");
                MilestoneSupport.stack(a, 0, Items.ROTTEN_FLESH, 37);
                MilestoneSupport.stack(a, 16, Items.DIAMOND, 1);
                MilestoneSupport.stack(b, 5, Items.GRAVEL, 53);
                MilestoneSupport.stack(b, 22, Items.OAK_LOG, 6);
                MilestoneSupport.stack(other, 7, Items.GOLD_INGOT, 43);
            });
            GameplayTestSupport.recordMiningHome(ctx, world, core, Blocks.STONE);
            server.runCommand("clear @p");
            ctx.waitFor(c -> c.player.getInventory().isEmpty() && c.level.getBlockEntity(gems) != null
                    && c.level.getBlockEntity(wood) != null, 100);
            if (!server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().getInventory().isEmpty()))
                throw new AssertionError("Nonempty start");
            var depots = List.of(new ExpeditionOrder.Depot(gems, "Minerals", Map.of("minecraft:diamond", 1), 0),
                    new ExpeditionOrder.Depot(wood, "Lumber", Map.of("minecraft:oak_log", 6), 0));
            MilestoneSupport.run(ctx, core, List.of(
                    new ExpeditionOrder("diamond_chestplate", 1, 24, depots, EquipmentSlot.CHEST, 0),
                    new ExpeditionOrder("diamond_leggings", 1, 24, List.of(), EquipmentSlot.LEGS, 0),
                    new ExpeditionOrder("diamond_helmet", 1, 24, List.of(), EquipmentSlot.HEAD, 0),
                    new ExpeditionOrder("diamond_boots", 1, 24, List.of(), EquipmentSlot.FEET, 0)), 14000);
            if (!server.computeOnServer(s -> {
                var level = s.overworld();
                var player = s.getPlayerList().getPlayers().getFirst();
                var a = (ChestBlockEntity)level.getBlockEntity(gems);
                var b = (ChestBlockEntity)level.getBlockEntity(wood);
                var other = (ChestBlockEntity)level.getBlockEntity(privateCell);
                return player.isAlive() && player.onGround() && home.equals(player.blockPosition())
                        && player.getItemBySlot(EquipmentSlot.CHEST).is(Items.DIAMOND_CHESTPLATE)
                        && player.getItemBySlot(EquipmentSlot.LEGS).is(Items.DIAMOND_LEGGINGS)
                        && player.getItemBySlot(EquipmentSlot.HEAD).is(Items.DIAMOND_HELMET)
                        && player.getItemBySlot(EquipmentSlot.FEET).is(Items.DIAMOND_BOOTS)
                        && player.getInventory().countItem(Items.DIAMOND) == 0
                        && a.getItem(16).isEmpty() && b.getItem(22).isEmpty()
                        && a.countItem(Items.ROTTEN_FLESH) == 37 && b.countItem(Items.GRAVEL) == 53
                        && other.countItem(Items.GOLD_INGOT) == 43
                        && BlockPos.betweenClosedStream(new BlockPos(14,100,-4), new BlockPos(14,102,3))
                        .noneMatch(p -> level.getBlockState(p).is(Blocks.DIAMOND_ORE));
            })) throw new AssertionError("Server equipment, ore or storage mismatch");
            System.out.println("FULL_ARMOR_SERVER_PASS mined=23 stored=1 equipped=4");
        } finally { ctx.restoreDefaultGameOptions(); }
    }
}
