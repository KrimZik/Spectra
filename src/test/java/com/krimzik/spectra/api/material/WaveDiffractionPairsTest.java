package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.FrequencyPropagation;
import com.krimzik.spectra.math.MaterialAttenuationMath;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WaveDiffractionPairsTest {
    private static volatile double checksum;

    private record Input(WavePathGeometry.Point source, WavePathGeometry.Point receiver) {}
    private record Result(WaveMaterialGeometry.DiffractionEdge first, WaveMaterialGeometry.DiffractionEdge second, double firstPosition, double secondPosition) {}

    private static double coordinate(WavePathGeometry.Point p, int axis) {
        return axis == 0 ? p.x() : axis == 1 ? p.y() : p.z();
    }

    private static double transverse(WavePathGeometry.Point p, WaveMaterialGeometry.DiffractionEdge edge) {
        double a = coordinate(p, (edge.axis() + 1) % 3) - edge.acrossA(), b = coordinate(p, (edge.axis() + 2) % 3) - edge.acrossB();
        return Math.sqrt(Math.fma(a, a, b * b));
    }

    private static final class Exhaustive {
        private final List<WaveMaterialGeometry.DiffractionEdge> edges;
        private final WavePathGeometry.Point[] starts;
        private final double[] positions = new double[2];

        Exhaustive(List<WaveMaterialGeometry.DiffractionEdge> edges) {
            this.edges = edges;
            starts = new WavePathGeometry.Point[edges.size()];
            for (int i = 0; i < starts.length; i++) starts[i] = edges.get(i).start();
        }

        void visit(Input input, WaveDiffractionPairs.Candidate candidate) {
            for (int i = 0; i < edges.size(); i++) {
                var first = edges.get(i);
                for (int j = 0; j < edges.size(); j++) {
                    var second = edges.get(j);
                    if (first.axis() != second.axis() || !WaveDiffractionPaths.shadow(first, input.source(), starts[j]) || !WaveDiffractionPaths.shadow(second, starts[i], input.receiver())) continue;
                    double a = transverse(input.source(), first), b = transverse(starts[i], second), c = transverse(input.receiver(), second);
                    double firstMin = first.along(), secondMin = second.along();
                    if (WavePathGeometry.parallelDiffractionPositions(coordinate(input.source(), first.axis()), coordinate(input.receiver(), first.axis()), a, b, c, firstMin, firstMin + first.length(), secondMin, secondMin + second.length(), positions)) candidate.accept(first, second, positions[0], positions[1]);
                }
            }
        }
    }

    private static List<WaveMaterialGeometry.DiffractionEdge> edges(Random random, int count, int layout) {
        var result = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        for (int i = 0; i < count; i++) {
            int x = random.nextInt(64) - 32, y = random.nextInt(64) - 32, z = random.nextInt(64) - 32;
            int axis = layout == 1 ? 2 : random.nextInt(3), length = 1 + random.nextInt(32);
            if (layout == 1) { z = -32; length = 64; }
            result.add(new WaveMaterialGeometry.DiffractionEdge(x, y, z, axis, length, random.nextInt(4), FrequencyMaterialClassifier.STONE));
        }
        if (layout != 2) result.sort(Comparator.comparingInt(WaveMaterialGeometry.DiffractionEdge::axis).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossA).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossB).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::along));
        return List.copyOf(result);
    }

    private static Input input(Random random) {
        return new Input(new WavePathGeometry.Point(random.nextDouble() * 96 - 48, random.nextDouble() * 96 - 48, random.nextDouble() * 96 - 48), new WavePathGeometry.Point(random.nextDouble() * 96 - 48, random.nextDouble() * 96 - 48, random.nextDouble() * 96 - 48));
    }

    private static void compare(List<WaveMaterialGeometry.DiffractionEdge> edges, Input[] inputs) {
        var exhaustive = new Exhaustive(edges);
        var optimized = new WaveDiffractionPairs(edges);
        var workspace = new WaveDiffractionPairs.Workspace();
        var expected = new ArrayList<Result>();
        var actual = new ArrayList<Result>();
        WaveDiffractionPairs.Candidate a = (first, second, p, q) -> expected.add(new Result(first, second, p, q));
        WaveDiffractionPairs.Candidate b = (first, second, p, q) -> actual.add(new Result(first, second, p, q));
        for (var input : inputs) {
            expected.clear();
            actual.clear();
            exhaustive.visit(input, a);
            optimized.visit(input.source(), input.receiver(), workspace, b);
            assertEquals(expected, actual);
        }
    }

    @Test
    void matchesExhaustiveOrderedCandidates() {
        var random = new Random(1149);
        for (int layout = 0; layout < 3; layout++) for (int i = 0; i < 100; i++) {
            var inputs = new Input[64];
            for (int j = 0; j < inputs.length; j++) inputs[j] = input(random);
            compare(edges(random, 12 + random.nextInt(85), layout), inputs);
        }
    }

    @Test
    void preservesBoundariesAndReciprocalPaths() {
        var random = new Random(79);
        var edges = edges(random, 96, 1);
        var inputs = new Input[512];
        for (int i = 0; i < inputs.length; i += 2) {
            double z = i % 4 == 0 ? -32.0 : Math.nextUp(-32.0);
            var source = new WavePathGeometry.Point(random.nextInt(64) - 32, random.nextInt(64) - 32, z);
            var receiver = new WavePathGeometry.Point(random.nextInt(64) - 32, random.nextInt(64) - 32, i % 4 == 0 ? 32.0 : Math.nextDown(32.0));
            inputs[i] = new Input(source, receiver);
            inputs[i + 1] = new Input(receiver, source);
        }
        compare(edges, inputs);
    }

    @Test
    void retainsValidDoubleShadowAndExtremeCoordinates() {
        var random = new Random(441);
        for (int shift : new int[]{0, -30000000, 30000000, Integer.MAX_VALUE - 128, Integer.MIN_VALUE + 128}) {
            var edges = List.of(new WaveMaterialGeometry.DiffractionEdge(shift, shift, shift - 8, 2, 16, 1, FrequencyMaterialClassifier.STONE), new WaveMaterialGeometry.DiffractionEdge(shift + 4, shift + 4, shift - 8, 2, 16, 1, FrequencyMaterialClassifier.STONE));
            var source = new WavePathGeometry.Point(shift - 1.0, shift - 4.0, shift - 1.0);
            var receiver = new WavePathGeometry.Point(shift + 8.0, shift + 5.0, shift + 1.0);
            var accumulator = new Accumulator();
            new WaveDiffractionPairs(edges).visit(source, receiver, new WaveDiffractionPairs.Workspace(), accumulator);
            assertEquals(1, accumulator.count);
            var inputs = new Input[130];
            inputs[0] = new Input(source, receiver);
            inputs[1] = new Input(receiver, source);
            for (int i = 2; i < inputs.length; i++) {
                var input = input(random);
                var p = input.source();
                var q = input.receiver();
                inputs[i] = new Input(new WavePathGeometry.Point(shift + p.x(), shift + p.y(), shift + p.z()), new WavePathGeometry.Point(shift + q.x(), shift + q.y(), shift + q.z()));
            }
            compare(edges, inputs);
        }
    }

    @Test
    void reusesCapturedEdgeGeometry() {
        WaveMaterialGeometry.MaterialReader reader = (x, y, z) -> (x == 1 && y == 1 || x == 4 && y == 4) && z >= 1 && z <= 4 ? FrequencyMaterialClassifier.STONE : FrequencyMaterialClassifier.AIR;
        int size = 7;
        var materials = new ResourceLocation[size * size * size];
        for (int y = 0; y < size; y++) for (int z = 0; z < size; z++) for (int x = 0; x < size; x++) materials[(y * size + z) * size + x] = reader.material(x, y, z);
        var grid = new WaveMaterialGeometry.CellGrid(WaveMaterialGeometry.capture(reader, 0, 0, 0, size - 1, size - 1, size - 1), materials, new Object[materials.length], 0, 0, 0, 0, size, size, size);
        var tiles = List.of(grid);
        var geometry = new WaveMaterialGeometry.DiffractionGeometry();
        var edges = geometry.edges(tiles);
        assertEquals(24, edges.size());
        var pairs = geometry.pairs(tiles);
        assertSame(pairs, geometry.pairs(tiles));
        assertSame(edges, geometry.edges(tiles));
        var source = new WavePathGeometry.Point(0, 0, 2.5);
        var receiver = new WavePathGeometry.Point(6, 6, 2.5);
        var expected = new ArrayList<Result>();
        var actual = new ArrayList<Result>();
        new Exhaustive(edges).visit(new Input(source, receiver), (first, second, p, q) -> expected.add(new Result(first, second, p, q)));
        pairs.visit(source, receiver, new WaveDiffractionPairs.Workspace(), (first, second, p, q) -> actual.add(new Result(first, second, p, q)));
        assertEquals(expected, actual);
    }

    private static final class Accumulator implements WaveDiffractionPairs.Candidate {
        double sum;
        int count;

        public void accept(WaveMaterialGeometry.DiffractionEdge first, WaveMaterialGeometry.DiffractionEdge second, double p, double q) {
            sum += p + q;
            count++;
        }
    }

    @Test
    void measureParallelPairSearch() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure diffraction pair search");
        var random = new Random(952);
        var inputs = new Input[64];
        for (int i = 0; i < inputs.length; i++) inputs[i] = input(random);
        for (int layout = 0; layout < 2; layout++) for (int count : new int[]{12, 96, 768}) {
            var edges = edges(random, count, layout);
            var exhaustive = new Exhaustive(edges);
            var optimized = new WaveDiffractionPairs(edges);
            var workspace = new WaveDiffractionPairs.Workspace();
            var accumulator = new Accumulator();
            int repeats = count == 768 ? 1 : count == 96 ? 8 : 128;
            double[] before = new double[7], after = new double[7];
            int accepted = 0;
            for (int sample = -7; sample < 7; sample++) {
                double[] sums = new double[2];
                int[] counts = new int[2];
                for (int pass = 0; pass < 2; pass++) {
                    boolean fast = ((sample + pass) & 1) == 0;
                    accumulator.sum = 0.0;
                    accumulator.count = 0;
                    long start = System.nanoTime();
                    for (int r = 0; r < repeats; r++) for (var input : inputs) {
                        if (fast) optimized.visit(input.source(), input.receiver(), workspace, accumulator);
                        else exhaustive.visit(input, accumulator);
                    }
                    double us = (System.nanoTime() - start) / (1000.0 * repeats * inputs.length);
                    checksum = accumulator.sum;
                    sums[fast ? 1 : 0] = accumulator.sum;
                    counts[fast ? 1 : 0] = accumulator.count;
                    if (sample >= 0) (fast ? after : before)[sample] = us;
                }
                assertEquals(sums[0], sums[1], 0.0);
                assertEquals(counts[0], counts[1]);
                accepted = counts[1] / repeats;
            }
            Arrays.sort(before);
            Arrays.sort(after);
            System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-PAIR-SEARCH] layout=%d edges=%d pairs=%d accepted=%d exhaustiveUs=%.3f optimizedUs=%.3f speedup=%.3f maxSampleUs=%.3f%n", layout, count, inputs.length, accepted, before[3], after[3], before[3] / after[3], after[6]);
        }
    }
    private record Ranked(double amplitude, double distance, double firstPosition) {}

    private static WavePathGeometry.Point point(WaveMaterialGeometry.DiffractionEdge edge, double position) {
        return edge.point(position);
    }

    private static final class IsolatedSelection implements WaveDiffractionPairs.Candidate {
        final WaveArrivalSelection selection = new WaveArrivalSelection();
        Input input;
        double amplitude, scale;
        int evaluated, legChecks;
        boolean validateLegs;
        final WaveDiffractionPaths.AirLeg legs = this::loss;
        final WaveDiffractionPairs.IsolatedArrival validated = (a, b, amplitude, distance, v1, v2) -> selection.accept(amplitude, distance, a.x() + a.y() + a.z());

        private double loss(WavePathGeometry.Point a, WavePathGeometry.Point b, double distance) {
            legChecks++;
            if (Math.floor(a.x() + b.y() + a.z()) % 5.0 == 0.0) return Double.NaN;
            return distance * 0.02;
        }

        void reset(Input input, double amplitude, double scale, int maxPaths, double seed) {
            this.input = input;
            this.amplitude = amplitude;
            this.scale = scale;
            evaluated = 0;
            legChecks = 0;
            validateLegs = false;
            selection.reset(maxPaths);
            if (seed > 0.0) for (int i = 1; i < maxPaths; i++) selection.accept(seed, i, 0.0);
        }

        @Override
        public void accept(WaveMaterialGeometry.DiffractionEdge first, WaveMaterialGeometry.DiffractionEdge second, double p, double q) {
            evaluated++;
            var a = point(first, p);
            var b = point(second, q);
            double d1 = input.source().distanceTo(a), d2 = a.distanceTo(b), d3 = b.distanceTo(input.receiver());
            double v1 = Math.sqrt(scale * WaveDiffractionPaths.excessDistance(input.source(), a, b, d1, d2, input.source().distanceTo(b)));
            double v2 = Math.sqrt(scale * WaveDiffractionPaths.excessDistance(a, b, input.receiver(), d2, d3, a.distanceTo(input.receiver())));
            double f1 = WavePathGeometry.knifeEdgeAmplitudeFactor(v1), f2 = WavePathGeometry.knifeEdgeAmplitudeFactor(v2);
            double factor = WavePathGeometry.isolatedDoubleEdgeAmplitudeFactor(f1, f2, d1, d2, d3);
            if (!Double.isFinite(factor)) return;
            double distance = d1 + d2 + d3;
            if (validateLegs) {
                double l1 = legs.lossDb(input.source(), a, d1);
                if (!Double.isFinite(l1)) return;
                double l2 = legs.lossDb(a, b, d2);
                if (!Double.isFinite(l2)) return;
                double l3 = legs.lossDb(b, input.receiver(), d3);
                if (!Double.isFinite(l3)) return;
                factor *= MaterialAttenuationMath.amplitudeFactor(l1 + l2 + l3);
            }
            double received = FrequencyPropagation.amplitudeThroughPath(amplitude, distance, factor);
            selection.accept(received, distance, validateLegs ? a.x() + a.y() + a.z() : p);
        }

        List<Ranked> ranked() {
            var result = new ArrayList<Ranked>();
            selection.forEach((a, d, p) -> result.add(new Ranked(a, d, p)));
            return result;
        }
    }

    @Test
    void isolatedCompetitiveSearchMatchesUnprunedSelection() {
        var random = new Random(3619);
        var workspace = new WaveDiffractionPairs.Workspace();
        var expected = new IsolatedSelection();
        var actual = new IsolatedSelection();
        int examined = 0, skipped = 0;
        for (int layout = 0; layout < 3; layout++) for (int scene = 0; scene < 40; scene++) {
            var search = new WaveDiffractionPairs(edges(random, 12 + random.nextInt(160), layout));
            for (int i = 0; i < 48; i++) {
                var input = input(random);
                double amplitude = Math.scalb(1.0, random.nextInt(1600) - 800);
                double scale = Math.pow(10.0, random.nextDouble() * 6.0 - 2.0);
                double seed = i % 4 == 0 ? 0.0 : amplitude * Math.pow(10.0, random.nextDouble() * 5.0 - 6.0);
                int maxPaths = 1 + random.nextInt(8);
                expected.reset(input, amplitude, scale, maxPaths, seed);
                actual.reset(input, amplitude, scale, maxPaths, seed);
                search.visit(input.source(), input.receiver(), workspace, expected);
                search.visitCompetitiveIsolated(input.source(), input.receiver(), workspace, amplitude, actual.selection, actual);
                assertEquals(expected.ranked(), actual.ranked());
                examined += expected.evaluated;
                skipped += expected.evaluated - actual.evaluated;
            }
        }
        assertTrue(skipped > 0 && examined > skipped);
    }

    @Test
    void competitiveSearchPreservesThresholdBoundaries() {
        var workspace = new WaveDiffractionPairs.Workspace();
        var expected = new IsolatedSelection();
        var actual = new IsolatedSelection();
        for (int shift : new int[]{0, -30000000, 30000000, Integer.MAX_VALUE - 128, Integer.MIN_VALUE + 128}) {
            var edgeList = List.of(new WaveMaterialGeometry.DiffractionEdge(shift, shift, shift - 8, 2, 16, 1, FrequencyMaterialClassifier.STONE), new WaveMaterialGeometry.DiffractionEdge(shift + 4, shift + 4, shift - 8, 2, 16, 1, FrequencyMaterialClassifier.STONE));
            var search = new WaveDiffractionPairs(edgeList);
            var source = new WavePathGeometry.Point(shift - 1.0, shift - 4.0, shift - 1.0);
            var receiver = new WavePathGeometry.Point(shift + 8.0, shift + 5.0, shift + 1.0);
            for (var input : List.of(new Input(source, receiver), new Input(receiver, source))) for (double amplitude : new double[]{1.0, 1.0e-305, 1.0e305}) {
                expected.reset(input, amplitude, 4096.0, 2, 0.0);
                search.visit(input.source(), input.receiver(), workspace, expected);
                assertEquals(1, expected.ranked().size());
                double strongest = expected.ranked().getFirst().amplitude();
                for (double seed : new double[]{Math.nextDown(strongest), strongest, Math.nextUp(strongest), amplitude, Double.MIN_VALUE}) {
                    expected.reset(input, amplitude, 4096.0, 2, seed);
                    actual.reset(input, amplitude, 4096.0, 2, seed);
                    search.visit(input.source(), input.receiver(), workspace, expected);
                    search.visitCompetitiveIsolated(input.source(), input.receiver(), workspace, amplitude, actual.selection, actual);
                    assertEquals(expected.ranked(), actual.ranked());
                }
            }
        }
    }

    @Test
    void measureCompetitiveIsolatedSearch() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure competitive diffraction pair search");
        var random = new Random(952);
        var inputs = new Input[64];
        for (int i = 0; i < inputs.length; i++) inputs[i] = input(random);
        for (int layout = 0; layout < 2; layout++) for (int count : new int[]{12, 96, 768}) {
            var edgeList = edges(random, count, layout);
            var search = new WaveDiffractionPairs(edgeList);
            var workspace = new WaveDiffractionPairs.Workspace();
            var selection = new IsolatedSelection();
            int repeats = count == 768 ? 2 : count == 96 ? 12 : 96;
            for (double seed : new double[]{0.0, 0.0004, 0.001}) {
                double[] before = new double[7], after = new double[7];
                long[] evaluated = new long[2];
                for (int sample = -7; sample < 7; sample++) {
                    double[] sums = new double[2];
                    for (int pass = 0; pass < 2; pass++) {
                        boolean fast = ((sample + pass) & 1) == 0;
                        int index = fast ? 1 : 0;
                        long calls = 0;
                        double sum = 0.0;
                        long start = System.nanoTime();
                        for (int r = 0; r < repeats; r++) for (var input : inputs) {
                            selection.reset(input, 1.0, 16.0, 8, seed);
                            if (fast) search.visitCompetitiveIsolated(input.source(), input.receiver(), workspace, 1.0, selection.selection, selection);
                            else search.visit(input.source(), input.receiver(), workspace, selection);
                            calls += selection.evaluated;
                            sum += selection.selection.minimumAmplitude();
                        }
                        double us = (System.nanoTime() - start) / (1000.0 * repeats * inputs.length);
                        checksum = sum;
                        sums[index] = sum;
                        evaluated[index] = calls / repeats;
                        if (sample >= 0) (fast ? after : before)[sample] = us;
                    }
                    assertEquals(sums[0], sums[1], 0.0);
                }
                Arrays.sort(before);
                Arrays.sort(after);
                System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-PAIR-COMPETITIVE] layout=%d edges=%d seed=%.5g unprunedUs=%.3f competitiveUs=%.3f speedup=%.3f unprunedCandidates=%d competitiveCandidates=%d maxSampleUs=%.3f%n", layout, count, seed, before[3], after[3], before[3] / after[3], evaluated[0], evaluated[1], after[6]);
            }
        }
    }

    @Test
    void validatedIsolatedPathsMatchExhaustiveAttenuatedSelection() {
        var random = new Random(15216);
        var expected = new IsolatedSelection();
        var actual = new IsolatedSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        long before = 0, after = 0;
        for (int layout = 0; layout < 3; layout++) for (int scene = 0; scene < 40; scene++) {
            var edgeList = edges(random, 12 + random.nextInt(160), layout);
            var search = new WaveDiffractionPairs(edgeList);
            var exhaustive = new Exhaustive(edgeList);
            for (int i = 0; i < 48; i++) {
                var input = input(random);
                double amplitude = Math.scalb(1.0, random.nextInt(1600) - 800);
                double scale = Math.pow(10.0, random.nextDouble() * 6.0 - 2.0);
                double seed = i % 3 == 0 ? 0.0 : amplitude * Math.pow(10.0, random.nextDouble() * 5.0 - 6.0);
                int maxPaths = 1 + random.nextInt(8);
                expected.reset(input, amplitude, scale, maxPaths, seed);
                actual.reset(input, amplitude, scale, maxPaths, seed);
                expected.validateLegs = true;
                exhaustive.visit(input, expected);
                search.visitIsolatedPaths(input.source(), input.receiver(), workspace, scale, 4.0, amplitude, actual.selection, actual.legs, actual.validated);
                assertEquals(expected.ranked(), actual.ranked());
                before += expected.legChecks;
                after += actual.legChecks;
            }
        }
        assertTrue(after > 0 && after < before);
    }

    @Test
    void validatedIsolatedPathsRejectEachBlockedLegAndWeakArrivals() {
        var edges = List.of(new WaveMaterialGeometry.DiffractionEdge(0, 0, -8, 2, 16, 1, FrequencyMaterialClassifier.STONE), new WaveMaterialGeometry.DiffractionEdge(4, 4, -8, 2, 16, 1, FrequencyMaterialClassifier.STONE));
        var source = new WavePathGeometry.Point(-1, -4, -1);
        var receiver = new WavePathGeometry.Point(8, 5, 1);
        var search = new WaveDiffractionPairs(edges);
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        for (int blocked = -1; blocked < 3; blocked++) {
            final int reject = blocked;
            int[] calls = {0, 0};
            selection.reset(8);
            search.visitIsolatedPaths(source, receiver, workspace, 4096.0, 4.0, 1.0, selection, (a, b, d) -> calls[0]++ == reject ? Double.NaN : 0.2 * d, (a, b, amplitude, distance, v1, v2) -> {
                calls[1]++;
                double d1 = source.distanceTo(a), d2 = a.distanceTo(b), d3 = b.distanceTo(receiver);
                assertEquals(d1 + d2 + d3, distance, 0.0);
                double factor = WavePathGeometry.isolatedDoubleEdgeAmplitudeFactor(WavePathGeometry.knifeEdgeAmplitudeFactor(v1), WavePathGeometry.knifeEdgeAmplitudeFactor(v2), d1, d2, d3);
                assertEquals(FrequencyPropagation.amplitudeThroughPath(1.0, distance, factor * MaterialAttenuationMath.amplitudeFactor(0.2 * d1 + 0.2 * d2 + 0.2 * d3)), amplitude, 0.0);
            });
            assertEquals(blocked < 0 ? 3 : blocked + 1, calls[0]);
            assertEquals(blocked < 0 ? 1 : 0, calls[1]);
        }
        selection.reset(2);
        selection.accept(0.5, 0.0, 0.0);
        search.visitIsolatedPaths(source, receiver, workspace, 4096.0, 4.0, 1.0, selection, (a, b, d) -> { throw new AssertionError("Unexpected material traversal"); }, (a, b, amplitude, distance, v1, v2) -> { throw new AssertionError("Unexpected arrival"); });
    }

    @Test
    void measureValidatedIsolatedPaths() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure material-validated diffraction pairs");
        var random = new Random(952);
        var inputs = new Input[64];
        for (int i = 0; i < inputs.length; i++) inputs[i] = input(random);
        var workspace = new WaveDiffractionPairs.Workspace();
        var selected = new IsolatedSelection();
        for (int layout = 0; layout < 2; layout++) for (int count : new int[]{12, 96, 768}) {
            var edgeList = edges(random, count, layout);
            var search = new WaveDiffractionPairs(edgeList);
            int repeats = count == 768 ? 2 : count == 96 ? 12 : 96;
            for (double seed : new double[]{0.0, 0.0004, 0.001}) {
                double[] before = new double[7], after = new double[7];
                long[] legs = new long[2];
                for (int sample = -7; sample < 7; sample++) {
                    double[] sums = new double[2];
                    for (int pass = 0; pass < 2; pass++) {
                        boolean fast = ((sample + pass) & 1) == 0;
                        int index = fast ? 1 : 0;
                        long calls = 0;
                        double sum = 0.0;
                        long start = System.nanoTime();
                        for (int r = 0; r < repeats; r++) for (var input : inputs) {
                            selected.reset(input, 1.0, 16.0, 8, seed);
                            if (fast) search.visitIsolatedPaths(input.source(), input.receiver(), workspace, 16.0, 4.0, 1.0, selected.selection, selected.legs, selected.validated);
                            else {
                                selected.validateLegs = true;
                                search.visitCompetitiveIsolated(input.source(), input.receiver(), workspace, 1.0, selected.selection, selected);
                            }
                            calls += selected.legChecks;
                            sum += selected.selection.minimumAmplitude();
                        }
                        double us = (System.nanoTime() - start) / (1000.0 * repeats * inputs.length);
                        checksum = sum;
                        sums[index] = sum;
                        legs[index] = calls / repeats;
                        if (sample >= 0) (fast ? after : before)[sample] = us;
                    }
                    assertEquals(sums[0], sums[1], 0.0);
                }
                Arrays.sort(before);
                Arrays.sort(after);
                System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-PAIR-VALIDATED] layout=%d edges=%d seed=%.5g referenceUs=%.3f optimizedUs=%.3f speedup=%.3f referenceLegs=%d optimizedLegs=%d maxSampleUs=%.3f%n", layout, count, seed, before[3], after[3], before[3] / after[3], legs[0], legs[1], after[6]);
            }
        }
    }

}
