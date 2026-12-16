package dev.mcaicore.fabric;

import com.google.gson.JsonParser;
import dev.mcaicore.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FlightJournalTest {
    @TempDir Path temp;
    final Queue<Runnable> pool = new ArrayDeque<>();
    private FlightJournal journal(int count, int bytes, long quota) {
        return new FlightJournal(temp, new FlightJournal.Limits(count,bytes,2048,1,quota,10,5),pool::add);
    }

    private FlightJournal.Event event(int seq, String kind) {
        return new FlightJournal.Event(seq, seq*200_000_000L, seq, seq,
                new FlightJournal.Scope(1,1,1,0,0,0,0,"NONE",0),0,0,0,0,0,
                kind,"test",new Object[]{"count", seq},1024);
    }

    private Path dir() throws IOException {
        try (var stream = Files.list(temp)) { return stream.findFirst().orElseThrow(); }
    }

    private String read() throws IOException {
        Path d = dir();
        var m = JsonParser.parseString(Files.readString(d.resolve("manifest.json"))).getAsJsonObject();
        var text = new StringBuilder();
        for (var seg : m.getAsJsonArray("segments")) {
            try (var in = new GZIPInputStream(Files.newInputStream(d.resolve(seg.getAsJsonObject().get("file").getAsString())))) {
                text.append(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        return text.toString();
    }

    @Test void failureTailIsDrainedBeforeShutdownAndSecondCloseIsHarmless() throws Exception {
        var j = journal(20, 65536, 1 << 20);
        j.start();
        int seq = 0;
        for (String kind : List.of("Death", "MissionEnded", "Disconnect", "RecordingClosed"))
            assertTrue(j.offer(event(++seq, kind), true));
        j.close();
        pool.remove().run();
        j.close();
        assertTrue(j.await(100));
        assertTrue(pool.isEmpty());
        assertTrue(read().contains("RecordingClosed"));
        assertTrue(JsonParser.parseString(Files.readString(dir().resolve("manifest.json")))
                .getAsJsonObject().get("closed").getAsBoolean());
    }

    @Test void stalledConsumerReservesTerminalSpaceAndExplainsLostRange() throws Exception {
        var j = journal(8,65536,1<<20);
        j.start();
        for (int i=1;i<=12;i++) assertEquals(i<=6,j.offer(event(i,"Observed"),false));
        assertTrue(j.offer(event(13,"HumanOverride"),true));
        assertTrue(j.offer(event(14,"RecordingClosed"),true));
        assertEquals(1,pool.size());
        j.close();
        assertFalse(j.await(1));
        pool.remove().run();
        assertTrue(j.await(100));
        assertEquals(6,j.dropped);
        assertEquals(8,j.highEvents);
        String data=read();
        assertTrue(data.contains("\"kind\":\"RecordingGap\""));
        assertTrue(data.contains("\"through\":12"));
        assertTrue(data.indexOf("HumanOverride") > data.indexOf("RecordingGap"));
        assertTrue(data.contains("RecordingClosed"));
    }

    @Test void bytesLimitAndTerminalTailWithoutSubsequentOffer() throws Exception {
        var j=journal(40,8192,1<<20);
        for(int i=1;i<=20;i++) j.offer(event(i,"Observed"),false);
        assertEquals(6144,j.highBytes);
        j.close();
        pool.remove().run();
        assertTrue(read().contains("\"through\":20"));
    }

    @Test void diskFailureCannotBlockProducer() throws Exception {
        Files.writeString(temp.resolve("file"),"unwritable child");
        var j=new FlightJournal(temp.resolve("file"),FlightJournal.Limits.configured(),pool::add);
        j.start();
        pool.remove().run();
        assertNotNull(j.failure);
        assertFalse(j.offer(event(1,"HumanOverride"),true));
        assertTrue(j.await(1));
    }

    @Test void quotaNeverAdvertisesComplete() throws Exception {
        var j=journal(8,65536,20);
        j.offer(event(1,"Observed"),false);
        j.close();
        pool.remove().run();
        assertEquals("QUOTA",j.failure);
        assertTrue(Files.readString(dir().resolve("manifest.json")).contains("\"closed\":false"));
    }

    @Test void rejectedPoolIsContained() {
        var j=new FlightJournal(temp,FlightJournal.Limits.configured(),r->{throw new RejectedExecutionException();});
        j.start();
        assertEquals("WRITER_UNAVAILABLE",j.failure);
        assertTrue(j.await(1));
    }

    @Test void unclosedRecordingPreservesSealedPrefix() throws Exception {
        var j=journal(100,65536,1<<20);
        for (int i=1;i<=12;i++) j.offer(event(i,"Observed"),false);
        pool.remove().run();
        String m=Files.readString(dir().resolve("manifest.json"));
        assertTrue(m.contains("\"closed\":false"));
        assertTrue(read().contains("\"seq\":1,"));
        try(var files=Files.list(dir())) {assertTrue(files.anyMatch(p->p.toString().endsWith(".partial")));}
        j.close();
        pool.remove().run();
        assertEquals(12,read().lines().count());
    }

    @Test void orderedLifecycleAndNoRawTaskIdentifiers() throws Exception {
        var b = new BehaviorFlight(temp);
        b.open(AiCoreConfig.defaults());
        var token = new CoreEngine.Token(UUID.randomUUID(),17);
        try {
            Flight.event("LeaseBound","C4","task","test.user@example.invalid","token",token);
            Flight.event("Death","player");
            Flight.event("Disconnect","client");
        } finally { b.close(); }
        String text=read();
        assertFalse(text.contains("example.invalid"));
        assertFalse(text.contains(token.taskId().toString()));
        assertTrue(text.contains("\"taskTokenId\":2"));
        assertTrue(text.indexOf("LeaseBound") < text.indexOf("Death"));
        assertTrue(text.indexOf("Death") < text.indexOf("Disconnect"));
        assertTrue(text.contains("RecordingClosed"));
    }

    @Test void miningTelemetrySeparatesActionGapsFromActualTargetChangesAndResetsOnLease() throws Exception {
        var recorder = new BehaviorFlight(temp);
        var first = new net.minecraft.core.BlockPos(1, 100, 1);
        var next = first.above();
        recorder.open(AiCoreConfig.defaults());
        try {
            Flight.event("LeaseBound", "GOAL", "task", "first", "token", new CoreEngine.Token(UUID.randomUUID(), 1));
            Flight.attempt("UniversalGoalExecution.clickBlock", "block", first);
            Flight.attempt("UniversalGoalExecution.onPlayerDamageBlock", "block", first);
            Flight.attempt("UniversalGoalExecution.clickBlock", "block", first);
            Flight.event("Prediction", "outgoing", "packet", "STOP_DESTROY_BLOCK");
            Flight.attempt("UniversalGoalExecution.clickBlock", "block", next);
            Flight.event("Prediction", "outgoing", "packet", "STOP_DESTROY_BLOCK");
            for (int i=0; i<5; i++) {
                Flight.event("RouteCancelled", "native", "reason", "PICKUP_TOUCHED");
                Flight.event("Receipt", "test", "count", 1);
            }
            Flight.event("LeaseEnded", "engine", "executor", "DONE");
            Flight.event("LeaseBound", "GOAL", "task", "second", "token", new CoreEngine.Token(UUID.randomUUID(), 2));
            Flight.attempt("UniversalGoalExecution.clickBlock", "block", first);
        } finally {
            recorder.close();
        }
        var events = read().lines().map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
        assertEquals(2, events.stream().filter(e -> e.get("kind").getAsString().equals("ActionSpan")).count());
        assertTrue(events.stream().anyMatch(e -> e.getAsJsonObject("payload").has("breakToClickTicks")));
        assertTrue(events.stream().anyMatch(e -> e.getAsJsonObject("payload").has("stopToStopTicks")));
        assertFalse(events.stream().anyMatch(e -> e.get("source").getAsString().equals("routeLoop")));
        var switches = events.stream().filter(e -> e.get("kind").getAsString().equals("TargetSwitch")).toList();
        assertEquals(1, switches.size());
        assertEquals(1, switches.getFirst().getAsJsonObject("payload").get("count").getAsInt());
    }

    @Test void emergencyAndDispatchUnaffectedByThrowingRecorder() {
        var world = new WorldPort() {
            public Map<String,Integer> inventorySnapshot() {return Map.of();}
            public int inventoryCount(String item) {return 0;}
            public boolean hasUsablePickaxe() {return true;}
            public boolean isGuardSafetyRestored() {return true;}
            public void stopTaskMovement() {}
            public void pauseTaskMovement() {}
            public void resumeOrReplanTaskMovement() {}
            public void performGuardStep() {}
            public void stopAllMovement() {stops++;}
            int stops;
        };
        var control=new ControlManager(new CoreEngine(world),world);
        Flight.attach(new Flight.Sink() {
            public long record(String k,String s,long id,Object[] fields) {throw new IllegalStateException();}
            public void fault() {throw new IllegalStateException();}
        });
        try {
            var lease=control.acquireMining("minecraft:oak_log",1,100).lease();
            assertTrue(control.dispatch(lease,l->true).executed());
            control.humanStop("LOCAL_F8");
            assertEquals(1,world.stops);
            assertEquals(ControlManager.Authority.HUMAN,control.owner());
            assertFalse(control.dispatch(lease,l->fail()).executed());
            control.humanRelease("LOCAL_F9");
            assertNull(control.currentLease());
        } finally { Flight.attach(null); }
    }
}
