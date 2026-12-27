package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager.HumanHold;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** Opt-in test only. The disposable loopback range supplies no agent or proof protocol. */
public final class PaperRangeGameTest implements FabricClientGameTest {
    private static final BlockPos HOME = new BlockPos(8,100,8);
    private ClientGameTestContext ctx;
    private MinecraftAiCoreClient core;
    private void server(String cmd) {
        ctx.runOnClient(c -> c.player.connection.sendCommand("p02 " + cmd));
    }
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    private static int ore(Minecraft c, int center) {
        int count = 0;
        for (int x=center-1; x<=center+21; x++) for (int y=100;y<=101;y++) for (int z=7;z<=18;z++)
            if (c.level.getBlockState(new BlockPos(x,y,z)).is(Blocks.COAL_ORE)) count++;
        return count;
    }

    @Override public void runTest(ClientGameTestContext context) {
        ctx = context;
        core = GameplayTestSupport.core();
        String addr = "127.0.0.1:25773";
        ctx.runOnClient(c -> ConnectScreen.startConnecting(new TitleScreen(), c, ServerAddress.parseString(addr),
                new ServerData("P02 local lab", addr, ServerData.Type.OTHER), false, null));
        ctx.waitFor(c -> c.player != null && c.level != null && c.player.onGround() && HOME.equals(c.player.blockPosition())
                && core.taskSnapshot()!=null && core.taskSnapshot().inputReady(), 1200);
        ctx.waitTicks(24);
        GameplayTestSupport.command(ctx, "mcaicore home set");
        GameplayTestSupport.command(ctx, "mcaicore home status");
        ctx.runOnClient(c -> check(HOME.equals(core.recordedMissionHome()), "HOME not applied"));
        var errors = new ArrayList<String>();
        try {
            for (String id : System.getProperty("p02.cases",
                    "2,12,2 full,2 outside,4,9 tp,9,10,2 deny,2 other,1,3 4,3 scaffold,5,7,8,11,13,6").split(",")) {
                try {
                    execute(id);
                    System.out.println("P02_PASS " + id);
                } catch (AssertionError | RuntimeException e) {
                    var detail = id + " " + e + " " + ctx.computeOnClient(c -> core.universalGoal().state());
                    System.out.println("P02_FAIL " + detail);
                    errors.add(detail);
                    if (ctx.computeOnClient(c -> c.player == null || c.level == null)) break;
                    ctx.getInput().pressKey(InputConstants.KEY_F8);
                    ctx.waitTicks(4);
                    ctx.getInput().pressKey(InputConstants.KEY_F9);
                    ctx.waitTicks(22);
                }
            }
        } finally {
            ctx.runOnClient(c -> c.disconnect(new TitleScreen(), false));
            ctx.waitFor(c -> c.level == null, 100);
        }
        check(errors.isEmpty(), errors.toString());
    }

