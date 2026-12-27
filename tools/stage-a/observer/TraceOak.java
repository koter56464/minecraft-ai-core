package dev.mcaicore.fabric;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.world.item.Items;
import java.nio.file.*;
import java.util.*;
public class TraceOak implements FabricClientGameTest {
 record Row(long ns,long tick,String task,long epoch,String owner,String status,double x,double y,double z,float yaw,float pitch,float hp,int food,int air,int slot,int logs,int durability,boolean path,boolean sprint,boolean mining,boolean human,int fps,String floor,boolean focus,int width,int height) {}
 public void runTest(ClientGameTestContext ctx){
  var rows=new ArrayList<Row>(15000);
  var core=GameplayTestSupport.core();
  ClientTickEvents.END_CLIENT_TICK.register(c->{
   var p=c.player; var s=core.taskSnapshot();
   if(p==null||s==null||s.activeTaskId()==null||rows.size()>=15000)return;
   rows.add(new Row(System.nanoTime(),s.activeWorldTick(),s.activeTaskId(),s.controlEpoch(),s.owner().name(),s.status().name(),p.getX(),p.getY(),p.getZ(),p.getYRot(),p.getXRot(),p.getHealth(),p.getFoodData().getFoodLevel(),p.getAirSupply(),p.getInventory().getSelectedSlot(),p.getInventory().countItem(Items.OAK_LOG),p.getMainHandItem().getDamageValue(),s.baritone().pathing(),p.isSprinting(),c.gameMode.isDestroying(),s.manualMovementActive(),c.getFps(),c.level.getBlockState(p.blockPosition().below()).getBlock().toString(),
           c.isWindowActive(),c.getWindow().getWidth(),c.getWindow().getHeight()));
  });
  try{new OakReturnGameTest().runTest(ctx);}
  finally{
   var copy=ctx.computeOnClient(c->List.copyOf(rows));
   try(var w=Files.newBufferedWriter(Path.of(System.getProperty("audit.out")+".jsonl"))){
    var json=new com.google.gson.Gson();
    for(var row:copy){w.write(json.toJson(row));w.newLine();}
   }catch(Exception e){throw new RuntimeException(e);}
  }
 }
}
