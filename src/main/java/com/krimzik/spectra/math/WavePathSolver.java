package com.krimzik.spectra.math;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Objects;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;

public final class WavePathSolver {
    public record Surface(WavePathGeometry.Point center, WavePathGeometry.Point normal, WavePathGeometry.Point axisU, WavePathGeometry.Point axisV, double halfWidth, double halfHeight, double reflectionCoefficient) {
        public Surface {
            Objects.requireNonNull(center);
            Objects.requireNonNull(normal);
            Objects.requireNonNull(axisU);
            Objects.requireNonNull(axisV);
            if (!(Double.isFinite(halfWidth) && halfWidth > 0.0 && Double.isFinite(halfHeight) && halfHeight > 0.0 && Double.isFinite(reflectionCoefficient) && Math.abs(reflectionCoefficient) <= 1.0)) {
                throw new IllegalArgumentException("Invalid reflection surface");
            }
            double nx = normal.x(), ny = normal.y(), nz = normal.z();
            double ux = axisU.x(), uy = axisU.y(), uz = axisU.z();
            double vx = axisV.x(), vy = axisV.y(), vz = axisV.z();
            double n2 = Math.fma(nx, nx, Math.fma(ny, ny, nz * nz));
            double u2 = Math.fma(ux, ux, Math.fma(uy, uy, uz * uz));
            double v2 = Math.fma(vx, vx, Math.fma(vy, vy, vz * vz));
            if (Math.abs(n2 - 1.0) > 1.0e-6 || Math.abs(u2 - 1.0) > 1.0e-6 || Math.abs(v2 - 1.0) > 1.0e-6 || Math.abs(Math.fma(nx, ux, Math.fma(ny, uy, nz * uz))) > 1.0e-6 || Math.abs(Math.fma(nx, vx, Math.fma(ny, vy, nz * vz))) > 1.0e-6 || Math.abs(Math.fma(ux, vx, Math.fma(uy, vy, uz * vz))) > 1.0e-6) {
                throw new IllegalArgumentException("Reflection surface axes must be orthonormal");
            }
        }
    }

    @FunctionalInterface
    public interface PathTransmission {
        double factor(WavePathGeometry.Point from, WavePathGeometry.Point to);
    }

    public record Result(double amplitude, double phaseRadians, double power, int paths) {}

    private record IndexedSurface(Surface surface, int index) {}

    private record PlaneKey(int axis, double offset) {}

    public static final class PreparedSurfaces {
        private final Plane[] planes;
        private final int surfaceCount;

        private PreparedSurfaces(Plane[] planes, int surfaceCount) {
            this.planes = planes;
            this.surfaceCount = surfaceCount;
        }

        public int surfaceCount() {
            return surfaceCount;
        }

        public int planeCount() {
            return planes.length;
        }
    }

    private static final PreparedSurfaces EMPTY_SURFACES = new PreparedSurfaces(new Plane[0], 0);

    private static final class Plane {
        final Surface reference;
        final int axis;
        final long[] tileKeys;
        final IndexedSurface[] tiles;
        final IndexedSurface[] patches;

        Plane(List<IndexedSurface> faces, int axis) {
            reference = faces.getFirst().surface();
            this.axis = axis;
            TreeMap<Long, IndexedSurface> grid = new TreeMap<>();
            List<IndexedSurface> remaining = new ArrayList<>();
            for (IndexedSurface face : faces) {
                Surface surface = face.surface();
                double u = axis < 0 ? 0.0 : tangentU(axis, surface.center().x(), surface.center().y(), surface.center().z());
                double v = axis < 0 ? 0.0 : tangentV(axis, surface.center().x(), surface.center().y(), surface.center().z());
                if (axis >= 0 && surface.halfWidth() == 0.5 && surface.halfHeight() == 0.5 && cardinalAxis(surface.axisU()) >= 0 && cardinalAxis(surface.axisV()) >= 0 && cardinalAxis(surface.axisU()) != cardinalAxis(surface.axisV()) && cardinalAxis(surface.axisU()) != axis && cardinalAxis(surface.axisV()) != axis && isTileCenter(u) && isTileCenter(v)) {
                    long key = tileKey((int) Math.floor(u), (int) Math.floor(v));
                    grid.merge(key, face, WavePathSolver::stronger);
                } else {
                    remaining.add(face);
                }
            }
            tileKeys = new long[grid.size()];
            tiles = new IndexedSurface[grid.size()];
            int i = 0;
            for (var entry : grid.entrySet()) {
                tileKeys[i] = entry.getKey();
                tiles[i++] = entry.getValue();
            }
            patches = remaining.toArray(IndexedSurface[]::new);
        }

