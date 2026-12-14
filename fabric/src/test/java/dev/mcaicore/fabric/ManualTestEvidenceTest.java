package dev.mcaicore.fabric;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ManualTestEvidenceTest {
    @TempDir Path temp;

    @Test void importsRunbooksAndExecutableFixtures() throws Exception {
        var list = new ManualTestCatalog().scenarios();
        assertEquals(NavTestFixture.scenarios().size(), list.stream().filter(ManualTestCatalog.Scenario::automated).count());
        assertTrue(list.stream().anyMatch(s -> s.id().equals("B-10a") && s.instructions().contains("controlEpoch")));
        assertTrue(list.stream().anyMatch(s -> s.id().equals("CASE_27") && s.instructions().contains("GUARD")));
        assertTrue(list.stream().anyMatch(s -> s.id().equals("CASE_15") && s.instructions().contains("BeforeExit")));
        assertTrue(list.stream().anyMatch(s -> s.id().equals("R5/partial-pickup")));
        assertEquals(list.size(), list.stream().map(ManualTestCatalog.Scenario::id).distinct().count());
    }

    @Test void capturesBothWindowsAndPreservesIndependentVerdictsOnReload() throws Exception {
        var catalog = new ManualTestCatalog();
        var scenario = catalog.scenarios().getFirst();
        var clock = new AtomicLong();
        var start = new ManualTestEvidence(temp, scenario.id(), Runnable::run, clock::get);
        start.select(scenario.id());
        for (int i = 0; i <= 20; i++) sample(start, clock, i);
        var attempt = new ManualTestEvidence.Attempt(scenario, null);
        start.begin(attempt);
        assertTrue(start.note(attempt, "замечание", 552, null));
        for (int i = 21; i <= 25; i++) sample(start, clock, i);
        attempt.phase = ManualTestEvidence.Phase.FINISHED;
        attempt.automatic = ManualTestEvidence.Automatic.PASS;
        attempt.manual = ManualTestEvidence.Manual.FAIL;
        start.finish(attempt);
        for (int i = 26; i <= 36; i++) sample(start, clock, i);

        var reload = new ManualTestEvidence(temp, "fallback", Runnable::run, clock::get);
        assertEquals(scenario.id(), reload.selection());
        assertEquals(ManualTestEvidence.Automatic.PASS, reload.latest(scenario.id()).automatic);
        assertEquals(ManualTestEvidence.Manual.FAIL, reload.latest(scenario.id()).manual);

        try (var zip = new ZipFile(reload.export(catalog, java.util.Map.of()).get(1, TimeUnit.SECONDS).toFile())) {
            var note = zip.stream().filter(e -> e.getName().endsWith("/note.json")).findFirst().orElseThrow();
            var value = JsonParser.parseReader(new InputStreamReader(zip.getInputStream(note), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            assertTrue(value.get("beforeComplete").getAsBoolean());
            assertEquals("COMPLETE", value.get("after").getAsString());
            assertEquals("замечание", value.get("text").getAsString());
            assertEquals(TimeUnit.SECONDS.toNanos(5), value.get("fromNs").getAsLong());
            assertEquals(TimeUnit.SECONDS.toNanos(35), value.get("throughNs").getAsLong());
            var ticks = new java.util.ArrayList<Long>();
            for (var entry : zip.stream().filter(e -> e.getName().contains("/notes/")
                    && e.getName().endsWith(".jsonl.gz")).toList()) {
                try (var reader = new java.io.BufferedReader(new InputStreamReader(
                        new GZIPInputStream(zip.getInputStream(entry)), StandardCharsets.UTF_8))) {
                    reader.lines().map(JsonParser::parseString).forEach(row ->
                            ticks.add(row.getAsJsonObject().get("worldTick").getAsLong()));
                }
            }
            assertTrue(ticks.containsAll(java.util.stream.LongStream.rangeClosed(5, 35).boxed().toList()));
            assertFalse(ticks.contains(36L));
        }
    }

    @Test void marksAnUnfinishedRunAndRemarkAfterAnAbruptRestart() throws Exception {
        var scenario = new ManualTestCatalog().scenarios().getFirst();
        var clock = new AtomicLong();
        var recording = new ManualTestEvidence(temp, scenario.id(), Runnable::run, clock::get);
        var attempt = new ManualTestEvidence.Attempt(scenario, null);
        recording.begin(attempt);
        sample(recording, clock, 0);
        recording.note(attempt, "pending", 1, null);
        var reload = new ManualTestEvidence(temp, scenario.id(), Runnable::run, clock::get);
        assertEquals(ManualTestEvidence.Phase.INTERRUPTED, reload.latest(scenario.id()).phase);
        assertEquals(ManualTestEvidence.Automatic.INTERRUPTED, reload.latest(scenario.id()).automatic);
        try (var files = Files.walk(temp)) {
            var note = files.filter(p -> p.getFileName().toString().equals("note.json")).findFirst().orElseThrow();
            assertTrue(Files.readString(note).contains("\"after\":\"CLIENT_RESTARTED\""));
        }
    }

    private static void sample(ManualTestEvidence evidence, AtomicLong clock, long sec) {
        long ns = TimeUnit.SECONDS.toNanos(sec);
        clock.set(ns);
        String kind = sec % 10 == 0 ? "WorldKeyframe" : "WorldDelta";
        var scope = new FlightJournal.Scope(1, 1, 1, 1, 1, 1, 1, "NONE", 0);
        evidence.capture(new FlightJournal.Event(sec + 1, ns, sec, sec, scope,
                sec + 1, 0, 0, 0, 0, kind, "player", new Object[0], 1024));
        evidence.tick();
    }
}
