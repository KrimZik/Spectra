package com.krimzik.spectra.math;

import org.jetbrains.annotations.ApiStatus;

import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

@ApiStatus.Internal
public final class WavePathBatchExecution {
    private static final int TILE_ROWS = 16;
    private static final int REGION_SIZE = 128;

    public record Source(WavePathGeometry.Point position, double frequencyHz, double propagationSpeed, double amplitude, double phaseRadians) {}

    @FunctionalInterface
    public interface ResultSink {
        void accept(int sourceIndex, int receiverIndex, double real, double imaginary, double power, int paths);
    }

    private WavePathBatchExecution() {}

    public static List<Callable<Void>> tasks(WavePathSolver.PreparedSurfaces surfaces, Source[] sources, WavePathGeometry.Point[] receivers, int maxPaths, int workers, Supplier<WavePathSolver.PathTransmission> transmissionFactory, boolean zeroDirectLoss, ResultSink sink) {
        Objects.requireNonNull(surfaces);
        Objects.requireNonNull(transmissionFactory);
        Objects.requireNonNull(sink);
        if (workers < 1 || maxPaths < 1 || maxPaths > 8) throw new IllegalArgumentException("Invalid batch dimensions");
        if (sources.length == 0 || receivers.length == 0) return List.of();
        var inputs = new WavePathSolver.BatchSource[sources.length];

        for (int i = 0; i < inputs.length; i++) {
            var s = sources[i];
            inputs[i] = new WavePathSolver.BatchSource(s.position(), s.frequencyHz(), s.propagationSpeed(), s.amplitude(), s.phaseRadians());
        }

        var points = receivers.clone();
        Integer[] order = new Integer[points.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        boolean shared = maxPaths > 1 && surfaces.planeCount() > 0;
        if (shared) partitionSpatially(points, order, 0, order.length);
        var sorted = new WavePathGeometry.Point[points.length];
        int[] mapping = new int[points.length];
        for (int i = 0; i < points.length; i++) { mapping[i] = order[i]; sorted[i] = points[order[i]]; }
        var geometry = shared ? new WavePathSolver.ReceiverGeometry(surfaces, sorted, REGION_SIZE) : null;
        if (geometry != null) geometry.refresh();
        int tiles = 1 + (inputs.length - 1) / TILE_ROWS;
        int lanes = Math.min(workers, tiles);
        var next = new AtomicInteger();
        List<Callable<Void>> tasks = new ArrayList<>(lanes);

        for (int lane = 0; lane < lanes; lane++) tasks.add(() -> {
            var transmission = Objects.requireNonNull(transmissionFactory.get());
            int rows = Math.min(TILE_ROWS, inputs.length);
            var batch = geometry == null ? null : new WavePathSolver.PreparedBatch(geometry, rows);
            var output = new WavePathSolver.BatchOutput(Math.multiplyExact(rows, sorted.length), true);
            var tile = new WavePathSolver.BatchSource[rows];
            for (int index; (index = next.getAndIncrement()) < tiles;) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                int first = index * TILE_ROWS;
                int count = Math.min(TILE_ROWS, inputs.length - first);
                if (count != tile.length) {
                    tile = new WavePathSolver.BatchSource[count];
                    batch = geometry == null ? null : new WavePathSolver.PreparedBatch(geometry, count);
                    output = new WavePathSolver.BatchOutput(Math.multiplyExact(count, sorted.length), true);
                }

                System.arraycopy(inputs, first, tile, 0, count);
                if (batch != null) batch.refill(tile);
                WavePathSolver.evaluateFusedRows(surfaces, tile, sorted, batch, maxPaths, transmission, zeroDirectLoss, output, true, true, true);

                for (int r = 0; r < count; r++) for (int j = 0; j < sorted.length; j++) {
                    int k = r * sorted.length + j;
                    sink.accept(first + r, mapping[j], output.real[k], output.imaginary[k], output.power[k], output.paths[k]);
                }
            }

            return null;
        });

        return List.copyOf(tasks);
    }

    private static void partitionSpatially(WavePathGeometry.Point[] points, Integer[] order, int from, int to) {
        if (to - from < 2) return;
        double minX = Double.POSITIVE_INFINITY, minY = minX, minZ = minX;
        double maxX = Double.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
        for (int i = from; i < to; i++) {
            var p = points[order[i]];
            minX = Math.min(minX, p.x()); maxX = Math.max(maxX, p.x());
            minY = Math.min(minY, p.y()); maxY = Math.max(maxY, p.y());
            minZ = Math.min(minZ, p.z()); maxZ = Math.max(maxZ, p.z());
        }
        double dx = maxX - minX, dy = maxY - minY, dz = maxZ - minZ;
        int axis = dx >= dy && dx >= dz ? 0 : dy >= dz ? 1 : 2;
        Arrays.sort(order, from, to, Comparator.comparingDouble(i -> {
            var p = points[i];
            return axis == 0 ? p.x() : axis == 1 ? p.y() : p.z();
        }));

        if (to - from <= 8) return;
        int mid = (from + to) >>> 1;
        partitionSpatially(points, order, from, mid);
        partitionSpatially(points, order, mid, to);
    }
}