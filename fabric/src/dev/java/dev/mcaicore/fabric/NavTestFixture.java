package dev.mcaicore.fabric;

import dev.mcaicore.C4SegmentedRoute.Point;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Reproducible disposable fixture definition and identity contract for N1-B4E.
 * Never modifies or accepts arbitrary worlds or the active personal world.
 */
final class NavTestFixture {
    static final String FIXTURE_ID = "mcaicore-n1b4e-nav-fixture-v1";
    static final String MARKER_FILE = "mcaicore-nav-fixture.json";
    static final int SCHEMA_VERSION = 1;

    enum ScenarioId {
        TERMINAL_DESCENT,
        CORNER_DESCENT,
        COLLINEAR_DESCENT,
        FLAT_CONTROL,
        ASCENT_CONTROL,
        PARKOUR
    }

    record Scenario(ScenarioId id, Point start, Point target, List<Point> expectedWaypoints,
                    int descentEdgeIndex, float initialYaw) { }

    record VerificationResult(boolean valid, String reason) { }

    private static final Map<ScenarioId, Scenario> SCENARIOS = new EnumMap<>(ScenarioId.class);
    private static final String GEOMETRY_SHA256;

    static {
        SCENARIOS.put(ScenarioId.TERMINAL_DESCENT, new Scenario(
                ScenarioId.TERMINAL_DESCENT,
                new Point(0, 70, -2),
                new Point(0, 69, 1),
                List.of(new Point(0, 70, -2), new Point(0, 70, -1), new Point(0, 70, 0), new Point(0, 69, 1)),
                2, 0.0f));
        SCENARIOS.put(ScenarioId.CORNER_DESCENT, new Scenario(
                ScenarioId.CORNER_DESCENT,
                new Point(0, 70, -2),
                new Point(1, 69, 1),
                List.of(new Point(0, 70, -2), new Point(0, 70, -1), new Point(0, 70, 0),
                        new Point(0, 69, 1), new Point(1, 69, 1)),
                2, 0.0f));
        SCENARIOS.put(ScenarioId.COLLINEAR_DESCENT, new Scenario(
                ScenarioId.COLLINEAR_DESCENT,
                new Point(0, 70, -2),
                new Point(0, 69, 2),
                List.of(new Point(0, 70, -2), new Point(0, 70, -1), new Point(0, 70, 0),
                        new Point(0, 69, 1), new Point(0, 69, 2)),
                2, 0.0f));
        SCENARIOS.put(ScenarioId.FLAT_CONTROL, new Scenario(
                ScenarioId.FLAT_CONTROL,
                new Point(16, 69, -2),
                new Point(16, 69, 2),
                List.of(new Point(16, 69, -2), new Point(16, 69, -1), new Point(16, 69, 0),
                        new Point(16, 69, 1), new Point(16, 69, 2)),
                -1, 0.0f));
        SCENARIOS.put(ScenarioId.ASCENT_CONTROL, new Scenario(
                ScenarioId.ASCENT_CONTROL,
                new Point(32, 69, -2),
                new Point(32, 70, 2),
                List.of(new Point(32, 69, -2), new Point(32, 69, -1), new Point(32, 69, 0),
                        new Point(32, 70, 1), new Point(32, 70, 2)),
                -1, 0.0f));
        SCENARIOS.put(ScenarioId.PARKOUR, new Scenario(ScenarioId.PARKOUR,
                new Point(40,69,-3), new Point(40,69,4),
                List.of(new Point(40,69,-3),new Point(40,69,-2),new Point(40,69,-1),
                        new Point(40,69,2),new Point(40,69,3),new Point(40,69,4)), -1,0));
        GEOMETRY_SHA256 = computeGeometryHash();
    }

    private NavTestFixture() { }

    static List<Scenario> scenarios() {
        return List.copyOf(SCENARIOS.values());
    }

    static Scenario get(ScenarioId id) {
        return id == null ? null : SCENARIOS.get(id);
    }

