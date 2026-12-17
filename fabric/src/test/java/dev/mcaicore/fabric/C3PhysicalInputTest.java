package dev.mcaicore.fabric;

import static dev.mcaicore.fabric.C3PhysicalInput.UseOwner.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class C3PhysicalInputTest {
    @Test void bowCannotStealFoodOrShieldAndReleasesToPhysicalUse() {
        var input = new C3PhysicalInput.UseOverride();
        var key = new java.util.concurrent.atomic.AtomicBoolean();
        var bow = C3PhysicalInput.UseOwner.BOW;
        var food = C3PhysicalInput.UseOwner.FOOD;
        assertTrue(input.claim(food));
        assertFalse(input.claim(bow));
        input.release(food, () -> false, key::set);
        input.hold(bow, key::set);
        assertFalse(input.claim(C3PhysicalInput.UseOwner.SHIELD));
        input.release(bow, () -> true, key::set);
        assertTrue(key.get());
        assertTrue(input.claim(food));
    }

    @Test
    void readsOnlyTheBoundSdlButtonFromThePhysicalMask() {
        int leftAndRight = 0b101;
        assertTrue(C3PhysicalInput.isMouseDown(1, leftAndRight));
        assertTrue(C3PhysicalInput.isMouseDown(3, leftAndRight));
        assertFalse(C3PhysicalInput.isMouseDown(2, leftAndRight));
        assertFalse(C3PhysicalInput.isMouseDown(3, 0));
        assertFalse(C3PhysicalInput.isMouseDown(0, -1));
        assertFalse(C3PhysicalInput.isMouseDown(33, -1));
    }

    @Test
    void guardReleaseMirrorsCurrentPhysicalUseOnlyWhileItOwnsASyntheticHold() {
        var override = new C3PhysicalInput.UseOverride();
        var writes = new ArrayList<Boolean>();
        override.release(FOOD, () -> { throw new AssertionError("no synthetic hold"); }, writes::add);
        override.hold(FOOD, writes::add);
        override.release(FOOD, () -> true, writes::add);
        override.release(FOOD, () -> false, writes::add);
        override.hold(FOOD, writes::add);
        override.release(FOOD, () -> false, writes::add);
        assertEquals(List.of(true, true, true, false), writes);
    }

    @Test void foreignReleaseDoesNotDropShieldAndGuiClaimDoesNotWriteKeys() {
        var use = new C3PhysicalInput.UseOverride();
        var writes = new ArrayList<Boolean>();
        use.hold(SHIELD, writes::add);
        use.hold(FOOD, writes::add);
        assertFalse(use.release(FOOD, () -> false, writes::add));
        assertTrue(use.owns(SHIELD));
        assertTrue(use.release(SHIELD, () -> false, writes::add));
        assertTrue(use.claim(FOOD));
        assertFalse(use.claim(SHIELD));
        assertTrue(use.release(FOOD, () -> false, writes::add));
        assertEquals(List.of(true, false), writes);
    }
}
