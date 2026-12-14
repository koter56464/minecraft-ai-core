package dev.mcaicore.fabric;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.mcaicore.StatusSnapshot;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.google.common.util.concurrent.SettableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.util.Util;
import org.slf4j.LoggerFactory;

/** Local progress and a bounded, rolling view of the existing behavioral recorder. */
final class ManualTestEvidence {
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final long WINDOW_NS = TimeUnit.SECONDS.toNanos(15);
    private static final long RING_NS = TimeUnit.SECONDS.toNanos(26); // retains a preceding 10 s keyframe
    private static final long RING_BYTES = 48L << 20;
    private static final long TRACE_BYTES = 256L << 20;
    private static final int BATCH = 256;
    private static final int MAX_PENDING_BATCHES = 32;
    private static final int MAX_OPEN_NOTES = 16;

    enum Manual { PASS, FAIL, SKIP }
    enum Automatic { PENDING, PASS, FAIL, STOPPED, INTERRUPTED, NOT_APPLICABLE }
    enum Phase { PREPARING, RUNNING, FINISHED, STOPPED, INTERRUPTED }

    static final class Attempt {
        final String id = UUID.randomUUID().toString();
        final String scenario;
        final String started = Instant.now().toString();
        final StatusSnapshot initialState;
        Phase phase = Phase.PREPARING;
        Automatic automatic;
        Manual manual;
        String reason;
        String restored;
        String ended;
        long eventsDropped;

        Attempt(ManualTestCatalog.Scenario scenario, StatusSnapshot initialState) {
            this.scenario = scenario.id();
            this.initialState = initialState;
            automatic = scenario.automated() ? Automatic.PENDING : Automatic.NOT_APPLICABLE;
        }

        boolean active() { return phase == Phase.PREPARING || phase == Phase.RUNNING; }
        Path path() { return Path.of("attempts", id); }
    }

    private record Sample(long ns, FlightJournal.Event event) { }
    private record Progress(String selection) { }
    private final class Note {
        final String id = UUID.randomUUID().toString();
        final String attemptId;
        final String scenario;
        final String text;
        final String utc = Instant.now().toString();
        final String recordingId = runId;
        final long capturedNs;
        final long worldGameTick;
        final StatusSnapshot bot;
        final boolean beforeComplete;
        final long fromNs;
        final long throughNs;
        String after = "CAPTURING";
        long afterObservedNs;
        long eventsDropped;
        transient Trace trace;

        Note(Attempt attempt, String text, long ns, long worldGameTick, StatusSnapshot bot) {
            attemptId = attempt.id;
            scenario = attempt.scenario;
            this.text = text;
            capturedNs = ns;
            this.worldGameTick = worldGameTick;
            this.bot = bot;
            fromNs = ns - WINDOW_NS;
            throughNs = ns + WINDOW_NS;
            beforeComplete = attachedAt <= fromNs && lastBudgetEviction < fromNs;
            trace = new Trace(attempt.path().resolve("notes").resolve(id).resolve("flight"));
        }
    }

    private final Path root;
    private final Executor io;
    private final String runId = UUID.randomUUID().toString().replace("-", "");
    private final LongSupplier clock;
    private final long origin;
    private final ArrayDeque<Sample> ring = new ArrayDeque<>();
    private final List<Note> notes = new ArrayList<>();
    private Attempt lastFinished, precedingFinished;
    private final Map<String,Attempt> latest = new LinkedHashMap<>();
    private final AtomicInteger pendingBatches = new AtomicInteger();
    private Trace attemptTrace;
    private long attachedAt, ringBytes, lastBudgetEviction, lastFlush;
    private String selection;
    private boolean seenFrame;
    private volatile String error;

    ManualTestEvidence(Path root, String fallback) throws IOException {
        this(root, fallback, Util.nonCriticalIoPool(), System::nanoTime);
    }

