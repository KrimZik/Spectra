package com.krimzik.spectra.api.material;

import org.junit.jupiter.api.Test;

import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.*;

class ShipCaptureIdentityTest {
    @Test
    void exactLiveIdentityAndCaptureTokenRequired() {
        Object ship = new Object(), otherShip = new Object(), capture = new Object(), otherCapture = new Object();
        var first = new ShipCaptureIdentity(ship, capture);
        var same = new ShipCaptureIdentity(ship, capture);
        assertEquals(first, same);
        assertEquals(first.hashCode(), same.hashCode());
        assertNotEquals(first, new ShipCaptureIdentity(otherShip, capture));
        assertNotEquals(first, new ShipCaptureIdentity(ship, otherCapture));
        var keys = new HashMap<ShipCaptureIdentity, Object>();
        Object value = new Object();
        keys.put(first, value);
        assertSame(value, keys.get(same));
        int hash = first.hashCode();
        first.clear();
        assertEquals(hash, first.hashCode());
        assertNotEquals(first, same);
        assertNotEquals(same, first);
        same.clear();
        assertNotEquals(first, same);
        assertSame(value, keys.remove(first));
        assertTrue(keys.isEmpty());
    }
}
