package com.krimzik.spectra.api.material;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MovingMaterialTraceTest {
    private static final ResourceLocation MATERIAL = ResourceLocation.fromNamespaceAndPath("spectra", "trace_test");

    private record Segment(ResourceLocation material, double from, double to, double loss, int ship) {}

    @Test
    void exactLegsRequireRepeatedAdmissionAndRetainMaterialFrames() {
        var trace = new MovingMaterialTrace();
        var scope = new Object();
        trace.begin(scope);
        assertNull(trace.find(1, 2, 3, 4, 5, 6));
        var entry = trace.find(1, 2, 3, 4, 5, 6);
        assertNotNull(entry);
        assertFalse(entry.ready());
        var expected = new ArrayList<Segment>();
        for (int i = 0; i < 8; i++) {
            var segment = new Segment(MATERIAL, i / 8.0, (i + 1) / 8.0, 0.25 * i, i % 2 - 1);
            expected.add(segment);
            entry.append(segment.material(), segment.from(), segment.to(), segment.loss(), segment.ship());
        }
        entry.finish(true);
        trace.begin(scope);
        entry = trace.find(1, 2, 3, 4, 5, 6);
        assertTrue(entry.ready());
        var actual = new ArrayList<Segment>();
        entry.replay((material, from, to, loss, ship) -> actual.add(new Segment(material, from, to, loss, ship)));
        assertEquals(expected, actual);
        assertNull(trace.find(Math.nextUp(1.0), 2, 3, 4, 5, 6));
        assertNull(trace.find(4, 5, 6, 1, 2, 3));
        trace.begin(new Object());
        assertNull(trace.find(1, 2, 3, 4, 5, 6));
        assertFalse(trace.matchesScope(scope));
    }

    @Test
    void incompleteShortAndOverflowingLegsNeverReplay() {
        for (int count : List.of(3, 8, 33)) {
            var trace = new MovingMaterialTrace();
            trace.begin(new Object());
            assertNull(trace.find(0, 1, 2, 3, 4, 5));
            var entry = trace.find(0, 1, 2, 3, 4, 5);
            for (int i = 0; i < count; i++) entry.append(MATERIAL, i / (double) count, (i + 1) / (double) count, 1.0, 0);
            entry.finish(count != 8);
            assertFalse(entry.ready());
            assertNull(trace.find(0, 1, 2, 3, 4, 5));
        }
    }
}
