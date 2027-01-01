package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.math.WavePathSolver;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveDenseDiffractionBoundsTest {
    private static final double FREQUENCY = 915000127.0, SPEED = 299792458.0;
    private static final WaveDiffractionPaths.AirLeg CLEAR = (from, to, distance) -> 0.0;

    private record Arrival(double frequency, double amplitude, double delay, double phase) {}

    private static WaveMaterialGeometry.DiffractionEdge edge(int x, int y, int z, int axis, int length, int quadrant) {
        return new WaveMaterialGeometry.DiffractionEdge(x, y, z, axis, length, quadrant, FrequencyMaterialClassifier.STONE);
    }

    private static List<Arrival> arrivals(WaveArrivalSelection selection) {
        var result = new ArrayList<Arrival>();
        selection.forEachSpectral((frequency, amplitude, delay, phase) -> result.add(new Arrival(frequency, amplitude, delay, phase)));
        return result;
    }

    private static void sort(List<WaveMaterialGeometry.DiffractionEdge> edges) {
        edges.sort(Comparator.comparingInt(WaveMaterialGeometry.DiffractionEdge::axis).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossA).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossB).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::along));
    }

    @Test
    void finiteEdgeBoundsPreserveCoupledArrivalsAndSelectionOrder() {
        var source = new Point(0, 0, 0);
        var receiver = new Point(100, 100, 100);
        var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        edges.add(edge(0, 30, 26, 0, 100, 2));
        edges.add(edge(66, 0, 70, 1, 100, 2));
        var random = new Random(773);
        for (int i = 0; i < 8200; i++) edges.add(edge(random.nextInt(121) - 10, random.nextInt(121) - 10, random.nextInt(121) - 10, i % 3, i % 10 == 0 ? 12 + random.nextInt(30) : 1 + random.nextInt(3), i % 4));
        sort(edges);
        var dense = new WaveDiffractionPairs(edges);
        var referenceEdges = new ArrayList<>(edges);
        referenceEdges.add(edge(1000000, 1000000, 1000000, 0, 1, 3));
        var reference = new WaveDiffractionPairs(referenceEdges);
        var denseSelection = new WaveArrivalSelection();
        var referenceSelection = new WaveArrivalSelection();
        var denseWorkspace = new WaveDiffractionPairs.Workspace();
        var referenceWorkspace = new WaveDiffractionPairs.Workspace();
        for (boolean reverse : new boolean[]{false, true}) for (boolean moving : new boolean[]{false, true}) {
            var from = reverse ? receiver : source;
            var to = reverse ? source : receiver;
            var tx = moving ? new FrequencyMotionSnapshot(from.x(), from.y(), from.z(), 6, -4, 2) : null;
            var rx = moving ? new FrequencyMotionSnapshot(to.x(), to.y(), to.z(), -2, 3, 1) : null;
            denseSelection.reset(8, FREQUENCY);
            referenceSelection.reset(8, FREQUENCY);
            denseWorkspace.resetProfile();
            referenceWorkspace.resetProfile();
            dense.visitCoupledPathsInFrame(from, to, from, to, null, denseWorkspace, FREQUENCY, SPEED, 1.0, 0.31, denseSelection, CLEAR, tx, rx, ignored -> true);
            reference.visitCoupledPathsInFrame(from, to, from, to, null, referenceWorkspace, FREQUENCY, SPEED, 1.0, 0.31, referenceSelection, CLEAR, tx, rx, ignored -> true);
            var expected = arrivals(referenceSelection);
            assertFalse(expected.isEmpty());
            assertEquals(expected, arrivals(denseSelection));
            assertEquals(referenceWorkspace.supported, denseWorkspace.supported);
            assertEquals(referenceWorkspace.offered, denseWorkspace.offered);
            assertTrue(denseWorkspace.candidates < referenceWorkspace.candidates);
        }
    }

    @Test
    void largeImmutableWorldFrameReusesCoordinatesWithoutReusingMovingFrames() {
        var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        for (int i = 0; i < 8200; i++) edges.add(edge(i % 137, i % 21, i % 67, i % 3, 1 + i % 8, i % 4));
        sort(edges);
        var pairs = new WaveDiffractionPairs(edges);
        var first = pairs.worldFrame();
        assertSame(first, pairs.worldFrame());
        for (int i = 0; i < edges.size(); i++) {
            assertEquals(edges.get(i).start(), first.starts[i]);
            assertEquals(edges.get(i).end(), first.ends[i]);
        }
        var pose = new WaveDiffractionPaths.Frame() {
            public Point worldPoint(Point point) { return new Point(point.x() + 2.0, point.y(), point.z()); }
            public Point velocityAt(Point point) { return new Point(1, 0, 0); }
        };
        var moving = new WaveDiffractionPairs.FramedEdges(pairs, pose, point -> new Point(point.x() - 2.0, point.y(), point.z()));
        assertEquals(pose.worldPoint(first.starts[0]), moving.starts[0]);
        assertEquals(edges.getFirst().start(), first.starts[0]);
        assertTrue(new WaveDiffractionPairs(edges).worldFrame() != first);
    }

    @Test
    void reflectedOrderedRangesPreserveFullPlaneSearch() {
        var source = new Point(3, -1, 4);
        var receiver = new Point(-1, 3, 4);
        var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        edges.add(edge(0, 0, 0, 2, 8, 3));
        var random = new Random(783);
        for (int i = 0; i < 8200; i++) edges.add(edge(random.nextInt(161) - 80, random.nextInt(161) - 80, random.nextInt(161) - 80, i % 3, 1 + random.nextInt(8), i % 4));
        sort(edges);
        var planes = new ArrayList<WavePathSolver.Surface>();
        planes.add(new WavePathSolver.Surface(new Point(2, -2, 4), new Point(0, 1, 0), new Point(1, 0, 0), new Point(0, 0, 1), 2, 2, 0.5, true));
        for (int i = 0; i < 24; i++) planes.add(new WavePathSolver.Surface(new Point(100 + i, -4 - i, 4), new Point(0, 1, 0), new Point(1, 0, 0), new Point(0, 0, 1), 2, 2, 0.7));
        var surfaces = WavePathSolver.prepareSurfaces(planes);
        var denseSelection = new WaveArrivalSelection();
        var referenceSelection = new WaveArrivalSelection();
        var denseWorkspace = new WaveDiffractionPairs.Workspace();
        var referenceWorkspace = new WaveDiffractionPairs.Workspace();
        for (boolean reverse : new boolean[]{false, true}) for (boolean moving : new boolean[]{false, true}) {
            var from = reverse ? receiver : source;
            var to = reverse ? source : receiver;
            var tx = moving ? new FrequencyMotionSnapshot(from.x(), from.y(), from.z(), 1, 0, 2) : null;
            var rx = moving ? new FrequencyMotionSnapshot(to.x(), to.y(), to.z(), 0, 1, 0) : null;
            WaveDiffractionPaths.ReflectorMotion reflector = (index, point) -> new FrequencyMotionSnapshot(point.x(), point.y(), point.z(), 0, 0, 0);
            denseSelection.reset(8, FREQUENCY);
            referenceSelection.reset(8, FREQUENCY);
            denseWorkspace.resetProfile();
            referenceWorkspace.resetProfile();
            WaveDiffractionPaths.visitReflected(edges, surfaces, from, to, FREQUENCY, SPEED, 1.0, 0.31, CLEAR, denseSelection, denseWorkspace, null, tx, rx, ignored -> true, reflector);
            for (int plane = 0; plane < surfaces.planeCount(); plane++) WaveDiffractionPaths.visitReflected(edges, surfaces, from, to, FREQUENCY, SPEED, 1.0, 0.31, CLEAR, referenceSelection, referenceWorkspace, null, tx, rx, ignored -> true, reflector, plane, plane + 1);
            var expected = arrivals(referenceSelection);
            assertFalse(expected.isEmpty());
            assertEquals(expected, arrivals(denseSelection));
            assertTrue(denseWorkspace.candidates <= referenceWorkspace.candidates);
            assertEquals(referenceWorkspace.offered, denseWorkspace.offered);
        }
    }
}