    ManualTestEvidence(Path root, String fallback, Executor io, LongSupplier clock) throws IOException {
        this.root = root;
        this.io = MoreExecutors.newSequentialExecutor(io);
        this.clock = clock;
        this.origin = clock.getAsLong();
        Files.createDirectories(root);
        Path progress = root.resolve("progress.json");
        selection = Files.exists(progress) ? JSON.fromJson(Files.readString(progress), Progress.class).selection : fallback;
        Path history = root.resolve("attempts");
        if (Files.isDirectory(history)) {
            try (var dirs = Files.list(history)) {
                for (Path dir : dirs.filter(Files::isDirectory).toList()) recover(dir);
            }
        }
        attach();
    }

    private void recover(Path dir) throws IOException {
        Path file = dir.resolve("attempt.json");
        if (!Files.isRegularFile(file)) return;
        Attempt attempt = JSON.fromJson(Files.readString(file), Attempt.class);
        if (!attempt.path().getFileName().equals(dir.getFileName())) throw new IOException("Attempt ID mismatch");
        if (attempt.active()) {
            attempt.phase = Phase.INTERRUPTED;
            if (attempt.automatic == Automatic.PENDING) attempt.automatic = Automatic.INTERRUPTED;
            attempt.reason = "CLIENT_RESTARTED";
            attempt.ended = Instant.now().toString();
            save(attempt);
        }
        remember(attempt);
        latest.merge(attempt.scenario, attempt, (a, b) -> a.started.compareTo(b.started) > 0 ? a : b);
        Path noteDir = dir.resolve("notes");
        if (!Files.isDirectory(noteDir)) return;
        try (var paths = Files.walk(noteDir, 2)) {
            for (Path meta : paths.filter(p -> p.getFileName().toString().equals("note.json")).toList()) {
                var old = com.google.gson.JsonParser.parseString(Files.readString(meta)).getAsJsonObject();
                if (old.get("after").getAsString().equals("CAPTURING")) {
                    old.addProperty("after", "CLIENT_RESTARTED");
                    write(root.relativize(meta), old);
                }
            }
        }
    }

    void attach() {
        attachedAt = now();
        lastBudgetEviction = Long.MIN_VALUE;
        seenFrame = false;
    }

    private long now() { return clock.getAsLong() - origin; }
    private void remember(Attempt attempt) {
        if (attempt.ended == null) return;
        if (lastFinished == null || attempt.started.compareTo(lastFinished.started) > 0) {
            precedingFinished = lastFinished;
            lastFinished = attempt;
        } else if (precedingFinished == null || attempt.started.compareTo(precedingFinished.started) > 0) {
            precedingFinished = attempt;
        }
    }

    Attempt previousFinished(Attempt current) {
        return current == lastFinished ? precedingFinished : lastFinished;
    }

    Path reportFolder() { return root.resolve("exports"); }

