package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.math.WavePathSolver;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WavePartialDiffractionCacheTest {
    private static final double F = 915e6, C = 299792458.0;
    private static final Vec3 TX = new Vec3(0, 0, 0), RX = new Vec3(100, 100, 0);
    private static final WaveDependencyBounds DEPENDENCY = new WaveDependencyBounds(0, 0, 0, 100, 100, 0);
    private record Arrival(double frequency, double amplitude, double delay, double phase) {}

    private static List<Arrival> arrivals(WaveArrivalSelection selection) {
        var result = new ArrayList<Arrival>();
        selection.forEachSpectral((f, a, d, p) -> result.add(new Arrival(f, a, d, p)));
        return result;
    }

    private static StationaryJointPathCache.Paths[] lookup(StationaryJointPathCache cache, StationaryJointPathCache.SingleLookup lookup, Object scope, Vec3 receiver, double phase, int mode) {
        return cache.lookupPartialDiffraction(lookup, scope, TX, receiver, F, C, 1, phase, 8, mode);
    }

    @Test
    void dependencyBoundsRejectOnlyStrictSeparation() {
        var builder = new WaveDependencyBounds.Builder();
        builder.reset();
        builder.include(0, 0, 0);
        builder.include(100, 100, 0);
        builder.include(55, 45, 4);
        var dependency = builder.freeze(0.0);
        assertNotNull(dependency);
        assertTrue(dependency.separated(new WaveDependencyBounds(40, 40, 5, 50, 50, 7)));
        assertFalse(dependency.separated(new WaveDependencyBounds(40, 40, 4, 50, 50, 7)));
        assertFalse(dependency.separated(null));
        assertFalse(dependency.separated(new WaveDependencyBounds(40, 40, -1, 50, 50, 7)));
        builder.include(Double.NaN, 0, 0);
        assertNull(builder.freeze(0.0));
        builder.reset();
        assertNull(builder.freeze(0.0));
    }

    @Test
    void partialEntriesRequireRepeatAdmissionAndExactKeyAndNeverPromote() {
        var cache = new StationaryJointPathCache(128);
        var lookup = new StationaryJointPathCache.SingleLookup();
        var scope = new Object();
        assertNull(lookup(cache, lookup, scope, RX, 0.3, 1));
        assertNull(lookup.takeMissedKey());
        assertNull(lookup(cache, lookup, scope, RX, 0.3, 1));
        var key = lookup.takeMissedKey();
        assertNotNull(key);
        var paths = new StationaryJointPathCache.Paths[]{new StationaryJointPathCache.Paths(new double[]{0.1, 1e-7, 0.3}, 1, DEPENDENCY)};
        cache.put(key, paths);
        assertSame(DEPENDENCY, lookup(cache, lookup, scope, RX, 0.3, 1)[0].dependency);
        assertNull(lookup(cache, lookup, new Object(), RX, 0.3, 1));
        assertNull(lookup(cache, lookup, scope, RX, 0.31, 1));
        assertNull(lookup(cache, lookup, scope, RX, 0.3, 2));
        assertNull(lookup(cache, lookup, scope, new Vec3(100, Math.nextUp(100.0), 0), 0.3, 1));
        assertTrue(cache.summary().contains("protectedPairs=0"));
        cache.clear();
        cache.put(key, paths);
        assertNull(lookup(cache, lookup, scope, RX, 0.3, 1));
    }

    @Test
    void independentGroupsPreserveCompetitionAndEqualAmplitudeOrder() {
        var random = new Random(483759);
        var direct = new WaveArrivalSelection();
        var merged = new WaveArrivalSelection();
        for (int iteration = 0; iteration < 4096; iteration++) {
            int limit = 2 + iteration % 7;
            direct.reset(limit, F);
            merged.reset(limit, F);
            for (int group = 0; group < 4; group++) {
                var scratch = merged.partialSelection();
                for (int i = 0; i < 12; i++) {
                    double amplitude = (1 + random.nextInt(8)) * 0.01;
                    double delay = random.nextDouble() * 1e-6, phase = random.nextDouble();
                    direct.acceptSpectral(F, amplitude, delay, phase);
                    scratch.acceptSpectral(F, amplitude, delay, phase);
                }
                scratch.stationaryPaths(F, DEPENDENCY).replay(F, merged);
            }
            assertEquals(arrivals(direct), arrivals(merged));
        }
    }

    @Test
    void coupledGroupReplayMatchesLiveSelectionWithCompetingArrivals() {
        var source = new Point(0, 0, 0);
        var receiver = new Point(100, 100, 0);
        var edges = List.of(new WaveMaterialGeometry.DiffractionEdge(30, 31, -32, 2, 64, 1, FrequencyMaterialClassifier.STONE), new WaveMaterialGeometry.DiffractionEdge(65, 66, -32, 2, 64, 1, FrequencyMaterialClassifier.STONE));
        var pairs = new WaveDiffractionPairs(edges);
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        var expected = new WaveArrivalSelection();
        WaveDiffractionPaths.AirLeg legs = (a, b, d) -> d * 0.001;
        for (int i = 0; i < 256; i++) {
            int limit = 2 + i % 7;
            double frequency = F * (0.95 + i * 0.1 / 255.0);
            selection.reset(limit, frequency);
            expected.reset(limit, frequency);
            for (int j = 0; j < i % 8; j++) {
                double amplitude = 1e-4 * (j + 1);
                selection.accept(amplitude, 1e-7, j);
                expected.accept(amplitude, 1e-7, j);
            }
            var scratch = selection.partialSelection();
            pairs.visitCoupledPaths(source, receiver, workspace, frequency, C, 1, 0.3, scratch, legs);
            assertFalse(arrivals(scratch).isEmpty());
            scratch.stationaryPaths(frequency, DEPENDENCY).replay(frequency, selection);
            pairs.visitCoupledPaths(source, receiver, workspace, frequency, C, 1, 0.3, expected, legs);
            assertEquals(arrivals(expected), arrivals(selection));
        }
    }

    @Test
    void coupledEndpointRejectionPreservesEmptyResults() {
        var random = new Random(89371);
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        WaveDiffractionPaths.AirLeg legs = (a, b, d) -> d * 0.001;
        int rejected = 0;
        for (int i = 0; i < 8192; i++) {
            var edges = new java.util.ArrayList<WaveMaterialGeometry.DiffractionEdge>();
            for (int j = 0; j < 2 + i % 5; j++) edges.add(new WaveMaterialGeometry.DiffractionEdge(random.nextInt(21) - 10, random.nextInt(21) - 10, random.nextInt(21) - 10, random.nextInt(3), 1 + random.nextInt(20), random.nextInt(4), FrequencyMaterialClassifier.STONE));
            var pairs = new WaveDiffractionPairs(edges);
            var source = new Point(random.nextDouble() * 30 - 15, random.nextDouble() * 30 - 15, random.nextDouble() * 30 - 15);
            var receiver = new Point(random.nextDouble() * 30 - 15, random.nextDouble() * 30 - 15, random.nextDouble() * 30 - 15);
            if (pairs.possibleCoupledEndpoints(source, receiver)) continue;
            rejected++;
            selection.reset(8, F);
            pairs.visitCoupledPaths(source, receiver, workspace, F, C, 1, 0.3, selection, legs);
            assertTrue(arrivals(selection).isEmpty());
        }
        assertTrue(rejected > 100);
    }

    @Test
    void reflectedPlaneRangesPreserveFullSearchOrder() {
        var edges = List.of(new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, 2, 8, 3, FrequencyMaterialClassifier.STONE));
        var base = WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(new Point(2, -2, 4), new Point(0, 1, 0), new Point(1, 0, 0), new Point(0, 0, 1), 2, 2, 0.5, true)));
        var extra = List.of(List.of(new WavePathSolver.Surface(new Point(-2, 2, 4), new Point(1, 0, 0), new Point(0, 1, 0), new Point(0, 0, 1), 2, 2, 0.7, true)));
        var surfaces = WavePathSolver.prepareSurfacesWithCoplanarGroups(base, extra);
        var source = new Point(3, -1, 4);
        var receiver = new Point(-1, 3, 4);
        var tx = new FrequencyMotionSnapshot(source.x(), source.y(), source.z(), 0, 0, 0);
        var rx = new FrequencyMotionSnapshot(receiver.x(), receiver.y(), receiver.z(), 0, 0, 0);
        var selection = new WaveArrivalSelection();
        var expected = new WaveArrivalSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        WaveDiffractionPaths.AirLeg legs = (a, b, d) -> d * 0.001;
        WaveDiffractionPaths.ReflectorMotion motion = (index, point) -> new FrequencyMotionSnapshot(point.x(), point.y(), point.z(), 0, 0, 0);
        for (int i = 0; i < 32; i++) {
            int limit = 2 + i % 7;
            selection.reset(limit, F);
            expected.reset(limit, F);
            WaveDiffractionPaths.visitReflected(edges, surfaces, source, receiver, F, C, 1, 0.3, legs, expected, workspace, null, tx, rx, f -> true, motion);
            var scratch = selection.partialSelection();
            WaveDiffractionPaths.visitReflected(edges, surfaces, source, receiver, F, C, 1, 0.3, legs, scratch, workspace, null, tx, rx, f -> true, motion, 0, base.planeCount());
            scratch.stationaryPaths(F, DEPENDENCY).replay(F, selection);
            WaveDiffractionPaths.visitReflected(edges, surfaces, source, receiver, F, C, 1, 0.3, legs, selection, workspace, null, tx, rx, f -> true, motion, base.planeCount(), surfaces.planeCount());
            assertFalse(arrivals(expected).isEmpty());
            assertEquals(arrivals(expected), arrivals(selection));
        }
    }
}
