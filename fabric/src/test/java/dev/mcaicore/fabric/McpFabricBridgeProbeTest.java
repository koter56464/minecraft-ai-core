package dev.mcaicore.fabric;

import com.google.gson.JsonNull;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.config.McpConfig;
import org.junit.jupiter.api.Test;
import org.slf4j.helpers.NOPLogger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class McpFabricBridgeProbeTest {
    private static McpConfig validConfig() {
        McpConfig cfg = new McpConfig();
        cfg.host = "127.0.0.1";
        cfg.port = 43177;
        cfg.requireAuth = true;
        cfg.token = "secret-token";
        cfg.enableCommands = true;
        return cfg;
    }

    private static RpcRouter validRouter() {
        RpcRouter router = new RpcRouter();
        router.register("command.run", ctx -> JsonNull.INSTANCE);
        return router;
    }

    @Test
    void acceptsOnlyLoadedAuthenticatedCommandBridgeWithServer() {
        assertTrue(McpFabricBridgeProbe.evaluate(true, validConfig(), validRouter(), true));
    }

    @Test
    void failsClosedWhenModConfigRouterOrServerMissing() {
        assertFalse(McpFabricBridgeProbe.evaluate(false, validConfig(), validRouter(), true));
        assertFalse(McpFabricBridgeProbe.evaluate(true, null, validRouter(), true));
        assertFalse(McpFabricBridgeProbe.evaluate(true, validConfig(), null, true));
        assertFalse(McpFabricBridgeProbe.evaluate(true, validConfig(), validRouter(), false));
    }

    @Test
    void failsClosedWhenCommandsDisabledOrAuthMissingOrPortInvalid() {
        McpConfig noCommands = validConfig();
        noCommands.enableCommands = false;
        assertFalse(McpFabricBridgeProbe.evaluate(true, noCommands, validRouter(), true));

        McpConfig noAuth = validConfig();
        noAuth.requireAuth = false;
        assertFalse(McpFabricBridgeProbe.evaluate(true, noAuth, validRouter(), true));

        McpConfig blankToken = validConfig();
        blankToken.token = "   ";
        assertFalse(McpFabricBridgeProbe.evaluate(true, blankToken, validRouter(), true));

        McpConfig badPort = validConfig();
        badPort.port = 0;
        assertFalse(McpFabricBridgeProbe.evaluate(true, badPort, validRouter(), true));

        McpConfig blankHost = validConfig();
        blankHost.host = " ";
        assertFalse(McpFabricBridgeProbe.evaluate(true, blankHost, validRouter(), true));
    }

    @Test
    void refusesNonLoopbackEmergencyChannel() {
        var config = validConfig();
        config.host = "0.0.0.0";
        assertFalse(McpFabricBridgeProbe.evaluate(true, config, validRouter(), true));
    }

    @Test
    void failsClosedWhenCommandRunNotRegistered() {
        assertFalse(McpFabricBridgeProbe.evaluate(true, validConfig(), new RpcRouter(), true));
    }

    @Test
    void defaultProbeFailsClosedOutsideFabricRuntime() {
        C4Commands commands = new C4Commands(() -> null, NOPLogger.NOP_LOGGER);
        assertFalse(commands.isBridgeEmergencyStopAvailable(true));
    }
}
