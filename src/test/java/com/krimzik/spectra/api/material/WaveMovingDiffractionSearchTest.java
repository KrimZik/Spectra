package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.math.WavePathSolver;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveMovingDiffractionSearchTest {
    private static final double FREQUENCY = 915000127.0, SPEED = 299792458.0;

    private record Arrival(Point first, Point second, boolean reverse, double frequency, double amplitude, double delay, double phase) {}

    private static final class Selection extends WaveArrivalSelection {
        private final Arrival[] arrivals = new Arrival[7];

        @Override
        void reset(int maxPaths, double frequency) {
            super.reset(maxPaths, frequency);
            Arrays.fill(arrivals, null);
        }

        @Override
        void acceptMixed(double frequency, double amplitude, double delay, double phase, Point bounce, Point edge, boolean reverse) {
            accept(frequency, amplitude, delay, phase, bounce, edge, reverse);
        }

        @Override
        void acceptPair(double frequency, double amplitude, double delay, double phase, Point first, Point second, WaveDiffractionPaths.Frame frame) {
            accept(frequency, amplitude, delay, phase, frame == null ? first : frame.worldPoint(first), frame == null ? second : frame.worldPoint(second), false);
        }

        private void accept(double frequency, double amplitude, double delay, double phase, Point first, Point second, boolean reverse) {
            int slot = insert(frequency, amplitude, delay, phase);
            if (slot < 0) return;
            System.arraycopy(arrivals, slot, arrivals, slot + 1, size() - slot - 1);
            arrivals[slot] = new Arrival(first, second, reverse, frequency, amplitude, delay, phase);
        }

        List<Arrival> paths() { return Arrays.asList(Arrays.copyOf(arrivals, size())); }
    }

    private static WaveMaterialGeometry.DiffractionEdge edge(int x, int y, int z, int axis, int length, int quadrant) {
        return new WaveMaterialGeometry.DiffractionEdge(x, y, z, axis, length, quadrant, FrequencyMaterialClassifier.STONE);
    }

    private static void sort(List<WaveMaterialGeometry.DiffractionEdge> edges) {
        edges.sort(Comparator.comparingInt(WaveMaterialGeometry.DiffractionEdge::axis).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossA).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossB).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::along));
    }

    @Test
    void movingReflectedApertureRetainsExactGeometryAndSelection() {
        var random = new Random(773);
        var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        for (int i = 0; i < 28000; i++) edges.add(edge(278 + random.nextInt(212), 58 + random.nextInt(18), -615 + random.nextInt(180), i % 3, i % 10 == 0 ? 8 + random.nextInt(40) : 1 + random.nextInt(4), random.nextInt(4)));
        sort(edges);
        var surfaces = new ArrayList<WavePathSolver.Surface>();
        var x = new Point(1, 0, 0);
        var y = new Point(0, 1, 0);
        var z = new Point(0, 0, 1);
        for (int i = 0; i < 290; i++) {
            int axis = i % 3;
            surfaces.add(new WavePathSolver.Surface(new Point(278 + random.nextInt(212), 58 + random.nextInt(18), -615 + random.nextInt(180)), axis == 0 ? x : axis == 1 ? y : z, axis == 0 ? y : x, axis == 2 ? y : z, 2 + random.nextInt(8), 2 + random.nextInt(8), 0.8));
        }
        var prepared = WavePathSolver.prepareSurfaces(surfaces);
        var a = new Selection();
        var b = new Selection();
        var aw = new WaveDiffractionPairs.Workspace();
        var bw = new WaveDiffractionPairs.Workspace();
        WaveDiffractionPaths.ReflectorMotion reflector = (index, point) -> new FrequencyMotionSnapshot(point.x(), point.y(), point.z(), 0, 0, 0);
        var source = new Point(478.5, 63.5, -604.5);
        for (var receiver : List.of(new Point(287.656900703907, 69.5, -444.6354221701622), new Point(289.1, 69.5, -442.7))) for (boolean reverse : new boolean[]{false, true}) {
            var from = reverse ? receiver : source;
            var to = reverse ? source : receiver;
            var tx = new FrequencyMotionSnapshot(from.x(), from.y(), from.z(), reverse ? 1.7 : 0, 0, reverse ? 0.8 : 0);
            var rx = new FrequencyMotionSnapshot(to.x(), to.y(), to.z(), reverse ? 0 : 1.7, 0, reverse ? 0 : 0.8);
            a.reset(8, FREQUENCY);
            b.reset(8, FREQUENCY);
            aw.resetProfile();
            bw.resetProfile();
            WaveDiffractionPaths.AirLeg legs = (p, q, distance) -> distance * 0.0001;
            WaveDiffractionPaths.visitReflected(edges, prepared, from, to, FREQUENCY, SPEED, 1, 0.31, legs, a, aw, null, tx, rx, ignored -> true, reflector);
            for (int plane = 0; plane < prepared.planeCount(); plane++) WaveDiffractionPaths.visitReflected(edges, prepared, from, to, FREQUENCY, SPEED, 1, 0.31, legs, b, bw, null, tx, rx, ignored -> true, reflector, plane, plane + 1);
            assertFalse(b.paths().isEmpty());
            assertEquals(b.paths(), a.paths());
            assertEquals(bw.supported, aw.supported);
            assertEquals(bw.offered, aw.offered);
            assertTrue(aw.candidates < bw.candidates);
        }
    }

    @Test
    void denseCoupledSearchRetainsExactSelectedPathCoordinates() {
        var random = new Random(773);
        var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        for (int i = 0; i < 14000; i++) edges.add(edge(278 + random.nextInt(212), 58 + random.nextInt(18), -615 + random.nextInt(180), i % 3, i % 10 == 0 ? 8 + random.nextInt(40) : 1 + random.nextInt(4), random.nextInt(4)));
        sort(edges);
        var dense = new WaveDiffractionPairs(edges);
        var referenceEdges = new ArrayList<>(edges);
        referenceEdges.add(edge(1000000, 1000000, 1000000, 0, 1, 3));
        var reference = new WaveDiffractionPairs(referenceEdges);
        var a = new Selection();
        var b = new Selection();
        var aw = new WaveDiffractionPairs.Workspace();
        var bw = new WaveDiffractionPairs.Workspace();
        var source = new Point(478.5, 63.5, -604.5);
        var receiver = new Point(287.656900703907, 69.5, -444.6354221701622);
        for (boolean reverse : new boolean[]{false, true}) {
            var from = reverse ? receiver : source;
            var to = reverse ? source : receiver;
            var tx = new FrequencyMotionSnapshot(from.x(), from.y(), from.z(), reverse ? 1.7 : 0, 0, reverse ? 0.8 : 0);
            var rx = new FrequencyMotionSnapshot(to.x(), to.y(), to.z(), reverse ? 0 : 1.7, 0, reverse ? 0 : 0.8);
            a.reset(8, FREQUENCY);
            b.reset(8, FREQUENCY);
            aw.resetProfile();
            bw.resetProfile();
            WaveDiffractionPaths.AirLeg legs = (p, q, distance) -> distance * 0.0001;
            dense.visitCoupledPathsInFrame(from, to, from, to, null, aw, FREQUENCY, SPEED, 1, 0.31, a, legs, tx, rx, ignored -> true);
            reference.visitCoupledPathsInFrame(from, to, from, to, null, bw, FREQUENCY, SPEED, 1, 0.31, b, legs, tx, rx, ignored -> true);
            assertFalse(b.paths().isEmpty());
            assertEquals(b.paths(), a.paths());
            assertEquals(bw.supported, aw.supported);
            assertEquals(bw.offered, aw.offered);
        }
    }

    private static double coordinate(Point point, int axis) { return axis == 0 ? point.x() : axis == 1 ? point.y() : point.z(); }

    private static double coordinate(WaveMaterialGeometry.DiffractionEdge edge, int axis) { return axis == 0 ? edge.x() : axis == 1 ? edge.y() : edge.z(); }

    private static boolean brute(WaveMaterialGeometry.DiffractionEdge first, WaveMaterialGeometry.DiffractionEdge second, double reach, Point source, Point receiver) {
        int a = first.axis(), b = second.axis();
        if (a == b) return false;
        double firstMin = coordinate(first, a), secondMin = coordinate(second, b);
        double x = coordinate(second, a), y = coordinate(first, b);
        if (firstMin >= Math.max(coordinate(source, a), x) || firstMin + first.length() <= Math.min(coordinate(source, a), x) || secondMin >= Math.max(coordinate(receiver, b), y) || secondMin + second.length() <= Math.min(coordinate(receiver, b), y)) return false;
        double[] gap = new double[3];
        for (int axis = 0; axis < 3; axis++) {
            double lo = coordinate(first, axis), hi = lo + (axis == a ? first.length() : 0);
            double other = coordinate(second, axis), end = other + (axis == b ? second.length() : 0);
            gap[axis] = Math.max(0, Math.max(lo - end, other - hi));
        }
        return Math.fma(gap[0], gap[0], Math.fma(gap[1], gap[1], gap[2] * gap[2])) <= reach * reach;
    }

    @Test
    void tightSpatialCellsPreserveEveryEligibleIndexInOrder() {
        var random = new Random(883);
        var edges = new WaveMaterialGeometry.DiffractionEdge[12000];
        var reaches = new double[edges.length];
        var indices = new int[edges.length];
        for (int i = 0; i < edges.length; i++) {
            edges[i] = edge(-64 + random.nextInt(80), -16 + random.nextInt(32), -64 + random.nextInt(80), i % 3, 1 + random.nextInt(4), i & 3);
            reaches[i] = 0.5 + random.nextInt(10);
            indices[i] = i;
        }
        var grid = new WaveDiffractionPairs.TightGrid();
        assertTrue(grid.prepare(edges, indices, edges.length));
        var source = new Point(-64.5, -15.5, -63.5);
        var receiver = new Point(15.5, 15.5, 15.5);
        int nonempty = 0;
        for (int i = 0; i < 180; i++) {
            var first = edges[random.nextInt(edges.length)];
            double reach = 0.5 + random.nextInt(8);
            int size = grid.collect(first, reach, edges, reaches, source, receiver);
            assertTrue(size >= 0);
            int count = 0;
            for (int j = 0; j < edges.length; j++) if (brute(first, edges[j], Math.min(reach, reaches[j]), source, receiver)) assertEquals(j, grid.candidate(count++));
            assertEquals(count, size);
            if (count != 0) nonempty++;
        }
        assertTrue(nonempty > 0);
        assertEquals(-1, grid.collect(edges[0], 1000, edges, reaches, source, receiver));
        assertFalse(grid.prepare(edges, indices, 100));
    }
}
