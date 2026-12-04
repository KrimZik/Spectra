package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class WaveImageReuseTest {
    private static WavePathGeometry.Point p(double x, double y, double z) { return new WavePathGeometry.Point(x, y, z); }

    private static List<WavePathSolver.Surface> surfaces(double top) {
        var faces = new ArrayList<WavePathSolver.Surface>();
        for (int x = -3; x < 3; x++) for (int z = -3; z < 3; z++) {
            if (x == 0 && z == 0) continue;
            faces.add(new WavePathSolver.Surface(p(x + 0.5, 0, z + 0.5), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 0.5, 0.5, 0.8));
            faces.add(new WavePathSolver.Surface(p(x + 0.5, top, z + 0.5), p(0, -1, 0), p(1, 0, 0), p(0, 0, 1), 0.5, 0.5, 0.9));
        }
        return faces;
    }

    private record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}
    private record Evaluation(WavePathSolver.Result result, List<Arrival> arrivals) {}

    private static Evaluation evaluate(WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point tx, WavePathGeometry.Point rx) {
        var arrivals = new ArrayList<Arrival>();
        double distance = tx.distanceTo(rx);
        var result = WavePathSolver.evaluatePreparedWithBounces(tx, rx, 915000127, 299792458, 1, 0.3, 8, 3, surfaces, (a, b) -> 0.98, 1.0 / Math.max(1.0, distance), distance / 299792458, (bounces, amplitude, delay, phase) -> arrivals.add(new Arrival(bounces, amplitude, delay, phase)));
        return new Evaluation(result, List.copyOf(arrivals));
    }

    @Test
    void reusedSourceImagesMatchFreshGeometryAndInvalidateOnSourceOrSceneChange() {
        var original = surfaces(4);
        var changed = surfaces(5);
        var tx = p(-1.2, 2, -0.2);
        var receivers = List.of(p(1.2, 1.5, 0.2), p(0.5, 2.1, 1.0), p(0.0, 1, 0.0), p(-1.5, 3, 1.5));
        var expected = new ArrayList<Evaluation>();
        for (var rx : receivers) expected.add(evaluate(WavePathSolver.prepareSurfaces(original), tx, rx));
        var shared = WavePathSolver.prepareSurfaces(original);
        try (var profile = WavePathSolver.beginSearchProfiling()) {
            for (int i = 0; i < receivers.size(); i++) assertEquals(expected.get(i), evaluate(shared, tx, receivers.get(i)));
            assertTrue(!profile.summary().contains("imageHits=0 "));
        }
        var moved = p(-1.3, 2, -0.2);
        for (var rx : receivers) assertEquals(evaluate(WavePathSolver.prepareSurfaces(original), moved, rx), evaluate(shared, moved, rx));
        var next = WavePathSolver.prepareSurfaces(changed);
        for (var rx : receivers) assertEquals(evaluate(WavePathSolver.prepareSurfaces(changed), moved, rx), evaluate(next, moved, rx));
    }

    @Test
    void denseTilesPreserveHolesAndBoundaryTieBreaking() {
        var faces = new ArrayList<WavePathSolver.Surface>();
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
            if (x == 0 && z == 0) continue;
            faces.add(new WavePathSolver.Surface(p(x + 0.5, 0, z + 0.5), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 0.5, 0.5, x < 0 ? 0.9 : 0.7));
        }
        var prepared = WavePathSolver.prepareSurfaces(faces);
        var hole = evaluate(prepared, p(0.2, 1, 0.2), p(0.8, 1, 0.8));
        assertEquals(1, hole.result().paths());
        var edge = evaluate(prepared, p(-0.4, 1, 0.5), p(0.4, 1, 0.5));
        assertEquals(2, edge.result().paths());
        assertEquals(0.9 / Math.sqrt(4.64) * 0.98 * 0.98, edge.arrivals().get(1).amplitude(), 1.0e-12);
    }
}