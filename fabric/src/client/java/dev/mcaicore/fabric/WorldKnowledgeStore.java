package dev.mcaicore.fabric;

import dev.mcaicore.Flight;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.util.Util;
import java.util.Properties;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import org.slf4j.Logger;

/**
 * Per-world persistent knowledge store for client-observed crafting tables, furnaces,
 * storage containers, and user/discovered protected zones.
 *
 * <p>Uses atomic single-file persistence under {@code config/mcaicore-knowledge/<worldKey>.properties}
 * with bounded capacity and zero background threads. Every remembered coordinate is revalidated
 * against live loaded chunks before use.
 */
public final class WorldKnowledgeStore {
    public static final int MAX_ENTRIES_PER_CATEGORY = 64;

    public record ProtectedZone(String dimension, BlockPos center, int radius, String label) {
        public ProtectedZone {
            dimension = dimension == null ? "minecraft:overworld" : dimension;
            center = Objects.requireNonNull(center, "center").immutable();
            radius = Math.clamp(radius, 1, 64);
            label = label == null || label.isBlank() ? "ZONE" : label.replaceAll("[^A-Za-z0-9_-]", "_");
        }

        public boolean contains(String dim, BlockPos pos) {
            if (!dimension.equals(dim) || pos == null) return false;
            int dx = pos.getX() - center.getX();
            int dy = pos.getY() - center.getY();
            int dz = pos.getZ() - center.getZ();
            return Math.abs(dy) <= radius && (dx * dx + dz * dz) <= radius * radius;
        }
    }

    public record DimPos(String dimension, BlockPos pos) {
        public DimPos {
            dimension = dimension == null ? "minecraft:overworld" : dimension;
            pos = Objects.requireNonNull(pos, "pos").immutable();
        }
    }

    public record Summary(int craftingTables, int furnaces, int storages, int protectedZones, String worldKey) { }

    private final Path filePath;
    private final String worldKey;
    private final Logger log;
    private final Set<DimPos> craftingTables = new LinkedHashSet<>();
    private final Set<DimPos> furnaces = new LinkedHashSet<>();
    private final Set<DimPos> storages = new LinkedHashSet<>();
    private final List<ProtectedZone> protectedZones = new ArrayList<>();
    private boolean dirty;

    WorldKnowledgeStore(Path configDir, String rawWorldKey, Logger log) {
        this.worldKey = sanitizeWorldKey(rawWorldKey);
        this.filePath = configDir == null ? null : configDir.resolve("mcaicore-knowledge").resolve(this.worldKey + ".properties");
        this.log = log;
        load();
    }

    static String sanitizeWorldKey(String raw) {
        if (raw == null || raw.isBlank()) return "default";
        String cleaned = raw.strip().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
        if (cleaned.length() > 64) cleaned = cleaned.substring(0, 64);
        return cleaned.isBlank() ? "default" : cleaned;
    }

    public void rememberCraftingTable(String dimension, BlockPos pos) {
        if (addBounded(craftingTables, new DimPos(dimension, pos))) dirty = true;
    }

    public void forgetCraftingTable(String dimension, BlockPos pos) {
        if (craftingTables.remove(new DimPos(dimension, pos))) dirty = true;
    }

    public void rememberFurnace(String dimension, BlockPos pos) {
        if (addBounded(furnaces, new DimPos(dimension, pos))) dirty = true;
    }

    public void rememberStorage(String dimension, BlockPos pos) {
        if (addBounded(storages, new DimPos(dimension, pos))) dirty = true;
    }

    public void addProtectedZone(ProtectedZone zone) {
        Objects.requireNonNull(zone, "zone");
        for (ProtectedZone existing : protectedZones) {
            if (existing.dimension().equals(zone.dimension())
                    && existing.center().distSqr(zone.center()) <= 16
                    && existing.radius() >= zone.radius()) {
                return;
            }
        }
        if (protectedZones.size() >= MAX_ENTRIES_PER_CATEGORY) {
            protectedZones.removeFirst();
        }
        protectedZones.add(zone);
        dirty = true;
    }