        private IndexedSurface tile(long u, long v, Profile profile) {
            if (u < Integer.MIN_VALUE || u > Integer.MAX_VALUE || v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) return null;
            if (profile != null) profile.patchTests.increment();
            int index = Arrays.binarySearch(tileKeys, tileKey((int) u, (int) v));
            return index < 0 ? null : tiles[index];
        }

        IndexedSurface faceAt(double x, double y, double z, Profile profile) {
            IndexedSurface best = null;
            if (tiles.length != 0) {
                double u = tangentU(axis, x, y, z), v = tangentV(axis, x, y, z);
                double floorU = Math.floor(u), floorV = Math.floor(v);
                if (floorU >= (double) Integer.MIN_VALUE && floorU <= (double) Integer.MAX_VALUE + 1.0 && floorV >= (double) Integer.MIN_VALUE && floorV <= (double) Integer.MAX_VALUE + 1.0) {
                    long iu = (long) floorU, iv = (long) floorV;
                    best = tile(iu, iv, profile);
                    if (u == floorU) best = stronger(best, tile(iu - 1, iv, profile));
                    if (v == floorV) best = stronger(best, tile(iu, iv - 1, profile));
                    if (u == floorU && v == floorV) best = stronger(best, tile(iu - 1, iv - 1, profile));
                }
            }
            for (IndexedSurface patch : patches) {
                if (profile != null) profile.patchTests.increment();
                Surface surface = patch.surface();
                var center = surface.center();
                double dx = x - center.x(), dy = y - center.y(), dz = z - center.z();
                var u = surface.axisU();
                if (Math.abs(Math.fma(dx, u.x(), Math.fma(dy, u.y(), dz * u.z()))) > surface.halfWidth()) continue;
                var v = surface.axisV();
                if (Math.abs(Math.fma(dx, v.x(), Math.fma(dy, v.y(), dz * v.z()))) > surface.halfHeight()) continue;
                best = stronger(best, patch);
            }
            return best;
        }
    }

    private static IndexedSurface stronger(IndexedSurface a, IndexedSurface b) {
        if (a == null) return b;
        if (b == null) return a;
        double x = Math.abs(a.surface().reflectionCoefficient());
        double y = Math.abs(b.surface().reflectionCoefficient());
        return y > x || (y == x && b.index() < a.index()) ? b : a;
    }

    private static int cardinalAxis(WavePathGeometry.Point point) {
        if (Math.abs(point.x()) == 1.0 && point.y() == 0.0 && point.z() == 0.0) return 0;
        if (Math.abs(point.y()) == 1.0 && point.x() == 0.0 && point.z() == 0.0) return 1;
        if (Math.abs(point.z()) == 1.0 && point.x() == 0.0 && point.y() == 0.0) return 2;
        return -1;
    }

    private static double tangentU(int axis, double x, double y, double z) {
        return axis == 0 ? y : x;
    }

    private static double tangentV(int axis, double x, double y, double z) {
        return axis == 2 ? y : z;
    }

    private static boolean isTileCenter(double coordinate) {
        double floor = Math.floor(coordinate);
        return floor >= Integer.MIN_VALUE && floor <= Integer.MAX_VALUE && coordinate == floor + 0.5;
    }

    private static long tileKey(int u, int v) {
        return ((long) u << 32) | (v & 0xffffffffL);
    }

