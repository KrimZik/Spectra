package com.krimzik.spectra.math;

import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Objects;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;

@ApiStatus.Internal
public final class WavePathSolver {
    public record Surface(WavePathGeometry.Point center, WavePathGeometry.Point normal, WavePathGeometry.Point axisU, WavePathGeometry.Point axisV, double halfWidth, double halfHeight, double reflectionCoefficient, boolean materialInterface) {
        public Surface(WavePathGeometry.Point center, WavePathGeometry.Point normal, WavePathGeometry.Point axisU, WavePathGeometry.Point axisV, double halfWidth, double halfHeight, double reflectionCoefficient) {
            this(center, normal, axisU, axisV, halfWidth, halfHeight, reflectionCoefficient, false);
        }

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

        default double factor(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) {
            return factor(from, to);
        }

        default double reflectedFactor(WavePathGeometry.Point from, double bounceX, double bounceY, double bounceZ, WavePathGeometry.Point to) {
            return reflectedFactor(from, new WavePathGeometry.Point(bounceX, bounceY, bounceZ), to);
        }

        default double reflectedFactor(WavePathGeometry.Point from, double bounceX, double bounceY, double bounceZ, WavePathGeometry.Point to, double firstDistance, double secondDistance) {
            return reflectedFactor(from, bounceX, bounceY, bounceZ, to);
        }

        default double reflectedFactor(WavePathGeometry.Point from, WavePathGeometry.Point bounce, WavePathGeometry.Point to) {
            double first = factor(from, bounce);
            double second = factor(bounce, to);
            if (!validTransmission(first) || !validTransmission(second)) return Double.NaN;
            return first * second;
        }
    }

    public record Result(double amplitude, double phaseRadians, double power, int paths) {}

    @FunctionalInterface
    public interface ArrivalConsumer {
        default boolean include(int surfaceIndex, double x, double y, double z) { return true; }

        void accept(int surfaceIndex, double bounceX, double bounceY, double bounceZ, double amplitude, double delaySeconds, double phaseOffsetRadians);
    }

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
        final double minU, maxU, minV, maxV;
        final double maximumCoefficient;
        final int minimumIndex;

        Plane(List<IndexedSurface> faces, int axis) {
            reference = faces.getFirst().surface();
            this.axis = axis;
            double lowU = Double.POSITIVE_INFINITY, highU = Double.NEGATIVE_INFINITY;
            double lowV = Double.POSITIVE_INFINITY, highV = Double.NEGATIVE_INFINITY;
            boolean bounded = axis >= 0;
            double maximum = 0.0;
            int minimum = Integer.MAX_VALUE;
            TreeMap<Long, IndexedSurface> grid = new TreeMap<>();
            List<IndexedSurface> remaining = new ArrayList<>();
            for (IndexedSurface face : faces) {
                Surface surface = face.surface();
                maximum = Math.max(maximum, Math.abs(surface.reflectionCoefficient()));
                minimum = Math.min(minimum, face.index());
                double u = axis < 0 ? 0.0 : tangentU(axis, surface.center().x(), surface.center().y(), surface.center().z());
                double v = axis < 0 ? 0.0 : tangentV(axis, surface.center().x(), surface.center().y(), surface.center().z());
                int uAxis = cardinalAxis(surface.axisU()), vAxis = cardinalAxis(surface.axisV());
                if (axis < 0 || uAxis < 0 || vAxis < 0 || uAxis == axis || vAxis == axis || uAxis == vAxis) {
                    bounded = false;
                } else {
                    int tangentAxis = axis == 0 ? 1 : 0;
                    double width = uAxis == tangentAxis ? surface.halfWidth() : surface.halfHeight();
                    double height = uAxis == tangentAxis ? surface.halfHeight() : surface.halfWidth();
                    if (Math.abs(u) > 1e8 || Math.abs(v) > 1e8 || width > 1e8 || height > 1e8) bounded = false;
                    lowU = Math.min(lowU, u - width);
                    highU = Math.max(highU, u + width);
                    lowV = Math.min(lowV, v - height);
                    highV = Math.max(highV, v + height);
                }
                if (axis >= 0 && surface.halfWidth() == 0.5 && surface.halfHeight() == 0.5 && cardinalAxis(surface.axisU()) >= 0 && cardinalAxis(surface.axisV()) >= 0 && cardinalAxis(surface.axisU()) != cardinalAxis(surface.axisV()) && cardinalAxis(surface.axisU()) != axis && cardinalAxis(surface.axisV()) != axis && isTileCenter(u) && isTileCenter(v)) {
                    long key = tileKey((int) Math.floor(u), (int) Math.floor(v));
                    grid.merge(key, face, WavePathSolver::stronger);
                } else {
                    remaining.add(face);
                }
            }
            maximumCoefficient = maximum;
            minimumIndex = minimum;
            tileKeys = new long[grid.size()];
            tiles = new IndexedSurface[grid.size()];
            int i = 0;
            for (var entry : grid.entrySet()) {
                tileKeys[i] = entry.getKey();
                tiles[i++] = entry.getValue();
            }
            patches = remaining.toArray(IndexedSurface[]::new);
            minU = bounded ? lowU - 1e-6 : Double.NEGATIVE_INFINITY;
            maxU = bounded ? highU + 1e-6 : Double.POSITIVE_INFINITY;
            minV = bounded ? lowV - 1e-6 : Double.NEGATIVE_INFINITY;
            maxV = bounded ? highV + 1e-6 : Double.POSITIVE_INFINITY;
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

    public static PreparedSurfaces prepareSurfacesWithCoplanarGroups(PreparedSurfaces base, List<? extends List<Surface>> groups) {
        Objects.requireNonNull(base);
        Objects.requireNonNull(groups);
        if (groups.isEmpty()) return base;
        List<Plane> planes = new ArrayList<>(Arrays.asList(base.planes));
        int index = base.surfaceCount;
        for (var group : groups) {
            List<IndexedSurface> faces = new ArrayList<>(group.size());
            for (Surface surface : group) {
                Objects.requireNonNull(surface);
                int faceIndex = index++;
                if (surface.reflectionCoefficient() != 0.0) faces.add(new IndexedSurface(surface, faceIndex));
            }
            if (!faces.isEmpty()) planes.add(new Plane(faces, -1));
        }
        return new PreparedSurfaces(planes.toArray(Plane[]::new), index);
    }

    private static final class CandidateBuffer {
        boolean busy;
        double[] bounceX = new double[16];
        double[] bounceY = new double[16];
        double[] bounceZ = new double[16];
        double[] distances = new double[16];
        double[] bounceFractions = new double[16];
        double[] coefficients = new double[16];
        double[] scores = new double[16];
        int[] indices = new int[16];
        int[] unresolvedPlanes = new int[16];

        void ensureCapacity(int needed) {
            if (needed <= scores.length) return;
            int capacity = Math.max(needed, scores.length * 2);
            bounceX = java.util.Arrays.copyOf(bounceX, capacity);
            bounceY = java.util.Arrays.copyOf(bounceY, capacity);
            bounceZ = java.util.Arrays.copyOf(bounceZ, capacity);
            distances = java.util.Arrays.copyOf(distances, capacity);
            bounceFractions = java.util.Arrays.copyOf(bounceFractions, capacity);
            coefficients = java.util.Arrays.copyOf(coefficients, capacity);
            scores = java.util.Arrays.copyOf(scores, capacity);
            indices = java.util.Arrays.copyOf(indices, capacity);
            unresolvedPlanes = java.util.Arrays.copyOf(unresolvedPlanes, capacity);
        }
    }

    private static final ThreadLocal<CandidateBuffer> CANDIDATES = ThreadLocal.withInitial(CandidateBuffer::new);

    private static final class Profile {
        final int sampleMask;

        Profile(int sampleStride) {
            sampleMask = sampleStride - 1;
        }

        final LongAdder fusedDirectSamples = new LongAdder();
        final LongAdder fusedDirectNanos = new LongAdder();
        final LongAdder fusedDirectOnly = new LongAdder();
        final LongAdder regionSamples = new LongAdder();
        final LongAdder regionNanos = new LongAdder();
        final LongAdder evaluations = new LongAdder();
        final LongAdder sampledEvaluations = new LongAdder();
        final LongAdder directOnly = new LongAdder();
        final LongAdder surfacesAvailable = new LongAdder();
        final LongAdder planesExamined = new LongAdder();
        final LongAdder planesSkipped = new LongAdder();
        final LongAdder patchTests = new LongAdder();
        final LongAdder certifiedFaceHits = new LongAdder();
        final LongAdder boundCandidates = new LongAdder();
        final LongAdder resolvedCandidates = new LongAdder();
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
            return String.format(Locale.ROOT,
                    "calls=%d sampled=%d directOnly=%d surfacesAvailable=%d planesChecked=%d planesSkipped=%d patchTests=%d certifiedFaceHits=%d boundCandidates=%d resolvedCandidates=%d candidates=%d reflectedPaths=%d transmissionRejected=%d " + "avgTotalUs=%.3f avgCandidatesUs=%.3f avgSelectionUs=%.3f avgTransmissionUs=%.3f avgCombineUs=%.3f fusedDirectSamples=%d avgFusedDirectUs=%.3f fusedDirectOnly=%d regionSamples=%d avgRegionSelectionUs=%.3f",
                    evaluations.sum(), sampled, directOnly.sum(), surfacesAvailable.sum(), planesExamined.sum(), planesSkipped.sum(), patchTests.sum(), certifiedFaceHits.sum(), boundCandidates.sum(), resolvedCandidates.sum(), candidatesAccepted.sum(),
                    pathsAccepted.sum(), rejectedTransmission.sum(), totalNanos.sum() * scale,
                    candidateNanos.sum() * scale, sortNanos.sum() * scale,
                    transmissionNanos.sum() * scale, combineNanos.sum() * scale,
                    fusedDirectSamples.sum(), fusedDirectSamples.sum() == 0 ? 0.0 : fusedDirectNanos.sum() / (1000.0 * fusedDirectSamples.sum()),
                    fusedDirectOnly.sum(),
                    regionSamples.sum(), regionSamples.sum() == 0 ? 0.0 : regionNanos.sum() / (1000.0 * regionSamples.sum()));
        }
    }

