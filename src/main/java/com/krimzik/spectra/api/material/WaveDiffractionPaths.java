package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.api.ReceptionPairDiagnostics;
import com.krimzik.spectra.api.ReceptionPairParallelism;
import com.krimzik.spectra.math.FrequencyDoppler;
import com.krimzik.spectra.math.FrequencyPropagation;
import com.krimzik.spectra.math.WaveCapturedPathTiming;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;

import java.util.List;
import java.util.function.DoublePredicate;
import java.util.function.Supplier;

final class WaveDiffractionPaths {
    @FunctionalInterface
    interface AirLeg {
        double lossDb(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance);

        default Supplier<PartitionLeg> partitionLegs() { return null; }

        default double lossDbAtFrequency(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance, double localFrequency) {
            return lossDb(from, to, distance);
        }
    }

    interface PartitionLeg extends AirLeg, AutoCloseable {
        @Override
        void close();
    }

    @FunctionalInterface
    interface Arrival {
        default double minimumAmplitude() { return 0.0; }

        void accept(WavePathGeometry.Point edge, double amplitude, double delay, double phase);
    }

    interface Frame {
        WavePathGeometry.Point worldPoint(WavePathGeometry.Point local);
        WavePathGeometry.Point velocityAt(WavePathGeometry.Point local);
    }

    @FunctionalInterface
    interface ReflectorMotion {
        FrequencyMotionSnapshot at(int surfaceIndex, WavePathGeometry.Point point);
    }

    private static final WavePathGeometry.Point ZERO = new WavePathGeometry.Point(0.0, 0.0, 0.0);
    private static final double MAX_FROZEN_DISPLACEMENT_WAVELENGTH = 0.05, MAX_RELATIVE_FIELD_FREQUENCY_CHANGE = 0.001, MAX_RELATIVE_FROZEN_DISPLACEMENT = 0.001;
    private static final double MAX_SHADOW_AMPLITUDE = WavePathGeometry.knifeEdgeAmplitudeFactor(0.0) * (1.0 + 1.0e-12);

    static final class ThreeLegMotion {
        double shifted, delay, fieldWavelength;
        private final double[] airFrequencies = new double[3];

        boolean evaluate(double frequency, double speed, WavePathGeometry.Point source, WavePathGeometry.Point first, WavePathGeometry.Point second, WavePathGeometry.Point receiver, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, WavePathGeometry.Point av, WavePathGeometry.Point bv, DoublePredicate matches, boolean secondField) {
            double d1 = source.distanceTo(first), d2 = first.distanceTo(second), d3 = second.distanceTo(receiver);
            try {
                double incident1 = FrequencyDoppler.legFrequencies(frequency, speed, source, first, d1, tx.vx(), tx.vy(), tx.vz(), av.x(), av.y(), av.z(), airFrequencies, 0);
                double incident2 = FrequencyDoppler.legFrequencies(incident1, speed, first, second, d2, av.x(), av.y(), av.z(), bv.x(), bv.y(), bv.z(), airFrequencies, 1);
                shifted = FrequencyDoppler.legFrequencies(incident2, speed, second, receiver, d3, bv.x(), bv.y(), bv.z(), rx.vx(), rx.vy(), rx.vz(), airFrequencies, 2);
                if (!matches.test(shifted)) return false;
                fieldWavelength = speed / (secondField ? incident2 : incident1);
                if (!(Math.abs(incident2 / incident1 - 1.0) <= MAX_RELATIVE_FIELD_FREQUENCY_CHANGE)) return false;
            } catch (IllegalArgumentException exception) {
                return false;
            }
            delay = WaveCapturedPathTiming.threeLegEventAge(speed, source, first, second, receiver, tx, av, bv, rx);
            double maxVelocity = Math.max(Math.max(velocityMagnitude(tx), velocityMagnitude(rx)), Math.max(av.distanceTo(ZERO), bv.distanceTo(ZERO)));
            double displacement = maxVelocity * delay;
            return Double.isFinite(frequency * delay) && displacement <= Math.min(MAX_FROZEN_DISPLACEMENT_WAVELENGTH * fieldWavelength, MAX_RELATIVE_FROZEN_DISPLACEMENT * Math.min(d1, Math.min(d2, d3)));
        }
    }

    private static double velocityMagnitude(FrequencyMotionSnapshot motion) {
        double x = motion.vx(), y = motion.vy(), z = motion.vz();
        return Math.sqrt(Math.fma(x, x, Math.fma(y, y, z * z)));
    }

    private static WavePathGeometry.Point velocity(FrequencyMotionSnapshot motion) {
        return Double.doubleToRawLongBits(motion.vx()) == 0L && Double.doubleToRawLongBits(motion.vy()) == 0L && Double.doubleToRawLongBits(motion.vz()) == 0L ? ZERO : new WavePathGeometry.Point(motion.vx(), motion.vy(), motion.vz());
    }

    static double validatedSpectralLoss(AirLeg legs, WavePathGeometry.Point source, WavePathGeometry.Point first, WavePathGeometry.Point second, WavePathGeometry.Point receiver, double d1, double d2, double d3, ThreeLegMotion motion) {
        double l1 = legs.lossDbAtFrequency(source, first, d1, motion.airFrequencies[0]);
        if (!(l1 >= 0.0 && Double.isFinite(l1))) return Double.NaN;
        double l2 = legs.lossDbAtFrequency(first, second, d2, motion.airFrequencies[1]);
        if (!(l2 >= 0.0 && Double.isFinite(l2))) return Double.NaN;
        double l3 = legs.lossDbAtFrequency(second, receiver, d3, motion.airFrequencies[2]);
        if (!(l3 >= 0.0 && Double.isFinite(l3))) return Double.NaN;
        return l1 + l2 + l3;
    }

    private WaveDiffractionPaths() {}

    static boolean shadow(WaveMaterialGeometry.DiffractionEdge edge, WavePathGeometry.Point source, WavePathGeometry.Point receiver) {
        return shadow(edge, source.x(), source.y(), source.z(), receiver);
    }

    private static boolean shadow(WaveMaterialGeometry.DiffractionEdge edge, double sourceX, double sourceY, double sourceZ, WavePathGeometry.Point receiver) {
        double a, b, c, d;
        switch (edge.axis()) {
            case 0 -> { a = sourceY - edge.y(); b = sourceZ - edge.z(); c = receiver.y() - edge.y(); d = receiver.z() - edge.z(); }
            case 1 -> { a = sourceZ - edge.z(); b = sourceX - edge.x(); c = receiver.z() - edge.z(); d = receiver.x() - edge.x(); }
            default -> { a = sourceX - edge.x(); b = sourceY - edge.y(); c = receiver.x() - edge.x(); d = receiver.y() - edge.y(); }
        }

        if ((edge.solidQuadrant() & 1) == 0) { a = -a; c = -c; }
        if ((edge.solidQuadrant() & 2) == 0) { b = -b; d = -d; }
        return a > 0.0 && b < 0.0 && c < 0.0 && d > 0.0 ? a * d > b * c : a < 0.0 && b > 0.0 && c > 0.0 && d < 0.0 && b * c > a * d;
    }

    static double excessDistance(WavePathGeometry.Point source, WavePathGeometry.Point bend, WavePathGeometry.Point receiver, double first, double second, double direct) {
        return excessDistance(bend.x() - source.x(), bend.y() - source.y(), bend.z() - source.z(), receiver.x() - bend.x(), receiver.y() - bend.y(), receiver.z() - bend.z(), first, second, direct);
    }

    private static double excessDistance(double ux, double uy, double uz, double vx, double vy, double vz, double first, double second, double direct) {
        double dot = Math.fma(ux, vx, Math.fma(uy, vy, uz * vz));
        double sum = first + second + direct;
        if (dot <= 0.0) return 2.0 * (first * second - dot) / sum;
        double x = Math.fma(uy, vz, -uz * vy), y = Math.fma(uz, vx, -ux * vz), z = Math.fma(ux, vy, -uy * vx);
        double cross = Math.fma(x, x, Math.fma(y, y, z * z));
        return 2.0 * (cross / (first * second + dot)) / sum;
    }

    static boolean cannotDisplace(WavePathGeometry.Point source, WavePathGeometry.Point receiver, double amplitude, double cutoff) {
        return cutoff > 0.0 && cannotDisplace(source.distanceTo(receiver), amplitude, cutoff);
    }

    private static boolean cannotDisplace(double distance, double amplitude, double cutoff) {
        return cutoff > 0.0 && Math.nextUp(FrequencyPropagation.amplitudeThroughPath(amplitude, distance, MAX_SHADOW_AMPLITUDE)) <= cutoff;
    }

    static final class ReflectedPlanCache {
        private static final int SLOTS = 512, PROBES = 12;
        private final WavePathGeometry.Point[] sources = new WavePathGeometry.Point[SLOTS];
        private final Object[] frames = new Object[SLOTS];
        private final ReflectedPlan[] plans = new ReflectedPlan[SLOTS];
        private final boolean[] prepared = new boolean[SLOTS];
        private int queries, hits, bypass;
        private java.lang.ref.WeakReference<WavePathSolver.PreparedSurfaces> surfaces = new java.lang.ref.WeakReference<>(null);

