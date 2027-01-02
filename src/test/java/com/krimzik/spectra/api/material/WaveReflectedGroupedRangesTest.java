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

class WaveReflectedGroupedRangesTest {
    private static final double FREQUENCY = 915000127.0, SPEED = 299792458.0;

    private record Arrival(double frequency, double amplitude, double delay, double phase) {}

    private static List<Arrival> arrivals(WaveArrivalSelection selection) {
        var result = new ArrayList<Arrival>();
        selection.forEachSpectral((frequency, amplitude, delay, phase) -> result.add(new Arrival(frequency, amplitude, delay, phase)));
        return result;
    }

    private static void sort(List<WaveMaterialGeometry.DiffractionEdge> edges) {
        edges.sort(Comparator.comparingInt(WaveMaterialGeometry.DiffractionEdge::axis).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossA).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossB).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::along));
    }

    @Test
    void groupedRangesPreserveEverySupportedArrival() {
        checkGroupedRanges(16001, 25);
    }

    @Test
    void mediumEdgeCountWithManyPlanesPreservesEverySupportedArrival() {
        checkGroupedRanges(5768, 158);
    }

    private static void checkGroupedRanges(int edgeCount, int planeCount) {
        var source = new Point(3, -1, 4);
        var receiver = new Point(-1, 3, 4);
        var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        edges.add(new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, 2, 8, 3, FrequencyMaterialClassifier.STONE));
        var random = new Random(897);
        for (int i = 0; i < edgeCount - 1; i++) edges.add(new WaveMaterialGeometry.DiffractionEdge(random.nextInt(41) - 20, random.nextInt(41) - 20, random.nextInt(41) - 20, i % 3, 1 + random.nextInt(8), i % 4, FrequencyMaterialClassifier.STONE));
        sort(edges);
        var planes = new ArrayList<WavePathSolver.Surface>();
        planes.add(new WavePathSolver.Surface(new Point(2, -2, 4), new Point(0, 1, 0), new Point(1, 0, 0), new Point(0, 0, 1), 2, 2, 0.5, true));
        for (int i = 0; i < planeCount - 1; i++) {
            int axis = i % 3;
            var x = new Point(1, 0, 0);
            var y = new Point(0, 1, 0);
            var z = new Point(0, 0, 1);
            planes.add(new WavePathSolver.Surface(new Point(8 - i, -4 - i, 4 + i), axis == 0 ? x : axis == 1 ? y : z, axis == 0 ? y : x, axis == 2 ? y : z, 4, 4, 0.7));
        }
        var surfaces = WavePathSolver.prepareSurfaces(planes);
        var dense = new WaveArrivalSelection();
        var reference = new WaveArrivalSelection();
        var denseWorkspace = new WaveDiffractionPairs.Workspace();
        var referenceWorkspace = new WaveDiffractionPairs.Workspace();
        WaveDiffractionPaths.ReflectorMotion reflector = (index, point) -> new FrequencyMotionSnapshot(point.x(), point.y(), point.z(), 0, 0, 0);
        for (boolean reverse : new boolean[]{false, true}) for (boolean moving : new boolean[]{false, true}) for (boolean blocked : new boolean[]{false, true}) {
            var from = reverse ? receiver : source;
            var to = reverse ? source : receiver;
            var tx = moving ? new FrequencyMotionSnapshot(from.x(), from.y(), from.z(), 1, 0, 2) : null;
            var rx = moving ? new FrequencyMotionSnapshot(to.x(), to.y(), to.z(), 0, 1, 0) : null;
            WaveDiffractionPaths.AirLeg legs = (a, b, distance) -> blocked ? Double.NaN : 0.0;
            dense.reset(8, FREQUENCY);
            reference.reset(8, FREQUENCY);
            denseWorkspace.resetProfile();
            referenceWorkspace.resetProfile();
            WaveDiffractionPaths.visitReflected(edges, surfaces, from, to, FREQUENCY, SPEED, 1.0, 0.31, legs, dense, denseWorkspace, null, tx, rx, ignored -> true, reflector);
            for (int plane = 0; plane < surfaces.planeCount(); plane++) WaveDiffractionPaths.visitReflected(edges, surfaces, from, to, FREQUENCY, SPEED, 1.0, 0.31, legs, reference, referenceWorkspace, null, tx, rx, ignored -> true, reflector, plane, plane + 1);
            if (blocked) assertTrue(arrivals(reference).isEmpty());
            else assertFalse(arrivals(reference).isEmpty());
            assertEquals(arrivals(reference), arrivals(dense));
            assertTrue(denseWorkspace.candidates <= referenceWorkspace.candidates);
            assertEquals(referenceWorkspace.supported, denseWorkspace.supported);
            assertEquals(referenceWorkspace.validated, denseWorkspace.validated);
            assertEquals(referenceWorkspace.offered, denseWorkspace.offered);
            assertEquals(referenceWorkspace.materialRejected, denseWorkspace.materialRejected);
            assertEquals(referenceWorkspace.amplitudeRejected, denseWorkspace.amplitudeRejected);
        }
    }

    @Test
    void groupedRangeCoordinatesIncludeOnlyOpenTransverseIntervals() {
        var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        for (int a = -20; a <= 20; a++) for (int b = -20; b <= 20; b++) for (int along = 0; along < 5; along++) for (int axis = 0; axis < 3; axis++) {
            edges.add(new WaveMaterialGeometry.DiffractionEdge(axis == 0 ? along : axis == 1 ? b : a, axis == 0 ? a : axis == 1 ? along : b, axis == 0 ? b : axis == 1 ? a : along, axis, 4, (a + b) & 3, FrequencyMaterialClassifier.STONE));
        }
        sort(edges);
        var receiver = new Point(13, 17, 19);
        var image = new Point(-13, -17, -19);
        var open = new WaveDiffractionPaths.ReflectedOpen().reset();
        open.select(edges, receiver, true);
        assertSame(open, open.select(edges, receiver, true));
        int originalCount = open.size();
        int[] ranges = open.ranges(image, receiver);
        assertNotNull(ranges);
        assertTrue(open.size() < originalCount);
        int count = 0;
        int previous = -1;
        for (int range = 0; range < 3; range++) for (int i = ranges[range * 2]; i < ranges[range * 2 + 1]; i++) {
            assertTrue(i > previous);
            previous = i;
            var edge = open.get(i);
            int axis = edge.axis();
            double ar = axis == 0 ? receiver.y() : axis == 1 ? receiver.z() : receiver.x(), ai = axis == 0 ? image.y() : axis == 1 ? image.z() : image.x();
            double br = axis == 0 ? receiver.z() : axis == 1 ? receiver.x() : receiver.y(), bi = axis == 0 ? image.z() : axis == 1 ? image.x() : image.y();
            assertTrue(edge.acrossA() > Math.min(ar, ai) && edge.acrossA() < Math.max(ar, ai));
            assertTrue(edge.acrossB() > Math.min(br, bi) && edge.acrossB() < Math.max(br, bi));
            count++;
        }
        assertTrue(count > 0);
        assertEquals(originalCount, open.select(edges, receiver, true).size());
        assertEquals(0, open.reset().size());
    }
}
