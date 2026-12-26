package com.krimzik.spectra.api;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RawWaveTraceTest {
    @Test
    void groupedCaptureDoesNotMixReceiverLanesOrTraceUnobservedReceivers() {
        var signal = new FrequencySignal(915e6, 1.0, 0.0, 3e8);
        try (var group = new RawWaveTrace.Group(3)) {
            group.observe(0, signal, 2, signal.frequencyHz(), 100.0, 0.0);
            group.observe(2, signal, 2, signal.frequencyHz(), 100.0, 0.0);
            try (var lane = group.lane(0)) {
                assertSame(group.trace(0), RawWaveTrace.current());
                RawWaveTrace.current().offer(new RawWaveTrace.Geometry(List.of(new Vec3(1, 2, 3)), FrequencyEngine.VisualPath.REFRACTION), signal.frequencyHz(), 0.2, 0.01, 0.0);
            }
            try (var lane = group.lane(1)) {
                assertNull(RawWaveTrace.current());
            }
            try (var lane = group.lane(2)) {
                assertSame(group.trace(2), RawWaveTrace.current());
                RawWaveTrace.current().offer(new RawWaveTrace.Geometry(List.of(new Vec3(4, 5, 6)), FrequencyEngine.VisualPath.REFLECTION), signal.frequencyHz(), 0.3, 0.02, 0.0);
            }
            assertEquals(List.of(new Vec3(1, 2, 3)), group.trace(0).paths().getFirst().points());
            assertEquals(List.of(new Vec3(4, 5, 6)), group.trace(2).paths().getFirst().points());
            assertNull(RawWaveTrace.current());
        }
        assertNull(RawWaveTrace.group());
        assertNull(RawWaveTrace.current());
    }

    @Test
    void enginePathCountAndCaptureRemainIndependentOfRecordedGeometry() {
        var signal = new FrequencySignal(915e6, 1.0, 0.0, 3e8);
        try (var raw = new RawWaveTrace(signal, 2, signal.frequencyHz(), 100.0, 0.0)) {
            raw.capture("captured [0,0,0 -> 8,8,8] (4 sources) | 6 surfaces");
            raw.enginePaths(3);
            raw.add(RawWaveTrace.straight(), signal.frequencyHz(), 0.5, 0.01, 0.0, true);
            var snapshot = raw.snapshot();
            assertEquals(3, snapshot.enginePaths());
            assertEquals(1, snapshot.paths().size());
            assertEquals("captured [0,0,0 -> 8,8,8] (4 sources) | 6 surfaces", snapshot.capture());
            raw.clear();
            raw.enginePaths(0);
            assertEquals(3, snapshot.enginePaths());
            assertEquals(1, snapshot.paths().size());
        }
    }

    @Test
    void broadbandCaptureRecordsOnlyTheActualCarrierSample() {
        var signal = new FrequencySignal(915e6, 1.0, 0.0, 3e8, 1000.0);
        try (var raw = new RawWaveTrace(signal, 2, signal.frequencyHz(), 2000.0, 0.0)) {
            raw.sample(signal.frequencyHz() - 500.0);
            assertNull(RawWaveTrace.current());
            raw.sample(signal.frequencyHz());
            assertSame(raw, RawWaveTrace.current());
            var geometry = RawWaveTrace.geometry(2, i -> i + 1.0, i -> 2.0, i -> 3.0, i -> i == 1);
            raw.offer(geometry, signal.frequencyHz(), 0.5, 0.01, 0.0);
            raw.sample(signal.frequencyHz());
            assertNull(RawWaveTrace.current());
            assertEquals(1, raw.paths().size());
            assertEquals(List.of(new Vec3(1, 2, 3), new Vec3(2, 2, 3)), raw.paths().getFirst().points());
            assertEquals(FrequencyEngine.VisualPath.REFLECTION | FrequencyEngine.VisualPath.REFRACTION, raw.paths().getFirst().interactions());
        }
    }
}
