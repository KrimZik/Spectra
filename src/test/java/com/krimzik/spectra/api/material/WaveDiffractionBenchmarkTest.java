package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.MaterialAttenuationMath;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WaveDiffractionBenchmarkTest {
    private static final int SIZE = 32, CASES = 1024, REPEATS = 4, WARMUP = 8, SAMPLES = 9;
    private static final double WAVELENGTH = 299792458.0 / 915000000.0, HEIGHT = 0.5, TARGET_US = 20.0;
    private static volatile double checksum;

    private record Pair(WavePathGeometry.Point source, WavePathGeometry.Point receiver) {}
    private record Fixture(List<WaveMaterialGeometry.CellGrid> tiles, List<WaveMaterialGeometry.DiffractionEdge> edges) {}

    private static ResourceLocation material(int x, int y, int z, int count) {
        return x >= 2 && y >= 2 && z >= 2 && x < 2 + count * 7 && y < 2 + count * 7 && z < 2 + count * 7 && (x - 2) % 7 < 3 && (y - 2) % 7 < 3 && (z - 2) % 7 < 3 ? FrequencyMaterialClassifier.STONE : FrequencyMaterialClassifier.AIR;
    }

    private static Fixture fixture(int count) {
        WaveMaterialGeometry.MaterialReader reader = (x, y, z) -> material(x, y, z, count);
        var cells = new ResourceLocation[SIZE * SIZE * SIZE];
        for (int y = 0; y < SIZE; y++) for (int z = 0; z < SIZE; z++) for (int x = 0; x < SIZE; x++) cells[(y * SIZE + z) * SIZE + x] = reader.material(x, y, z);
        var geometry = WaveMaterialGeometry.capture(reader, 0, 0, 0, SIZE - 1, SIZE - 1, SIZE - 1);
        var tiles = List.of(new WaveMaterialGeometry.CellGrid(geometry, cells, new Object[cells.length], 0, 0, 0, 0, SIZE, SIZE, SIZE));
        var prepared = new WaveMaterialGeometry.DiffractionGeometry();
        var edges = prepared.edges(tiles);
        assertEquals(12 * count * count * count, edges.size());
        assertSame(edges, prepared.edges(tiles));
        return new Fixture(tiles, edges);
    }

    private static Pair[] pairs() {
        var random = new Random(9);
        var pairs = new Pair[CASES];
        for (int i = 0; i < pairs.length; i++) pairs[i] = new Pair(new WavePathGeometry.Point(0.2, 1 + random.nextDouble() * 29, 1 + random.nextDouble() * 29), new WavePathGeometry.Point(31.8, 1 + random.nextDouble() * 29, 1 + random.nextDouble() * 29));
        return pairs;
    }

    @Test
    void preparedBlockEdgesMatchGeneralSolver() {
        var pairs = pairs();
        for (int count : new int[]{1, 2, 4}) {
            var fixture = fixture(count);
            for (var pair : pairs) for (var edge : fixture.edges()) assertEquals(WavePathGeometry.diffractionPoint(pair.source(), pair.receiver(), edge.start(), edge.end()), edge.point(pair.source(), pair.receiver()));
            assertEquals(scan(fixture.edges(), pairs, false, true, 1), scan(fixture.edges(), pairs, true, true, 1), 0.0);
        }
    }

    @Test
    void measurePreparedDiffractionMath() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure diffraction mathematics");
        var pairs = pairs();
        for (int count : new int[]{1, 2, 4}) {
            var fixture = fixture(count);
            var preparation = new double[SAMPLES];
            for (int i = -WARMUP; i < SAMPLES; i++) {
                long start = System.nanoTime();
                var prepared = new WaveMaterialGeometry.DiffractionGeometry();
                var edges = prepared.edges(fixture.tiles());
                double us = (System.nanoTime() - start) / 1000.0;
                assertEquals(fixture.edges(), edges);
                if (i >= 0) preparation[i] = us;
            }

            Arrays.sort(preparation);
            System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-PREPARE] edges=%d medianUs=%.3f maxSampleUs=%.3f%n", fixture.edges().size(), preparation[SAMPLES / 2], preparation[SAMPLES - 1]);
            for (boolean loss : new boolean[]{false, true}) {
                var previous = new double[SAMPLES];
                var optimized = new double[SAMPLES];
                assertEquals(scan(fixture.edges(), pairs, false, loss, 1), scan(fixture.edges(), pairs, true, loss, 1), 0.0);
                for (int i = -WARMUP; i < SAMPLES; i++) for (int order = 0; order < 2; order++) {
                    boolean fast = ((i + order) & 1) == 0;
                    long start = System.nanoTime();
                    scan(fixture.edges(), pairs, fast, loss, REPEATS);
                    double us = (System.nanoTime() - start) / (1000.0 * REPEATS * CASES);
                    if (i >= 0) (fast ? optimized : previous)[i] = us;
                }

                Arrays.sort(previous);
                Arrays.sort(optimized);
                double oldMedian = previous[SAMPLES / 2], newMedian = optimized[SAMPLES / 2];
                System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-MATH] edges=%d pairs=%d lossKernel=%s previousUs=%.3f optimizedUs=%.3f speedup=%.3f maxSampleUs=%.3f under20Us=%s%n", fixture.edges().size(), CASES, loss, oldMedian, newMedian, oldMedian / newMedian, optimized[SAMPLES - 1], newMedian < TARGET_US);
            }
        }
    }

    @Test
    void measurePreparedDiffractionAmplitude() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure diffraction mathematics");
        var pairs = pairs();
        for (int count : new int[]{1, 2, 4}) {
            var fixture = fixture(count);
            double expected = scanAmplitude(fixture.edges(), pairs, false, 1);
            double actual = scanAmplitude(fixture.edges(), pairs, true, 1);
            assertEquals(expected, actual, Math.abs(expected) * 1.0e-12);
            var previous = new double[SAMPLES];
            var optimized = new double[SAMPLES];
            for (int i = -WARMUP; i < SAMPLES; i++) for (int order = 0; order < 2; order++) {
                boolean fast = ((i + order) & 1) == 0;
                long start = System.nanoTime();
                scanAmplitude(fixture.edges(), pairs, fast, REPEATS);
                double us = (System.nanoTime() - start) / (1000.0 * REPEATS * CASES);
                if (i >= 0) (fast ? optimized : previous)[i] = us;
            }

            Arrays.sort(previous);
            Arrays.sort(optimized);
            System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-AMPLITUDE-SCAN] edges=%d pairs=%d previousUs=%.3f optimizedUs=%.3f speedup=%.3f maxSampleUs=%.3f%n", fixture.edges().size(), CASES, previous[SAMPLES / 2], optimized[SAMPLES / 2], previous[SAMPLES / 2] / optimized[SAMPLES / 2], optimized[SAMPLES - 1]);
        }
    }

    @Test
    void measurePreparedDiffractionPhase() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure diffraction mathematics");
        var pairs = pairs();
        for (int count : new int[]{1, 2, 4}) {
            var fixture = fixture(count);
            var times = new double[SAMPLES];
            for (int i = -WARMUP; i < SAMPLES; i++) {
                long start = System.nanoTime();
                scanPhase(fixture.edges(), pairs, REPEATS);
                if (i >= 0) times[i] = (System.nanoTime() - start) / (1000.0 * REPEATS * CASES);
            }

            Arrays.sort(times);
            System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-PHASE-SCAN] edges=%d pairs=%d medianUs=%.3f maxSampleUs=%.3f%n", fixture.edges().size(), CASES, times[SAMPLES / 2], times[SAMPLES - 1]);
        }
    }

    private static void scanPhase(List<WaveMaterialGeometry.DiffractionEdge> edges, Pair[] pairs, int repeats) {
        double sum = 0.0;
        for (int round = 0; round < repeats; round++) for (var pair : pairs) {
            double direct = pair.source().distanceTo(pair.receiver());
            for (var edge : edges) {
                var point = edge.point(pair.source(), pair.receiver());
                if (point != null) {
                    double distance = pair.source().distanceTo(point) + pair.receiver().distanceTo(point);
                    double parameter = Math.sqrt(4.0 * Math.max(0.0, distance - direct) / WAVELENGTH);
                    sum += WavePathGeometry.knifeEdgeAmplitudeFactor(parameter) / Math.max(1.0, distance) + WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(parameter) + distance / 299792458.0;
                }
            }
        }

        checksum = sum;
    }

    private static double scanAmplitude(List<WaveMaterialGeometry.DiffractionEdge> edges, Pair[] pairs, boolean fast, int repeats) {
        double sum = 0.0;
        for (int round = 0; round < repeats; round++) for (var pair : pairs) for (var edge : edges) {
            var point = edge.point(pair.source(), pair.receiver());
            if (point != null) {
                double first = pair.source().distanceTo(point), second = pair.receiver().distanceTo(point);
                sum += fast ? WavePathGeometry.knifeEdgeAmplitudeFactor(WAVELENGTH, first, second, HEIGHT) : MaterialAttenuationMath.amplitudeFactor(WavePathGeometry.knifeEdgeLossDb(WAVELENGTH, first, second, HEIGHT));
            }
        }

        checksum = sum;
        return sum;
    }

    private static double scan(List<WaveMaterialGeometry.DiffractionEdge> edges, Pair[] pairs, boolean fast, boolean loss, int repeats) {
        double sum = 0.0;
        for (int round = 0; round < repeats; round++) for (var pair : pairs) for (var edge : edges) {
            var point = fast ? edge.point(pair.source(), pair.receiver()) : WavePathGeometry.diffractionPoint(pair.source(), pair.receiver(), edge.start(), edge.end());
            if (point != null) {
                sum += point.x() + point.y() + point.z();
                if (loss) sum += WavePathGeometry.knifeEdgeLossDb(WAVELENGTH, pair.source().distanceTo(point), pair.receiver().distanceTo(point), HEIGHT);
            }
        }

        checksum = sum;
        return sum;
    }
}
