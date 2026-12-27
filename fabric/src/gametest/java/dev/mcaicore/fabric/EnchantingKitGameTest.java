package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.EnchantingPolicy;
import dev.mcaicore.autonomy.RecipeCatalog;
import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EnchantingTableBlock;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/**
 * Controlled Survival GameTests for full enchanted diamond kit workflows:
 * <ul>
 *   <li>{@code enchant_full_kit}: enchants all 6 diamond items at level 30 and equips full armor.</li>
 *   <li>{@code enchant_placement_and_xp}: places enchanting table + valid bookshelves, mines XP ore
 *       to reach required level, enchants, and equips helmet.</li>
 *   <li>{@code obsidian_and_leather}: hunts cows for leather, harvests sugar cane next to water,
 *       casts obsidian from lava + water bucket, mines obsidian, and crafts an enchanting table.</li>
 * </ul>
 */
public final class EnchantingKitGameTest implements FabricClientGameTest {
    private static final long SEED = 461549679033722408L;

    @Override public void runTest(ClientGameTestContext ctx) {
        String scene = System.getProperty("mcaicore.kit.scene", "enchant_full_kit");
        switch (scene) {
            case "enchant_full_kit" -> runEnchantFullKit(ctx);
            case "enchant_placement_and_xp" -> runPlacementAndXp(ctx);
            case "obsidian_and_leather" -> runObsidianAndLeather(ctx);
            default -> throw new IllegalArgumentException("Unknown mcaicore.kit.scene=" + scene);
        }
    }

    private static void setupFlatArena(java.util.function.Consumer<String> cmd) {
        cmd.accept("fill -12 145 -12 12 156 12 air");
        cmd.accept("fill -12 140 -12 12 144 12 stone");
        cmd.accept("fill -12 145 -12 12 149 -12 stone");
        cmd.accept("fill -12 145 12 12 149 12 stone");
        cmd.accept("fill -12 145 -11 -12 149 11 stone");
        cmd.accept("fill 12 145 -11 12 149 11 stone");
        cmd.accept("gamerule advance_time false");
        cmd.accept("gamerule advance_weather false");
        cmd.accept("time set day");
    }

