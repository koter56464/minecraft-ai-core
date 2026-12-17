package dev.mcaicore.fabric;

import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;

public final class CraftThreeTntCombatGameTest implements FabricClientGameTest {
    private static final Map<EquipmentSlot,Item> ARMOR = Map.of(EquipmentSlot.HEAD, Items.IRON_HELMET,
            EquipmentSlot.CHEST, Items.IRON_CHESTPLATE, EquipmentSlot.LEGS, Items.IRON_LEGGINGS,
            EquipmentSlot.FEET, Items.IRON_BOOTS);

    private static boolean worn(ServerPlayer p) {
        return ARMOR.entrySet().stream().allMatch(e -> {
            var stack = p.getItemBySlot(e.getKey());
            return stack.is(e.getValue()) && stack.getMaxDamage() - stack.getDamageValue() <= 8;
        });
    }

    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        var home = new BlockPos(0,100,0);
        var cache = home.west(2);
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            server.runCommand("fill -10 100 -27 34 111 27 air");
            server.runCommand("fill -10 95 -27 34 99 27 stone");
            // High ground overlooking a field. Open flanks permit pursuit and retrieval.
            server.runCommand("fill 2 99 -27 34 99 27 air");
            server.runCommand("fill 3 98 -27 34 98 27 air");
            server.runCommand("fill 4 97 -27 34 97 27 air");
            server.runCommand("fill 10 97 -24 10 97 24 cobblestone_wall");
            server.runCommand("fill 14 97 -15 27 99 -15 stone");
            server.runCommand("fill 14 97 15 27 99 15 stone");
            server.runCommand("fill 27 97 -14 27 99 14 stone");
            server.runCommand("setblock 19 96 0 crafting_table");
            server.runCommand("fill 21 96 8 24 96 10 sand");
            GameplayTestSupport.recordMiningHome(ctx, world, core, Blocks.STONE);
            server.runCommand("clear @p");
            server.runCommand("give @p cooked_beef 4");
            server.runCommand("give @p dirt 2240");
            server.runOnServer(s -> {
                var chest = MilestoneSupport.cache(s.overworld(), cache, "Armory");
                MilestoneSupport.stack(chest, 0, Items.BOW, 1);
                MilestoneSupport.stack(chest, 1, Items.ARROW, 64);
                MilestoneSupport.stack(chest, 2, Items.ARROW, 64);
                MilestoneSupport.stack(chest, 3, Items.ARROW, 64);
                var p = s.getPlayerList().getPlayers().getFirst();
                ARMOR.forEach((slot, item) -> {
                    var armor = new ItemStack(item);
                    armor.setDamageValue(armor.getMaxDamage() - 8);
                    p.setItemSlot(slot, armor);
                });
            });
            for (int i = 0; i < 28; i++) server.runCommand("summon creeper " + (18 + 2 * (i / 7))
                    + ".5 97 " + (3 * (i % 7) - 9) + " {PersistenceRequired:1b}");
            ctx.waitFor(c -> c.player.getInventory().countItem(Items.DIRT) == 2240
                    && c.level.getBlockEntity(cache) != null, 100);
            if (!server.computeOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                return worn(p) && p.getInventory().getFreeSlot() == -1 && p.getInventory().countItem(Items.DIRT) == 2240
                        && p.getInventory().countItem(Items.COOKED_BEEF) == 4 && p.blockPosition().equals(home);
            })) throw new AssertionError("Invalid combat start");
            var grant = new ExpeditionOrder.Depot(cache, "Armory", Map.of("minecraft:bow",1,"minecraft:arrow",192),9);
            MilestoneSupport.run(ctx, core, List.of(new ExpeditionOrder("tnt",3,32,List.of(grant),null,15)), 9000);
            if (!server.computeOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                var inv = p.getInventory();
                int kills = p.getStats().getValue(Stats.ENTITY_KILLED.get(EntityTypes.CREEPER));
                int shots = p.getStats().getValue(Stats.ITEM_USED.get(Items.BOW));
                System.out.println("COMBAT_SERVER kills=" + kills + " shots=" + shots + " health=" + p.getHealth());
                var chest = (ChestBlockEntity)s.overworld().getBlockEntity(cache);
                return p.isAlive() && p.onGround() && home.equals(p.blockPosition()) && worn(p)
                        && inv.countItem(Items.TNT) == 3 && inv.countItem(Items.COOKED_BEEF) <= 4
                        && chest.countItem(Items.DIRT) == 576 && kills >= 8 && shots >= kills
                        && BlockPos.betweenClosedStream(new BlockPos(21,96,8),new BlockPos(24,96,10))
                        .noneMatch(cell -> s.overworld().getBlockState(cell).is(Blocks.SAND));
            })) throw new AssertionError("Server combat or crafting proof failed");
            System.out.println("TNT_COMBAT_SERVER_PASS crafted=3");
        } finally { ctx.restoreDefaultGameOptions(); }
    }
}
