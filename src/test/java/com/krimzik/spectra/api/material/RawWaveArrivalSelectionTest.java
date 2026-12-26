package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.FrequencyEngine.VisualPath;
import com.krimzik.spectra.api.RawWaveTrace;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.math.WaveMultipathMath;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RawWaveArrivalSelectionTest {
    @Test
    void rawSelectionRecordsOnlyAcceptedArrivalsAndReplaysTheSameCachedGeometry() {
        var signal = new FrequencySignal(915e6, 1.0, 0.0, 3e8);
        var a = new Point(1, 2, 3);
        var b = new Point(2, 3, 4);
        var c = new Point(3, 4, 5);
        var selection = new WaveArrivalSelection();
        var ordinary = new WaveArrivalSelection();
        ordinary.reset(3, signal.frequencyHz());
        ordinary.acceptEdge(signal.frequencyHz(), 0.1, 0.01, 0.0, a);
        ordinary.acceptEdge(signal.frequencyHz(), 0.2, 0.02, 0.0, b);
        ordinary.acceptMixed(signal.frequencyHz(), 0.3, 0.03, 0.0, a, c, false);
        StationaryJointPathCache.Paths cached;
        java.util.List<com.krimzik.spectra.api.FrequencyEngine.VisualPath> paths;
        try (var raw = new RawWaveTrace(signal, 1, signal.frequencyHz(), 100.0, 0.0)) {
            selection.observe(raw);
            selection.reset(3, signal.frequencyHz());
            selection.acceptEdge(signal.frequencyHz(), 0.1, 0.01, 0.0, a);
            selection.acceptEdge(signal.frequencyHz(), 0.2, 0.02, 0.0, b);
            selection.acceptMixed(signal.frequencyHz(), 0.3, 0.03, 0.0, a, c, false);
            assertEquals(ordinary.combine(signal.frequencyHz(), 0.4, 0.004, 0.0), selection.combine(signal.frequencyHz(), 0.4, 0.004, 0.0));
            cached = selection.stationaryPaths(signal.frequencyHz());
            selection.publishRaw();
            paths = raw.paths();
            assertEquals(2, paths.size());
            assertEquals(5, paths.getFirst().interactions());
            assertEquals(4, paths.getLast().interactions());
            assertEquals(0.3, paths.getFirst().amplitude(), 0.0);
            selection.observe(null);
        }
        try (var raw = new RawWaveTrace(signal, 1, signal.frequencyHz(), 100.0, 0.0)) {
            selection.observe(raw);
            selection.reset(3, signal.frequencyHz());
            assertTrue(raw.beginSelection());
            cached.restoreDiffraction(signal.frequencyHz(), selection);
            raw.endSelection();
            selection.publishRaw();
            assertEquals(paths, raw.paths());
            selection.observe(null);
        }
    }

    @Test
    void warmJointCacheUpgradesGeometryWithoutChangingNumericArrivals() {
        var signal = new FrequencySignal(915e6, 1.0, 0.0, 3e8);
        var cache = new StationaryJointPathCache();
        var scope = new Object();
        var from = new Vec3(0, 1, 0);
        var to = new Vec3(5, 1, 0);
        var values = new double[]{0.3, 0.01, 0.0, 0.2, 0.02, 0.0};
        var geometry = new RawWaveTrace.Geometry[]{new RawWaveTrace.Geometry(List.of(new Vec3(2, 1, 2)), VisualPath.REFLECTION), new RawWaveTrace.Geometry(List.of(new Vec3(3, 1, 2), new Vec3(4, 1, 2)), VisualPath.REFRACTION)};
        for (var route : List.of(StationaryJointPathCache.Route.SCALAR, StationaryJointPathCache.Route.SPECTRAL)) {
            var key = cache.key(scope, from, List.of(to), signal.frequencyHz(), signal.propagationSpeed(), 1.0, true, 4, 1, route);
            var ordinary = StationaryJointPathCache.Paths.of(values, 2);
            cache.put(key, new StationaryJointPathCache.Paths[]{ordinary});
            assertSame(ordinary, cache.get(key)[0]);
            try (var raw = new RawWaveTrace(signal, 1, signal.frequencyHz(), 100.0, 0.0)) {
                var lookup = new StationaryJointPathCache.SingleLookup();
                assertNull(cache.lookupSingle(lookup, scope, from, to, signal.frequencyHz(), signal.propagationSpeed(), 1.0, true, 4, 1, route));
                cache.put(lookup.takeMissedKey(), new StationaryJointPathCache.Paths[]{StationaryJointPathCache.Paths.of(values, 2, geometry)});
                var hit = cache.get(key)[0];
                var actual = new WaveMultipathMath.Accumulator();
                hit.addTo(actual, signal.frequencyHz(), 0.0);
                assertEquals(2, raw.paths().size());
                assertEquals(geometry[0].points(), raw.paths().getFirst().points());
                assertEquals(geometry[1].points(), raw.paths().getLast().points());
                var expected = new WaveMultipathMath.Accumulator();
                ordinary.addTo(expected, signal.frequencyHz(), 0.0);
                assertEquals(expected.result(), actual.result());
            }
            cache.put(key, new StationaryJointPathCache.Paths[]{ordinary});
            try (var raw = new RawWaveTrace(signal, 1, signal.frequencyHz(), 100.0, 0.0)) {
                assertNotNull(cache.get(key));
                cache.get(key)[0].visit(signal.frequencyHz(), 0.0, (frequency, amplitude, delay, phase) -> {});
                assertEquals(2, raw.paths().size());
            }
        }
    }

    @Test
    void warmDiffractionCacheUpgradesOnlyTheRequestedEntry() {
        var signal = new FrequencySignal(915e6, 1.0, 0.0, 3e8);
        var cache = new StationaryJointPathCache();
        var scope = new Object();
        var from = new Vec3(0, 1, 0);
        var to = new Vec3(5, 1, 0);
        var values = new double[]{0.3, 0.01, 0.0, 0.2, 0.02, 0.0};
        var lookup = new StationaryJointPathCache.SingleLookup();
        assertNull(cache.lookupDiffraction(lookup, scope, from, to, signal.frequencyHz(), signal.propagationSpeed(), 1.0, 0.0, true, 4, 1, 2));
        cache.putDiffraction(lookup.takeMissedKey(), StationaryJointPathCache.Paths.ofDiffraction(values, 2, false));
        var selection = new WaveArrivalSelection();
        selection.reset(4, signal.frequencyHz());
        selection.acceptSpectral(signal.frequencyHz(), 0.3, 0.01, 0.0);
        selection.acceptSpectral(signal.frequencyHz(), 0.2, 0.02, 0.0);
        var combined = selection.combine(signal.frequencyHz(), 0.4, 0.004, 0.0);
        try (var raw = new RawWaveTrace(signal, 1, signal.frequencyHz(), 100.0, 0.0)) {
            assertNull(cache.lookupDiffraction(lookup, scope, from, to, signal.frequencyHz(), signal.propagationSpeed(), 1.0, 0.0, true, 4, 1, 2));
            selection.observe(raw);
            selection.reset(4, signal.frequencyHz());
            selection.acceptEdge(signal.frequencyHz(), 0.3, 0.01, 0.0, new Point(2, 1, 2));
            selection.acceptMixed(signal.frequencyHz(), 0.2, 0.02, 0.0, new Point(3, 1, 2), new Point(4, 1, 2), false);
            cache.putDiffraction(lookup.takeMissedKey(), selection.stationaryPaths(signal.frequencyHz()));
            selection.reset(4, signal.frequencyHz());
            var paths = cache.lookupDiffraction(lookup, scope, from, to, signal.frequencyHz(), signal.propagationSpeed(), 1.0, 0.0, true, 4, 1, 2);
            assertNotNull(paths);
            assertTrue(raw.beginSelection());
            paths[0].restoreDiffraction(signal.frequencyHz(), selection);
            raw.endSelection();
            selection.publishRaw();
            assertEquals(combined, selection.combine(signal.frequencyHz(), 0.4, 0.004, 0.0));
            assertEquals(2, raw.paths().size());
            assertEquals(4, raw.paths().getFirst().interactions());
            assertEquals(5, raw.paths().getLast().interactions());
            selection.observe(null);
        }
    }

    @Test
    void groupedCacheOnlyRequiresGeometryForObservedLanes() {
        var signal = new FrequencySignal(915e6, 1.0, 0.0, 3e8);
        var cache = new StationaryJointPathCache();
        var key = cache.key(new Object(), new Vec3(0, 1, 0), List.of(new Vec3(3, 1, 0), new Vec3(4, 1, 0), new Vec3(5, 1, 0)), signal.frequencyHz(), signal.propagationSpeed(), 1.0, true, 4, 1, StationaryJointPathCache.Route.BATCH);
        var values = new double[]{0.3, 0.01, 0.0};
        var numeric = StationaryJointPathCache.Paths.of(values, 1);
        var empty = StationaryJointPathCache.Paths.of(values, 0);
        var geometry = new RawWaveTrace.Geometry[]{new RawWaveTrace.Geometry(List.of(new Vec3(2, 1, 2)), VisualPath.REFLECTION)};
        cache.put(key, new StationaryJointPathCache.Paths[]{numeric, numeric, empty});
        try (var group = new RawWaveTrace.Group(3)) {
            group.observe(1, signal, 1, signal.frequencyHz(), 100.0, 0.0);
            group.observe(2, signal, 1, signal.frequencyHz(), 100.0, 0.0);
            assertNull(cache.get(key));
            cache.put(key, new StationaryJointPathCache.Paths[]{numeric, StationaryJointPathCache.Paths.of(values, 1, geometry), empty});
            var cached = cache.get(key);
            assertNotNull(cached);
            assertSame(numeric, cached[0]);
            try (var ignored = group.lane(1)) {
                cached[1].visit(signal.frequencyHz(), 0.0, (frequency, amplitude, delay, phase) -> {});
            }
            assertEquals(1, group.trace(1).paths().size());
            assertTrue(group.trace(2).paths().isEmpty());
        }
        try (var group = new RawWaveTrace.Group(3)) {
            group.observe(0, signal, 1, signal.frequencyHz(), 100.0, 0.0);
            assertNull(cache.get(key));
        }
    }

    @Test
    void partialDiffractionGeometryRequiresIdenticalDependencyProof() {
        var signal = new FrequencySignal(915e6, 1.0, 0.0, 3e8);
        var cache = new StationaryJointPathCache();
        var scope = new Object();
        var from = new Vec3(0, 1, 0);
        var to = new Vec3(5, 1, 0);
        var values = new double[]{0.3, 0.01, 0.0};
        var geometry = new RawWaveTrace.Geometry[]{new RawWaveTrace.Geometry(List.of(new Vec3(2, 1, 2)), VisualPath.DIFFRACTION)};
        var dependency = new WaveDependencyBounds(0, 0, 0, 5, 5, 5);
        var lookup = new StationaryJointPathCache.SingleLookup();
        assertNull(cache.lookupPartialDiffraction(lookup, scope, from, to, signal.frequencyHz(), signal.propagationSpeed(), 1.0, 0.0, 4, 1));
        assertNull(cache.lookupPartialDiffraction(lookup, scope, from, to, signal.frequencyHz(), signal.propagationSpeed(), 1.0, 0.0, 4, 1));
        var key = lookup.takeMissedKey();
        assertNotNull(key);
        cache.put(key, new StationaryJointPathCache.Paths[]{StationaryJointPathCache.Paths.ofDependency(values, 1, dependency, null)});
        try (var raw = new RawWaveTrace(signal, 1, signal.frequencyHz(), 100.0, 0.0)) {
            assertNull(cache.lookupPartialDiffraction(lookup, scope, from, to, signal.frequencyHz(), signal.propagationSpeed(), 1.0, 0.0, 4, 1));
            var different = new WaveDependencyBounds(0, 0, 0, 6, 5, 5);
            cache.put(lookup.takeMissedKey(), new StationaryJointPathCache.Paths[]{StationaryJointPathCache.Paths.ofDependency(values, 1, different, geometry)});
            assertNull(cache.lookupPartialDiffraction(lookup, scope, from, to, signal.frequencyHz(), signal.propagationSpeed(), 1.0, 0.0, 4, 1));
            var matching = new WaveDependencyBounds(0, 0, 0, 5, 5, 5);
            cache.put(lookup.takeMissedKey(), new StationaryJointPathCache.Paths[]{StationaryJointPathCache.Paths.ofDependency(values, 1, matching, geometry)});
            var hit = cache.lookupPartialDiffraction(lookup, scope, from, to, signal.frequencyHz(), signal.propagationSpeed(), 1.0, 0.0, 4, 1);
            assertNotNull(hit);
            assertSame(dependency, hit[0].dependency);
            hit[0].visit(signal.frequencyHz(), 0.0, (frequency, amplitude, delay, phase) -> {});
            assertEquals(geometry[0].points(), raw.paths().getFirst().points());
        }
    }
}