    public static PreparedSurfaces prepareSurfaces(List<Surface> surfaces) {
        Objects.requireNonNull(surfaces);
        if (surfaces.isEmpty()) return EMPTY_SURFACES;
        Map<PlaneKey, List<IndexedSurface>> grouped = new LinkedHashMap<>();
        List<Plane> planes = new ArrayList<>();
        int index = 0;
        for (Surface surface : surfaces) {
            Objects.requireNonNull(surface);
            IndexedSurface face = new IndexedSurface(surface, index++);
            if (surface.reflectionCoefficient() == 0.0) continue;
            int axis = cardinalAxis(surface.normal());
            if (axis < 0) {
                planes.add(new Plane(List.of(face), -1));
                continue;
            }
            var center = surface.center();
            double offset = axis == 0 ? center.x() : axis == 1 ? center.y() : center.z();
            if (offset == 0.0) offset = 0.0;
            grouped.computeIfAbsent(new PlaneKey(axis, offset), unused -> new ArrayList<>()).add(face);
        }
        for (var entry : grouped.entrySet()) planes.add(new Plane(entry.getValue(), entry.getKey().axis()));
        return new PreparedSurfaces(planes.toArray(Plane[]::new), surfaces.size());
    }

    private static final class CandidateBuffer {
        boolean busy;
        double[] bounceX = new double[16];
        double[] bounceY = new double[16];
        double[] bounceZ = new double[16];
        double[] distances = new double[16];
        double[] coefficients = new double[16];
        double[] scores = new double[16];
        int[] indices = new int[16];

        void ensureCapacity(int needed) {
            if (needed <= scores.length) return;
            int capacity = Math.max(needed, scores.length * 2);
            bounceX = java.util.Arrays.copyOf(bounceX, capacity);
            bounceY = java.util.Arrays.copyOf(bounceY, capacity);
            bounceZ = java.util.Arrays.copyOf(bounceZ, capacity);
            distances = java.util.Arrays.copyOf(distances, capacity);
            coefficients = java.util.Arrays.copyOf(coefficients, capacity);
            scores = java.util.Arrays.copyOf(scores, capacity);
            indices = java.util.Arrays.copyOf(indices, capacity);
        }
    }

    private static final ThreadLocal<CandidateBuffer> CANDIDATES = ThreadLocal.withInitial(CandidateBuffer::new);

    private static final class Profile {
        final int sampleMask;

        Profile(int sampleStride) {
            sampleMask = sampleStride - 1;
        }

        final LongAdder evaluations = new LongAdder();
        final LongAdder sampledEvaluations = new LongAdder();
        final LongAdder directOnly = new LongAdder();
        final LongAdder surfacesAvailable = new LongAdder();
        final LongAdder planesExamined = new LongAdder();
        final LongAdder patchTests = new LongAdder();
        final LongAdder candidatesAccepted = new LongAdder();
        final LongAdder pathsAccepted = new LongAdder();
        final LongAdder rejectedTransmission = new LongAdder();
        final LongAdder candidateNanos = new LongAdder();
        final LongAdder sortNanos = new LongAdder();
        final LongAdder transmissionNanos = new LongAdder();
        final LongAdder combineNanos = new LongAdder();
        final LongAdder totalNanos = new LongAdder();

        String summary() {
            long sampled = sampledEvaluations.sum();
            double scale = sampled == 0 ? 0.0 : 1.0 / sampled / 1_000.0;
            return String.format(Locale.ROOT, "calls=%d sampled=%d directOnly=%d surfacesAvailable=%d planesChecked=%d patchTests=%d candidates=%d reflectedPaths=%d transmissionRejected=%d " + "avgTotalUs=%.3f avgCandidatesUs=%.3f avgSelectionUs=%.3f avgTransmissionUs=%.3f avgCombineUs=%.3f", evaluations.sum(), sampled, directOnly.sum(), surfacesAvailable.sum(), planesExamined.sum(), patchTests.sum(), candidatesAccepted.sum(), pathsAccepted.sum(), rejectedTransmission.sum(), totalNanos.sum() * scale, candidateNanos.sum() * scale, sortNanos.sum() * scale, transmissionNanos.sum() * scale, combineNanos.sum() * scale);
        }
    }

    private static volatile Profile activeProfile;
    private static final ThreadLocal<int[]> PROFILE_COUNTER = ThreadLocal.withInitial(() -> new int[1]);

    public static void beginProfiling() {
        beginProfiling(64);
    }

    public static void beginProfiling(int sampleStride) {
        if (sampleStride < 1 || sampleStride > 1024 || Integer.bitCount(sampleStride) != 1) {
            throw new IllegalArgumentException("Sample stride must be a power of two between 1 and 1024");
        }
        activeProfile = new Profile(sampleStride);
    }

    public static String endProfiling() {
        Profile profile = activeProfile;
        activeProfile = null;
        return profile == null ? "disabled" : profile.summary();
    }

