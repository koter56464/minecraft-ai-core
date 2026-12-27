package dev.mcaicore.fabric;

import java.nio.file.*;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.stats.Stats;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/** Isolated Survival trial. No changes to terrain, loot, inventory or time. */
abstract class DiamondTrial implements FabricClientGameTest {
    abstract void start(ClientGameTestContext ctx);
    abstract boolean step(Minecraft c, int tick);
    abstract String side();
    boolean toolsOnly() { return false; }
    private final boolean delivery = Boolean.getBoolean("mcaicore.duel.returnHome");
    private final int budget = delivery ? 24_000 : 18_000;
    protected BlockPos home;

    @Override public void runTest(ClientGameTestContext ctx) {
        var base = Path.of(System.getProperty("mcaicore.duel.dir"));
        var seed = Long.parseLong(System.getProperty("mcaicore.test.seed"));
        var xyz = System.getProperty("mcaicore.walk.from").split(",");
        var at = new BlockPos(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]));
        home = at;
        try (var world = ctx.worldBuilder().setUseConsistentSettings(false).adjustSettings(s -> {
            s.setWorldType(s.getNormalPresetList().stream()
                    .filter(e -> e.preset() != null && e.preset().is(WorldPresets.NORMAL)).findFirst().orElseThrow());
            s.setSeed(Long.toString(seed));
            s.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
            s.setDifficulty(Difficulty.NORMAL);
            s.setBonusChest(false);
        }).create(); var video = new TrialVideo("diamond")) {
            var server = world.getServer();
            world.getConnection().waitForChunksDownload();
            ctx.waitFor(c -> c.player != null && c.player.onGround(), 240);
            server.runCommand("tp @p " + (at.getX()+.5) + " " + at.getY() + " " + (at.getZ()+.5) + " 0 0");
            ctx.waitFor(c -> at.equals(c.player.blockPosition()) && c.player.onGround(), 160);
            ctx.waitTicks(24);
            Files.writeString(base.resolve(side()+".ready"), at.toString(), StandardOpenOption.CREATE_NEW);
            ctx.waitFor(c -> Files.exists(base.resolve("go")), 1600);
            if (!server.computeOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                System.out.println("DUEL_SETUP seed="+s.overworld().getSeed()+" start="+p.position()+" hp="+p.getHealth()
                        +" mode="+p.gameMode()+" food="+p.getFoodData().getFoodLevel()+" empty="+p.getInventory().isEmpty());
                return p.isAlive() && at.equals(p.blockPosition()) && p.onGround() && p.getInventory().isEmpty()
                        && p.getHealth()==20 && p.getFoodData().getFoodLevel()==20
                        && s.overworld().getSeed()==seed && p.gameMode()==GameType.SURVIVAL
                        && s.getWorldData().getDifficulty()==Difficulty.NORMAL && !s.getWorldGenSettings().options().generateBonusChest();
            })) throw new AssertionError("Invalid initial conditions");
            start(ctx);
            int[] n = {0}, acquired = {-1}, settled = {0}, toolSeen = {0};
            int begin = ctx.computeOnClient(c -> c.player.tickCount);
            System.out.println("DUEL_START "+side()+" ms="+System.currentTimeMillis());
            ctx.waitFor(c -> {
                var p = c.player;
                if (p == null || !p.isAlive()) return true;
                int t = n[0] = p.tickCount - begin;
                video.sample(c, t);
                if (t % 200 == 0) System.out.println("DUEL_PROGRESS t="+t+" pos="+p.blockPosition()+" hp="+p.getHealth()
                        +" food="+p.getFoodData().getFoodLevel()+" inv="+p.getInventory().getNonEquipmentItems().stream()
                        .filter(stack -> !stack.isEmpty()).toList());
                if (toolsOnly()) {
                    // Client crafting predicts the slot change before the server
                    // receives the click. Never use the predicted stack as proof.
                    toolSeen[0] = p.getInventory().countItem(Items.STONE_PICKAXE) > 0 ? toolSeen[0] + 1 : 0;
                    if (toolSeen[0] >= 5) return true;
                }
                boolean carrying = p.getInventory().countItem(Items.DIAMOND)>0;
                if (carrying && acquired[0] < 0) {
                    acquired[0] = t;
                    System.out.println("DUEL_DIAMOND "+side()+" tick="+t+" pos="+p.blockPosition());
                }
                settled[0] = carrying && p.onGround() && at.equals(p.blockPosition()) ? settled[0]+1 : 0;
                if (t >= budget || carrying && (!delivery || settled[0] >= 3)
                        || t % 20 == 0 && Files.exists(base.resolve("stop"))) return true;
                // Give the server time to acknowledge the final position when
                // the goal executor finishes on the first grounded tick.
                return settled[0] == 0 && step(c,t);
            }, budget+500);
            boolean pass = server.computeOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                if (toolsOnly()) {
                    int tools = p.getInventory().countItem(Items.STONE_PICKAXE);
                    int crafted = p.getStats().getValue(Stats.ITEM_CRAFTED, Items.STONE_PICKAXE);
                    System.out.println("TOOLS_END ticks="+n[0]+" alive="+p.isAlive()+" pickaxes="+tools+" crafted="+crafted);
                    return p.isAlive() && tools > 0 && crafted > 0 && n[0] <= budget;
                }
                int mined = p.getStats().getValue(Stats.BLOCK_MINED, Blocks.DIAMOND_ORE)
                        + p.getStats().getValue(Stats.BLOCK_MINED, Blocks.DEEPSLATE_DIAMOND_ORE);
                int count = p.getInventory().countItem(Items.DIAMOND);
                boolean returned = p.onGround() && at.equals(p.blockPosition());
                System.out.println("DUEL_HOME "+side()+" required="+delivery+" returned="+returned
                        +" at="+p.blockPosition()+" target="+at+" grounded="+p.onGround()
                        +" acquired="+acquired[0]+" mined="+mined);
                System.out.println("DUEL_END "+side()+" ticks="+n[0]+" alive="+p.isAlive()+" diamonds="+count
                        +" oreMined="+mined+" hp="+p.getHealth()+" ms="+System.currentTimeMillis());
                return p.isAlive() && count>0 && mined>0 && n[0]<=budget
                        && (!delivery || (returned && acquired[0] >= 0 && acquired[0] < n[0]));
            });
            if (!pass && toolsOnly()) throw new AssertionError("Server did not confirm crafted stone pickaxe");
            if (!pass) throw new AssertionError("Server did not confirm diamond objective, returnHome=" + delivery);
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }
}
