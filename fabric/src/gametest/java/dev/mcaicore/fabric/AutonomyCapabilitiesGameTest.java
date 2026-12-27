package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager.HumanHold;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.autonomy.UniversalGoalMission;
import java.util.List;
import java.util.stream.IntStream;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import org.slf4j.LoggerFactory;

/**
 * Live Minecraft 26.3 runtime verification of the expanded autonomous capabilities:
 * <ol>
 *   <li>End-to-end Universal Goal progression: empty inventory -> oak_log -> oak_planks -> sticks +
 *       crafting_table (2x2) -> place crafting_table + persist in WorldKnowledgeStore ->
 *       wooden_pickaxe (3x3) -> mine cobblestone -> stone_pickaxe (3x3), using real vanilla packets.</li>
 *   <li>Client-side village/structure protection and persistent user protected zones.</li>
 *   <li>Smart food selection &amp; main-inventory ContainerInput.SWAP replenishment (skips rotten flesh).</li>
 *   <li>Human Priority / F8 emergency stop cancellation of an active Universal Goal with no F9 auto-resume.</li>
 * </ol>
 */
public final class AutonomyCapabilitiesGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        var log = LoggerFactory.getLogger(getClass());
        var core = GameplayTestSupport.core();
        var input = context.getInput();

        try (var world = context.worldBuilder().create()) {
            var home = GameplayTestSupport.ready(context, world, core);
            context.runOnClient(c -> core.guiController().resetDefaults());

            world.getServer().runCommand("gamemode survival @a");
            world.getServer().runCommand("clear @a");

            // Place two natural oak trees and an exposed stone vein nearby.
            plantTrees(context, world, List.of(home.offset(5, 0, -3), home.offset(5, 0, 3)));
            placeStoneVein(context, world, home.offset(5, 0, 0));

            // 1. Dry-run /mcaicore plan and live /mcaicore goal stone_pickaxe 1 20 from empty inventory!
            context.runOnClient(c -> {
                int planRes = executeClientCommand(c, "mcaicore plan stone_pickaxe 1");
                if (planRes != 1) throw new AssertionError("Expected /mcaicore plan stone_pickaxe 1 to succeed");
                int goalRes = executeClientCommand(c, "mcaicore goal stone_pickaxe 1 20");
                if (goalRes != 1) throw new AssertionError("Expected /mcaicore goal stone_pickaxe 1 20 to succeed");
            });

            context.waitFor(c -> core.universalGoal() != null && core.universalGoal().active(), 60);
            context.waitFor(c -> core.universalGoal() != null && !core.universalGoal().active(), 2400);

            context.runOnClient(c -> {
                var st = core.universalGoal().state();
                int stonePicks = countItem(c, Items.STONE_PICKAXE);
                int tablesKnown = core.worldKnowledge().summary().craftingTables();
                log.info("MCAICORE autonomy_gametest step1 state={} stonePicks={} knownTables={}",
                        st, stonePicks, tablesKnown);
                if (st.phase() != UniversalGoalMission.Phase.SUCCEEDED) {
                    throw new AssertionError("UniversalGoal stone_pickaxe did not succeed: " + st);
                }
                if (stonePicks < 1) {
                    throw new AssertionError("Player inventory missing crafted stone_pickaxe: " + stonePicks);
                }
                if (tablesKnown < 1) {
                    throw new AssertionError("WorldKnowledgeStore did not record placed crafting table");
                }
            });

            // 2. Client-side structure protection + persistent user zone command.
            BlockPos housePillar = home.offset(-10, 0, 0);
            buildProtectedHouseFixture(context, world, housePillar);
            context.runOnClient(c -> {
                var verdict = core.worldProtection().inspectHarvestTarget(housePillar, true);
                if (!verdict.protectedCell()) {
                    throw new AssertionError("House fixture pillar was not protected: " + verdict);
                }
                int res = executeClientCommand(c, "mcaicore protect add 8 TEST_BASE");
                if (res != 1) throw new AssertionError("Expected /mcaicore protect add to succeed");
                var zoneVerdict = core.worldProtection().inspectHarvestTarget(c.player.blockPosition(), true);
                if (!zoneVerdict.protectedCell() || !"USER_PROTECTED_ZONE".equals(zoneVerdict.reason())) {
                    throw new AssertionError("User protected zone did not trigger: " + zoneVerdict);
                }
                if (core.worldKnowledge().summary().protectedZones() < 1) {
                    throw new AssertionError("Protected zone was not stored in WorldKnowledgeStore");
                }
            });

            // 3. Smart food selection: Rotten Flesh in hotbar.0, Cooked Beef in main inventory slot 14.
            //    SurvivalGuard must swap Cooked Beef to hotbar via vanilla ContainerInput.SWAP and eat it!
            context.waitTicks(CoreEngine.SETTLE_TICKS + 4);
            world.getServer().runCommand("clear @a");
            world.getServer().runCommand("item replace entity @a hotbar.0 with minecraft:rotten_flesh 4");
            world.getServer().runCommand("item replace entity @a inventory.5 with minecraft:cooked_beef 4");
            world.getServer().runOnServer(server -> {
                var sp = server.getPlayerList().getPlayers().getFirst();
                sp.getFoodData().setFoodLevel(10);
                sp.getFoodData().setSaturation(0.0f);
            });
            context.waitTicks(4);

            context.waitFor(c -> c.player != null && c.player.getFoodData().getFoodLevel() > 10, 200);
            context.runOnClient(c -> {
                int rotten = countItem(c, Items.ROTTEN_FLESH);
                int beef = countItem(c, Items.COOKED_BEEF);
                int food = c.player.getFoodData().getFoodLevel();
                log.info("MCAICORE autonomy_gametest step3 food={} rotten={} beef={}", food, rotten, beef);
                if (rotten != 4) {
                    throw new AssertionError("SurvivalGuard ate rotten flesh instead of swapping cooked beef: rotten=" + rotten);
                }
                if (beef >= 4) {
                    throw new AssertionError("SurvivalGuard did not eat cooked beef from main inventory: beef=" + beef);
                }
            });

            // 4. Human Priority & F8 Emergency Stop during an active Universal Goal, with NO auto-resume on F9.
            context.waitTicks(CoreEngine.SETTLE_TICKS + 4);
            world.getServer().runCommand("clear @a");
            plantTrees(context, world, List.of(home.offset(0, 0, 14)));
            context.runOnClient(c -> {
                int res = executeClientCommand(c, "mcaicore goal oak_planks 16 24");
                if (res != 1) throw new AssertionError("Expected second goal command to queue");
            });
            context.waitFor(c -> core.universalGoal() != null && core.universalGoal().active()
                    && core.taskSnapshot().owner() == ControlOwner.AGENT, 80);

            input.pressKey(InputConstants.KEY_F8);
            context.waitFor(c -> core.taskSnapshot().hold() == HumanHold.EMERGENCY_STOP
                    && !core.universalGoal().active()
                    && !core.taskSnapshot().baritone().pathing(), 60);

            input.pressKey(InputConstants.KEY_F9);
            context.waitFor(c -> core.taskSnapshot().hold() == HumanHold.NONE, 40);
            context.waitTicks(12);
            context.runOnClient(c -> {
                if (core.universalGoal().active() || core.taskSnapshot().activeTaskId() != null) {
                    throw new AssertionError("UniversalGoal auto-resumed after F9 release: "
                            + core.universalGoal().state());
                }
                if (core.worldKnowledge() != null) core.worldKnowledge().clearAll();
                core.guiController().resetDefaults();
            });
            log.info("MCAICORE autonomy_gametest PASSED");
        }
    }

    private static int executeClientCommand(Minecraft client, String command) {
        try {
            var dispatcher = ClientCommands.getActiveDispatcher();
            return dispatcher.execute(command,
                    (FabricClientCommandSource) client.getConnection().getSuggestionsProvider());
        } catch (Exception ex) {
            throw new AssertionError("Client command failed: /" + command, ex);
        }
    }

    private static int countItem(Minecraft client, Item target) {
        if (client.player == null) return 0;
        var inv = client.player.getInventory();
        return IntStream.range(0, inv.getContainerSize())
                .map(i -> inv.getItem(i).is(target) ? inv.getItem(i).getCount() : 0)
                .sum();
    }

    private static void plantTrees(ClientGameTestContext context, TestSingleplayerContext world, List<BlockPos> bases) {
        world.getServer().runOnServer(server -> {
            var level = server.overworld();
            var leaves = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
            for (var base : bases) {
                level.setBlockAndUpdate(base.below(), Blocks.DIRT.defaultBlockState());
                for (int y = 0; y < 5; y++) {
                    level.setBlockAndUpdate(base.above(y), Blocks.OAK_LOG.defaultBlockState());
                }
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx != 0 || dz != 0) {
                            level.setBlockAndUpdate(base.offset(dx, 3, dz), leaves);
                        }
                        level.setBlockAndUpdate(base.offset(dx, 4, dz), leaves);
                    }
                }
                level.setBlockAndUpdate(base.above(5), leaves);
            }
        });
        context.waitTicks(5);
    }

    private static void placeStoneVein(ClientGameTestContext context, TestSingleplayerContext world, BlockPos base) {
        world.getServer().runOnServer(server -> {
            var level = server.overworld();
            for (int dx = 0; dx < 3; dx++) {
                for (int dy = 0; dy < 2; dy++) {
                    level.setBlockAndUpdate(base.offset(dx, dy, 0), Blocks.STONE.defaultBlockState());
                }
            }
        });
        context.waitTicks(5);
    }

    private static void buildProtectedHouseFixture(ClientGameTestContext context, TestSingleplayerContext world,
                                                   BlockPos pillarBase) {
        world.getServer().runOnServer(server -> {
            var level = server.overworld();
            level.setBlockAndUpdate(pillarBase, Blocks.OAK_LOG.defaultBlockState());
            level.setBlockAndUpdate(pillarBase.above(), Blocks.OAK_LOG.defaultBlockState());
            level.setBlockAndUpdate(pillarBase.east(), Blocks.CHEST.defaultBlockState());
            level.setBlockAndUpdate(pillarBase.west(), Blocks.OAK_PLANKS.defaultBlockState());
            level.setBlockAndUpdate(pillarBase.north(), Blocks.TORCH.defaultBlockState());
        });
        context.waitTicks(5);
    }
}