    private WavePathSolver() {}

    public static Result evaluate(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, List<Surface> surfaces, PathTransmission transmission) {
        Objects.requireNonNull(surfaces);
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, maxPaths == 1 || sourceAmplitude == 0.0 ? EMPTY_SURFACES : prepareSurfaces(surfaces), transmission);
    }

    public static Result evaluatePrepared(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission) {
        Objects.requireNonNull(transmitter);
        Objects.requireNonNull(receiver);
        Objects.requireNonNull(surfaces);
        Objects.requireNonNull(transmission);
        if (!(Double.isFinite(frequencyHz) && frequencyHz > 0.0 && Double.isFinite(propagationSpeed) && propagationSpeed > 0.0 && Double.isFinite(sourceAmplitude) && sourceAmplitude >= 0.0 && Double.isFinite(initialPhaseRadians) && maxPaths >= 1 && maxPaths <= 8)) {
            throw new IllegalArgumentException("Invalid wave path parameters");
        }

        Profile profile = activeProfile;
        boolean sample = profile != null && ((PROFILE_COUNTER.get()[0]++ & profile.sampleMask) == 0);
        long totalStarted = sample ? System.nanoTime() : 0L;
        if (profile != null) {
            profile.evaluations.increment();
            if (sample) profile.sampledEvaluations.increment();
        }

        double directDistance = transmitter.distanceTo(receiver);
        WaveMultipathMath.Accumulator accumulator = new WaveMultipathMath.Accumulator();
        long stageStarted = sample ? System.nanoTime() : 0L;
        double directTransmission = transmission.factor(transmitter, receiver);
        if (sample) profile.transmissionNanos.add(System.nanoTime() - stageStarted);
        if (Double.isFinite(directTransmission) && directTransmission >= 0.0 && directTransmission <= 1.0) {
            double directAmplitude = sourceAmplitude * directTransmission / Math.max(1.0, directDistance);
            accumulator.add(directAmplitude, frequencyHz, directDistance / propagationSpeed, initialPhaseRadians);
        }
        if (maxPaths == 1 || surfaces.planes.length == 0 || sourceAmplitude == 0.0) {
            if (profile != null) profile.directOnly.increment();
            WaveMultipathMath.Result result = accumulator.result();
            if (sample) profile.totalNanos.add(System.nanoTime() - totalStarted);
            return new Result(result.amplitude(), result.phaseRadians(), result.power(), result.paths());
        }

        stageStarted = sample ? System.nanoTime() : 0L;
        CandidateBuffer sharedCandidates = CANDIDATES.get();
        CandidateBuffer candidates = sharedCandidates.busy ? new CandidateBuffer() : sharedCandidates;
        candidates.busy = true;
        try {
        candidates.ensureCapacity(surfaces.planes.length);
        int candidateCount = 0;
        double tx = transmitter.x(), ty = transmitter.y(), tz = transmitter.z();
        double rx = receiver.x(), ry = receiver.y(), rz = receiver.z();
        for (Plane plane : surfaces.planes) {
            Surface surface = plane.reference;
            WavePathGeometry.Point center = surface.center();
            WavePathGeometry.Point normal = surface.normal();
            double nx = normal.x(), ny = normal.y(), nz = normal.z();
            double sx = tx - center.x(), sy = ty - center.y(), sz = tz - center.z();
            double sourceSide = Math.fma(sx, nx, Math.fma(sy, ny, sz * nz));
            double receiverSide = Math.fma(rx - center.x(), nx,
                    Math.fma(ry - center.y(), ny, (rz - center.z()) * nz));
            if (sourceSide * receiverSide <= 0.0) {
                continue;
            }
            double denominator = sourceSide + receiverSide;
            if (denominator == 0.0) {
                continue;
            }
            double t = sourceSide / denominator;
            double mirrorX = tx - 2.0 * sourceSide * nx;
            double mirrorY = ty - 2.0 * sourceSide * ny;
            double mirrorZ = tz - 2.0 * sourceSide * nz;
            double bx = Math.fma(rx - mirrorX, t, mirrorX);
            double by = Math.fma(ry - mirrorY, t, mirrorY);
            double bz = Math.fma(rz - mirrorZ, t, mirrorZ);
            IndexedSurface face = plane.faceAt(bx, by, bz, profile);
            if (face == null) continue;
            double coefficient = face.surface().reflectionCoefficient();
            double distance = Math.sqrt(Math.fma(rx - mirrorX, rx - mirrorX, Math.fma(ry - mirrorY, ry - mirrorY, (rz - mirrorZ) * (rz - mirrorZ))));
            if (!(distance > 0.0) || !Double.isFinite(distance)) {
                continue;
            }
            double score = Math.abs(coefficient) / Math.max(1.0, distance);
            candidates.bounceX[candidateCount] = bx;
            candidates.bounceY[candidateCount] = by;
            candidates.bounceZ[candidateCount] = bz;
            candidates.distances[candidateCount] = distance;
            candidates.coefficients[candidateCount] = coefficient;
            candidates.indices[candidateCount] = face.index();
            candidates.scores[candidateCount++] = score;
        }
        if (profile != null) {
            profile.surfacesAvailable.add(surfaces.surfaceCount);
            profile.planesExamined.add(surfaces.planes.length);
            profile.candidatesAccepted.add(candidateCount);
            if (sample) profile.candidateNanos.add(System.nanoTime() - stageStarted);
        }
        int added = 0;
        while (candidateCount > 0 && added < maxPaths - 1) {
            stageStarted = sample ? System.nanoTime() : 0L;
            int bestIndex = 0;
            double bestScore = candidates.scores[0];
            for (int i = 1; i < candidateCount; i++) {
                double score = candidates.scores[i];
                if (score > bestScore || (score == bestScore && candidates.indices[i] < candidates.indices[bestIndex])) {
                    bestScore = score;
                    bestIndex = i;
                }
            }
            WavePathGeometry.Point bounce = new WavePathGeometry.Point(
                    candidates.bounceX[bestIndex], candidates.bounceY[bestIndex], candidates.bounceZ[bestIndex]);
            double distance = candidates.distances[bestIndex];
            double coefficient = candidates.coefficients[bestIndex];
            int remaining = candidateCount - bestIndex - 1;
            if (remaining > 0) {
                System.arraycopy(candidates.bounceX, bestIndex + 1, candidates.bounceX, bestIndex, remaining);
                System.arraycopy(candidates.bounceY, bestIndex + 1, candidates.bounceY, bestIndex, remaining);
                System.arraycopy(candidates.bounceZ, bestIndex + 1, candidates.bounceZ, bestIndex, remaining);
                System.arraycopy(candidates.distances, bestIndex + 1, candidates.distances, bestIndex, remaining);
                System.arraycopy(candidates.coefficients, bestIndex + 1, candidates.coefficients, bestIndex, remaining);
                System.arraycopy(candidates.scores, bestIndex + 1, candidates.scores, bestIndex, remaining);
                System.arraycopy(candidates.indices, bestIndex + 1, candidates.indices, bestIndex, remaining);
            }
            candidateCount--;
            if (sample) profile.sortNanos.add(System.nanoTime() - stageStarted);
            stageStarted = sample ? System.nanoTime() : 0L;
            double first = transmission.factor(transmitter, bounce);
            double second = transmission.factor(bounce, receiver);
            if (sample) profile.transmissionNanos.add(System.nanoTime() - stageStarted);
            if (!(Double.isFinite(first) && first >= 0.0 && first <= 1.0 && Double.isFinite(second) && second >= 0.0 && second <= 1.0)) {
                if (profile != null) profile.rejectedTransmission.increment();
                continue;
            }
            double amplitude = sourceAmplitude * first * second * Math.abs(coefficient) / Math.max(1.0, distance);
            if (amplitude == 0.0) {
                continue;
            }
            double inversion = coefficient < 0.0 ? Math.PI : 0.0;
            stageStarted = sample ? System.nanoTime() : 0L;
            accumulator.add(amplitude, frequencyHz, distance / propagationSpeed, initialPhaseRadians + inversion);
            if (sample) profile.combineNanos.add(System.nanoTime() - stageStarted);
            added++;
        }
        if (profile != null) profile.pathsAccepted.add(added);
        WaveMultipathMath.Result result = accumulator.result();
        if (sample) profile.totalNanos.add(System.nanoTime() - totalStarted);
        return new Result(result.amplitude(), result.phaseRadians(), result.power(), result.paths());
        } finally {
            candidates.busy = false;
        }
    }
}