    static Scenario parseScenario(String name) {
        if (name == null || name.isBlank()) return null;
        try {
            return SCENARIOS.get(ScenarioId.valueOf(name.strip().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    static String geometrySha256() {
        return GEOMETRY_SHA256;
    }

    static String markerJson() {
        return "{\n"
                + "  \"fixtureId\": \"" + FIXTURE_ID + "\",\n"
                + "  \"schemaVersion\": " + SCHEMA_VERSION + ",\n"
                + "  \"geometrySha256\": \"" + GEOMETRY_SHA256 + "\"\n"
                + "}\n";
    }

    static VerificationResult verifyWorldMarker(Path worldDir) {
        if (worldDir == null) return new VerificationResult(false, "NO_WORLD_DIR");
        Path marker = worldDir.resolve(MARKER_FILE);
        if (!Files.isRegularFile(marker)) return new VerificationResult(false, "MARKER_MISSING");
        try {
            String raw = Files.readString(marker, StandardCharsets.UTF_8);
            boolean hasId = raw.contains("\"" + FIXTURE_ID + "\"");
            boolean hasSchema = raw.contains("\"schemaVersion\": " + SCHEMA_VERSION)
                    || raw.contains("\"schemaVersion\":" + SCHEMA_VERSION);
            boolean hasHash = raw.contains("\"" + GEOMETRY_SHA256 + "\"");
            if (!hasId || !hasSchema || !hasHash) {
                return new VerificationResult(false, "MARKER_MISMATCH");
            }
            return new VerificationResult(true, "OK");
        } catch (Exception ex) {
            return new VerificationResult(false, "MARKER_READ_ERROR");
        }
    }

    static VerificationResult verifyIntegratedServer(MinecraftServer server) {
        if (server == null) return new VerificationResult(false, "NO_INTEGRATED_SERVER");
        if (server.isDedicatedServer()) return new VerificationResult(false, "DEDICATED_SERVER_FORBIDDEN");
        Path worldDir = server.getWorldPath(LevelResource.ROOT);
        return verifyWorldMarker(worldDir);
    }

    /** Builds deterministic lane geometry in Overworld and places the player at scenario start. */
    static boolean prepareScenario(MinecraftServer server, Scenario scenario) {
        if (server == null || scenario == null) return false;
        if (!verifyIntegratedServer(server).valid()) return false;
        ServerLevel level = server.getLevel(Level.OVERWORLD);
        if (level == null) return false;
        buildAllLanes(level);
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) return false;
        return placePlayerAtStart(level, players.getFirst(), scenario);
    }

    static boolean placePlayerAtStart(ServerLevel level, ServerPlayer player, Scenario scenario) {
        Point start = scenario.start();
        player.setSprinting(false);
        player.setShiftKeyDown(false);
        player.setDeltaMovement(0.0, 0.0, 0.0);
        return player.teleportTo(level, start.x() + 0.5, start.y(), start.z() + 0.5,
                java.util.Set.of(), scenario.initialYaw(), 0.0f, true);
    }

    static void buildAllLanes(ServerLevel level) {
        // Lane A/B/C: descent pad around x=-2..3, z=-3..4
        clearVolume(level, -2, 69, -3, 3, 73, 4);
        fillFloor(level, -2, 68, -3, 3, 4);
        // Raised straight approach (0,70,-2) -> (0,70,-1) -> (0,70,0) with 1-block guide curbs
        for (int z = -3; z <= 0; z++) {
            level.setBlockAndUpdate(new BlockPos(0, 69, z), Blocks.SMOOTH_STONE.defaultBlockState());
            level.setBlockAndUpdate(new BlockPos(-1, 70, z), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(new BlockPos(1, 70, z), Blocks.STONE.defaultBlockState());
        }
        level.setBlockAndUpdate(new BlockPos(0, 70, -3), Blocks.STONE.defaultBlockState());

        // Lane D: FLAT_CONTROL at x=16
        clearVolume(level, 14, 69, -3, 18, 73, 4);
        fillFloor(level, 14, 68, -3, 18, 4);

        // Two-cell gap. A lower catch floor allows recovery without a void fall.
        clearVolume(level,38,66,-5,42,74,6);
        fillFloor(level,38,65,-5,42,6);
        fillFloor(level,38,68,-5,42,-1);
        fillFloor(level,38,68,2,42,6);
        // Lane E: ASCENT_CONTROL at x=32
        clearVolume(level, 30, 69, -3, 34, 73, 4);
        fillFloor(level, 30, 68, -3, 34, 4);
        for (int z = 1; z <= 3; z++) {
            for (int x = 31; x <= 33; x++) {
                level.setBlockAndUpdate(new BlockPos(x, 69, z), Blocks.SMOOTH_STONE.defaultBlockState());
            }
        }
    }

    private static void fillFloor(ServerLevel level, int minX, int y, int minZ, int maxX, int maxZ) {
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                level.setBlockAndUpdate(new BlockPos(x, y, z), Blocks.STONE.defaultBlockState());
            }
        }
    }

    private static void clearVolume(ServerLevel level, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    level.setBlockAndUpdate(new BlockPos(x, y, z), Blocks.AIR.defaultBlockState());
                }
            }
        }
    }

    private static String computeGeometryHash() {
        StringBuilder sb = new StringBuilder();
        sb.append(FIXTURE_ID).append('|').append(SCHEMA_VERSION);
        for (ScenarioId id : ScenarioId.values()) {
            Scenario s = SCENARIOS.get(id);
            sb.append('|').append(id.name()).append(':').append(s.descentEdgeIndex());
            for (Point p : s.expectedWaypoints()) {
                sb.append('(').append(p.x()).append(',').append(p.y()).append(',').append(p.z()).append(')');
            }
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
