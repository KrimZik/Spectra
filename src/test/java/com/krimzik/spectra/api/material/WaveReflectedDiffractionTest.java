package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.math.WavePathSolver;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WaveReflectedDiffractionTest {
    private static final double FREQUENCY = 915000000.0, SPEED = 299792458.0;
    private static final Point SOURCE = new Point(3, -1, 4), RECEIVER = new Point(-1, 3, 4), IMAGE = new Point(3, -3, 4), BOUNCE = new Point(2, -2, 4), BEND = new Point(0, 0, 4);
    private static final WaveMaterialGeometry.DiffractionEdge EDGE = new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, 2, 8, 3, FrequencyMaterialClassifier.STONE);

    private record Arrival(double amplitude, double delay, double phase) {}

    private static WavePathSolver.PreparedSurfaces surfaces(double x, double width, double coefficient, boolean material) {
        return WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(new Point(x, -2, 4), new Point(0, 1, 0), new Point(1, 0, 0), new Point(0, 0, 1), width, 2, coefficient, material)));
    }

    private static List<Arrival> arrivals(WaveArrivalSelection selection) {
        var result = new ArrayList<Arrival>();
        selection.forEach((amplitude, delay, phase) -> result.add(new Arrival(amplitude, delay, phase)));
        return result;
    }

    @Test
    void reflectedDiffractionMatchesUnfoldedPathAndReversesPhysicalLegs() {
        var surfaces = surfaces(2, 2, 0.5, true);
        var expected = new ArrayList<Arrival>();
        WaveDiffractionPaths.visit(List.of(EDGE), IMAGE, RECEIVER, FREQUENCY, SPEED, 1, 0.3, (a, b, d) -> d * 0.2, (p, a, d, phase) -> expected.add(new Arrival(a * 0.5, d, phase + Math.PI)));
        assertEquals(1, expected.size());
        var selection = new WaveArrivalSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        for (boolean reverse : new boolean[]{false, true}) {
            var legs = new ArrayList<Point>();
            selection.reset(8, FREQUENCY);
            workspace.resetProfile();
            WaveDiffractionPaths.visitReflected(List.of(EDGE), surfaces, reverse ? RECEIVER : SOURCE, reverse ? SOURCE : RECEIVER, FREQUENCY, SPEED, 1, 0.3, (a, b, d) -> {
                legs.add(a);
                legs.add(b);
                return d * 0.2;
            }, selection, workspace);
            assertEquals(1, workspace.offered);
            assertEquals(reverse ? List.of(RECEIVER, BEND, BEND, BOUNCE, BOUNCE, SOURCE) : List.of(SOURCE, BOUNCE, BOUNCE, BEND, BEND, RECEIVER), legs);
            var actual = arrivals(selection).getFirst();
            var reference = expected.getFirst();
            assertEquals(reference.amplitude(), actual.amplitude(), 1.0e-14);
            assertEquals(reference.delay(), actual.delay(), 1.0e-20);
            assertEquals(reference.phase(), actual.phase(), 1.0e-14);
        }
    }

    @Test
    void finiteFacesAndAllPhysicalLegsAreRequired() {
        var selection = new WaveArrivalSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        var valid = surfaces(2, 2, 0.5, false);
        for (int blocked = 0; blocked < 3; blocked++) {
            int rejected = blocked;
            int[] count = {0};
            selection.reset(8, FREQUENCY);
            WaveDiffractionPaths.visitReflected(List.of(EDGE), valid, SOURCE, RECEIVER, FREQUENCY, SPEED, 1, 0, (a, b, d) -> count[0]++ == rejected ? Double.NaN : 0, selection, workspace);
            assertTrue(arrivals(selection).isEmpty());
            assertEquals(blocked + 1, count[0]);
        }
        selection.reset(8, FREQUENCY);
        WaveDiffractionPaths.visitReflected(List.of(EDGE), surfaces(20, 1, 0.5, false), SOURCE, RECEIVER, FREQUENCY, SPEED, 1, 0, (a, b, d) -> { throw new AssertionError("Outside finite face"); }, selection, workspace);
        assertTrue(arrivals(selection).isEmpty());
    }

    @Test
    void reflectionAndDiffractionUseSharedArrivalAllowance() {
        var selection = new WaveArrivalSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        var surfaces = surfaces(2, 2, -0.5, false);
        selection.reset(2, FREQUENCY);
        selection.accept(1.0, 0, 0);
        WaveDiffractionPaths.visitReflected(List.of(EDGE), surfaces, SOURCE, RECEIVER, FREQUENCY, SPEED, 1, 0, (a, b, d) -> { throw new AssertionError("Cannot displace"); }, selection, workspace);
        assertEquals(1, arrivals(selection).size());
        assertEquals(1.0, arrivals(selection).getFirst().amplitude(), 0);
        selection.reset(2, FREQUENCY);
        selection.accept(1.0e-6, 0, 0);
        WaveDiffractionPaths.visitReflected(List.of(EDGE), surfaces, SOURCE, RECEIVER, FREQUENCY, SPEED, 1, 0, (a, b, d) -> 0, selection, workspace);
        assertEquals(1, arrivals(selection).size());
        assertTrue(arrivals(selection).getFirst().amplitude() > 1.0e-6);
    }
    @Test
    void coplanarPruningUsesStrongestFaceRatherThanPlaneReference() {
        var normal = new Point(0, 1, 0);
        var u = new Point(1, 0, 0);
        var v = new Point(0, 0, 1);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(new Point(20, -2, 4), normal, u, v, 1, 2, 0.01), new WavePathSolver.Surface(new Point(2, -2, 4), normal, u, v, 2, 2, 0.8)));
        assertEquals(1, surfaces.planeCount());
        assertEquals(0.8, surfaces.jointPlaneMaximumCoefficient(0), 0.0);
        var selection = new WaveArrivalSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        selection.reset(2, FREQUENCY);
        WaveDiffractionPaths.visitReflected(List.of(EDGE), surfaces, SOURCE, RECEIVER, FREQUENCY, SPEED, 1, 0, (a, b, d) -> 0, selection, workspace);
        var expected = arrivals(selection).getFirst();
        selection.reset(2, FREQUENCY);
        selection.accept(expected.amplitude() * 0.5, 0, 0);
        WaveDiffractionPaths.visitReflected(List.of(EDGE), surfaces, SOURCE, RECEIVER, FREQUENCY, SPEED, 1, 0, (a, b, d) -> 0, selection, workspace);
        assertEquals(expected, arrivals(selection).getFirst());
    }

    @Test
    void movingReflectionAndDiffractionUsesFramedEdgeAndPhysicalLegs() {
        var surfaces = surfaces(2, 2, 0.5, false);
        var localEdge = new WaveMaterialGeometry.DiffractionEdge(20000000, 0, 0, 2, 8, 3, FrequencyMaterialClassifier.STONE);
        var frame = new WaveDiffractionPaths.Frame() {
            @Override
            public Point worldPoint(Point p) { return new Point(p.x() - 20000000, p.y(), p.z()); }
            @Override
            public Point velocityAt(Point p) { return new Point(40, -10, 20); }
        };
        var framed = new WaveDiffractionPairs.FramedEdges(new WaveDiffractionPairs(List.of(localEdge)), frame, p -> new Point(p.x() + 20000000, p.y(), p.z()));
        var selection = new WaveArrivalSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        var tx = new FrequencyMotionSnapshot(SOURCE.x(), SOURCE.y(), SOURCE.z(), 100, 0, 0);
        var rx = new FrequencyMotionSnapshot(RECEIVER.x(), RECEIVER.y(), RECEIVER.z(), -50, 0, 0);
        WaveDiffractionPaths.ReflectorMotion reflector = (index, p) -> new FrequencyMotionSnapshot(p.x(), p.y(), p.z(), -20, 10, 5);
        var points = new ArrayList<Point>();
        var frequencies = new ArrayList<Double>();
        WaveDiffractionPaths.AirLeg legs = new WaveDiffractionPaths.AirLeg() {
            @Override
            public double lossDb(Point a, Point b, double d) { throw new AssertionError("Expected spectral traversal"); }
            @Override
            public double lossDbAtFrequency(Point a, Point b, double d, double hz) {
                points.add(a);
                points.add(b);
                frequencies.add(hz);
                assertEquals(a.distanceTo(b), d, 1.0e-12);
                return 0.0;
            }
        };
        selection.reset(8, FREQUENCY);
        WaveDiffractionPaths.visitReflected(List.of(localEdge), surfaces, SOURCE, RECEIVER, FREQUENCY, SPEED, 1, 0.3, legs, selection, workspace, framed, tx, rx, ignored -> true, reflector);
        assertEquals(1, workspace.offered);
        assertEquals(List.of(SOURCE, BOUNCE, BOUNCE, BEND, BEND, RECEIVER), points);
        assertEquals(3, frequencies.size());
        assertTrue(frequencies.stream().allMatch(f -> f > 0.0 && Double.isFinite(f)));
        selection.forEachSpectral((frequency, amplitude, delay, phase) -> {
            assertTrue(Math.abs(frequency - FREQUENCY) > 0.01);
            assertTrue(amplitude > 0.0);
            assertTrue(delay > 0.0);
            assertTrue(Double.isFinite(phase));
        });
        selection.reset(8, FREQUENCY);
        workspace.resetProfile();
        WaveDiffractionPaths.visitReflected(List.of(localEdge), surfaces, SOURCE, RECEIVER, FREQUENCY, SPEED, 1, 0.3, legs, selection, workspace, framed, tx, rx, ignored -> false, reflector);
        assertEquals(0, workspace.offered);
        assertEquals(3, frequencies.size());
    }

    @Test
    void reusedFiniteFacePlansPreserveArrivalsAcrossEndpointAndPoseChanges() {
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        var reference = new WaveArrivalSelection();
        var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        edges.add(EDGE);
        for (int i = 1; i < 32; i++) edges.add(new WaveMaterialGeometry.DiffractionEdge(i * 2, -i, -8, 2, 16, i % 4, FrequencyMaterialClassifier.STONE));
        var surfaces = surfaces(2, 2, 0.5, false);
        var random = new java.util.Random(316);
        int positives = 0;
        for (int pose = 0; pose < 4; pose++) {
            double shift = pose * 0.2;
            WaveDiffractionPaths.Frame frame = new WaveDiffractionPaths.Frame() {
                public Point worldPoint(Point p) { return new Point(p.x() + shift, p.y(), p.z()); }
                public Point velocityAt(Point p) { return null; }
            };
            var framed = new WaveDiffractionPairs.FramedEdges(new WaveDiffractionPairs(edges), frame, p -> new Point(p.x() - shift, p.y(), p.z()));
            for (int k = 0; k < 32; k++) {
                var source = new Point(SOURCE.x() + random.nextDouble() * 0.2, SOURCE.y(), SOURCE.z());
                for (int j = 0; j < 8; j++) {
                    var receiver = new Point(RECEIVER.x(), RECEIVER.y(), RECEIVER.z() + j * 0.01);
                    selection.reset(8, FREQUENCY);
                    reference.reset(8, FREQUENCY);
                    WaveDiffractionPaths.visitReflected(edges, surfaces, source, receiver, FREQUENCY, SPEED, 1, 0.3, (a, b, d) -> 0, selection, workspace, framed, null, null, null, null);
                    WaveDiffractionPaths.visitReflected(edges, surfaces, source, receiver, FREQUENCY, SPEED, 1, 0.3, (a, b, d) -> 0, reference, new WaveDiffractionPairs.Workspace(), framed, null, null, null, null);
                    var expected = arrivals(reference);
                    if (!expected.isEmpty()) positives++;
                    assertEquals(expected, arrivals(selection));
                }
            }
        }
        assertTrue(positives > 0);
    }
    @Test
    void boundedPlanStoragePreservesResultsWhenEndpointsOverflowAndSurfacesChange() {
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        var expected = new WaveArrivalSelection();
        var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        edges.add(EDGE);
        for (int i = 1; i < 32; i++) edges.add(new WaveMaterialGeometry.DiffractionEdge(i * 2, -i, -8, 2, 16, i % 4, FrequencyMaterialClassifier.STONE));
        var referenceWorkspace = new WaveDiffractionPairs.Workspace();
        for (int pose = 0; pose < 2; pose++) {
            var surfaces = surfaces(2, 2, pose == 0 ? 0.5 : 0.7, false);
            for (int i = 0; i < 640; i++) {
                var source = new Point(SOURCE.x() + i * 0.0001, SOURCE.y(), SOURCE.z());
                var receiver = new Point(RECEIVER.x(), RECEIVER.y(), RECEIVER.z() + (i % 128) * 0.0001);
                for (int repetition = 0; repetition < 2; repetition++) {
                    selection.reset(8, FREQUENCY);
                    expected.reset(8, FREQUENCY);
                    WaveDiffractionPaths.visitReflected(edges, surfaces, source, receiver, FREQUENCY, SPEED, 1, 0.3, (a, b, d) -> 0, selection, workspace);
                    WaveDiffractionPaths.visitReflected(List.copyOf(edges), surfaces, source, receiver, FREQUENCY, SPEED, 1, 0.3, (a, b, d) -> 0, expected, referenceWorkspace);
                    assertEquals(arrivals(expected), arrivals(selection));
                }
            }
        }
    }

    @Test
    void denseReflectedEndpointPruningPreservesEveryPlaneAndSpectralArrival() {
        var planes = new ArrayList<WavePathSolver.Surface>();
        planes.add(new WavePathSolver.Surface(new Point(2, -2, 4), new Point(0, 1, 0), new Point(1, 0, 0), new Point(0, 0, 1), 2, 2, 0.5, true));
        for (int i = 0; i < 24; i++) planes.add(new WavePathSolver.Surface(new Point(100 + i, -4 - i, 4), new Point(0, 1, 0), new Point(1, 0, 0), new Point(0, 0, 1), 2, 2, 0.7));
        var surfaces = WavePathSolver.prepareSurfaces(planes);
        assertTrue(surfaces.planeCount() >= 16);
        record Spectral(double frequency, double amplitude, double delay, double phase) {}
        for (boolean framed : new boolean[]{false, true}) {
            int shift = framed ? -16 : 0;
            var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
            edges.add(new WaveMaterialGeometry.DiffractionEdge(EDGE.x() + shift, EDGE.y(), EDGE.z(), EDGE.axis(), EDGE.length(), EDGE.solidQuadrant(), EDGE.material()));
            for (int i = 0; i < 128; i++) edges.add(new WaveMaterialGeometry.DiffractionEdge(shift + i - 64, i % 17 - 8, i % 9 - 4, i % 3, 8, i % 4, EDGE.material()));
            var pose = new WaveDiffractionPaths.Frame() {
                public Point worldPoint(Point local) { return new Point(local.x() - shift, local.y(), local.z()); }
                public Point velocityAt(Point local) { return new Point(0.25, 0, 0); }
            };
            var frame = framed ? new WaveDiffractionPairs.FramedEdges(new WaveDiffractionPairs(edges), pose, point -> new Point(point.x() + shift, point.y(), point.z())) : null;
            List<WaveMaterialGeometry.DiffractionEdge> ordered = framed ? frame.edgeList : edges;
            var dense = new WaveArrivalSelection();
            var reference = new WaveArrivalSelection();
            var denseWorkspace = new WaveDiffractionPairs.Workspace();
            var referenceWorkspace = new WaveDiffractionPairs.Workspace();
            for (boolean reverse : new boolean[]{false, true}) for (boolean moving : new boolean[]{false, true}) {
                var source = reverse ? RECEIVER : SOURCE;
                var receiver = reverse ? SOURCE : RECEIVER;
                var tx = moving ? new FrequencyMotionSnapshot(source.x(), source.y(), source.z(), 0, 0, 0) : null;
                var rx = moving ? new FrequencyMotionSnapshot(receiver.x(), receiver.y(), receiver.z(), 1, 0, 2) : null;
                WaveDiffractionPaths.ReflectorMotion reflector = (index, point) -> new FrequencyMotionSnapshot(point.x(), point.y(), point.z(), 0, 0, 0);
                dense.reset(8, FREQUENCY);
                reference.reset(8, FREQUENCY);
                denseWorkspace.resetProfile();
                referenceWorkspace.resetProfile();
                WaveDiffractionPaths.visitReflected(ordered, surfaces, source, receiver, FREQUENCY, SPEED, 1, 0.3, (a, b, d) -> d * 0.2, dense, denseWorkspace, frame, tx, rx, ignored -> true, reflector);
                for (int plane = 0; plane < surfaces.planeCount(); plane++) WaveDiffractionPaths.visitReflected(ordered, surfaces, source, receiver, FREQUENCY, SPEED, 1, 0.3, (a, b, d) -> d * 0.2, reference, referenceWorkspace, frame, tx, rx, ignored -> true, reflector, plane, plane + 1);
                var expected = new ArrayList<Spectral>();
                var actual = new ArrayList<Spectral>();
                reference.forEachSpectral((f, a, d, p) -> expected.add(new Spectral(f, a, d, p)));
                dense.forEachSpectral((f, a, d, p) -> actual.add(new Spectral(f, a, d, p)));
                assertFalse(expected.isEmpty());
                assertEquals(expected, actual);
                assertEquals(referenceWorkspace.candidates, denseWorkspace.candidates);
                assertEquals(referenceWorkspace.offered, denseWorkspace.offered);
            }
        }
    }

    @Test
    void receiverMasksPreserveTheLastBitAndLargeEdgeLists() {
        var surfaces = surfaces(2, 2, 0.5, false);
        var selection = new WaveArrivalSelection();
        selection.reset(8, FREQUENCY);
        WaveDiffractionPaths.visitReflected(List.of(EDGE), surfaces, SOURCE, RECEIVER, FREQUENCY, SPEED, 1.0, 0.0, (a, b, d) -> 0.0, selection, new WaveDiffractionPairs.Workspace());
        var expected = arrivals(selection);
        assertEquals(1, expected.size());
        for (int count : new int[]{64, 65}) {
            var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
            for (int i = 1; i < count; i++) edges.add(new WaveMaterialGeometry.DiffractionEdge(1000 + i, 1000, 0, 2, 8, 3, FrequencyMaterialClassifier.STONE));
            edges.add(EDGE);
            var workspace = new WaveDiffractionPairs.Workspace();
            for (int i = 0; i < 4; i++) {
                selection.reset(8, FREQUENCY);
                WaveDiffractionPaths.visitReflected(edges, surfaces, SOURCE, RECEIVER, FREQUENCY, SPEED, 1.0, 0.0, (a, b, d) -> 0.0, selection, workspace);
                assertEquals(expected, arrivals(selection));
            }
        }
    }
}
