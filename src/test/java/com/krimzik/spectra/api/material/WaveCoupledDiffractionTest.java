package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.FrequencyMath;
import com.krimzik.spectra.math.MaterialAttenuationMath;
import com.krimzik.spectra.math.WaveDoubleKnifeEdge;
import com.krimzik.spectra.math.WavePathGeometry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveCoupledDiffractionTest {
    private static final double FREQUENCY = 915000000.0, SPEED = 299792458.0;
    private static final WaveDiffractionPaths.AirLeg CLEAR = (from, to, distance) -> 0.0;

    private record Arrival(double amplitude, double delay, double phase) {}

    private static WavePathGeometry.Point point(int axis, double along, double a, double b) {
        return switch (axis) {
            case 0 -> new WavePathGeometry.Point(along, a, b);
            case 1 -> new WavePathGeometry.Point(b, along, a);
            default -> new WavePathGeometry.Point(a, b, along);
        };
    }

    private static WaveMaterialGeometry.DiffractionEdge edge(int axis, int along, int a, int b, int length, int quadrant) {
        var p = point(axis, along, a, b);
        return new WaveMaterialGeometry.DiffractionEdge((int) p.x(), (int) p.y(), (int) p.z(), axis, length, quadrant, FrequencyMaterialClassifier.STONE);
    }

    private static List<Arrival> arrivals(WaveArrivalSelection selection) {
        var result = new ArrayList<Arrival>();
        selection.forEach((amplitude, delay, phase) -> result.add(new Arrival(amplitude, delay, phase)));
        return result;
    }

    @Test
    void crossFrameParallelAndPerpendicularArrivalsMatchSameFrameField() {
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        var source = new WavePathGeometry.Point(0, 0, 0);
        for (boolean perpendicular : new boolean[]{false, true}) {
            var receiver = perpendicular ? new WavePathGeometry.Point(100, 100, 100) : new WavePathGeometry.Point(100, 100, 0);
            var first = perpendicular ? edge(0, 0, 30, 26, 100, 2) : edge(2, -32, 30, 31, 64, 1);
            var second = perpendicular ? edge(1, 0, 70, 66, 100, 2) : edge(2, -32, 65, 66, 64, 1);
            selection.reset(8, FREQUENCY);
            new WaveDiffractionPairs(List.of(first, second)).visitCoupledPaths(source, receiver, workspace, FREQUENCY, SPEED, 1.0, 0.31, selection, CLEAR);
            var expected = arrivals(selection);
            assertFalse(expected.isEmpty());
            int shift = 20000000;
            var localSecond = new WaveMaterialGeometry.DiffractionEdge(second.x() + shift, second.y(), second.z(), second.axis(), second.length(), second.solidQuadrant(), second.material());
            WaveDiffractionPaths.Frame frame = new WaveDiffractionPaths.Frame() {
                public WavePathGeometry.Point worldPoint(WavePathGeometry.Point local) { return new WavePathGeometry.Point(local.x() - shift, local.y(), local.z()); }
                public WavePathGeometry.Point velocityAt(WavePathGeometry.Point local) { return null; }
            };
            var firstFrame = new WaveDiffractionPairs.FramedEdges(new WaveDiffractionPairs(List.of(first)), null, null);
            var secondFrame = new WaveDiffractionPairs.FramedEdges(new WaveDiffractionPairs(List.of(localSecond)), frame, world -> new WavePathGeometry.Point(world.x() + shift, world.y(), world.z()));
            for (boolean reverse : new boolean[]{false, true}) {
                workspace.resetProfile();
                selection.reset(8, FREQUENCY);
                WaveDiffractionPairs.visitCrossFrame(reverse ? secondFrame : firstFrame, reverse ? firstFrame : secondFrame, reverse ? receiver : source, reverse ? source : receiver, workspace, FREQUENCY, SPEED, 1.0, 0.31, selection, CLEAR, null, null, null);
                var actual = arrivals(selection);
                assertEquals(1, actual.size());
                assertEquals(expected.getFirst().amplitude(), actual.getFirst().amplitude(), 1.0e-11);
                assertEquals(expected.getFirst().delay(), actual.getFirst().delay(), 1.0e-15);
                assertEquals(expected.getFirst().phase(), actual.getFirst().phase(), 1.0e-6);
            }
            for (int blocked = 1; blocked <= 3; blocked++) {
                int stop = blocked;
                int[] calls = {0};
                selection.reset(8, FREQUENCY);
                WaveDiffractionPairs.visitCrossFrame(firstFrame, secondFrame, source, receiver, workspace, FREQUENCY, SPEED, 1.0, 0.31, selection, (a, b, d) -> ++calls[0] == stop ? Double.POSITIVE_INFINITY : 0.0, null, null, null);
                assertEquals(stop, calls[0]);
                assertTrue(arrivals(selection).isEmpty());
            }
        }
    }

    @Test
    void productionSelectionReusesCoupledWorkspaceWithoutChangingArrivals() {
        var source = point(2, 0, 0, 0);
        var receiver = point(2, 0, 100, 100);
        var pairs = new WaveDiffractionPairs(List.of(edge(2, -32, 30, 31, 64, 1), edge(2, -32, 65, 66, 64, 1)));
        var selection = new WaveArrivalSelection();
        var reference = new WaveArrivalSelection();
        var workspace = selection.coupledWorkspace();
        assertTrue(workspace != new WaveArrivalSelection().coupledWorkspace());
        for (int i = 0; i < 1024; i++) {
            double hz = FREQUENCY * (0.9 + 0.2 * i / 1023.0);
            int limit = 2 + i % 7;
            selection.reset(limit, hz);
            reference.reset(limit, hz);
            assertTrue(workspace == selection.coupledWorkspace());
            assertEquals(0L, workspace.offered);
            pairs.visitCoupledPaths(source, receiver, workspace, hz, SPEED, 1.0, 0.31, selection, CLEAR);
            pairs.visitCoupledPaths(source, receiver, new WaveDiffractionPairs.Workspace(), hz, SPEED, 1.0, 0.31, reference, CLEAR);
            assertFalse(arrivals(reference).isEmpty());
            assertEquals(arrivals(reference), arrivals(selection));
        }
    }

    @Test
    void signedScreenGeometryMatchesParaxialFieldAndPreservesReciprocity() {
        var random = new Random(2518);
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        var field = new double[2];
        for (int i = 0; i < 1024; i++) {
            int axis = i % 3, shift = i % 4 == 0 ? 30000000 : i % 4 == 1 ? -30000000 : 0;
            boolean opposite = i % 2 == 0;
            double z = random.nextDouble() * 8.0 - 4.0;
            var source = point(axis, 0, shift, shift);
            var receiver = point(axis, z, shift + 100, shift + 100);
            var first = edge(axis, -32, shift + 30, shift + 31, 64, 1);
            var second = opposite ? edge(axis, -32, shift + 66, shift + 65, 64, 2) : edge(axis, -32, shift + 65, shift + 66, 64, 1);
            var pairs = new WaveDiffractionPairs(List.of(first, second));
            double direct = source.distanceTo(receiver), h1 = Math.sqrt(0.5), h2 = opposite ? -h1 : h1;
            double a = direct * 0.305, b = direct * 0.35, c = direct * 0.345;
            double excess = 0.5 * (h1 * h1 / a + (h2 - h1) * (h2 - h1) / b + h2 * h2 / c);
            double firstDistance = Math.hypot(30, 31), middleDistance = opposite ? Math.hypot(36, 34) : Math.hypot(35, 35), lastDistance = Math.hypot(34, 35);
            double distance = Math.hypot(firstDistance + middleDistance + lastDistance, z);
            double wavelength = SPEED / FREQUENCY, factor = Math.sqrt(2.0 / wavelength);
            double p = factor * (h1 / a + (h1 - h2) / b) / Math.sqrt(1.0 / a + 1.0 / b);
            double q = (opposite ? -1.0 : 1.0) * factor * (h2 / c + (h2 - h1) / b) / Math.sqrt(1.0 / b + 1.0 / c);
            double coupling = (opposite ? -1.0 : 1.0) / (b * Math.sqrt((1.0 / a + 1.0 / b) * (1.0 / b + 1.0 / c)));
            assertTrue(WaveDoubleKnifeEdge.evaluate(p, q, coupling, field));
            double expectedAmplitude = Math.hypot(field[0], field[1]) / direct;
            double expectedPhase = FrequencyMath.phaseAtTime(FREQUENCY, 0.0, 0.31 + Math.atan2(field[1], field[0]), (direct + excess) / SPEED);
            for (int reverse = 0; reverse < 2; reverse++) {
                selection.reset(8, FREQUENCY);
                pairs.visitCoupledPaths(reverse == 0 ? source : receiver, reverse == 0 ? receiver : source, workspace, FREQUENCY, SPEED, 1.0, 0.31, selection, CLEAR);
                assertEquals(1, workspace.candidates);
                assertEquals(1, workspace.supported);
                assertEquals(1, workspace.validated);
                assertEquals(1, workspace.offered);
                var actual = arrivals(selection);
                assertEquals(1, actual.size());
                var arrival = actual.getFirst();
                assertEquals(expectedAmplitude, arrival.amplitude(), 2.0e-12);
                assertEquals(distance / SPEED, arrival.delay(), 2.0e-16);
                double actualPhase = FrequencyMath.phaseAtTime(FREQUENCY, 0.0, arrival.phase(), arrival.delay());
                assertEquals(Math.cos(expectedPhase), Math.cos(actualPhase), 2.0e-7);
                assertEquals(Math.sin(expectedPhase), Math.sin(actualPhase), 2.0e-7);
                assertEquals(arrival.amplitude(), selection.combine(FREQUENCY, 0.0, 0.0, 0.0).amplitude(), 2.0e-15);
            }
        }
    }

    @Test
    void coupledCutoffDoesNotUseIsolatedAttenuationAndValidatesEveryLeg() {
        var source = point(2, 0, 0, 0);
        var receiver = point(2, 0, 100, 100);
        var pairs = new WaveDiffractionPairs(List.of(edge(2, -32, 30, 31, 64, 1), edge(2, -32, 65, 66, 64, 1)));
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        selection.reset(8, FREQUENCY);
        pairs.visitCoupledPaths(source, receiver, workspace, FREQUENCY, SPEED, 1.0, 0.0, selection, CLEAR);
        var expected = arrivals(selection).getFirst();
        double isolatedUpper = WavePathGeometry.isolatedDoubleEdgeMaximumAmplitudeFactor() / source.distanceTo(receiver);
        assertTrue(expected.amplitude() > isolatedUpper);
        double seed = (expected.amplitude() + isolatedUpper) * 0.5;
        selection.reset(2, FREQUENCY);
        selection.accept(seed, 0.0, 0.0);
        pairs.visitCoupledPaths(source, receiver, workspace, FREQUENCY, SPEED, 1.0, 0.0, selection, CLEAR);
        assertEquals(List.of(expected), arrivals(selection));
        selection.reset(2, FREQUENCY);
        selection.accept(expected.amplitude() * 1.01, 0.0, 0.0);
        pairs.visitCoupledPaths(source, receiver, workspace, FREQUENCY, SPEED, 1.0, 0.0, selection, CLEAR);
        assertEquals(0, workspace.offered);
        for (int blocked = 1; blocked <= 3; blocked++) {
            int stop = blocked;
            int[] calls = {0};
            selection.reset(8, FREQUENCY);
            pairs.visitCoupledPaths(source, receiver, workspace, FREQUENCY, SPEED, 1.0, 0.0, selection, (from, to, distance) -> ++calls[0] == stop ? Double.NaN : 0.0);
            assertEquals(stop, calls[0]);
            assertEquals(0, workspace.validated);
            assertTrue(arrivals(selection).isEmpty());
        }
        selection.reset(8, FREQUENCY);
        pairs.visitCoupledPaths(source, receiver, workspace, FREQUENCY, SPEED, 1.0, 0.0, selection, (from, to, distance) -> 2.0);
        assertEquals(expected.amplitude() * MaterialAttenuationMath.amplitudeFactor(6.0), arrivals(selection).getFirst().amplitude(), 1.0e-15);
    }

    @Test
    void rejectsSteepAndFiniteEndpointDominatedScreens() {
        var source = point(2, 0, 0, 0);
        var receiver = point(2, 0, 100, 100);
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        for (var edges : List.of(List.of(edge(2, -32, 30, 52, 64, 1), edge(2, -32, 65, 87, 64, 1)), List.of(edge(2, -1, 30, 31, 2, 1), edge(2, -1, 65, 66, 2, 1)))) {
            selection.reset(8, FREQUENCY);
            new WaveDiffractionPairs(edges).visitCoupledPaths(source, receiver, workspace, FREQUENCY, SPEED, 1.0, 0.0, selection, (from, to, distance) -> { fail("Unsupported model must not reach material traversal"); return 0.0; });
            assertEquals(1, workspace.candidates);
            assertEquals(0, workspace.supported);
            assertTrue(arrivals(selection).isEmpty());
        }
    }

    @Test
    void perpendicularSearchMatchesExhaustiveGeometryAndMaterialValidation() {
        var random = new Random(291);
        var workspace = new WaveDiffractionPairs.Workspace();
        var positions = new double[2];
        long accepted = 0;
        for (int i = 0; i < 256; i++) {
            var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
            for (int j = 0; j < 24; j++) edges.add(edge(j % 3, -16, random.nextInt(17) - 8, random.nextInt(17) - 8, 32, random.nextInt(4)));
            var pairs = new WaveDiffractionPairs(edges);
            var source = new WavePathGeometry.Point(-10 - random.nextDouble(), -10 - random.nextDouble(), -10 - random.nextDouble());
            var receiver = new WavePathGeometry.Point(10 + random.nextDouble(), 10 + random.nextDouble(), 10 + random.nextDouble());
            for (int reverse = 0; reverse < 2; reverse++) {
                var from = reverse == 0 ? source : receiver;
                var to = reverse == 0 ? receiver : source;
                long expected = 0;
                for (var first : edges) for (var second : edges) {
                    if (first.axis() == second.axis() || !WavePathGeometry.perpendicularDiffractionPositions(from, to, first.start(), first.axis(), first.length(), second.start(), second.axis(), second.length(), positions)) continue;
                    var a = first.point(positions[0]);
                    var b = second.point(positions[1]);
                    if (WaveDiffractionPaths.shadow(first, from, b) && WaveDiffractionPaths.shadow(second, a, to)) expected++;
                }
                pairs.visitPerpendicularPaths(from, to, workspace, CLEAR);
                assertEquals(expected, workspace.candidates);
                assertEquals(expected, workspace.validated);
                accepted += expected;
                pairs.visitPerpendicularPaths(from, to, workspace, (a, b, distance) -> Double.NaN);
                assertEquals(expected, workspace.candidates);
                assertEquals(0, workspace.validated);
            }
        }
        assertTrue(accepted > 0);
    }
    @Test
    void finitePerpendicularShadowRejectionPreservesExhaustiveSearch() {
        var random = new Random(56019);
        var workspace = new WaveDiffractionPairs.Workspace();
        var positions = new double[2];
        long accepted = 0;
        for (int i = 0; i < 1024; i++) {
            int shift = i % 3 == 0 ? 30000000 : i % 3 == 1 ? -30000000 : 0;
            var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
            for (int j = 0; j < 24; j++) edges.add(edge(j % 3, shift + random.nextInt(41) - 20, shift + random.nextInt(41) - 20, shift + random.nextInt(41) - 20, 1 + random.nextInt(30), random.nextInt(4)));
            var pairs = new WaveDiffractionPairs(edges);
            for (int j = 0; j < 8; j++) {
                var from = new WavePathGeometry.Point(shift + random.nextDouble() * 80 - 40, shift + random.nextDouble() * 80 - 40, shift + random.nextDouble() * 80 - 40);
                var to = new WavePathGeometry.Point(shift + random.nextDouble() * 80 - 40, shift + random.nextDouble() * 80 - 40, shift + random.nextDouble() * 80 - 40);
                long expected = 0;
                for (var first : edges) for (var second : edges) {
                    if (first.axis() == second.axis() || !WavePathGeometry.perpendicularDiffractionPositions(from, to, first.start(), first.axis(), first.length(), second.start(), second.axis(), second.length(), positions)) continue;
                    if (WaveDiffractionPaths.shadow(first, from, second.point(positions[1])) && WaveDiffractionPaths.shadow(second, first.point(positions[0]), to)) expected++;
                }
                pairs.visitPerpendicularPaths(from, to, workspace, CLEAR);
                assertEquals(expected, workspace.candidates);
                assertEquals(expected, workspace.validated);
                accepted += expected;
            }
        }
        assertTrue(accepted > 0);
    }

    @Test
    void perpendicularScreensOfferReciprocalComplexArrivalsAndValidateAllLegs() {
        var source = new WavePathGeometry.Point(0, 0, 0);
        var receiver = new WavePathGeometry.Point(100, 100, 100);
        var first = new WaveMaterialGeometry.DiffractionEdge(0, 30, 26, 0, 100, 2, FrequencyMaterialClassifier.STONE);
        var second = new WaveMaterialGeometry.DiffractionEdge(66, 0, 70, 1, 100, 2, FrequencyMaterialClassifier.STONE);
        var pairs = new WaveDiffractionPairs(List.of(first, second));
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        selection.reset(8, FREQUENCY);
        pairs.visitCoupledPaths(source, receiver, workspace, FREQUENCY, SPEED, 1.0, 0.31, selection, CLEAR);
        assertEquals(1, workspace.offered);
        assertEquals(1, workspace.nonparallelOffered);
        var expected = arrivals(selection).getFirst();
        selection.reset(8, FREQUENCY);
        pairs.visitCoupledPaths(receiver, source, workspace, FREQUENCY, SPEED, 1.0, 0.31, selection, CLEAR);
        assertEquals(1, workspace.offered);
        var reverse = arrivals(selection).getFirst();
        assertEquals(expected.amplitude(), reverse.amplitude(), 1.0e-15);
        assertEquals(expected.delay(), reverse.delay(), 1.0e-18);
        assertEquals(expected.phase(), reverse.phase(), 2.0e-12);
        for (int blocked = 1; blocked <= 3; blocked++) {
            int stop = blocked;
            int[] count = {0};
            selection.reset(8, FREQUENCY);
            pairs.visitCoupledPaths(source, receiver, workspace, FREQUENCY, SPEED, 1.0, 0.31, selection, (a, b, d) -> ++count[0] == stop ? Double.NaN : 0.0);
            assertEquals(stop, count[0]);
            assertEquals(0, workspace.offered);
        }
    }

    @Test
    void densePerpendicularSearchPreservesSpectralArrivalsAndRejectsOnlyUnsupportedEdges() {
        var source = new WavePathGeometry.Point(0, 0, 0);
        var receiver = new WavePathGeometry.Point(100, 100, 100);
        var first = new WaveMaterialGeometry.DiffractionEdge(0, 30, 26, 0, 100, 2, FrequencyMaterialClassifier.STONE);
        var second = new WaveMaterialGeometry.DiffractionEdge(66, 0, 70, 1, 100, 2, FrequencyMaterialClassifier.STONE);
        var small = new WaveDiffractionPairs(List.of(first, second));
        var edges = new ArrayList<>(List.of(first, second));
        for (int i = 0; i < 768; i++) edges.add(edge(i % 3, -64, 1000 + i, -1000 - i, 128, i % 4));
        var dense = new WaveDiffractionPairs(edges);
        var selection = new WaveArrivalSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        record Spectral(double frequency, double amplitude, double delay, double phase) {}
        var frame = new WaveDiffractionPaths.Frame() {
            @Override
            public WavePathGeometry.Point worldPoint(WavePathGeometry.Point local) { return new WavePathGeometry.Point(20000000.0 - local.z(), local.y(), 20000000.0 + local.x()); }
            @Override
            public WavePathGeometry.Point velocityAt(WavePathGeometry.Point local) { return new WavePathGeometry.Point(0.25 + local.z() * 0.01, 0.0, -local.x() * 0.01); }
        };
        for (boolean reverse : new boolean[]{false, true}) for (boolean moving : new boolean[]{false, true}) {
            var from = reverse ? receiver : source;
            var to = reverse ? source : receiver;
            var worldFrom = moving ? frame.worldPoint(from) : from;
            var worldTo = moving ? frame.worldPoint(to) : to;
            var tx = moving ? motion(worldFrom, frame.velocityAt(from)) : null;
            var rx = moving ? motion(worldTo, frame.velocityAt(to)) : null;
            var expected = new ArrayList<Spectral>();
            var actual = new ArrayList<Spectral>();
            selection.reset(8, FREQUENCY);
            workspace.resetProfile();
            small.visitCoupledPathsInFrame(from, to, worldFrom, worldTo, moving ? frame : null, workspace, FREQUENCY, SPEED, 1.0, 0.31, selection, CLEAR, tx, rx, ignored -> true);
            selection.forEachSpectral((f, a, d, p) -> expected.add(new Spectral(f, a, d, p)));
            assertFalse(expected.isEmpty());
            selection.reset(8, FREQUENCY);
            workspace.resetProfile();
            dense.visitCoupledPathsInFrame(from, to, worldFrom, worldTo, moving ? frame : null, workspace, FREQUENCY, SPEED, 1.0, 0.31, selection, CLEAR, tx, rx, ignored -> true);
            selection.forEachSpectral((f, a, d, p) -> actual.add(new Spectral(f, a, d, p)));
            assertEquals(expected, actual);
            assertEquals(expected.size(), workspace.offered);
        }
    }

    private static FrequencyMotionSnapshot motion(WavePathGeometry.Point p, WavePathGeometry.Point v) {
        return new FrequencyMotionSnapshot(p.x(), p.y(), p.z(), v.x(), v.y(), v.z());
    }

    private static double radial(WavePathGeometry.Point a, WavePathGeometry.Point b, WavePathGeometry.Point velocity) {
        return ((b.x() - a.x()) * velocity.x() + (b.y() - a.y()) * velocity.y() + (b.z() - a.z()) * velocity.z()) / a.distanceTo(b);
    }

    private static double referenceShift(double frequency, WavePathGeometry.Point a, WavePathGeometry.Point b, WavePathGeometry.Point av, WavePathGeometry.Point bv) {
        return frequency * ((SPEED - radial(a, b, bv)) / (SPEED - radial(a, b, av)));
    }

    private static double referenceAge(double age, double speed, WavePathGeometry.Point from, WavePathGeometry.Point to, WavePathGeometry.Point av, WavePathGeometry.Point bv) {
        double low = age, high = age + (from.distanceTo(to) + age * av.distanceTo(bv)) / speed * 4.0;
        for (int i = 0; i < 64; i++) {
            double t = (low + high) * 0.5;
            double x = to.x() - from.x() + av.x() * t - bv.x() * age, y = to.y() - from.y() + av.y() * t - bv.y() * age, z = to.z() - from.z() + av.z() * t - bv.z() * age;
            if (Math.hypot(Math.hypot(x, y), z) > speed * (t - age)) low = t;
            else high = t;
        }
        return (low + high) * 0.5;
    }

    @Test
    void movingParallelAndPerpendicularPathsUseWorldFrameAndThreeLegSpectralTiming() {
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        var zero = new WavePathGeometry.Point(0, 0, 0);
        var tv = new WavePathGeometry.Point(120, 30, -10);
        var rv = new WavePathGeometry.Point(-80, 15, 10);
        var source = new WavePathGeometry.Point(0, 0, 0);
        for (boolean perpendicular : new boolean[]{false, true}) {
            var receiver = new WavePathGeometry.Point(100, 100, perpendicular ? 100 : 0);
            var first = perpendicular ? new WaveMaterialGeometry.DiffractionEdge(0, 30, 26, 0, 100, 2, FrequencyMaterialClassifier.STONE) : edge(2, -32, 30, 31, 64, 1);
            var second = perpendicular ? new WaveMaterialGeometry.DiffractionEdge(66, 0, 70, 1, 100, 2, FrequencyMaterialClassifier.STONE) : edge(2, -32, 65, 66, 64, 1);
            var pairs = new WaveDiffractionPairs(List.of(first, second));
            for (boolean framed : new boolean[]{false, true}) {
                WaveDiffractionPaths.Frame frame = new WaveDiffractionPaths.Frame() {
                    @Override
                    public WavePathGeometry.Point worldPoint(WavePathGeometry.Point p) {
                        return framed ? new WavePathGeometry.Point(200 - p.z(), 40 + p.y(), -300 + p.x()) : p;
                    }
                    @Override
                    public WavePathGeometry.Point velocityAt(WavePathGeometry.Point p) {
                        return framed ? new WavePathGeometry.Point(40 + 0.25 * p.x(), -10, 20 + 0.25 * p.z()) : zero;
                    }
                };
                var from = frame.worldPoint(source);
                var to = frame.worldPoint(receiver);
                var tx = motion(from, tv);
                var rx = motion(to, rv);
                var points = new ArrayList<WavePathGeometry.Point>();
                var frequencies = new ArrayList<Double>();
                WaveDiffractionPaths.AirLeg legs = new WaveDiffractionPaths.AirLeg() {
                    @Override
                    public double lossDb(WavePathGeometry.Point a, WavePathGeometry.Point b, double d) {
                        fail("Moving diffraction must use spectral loss");
                        return Double.NaN;
                    }
                    @Override
                    public double lossDbAtFrequency(WavePathGeometry.Point a, WavePathGeometry.Point b, double d, double hz) {
                        if (points.isEmpty()) points.add(a);
                        assertEquals(points.getLast(), a);
                        points.add(b);
                        frequencies.add(hz);
                        assertEquals(a.distanceTo(b), d, 1.0e-12);
                        return 0.0;
                    }
                };
                selection.reset(8, FREQUENCY);
                workspace.resetProfile();
                pairs.visitCoupledPathsInFrame(source, receiver, from, to, framed ? frame : null, workspace, FREQUENCY, SPEED, 1.0, 0.31, selection, legs, tx, rx, ignored -> true);
                assertEquals(1, workspace.offered);
                assertEquals(4, points.size());
                assertEquals(from, points.getFirst());
                assertEquals(to, points.getLast());
                var a = points.get(1);
                var b = points.get(2);
                var av = framed ? frame.velocityAt(new WavePathGeometry.Point(a.z() + 300, a.y() - 40, 200 - a.x())) : zero;
                var bv = framed ? frame.velocityAt(new WavePathGeometry.Point(b.z() + 300, b.y() - 40, 200 - b.x())) : zero;
                double incident1 = referenceShift(FREQUENCY, from, a, tv, av), incident2 = referenceShift(incident1, a, b, av, bv);
                assertEquals(referenceShift(FREQUENCY, from, a, tv, zero), frequencies.get(0), 2.0e-6);
                assertEquals(referenceShift(incident1, a, b, av, zero), frequencies.get(1), 2.0e-6);
                assertEquals(referenceShift(incident2, b, to, bv, zero), frequencies.get(2), 2.0e-6);
                double expectedFrequency = referenceShift(incident2, b, to, bv, rv);
                double expectedDelay = referenceAge(referenceAge(referenceAge(0.0, SPEED, b, to, bv, rv), SPEED, a, b, av, bv), SPEED, from, a, tv, av);
                selection.forEachSpectral((frequency, amplitude, delay, phase) -> {
                    assertEquals(expectedFrequency, frequency, 2.0e-6);
                    assertEquals(expectedDelay, delay, 2.0e-18);
                    assertTrue(Double.isFinite(phase));
                    assertTrue(amplitude > 0.0);
                });
                selection.reset(8, FREQUENCY);
                workspace.resetProfile();
                pairs.visitCoupledPathsInFrame(source, receiver, from, to, framed ? frame : null, workspace, FREQUENCY, SPEED, 1.0, 0.31, selection, legs, tx, rx, ignored -> false);
                assertEquals(0, workspace.offered);
                assertEquals(3, frequencies.size());
            }
        }
    }
    @Test
    void unsupportedMotionDoesNotOfferAnApproximateCoherentField() {
        var source = point(2, 0, 0, 0);
        var receiver = point(2, 0, 100, 100);
        var pairs = new WaveDiffractionPairs(List.of(edge(2, -32, 30, 31, 64, 1), edge(2, -32, 65, 66, 64, 1)));
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        selection.reset(8, FREQUENCY);
        var tx = motion(source, new WavePathGeometry.Point(0.01 * SPEED, 0, 0));
        var rx = motion(receiver, new WavePathGeometry.Point(0, 0, 0));
        pairs.visitCoupledPathsInFrame(source, receiver, source, receiver, null, workspace, FREQUENCY, SPEED, 1.0, 0.0, selection, (a, b, d) -> { fail("Unsupported motion must not reach material traversal"); return 0.0; }, tx, rx, ignored -> true);
        assertEquals(1, workspace.motionRejected);
        assertEquals(0, workspace.offered);
    }
    @Test
    void endpointTransformsAreReusedOnlyWithinTheCapturedFrame() {
        var workspace = new WaveDiffractionPairs.Workspace();
        var edge = new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, 2, 8, 3, FrequencyMaterialClassifier.STONE);
        var pairs = new WaveDiffractionPairs(java.util.List.of(edge));
        var point = new WavePathGeometry.Point(3, 4, 5);
        int[] calls = {0};
        for (int pose = 0; pose < 8; pose++) {
            int shift = pose;
            var frame = new WaveDiffractionPaths.Frame() {
                public WavePathGeometry.Point worldPoint(WavePathGeometry.Point p) { return new WavePathGeometry.Point(p.x() + shift, p.y(), p.z()); }
                public WavePathGeometry.Point velocityAt(WavePathGeometry.Point p) { return null; }
            };
            var framed = new WaveDiffractionPairs.FramedEdges(pairs, frame, p -> {
                calls[0]++;
                return new WavePathGeometry.Point(p.x() - shift, p.y(), p.z());
            });
            var expected = new WavePathGeometry.Point(3 - shift, 4, 5);
            int before = calls[0];
            assertEquals(expected, workspace.local(framed, point));
            assertEquals(expected, workspace.local(framed, new WavePathGeometry.Point(3, 4, 5)));
            assertEquals(before + 1, calls[0]);
            for (int i = 0; i < 512; i++) {
                var endpoint = new WavePathGeometry.Point(i * 0.01, 4, 5);
                assertEquals(new WavePathGeometry.Point(endpoint.x() - shift, 4, 5), workspace.local(framed, endpoint));
            }
            assertEquals(expected, workspace.local(framed, point));
        }
    }

}
