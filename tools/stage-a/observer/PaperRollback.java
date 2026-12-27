package dev.mcaicore.fabric;
import net.fabricmc.fabric.api.client.gametest.v1.*;
import net.fabricmc.fabric.api.client.gametest.v1.context.*;
import net.minecraft.client.gui.screens.*;
import net.minecraft.client.multiplayer.*;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import com.mojang.blaze3d.platform.InputConstants;
public class PaperRollback implements FabricClientGameTest {
 public void runTest(ClientGameTestContext ctx){
  var core=GameplayTestSupport.core();String addr="127.0.0.1:25843";
  ctx.runOnClient(c->ConnectScreen.startConnecting(new TitleScreen(),c,ServerAddress.parseString(addr),new ServerData("Audit",addr,ServerData.Type.OTHER),false,null));
  ctx.waitFor(c->c.player!=null&&c.level!=null&&c.player.onGround()&&core.taskSnapshot().inputReady(),1200);
  try{java.nio.file.Files.writeString(java.nio.file.Path.of(System.getenv("LAB_PAPER"),"prepare"),"");}catch(Exception e){throw new AssertionError(e);}
  var pos=new BlockPos(2,180,0);
  ctx.waitFor(c->c.level.getBlockState(pos).is(Blocks.OAK_LOG)&&Math.abs(c.player.getY()-180)<.01&&c.player.onGround(),200);
  ctx.waitTicks(25);
  GameplayTestSupport.command(ctx,"mcaicore goal oak_log 1 4");
  ctx.waitFor(c->core.universalGoal().active(),80);
  ctx.waitTicks(220);
  ctx.runOnClient(c->{
   var st=core.universalGoal().state();
   System.out.println("AUDIT_AFTER_DENIAL "+st+" logs="+c.player.getInventory().countItem(Items.OAK_LOG)+" block="+c.level.getBlockState(pos));
   if(st.phase().name().equals("SUCCEEDED")||c.player.getInventory().countItem(Items.OAK_LOG)!=0||!c.level.getBlockState(pos).is(Blocks.OAK_LOG)) throw new AssertionError("Denied action credited or desynced");
  });
  ctx.getInput().pressKey(InputConstants.KEY_F8);
  ctx.waitFor(c->core.taskSnapshot().hold()==dev.mcaicore.ControlManager.HumanHold.EMERGENCY_STOP,5);
  ctx.waitTicks(40);
  ctx.runOnClient(c->{if(core.universalGoal().active())throw new AssertionError("Still active"); System.out.println("AUDIT_STOPPED "+core.taskSnapshot().hold());c.disconnect(new TitleScreen(),false);});
  ctx.waitFor(c->c.level==null,100);
 }
}