    public boolean isInsideProtectedZone(String dimension, BlockPos pos) {
        for (ProtectedZone zone : protectedZones) {
            if (zone.contains(dimension, pos)) return true;
        }
        return false;
    }

    /**
     * Finds the nearest remembered crafting table in {@code dimension} within {@code maxRadius}
     * that passes live revalidation; evicts stale entries whose loaded chunk no longer has a table.
     */
    public BlockPos findNearestValidCraftingTable(String dimension, BlockPos origin, int maxRadius,
                                                  Predicate<BlockPos> isLoaded, Predicate<BlockPos> isStillTable) {
        double maxDistSq = (double) maxRadius * maxRadius;
        List<DimPos> stale = new ArrayList<>();
        BlockPos best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (DimPos entry : craftingTables) {
            if (!entry.dimension().equals(dimension)) continue;
            double d = entry.pos().distSqr(origin);
            if (d > maxDistSq) continue;
            if (!isLoaded.test(entry.pos())) continue;
            if (!isStillTable.test(entry.pos())) {
                stale.add(entry);
                continue;
            }
            if (d < bestDistSq) {
                bestDistSq = d;
                best = entry.pos();
            }
        }
        if (!stale.isEmpty()) {
            craftingTables.removeAll(stale);
            dirty = true;
        }
        Flight.event("Perceived", "station", "known", craftingTables.size(), "stale", stale.size(),
                "revalidated", best);
        return best;
    }

    public List<BlockPos> knownCraftingTables(String dimension) {
        return craftingTables.stream()
                .filter(d -> d.dimension().equals(dimension))
                .map(DimPos::pos)
                .sorted(Comparator.comparingInt((BlockPos p) -> p.getX())
                        .thenComparingInt(p -> p.getY())
                        .thenComparingInt(p -> p.getZ()))
                .toList();
    }

    public Summary summary() {
        return new Summary(craftingTables.size(), furnaces.size(), storages.size(), protectedZones.size(), worldKey);
    }

    public void clearAll() {
        craftingTables.clear();
        furnaces.clear();
        storages.clear();
        protectedZones.clear();
        dirty = false;
        if (filePath != null) {
            try {
                Files.deleteIfExists(filePath);
            } catch (IOException ignored) { }
        }
    }

    public void clearProtectedZones() {
        if (!protectedZones.isEmpty()) {
            protectedZones.clear();
            dirty = true;
            saveIfDirty();
        }
    }

    private final Object ioLock = new Object();
    private final AtomicBoolean saveScheduled = new AtomicBoolean(false);
    private volatile String pendingPayload;

    public void saveIfDirty() {
        if (!dirty || filePath == null) return;
        pendingPayload = serializeSnapshot();
        dirty = false;
        if (saveScheduled.compareAndSet(false, true)) {
            Util.nonCriticalIoPool().execute(this::drainAsyncSave);
        }
    }

    private void drainAsyncSave() {
        try {
            while (true) {
                String payload = pendingPayload;
                pendingPayload = null;
                if (payload != null) {
                    writePayload(payload);
                }
                saveScheduled.set(false);
                if (pendingPayload == null || !saveScheduled.compareAndSet(false, true)) {
                    break;
                }
            }
        } catch (RuntimeException ex) {
            saveScheduled.set(false);
            if (log != null) log.warn("MCAICORE async world knowledge save failed", ex);
        }
    }

    public void save() {
        if (filePath == null) return;
        writePayload(serializeSnapshot());
        dirty = false;
    }