        long retainedArrayBytes() {
            long bytes = prepared.length;
            for (var plan : plans) if (plan != null) bytes += (long) (plan.positive.length + plan.negative.length) * Long.BYTES + (long) plan.planeValues.length * Double.BYTES;
            return bytes;
        }

        ReflectedPlan find(WavePathSolver.PreparedSurfaces surfaces, List<WaveMaterialGeometry.DiffractionEdge> edges, WaveDiffractionPairs.FramedEdges frame, WavePathGeometry.Point source) {
            if (edges.size() > 64 || surfaces.planeCount() > 64 || edges.size() * surfaces.planeCount() < 32) return null;
            if (this.surfaces.get() != surfaces) {
                this.surfaces = new java.lang.ref.WeakReference<>(surfaces);
                java.util.Arrays.fill(sources, null);
                java.util.Arrays.fill(frames, null);
                java.util.Arrays.fill(prepared, false);
                queries = hits = bypass = 0;
            }
            if (bypass > 0) {
                bypass--;
                return null;
            }
            if (queries == 128) {
                boolean lowReuse = hits < 8;
                queries = hits = 0;
                if (lowReuse) {
                    bypass = 255;
                    return null;
                }
            }
            queries++;
            Object identity = frame == null ? edges : frame.identity;
            int hash = source.hashCode() * 31 + System.identityHashCode(identity);
            hash = (hash ^ hash >>> 16) * 0x85ebca6b;
            int home = (hash ^ hash >>> 13) & (SLOTS - 1);
            int slot = home;
            for (int probe = 0; probe < PROBES; probe++, slot = (slot + 1) & (SLOTS - 1)) {
                if (frames[slot] == identity && source.equals(sources[slot])) {
                    hits++;
                    var plan = plans[slot];
                    if (!prepared[slot]) {
                        if (plan == null) plans[slot] = plan = new ReflectedPlan();
                        plan.prepare(surfaces, edges, frame, source);
                        prepared[slot] = true;
                    }
                    return plan;
                }
                if (sources[slot] == null) break;
            }
            if (sources[slot] != null) slot = home;
            sources[slot] = source;
            frames[slot] = identity;
            prepared[slot] = false;
            return null;
        }
    }

    private static int openQuadrant(WaveMaterialGeometry.DiffractionEdge edge, WavePathGeometry.Point point) {
        double a, b;
        switch (edge.axis()) {
            case 0 -> { a = point.y() - edge.y(); b = point.z() - edge.z(); }
            case 1 -> { a = point.z() - edge.z(); b = point.x() - edge.x(); }
            default -> { a = point.x() - edge.x(); b = point.y() - edge.y(); }
        }
        if ((edge.solidQuadrant() & 1) == 0) a = -a;
        if ((edge.solidQuadrant() & 2) == 0) b = -b;
        return a > 0.0 && b < 0.0 ? 1 : a < 0.0 && b > 0.0 ? 2 : 0;
    }

    private static long openMask(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathGeometry.Point point) {
        long mask = 0L;
        for (int i = 0; i < edges.size(); i++) if (openQuadrant(edges.get(i), point) != 0) mask |= 1L << i;
        return mask;
    }

    static final class AxisCandidates {
        private static final int SLOTS = 16;
        private final WavePathGeometry.Point[] sources = new WavePathGeometry.Point[SLOTS], receivers = new WavePathGeometry.Point[SLOTS];
        private final int[][] indices = new int[SLOTS][];
        private final int[] counts = new int[SLOTS];
        private java.lang.ref.WeakReference<List<WaveMaterialGeometry.DiffractionEdge>> geometry = new java.lang.ref.WeakReference<>(null);
        private List<WaveMaterialGeometry.DiffractionEdge> snapshot;
        private int next;

        private static boolean sameCell(double a, double b) {
            return a == b || Math.floor(a) == Math.floor(b) && Math.ceil(a) == Math.ceil(b);
        }

        private static boolean sameCell(WavePathGeometry.Point a, WavePathGeometry.Point b) {
            return sameCell(a.x(), b.x()) && sameCell(a.y(), b.y()) && sameCell(a.z(), b.z());
        }

        int select(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathGeometry.Point source, WavePathGeometry.Point receiver) {
            if (geometry.get() != edges || snapshot != null && !snapshot.equals(edges)) {
                var copy = List.copyOf(edges);
                snapshot = copy == edges ? null : copy;
                geometry = new java.lang.ref.WeakReference<>(edges);
                java.util.Arrays.fill(sources, null);
                java.util.Arrays.fill(receivers, null);
                next = 0;
            }
            for (int i = 0; i < SLOTS && sources[i] != null; i++) if (sameCell(sources[i], source) && sameCell(receivers[i], receiver)) return i;
            int slot = next;
            next = (next + 1) % SLOTS;
            int[] selected = indices[slot];
            if (selected == null) selected = new int[64];
            int count = 0;
            for (int i = 0; i < edges.size(); i++) {
                var edge = edges.get(i);
                if (openQuadrant(edge, receiver) == 0) continue;
                int a = (edge.axis() + 1) % 3, b = (edge.axis() + 2) % 3;
                double last = ReflectedOpen.coordinate(receiver, a) - edge.acrossA(), end = ReflectedOpen.coordinate(receiver, b) - edge.acrossB();
                int directions = 0;
                if (ReflectedOpen.opposite(ReflectedOpen.coordinate(source, a) - edge.acrossA(), last)) directions |= 1 << (2 * b + (end > 0.0 ? 0 : 1));
                if (ReflectedOpen.opposite(ReflectedOpen.coordinate(source, b) - edge.acrossB(), end)) directions |= 1 << (2 * a + (last > 0.0 ? 0 : 1));
                if (directions == 0) continue;
                if (count == selected.length) selected = java.util.Arrays.copyOf(selected, count * 2);
                selected[count++] = (i << 6) | directions;
            }
            indices[slot] = selected;
            counts[slot] = count;
            sources[slot] = source;
            receivers[slot] = receiver;
            return slot;
        }

        long retainedArrayBytes() {
            long bytes = SLOTS * (3L * Long.BYTES + Integer.BYTES);
            for (var entries : indices) if (entries != null) bytes += (long) entries.length * Integer.BYTES;
            return bytes;
        }
    }

    static final class ReflectedOpen extends java.util.AbstractList<WaveMaterialGeometry.DiffractionEdge> {
        private WaveMaterialGeometry.DiffractionEdge[] edges = new WaveMaterialGeometry.DiffractionEdge[0], fullEdges, compactEdges = new WaveMaterialGeometry.DiffractionEdge[0];
        private boolean visited, prepared, ordered;
        private ReflectedOpen oblique;
        private ReflectedOpen[] axial;
        private AxisCandidates candidates;
        private final int[] offsets = new int[4], ranges = new int[6];
        private final double[] apertureRange = new double[2];
        private int[] groups = new int[0];
        private int count, groupCount, fullCount, compactUsed;
        private int parallelAxis = -1;
        private double[] factors = new double[0];

        private void restore() {
            if (fullEdges == null) return;
            edges = fullEdges;
            count = fullCount;
            fullEdges = null;
        }

        ReflectedOpen reset() {
            if (oblique != null) oblique.reset();
            if (axial != null) for (var bucket : axial) bucket.reset();
            restore();
            java.util.Arrays.fill(edges, 0, count, null);
            java.util.Arrays.fill(compactEdges, 0, compactUsed, null);
            count = groupCount = compactUsed = 0;
            parallelAxis = -1;
            visited = prepared = ordered = false;
            return this;
        }

        List<WaveMaterialGeometry.DiffractionEdge> select(List<WaveMaterialGeometry.DiffractionEdge> source, WavePathGeometry.Point point, boolean apertureBounds) {
            return select(source, point, apertureBounds, null);
        }

        private List<WaveMaterialGeometry.DiffractionEdge> selectOblique(List<WaveMaterialGeometry.DiffractionEdge> source, WavePathGeometry.Point point, boolean apertureBounds) {
            if (oblique == null) oblique = new ReflectedOpen();
            return oblique.select(source, point, apertureBounds);
        }

        private static boolean possibleAxisReflection(WaveMaterialGeometry.DiffractionEdge edge, WavePathGeometry.Point source, WavePathGeometry.Point receiver) {
            int axis = edge.axis();
            double x = source.x() - edge.x(), y = source.y() - edge.y(), z = source.z() - edge.z();
            double rx = receiver.x() - edge.x(), ry = receiver.y() - edge.y(), rz = receiver.z() - edge.z();
            boolean a = opposite(axis == 0 ? y : axis == 1 ? z : x, axis == 0 ? ry : axis == 1 ? rz : rx);
            boolean b = opposite(axis == 0 ? z : axis == 1 ? x : y, axis == 0 ? rz : axis == 1 ? rx : ry);
            if (!a && !b) return false;
            double first = axis == 0 ? x : axis == 1 ? y : z, last = axis == 0 ? rx : axis == 1 ? ry : rz;
            double end = first + (last - first);
            if (!(first <= 0.0 && end <= 0.0 || first >= edge.length() && end >= edge.length())) return true;
            return a && b && shadow(edge, source, receiver);
        }

