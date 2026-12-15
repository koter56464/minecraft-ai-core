package dev.mcaicore.fabric;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class KnowledgeReconnectTest {
    private static final String DIM = "minecraft:overworld";

    @Test void distinctLossyWorldNamesCannotShareOrClearEachOthersProtection(@TempDir Path root) {
        for (String prefix : new String[]{"sp_", "sp_" + "a".repeat(70)}) {
            String one = prefix + "мир_19";
            String two = prefix + "дом_19";
            var a = new WorldKnowledgeStore(root, one, null);
            a.addProtectedZone(new WorldKnowledgeStore.ProtectedZone(DIM, BlockPos.ZERO, 4, "keep"));
            a.save();
            var b = new WorldKnowledgeStore(root, two, null);
            assertFalse(b.isInsideProtectedZone(DIM, BlockPos.ZERO));
            b.clearAll();
            assertTrue(new WorldKnowledgeStore(root, one, null).isInsideProtectedZone(DIM, BlockPos.ZERO));
        }
    }

    @Test void legacyRestrictionsSurviveMigrationWithoutResurrectingAfterClear(@TempDir Path root) throws Exception {
        Path old = Files.createDirectories(root.resolve("mcaicore-knowledge")).resolve("sp_____19.properties");
        String data = "zone.0=minecraft:overworld|0,0,0|4|legacy\nfurnace.0=minecraft:overworld|0,0,0\n";
        Files.writeString(old, data);
        String key = "sp_мир_19";
        var a = new WorldKnowledgeStore(root, key, null);
        assertTrue(a.isInsideProtectedZone(DIM, BlockPos.ZERO));
        assertEquals(0, a.summary().furnaces(), "Ambiguous observations are not portable");
        a.clearAll();
        assertFalse(new WorldKnowledgeStore(root, key, null).isInsideProtectedZone(DIM, BlockPos.ZERO));
        assertEquals(data, Files.readString(old));
    }

    @Test void reconnectSeesLatestZonesAndNeverResurrectsClearedData(@TempDir Path root) throws Exception {
        var old = new WorldKnowledgeStore(root, "lab", null);
        for (int i = 0; i < 80; i++) {
            if (i == 64) old.clearProtectedZones();
            var center = new BlockPos(i * 16, 120, 0);
            assertTrue(old.addProtectedZone(new WorldKnowledgeStore.ProtectedZone(DIM, center, 2, "zone" + i)));
            old.saveIfDirty();
            if (i % 2 == 0) old.flush();
            old = new WorldKnowledgeStore(root.resolve("."), "lab", null);
            assertTrue(old.isInsideProtectedZone(DIM, center), "Missing zone " + i);
        }
        old.rememberFurnace(DIM, BlockPos.ZERO);
        old.saveIfDirty();
        old.clearAll();
        old.flush();
        var fresh = new WorldKnowledgeStore(root, "lab", null);
        assertEquals(0, fresh.summary().protectedZones());
        assertEquals(0, fresh.summary().furnaces());
        assertFalse(Files.exists(root.resolve("mcaicore-knowledge/lab.properties.tmp")));
    }

    @Test void concurrentReadersNeverLoseProtection(@TempDir Path root) throws Exception {
        var writer = new WorldKnowledgeStore(root, "lab", null);
        writer.addProtectedZone(new WorldKnowledgeStore.ProtectedZone(DIM, BlockPos.ZERO, 2, "home"));
        writer.save();
        var started = new CountDownLatch(1);
        var reader = new FutureTask<Void>(() -> {
            started.countDown();
            for (int i = 0; i < 100; i++) {
                var store = new WorldKnowledgeStore(root.resolve("."), "lab", null);
                assertTrue(store.isInsideProtectedZone(DIM, BlockPos.ZERO));
            }
        }, null);
        net.minecraft.util.Util.nonCriticalIoPool().execute(reader);
        assertTrue(started.await(5, TimeUnit.SECONDS));
        for (int i = 0; i < 100; i++) {
            writer.rememberStorage(DIM, new BlockPos(i, 100, i));
            writer.saveIfDirty();
        }
        writer.flush();
        reader.get(15, TimeUnit.SECONDS);
        assertEquals(64, new WorldKnowledgeStore(root, "lab", null).summary().storages());
    }

    @Test void observationsAreNotPermissionsAndOnlyLoadedStaleFurnacesAreEvicted(@TempDir Path root) {
        var writer = new WorldKnowledgeStore(root, "lab", null);
        var own = new BlockPos(4, 0, 0);
        writer.rememberFurnace(DIM, BlockPos.ZERO);
        writer.rememberFurnace(DIM, own);
        writer.flush();
        var store = new WorldKnowledgeStore(root, "lab", null);
        assertNull(store.findNearestValidFurnace(DIM, BlockPos.ZERO, 16, p -> false, p -> fail(), p -> fail()));
        assertNull(store.findNearestValidFurnace(DIM, BlockPos.ZERO, 16, p -> true, p -> true, p -> false));
        assertEquals(own, store.findNearestValidFurnace(DIM, BlockPos.ZERO, 16, p -> true, p -> true, own::equals));
        assertNull(store.findNearestValidFurnace(DIM, BlockPos.ZERO, 16, p -> true, BlockPos.ZERO::equals, own::equals));
        assertNull(store.findNearestValidFurnace(DIM, BlockPos.ZERO, 16, p -> true, p -> true, own::equals));
        assertEquals(1, store.summary().furnaces());
    }

    @Test void adjacentAndVerticalZonesSurviveCapacityAndLargeCoordinates(@TempDir Path root) {
        var store = new WorldKnowledgeStore(root, "lab", null);
        for (int i = 0; i < 64; i++) {
            var center = new BlockPos(i * 2, 100 + i, 0);
            assertTrue(store.addProtectedZone(new WorldKnowledgeStore.ProtectedZone(DIM, center, 2, "test")));
        }
        assertEquals(64, store.summary().protectedZones());
        assertFalse(store.addProtectedZone(new WorldKnowledgeStore.ProtectedZone(DIM, new BlockPos(900, 0, 0), 4, "full")));
        store.flush();
        var reloaded = new WorldKnowledgeStore(root, "lab", null);
        assertTrue(reloaded.isInsideProtectedZone(DIM, new BlockPos(-2, 100, 0)));
        assertTrue(reloaded.isInsideProtectedZone(DIM, new BlockPos(128, 165, 0)));
        assertFalse(reloaded.isInsideProtectedZone(DIM, new BlockPos(65536, 100, 0)));
        assertTrue(reloaded.addProtectedZone(new WorldKnowledgeStore.ProtectedZone(DIM, new BlockPos(0, 100, 0), 1, "covered")));
        assertEquals(64, reloaded.summary().protectedZones());
    }
}