    private static void runEnchantFullKit(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().setUseConsistentSettings(false).adjustSettings(s -> {
            s.setWorldType(s.getNormalPresetList().stream()
                    .filter(e -> e.preset() != null && e.preset().is(WorldPresets.NORMAL)).findFirst().orElseThrow());
            s.setSeed(Long.toString(SEED));
            s.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
            s.setDifficulty(Difficulty.NORMAL);
            s.setBonusChest(false);
        }).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            setupFlatArena(server::runCommand);
            // Place enchanting table at (4, 145, 0) with 15 valid bookshelves around it.
            server.runCommand("setblock 4 145 0 enchanting_table");
            server.runCommand("fill 2 145 -2 6 146 -2 bookshelf"); // 10 north shelves
            server.runCommand("fill 2 145 2 4 146 2 bookshelf");   // 6 south shelves (16 total, air gap at z=-1/1)
            server.runCommand("tp @p 0.5 145 0.5 -90 0");
            server.runCommand("clear @p");
            server.runCommand("xp set @p 50 levels");
            server.runCommand("give @p diamond_pickaxe 1");
            server.runCommand("give @p diamond_sword 1");
            server.runCommand("give @p diamond_helmet 1");
            server.runCommand("give @p diamond_chestplate 1");
            server.runCommand("give @p diamond_leggings 1");
            server.runCommand("give @p diamond_boots 1");
            server.runCommand("give @p lapis_lazuli 24");
            ctx.waitFor(c -> new BlockPos(0, 145, 0).equals(c.player.blockPosition()) && c.player.onGround(), 160);
            ctx.waitTicks(16);
            ctx.runOnClient(c -> core.guiController().resetDefaults());

            float[] minHp = {20.0f};
            GameplayTestSupport.command(ctx, "mcaicore kit diamond_full 30 24");
            ctx.waitFor(c -> core.expeditionBusy(), 100);
            ctx.waitFor(c -> {
                minHp[0] = Math.min(minHp[0], c.player.getHealth());
                return !core.expeditionBusy();
            }, 3600);

            String report = server.computeOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                var h = p.getItemBySlot(EquipmentSlot.HEAD);
                var ch = p.getItemBySlot(EquipmentSlot.CHEST);
                var l = p.getItemBySlot(EquipmentSlot.LEGS);
                var f = p.getItemBySlot(EquipmentSlot.FEET);
                boolean hasPick = false, hasSword = false;
                for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                    var st = p.getInventory().getItem(i);
                    if (st.is(Items.DIAMOND_PICKAXE) && st.isEnchanted()) hasPick = true;
                    if (st.is(Items.DIAMOND_SWORD) && st.isEnchanted()) hasSword = true;
                }
                boolean ok = p.isAlive()
                        && h.is(Items.DIAMOND_HELMET) && h.isEnchanted()
                        && ch.is(Items.DIAMOND_CHESTPLATE) && ch.isEnchanted()
                        && l.is(Items.DIAMOND_LEGGINGS) && l.isEnchanted()
                        && f.is(Items.DIAMOND_BOOTS) && f.isEnchanted()
                        && hasPick && hasSword;
                return ok + "|lvl=" + p.experienceLevel + "|H=" + h.isEnchanted()
                        + "|C=" + ch.isEnchanted() + "|L=" + l.isEnchanted()
                        + "|F=" + f.isEnchanted() + "|pick=" + hasPick + "|sword=" + hasSword;
            });
            System.out.println("KIT_RESULT scene=enchant_full_kit minHp=" + minHp[0] + " " + report);
            if (!report.startsWith("true|")) throw new AssertionError("Full enchanted kit check failed: " + report);
            if (minHp[0] < 20.0f) throw new AssertionError("Unexpected damage: " + minHp[0]);
        }
    }

    private static void runPlacementAndXp(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().setUseConsistentSettings(false).adjustSettings(s -> {
            s.setWorldType(s.getNormalPresetList().stream()
                    .filter(e -> e.preset() != null && e.preset().is(WorldPresets.NORMAL)).findFirst().orElseThrow());
            s.setSeed(Long.toString(SEED));
            s.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
            s.setDifficulty(Difficulty.NORMAL);
            s.setBonusChest(false);
        }).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            setupFlatArena(server::runCommand);
            // Accessible lapis ore wall right next to player for XP harvesting (level 8 -> 16+).
            server.runCommand("fill -6 145 -2 -4 147 2 lapis_ore");
            server.runCommand("tp @p 0.5 145 0.5 -90 0");
            server.runCommand("clear @p");
            server.runCommand("xp set @p 8 levels");
            server.runCommand("give @p enchanting_table 1");
            server.runCommand("give @p bookshelf 5");
            server.runCommand("give @p iron_pickaxe 1");
            server.runCommand("give @p diamond_helmet 1");
            server.runCommand("give @p lapis_lazuli 4");
            ctx.waitFor(c -> new BlockPos(0, 145, 0).equals(c.player.blockPosition()) && c.player.onGround(), 160);
            ctx.waitTicks(16);
            ctx.runOnClient(c -> core.guiController().resetDefaults());

            var order = new ExpeditionOrder("minecraft:diamond_helmet", 1, 20, java.util.List.of(),
                    EquipmentSlot.HEAD, 0, 10);
            boolean started = ctx.computeOnClient(c -> core.submitExpedition(java.util.List.of(order)));
            if (!started) throw new AssertionError("Failed to start placement+XP expedition");
            ctx.waitFor(c -> !core.expeditionBusy(), 3600);

            String report = server.computeOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                var h = p.getItemBySlot(EquipmentSlot.HEAD);
                var lvl = s.overworld();
                int tables = 0, maxValidShelves = 0;
                for (int x = -11; x <= 11; x++) {
                    for (int z = -11; z <= 11; z++) {
                        BlockPos bp = new BlockPos(x, 145, z);
                        if (lvl.getBlockState(bp).is(Blocks.ENCHANTING_TABLE)) {
                            tables++;
                            int valid = 0;
                            for (BlockPos off : EnchantingTableBlock.BOOKSHELF_OFFSETS) {
                                if (EnchantingTableBlock.isValidBookShelf(lvl, bp, off)) valid++;
                            }
                            maxValidShelves = Math.max(maxValidShelves, valid);
                        }
                    }
                }
                boolean ok = p.isAlive() && h.is(Items.DIAMOND_HELMET) && h.isEnchanted()
                        && tables >= 1 && maxValidShelves >= EnchantingPolicy.requiredBookshelves(10);
                return ok + "|tables=" + tables + "|shelves=" + maxValidShelves
                        + "|H=" + h.isEnchanted() + "|lvl=" + p.experienceLevel;
            });
            System.out.println("KIT_RESULT scene=enchant_placement_and_xp " + report);
            if (!report.startsWith("true|")) throw new AssertionError("Placement+XP check failed: " + report);
        }
    }

    private static void runObsidianAndLeather(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().setUseConsistentSettings(false).adjustSettings(s -> {
            s.setWorldType(s.getNormalPresetList().stream()
                    .filter(e -> e.preset() != null && e.preset().is(WorldPresets.NORMAL)).findFirst().orElseThrow());
            s.setSeed(Long.toString(SEED));
            s.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
            s.setDifficulty(Difficulty.NORMAL);
            s.setBonusChest(false);
        }).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            setupFlatArena(server::runCommand);
            // Stationary lava pool enclosed by stone rim on east side (forces ObsidianHarvester casting).
            server.runCommand("fill 5 144 -2 9 144 2 stone");
            server.runCommand("fill 6 144 -1 8 144 1 lava");
            // Sugar cane beside water on north side (on dirt so MC keeps it planted).
            server.runCommand("fill -4 144 -6 -2 144 -6 water");
            server.runCommand("fill -4 144 -5 -2 144 -5 dirt");
            server.runCommand("setblock -4 145 -5 sugar_cane");
            server.runCommand("setblock -3 145 -5 sugar_cane");
            server.runCommand("setblock -2 145 -5 sugar_cane");
            // Two cows on west side.
            server.runCommand("summon cow -6 145 4 {PersistenceRequired:1b}");
            server.runCommand("summon cow -5 145 5 {PersistenceRequired:1b}");
            server.runCommand("tp @p 0.5 145 0.5 -90 0");
            server.runCommand("clear @p");
            server.runCommand("give @p diamond_pickaxe 1");
            server.runCommand("give @p iron_sword 1");
            server.runCommand("give @p water_bucket 1");
            server.runCommand("give @p diamond 2");
            server.runCommand("give @p obsidian 3");
            server.runCommand("give @p crafting_table 1");
            ctx.waitFor(c -> new BlockPos(0, 145, 0).equals(c.player.blockPosition()) && c.player.onGround(), 160);
            ctx.waitTicks(16);
            ctx.runOnClient(c -> core.guiController().resetDefaults());

            GameplayTestSupport.command(ctx, "mcaicore goal enchanting_table 1 20");
            ctx.waitFor(c -> core.universalGoal().active()
                    || core.universalGoal().state().phase() == UniversalGoalMission.Phase.FAILED, 100);
            ctx.waitFor(c -> !core.universalGoal().active(), 4800);

            var state = ctx.computeOnClient(c -> core.universalGoal().state());
            boolean hasTable = server.computeOnServer(s ->
                    s.getPlayerList().getPlayers().getFirst().getInventory().countItem(Items.ENCHANTING_TABLE) >= 1);
            System.out.println("KIT_RESULT scene=obsidian_and_leather state=" + state + " hasTable=" + hasTable);
            if (!hasTable || state.phase() != UniversalGoalMission.Phase.SUCCEEDED) {
                throw new AssertionError("Obsidian+leather enchanting_table failed: " + state + " hasTable=" + hasTable);
            }
        }
    }
}