    Path latestZip() throws IOException {
        var folder = reportFolder();
        if (!Files.isDirectory(folder)) return null;
        try (var files = Files.list(folder)) {
            return files.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".zip"))
                    .map(p -> p.toFile()).max(java.util.Comparator.comparingLong(java.io.File::lastModified))
                    .map(java.io.File::toPath).orElse(null);
        }
    }

    void metrics(Attempt attempt, ManualTestMetrics.Summary summary) {
        write(attempt.path().resolve("metrics.json"), summary);
    }

    String selection() { return selection; }
    String error() { return error; }
    boolean hasOpenNotes() { return !notes.isEmpty(); }
    Attempt latest(String scenario) { return latest.get(scenario); }

    void select(String scenario) {
        selection = scenario;
        write(Path.of("progress.json"), new Progress(scenario));
    }

    void begin(Attempt attempt) {
        latest.put(attempt.scenario, attempt);
        attemptTrace = new Trace(attempt.path().resolve("flight"));
        for (Sample sample : from(now())) attemptTrace.add(sample);
        save(attempt);
    }

    void finish(Attempt attempt) {
        attemptTrace.flush();
        attempt.eventsDropped = attemptTrace.dropped;
        attemptTrace = null;
        attempt.ended = Instant.now().toString();
        remember(attempt);
        save(attempt);
    }

    void navigation(Attempt attempt, byte[] payload) {
        if (payload == null) return;
        Path target = root.resolve(attempt.path()).resolve("navigation.json");
        enqueue(() -> {
            Files.createDirectories(target.getParent());
            atomic(target, tmp -> Files.write(tmp, payload));
        });
    }

    void save(Attempt attempt) { write(attempt.path().resolve("attempt.json"), attempt); }

    boolean note(Attempt attempt, String text, long worldGameTick, StatusSnapshot bot) {
        long ns = now();
        if (notes.size() >= MAX_OPEN_NOTES) {
            // The text still stays local and is durable even if too many windows overlap.
            Note note = new Note(attempt, text, ns, worldGameTick, bot);
            note.after = "WINDOW_LIMIT";
            for (Sample sample : from(note.fromNs)) note.trace.add(sample);
            note.trace.flush();
            note.eventsDropped = note.trace.dropped;
            save(note);
            return false;
        }
        Note note = new Note(attempt, text, ns, worldGameTick, bot);
        for (Sample sample : from(note.fromNs)) note.trace.add(sample);
        note.trace.flush();
        notes.add(note);
        save(note);
        return true;
    }

    private void save(Note note) {
        write(note.trace.directory.resolveSibling("note.json"), note);
    }

    private List<Sample> from(long ns) {
        var prefix = new ArrayList<Sample>();
        for (Sample sample : ring) {
            if (sample.ns <= ns && "WorldKeyframe".equals(sample.event.kind())) prefix.clear();
            prefix.add(sample);
        }
        return prefix;
    }

    void capture(FlightJournal.Event event) {
        long ns = now();
        if (!seenFrame && "WorldKeyframe".equals(event.kind())) {
            attachedAt = ns;
            seenFrame = true;
        }
        if (!seenFrame) return; // Scope starts at the fixture's first observation.
        Sample sample = new Sample(ns, event);
        ring.addLast(sample);
        ringBytes += event.weight();
        while (ringBytes > RING_BYTES || (!ring.isEmpty() && ring.getFirst().ns < ns - RING_NS)) {
            boolean overflow = ringBytes > RING_BYTES;
            Sample evicted = ring.removeFirst();
            ringBytes -= evicted.event.weight();
            if (overflow) lastBudgetEviction = evicted.ns;
        }
        if (attemptTrace != null) attemptTrace.add(sample);
        for (Note note : notes) {
            if (ns > note.throughNs) continue;
            note.trace.add(sample);
            note.afterObservedNs = ns;
        }
    }

    void tick() {
        long ns = now();
        if (ns - lastFlush >= TimeUnit.SECONDS.toNanos(1)) {
            if (attemptTrace != null) attemptTrace.flush();
            for (Note note : notes) {
                note.trace.flush();
                note.eventsDropped = note.trace.dropped;
                save(note);
            }
            lastFlush = ns;
        }
        notes.removeIf(note -> {
            if (ns < note.throughNs) return false;
            end(note, ns - note.afterObservedNs < TimeUnit.SECONDS.toNanos(1) ? "COMPLETE" : "PARTIAL_NO_TICKS");
            return true;
        });
    }

    private void end(Note note, String outcome) {
        note.trace.flush();
        note.eventsDropped = note.trace.dropped;
        note.after = outcome;
        save(note);
    }

    void disconnect() {
        for (Note note : notes) end(note, "LEFT_FIXTURE");
        notes.clear();
        ring.clear();
        ringBytes = 0;
        attach();
    }

    private final class Trace {
        private final Path directory;
        private final List<Sample> buffer = new ArrayList<>(BATCH);
        private long bytes, dropped;
        private int batch;

        Trace(Path directory) { this.directory = directory; }

        void add(Sample sample) {
            if (bytes + sample.event.weight() > TRACE_BYTES) {
                dropped++;
                return;
            }
            bytes += sample.event.weight();
            buffer.add(sample);
            if (buffer.size() >= BATCH) flush();
        }

        void flush() {
            if (buffer.isEmpty()) return;
            if (pendingBatches.incrementAndGet() > MAX_PENDING_BATCHES) {
                pendingBatches.decrementAndGet();
                dropped += buffer.size();
                buffer.clear();
                return;
            }
            var frames = List.copyOf(buffer);
            buffer.clear();
            Path target = root.resolve(directory).resolve("%06d.jsonl.gz".formatted(++batch));
            enqueue(() -> {
                try {
                    Files.createDirectories(target.getParent());
                    atomic(target, tmp -> {
                        try (var writer = new BufferedWriter(new OutputStreamWriter(
                                new GZIPOutputStream(Files.newOutputStream(tmp)), StandardCharsets.UTF_8))) {
                            for (Sample sample : frames) {
                                var row = FlightJournal.encode(sample.event, runId);
                                row.put("capturedNs", sample.ns);
                                writer.write(JSON.toJson(row));
                                writer.newLine();
                            }
                        }
                    });
                } finally {
                    pendingBatches.decrementAndGet();
                }
            });
        }
    }

    com.google.common.util.concurrent.ListenableFuture<Path> export(ManualTestCatalog catalog, Map<String,?> build) {
        if (attemptTrace != null) attemptTrace.flush();
        for (Note note : notes) {
            note.trace.flush();
            note.eventsDropped = note.trace.dropped;
            save(note);
        }
        var result = SettableFuture.<Path>create();
        enqueue(() -> {
            try {
                Path target = root.resolve("exports").resolve("tests-" + UUID.randomUUID() + ".zip");
                Files.createDirectories(target.getParent());
                atomic(target, tmp -> {
                    try (var zip = new ZipOutputStream(Files.newOutputStream(tmp))) {
                        entry(zip, "manifest.json", JSON.toJson(Map.of("schemaVersion", 1,
                                "created", Instant.now().toString(), "build", build, "scenarios", catalog.scenarios(),
                                "captureWarnings", error == null ? List.of() : List.of(error))));
                        for (var source : catalog.sources().entrySet()) entry(zip, "sources/" + source.getKey(), source.getValue());
                        if (Files.isRegularFile(root.resolve("progress.json"))) copy(zip, root.resolve("progress.json"));
                        Path attempts = root.resolve("attempts");
                        if (Files.isDirectory(attempts)) {
                            try (var files = Files.walk(attempts)) {
                                for (Path file : files.filter(Files::isRegularFile).sorted().toList()) copy(zip, file);
                            }
                        }
                    }
                });
                result.set(target);
            } catch (Exception failure) {
                result.setException(failure);
                throw failure;
            }
        });
        return result;
    }

    private void copy(ZipOutputStream zip, Path path) throws IOException {
        zip.putNextEntry(new ZipEntry(root.relativize(path).toString().replace('\\', '/')));
        Files.copy(path, zip);
        zip.closeEntry();
    }

    private static void entry(ZipOutputStream zip, String path, String data) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(data.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private void write(Path path, Object value) {
        // Snapshot mutable state on the client thread before handing it to the writer.
        String json = JSON.toJson(value);
        Path target = root.resolve(path);
        enqueue(() -> {
            Files.createDirectories(target.getParent());
            atomic(target, tmp -> Files.writeString(tmp, json, StandardCharsets.UTF_8));
        });
    }

    @FunctionalInterface
    private interface FileWrite { void write(Path path) throws IOException; }

    private static void atomic(Path finalPath, FileWrite writer) throws IOException {
        Path tmp = Files.createTempFile(finalPath.getParent(), ".manual-test-", ".tmp");
        try {
            writer.write(tmp);
            try {
                Files.move(tmp, finalPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, finalPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @FunctionalInterface
    private interface Work { void run() throws IOException; }

    private void enqueue(Work work) {
        io.execute(() -> {
            try {
                work.run();
            } catch (IOException | RuntimeException failure) {
                error = "Evidence write failed: " + failure.getClass().getSimpleName();
                LoggerFactory.getLogger(ManualTestEvidence.class).error("Manual test evidence write failed", failure);
            }
        });
    }

    void awaitWrites() {
        try {
            var barrier = new java.util.concurrent.CountDownLatch(1);
            io.execute(barrier::countDown);
            if (!barrier.await(2, TimeUnit.SECONDS)) throw new java.util.concurrent.TimeoutException();
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            LoggerFactory.getLogger(ManualTestEvidence.class).warn("Manual test evidence flush incomplete", failure);
        }
    }
}
