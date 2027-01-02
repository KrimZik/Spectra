package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveSingleEndpointReuseTest {
    private record Arrival(double frequency, double amplitude, double delay, double phase) {}

    @Test
    void sharedEndpointMasksPreserveExactLegsAndArrivals() {
        var workspace = new WaveDiffractionPairs.Workspace();
        var random = new Random(971);
        int arrivals = 0;
        for (int size : new int[]{1510, 5946, 1510}) {
            var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
            for (int i = 0; i < size; i++) edges.add(new WaveMaterialGeometry.DiffractionEdge(random.nextInt(41) - 20, random.nextInt(41) - 20, random.nextInt(41) - 20, i % 3, random.nextInt(20) + 1, random.nextInt(4), FrequencyMaterialClassifier.STONE));
            var pairs = new WaveDiffractionPairs(edges);
            for (int i = 0; i < 42; i++) {
                var a = new Point(-10, 10.5, -12.75);
                var b = new Point(10 + i * 0.125, -11 - i * 0.125, i == 0 ? Math.nextDown(12.0) : 12);
                var from = i % 2 == 0 ? a : b;
                var to = i % 2 == 0 ? b : a;
                var reference = new ArrayList<Point>();
                var actual = new ArrayList<Point>();
                var expected = solve(edges, null, workspace, from, to, reference);
                assertEquals(expected, solve(edges, pairs, workspace, from, to, actual));
                assertEquals(reference, actual);
                arrivals += expected.size();
            }
        }
        assertTrue(arrivals > 0);
    }

    private static List<Arrival> solve(List<WaveMaterialGeometry.DiffractionEdge> edges, WaveDiffractionPairs pairs, WaveDiffractionPairs.Workspace workspace, Point from, Point to, List<Point> visited) {
        var selection = new WaveArrivalSelection();
        var tx = new FrequencyMotionSnapshot(from.x(), from.y(), from.z(), 0, 0, 0);
        var rx = new FrequencyMotionSnapshot(to.x(), to.y(), to.z(), 0, 0, 1);
        var result = new ArrayList<Arrival>();
        WaveDiffractionPaths.AirLeg legs = (a, b, length) -> {
            visited.add(a);
            visited.add(b);
            return length * 0.0001;
        };
        selection.reset(4, 915000127);
        if (pairs == null) WaveDiffractionPaths.visitSpectral(edges, from, to, 915000127, 299792458, 1, 0.31, legs, tx, rx, hz -> true, selection);
        else pairs.visitSinglePaths(from, to, workspace, 915000127, 299792458, 1, 0.31, selection, legs, tx, rx, hz -> true);
        selection.forEachSpectral((f, a, d, p) -> result.add(new Arrival(f, a, d, p)));
        return result;
    }
}
