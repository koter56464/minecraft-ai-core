package lab;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
public final class AuditOther extends JavaPlugin implements Listener {
 private boolean first=true;
 @Override public void onEnable(){getServer().getPluginManager().registerEvents(this,this);}
 @EventHandler public void onBreak(BlockBreakEvent e){
  e.setCancelled(true);
  var b=e.getBlock();
  getLogger().info("AUDIT_CANCELLED type="+b.getType()+" tick="+getServer().getCurrentTick());
  if(first&&b.getType()==Material.OAK_LOG){
   first=false;
   getServer().getScheduler().runTaskLater(this,()->{
    b.setType(Material.AIR);
    var item=b.getWorld().dropItem(b.getLocation().add(.5,.3,.5),new ItemStack(Material.OAK_LOG));
    item.setPickupDelay(10);
    getLogger().info("AUDIT_OTHER changed block and supplied independent log "+item.getUniqueId()+" tick="+getServer().getCurrentTick());
   },3L);
  }
 }
}
