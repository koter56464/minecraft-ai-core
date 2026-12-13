package dev.mcaicore;

import java.util.Map;

import org.junit.jupiter.api.Test;

import static dev.mcaicore.CoreEngine.Rejection.*;
import static org.junit.jupiter.api.Assertions.*;

final class StageC3ExternalTaskTest {
    private static final String CASE_25_DROP = "minecraft:cobblestone";
    @Test
    void validatesSessionEpochCommandOwnerStatusWorldInputAndTaskInOrder() {
        var f = new Fixture();
        f.observe(ready(false, true, true));
        assertRejection(REJECTED_SESSION_MISMATCH, false, f.engine.startExternalTask(
                "other", -1, null, null, "minecraft:air", 0, 0));
        assertRejection(REJECTED_STALE_EPOCH, false, f.engine.startExternalTask(
                "world", -1, null, null, "minecraft:air", 0, 0));
        f.control.humanStop("F8");
        assertRejection(REJECTED_INVALID_PARAMS, false, f.start(null, null, "minecraft:air", 0, 0));
        assertRejection(REJECTED_WRONG_OWNER, false, f.start("start", null, "minecraft:air", 0, 0));
        f.control.humanRelease("F9");
        assertRejection(REJECTED_NOT_READY, true, f.start("start", null, "minecraft:air", 0, 0));
        f.ready();
        assertRejection(REJECTED_HUMAN_INPUT_ACTIVE, true, f.start("start", null, "minecraft:air", 0, 0));
        f.observe(ready(false, false, true));
        long epoch = f.epoch();
        assertRejection(REJECTED_NOT_READY, true, f.start("start", null, "minecraft:air", 0, 0));
        assertEquals(epoch, f.epoch());
        assertEquals(ControlOwner.NONE, f.snapshot().owner());
        f.observe(ready(false, false, false));
        assertRejection(REJECTED_INVALID_PARAMS, false, f.start("start", " ", "minecraft:air", 0, 0));
        assertRejection(REJECTED_INVALID_PARAMS, false, f.start("start", "task", "minecraft:air", 0, 1));
        assertEquals(0, f.blockLookups);
        assertTrue(f.start("start", "task", "minecraft:stone", 1, 64).accepted());
        assertEquals("minecraft:stone", f.nav.block);
        assertEquals(64, f.nav.radius);
        assertEquals(CoreEngine.Status.PLANNING, f.snapshot().status());
        assertEquals(ControlOwner.AGENT, f.snapshot().owner());
        assertEquals(epoch + 1, f.epoch());
        assertRejection(REJECTED_WRONG_OWNER, false, f.start("other"));
    }

    @Test
    void rejectsNeutralNonStartStatusBeforeReadiness() {
        var f = new Fixture();
        f.engine.startMining("minecraft:stone", 1, 1);
        f.engine.tick();
        assertEquals(CoreEngine.Status.TIMEOUT_STOPPED, f.snapshot().status());
        assertRejection(REJECTED_NOT_READY, true, f.start("x"));
    }

    @Test
    void neutralBlockedRequiresOneLocalResetEvenWhilePaused() {
        var f = new Fixture();
        f.ready();
        var task = f.engine.startMining("minecraft:stone", 1, 20);
        assertEquals(CoreEngine.StopResult.ACCEPTED, f.engine.stopTask(task));
        f.observe(ready(true, false, false));
        var blocked = f.start("task");
        assertRejection(REJECTED_BLOCKED_AWAITING_RESET, false, blocked);
        assertEquals("LOCAL_EXPLICIT_RESET", blocked.requires());
        long blockedEpoch = f.epoch();
        assertEquals(CoreEngine.Status.IDLE, f.afterF9().status());
        assertEquals(blockedEpoch + 1, f.epoch());
        assertRejection(REJECTED_PAUSED, true, f.start("task"));
    }

    @Test
    void externalBaritoneActivityDoesNotIssueOrCancelARoute() {
        var f = new Fixture();
        f.ready();
        f.nav.externalBusy = true;
        long epoch = f.epoch();
        assertRejection(REJECTED_BARITONE_BUSY_EXTERNAL, true, f.start("task"));
        assertEquals(epoch, f.epoch());
        assertEquals(0, f.nav.starts);
        assertEquals(0, f.nav.cancels);
        f.nav.externalBusy = false;
        f.accept("task");
    }

    @Test
    void validatesTargetCountRadiusAndAirOrUnbreakableBlocks() {
        var f = new Fixture();
        f.ready();
        for (int value : new int[] {0, 65}) {
            assertRejection(REJECTED_INVALID_PARAMS, false, f.start("x", "x", "minecraft:stone", value, 1));
            assertRejection(REJECTED_INVALID_PARAMS, false, f.start("x", "x", "minecraft:stone", 1, value));
        }
        for (String target : new String[] {"minecraft:air", "minecraft:cave_air", "minecraft:void_air",
                "mod:air", "minecraft:bedrock", "unknown", ""}) {
            assertRejection(REJECTED_INVALID_TARGET, false, f.start("x", "x", target, 1, 1));
        }
        assertEquals(0, f.nav.starts);
        assertTrue(f.start("x", "x", "minecraft:stone", 64, 1).accepted());
        assertEquals(Integer.valueOf(64), f.snapshot().targetCount());
    }

