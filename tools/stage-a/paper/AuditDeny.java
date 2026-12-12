package lab;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.plugin.java.JavaPlugin;
public final class AuditDeny extends JavaPlugin implements Listener {
 private int n;
 @Override public void onEnable(){getServer().getPluginManager().registerEvents(this,this);}
 @EventHandler public void onBreak(BlockBreakEvent e){
  e.setCancelled(true);
  getLogger().info("AUDIT_DENY count="+(++n)+" type="+e.getBlock().getType()+" tick="+getServer().getCurrentTick());
 }
}
