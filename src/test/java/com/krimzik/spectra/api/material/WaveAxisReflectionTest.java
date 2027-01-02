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

class WaveAxisReflectionTest {
    private static final double FREQUENCY = 915000127.0, SPEED = 299792458.0;

    private record Arrival(Point bounce, Point edge, boolean reverse, double frequency, double amplitude, double delay, double phase) {}

    private static final class Selection extends WaveArrivalSelection {
        final List<Arrival> arrivals = new ArrayList<>();

        @Override
        void acceptMixed(double frequency, double amplitude, double delay, double phase, Point bounce, Point edge, boolean reverse) {
            arrivals.add(new Arrival(bounce, edge, reverse, frequency, amplitude, delay, phase));
            super.acceptMixed(frequency, amplitude, delay, phase, bounce, edge, reverse);
        }
    }

    private static void compare(int count, boolean ordered, boolean tilted) {
        compare(count, ordered, tilted, false);
    }

    private static void compare(int count, boolean ordered, boolean tilted, boolean wide) {
        var random = new Random(229);
        var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        edges.add(new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, 2, 8, 3, FrequencyMaterialClassifier.STONE));
        for (int i = 1; i < count; i++) edges.add(new WaveMaterialGeometry.DiffractionEdge(random.nextInt(41) - 20, random.nextInt(41) - 20, random.nextInt(41) - 20, i % 3, random.nextInt(20) + 1, random.nextInt(4), FrequencyMaterialClassifier.STONE));
        if (ordered) edges.sort(Comparator.comparingInt(WaveMaterialGeometry.DiffractionEdge::axis).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossA).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossB).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::along));
        var x = new Point(1, 0, 0);
        var y = new Point(0, 1, 0);
        var z = new Point(0, 0, 1);
        var planes = new ArrayList<WavePathSolver.Surface>();
        planes.add(new WavePathSolver.Surface(new Point(2, -2, 4), y, x, z, 2, 2, 0.5, true));
        for (int i = 0; i < 159; i++) {
            int axis = i % 3;
            var center = new Point(i - 30.25, 25.5 - i, i - 45.75);
            if (tilted && i % 4 == 0) planes.add(new WavePathSolver.Surface(center, new Point(0.6, 0.8, 0), new Point(-0.8, 0.6, 0), z, 24, 24, 0.8));
            else planes.add(new WavePathSolver.Surface(center, axis == 0 ? x : axis == 1 ? y : z, axis == 0 ? y : x, axis == 2 ? y : z, 24, 24, 0.8));
        }
        var surfaces = WavePathSolver.prepareSurfaces(planes);
        var workspace = new WaveDiffractionPairs.Workspace();
        WaveDiffractionPaths.ReflectorMotion reflector = (index, p) -> new FrequencyMotionSnapshot(p.x(), p.y(), p.z(), 0.1, 0, 0);
        int offered = 0;
        for (int step = 0; step < 12; step++) {
            var a = new Point(3, -1, step == 2 ? Math.nextDown(4.0) : 4.0);
            var b = new Point(-1, 3, step == 3 ? Math.nextUp(4.0) : 4.0);
            if (step >= 6) {
                double shift = (step - 5) * 0.125;
                a = new Point(3 + shift, -1 + shift, 4 + shift);
                b = new Point(-1 + shift, 3 + shift, 4 + shift);
                if (step == 10) edges.removeFirst();
            }
            if (wide) {
                double shift = step * 0.03;
                a = new Point(12.7 + shift, -11.4 + shift, 10.25 + shift);
                b = new Point(-13.4 + shift, 14.6 + shift, -12.8 + shift);
            }
            var from = step % 2 == 0 ? a : b;
            var to = step % 2 == 0 ? b : a;
            var tx = step < 2 ? null : new FrequencyMotionSnapshot(from.x(), from.y(), from.z(), 1, 0, 2);
            var rx = step < 2 ? null : new FrequencyMotionSnapshot(to.x(), to.y(), to.z(), -1, 0, 1);
            boolean blocked = step == 4 || step == 5;
            WaveDiffractionPaths.AirLeg legs = (p, q, distance) -> blocked ? Double.NaN : distance * 0.0001;
            var dense = new Selection();
            var reference = new Selection();
            int paths = step >= 6 ? 4 : 8;
            dense.reset(paths, FREQUENCY);
            reference.reset(paths, FREQUENCY);
            workspace.resetProfile();
            var fresh = new WaveDiffractionPairs.Workspace();
            WaveDiffractionPaths.visitReflected(edges, surfaces, from, to, FREQUENCY, SPEED, 1, 0.31, legs, dense, workspace, null, tx, rx, hz -> true, reflector);
            for (int plane = 0; plane < surfaces.planeCount(); plane++) WaveDiffractionPaths.visitReflected(edges, surfaces, from, to, FREQUENCY, SPEED, 1, 0.31, legs, reference, fresh, null, tx, rx, hz -> true, reflector, plane, plane + 1);
            assertEquals(reference.arrivals, dense.arrivals);
            assertEquals(fresh.supported, workspace.supported);
            assertEquals(fresh.materialRejected, workspace.materialRejected);
            if (blocked) assertTrue(dense.arrivals.isEmpty());
            offered += dense.arrivals.size();
        }
        assertTrue(offered > 0);
    }

    @Test
    void parallelBendsMatchIndividualPlanesAcrossAllAxes() {
        compare(8192, true, true, true);
    }

    @Test
    void mixedPlaneOrdersRetainGeometryAndDoppler() {
        compare(5768, true, true);
    }

    @Test
    void unsortedEdgesPreserveArrivalOrder() {
        compare(1510, false, false);
    }

    @Test
    void compactSearchCanCrossTheMaskBoundary() {
        compare(96, true, true);
    }

    @Test
    void movingWithinCellsReusesOnlyTheCandidateList() {
        var candidates = new WaveDiffractionPaths.AxisCandidates();
        var edge = new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, 2, 8, 3, FrequencyMaterialClassifier.STONE);
        var edges = new ArrayList<>(List.of(edge));
        var source = new Point(3.1, -0.9, -0.0);
        var receiver = new Point(-0.1, 3.1, 4.1);
        assertEquals(0, candidates.select(edges, source, receiver));
        assertEquals(0, candidates.select(edges, new Point(3.8, -0.1, 0.0), new Point(-0.9, 3.5, 4.8)));
        assertEquals(1, candidates.select(edges, source, new Point(0, 3.1, 4.1)));
        assertEquals(2, candidates.select(edges, source, new Point(-1, 3.1, 4.1)));
        assertEquals(3, candidates.select(edges, new Point(3.1, -0.9, Math.nextUp(0.0)), receiver));
        edges.clear();
        assertEquals(0, candidates.select(edges, receiver, source));
        var replacement = List.of(edge);
        assertEquals(0, candidates.select(replacement, source, receiver));
        for (int i = 0; i < 24; i++) candidates.select(replacement, new Point(i, 1, 2), receiver);
        assertEquals(9, candidates.select(replacement, source, receiver));
    }
}
