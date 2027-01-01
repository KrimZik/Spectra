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

    @FunctionalInterface
    public interface CoordinateTransmission extends PathTransmission {
        double factorCoordinates(double fromX, double fromY, double fromZ, double toX, double toY, double toZ, double distance);

        @Override
        default double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) {
            return factor(from, to, Double.NaN);
        }

        @Override
        default double factor(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) {
            return factorCoordinates(from.x(), from.y(), from.z(), to.x(), to.y(), to.z(), distance);
        }
    }

    public record Result(double amplitude, double phaseRadians, double power, int paths) {}

    @FunctionalInterface
    public interface ArrivalConsumer {
        default boolean include(int surfaceIndex, double x, double y, double z) { return true; }

        void accept(int surfaceIndex, double bounceX, double bounceY, double bounceZ, double amplitude, double delaySeconds, double phaseOffsetRadians);
    }

    public static final int MAX_REFLECTION_BOUNCES = 3;
    private static final int MAX_MULTI_BOUNCE_PLANES = 16;

    public record Bounce(int surfaceIndex, WavePathGeometry.Point point) {}

    @FunctionalInterface
    public interface PathArrivalConsumer {
        default boolean include(List<Bounce> bounces) { return true; }

        default double includeTag(List<Bounce> bounces) { return include(bounces) ? 0.0 : Double.NaN; }

        default void acceptTagged(List<Bounce> bounces, double tag, double amplitude, double delay, double offset) {
            accept(bounces, amplitude, delay, offset);
        }

        default boolean includeSingle(int index, double x, double y, double z) {
            return include(List.of(new Bounce(index, new WavePathGeometry.Point(x, y, z))));
        }

        default void acceptSingle(int index, double x, double y, double z, double amplitude, double delay, double offset) {
            accept(index < 0 ? List.of() : List.of(new Bounce(index, new WavePathGeometry.Point(x, y, z))), amplitude, delay, offset);
        }

        void accept(List<Bounce> bounces, double amplitude, double delaySeconds, double phaseOffsetRadians);
    }

    public interface AbortablePathArrivalConsumer extends PathArrivalConsumer {
        boolean abortSearch();
    }

    public interface SelectedPathArrivalConsumer extends PathArrivalConsumer, ArrivalConsumer {
        void acceptSelected(int depth, int[] indices, double[] coordinates, int offset, double amplitude, double delay, double phase);

        @Override
        default boolean includeSingle(int index, double x, double y, double z) { return true; }

        @Override
        default boolean include(int index, double x, double y, double z) { return includeSingle(index, x, y, z); }

        @Override
        default void accept(int index, double x, double y, double z, double amplitude, double delay, double phase) {
            acceptSingle(index, x, y, z, amplitude, delay, phase);
        }
    }

    @FunctionalInterface
    public interface DepthArrivalConsumer extends PathArrivalConsumer, ArrivalConsumer {
        default boolean includeDepth(int depth) { return true; }

        void acceptDepth(int depth, double amplitude, double delaySeconds, double phaseOffsetRadians);

        @Override
        default boolean include(List<Bounce> bounces) { return includeDepth(bounces.size()); }

        @Override
        default void accept(List<Bounce> bounces, double amplitude, double delay, double offset) {
            acceptDepth(bounces.size(), amplitude, delay, offset);
        }

        @Override
        default boolean includeSingle(int index, double x, double y, double z) { return includeDepth(1); }

        @Override
        default void acceptSingle(int index, double x, double y, double z, double amplitude, double delay, double offset) {
            acceptDepth(index < 0 ? 0 : 1, amplitude, delay, offset);
        }

        @Override
        default boolean include(int index, double x, double y, double z) { return includeDepth(1); }

        @Override
        default void accept(int index, double x, double y, double z, double amplitude, double delay, double offset) {
            acceptDepth(index < 0 ? 0 : 1, amplitude, delay, offset);
        }
    }

    public record IndexedSurface(Surface surface, int index) {}

    private record PlaneKey(int axis, double offset) {}

    public static final class PreparedSurfaces {
        private final Plane[] planes;
        private final int surfaceCount, sparseTilePlaneCount;
        private final CardinalVisibility visibility;
        private final boolean receiverMaskEligible;
        private final boolean regionalVisibilityEligible, beamGeometryEligible, cardinalBeamGeometry;
        private final int[] rigidThirdRejected;
        private volatile ReflectionGeometryTrace emptyTrace;
        private volatile int[] jointPlaneIndices;

        ReflectionGeometryTrace sharedEmptyTrace(ReflectionGeometryTrace candidate) {
            var result = emptyTrace;
            if (result != null) return result;
            synchronized (this) {
                if (emptyTrace == null) emptyTrace = candidate;
                return emptyTrace;
            }
        }

        private PreparedSurfaces(Plane[] planes, int surfaceCount) { this(planes, surfaceCount, null); }

        private PreparedSurfaces(Plane[] planes, int surfaceCount, int[] rigidThirdRejected) {
            this.planes = planes;
            this.rigidThirdRejected = rigidThirdRejected;
            this.surfaceCount = surfaceCount;
            visibility = CardinalVisibility.create(planes);
            int sparse = 0, pureSparse = 0;
            for (Plane plane : planes) if (plane.sparseTileMasks != null) {
                sparse++;
                if (plane.patches.length == 0) pureSparse++;
            }
            sparseTilePlaneCount = sparse;
            boolean bounded = planes.length >= 2 && planes.length <= MAX_MULTI_BOUNCE_PLANES && visibility == null;
            for (Plane plane : planes) {
                if (plane.axis < 0) bounded &= plane.generalBounds != null;
                else bounded &= Double.isFinite(plane.minU) && Math.abs(plane.minU) <= MultiBounceSearch.BEAM_LIMIT
                        && Math.abs(plane.maxU) <= MultiBounceSearch.BEAM_LIMIT && Math.abs(plane.minV) <= MultiBounceSearch.BEAM_LIMIT
                        && Math.abs(plane.maxV) <= MultiBounceSearch.BEAM_LIMIT && Math.abs(plane.offset) <= MultiBounceSearch.BEAM_LIMIT;
            }
            regionalVisibilityEligible = bounded;
            boolean eligible = true, cardinal = true;
            for (Plane plane : planes) {
                if (plane.axis < 0) {
                    cardinal = false;
                    if (plane.generalBounds == null) { eligible = false; break; }
                    continue;
                }
                if (!Double.isFinite(plane.minU) || !Double.isFinite(plane.minV) || Math.abs(plane.minU) > MultiBounceSearch.BEAM_LIMIT || Math.abs(plane.maxU) > MultiBounceSearch.BEAM_LIMIT || Math.abs(plane.minV) > MultiBounceSearch.BEAM_LIMIT || Math.abs(plane.maxV) > MultiBounceSearch.BEAM_LIMIT || Math.abs(MultiBounceSearch.planeOffset(plane)) > MultiBounceSearch.BEAM_LIMIT) {
                    eligible = false;
                    break;
                }
            }
            beamGeometryEligible = eligible;
            cardinalBeamGeometry = cardinal;
            receiverMaskEligible = visibility != null && planes.length > MAX_MULTI_BOUNCE_PLANES && pureSparse * 2 >= planes.length;
        }

        public int jointPlaneIndex(Bounce bounce) {
            var point = bounce.point();
            return jointPlaneIndex(bounce.surfaceIndex(), point.x(), point.y(), point.z(), false);
        }

        public int jointPlaneIndex(int index, double x, double y, double z, boolean selected) {
            if (index < 0 || index >= surfaceCount) return -1;
            int[] indices = jointPlaneIndices;
            if (indices == null) indices = prepareJointPlaneIndices();
            int encoded = indices[index];
            int plane = Math.abs(encoded) - 1;
            if (plane < 0) return -1;
            var reference = planes[plane];
            if (selected && encoded > 0 && reference.patches.length == 0 && reference.axis >= 0 && Math.abs(side(x, y, z, reference.reference)) <= 1.0e-8) return plane;
            var face = jointFaceAt(plane, x, y, z);
            return face != null && face.index() == index ? plane : -1;
        }

        private synchronized int[] prepareJointPlaneIndices() {
            if (jointPlaneIndices != null) return jointPlaneIndices;
            int[] indices = new int[surfaceCount];
            for (int i = 0; i < planes.length; i++) {
                var plane = planes[i];
                for (var face : plane.tiles) indices[face.index()] = indices[face.index()] == 0 || indices[face.index()] == i + 1 ? i + 1 : -(i + 1);
                for (var face : plane.patches) indices[face.index()] = indices[face.index()] == 0 || indices[face.index()] == i + 1 ? i + 1 : -(i + 1);
            }
            jointPlaneIndices = indices;
            return indices;
        }

        public Surface jointPlaneReference(int index) { return planes[index].reference; }

        public double jointPlaneMaximumCoefficient(int index) { return planes[index].maximumCoefficient; }

        public record JointAxisAperture(int axis, double offset, double minU, double maxU, double minV, double maxV) {}

        public JointAxisAperture jointAxisAperture(int index) {
            Plane plane = planes[index];
            if (plane.axis < 0 || !Double.isFinite(plane.minU) || !Double.isFinite(plane.maxU) || !Double.isFinite(plane.minV) || !Double.isFinite(plane.maxV)) return null;
            return new JointAxisAperture(plane.axis, plane.offset, plane.minU, plane.maxU, plane.minV, plane.maxV);
        }


        public boolean jointEdgeMayReflect(int index, double mx, double my, double mz, double sourceSide, double nx, double ny, double nz, WavePathGeometry.Point start, WavePathGeometry.Point end) {
            Plane plane = planes[index];
            var center = plane.reference.center();
            double sign = sourceSide > 0.0 ? 1.0 : -1.0;
            double a = sign * Math.fma(start.x() - center.x(), nx, Math.fma(start.y() - center.y(), ny, (start.z() - center.z()) * nz));
            double b = sign * Math.fma(end.x() - center.x(), nx, Math.fma(end.y() - center.y(), ny, (end.z() - center.z()) * nz));
            double source = Math.abs(sourceSide);
            if (!(source >= 0.01 && source <= 1e7 && Math.abs(mx) <= 1e7 && Math.abs(my) <= 1e7 && Math.abs(mz) <= 1e7 && Math.abs(start.x()) <= 1e7 && Math.abs(start.y()) <= 1e7 && Math.abs(start.z()) <= 1e7 && Math.abs(end.x()) <= 1e7 && Math.abs(end.y()) <= 1e7 && Math.abs(end.z()) <= 1e7)) return true;
            if (Math.max(a, b) < -0.01) return false;
            if (Math.min(a, b) < 0.01) return true;
            double t1 = source / (source + a), t2 = source / (source + b);
            double x1 = Math.fma(start.x() - mx, t1, mx), y1 = Math.fma(start.y() - my, t1, my), z1 = Math.fma(start.z() - mz, t1, mz);
            double x2 = Math.fma(end.x() - mx, t2, mx), y2 = Math.fma(end.y() - my, t2, my), z2 = Math.fma(end.z() - mz, t2, mz);
            double margin = 0.01 + 1e-4 * Math.max(start.distanceTo(end), Math.max(Math.abs(mx - x1) + Math.abs(my - y1) + Math.abs(mz - z1), Math.abs(mx - x2) + Math.abs(my - y2) + Math.abs(mz - z2))) / Math.min(source, Math.min(a, b));
            if (plane.axis >= 0) {
                double u1 = tangentU(plane.axis, x1, y1, z1), u2 = tangentU(plane.axis, x2, y2, z2);
                double v1 = tangentV(plane.axis, x1, y1, z1), v2 = tangentV(plane.axis, x2, y2, z2);
                return !outsideEdgeProjection(u1, u2, plane.minU, plane.maxU, margin) && !outsideEdgeProjection(v1, v2, plane.minV, plane.maxV, margin);
            }
            var bounds = plane.generalBounds;
            return bounds == null || !outsideEdgeProjection(x1, x2, bounds[0], bounds[3], margin) && !outsideEdgeProjection(y1, y2, bounds[1], bounds[4], margin) && !outsideEdgeProjection(z1, z2, bounds[2], bounds[5], margin);
        }

        public boolean jointBendMayReflect(int index, double mx, double my, double mz, double sourceSide, double nx, double ny, double nz, double ex, double ey, double ez) {
            Plane plane = planes[index];
            var center = plane.reference.center();
            double sign = sourceSide > 0.0 ? 1.0 : -1.0;
            double side = sign * Math.fma(ex - center.x(), nx, Math.fma(ey - center.y(), ny, (ez - center.z()) * nz));
            double source = Math.abs(sourceSide);
            if (!(source >= 0.01 && source <= 1e7 && Math.abs(mx) <= 1e7 && Math.abs(my) <= 1e7 && Math.abs(mz) <= 1e7 && Math.abs(ex) <= 1e7 && Math.abs(ey) <= 1e7 && Math.abs(ez) <= 1e7)) return true;
            if (side < -0.01) return false;
            if (side < 0.01) return true;
            double t = source / (source + side);
            double x = Math.fma(ex - mx, t, mx), y = Math.fma(ey - my, t, my), z = Math.fma(ez - mz, t, mz);
            double margin = 0.01 + 1e-4 * (Math.abs(mx - x) + Math.abs(my - y) + Math.abs(mz - z)) / Math.min(source, side);
            if (plane.axis >= 0) {
                double u = tangentU(plane.axis, x, y, z), v = tangentV(plane.axis, x, y, z);
                return !(u < plane.minU - margin || u > plane.maxU + margin || v < plane.minV - margin || v > plane.maxV + margin);
            }
            var bounds = plane.generalBounds;
            return bounds == null || !(x < bounds[0] - margin || x > bounds[3] + margin || y < bounds[1] - margin || y > bounds[4] + margin || z < bounds[2] - margin || z > bounds[5] + margin);
        }

        private static boolean outsideEdgeProjection(double first, double second, double min, double max, double margin) {
            return Math.max(first, second) < min - margin || Math.min(first, second) > max + margin;
        }

        public IndexedSurface jointFaceAt(int index, double x, double y, double z) {
            Plane plane = planes[index];
            if (Math.abs(side(x, y, z, plane.reference)) > 1.0e-8) return null;
            return plane.faceAt(x, y, z, null, plane.patches.length == 0);
        }

        public int surfaceCount() {
            return surfaceCount;
        }

        public int planeCount() {
            return planes.length;
        }

        public int sparseTilePlaneCount() {
            return sparseTilePlaneCount;
        }

        public boolean supportsReceiverMasks() {
            return receiverMaskEligible;
        }

        public boolean supportsJointReceiverGroup() {
            return planes.length >= 3 && planes.length <= 8 && beamGeometryEligible && cardinalBeamGeometry;
        }

        public boolean supportsGeometryTrace() {
            return receiverMaskEligible || planes.length >= 2 && planes.length <= MAX_MULTI_BOUNCE_PLANES;
        }

        public boolean supportsImageReuse() {
            return planes.length >= 2;
        }
    }

    private static final class CardinalVisibility {
        private final double[][] offsets = new double[3][];
        private final int[][] prefixes = new int[3][];
        private final int[] masks = new int[3];
        private final int stride;
        private final int[] positivePlanes, negativePlanes;
        private final int[] thirdMasks;
        private final boolean staticSideUseful;

        private CardinalVisibility(Plane[] planes) {
            stride = planes.length <= 16 ? 16 : planes.length <= 24 ? 24 : 32;
            for (int axis = 0; axis < 3; axis++) {
                int count = 0;
                for (Plane plane : planes) if (plane.axis == axis) count++;
                double[] sorted = new double[count];
                int[] ids = new int[count];
                int n = 0;
                for (int i = 0; i < planes.length; i++) {
                    if (planes[i].axis != axis) continue;
                    double offset = MultiBounceSearch.planeOffset(planes[i]);
                    int at = n++;
                    while (at > 0 && sorted[at - 1] > offset) {
                        sorted[at] = sorted[at - 1];
                        ids[at] = ids[at - 1];
                        at--;
                    }
                    sorted[at] = offset;
                    ids[at] = i;
                }
                int[] prefix = new int[count + 1];
                for (int i = 0; i < count; i++) prefix[i + 1] = prefix[i] | (1 << ids[i]);
                offsets[axis] = sorted;
                prefixes[axis] = prefix;
                masks[axis] = prefix[count];
            }
            int[] positive = new int[planes.length];
            int[] negative = new int[planes.length];
            int opposing = 0;
            for (int i = 0; i < planes.length; i++) {
                Plane plane = planes[i];
                int axis = plane.axis;
                double offset = MultiBounceSearch.planeOffset(plane);
                for (int j = 0; j < planes.length; j++) {
                    if (i == j) continue;
                    Plane next = planes[j];
                    double lo, hi;
                    if (next.axis == axis) {
                        lo = hi = MultiBounceSearch.planeOffset(next);
                    } else if (axis == (next.axis == 0 ? 1 : 0)) {
                        lo = next.minU; hi = next.maxU;
                    } else {
                        lo = next.minV; hi = next.maxV;
                    }
                    if (lo > offset + MultiBounceSearch.BEAM_PAD && hi <= MultiBounceSearch.BEAM_LIMIT) positive[i] |= 1 << j;
                    if (hi < offset - MultiBounceSearch.BEAM_PAD && lo >= -MultiBounceSearch.BEAM_LIMIT) negative[i] |= 1 << j;
                }
                opposing += Integer.bitCount(positive[i]) * Integer.bitCount(negative[i]);
            }
            long triples = (long) planes.length * (planes.length - 1) * (planes.length - 2) / 2;
            boolean useful = triples > 0 && opposing * 100L >= triples * 12L;
            positivePlanes = positive;
            negativePlanes = negative;
            staticSideUseful = useful;
            if (planes.length > MAX_MULTI_BOUNCE_PLANES) {
                thirdMasks = new int[stride * stride];
                int all = planes.length == 32 ? -1 : (1 << planes.length) - 1;
                for (int first = 0; first < planes.length; first++) {
                    for (int second = 0; second < planes.length; second++) {
                        int wrong = (positive[second] & (1 << first)) != 0 ? negative[second]
                                : (negative[second] & (1 << first)) != 0 ? positive[second] : 0;
                        thirdMasks[first * stride + second] = all & ~(wrong | (1 << second));
                    }
                }
            } else thirdMasks = null;
        }

        static CardinalVisibility create(Plane[] planes) {
            if (planes.length < 2 || planes.length > 32) return null;
            for (Plane plane : planes) {
                var c = plane.reference.center();
                if (plane.axis < 0 || Math.abs(c.x()) > MultiBounceSearch.BEAM_LIMIT || Math.abs(c.y()) > MultiBounceSearch.BEAM_LIMIT || Math.abs(c.z()) > MultiBounceSearch.BEAM_LIMIT) return null;
            }
            return new CardinalVisibility(planes);
        }

        private static long pack(int positive, int negative) {
            return (positive & 0xffffffffL) | ((long) negative << 32);
        }

        private long sides(int axis, double coordinate) {
            double[] sorted = offsets[axis];
            int lo = 0, hi = sorted.length;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (sorted[mid] < coordinate) lo = mid + 1;
                else hi = mid;
            }
            int positive = prefixes[axis][lo];

            int upper = lo < sorted.length && sorted[lo] == coordinate ? lo + 1 : lo;
            return pack(positive, masks[axis] & ~prefixes[axis][upper]);
        }

        long sides(double[] coordinates) {
            return sides(0, coordinates[0]) | sides(1, coordinates[1]) | sides(2, coordinates[2]);
        }

        long reflect(long previous, int axis, double coordinate) {
            long keep = ~pack(masks[axis], masks[axis]);
            return (previous & keep) | sides(axis, coordinate);
        }

        static int compatible(long source, long receiver) {
            long shared = source & receiver;
            return (int) shared | (int) (shared >>> 32);
        }
    }

    private static final PreparedSurfaces EMPTY_SURFACES = new PreparedSurfaces(new Plane[0], 0);

    private static final class Plane {
        final Surface reference;
        final int axis;
        final double offset, normalSign;
        final boolean fastCardinal;
        final long[] tileKeys;
        final IndexedSurface[] tiles;
        final IndexedSurface[] denseTiles;
        final long[] sparseTileMasks;
        final int[] sparseTilePrefix;
        final short[] sparseArea;
        final IndexedSurface[] sparseTiles;
        final int denseMinU, denseMinV, denseWidth, denseHeight;
        final IndexedSurface[] patches;
        final double minU, maxU, minV, maxV;
        final double maximumCoefficient;
        final int minimumIndex;
        final double[] generalBounds, generalAperture, localPatchBounds;

        Plane(List<IndexedSurface> faces, int axis) {
            reference = faces.getFirst().surface();
            this.axis = axis;
            var center = reference.center();
            var normal = reference.normal();
            offset = axis == 0 ? center.x() : axis == 1 ? center.y() : center.z();
            normalSign = axis == 0 ? normal.x() : axis == 1 ? normal.y() : normal.z();
            fastCardinal = axis >= 0 && Math.abs(center.x()) <= MultiBounceSearch.BEAM_LIMIT
                    && Math.abs(center.y()) <= MultiBounceSearch.BEAM_LIMIT && Math.abs(center.z()) <= MultiBounceSearch.BEAM_LIMIT;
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
            int minTileU = Integer.MAX_VALUE, minTileV = Integer.MAX_VALUE, maxTileU = Integer.MIN_VALUE, maxTileV = Integer.MIN_VALUE;
            for (long key : tileKeys) {
                int u = (int) (key >> 32), v = (int) key;
                minTileU = Math.min(minTileU, u); maxTileU = Math.max(maxTileU, u);
                minTileV = Math.min(minTileV, v); maxTileV = Math.max(maxTileV, v);
            }
            long width = (long) maxTileU - minTileU + 1, height = (long) maxTileV - minTileV + 1;
            if (tiles.length >= 4 && width > 0 && height > 0 && width <= 4096 && height <= 4096 && width * height <= 4096) {
                denseMinU = minTileU; denseMinV = minTileV;
                denseWidth = (int) width; denseHeight = (int) height;
                if (width * height <= 2L * tiles.length) {
                    denseTiles = new IndexedSurface[denseWidth * denseHeight];
                    for (int j = 0; j < tiles.length; j++) {
                        long key = tileKeys[j];
                        denseTiles[((int) (key >> 32) - denseMinU) * denseHeight + (int) key - denseMinV] = tiles[j];
                    }
                    sparseTileMasks = null; sparseTilePrefix = null; sparseTiles = null;
                } else {
                    denseTiles = null;
                    sparseTileMasks = new long[(denseWidth * denseHeight + 63) >>> 6];
                    for (long key : tileKeys) {
                        int cell = ((int) (key >> 32) - denseMinU) * denseHeight + (int) key - denseMinV;
                        sparseTileMasks[cell >>> 6] |= 1L << (cell & 63);
                    }
                    sparseTilePrefix = new int[sparseTileMasks.length];
                    for (int j = 1; j < sparseTileMasks.length; j++) sparseTilePrefix[j] = sparseTilePrefix[j - 1] + Long.bitCount(sparseTileMasks[j - 1]);
                    sparseTiles = new IndexedSurface[tiles.length];
                    for (int j = 0; j < tiles.length; j++) {
                        long key = tileKeys[j];
                        int cell = ((int) (key >> 32) - denseMinU) * denseHeight + (int) key - denseMinV;
                        int word = cell >>> 6;
                        sparseTiles[sparseTilePrefix[word] + Long.bitCount(sparseTileMasks[word] & ((1L << (cell & 63)) - 1L))] = tiles[j];
                    }
                }
            } else {
                denseMinU = denseMinV = denseWidth = denseHeight = 0;
                denseTiles = null;
                sparseTileMasks = null; sparseTilePrefix = null; sparseTiles = null;
            }

            patches = remaining.toArray(IndexedSurface[]::new);
            if (sparseTileMasks != null && patches.length == 0) {
                int stride = denseHeight + 1;
                sparseArea = new short[(denseWidth + 1) * stride];
                for (int u = 0; u < denseWidth; u++) {
                    int sum = 0;
                    for (int v = 0; v < denseHeight; v++) {
                        int cell = u * denseHeight + v;
                        sum += (int) ((sparseTileMasks[cell >>> 6] >>> (cell & 63)) & 1L);
                        sparseArea[(u + 1) * stride + v + 1] = (short) (sparseArea[u * stride + v + 1] + sum);
                    }
                }
            } else sparseArea = null;
            minU = bounded ? lowU - 1e-6 : Double.NEGATIVE_INFINITY;
            maxU = bounded ? highU + 1e-6 : Double.POSITIVE_INFINITY;
            minV = bounded ? lowV - 1e-6 : Double.NEGATIVE_INFINITY;
            maxV = bounded ? highV + 1e-6 : Double.POSITIVE_INFINITY;
            double[][] generic = axis < 0 ? generalBeamBounds(faces, reference) : null;
            generalBounds = generic == null ? null : generic[0];
            generalAperture = generic == null ? null : generic[1];
            double[] local = null;
            if (generalAperture != null && patches.length >= 2) {
                local = new double[patches.length * 4];
                var ru = reference.axisU(); var rv = reference.axisV();
                for (int j = 0; j < patches.length; j++) {
                    Surface patch = patches[j].surface();
                    var pu = patch.axisU(); var pv = patch.axisV();
                    boolean aligned = Math.abs(Math.abs(dot(pu, ru)) - 1.0) <= 1e-12 && Math.abs(Math.abs(dot(pv, rv)) - 1.0) <= 1e-12;
                    boolean swapped = Math.abs(Math.abs(dot(pu, rv)) - 1.0) <= 1e-12 && Math.abs(Math.abs(dot(pv, ru)) - 1.0) <= 1e-12;
                    if (!aligned && !swapped) { local = null; break; }

                    var pc = patch.center();
                    double x = pc.x() - center.x(), y = pc.y() - center.y(), z = pc.z() - center.z();
                    double u = Math.fma(x, ru.x(), Math.fma(y, ru.y(), z * ru.z()));
                    double v = Math.fma(x, rv.x(), Math.fma(y, rv.y(), z * rv.z()));
                    double w = aligned ? patch.halfWidth() : patch.halfHeight();
                    double h = aligned ? patch.halfHeight() : patch.halfWidth();
                    if (!(sameAxis(ru, aligned ? pu : pv) && sameAxis(rv, aligned ? pv : pu))) { local = null; break; }

                    local[4*j] = u - w - 0.01; local[4*j+1] = u + w + 0.01;
                    local[4*j+2] = v - h - 0.01; local[4*j+3] = v + h + 0.01;
                }
            }

            localPatchBounds = local;
        }

        private static boolean sameAxis(WavePathGeometry.Point a, WavePathGeometry.Point b) {
            return a.x() == b.x() && a.y() == b.y() && a.z() == b.z()
                    || a.x() == -b.x() && a.y() == -b.y() && a.z() == -b.z();
        }

        private static double dot(WavePathGeometry.Point a, WavePathGeometry.Point b) {
            return Math.fma(a.x(), b.x(), Math.fma(a.y(), b.y(), a.z() * b.z()));
        }

        private static boolean preciseBasis(Surface face) {
            var n = face.normal(); var u = face.axisU(); var v = face.axisV();
            return Math.abs(dot(n,n) - 1.0) <= 1e-12 && Math.abs(dot(u,u) - 1.0) <= 1e-12
                    && Math.abs(dot(v,v) - 1.0) <= 1e-12 && Math.abs(dot(n,u)) <= 1e-12
                    && Math.abs(dot(n,v)) <= 1e-12 && Math.abs(dot(u,v)) <= 1e-12;
        }

        private static double[][] generalBeamBounds(List<IndexedSurface> faces, Surface reference) {
            if (!preciseBasis(reference)) return null;
            double[] world = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                    Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
            double[] aperture = {Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY};
            var origin = reference.center();
            for (var indexed : faces) {
                var face = indexed.surface(); var c = face.center(); var u = face.axisU(); var v = face.axisV();
                if (!preciseBasis(face) || Math.abs(Math.abs(dot(face.normal(), reference.normal())) - 1.0) > 1e-12 || Math.abs(dot(u, reference.normal())) > 1e-12 || Math.abs(dot(v, reference.normal())) > 1e-12 || Math.abs(side(c.x(), c.y(), c.z(), reference)) > 1e-6 || face.halfWidth() > 1e7 || face.halfHeight() > 1e7) return null;
                for (int a : new int[]{-1, 1}) for (int b : new int[]{-1, 1}) {
                    double x = c.x() + a * face.halfWidth() * u.x() + b * face.halfHeight() * v.x();
                    double y = c.y() + a * face.halfWidth() * u.y() + b * face.halfHeight() * v.y();
                    double z = c.z() + a * face.halfWidth() * u.z() + b * face.halfHeight() * v.z();
                    if (!(Math.abs(x) <= 1e7 && Math.abs(y) <= 1e7 && Math.abs(z) <= 1e7)) return null;
                    world[0] = Math.min(world[0], x); world[3] = Math.max(world[3], x);
                    world[1] = Math.min(world[1], y); world[4] = Math.max(world[4], y);
                    world[2] = Math.min(world[2], z); world[5] = Math.max(world[5], z);
                    var ru = reference.axisU(); var rv = reference.axisV();
                    double pu = Math.fma(x - origin.x(), ru.x(), Math.fma(y - origin.y(), ru.y(), (z - origin.z()) * ru.z()));
                    double pv = Math.fma(x - origin.x(), rv.x(), Math.fma(y - origin.y(), rv.y(), (z - origin.z()) * rv.z()));
                    aperture[0] = Math.min(aperture[0], pu); aperture[1] = Math.max(aperture[1], pu);
                    aperture[2] = Math.min(aperture[2], pv); aperture[3] = Math.max(aperture[3], pv);
                }
            }
            for (int a = 0; a < 3; a++) { world[a] -= 0.001; world[a + 3] += 0.001; }
            return new double[][]{world, aperture};
        }

        private IndexedSurface tile(long u, long v, Profile profile, boolean dense) {
            if (u < Integer.MIN_VALUE || u > Integer.MAX_VALUE || v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) return null;
            if (profile != null) profile.patchTests.increment();
            if (dense && denseWidth != 0) {
                long du = u - denseMinU, dv = v - denseMinV;
                if (du < 0 || du >= denseWidth || dv < 0 || dv >= denseHeight) return null;
                int cell = (int) du * denseHeight + (int) dv;
                if (denseTiles != null) return denseTiles[cell];
                int word = cell >>> 6;
                long bit = 1L << (cell & 63), mask = sparseTileMasks[word];
                if ((mask & bit) == 0L) return null;
                return sparseTiles[sparseTilePrefix[word] + Long.bitCount(mask & (bit - 1L))];
            }

            int index = Arrays.binarySearch(tileKeys, tileKey((int) u, (int) v));
            return index < 0 ? null : tiles[index];
        }

        private int sparseRectangle(double u0, double u1, double v0, double v1) {
            double lowU = u0 - denseMinU - 0.001, highU = u1 - denseMinU + 0.001;
            double lowV = v0 - denseMinV - 0.001, highV = v1 - denseMinV + 0.001;
            if (highU < 0.0 || highV < 0.0 || lowU >= denseWidth || lowV >= denseHeight) return -1;
            boolean inside = lowU >= 0.0 && lowV >= 0.0 && highU < denseWidth && highV < denseHeight;
            int a = (int) Math.max(0.0, lowU), b = Math.min(denseWidth - 1, (int) highU);
            int c = (int) Math.max(0.0, lowV), d = Math.min(denseHeight - 1, (int) highV);
            if (a == b && c == d) {
                int cell = a * denseHeight + c;
                return (sparseTileMasks[cell >>> 6] & (1L << (cell & 63))) == 0L ? -1 : inside ? 1 : 0;
            }

            int stride = denseHeight + 1;
            int count = sparseArea[(b + 1) * stride + d + 1] - sparseArea[a * stride + d + 1]
                    - sparseArea[(b + 1) * stride + c] + sparseArea[a * stride + c];
            if (count == 0) return -1;
            return inside && count == (b - a + 1) * (d - c + 1) ? 1 : 0;
        }

        private boolean hasSparseTileAt(double u, double v) {
            if (!(u >= denseMinU && u <= (double) denseMinU + denseWidth && v >= denseMinV && v <= (double) denseMinV + denseHeight)) return false;
            int iu = (int) Math.floor(u), iv = (int) Math.floor(v);
            if (u == iu || v == iv) return tileFaceAt(u, v, null, true) != null;
            int cell = (iu - denseMinU) * denseHeight + iv - denseMinV;
            return (sparseTileMasks[cell >>> 6] & (1L << (cell & 63))) != 0L;
        }

        private IndexedSurface tileFaceAt(double u, double v, Profile profile, boolean dense) {
            if (dense && patches.length == 0 && (u < minU || u > maxU || v < minV || v > maxV)) return null;
            IndexedSurface best = null;
            double floorU = Math.floor(u), floorV = Math.floor(v);
            if (floorU >= (double) Integer.MIN_VALUE && floorU <= (double) Integer.MAX_VALUE + 1.0 && floorV >= (double) Integer.MIN_VALUE && floorV <= (double) Integer.MAX_VALUE + 1.0) {
                long iu = (long) floorU, iv = (long) floorV;
                best = tile(iu, iv, profile, dense);
                if (u == floorU) best = stronger(best, tile(iu - 1, iv, profile, dense));
                if (v == floorV) best = stronger(best, tile(iu, iv - 1, profile, dense));
                if (u == floorU && v == floorV) best = stronger(best, tile(iu - 1, iv - 1, profile, dense));
            }
            return best;
        }

        IndexedSurface faceAt(double x, double y, double z, Profile profile) {
            return faceAt(x, y, z, profile, false);
        }

        IndexedSurface faceAt(double x, double y, double z, Profile profile, boolean dense) {
            IndexedSurface best = null;
            if (dense && patches.length != 0 && axis >= 0 && Double.isFinite(minU)) {
                double u = tangentU(axis, x, y, z), v = tangentV(axis, x, y, z);
                if (u < minU || u > maxU || v < minV || v > maxV) return null;
            }
            if (tiles.length != 0) {
                double u = tangentU(axis, x, y, z), v = tangentV(axis, x, y, z);
                best = tileFaceAt(u, v, profile, dense);
            }
            double lu = 0.0, lv = 0.0;
            double[] local = dense ? localPatchBounds : null;
            if (local != null && Math.abs(x) <= 1e8 && Math.abs(y) <= 1e8 && Math.abs(z) <= 1e8) {
                var origin = reference.center(); var u = reference.axisU(); var v = reference.axisV();
                double dx = x - origin.x(), dy = y - origin.y(), dz = z - origin.z();
                lu = Math.fma(dx, u.x(), Math.fma(dy, u.y(), dz * u.z()));
                lv = Math.fma(dx, v.x(), Math.fma(dy, v.y(), dz * v.z()));
                if (lu < generalAperture[0] - 0.01 || lu > generalAperture[1] + 0.01 || lv < generalAperture[2] - 0.01 || lv > generalAperture[3] + 0.01) return best;
            } else local = null;
            for (int i = 0; i < patches.length; i++) {
                if (local != null && (lu < local[4*i] || lu > local[4*i+1] || lv < local[4*i+2] || lv > local[4*i+3])) continue;
                IndexedSurface patch = patches[i];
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

    public static final class PreparedCoplanarGroups {
        private final Plane[] planes;
        private final int firstIndex, endIndex;
        private final int[] rigidThirdRejected;

        private PreparedCoplanarGroups(Plane[] planes, int firstIndex, int endIndex, int[] rigidThirdRejected) {
            this.planes = planes;
            this.firstIndex = firstIndex;
            this.endIndex = endIndex;
            this.rigidThirdRejected = rigidThirdRejected;
        }

        public int endIndex() { return endIndex; }
    }

    public static PreparedCoplanarGroups prepareCoplanarGroups(List<? extends List<Surface>> groups, int firstIndex) {
        return prepareCoplanarGroups(groups, firstIndex, null);
    }

    public static PreparedCoplanarGroups prepareCoplanarGroups(List<? extends List<Surface>> groups, int firstIndex, RigidVisibility localVisibility) {
        Objects.requireNonNull(groups);
        if (firstIndex < 0) throw new IllegalArgumentException("Invalid first surface index");
        List<Plane> planes = new ArrayList<>(groups.size());
        int index = firstIndex;
        for (var group : groups) {
            List<IndexedSurface> faces = new ArrayList<>(group.size());
            for (Surface surface : group) {
                Objects.requireNonNull(surface);
                int faceIndex = index;
                index = Math.incrementExact(index);
                if (surface.reflectionCoefficient() != 0.0) faces.add(new IndexedSurface(surface, faceIndex));
            }
            if (!faces.isEmpty()) planes.add(new Plane(faces, -1));
        }
        var array = planes.toArray(Plane[]::new);
        return new PreparedCoplanarGroups(array, firstIndex, index, verifiedRigidRejections(array, localVisibility));
    }

    public static final class RigidVisibility {
        private final int[] positive, negative;
        private RigidVisibility(int[] positive, int[] negative) { this.positive = positive; this.negative = negative; }
    }

    public static RigidVisibility compileRigidVisibility(List<? extends List<Surface>> groups) {
        if (groups.size() < 3 || groups.size() > MAX_MULTI_BOUNCE_PLANES) return null;
        var references = new ArrayList<Surface>(groups.size());
        var boxes = new ArrayList<double[]>(groups.size());
        WavePathGeometry.Point origin = null;
        for (var group : groups) for (var face : group) if (face.reflectionCoefficient() != 0.0) {
            origin = face.center(); break;
        }
        if (origin == null) return null;
        for (var group : groups) {
            Surface reference = null;
            double[] box = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                    Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
            for (var face : group) {
                if (face.reflectionCoefficient() == 0.0) continue;
                if (reference == null) reference = face;
                var c = face.center(); var u = face.axisU(); var v = face.axisV();
                double x = c.x() - origin.x(), y = c.y() - origin.y(), z = c.z() - origin.z();
                double ex = Math.abs(u.x()) * face.halfWidth() + Math.abs(v.x()) * face.halfHeight();
                double ey = Math.abs(u.y()) * face.halfWidth() + Math.abs(v.y()) * face.halfHeight();
                double ez = Math.abs(u.z()) * face.halfWidth() + Math.abs(v.z()) * face.halfHeight();
                box[0] = Math.min(box[0], x-ex); box[3] = Math.max(box[3], x+ex);
                box[1] = Math.min(box[1], y-ey); box[4] = Math.max(box[4], y+ey);
                box[2] = Math.min(box[2], z-ez); box[5] = Math.max(box[5], z+ez);
            }
            if (reference != null) { references.add(reference); boxes.add(box); }
        }
        int count = references.size();
        if (count < 3) return null;
        int[] positive = new int[count], negative = new int[count];
        boolean useful = false;
        for (int middle = 0; middle < count; middle++) {
            var ref = references.get(middle); var center = ref.center();
            double x = center.x()-origin.x(), y = center.y()-origin.y(), z = center.z()-origin.z();
            if (!(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z))) continue;
            var relative = new WavePathGeometry.Point(x,y,z);
            for (int other = 0; other < count; other++) {
                if (other == middle) continue;
                double[] box = boxes.get(other);
                double lo = MultiBounceSearch.projectionBound(box,relative,ref.normal(),false);
                double hi = MultiBounceSearch.projectionBound(box,relative,ref.normal(),true);
                if (lo > .02) positive[middle] |= 1 << other;
                else if (hi < -.02) negative[middle] |= 1 << other;
            }
            useful |= positive[middle] != 0 && negative[middle] != 0;
        }
        return useful ? new RigidVisibility(positive, negative) : null;
    }

    private static int strictPlaneSide(Plane middle, Plane other, double[] bounds) {
        if (middle.axis < 0 && middle.generalBounds == null || other.axis < 0 && other.generalBounds == null) return 0;
        MultiBounceSearch.bounds(other, bounds);
        for (double v : bounds) if (!(Math.abs(v) <= MultiBounceSearch.BEAM_LIMIT)) return 0;
        var c = middle.reference.center(); var n = middle.reference.normal();
        double lo = MultiBounceSearch.projectionBound(bounds,c,n,false);
        double hi = MultiBounceSearch.projectionBound(bounds,c,n,true);
        return lo > .02 ? 1 : hi < -.02 ? -1 : 0;
    }

    private static int[] verifiedRigidRejections(Plane[] planes, RigidVisibility local) {
        int count = planes.length;
        if (local == null || local.positive.length != count || count > MAX_MULTI_BOUNCE_PLANES) return null;
        int[] rejected = new int[count * count];
        double[] bounds = new double[6];
        boolean useful = false;
        for (int middle = 0; middle < count; middle++) {
            if (local.positive[middle] == 0 || local.negative[middle] == 0) continue;
            int positive = 0, negative = 0;
            for (int remaining = local.positive[middle] | local.negative[middle]; remaining != 0; remaining &= remaining - 1) {
                int other = Integer.numberOfTrailingZeros(remaining);
                int side = strictPlaneSide(planes[middle], planes[other], bounds);
                if (side > 0 && (local.positive[middle] & 1 << other) != 0) positive |= 1 << other;
                if (side < 0 && (local.negative[middle] & 1 << other) != 0) negative |= 1 << other;
            }
            if (positive == 0 || negative == 0) continue;
            useful = true;
            for (int bits = positive; bits != 0; bits &= bits - 1) rejected[Integer.numberOfTrailingZeros(bits)*count+middle] = negative;
            for (int bits = negative; bits != 0; bits &= bits - 1) rejected[Integer.numberOfTrailingZeros(bits)*count+middle] = positive;
        }
        return useful ? rejected : null;
    }

    public static PreparedSurfaces combinePreparedCoplanarGroups(PreparedSurfaces base, List<PreparedCoplanarGroups> groups) {
        Objects.requireNonNull(base);
        Objects.requireNonNull(groups);
        if (groups.isEmpty()) return base;
        int index = base.surfaceCount;
        int count = base.planes.length;
        for (var group : groups) {
            if (group.firstIndex != index) throw new IllegalArgumentException("Noncontiguous surface indices");
            index = group.endIndex;
            count = Math.addExact(count, group.planes.length);
        }
        Plane[] planes = Arrays.copyOf(base.planes, count);
        int at = base.planes.length;
        int[] rejected = null;
        for (var group : groups) {
            System.arraycopy(group.planes, 0, planes, at, group.planes.length);
            if (count <= MAX_MULTI_BOUNCE_PLANES && group.rigidThirdRejected != null) {
                if (rejected == null) rejected = new int[count * count];
                int size = group.planes.length;
                for (int first = 0; first < size; first++) for (int middle = 0; middle < size; middle++)
                    rejected[(at+first)*count+at+middle] = group.rigidThirdRejected[first*size+middle] << at;
            }
            at += group.planes.length;
        }
        return new PreparedSurfaces(planes, index, rejected);
    }

    public static PreparedSurfaces prepareSurfacesWithCoplanarGroups(PreparedSurfaces base, List<? extends List<Surface>> groups) {
        Objects.requireNonNull(base);
        Objects.requireNonNull(groups);
        if (groups.isEmpty()) return base;
        return combinePreparedCoplanarGroups(base, List.of(prepareCoplanarGroups(groups, base.surfaceCount)));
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
            return String.format(Locale.ROOT, "calls=%d sampled=%d directOnly=%d surfacesAvailable=%d planesChecked=%d planesSkipped=%d patchTests=%d certifiedFaceHits=%d boundCandidates=%d resolvedCandidates=%d candidates=%d reflectedPaths=%d transmissionRejected=%d " + "avgTotalUs=%.3f avgCandidatesUs=%.3f avgSelectionUs=%.3f avgTransmissionUs=%.3f avgCombineUs=%.3f fusedDirectSamples=%d avgFusedDirectUs=%.3f fusedDirectOnly=%d regionSamples=%d avgRegionSelectionUs=%.3f", evaluations.sum(), sampled, directOnly.sum(), surfacesAvailable.sum(), planesExamined.sum(), planesSkipped.sum(), patchTests.sum(), certifiedFaceHits.sum(), boundCandidates.sum(), resolvedCandidates.sum(), candidatesAccepted.sum(), pathsAccepted.sum(), rejectedTransmission.sum(), totalNanos.sum() * scale, candidateNanos.sum() * scale, sortNanos.sum() * scale, transmissionNanos.sum() * scale, combineNanos.sum() * scale, fusedDirectSamples.sum(), fusedDirectSamples.sum() == 0 ? 0.0 : fusedDirectNanos.sum() / (1000.0 * fusedDirectSamples.sum()), fusedDirectOnly.sum(), regionSamples.sum(), regionSamples.sum() == 0 ? 0.0 : regionNanos.sum() / (1000.0 * regionSamples.sum()));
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
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, maxPaths == 1 || sourceAmplitude == 0.0 ? EMPTY_SURFACES : prepareSurfaces(surfaces), transmission);
    }

    public static Result evaluatePrepared(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission) {
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, surfaces, transmission, false, Double.NaN, 0.0);
    }

    public static Result evaluatePreparedWithDirectArrival(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission, double directAmplitude, double directDelaySeconds) {
        return evaluatePreparedWithDirectArrival(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, surfaces, transmission, directAmplitude, directDelaySeconds, null);
    }

    public static Result evaluatePreparedWithDirectArrival(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission, double directAmplitude, double directDelaySeconds, ArrivalConsumer arrivals) {
        return evaluatePreparedWithDirectArrival(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, surfaces, transmission, directAmplitude, directDelaySeconds, arrivals, true);
    }

    private static Result evaluatePreparedWithDirectArrival(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission, double directAmplitude, double directDelaySeconds, ArrivalConsumer arrivals, boolean combine) {
        if ((!Double.isNaN(directAmplitude) && (!Double.isFinite(directAmplitude) || directAmplitude < 0.0)) || !Double.isFinite(directDelaySeconds) || directDelaySeconds < 0.0) {
            throw new IllegalArgumentException("Invalid direct arrival");
        }
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, surfaces, transmission, true, directAmplitude, directDelaySeconds, null, 0, 0, null, 0, null, null, false, Double.NEGATIVE_INFINITY, arrivals, combine);
    }

    public static Result evaluatePreparedWithBounces(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, int maxBounces, PreparedSurfaces surfaces, PathTransmission transmission, double directAmplitude, double directDelaySeconds, PathArrivalConsumer arrivals) {
        return evaluatePreparedWithBounces(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, maxBounces, surfaces, transmission, directAmplitude, directDelaySeconds, arrivals, true);
    }

    public static void visitPreparedWithBounces(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, int maxBounces, PreparedSurfaces surfaces, PathTransmission transmission, double directAmplitude, double directDelaySeconds, PathArrivalConsumer arrivals) {
        Objects.requireNonNull(arrivals);
        evaluatePreparedWithBounces(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, maxBounces, surfaces, transmission, directAmplitude, directDelaySeconds, arrivals, false);
    }

    private static Result evaluatePreparedWithBounces(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, int maxBounces, PreparedSurfaces surfaces, PathTransmission transmission, double directAmplitude, double directDelaySeconds, PathArrivalConsumer arrivals, boolean combine) {
        return evaluatePreparedWithBounces(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, maxBounces, surfaces, transmission, directAmplitude, directDelaySeconds, arrivals, combine, null, false);
    }

    static void visitWithGeometryTrace(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double sourceAmplitude, int maxPaths, int maxBounces, PreparedSurfaces surfaces, PathTransmission transmission, DepthArrivalConsumer arrivals, ReflectionGeometryTrace trace, boolean recording) {
        evaluatePreparedWithBounces(transmitter, receiver, 1.0, 1.0, sourceAmplitude, 0.0, maxPaths, maxBounces, surfaces, transmission, 0.0, 0.0, arrivals, false, trace, recording);
    }

    private static Result evaluatePreparedWithBounces(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, int maxBounces, PreparedSurfaces surfaces, PathTransmission transmission, double directAmplitude, double directDelaySeconds, PathArrivalConsumer arrivals, boolean combine, ReflectionGeometryTrace trace, boolean recording) {
        if (maxBounces < 1 || maxBounces > MAX_REFLECTION_BOUNCES) throw new IllegalArgumentException("Invalid reflection bounce limit");
        if (maxBounces == 1 || maxPaths == 1 || sourceAmplitude == 0.0) {
            ArrivalConsumer single = arrivals == null ? null : arrivals instanceof DepthArrivalConsumer consumer ? consumer : arrivals instanceof SelectedPathArrivalConsumer selected ? selected : new ArrivalConsumer() {
                @Override
                public boolean include(int index, double x, double y, double z) {
                    return arrivals.includeSingle(index, x, y, z);
                }

                @Override
                public void accept(int index, double x, double y, double z, double amplitude, double delay, double phase) {
                    arrivals.acceptSingle(index, x, y, z, amplitude, delay, phase);
                }
            };
            return evaluatePreparedWithDirectArrival(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, surfaces, transmission, directAmplitude, directDelaySeconds, single, combine);
        }
        if (!(Double.isFinite(frequencyHz) && frequencyHz > 0.0 && Double.isFinite(propagationSpeed) && propagationSpeed > 0.0 && Double.isFinite(sourceAmplitude) && sourceAmplitude >= 0.0 && Double.isFinite(initialPhaseRadians) && maxPaths >= 2 && maxPaths <= 8 && Double.isFinite(directDelaySeconds) && directDelaySeconds >= 0.0 && (Double.isNaN(directAmplitude) || Double.isFinite(directAmplitude) && directAmplitude >= 0.0))) {
            throw new IllegalArgumentException("Invalid wave path parameters");
        }

        var workspace = MULTI_BOUNCE_WORKSPACE.get();
        if (workspace.inUse) workspace = new MultiBounceSearch();
        workspace.inUse = true;
        var timing = SEARCH_PROFILE.get();
        long preparedStarted = timing == null ? 0L : System.nanoTime();
        try {
            workspace.reset(transmitter, receiver, sourceAmplitude, maxPaths - 1, maxBounces, transmission, arrivals);
            workspace.geometryTrace = trace != null && !trace.proofOnly() ? trace : null;
            workspace.emptyProofTrace = trace != null && trace.proofOnly() && recording ? trace : null;
            workspace.recordGeometry = recording;
            workspace.traceRanked = false;
            workspace.geometryKey = -1;
            workspace.prepareImages(surfaces, transmitter);
            var accumulator = workspace.accumulator;
            if (Double.isFinite(directAmplitude) && directAmplitude > 0.0) {
                if (combine) accumulator.add(directAmplitude, frequencyHz, directDelaySeconds, initialPhaseRadians);
                if (arrivals != null) arrivals.accept(List.of(), directAmplitude, directDelaySeconds, initialPhaseRadians);
            }
            var profile = workspace.profile;
            long start = profile == null ? 0L : System.nanoTime();
            if (profile != null) profile.prepareNanos += start - preparedStarted;
            if (!workspace.emptyRegionalSearch()) {
                for (int p = 0; p < surfaces.planes.length && !workspace.aborted; p++) workspace.single(surfaces.planes[p], p);
                if (profile != null) profile.singleNanos += System.nanoTime() - start;
                if (!workspace.aborted) workspace.multiple(surfaces.planes);
            }
            if (profile != null) { profile.searchNanos += System.nanoTime() - start; start = System.nanoTime(); }
            for (int i = 0; i < workspace.bestCount && !workspace.aborted; i++) {
                double delay = workspace.bestDistance[i] / propagationSpeed;
                double offset = initialPhaseRadians + (workspace.bestCoefficient[i] < 0.0 ? Math.PI : 0.0);
                double amplitude = workspace.bestAmplitude[i];
                if (combine) accumulator.add(amplitude, frequencyHz, delay, offset);
                if (workspace.depthArrivals != null && workspace.selectedArrivals == null) workspace.depthArrivals.acceptDepth(workspace.bestDepth[i], amplitude, delay, offset);
                else if (workspace.selectedArrivals != null) workspace.selectedArrivals.acceptSelected(workspace.bestDepth[i], workspace.bestSurfaceIndices, workspace.bestCoordinates, i * MAX_REFLECTION_BOUNCES, amplitude, delay, offset);
                else if (arrivals != null) arrivals.acceptTagged(workspace.bestBounces[i], workspace.bestTags[i], amplitude, delay, offset);
            }
            var result = combine ? finish(accumulator, null, 0) : null;
            if (profile != null) profile.combineNanos += System.nanoTime() - start;
            return result;
        } finally {
            workspace.release();
        }
    }

    public static final class SearchProfile implements AutoCloseable {
        private long terminalSideRejected, beamRejected, beamPlans, beamTested, regionRejected, regionPlans;
        private long regionActivePairs, terminalFirstPairs, lazyTerminalChecks, lazyTerminalMisses, regionImageHits, largeSelectionHits, largeSelectionChanges;
        private long pairs, singles, branches, amplitudeRejected, distanceBoundRejected, samePlaneRejected, imageHits, imageMisses, uncachedImages;
        private long evaluated, sideRejected, imageDistanceRejected, faceRejected, geometryRejected, amplitudeAfterGeometryRejected;
        private long transmissionRejected, filterRejected, selected, searchNanos, geometryNanos, transmissionNanos, selectionNanos, combineNanos;
        private long prepareNanos, rankingNanos, singleNanos;
        private long jointPhysicalNanos, jointPhysicalInCombineNanos, jointTopologyGroups, jointTopologyLanes, jointScalarCandidates;
        private long jointDetailSequence, jointDetailSamples, jointDetailCandidates, jointDetailNanos, jointDetailSeedNanos, jointDetailPrepareNanos, jointDetailSolveNanos, jointDetailValidateNanos, jointDetailEvaluateNanos, jointDetailCollections, jointDetailSolverCalls, jointDetailSolverLanes, jointDetailSharedLanes, jointDetailPlanarPaths, jointDetailAllocatedBytes, jointDetailAllocatedCandidates, jointDetailAllocationSamples, jointDetailAccumulationNanos;
        private long jointReceptionSequence, jointReceptionAllocationSamples, jointReceptionAllocatedPairs, jointReceptionAllocatedBytes;
        private final long[] attemptedDepth = new long[MAX_REFLECTION_BOUNCES + 1];

        public long pairs() { return pairs; }
        public long prepareNanos() { return prepareNanos; }
        public long searchNanos() { return searchNanos; }
        public long rankingNanos() { return rankingNanos; }
        public long singleNanos() { return singleNanos; }
        public long geometryNanos() { return geometryNanos; }
        public long transmissionNanos() { return transmissionNanos; }
        public long selectionNanos() { return selectionNanos; }
        public long combineNanos() { return combineNanos; }
        public long jointPhysicalNanos() { return jointPhysicalNanos; }
        public long jointPhysicalInCombineNanos() { return jointPhysicalInCombineNanos; }
        public long jointTopologyGroups() { return jointTopologyGroups; }
        public long jointTopologyLanes() { return jointTopologyLanes; }
        public long jointScalarCandidates() { return jointScalarCandidates; }

        public void recordJointPhysicalNanos(long nanos, boolean insideCombine) {
            jointPhysicalNanos += nanos;
            if (insideCombine) jointPhysicalInCombineNanos += nanos;
        }

        public void recordJointTopologyGroup(int lanes) {
            jointTopologyGroups++;
            jointTopologyLanes += lanes;
        }

        public void recordJointScalarCandidate() { jointScalarCandidates++; }

        public boolean sampleJointDetail() { return jointDetailSequence++ % 17 == 0; }

        public long jointDetailAllocated() {
            var bean = JointAllocation.BEAN;
            return bean == null ? -1L : bean.getThreadAllocatedBytes(Thread.currentThread().threadId());
        }

        public void recordJointDetail(long candidates, long nanos, long seed, long preparation, long solve, long validation, long evaluation, long collections, long solverCalls, long solverLanes, long sharedLanes, long planarPaths, long accumulation, long allocated) {
            jointDetailSamples++;
            jointDetailCandidates += candidates;
            jointDetailNanos += nanos;
            jointDetailSeedNanos += seed;
            jointDetailPrepareNanos += preparation;
            jointDetailSolveNanos += solve;
            jointDetailValidateNanos += validation;
            jointDetailEvaluateNanos += evaluation;
            jointDetailCollections += collections;
            jointDetailSolverCalls += solverCalls;
            jointDetailSolverLanes += solverLanes;
            jointDetailSharedLanes += sharedLanes;
            jointDetailPlanarPaths += planarPaths;
            jointDetailAccumulationNanos += accumulation;
            if (allocated >= 0L) {
                jointDetailAllocatedBytes += allocated;
                jointDetailAllocatedCandidates += candidates;
                jointDetailAllocationSamples++;
            }
        }

        public long beginJointReceptionAllocation() {
            return jointReceptionSequence++ % 17 == 0 ? jointDetailAllocated() : -1L;
        }

        public void endJointReceptionAllocation(long before, int pairs) {
            long after = jointDetailAllocated();
            if (before < 0L || after < before) return;
            jointReceptionAllocationSamples++;
            jointReceptionAllocatedPairs += pairs;
            jointReceptionAllocatedBytes += after - before;
        }

        public long[] jointDetailTotals() {
            return new long[]{jointDetailSamples, jointDetailCandidates, jointDetailNanos, jointDetailSeedNanos, jointDetailPrepareNanos, jointDetailSolveNanos, jointDetailValidateNanos, jointDetailEvaluateNanos, jointDetailCollections, jointDetailSolverCalls, jointDetailSolverLanes, jointDetailSharedLanes, jointDetailPlanarPaths, jointDetailAllocatedBytes, jointDetailAllocatedCandidates, jointDetailAllocationSamples, jointDetailAccumulationNanos, jointReceptionAllocationSamples, jointReceptionAllocatedPairs, jointReceptionAllocatedBytes};
        }

        private static final class JointAllocation {
            private static final com.sun.management.ThreadMXBean BEAN = java.lang.management.ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled() ? bean : null;
        }
        public long evaluated() { return evaluated; }
        public long sideRejected() { return sideRejected; }
        public long faceRejected() { return faceRejected; }
        public long geometryRejected() { return geometryRejected; }
        public long selected() { return selected; }
        public long beamRejected() { return beamRejected; }
        public long regionRejected() { return regionRejected; }
        public long terminalSideRejected() { return terminalSideRejected; }
        public long distanceRejected() { return distanceBoundRejected + imageDistanceRejected; }
        public long amplitudeRejected() { return amplitudeRejected + amplitudeAfterGeometryRejected; }

        private SearchProfile() {}

        @Override
        public void close() {
            if (SEARCH_PROFILE.get() != this) throw new IllegalStateException("Reflection profile is not active on this thread");
            SEARCH_PROFILE.remove();
        }

        public String summary() {
            double scale = pairs == 0 ? 0.0 : 1.0 / (pairs * 1000.0);
            return String.format(Locale.ROOT, "pairs=%d singles=%d branches=%d iteratedBranches=%d samePlaneRejected=%d beamRejected=%d beamPlans=%d beamTested=%d regionRejected=%d regionPlans=%d regionActivePairs=%d terminalFirstPairs=%d lazyTerminalChecks=%d lazyTerminalMisses=%d regionImageHits=%d largeSelectionHits=%d largeSelectionChanges=%d terminalSideRejected=%d imageHits=%d imageMisses=%d uncachedImages=%d amplitudeRejected=%d distanceBoundRejected=%d evaluated=%d attemptedDepth=%s sideRejected=%d imageDistanceRejected=%d faceRejected=%d geometryRejected=%d amplitudeAfterGeometryRejected=%d transmissionRejected=%d filterRejected=%d selected=%d avgSearchUs=%.3f avgGenerationUs=%.3f avgGeometryUs=%.3f avgTransmissionUs=%.3f avgSelectionUs=%.3f avgCombineDeliveryUs=%.3f", pairs, singles, branches, branches - samePlaneRejected - beamRejected - regionRejected - terminalSideRejected, samePlaneRejected, beamRejected, beamPlans, beamTested, regionRejected, regionPlans, regionActivePairs, terminalFirstPairs, lazyTerminalChecks, lazyTerminalMisses, regionImageHits, largeSelectionHits, largeSelectionChanges, terminalSideRejected, imageHits, imageMisses, uncachedImages, amplitudeRejected, distanceBoundRejected, evaluated, Arrays.toString(attemptedDepth), sideRejected, imageDistanceRejected, faceRejected, geometryRejected, amplitudeAfterGeometryRejected, transmissionRejected, filterRejected, selected, searchNanos * scale, Math.max(0L, searchNanos - geometryNanos - transmissionNanos - selectionNanos) * scale, geometryNanos * scale, transmissionNanos * scale, selectionNanos * scale, combineNanos * scale);
        }
    }

    private static final ThreadLocal<SearchProfile> SEARCH_PROFILE = new ThreadLocal<>();
    private static final ThreadLocal<CacheProfile> CACHE_PROFILE = new ThreadLocal<>();

    public static SearchProfile currentSearchProfile() { return SEARCH_PROFILE.get(); }

    public static final class CacheProfile implements AutoCloseable {
        private long pairs, repeatedSourcePairs, imageReusePairs, beamReusePairs, wideCachePairs, evaluations, imageHits, imageMisses, uncachedImages, selectionChanges, wideSelectionChanges;
        private long staticSidePairs, staticSidePruned, cardinalVisibilityPairs, cardinalVisibilityPruned;
        private long regionalPlans, regionalHits, regionalPruned, regionalEmptyHits, rigidPrefixPruned;
        private long cacheCreditPairs, compiledPrefixPlans, compiledPrefixPruned, groupPlans, groupRejected, groupPairs, groupTerminalReuse, groupReceiverTests, groupRegionTests, groupRegionRejected, groupRegionAccepted;

        private CacheProfile() {}

        public long pairs() { return pairs; }
        public long repeatedSourcePairs() { return repeatedSourcePairs; }
        public long imageReusePairs() { return imageReusePairs; }
        public long beamReusePairs() { return beamReusePairs; }
        public long wideCachePairs() { return wideCachePairs; }
        public long evaluations() { return evaluations; }
        public long imageHits() { return imageHits; }
        public long imageMisses() { return imageMisses; }
        public long uncachedImages() { return uncachedImages; }
        public long selectionChanges() { return selectionChanges; }
        public long wideSelectionChanges() { return wideSelectionChanges; }
        public long staticSidePairs() { return staticSidePairs; }
        public long staticSidePruned() { return staticSidePruned; }
        public long cardinalVisibilityPairs() { return cardinalVisibilityPairs; }
        public long cardinalVisibilityPruned() { return cardinalVisibilityPruned; }
        public long cacheCreditPairs() { return cacheCreditPairs; }
        public long compiledPrefixPlans() { return compiledPrefixPlans; }
        public long compiledPrefixPruned() { return compiledPrefixPruned; }
        public long groupPlans() { return groupPlans; }
        public long groupRejected() { return groupRejected; }
        public long groupPairs() { return groupPairs; }
        public long groupTerminalReuse() { return groupTerminalReuse; }
        public long groupReceiverTests() { return groupReceiverTests; }
        public long groupRegionTests() { return groupRegionTests; }
        public long groupRegionRejected() { return groupRegionRejected; }
        public long groupRegionAccepted() { return groupRegionAccepted; }
        public long regionalPlans() { return regionalPlans; }
        public long regionalHits() { return regionalHits; }
        public long regionalPruned() { return regionalPruned; }
        public long rigidPrefixPruned() { return rigidPrefixPruned; }
        public long regionalEmptyHits() { return regionalEmptyHits; }

        @Override
        public void close() {
            if (CACHE_PROFILE.get() != this) throw new IllegalStateException("Reflection cache profiling is not active on this thread");
            CACHE_PROFILE.remove();
        }
    }

    public static CacheProfile beginCacheProfiling() {
        if (CACHE_PROFILE.get() != null) throw new IllegalStateException("Reflection cache profiling is already active on this thread");
        var profile = new CacheProfile();
        CACHE_PROFILE.set(profile);
        return profile;
    }

    public static SearchProfile beginSearchProfiling() {
        if (SEARCH_PROFILE.get() != null) throw new IllegalStateException("Reflection profiling is already active on this thread");
        var profile = new SearchProfile();
        SEARCH_PROFILE.set(profile);
        return profile;
    }

    private static final ThreadLocal<ReceiverGroup> RECEIVER_GROUP = new ThreadLocal<>();

    public static final class ReceiverGroup implements AutoCloseable {
        private final WavePathGeometry.Point[] positions;
        private final double[][] coordinates;
        private final boolean bounded, hierarchical, jointOnly;
        private final long[] nodeMasks = new long[15];
        private final double[][] nodeMin = new double[15][3], nodeMax = new double[15][3];
        private int row;

        private ReceiverGroup(WavePathGeometry.Point[] positions, boolean hierarchical, boolean jointOnly) {
            this.hierarchical = hierarchical;
            this.jointOnly = jointOnly;
            this.positions = positions.clone();
            this.coordinates = new double[positions.length][3];
            boolean valid = true;
            for (int i = 0; i < positions.length; i++) {
                var position = Objects.requireNonNull(positions[i]);
                coordinates[i][0] = position.x();
                coordinates[i][1] = position.y();
                coordinates[i][2] = position.z();
                valid &= Math.abs(position.x()) <= MultiBounceSearch.BEAM_LIMIT && Math.abs(position.y()) <= MultiBounceSearch.BEAM_LIMIT && Math.abs(position.z()) <= MultiBounceSearch.BEAM_LIMIT;
            }
            bounded = valid;
            if (hierarchical && bounded && positions.length >= 16) {
                int[] order = new int[positions.length];
                for (int i = 0; i < order.length; i++) order[i] = i;
                buildNode(order, 0, order.length, 0);
            }
        }

        private void buildNode(int[] order, int from, int to, int node) {
            double[] low = nodeMin[node], high = nodeMax[node];
            Arrays.fill(low, Double.POSITIVE_INFINITY);
            Arrays.fill(high, Double.NEGATIVE_INFINITY);
            long bits = 0L;
            for (int i = from; i < to; i++) {
                int row = order[i];
                bits |= 1L << row;
                for (int a = 0; a < 3; a++) {
                    low[a] = Math.min(low[a], coordinates[row][a]);
                    high[a] = Math.max(high[a], coordinates[row][a]);
                }
            }
            nodeMasks[node] = bits;
            if (to - from < 32 || node >= 7) return;
            int split = 0;
            for (int a = 1; a < 3; a++) if (high[a] - low[a] > high[split] - low[split]) split = a;
            for (int i = from + 1; i < to; i++) {
                int value = order[i], j = i;
                while (j > from && coordinates[order[j - 1]][split] > coordinates[value][split]) {
                    order[j] = order[j - 1];
                    j--;
                }
                order[j] = value;
            }
            int middle = (from + to) >>> 1;
            buildNode(order, from, middle, node * 2 + 1);
            buildNode(order, middle, to, node * 2 + 2);
        }

        public void select(int row) {
            Objects.checkIndex(row, positions.length);
            this.row = row;
        }

        public WavePathGeometry.Point selectPosition(int row) {
            select(row);
            return positions[row];
        }

        @Override
        public void close() {
            if (RECEIVER_GROUP.get() != this) throw new IllegalStateException("Receiver group is not active on this thread");
            RECEIVER_GROUP.remove();
            MultiBounceSearch workspace = MULTI_BOUNCE_WORKSPACE.get();
            if (workspace.maskGroup == this) workspace.maskGroup = null;

        }
    }

    public static ReceiverGroup beginReceiverGroup(WavePathGeometry.Point[] positions) {
        return beginReceiverGroup(positions, true);
    }

    public static ReceiverGroup beginReceiverGroup(WavePathGeometry.Point[] positions, boolean hierarchical) {
        if (positions.length < 1 || positions.length > 64 || RECEIVER_GROUP.get() != null) throw new IllegalArgumentException("Invalid receiver group");
        var group = new ReceiverGroup(positions, hierarchical, false);
        RECEIVER_GROUP.set(group);
        return group;
    }

    public static final int MAX_JOINT_GROUP_RECEIVERS = 256;

    public static ReceiverGroup beginJointReceiverGroup(WavePathGeometry.Point[] positions) {
        if (positions.length < 16 || positions.length > MAX_JOINT_GROUP_RECEIVERS || RECEIVER_GROUP.get() != null) throw new IllegalArgumentException("Invalid joint receiver group");
        var group = new ReceiverGroup(positions, false, true);
        RECEIVER_GROUP.set(group);
        return group;
    }

    private static final ThreadLocal<MultiBounceSearch> MULTI_BOUNCE_WORKSPACE = ThreadLocal.withInitial(MultiBounceSearch::new);

    private static double side(double x, double y, double z, Surface surface) {
        var c = surface.center();
        var n = surface.normal();
        return Math.fma(x - c.x(), n.x(), Math.fma(y - c.y(), n.y(), (z - c.z()) * n.z()));
    }

    private static double side(double[] point, Surface surface) {
        return side(point[0], point[1], point[2], surface);
    }

    private static double distance(double[] a, double[] b) {
        double x = a[0] - b[0], y = a[1] - b[1], z = a[2] - b[2];
        return Math.sqrt(Math.fma(x, x, Math.fma(y, y, z * z)));
    }

    private static void coordinates(double[] out, double x, double y, double z) {
        if (!(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z))) throw new IllegalArgumentException("Invalid point");
        out[0] = x;
        out[1] = y;
        out[2] = z;
    }

    private static void mirror(double[] point, Surface surface, double imageSide, double[] out) {
        double twice = 2.0 * imageSide;
        var n = surface.normal();
        coordinates(out, point[0] - twice * n.x(), point[1] - twice * n.y(), point[2] - twice * n.z());
    }

    private static double reflectImage(Plane plane, double[] point, double[] out) {
        int axis = plane.axis;
        if (plane.fastCardinal && point[0] != 0.0 && point[1] != 0.0 && point[2] != 0.0) {
            double coordinate = point[axis];
            double delta = coordinate - plane.offset;
            double reflected = coordinate - 2.0 * delta;
            if (delta != 0.0 && Double.isFinite(reflected)) {
                out[0] = point[0]; out[1] = point[1]; out[2] = point[2];
                out[axis] = reflected;
                return delta * plane.normalSign;
            }
        }

        double signed = side(point, plane.reference);
        mirror(point, plane.reference, signed, out);
        return signed;
    }

    private static final class MultiBounceSearch {
        private final WaveMultipathMath.Accumulator accumulator = new WaveMultipathMath.Accumulator();
        private final Plane[] sequence = new Plane[MAX_REFLECTION_BOUNCES];
        private final double[][] images = new double[MAX_REFLECTION_BOUNCES + 1][3];
        private final double[][] points = new double[MAX_REFLECTION_BOUNCES][3];
        private final double[] receiverCoordinates = new double[3];
        private final IndexedSurface[] faces = new IndexedSurface[MAX_REFLECTION_BOUNCES];
        private final double[] legDistances = new double[MAX_REFLECTION_BOUNCES + 1];
        private final Plane[] selected = new Plane[MAX_MULTI_BOUNCE_PLANES];
        private final int[] slotMask = new int[32];
        private final int[] permutation = new int[128];
        private long previousPermutation = -1L, previousPermutationHigh = -1L;
        private int previousPermutationStride;
        private int previousPermutationCount;
        private final int[] planeIndices = new int[MAX_MULTI_BOUNCE_PLANES];
        private final int[] imageKeys = new int[MAX_REFLECTION_BOUNCES];
        private int firstSlot;
        private ReflectionGeometryTrace geometryTrace, emptyProofTrace;
        private boolean recordGeometry, traceRanked;
        private int geometryKey;
        private final int[] cachedPlaneIds = new int[MAX_MULTI_BOUNCE_PLANES];
        private final int[] sortedPlaneIds = new int[MAX_MULTI_BOUNCE_PLANES];
        private final Plane[] mappedPlanes = new Plane[MAX_MULTI_BOUNCE_PLANES];
        private Plane[] beamPlanes;
        private int[] rigidThirdRejected;
        private int cachedPlaneCount;
        private int consecutiveSelectionPairs;
        private boolean largeReuseActive, wideReuseActive;
        private int consecutiveCostlyPairs;
        private boolean cachedPlaneIdsSorted;
        private boolean repeatedSource;
        private int previousDiagnosticSelection;
        private boolean previousDiagnosticSelectionValid;
        private java.lang.ref.WeakReference<PreparedSurfaces> imageSurfaces;
        private WavePathGeometry.Point imageSource;
        private int imageEpoch;
        private int[] imageStamps;
        private double[] cachedImages;
        private boolean reuseImages;
        private boolean reuseBeams;
        private boolean cardinalBeams;
        private int[] beamStamps = new int[16 + 16 * 16];
        private int cacheStride = 16, cacheCapacity = 16;
        private int[] beamMasks = new int[16 + 16 * 16];
        private int[] positiveImageMasks = new int[16 + 16 * 16], negativeImageMasks = new int[16 + 16 * 16];
        private int positiveReceiverMask, negativeReceiverMask;
        private boolean staticSideEligible;
        private CardinalVisibility visibility;
        private boolean visibilityActive;
        private long visibleReceiver;
        private final long[] visibleImages = new long[MAX_REFLECTION_BOUNCES];
        private int staticSideStride;
        private final int[] staticPositive = new int[MAX_MULTI_BOUNCE_PLANES], staticNegative = new int[MAX_MULTI_BOUNCE_PLANES];
        private final int[] staticFirstWrong = new int[MAX_MULTI_BOUNCE_PLANES];
        private final double[] box = new double[6];
        private final double[] mirroredBox = new double[6];
        private static final int REGIONAL_PLANS = 32;
        private static final double REGIONAL_SIZE = 2.0, FINE_REGIONAL_SIZE = 0.25;
        private static final class RegionalPlan {
            final double[] source = new double[6], receiver = new double[6];
            final double[][] firstImages = new double[16][6];
            final double[][] lastTargets = new double[16][6];
            final int[] masks = new int[16 * 16];
            final boolean[] ready = new boolean[16 * 16];
            final int[] secondMasks = new int[16], doubleMasks = new int[16];
            int firstMask, singleMask;
            boolean prefixesReady, fine;
            WavePathGeometry.Point firstSource;
            boolean shared;
            byte empty;
            int visits;
            boolean used;
        }
        private final RegionalPlan[] regionalPlans = new RegionalPlan[REGIONAL_PLANS];
        private java.lang.ref.WeakReference<PreparedSurfaces> regionalSurfaces;
        private RegionalPlan regionalPlan;
        private long previousFineRegion;
        private int fineRegionVisits;
        private boolean finePrefixActive;
        private final double[] regionalSecond = new double[6], regionalThird = new double[6], regionalTarget = new double[6];
        private static final int BEAM_REGIONS = 16;
        private static final double BEAM_REGION_SIZE = 2.0;
        private final int[] regionEpoch = new int[BEAM_REGIONS];
        private final double[][] regionBounds = new double[BEAM_REGIONS][6];
        private int[][] regionStamps = new int[BEAM_REGIONS][16 * 16];
        private int[][] regionMasks = new int[BEAM_REGIONS][16 * 16];
        private final double[] regionImage = new double[3];
        private int regionSlot = -1;
        private int searchEvaluations, previousSearchEvaluations, distanceRejected, previousDistanceRejected;
        private int visibilityAvoided, previousVisibilityAvoided;
        private boolean terminalFirst, previousRegion;
        private ReceiverGroup maskGroup;
        private ReceiverGroup activeGroup;
        private int maskImageEpoch, maskEpoch;
        private int[] maskStamps;
        private int[] groupChildMasks;
        private int[] groupTerminalStamps;
        private long[] groupTerminalHits;
        private final double[] swappedFirst = new double[3], swappedSecond = new double[3];
        private final long[] groupSelected = new long[32];
        private int sparseGroupPlanes, groupSelectionMask;
        private final double[][] groupReceiverSides = new double[32][64];
        private final double[][] groupSideMin = new double[32][15], groupSideMax = new double[32][15];
        private final int[][] groupRanked = new int[64][16];
        private final double[] groupSourceSides = new double[32];
        private final double[] groupScores = new double[16];
        private final double[] groupImage = new double[3];
        private static final double BEAM_PAD = 1.0e-3;
        private static final double BEAM_LIMIT = 1.0e7;
        private final double[] scores = new double[MAX_MULTI_BOUNCE_PLANES];
        private final double[] sourceDistances = new double[MAX_MULTI_BOUNCE_PLANES], receiverDistances = new double[MAX_MULTI_BOUNCE_PLANES], offsets = new double[MAX_MULTI_BOUNCE_PLANES];
        private static final double DISTANCE_BOUND_COORDINATE_LIMIT = 1.0e8;
        private static final double DISTANCE_BOUND_PAD = 1.0e-5;
        private static final double DISTANCE_BOUND_AMPLITUDE_MARGIN = 1.0 - 1.0e-12;
        private final double[] receiverSides = new double[MAX_MULTI_BOUNCE_PLANES];
        private final double[] singleSourceSides = new double[32], singleReceiverSides = new double[32];
        private final double[] imageSides = new double[MAX_REFLECTION_BOUNCES];
        private final double[] bestAmplitude = new double[7], bestDistance = new double[7], bestCoefficient = new double[7], bestTags = new double[7];
        @SuppressWarnings("unchecked")
        private final List<Bounce>[] bestBounces = (List<Bounce>[]) new List<?>[7];
        private final int[] bestDepth = new int[7];
        private int[] bestSurfaceIndices;
        private double[] bestCoordinates;
        private final WavePathGeometry.Point[] materialPoints = new WavePathGeometry.Point[MAX_REFLECTION_BOUNCES];
        private WavePathGeometry.Point transmitter, receiver;
        private double sourceAmplitude, maximumDirectAmplitude;
        private int limit, maxBounces, bestCount;
        private PathTransmission transmission;
        private PathArrivalConsumer arrivals;
        private DepthArrivalConsumer depthArrivals;
        private SelectedPathArrivalConsumer selectedArrivals;
        private boolean inUse, aborted;
        private SearchProfile profile;
        private CacheProfile cacheProfile;

        void reset(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double sourceAmplitude, int limit, int maxBounces, PathTransmission transmission, PathArrivalConsumer arrivals) {
            this.transmitter = transmitter;
            this.receiver = receiver;
            this.sourceAmplitude = sourceAmplitude;
            this.maximumDirectAmplitude = sourceAmplitude / Math.max(1.0, transmitter.distanceTo(receiver));
            this.limit = limit;
            this.maxBounces = maxBounces;
            this.transmission = transmission;
            this.arrivals = arrivals;
            this.depthArrivals = arrivals instanceof DepthArrivalConsumer consumer ? consumer : null;
            this.selectedArrivals = arrivals instanceof SelectedPathArrivalConsumer consumer ? consumer : null;
            if (selectedArrivals != null && bestSurfaceIndices == null) {
                bestSurfaceIndices = new int[7 * MAX_REFLECTION_BOUNCES];
                bestCoordinates = new double[7 * MAX_REFLECTION_BOUNCES * 3];
            }
            bestCount = 0;
            aborted = false;
            previousSearchEvaluations = searchEvaluations;
            previousVisibilityAvoided = visibilityAvoided;
            visibilityAvoided = 0;
            previousDistanceRejected = distanceRejected;
            previousRegion = regionSlot >= 0;
            searchEvaluations = distanceRejected = 0;
            terminalFirst = false;
            activeGroup = RECEIVER_GROUP.get();
            if (activeGroup != null && (!activeGroup.bounded || !receiver.equals(activeGroup.positions[activeGroup.row]))) activeGroup = null;
            profile = SEARCH_PROFILE.get();
            cacheProfile = CACHE_PROFILE.get();
            if (profile != null) profile.pairs++;
            accumulator.reset();
            coordinates(images[0], transmitter.x(), transmitter.y(), transmitter.z());
            coordinates(receiverCoordinates, receiver.x(), receiver.y(), receiver.z());
        }

        private void advanceImageEpoch() {
            if (++imageEpoch == 0) {
                if (imageStamps != null) Arrays.fill(imageStamps, 0);
                Arrays.fill(beamStamps, 0);
                Arrays.fill(regionEpoch, 0);
                for (int[] stamps : regionStamps) Arrays.fill(stamps, 0);
                imageEpoch = 1;
                maskGroup = null;
            }
        }

        void prepareImages(PreparedSurfaces surfaces, WavePathGeometry.Point source) {
            reuseImages = false;
            reuseBeams = false;
            repeatedSource = false;
            staticSideEligible = surfaces.visibility != null && surfaces.visibility.staticSideUseful && maxBounces == 3 && limit >= 3
                    && Math.abs(source.x()) <= BEAM_LIMIT && Math.abs(source.y()) <= BEAM_LIMIT && Math.abs(source.z()) <= BEAM_LIMIT
                    && Math.abs(receiver.x()) <= BEAM_LIMIT && Math.abs(receiver.y()) <= BEAM_LIMIT && Math.abs(receiver.z()) <= BEAM_LIMIT;
            staticSideStride = 0;
            visibility = surfaces.visibility;
            rigidThirdRejected = maxBounces == 3 && Math.abs(source.x()) <= BEAM_LIMIT && Math.abs(source.y()) <= BEAM_LIMIT && Math.abs(source.z()) <= BEAM_LIMIT
                    && Math.abs(receiver.x()) <= BEAM_LIMIT && Math.abs(receiver.y()) <= BEAM_LIMIT && Math.abs(receiver.z()) <= BEAM_LIMIT ? surfaces.rigidThirdRejected : null;
            visibilityActive = false;
            beamPlanes = null;
            regionSlot = -1;
            regionalPlan = null;
            finePrefixActive = false;
            if (!surfaces.receiverMaskEligible || activeGroup != null && activeGroup.jointOnly) activeGroup = null;
            if (!surfaces.supportsImageReuse()) return;
            if (imageSurfaces == null || imageSurfaces.get() != surfaces || !source.equals(imageSource)) {
                if (imageSurfaces == null || imageSurfaces.get() != surfaces) imageSurfaces = new java.lang.ref.WeakReference<>(surfaces);
                imageSource = source;
                previousDiagnosticSelectionValid = false;
                cachedPlaneCount = 0;
                consecutiveSelectionPairs = 0;
                largeReuseActive = false;
                wideReuseActive = false;
                consecutiveCostlyPairs = 0;
                advanceImageEpoch();
                activeGroup = null;
                if (surfaces.planes.length >= 8 && surfaces.regionalVisibilityEligible && surfaces.beamGeometryEligible && maxBounces == 3 && limit >= 3 && Math.abs(source.x()) <= BEAM_LIMIT && Math.abs(source.y()) <= BEAM_LIMIT && Math.abs(source.z()) <= BEAM_LIMIT && Math.abs(receiver.x()) <= BEAM_LIMIT && Math.abs(receiver.y()) <= BEAM_LIMIT && Math.abs(receiver.z()) <= BEAM_LIMIT) {
                    selectRegionalPlan(surfaces, true);
                    if (regionalPlan != null && regionalPlan.fine) enableImageReuse(surfaces.planes, surfaces);
                    else regionalPlan = null;
                }
                return;
            }

            repeatedSource = true;
            int count = surfaces.planes.length;
            if (count <= MAX_MULTI_BOUNCE_PLANES) enableImageReuse(surfaces.planes, surfaces);
            else if (count <= 32) {
                if (!wideReuseActive) {
                    int potential = previousSearchEvaluations + previousVisibilityAvoided;
                    if (potential - previousDistanceRejected >= 700 && previousDistanceRejected * 2 < potential) {
                        consecutiveCostlyPairs++;
                        if (cacheProfile != null && (previousSearchEvaluations - previousDistanceRejected < 700 || previousDistanceRejected * 2 >= previousSearchEvaluations)) cacheProfile.cacheCreditPairs++;
                    } else consecutiveCostlyPairs = 0;
                    wideReuseActive = consecutiveCostlyPairs >= 2;
                }
                if (wideReuseActive) {
                    enableImageReuse(surfaces.planes, surfaces);
                    if (profile != null) profile.largeSelectionHits++;
                } else activeGroup = null;
            } else activeGroup = null;
            if (surfaces.regionalVisibilityEligible && reuseBeams && maxBounces == 3 && limit >= 3) selectRegionalPlan(surfaces, false);
        }

        private void enableImageReuse(Plane[] planes, PreparedSurfaces surfaces) {
            int stride = planes.length <= 16 ? 16 : planes.length <= 24 ? 24 : 32;
            if (cacheStride != stride) {
                cacheStride = stride;
                advanceImageEpoch();
            }
            if (imageStamps == null || cacheCapacity < stride) {
                cacheCapacity = stride;
                int prefixes = stride + stride * stride;
                int nodes = prefixes + stride * stride * stride;
                imageStamps = new int[nodes];
                cachedImages = new double[4 * nodes];
                beamStamps = new int[prefixes];
                beamMasks = new int[prefixes];
                positiveImageMasks = new int[prefixes];
                negativeImageMasks = new int[prefixes];
                regionStamps = new int[BEAM_REGIONS][stride * stride];
                regionMasks = new int[BEAM_REGIONS][stride * stride];
            }
            beamPlanes = planes;
            reuseImages = true;
            cardinalBeams = surfaces == null || surfaces.cardinalBeamGeometry;
            reuseBeams = (surfaces == null || surfaces.beamGeometryEligible) && maxBounces >= 2 && Math.abs(transmitter.x()) <= BEAM_LIMIT && Math.abs(transmitter.y()) <= BEAM_LIMIT && Math.abs(transmitter.z()) <= BEAM_LIMIT;
            if (surfaces == null && reuseBeams) for (Plane plane : planes) {
                if (plane.axis < 0) {
                    cardinalBeams = false;
                    if (plane.generalBounds == null) { reuseBeams = false; break; }
                    continue;
                }
                if (!Double.isFinite(plane.minU) || !Double.isFinite(plane.minV) || Math.abs(plane.minU) > BEAM_LIMIT || Math.abs(plane.maxU) > BEAM_LIMIT || Math.abs(plane.minV) > BEAM_LIMIT || Math.abs(plane.maxV) > BEAM_LIMIT || Math.abs(planeOffset(plane)) > BEAM_LIMIT) {
                    reuseBeams = false;
                    break;
                }
            }
            if (Math.abs(receiver.x()) > BEAM_LIMIT || Math.abs(receiver.y()) > BEAM_LIMIT || Math.abs(receiver.z()) > BEAM_LIMIT) reuseBeams = false;
            if (reuseBeams && maxBounces == 3 && limit >= 3 && previousSearchEvaluations - previousDistanceRejected >= (previousRegion ? 250 : 400) && previousDistanceRejected * 2 < previousSearchEvaluations) selectBeamRegion();
            terminalFirst = reuseBeams && maxBounces == 3 && limit >= 3 && previousSearchEvaluations >= 300 && previousDistanceRejected * 4 < previousSearchEvaluations;
            if (activeGroup != null && activeGroup.positions.length >= 16 && reuseBeams && cardinalBeams && maxBounces == 3 && limit >= 3 && (terminalFirst || maskGroup == activeGroup && maskImageEpoch == imageEpoch) && cacheStride > 16 && wideReuseActive && beamPlanes != null) {
                if (maskStamps == null || maskStamps.length < cacheStride * cacheStride) {
                    maskStamps = new int[cacheStride * cacheStride];
                    groupChildMasks = new int[cacheStride * cacheStride * 64];
                    groupTerminalStamps = new int[cacheStride * cacheStride * cacheStride];
                    groupTerminalHits = new long[groupTerminalStamps.length];
                    maskEpoch = 0;
                    maskGroup = null;
                }
                if (maskGroup != activeGroup || maskImageEpoch != imageEpoch) {
                    maskGroup = activeGroup;
                    maskImageEpoch = imageEpoch;
                    if (++maskEpoch == 0) { Arrays.fill(maskStamps, 0); Arrays.fill(groupTerminalStamps, 0); maskEpoch = 1; }
                    prepareGroupSelection();
                }
            } else activeGroup = null;
            if (profile != null) {
                if (regionSlot >= 0) profile.regionActivePairs++;
                if (terminalFirst) profile.terminalFirstPairs++;
            }
        }

        private void prepareGroupSelection() {
            Arrays.fill(groupSelected, 0L);
            sparseGroupPlanes = 0;
            for (int p = 0; p < beamPlanes.length; p++) if (beamPlanes[p].sparseTileMasks != null && beamPlanes[p].patches.length == 0) sparseGroupPlanes |= 1 << p;
            for (int p = 0; p < beamPlanes.length; p++) groupSourceSides[p] = reflectImage(beamPlanes[p], images[0], groupImage);
            for (int row = 0; row < activeGroup.positions.length; row++) {
                double[] r = activeGroup.coordinates[row];
                int count = 0;
                for (int p = 0; p < beamPlanes.length; p++) {
                    Plane plane = beamPlanes[p];
                    double b = side(r, plane.reference);
                    groupReceiverSides[p][row] = b;
                    double score = plane.maximumCoefficient / Math.max(1.0, Math.abs(groupSourceSides[p]) + Math.abs(b));
                    int slot = count;
                    while (slot > 0 && score > groupScores[slot - 1]) slot--;
                    if (slot >= MAX_MULTI_BOUNCE_PLANES) continue;
                    int end = Math.min(count, MAX_MULTI_BOUNCE_PLANES - 1);
                    System.arraycopy(groupRanked[row], slot, groupRanked[row], slot + 1, end - slot);
                    System.arraycopy(groupScores, slot, groupScores, slot + 1, end - slot);
                    groupRanked[row][slot] = p;
                    groupScores[slot] = score;
                    count = Math.min(count + 1, MAX_MULTI_BOUNCE_PLANES);
                }
                for (int p = 0; p < count; p++) groupSelected[groupRanked[row][p]] |= 1L << row;
            }
            if (activeGroup.hierarchical) for (int p = 0; p < beamPlanes.length; p++) {
                if ((sparseGroupPlanes & (1 << p)) == 0) continue;
                for (int node = 0; node < 15; node++) {
                    if (activeGroup.nodeMasks[node] == 0L) continue;
                    double a = side(activeGroup.nodeMin[node], beamPlanes[p].reference);
                    double b = side(activeGroup.nodeMax[node], beamPlanes[p].reference);
                    groupSideMin[p][node] = Math.min(a, b); groupSideMax[p][node] = Math.max(a, b);
                }
            }
        }

        private long groupRegionHits(int node, int p, long eligible, double signed, int u, int v, double iu, double iv) {
            if (eligible == 0L) return 0L;
            Plane plane = beamPlanes[p];
            int count = Long.bitCount(eligible);
            if (activeGroup.hierarchical && count >= 16 && Math.abs(signed) >= 1e-8 && Math.abs(iu) <= 1e8 && Math.abs(iv) <= 1e8) {
                double a = signed > 0 ? groupSideMin[p][node] : -groupSideMax[p][node];
                double b = signed > 0 ? groupSideMax[p][node] : -groupSideMin[p][node];
                if (cacheProfile != null) cacheProfile.groupRegionTests++;
                if (b <= 0.0) {
                    if (cacheProfile != null) cacheProfile.groupRegionRejected += count;
                    return 0L;
                }
                if (a >= 1e-8) {
                    double d = Math.abs(signed), t0 = d / (d + b), t1 = d / (d + a);
                    double[] lo = activeGroup.nodeMin[node], hi = activeGroup.nodeMax[node];
                    double du0 = lo[u] - iu, du1 = hi[u] - iu, dv0 = lo[v] - iv, dv1 = hi[v] - iv;
                    double u0 = Math.fma(du0, du0 < 0 ? t1 : t0, iu), u1 = Math.fma(du1, du1 < 0 ? t0 : t1, iu);
                    double v0 = Math.fma(dv0, dv0 < 0 ? t1 : t0, iv), v1 = Math.fma(dv1, dv1 < 0 ? t0 : t1, iv);
                    int status = plane.sparseRectangle(u0, u1, v0, v1);
                    if (status != 0) {
                        if (cacheProfile != null) {
                            if (status < 0) cacheProfile.groupRegionRejected += count;
                            else cacheProfile.groupRegionAccepted += count;
                        }
                        return status < 0 ? 0L : eligible;
                    }
                }

                int child = node * 2 + 1;
                if (child < 15 && activeGroup.nodeMasks[child] != 0L) {
                    return groupRegionHits(child, p, eligible & activeGroup.nodeMasks[child], signed, u, v, iu, iv)
                            | groupRegionHits(child + 1, p, eligible & activeGroup.nodeMasks[child + 1], signed, u, v, iu, iv);
                }
            }
            if (cacheProfile != null) cacheProfile.groupReceiverTests += count;
            long hits = 0L;
            for (; eligible != 0L; eligible &= eligible - 1L) {
                int row = Long.numberOfTrailingZeros(eligible);
                double[] r = activeGroup.coordinates[row];
                double side = groupReceiverSides[p][row];
                if (signed * side <= 0.0) continue;
                double t = signed / (signed + side);
                double pu = Math.fma(r[u] - iu, t, iu), pv = Math.fma(r[v] - iv, t, iv);
                if (plane.hasSparseTileAt(pu, pv)) hits |= 1L << row;
            }
            return hits;
        }

        private int groupChildren(int mask) {
            if (activeGroup == null || (mask & sparseGroupPlanes & groupSelectionMask) == 0) return mask;
            int key = imageKeys[1];
            int base = key * 64;
            if (maskStamps[key] != maskEpoch) {
                Arrays.fill(groupChildMasks, base, base + 64, ~sparseGroupPlanes);
                int a = key / cacheStride, b = key % cacheStride;
                int canonical = key;
                if (a > b && beamPlanes[a].axis != beamPlanes[b].axis) {
                    reflectImage(beamPlanes[b], images[0], swappedFirst);
                    reflectImage(beamPlanes[a], swappedFirst, swappedSecond);
                    if (Double.doubleToRawLongBits(images[2][0]) == Double.doubleToRawLongBits(swappedSecond[0]) && Double.doubleToRawLongBits(images[2][1]) == Double.doubleToRawLongBits(swappedSecond[1]) && Double.doubleToRawLongBits(images[2][2]) == Double.doubleToRawLongBits(swappedSecond[2])) canonical = b * cacheStride + a;
                }
                long prefix = groupSelected[a] & groupSelected[b];
                for (int remaining = beamMasks[key + cacheStride] & sparseGroupPlanes; remaining != 0; remaining &= remaining - 1) {
                    int p = Integer.numberOfTrailingZeros(remaining);
                    long eligible = prefix & groupSelected[p];
                    if (eligible == 0L) continue;
                    int terminal = canonical * cacheStride + p;
                    long hits;
                    if (groupTerminalStamps[terminal] == maskEpoch) {
                        hits = groupTerminalHits[terminal];
                        if (cacheProfile != null) cacheProfile.groupTerminalReuse++;
                    } else {
                        Plane plane = beamPlanes[p];
                        double signed = reflectImage(plane, images[2], groupImage);
                        int axis = plane.axis, u = axis == 0 ? 1 : 0, v = axis == 2 ? 1 : 2;
                        double iu = groupImage[u], iv = groupImage[v];
                        hits = groupRegionHits(0, p, eligible, signed, u, v, iu, iv);
                        groupTerminalStamps[terminal] = maskEpoch;
                        groupTerminalHits[terminal] = hits;
                    }

                    for (; hits != 0L; hits &= hits - 1L) groupChildMasks[base + Long.numberOfTrailingZeros(hits)] |= 1 << p;
                }
                maskStamps[key] = maskEpoch;
                if (cacheProfile != null) cacheProfile.groupPlans++;
            }

            return mask & groupChildMasks[base + activeGroup.row];
        }

        private void prepareSelectedImages(Plane[] planes, int count) {
            if (!repeatedSource) {
                cachedPlaneCount = count;
                consecutiveSelectionPairs = 1;
                cachedPlaneIdsSorted = false;
                System.arraycopy(planeIndices, 0, cachedPlaneIds, 0, count);
                if (profile != null) profile.largeSelectionChanges++;
                if (cacheProfile != null) cacheProfile.selectionChanges++;
                return;
            }
            if (!cachedPlaneIdsSorted) {
                Arrays.sort(cachedPlaneIds, 0, cachedPlaneCount);
                cachedPlaneIdsSorted = true;
            }
            System.arraycopy(planeIndices, 0, sortedPlaneIds, 0, count);
            Arrays.sort(sortedPlaneIds, 0, count);
            boolean same = repeatedSource && cachedPlaneCount == count;
            for (int i = 0; i < count && same; i++) same = cachedPlaneIds[i] == sortedPlaneIds[i];
            if (!same) {
                cachedPlaneCount = count;
                consecutiveSelectionPairs = 1;
                largeReuseActive = false;
                System.arraycopy(sortedPlaneIds, 0, cachedPlaneIds, 0, count);
                advanceImageEpoch();
                if (profile != null) profile.largeSelectionChanges++;
                if (cacheProfile != null) cacheProfile.selectionChanges++;
                return;
            }
            if (consecutiveSelectionPairs < 3) consecutiveSelectionPairs++;
            if (consecutiveSelectionPairs < 3) return;
            if (!largeReuseActive) {
                if (previousSearchEvaluations < 250 || previousDistanceRejected * 2 >= previousSearchEvaluations) return;
                largeReuseActive = true;
            }
            if (profile != null) profile.largeSelectionHits++;
            for (int i = 0; i < count; i++) mappedPlanes[i] = planes[cachedPlaneIds[i]];
            for (int i = 0; i < count; i++) planeIndices[i] = Arrays.binarySearch(cachedPlaneIds, 0, count, planeIndices[i]);
            enableImageReuse(mappedPlanes, null);
        }

        private static double regionalCell(double x, boolean fine) {
            return fine ? Math.floor(x / FINE_REGIONAL_SIZE + 0.5) * FINE_REGIONAL_SIZE - FINE_REGIONAL_SIZE * 0.5 : Math.floor(x / REGIONAL_SIZE) * REGIONAL_SIZE;
        }

        private static void regionalBox(double[] b, double x, double y, double z, double size) {
            b[0] = x; b[1] = y; b[2] = z;
            b[3] = x + size; b[4] = y + size; b[5] = z + size;
        }

        private static long regionalHash(double sx, double sy, double sz, double rx, double ry, double rz, double scale, double bias) {
            long hash = 0x9e3779b97f4a7c15L;
            hash = (hash ^ (long) (sx * scale + bias)) * 0xbf58476d1ce4e5b9L;
            hash = (hash ^ (long) (sy * scale + bias)) * 0xbf58476d1ce4e5b9L;
            hash = (hash ^ (long) (sz * scale + bias)) * 0xbf58476d1ce4e5b9L;
            hash = (hash ^ (long) (rx * scale + bias)) * 0xbf58476d1ce4e5b9L;
            return ((hash ^ (long) (ry * scale + bias)) * 0xbf58476d1ce4e5b9L ^ (long) (rz * scale + bias)) * 0xbf58476d1ce4e5b9L;
        }

        private void selectRegionalPlan(PreparedSurfaces surfaces, boolean fineOnly) {
            if (regionalSurfaces == null || regionalSurfaces.get() != surfaces) {
                regionalSurfaces = new java.lang.ref.WeakReference<>(surfaces);
                for (RegionalPlan p : regionalPlans) if (p != null) p.used = false;
                fineRegionVisits = 0;
            }
            double sx, sy, sz, rx, ry, rz;
            long hash;
            if (surfaces.planes.length >= 8) {
                sx = regionalCell(transmitter.x(), true); sy = regionalCell(transmitter.y(), true); sz = regionalCell(transmitter.z(), true);
                rx = regionalCell(receiver.x(), true); ry = regionalCell(receiver.y(), true); rz = regionalCell(receiver.z(), true);
                hash = regionalHash(sx, sy, sz, rx, ry, rz, 4.0, -0.5);
                if (hash == previousFineRegion) fineRegionVisits = Math.min(64, fineRegionVisits + 1);
                else { previousFineRegion = hash; fineRegionVisits = 1; }
                if (fineRegionVisits >= 8) {
                    selectRegionalCell(surfaces, sx, sy, sz, rx, ry, rz, hash, true);
                    return;
                }
            }

            if (fineOnly) return;
            sx = regionalCell(transmitter.x(), false); sy = regionalCell(transmitter.y(), false); sz = regionalCell(transmitter.z(), false);
            rx = regionalCell(receiver.x(), false); ry = regionalCell(receiver.y(), false); rz = regionalCell(receiver.z(), false);
            hash = regionalHash(sx, sy, sz, rx, ry, rz, 1.0, 0.0);
            selectRegionalCell(surfaces, sx, sy, sz, rx, ry, rz, hash, false);
        }

        private void selectRegionalCell(PreparedSurfaces surfaces, double sx, double sy, double sz, double rx, double ry, double rz, long hash, boolean fine) {
            double size = fine ? FINE_REGIONAL_SIZE : REGIONAL_SIZE;
            int slot = (int) (hash ^ (hash >>> 32)) & (REGIONAL_PLANS - 1);
            RegionalPlan p = regionalPlans[slot];
            if (p != null && p.used && p.fine == fine && p.source[0] == sx && p.source[1] == sy && p.source[2] == sz && p.receiver[0] == rx && p.receiver[1] == ry && p.receiver[2] == rz) {
                if (!p.shared && p.visits < Integer.MAX_VALUE && ++p.visits >= (fine ? 8 : 64) && (fine || !transmitter.equals(p.firstSource))) {
                    p.shared = true;
                    for (int k = 0; k < surfaces.planes.length; k++) {
                        System.arraycopy(p.source, 0, p.firstImages[k], 0, 6);
                        System.arraycopy(p.receiver, 0, p.lastTargets[k], 0, 6);
                        reflectBox(p.firstImages[k], surfaces.planes[k]);
                        reflectBox(p.lastTargets[k], surfaces.planes[k]);
                    }
                }
                if (p.shared) regionalPlan = p;
                return;
            }
            if (p == null) regionalPlans[slot] = p = new RegionalPlan();
            regionalBox(p.source, sx, sy, sz, size);
            regionalBox(p.receiver, rx, ry, rz, size);
            p.fine = fine;
            p.firstSource = transmitter;
            p.shared = false;
            p.empty = 0;
            p.prefixesReady = false;
            p.visits = 1;
            p.used = true;
            Arrays.fill(p.ready, false);
        }

        private static boolean separated(double a, double b, double c, double d) {
            return a > BEAM_PAD && c > BEAM_PAD || b < -BEAM_PAD && d < -BEAM_PAD;
        }

        private static boolean outsideAperture(double amin, double amax, double bmin, double bmax, double lo, double hi, double tmin, double tmax) {
            double min = Math.min(Math.fma(bmin - amin, tmin, amin), Math.fma(bmin - amin, tmax, amin));
            double max = Math.max(Math.fma(bmax - amax, tmin, amax), Math.fma(bmax - amax, tmax, amax));
            return min > hi + 0.01 || max < lo - 0.01;
        }

        private static boolean missesRegionalBeam(Plane plane, double[] a, double[] b) {
            var ref = plane.reference;
            var c = ref.center(); var n = ref.normal();
            double amin, amax, bmin, bmax;
            if (plane.axis >= 0) {
                int axis = plane.axis;
                amin = a[axis] - plane.offset; amax = a[axis + 3] - plane.offset;
                bmin = b[axis] - plane.offset; bmax = b[axis + 3] - plane.offset;
            } else {
                amin = projectionBound(a, c, n, false); amax = projectionBound(a, c, n, true);
                bmin = projectionBound(b, c, n, false); bmax = projectionBound(b, c, n, true);
            }
            if (separated(amin, amax, bmin, bmax)) return true;
            double tmin = 0.0, tmax = 1.0;
            if (amin > BEAM_PAD && bmax < -BEAM_PAD || amax < -BEAM_PAD && bmin > BEAM_PAD) {
                double x = Math.max(0.0, Math.min(Math.abs(amin), Math.abs(amax)) - BEAM_PAD);
                double y = Math.max(Math.abs(amin), Math.abs(amax)) + BEAM_PAD;
                double z = Math.max(0.0, Math.min(Math.abs(bmin), Math.abs(bmax)) - BEAM_PAD);
                double w = Math.max(Math.abs(bmin), Math.abs(bmax)) + BEAM_PAD;
                tmin = x / (x + w); tmax = y / (y + z);
            }
            if (plane.axis >= 0) {
                int u = plane.axis == 0 ? 1 : 0, v = plane.axis == 2 ? 1 : 2;
                return outsideAperture(a[u], a[u + 3], b[u], b[u + 3], plane.minU, plane.maxU, tmin, tmax)
                        || outsideAperture(a[v], a[v + 3], b[v], b[v + 3], plane.minV, plane.maxV, tmin, tmax);
            }

            var u = ref.axisU(); var v = ref.axisV(); var aperture = plane.generalAperture;
            return outsideAperture(projectionBound(a,c,u,false), projectionBound(a,c,u,true), projectionBound(b,c,u,false), projectionBound(b,c,u,true), aperture[0], aperture[1], tmin, tmax)
                    || outsideAperture(projectionBound(a,c,v,false), projectionBound(a,c,v,true), projectionBound(b,c,v,false), projectionBound(b,c,v,true), aperture[2], aperture[3], tmin, tmax);
        }

        private int regionalMask(RegionalPlan plan, int first, int second) {
            int key = first * 16 + second;
            if (!plan.ready[key]) {
                if (cacheProfile != null) cacheProfile.regionalPlans++;
                Plane a = beamPlanes[first], b = beamPlanes[second];
                System.arraycopy(plan.firstImages[first], 0, regionalSecond, 0, 6);
                reflectBox(regionalSecond, b);
                int mask = 0;
                for (int p = 0; p < beamPlanes.length; p++) {
                    if (p == second) continue;
                    Plane c = beamPlanes[p];
                    System.arraycopy(regionalSecond, 0, regionalThird, 0, 6);
                    reflectBox(regionalThird, c);
                    if (missesRegionalBeam(c, regionalThird, plan.receiver)) continue;
                    double[] target = plan.lastTargets[p];
                    if (missesRegionalBeam(b, regionalSecond, target)) continue;
                    System.arraycopy(target, 0, regionalTarget, 0, 6);
                    reflectBox(regionalTarget, b);
                    if (missesRegionalBeam(a, plan.firstImages[first], regionalTarget)) continue;
                    mask |= 1 << p;
                }
                plan.masks[key] = mask;
                plan.ready[key] = true;
            } else if (cacheProfile != null) cacheProfile.regionalHits++;
            return plan.masks[key];
        }

        private void regionalPrefixes(RegionalPlan plan) {
            if (plan.prefixesReady) return;
            int n = beamPlanes.length;
            int firstMask = 0, singleMask = 0;
            for (int first = 0; first < n; first++) {
                if (!missesRegionalBeam(beamPlanes[first], plan.firstImages[first], plan.receiver)) singleMask |= 1 << first;
                int secondMask = 0, doubleMask = 0;
                for (int second = 0; second < n; second++) {
                    if (first == second) continue;
                    int thirdMask = regionalMask(plan, first, second);
                    System.arraycopy(plan.firstImages[first], 0, regionalSecond, 0, 6);
                    reflectBox(regionalSecond, beamPlanes[second]);
                    if (!missesRegionalBeam(beamPlanes[second], regionalSecond, plan.receiver) && !missesRegionalBeam(beamPlanes[first], plan.firstImages[first], plan.lastTargets[second])) doubleMask |= 1 << second;
                    if (thirdMask != 0) secondMask |= 1 << second;
                }
                plan.doubleMasks[first] = doubleMask;
                plan.secondMasks[first] = secondMask | doubleMask;
                if (plan.secondMasks[first] != 0) firstMask |= 1 << first;
            }
            plan.firstMask = firstMask;
            plan.singleMask = singleMask;
            plan.prefixesReady = true;
        }

        private int regionalChildren(int available) {
            if (available == 0 || regionalPlan == null) return available;
            int first = imageKeys[0], second = imageKeys[1] % cacheStride;
            int allowed = available & regionalMask(regionalPlan, first, second);
            if (cacheProfile != null) cacheProfile.regionalPruned += Integer.bitCount(available & ~allowed);
            return allowed;
        }

        private boolean emptyRegionalSearch() {
            var plan = regionalPlan;
            if (plan == null) return false;
            if (plan.fine && geometryTrace == null && emptyProofTrace == null) {
                regionalPrefixes(plan);
                finePrefixActive = true;
                if ((plan.singleMask | plan.firstMask) != 0) return false;
                if (cacheProfile != null) cacheProfile.regionalEmptyHits++;
                return true;
            }
            if (plan.empty == 0) {
                plan.empty = 1;
                int n = beamPlanes.length;
                for (int first = 0; first < n; first++)
                    if (!missesRegionalBeam(beamPlanes[first], plan.firstImages[first], plan.receiver)) return false;
                for (int first = 0; first < n; first++) for (int second = 0; second < n; second++) {
                    if (first == second) continue;
                    System.arraycopy(plan.firstImages[first], 0, regionalSecond, 0, 6);
                    reflectBox(regionalSecond, beamPlanes[second]);
                    if (!missesRegionalBeam(beamPlanes[second], regionalSecond, plan.receiver) && !missesRegionalBeam(beamPlanes[first], plan.firstImages[first], plan.lastTargets[second])) return false;
                }
                for (int first = 0; first < n; first++) for (int second = 0; second < n; second++) {
                    if (first != second && regionalMask(plan, first, second) != 0) return false;
                }
                plan.empty = 2;
            }
            if (plan.empty != 2) return false;
            if (cacheProfile != null) cacheProfile.regionalEmptyHits++;
            return true;
        }

        private void selectBeamRegion() {
            boolean fine = !cardinalBeams && fineRegionVisits >= 8;
            double size = fine ? FINE_REGIONAL_SIZE : BEAM_REGION_SIZE;
            double x = fine ? regionalCell(receiver.x(), true) : Math.floor(receiver.x() / size) * size;
            double y = fine ? regionalCell(receiver.y(), true) : Math.floor(receiver.y() / size) * size;
            double z = fine ? regionalCell(receiver.z(), true) : Math.floor(receiver.z() / size) * size;
            int free = -1;
            for (int i = 0; i < BEAM_REGIONS; i++) {
                if (regionEpoch[i] != imageEpoch) { if (free < 0) free = i; continue; }
                double[] b = regionBounds[i];
                if (b[0] == x && b[1] == y && b[2] == z) { regionSlot = i; return; }
            }
            if (free < 0) return;
            regionSlot = free;
            regionEpoch[free] = imageEpoch;
            double[] b = regionBounds[free];
            b[0] = x; b[1] = y; b[2] = z;
            b[3] = x + size; b[4] = y + size; b[5] = z + size;
        }

        private static void reflectBox(double[] b, Plane plane) {
            if (plane.axis < 0) { reflectGeneralBox(b, plane, b); return; }
            int axis = plane.axis;
            double offset = 2.0 * planeOffset(plane), lo = b[axis];
            b[axis] = offset - b[axis + 3];
            b[axis + 3] = offset - lo;
        }

        private int regionChildren(int mask, int depth) {
            if (depth != 2) return mask;
            if (regionSlot < 0) return regionalChildren(mask);
            int key = imageKeys[1];
            if (regionStamps[regionSlot][key] == imageEpoch) return regionMasks[regionSlot][key];
            if (beamPlanes == null) return mask;
            if (profile != null) profile.regionPlans++;
            int result = 0;
            double[] cell = regionBounds[regionSlot];
            if (regionalPlan != null) {
                double[] shared = regionalPlan.receiver;
                if (cell[0] >= shared[0] && cell[1] >= shared[1] && cell[2] >= shared[2] && cell[3] <= shared[3] && cell[4] <= shared[4] && cell[5] <= shared[5]) mask = regionalChildren(mask);
            }
            for (int remaining = mask; remaining != 0; remaining &= remaining - 1) {
                int p = Integer.numberOfTrailingZeros(remaining);
                Plane next = beamPlanes[p];
                int imageKey = key * cacheStride + p + cacheStride + cacheStride * cacheStride;
                if (imageStamps[imageKey] == imageEpoch) {
                    int offset = imageKey * 4;
                    regionImage[0] = cachedImages[offset + 1]; regionImage[1] = cachedImages[offset + 2]; regionImage[2] = cachedImages[offset + 3];
                    if (profile != null) profile.regionImageHits++;
                } else mirror(images[2], next.reference, side(images[2], next.reference), regionImage);
                if (missesBeam(next, regionImage, cell)) continue;
                System.arraycopy(cell, 0, mirroredBox, 0, 6);
                reflectBox(mirroredBox, next);
                if (missesBeam(sequence[1], images[2], mirroredBox)) continue;
                reflectBox(mirroredBox, sequence[1]);
                if (missesBeam(sequence[0], images[1], mirroredBox)) continue;
                result |= 1 << p;
            }
            regionStamps[regionSlot][key] = imageEpoch;
            regionMasks[regionSlot][key] = result;
            return result;
        }

        private static double planeOffset(Plane p) {
            return p.offset;
        }

        private static void bounds(Plane p, double[] out) {
            if (p.axis < 0) { System.arraycopy(p.generalBounds, 0, out, 0, 6); return; }
            int a = p.axis, u = a == 0 ? 1 : 0, v = a == 2 ? 1 : 2;
            out[a] = out[a + 3] = planeOffset(p);
            out[u] = p.minU; out[u + 3] = p.maxU;
            out[v] = p.minV; out[v + 3] = p.maxV;
        }

        private static boolean missesBeam(Plane portal, double[] image, double[] target) {
            if (portal.axis < 0) return missesGeneralBeam(portal, image, target);
            int a = portal.axis, u = a == 0 ? 1 : 0, v = a == 2 ? 1 : 2;
            double h = planeOffset(portal), delta = h - image[a], d = Math.abs(delta);
            if (d < BEAM_PAD) return false;
            double sideMin = delta > 0.0 ? target[a] - h : h - target[a + 3];
            double sideMax = delta > 0.0 ? target[a + 3] - h : h - target[a];
            if (sideMax < -BEAM_PAD) return true;
            sideMin = Math.max(0.0, sideMin - BEAM_PAD);
            sideMax = Math.max(0.0, sideMax + BEAM_PAD);
            return missesInterval(d, image[u], portal.minU, portal.maxU, target[u], target[u + 3], sideMin, sideMax)
                    || missesInterval(d, image[v], portal.minV, portal.maxV, target[v], target[v + 3], sideMin, sideMax);
        }

        private static double projected(double[] point, WavePathGeometry.Point origin, WavePathGeometry.Point axis) {
            return Math.fma(point[0] - origin.x(), axis.x(), Math.fma(point[1] - origin.y(), axis.y(), (point[2] - origin.z()) * axis.z()));
        }

        private static double projectionBound(double[] box, WavePathGeometry.Point origin, WavePathGeometry.Point axis, boolean high) {
            return Math.fma(box[(axis.x() >= 0.0) == high ? 3 : 0] - origin.x(), axis.x(), Math.fma(box[(axis.y() >= 0.0) == high ? 4 : 1] - origin.y(), axis.y(), (box[(axis.z() >= 0.0) == high ? 5 : 2] - origin.z()) * axis.z()));
        }

        private static boolean missesGeneralBeam(Plane portal, double[] image, double[] target) {
            var ref = portal.reference; var c = ref.center(); var n = ref.normal();
            double delta = -projected(image, c, n), d = Math.abs(delta);
            if (!(d >= BEAM_PAD) || d > 1e8) return false;
            double lo = projectionBound(target, c, n, false), hi = projectionBound(target, c, n, true);
            double sideMin = delta > 0.0 ? lo : -hi, sideMax = delta > 0.0 ? hi : -lo;
            if (sideMax < -BEAM_PAD) return true;
            sideMin = Math.max(0.0, sideMin - BEAM_PAD); sideMax = Math.max(0.0, sideMax + BEAM_PAD);
            var u = ref.axisU(); var v = ref.axisV(); var a = portal.generalAperture;
            return missesInterval(d, projected(image,c,u), a[0], a[1], projectionBound(target,c,u,false), projectionBound(target,c,u,true), sideMin, sideMax)
                    || missesInterval(d, projected(image,c,v), a[2], a[3], projectionBound(target,c,v,false), projectionBound(target,c,v,true), sideMin, sideMax);
        }

        private static void reflectGeneralBox(double[] input, Plane plane, double[] output) {
            var n = plane.reference.normal(); var c = plane.reference.center();
            double nx = n.x(), ny = n.y(), nz = n.z();
            double x = (input[0] + input[3]) * 0.5, y = (input[1] + input[4]) * 0.5, z = (input[2] + input[5]) * 0.5;
            double hx = (input[3] - input[0]) * 0.5, hy = (input[4] - input[1]) * 0.5, hz = (input[5] - input[2]) * 0.5;
            double d = 2.0 * side(x, y, z, plane.reference);
            double ex = Math.abs(1.0 - 2.0 * nx * nx) * hx + Math.abs(2.0 * nx * ny) * hy + Math.abs(2.0 * nx * nz) * hz + BEAM_PAD;
            double ey = Math.abs(2.0 * ny * nx) * hx + Math.abs(1.0 - 2.0 * ny * ny) * hy + Math.abs(2.0 * ny * nz) * hz + BEAM_PAD;
            double ez = Math.abs(2.0 * nz * nx) * hx + Math.abs(2.0 * nz * ny) * hy + Math.abs(1.0 - 2.0 * nz * nz) * hz + BEAM_PAD;
            x -= d * nx; y -= d * ny; z -= d * nz;
            output[0] = x - ex; output[3] = x + ex;
            output[1] = y - ey; output[4] = y + ey;
            output[2] = z - ez; output[5] = z + ez;
        }

        private static boolean missesInterval(double d, double image, double lo, double hi, double targetLo, double targetHi, double sideMin, double sideMax) {
            lo -= BEAM_PAD; hi += BEAM_PAD;
            targetLo -= BEAM_PAD; targetHi += BEAM_PAD;
            double a = image - lo, b = hi - image;
            double upperLo = d * (targetHi - lo) + a * (a >= 0.0 ? sideMax : sideMin);
            double upperHi = d * (hi - targetLo) + b * (b >= 0.0 ? sideMax : sideMin);
            double margin = BEAM_PAD * (d + sideMax + Math.abs(a) + Math.abs(b) + Math.abs(targetHi - lo) + Math.abs(hi - targetLo) + 1.0);
            return upperLo < -margin || upperHi < -margin;
        }

        private int beamChildren(int depth) {
            if (!reuseBeams || depth == 0) return -1;
            int key = imageKeys[depth - 1] + (depth == 1 ? 0 : cacheStride);
            if (beamStamps[key] == imageEpoch) return beamMasks[key];
            if (beamPlanes == null) return -1;
            if (profile != null) profile.beamPlans++;
            Plane portal = sequence[depth - 1];
            int mask = 0, positive = 0, negative = 0;
            int candidates = beamPlanes.length == 32 ? -1 : (1 << beamPlanes.length) - 1;
            if (depth == 2 && rigidThirdRejected != null) {
                int first = imageKeys[0], middle = imageKeys[1] % cacheStride;
                int rejected = rigidThirdRejected[first * beamPlanes.length + middle];
                candidates &= ~rejected;
                if (cacheProfile != null) cacheProfile.rigidPrefixPruned += Integer.bitCount(rejected);
            }
            if (visibility != null && beamPlanes.length > 16 && visibility.stride == cacheStride) {
                int before = candidates;
                if (depth == 2) candidates &= visibility.thirdMasks[imageKeys[1]];
                else {
                    int first = imageKeys[0];
                    double delta = images[0][portal.axis] - portal.offset;
                    if (delta > BEAM_PAD) candidates &= ~visibility.negativePlanes[first];
                    else if (delta < -BEAM_PAD) candidates &= ~visibility.positivePlanes[first];
                }
                if (cacheProfile != null) {
                    cacheProfile.compiledPrefixPlans++;
                    cacheProfile.compiledPrefixPruned += Integer.bitCount(before & ~candidates & ~(1 << (imageKeys[depth - 1] % cacheStride)));
                }
            }
            for (int remaining = candidates; remaining != 0; remaining &= remaining - 1) {
                int p = Integer.numberOfTrailingZeros(remaining);
                Plane next = beamPlanes[p];
                if (next == portal) continue;
                if (profile != null) profile.beamTested++;
                bounds(next, box);
                if (missesBeam(portal, images[depth], box)) continue;
                if (depth == 2) {
                    System.arraycopy(box, 0, mirroredBox, 0, 6);
                    if (portal.axis < 0) reflectGeneralBox(box, portal, mirroredBox);
                    else {
                        int axis = portal.axis;
                        double offset = planeOffset(portal) * 2.0;
                        mirroredBox[axis] = offset - box[axis + 3];
                        mirroredBox[axis + 3] = offset - box[axis];
                    }
                    if (missesBeam(sequence[0], images[1], mirroredBox)) continue;
                }

                mask |= 1 << p;
                double imageSide = side(images[depth], next.reference);
                if (imageSide > 0.0) positive |= 1 << p;
                else if (imageSide < 0.0) negative |= 1 << p;
            }
            positiveImageMasks[key] = positive;
            negativeImageMasks[key] = negative;
            beamMasks[key] = mask;
            beamStamps[key] = imageEpoch;
            return mask;
        }

        private void image(Plane plane, int planeIndex, int depth) {
            if (!reuseImages) {
                if (profile != null) profile.uncachedImages++;
                if (cacheProfile != null) cacheProfile.uncachedImages++;
                imageSides[depth] = reflectImage(plane, images[depth], images[depth + 1]);
                return;
            }
            int prefix = depth == 0 ? planeIndex : imageKeys[depth - 1] * cacheStride + planeIndex;
            imageKeys[depth] = prefix;
            int key = prefix + (depth == 0 ? 0 : depth == 1 ? cacheStride : cacheStride + cacheStride * cacheStride);
            int offset = key * 4;
            double[] target = images[depth + 1];
            if (imageStamps[key] == imageEpoch) {
                if (profile != null) profile.imageHits++;
                if (cacheProfile != null) cacheProfile.imageHits++;
                imageSides[depth] = cachedImages[offset];
                target[0] = cachedImages[offset + 1]; target[1] = cachedImages[offset + 2]; target[2] = cachedImages[offset + 3];
                return;
            }
            if (profile != null) profile.imageMisses++;
            if (cacheProfile != null) cacheProfile.imageMisses++;
            imageSides[depth] = reflectImage(plane, images[depth], target);
            cachedImages[offset] = imageSides[depth];
            cachedImages[offset + 1] = target[0]; cachedImages[offset + 2] = target[1]; cachedImages[offset + 3] = target[2];
            imageStamps[key] = imageEpoch;
        }

        void release() {
            if (cacheProfile != null) {
                cacheProfile.pairs++;
                if (repeatedSource) cacheProfile.repeatedSourcePairs++;
                if (reuseImages) cacheProfile.imageReusePairs++;
                if (reuseBeams) cacheProfile.beamReusePairs++;
                if (reuseImages && cacheStride > 16) cacheProfile.wideCachePairs++;
                cacheProfile.evaluations += searchEvaluations;
                if (staticSideStride != 0) cacheProfile.staticSidePairs++;
                if (visibilityActive) cacheProfile.cardinalVisibilityPairs++;
                if (activeGroup != null) cacheProfile.groupPairs++;
            }
            cacheProfile = null;
            geometryTrace = null;
            emptyProofTrace = null;
            activeGroup = null;
            regionalPlan = null;
            transmitter = receiver = null;
            transmission = null;
            arrivals = null;
            depthArrivals = null;
            selectedArrivals = null;
            Arrays.fill(sequence, null);
            Arrays.fill(selected, null);
            Arrays.fill(mappedPlanes, null);
            beamPlanes = null;
            rigidThirdRejected = null;
            staticSideEligible = false;
            visibility = null;
            Arrays.fill(faces, null);
            Arrays.fill(materialPoints, null);
            Arrays.fill(bestBounces, null);
            profile = null;
            inUse = false;
        }

        void single(Plane plane, int planeIndex) {
            if (profile != null) profile.singles++;
            sequence[0] = plane;
            image(plane, planeIndex, 0);
            double receiverSide = side(receiverCoordinates, plane.reference);
            if (planeIndex < singleSourceSides.length) {
                singleSourceSides[planeIndex] = imageSides[0];
                singleReceiverSides[planeIndex] = receiverSide;
            }
            geometryKey = geometryTrace == null ? -1 : planeIndex;
            if (!finePrefixActive || (regionalPlan.singleMask & 1 << planeIndex) != 0) evaluate(1, plane.maximumCoefficient, receiverSide);
        }

        void multiple(Plane[] planes) {
            if (planes.length < 2) return;
            long rankingStarted = profile == null ? 0L : System.nanoTime();
            int capacity = Math.min(planes.length, MAX_MULTI_BOUNCE_PLANES);
            int count = 0;
            if (activeGroup != null) {
                count = capacity;
                int row = activeGroup.row;
                groupSelectionMask = 0;
                for (int p = 0; p < count; p++) {
                    int index = groupRanked[row][p];
                    groupSelectionMask |= 1 << index;
                    planeIndices[p] = index;
                    selected[p] = planes[index];
                    receiverSides[p] = groupReceiverSides[index][row];
                }
            } else for (int planeIndex = 0; planeIndex < planes.length; planeIndex++) {
                Plane plane = planes[planeIndex];
                double receiverSide = planeIndex < singleReceiverSides.length ? singleReceiverSides[planeIndex] : side(receiverCoordinates, plane.reference);
                double sourceSide = planeIndex < singleSourceSides.length ? singleSourceSides[planeIndex] : side(images[0], plane.reference);
                double score = plane.maximumCoefficient / Math.max(1.0, Math.abs(sourceSide) + Math.abs(receiverSide));
                int slot = count;
                while (slot > 0 && score > scores[slot - 1]) slot--;
                if (slot >= capacity) continue;
                int end = Math.min(count, capacity - 1);
                System.arraycopy(selected, slot, selected, slot + 1, end - slot);
                System.arraycopy(scores, slot, scores, slot + 1, end - slot);
                System.arraycopy(receiverSides, slot, receiverSides, slot + 1, end - slot);
                System.arraycopy(planeIndices, slot, planeIndices, slot + 1, end - slot);
                selected[slot] = plane;
                planeIndices[slot] = planeIndex;
                scores[slot] = score;
                receiverSides[slot] = receiverSide;
                count = Math.min(count + 1, capacity);
            }
            if (geometryTrace != null) traceRanked = geometryTrace.rank(planeIndices, count, recordGeometry);
            if (cacheProfile != null && planes.length > 16 && planes.length <= 32) {
                int membership = 0;
                for (int p = 0; p < count; p++) membership |= 1 << planeIndices[p];
                if (previousDiagnosticSelectionValid && previousDiagnosticSelection != membership) cacheProfile.wideSelectionChanges++;
                previousDiagnosticSelection = membership;
                previousDiagnosticSelectionValid = true;
            }
            if (planes.length > MAX_MULTI_BOUNCE_PLANES && !wideReuseActive) prepareSelectedImages(planes, count);
            if (!reuseBeams && rigidThirdRejected != null) preparePermutation(count, 16);
            if (reuseBeams) {
                preparePermutation(count, cacheStride);
                positiveReceiverMask = negativeReceiverMask = 0;
                for (int p = 0; p < count; p++) {
                    if (receiverSides[p] > 0.0) positiveReceiverMask |= 1 << planeIndices[p];
                    else if (receiverSides[p] < 0.0) negativeReceiverMask |= 1 << planeIndices[p];
                }
            }
            visibilityActive = !reuseImages && visibility != null && planes.length > 16 && maxBounces == 3 && limit >= 3
                    && previousSearchEvaluations - previousDistanceRejected >= 400 && previousDistanceRejected * 2 < previousSearchEvaluations
                    && Math.abs(transmitter.x()) <= BEAM_LIMIT && Math.abs(transmitter.y()) <= BEAM_LIMIT && Math.abs(transmitter.z()) <= BEAM_LIMIT
                    && Math.abs(receiver.x()) <= BEAM_LIMIT && Math.abs(receiver.y()) <= BEAM_LIMIT && Math.abs(receiver.z()) <= BEAM_LIMIT;
            if (visibilityActive) {
                visibleReceiver = visibility.sides(receiverCoordinates);
                visibleImages[0] = visibility.sides(images[0]);
            }
            if (!reuseImages && (staticSideEligible || visibilityActive)) {
                staticSideStride = planes.length <= 16 ? 16 : planes.length <= 24 ? 24 : 32;
                preparePermutation(count, staticSideStride);
                for (int p = 0; p < count; p++) {
                    int index = planeIndices[p];
                    staticPositive[p] = selectedMask(visibility.positivePlanes[index], staticSideStride);
                    staticNegative[p] = selectedMask(visibility.negativePlanes[index], staticSideStride);
                    double delta = images[0][selected[p].axis] - planeOffset(selected[p]);
                    staticFirstWrong[p] = delta > BEAM_PAD ? staticNegative[p] : delta < -BEAM_PAD ? staticPositive[p] : 0;
                }
            }
            boolean useDistanceBound = maxBounces == 3 && regionSlot < 0;
            if (useDistanceBound) {
                for (int a = 0; a < 3; a++) if (Math.abs(images[0][a]) > DISTANCE_BOUND_COORDINATE_LIMIT || Math.abs(receiverCoordinates[a]) > DISTANCE_BOUND_COORDINATE_LIMIT) useDistanceBound = false;
                for (int a = 0; a < count && useDistanceBound; a++) {
                    int axis = selected[a].axis;
                    if (axis < 0) { useDistanceBound = false; break; }

                    var c = selected[a].reference.center();
                    double offset = axis == 0 ? c.x() : axis == 1 ? c.y() : c.z();
                    if (Math.abs(offset) > DISTANCE_BOUND_COORDINATE_LIMIT) { useDistanceBound = false; break; }

                    offsets[a] = offset;
                    sourceDistances[a] = Math.max(0.0, Math.abs(images[0][axis] - offset) - DISTANCE_BOUND_PAD);
                    receiverDistances[a] = Math.max(0.0, Math.abs(receiverCoordinates[axis] - offset) - DISTANCE_BOUND_PAD);
                }
            }
            if (profile != null) profile.rankingNanos += System.nanoTime() - rankingStarted;
            if (useDistanceBound) extendBounded(count, 0, 1.0, 0.0, -1);
            else extend(count, 0, 1.0, -1);
        }

        private void preparePermutation(int count, int stride) {
            long order = 0L, high = 0L;
            if (stride == 16) {
                for (int p = 0; p < count; p++) order |= (long) planeIndices[p] << (p * 4);
            } else {
                for (int p = 0; p < count; p++) {
                    if (p < 8) order |= (long) planeIndices[p] << (p * 5);
                    else high |= (long) planeIndices[p] << ((p - 8) * 5);
                }
            }
            if (order == previousPermutation && high == previousPermutationHigh && count == previousPermutationCount && stride == previousPermutationStride) return;
            previousPermutation = order;
            previousPermutationHigh = high;
            previousPermutationCount = count;
            previousPermutationStride = stride;
            Arrays.fill(slotMask, 0);
            for (int p = 0; p < count; p++) slotMask[planeIndices[p]] = 1 << p;
            for (int group = 0; group < stride / 4; group++) {
                int offset = group * 16;
                for (int mask = 1; mask < 16; mask++) permutation[offset + mask] = permutation[offset + (mask & (mask - 1))] | slotMask[group * 4 + Integer.numberOfTrailingZeros(mask)];
            }
        }

        private int selectedMask(int mask, int stride) {
            int result = permutation[mask & 15] | permutation[16 + ((mask >>> 4) & 15)] | permutation[32 + ((mask >>> 8) & 15)] | permutation[48 + ((mask >>> 12) & 15)];
            if (stride > 16) result |= permutation[64 + ((mask >>> 16) & 15)] | permutation[80 + ((mask >>> 20) & 15)];
            if (stride == 32) result |= permutation[96 + ((mask >>> 24) & 15)] | permutation[112 + (mask >>> 28)];
            return result;
        }

        private int children(int count, int depth, int previousSlot) {
            int available = (1 << count) - 1;
            int same = previousSlot < 0 ? 0 : 1 << previousSlot;
            available &= ~same;
            if (profile != null) { profile.branches += count; if (same != 0) profile.samePlaneRejected++; }
            if (finePrefixActive) {
                int mask = depth == 0 ? regionalPlan.firstMask : depth == 1 ? regionalPlan.secondMasks[imageKeys[0]] : regionalMask(regionalPlan, imageKeys[0], imageKeys[1] % cacheStride);
                int allowed = available & selectedMask(mask, cacheStride);
                int pruned = Integer.bitCount(available & ~allowed);
                if (profile != null) profile.regionRejected += pruned;
                if (cacheProfile != null) cacheProfile.regionalPruned += pruned;
                return allowed;
            }
            if (depth == 0) return available;
            int initial = available;
            if (depth == 2 && traceRanked && !recordGeometry) {
                int rejected = available & geometryTrace.rejectedThird(firstSlot, previousSlot);
                int rejectedCount = Integer.bitCount(rejected);
                geometryTrace.countRejected(rejectedCount);
                visibilityAvoided += rejectedCount;
                available &= ~rejected;
                if (available == 0) return 0;
            }
            if (!reuseBeams) {
                if (depth == 2 && rigidThirdRejected != null) {
                    int rejected = selectedMask(rigidThirdRejected[planeIndices[firstSlot] * count + planeIndices[previousSlot]],16) & available;
                    available &= ~rejected;
                    int pruned = Integer.bitCount(rejected);
                    visibilityAvoided += pruned;
                    if (cacheProfile != null) cacheProfile.rigidPrefixPruned += pruned;
                    if (profile != null) profile.terminalSideRejected += pruned;
                }
                if (staticSideStride != 0) {
                    int wrong = depth == 1 ? staticFirstWrong[previousSlot]
                            : (staticPositive[previousSlot] & (1 << firstSlot)) != 0 ? staticNegative[previousSlot]
                            : (staticNegative[previousSlot] & (1 << firstSlot)) != 0 ? staticPositive[previousSlot] : 0;
                    int pruned = Integer.bitCount(available & wrong);
                    visibilityAvoided += pruned;
                    if (profile != null) profile.terminalSideRejected += pruned;
                    if (cacheProfile != null) cacheProfile.staticSidePruned += pruned;
                    available &= ~wrong;
                }
                if (visibilityActive) {
                    int axis = sequence[depth - 1].axis;
                    long sides = visibility.reflect(visibleImages[depth - 1], axis, images[depth][axis]);
                    visibleImages[depth] = sides;
                    if (depth + 1 == maxBounces) {
                        int allowed = selectedMask(CardinalVisibility.compatible(sides, visibleReceiver), visibility.stride);
                        int pruned = Integer.bitCount(available & ~allowed);
                        visibilityAvoided += pruned;
                        if (profile != null) profile.terminalSideRejected += pruned;
                        if (cacheProfile != null) cacheProfile.cardinalVisibilityPruned += pruned;
                        available &= allowed;
                    }
                }
                return recordCachedTerminals(initial, available, depth, previousSlot);
            }

            int mask = beamChildren(depth);
            int regionMask = regionChildren(mask, depth);
            int terminalMask = regionMask;
            if (depth + 1 == maxBounces) {
                int key = imageKeys[depth - 1] + (depth == 1 ? 0 : cacheStride);
                if (beamStamps[key] == imageEpoch) terminalMask &= (positiveImageMasks[key] & positiveReceiverMask) | (negativeImageMasks[key] & negativeReceiverMask);
            }
            int groupMask = depth == 2 && activeGroup != null && (!traceRanked || recordGeometry) ? groupChildren(terminalMask) : terminalMask;
            int allowed = available & selectedMask(groupMask, cacheStride);
            if (profile != null || cacheProfile != null && groupMask != terminalMask) {
                int beforeGroup = groupMask == terminalMask ? allowed : available & selectedMask(terminalMask, cacheStride);
                if (cacheProfile != null) cacheProfile.groupRejected += Integer.bitCount(beforeGroup & ~allowed);
                if (profile != null) {
                    int beam = available & selectedMask(mask, cacheStride);
                    profile.beamRejected += Integer.bitCount(available & ~beam);
                    int region = available & selectedMask(regionMask, cacheStride);
                    profile.regionRejected += Integer.bitCount(beam & ~region);
                    profile.terminalSideRejected += Integer.bitCount(region & ~beforeGroup);
                }
            }
            return recordCachedTerminals(initial, allowed, depth, previousSlot);
        }

        private int recordCachedTerminals(int initial, int mask, int depth, int previousSlot) {
            if (depth == 2 && traceRanked && recordGeometry)
                geometryTrace.rejectThird(firstSlot, previousSlot, initial & ~mask);
            return mask;
        }

        private void extend(int count, int depth, double coefficient, int previousSlot) {
            for (int remaining = children(count, depth, previousSlot); remaining != 0 && !aborted; remaining &= remaining - 1) {
                int p = Integer.numberOfTrailingZeros(remaining);
                Plane plane = selected[p];
                double bound = coefficient * plane.maximumCoefficient;
                if (maximumDirectAmplitude * bound <= weakest()) { markGeometryUnresolved(); if (profile != null) profile.amplitudeRejected++; continue; }

                geometryKey = traceRanked && depth > 0 ? (depth == 1 ? ReflectionGeometryTrace.second(firstSlot, p) : ReflectionGeometryTrace.third(firstSlot, previousSlot, p)) : -1;
                if (depth == 2 && terminalFirst && (geometryTrace == null || recordGeometry || geometryKey < 0 || !geometryTrace.hasPath(geometryKey)) && lazyTerminal(plane, planeIndices[p], bound, receiverSides[p])) continue;
                if (depth == 0) firstSlot = p;
                sequence[depth] = plane;
                image(plane, planeIndices[p], depth);
                if (depth > 0 && (depth != 1 || !finePrefixActive || (regionalPlan.doubleMasks[imageKeys[0]] & 1 << planeIndices[p]) != 0)) evaluate(depth + 1, bound, receiverSides[p]);
                if (!aborted && depth + 1 < maxBounces) extend(count, depth + 1, bound, p);
            }
        }

        private void extendBounded(int count, int depth, double coefficient, double prefixDistance, int previousSlot) {
            for (int remaining = children(count, depth, previousSlot); remaining != 0 && !aborted; remaining &= remaining - 1) {
                int p = Integer.numberOfTrailingZeros(remaining);
                Plane plane = selected[p];
                double bound = coefficient * plane.maximumCoefficient;
                double weakest = weakest();
                if (maximumDirectAmplitude * bound <= weakest) { markGeometryUnresolved(); if (profile != null) profile.amplitudeRejected++; continue; }

                double lower = depth == 0 ? sourceDistances[p] : prefixDistance + (selected[previousSlot].axis == plane.axis ? Math.max(0.0, Math.abs(offsets[p] - offsets[previousSlot]) - DISTANCE_BOUND_PAD) : 0.0);
                if (sourceAmplitude * bound / Math.max(1.0, lower + receiverDistances[p]) < weakest * DISTANCE_BOUND_AMPLITUDE_MARGIN) { markGeometryUnresolved(); if (profile != null) profile.distanceBoundRejected++; continue; }

                geometryKey = traceRanked && depth > 0 ? (depth == 1 ? ReflectionGeometryTrace.second(firstSlot, p) : ReflectionGeometryTrace.third(firstSlot, previousSlot, p)) : -1;
                if (depth == 2 && terminalFirst && (geometryTrace == null || recordGeometry || geometryKey < 0 || !geometryTrace.hasPath(geometryKey)) && lazyTerminal(plane, planeIndices[p], bound, receiverSides[p])) continue;
                if (depth == 0) firstSlot = p;
                sequence[depth] = plane;
                image(plane, planeIndices[p], depth);
                if (depth > 0 && (depth != 1 || !finePrefixActive || (regionalPlan.doubleMasks[imageKeys[0]] & 1 << planeIndices[p]) != 0)) evaluate(depth + 1, bound, receiverSides[p]);
                if (!aborted && depth + 1 < maxBounces) extendBounded(count, depth + 1, bound, lower, p);
            }
        }

        private IndexedSurface intersectFace(Plane plane, double[] image, double[] target, double t, double[] point) {
            if (reuseBeams && plane.patches.length == 0 && plane.axis >= 0 && plane.tiles.length != 0) {
                int axis = plane.axis;
                int u = axis == 0 ? 1 : 0, v = axis == 2 ? 1 : 2;
                double pu = Math.fma(target[u] - image[u], t, image[u]);
                double pv = Math.fma(target[v] - image[v], t, image[v]);
                var face = plane.tileFaceAt(pu, pv, null, true);
                if (face == null) return null;
                point[u] = pu;
                point[v] = pv;
                point[axis] = Math.fma(target[axis] - image[axis], t, image[axis]);
                return face;
            }
            coordinates(point, Math.fma(target[0] - image[0], t, image[0]), Math.fma(target[1] - image[1], t, image[1]), Math.fma(target[2] - image[2], t, image[2]));
            return plane.faceAt(point[0], point[1], point[2], null, true);
        }

        private boolean lazyTerminal(Plane plane, int planeIndex, double bound, double receiverSide) {
            int key = imageKeys[1] * cacheStride + planeIndex + cacheStride + cacheStride * cacheStride;
            if (imageStamps[key] != imageEpoch) return false;
            long started = profile == null ? 0L : System.nanoTime();
            if (profile != null) { profile.imageHits++; profile.lazyTerminalChecks++; }
            if (cacheProfile != null) cacheProfile.imageHits++;
            int offset = key * 4;
            double a = cachedImages[offset];
            if (a * receiverSide <= 0.0) {
                rememberGeometryFailure();
                searchEvaluations++;
                if (profile != null) { profile.evaluated++; profile.attemptedDepth[3]++; profile.sideRejected++; profile.lazyTerminalMisses++; profile.geometryNanos += System.nanoTime() - started; }
                return true;
            }

            double t = a / (a + receiverSide);
            var image = images[3];
            image[0] = cachedImages[offset + 1]; image[1] = cachedImages[offset + 2]; image[2] = cachedImages[offset + 3];
            var point = points[2];
            var face = intersectFace(plane, image, receiverCoordinates, t, point);
            if (face == null) {
                rememberGeometryFailure();
                searchEvaluations++;
                if (profile != null) { profile.evaluated++; profile.attemptedDepth[3]++; profile.faceRejected++; profile.lazyTerminalMisses++; profile.geometryNanos += System.nanoTime() - started; }
                return true;
            }

            sequence[2] = plane;
            imageSides[2] = a;
            faces[2] = face;
            if (profile != null) profile.geometryNanos += System.nanoTime() - started;
            evaluate(3, bound, receiverSide, true);
            return true;
        }

        private void markGeometryUnresolved() {
            if (emptyProofTrace != null) {
                emptyProofTrace.markUnresolved();
                emptyProofTrace = null;
            }
        }

        private void rememberGeometryFailure() {
            if (geometryTrace != null && recordGeometry && geometryKey >= 0) geometryTrace.reject(geometryKey);
        }

        private double weakest() {
            return bestCount < limit ? 0.0 : bestAmplitude[bestCount - 1];
        }

        private void evaluate(int depth, double upperCoefficient, double receiverSide) {
            evaluate(depth, upperCoefficient, receiverSide, false);
        }

        private void evaluate(int depth, double upperCoefficient, double receiverSide, boolean terminalReady) {
            if (geometryTrace != null && !recordGeometry && geometryKey >= 0 && geometryTrace.rejected(geometryKey)) {
                geometryTrace.countRejected();
                visibilityAvoided++;
                return;
            }
            searchEvaluations++;
            if (profile != null) { profile.evaluated++; profile.attemptedDepth[depth]++; }
            long started = profile == null ? 0L : System.nanoTime();
            int stage = 0;
            try {
                if (imageSides[depth - 1] * receiverSide <= 0.0) { rememberGeometryFailure(); if (profile != null) profile.sideRejected++; return; }
                double cutoff = weakest();
                double upper = sourceAmplitude * upperCoefficient;
                if (upper <= cutoff) { markGeometryUnresolved(); distanceRejected++; if (profile != null) profile.imageDistanceRejected++; return; }

                boolean deferDistance = cutoff == 0.0 && reuseBeams && !cardinalBeams;
                double distance = deferDistance ? -1.0 : distance(images[depth], receiverCoordinates);
                if (!deferDistance && (!(distance > 0.0) || upper / Math.max(1.0, distance) <= cutoff)) { markGeometryUnresolved(); distanceRejected++; if (profile != null) profile.imageDistanceRejected++; return; }

                double coefficient;
                int cachedPath = geometryTrace == null || recordGeometry || geometryKey < 0 ? -1 : geometryTrace.pathIndex(geometryKey);
                if (cachedPath >= 0) {
                    coefficient = geometryTrace.restore(cachedPath, depth, points, legDistances);
                } else {
                    var target = terminalReady ? points[depth - 1] : receiverCoordinates;
                    for (int i = terminalReady ? depth - 2 : depth - 1; i >= 0; i--) {
                        var plane = sequence[i];
                        double a = imageSides[i], b = i == depth - 1 ? receiverSide : side(target, plane.reference);
                        if (a * b <= 0.0) { rememberGeometryFailure(); if (profile != null) profile.sideRejected++; return; }

                        double t = a / (a + b);
                        var image = images[i + 1];
                        var point = points[i];
                        var face = intersectFace(plane, image, target, t, point);
                        if (face == null) { rememberGeometryFailure(); if (profile != null) profile.faceRejected++; return; }

                        faces[i] = face;
                        target = point;
                    }
                    coefficient = 1.0;
                    var previous = images[0];
                    for (int i = 0; i < depth; i++) {
                        var surface = faces[i].surface();
                        var next = i + 1 == depth ? receiverCoordinates : points[i + 1];
                        double incomingSide = side(previous, surface), outgoingSide = side(next, surface);
                        if (incomingSide * outgoingSide <= 0.0) { rememberGeometryFailure(); if (profile != null) profile.geometryRejected++; return; }

                        double first = i == 0 ? distance(previous, points[i]) : legDistances[i];
                        double second = distance(points[i], next);
                        if (first <= 1.0e-9 || second <= 1.0e-9) { rememberGeometryFailure(); if (profile != null) profile.geometryRejected++; return; }

                        legDistances[i] = first;
                        legDistances[i + 1] = second;
                        coefficient *= surface.materialInterface() && incomingSide > 0.0 ? -surface.reflectionCoefficient() : surface.reflectionCoefficient();
                        previous = points[i];
                    }
                    markGeometryUnresolved();
                    if (geometryTrace != null && recordGeometry && geometryKey >= 0)
                        geometryTrace.rememberPath(geometryKey, depth, coefficient, points, legDistances);
                }
                if (distance < 0.0) {
                    distance = distance(images[depth], receiverCoordinates);
                    if (!(distance > 0.0) || upper / Math.max(1.0, distance) <= cutoff) { markGeometryUnresolved(); distanceRejected++; if (profile != null) profile.imageDistanceRejected++; return; }
                }

                double amplitude = sourceAmplitude * Math.abs(coefficient) / Math.max(1.0, distance);
                if (amplitude <= weakest()) { if (profile != null) profile.amplitudeAfterGeometryRejected++; return; }
                if (profile != null) { long now = System.nanoTime(); profile.geometryNanos += now - started; started = now; stage = 1; }
                double factor = 1.0;
                boolean primitive = transmission instanceof CoordinateTransmission;
                if (primitive) {
                    var coordinates = (CoordinateTransmission) transmission;
                    var from = images[0];
                    for (int i = 0; i <= depth; i++) {
                        var to = i == depth ? receiverCoordinates : points[i];
                        double leg = coordinates.factorCoordinates(from[0], from[1], from[2], to[0], to[1], to[2], legDistances[i]);
                        if (!validTransmission(leg) || leg == 0.0) { if (profile != null) profile.transmissionRejected++; return; }

                        factor *= leg;
                        if (amplitude * factor <= weakest()) { if (profile != null) profile.transmissionRejected++; return; }

                        from = to;
                    }
                } else {
                    var previousPoint = transmitter;
                    for (int i = 0; i <= depth; i++) {
                        var next = receiver;
                        if (i < depth) {
                            var point = points[i];
                            next = new WavePathGeometry.Point(point[0], point[1], point[2]);
                            materialPoints[i] = next;
                        }
                        double leg = transmission.factor(previousPoint, next, legDistances[i]);
                        if (!validTransmission(leg) || leg == 0.0) { if (profile != null) profile.transmissionRejected++; return; }

                        factor *= leg;
                        if (amplitude * factor <= weakest()) { if (profile != null) profile.transmissionRejected++; return; }

                        previousPoint = next;
                    }
                }

                amplitude *= factor;
                if (amplitude <= weakest()) { if (profile != null) profile.transmissionRejected++; return; }
                if (profile != null) { long now = System.nanoTime(); profile.transmissionNanos += now - started; started = now; stage = 2; }
                List<Bounce> retained = null;
                double tag = 0.0;
                if (depthArrivals != null) {
                    if (!depthArrivals.includeDepth(depth)) { if (profile != null) profile.filterRejected++; return; }
                } else if (arrivals != null && selectedArrivals == null) {
                    if (primitive) for (int i = 0; i < depth; i++) {
                        var point = points[i];
                        materialPoints[i] = new WavePathGeometry.Point(point[0], point[1], point[2]);
                    }
                    var first = new Bounce(faces[0].index(), materialPoints[0]);
                    retained = switch (depth) {
                        case 1 -> List.of(first);
                        case 2 -> List.of(first, new Bounce(faces[1].index(), materialPoints[1]));
                        case 3 -> List.of(first, new Bounce(faces[1].index(), materialPoints[1]), new Bounce(faces[2].index(), materialPoints[2]));
                        default -> throw new IllegalStateException("Invalid reflection depth");
                    };
                    tag = arrivals.includeTag(retained);
                    if (Double.isNaN(tag)) {
                        if (profile != null) profile.filterRejected++;
                        if (arrivals instanceof AbortablePathArrivalConsumer abortable && abortable.abortSearch()) {
                            aborted = true;
                            markGeometryUnresolved();
                        }
                        return;
                    }
                }

                int slot = bestCount;
                while (slot > 0 && amplitude > bestAmplitude[slot - 1]) slot--;
                int end = Math.min(bestCount, limit - 1);
                int length = end - slot;
                if (length > 0) {
                    System.arraycopy(bestAmplitude, slot, bestAmplitude, slot + 1, length);
                    System.arraycopy(bestDistance, slot, bestDistance, slot + 1, length);
                    System.arraycopy(bestCoefficient, slot, bestCoefficient, slot + 1, length);
                    if (depthArrivals != null || selectedArrivals != null) System.arraycopy(bestDepth, slot, bestDepth, slot + 1, length);
                    if (selectedArrivals != null) {
                        System.arraycopy(bestSurfaceIndices, slot * MAX_REFLECTION_BOUNCES, bestSurfaceIndices, (slot + 1) * MAX_REFLECTION_BOUNCES, length * MAX_REFLECTION_BOUNCES);
                        System.arraycopy(bestCoordinates, slot * MAX_REFLECTION_BOUNCES * 3, bestCoordinates, (slot + 1) * MAX_REFLECTION_BOUNCES * 3, length * MAX_REFLECTION_BOUNCES * 3);
                    } else if (depthArrivals == null && arrivals != null) {
                        System.arraycopy(bestBounces, slot, bestBounces, slot + 1, length);
                        System.arraycopy(bestTags, slot, bestTags, slot + 1, length);
                    }
                }
                bestAmplitude[slot] = amplitude;
                bestDistance[slot] = distance;
                bestCoefficient[slot] = coefficient;
                if (depthArrivals != null || selectedArrivals != null) bestDepth[slot] = depth;
                if (selectedArrivals != null) {
                    int offset = slot * MAX_REFLECTION_BOUNCES;
                    for (int i = 0; i < depth; i++) {
                        bestSurfaceIndices[offset + i] = faces[i].index();
                        System.arraycopy(points[i], 0, bestCoordinates, (offset + i) * 3, 3);
                    }
                } else if (depthArrivals == null && arrivals != null) {
                    bestBounces[slot] = retained;
                    bestTags[slot] = tag;
                }
                bestCount = Math.min(bestCount + 1, limit);
                if (profile != null) profile.selected++;
            } finally {
                if (profile != null) {
                    long elapsed = System.nanoTime() - started;
                    if (stage == 0) profile.geometryNanos += elapsed;
                    else if (stage == 1) profile.transmissionNanos += elapsed;
                    else profile.selectionNanos += elapsed;
                }
            }
        }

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
                            if (couldReach(surfaces.planes[p], sourceSides[slot], sideMin[p], sideMax[p], mirrorX[slot], mirrorY[slot], mirrorZ[slot], minX, minY, minZ, maxX, maxY, maxZ)) scratch[count++] = p;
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
                regionalFaces[p] = plane.tile(u, v, null, false);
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

    public static final class BatchOutput {
        final double[] amplitude, phase, power, real, imaginary;
        final int[] paths;
        final boolean cartesian;

        public BatchOutput(int size) {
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

        public double amplitudeAt(int index) {
            return cartesian ? Math.hypot(real[index], imaginary[index]) : amplitude[index];
        }

        public double phaseAt(int index) {
            return cartesian ? Math.atan2(imaginary[index], real[index]) : phase[index];
        }

        public int size() { return paths.length; }
        public int pathsAt(int index) { return paths[index]; }
        public double powerAt(int index) { return power[index]; }

        public void clear() { Arrays.fill(paths, -1); }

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
        return evaluateFusedRows(surfaces, sources, receivers, batch, maxPaths, transmission, zeroDirectLoss, output, regionalDominance, false, false);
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

    public static Result finishReception(WaveMultipathMath.Accumulator accumulator) { return finish(accumulator, null, 0); }

    public static void finishReception(WaveMultipathMath.Accumulator accumulator, BatchOutput output, int slot) { finish(accumulator, Objects.requireNonNull(output), slot); }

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
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, surfaces, transmission, reuseDirect, directAmplitude, directDelaySeconds, null, 0, 0, null, 0, null, null, false);
    }

    private static Result evaluatePrepared(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission, boolean reuseDirect, double directAmplitude, double directDelaySeconds, PreparedBatch batch, int sourceOffset, int receiverOffset, BatchOutput output, int slot, WaveMultipathMath.Accumulator reusableAccumulator, int[] regionPlanes, boolean bounded) {
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, surfaces, transmission, reuseDirect, directAmplitude, directDelaySeconds, batch, sourceOffset, receiverOffset, output, slot, reusableAccumulator, regionPlanes, bounded, Double.NEGATIVE_INFINITY);
    }

    private static Result evaluatePrepared(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission, boolean reuseDirect, double directAmplitude, double directDelaySeconds, PreparedBatch batch, int sourceOffset, int receiverOffset, BatchOutput output, int slot, WaveMultipathMath.Accumulator reusableAccumulator, int[] regionPlanes, boolean bounded, double omittedUpper) {
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, surfaces, transmission, reuseDirect, directAmplitude, directDelaySeconds, batch, sourceOffset, receiverOffset, output, slot, reusableAccumulator, regionPlanes, bounded, omittedUpper, null);
    }

    private static Result evaluatePrepared(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission, boolean reuseDirect, double directAmplitude, double directDelaySeconds, PreparedBatch batch, int sourceOffset, int receiverOffset, BatchOutput output, int slot, WaveMultipathMath.Accumulator reusableAccumulator, int[] regionPlanes, boolean bounded, double omittedUpper, ArrivalConsumer arrivals) {
        return evaluatePrepared(transmitter, receiver, frequencyHz, propagationSpeed, sourceAmplitude, initialPhaseRadians, maxPaths, surfaces, transmission, reuseDirect, directAmplitude, directDelaySeconds, batch, sourceOffset, receiverOffset, output, slot, reusableAccumulator, regionPlanes, bounded, omittedUpper, arrivals, true);
    }

    private static Result evaluatePrepared(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, PreparedSurfaces surfaces, PathTransmission transmission, boolean reuseDirect, double directAmplitude, double directDelaySeconds, PreparedBatch batch, int sourceOffset, int receiverOffset, BatchOutput output, int slot, WaveMultipathMath.Accumulator reusableAccumulator, int[] regionPlanes, boolean bounded, double omittedUpper, ArrivalConsumer arrivals, boolean combine) {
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

        WaveMultipathMath.Accumulator accumulator = !combine ? null : reusableAccumulator == null ? new WaveMultipathMath.Accumulator() : reusableAccumulator;
        if (combine && reusableAccumulator != null) accumulator.reset();
        long stageStarted;
        if (reuseDirect) {
            if (Double.isFinite(directAmplitude)) {
                if (combine) accumulator.add(directAmplitude, frequencyHz, directDelaySeconds, initialPhaseRadians);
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
                if (combine) accumulator.add(sourceAmplitude * directTransmission / Math.max(1.0, directDistance), frequencyHz, directDistance / propagationSpeed, initialPhaseRadians);
            }
        }
        if (maxPaths == 1 || surfaces.planes.length == 0 || sourceAmplitude == 0.0) {
            if (profile != null) profile.directOnly.increment();
            Result result = combine ? finish(accumulator, output, slot) : null;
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
            double pathTransmission = transmission.reflectedFactor(transmitter, bounceX, bounceY, bounceZ, receiver, distance * fraction, distance * (1.0 - fraction));
            if (sample) profile.transmissionNanos.add(System.nanoTime() - stageStarted);
            if (!validTransmission(pathTransmission)) {
                if (profile != null) profile.rejectedTransmission.increment();
                continue;
            }

            double amplitude = sourceAmplitude * pathTransmission
                    * Math.abs(coefficient) / Math.max(1.0, distance);
            if (amplitude == 0.0) {
                continue;
            }

            double inversion = coefficient < 0.0 ? Math.PI : 0.0;
            stageStarted = sample ? System.nanoTime() : 0L;
            if (combine) accumulator.add(amplitude, frequencyHz, distance / propagationSpeed, initialPhaseRadians + inversion);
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
        Result result = combine ? finish(accumulator, output, slot) : null;
        if (sample) profile.totalNanos.add(System.nanoTime() - totalStarted);
        return result;
        } finally {
            candidates.busy = false;
        }
    }
}