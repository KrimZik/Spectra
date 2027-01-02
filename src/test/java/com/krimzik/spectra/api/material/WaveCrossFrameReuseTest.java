package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.material.WaveDiffractionPairs.FramedEdges;
import com.krimzik.spectra.api.material.WaveMaterialGeometry.DiffractionEdge;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WaveCrossFrameReuseTest {
    private static final double FREQUENCY = 915000000.0, SPEED = 299792458.0;
    private static final Point SOURCE = new Point(0, 0, 0), RECEIVER = new Point(100, 100, 0);

    private record Arrival(Point first, Point second, double frequency, double amplitude, double delay, double phase) {}

    private static final class Selection extends WaveArrivalSelection {
        final List<Arrival> arrivals = new ArrayList<>();

        @Override
        void acceptPair(double frequency, double amplitude, double delay, double phase, Point first, Point second, WaveDiffractionPaths.Frame frame) {
            arrivals.add(new Arrival(first, second, frequency, amplitude, delay, phase));
            super.acceptPair(frequency, amplitude, delay, phase, first, second, frame);
        }
    }

    private static FramedEdges world(int count) {
        var edges = new ArrayList<DiffractionEdge>();
        for (int i = 0; i < count; i++) edges.add(new DiffractionEdge(-200 - i, -20, -32, 2, 64, i & 3, FrequencyMaterialClassifier.STONE));
        edges.add(new DiffractionEdge(30, 31, -32, 2, 64, 1, FrequencyMaterialClassifier.STONE));
        return new WaveDiffractionPairs(edges).worldFrame();
    }

    private static FramedEdges structure(int offset) {
        int shift = 20000000;
        var edge = new DiffractionEdge(shift + 65, 66, -32, 2, 64, 1, FrequencyMaterialClassifier.STONE);
        var frame = new WaveDiffractionPaths.Frame() {
            public Point worldPoint(Point point) { return new Point(point.x() - shift + offset, point.y(), point.z()); }
            public Point velocityAt(Point point) { return new Point(1, 0, 0); }
        };
        return new FramedEdges(new WaveDiffractionPairs(List.of(edge)), frame, point -> new Point(point.x() + shift - offset, point.y(), point.z()));
    }

    private static List<Arrival> solve(WaveDiffractionPairs.Workspace workspace, FramedEdges world, FramedEdges structure, Point source, Point receiver, boolean reverse, boolean moving, boolean blocked) {
        var selection = new Selection();
        selection.reset(8, FREQUENCY);
        workspace.resetProfile();
        var from = reverse ? receiver : source;
        var to = reverse ? source : receiver;
        var tx = moving ? new FrequencyMotionSnapshot(from.x(), from.y(), from.z(), 3, 0, 1) : null;
        var rx = moving ? new FrequencyMotionSnapshot(to.x(), to.y(), to.z(), -2, 1, 0) : null;
        WaveDiffractionPairs.visitCrossFrame(reverse ? structure : world, reverse ? world : structure, from, to, workspace, FREQUENCY, SPEED, 1.0, 0.31, selection, (a, b, distance) -> blocked ? Double.NaN : 0.0, tx, rx, hz -> true);
        return selection.arrivals;
    }

    @Test
    void compactSearchRetainsExactGeometryAndSpectralResultsInBothDirections() {
        var workspace = new WaveDiffractionPairs.Workspace();
        var small = world(0);
        var dense = world(5767);
        var ship = structure(0);
        for (boolean reverse : new boolean[]{false, true}) for (boolean moving : new boolean[]{false, true}) {
            var expected = solve(new WaveDiffractionPairs.Workspace(), small, ship, SOURCE, RECEIVER, reverse, moving, false);
            assertEquals(1, expected.size());
            assertEquals(expected, solve(workspace, dense, ship, SOURCE, RECEIVER, reverse, moving, false));
            assertTrue(solve(workspace, dense, ship, SOURCE, RECEIVER, reverse, moving, true).isEmpty());
            assertEquals(expected, solve(workspace, dense, ship, SOURCE, RECEIVER, reverse, moving, false));
        }
    }

    @Test
    void changingEitherEndpointOrFrameRefreshesEligibility() {
        var workspace = new WaveDiffractionPairs.Workspace();
        var dense = world(1024);
        var ship = structure(0);
        var displaced = structure(500);
        for (boolean reverse : new boolean[]{false, true}) {
            var expected = solve(workspace, dense, ship, SOURCE, RECEIVER, reverse, false, false);
            assertEquals(1, expected.size());
            assertTrue(solve(workspace, dense, ship, SOURCE, new Point(100, -100, 0), reverse, false, false).isEmpty());
            assertEquals(expected, solve(workspace, dense, ship, SOURCE, RECEIVER, reverse, false, false));
            assertTrue(solve(workspace, dense, ship, new Point(-100, 100, 0), RECEIVER, reverse, false, false).isEmpty());
            assertEquals(expected, solve(workspace, dense, ship, SOURCE, RECEIVER, reverse, false, false));
            assertTrue(solve(workspace, dense, displaced, SOURCE, RECEIVER, reverse, false, false).isEmpty());
            assertEquals(expected, solve(workspace, dense, ship, SOURCE, RECEIVER, reverse, false, false));
        }
    }
}
