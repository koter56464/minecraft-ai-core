package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public final class AdaptiveAccessGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var failures = new java.util.ArrayList<String>();
        try {
            for (String name : java.util.List.of("alternative", "several", "opening", "sealed", "water", "deficit", "supply", "human", "stop")) {
                if (!exercise(ctx,name)) failures.add(name);
            }
        } finally { ctx.restoreDefaultGameOptions(); }
        if (!failures.isEmpty()) throw new AssertionError("Adaptive cases failed " + failures);
    }

    private static boolean exercise(ClientGameTestContext ctx,String name) {
        var core = GameplayTestSupport.core();
        var home = new BlockPos(0,100,0);
        boolean supply = name.equals("supply"), deficit = name.equals("deficit");
        boolean food = supply || deficit, wet = name.equals("water");
        boolean alternative = name.equals("alternative") || name.equals("several");
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx,world,core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -15 99 -8 19 99 8 stone");
            server.runCommand("fill -15 100 -8 19 106 8 air");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("item replace entity @p hotbar.0 with iron_pickaxe");
            if (food) {
                server.runCommand("setblock 4 100 0 iron_ore");
                server.runOnServer(s -> {
                    var p=s.getPlayerList().getPlayers().getFirst();
                    p.getFoodData().setFoodLevel(13);
                    p.getFoodData().setSaturation(0);
                    if (supply) {
                        var e=new ItemEntity(s.overworld(),-4.5,100,.5,new ItemStack(Items.COOKED_BEEF,2));
                        e.setDeltaMovement(Vec3.ZERO);
                        s.overworld().addFreshEntity(e);
                    }
                });
            } else if (wet) {
                server.runCommand("fill 4 98 -1 6 98 1 stone");
                server.runCommand("fill 4 99 -1 6 99 1 water");
                server.runCommand("setblock 5 100 0 coal_ore");
            } else {
                server.runCommand("fill 7 100 -8 7 106 8 barrier");
                server.runCommand("setblock 9 100 0 coal_ore");
                if (name.equals("several")) server.runCommand("fill 9 100 -3 9 100 3 coal_ore");
                if (alternative) server.runCommand("setblock -13 100 0 coal_ore");
            }
            ctx.waitFor(c -> home.equals(c.player.blockPosition()) && c.player.onGround()
                    && c.player.getInventory().getItem(0).is(Items.IRON_PICKAXE)
                    && (!food || c.player.getFoodData().getFoodLevel()==13),120);
            ctx.waitTicks(24);
            long start=ctx.computeOnClient(c -> c.level.getGameTime());
            System.out.println("ACCESS_BEGIN "+name);
            GameplayTestSupport.command(ctx,food ? "mcaicore goal raw_iron 1 48" : "mcaicore goal coal 1 24");
            if (name.equals("human") || name.equals("stop")) {
                ctx.waitTicks(48);
                boolean stop = name.equals("stop");
                long epoch = ctx.computeOnClient(c -> core.taskSnapshot().controlEpoch());
                boolean active = ctx.computeOnClient(c -> core.universalGoal().active());
                if (stop) ctx.getInput().pressKey(InputConstants.KEY_F8);
                else ctx.getInput().holdKey(InputConstants.KEY_W);
                ctx.waitTicks(3);
                var held = ctx.computeOnClient(c -> core.taskSnapshot());
                if (!stop) ctx.getInput().releaseKey(InputConstants.KEY_W);
                ctx.waitTicks(12);
                ctx.getInput().pressKey(InputConstants.KEY_F9);
                ctx.waitTicks(10);
                var released = ctx.computeOnClient(c -> core.taskSnapshot());
                boolean ok = active && held.controlEpoch()>epoch && held.owner()==ControlOwner.HUMAN
                        && held.hold().name().equals(stop ? "EMERGENCY_STOP" : "CANCELLED")
                        && !held.baritone().issued() && !held.baritone().pathing()
                        && released.owner()==ControlOwner.NONE && released.hold().name().equals("NONE")
                        && !released.baritone().issued() && !released.baritone().pathing()
                        && ctx.computeOnClient(c -> !core.universalGoal().active())
                        && server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().getInventory().countItem(Items.COAL)==0);
                System.out.println("ACCESS_RESULT "+name+" "+ok+" held="+held.hold()+" released="+released.owner());
                return ok;
            }
            if (name.equals("opening")) {
                ctx.waitTicks(48);
                server.runCommand("fill 7 100 -1 7 102 1 air");
            }
            ctx.waitTicks(6);
            for (int i=0;i<80 && ctx.computeOnClient(c -> core.universalGoal().active());i++) ctx.waitTicks(5);
            var snap=ctx.computeOnClient(c -> core.taskSnapshot());
            var state=ctx.computeOnClient(c -> core.universalGoal().state());
            boolean refuse=deficit || name.equals("sealed");
            boolean valid=server.computeOnServer(s -> {
                var p=s.getPlayerList().getPlayers().getFirst();
                int count=p.getInventory().countItem(food?Items.RAW_IRON:Items.COAL);
                return p.isAlive() && count==(refuse?0:1) && (refuse || p.onGround() && p.blockPosition().equals(home))
                        && (!alternative || s.overworld().getBlockState(home.east(9)).is(Blocks.COAL_ORE))
                        && (!deficit || s.overworld().getBlockState(home.east(4)).is(Blocks.IRON_ORE))
                        && (!supply || p.getInventory().countItem(Items.COOKED_BEEF)>0);
            });
            boolean ok=valid && snap.owner()==ControlOwner.NONE && !snap.baritone().issued() && !snap.baritone().pathing()
                    && (refuse ? state.phase()==Phase.FAILED && Integer.valueOf(0).equals(snap.lastTaskConfirmedDelta())
                    && (deficit ? "INSUFFICIENT_RETURN_FOOD" : "NO_ACCESSIBLE_SOURCE").equals(state.reason())
                    : state.phase()==Phase.SUCCEEDED && snap.lastTaskOutcome()==TaskOutcome.COMPLETED_CONFIRMED
                    && Integer.valueOf(1).equals(snap.lastTaskConfirmedDelta()));
            System.out.println("ACCESS_RESULT "+name+" "+ok+" ticks="+ctx.computeOnClient(c -> c.level.getGameTime()-start)
                    +" reason="+state.reason()+" delta="+snap.lastTaskConfirmedDelta());
            if (ctx.computeOnClient(c -> core.universalGoal().active())) ctx.runOnClient(c -> core.guiController().cancelMission());
            return ok;
        }
    }
}
