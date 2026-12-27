package dev.mcaicore.fabric;
import java.nio.file.*;
import dev.mcaicore.ControlOwner;
import net.fabricmc.fabric.api.client.gametest.v1.*;
import net.fabricmc.fabric.api.client.gametest.v1.context.*;
import net.minecraft.client.gui.screens.*;
import net.minecraft.client.multiplayer.*;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
public class PaperSmoke implements FabricClientGameTest {
    private static void signal(String name) {
        try { Files.writeString(Path.of(System.getenv("LAB_PAPER"), name), ""); }
        catch(Exception e){throw new AssertionError(e);}
    }
    public void runTest(ClientGameTestContext ctx) {
        var core=GameplayTestSupport.core();
        String addr="127.0.0.1:25843";
        ctx.runOnClient(c -> ConnectScreen.startConnecting(new TitleScreen(),c,ServerAddress.parseString(addr),new ServerData("Guard smoke",addr,ServerData.Type.OTHER),false,null));
        ctx.waitFor(c -> c.player!=null && c.level!=null && c.player.onGround() && core.taskSnapshot().inputReady(),1200);
        signal("prepare");
        ctx.waitFor(c -> Math.abs(c.player.getY()-180)<0.01 && Math.abs(c.player.getX()-.5)<.05 && Math.abs(c.player.getZ()-.5)<.05 && c.player.onGround(),150);
        ctx.waitTicks(10);
        signal("spawn");
        ctx.waitFor(c -> core.guiController().snapshot().recentTrace().stream().anyMatch(s -> s.contains("melee attempt")),140);
        ctx.waitFor(c -> core.guiController().snapshot().recentTrace().stream().anyMatch(s -> s.contains("melee unconfirmed")),60);
        ctx.runOnClient(c -> {
            if(core.guiController().snapshot().recentTrace().stream().anyMatch(s -> s.contains("damage_observed") || s.contains("death_confirmed"))) throw new AssertionError("False damage");
        });
        signal("allow");
        ctx.waitFor(c -> core.guiController().snapshot().recentTrace().stream().anyMatch(s -> s.contains("death_confirmed")),180);
        org.slf4j.LoggerFactory.getLogger(getClass()).info("PAPER_MELEE_PASS invulnerable then vulnerable");
        ctx.runOnClient(c -> c.disconnect(new TitleScreen(),false));
        ctx.waitFor(c -> c.level == null,100);
    }
}