    @Test
    void renewOwnsTheOnlyCommandCacheAndChecksReadinessBeforeTask() {
        var f = new Fixture();
        f.ready();
        f.accept("task");
        long epoch = f.epoch();
        f.observe(ready(true, true, false));
        assertRejection(REJECTED_NOT_READY, true, f.renew("same", "wrong"));
        f.observe(ready(false, true, false));
        assertRejection(REJECTED_HUMAN_INPUT_ACTIVE, false, f.renew("same", "wrong"));
        f.observe(ready(false, false, false));
        assertRejection(REJECTED_TASK_MISMATCH, false, f.renew("same", " "));
        assertRejection(REJECTED_TASK_MISMATCH, false, f.renew("same", "wrong"));
        assertTrue(f.renew("same", "task").accepted());
        assertEquals(Long.valueOf(600), f.snapshot().leaseExpiresInTicks());
        assertEquals(epoch, f.epoch());
        assertEquals(ControlOwner.AGENT, f.snapshot().owner());
        assertRejection(REJECTED_SESSION_MISMATCH, false,
                f.engine.renewExternalTask("other", epoch - 1, "same", "task"));
        assertRejection(REJECTED_STALE_EPOCH, false,
                f.engine.renewExternalTask("world", epoch - 1, "same", "task"));
        f.observe(ready(true, true, false));
        assertRejection(REJECTED_DUPLICATE_COMMAND, false, f.renew("same", "wrong"));
        assertEquals(epoch, f.epoch());
        assertRejection(REJECTED_TASK_MISMATCH, false, f.stop("same", "wrong"));
        assertTrue(f.stop("same", "task").accepted());
        assertEquals(TaskOutcome.CANCELLED_BY_STOP, f.snapshot().lastTaskOutcome());
        assertEquals("local stop", f.snapshot().lastTaskReason());
        assertEquals(CoreEngine.Status.IDLE, f.snapshot().status());
        assertEquals(ControlOwner.NONE, f.snapshot().owner());
        assertEquals(epoch + 1, f.epoch());
        assertEquals(1, f.nav.cancels);
        assertNull(f.snapshot().leaseExpiresInTicks());
        f.advance(CoreEngine.SETTLE_TICKS);
        f.accept("next");
        assertTrue(f.renew("same", "next").accepted());
    }

    @Test
    void renewItselfExpiresAtBoundaryAndF9AcknowledgesAwaiting() {
        var f = new Fixture();
        f.ready();
        f.accept("task");
        long epoch = f.epoch();
        for (int i = 0; i < CoreEngine.LEASE_TICKS; i++) f.observe(ready(false, false, false));
        assertRejection(REJECTED_TASK_MISMATCH, false, f.renew("renew", null));
        assertEquals(epoch, f.epoch());
        assertRejection(REJECTED_LEASE_EXPIRED, false, f.renew("renew", "task"));
        assertEquals(TaskOutcome.TASK_LEASE_EXPIRED, f.snapshot().lastTaskOutcome());
        assertEquals(ControlOwner.NONE, f.snapshot().owner());
        assertEquals(CoreEngine.Status.AWAITING_EXPLICIT_COMMAND, f.snapshot().status());
        assertEquals(epoch + 1, f.epoch());
        assertEquals(1, f.nav.cancels);
        f.engine.tickExternalTask(null);
        assertFalse(f.engine.finishExternalTask("task", epoch, TaskOutcome.PATH_FAILED, "delayed"));
        assertEquals(epoch + 1, f.epoch());
        assertEquals(CoreEngine.Status.IDLE, f.afterF9().status());
        assertEquals(epoch + 2, f.epoch());
        assertEquals(ControlManager.TransitionKind.NOOP, f.control.humanRelease("F9").kind());
    }

    @Test
    void tickExpiresLeaseAndAwaitingAllowsASeparateExplicitStart() {
        var f = new Fixture();
        f.ready();
        f.accept("task");
        for (int i = 0; i < CoreEngine.LEASE_TICKS; i++) f.observe(ready(false, false, false));
        f.engine.tickExternalTask(null);
        assertEquals(TaskOutcome.TASK_LEASE_EXPIRED, f.snapshot().lastTaskOutcome());
        f.accept("task2");
        assertEquals(CoreEngine.Status.PLANNING, f.snapshot().status());
        assertEquals("task2", f.snapshot().activeTaskId());
    }

    @Test
    void taskRingKeepsMostRecent64AcceptedIdsAndIgnoresRejections() {
        var f = new Fixture();
        f.ready();
        for (int i = 0; i < 64; i++) {
            f.accept("t" + i);
            assertTrue(f.stop("same", "t" + i).accepted());
            f.advance(CoreEngine.SETTLE_TICKS);
        }
        for (int i = 0; i < 64; i++) {
            assertRejection(REJECTED_DUPLICATE_TASK_ID, false, f.start("t" + i));
        }
        assertRejection(REJECTED_INVALID_TARGET, false, f.start("x", "t64", "nope", 1, 1));
        f.accept("t64");
        assertTrue(f.stop("same", "t64").accepted());
        f.advance(CoreEngine.SETTLE_TICKS);
        assertRejection(REJECTED_DUPLICATE_TASK_ID, false, f.start("t1"));
        f.accept("t0");
    }

    @Test
    void activeWorldClockFreezesAndNewSessionClearsAllHistory() {
        var f = new Fixture();
        f.ready();
        f.accept("reusable");
        assertTrue(f.renew("renew", "reusable").accepted());
        long tick = f.snapshot().activeWorldTick();
        for (int i = 0; i < 700; i++) f.tick(ready(true, false, false), null);
        assertEquals(tick, f.snapshot().activeWorldTick());
        assertEquals(Long.valueOf(600), f.snapshot().leaseExpiresInTicks());
        f.observe(CoreEngine.WorldTick.NOT_IN_WORLD);
        assertEquals(TaskOutcome.CANCELLED_BY_DISCONNECT, f.snapshot().lastTaskOutcome());
        assertEquals(CoreEngine.Status.IDLE, f.snapshot().status());
        assertEquals(1, f.nav.cancels);
        assertEquals(tick, f.snapshot().activeWorldTick());
        f.session = "new";
        f.observe(ready(false, false, false));
        var s = f.snapshot();
        assertEquals(0L, s.activeWorldTick());
        assertNull(s.lastTaskId());
        assertNull(s.lastTaskOutcome());
        assertNull(s.lastTaskReason());
        assertNull(s.lastTaskMined());
        assertNull(s.lastTaskConfirmedDelta());
        assertNull(s.activeTaskId());
        assertNull(s.targetBlockId());
        assertNull(s.targetCount());
        assertNull(s.maxRadius());
        assertNull(s.minedCount());
        assertNull(s.leaseExpiresInTicks());
        assertFalse(s.inputReady());
        f.ready();
        f.accept("reusable");
        assertTrue(f.renew("renew", "reusable").accepted());
    }

