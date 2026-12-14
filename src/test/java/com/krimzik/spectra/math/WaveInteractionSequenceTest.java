package com.krimzik.spectra.math;

import com.krimzik.spectra.math.WavePathGeometry.Point;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveInteractionSequenceTest {
    private static Point subtract(Point a, Point b) { return new Point(a.x() - b.x(), a.y() - b.y(), a.z() - b.z()); }
    private static Point add(Point a, Point b, double factor) { return new Point(Math.fma(b.x(), factor, a.x()), Math.fma(b.y(), factor, a.y()), Math.fma(b.z(), factor, a.z())); }
    private static Point unit(Point p) {
        double length = Math.hypot(Math.hypot(p.x(), p.y()), p.z());
        return new Point(p.x() / length, p.y() / length, p.z() / length);
    }
    private static Point cross(Point a, Point b) { return new Point(a.y() * b.z() - a.z() * b.y(), a.z() * b.x() - a.x() * b.z(), a.x() * b.y() - a.y() * b.x()); }

    @Test
    void edgeConstraintMatchesSingleEdgeAndFiniteTips() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var source = new Point(3, 4, -1);
        var receiver = new Point(-1, 6, 3);
        var expected = WavePathGeometry.diffractionPoint(source, receiver, 0, 0, 0, 1, 10);
        solver.begin(1);
        solver.setSpeed(0, 1);
        solver.setSpeed(1, 1);
        solver.setDiffractionEdge(0, new Point(0, 0, 0), new Point(0, 10, 0));
        assertTrue(solver.solveInto(source, receiver, path));
        assertEquals(expected.y(), path.y(0), 1.0e-11);
        assertEquals(expected.x(), path.x(0), 1.0e-11);
        assertEquals(expected.z(), path.z(0), 1.0e-11);
        solver.setDiffractionEdge(0, new Point(0, 0, 0), new Point(0, 2, 0));
        assertFalse(solver.solveInto(source, receiver, path));
        assertEquals(0, path.count());
        solver.setDiffractionEdge(0, new Point(0, 0, 0), new Point(0, 10, 0));
        solver.setSpeed(1, 0.5);
        assertFalse(solver.solveInto(source, receiver, path));
        solver.setInterface(0, new Point(1, 0, 0), new Point(1, 0, 0), false);
        assertTrue(solver.solveInto(source, receiver, path));
        assertEquals(1.0, path.x(0), 1.0e-12);
    }

    @Test
    void mixedSequencesPreserveConstructedStationaryPointsAndReciprocity() {
        var random = new Random(19842);
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        int[] types = {0, 2, 1, 2, 0, 2};
        double[] speeds = {1, 0.7, 0.7, 0.7, 0.7, 1, 1};
        for (int trial = 0; trial < 256; trial++) {
            Point[] vertices = new Point[types.length + 2], directions = new Point[types.length + 1], normals = new Point[types.length];
            vertices[0] = new Point(100 + random.nextDouble(), -20 + random.nextDouble(), 300 + random.nextDouble());
            double angle = random.nextDouble();
            double elevation = random.nextDouble() * 0.4 - 0.2;
            double distance = 0, delay = 0;
            for (int i = 0; i < directions.length; i++) {
                if (i > 0) angle += types[i - 1] == 1 ? 0.8 + random.nextDouble() * 0.6 : 0.08 + random.nextDouble() * 0.16;
                directions[i] = unit(new Point(Math.cos(angle), elevation, Math.sin(angle)));
                double length = 1 + random.nextDouble() * 3;
                vertices[i + 1] = add(vertices[i], directions[i], length);
                distance += length;
                delay += length / speeds[i];
            }
            for (int i = 0; i < types.length; i++) {
                Point incoming = directions[i], outgoing = directions[i + 1];
                var gradient = subtract(add(new Point(0, 0, 0), incoming, 1 / speeds[i]), add(new Point(0, 0, 0), outgoing, 1 / speeds[i + 1]));
                normals[i] = types[i] == 2 ? unit(cross(gradient, new Point(0.3 + random.nextDouble(), 1, 0.3 + random.nextDouble()))) : unit(gradient);
            }
            for (boolean reverse : new boolean[]{false, true}) {
                int n = types.length;
                solver.begin(n);
                for (int i = 0; i <= n; i++) solver.setSpeed(i, speeds[reverse ? n - i : i]);
                for (int i = 0; i < n; i++) {
                    int k = reverse ? n - 1 - i : i;
                    var vertex = vertices[k + 1];
                    if (types[k] == 2) solver.setDiffractionEdge(i, add(vertex, normals[k], -2), add(vertex, normals[k], 2));
                    else solver.setInterface(i, vertex, normals[k], types[k] == 1);
                }
                assertTrue(solver.solveInto(reverse ? vertices[n + 1] : vertices[0], reverse ? vertices[0] : vertices[n + 1], path));
                assertEquals(distance, path.distance(), 1.0e-10);
                assertEquals(delay, path.delaySeconds(), 1.0e-10);
                for (int i = 0; i < n; i++) {
                    var vertex = vertices[reverse ? n - i : i + 1];
                    assertEquals(vertex.x(), path.x(i), 1.0e-9);
                    assertEquals(vertex.y(), path.y(i), 1.0e-9);
                    assertEquals(vertex.z(), path.z(i), 1.0e-9);
                }
            }
        }
    }

    @Test
    void edgesAndPlanesCanBeReconfiguredAndBatched() {
        var solver = new WaveMixedPathSolver();
        var source = new Point(2, 1, 0);
        var receiver = new Point(-2, 3, 4);
        var path = new WaveParallelPathSolver.Path();
        solver.begin(2);
        for (int i = 0; i <= 2; i++) solver.setSpeed(i, 1);
        solver.setInterface(0, new Point(0, 0, -2), new Point(0, 0, 1), true);
        solver.setDiffractionEdge(1, new Point(0, -10, 1), new Point(0, 10, 1));
        assertTrue(solver.solveInto(source, receiver, path));
        double expected = path.distance();
        assertTrue(solver.solveCoherentInto(source, receiver, path));
        assertEquals(expected, path.distance(), 1.0e-12);
        var paths = new WaveParallelPathSolver.Path[]{new WaveParallelPathSolver.Path(), new WaveParallelPathSolver.Path()};
        assertEquals(2, solver.solveReceiversInto(source.x(), source.y(), source.z(), new double[]{-2, -2}, new double[]{3, 3}, new double[]{4, 4}, 0, 2, paths));
        assertEquals(expected, paths[0].distance(), 1.0e-12);
        solver.begin(0);
        solver.setSpeed(0, 1);
        assertTrue(solver.solveInto(source, receiver, path));
        assertEquals(source.distanceTo(receiver), path.distance(), 1.0e-12);
    }
}
