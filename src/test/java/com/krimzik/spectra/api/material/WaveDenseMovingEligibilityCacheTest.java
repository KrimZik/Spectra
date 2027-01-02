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

class WaveDenseMovingEligibilityCacheTest {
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

    private static List<WaveMaterialGeometry.DiffractionEdge> edges(int count, int seed) {
        var random = new Random(seed);
        var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        for (int i = 0; i < count; i++) edges.add(new WaveMaterialGeometry.DiffractionEdge(278 + random.nextInt(212), 58 + random.nextInt(18), -615 + random.nextInt(180), i % 3, i % 10 == 0 ? 8 + random.nextInt(40) : 1 + random.nextInt(4), random.nextInt(4), FrequencyMaterialClassifier.STONE));
        edges.sort(Comparator.comparingInt(WaveMaterialGeometry.DiffractionEdge::axis).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossA).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossB).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::along));
        return List.copyOf(edges);
    }

    private static boolean open(WaveMaterialGeometry.DiffractionEdge edge, Point endpoint) {
        int axis = edge.axis();
        double a = (axis == 0 ? endpoint.y() : axis == 1 ? endpoint.z() : endpoint.x()) - edge.acrossA();
        double b = (axis == 0 ? endpoint.z() : axis == 1 ? endpoint.x() : endpoint.y()) - edge.acrossB();
        if ((edge.solidQuadrant() & 1) == 0) a = -a;
        if ((edge.solidQuadrant() & 2) == 0) b = -b;
        return a > 0.0 && b < 0.0 || a < 0.0 && b > 0.0;
    }

    private static void verifyEligibility(WaveDiffractionPaths.ReflectedOpen workspace, List<WaveMaterialGeometry.DiffractionEdge> geometry, Point point, boolean apertureBounds) {
        assertSame(geometry, workspace.select(geometry, point, apertureBounds));
        var expected = geometry.stream().filter(edge -> open(edge, point)).toList();
        var actual = workspace.select(geometry, point, apertureBounds);
        assertEquals(expected, new ArrayList<>(actual));
        workspace.ranges(new Point(478.5, 63.5, -604.5), point);
        assertEquals(expected, new ArrayList<>(workspace.select(geometry, point, apertureBounds)));
    }

    @Test
    void endpointEligibilityUsesStrictIntegerEdgeComparisons() {
        var geometry = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        for (int quadrant = 0; quadrant < 4; quadrant++) {
            geometry.add(new WaveMaterialGeometry.DiffractionEdge(287, 69, -445, 1, 2, quadrant, FrequencyMaterialClassifier.STONE));
            geometry.add(new WaveMaterialGeometry.DiffractionEdge(288, 69, -444, 1, 2, quadrant, FrequencyMaterialClassifier.STONE));
            geometry.add(new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, 1, 2, quadrant, FrequencyMaterialClassifier.STONE));
        }
        var workspace = new WaveDiffractionPaths.ReflectedOpen();
        for (var point : List.of(new Point(287.1, 69.5, -444.9), new Point(287.9, 69.1, -444.1), new Point(288, 69.5, -444.9), new Point(287, 69.5, -444.9), new Point(287.1, 69.5, -444), new Point(287.1, 69.5, -445.1), new Point(0, 0, -1), new Point(-0.0, 0, -1), new Point(-0.01, 0, -1))) verifyEligibility(workspace.reset(), geometry, point, false);
    }

    @Test
    void denseEligibilityRefreshesAtBoundariesAndGeometryChanges() {
        var first = edges(14000, 773);
        var second = edges(14000, 774);
        var workspace = new WaveDiffractionPairs.Workspace();
        var from = new Point(287.1, 69.5, -444.9);
        for (var geometry : List.of(first, second, first)) for (var point : List.of(from, new Point(287.8, 69.8, -444.2), new Point(287, 69.5, -445), new Point(286.9, 69.5, -445.1), from)) {
            verifyEligibility(workspace.reflectedOpen(true), geometry, point, true);
        }
    }

    @Test
    void sourceAndReceiverRemainIndependentAcrossScratchSearches() {
        var workspace = new WaveDiffractionPairs.Workspace();
        var dense = edges(14000, 773);
        var other = edges(1000, 774);
        var point = new Point(287.1, 69.5, -444.9);
        var receiver = workspace.reflectedOpen(false);
        verifyEligibility(receiver, dense, point, true);
        var expected = new ArrayList<>(receiver);
        verifyEligibility(workspace.reflectedOpen(true), dense, point, true);
        verifyEligibility(workspace.reflectedOpen(true), other, point, false);
        verifyEligibility(workspace.reflectedOpen(true), dense, new Point(287.8, 69.8, -444.2), true);
        assertEquals(expected, new ArrayList<>(receiver));
    }

    private static FrequencyMotionSnapshot motion(Point point, double x, double z) {
        return new FrequencyMotionSnapshot(point.x(), point.y(), point.z(), x, 0, z);
    }

    private static void verify(Selection cached, Selection fresh, WaveDiffractionPairs.Workspace a, WaveDiffractionPairs.Workspace b) {
        assertEquals(fresh.paths(), cached.paths());
        assertEquals(b.supported, a.supported);
        assertEquals(b.validated, a.validated);
        assertEquals(b.offered, a.offered);
        assertEquals(b.motionRejected, a.motionRejected);
        assertEquals(b.materialRejected, a.materialRejected);
    }

    @Test
    void cachedCoupledSearchPreservesFullArrivalsDuringMovementAndGeometryReplacement() {
        var cache = new WaveDiffractionPairs.Workspace();
        var a = new Selection();
        var b = new Selection();
        var fixed = new Point(478.5, 63.5, -604.5);
        int selected = 0;
        for (var pairs : List.of(new WaveDiffractionPairs(edges(14000, 773)), new WaveDiffractionPairs(edges(14000, 774)))) {
            for (int i = 0; i < 8; i++) {
                var to = new Point(287.1 + i * 0.31, 69.5, -444.9 + i * 0.15);
                boolean reverse = i >= 4;
                var source = reverse ? to : fixed;
                var receiver = reverse ? fixed : to;
                var tx = motion(source, reverse ? 1.7 : 0, reverse ? 0.8 : 0);
                var rx = motion(receiver, reverse ? 0 : 1.7, reverse ? 0 : 0.8);
                WaveDiffractionPaths.AirLeg legs = (p, q, distance) -> distance * 0.0001;
                var fresh = new WaveDiffractionPairs.Workspace();
                a.reset(8, FREQUENCY);
                b.reset(8, FREQUENCY);
                cache.resetProfile();
                pairs.visitCoupledPathsInFrame(source, receiver, source, receiver, null, cache, FREQUENCY, SPEED, 1, 0.31, a, legs, tx, rx, ignored -> true);
                pairs.visitCoupledPathsInFrame(source, receiver, source, receiver, null, fresh, FREQUENCY, SPEED, 1, 0.31, b, legs, tx, rx, ignored -> true);
                verify(a, b, cache, fresh);
                selected += a.paths().size();
            }
        }
        assertTrue(selected > 0);
    }

    @Test
    void cachedReflectedSearchPreservesFullArrivalsAcrossCellsAndSurfaceChanges() {
        var geometry = edges(14000, 773);
        var cache = new WaveDiffractionPairs.Workspace();
        var a = new Selection();
        var b = new Selection();
        var fixed = new Point(478.5, 63.5, -604.5);
        var random = new Random(122);
        var x = new Point(1, 0, 0);
        var y = new Point(0, 1, 0);
        var z = new Point(0, 0, 1);
        int selected = 0;
        for (int revision = 0; revision < 2; revision++) {
            var surfaces = new ArrayList<WavePathSolver.Surface>();
            for (int i = 0; i < 100; i++) {
                int axis = i % 3;
                surfaces.add(new WavePathSolver.Surface(new Point(278 + random.nextInt(212), 58 + random.nextInt(18), -615 + random.nextInt(180)), axis == 0 ? x : axis == 1 ? y : z, axis == 0 ? y : x, axis == 2 ? y : z, 25 + random.nextInt(40), 25 + random.nextInt(40), 0.8));
            }
            var prepared = WavePathSolver.prepareSurfaces(surfaces);
            for (int i = 0; i < 8; i++) {
                var receiver = new Point(287.1 + i * 0.31, 69.5, -444.9 + i * 0.15);
                var tx = motion(fixed, 0, 0);
                var rx = motion(receiver, 1.7, 0.8);
                var fresh = new WaveDiffractionPairs.Workspace();
                WaveDiffractionPaths.AirLeg legs = (p, q, distance) -> distance * 0.0001;
                WaveDiffractionPaths.ReflectorMotion motion = (index, point) -> motion(point, 0, 0);
                a.reset(8, FREQUENCY);
                b.reset(8, FREQUENCY);
                cache.resetProfile();
                WaveDiffractionPaths.visitReflected(geometry, prepared, fixed, receiver, FREQUENCY, SPEED, 1, 0.31, legs, a, cache, null, tx, rx, ignored -> true, motion);
                WaveDiffractionPaths.visitReflected(geometry, prepared, fixed, receiver, FREQUENCY, SPEED, 1, 0.31, legs, b, fresh, null, tx, rx, ignored -> true, motion);
                verify(a, b, cache, fresh);
                selected += a.paths().size();
            }
        }
        assertTrue(selected > 0);
    }
}
