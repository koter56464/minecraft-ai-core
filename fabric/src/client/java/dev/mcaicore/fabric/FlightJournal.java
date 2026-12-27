package dev.mcaicore.fabric;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.util.Util;
import java.util.zip.GZIPOutputStream;

/** Single client producer, serialized noncritical I/O pool consumer. No writer-owned locks on the producer. */
final class FlightJournal {
    record Limits(int events, int bytes, int segmentBytes, int seconds, long quota, int before, int after) {
        static Limits configured() {
            return new Limits(limit("events", 8192, 8), limit("bytes", 8 << 20, 8192),
                    limit("segmentBytes", 8 << 20, 4096), limit("seconds", 30, 1),
                    Math.max(4096, Long.getLong("mcaicore.flight.quota", 512L << 20)),
                    limit("before", 10, 0), limit("after", 5, 0));
        }
        private static int limit(String key, int fallback, int min) {
            return Math.clamp(Integer.getInteger("mcaicore.flight." + key, fallback), min, fallback * 16);
        }
    }

    record Scope(long sessionRef, long generation, long life, long missionId, long taskId,
                 long taskTokenId, long epoch, String owner, long routeLeg) {}
    record Event(long seq, long monoNs, long tick, long worldTick, Scope scope, long revision,
                 long observationId, long parentSeq, long decisionId, long actionId,
                 String kind, String source, Object[] fields, int weight) {}
    record Segment(String file, long first, long last, long tickStart, long tickEnd, long size, String sha256) {}
    record Window(long startNs, long endNs) {}
    final Limits limits;
    final Path root;
    private final Event[] queue;
    private final Executor io;
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private final CountDownLatch finished = new CountDownLatch(1);
    private volatile long published, consumed, freed;
    private long offered;
    volatile long highBytes, highEvents, dropped, written, lastSeq;
    volatile String failure;
    private volatile boolean closing;
    private final long origin = System.nanoTime();
    private final long utc = System.currentTimeMillis();

    FlightJournal(Path root, Limits limits) {
        this(root, limits, Util.nonCriticalIoPool());
    }

    FlightJournal(Path root, Limits limits, Executor io) {
        this.root = root;
        this.limits = limits;
        queue = new Event[limits.events];
        this.io = io;
    }

    void start() { schedule(); }

    private void schedule() {
        if (finished.getCount() != 0 && scheduled.compareAndSet(false, true)) {
            try {
                io.execute(this::drain);
            } catch (RuntimeException rejected) {
                failure = "WRITER_UNAVAILABLE";
                finished.countDown();
            }
        }
    }
    long time() { return System.nanoTime() - origin; }

    boolean offer(Event event, boolean priority) {
        lastSeq = event.seq;
        long count = published - consumed;
        long used = offered - freed;
        int reserve = priority ? 0 : Math.min(64, queue.length / 4);
        if (closing || failure != null || count >= queue.length - reserve
                || used + event.weight > limits.bytes - (priority ? 0 : Math.min(limits.bytes / 4, 65536))) {
            dropped++;
            return false;
        }
        highEvents = Math.max(highEvents, count + 1);
        highBytes = Math.max(highBytes, used + event.weight);
        queue[(int)(published % queue.length)] = event;
        offered += event.weight;
        published++;
        schedule();
        return true;
    }

    void close() {
        closing = true;
        schedule();
    }