        private static boolean opposite(double a, double b) {
            return a > 0.0 && b < 0.0 || a < 0.0 && b > 0.0;
        }

        private List<WaveMaterialGeometry.DiffractionEdge> select(List<WaveMaterialGeometry.DiffractionEdge> source, WavePathGeometry.Point point, boolean apertureBounds, WavePathGeometry.Point opposite) {
            if (!visited && opposite == null) {
                visited = true;
                return source;
            }
            if (!prepared) {
                if (edges.length < source.size()) edges = new WaveMaterialGeometry.DiffractionEdge[source.size()];
                for (var edge : source) if (openQuadrant(edge, point) != 0 && (opposite == null || possibleAxisReflection(edge, opposite, point))) edges[count++] = edge;
                prepare(apertureBounds, opposite != null);
            } else restore();
            return this;
        }

        private List<WaveMaterialGeometry.DiffractionEdge> selectPlane(List<WaveMaterialGeometry.DiffractionEdge> source, WavePathGeometry.Point point, boolean apertureBounds, WavePathGeometry.Point opposite, int normal, WavePathGeometry.Point center, boolean indexed) {
            if (normal < 0) return selectOblique(source, point, apertureBounds);
            if (!indexed) return select(source, point, apertureBounds, opposite);
            if (axial == null) {
                candidates = new AxisCandidates();
                axial = new ReflectedOpen[6];
                for (int i = 0; i < axial.length; i++) axial[i] = new ReflectedOpen();
            }
            if (!axial[0].prepared) {
                int slot = candidates.select(source, opposite, point);
                int[] indices = candidates.indices[slot];
                for (int i = 0; i < candidates.counts[slot]; i++) {
                    int candidate = indices[i], directions = candidate & 63;
                    var edge = source.get(candidate >>> 6);
                    int axis = edge.axis();
                    double start = coordinate(opposite, axis) - edge.along(), finish = coordinate(point, axis) - edge.along();
                    double limit = start + (finish - start);
                    if (!(start <= 0.0 && limit <= 0.0 || start >= edge.length() && limit >= edge.length())) {
                        for (int mask = directions; mask != 0; mask &= mask - 1) axial[Integer.numberOfTrailingZeros(mask)].addEdge(edge);
                    }
                    if ((directions & (directions - 1)) != 0 && shadow(edge, opposite, point)) {
                        axial[2 * axis].addEdge(edge);
                        axial[2 * axis + 1].addEdge(edge);
                    }
                }
                for (int i = 0; i < axial.length; i++) {
                    var bucket = axial[i];
                    bucket.prepare(apertureBounds, true);
                    bucket.prepareParallel(i / 2, opposite, point);
                }
            }
            var bucket = axial[2 * normal + (coordinate(center, normal) > coordinate(opposite, normal) ? 1 : 0)];
            bucket.restore();
            return bucket;
        }

        private static double coordinate(WavePathGeometry.Point point, int axis) {
            return axis == 0 ? point.x() : axis == 1 ? point.y() : point.z();
        }

        private void addEdge(WaveMaterialGeometry.DiffractionEdge edge) {
            if (count == edges.length) edges = java.util.Arrays.copyOf(edges, Math.max(64, count * 2));
            edges[count++] = edge;
        }

        private void prepare(boolean apertureBounds, boolean filtered) {
            if (apertureBounds && count > Long.SIZE) {
                ordered = true;
                int axis = 0, previous = Integer.MIN_VALUE;
                offsets[0] = 0;
                for (int i = 0; i < count; i++) {
                    var edge = edges[i];
                    if (edge.axis() < axis || edge.axis() == axis && edge.acrossA() < previous) {
                        ordered = false;
                        break;
                    }
                    while (axis < edge.axis()) {
                        offsets[++axis] = i;
                        previous = Integer.MIN_VALUE;
                    }
                    previous = edge.acrossA();
                }
                while (axis < 3) offsets[++axis] = count;
                if (ordered && (count >= 1024 || filtered)) prepareGroups();
            }
            prepared = true;
        }

        private void prepareParallel(int axis, WavePathGeometry.Point source, WavePathGeometry.Point receiver) {
            if (!ordered) return;
            int low = offsets[axis], high = offsets[axis + 1];
            if (high - low < 16) return;
            parallelAxis = axis;
            if (factors.length < (high - low) * 4) factors = new double[(high - low) * 4];
            int a = axis == 0 ? 1 : 0, b = axis == 2 ? 1 : 2;
            double sa = coordinate(source, a), sb = coordinate(source, b), ra = coordinate(receiver, a), rb = coordinate(receiver, b);
            for (int i = low, k = 0; i < high; i++, k += 4) {
                var edge = edges[i];
                double x = axis == 1 ? edge.acrossB() : edge.acrossA(), y = axis == 1 ? edge.acrossA() : edge.acrossB();
                double first = Math.sqrt(Math.fma(sa - x, sa - x, (sb - y) * (sb - y)));
                double second = Math.sqrt(Math.fma(ra - x, ra - x, (rb - y) * (rb - y)));
                factors[k] = edge.along();
                factors[k + 1] = coordinate(receiver, axis) - edge.along();
                factors[k + 2] = first / (first + second);
                factors[k + 3] = edge.length();
            }
        }

        private void prepareGroups() {
            int size = 1;
            for (int i = 1; i < count; i++) {
                var previous = edges[i - 1];
                var edge = edges[i];
                if (previous.axis() != edge.axis() || previous.acrossA() != edge.acrossA()) size++;
                else if (previous.acrossB() > edge.acrossB()) return;
            }
            if (size * 8 > count) return;
            if (groups.length < size + 1) groups = new int[size + 1];
            groups[0] = 0;
            groupCount = 1;
            for (int i = 1; i < count; i++) if (edges[i - 1].axis() != edges[i].axis() || edges[i - 1].acrossA() != edges[i].acrossA()) groups[groupCount++] = i;
            groups[groupCount] = count;
        }

        int[] ranges(WavePathGeometry.Point image, WavePathGeometry.Point receiver) {
            return ranges(image, receiver, null);
        }

        int[] ranges(WavePathGeometry.Point image, WavePathGeometry.Point receiver, AxisAperture aperture) {
            if (!ordered) return null;
            for (int axis = 0; axis < 3; axis++) {
                int other = (axis + 1) % 3;
                double a = other == 0 ? image.x() : other == 1 ? image.y() : image.z(), b = other == 0 ? receiver.x() : other == 1 ? receiver.y() : receiver.z();
                int low = bound(offsets[axis], offsets[axis + 1], Math.min(a, b), true);
                int high = bound(low, offsets[axis + 1], Math.max(a, b), false);
                ranges[axis * 2] = low;
                ranges[axis * 2 + 1] = high;
            }
            if (groupCount > 0 || parallelAxis >= 0) compact(image, receiver, aperture);
            return ranges;
        }

        private void compact(WavePathGeometry.Point image, WavePathGeometry.Point receiver, AxisAperture aperture) {
            if (compactEdges.length < count) compactEdges = new WaveMaterialGeometry.DiffractionEdge[count];
            int output = 0;
            for (int axis = 0; axis < 3; axis++) {
                int low = ranges[axis * 2], high = ranges[axis * 2 + 1];
                if (low >= high) continue;
                if (axis == parallelAxis) {
                    double mirror = coordinate(image, axis);
                    for (int i = low, k = (low - offsets[axis]) * 4; i < high; i++, k += 4) {
                        double start = mirror - factors[k];
                        double bend = Math.fma(factors[k + 1] - start, factors[k + 2], start);
                        if (bend > 0.0 && bend < factors[k + 3]) compactEdges[output++] = edges[i];
                    }
                    continue;
                }
                if (groupCount == 0) {
                    System.arraycopy(edges, low, compactEdges, output, high - low);
                    output += high - low;
                    continue;
                }
                int other = (axis + 2) % 3;
                double a = other == 0 ? image.x() : other == 1 ? image.y() : image.z(), b = other == 0 ? receiver.x() : other == 1 ? receiver.y() : receiver.z();
                double min = Math.min(a, b), max = Math.max(a, b);
                int group = java.util.Arrays.binarySearch(groups, 0, groupCount + 1, low);
                if (group < 0) {
                    System.arraycopy(edges, low, compactEdges, output, high - low);
                    output += high - low;
                    continue;
                }
                for (; group < groupCount && groups[group] < high; group++) {
                    int start = groups[group], end = Math.min(groups[group + 1], high);
                    double lower = min, upper = max;
                    if (aperture != null && aperture.normal() != axis) {
                        if (!aperture.secondInterval(axis, edges[start].acrossA(), apertureRange)) continue;
                        lower = Math.max(lower, apertureRange[0]);
                        upper = Math.min(upper, apertureRange[1]);
                        if (lower >= upper) continue;
                    }
                    int first = boundSecond(start, end, lower, true);
                    int last = boundSecond(first, end, upper, false);
                    if (first >= last) continue;
                    System.arraycopy(edges, first, compactEdges, output, last - first);
                    output += last - first;
                }
            }
            fullEdges = edges;
            fullCount = count;
            edges = compactEdges;
            count = output;
            compactUsed = Math.max(compactUsed, output);
            ranges[0] = 0;
            java.util.Arrays.fill(ranges, 1, ranges.length, output);
        }

