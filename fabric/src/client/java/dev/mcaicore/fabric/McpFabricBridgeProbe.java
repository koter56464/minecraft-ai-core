package dev.mcaicore.fabric;

import dev.mcpfabric.McpFabric;
import dev.mcpfabric.ServerHolder;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.config.McpConfig;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Non-blocking check for usable, authenticated MCPFabric command bridge availability.
 * Queries MCPFabric's own lifecycle/config/router state without HTTP probing or new threads.
 */
public final class McpFabricBridgeProbe {
    private static final String MOD_ID = "mcpfabric";
    private static final String COMMAND_METHOD = "command.run";
    private static volatile boolean transportListening;

    private McpFabricBridgeProbe() {
    }

    /** Called by the pinned bridge's listener lifecycle hooks. */
    public static void onTransportListening(boolean listening) {
        transportListening = listening;
    }

    static boolean isModAndBridgeAvailable() {
        if (!transportListening) return false;
        try {
            if (!FabricLoader.getInstance().isModLoaded(MOD_ID)) {
                return false;
            }
        } catch (RuntimeException unavailable) {
            return false;
        }
        return isAvailable();
    }

    private static boolean isAvailable() {
        return evaluate(true, McpFabric.config(), McpFabric.router(), ServerHolder.isPresent());
    }

    static boolean evaluate(boolean modLoaded, McpConfig config, RpcRouter router, boolean serverPresent) {
        if (!modLoaded || config == null || router == null || !serverPresent) {
            return false;
        }
        if (!config.enableCommands) {
            return false;
        }
        if (!config.requireAuth || config.token == null || config.token.isBlank()) {
            return false;
        }
        if (!("127.0.0.1".equals(config.host) || "::1".equals(config.host)
                || "localhost".equalsIgnoreCase(config.host)) || config.port <= 0 || config.port > 65535) {
            return false;
        }
        return router.has(COMMAND_METHOD);
    }
}
