package dev.mcaicore.fabric.server;

import dev.mcaicore.CoreEngine;
import dev.mcaicore.DropProvenanceLedger;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class IntegratedGoalProofTest {
    private static final String COBBLE = "minecraft:cobblestone";
    private final UUID player = UUID.randomUUID(), goal = UUID.randomUUID();
    private final CoreEngine.Token old = new CoreEngine.Token(UUID.randomUUID(), 1);
    private final CoreEngine.Token next = new CoreEngine.Token(UUID.randomUUID(), 4);
    private final CoreEngine.GoalProofs proofs = IntegratedServerProvenance.goalProofs(() -> player);

    @BeforeEach void open() {
        IntegratedServerProvenance.resetSession();
        bind(old);
    }

    @AfterEach void close() {
        IntegratedServerProvenance.resetSession();
    }

    private void bind(CoreEngine.Token lease) {
        IntegratedServerProvenance.setActiveTask(lease, player);
        proofs.bind(goal, lease, COBBLE);
    }

    private UUID stone(CoreEngine.Token lease) {
        var entity = UUID.randomUUID();
        IntegratedServerProvenance.commitObservedBreak(
                new DropProvenanceLedger.BreakRecord(UUID.randomUUID(), "minecraft:overworld",
                        "minecraft:stone", "wooden_pickaxe", 3), lease, null,
                List.of(new IntegratedServerProvenance.Spawn(entity, COBBLE, 1)));
        return entity;
    }

    @Test void threeStoneDropsAcrossGuardMergeOnceAndNeverEnterNewLeaseQueue() {
        var a = stone(old);
        IntegratedServerProvenance.setActiveTask(null, null);
        bind(next);
        var b = stone(next);
        var c = stone(next);
        IntegratedServerProvenance.merged(b, a);
        IntegratedServerProvenance.merged(b, c);
        IntegratedServerProvenance.commitPickup(player, b, COBBLE, 3, 1, 0, 1);
        assertEquals(1, proofs.verified(goal));
        IntegratedServerProvenance.commitPickup(player, b, COBBLE, 2, 2, 1, 3);
        IntegratedServerProvenance.commitPickup(player, b, COBBLE, 2, 2, 1, 3);
        assertEquals(3, proofs.verified(goal));
        assertNull(IntegratedServerProvenance.poll());
    }

    @Test void unknownAndForeignStacksCannotSupplyPartialCredit() {
        var a = stone(old);
        var b = stone(old);
        var c = stone(old);
        IntegratedServerProvenance.merged(a, UUID.randomUUID());
        IntegratedServerProvenance.merged(b, stone(next));
        for (var id : List.of(a, b, c)) {
            IntegratedServerProvenance.commitPickup(player, id, COBBLE, 2, 1, 0, 1);
            IntegratedServerProvenance.commitPickup(player, id, COBBLE, 1, 1, 1, 2);
        }
        assertEquals(0, proofs.verified(goal));
        assertNull(IntegratedServerProvenance.poll());
    }

    @Test void oldGoalCannotFundLaterMissionOrAnotherPlayer() {
        var oldDrop = stone(old);
        proofs.close(goal);
        var other = UUID.randomUUID();
        IntegratedServerProvenance.setActiveTask(next, player);
        proofs.bind(other, next, COBBLE);
        IntegratedServerProvenance.commitPickup(player, oldDrop, COBBLE, 1, 1, 0, 1);
        IntegratedServerProvenance.commitPickup(UUID.randomUUID(), stone(next), COBBLE, 1, 1, 1, 2);
        IntegratedServerProvenance.resultTransferred(old, player, COBBLE, 1);
        IntegratedServerProvenance.resultTransferred(next, player, "minecraft:coal", 1);
        assertEquals(0, proofs.verified(other));
        assertNull(IntegratedServerProvenance.poll());
        IntegratedServerProvenance.resultTransferred(next, player, COBBLE, 1);
        assertEquals(1, proofs.verified(other));
        assertEquals(0, proofs.verified(goal));
    }

    @Test void onlyExactLiveInventoryDeltaProducesOneReceipt() {
        var a = stone(old);
        IntegratedServerProvenance.commitPickup(player, a, COBBLE, 1, 1, 1, 3);
        assertEquals(0, proofs.verified(goal));
        IntegratedServerProvenance.commitPickup(player, a, COBBLE, 1, 1, 1, 2);
        IntegratedServerProvenance.commitPickup(player, a, COBBLE, 1, 1, 1, 2);
        assertEquals(1, proofs.verified(goal));
        assertEquals(1, IntegratedServerProvenance.poll().quantity());
        assertNull(IntegratedServerProvenance.poll());
    }
}