    @Test
    void bootstrapUsesTwentyUnpausedTicksAndAllReadinessSignals() {
        var f = new Fixture();
        for (int i = 0; i < 19; i++) f.observe(ready(false, false, false));
        for (int i = 0; i < 10; i++) f.observe(ready(true, false, false));
        assertEquals(19L, f.snapshot().activeWorldTick());
        assertFalse(f.snapshot().inputReady());
        for (int unavailable = 0; unavailable < 4; unavailable++) {
            f.observe(new CoreEngine.WorldTick(true, false, unavailable != 0, unavailable != 1,
                    unavailable != 2, unavailable != 3, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
            assertFalse(f.snapshot().inputReady());
            assertRejection(REJECTED_NOT_READY, true, f.start("t"));
        }
        f.observe(ready(false, false, false));
        assertTrue(f.snapshot().inputReady());
    }

    @Test
    void allTerminalOutcomesCancelExactlyOnceAndAreFencedByEpoch() {
        assertEquals(15, TaskOutcome.values().length);
        for (TaskOutcome outcome : TaskOutcome.values()) {
            var f = new Fixture();
            f.ready();
            f.accept("task");
            if (outcome == TaskOutcome.COMPLETED_CONFIRMED) {
                f.inventory = 1;
                assertEquals(InventoryProvenanceGate.Attribution.CREDITED,
                        f.attribution.onVerifiedMiningPickup("minecraft:stone", 0, 1));
            }
            long epoch = f.epoch();
            assertFalse(f.engine.finishExternalTask("other", epoch, outcome, "wrong id"));
            assertFalse(f.engine.finishExternalTask("task", epoch - 1, outcome, "wrong epoch"));
            if (outcome == TaskOutcome.COMPLETED_HEURISTIC) {
                // A C3 caller cannot declare client-correlated GOAL success.
                assertFalse(f.engine.finishExternalTask("task", epoch, outcome, "event"));
                assertNotNull(f.engine.currentToken());
                continue;
            }
            assertTrue(f.engine.finishExternalTask("task", epoch, outcome, "event"));
            assertFalse(f.engine.finishExternalTask("task", epoch, outcome, "duplicate"));
            assertFalse(f.engine.finishExternalTask("task", f.epoch(), outcome, "duplicate current"));
            assertEquals(outcome, f.snapshot().lastTaskOutcome());
            assertEquals("task", f.snapshot().lastTaskId());
            assertEquals(Integer.valueOf(0), f.snapshot().lastTaskMined());
            boolean confirmed = outcome == TaskOutcome.COMPLETED_CONFIRMED;
            assertEquals(Integer.valueOf(confirmed ? 1 : 0), f.snapshot().lastTaskConfirmedDelta());
            assertEquals(confirmed ? "CONFIRMED_DROPS" : "event", f.snapshot().lastTaskReason());
            assertEquals(epoch + 1, f.epoch());
            assertEquals(1, f.nav.cancels);
            assertNull(f.engine.currentToken());
            assertNull(f.snapshot().leaseExpiresInTicks());
            switch (outcome) {
                case CANCELLED_BY_GUARD -> {
                    assertEquals(ControlOwner.GUARD, f.snapshot().owner());
                    assertEquals(CoreEngine.Status.GUARD_ACTIVE, f.snapshot().status());
                }
                case CANCELLED_BY_HUMAN -> {
                    assertEquals(ControlOwner.HUMAN, f.snapshot().owner());
                    assertEquals(CoreEngine.Status.BLOCKED, f.snapshot().status());
                }
                case TASK_LEASE_EXPIRED, CANCELLED_BY_RESPAWN -> {
                    assertEquals(ControlOwner.NONE, f.snapshot().owner());
                    assertEquals(CoreEngine.Status.AWAITING_EXPLICIT_COMMAND, f.snapshot().status());
                }
                default -> {
                    assertEquals(ControlOwner.NONE, f.snapshot().owner());
                    assertEquals(CoreEngine.Status.IDLE, f.snapshot().status());
                }
            }
        }
    }

    @Test
    void terminalDrainsThroughStageBThenRecordsBeforeReleasingTheToken() {
        var f = new Fixture();
        f.ready();
        f.accept("task");
        f.advance(CoreEngine.LEASE_TICKS - 1);
        f.inventory = 1;
        f.receipts.offer = true;
        var token = f.engine.currentToken();
        assertTrue(f.stop("stop", "task").accepted());
        assertEquals(InventoryProvenanceGate.Attribution.CREDITED, f.receipts.decision);
        assertEquals(Long.valueOf(CoreEngine.BOOTSTRAP_MIN_TICKS + CoreEngine.LEASE_TICKS - 1L), f.receipts.tick);
        assertEquals(1, f.receipts.deltaAtRelease);
        assertEquals(TaskOutcome.CANCELLED_BY_STOP, f.receipts.terminalAtRelease);
        assertEquals(token, f.receipts.released);
        assertFalse(f.engine.acceptsExternalPickup(token));
    }

    @Test
    void leaseDeadlineKeepsEarlierCreditAndExcludesNewlyDrainedProof() {
        var f = new Fixture();
        f.ready();
        f.accept("task");
        long leaseDeadline = f.snapshot().activeWorldTick() + CoreEngine.LEASE_TICKS;
        f.advance(CoreEngine.LEASE_TICKS - 1);
        var token = f.engine.currentToken();
        assertTrue(f.engine.acceptsExternalPickup(token));
        f.inventory = 1;
        assertEquals(InventoryProvenanceGate.Attribution.CREDITED,
                f.attribution.onVerifiedMiningPickup("minecraft:stone", 0, 1));
        f.advance(1);
        assertEquals(leaseDeadline, f.snapshot().activeWorldTick());
        assertEquals(Long.valueOf(0), f.snapshot().leaseExpiresInTicks());
        assertFalse(f.engine.acceptsExternalPickup(token));
        f.inventory = 2;
        f.receipts.offer = true;
        f.engine.tickExternalTask(null);
        assertEquals(Long.valueOf(leaseDeadline), f.receipts.tick);
        assertFalse(f.receipts.leaseValidAtDrain);
        assertNull(f.receipts.decision);
        assertEquals(TaskOutcome.TASK_LEASE_EXPIRED, f.receipts.terminalAtRelease);
        assertEquals(1, f.receipts.deltaAtRelease);
        assertEquals(token, f.receipts.released);
        assertEquals(1, f.snapshot().lastTaskConfirmedDelta());
        assertFalse(f.engine.acceptsExternalPickup(token));
    }

    @Test
    void proofThatHasNotReplicatedIsExcludedFromTheTerminalDelta() {
        var f = new Fixture();
        f.ready();
        f.accept("task");
        f.receipts.offer = true; // The server proof says +1. Client inventory is unchanged.
        f.control.humanStop("F8");
        assertTrue(f.receipts.leaseValidAtDrain);
        assertEquals(InventoryProvenanceGate.Attribution.UNTRUSTED_DELTA, f.receipts.decision);
        assertEquals(TaskOutcome.CANCELLED_BY_HUMAN, f.receipts.terminalAtRelease);
        assertEquals(0, f.receipts.deltaAtRelease);
    }

    @Test
    void respawnRevokesOnceButAnIdleLifeChangeDoesNotAdvanceEpoch() {
        var f = new Fixture();
        assertFalse(f.control.tick(f.engine::revokeExternalForRespawn));
        assertEquals(0L, f.epoch());
        f.ready();
        f.accept("task");
        long epoch = f.epoch();
        assertTrue(f.control.tick(f.engine::revokeExternalForRespawn));
        assertFalse(f.control.tick(f.engine::revokeExternalForRespawn));
        assertEquals(epoch + 1, f.epoch());
        assertEquals(1, f.nav.cancels);
        assertEquals(ControlOwner.NONE, f.snapshot().owner());
        assertEquals(CoreEngine.Status.AWAITING_EXPLICIT_COMMAND, f.snapshot().status());
        assertEquals(TaskOutcome.CANCELLED_BY_RESPAWN, f.snapshot().lastTaskOutcome());
        assertNull(f.control.currentLease());
        f.session = "other-dimension";
        f.engine.rotateExternalDimension(f.session);
        f.ready();
        assertEquals(TaskOutcome.CANCELLED_BY_RESPAWN, f.snapshot().lastTaskOutcome());
        f.accept("next");
    }

    @Test
    void case25LateBreakAndReceiptKeepTheirOriginalTaskIdentity() {
        var f = new Fixture(CASE_25_DROP);
        f.ready();
        f.accept("A");
        var tokenA = f.engine.currentToken();
        var event = new Case25Break();
        System.out.println("E1: server spawn captured under A; finishBreak delivery held outside the queue");

        stopAAndArmB(f, tokenA);
        var tokenB = f.engine.currentToken();
        // The server captured A before STOP. finishBreak cannot link that span under B.
        assertFalse(event.finishBreak(tokenA, tokenB));
        assertNull(event.pickUp(tokenB, f.snapshot().activeWorldTick(), f.inventory));
        // Also deliver an already-tagged proof, so the client boundary is tested independently.
        var staleProof = new Case25Proof(tokenA, f.snapshot().activeWorldTick(), f.inventory);
        f.inventory++;
        assertNull(deliverCase25Proof(f, staleProof));
        assertEquals(0, f.engine.report().confirmedTargetCount());
        assertTrue(f.engine.finishExternalTask("B", f.epoch(), TaskOutcome.COMPLETED_CONFIRMED, "test"));
        assertEquals(TaskOutcome.COMPLETED_UNCONFIRMED, f.snapshot().lastTaskOutcome());
        assertEquals(0, f.snapshot().lastTaskConfirmedDelta());
        assertFalse(f.engine.acceptsExternalPickup(tokenA));
        assertFalse(f.engine.acceptsExternalPickup(tokenB));
        System.out.println("E6/A1: old server span and old-token proof rejected; B delta=0, COMPLETED_UNCONFIRMED");

        var control = new Fixture(CASE_25_DROP);
        control.ready();
        control.accept("A");
        var controlA = control.engine.currentToken();
        var sameEvent = new Case25Break();
        assertTrue(sameEvent.finishBreak(controlA, controlA));
        var proof = sameEvent.pickUp(controlA, control.snapshot().activeWorldTick(), control.inventory);
        assertEquals(controlA, proof.taskToken());
        control.inventory++;
        assertEquals(InventoryProvenanceGate.Attribution.CREDITED, deliverCase25Proof(control, proof));
        assertTrue(control.stop("stop-a", "A").accepted());
        assertEquals("A", control.snapshot().lastTaskId());
        assertEquals(1, control.snapshot().lastTaskConfirmedDelta());
        System.out.println("A4 NEGATIVE CONTROL: same spawn and pickup before stop credited A, delta=1");
    }

    @Test
    void case25CounterexampleIfOldActionEntersServerBreakOnlyAfterBArms() {
        var f = new Fixture(CASE_25_DROP);
        f.ready();
        f.accept("A");
        var tokenA = f.engine.currentToken();
        var event = new Case25Break();
        System.out.println("Conditional model: A's untagged action is in flight before server openBreak");
        stopAAndArmB(f, tokenA);

        // Unlike an already-open A span, the packet has no task token.
        // Model openBreak choosing the current arm when vanilla invokes destroyBlock.
        var tokenB = f.engine.currentToken();
        assertTrue(event.finishBreak(tokenB, tokenB));
        var proof = event.pickUp(tokenB, f.snapshot().activeWorldTick(), f.inventory);
        assertEquals(tokenB, proof.taskToken());
        f.inventory++;
        assertEquals(InventoryProvenanceGate.Attribution.CREDITED, deliverCase25Proof(f, proof));
        assertTrue(f.engine.finishExternalTask("B", f.epoch(), TaskOutcome.COMPLETED_CONFIRMED, "test"));
        assertEquals(TaskOutcome.COMPLETED_CONFIRMED, f.snapshot().lastTaskOutcome());
        assertEquals(1, f.snapshot().lastTaskConfirmedDelta());
        System.out.println("COUNTEREXAMPLE UNDER MODEL ASSUMPTION: old untagged action credited B, delta=1");
    }

    private static void stopAAndArmB(Fixture f, CoreEngine.Token tokenA) {
        assertTrue(f.stop("stop-a", "A").accepted());
        assertNotNull(f.receipts.tick); // The drain callback checks that A is still current.
        assertEquals(TaskOutcome.CANCELLED_BY_STOP, f.receipts.terminalAtRelease);
        assertEquals(tokenA, f.receipts.released); // The release callback checks that no task is current.
        assertEquals(0, f.receipts.deltaAtRelease);
        assertFalse(f.engine.acceptsExternalPickup(tokenA));
        assertEquals(tokenA.controlEpoch() + 1, f.epoch());
        long stoppedTick = f.snapshot().activeWorldTick();
        System.out.printf("E2: drain tick=%d, terminal=%s, A released, delta=0, epoch=%d%n",
                f.receipts.tick, f.receipts.terminalAtRelease, f.epoch());
        f.advance(CoreEngine.SETTLE_TICKS - 1);
        assertRejection(REJECTED_PREVIOUS_TASK_SETTLING, true,
                f.start("start-b", "B", "minecraft:stone", 1, 1));
        assertEquals(tokenA.controlEpoch() + 1, f.epoch());
        assertEquals(1, f.nav.starts);
        assertNull(f.engine.currentToken());
        System.out.println("E3/A2/A3: retryable refusal, unchanged epoch, no arm/resume, A cannot accept credits");
        f.advance(1);
        assertEquals(stoppedTick + CoreEngine.SETTLE_TICKS, f.snapshot().activeWorldTick());
        assertEquals(0, f.receipts.pending(tokenA));
        f.inventory = 7; // Unrelated stock change while no task owns the client.
        assertTrue(f.start("start-b", "B", "minecraft:stone", 1, 1).accepted());
        assertEquals("SETTLED", f.receipts.settleReason);
        f.attribution.onTaskAccepted();
        assertEquals(0, f.engine.report().confirmedTargetCount());
        assertEquals(tokenA.controlEpoch() + 2, f.epoch());
        assertNotEquals(tokenA, f.engine.currentToken());
        assertEquals(2, f.nav.starts);
        System.out.printf("E4/E5: queue empty at tick=%d, SETTLED, B armed at epoch=%d, inventory baseline=%d%n",
                f.snapshot().activeWorldTick(), f.epoch(), f.inventory);
    }

    private static InventoryProvenanceGate.Attribution deliverCase25Proof(Fixture f, Case25Proof proof) {
        var pending = java.util.List.of(proof);
        if (!ProvenanceProofBatch.expiredIndices(pending, f.snapshot().activeWorldTick(), 40,
                f.engine.currentToken()).isEmpty()) return null;
        assertTrue(f.engine.acceptsExternalPickup(proof.taskToken()));
        var ready = ProvenanceProofBatch.nextReady(pending, f.inventorySnapshot()).orElseThrow();
        assertTrue(ready.matches());
        return f.attribution.onVerifiedMiningPickup(ready.itemId(), ready.selection().before(),
                ready.selection().quantity());
    }

    private record Case25Proof(CoreEngine.Token taskToken, long firstSeenTick, int serverInventoryBefore)
            implements ProvenanceProofBatch.TimedReceipt {
        @Override public String itemId() { return CASE_25_DROP; }
        @Override public int quantity() { return 1; }
        @Override public int serverInventoryAfter() { return serverInventoryBefore + quantity(); }
    }

    /** Models only token sampling/linkage and pickup admission at the integrated-server boundary. */
    private static final class Case25Break {
        private static final java.util.UUID BREAK = new java.util.UUID(0, 1);
        private static final java.util.UUID ENTITY = new java.util.UUID(0, 2);
        private final DropProvenanceLedger ledger = new DropProvenanceLedger();
        private CoreEngine.Token linkedToken;

        boolean finishBreak(CoreEngine.Token spanToken, CoreEngine.Token armedToken) {
            if (!spanToken.equals(armedToken)) return false;
            ledger.beginStagedBreak(new DropProvenanceLedger.BreakRecord(
                    BREAK, "minecraft:overworld", "minecraft:stone", "test-tool", 20),
                    ignored -> Map.of(CASE_25_DROP, new DropProvenanceLedger.Range(0, 1)));
            assertTrue(ledger.linkDropFromAuthoritativeEvent(ENTITY, BREAK, CASE_25_DROP, 1));
            assertTrue(ledger.commitBreak(BREAK));
            linkedToken = spanToken;
            return true;
        }

        Case25Proof pickUp(CoreEngine.Token activeToken, long firstSeenTick, int inventoryBefore) {
            if (!activeToken.equals(linkedToken)) return null;
            assertEquals(DropProvenanceLedger.Receipt.VERIFIED_MINING,
                    ledger.confirmPickup(ENTITY, CASE_25_DROP, 1, true));
            return new Case25Proof(linkedToken, firstSeenTick, inventoryBefore);
        }
    }

    @Test
    void settleFreezesInPauseAndIgnoresReceiptsForAnyOtherToken() {
        var f = new Fixture();
        f.ready();
        f.accept("old");
        var token = f.engine.currentToken();
        assertTrue(f.stop("stop", "old").accepted());
        long terminalTick = f.snapshot().activeWorldTick();
        var other = new CoreEngine.Token(java.util.UUID.randomUUID(), token.controlEpoch());
        f.receipts.remaining.put(other, 1);
        f.advance(CoreEngine.SETTLE_TICKS - 1);
        for (int i = 0; i < 50; i++) f.observe(ready(true, false, false));
        assertEquals(terminalTick + CoreEngine.SETTLE_TICKS - 1, f.snapshot().activeWorldTick());
        assertRejection(REJECTED_PAUSED, true, f.start("next"));
        f.engine.refreshWorldReading(ready(false, false, false));
        assertRejection(REJECTED_PREVIOUS_TASK_SETTLING, true, f.start("next"));
        f.advance(1);
        f.accept("next");
        assertEquals(Integer.valueOf(1), f.receipts.remaining.get(other));
        assertEquals("SETTLED", f.receipts.settleReason);
    }

    @Test
    void settleQuarantinesOnlyTheRevokedTokenAtItsHardLimit() {
        var f = new Fixture();
        f.ready();
        f.accept("old");
        var token = f.engine.currentToken();
        assertTrue(f.stop("stop", "old").accepted());
        f.receipts.remaining.put(token, 2);
        var other = new CoreEngine.Token(java.util.UUID.randomUUID(), token.controlEpoch());
        f.receipts.remaining.put(other, 3);
        f.advance(CoreEngine.MAX_SETTLE_TICKS - 1);
        assertRejection(REJECTED_PREVIOUS_TASK_SETTLING, true, f.start("next"));
        assertEquals("PENDING_RECEIPTS", f.receipts.settleReason);
        f.advance(1);
        f.accept("next");
        assertFalse(f.receipts.remaining.containsKey(token));
        assertEquals(Integer.valueOf(3), f.receipts.remaining.get(other));
        assertEquals("TIMEOUT_DISCARDED", f.receipts.settleReason);
    }

    @Test
    void f8AndManualInterruptionUseExistingControlManagerAndCancelThePort() {
        for (boolean emergency : new boolean[] {true, false}) {
            var f = new Fixture();
            f.ready();
            f.accept("task");
            long epoch = f.epoch();
            if (emergency) {
                f.control.humanStop("F8");
                f.control.humanStop("repeated F8");
                assertEquals(CoreEngine.Status.EMERGENCY_STOPPED, f.snapshot().status());
                assertEquals(ControlManager.HumanHold.EMERGENCY_STOP, f.snapshot().hold());
            } else {
                f.control.onHumanInput(true, false);
                f.control.onHumanInput(true, false);
                assertEquals(CoreEngine.Status.BLOCKED, f.snapshot().status());
                assertEquals(ControlManager.HumanHold.CANCELLED, f.snapshot().hold());
            }
            assertEquals(ControlOwner.HUMAN, f.snapshot().owner());
            assertEquals(epoch + 1, f.epoch());
            assertEquals(TaskOutcome.CANCELLED_BY_HUMAN, f.snapshot().lastTaskOutcome());
            assertEquals(1, f.nav.cancels);
            assertRejection(REJECTED_WRONG_OWNER, false, f.start("t2"));
            f.observe(ready(true, false, false));
            assertEquals(CoreEngine.Status.IDLE, f.afterF9().status());
            assertEquals(epoch + 2, f.epoch());
            assertRejection(REJECTED_PAUSED, true, f.start("t2"));
        }
    }

    @Test
    void freshSessionCancelsPlanningAndDropsThePreviousSessionSnapshot() {
        var f = new Fixture();
        f.ready();
        f.accept("task");
        long epoch = f.epoch();
        f.session = "new";
        f.observe(ready(false, false, false));
        assertEquals(epoch + 1, f.epoch());
        assertEquals(1, f.nav.cancels);
        assertEquals(ControlOwner.NONE, f.snapshot().owner());
        assertEquals(CoreEngine.Status.IDLE, f.snapshot().status());
        assertEquals(0L, f.snapshot().activeWorldTick());
        assertNull(f.snapshot().lastTaskId());
        assertRejection(REJECTED_SESSION_MISMATCH, false,
                f.engine.renewExternalTask("world", epoch, "renew", "task"));
    }

    @Test
    void guardRevocationAndPhysicalOverrideUseOneF9Reset() {
        var f = new Fixture();
        f.ready();
        f.accept("task");
        var result = f.guard.tick(f.engine::tick, false);
        assertEquals(GuardPlan.Action.PROTECT_TOOL, result.plan().action());
        assertEquals(TaskOutcome.CANCELLED_BY_GUARD, f.snapshot().lastTaskOutcome());
        assertEquals(1, f.nav.cancels);
        assertEquals(ControlOwner.GUARD, f.snapshot().owner());
        var override = f.guard.tick(f.engine::tick, true);
        assertEquals(ControlManager.TransitionKind.HUMAN_OVERRIDE, override.transition().kind());
        assertEquals(ControlOwner.HUMAN, f.snapshot().owner());
        assertEquals(CoreEngine.GuardMode.OVERRIDDEN, f.engine.guardMode());
        assertEquals(CoreEngine.Status.IDLE, f.afterF9().status());
        assertEquals(ControlManager.TransitionKind.NOOP, f.control.humanRelease("F9").kind());
    }

    @Test
    void guardReleaseHasItsOwnEpochChangeAndDoesNotCancelTheOldRouteAgain() {
        var f = new Fixture();
        f.ready();
        f.accept("task");
        long epoch = f.epoch();
        f.guard.tick(f.engine::tick, false);
        f.criticalTool = false;
        f.guard.tick(f.engine::tick, false);
        f.guard.tick(f.engine::tick, false);
        assertEquals(CoreEngine.Status.AWAITING_EXPLICIT_COMMAND, f.snapshot().status());
        assertEquals(epoch + 2, f.epoch());
        assertEquals(1, f.nav.cancels);
    }

    @Test
    void planningTimeoutUsesConfigAndPathStepsAloneDoNotPreventStuck() {
        var f = new Fixture(3);
        f.ready();
        f.accept("planning");
        for (int i = 0; i < 2; i++) f.tick(ready(false, false, false), null);
        assertEquals(CoreEngine.Status.PLANNING, f.snapshot().status());
        f.tick(ready(false, false, false), null);
        assertEquals(TaskOutcome.PLANNING_TIMEOUT, f.snapshot().lastTaskOutcome());
        f.accept("executing");
        var stationary = sample(0, 0, "block1", 0);
        f.tick(ready(false, false, false), stationary);
        assertEquals(CoreEngine.Status.RUNNING, f.snapshot().status());
        for (int i = 0; i < CoreEngine.STUCK_TIMEOUT; i++) f.tick(ready(false, false, false), stationary);
        assertEquals(TaskOutcome.STUCK_TIMEOUT, f.snapshot().lastTaskOutcome());
        assertEquals(2, f.nav.cancels);
    }

    @Test
    void fourProgressSignalsIndependentlyResetStuckAndInventoryDoesNotRequireProof() {
        var initial = sample(0, 0, "block1", 0);
        for (var signal : new CoreEngine.ProgressSample[] {
                sample(0.25, 0, "block1", 0), sample(0, 0.1, "block1", 0),
                sample(0, 0, "block2", 0), sample(0, 0, "block1", 1)
        }) {
            var f = new Fixture();
            f.ready();
            f.accept("task");
            f.tick(ready(false, false, false), initial);
            for (int i = 0; i < CoreEngine.STUCK_TIMEOUT - 1; i++) {
                f.tick(ready(false, false, false), initial);
            }
            f.tick(ready(false, false, false), signal);
            assertEquals(CoreEngine.Status.RUNNING, f.snapshot().status());
            assertEquals(0, f.engine.report().confirmedTargetCount());
            assertEquals(Integer.valueOf(signal.targetInventoryCount()), f.snapshot().minedCount());
            for (int i = 0; i < CoreEngine.STUCK_TIMEOUT; i++) f.tick(ready(false, false, false), signal);
            assertEquals(TaskOutcome.STUCK_TIMEOUT, f.snapshot().lastTaskOutcome());
        }
        var f = new Fixture();
        f.ready();
        f.accept("task");
        f.tick(ready(false, false, false), initial);
        for (int i = 0; i < CoreEngine.STUCK_TIMEOUT; i++) {
            f.tick(ready(false, false, false), sample(0.249, 0, "block1", 0));
        }
        assertEquals(TaskOutcome.STUCK_TIMEOUT, f.snapshot().lastTaskOutcome());
    }

    @Test
    void terminalSnapshotSeparatesInventoryGainFromStageBConfirmation() {
        var f = new Fixture();
        f.ready();
        f.accept("task");
        f.tick(ready(false, false, false), sample(0, 0, "block1", 4));
        f.inventory = 1;
        f.engine.onVerifiedMiningPickup("minecraft:stone");
        assertTrue(f.engine.finishExternalTask("task", f.epoch(), TaskOutcome.COMPLETED_CONFIRMED, null));
        assertEquals(Integer.valueOf(4), f.snapshot().lastTaskMined());
        assertEquals(Integer.valueOf(1), f.snapshot().lastTaskConfirmedDelta());
        assertEquals(1, f.engine.report().confirmedTargetCount());
        assertNull(f.engine.currentToken());
        f.accept("next");
        assertEquals(0, f.engine.report().confirmedTargetCount());
    }

    private static void assertRejection(CoreEngine.Rejection code, boolean retryable, CoreEngine.CommandResult result) {
        assertFalse(result.accepted());
        assertEquals(code, result.rejection());
        assertEquals(retryable, result.retryable());
    }

    private static CoreEngine.WorldTick ready(boolean paused, boolean manual, boolean threat) {
        return new CoreEngine.WorldTick(true, paused, true, true, true, true, threat, manual,
                StatusSnapshot.BaritoneStatus.INACTIVE);
    }

    private static CoreEngine.ProgressSample sample(double x, double mining, String target, int count) {
        return new CoreEngine.ProgressSample(true, x, 0, 0, mining, target, count, true);
    }

    private static final class Navigation implements BaritonePort {
        int starts, cancels, radius;
        boolean externalBusy;
        String block;
        @Override public boolean isExternalBusy() { return externalBusy; }
        @Override public void startMine(String targetBlockId, int maxRadius) {
            starts++;
            block = targetBlockId;
            radius = maxRadius;
        }
        @Override public void cancelBaritoneRoute() { cancels++; }
    }

    private static final class Fixture implements GuardPort {
        final Navigation nav = new Navigation();
        final CoreEngine engine;
        final ControlManager control;
        final SurvivalGuard guard;
        final InventoryProvenanceGate attribution;
        final Receipts receipts = new Receipts();
        final String stoneDrop;
        String session = "world";
        int inventory, blockLookups;
        boolean criticalTool = true;

        Fixture() { this(CoreEngine.PLANNING_TIMEOUT); }
        Fixture(String stoneDrop) { this(CoreEngine.PLANNING_TIMEOUT, stoneDrop); }
        Fixture(int planningTimeout) { this(planningTimeout, "minecraft:stone"); }

        Fixture(int planningTimeout, String stoneDrop) {
            this.stoneDrop = stoneDrop;
            engine = new CoreEngine(this, nav, this::block, planningTimeout, receipts);
            attribution = new InventoryProvenanceGate(engine, this);
            control = new ControlManager(engine, this);
            guard = new SurvivalGuard(control, this,
                    () -> new SurvivalGuard.Reading(readSafety(), false, false, 20, criticalTool));
            observe(CoreEngine.WorldTick.NOT_IN_WORLD);
        }

        BlockValidationPort.Block block(String id) {
            blockLookups++;
            return switch (id) {
                case "minecraft:stone" -> new BlockValidationPort.Block(false, 1.5f, stoneDrop);
                case "minecraft:bedrock" -> new BlockValidationPort.Block(false, -1);
                case "mod:air" -> new BlockValidationPort.Block(true, 0);
                default -> null;
            };
        }

        StatusSnapshot snapshot() { return control.tick(engine::statusSnapshot); }
        long epoch() { return snapshot().controlEpoch(); }
        void observe(CoreEngine.WorldTick reading) { control.runLocked(() -> engine.observeWorldTick(session, reading)); }
        void tick(CoreEngine.WorldTick reading, CoreEngine.ProgressSample progress) {
            control.runLocked(() -> {
                engine.observeWorldTick(session, reading);
                engine.tickExternalTask(progress);
            });
        }
        void ready() {
            for (int i = 0; i < CoreEngine.BOOTSTRAP_MIN_TICKS; i++) {
                observe(readyReading());
            }
        }
        CoreEngine.WorldTick readyReading() {
            var previous = snapshot();
            return StageC3ExternalTaskTest.ready(false, previous.manualMovementActive(), previous.threatPresent());
        }
        CoreEngine.CommandResult start(String command, String task, String block, int count, int radius) {
            return control.tick(() -> engine.startExternalTask(session, epoch(), command, task, block, count, radius));
        }
        CoreEngine.CommandResult start(String task) { return start("same", task, "minecraft:stone", 1, 1); }
        void accept(String task) {
            assertTrue(start(task).accepted());
            attribution.onTaskAccepted();
        }
        void advance(int ticks) {
            for (int i = 0; i < ticks; i++) observe(StageC3ExternalTaskTest.ready(false, false, false));
        }
        final class Receipts implements C3TaskReceipts {
            final Map<CoreEngine.Token, Integer> remaining = new java.util.HashMap<>();
            boolean offer, leaseValidAtDrain;
            Long tick;
            InventoryProvenanceGate.Attribution decision;
            TaskOutcome terminalAtRelease;
            int deltaAtRelease;
            CoreEngine.Token released;
            String settleReason;

            @Override public void drain(CoreEngine.Token token, long activeWorldTick, boolean leaseValid) {
                tick = activeWorldTick;
                leaseValidAtDrain = leaseValid;
                assertEquals(token, engine.currentToken());
                if (offer && leaseValid) decision = attribution.onVerifiedMiningPickup("minecraft:stone", 0, 1);
                offer = false;
            }

            @Override public void release(CoreEngine.Token token) {
                var snapshot = engine.statusSnapshot();
                terminalAtRelease = snapshot.lastTaskOutcome();
                deltaAtRelease = snapshot.lastTaskConfirmedDelta();
                assertNull(engine.currentToken());
                released = token;
            }

            @Override public int pending(CoreEngine.Token token) { return remaining.getOrDefault(token, 0); }
            @Override public void discard(CoreEngine.Token token) { remaining.remove(token); }
            @Override public void settleDecision(CoreEngine.Token token, long activeWorldTick, int count, String reason) {
                settleReason = reason;
            }
        }
        CoreEngine.CommandResult renew(String command, String task) {
            return control.tick(() -> engine.renewExternalTask(session, epoch(), command, task));
        }
        CoreEngine.CommandResult stop(String command, String task) {
            return control.tick(() -> engine.stopExternalTask(session, epoch(), command, task, "local stop"));
        }
        StatusSnapshot afterF9() {
            control.humanRelease("F9");
            return snapshot();
        }
        @Override public Map<String, Integer> inventorySnapshot() { return Map.of(stoneDrop, inventory); }
        @Override public int inventoryCount(String itemId) { return inventory; }
        @Override public boolean hasUsablePickaxe() { return true; }
        @Override public boolean isGuardSafetyRestored() { return true; }
        @Override public void stopTaskMovement() { }
        @Override public void pauseTaskMovement() { }
        @Override public void resumeOrReplanTaskMovement() { }
        @Override public void stopAllMovement() { }
        @Override public void performGuardStep() { }
        @Override public SafetyReading readSafety() {
            return new SafetyReading(true, false, false, 300, 300, 20, false, true,
                    false, false, false, false);
        }
        @Override public void setSafetyRestored(boolean restored) { }
        @Override public void setGuardPlan(GuardPlan plan) { }
    }
}