        private int bound(int low, int high, double coordinate, boolean upper) {
            while (low < high) {
                int mid = (low + high) >>> 1;
                int value = edges[mid].acrossA();
                if (value < coordinate || upper && value == coordinate) low = mid + 1;
                else high = mid;
            }
            return low;
        }

        private int boundSecond(int low, int high, double coordinate, boolean upper) {
            while (low < high) {
                int mid = (low + high) >>> 1;
                int value = edges[mid].acrossB();
                if (value < coordinate || upper && value == coordinate) low = mid + 1;
                else high = mid;
            }
            return low;
        }

        @Override
        public WaveMaterialGeometry.DiffractionEdge get(int index) { return edges[java.util.Objects.checkIndex(index, count)]; }

        @Override
        public int size() { return count; }

        long retainedArrayBytes() {
            long bytes = (long) factors.length * Double.BYTES + (candidates == null ? 0L : candidates.retainedArrayBytes());
            if (axial != null) for (var bucket : axial) bytes += bucket.retainedArrayBytes();
            return bytes + (oblique == null ? 0L : oblique.retainedArrayBytes()) + (long) ((fullEdges == null ? edges.length : fullEdges.length) + compactEdges.length) * Long.BYTES + (offsets.length + ranges.length + groups.length) * Integer.BYTES + (long) apertureRange.length * Double.BYTES;
        }
    }

    private static final class ReflectedPlan {
        long[] positive = new long[0], negative = new long[0];
        WavePathGeometry.Point[] localImages = new WavePathGeometry.Point[0], images = new WavePathGeometry.Point[0];
        WavePathGeometry.Point localSource;
        long openPositive, openNegative, activePlanes;
        double[] planeValues = new double[0];

        void prepare(WavePathSolver.PreparedSurfaces surfaces, List<WaveMaterialGeometry.DiffractionEdge> edges, WaveDiffractionPairs.FramedEdges frame, WavePathGeometry.Point source) {
            int count = surfaces.planeCount(), size = edges.size();
            if (positive.length < count) {
                positive = new long[count];
                negative = new long[count];
                localImages = new WavePathGeometry.Point[count];
                images = new WavePathGeometry.Point[count];
                planeValues = new double[count * 7];
            } else {
                java.util.Arrays.fill(positive, 0L);
                java.util.Arrays.fill(negative, 0L);
            }
            localSource = frame == null ? source : frame.local(source);
            long pa = 0L, na = 0L;
            for (int i = 0; i < size; i++) {
                int quadrant = openQuadrant(edges.get(i), localSource);
                if (quadrant == 1) pa |= 1L << i;
                else if (quadrant == 2) na |= 1L << i;
            }
            openPositive = pa;
            openNegative = na;
            long active = 0L;
            for (int plane = 0; plane < count; plane++) {
                var reference = surfaces.jointPlaneReference(plane);
                double side = planeSide(source, reference);
                if (side == 0.0 || !Double.isFinite(side)) continue;
                var normal = reference.normal();
                double x = Math.fma(-2.0 * side, normal.x(), source.x()), y = Math.fma(-2.0 * side, normal.y(), source.y()), z = Math.fma(-2.0 * side, normal.z(), source.z());
                if (!(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z))) continue;
                var image = new WavePathGeometry.Point(x, y, z);
                var localImage = frame == null ? image : frame.local(image);
                var center = reference.center();
                double nx = normal.x(), ny = normal.y(), nz = normal.z();
                double inverseNorm = 1.0 / Math.sqrt(Math.fma(nx, nx, Math.fma(ny, ny, nz * nz)));
                nx *= inverseNorm;
                ny *= inverseNorm;
                nz *= inverseNorm;
                double sourceSide = Math.fma(source.x() - center.x(), nx, Math.fma(source.y() - center.y(), ny, (source.z() - center.z()) * nz));
                double mx = source.x() - 2.0 * sourceSide * nx, my = source.y() - 2.0 * sourceSide * ny, mz = source.z() - 2.0 * sourceSide * nz;
                long p = 0L, n = 0L;
                for (int i = 0; i < size; i++) {
                    var edge = edges.get(i);
                    int quadrant = openQuadrant(edge, localImage);
                    if (quadrant == 0) continue;
                    var start = frame == null ? edge.start() : frame.starts[i];
                    var end = frame == null ? edge.end() : frame.ends[i];
                    if (!surfaces.jointEdgeMayReflect(plane, mx, my, mz, sourceSide, nx, ny, nz, start, end)) continue;
                    if (quadrant == 1) p |= 1L << i;
                    else n |= 1L << i;
                }
                positive[plane] = p;
                negative[plane] = n;
                if ((p | n) != 0L) {
                    active |= 1L << plane;
                    images[plane] = image;
                    localImages[plane] = localImage;
                    int offset = plane * 7;
                    planeValues[offset] = nx;
                    planeValues[offset + 1] = ny;
                    planeValues[offset + 2] = nz;
                    planeValues[offset + 3] = sourceSide;
                    planeValues[offset + 4] = mx;
                    planeValues[offset + 5] = my;
                    planeValues[offset + 6] = mz;
                }
            }
            activePlanes = active;
        }