    private String serializeSnapshot() {
        StringBuilder out = new StringBuilder(512);
        out.append("# Minecraft AI Core persistent world knowledge\n");
        out.append("version=1\n");
        writeDimPositions(out, "table.", craftingTables);
        writeDimPositions(out, "furnace.", furnaces);
        writeDimPositions(out, "storage.", storages);
        int idx = 0;
        for (ProtectedZone z : protectedZones) {
            out.append("zone.").append(idx++).append('=')
                    .append(z.dimension()).append('|')
                    .append(z.center().getX()).append(',')
                    .append(z.center().getY()).append(',')
                    .append(z.center().getZ()).append('|')
                    .append(z.radius()).append('|')
                    .append(z.label()).append('\n');
        }
        return out.toString();
    }

    private void writePayload(String payload) {
        synchronized (ioLock) {
            try {
                Files.createDirectories(filePath.getParent());
                Path temp = filePath.resolveSibling(filePath.getFileName() + ".tmp");
                try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                    writer.write(payload);
                }
                try {
                    Files.move(temp, filePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException fallback) {
                    Files.move(temp, filePath, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException ex) {
                if (log != null) log.warn("MCAICORE failed to save world knowledge to {}", filePath, ex);
            }
        }
    }

    private void load() {
        if (filePath == null) return;
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(filePath, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (NoSuchFileException absent) {
            return;
        } catch (IOException | IllegalArgumentException malformed) {
            if (log != null) log.warn("MCAICORE malformed world knowledge at {}; starting fresh", filePath, malformed);
            return;
        }

        Map<String, String> sorted = new LinkedHashMap<>();
        props.stringPropertyNames().stream().sorted().forEach(k -> sorted.put(k, props.getProperty(k)));
        for (var entry : sorted.entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue();
            if (key.startsWith("table.")) parseDimPos(val, craftingTables);
            else if (key.startsWith("furnace.")) parseDimPos(val, furnaces);
            else if (key.startsWith("storage.")) parseDimPos(val, storages);
            else if (key.startsWith("zone.")) parseZone(val);
        }
        dirty = false;
    }

    private static void writeDimPositions(StringBuilder out, String prefix, Set<DimPos> items) {
        int idx = 0;
        for (DimPos d : items) {
            out.append(prefix).append(idx++).append('=')
                    .append(d.dimension()).append('|')
                    .append(d.pos().getX()).append(',')
                    .append(d.pos().getY()).append(',')
                    .append(d.pos().getZ()).append('\n');
        }
    }

    private static void parseDimPos(String raw, Set<DimPos> target) {
        if (raw == null || raw.isBlank()) return;
        String[] parts = raw.strip().split("\\|");
        if (parts.length != 2) return;
        String[] xyz = parts[1].split(",");
        if (xyz.length != 3) return;
        try {
            int x = Integer.parseInt(xyz[0].strip());
            int y = Integer.parseInt(xyz[1].strip());
            int z = Integer.parseInt(xyz[2].strip());
            addBounded(target, new DimPos(parts[0].strip(), new BlockPos(x, y, z)));
        } catch (NumberFormatException ignored) { }
    }

    private void parseZone(String raw) {
        if (raw == null || raw.isBlank()) return;
        String[] parts = raw.strip().split("\\|");
        if (parts.length != 4) return;
        String[] xyz = parts[1].split(",");
        if (xyz.length != 3) return;
        try {
            int x = Integer.parseInt(xyz[0].strip());
            int y = Integer.parseInt(xyz[1].strip());
            int z = Integer.parseInt(xyz[2].strip());
            int radius = Integer.parseInt(parts[2].strip());
            if (protectedZones.size() < MAX_ENTRIES_PER_CATEGORY) {
                protectedZones.add(new ProtectedZone(parts[0].strip(), new BlockPos(x, y, z), radius, parts[3].strip()));
            }
        } catch (NumberFormatException ignored) { }
    }

    private static boolean addBounded(Set<DimPos> set, DimPos value) {
        if (set.contains(value)) return false;
        if (set.size() >= MAX_ENTRIES_PER_CATEGORY) {
            var it = set.iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        return set.add(value);
    }
}