    private static volatile Profile activeProfile;
    private static final ThreadLocal<int[]> PROFILE_COUNTER = ThreadLocal.withInitial(() -> new int[3]);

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

    private static boolean validTransmission(double value) {
        return Double.isFinite(value) && value >= 0.0 && value <= 1.0;
    }

    public static Result evaluate(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, List<Surface> surfaces, PathTransmission transmission) {
        Objects.requireNonNull(surfaces);
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude,
                initialPhaseRadians, maxPaths, maxPaths == 1 || sourceAmplitude == 0.0 ? EMPTY_SURFACES : prepareSurfaces(surfaces), transmission);
    }

    public static Result evaluatePrepared(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission) {
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude,
                initialPhaseRadians, maxPaths, surfaces, transmission, false, Double.NaN, 0.0);
    }

    public static Result evaluatePreparedWithDirectArrival(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission, double directAmplitude, double directDelaySeconds) {
        return evaluatePreparedWithDirectArrival(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, surfaces, transmission, directAmplitude, directDelaySeconds, null);
    }

    public static Result evaluatePreparedWithDirectArrival(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission, double directAmplitude, double directDelaySeconds, ArrivalConsumer arrivals) {
        if ((!Double.isNaN(directAmplitude) && (!Double.isFinite(directAmplitude) || directAmplitude < 0.0)) || !Double.isFinite(directDelaySeconds) || directDelaySeconds < 0.0) {
            throw new IllegalArgumentException("Invalid direct arrival");
        }
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, surfaces, transmission, true, directAmplitude, directDelaySeconds, null, 0, 0, null, 0, null, null, false, Double.NEGATIVE_INFINITY, arrivals);
    }

    record BatchSource(WavePathGeometry.Point position, double frequencyHz, double propagationSpeed, double amplitude, double phaseRadians) {
        BatchSource {
            Objects.requireNonNull(position);
            if (!(Double.isFinite(frequencyHz) && frequencyHz > 0.0 && Double.isFinite(propagationSpeed) && propagationSpeed > 0.0 && Double.isFinite(amplitude) && amplitude >= 0.0 && Double.isFinite(phaseRadians))) {
                throw new IllegalArgumentException("Invalid wave source");
            }
        }
    }

    static final class ReceiverGeometry {
        final PreparedSurfaces surfaces;
        final WavePathGeometry.Point[] receivers;
        final double[] sides, sideMin, sideMax, bounds;
        final int regionCount, regionSize;

        ReceiverGeometry(PreparedSurfaces surfaces, WavePathGeometry.Point[] receivers) {
            this(surfaces, receivers, PreparedBatch.REGION_SIZE);
        }

        ReceiverGeometry(PreparedSurfaces surfaces, WavePathGeometry.Point[] receivers, int regionSize) {
            if (regionSize < 1 || regionSize > 1024) throw new IllegalArgumentException("Invalid region size");
            this.regionSize = regionSize;
            this.surfaces = Objects.requireNonNull(surfaces);
            this.receivers = receivers.clone();
            int planes = surfaces.planes.length;
            regionCount = (receivers.length + regionSize - 1) / regionSize;
            sides = new double[Math.multiplyExact(receivers.length, planes)];
            sideMin = new double[Math.multiplyExact(regionCount, planes)];
            sideMax = new double[sideMin.length];
            bounds = new double[Math.multiplyExact(regionCount, 6)];
        }

        void refresh() {
            int planes = surfaces.planes.length;
            Arrays.fill(sideMin, Double.POSITIVE_INFINITY);
            Arrays.fill(sideMax, Double.NEGATIVE_INFINITY);
            for (int region = 0; region < regionCount; region++) {
                int first = region * regionSize;
                int end = Math.min(first + regionSize, receivers.length);
                double minX = Double.POSITIVE_INFINITY, minY = minX, minZ = minX;
                double maxX = Double.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
                int offset = region * planes;
                for (int j = first; j < end; j++) {
                    var point = Objects.requireNonNull(receivers[j]);
                    minX = Math.min(minX, point.x()); maxX = Math.max(maxX, point.x());
                    minY = Math.min(minY, point.y()); maxY = Math.max(maxY, point.y());
                    minZ = Math.min(minZ, point.z()); maxZ = Math.max(maxZ, point.z());
                    for (int p = 0; p < planes; p++) {
                        Surface surface = surfaces.planes[p].reference;
                        var center = surface.center();
                        var normal = surface.normal();
                        double side = Math.fma(point.x() - center.x(), normal.x(), Math.fma(point.y() - center.y(), normal.y(), (point.z() - center.z()) * normal.z()));
                        sides[j * planes + p] = side;
                        sideMin[offset + p] = Math.min(sideMin[offset + p], side);
                        sideMax[offset + p] = Math.max(sideMax[offset + p], side);
                    }
                }
                int b = region * 6;
                bounds[b] = minX; bounds[b + 1] = minY; bounds[b + 2] = minZ;
                bounds[b + 3] = maxX; bounds[b + 4] = maxY; bounds[b + 5] = maxZ;
            }
        }

        long bytes() { return 8L * (receivers.length + sides.length + sideMin.length + sideMax.length + bounds.length); }
    }

    static final class PreparedBatch {
        final PreparedSurfaces surfaces;
        final BatchSource[] sources;
        final WavePathGeometry.Point[] receivers;
        final double[] sourceSides, mirrorX, mirrorY, mirrorZ, receiverSides;
        private static final int REGION_SIZE = 32;
        final int regionCount, regionSize;
        final int[][] regionPlanes;
        final long possiblePlaneChecks;
        long indexedPlaneChecks, regionIndexBytes;
        private final ReceiverGeometry shared;
        private final int[] scratch;
        private DominanceScratch dominance;
        private IndexedSurface[] regionalFaces;
        private boolean regionalFacesActive;
        private boolean smallCandidateSpecialization;
        long dominancePairs, dominanceRetries, dominanceSavedChecks;

        private PreparedBatch(PreparedSurfaces surfaces, BatchSource[] sources, WavePathGeometry.Point[] receivers, boolean filterRegions) {
            this.surfaces = Objects.requireNonNull(surfaces);
            regionSize = REGION_SIZE;
            shared = null;
            scratch = null;
            this.sources = sources.clone();
            this.receivers = receivers.clone();
            int planes = surfaces.planes.length;
            int sourceCount = Math.multiplyExact(sources.length, planes);
            sourceSides = new double[sourceCount];
            mirrorX = new double[sourceCount];
            mirrorY = new double[sourceCount];
            mirrorZ = new double[sourceCount];
            receiverSides = new double[Math.multiplyExact(receivers.length, planes)];
            for (int i = 0; i < this.sources.length; i++) {
                var point = this.sources[i].position();
                for (int j = 0; j < planes; j++) {
                    Surface surface = surfaces.planes[j].reference;
                    var center = surface.center();
                    var normal = surface.normal();
                    int slot = i * planes + j;
                    double side = Math.fma(point.x() - center.x(), normal.x(), Math.fma(point.y() - center.y(), normal.y(), (point.z() - center.z()) * normal.z()));
                    sourceSides[slot] = side;
                    mirrorX[slot] = point.x() - 2.0 * side * normal.x();
                    mirrorY[slot] = point.y() - 2.0 * side * normal.y();
                    mirrorZ[slot] = point.z() - 2.0 * side * normal.z();
                }
            }
            for (int i = 0; i < this.receivers.length; i++) {
                var point = Objects.requireNonNull(this.receivers[i]);
                for (int j = 0; j < planes; j++) {
                    Surface surface = surfaces.planes[j].reference;
                    var center = surface.center();
                    var normal = surface.normal();
                    receiverSides[i * planes + j] = Math.fma(point.x() - center.x(), normal.x(), Math.fma(point.y() - center.y(), normal.y(), (point.z() - center.z()) * normal.z()));
                }
            }
            regionCount = (this.receivers.length + regionSize - 1) / regionSize;
            possiblePlaneChecks = (long) this.sources.length * this.receivers.length * planes;
            long entries = (long) regionCount * this.sources.length;
            if (!filterRegions || planes == 0 || entries == 0 || entries > 1_000_000L || entries * planes > 4_000_000L) {
                regionPlanes = null;
                indexedPlaneChecks = possiblePlaneChecks;
                regionIndexBytes = 0;
            } else {
                regionPlanes = new int[(int) entries][];
                int[] scratch = new int[planes];
                double[] sideMin = new double[planes], sideMax = new double[planes];
                long checks = 0, bytes = 8L * entries;
                for (int region = 0; region < regionCount; region++) {
                    int first = region * regionSize, end = Math.min(first + regionSize, this.receivers.length);
                    double minX = Double.POSITIVE_INFINITY, minY = minX, minZ = minX;
                    double maxX = Double.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
                    Arrays.fill(sideMin, Double.POSITIVE_INFINITY);
                    Arrays.fill(sideMax, Double.NEGATIVE_INFINITY);
                    for (int j = first; j < end; j++) {
                        var r = this.receivers[j];
                        minX = Math.min(minX, r.x()); maxX = Math.max(maxX, r.x());
                        minY = Math.min(minY, r.y()); maxY = Math.max(maxY, r.y());
                        minZ = Math.min(minZ, r.z()); maxZ = Math.max(maxZ, r.z());
                        for (int p = 0; p < planes; p++) {
                            double side = receiverSides[j * planes + p];
                            sideMin[p] = Math.min(sideMin[p], side);
                            sideMax[p] = Math.max(sideMax[p], side);
                        }
                    }
                    for (int i = 0; i < this.sources.length; i++) {
                        int count = 0;
                        for (int p = 0; p < planes; p++) {
                            int slot = i * planes + p;
                            if (couldReach(surfaces.planes[p], sourceSides[slot], sideMin[p], sideMax[p],
                                    mirrorX[slot], mirrorY[slot], mirrorZ[slot], minX, minY, minZ, maxX, maxY, maxZ)) scratch[count++] = p;
                        }
                        checks += (long) count * (end - first);
                        if (count != planes) {
                            regionPlanes[i * regionCount + region] = Arrays.copyOf(scratch, count);
                            bytes += 16L + 4L * count;
                        }
                    }
                }
                indexedPlaneChecks = checks;
                regionIndexBytes = bytes;
            }
        }

        PreparedBatch(ReceiverGeometry geometry, int sourceRows) {
            shared = Objects.requireNonNull(geometry);
            surfaces = geometry.surfaces;
            receivers = geometry.receivers;
            receiverSides = geometry.sides;
            sources = new BatchSource[sourceRows];
            int planes = surfaces.planes.length;
            int size = Math.multiplyExact(sourceRows, planes);
            sourceSides = new double[size];
            mirrorX = new double[size];
            mirrorY = new double[size];
            mirrorZ = new double[size];
            regionSize = geometry.regionSize;
            regionCount = geometry.regionCount;
            possiblePlaneChecks = (long) sourceRows * receivers.length * planes;
            long entries = (long) regionCount * sourceRows;
            regionPlanes = planes == 0 || entries == 0 || entries > 1_000_000L || entries * planes > 4_000_000L ? null : new int[(int) entries][];
            scratch = regionPlanes == null ? null : new int[planes];
        }

        void refill(BatchSource[] next) {
            if (shared == null || next.length != sources.length) throw new IllegalArgumentException("Invalid reusable batch");
            System.arraycopy(next, 0, sources, 0, next.length);
            int planes = surfaces.planes.length;
            for (int i = 0; i < sources.length; i++) {
                var point = sources[i].position();
                for (int p = 0; p < planes; p++) {
                    Surface surface = surfaces.planes[p].reference;
                    var center = surface.center();
                    var normal = surface.normal();
                    int slot = i * planes + p;
                    double side = Math.fma(point.x() - center.x(), normal.x(), Math.fma(point.y() - center.y(), normal.y(), (point.z() - center.z()) * normal.z()));
                    sourceSides[slot] = side;
                    mirrorX[slot] = point.x() - 2.0 * side * normal.x();
                    mirrorY[slot] = point.y() - 2.0 * side * normal.y();
                    mirrorZ[slot] = point.z() - 2.0 * side * normal.z();
                }
            }
            if (regionPlanes == null) {
                indexedPlaneChecks = possiblePlaneChecks;
                regionIndexBytes = 0;
                return;
            }
            long checks = 0, bytes = 8L * regionPlanes.length;
            for (int region = 0; region < regionCount; region++) {
                int first = region * regionSize, end = Math.min(first + regionSize, receivers.length);
                int sideOffset = region * planes, b = region * 6;
                for (int i = 0; i < sources.length; i++) {
                    int count = 0;
                    for (int p = 0; p < planes; p++) {
                        int slot = i * planes + p;
                        if (couldReach(surfaces.planes[p], sourceSides[slot], shared.sideMin[sideOffset + p], shared.sideMax[sideOffset + p], mirrorX[slot], mirrorY[slot], mirrorZ[slot], shared.bounds[b], shared.bounds[b + 1], shared.bounds[b + 2], shared.bounds[b + 3], shared.bounds[b + 4], shared.bounds[b + 5])) scratch[count++] = p;
                    }
                    checks += (long) count * (end - first);
                    int index = i * regionCount + region;
                    if (count == planes) {
                        regionPlanes[index] = null;
                    } else {
                        int[] selected = regionPlanes[index];
                        if (selected == null || selected.length != count) regionPlanes[index] = selected = new int[count];
                        System.arraycopy(scratch, 0, selected, 0, count);
                        bytes += 16L + 4L * count;
                    }
                }
            }
            indexedPlaneChecks = checks;
            regionIndexBytes = bytes;
        }

        long reusableBytes() {
            return 8L * (sources.length + sourceSides.length + mirrorX.length + mirrorY.length + mirrorZ.length) + (scratch == null ? 0L : 4L * scratch.length) + regionIndexBytes + (dominance == null ? 0L : dominance.bytes()) + (regionalFaces == null ? 0L : 8L * regionalFaces.length);
        }

        private void certifyFaces(int sourceOffset, int region, int[] selected) {
            int planes = surfaces.planes.length;
            if (regionalFaces == null) regionalFaces = new IndexedSurface[planes];
            Arrays.fill(regionalFaces, null);
            regionalFacesActive = false;
            int b = region * 6, sideOffset = region * planes;
            double[] bounds = shared.bounds;
            int count = selected == null ? planes : selected.length;
            for (int i = 0; i < count; i++) {
                int p = selected == null ? i : selected[i];
                Plane plane = surfaces.planes[p];
                if (plane.axis < 0 || plane.tiles.length == 0 || plane.patches.length != 0) continue;
                int slot = sourceOffset + p;
                double source = sourceSides[slot];
                double near = source > 0.0 ? shared.sideMin[sideOffset + p] : -shared.sideMax[sideOffset + p];
                double far = source > 0.0 ? shared.sideMax[sideOffset + p] : -shared.sideMin[sideOffset + p];
                source = Math.abs(source);
                if (!(source > 0.0 && near > 0.0 && far >= near && Double.isFinite(source + far))) continue;
                double tMin = Math.max(0.0, Math.nextDown(source / (source + far)));
                double tMax = Math.nextUp(source / (source + near));
                double mx = mirrorX[slot], my = mirrorY[slot], mz = mirrorZ[slot];
                double mu = tangentU(plane.axis, mx, my, mz), mv = tangentV(plane.axis, mx, my, mz);
                double lu = tangentU(plane.axis, bounds[b], bounds[b + 1], bounds[b + 2]);
                double hu = tangentU(plane.axis, bounds[b + 3], bounds[b + 4], bounds[b + 5]);
                double lv = tangentV(plane.axis, bounds[b], bounds[b + 1], bounds[b + 2]);
                double hv = tangentV(plane.axis, bounds[b + 3], bounds[b + 4], bounds[b + 5]);
                int u = interiorTile(mu, lu, hu, tMin, tMax);
                int v = interiorTile(mv, lv, hv, tMin, tMax);
                if (u == Integer.MIN_VALUE || v == Integer.MIN_VALUE) continue;
                regionalFaces[p] = plane.tile(u, v, null);
                if (regionalFaces[p] != null) regionalFacesActive = true;
            }
        }

        private static int interiorTile(double mirror, double low, double high, double tMin, double tMax) {
            if (!(Math.abs(mirror) <= 1e8 && Math.abs(low) <= 1e8 && Math.abs(high) <= 1e8)) return Integer.MIN_VALUE;
            double a = low - mirror, b = high - mirror;
            double lower = Math.fma(a, a < 0.0 ? tMax : tMin, mirror);
            double upper = Math.fma(b, b < 0.0 ? tMin : tMax, mirror);
            double floor = Math.floor(lower);
            return lower > floor + 1e-6 && upper < floor + 1.0 - 1e-6 ? (int) floor : Integer.MIN_VALUE;
        }

        private IndexedSurface faceAt(int planeIndex, double x, double y, double z, Profile profile) {
            Plane plane = surfaces.planes[planeIndex];
            IndexedSurface face = regionalFaces[planeIndex];
            if (face != null) {
                var center = face.surface().center();
                double u = tangentU(plane.axis, x, y, z);
                double v = tangentV(plane.axis, x, y, z);
                double cu = tangentU(plane.axis, center.x(), center.y(), center.z());
                double cv = tangentV(plane.axis, center.x(), center.y(), center.z());
                if (u > cu - 0.5 && u < cu + 0.5 && v > cv - 0.5 && v < cv + 0.5) {
                    if (profile != null) profile.certifiedFaceHits.increment();
                    return face;
                }
            }
            return plane.faceAt(x, y, z, profile);
        }

        private static boolean couldReach(Plane plane, double sourceSide, double sideMin, double sideMax, double mx, double my, double mz, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            if (!Double.isFinite(sourceSide) || !Double.isFinite(sideMin) || !Double.isFinite(sideMax)) return true;
            if (sourceSide == 0.0 || (sourceSide > 0.0 && sideMax <= 0.0) || (sourceSide < 0.0 && sideMin >= 0.0)) return false;
            if (!Double.isFinite(plane.minU)) return true;
            double source = Math.abs(sourceSide);
            double near = Math.max(0.0, sourceSide > 0.0 ? sideMin : -sideMax);
            double far = sourceSide > 0.0 ? sideMax : -sideMin;
            if (!Double.isFinite(source + far)) return true;
            double tMin = source / (source + far), tMax = source / (source + near);
            return overlaps(tangentU(plane.axis, mx, my, mz), tangentU(plane.axis, minX, minY, minZ), tangentU(plane.axis, maxX, maxY, maxZ), tMin, tMax, plane.minU, plane.maxU) && overlaps(tangentV(plane.axis, mx, my, mz), tangentV(plane.axis, minX, minY, minZ), tangentV(plane.axis, maxX, maxY, maxZ), tMin, tMax, plane.minV, plane.maxV);
        }

        private static boolean overlaps(double mirror, double low, double high, double tMin, double tMax, double boundMin, double boundMax) {
            if (!Double.isFinite(mirror) || Math.abs(mirror) > 1e8 || Math.abs(low) > 1e8 || Math.abs(high) > 1e8) return true;
            double a = low - mirror, b = high - mirror;
            double lower = Math.fma(a, a < 0.0 ? tMax : tMin, mirror);
            double upper = Math.fma(b, b < 0.0 ? tMin : tMax, mirror);
            return upper >= boundMin && lower <= boundMax;
        }

        int pairCount() { return Math.multiplyExact(sources.length, receivers.length); }
    }

    private static final class DominanceScratch {
        final double[] upper;
        final double[] top = new double[7];
        final int[][] lists;
        double omittedUpper;

        DominanceScratch(int planes) {
            upper = new double[planes];
            lists = new int[planes + 1][];
        }

        int[] select(PreparedBatch batch, int sourceOffset, int region, int[] original, int required) {
            int count = original == null ? batch.surfaces.planes.length : original.length;
            omittedUpper = Double.NEGATIVE_INFINITY;
            if (required == 0 || count <= required || count > 128) return original;
            double[] bounds = batch.shared.bounds;
            int b = region * 6;
            Arrays.fill(top, 0, required, 0.0);
            for (int i = 0; i < count; i++) {
                int p = original == null ? i : original[i];
                int slot = sourceOffset + p;
                double mx = batch.mirrorX[slot], my = batch.mirrorY[slot], mz = batch.mirrorZ[slot];
                if (!Double.isFinite(mx) || !Double.isFinite(my) || !Double.isFinite(mz)) return original;
                double dx = nearest(mx, bounds[b], bounds[b + 3]);
                double dy = nearest(my, bounds[b + 1], bounds[b + 4]);
                double dz = nearest(mz, bounds[b + 2], bounds[b + 5]);
                double min = Math.sqrt(Math.fma(dx, dx, Math.fma(dy, dy, dz * dz)));
                double coefficient = batch.surfaces.planes[p].maximumCoefficient;
                upper[i] = Math.nextUp(coefficient / Math.max(1.0, min));
                dx = farthest(mx, bounds[b], bounds[b + 3]);
                dy = farthest(my, bounds[b + 1], bounds[b + 4]);
                dz = farthest(mz, bounds[b + 2], bounds[b + 5]);
                double max = Math.sqrt(Math.fma(dx, dx, Math.fma(dy, dy, dz * dz)));
                double estimate = coefficient / Math.max(1.0, max);
                for (int k = 0; k < required; k++) {
                    if (estimate > top[k]) {
                        double displaced = top[k];
                        top[k] = estimate;
                        estimate = displaced;
                    }
                }
            }
            double cutoff = top[required - 1];
            int kept = 0;
            double omitted = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < count; i++) {
                if (upper[i] < cutoff) omitted = Math.max(omitted, upper[i]);
                else kept++;
            }
            if (kept < required || kept == count) return original;
            int[] selected = lists[kept];
            if (selected == null) lists[kept] = selected = new int[kept];
            int next = 0;
            for (int i = 0; i < count; i++) {
                if (upper[i] >= cutoff) selected[next++] = original == null ? i : original[i];
            }
            omittedUpper = omitted;
            return selected;
        }

        long bytes() {
            long bytes = 8L * (upper.length + top.length + lists.length);
            for (int[] list : lists) if (list != null) bytes += 16L + 4L * list.length;
            return bytes;
        }

        private static double nearest(double mirror, double low, double high) {
            return mirror < low ? low - mirror : mirror > high ? high - mirror : 0.0;
        }

        private static double farthest(double mirror, double low, double high) {
            return Math.max(Math.abs(low - mirror), Math.abs(high - mirror));
        }
    }

    static final class BatchOutput {
        final double[] amplitude, phase, power, real, imaginary;
        final int[] paths;
        final boolean cartesian;

        BatchOutput(int size) {
            this(size, false);
        }

        BatchOutput(int size, boolean cartesian) {
            this.cartesian = cartesian;
            amplitude = cartesian ? null : new double[size];
            phase = cartesian ? null : new double[size];
            real = cartesian ? new double[size] : null;
            imaginary = cartesian ? new double[size] : null;
            power = new double[size];
            paths = new int[size];
        }

        double amplitudeAt(int index) {
            return cartesian ? Math.hypot(real[index], imaginary[index]) : amplitude[index];
        }

        double phaseAt(int index) {
            return cartesian ? Math.atan2(imaginary[index], real[index]) : phase[index];
        }

        void setCartesian(int index, WaveMultipathMath.Accumulator accumulator) {
            real[index] = accumulator.real();
            imaginary[index] = accumulator.imaginary();
            power[index] = accumulator.power();
            paths[index] = accumulator.pathCount();
        }

        void set(int index, double a, double p, double w, int count) {
            amplitude[index] = a;
            phase[index] = p;
            power[index] = w;
            paths[index] = count;
        }
    }

    static PreparedBatch prepareBatch(PreparedSurfaces surfaces, BatchSource[] sources, WavePathGeometry.Point[] receivers) {
        return new PreparedBatch(surfaces, sources, receivers, false);
    }

    static PreparedBatch prepareRegionBatch(PreparedSurfaces surfaces, BatchSource[] sources, WavePathGeometry.Point[] receivers) {
        return new PreparedBatch(surfaces, sources, receivers, true);
    }

    static void evaluateBatchRows(PreparedBatch batch, int firstSource, int endSource, int maxPaths, PathTransmission transmission, double[] directAmplitudes, double[] directDelays, BatchOutput output) {
        evaluateBatchRows(batch, firstSource, endSource, maxPaths, transmission, directAmplitudes, directDelays, output, 0);
    }

    static void evaluateBoundedBatchRows(PreparedBatch batch, int firstSource, int endSource, int maxPaths, PathTransmission transmission, double[] directAmplitudes, double[] directDelays, BatchOutput output) {
        evaluateBatchRows(batch, firstSource, endSource, maxPaths, transmission, directAmplitudes, directDelays, output, 1);
    }

    static void evaluateAdaptiveBatchRows(PreparedBatch batch, int firstSource, int endSource, int maxPaths, PathTransmission transmission, double[] directAmplitudes, double[] directDelays, BatchOutput output) {
        evaluateBatchRows(batch, firstSource, endSource, maxPaths, transmission, directAmplitudes, directDelays, output, 2);
    }

    private static void evaluateBatchRows(PreparedBatch batch, int firstSource, int endSource, int maxPaths, PathTransmission transmission, double[] directAmplitudes, double[] directDelays, BatchOutput output, int selectionMode) {
        Objects.checkFromToIndex(firstSource, endSource, batch.sources.length);
        int size = batch.pairCount();
        if (maxPaths < 1 || maxPaths > 8 || directAmplitudes.length != size || directDelays.length != size || output.paths.length != size) {
            throw new IllegalArgumentException("Invalid batch dimensions");
        }
        Objects.requireNonNull(transmission);
        var accumulator = new WaveMultipathMath.Accumulator();
        for (int i = firstSource; i < endSource; i++) {
            BatchSource source = batch.sources[i];
            int sourceOffset = i * batch.surfaces.planes.length;
            int rowOffset = i * batch.receivers.length;
            int regionOffset = i * batch.regionCount;
            for (int region = 0; region < batch.regionCount; region++) {
                int[] regionPlanes = batch.regionPlanes == null ? null : batch.regionPlanes[regionOffset + region];
                int planeCount = regionPlanes == null ? batch.surfaces.planes.length : regionPlanes.length;
                boolean bounded = selectionMode == 1 || (selectionMode == 2 && maxPaths > 1 && planeCount > Math.max(4, 2 * (maxPaths - 1)));
                int first = region * batch.regionSize;
                int end = Math.min(batch.receivers.length - first, batch.regionSize) + first;
                for (int j = first; j < end; j++) {
                    int slot = rowOffset + j;
                    double amplitude = directAmplitudes[slot], delay = directDelays[slot];
                    if ((!Double.isNaN(amplitude) && (!Double.isFinite(amplitude) || amplitude < 0.0)) || !Double.isFinite(delay) || delay < 0.0) {
                        throw new IllegalArgumentException("Invalid direct arrival");
                    }
                    evaluatePrepared(source.position(), batch.receivers[j], source.frequencyHz(), source.propagationSpeed(), source.amplitude(), source.phaseRadians(), maxPaths, batch.surfaces, transmission, true, amplitude, delay, batch, sourceOffset, j * batch.surfaces.planes.length, output, slot, accumulator, regionPlanes, bounded);
                }
            }
        }
    }

    static long evaluateFusedRows(PreparedSurfaces surfaces, BatchSource[] sources, WavePathGeometry.Point[] receivers, PreparedBatch batch, int maxPaths, PathTransmission transmission, boolean zeroDirectLoss, BatchOutput output) {
        return evaluateFusedRows(surfaces, sources, receivers, batch, maxPaths, transmission, zeroDirectLoss, output, false);
    }

    static long evaluateFusedRows(PreparedSurfaces surfaces, BatchSource[] sources, WavePathGeometry.Point[] receivers, PreparedBatch batch, int maxPaths, PathTransmission transmission, boolean zeroDirectLoss, BatchOutput output, boolean regionalDominance) {
        return evaluateFusedRows(surfaces, sources, receivers, batch, maxPaths, transmission, zeroDirectLoss, output,
                regionalDominance, false, false);
    }

    static long evaluateFusedRows(PreparedSurfaces surfaces, BatchSource[] sources, WavePathGeometry.Point[] receivers, PreparedBatch batch, int maxPaths, PathTransmission transmission, boolean zeroDirectLoss, BatchOutput output, boolean regionalDominance, boolean certifyFaces, boolean specializeSmallCandidates) {
        int size = Math.multiplyExact(sources.length, receivers.length);
        if (maxPaths < 1 || maxPaths > 8 || output.paths.length != size) {
            throw new IllegalArgumentException("Invalid fused batch dimensions");
        }
        var accumulator = new WaveMultipathMath.Accumulator();
        int planes = surfaces.planes.length;
        DominanceScratch dominance = null;
        if (batch != null) {
            batch.dominancePairs = batch.dominanceRetries = batch.dominanceSavedChecks = 0;
            if (regionalDominance && batch.shared != null && planes > maxPaths - 1 && planes <= 128 && maxPaths > 1) {
                if (batch.dominance == null) batch.dominance = new DominanceScratch(planes);
                dominance = batch.dominance;
            }
        }
        long rejected = 0;
        if (batch != null) {
            batch.regionalFacesActive = false;
            batch.smallCandidateSpecialization = specializeSmallCandidates;
        }
        try {
            Profile fusedProfile = activeProfile;
            int regionSize = batch == null ? PreparedBatch.REGION_SIZE : batch.regionSize;
            int regions = (receivers.length + regionSize - 1) / regionSize;
            for (int i = 0; i < sources.length; i++) {
                BatchSource source = sources[i];
                int sourceOffset = i * planes;
                for (int region = 0; region < regions; region++) {
                    int[] regionPlanes = batch == null || batch.regionPlanes == null ? null : batch.regionPlanes[i * regions + region];
                    int planeCount = regionPlanes == null ? planes : regionPlanes.length;
                    boolean directOnly = maxPaths == 1 || planeCount == 0 || source.amplitude() == 0.0;
                    boolean bounded = batch != null && planeCount > Math.max(4, 2 * (maxPaths - 1));
                    int first = region * regionSize;
                    int end = Math.min(first + regionSize, receivers.length);
                    boolean sampleRegion = fusedProfile != null && ((PROFILE_COUNTER.get()[2]++ & fusedProfile.sampleMask) == 0);
                    long regionStarted = sampleRegion ? System.nanoTime() : 0L;
                    int[] shortlist = regionPlanes;
                    double omittedUpper = Double.NEGATIVE_INFINITY;
                    if (dominance != null && !directOnly) {
                        shortlist = dominance.select(batch, sourceOffset, region, regionPlanes, maxPaths - 1);
                        omittedUpper = dominance.omittedUpper;
                    }
                    if (certifyFaces && batch != null && batch.shared != null && !directOnly) {
                        batch.certifyFaces(sourceOffset, region, shortlist);
                    }
                    boolean shortlistBounded = bounded && (!specializeSmallCandidates || shortlist == null || shortlist.length > maxPaths - 1);
                    if (sampleRegion) {
                        fusedProfile.regionSamples.increment();
                        fusedProfile.regionNanos.add(System.nanoTime() - regionStarted);
                    }
                    boolean pruned = omittedUpper != Double.NEGATIVE_INFINITY;
                    if (pruned) {
                        batch.dominancePairs += end - first;
                        batch.dominanceSavedChecks += (long) (planeCount - shortlist.length) * (end - first);
                    }
                    for (int j = first; j < end; j++) {
                        var receiver = receivers[j];
                        boolean sampleDirect = fusedProfile != null && ((PROFILE_COUNTER.get()[1]++ & fusedProfile.sampleMask) == 0);
                        long directStarted = sampleDirect ? System.nanoTime() : 0L;
                        double distance = source.position().distanceTo(receiver);
                        double factor = zeroDirectLoss ? 1.0 : transmission.factor(source.position(), receiver, distance);
                        boolean valid = validTransmission(factor);
                        if (!valid) rejected++;
                        double amplitude = valid ? source.amplitude() * factor / Math.max(1.0, distance) : Double.NaN;
                        double delay = distance / source.propagationSpeed();
                        if (sampleDirect) {
                            fusedProfile.fusedDirectSamples.increment();
                            fusedProfile.fusedDirectNanos.add(System.nanoTime() - directStarted);
                        }
                        int slot = i * receivers.length + j;
                        if (directOnly) {
                            if (fusedProfile != null) fusedProfile.fusedDirectOnly.increment();
                            accumulator.reset();
                            if (valid) accumulator.add(amplitude, source.frequencyHz(), delay, source.phaseRadians());
                            finish(accumulator, output, slot);
                        } else {
                            evaluatePrepared(source.position(), receiver, source.frequencyHz(), source.propagationSpeed(), source.amplitude(), source.phaseRadians(), maxPaths, surfaces, transmission, true, amplitude, delay, batch, sourceOffset, j * planes, output, slot, accumulator, shortlist, shortlistBounded, omittedUpper);
                            if (pruned && output.paths[slot] == -1) {
                                batch.dominanceRetries++;
                                batch.dominanceSavedChecks -= planeCount;
                                evaluatePrepared(source.position(), receiver, source.frequencyHz(), source.propagationSpeed(), source.amplitude(), source.phaseRadians(), maxPaths, surfaces, transmission, true, amplitude, delay, batch, sourceOffset, j * planes, output, slot, accumulator, regionPlanes, bounded);
                            }
                        }
                    }
                }
            }
            return rejected;
        } finally {
            if (batch != null) {
                batch.regionalFacesActive = false;
                batch.smallCandidateSpecialization = false;
            }
        }
    }

    private static Result finish(WaveMultipathMath.Accumulator accumulator, BatchOutput output, int slot) {
        if (output != null && output.cartesian) {
            output.setCartesian(slot, accumulator);
            return null;
        }
        double amplitude = accumulator.amplitude(), phase = accumulator.phaseRadians(), power = accumulator.power();
        int paths = accumulator.pathCount();
        if (output == null) return new Result(amplitude, phase, power, paths);
        output.set(slot, amplitude, phase, power, paths);
        return null;
    }

    private static Result evaluatePrepared(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission, boolean reuseDirect, double directAmplitude, double directDelaySeconds) {
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude,
                initialPhaseRadians, maxPaths, surfaces, transmission, reuseDirect, directAmplitude, directDelaySeconds,
                null, 0, 0, null, 0, null, null, false);
    }

    private static Result evaluatePrepared(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission, boolean reuseDirect, double directAmplitude, double directDelaySeconds, PreparedBatch batch, int sourceOffset, int receiverOffset, BatchOutput output, int slot, WaveMultipathMath.Accumulator reusableAccumulator, int[] regionPlanes, boolean bounded) {
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians,
                maxPaths, surfaces, transmission, reuseDirect, directAmplitude, directDelaySeconds, batch, sourceOffset,
                receiverOffset, output, slot, reusableAccumulator, regionPlanes, bounded, Double.NEGATIVE_INFINITY);
    }

    private static Result evaluatePrepared(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission, boolean reuseDirect, double directAmplitude, double directDelaySeconds, PreparedBatch batch, int sourceOffset, int receiverOffset, BatchOutput output, int slot, WaveMultipathMath.Accumulator reusableAccumulator, int[] regionPlanes, boolean bounded, double omittedUpper) {
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians,
                maxPaths, surfaces, transmission, reuseDirect, directAmplitude, directDelaySeconds, batch, sourceOffset,
                receiverOffset, output, slot, reusableAccumulator, regionPlanes, bounded, omittedUpper, null);
    }

    private static Result evaluatePrepared(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission, boolean reuseDirect, double directAmplitude, double directDelaySeconds, PreparedBatch batch, int sourceOffset, int receiverOffset, BatchOutput output, int slot, WaveMultipathMath.Accumulator reusableAccumulator, int[] regionPlanes, boolean bounded, double omittedUpper, ArrivalConsumer arrivals) {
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

        WaveMultipathMath.Accumulator accumulator = reusableAccumulator == null ? new WaveMultipathMath.Accumulator() : reusableAccumulator;
        if (reusableAccumulator != null) accumulator.reset();
        long stageStarted;
        if (reuseDirect) {
            if (Double.isFinite(directAmplitude)) {
                accumulator.add(directAmplitude, frequencyHz, directDelaySeconds, initialPhaseRadians);
                if (arrivals != null && directAmplitude > 0.0) {
                    arrivals.accept(-1, Double.NaN, Double.NaN, Double.NaN, directAmplitude, directDelaySeconds, initialPhaseRadians);
                }
            }
        } else {
            double directDistance = transmitter.distanceTo(receiver);
            stageStarted = sample ? System.nanoTime() : 0L;
            double directTransmission = transmission.factor(transmitter, receiver, directDistance);
            if (sample) profile.transmissionNanos.add(System.nanoTime() - stageStarted);
            if (validTransmission(directTransmission)) {
                accumulator.add(sourceAmplitude * directTransmission / Math.max(1.0, directDistance),
                        frequencyHz, directDistance / propagationSpeed, initialPhaseRadians);
            }
        }
        if (maxPaths == 1 || surfaces.planes.length == 0 || sourceAmplitude == 0.0) {
            if (profile != null) profile.directOnly.increment();
            Result result = finish(accumulator, output, slot);
            if (sample) profile.totalNanos.add(System.nanoTime() - totalStarted);
            return result;
        }

        stageStarted = sample ? System.nanoTime() : 0L;
        CandidateBuffer sharedCandidates = CANDIDATES.get();
        CandidateBuffer candidates = sharedCandidates.busy ? new CandidateBuffer() : sharedCandidates;
        candidates.busy = true;
        try {
        candidates.ensureCapacity(surfaces.planes.length);
        int candidateCount = 0;
        int firstBest = -1;
        double firstScore = Double.NEGATIVE_INFINITY;
        boolean firstTied = false;
        double tx = transmitter.x(), ty = transmitter.y(), tz = transmitter.z();
        double rx = receiver.x(), ry = receiver.y(), rz = receiver.z();
        int planeCount = regionPlanes == null ? surfaces.planes.length : regionPlanes.length;
        for (int regionIndex = 0; regionIndex < planeCount; regionIndex++) {
            int planeIndex = regionPlanes == null ? regionIndex : regionPlanes[regionIndex];
            Plane plane = surfaces.planes[planeIndex];
            double sourceSide, receiverSide, mirrorX, mirrorY, mirrorZ;
            if (batch == null) {
                Surface surface = plane.reference;
                WavePathGeometry.Point center = surface.center();
                WavePathGeometry.Point normal = surface.normal();
                double nx = normal.x(), ny = normal.y(), nz = normal.z();
                sourceSide = Math.fma(tx - center.x(), nx, Math.fma(ty - center.y(), ny, (tz - center.z()) * nz));
                receiverSide = Math.fma(rx - center.x(), nx, Math.fma(ry - center.y(), ny, (rz - center.z()) * nz));
                if (sourceSide * receiverSide <= 0.0) continue;
                mirrorX = tx - 2.0 * sourceSide * nx;
                mirrorY = ty - 2.0 * sourceSide * ny;
                mirrorZ = tz - 2.0 * sourceSide * nz;
            } else {
                int sourceSlot = sourceOffset + planeIndex;
                sourceSide = batch.sourceSides[sourceSlot];
                receiverSide = batch.receiverSides[receiverOffset + planeIndex];
                if (sourceSide * receiverSide <= 0.0) continue;
                mirrorX = batch.mirrorX[sourceSlot];
                mirrorY = batch.mirrorY[sourceSlot];
                mirrorZ = batch.mirrorZ[sourceSlot];
            }
            double denominator = sourceSide + receiverSide;
            if (denominator == 0.0) continue;
            if (bounded) {
                double distance = Math.sqrt(Math.fma(rx - mirrorX, rx - mirrorX, Math.fma(ry - mirrorY, ry - mirrorY, (rz - mirrorZ) * (rz - mirrorZ))));
                if (!(distance > 0.0) || !Double.isFinite(distance)) continue;
                candidates.distances[candidateCount] = distance;
                candidates.indices[candidateCount] = plane.minimumIndex;
                candidates.unresolvedPlanes[candidateCount] = planeIndex;
                double score = plane.maximumCoefficient / Math.max(1.0, distance);
                candidates.scores[candidateCount] = score;
                if (score > firstScore) {
                    firstScore = score;
                    firstBest = candidateCount;
                    firstTied = false;
                } else if (score == firstScore) {
                    firstTied = true;
                    if (plane.minimumIndex < candidates.indices[firstBest]) firstBest = candidateCount;
                }
                candidateCount++;
                continue;
            }
            double t = sourceSide / denominator;
            double bx = Math.fma(rx - mirrorX, t, mirrorX);
            double by = Math.fma(ry - mirrorY, t, mirrorY);
            double bz = Math.fma(rz - mirrorZ, t, mirrorZ);
            IndexedSurface face = batch != null && batch.regionalFacesActive ? batch.faceAt(planeIndex, bx, by, bz, profile) : plane.faceAt(bx, by, bz, profile);
            if (face == null) continue;
            Surface hit = face.surface();
            double coefficient = hit.reflectionCoefficient();
            if (hit.materialInterface()) {
                var n = hit.normal();
                var c = hit.center();
                double side = Math.fma(tx - c.x(), n.x(), Math.fma(ty - c.y(), n.y(), (tz - c.z()) * n.z()));
                if (side > 0.0) coefficient = -coefficient;
            }
            double distance = Math.sqrt(Math.fma(rx - mirrorX, rx - mirrorX, Math.fma(ry - mirrorY, ry - mirrorY, (rz - mirrorZ) * (rz - mirrorZ))));
            if (!(distance > 0.0) || !Double.isFinite(distance)) {
                continue;
            }
            double score = Math.abs(coefficient) / Math.max(1.0, distance);
            candidates.bounceX[candidateCount] = bx;
            candidates.bounceY[candidateCount] = by;
            candidates.bounceZ[candidateCount] = bz;
            candidates.distances[candidateCount] = distance;
            candidates.bounceFractions[candidateCount] = plane.axis >= 0 ? t : Double.NaN;
            candidates.coefficients[candidateCount] = coefficient;
            candidates.indices[candidateCount] = face.index();
            candidates.scores[candidateCount++] = score;
        }
        if (profile != null) {
            profile.surfacesAvailable.add(surfaces.surfaceCount);
            profile.planesExamined.add(planeCount);
            profile.planesSkipped.add(surfaces.planes.length - planeCount);
            if (bounded) profile.boundCandidates.add(candidateCount);
            else profile.candidatesAccepted.add(candidateCount);
            if (sample) profile.candidateNanos.add(System.nanoTime() - stageStarted);
        }
        int added = 0;
        boolean smallCandidates = batch != null && batch.smallCandidateSpecialization && candidateCount <= 8;
        while (candidateCount > 0 && added < maxPaths - 1) {
            stageStarted = sample ? System.nanoTime() : 0L;
            int bestIndex;
            double bestScore;
            boolean tiedBest;
            if (firstBest >= 0) {
                bestIndex = firstBest;
                bestScore = firstScore;
                tiedBest = firstTied;
                firstBest = -1;
            } else {
                bestIndex = 0;
                bestScore = candidates.scores[0];
                tiedBest = false;
                for (int i = 1; i < candidateCount; i++) {
                    double score = candidates.scores[i];
                    if (score > bestScore) {
                        bestScore = score;
                        bestIndex = i;
                        tiedBest = false;
                    } else if (score == bestScore) {
                        tiedBest = true;
                        if (candidates.indices[i] < candidates.indices[bestIndex]) bestIndex = i;
                    }
                }
            }
            if (bounded && candidates.unresolvedPlanes[bestIndex] >= 0) {
                int planeIndex = candidates.unresolvedPlanes[bestIndex];
                Plane plane = surfaces.planes[planeIndex];
                int sourceSlot = sourceOffset + planeIndex;
                double mx = batch.mirrorX[sourceSlot], my = batch.mirrorY[sourceSlot], mz = batch.mirrorZ[sourceSlot];
                double sourceSide = batch.sourceSides[sourceSlot];
                double t = sourceSide / (sourceSide + batch.receiverSides[receiverOffset + planeIndex]);
                double bx = Math.fma(rx - mx, t, mx), by = Math.fma(ry - my, t, my), bz = Math.fma(rz - mz, t, mz);
                IndexedSurface face = batch != null && batch.regionalFacesActive ? batch.faceAt(planeIndex, bx, by, bz, profile) : plane.faceAt(bx, by, bz, profile);
                if (profile != null) profile.resolvedCandidates.increment();
                if (face == null) {
                    candidates.scores[bestIndex] = Double.NEGATIVE_INFINITY;
                    candidates.unresolvedPlanes[bestIndex] = -1;
                    if (sample) profile.sortNanos.add(System.nanoTime() - stageStarted);
                    continue;
                }
                if (profile != null) profile.candidatesAccepted.increment();
                Surface hit = face.surface();
                double coefficient = hit.reflectionCoefficient();
                if (hit.materialInterface()) {
                    var n = hit.normal();
                    var c = hit.center();
                    double side = Math.fma(tx - c.x(), n.x(), Math.fma(ty - c.y(), n.y(), (tz - c.z()) * n.z()));
                    if (side > 0.0) coefficient = -coefficient;
                }
                double magnitude = Math.abs(coefficient);
                double score = magnitude == plane.maximumCoefficient ? bestScore : magnitude / Math.max(1.0, candidates.distances[bestIndex]);
                int index = face.index();
                candidates.bounceX[bestIndex] = bx;
                candidates.bounceY[bestIndex] = by;
                candidates.bounceZ[bestIndex] = bz;
                candidates.bounceFractions[bestIndex] = plane.axis >= 0 ? t : Double.NaN;
                candidates.coefficients[bestIndex] = coefficient;
                candidates.indices[bestIndex] = index;
                candidates.scores[bestIndex] = score;
                candidates.unresolvedPlanes[bestIndex] = -1;
                if (score != bestScore || (tiedBest && index != plane.minimumIndex)) {
                    if (sample) profile.sortNanos.add(System.nanoTime() - stageStarted);
                    continue;
                }
            }
            if (bestScore == Double.NEGATIVE_INFINITY) break;
            if (bestScore <= omittedUpper) {
                output.paths[slot] = -1;
                if (sample) profile.totalNanos.add(System.nanoTime() - totalStarted);
                return null;
            }
            double bounceX = candidates.bounceX[bestIndex];
            double bounceY = candidates.bounceY[bestIndex];
            double bounceZ = candidates.bounceZ[bestIndex];
            double distance = candidates.distances[bestIndex];
            double coefficient = candidates.coefficients[bestIndex];
            double fraction = candidates.bounceFractions[bestIndex];
            int surfaceIndex = candidates.indices[bestIndex];
            if (smallCandidates) {
                candidates.scores[bestIndex] = Double.NEGATIVE_INFINITY;
            } else {
                int last = --candidateCount;
                if (bestIndex != last) {
                    candidates.bounceX[bestIndex] = candidates.bounceX[last];
                    candidates.bounceY[bestIndex] = candidates.bounceY[last];
                    candidates.bounceZ[bestIndex] = candidates.bounceZ[last];
                    candidates.distances[bestIndex] = candidates.distances[last];
                    candidates.bounceFractions[bestIndex] = candidates.bounceFractions[last];
                    candidates.coefficients[bestIndex] = candidates.coefficients[last];
                    candidates.scores[bestIndex] = candidates.scores[last];
                    candidates.indices[bestIndex] = candidates.indices[last];
                    if (bounded) candidates.unresolvedPlanes[bestIndex] = candidates.unresolvedPlanes[last];
                }
            }
            if (sample) profile.sortNanos.add(System.nanoTime() - stageStarted);
            stageStarted = sample ? System.nanoTime() : 0L;
            if (arrivals != null && !arrivals.include(surfaceIndex, bounceX, bounceY, bounceZ)) continue;
            double pathTransmission = transmission.reflectedFactor(transmitter, bounceX, bounceY, bounceZ, receiver,
                    distance * fraction, distance * (1.0 - fraction));
            if (sample) profile.transmissionNanos.add(System.nanoTime() - stageStarted);
            if (!validTransmission(pathTransmission)) {
                if (profile != null) profile.rejectedTransmission.increment();
                continue;
            }
            double amplitude = sourceAmplitude * pathTransmission * Math.abs(coefficient) / Math.max(1.0, distance);
            if (amplitude == 0.0) {
                continue;
            }
            double inversion = coefficient < 0.0 ? Math.PI : 0.0;
            stageStarted = sample ? System.nanoTime() : 0L;
            accumulator.add(amplitude, frequencyHz, distance / propagationSpeed, initialPhaseRadians + inversion);
            if (arrivals != null) {
                arrivals.accept(surfaceIndex, bounceX, bounceY, bounceZ, amplitude, distance / propagationSpeed, initialPhaseRadians + inversion);
            }
            if (sample) profile.combineNanos.add(System.nanoTime() - stageStarted);
            added++;
        }
        if (omittedUpper != Double.NEGATIVE_INFINITY && added < maxPaths - 1) {
            output.paths[slot] = -1;
            if (sample) profile.totalNanos.add(System.nanoTime() - totalStarted);
            return null;
        }
        if (profile != null) profile.pathsAccepted.add(added);
        Result result = finish(accumulator, output, slot);
        if (sample) profile.totalNanos.add(System.nanoTime() - totalStarted);
        return result;
        } finally {
            candidates.busy = false;
        }
    }
}