        long eligible(int plane, ReflectedPlan receiver) {
            return receiver == null ? positive[plane] | negative[plane] : positive[plane] & receiver.openNegative | negative[plane] & receiver.openPositive;
        }
    }

    static void visitReflected(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point source, WavePathGeometry.Point receiver, double frequency, double speed, double amplitude, double phase, AirLeg legs, WaveArrivalSelection selection, WaveDiffractionPairs.Workspace workspace) {
        visitReflected(edges, surfaces, source, receiver, frequency, speed, amplitude, phase, legs, selection, workspace, null, null, null, null, null);
    }

    static void visitReflected(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point source, WavePathGeometry.Point receiver, double frequency, double speed, double amplitude, double phase, AirLeg legs, WaveArrivalSelection selection, WaveDiffractionPairs.Workspace workspace, WaveDiffractionPairs.FramedEdges frame, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, DoublePredicate matches, ReflectorMotion reflectorMotion) {
        visitReflected(edges, surfaces, source, receiver, frequency, speed, amplitude, phase, legs, selection, workspace, frame, tx, rx, matches, reflectorMotion, 0, surfaces.planeCount());
    }

    static void visitReflected(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point source, WavePathGeometry.Point receiver, double frequency, double speed, double amplitude, double phase, AirLeg legs, WaveArrivalSelection selection, WaveDiffractionPairs.Workspace workspace, WaveDiffractionPairs.FramedEdges frame, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, DoublePredicate matches, ReflectorMotion reflectorMotion, int firstPlane, int endPlane) {
        if (!(frequency > 0.0 && Double.isFinite(frequency) && speed > 0.0 && Double.isFinite(speed) && amplitude > 0.0 && Double.isFinite(amplitude) && Double.isFinite(phase)) || edges.isEmpty() || firstPlane >= endPlane || cannotDisplace(source, receiver, amplitude, selection.minimumAmplitude())) return;
        double scale = 4.0 * (frequency / speed);
        if (!Double.isFinite(scale)) return;
        if (frame == null && edges.size() > Long.SIZE && endPlane - firstPlane >= 16) {
            if (edges.size() >= 8192 && endPlane - firstPlane >= 96 && tx != null && rx != null && (rx.vx() != 0.0 || rx.vy() != 0.0 || rx.vz() != 0.0) && matches instanceof ReceptionPairParallelism.FrequencyMatch parallelMatch
                    && WaveReflectedDiffractionParallel.visit(edges, surfaces, source, receiver, frequency, speed, scale, amplitude, phase, legs, selection, workspace, tx, rx, parallelMatch, reflectorMotion, firstPlane, endPlane)) return;
            visitDenseReflectedWorld(edges, surfaces, source, receiver, frequency, speed, scale, amplitude, phase, legs, selection, workspace, tx, rx, matches, reflectorMotion, firstPlane, endPlane);
            return;
        }
        ReflectedPlan forward = workspace.reflectedPlans().find(surfaces, edges, frame, source);
        ReflectedPlan backward = workspace.reflectedPlans().find(surfaces, edges, frame, receiver);
        var localSource = frame == null ? source : forward == null ? workspace.local(frame, source) : forward.localSource;
        var localReceiver = frame == null ? receiver : backward == null ? workspace.local(frame, receiver) : backward.localSource;
        boolean masked = edges.size() <= Long.SIZE;
        long sourceOpen = !masked ? -1L : forward == null ? openMask(edges, localSource) : forward.openPositive | forward.openNegative;
        long receiverOpen = !masked ? -1L : backward == null ? openMask(edges, localReceiver) : backward.openPositive | backward.openNegative;
        if ((sourceOpen | receiverOpen) == 0L) return;
        long planes = forward == null || backward == null ? -1L : forward.activePlanes | backward.activePlanes;
        if (forward != null && backward != null) {
            if (firstPlane > 0) planes &= -1L << firstPlane;
            if (endPlane < Long.SIZE) planes &= (1L << endPlane) - 1L;
        }
        for (int next = firstPlane; forward == null || backward == null ? next < endPlane : planes != 0L;) {
            int plane;
            if (forward == null || backward == null) plane = next++;
            else {
                plane = Long.numberOfTrailingZeros(planes);
                planes &= planes - 1;
            }
            long first = forward == null ? receiverOpen : forward.eligible(plane, backward) & receiverOpen, second = backward == null ? sourceOpen : backward.eligible(plane, forward) & sourceOpen;
            if ((first | second) == 0L) continue;
            var reference = surfaces.jointPlaneReference(plane);
            double planeAmplitude = Math.min(amplitude, Math.nextUp(amplitude * surfaces.jointPlaneMaximumCoefficient(plane)));
            if (first != 0L) visitReflectedOrder(edges, surfaces, plane, reference, source, receiver, frequency, speed, scale, amplitude, planeAmplitude, phase, legs, selection, workspace, false, frame, localReceiver, forward, first, tx, rx, matches, reflectorMotion, false);
            if (second != 0L) visitReflectedOrder(edges, surfaces, plane, reference, receiver, source, frequency, speed, scale, amplitude, planeAmplitude, phase, legs, selection, workspace, true, frame, localSource, backward, second, tx, rx, matches, reflectorMotion, false);
        }
    }

    private static long denseMask(int size) {
        return size < Long.SIZE ? (1L << size) - 1L : -1L;
    }

    static void visitDenseReflectedWorld(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point source, WavePathGeometry.Point receiver, double frequency, double speed, double scale, double amplitude, double phase, AirLeg legs, WaveArrivalSelection selection, WaveDiffractionPairs.Workspace workspace, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, DoublePredicate matches, ReflectorMotion reflectorMotion, int firstPlane, int endPlane) {
        var sourceOpen = workspace.reflectedOpen(true);
        var receiverOpen = workspace.reflectedOpen(false);
        boolean filter = endPlane - firstPlane >= 16;
        boolean indexed = edges.size() <= 32768 && endPlane - firstPlane >= 48;
        boolean apertureBounds = edges.size() >= 8192 || edges.size() >= 4096 && (long) edges.size() * (endPlane - firstPlane) >= 8192L * 96;
        try {
            for (int plane = firstPlane; plane < endPlane; plane++) {
                var reference = surfaces.jointPlaneReference(plane);
                double planeAmplitude = Math.min(amplitude, Math.nextUp(amplitude * surfaces.jointPlaneMaximumCoefficient(plane)));
                var normal = reference.normal();
                boolean axial = filter && (normal.x() == 0.0 ? 0 : 1) + (normal.y() == 0.0 ? 0 : 1) + (normal.z() == 0.0 ? 0 : 1) == 1;
                int axis = !axial ? -1 : normal.x() != 0.0 ? 0 : normal.y() != 0.0 ? 1 : 2;
                var first = !filter ? receiverOpen.select(edges, receiver, apertureBounds) : receiverOpen.selectPlane(edges, receiver, apertureBounds, source, axis, reference.center(), indexed);
                if (!first.isEmpty()) visitReflectedOrder(first, surfaces, plane, reference, source, receiver, frequency, speed, scale, amplitude, planeAmplitude, phase, legs, selection, workspace, false, null, receiver, null, denseMask(first.size()), tx, rx, matches, reflectorMotion, apertureBounds);
                var second = !filter ? sourceOpen.select(edges, source, apertureBounds) : sourceOpen.selectPlane(edges, source, apertureBounds, receiver, axis, reference.center(), indexed);
                if (!second.isEmpty()) visitReflectedOrder(second, surfaces, plane, reference, receiver, source, frequency, speed, scale, amplitude, planeAmplitude, phase, legs, selection, workspace, true, null, source, null, denseMask(second.size()), tx, rx, matches, reflectorMotion, apertureBounds);
            }
        } finally {
            sourceOpen.reset();
            receiverOpen.reset();
        }
    }

    private record AxisAperture(int normal, int u, int v, double offset, double sign, double distance, double mirrorU, double mirrorV, double minU, double maxU, double minV, double maxV) {
        static AxisAperture create(WavePathSolver.PreparedSurfaces surfaces, int plane, double sourceSide, double nx, double ny, double nz, double mx, double my, double mz) {
            var aperture = surfaces.jointAxisAperture(plane);
            if (aperture == null) return null;
            int normal = aperture.axis(), u = normal == 0 ? 1 : 0, v = normal == 2 ? 1 : 2;
            double direction = coordinate(nx, ny, nz, normal);
            double distance = Math.abs(sourceSide);
            double scale = Math.max(Math.max(Math.abs(mx), Math.abs(my)), Math.max(Math.abs(mz), Math.abs(aperture.offset())));
            scale = Math.max(scale, Math.max(Math.max(Math.abs(aperture.minU()), Math.abs(aperture.maxU())), Math.max(Math.abs(aperture.minV()), Math.abs(aperture.maxV()))));
            if (!(Math.abs(direction) == 1.0 && distance >= 0.01 && distance <= 1.0e7 && scale <= 1.0e7)) return null;
            double margin = 0.02 + 1.0e-7 * (scale + 1.0e7);
            return new AxisAperture(normal, u, v, aperture.offset(), Math.copySign(1.0, sourceSide * direction), distance, coordinate(mx, my, mz, u), coordinate(mx, my, mz, v), aperture.minU() - margin, aperture.maxU() + margin, aperture.minV() - margin, aperture.maxV() + margin);
        }

        private static double coordinate(double x, double y, double z, int axis) { return axis == 0 ? x : axis == 1 ? y : z; }

        boolean secondInterval(int axis, int acrossA, double[] interval) {
            interval[0] = Double.NEGATIVE_INFINITY;
            interval[1] = Double.POSITIVE_INFINITY;
            if (Math.abs((double) acrossA) > 1.0e7) return true;
            int a = (axis + 1) % 3, b = (axis + 2) % 3;
            double low, high;
            if (a == normal) {
                double side = sign * (acrossA - offset);
                if (side <= 0.0) return false;
                double mirror = b == u ? mirrorU : mirrorV;
                double min = b == u ? minU : minV, max = b == u ? maxU : maxV;
                low = min - side / distance * (mirror - min);
                high = max - side / distance * (mirror - max);
            } else {
                double mirror = a == u ? mirrorU : mirrorV;
                double min = a == u ? minU : minV, max = a == u ? maxU : maxV;
                double c = mirror - min, d = max - mirror;
                double first = distance * (min - acrossA), second = distance * (acrossA - max);
                double minSide = 0.0, maxSide = Double.POSITIVE_INFINITY;
                if (Math.abs(c) < 1.0e-8 || Math.abs(d) < 1.0e-8) return true;
                if (c > 0.0) minSide = Math.max(minSide, first / c);
                else maxSide = Math.min(maxSide, first / c);
                if (d > 0.0) minSide = Math.max(minSide, second / d);
                else maxSide = Math.min(maxSide, second / d);
                if (maxSide < minSide - 1.0) return false;
                low = sign > 0.0 ? offset + minSide : offset - maxSide;
                high = sign > 0.0 ? offset + maxSide : offset - minSide;
            }
            if (Double.isNaN(low) || Double.isNaN(high)) return true;
            interval[0] = low - 1.0;
            interval[1] = high + 1.0;
            return interval[0] < interval[1];
        }

        boolean mayReflect(WaveMaterialGeometry.DiffractionEdge edge) {
            double x = edge.x(), y = edge.y(), z = edge.z(), length = edge.length();
            if (Math.abs(x) + length > 1.0e7 || Math.abs(y) + length > 1.0e7 || Math.abs(z) + length > 1.0e7) return true;
            int axis = edge.axis();
            double near = sign * (coordinate(x, y, z, normal) - offset);
            double far = near + (axis == normal ? sign * length : 0.0);
            double high = Math.max(near, far);
            if (high <= 0.0) return false;
            double low = Math.max(0.0, Math.min(near, far));
            double a = coordinate(x, y, z, u), b = coordinate(x, y, z, v);
            return overlaps(a, a + (axis == u ? length : 0.0), low, high, mirrorU, minU, maxU) && overlaps(b, b + (axis == v ? length : 0.0), low, high, mirrorV, minV, maxV);
        }

        private boolean overlaps(double start, double end, double low, double high, double mirror, double minimum, double maximum) {
            double a = mirror - minimum, b = maximum - mirror;
            return distance * (end - minimum) + a * (a >= 0.0 ? high : low) >= 0.0 && distance * (maximum - start) + b * (b >= 0.0 ? high : low) >= 0.0;
        }
    }

    private static double planeSide(WavePathGeometry.Point point, WavePathSolver.Surface surface) {
        var c = surface.center();
        var n = surface.normal();
        return Math.fma(point.x() - c.x(), n.x(), Math.fma(point.y() - c.y(), n.y(), (point.z() - c.z()) * n.z()));
    }

    private static void visitReflectedOrder(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathSolver.PreparedSurfaces surfaces, int plane, WavePathSolver.Surface reference, WavePathGeometry.Point source, WavePathGeometry.Point receiver, double frequency, double speed, double scale, double amplitude, double planeAmplitude, double phase, AirLeg legs, WaveArrivalSelection selection, WaveDiffractionPairs.Workspace workspace, boolean reverse, WaveDiffractionPairs.FramedEdges frame, WavePathGeometry.Point localReceiver, ReflectedPlan plan, long remaining, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, DoublePredicate matches, ReflectorMotion reflectorMotion, boolean denseWorld) {
        var center = reference.center();
        double nx, ny, nz, sourceSide, mirrorX, mirrorY, mirrorZ;
        WavePathGeometry.Point image, localImage;
        if (plan == null) {
            double side = planeSide(source, reference);
            if (side == 0.0 || !Double.isFinite(side)) return;
            var normal = reference.normal();
            double x = Math.fma(-2.0 * side, normal.x(), source.x()), y = Math.fma(-2.0 * side, normal.y(), source.y()), z = Math.fma(-2.0 * side, normal.z(), source.z());
            if (!(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z))) return;
            image = new WavePathGeometry.Point(x, y, z);
            nx = normal.x();
            ny = normal.y();
            nz = normal.z();
            double inverseNorm = 1.0 / Math.sqrt(Math.fma(nx, nx, Math.fma(ny, ny, nz * nz)));
            nx *= inverseNorm;
            ny *= inverseNorm;
            nz *= inverseNorm;
            sourceSide = Math.fma(source.x() - center.x(), nx, Math.fma(source.y() - center.y(), ny, (source.z() - center.z()) * nz));
            mirrorX = source.x() - 2.0 * sourceSide * nx;
            mirrorY = source.y() - 2.0 * sourceSide * ny;
            mirrorZ = source.z() - 2.0 * sourceSide * nz;
            localImage = frame == null ? image : frame.local(image);
        } else {
            image = plan.images[plane];
            localImage = plan.localImages[plane];
            int offset = plane * 7;
            nx = plan.planeValues[offset];
            ny = plan.planeValues[offset + 1];
            nz = plan.planeValues[offset + 2];
            sourceSide = plan.planeValues[offset + 3];
            mirrorX = plan.planeValues[offset + 4];
            mirrorY = plan.planeValues[offset + 5];
            mirrorZ = plan.planeValues[offset + 6];
        }
        double direct = image.distanceTo(receiver);
        if (!(direct > 0.0 && Double.isFinite(direct)) || cannotDisplace(direct, planeAmplitude, selection.minimumAmplitude())) return;
        boolean masked = edges.size() <= Long.SIZE;
        var aperture = denseWorld && edges.size() > Long.SIZE ? AxisAperture.create(surfaces, plane, sourceSide, nx, ny, nz, mirrorX, mirrorY, mirrorZ) : null;
        int[] ranges = !masked && edges instanceof ReflectedOpen open ? open.ranges(localImage, localReceiver, aperture) : null;
        for (int next = ranges == null ? 0 : ranges[0], range = 0; masked ? remaining != 0L : ranges != null || next < edges.size();) {
            int i;
            if (ranges != null) {
                while (range < 3 && next >= ranges[range * 2 + 1]) {
                    range++;
                    if (range < 3) next = ranges[range * 2];
                }
                if (range == 3) break;
                i = next++;
            } else if (!masked) i = next++;
            else {
                i = Long.numberOfTrailingZeros(remaining);
                remaining &= remaining - 1;
            }
            var edge = edges.get(i);
            if (!shadow(edge, localImage, localReceiver) || aperture != null && !aperture.mayReflect(edge)) continue;
            int axis = edge.axis();
            double position = WavePathGeometry.diffractionOffset(localImage.x(), localImage.y(), localImage.z(), localReceiver, edge.x(), edge.y(), edge.z(), axis, edge.length());
            if (!Double.isFinite(position)) continue;
            workspace.candidates++;
            double ex = edge.x() + (axis == 0 ? position : 0.0), ey = edge.y() + (axis == 1 ? position : 0.0), ez = edge.z() + (axis == 2 ? position : 0.0);
            WavePathGeometry.Point localBend = null, bend = null;
            if (frame != null) {
                var start = frame.starts[i];
                var end = frame.ends[i];
                double fraction = position / edge.length();
                double px = Math.fma(end.x() - start.x(), fraction, start.x()), py = Math.fma(end.y() - start.y(), fraction, start.y()), pz = Math.fma(end.z() - start.z(), fraction, start.z());
                if (!surfaces.jointBendMayReflect(plane, mirrorX, mirrorY, mirrorZ, sourceSide, nx, ny, nz, px, py, pz)) continue;
                localBend = new WavePathGeometry.Point(ex, ey, ez);
                bend = frame.world(localBend);
                ex = bend.x(); ey = bend.y(); ez = bend.z();
            }
            double edgeSide = Math.fma(ex - center.x(), nx, Math.fma(ey - center.y(), ny, (ez - center.z()) * nz));
            if (sourceSide * edgeSide <= 0.0) continue;
            double denominator = sourceSide + edgeSide;
            if (denominator == 0.0) continue;
            double t = sourceSide / denominator;
            double bx = Math.fma(ex - mirrorX, t, mirrorX), by = Math.fma(ey - mirrorY, t, mirrorY), bz = Math.fma(ez - mirrorZ, t, mirrorZ);
            if (frame == null && !shadow(edge, bx, by, bz, localReceiver)) continue;
            var face = surfaces.jointFaceAt(plane, bx, by, bz);
            if (face == null) continue;
            var bounce = new WavePathGeometry.Point(bx, by, bz);
            if (frame != null && !shadow(edge, frame.local(bounce), localReceiver)) continue;
            if (bend == null) bend = localBend = new WavePathGeometry.Point(ex, ey, ez);
            var hit = face.surface();
            double coefficient = hit.reflectionCoefficient();
            if (hit.materialInterface() && planeSide(reverse ? bend : source, hit) > 0.0) coefficient = -coefficient;
            if (coefficient == 0.0) continue;
            double d1 = source.distanceTo(bounce), d2 = bounce.distanceTo(bend), d3 = bend.distanceTo(receiver), first = image.distanceTo(bend), distance = d1 + d2 + d3;
            if (!(d1 > 0.0 && d2 > 0.0 && d3 > 0.0 && first > 0.0 && Double.isFinite(distance))) continue;
            ThreeLegMotion motion = null;
            double localScale = scale;
            if (tx != null) {
                motion = workspace.threeLegMotion();
                var av = velocity(reflectorMotion.at(face.index(), bounce));
                var bv = frame == null ? ZERO : frame.velocity(localBend);
                if (!motion.evaluate(frequency, speed, reverse ? receiver : source, reverse ? bend : bounce, reverse ? bounce : bend, reverse ? source : receiver, tx, rx, reverse ? bv : av, reverse ? av : bv, matches, !reverse)) {
                    workspace.motionRejected++;
                    continue;
                }
                localScale = 4.0 / motion.fieldWavelength;
            }
            double squared = localScale * excessDistance(image, bend, receiver, first, d3, direct);
            if (!(squared >= 0.0 && Double.isFinite(squared))) continue;
            double parameter = Math.sqrt(squared);
            if (!Double.isFinite(parameter * parameter)) continue;
            double diffraction = WavePathGeometry.knifeEdgeAmplitudeFactor(parameter);
            double factor = Math.abs(coefficient) * diffraction;
            double unattenuated = FrequencyPropagation.amplitudeThroughPath(amplitude, distance, factor);
            workspace.supported++;
            if (!(unattenuated > selection.minimumAmplitude())) { workspace.amplitudeRejected++; continue; }
            double loss;
            if (motion == null) {
                double l1 = reverse ? legs.lossDb(receiver, bend, d3) : legs.lossDb(source, bounce, d1);
                if (!(l1 >= 0.0 && Double.isFinite(l1))) { workspace.materialRejected++; continue; }
                double l2 = reverse ? legs.lossDb(bend, bounce, d2) : legs.lossDb(bounce, bend, d2);
                if (!(l2 >= 0.0 && Double.isFinite(l2))) { workspace.materialRejected++; continue; }
                double l3 = reverse ? legs.lossDb(bounce, source, d1) : legs.lossDb(bend, receiver, d3);
                if (!(l3 >= 0.0 && Double.isFinite(l3))) { workspace.materialRejected++; continue; }
                loss = l1 + l2 + l3;
            } else loss = validatedSpectralLoss(legs, reverse ? receiver : source, reverse ? bend : bounce, reverse ? bounce : bend, reverse ? source : receiver, reverse ? d3 : d1, d2, reverse ? d1 : d3, motion);
            if (!Double.isFinite(loss)) { workspace.materialRejected++; continue; }
            workspace.validated++;
            double received = unattenuated * FrequencyMaterialAttenuation.waveAmplitudeFactor(loss);
            double delay = motion == null ? distance / speed : motion.delay, offset = phase + (coefficient < 0.0 ? Math.PI : 0.0) + WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(parameter);
            if (!(received > selection.minimumAmplitude() && Double.isFinite(received) && Double.isFinite(frequency * delay) && Double.isFinite(offset))) { if (Double.isFinite(received) && received <= selection.minimumAmplitude()) workspace.amplitudeRejected++; continue; }
            selection.acceptMixed(motion == null ? selection.carrierFrequency() : motion.shifted, received, delay, offset, bounce, bend, reverse);
            workspace.offered++;
        }
    }

    private record Spectral(FrequencyMotionSnapshot source, FrequencyMotionSnapshot receiver, DoublePredicate matches, WaveArrivalSelection selection) {}

    static double incidentFrequency(double frequency, double speed, FrequencyMotionSnapshot source, WavePathGeometry.Point edge, double first) {
        if (source.vx() == 0.0 && source.vy() == 0.0 && source.vz() == 0.0) return frequency;
        return FrequencyDoppler.receivedFrequencyHz(frequency, speed, edge.x() - source.x(), edge.y() - source.y(), edge.z() - source.z(), first, source.vx(), source.vy(), source.vz(), 0.0, 0.0, 0.0);
    }

    static double receivedFrequency(double incident, double speed, FrequencyMotionSnapshot receiver, WavePathGeometry.Point edge, double second) {
        if (receiver.vx() == 0.0 && receiver.vy() == 0.0 && receiver.vz() == 0.0) return incident;
        return FrequencyDoppler.receivedFrequencyHz(incident, speed, receiver.x() - edge.x(), receiver.y() - edge.y(), receiver.z() - edge.z(), second, 0.0, 0.0, 0.0, receiver.vx(), receiver.vy(), receiver.vz());
    }

    static double movingDelay(double speed, FrequencyMotionSnapshot source, WavePathGeometry.Point edge, double first, double second) {
        if (source.vx() == 0.0 && source.vy() == 0.0 && source.vz() == 0.0) return FrequencyPropagation.travelTimeSeconds(first + second, speed);
        return WaveCapturedPathTiming.previousEventAge(second / speed, speed, edge.x() - source.x(), edge.y() - source.y(), edge.z() - source.z(), source.vx(), source.vy(), source.vz(), 0.0, 0.0, 0.0);
    }

    static void visitSpectral(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathGeometry.Point source, WavePathGeometry.Point receiver, double frequency, double speed, double amplitude, double phase, AirLeg legs, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, DoublePredicate matches, WaveArrivalSelection selection, long[] firstMask, long[] lastMask, long[] firstSide, long[] lastSide) {
        visit(edges, source, receiver, frequency, speed, amplitude, phase, legs, selection, new Spectral(tx, rx, matches, selection), firstMask, lastMask, firstSide, lastSide);
    }

    static void visitSpectral(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathGeometry.Point source, WavePathGeometry.Point receiver, double frequency, double speed, double amplitude, double phase, AirLeg legs, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, DoublePredicate matches, WaveArrivalSelection selection) {
        visit(edges, source, receiver, frequency, speed, amplitude, phase, legs, selection, new Spectral(tx, rx, matches, selection), null, null, null, null);
    }

    static void visit(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathGeometry.Point source, WavePathGeometry.Point receiver, double frequency, double speed, double amplitude, double phase, AirLeg legs, Arrival arrivals) {
        visitStationary(edges, source, receiver, frequency, speed, amplitude, phase, legs, arrivals);
    }

    static double movingEdgeDelay(double speed, FrequencyMotionSnapshot source, FrequencyMotionSnapshot receiver, WavePathGeometry.Point edge, WavePathGeometry.Point velocity) {
        return WaveCapturedPathTiming.twoLegEventAge(speed, receiver.x() - edge.x(), receiver.y() - edge.y(), receiver.z() - edge.z(), edge.x() - source.x(), edge.y() - source.y(), edge.z() - source.z(), source.vx(), source.vy(), source.vz(), velocity.x(), velocity.y(), velocity.z(), receiver.vx(), receiver.vy(), receiver.vz());
    }

    static void visitInFrame(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathGeometry.Point source, WavePathGeometry.Point receiver, WavePathGeometry.Point worldSource, WavePathGeometry.Point worldReceiver, Frame frame, double frequency, double speed, double amplitude, double phase, AirLeg legs, Arrival arrivals, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, DoublePredicate matches) {
        visitFrame(edges, source, receiver, frequency, speed, amplitude, phase, legs, arrivals, tx == null ? null : new Spectral(tx, rx, matches, (WaveArrivalSelection) arrivals), frame, worldSource, worldReceiver);
    }

    private static void visitFrame(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathGeometry.Point source, WavePathGeometry.Point receiver, double frequency, double speed, double amplitude, double phase, AirLeg legs, Arrival arrivals, Spectral spectral, Frame frame, WavePathGeometry.Point worldSource, WavePathGeometry.Point worldReceiver) {
        if (!(frequency > 0.0 && Double.isFinite(frequency) && speed > 0.0 && Double.isFinite(speed) && amplitude > 0.0 && Double.isFinite(amplitude) && Double.isFinite(phase))) return;
        double direct = source.distanceTo(receiver);
        if (!(direct > 0.0 && Double.isFinite(direct))) return;
        double cutoff = arrivals.minimumAmplitude();
        if (cannotDisplace(direct, amplitude, cutoff)) return;
        double scale = 4.0 * (frequency / speed);
        if (!Double.isFinite(scale)) return;
        var timing = ReceptionPairDiagnostics.current();
        long candidates = 0L, supported = 0L, validated = 0L, offered = 0L, motionRejected = 0L, amplitudeRejected = 0L, materialRejected = 0L;
        for (int i = 0; i < edges.size(); i++) {
            var edge = edges.get(i);
            if (!shadow(edge, source, receiver)) continue;
            var bend = edge.point(source, receiver);
            if (bend == null) continue;
            if (timing != null) candidates++;
            double first = source.distanceTo(bend), second = bend.distanceTo(receiver), distance = first + second;
            if (!(first > 0.0 && second > 0.0 && Double.isFinite(distance))) continue;
            var worldBend = frame.worldPoint(bend);
            WavePathGeometry.Point velocity = null;
            double localFrequency = frequency, shifted = frequency, localScale = scale, firstFrequency = frequency, secondFrequency = frequency;
            if (spectral != null) {
                try {
                    velocity = frame.velocityAt(bend);
                    if (velocity == null || velocity.x() == 0.0 && velocity.y() == 0.0 && velocity.z() == 0.0) {
                        velocity = null;
                        localFrequency = firstFrequency = secondFrequency = incidentFrequency(frequency, speed, spectral.source(), worldBend, first);
                        shifted = receivedFrequency(secondFrequency, speed, spectral.receiver(), worldBend, second);
                    } else {
                        var frequencies = spectral.selection().interactionFrequencies();
                        FrequencyDoppler.interactionFrequencies(frequency, speed, spectral.source(), spectral.receiver(), worldBend, velocity, first, second, frequencies);
                        firstFrequency = frequencies[0];
                        localFrequency = frequencies[1];
                        secondFrequency = frequencies[2];
                        shifted = frequencies[3];
                    }
                } catch (IllegalArgumentException exception) {
                    if (timing != null) motionRejected++;
                    continue;
                }
                if (!spectral.matches().test(shifted)) { if (timing != null) motionRejected++; continue; }
                localScale = 4.0 * (localFrequency / speed);
            }

            double squared = localScale * excessDistance(source, bend, receiver, first, second, direct);
            if (!(squared >= 0.0 && Double.isFinite(squared))) continue;
            double parameter = Math.sqrt(squared);
            if (!Double.isFinite(parameter * parameter)) continue;
            double diffraction = WavePathGeometry.knifeEdgeAmplitudeFactor(parameter);
            if (timing != null) supported++;
            cutoff = arrivals.minimumAmplitude();
            if (cutoff > 0.0 && FrequencyPropagation.amplitudeThroughPath(amplitude, distance, diffraction) <= cutoff) { if (timing != null) amplitudeRejected++; continue; }
            double firstLoss = spectral == null ? legs.lossDb(worldSource, worldBend, first) : legs.lossDbAtFrequency(worldSource, worldBend, first, firstFrequency);
            if (!(firstLoss >= 0.0 && Double.isFinite(firstLoss))) { if (timing != null) materialRejected++; continue; }
            double secondLoss = spectral == null ? legs.lossDb(worldBend, worldReceiver, second) : legs.lossDbAtFrequency(worldBend, worldReceiver, second, secondFrequency);
            if (!(secondLoss >= 0.0 && Double.isFinite(secondLoss))) { if (timing != null) materialRejected++; continue; }
            if (timing != null) validated++;
            double factor = FrequencyMaterialAttenuation.waveAmplitudeFactor(firstLoss + secondLoss) * diffraction;
            double received = FrequencyPropagation.amplitudeThroughPath(amplitude, distance, factor);
            if (received > cutoff) {
                double offset = phase + WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(parameter);
                if (spectral == null) { arrivals.accept(worldBend, received, FrequencyPropagation.travelTimeSeconds(distance, speed), offset); if (timing != null) offered++; }
                else {
                    double delay = velocity == null ? movingDelay(speed, spectral.source(), worldBend, first, second) : movingEdgeDelay(speed, spectral.source(), spectral.receiver(), worldBend, velocity);
                    if (Double.isFinite(frequency * delay)) { spectral.selection().acceptEdge(shifted, received, delay, offset, worldBend); if (timing != null) offered++; }
                }
            } else if (Double.isFinite(received)) if (timing != null) amplitudeRejected++;
        }
        if (timing != null) timing.diffraction(ReceptionPairDiagnostics.DiffractionStage.SINGLE, new ReceptionPairDiagnostics.DiffractionCounts(candidates, supported, validated, offered, motionRejected, amplitudeRejected, materialRejected));
    }

    private static void visitStationary(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathGeometry.Point source, WavePathGeometry.Point receiver, double frequency, double speed, double amplitude, double phase, AirLeg legs, Arrival arrivals) {
        if (!(frequency > 0.0 && Double.isFinite(frequency) && speed > 0.0 && Double.isFinite(speed) && amplitude > 0.0 && Double.isFinite(amplitude) && Double.isFinite(phase))) return;
        double direct = source.distanceTo(receiver);
        if (!(direct > 0.0 && Double.isFinite(direct))) return;
        double cutoff = arrivals.minimumAmplitude();
        if (cannotDisplace(direct, amplitude, cutoff)) return;
        double scale = 4.0 * (frequency / speed);
        if (!Double.isFinite(scale)) return;
        double sx = source.x(), sy = source.y(), sz = source.z(), rx = receiver.x(), ry = receiver.y(), rz = receiver.z();
        var timing = ReceptionPairDiagnostics.current();
        long candidates = 0L, supported = 0L, validated = 0L, offered = 0L, motionRejected = 0L, amplitudeRejected = 0L, materialRejected = 0L;
        for (int i = 0; i < edges.size(); i++) {
            var edge = edges.get(i);
            if (!shadow(edge, sx, sy, sz, receiver)) continue;
            int axis = edge.axis();
            double position = WavePathGeometry.diffractionOffset(sx, sy, sz, receiver, edge.x(), edge.y(), edge.z(), axis, edge.length());
            if (!Double.isFinite(position)) continue;
            if (timing != null) candidates++;
            double x = edge.x() + (axis == 0 ? position : 0.0), y = edge.y() + (axis == 1 ? position : 0.0), z = edge.z() + (axis == 2 ? position : 0.0);
            double ux = x - sx, uy = y - sy, uz = z - sz, vx = rx - x, vy = ry - y, vz = rz - z;
            double first = Math.sqrt(Math.fma(ux, ux, Math.fma(uy, uy, uz * uz))), second = Math.sqrt(Math.fma(vx, vx, Math.fma(vy, vy, vz * vz))), distance = first + second;
            if (!(first > 0.0 && second > 0.0 && Double.isFinite(distance))) continue;
            double squared = scale * excessDistance(ux, uy, uz, vx, vy, vz, first, second, direct);
            if (!(squared >= 0.0 && Double.isFinite(squared))) continue;
            double parameter = Math.sqrt(squared);
            if (!Double.isFinite(parameter * parameter)) continue;
            double diffraction = WavePathGeometry.knifeEdgeAmplitudeFactor(parameter);
            if (timing != null) supported++;
            cutoff = arrivals.minimumAmplitude();
            if (cutoff > 0.0 && FrequencyPropagation.amplitudeThroughPath(amplitude, distance, diffraction) <= cutoff) { if (timing != null) amplitudeRejected++; continue; }
            var bend = new WavePathGeometry.Point(x, y, z);
            double firstLoss = legs.lossDb(source, bend, first);
            if (!(firstLoss >= 0.0 && Double.isFinite(firstLoss))) { if (timing != null) materialRejected++; continue; }
            double secondLoss = legs.lossDb(bend, receiver, second);
            if (!(secondLoss >= 0.0 && Double.isFinite(secondLoss))) { if (timing != null) materialRejected++; continue; }
            if (timing != null) validated++;
            double factor = FrequencyMaterialAttenuation.waveAmplitudeFactor(firstLoss + secondLoss) * diffraction;
            double received = FrequencyPropagation.amplitudeThroughPath(amplitude, distance, factor);
            if (received > cutoff) { arrivals.accept(bend, received, FrequencyPropagation.travelTimeSeconds(distance, speed), phase + WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(parameter)); if (timing != null) offered++; }
            else if (Double.isFinite(received)) if (timing != null) amplitudeRejected++;
        }
        if (timing != null) timing.diffraction(ReceptionPairDiagnostics.DiffractionStage.SINGLE, new ReceptionPairDiagnostics.DiffractionCounts(candidates, supported, validated, offered, motionRejected, amplitudeRejected, materialRejected));
    }

    private static void visit(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathGeometry.Point source, WavePathGeometry.Point receiver, double frequency, double speed, double amplitude, double phase, AirLeg legs, Arrival arrivals, Spectral spectral, long[] firstMask, long[] lastMask, long[] firstSide, long[] lastSide) {
        if (!(frequency > 0.0 && Double.isFinite(frequency) && speed > 0.0 && Double.isFinite(speed) && amplitude > 0.0 && Double.isFinite(amplitude) && Double.isFinite(phase))) return;
        double direct = source.distanceTo(receiver);
        if (!(direct > 0.0 && Double.isFinite(direct))) return;
        double cutoff = arrivals.minimumAmplitude();
        if (cannotDisplace(direct, amplitude, cutoff)) return;
        double scale = 4.0 * (frequency / speed);
        if (!Double.isFinite(scale)) return;
        var timing = ReceptionPairDiagnostics.current();
        long candidates = 0L, supported = 0L, validated = 0L, offered = 0L, motionRejected = 0L, amplitudeRejected = 0L, materialRejected = 0L;
        int next = 0;
        long bits = 0L;
        while (next < edges.size() || bits != 0L) {
            int i;
            if (firstMask == null) i = next++;
            else {
                if (bits == 0L) {
                    int word = next >>> 6;
                    bits = firstMask[word] & lastMask[word] & (firstSide[word] ^ lastSide[word]);
                    next += 64;
                    if (bits == 0L) continue;
                }
                i = next - 64 + Long.numberOfTrailingZeros(bits);
                bits &= bits - 1;
            }
            var edge = edges.get(i);
            if (!shadow(edge, source, receiver)) continue;
            var bend = edge.point(source, receiver);
            if (bend == null) continue;
            if (timing != null) candidates++;
            double first = source.distanceTo(bend), second = bend.distanceTo(receiver), distance = first + second;
            if (!(first > 0.0 && second > 0.0 && Double.isFinite(distance))) continue;
            double localFrequency, shifted;
            try {
                localFrequency = incidentFrequency(frequency, speed, spectral.source(), bend, first);
                shifted = receivedFrequency(localFrequency, speed, spectral.receiver(), bend, second);
            } catch (IllegalArgumentException exception) {
                if (timing != null) motionRejected++;
                continue;
            }
            if (!spectral.matches().test(shifted)) { if (timing != null) motionRejected++; continue; }
            double localScale = 4.0 * (localFrequency / speed);

            double squared = localScale * excessDistance(source, bend, receiver, first, second, direct);
            if (!(squared >= 0.0 && Double.isFinite(squared))) continue;
            double parameter = Math.sqrt(squared);
            if (!Double.isFinite(parameter * parameter)) continue;
            double diffraction = WavePathGeometry.knifeEdgeAmplitudeFactor(parameter);
            if (timing != null) supported++;
            cutoff = arrivals.minimumAmplitude();
            if (cutoff > 0.0 && FrequencyPropagation.amplitudeThroughPath(amplitude, distance, diffraction) <= cutoff) { if (timing != null) amplitudeRejected++; continue; }
            double firstLoss = legs.lossDbAtFrequency(source, bend, first, localFrequency);
            if (!(firstLoss >= 0.0 && Double.isFinite(firstLoss))) { if (timing != null) materialRejected++; continue; }
            double secondLoss = legs.lossDbAtFrequency(bend, receiver, second, localFrequency);
            if (!(secondLoss >= 0.0 && Double.isFinite(secondLoss))) { if (timing != null) materialRejected++; continue; }
            if (timing != null) validated++;
            double factor = FrequencyMaterialAttenuation.waveAmplitudeFactor(firstLoss + secondLoss) * diffraction;
            double received = FrequencyPropagation.amplitudeThroughPath(amplitude, distance, factor);
            if (received > cutoff) {
                double offset = phase + WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(parameter);
                double delay = movingDelay(speed, spectral.source(), bend, first, second);
                if (Double.isFinite(frequency * delay)) { spectral.selection().acceptEdge(shifted, received, delay, offset, bend); if (timing != null) offered++; }
            } else if (Double.isFinite(received)) if (timing != null) amplitudeRejected++;
        }
        if (timing != null) timing.diffraction(ReceptionPairDiagnostics.DiffractionStage.SINGLE, new ReceptionPairDiagnostics.DiffractionCounts(candidates, supported, validated, offered, motionRejected, amplitudeRejected, materialRejected));
    }
}