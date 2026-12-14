package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveMultipathMath;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
import com.krimzik.spectra.math.StationaryReflectionCache;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WaveArrivalSelectionTest {
    private static final double FREQUENCY = 915000000.0, SPEED = 299792458.0;
    private static volatile double checksum;
    private record Arrival(double amplitude, double delay, double phase) {}
    private record Pair(WavePathGeometry.Point source, WavePathGeometry.Point receiver) {}

    private static List<Arrival> selected(WaveArrivalSelection selection) {
        var result = new ArrayList<Arrival>();
        selection.forEach((amplitude, delay, phase) -> result.add(new Arrival(amplitude, delay, phase)));
        return result;
    }

    @Test
    void boundedSelectionMatchesStableExhaustiveRanking() {
        var random = new Random(723);
        var selection = new WaveArrivalSelection();
        for (int i = 0; i < 50000; i++) {
            int limit = 1 + random.nextInt(8);
            selection.reset(limit);
            var reference = new ArrayList<Arrival>();
            for (int j = 0, n = random.nextInt(96); j < n; j++) {
                var arrival = new Arrival(random.nextInt(24) * 0.01, random.nextDouble() * 1.0e-7, random.nextDouble());
                if (arrival.amplitude() > 0.0) reference.add(arrival);
                if ((j & 1) == 0) selection.acceptDepth(1, arrival.amplitude(), arrival.delay(), arrival.phase());
                else selection.accept((WavePathGeometry.Point) null, arrival.amplitude(), arrival.delay(), arrival.phase());
            }
            selection.acceptDepth(0, 1.0, 0.0, 0.0);
            reference.sort(Comparator.comparingDouble(Arrival::amplitude).reversed());
            var expected = reference.subList(0, Math.min(limit - 1, reference.size()));
            assertEquals(expected, selected(selection));
            var accumulator = new WaveMultipathMath.Accumulator();
            double direct = i % 2 == 0 ? 0.0 : 0.1;
            accumulator.add(direct, FREQUENCY, 1.0e-8, 0.3);
            for (var arrival : expected) accumulator.add(arrival.amplitude(), FREQUENCY, arrival.delay(), arrival.phase());
            assertEquals(WavePathSolver.finishReception(accumulator), selection.combine(FREQUENCY, direct, 1.0e-8, 0.3));
        }
    }

    private static List<WaveMaterialGeometry.DiffractionEdge> edges(int size) {
        var result = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        for (int x = 0; x < size; x++) for (int y = 0; y < size; y++) for (int z = 0; z < size; z++) for (int axis = 0; axis < 3; axis++) for (int q = 0; q < 4; q++) {
            int[] point = {2 + 7 * x, 2 + 7 * y, 2 + 7 * z};
            if ((q & 1) == 0) point[(axis + 1) % 3] += 3;
            if ((q & 2) == 0) point[(axis + 2) % 3] += 3;
            result.add(new WaveMaterialGeometry.DiffractionEdge(point[0], point[1], point[2], axis, 3, q, FrequencyMaterialClassifier.STONE));
        }
        return List.copyOf(result);
    }

    private static Pair[] pairs(int count) {
        var result = new Pair[count];
        var random = new Random(112);
        for (int i = 0; i < count; i++) result[i] = new Pair(new WavePathGeometry.Point(0.2, 1 + random.nextDouble() * 29, 1 + random.nextDouble() * 29), new WavePathGeometry.Point(31.8, 1 + random.nextDouble() * 29, 1 + random.nextDouble() * 29));
        return result;
    }

    private static final class Legs implements WaveDiffractionPaths.AirLeg {
        long calls;

        @Override
        public double lossDb(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) {
            calls++;
            return ((int) Math.abs(from.y() + to.z())) % 7 == 0 ? Double.NaN : distance * 0.05;
        }
    }

    private static void seed(WaveArrivalSelection selection, int maxPaths, double amplitude) {
        selection.reset(maxPaths);
        if (amplitude > 0.0) for (int i = 0; i < maxPaths - 1; i++) selection.accept(amplitude * (1.0 + i * 0.1), 1.0e-7, i * 0.2);
    }

    @Test
    void conservativeCutoffPreservesArrivalsAndSkipsMaterialTraversal() {
        var reference = new WaveArrivalSelection();
        var optimized = new WaveArrivalSelection();
        var unbounded = (WaveDiffractionPaths.Arrival) reference::accept;
        var before = new Legs();
        var after = new Legs();
        var edges = edges(4);
        for (var pair : pairs(2048)) for (int limit : new int[]{1, 2, 4, 8}) for (double amplitude : new double[]{0.0, 0.001, 0.02}) {
            seed(reference, limit, amplitude);
            seed(optimized, limit, amplitude);
            WaveDiffractionPaths.visit(edges, pair.source(), pair.receiver(), FREQUENCY, SPEED, 1.0, 0.3, before, unbounded);
            WaveDiffractionPaths.visit(edges, pair.source(), pair.receiver(), FREQUENCY, SPEED, 1.0, 0.3, after, optimized);
            assertEquals(selected(reference), selected(optimized));
        }
        assertTrue(after.calls < before.calls);
    }

    @Test
    void grazingCandidateAndExactCutoffTiesRemainStable() {
        var edge = new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, 2, 8, 3, FrequencyMaterialClassifier.STONE);
        var from = new WavePathGeometry.Point(3, -1, 4);
        var to = new WavePathGeometry.Point(-1, 1.0 / 3.0 + 1.0e-10, 4);
        var reference = new ArrayList<Arrival>();
        WaveDiffractionPaths.visit(List.of(edge), from, to, FREQUENCY, SPEED, 1.0, 0.3, (a, b, distance) -> 0.0, (point, amplitude, delay, phase) -> reference.add(new Arrival(amplitude, delay, phase)));
        assertEquals(1, reference.size());
        var candidate = reference.getFirst();
        var selection = new WaveArrivalSelection();
        for (double cutoff : new double[]{Math.nextDown(candidate.amplitude()), candidate.amplitude(), Math.nextUp(candidate.amplitude())}) {
            selection.reset(2);
            var seeded = new Arrival(cutoff, 1.0e-7, 0.9);
            selection.accept(seeded.amplitude(), seeded.delay(), seeded.phase());
            WaveDiffractionPaths.visit(List.of(edge), from, to, FREQUENCY, SPEED, 1.0, 0.3, (a, b, distance) -> 0.0, selection);
            assertEquals(List.of(candidate.amplitude() > cutoff ? candidate : seeded), selected(selection));
        }
    }

    @Test
    void existingReflectionAndCacheArrivalsShareDiffractionAllowance() {
        var from = new WavePathGeometry.Point(2, 3, 2);
        var to = new WavePathGeometry.Point(5, 3, 7);
        var prepared = WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(new WavePathGeometry.Point(0, 0, 0), new WavePathGeometry.Point(0, 1, 0), new WavePathGeometry.Point(1, 0, 0), new WavePathGeometry.Point(0, 0, 1), 20, 20, -0.7), new WavePathSolver.Surface(new WavePathGeometry.Point(0, 8, 0), new WavePathGeometry.Point(0, 1, 0), new WavePathGeometry.Point(1, 0, 0), new WavePathGeometry.Point(0, 0, 1), 20, 20, 0.6)));
        var cache = new StationaryReflectionCache();
        var selection = new WaveArrivalSelection();
        var cachedSelection = new WaveArrivalSelection();
        for (int depth = 1; depth <= 3; depth++) for (int limit : new int[]{2, 4, 8}) {
            selection.reset(limit);
            cachedSelection.reset(limit);
            WavePathSolver.visitPreparedWithBounces(from, to, FREQUENCY, SPEED, 1.0, 0.3, limit, depth, prepared, (a, b) -> 1.0, 0.0, 0.0, selection);
            var cached = cache.resolve("scope", from, to, 1.0, limit, depth, "loss", prepared, () -> (a, b) -> 1.0);
            assertNotNull(cached);
            cached.forEach(SPEED, 0.3, cachedSelection);
            assertEquals(selected(selection), selected(cachedSelection));
            assertTrue(!selected(selection).isEmpty());
            var corner = new WavePathGeometry.Point(4, 4, 4);
            selection.accept(corner, 0.5, 2.0e-8, 0.9);
            cachedSelection.accept(corner, 0.5, 2.0e-8, 0.9);
            assertEquals(new Arrival(0.5, 2.0e-8, 0.9), selected(selection).getFirst());
            assertEquals(selection.combine(FREQUENCY, 0.2, 1.0e-8, 0.3), cachedSelection.combine(FREQUENCY, 0.2, 1.0e-8, 0.3));
            assertTrue(selection.combine(FREQUENCY, 0.2, 1.0e-8, 0.3).paths() <= limit);
        }
    }

    private static long scan(List<WaveMaterialGeometry.DiffractionEdge> edges, Pair[] pairs, boolean bounded, double amplitude, int repeats) {
        var selection = new WaveArrivalSelection();
        WaveDiffractionPaths.Arrival visitor = bounded ? selection : selection::accept;
        var legs = new Legs();
        double sum = 0.0;
        for (int repeat = 0; repeat < repeats; repeat++) for (var pair : pairs) {
            seed(selection, 8, amplitude);
            WaveDiffractionPaths.visit(edges, pair.source(), pair.receiver(), FREQUENCY, SPEED, 1.0, 0.3, legs, visitor);
            sum += selection.combine(FREQUENCY, 0.01, 1.0e-7, 0.3).power();
        }
        checksum = sum;
        return legs.calls;
    }

    @Test
    void measureBoundedArrivalSelection() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure diffraction mathematics");
        var pairs = pairs(1024);
        for (int size : new int[]{1, 2, 4}) for (double amplitude : new double[]{0.0, 0.005, 0.02}) {
            var edges = edges(size);
            double[] previous = new double[9], optimized = new double[9];
            long callsBefore = scan(edges, pairs, false, amplitude, 1);
            double expected = checksum;
            long callsAfter = scan(edges, pairs, true, amplitude, 1);
            assertEquals(expected, checksum, 0.0);
            for (int sample = -6; sample < 9; sample++) for (int pass = 0; pass < 2; pass++) {
                boolean bounded = ((sample + pass) & 1) == 0;
                long start = System.nanoTime();
                scan(edges, pairs, bounded, amplitude, 8);
                double elapsed = (System.nanoTime() - start) / (1000.0 * 8 * pairs.length);
                if (sample >= 0) (bounded ? optimized : previous)[sample] = elapsed;
            }
            Arrays.sort(previous);
            Arrays.sort(optimized);
            System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-SELECTION] edges=%d seed=%.3f previousUs=%.3f optimizedUs=%.3f speedup=%.3f legsBefore=%d legsAfter=%d%n", edges.size(), amplitude, previous[4], optimized[4], previous[4] / optimized[4], callsBefore, callsAfter);
        }
    }
}