    private void execute(String id) {
        System.out.println("P02_START " + id);
        int n = Integer.parseInt(id.split(" ")[0]);
        int center = id.equals("2 outside") ? 105 : 8;
        server(id);
        ctx.waitTicks(22);
        ctx.waitFor(c -> c.player.onGround() && c.player.blockPosition().equals(new BlockPos(center,100,8))
                && core.taskSnapshot().inputReady() && core.taskSnapshot().owner() == ControlOwner.NONE, 150);
        ctx.runOnClient(c -> check(HOME.equals(core.recordedMissionHome()), "Test changed HOME"));
        if (n == 6) {
            server("hunt");
            ctx.waitFor(c -> c.player.getFoodData().getFoodLevel() <= 8 && core.foodSurvival().active(), 150);
            ctx.waitFor(c -> c.player.getInventory().countItem(Items.BEEF) + c.player.getInventory().countItem(Items.COOKED_BEEF) > 0
                    || c.player.getFoodData().getFoodLevel() > 12, 680);
            ctx.waitFor(c -> c.player.getFoodData().getFoodLevel() > 8, 820);
            ctx.waitFor(c -> !core.foodSurvival().active() && core.taskSnapshot().owner()==ControlOwner.NONE, 1100);
            ctx.waitTicks(15);
            ctx.runOnClient(c -> check(HOME.equals(c.player.blockPosition()) && c.player.onGround()
                    && c.player.getFoodData().getFoodLevel()>12 && !core.taskSnapshot().baritone().issued()
                    && "FOOD_REPLENISHED".equals(core.taskSnapshot().lastTaskReason()), "Hunt did not return " + core.taskSnapshot()));
            System.out.println("P02_HUNT_HOME");
            return;
        }
        String goal = switch(n) {
            case 1 -> "oak_log 15 24";
            case 2 -> id.equals("2 deny") || id.equals("2 other") ? "coal 1 16" : "coal 6 16";
            case 3 -> "diamond 1 32";
            case 4 -> "coal 2 20";
            case 5 -> "coal 18 16";
            case 7 -> "coal 12 16";
            case 8,9 -> "coal 18 24";
            case 10 -> "coal 2 24";
            case 11 -> "coal 1 24";
            case 12 -> "coal 2 16";
            case 13 -> "iron_ingot 3 12";
            default -> throw new AssertionError("case " + id);
        };
        var prev = ctx.computeOnClient(c -> core.taskSnapshot().lastTaskId());
        int before = ctx.computeOnClient(c -> ore(c, center));
        int amount = Integer.parseInt(goal.split(" ")[1]);
        GameplayTestSupport.command(ctx,"mcaicore goal " + goal);
        ctx.waitFor(c -> core.universalGoal().active() || !Objects.equals(prev, core.taskSnapshot().lastTaskId()), 100);
        if (n == 11) {
            ctx.waitFor(c -> c.player.getBlockX()==11 && c.player.getY()>=101
                    && Math.abs(c.player.getBlockZ()-8)<=1 && !c.player.onGround(), 140);
            System.out.println("P02_DIRECT_HURDLE_PASS");
        }
        if (n == 8) {
            ctx.waitFor(c -> c.gameMode.isDestroying(), 240);
            ctx.getInput().pressKey(o -> o.keyInventory);
            ctx.waitFor(c -> c.gui.screen() instanceof net.minecraft.client.gui.screens.inventory.InventoryScreen, 20);
            int start = ctx.computeOnClient(c -> ore(c,center));
            ctx.waitFor(c -> ore(c,center)<start && c.gui.screen() instanceof net.minecraft.client.gui.screens.inventory.InventoryScreen, 100);
            ctx.getInput().pressKey(InputConstants.KEY_ESCAPE);
            ctx.waitTicks(3);
            int mid = ctx.computeOnClient(c -> ore(c,center));
            ctx.runOnClient(c -> c.gui.setScreen(new net.minecraft.client.gui.screens.ChatScreen("", true)));
            ctx.waitFor(c -> ore(c,center)<mid && c.gui.screen() instanceof net.minecraft.client.gui.screens.ChatScreen, 100);
            ctx.getInput().pressKey(InputConstants.KEY_ESCAPE);
            System.out.println("P02_GUI_PROGRESS_PASS");
        }
        if (id.equals("9")) {
            ctx.waitFor(c -> c.gameMode.isDestroying(), 240);
            ctx.getInput().holdKey(InputConstants.KEY_F8);
            ctx.waitTicks(2);
            ctx.getInput().pressKey(InputConstants.KEY_F9);
            ctx.waitTicks(2);
            ctx.runOnClient(c -> check(core.taskSnapshot().hold()==HumanHold.EMERGENCY_STOP && !core.universalGoal().active(),
                    "F9 released a held F8"));
            ctx.getInput().releaseKey(InputConstants.KEY_F8);
            ctx.waitTicks(3);
            ctx.getInput().pressKey(InputConstants.KEY_F9);
            ctx.waitTicks(30);
            ctx.runOnClient(c -> check(core.taskSnapshot().hold()==HumanHold.NONE && !core.universalGoal().active()
                    && ore(c,center)==before && !c.gameMode.isDestroying(), "Revival or unsolicited break"));
            return;
        }
        ctx.waitFor(c -> !core.universalGoal().active(), n==13 ? 1350 : 930);
        ctx.waitTicks(n==10 ? 80 : 24);
        ctx.runOnClient(c -> {
            var st = core.universalGoal().state();
            var snap = core.taskSnapshot();
            int left = ore(c,center);
            System.out.println("P02_RESULT " + id + " " + st + " outcome=" + snap.lastTaskOutcome()
                    + " delta=" + snap.lastTaskConfirmedDelta() + " ores=" + before + "->" + left
                    + " pos=" + c.player.blockPosition() + " food=" + c.player.getFoodData().getFoodLevel());
            check(!core.universalGoal().active() && snap.activeTaskId()==null && !snap.baritone().issued()
                    && !snap.baritone().pathing() && !c.gameMode.isDestroying() && HOME.equals(core.recordedMissionHome()), "Control left active");
            check(Integer.valueOf(0).equals(snap.lastTaskConfirmedDelta()), "Strict credit on Paper");
            if (id.equals("2 outside") || id.equals("2 full")) {
                String reason = id.endsWith("full") ? "INVENTORY_FULL" : "PLAYER_OUTSIDE_HOME_RADIUS";
                check(before==6 && left==6 && st.phase()==Phase.FAILED && reason.equals(st.reason()), "Unsafe refusal");
            } else if (id.equals("9 tp")) {
                check(st.phase()==Phase.CANCELLED && st.reason().equals("SERVER_TELEPORT") && before-left==1, "Stale work after TP");
            } else if (id.equals("2 other") || id.equals("2 deny")) {
                check(st.phase()==Phase.FAILED && "SERVER_BREAK_ROLLBACK".equals(st.reason()), "False credit on cancelled break");
                check(id.endsWith("other") ? left==0 && c.player.getInventory().countItem(Items.COAL)==1 : left==1, "Bad fixture");
            } else {
                check(st.phase()==Phase.SUCCEEDED && st.currentCount()==amount && snap.lastTaskOutcome()==TaskOutcome.COMPLETED_HEURISTIC
                        && HOME.equals(c.player.blockPosition()) && c.player.onGround(), "Unconfirmed or not HOME");
                if (goal.startsWith("coal")) check(before-left==amount && c.player.getInventory().countItem(Items.COAL)==amount, "Quota mismatch");
                if (id.equals("3 scaffold")) check(c.player.getInventory().countItem(Items.COBBLESTONE)<16
                        && c.level.getBlockState(HOME.west(24)).is(Blocks.DIAMOND_ORE), "Unverified scaffold exit");
                if (n==4) check(c.level.getBlockState(HOME.east(13)).is(Blocks.COAL_ORE), "Unnecessary distant target");
                if (n==11) check(c.level.getBlockState(HOME.east(3)).is(Blocks.COAL_ORE)
                        && c.level.getBlockState(HOME.south(9)).is(Blocks.COAL_ORE)
                        && c.level.getBlockState(HOME.east(3).south()).is(Blocks.CHEST), "Protected cell changed");
                if (n==7 || n==13) check(c.player.getFoodData().getFoodLevel()>12, "Did not eat");
                if (n==13) check(c.player.getInventory().countItem(Items.COAL)==0
                        && c.player.getInventory().countItem(Items.IRON_INGOT)==3, "Bad smelt");
            }
        });
    }
}
