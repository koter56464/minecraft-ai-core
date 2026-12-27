package dev.mcaicore.fabric;

import dev.mcaicore.Flight;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.Writer;
import java.lang.ref.WeakReference;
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
import java.util.Properties;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Util;
import org.slf4j.Logger;

/**
 * Per-world persistent knowledge store for client-observed crafting tables, furnaces,
 * storage containers, and user/discovered protected zones.
 *
 * <p>Uses atomic single-file persistence under {@code config/mcaicore-knowledge/<worldKey>.properties}
 * with bounded capacity and the vanilla IO pool. Every remembered coordinate is revalidated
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
            long dx = (long) pos.getX() - center.getX();
            long dy = (long) pos.getY() - center.getY();
            long dz = (long) pos.getZ() - center.getZ();
            return Math.abs(dy) <= radius && (dx * dx + dz * dz) <= radius * radius;
        }

        private boolean covers(ProtectedZone other) {
            int margin = radius - other.radius;
            if (margin < 0 || !dimension.equals(other.dimension)) return false;
            long dx = (long) other.center.getX() - center.getX();
            long dy = (long) other.center.getY() - center.getY();
            long dz = (long) other.center.getZ() - center.getZ();
            return Math.abs(dy) <= margin && dx * dx + dz * dz <= margin * margin;
        }
    }

    public record DimPos(String dimension, BlockPos pos) {
        public DimPos {
            dimension = dimension == null ? "minecraft:overworld" : dimension;
            pos = Objects.requireNonNull(pos, "pos").immutable();
        }
    }

    public record Summary(int craftingTables, int furnaces, int storages, int protectedZones, String worldKey) { }

    // The path and queued write belong to the world, not to one connection. A queued
    // worker holds its lane live until it runs. The registry does not pin old worlds.
    private static final Map<Path, WeakReference<FileState>> FILES = new WeakHashMap<>();

    private static final class FileState {
        final Path path;
        String pending;
        boolean scheduled;

        FileState(Path path) { this.path = path; }
    }

    private static synchronized FileState fileState(Path path) {
        Path canonical;
        try {
            canonical = path.toFile().getCanonicalFile().toPath();
        } catch (IOException | UnsupportedOperationException ignored) {
            canonical = path.toAbsolutePath().normalize();
        }
        var ref = FILES.get(canonical);
        FileState state = ref == null ? null : ref.get();
        if (state == null) {
            state = new FileState(canonical);
            FILES.remove(canonical); // Keep the new state's own path as the weak key.
            FILES.put(canonical, new WeakReference<>(state));
        }
        return state;
    }

    private final FileState file;
    private final String worldKey;
    private final Logger log;
    private final Set<DimPos> craftingTables = new LinkedHashSet<>();
    private final Set<DimPos> furnaces = new LinkedHashSet<>();
    private final Set<DimPos> storages = new LinkedHashSet<>();
    private final List<ProtectedZone> protectedZones = new ArrayList<>();
    private long protectionRevision;
    private boolean dirty;

    WorldKnowledgeStore(Path configDir, String rawWorldKey, Logger log) {
        String legacy = legacyWorldKey(rawWorldKey);
        // A lossy filename cannot identify a world. Keep compatible names for
        // exact keys, and use a separator that the old sanitizer never emitted.
        this.worldKey = rawWorldKey == null || rawWorldKey.isBlank() || legacy.equals(rawWorldKey)
                ? legacy : legacy.substring(0, Math.min(27, legacy.length())) + "~"
                    + java.util.UUID.nameUUIDFromBytes(rawWorldKey.getBytes(StandardCharsets.UTF_8));
        this.file = configDir == null ? null
                : fileState(configDir.resolve("mcaicore-knowledge").resolve(this.worldKey + ".properties"));
        this.log = log;
        if (file != null) synchronized (file) {
            writePending();
            Path old = file.path.resolveSibling(legacy + ".properties");
            if (!legacy.equals(worldKey) && file.pending == null && Files.notExists(file.path) && Files.exists(old)) {
                // Older names could belong to multiple worlds. Carry restrictions
                // forward conservatively, never station observations or writes.
                load(old);
                craftingTables.clear();
                furnaces.clear();
                storages.clear();
                if (log != null) log.info("MCAICORE inherited {} legacy zones for {}", protectedZones.size(), worldKey);
            } else {
                load(file.path);
            }
        }
    }

    private static String legacyWorldKey(String raw) {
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

    /** Never trade an existing protection for a new one. */
    public boolean addProtectedZone(ProtectedZone zone) {
        Objects.requireNonNull(zone, "zone");
        for (ProtectedZone existing : protectedZones) {
            if (existing.covers(zone)) return true;
        }
        protectedZones.removeIf(zone::covers);
        if (protectedZones.size() >= MAX_ENTRIES_PER_CATEGORY) return false;
        protectedZones.add(zone);
        protectionRevision++;
        dirty = true;
        return true;
    }

    public long protectionRevision() { return protectionRevision; }

    List<ProtectedZone> observedZones() { return List.copyOf(protectedZones); }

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
        return findStation(craftingTables, dimension, origin, maxRadius, isLoaded, isStillTable, pos -> true);
    }

    /** Stored coordinates convey no ownership. The caller must validate the live furnace instance. */
    public BlockPos findNearestValidFurnace(String dimension, BlockPos origin, int maxRadius,
                                           Predicate<BlockPos> isLoaded, Predicate<BlockPos> isStillFurnace,
                                           Predicate<BlockPos> canUse) {
        return findStation(furnaces, dimension, origin, maxRadius, isLoaded, isStillFurnace, canUse);
    }

    private BlockPos findStation(Set<DimPos> stations, String dimension, BlockPos origin, int maxRadius,
                                 Predicate<BlockPos> isLoaded, Predicate<BlockPos> valid, Predicate<BlockPos> canUse) {
        double maxDistSq = (double) maxRadius * maxRadius;
        List<DimPos> stale = new ArrayList<>();
        BlockPos best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (DimPos entry : stations) {
            if (!entry.dimension().equals(dimension)) continue;
            double d = entry.pos().distSqr(origin);
            if (d > maxDistSq) continue;
            if (!isLoaded.test(entry.pos())) continue;
            if (!valid.test(entry.pos())) {
                stale.add(entry);
                continue;
            }
            if (d < bestDistSq && canUse.test(entry.pos())) {
                bestDistSq = d;
                best = entry.pos();
            }
        }
        if (!stale.isEmpty()) {
            stations.removeAll(stale);
            dirty = true;
        }
        Flight.event("Perceived", "station", "known", stations.size(), "stale", stale.size(),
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
        if (!protectedZones.isEmpty()) {
            protectedZones.clear();
            protectionRevision++;
        }
        // A persisted empty snapshot prevents reimporting legacy zones.
        save();
    }

    public void clearProtectedZones() {
        if (!protectedZones.isEmpty()) {
            protectedZones.clear();
            protectionRevision++;
            dirty = true;
            saveIfDirty();
        }
    }

    public void saveIfDirty() {
        if (!dirty || file == null) return;
        synchronized (file) {
            file.pending = serializeSnapshot();
            dirty = false;
            if (file.scheduled) return;
            file.scheduled = true;
            try {
                Util.nonCriticalIoPool().execute(() -> {
                    synchronized (file) {
                        file.scheduled = false;
                        writePending();
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException shutdown) {
                file.scheduled = false;
                writePending();
            }
        }
    }

    /** Disconnect barrier. Drain queued work even when the last snapshot cleared dirty. */
    public void flush() {
        if (file == null) return;
        synchronized (file) {
            if (dirty) file.pending = serializeSnapshot();
            dirty = false;
            writePending();
        }
    }

    public void save() {
        dirty = true;
        flush();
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

    private void writePending() {
        if (file.pending != null) {
            Path filePath = file.path;
            try {
                Files.createDirectories(filePath.getParent());
                Path temp = filePath.resolveSibling(filePath.getFileName() + ".tmp");
                try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                    writer.write(file.pending);
                }
                try {
                    Files.move(temp, filePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException fallback) {
                    Files.move(temp, filePath, StandardCopyOption.REPLACE_EXISTING);
                }
                file.pending = null;
            } catch (IOException ex) {
                if (log != null) log.warn("MCAICORE failed to save world knowledge to {}", filePath, ex);
            }
        }
    }

    private void load(Path filePath) {
        Properties props = new Properties();
        // A transient sharing violation must not discard newer zones on an immediate reconnect.
        try (Reader reader = file.pending != null ? new StringReader(file.pending)
                : Files.newBufferedReader(filePath, StandardCharsets.UTF_8)) {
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
                protectionRevision++;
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