    boolean await(long ms) {
        try {
            return finished.await(Math.clamp(ms, 1, 2000), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return false;
    }

    // The following state is owned exclusively by the writer.
    private Gson gson;
    private Path dir, partial;
    private String run;
    private final List<Segment> index = new ArrayList<>();
    private final List<Window> incidents = new ArrayList<>();
    private long first, last, started, firstTick, lastTick, raw, flushed;
    private MessageDigest digest;
    private GZIPOutputStream out;

    private void drain() {
        try {
            if (gson == null) {
                gson = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
                run = UUID.randomUUID().toString().replace("-", "");
                dir = Files.createDirectories(root.resolve(run));
                manifest(false);
            }
            // Yield to other pool users. The CAS below serializes even concurrent close/offer.
            int budget = 1024;
            while (consumed < published && (closing || budget-- > 0)) {
                int i = (int)(consumed % queue.length);
                Event e = queue[i];
                queue[i] = null;
                freed += e.weight;
                consumed++;
                if (e.seq > last + 1) gap(last + 1, e.seq - 1, e.monoNs, e.tick);
                append(e.seq, e.monoNs, e.tick, encode(e, run));
                recordIncident(e);
                if (e.kind.equals("MissionEnded") || e.kind.equals("Disconnect") || e.kind.equals("Death")
                        || e.kind.equals("HumanOverride")) seal();
            }
            if (!closing || consumed < published) return;
            if (last < lastSeq) gap(last + 1, lastSeq, time(), lastTick);
            seal();
            manifest(true);
            finished.countDown();
        } catch (Exception problem) {
            failure = problem instanceof Quota ? "QUOTA" : problem.getClass().getSimpleName();
            try { if (out != null) out.close(); } catch (Exception ignored) { }
            try { if (dir != null) manifest(false); } catch (Exception ignored) { }
            finished.countDown();
        } finally {
            scheduled.set(false);
            if (closing || consumed < published) schedule();
        }
    }

    private void gap(long from, long to, long ns, long tick) throws Exception {
        append(from, ns, tick, Map.of("schemaVersion", 2, "runId", run, "seq", from, "tick", tick,
                "monoNs", ns, "kind", "RecordingGap", "source", "queue",
                "payload", Map.of("through", to, "reason", "OVERFLOW")));
        last = to;
    }

    private static Long id(long n) { return n == 0 ? null : n; }

    static Map<String,Object> encode(Event e, String run) {
        var row = new LinkedHashMap<String,Object>();
        row.put("schemaVersion", 2);
        row.put("runId", run);
        row.put("producer", "client");
        row.put("seq", e.seq);
        row.put("monoNs", e.monoNs);
        row.put("tick", e.tick);
        row.put("worldTick", e.worldTick);
        row.put("kind", e.kind);
        row.put("source", e.source);
        row.put("scope", e.scope);
        row.put("revision", id(e.revision));
        row.put("observationId", id(e.observationId));
        row.put("parentSeq", id(e.parentSeq));
        row.put("decisionId", id(e.decisionId));
        row.put("actionId", id(e.actionId));
        row.put("attemptId", id(e.actionId));
        var payload = new LinkedHashMap<String,Object>();
        for (int i = 0; i < e.fields.length; i += 2) payload.put((String)e.fields[i], e.fields[i+1]);
        row.put("payload", payload);
        return row;
    }

    private void recordIncident(Event e) {
        switch (e.kind) {
            case "Death", "HumanOverride", "Incident", "RecordingGap", "ActionDenied", "Correction" -> {
                long start = Math.max(0, e.monoNs - limits.before * 1_000_000_000L);
                long end = e.monoNs + limits.after * 1_000_000_000L;
                if (!incidents.isEmpty() && incidents.getLast().endNs >= start) {
                    start = incidents.removeLast().startNs;
                }
                incidents.add(new Window(start, end));
            }
        }
    }

    private static final class Quota extends IOException {}
    private long compressed;
    private void append(long seq, long ns, long tick, Map<String,Object> row) throws Exception {
        byte[] line = (gson.toJson(row) + "\n").getBytes(StandardCharsets.UTF_8);
        if (out != null && (raw + line.length > limits.segmentBytes || ns - started >= limits.seconds * 1_000_000_000L)) seal();
        if (out == null) {
            partial = dir.resolve(firstName(seq) + ".partial");
            digest = MessageDigest.getInstance("SHA-256");
            var file = new DigestOutputStream(new BufferedOutputStream(Files.newOutputStream(partial,
                    StandardOpenOption.CREATE_NEW)), digest);
            out = new GZIPOutputStream(new OutputStream() {
                public void write(int b) throws IOException { write(new byte[]{(byte)b}, 0, 1); }
                public void write(byte[] b, int offset, int len) throws IOException {
                    if (compressed + len > limits.quota) throw new Quota();
                    file.write(b, offset, len);
                    compressed += len;
                }
                public void close() throws IOException { file.close(); }
                public void flush() throws IOException { file.flush(); }
            }, 32768, true) {{ def.setLevel(1); }};
            first = seq;
            firstTick = tick;
            started = flushed = ns;
            raw = 0;
        }
        out.write(line);
        last = seq;
        lastTick = tick;
        raw += line.length;
        if (ns - flushed >= 1_000_000_000L) {
            out.flush();
            flushed = ns;
        }
    }

    private String firstName(long seq) { return seq + ".jsonl.gz"; }

    private void seal() throws IOException {
        if (out == null) return;
        out.close();
        out = null;
        Path path = Files.move(partial, dir.resolve(firstName(first)));
        written += Files.size(path);
        index.add(new Segment(path.getFileName().toString(), first, last, firstTick, lastTick,
                Files.size(path), HexFormat.of().formatHex(digest.digest())));
        manifest(false);
    }

    private void manifest(boolean done) throws IOException {
        var m = new LinkedHashMap<String,Object>();
        m.put("schemaVersion", 2);
        m.put("runId", run);
        m.put("utcMillis", utc);
        m.put("limits", limits);
        m.put("segments", index);
        m.put("incidents", incidents);
        m.put("closed", done);
        m.put("failure", failure);
        m.put("lastSeq", lastSeq);
        m.put("dropped", dropped);
        m.put("highBytes", highBytes);
        m.put("highEvents", highEvents);
        Path tmp = Files.writeString(dir.resolve("manifest.tmp"), gson.toJson(m));
        Files.move(tmp, dir.resolve("manifest.json"), StandardCopyOption.REPLACE_EXISTING);
    }
}
