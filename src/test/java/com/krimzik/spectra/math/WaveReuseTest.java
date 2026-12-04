package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WaveReuseTest {
    private static WavePathGeometry.Point p(double x, double y, double z) { return new WavePathGeometry.Point(x, y, z); }

    @Test
    void visitsSameFilteredPathsWithoutCombining() {
        var tx = p(1.5, 1.5, 1.5);
        var rx = p(2.5, 2.5, 2.5);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(p(0, 2, 2), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 10, 10, 0.8), new WavePathSolver.Surface(p(4, 2, 2), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 10, 10, -0.9)));
        record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}
        for (int depth = 1; depth <= 3; depth++) for (int cap = 1; cap <= 8; cap++) {
            var combined = new ArrayList<Arrival>();
            var visited = new ArrayList<Arrival>();
            for (boolean combine : new boolean[]{true, false}) {
                var output = combine ? combined : visited;
                var consumer = new WavePathSolver.PathArrivalConsumer() {
                    @Override public boolean include(List<WavePathSolver.Bounce> bounces) { return bounces.getFirst().surfaceIndex() != 0; }
                    @Override public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double offset) {
                        output.add(new Arrival(List.copyOf(bounces), amplitude, delay, offset));
                    }
                };
                if (combine) WavePathSolver.evaluatePreparedWithBounces(tx, rx, 915e6, 299792458, 1, 0.2, cap, depth, surfaces, (a, b) -> 0.99, 0.5, 0.01, consumer);
                else WavePathSolver.visitPreparedWithBounces(tx, rx, 915e6, 299792458, 1, 0.2, cap, depth, surfaces, (a, b) -> 0.99, 0.5, 0.01, consumer);
            }
            assertEquals(combined, visited);
        }
    }

    @Test
    void retainedCandidateCarriesItsOwnTagThroughReordering() {
        var tx = p(1.5, 1.5, 1.5);
        var rx = p(2.5, 2.5, 2.5);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(p(0, 2, 2), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 10, 10, 0.8), new WavePathSolver.Surface(p(4, 2, 2), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 10, 10, -0.9)));
        var tags = new ArrayList<Double>();
        WavePathSolver.visitPreparedWithBounces(tx, rx, 915e6, 299792458, 1, 0.2, 5, 3, surfaces, (a, b) -> 1.0, 0, 0, new WavePathSolver.PathArrivalConsumer() {
            private double tag(List<WavePathSolver.Bounce> bounces) {
                double result = 1;
                for (var bounce : bounces) result = 3 * result + bounce.surfaceIndex();
                return result;
            }
            @Override public double includeTag(List<WavePathSolver.Bounce> bounces) { return tag(bounces); }
            @Override public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double offset) { throw new AssertionError("Unexpected untagged arrival"); }
            @Override public void acceptTagged(List<WavePathSolver.Bounce> bounces, double tag, double amplitude, double delay, double offset) {
                assertEquals(tag(bounces), tag, 0.0);
                tags.add(tag);
            }
        });
        assertEquals(4, tags.size());
    }

    @Test
    void losslessSegmentsRequireCertifiedInteriorAndKnownFace() {
        var a = p(1.5, 1.5, 1.5);
        var b = p(2.5, 2.5, 2.5);
        var face = p(4, 2.25, 2.25);
        var region = WaveLosslessRegion.expand(new WavePathGeometry.Point[]{a}, new WavePathGeometry.Point[]{b}, (x, y, z) -> x >= 0 && x < 4 && y >= 0 && y < 4 && z >= 0 && z < 4 ? 0 : 1);
        assertTrue(region.containsSegment(a, b));
        assertTrue(region.containsSegment(a, face));
        assertTrue(region.containsSegment(face, a));
        assertTrue(!region.containsSegment(p(0, 2.25, 2.25), face));
        assertTrue(!region.containsSegment(a, p(4, 4, 2.25)));
        assertTrue(!region.containsSegment(a, p(4.01, 2.25, 2.25)));
        var missing = WaveLosslessRegion.expand(new WavePathGeometry.Point[]{a}, new WavePathGeometry.Point[]{b}, (x, y, z) -> x >= 0 && x < 4 && y >= 0 && y < 4 && z >= 0 && z < 4 ? 0 : -1);
        assertTrue(!missing.containsSegment(a, face));
        assertTrue(!missing.containsSegment(face, a));
    }
}