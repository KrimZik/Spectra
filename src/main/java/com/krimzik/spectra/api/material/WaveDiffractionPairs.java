package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.api.ReceptionPairDiagnostics;
import com.krimzik.spectra.api.ReceptionPairParallelism;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WaveDoubleKnifeEdge;
import com.krimzik.spectra.math.WaveMixedPathSolver;
import com.krimzik.spectra.math.WaveParallelPathSolver;
import com.krimzik.spectra.math.FrequencyPropagation;
import com.krimzik.spectra.math.MaterialAttenuationMath;

import java.util.Arrays;
import java.util.List;
import java.util.function.DoublePredicate;
import java.util.function.UnaryOperator;

final class WaveDiffractionPairs {
    @FunctionalInterface
    interface Candidate {
        void accept(WaveMaterialGeometry.DiffractionEdge first, WaveMaterialGeometry.DiffractionEdge second, double firstPosition, double secondPosition);
    }

    @FunctionalInterface
    interface IsolatedArrival {
        void accept(WavePathGeometry.Point first, WavePathGeometry.Point second, double amplitude, double distance, double firstParameter, double secondParameter);
    }

    enum Model { ISOLATED, COUPLED, PERPENDICULAR, REFLECTED, PRODUCTION }

    static final class Workspace {
        private IsolatedEvaluation evaluation;
        private CoupledEvaluation coupled;
        private WaveMixedPathSolver crossSolver;
        private WaveParallelPathSolver.Path crossPath;
        private final CrossProjection[] crossProjections = new CrossProjection[4];
        private int nextCrossProjection;
        private WavePathGeometry.Point[] crossNormals = new WavePathGeometry.Point[0];
        private CrossEdges localFromEdges, localToEdges;
        private CrossEdges crossFrom, crossTo;
        private EndpointCache endpoints;

        WavePathGeometry.Point local(FramedEdges frame, WavePathGeometry.Point point) {
            if (frame.inverse == null) return point;
            if (endpoints == null) endpoints = new EndpointCache();
            return endpoints.local(frame, point);
        }

        private static final class EndpointCache {
            private final EndpointTable[] tables = new EndpointTable[4];
            private int next;
            private EndpointTable last;

            WavePathGeometry.Point local(FramedEdges frame, WavePathGeometry.Point point) {
                var identity = frame.identity;
                var table = last;
                if (table == null || table.frame != identity) {
                    table = null;
                    for (var candidate : tables) if (candidate != null && candidate.frame == identity) { table = candidate; break; }
                    if (table == null) {
                        table = tables[next];
                        if (table == null) tables[next] = table = new EndpointTable();
                        table.reset(identity);
                        next = (next + 1) % tables.length;
                    }
                    last = table;
                }
                return table.local(frame, point);
            }
        }

        private static final class EndpointTable {
            private static final int SIZE = 256, PROBES = 8;
            private final WavePathGeometry.Point[] world = new WavePathGeometry.Point[SIZE], local = new WavePathGeometry.Point[SIZE];
            private Object frame;
            private WavePathGeometry.Point previous, transformed, alternate, alternateLocal;
            private int queries, hits, bypass;

            void reset(Object identity) {
                frame = identity;
                Arrays.fill(world, null);
                previous = transformed = alternate = alternateLocal = null;
                queries = hits = bypass = 0;
            }

            WavePathGeometry.Point local(FramedEdges frame, WavePathGeometry.Point point) {
                if (point.equals(previous)) return transformed;
                if (point.equals(alternate)) return remember(point, alternateLocal);
                if (bypass > 0) {
                    bypass--;
                    return remember(point, frame.local(point));
                }
                if (queries == 128) {
                    boolean lowReuse = hits < 8;
                    queries = hits = 0;
                    if (lowReuse) {
                        bypass = 255;
                        return remember(point, frame.local(point));
                    }
                }
                queries++;
                int hash = point.hashCode();
                hash = (hash ^ hash >>> 16) * 0x85ebca6b;
                int home = (hash ^ hash >>> 13) & (SIZE - 1), slot = home;
                for (int probe = 0; probe < PROBES; probe++, slot = (slot + 1) & (SIZE - 1)) {
                    if (point.equals(world[slot])) {
                        hits++;
                        return remember(point, local[slot]);
                    }
                    if (world[slot] == null) break;
                }
                if (world[slot] != null) slot = home;
                var result = frame.local(point);
                world[slot] = point;
                local[slot] = result;
                return remember(point, result);
            }

            private WavePathGeometry.Point remember(WavePathGeometry.Point point, WavePathGeometry.Point result) {
                alternate = previous;
                alternateLocal = transformed;
                previous = point;
                return transformed = result;
            }
        }

        private WaveDiffractionPaths.ReflectedOpen reflectedSourceOpen, reflectedReceiverOpen;

        WaveDiffractionPaths.ReflectedOpen reflectedOpen(boolean source) {
            if (source) {
                if (reflectedSourceOpen == null) reflectedSourceOpen = new WaveDiffractionPaths.ReflectedOpen();
                return reflectedSourceOpen.reset();
            }
            if (reflectedReceiverOpen == null) reflectedReceiverOpen = new WaveDiffractionPaths.ReflectedOpen();
            return reflectedReceiverOpen.reset();
        }

        private WaveDiffractionPaths.ReflectedPlanCache reflectedPlans;

        WaveDiffractionPaths.ReflectedPlanCache reflectedPlans() {
            if (reflectedPlans == null) reflectedPlans = new WaveDiffractionPaths.ReflectedPlanCache();
            return reflectedPlans;
        }

        private CrossProjection crossProjection(FramedEdges first, FramedEdges second) {
            for (var projection : crossProjections) if (projection != null && projection.first == first.identity && projection.second == second.identity) return projection;
            var projection = new CrossProjection(first, second);
            crossProjections[nextCrossProjection] = projection;
            nextCrossProjection = (nextCrossProjection + 1) % crossProjections.length;
            return projection;
        }
        private WaveDiffractionPaths.ThreeLegMotion threeLegMotion;

        WaveDiffractionPaths.ThreeLegMotion threeLegMotion() {
            if (threeLegMotion == null) threeLegMotion = new WaveDiffractionPaths.ThreeLegMotion();
            return threeLegMotion;
        }
        long candidates, supported, validated, offered, nonparallelOffered, motionRejected, amplitudeRejected, materialRejected;

        private final int[][] groups = new int[3][0];
        private final int[] counts = new int[3];
        private final double[] minimum = new double[3], maximum = new double[3];
        private final int[] directions = new int[3];
        private int[] eligible = new int[0];
        private int[] paraxialSources = new int[0];
        private double[] sourceReach = new double[0], receiverReach = new double[0];
        private final int[] tightOffsets = new int[4], looseOffsets = new int[4];
        private int[] tightReceivers = new int[0], looseReceivers = new int[0], filteredReceivers = new int[0];
        private TightGrid tightGrid;
        private int[] gridCandidates = new int[0];
        private Object reachGeometry;
        private double reachWavelength;
        private WavePathGeometry.Point reachSource, reachReceiver;
        private EndpointEdges openEdges;

        private EndpointEdges endpoints() {
            if (openEdges == null) openEdges = new EndpointEdges();
            return openEdges;
        }

        private Workspace parallelPerpendicular;
        private CandidateBuffer[] coupledSame, coupledMixed;
        private double maximumTightReach;
        private boolean boundedCoupled;
        private final double[] lower = new double[3], upper = new double[3];
        private final double[] positions = new double[2];
        private double[] sourceDistances = new double[0];
        private double[] receiverDistances = new double[0], receiverWeightA = new double[0], receiverWeightB = new double[0];

        void recordDiffraction(ReceptionPairDiagnostics.Timing timing, ReceptionPairDiagnostics.DiffractionStage stage) {
            timing.workspaceDiffraction(stage, new ReceptionPairDiagnostics.DiffractionCounts(candidates, supported, validated, offered, motionRejected, amplitudeRejected, materialRejected));
        }

        void resetProfile() {
            candidates = supported = validated = offered = nonparallelOffered = motionRejected = amplitudeRejected = materialRejected = 0L;
        }

        long retainedArrayBytes() {
            long integers = (long) counts.length + directions.length + eligible.length + paraxialSources.length + tightOffsets.length + looseOffsets.length + tightReceivers.length + looseReceivers.length + filteredReceivers.length + gridCandidates.length;
            for (var group : groups) integers += group.length;
            long doubles = (coupled == null ? 0L : coupled.field.length) + minimum.length + maximum.length + lower.length + upper.length + positions.length + sourceDistances.length + receiverDistances.length + receiverWeightA.length + receiverWeightB.length + sourceReach.length + receiverReach.length;
            long buffers = 0L;
            if (coupledSame != null) for (var buffer : coupledSame) if (buffer != null) buffers += buffer.retainedArrayBytes();
            if (coupledMixed != null) for (var buffer : coupledMixed) if (buffer != null) buffers += buffer.retainedArrayBytes();
            return (openEdges == null ? 0L : openEdges.retainedArrayBytes()) + buffers + integers * Integer.BYTES + doubles * Double.BYTES + (tightGrid == null ? 0L : tightGrid.retainedArrayBytes()) + (reflectedPlans == null ? 0L : reflectedPlans.retainedArrayBytes()) + (reflectedSourceOpen == null ? 0L : reflectedSourceOpen.retainedArrayBytes()) + (reflectedReceiverOpen == null ? 0L : reflectedReceiverOpen.retainedArrayBytes()) + (parallelPerpendicular == null ? 0L : parallelPerpendicular.retainedArrayBytes());
        }

        private void prepare(int size, WavePathGeometry.Point source, WavePathGeometry.Point receiver) {
            Arrays.fill(counts, 0);
            if (receiverDistances.length < size) {
                receiverDistances = new double[size];
                sourceDistances = new double[size];
                eligible = new int[size];
                receiverWeightA = new double[size];
                receiverWeightB = new double[size];
            }
            for (int axis = 0; axis < 3; axis++) {
                double start = along(source, axis), end = along(receiver, axis);
                minimum[axis] = Math.min(start, end);
                maximum[axis] = Math.max(start, end);
                double max = Math.max(Math.abs(start), Math.abs(end));
                double margin = 4.0 * Math.ulp(max);
                lower[axis] = max <= Integer.MAX_VALUE ? Math.min(start, end) - margin : Double.NEGATIVE_INFINITY;
                upper[axis] = max <= Integer.MAX_VALUE ? Math.max(start, end) + margin : Double.POSITIVE_INFINITY;
                directions[axis] = (along(receiver, (axis + 1) % 3) > along(source, (axis + 1) % 3) ? 1 : 0) | (along(receiver, (axis + 2) % 3) > along(source, (axis + 2) % 3) ? 2 : 0);
            }
        }

        private void add(int group, int index) {
            int count = counts[group];
            if (count == groups[group].length) groups[group] = Arrays.copyOf(groups[group], Math.max(4, count * 2));
            groups[group][count] = index;
            counts[group] = count + 1;
        }
    }

    private static final ThreadLocal<Workspace> COUPLED_SEARCH = ThreadLocal.withInitial(Workspace::new);
    private static final int MAX_PARTITION_CANDIDATES = 32768;

    private static final double MAX_EDGE_TRANSMISSION = MaterialAttenuationMath.amplitudeFactor(15.0);
    private static final double MAX_ISOLATED_TRANSMISSION = WavePathGeometry.isolatedDoubleEdgeMaximumAmplitudeFactor() * (1.0 + 1.0e-12);
    private static final double MAX_COUPLED_TRANSMISSION = 0.500000001;
    private static final WavePathGeometry.Point ZERO = new WavePathGeometry.Point(0.0, 0.0, 0.0);
    private static final double MAX_PARAXIAL_SLOPE = 0.25, MAX_PARAXIAL_PHASE_CORRECTION = 0.25;

    private final WaveMaterialGeometry.DiffractionEdge[] edges;
    private final Object edgeIdentity = new Object();
    private final boolean ordered, groupedAxes, mixedAxes;
    private final int minimumLength;
    private final WavePathGeometry.Point[] starts;
    private volatile FramedEdges worldFrame;

    WaveDiffractionPairs(List<WaveMaterialGeometry.DiffractionEdge> edges) {
        this.edges = edges.toArray(WaveMaterialGeometry.DiffractionEdge[]::new);
        var last = new int[]{Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        boolean sorted = true;
        int axes = 0, previousAxis = -1, minLength = Integer.MAX_VALUE;
        boolean grouped = true;
        for (int i = 0; i < this.edges.length; i++) {
            var edge = this.edges[i];
            axes |= 1 << edge.axis();
            minLength = Math.min(minLength, edge.length());
            if (edge.axis() < previousAxis) grouped = false;
            previousAxis = edge.axis();
            if (edge.acrossA() < last[edge.axis()]) sorted = false;
            last[edge.axis()] = edge.acrossA();
        }

        ordered = sorted;
        groupedAxes = grouped;
        minimumLength = minLength;
        mixedAxes = Integer.bitCount(axes) > 1;
        starts = mixedAxes ? new WavePathGeometry.Point[this.edges.length] : null;
        if (starts != null) for (int i = 0; i < starts.length; i++) starts[i] = this.edges[i].start();
    }

    private static double along(WavePathGeometry.Point point, int axis) {
        return axis == 0 ? point.x() : axis == 1 ? point.y() : point.z();
    }

    private static double transverseDistance(double a, double b) {
        return Math.sqrt(Math.fma(a, a, b * b));
    }

    private static double acrossA(WavePathGeometry.Point point, WaveMaterialGeometry.DiffractionEdge edge) {
        return along(point, (edge.axis() + 1) % 3) - edge.acrossA();
    }

    private static double acrossB(WavePathGeometry.Point point, WaveMaterialGeometry.DiffractionEdge edge) {
        return along(point, (edge.axis() + 2) % 3) - edge.acrossB();
    }

    private static boolean inRange(WaveMaterialGeometry.DiffractionEdge edge, Workspace workspace) {
        return edge.along() <= workspace.upper[edge.axis()] && (double) edge.along() + edge.length() >= workspace.lower[edge.axis()];
    }

    private static int bound(WaveMaterialGeometry.DiffractionEdge[] edges, int[] group, int count, int coordinate, boolean upper) {
        int low = 0, high = count;
        while (low < high) {
            int mid = (low + high) >>> 1;
            int value = edges[group[mid]].acrossA();
            if (value < coordinate || upper && value == coordinate) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    void visit(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, Candidate candidate) {
        visit(source, receiver, workspace, candidate, Double.POSITIVE_INFINITY);
    }

    void visitCompetitiveIsolated(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, double amplitude, WaveArrivalSelection selection, Candidate candidate) {
        if (!(amplitude > 0.0 && Double.isFinite(amplitude))) return;
        double cutoff = selection.minimumAmplitude();
        if (cutoff == Double.POSITIVE_INFINITY) return;
        if (!(cutoff >= Double.MIN_NORMAL && amplitude >= Double.MIN_NORMAL)) {
            visit(source, receiver, workspace, candidate);
            return;
        }

        double limit = Math.nextUp(amplitude / cutoff * MAX_ISOLATED_TRANSMISSION);
        if (!Double.isFinite(limit)) {
            visit(source, receiver, workspace, candidate);
            return;
        }

        if (limit < 1.0) return;
        double direct = source.distanceTo(receiver);
        if (Double.isFinite(direct) && limit < direct) return;
        visit(source, receiver, workspace, candidate, limit);
    }

    void visitIsolatedPaths(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, double frequency, double speed, double amplitude, WaveArrivalSelection selection, WaveDiffractionPaths.AirLeg legs, IsolatedArrival arrivals) {
        if (!(frequency > 0.0 && Double.isFinite(frequency) && speed > 0.0 && Double.isFinite(speed) && amplitude > 0.0 && Double.isFinite(amplitude))) return;
        double scale = 4.0 * (frequency / speed);
        if (!(scale > 0.0 && Double.isFinite(scale))) return;
        var evaluation = workspace.evaluation;
        if (evaluation == null) workspace.evaluation = evaluation = new IsolatedEvaluation();
        evaluation.source = source;
        evaluation.receiver = receiver;
        evaluation.scale = scale;
        evaluation.amplitude = amplitude;
        evaluation.selection = selection;
        evaluation.legs = legs;
        evaluation.arrivals = arrivals;
        try {
            visitCompetitiveIsolated(source, receiver, workspace, amplitude, selection, evaluation);
        } finally {
            evaluation.source = evaluation.receiver = null;
            evaluation.selection = null;
            evaluation.legs = null;
            evaluation.arrivals = null;
        }
    }

    private static final class IsolatedEvaluation implements Candidate {
        private WavePathGeometry.Point source, receiver;
        private double scale, amplitude;
        private WaveArrivalSelection selection;
        private WaveDiffractionPaths.AirLeg legs;
        private IsolatedArrival arrivals;

        @Override
        public void accept(WaveMaterialGeometry.DiffractionEdge first, WaveMaterialGeometry.DiffractionEdge second, double p, double q) {
            var a = first.point(p);
            var b = second.point(q);
            double d1 = source.distanceTo(a), d2 = a.distanceTo(b), d3 = b.distanceTo(receiver);
            double distance = d1 + d2 + d3;
            if (!(d1 > 0.0 && d2 > 0.0 && d3 > 0.0 && Double.isFinite(distance))) return;
            double cutoff = selection.minimumAmplitude();
            double squared1 = scale * WaveDiffractionPaths.excessDistance(source, a, b, d1, d2, source.distanceTo(b));
            if (!(squared1 >= 0.0 && Double.isFinite(squared1))) return;
            double v1 = Math.sqrt(squared1);
            if (!Double.isFinite(v1 * v1)) return;
            double f1 = WavePathGeometry.knifeEdgeAmplitudeFactor(v1);
            if (!(f1 <= MAX_EDGE_TRANSMISSION)) return;
            double unattenuated = FrequencyPropagation.amplitudeAtDistance(amplitude, distance);
            double squared2 = scale * WaveDiffractionPaths.excessDistance(a, b, receiver, d2, d3, a.distanceTo(receiver));
            if (!(squared2 >= 0.0 && Double.isFinite(squared2))) return;
            double v2 = Math.sqrt(squared2);
            if (!Double.isFinite(v2 * v2)) return;
            double f2 = WavePathGeometry.knifeEdgeAmplitudeFactor(v2);
            double factor = WavePathGeometry.isolatedDoubleEdgeAmplitudeFactor(f1, f2, d1, d2, d3);
            if (!(factor >= 0.0 && Double.isFinite(factor)) || !(unattenuated * factor > cutoff)) return;
            double l1 = legs.lossDb(source, a, d1);
            if (!(l1 >= 0.0 && Double.isFinite(l1))) return;
            double l2 = legs.lossDb(a, b, d2);
            if (!(l2 >= 0.0 && Double.isFinite(l2))) return;
            double l3 = legs.lossDb(b, receiver, d3);
            if (!(l3 >= 0.0 && Double.isFinite(l3))) return;
            double loss = l1 + l2 + l3;
            if (!Double.isFinite(loss)) return;
            double received = unattenuated * (factor * MaterialAttenuationMath.amplitudeFactor(loss));
            if (received > selection.minimumAmplitude()) arrivals.accept(a, b, received, distance, v1, v2);
        }
    }

    private static double validatedLoss(WaveDiffractionPaths.AirLeg legs, WavePathGeometry.Point source, WavePathGeometry.Point first, WavePathGeometry.Point second, WavePathGeometry.Point receiver, double d1, double d2, double d3) {
        double l1 = legs.lossDb(source, first, d1);
        if (!(l1 >= 0.0 && Double.isFinite(l1))) return Double.NaN;
        double l2 = legs.lossDb(first, second, d2);
        if (!(l2 >= 0.0 && Double.isFinite(l2))) return Double.NaN;
        double l3 = legs.lossDb(second, receiver, d3);
        if (!(l3 >= 0.0 && Double.isFinite(l3))) return Double.NaN;
        return l1 + l2 + l3;
    }

    boolean possibleCoupledEndpoints(WavePathGeometry.Point source, WavePathGeometry.Point receiver) {
        if (edges.length < 2) return false;
        boolean first = false, last = false;
        for (var edge : edges) {
            if (!first) first = openEndpoint(edge, source);
            if (!last) last = openEndpoint(edge, receiver);
            if (first && last) return true;
        }
        return false;
    }

    void visitSinglePaths(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, double frequency, double speed, double amplitude, double phase, WaveArrivalSelection selection, WaveDiffractionPaths.AirLeg legs, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, DoublePredicate matches) {
        var cache = workspace.endpoints();
        int first = cache.select(edgeIdentity, edges, source, -1);
        int last = cache.select(edgeIdentity, edges, receiver, first);
        WaveDiffractionPaths.visitSpectral(java.util.Arrays.asList(edges), source, receiver, frequency, speed, amplitude, phase, legs, tx, rx, matches, selection, cache.masks[first], cache.masks[last], cache.sides[first], cache.sides[last]);
    }

    void visitCoupledPaths(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, double frequency, double speed, double amplitude, double phase, WaveArrivalSelection selection, WaveDiffractionPaths.AirLeg legs) {
        workspace.resetProfile();
        visitCoupledPathsInFrame(source, receiver, source, receiver, null, workspace, frequency, speed, amplitude, phase, selection, legs, null, null, null);
    }

    void visitCoupledPathsInFrame(WavePathGeometry.Point source, WavePathGeometry.Point receiver, WavePathGeometry.Point worldSource, WavePathGeometry.Point worldReceiver, WaveDiffractionPaths.Frame frame, Workspace workspace, double frequency, double speed, double amplitude, double phase, WaveArrivalSelection selection, WaveDiffractionPaths.AirLeg legs, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, DoublePredicate matches) {
        if ((tx == null) != (rx == null) || tx != null && matches == null) return;
        double direct = source.distanceTo(receiver), wavelength = speed / frequency;
        if (!(direct > 0.0 && Double.isFinite(direct) && wavelength > 0.0 && Double.isFinite(wavelength) && frequency > 0.0 && Double.isFinite(frequency) && speed > 0.0 && Double.isFinite(speed) && amplitude > 0.0 && Double.isFinite(amplitude) && Double.isFinite(phase))) return;
        double unattenuated = FrequencyPropagation.amplitudeAtDistance(amplitude, direct);
        if (Math.nextUp(unattenuated * MAX_COUPLED_TRANSMISSION) <= selection.minimumAmplitude()) return;
        var evaluation = workspace.coupled;
        if (evaluation == null) workspace.coupled = evaluation = new CoupledEvaluation();
        evaluation.source = source;
        evaluation.receiver = receiver;
        evaluation.wavelength = wavelength;
        evaluation.frequency = frequency;
        evaluation.speed = speed;
        evaluation.direct = direct;
        evaluation.amplitude = unattenuated;
        evaluation.phase = phase;
        evaluation.selection = selection;
        evaluation.legs = legs;
        evaluation.workspace = workspace;
        evaluation.worldSource = worldSource;
        evaluation.worldReceiver = worldReceiver;
        evaluation.frame = frame;
        evaluation.tx = tx;
        evaluation.rx = rx;
        evaluation.matches = matches;
        try {
            workspace.boundedCoupled = ordered && groupedAxes && frame == null && edges.length >= 8192 && prepareCoupledReach(source, receiver, workspace, wavelength, speed, tx);
            if (workspace.boundedCoupled && mixedAxes && edges.length >= 16384 && direct >= 64.0 && rx != null && (rx.vx() != 0.0 || rx.vy() != 0.0 || rx.vz() != 0.0) && matches instanceof ReceptionPairParallelism.FrequencyMatch && ReceptionPairParallelism.available() >= 2) {
                visitPartitionedCoupled(source, receiver, workspace, evaluation, direct);
                return;
            }
            visit(source, receiver, workspace, evaluation);
            if (mixedAxes) {
                if (edges.length >= 512) visitParaxialPerpendicular(source, receiver, workspace, evaluation, direct);
                else visitPerpendicular(source, receiver, workspace, evaluation);
            }
        } finally {
            workspace.boundedCoupled = false;
            evaluation.source = evaluation.receiver = null;
            evaluation.selection = null;
            evaluation.legs = null;
            evaluation.workspace = null;
            evaluation.worldSource = evaluation.worldReceiver = null;
            evaluation.frame = null;
            evaluation.tx = evaluation.rx = null;
            evaluation.matches = null;
        }
    }

    private void visitPartitionedCoupled(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, Candidate candidate, double direct) {
        int eligible = prepareSameAxis(source, receiver, workspace, Double.POSITIVE_INFINITY);
        var perpendicular = workspace.parallelPerpendicular;
        if (perpendicular == null) workspace.parallelPerpendicular = perpendicular = new Workspace();
        var prepared = perpendicular;
        double dx = (receiver.x() - source.x()) / direct, dy = (receiver.y() - source.y()) / direct, dz = (receiver.z() - source.z()) / direct;
        int count = (int) prepareParaxialReceivers(receiver, prepared, workspace.endpoints(), dx, dy, dz);
        int sources = count == 0 ? 0 : (int) prepareParaxialSources(source, prepared, workspace.endpoints(), dx, dy, dz);
        boolean grid = sources != 0 && prepareBoundedPerpendicular(prepared, count, direct * 0.05, workspace.receiverReach);
        int helpers = eligible + sources >= 1024 ? ReceptionPairParallelism.available() : 0;
        if (helpers < 2) {
            visitSameAxisRange(source, receiver, workspace, workspace, candidate, 0, eligible);
            visitBoundedPerpendicularRange(source, receiver, prepared, prepared, candidate, count, grid, workspace.sourceReach, workspace.receiverReach, 0, sources);
            return;
        }
        int partitions = (helpers + 1) * 3;
        if (workspace.coupledSame == null || workspace.coupledSame.length < partitions) {
            workspace.coupledSame = new CandidateBuffer[partitions];
            workspace.coupledMixed = new CandidateBuffer[partitions];
        }
        var same = workspace.coupledSame;
        var mixed = workspace.coupledMixed;
        var timing = ReceptionPairDiagnostics.current();
        try {
            var result = ReceptionPairParallelism.run(partitions, helpers, timing != null, index -> {
                var scratch = COUPLED_SEARCH.get();
                var first = same[index];
                if (first == null) same[index] = first = new CandidateBuffer();
                try {
                    visitSameAxisRange(source, receiver, workspace, scratch, first, range(eligible, index, partitions), range(eligible, index + 1, partitions));
                } catch (CandidateOverflow overflow) {
                    first.overflow = true;
                }
                var second = mixed[index];
                if (second == null) mixed[index] = second = new CandidateBuffer();
                try {
                    visitBoundedPerpendicularRange(source, receiver, prepared, scratch, second, count, grid, workspace.sourceReach, workspace.receiverReach, range(sources, index, partitions), range(sources, index + 1, partitions));
                } catch (CandidateOverflow overflow) {
                    second.overflow = true;
                }
            });
            if (result == null) {
                visitSameAxisRange(source, receiver, workspace, workspace, candidate, 0, eligible);
                visitBoundedPerpendicularRange(source, receiver, prepared, prepared, candidate, count, grid, workspace.sourceReach, workspace.receiverReach, 0, sources);
                return;
            }
            int overflow = 0;
            for (int i = 0; i < partitions; i++) {
                var part = same[i];
                if (part.overflow) {
                    overflow++;
                    visitSameAxisRange(source, receiver, workspace, workspace, candidate, range(eligible, i, partitions), range(eligible, i + 1, partitions));
                } else part.replay(candidate);
            }
            for (int i = 0; i < partitions; i++) {
                var part = mixed[i];
                if (part.overflow) {
                    overflow++;
                    visitBoundedPerpendicularRange(source, receiver, prepared, prepared, candidate, count, grid, workspace.sourceReach, workspace.receiverReach, range(sources, i, partitions), range(sources, i + 1, partitions));
                } else part.replay(candidate);
            }
            if (timing != null) timing.parallelCoupled(result, overflow);
        } finally {
            for (int i = 0; i < partitions; i++) {
                if (same[i] != null) same[i].clear();
                if (mixed[i] != null) mixed[i].clear();
            }
        }
    }

    private static int range(int size, int index, int partitions) { return (int) ((long) size * index / partitions); }

    private static final class CandidateOverflow extends RuntimeException {
        private CandidateOverflow() { super(null, null, false, false); }
    }

    private static final class CandidateBuffer implements Candidate {
        private WaveMaterialGeometry.DiffractionEdge[] first = new WaveMaterialGeometry.DiffractionEdge[16], second = new WaveMaterialGeometry.DiffractionEdge[16];
        private double[] positions = new double[32];
        private int size;
        private boolean overflow;

        @Override
        public void accept(WaveMaterialGeometry.DiffractionEdge a, WaveMaterialGeometry.DiffractionEdge b, double p, double q) {
            if (size == first.length) {
                if (size == MAX_PARTITION_CANDIDATES) throw new CandidateOverflow();
                int capacity = Math.min(MAX_PARTITION_CANDIDATES, size * 2);
                first = Arrays.copyOf(first, capacity);
                second = Arrays.copyOf(second, capacity);
                positions = Arrays.copyOf(positions, capacity * 2);
            }
            first[size] = a;
            second[size] = b;
            positions[size * 2] = p;
            positions[size * 2 + 1] = q;
            size++;
        }

        void replay(Candidate candidate) {
            for (int i = 0; i < size; i++) candidate.accept(first[i], second[i], positions[i * 2], positions[i * 2 + 1]);
        }

        void clear() {
            if (first.length > 1024) {
                first = new WaveMaterialGeometry.DiffractionEdge[16];
                second = new WaveMaterialGeometry.DiffractionEdge[16];
                positions = new double[32];
            } else {
                Arrays.fill(first, 0, size, null);
                Arrays.fill(second, 0, size, null);
            }
            size = 0;
            overflow = false;
        }

        long retainedArrayBytes() { return ((long) first.length + second.length + positions.length) * Long.BYTES; }
    }

    private boolean prepareCoupledReach(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, double wavelength, double speed, FrequencyMotionSnapshot tx) {
        double motion = tx == null ? 0.0 : Math.abs(tx.vx()) + Math.abs(tx.vy()) + Math.abs(tx.vz());
        if (!(motion <= speed * 0.5)) return false;
        double lowerWavelength = wavelength * (1.0 - motion / speed) * 0.999999999;
        if (!(lowerWavelength >= Double.MIN_NORMAL && Double.isFinite(lowerWavelength))) return false;
        double threshold = source.distanceTo(receiver) * 0.05;
        if (0.25 * minimumLength * minimumLength / lowerWavelength > threshold) return false;
        if (workspace.sourceReach.length < edges.length) {
            workspace.sourceReach = new double[edges.length];
            workspace.receiverReach = new double[edges.length];
        }
        boolean reuse = workspace.reachGeometry == edgeIdentity && workspace.reachWavelength == lowerWavelength;
        int shortSources = prepareReach(workspace.sourceReach, source, lowerWavelength, threshold, reuse && source.equals(workspace.reachSource));
        int shortReceivers = prepareReach(workspace.receiverReach, receiver, lowerWavelength, threshold, reuse && receiver.equals(workspace.reachReceiver));
        workspace.reachGeometry = edgeIdentity;
        workspace.reachWavelength = lowerWavelength;
        workspace.reachSource = source;
        workspace.reachReceiver = receiver;
        return shortSources >= edges.length / 2 && shortReceivers >= edges.length / 2;
    }

    private int prepareReach(double[] values, WavePathGeometry.Point endpoint, double wavelength, double threshold, boolean reuse) {
        int count = 0;
        if (reuse) {
            for (int i = 0; i < edges.length; i++) if (values[i] <= threshold) count++;
        } else {
            for (int i = 0; i < edges.length; i++) {
                double reach = values[i] = coupledReach(edges[i], endpoint, wavelength);
                if (reach <= threshold) count++;
            }
        }
        return count;
    }

    private static double coupledReach(WaveMaterialGeometry.DiffractionEdge edge, WavePathGeometry.Point endpoint, double wavelength) {
        double along = along(endpoint, edge.axis()), min = edge.along(), max = min + edge.length();
        double axial = Math.max(0.0, Math.max(min - along, along - max));
        double a = acrossA(endpoint, edge), b = acrossB(endpoint, edge);
        double distance = Math.sqrt(Math.fma(axial, axial, Math.fma(a, a, b * b))) * 0.999999999;
        double limit = (0.25 * edge.length() * edge.length() / wavelength) * 1.000000001;
        if (!(distance > limit && limit > 0.0 && Double.isFinite(distance))) return Double.POSITIVE_INFINITY;
        double reach = limit / (1.0 - limit / distance);
        return Math.nextUp(reach * 1.000000001 + 1.0e-7);
    }

    private static double coordinateMin(WaveMaterialGeometry.DiffractionEdge edge, int axis) {
        return axis == 0 ? edge.x() : axis == 1 ? edge.y() : edge.z();
    }

    private static double coordinateMax(WaveMaterialGeometry.DiffractionEdge edge, int axis) {
        return coordinateMin(edge, axis) + (edge.axis() == axis ? edge.length() : 0);
    }

    private static boolean withinCoupledReach(WaveMaterialGeometry.DiffractionEdge first, WaveMaterialGeometry.DiffractionEdge second, double reach) {
        if (!Double.isFinite(reach)) return true;
        double x = Math.max(0.0, Math.max(coordinateMin(first, 0) - coordinateMax(second, 0), coordinateMin(second, 0) - coordinateMax(first, 0)));
        double y = Math.max(0.0, Math.max(coordinateMin(first, 1) - coordinateMax(second, 1), coordinateMin(second, 1) - coordinateMax(first, 1)));
        double z = Math.max(0.0, Math.max(coordinateMin(first, 2) - coordinateMax(second, 2), coordinateMin(second, 2) - coordinateMax(first, 2)));
        return Math.fma(x, x, Math.fma(y, y, z * z)) <= reach * reach;
    }

    private static boolean perpendicularOverlap(WaveMaterialGeometry.DiffractionEdge first, WaveMaterialGeometry.DiffractionEdge second, WavePathGeometry.Point source, WavePathGeometry.Point receiver) {
        int axis = first.axis(), secondAxis = second.axis();
        if (axis == secondAxis) return false;
        double start = along(source, axis), firstMin = first.along(), firstMax = firstMin + first.length();
        double firstOrigin = secondAxis == (axis + 2) % 3 ? second.acrossA() : second.acrossB();
        if (firstMin >= Math.max(start, firstOrigin) || firstMax <= Math.min(start, firstOrigin)) return false;
        double secondOrigin = secondAxis == (axis + 1) % 3 ? first.acrossA() : first.acrossB();
        double end = along(receiver, secondAxis), secondMin = second.along();
        return secondMin < Math.max(end, secondOrigin) && secondMin + second.length() > Math.min(end, secondOrigin);
    }

    static final class TightGrid {
        private static final int SHIFT = 2;
        private int minX, minY, minZ, width, height, depth, maximumLength;
        private int[] offsets = new int[0], cursors = new int[0], entries = new int[0], candidates = new int[0];

        long retainedArrayBytes() { return (long) (offsets.length + cursors.length + entries.length + candidates.length) * Integer.BYTES; }

        boolean prepare(WaveMaterialGeometry.DiffractionEdge[] edges, int[] indices, int count) {
            if (count < 1024) return false;
            int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
            int x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            maximumLength = 0;
            for (int i = 0; i < count; i++) {
                var edge = edges[indices[i]];
                int x = edge.x() >> SHIFT, y = edge.y() >> SHIFT, z = edge.z() >> SHIFT;
                x0 = Math.min(x0, x); y0 = Math.min(y0, y); z0 = Math.min(z0, z);
                x1 = Math.max(x1, x); y1 = Math.max(y1, y); z1 = Math.max(z1, z);
                maximumLength = Math.max(maximumLength, edge.length());
            }
            long w = (long) x1 - x0 + 1L, h = (long) y1 - y0 + 1L, d = (long) z1 - z0 + 1L, limit = Math.min(131072L, count * 8L);
            if (w > limit || h > limit || d > limit || w * h > limit || w * h * d > limit) return false;
            int cells = (int) (w * h * d);
            minX = x0; minY = y0; minZ = z0;
            width = (int) w; height = (int) h; depth = (int) d;
            if (offsets.length <= cells) { offsets = new int[cells + 1]; cursors = new int[cells]; }
            else Arrays.fill(offsets, 0, cells + 1, 0);
            if (entries.length < count) { entries = new int[count]; candidates = new int[count]; }
            for (int i = 0; i < count; i++) offsets[cell(edges[indices[i]]) + 1]++;
            for (int i = 0; i < cells; i++) offsets[i + 1] += offsets[i];
            System.arraycopy(offsets, 0, cursors, 0, cells);
            for (int i = 0; i < count; i++) {
                int j = indices[i];
                entries[cursors[cell(edges[j])]++] = j;
            }
            return true;
        }

        private int cell(WaveMaterialGeometry.DiffractionEdge edge) {
            return (((edge.x() >> SHIFT) - minX) * height + ((edge.y() >> SHIFT) - minY)) * depth + ((edge.z() >> SHIFT) - minZ);
        }

        private static int cellCoordinate(double value) { return (int) Math.floor(value / (1 << SHIFT)); }

        int collect(WaveMaterialGeometry.DiffractionEdge first, double reach, WaveMaterialGeometry.DiffractionEdge[] edges, double[] receiverReach, WavePathGeometry.Point source, WavePathGeometry.Point receiver) {
            double conservative = Math.nextUp(reach + 1.0e-5);
            double padding = conservative + maximumLength;
            int x0 = Math.max(minX, cellCoordinate(coordinateMin(first, 0) - padding)), x1 = Math.min(minX + width - 1, cellCoordinate(coordinateMax(first, 0) + conservative));
            int y0 = Math.max(minY, cellCoordinate(coordinateMin(first, 1) - padding)), y1 = Math.min(minY + height - 1, cellCoordinate(coordinateMax(first, 1) + conservative));
            int z0 = Math.max(minZ, cellCoordinate(coordinateMin(first, 2) - padding)), z1 = Math.min(minZ + depth - 1, cellCoordinate(coordinateMax(first, 2) + conservative));
            if (x0 > x1 || y0 > y1 || z0 > z1) return 0;
            if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 512L) return -1;
            int size = 0;
            for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) {
                int start = ((x - minX) * height + (y - minY)) * depth;
                for (int k = offsets[start + z0 - minZ], end = offsets[start + z1 - minZ + 1]; k < end; k++) {
                    int j = entries[k];
                    if (perpendicularOverlap(first, edges[j], source, receiver) && withinCoupledReach(first, edges[j], Math.min(reach, receiverReach[j]))) candidates[size++] = j;
                }
            }
            Arrays.sort(candidates, 0, size);
            return size;
        }

        int collect(WaveMaterialGeometry.DiffractionEdge first, double reach, WaveMaterialGeometry.DiffractionEdge[] edges, double[] receiverReach, WavePathGeometry.Point source, WavePathGeometry.Point receiver, int[] output) {
            double conservative = Math.nextUp(reach + 1.0e-5);
            double padding = conservative + maximumLength;
            int x0 = Math.max(minX, cellCoordinate(coordinateMin(first, 0) - padding)), x1 = Math.min(minX + width - 1, cellCoordinate(coordinateMax(first, 0) + conservative));
            int y0 = Math.max(minY, cellCoordinate(coordinateMin(first, 1) - padding)), y1 = Math.min(minY + height - 1, cellCoordinate(coordinateMax(first, 1) + conservative));
            int z0 = Math.max(minZ, cellCoordinate(coordinateMin(first, 2) - padding)), z1 = Math.min(minZ + depth - 1, cellCoordinate(coordinateMax(first, 2) + conservative));
            if (x0 > x1 || y0 > y1 || z0 > z1) return 0;
            if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 512L) return -1;
            int size = 0;
            for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) {
                int start = ((x - minX) * height + (y - minY)) * depth;
                for (int k = offsets[start + z0 - minZ], end = offsets[start + z1 - minZ + 1]; k < end; k++) {
                    int j = entries[k];
                    if (perpendicularOverlap(first, edges[j], source, receiver) && withinCoupledReach(first, edges[j], Math.min(reach, receiverReach[j]))) output[size++] = j;
                }
            }
            Arrays.sort(output, 0, size);
            return size;
        }

        int candidate(int index) { return candidates[index]; }
    }

    private static int reachBound(WaveMaterialGeometry.DiffractionEdge[] edges, int[] indices, int low, int high, double coordinate, boolean upper) {
        while (low < high) {
            int middle = (low + high) >>> 1;
            int value = edges[indices[middle]].acrossA();
            if (value < coordinate || upper && value == coordinate) low = middle + 1;
            else high = middle;
        }
        return low;
    }

    FramedEdges worldFrame() {
        if (edges.length < 8192) return new FramedEdges(this, null, null);
        var frame = worldFrame;
        if (frame != null) return frame;
        synchronized (this) {
            if (worldFrame == null) worldFrame = new FramedEdges(this, null, null);
            return worldFrame;
        }
    }

    static final class FramedEdges {
        final Object identity = new Object();
        final Object edgeIdentity;
        final WaveDiffractionPaths.Frame frame;
        final UnaryOperator<WavePathGeometry.Point> inverse;
        final WaveMaterialGeometry.DiffractionEdge[] edges;
        final List<WaveMaterialGeometry.DiffractionEdge> edgeList;
        final WavePathGeometry.Point[] starts, ends;
        final WavePathGeometry.Point axisX, axisY, axisZ;

        FramedEdges(WaveDiffractionPairs pairs, WaveDiffractionPaths.Frame frame, UnaryOperator<WavePathGeometry.Point> inverse) {
            this.frame = frame;
            this.inverse = inverse;
            edgeIdentity = pairs.edgeIdentity;
            edges = pairs.edges;
            edgeList = Arrays.asList(edges);
            boolean reuseStarts = frame == null && edges.length >= 8192 && pairs.starts != null;
            starts = reuseStarts ? pairs.starts : new WavePathGeometry.Point[edges.length];
            ends = new WavePathGeometry.Point[edges.length];
            for (int i = 0; i < edges.length; i++) {
                if (!reuseStarts) starts[i] = world(edges[i].start());
                ends[i] = world(edges[i].end());
            }
            if (frame != null && edges.length != 0) {
                var start = edges[0].start();
                axisX = difference(world(new WavePathGeometry.Point(start.x() + 1.0, start.y(), start.z())), starts[0]);
                axisY = difference(world(new WavePathGeometry.Point(start.x(), start.y() + 1.0, start.z())), starts[0]);
                axisZ = difference(world(new WavePathGeometry.Point(start.x(), start.y(), start.z() + 1.0)), starts[0]);
            } else axisX = axisY = axisZ = null;
        }

        private static WavePathGeometry.Point difference(WavePathGeometry.Point a, WavePathGeometry.Point b) {
            return new WavePathGeometry.Point(a.x() - b.x(), a.y() - b.y(), a.z() - b.z());
        }

        WavePathGeometry.Point world(WavePathGeometry.Point point) { return frame == null ? point : frame.worldPoint(point); }
        WavePathGeometry.Point local(WavePathGeometry.Point point) { return inverse == null ? point : inverse.apply(point); }
        WavePathGeometry.Point velocity(WavePathGeometry.Point local) {
            var result = frame == null ? null : frame.velocityAt(local);
            return result == null ? ZERO : result;
        }

        WavePathGeometry.Point normal(int index, WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) {
            var normal = projectedNormal(edges[index], (to.x() - from.x()) / distance, (to.y() - from.y()) / distance, (to.z() - from.z()) / distance);
            if (normal == null || frame == null) return normal;
            double x = Math.fma(axisX.x(), normal.x(), Math.fma(axisY.x(), normal.y(), axisZ.x() * normal.z()));
            double y = Math.fma(axisX.y(), normal.x(), Math.fma(axisY.y(), normal.y(), axisZ.y() * normal.z()));
            double z = Math.fma(axisX.z(), normal.x(), Math.fma(axisY.z(), normal.y(), axisZ.z() * normal.z()));
            double length = Math.sqrt(Math.fma(x, x, Math.fma(y, y, z * z)));
            return length > 0.0 && Double.isFinite(length) ? new WavePathGeometry.Point(x / length, y / length, z / length) : null;
        }
    }

    private static final class CrossEdges {
        private Object identity;
        private WavePathGeometry.Point source, receiver;
        private int[] indices = new int[0];
        private int count;

        void select(Workspace workspace, FramedEdges edges, WavePathGeometry.Point local, WavePathGeometry.Point from, WavePathGeometry.Point to, double dx, double dy, double dz) {
            if (identity == edges.identity && from.equals(source) && to.equals(receiver)) return;
            if (indices.length < edges.edges.length) indices = new int[edges.edges.length];
            count = 0;
            if (edges.edges.length >= 512 && edges.frame == null) {
                var cache = workspace.endpoints();
                int slot = cache.select(edges.edgeIdentity, edges.edges, local, -1);
                var mask = cache.masks[slot];
                for (int word = 0; (word << 6) < edges.edges.length; word++) {
                    for (long bits = mask[word]; bits != 0L; bits &= bits - 1) {
                        int i = (word << 6) + Long.numberOfTrailingZeros(bits);
                        if (possibleParaxialSegment(from, edges.starts[i], edges.ends[i], dx, dy, dz)) indices[count++] = i;
                    }
                }
            } else {
                for (int i = 0; i < edges.edges.length; i++) {
                    if (openEndpoint(edges.edges[i], local) && possibleParaxialSegment(from, edges.starts[i], edges.ends[i], dx, dy, dz)) indices[count++] = i;
                }
            }
            identity = edges.identity;
            source = from;
            receiver = to;
        }
    }

    private static final class CrossProjection {
        final Object first, second;
        final WavePathGeometry.Point[] firstStarts, firstEnds, secondStarts, secondEnds;

        CrossProjection(FramedEdges first, FramedEdges second) {
            this.first = first.identity;
            this.second = second.identity;
            firstStarts = new WavePathGeometry.Point[first.edges.length];
            firstEnds = new WavePathGeometry.Point[first.edges.length];
            secondStarts = new WavePathGeometry.Point[second.edges.length];
            secondEnds = new WavePathGeometry.Point[second.edges.length];
            for (int i = 0; i < firstStarts.length; i++) {
                firstStarts[i] = second.local(first.starts[i]);
                firstEnds[i] = second.local(first.ends[i]);
            }
            for (int i = 0; i < secondStarts.length; i++) {
                secondStarts[i] = first.local(second.starts[i]);
                secondEnds[i] = first.local(second.ends[i]);
            }
        }
    }

    static void visitCrossFrame(FramedEdges first, FramedEdges second, WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, double frequency, double speed, double amplitude, double phase, WaveArrivalSelection selection, WaveDiffractionPaths.AirLeg legs, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, DoublePredicate matches) {
        double direct = source.distanceTo(receiver), wavelength = speed / frequency;
        if (first == second || first.edges.length == 0 || second.edges.length == 0 || !(direct > 0.0 && Double.isFinite(direct) && wavelength > 0.0 && Double.isFinite(wavelength) && amplitude > 0.0 && Double.isFinite(amplitude) && Double.isFinite(phase))) return;
        double unattenuated = FrequencyPropagation.amplitudeAtDistance(amplitude, direct);
        if (Math.nextUp(unattenuated * MAX_COUPLED_TRANSMISSION) <= selection.minimumAmplitude()) return;
        if (workspace.crossSolver == null) {
            workspace.crossSolver = new WaveMixedPathSolver();
            workspace.crossPath = new WaveParallelPathSolver.Path();
        }
        var solver = workspace.crossSolver;
        var path = workspace.crossPath;
        var evaluation = workspace.coupled;
        if (evaluation == null) workspace.coupled = evaluation = new CoupledEvaluation();
        evaluation.source = evaluation.worldSource = source;
        evaluation.receiver = evaluation.worldReceiver = receiver;
        evaluation.wavelength = wavelength;
        evaluation.frequency = frequency;
        evaluation.speed = speed;
        evaluation.direct = direct;
        evaluation.amplitude = unattenuated;
        evaluation.phase = phase;
        evaluation.selection = selection;
        evaluation.legs = legs;
        evaluation.workspace = workspace;
        evaluation.tx = tx;
        evaluation.rx = rx;
        evaluation.matches = matches;
        var localFrom = workspace.local(first, source);
        var localTo = workspace.local(second, receiver);
        var firstTo = workspace.local(first, receiver);
        var secondFrom = workspace.local(second, source);
        var projection = first.edges.length + (long) second.edges.length <= 1024 ? workspace.crossProjection(first, second) : null;
        double dx = (receiver.x() - source.x()) / direct, dy = (receiver.y() - source.y()) / direct, dz = (receiver.z() - source.z()) / direct;
        if (workspace.crossFrom == null) {
            workspace.crossFrom = new CrossEdges();
            workspace.crossTo = new CrossEdges();
            workspace.localFromEdges = new CrossEdges();
            workspace.localToEdges = new CrossEdges();
        }
        var from = first.inverse == null ? workspace.crossFrom : workspace.localFromEdges;
        var to = second.inverse == null ? workspace.crossTo : workspace.localToEdges;
        from.select(workspace, first, localFrom, source, receiver, dx, dy, dz);
        to.select(workspace, second, localTo, receiver, source, -dx, -dy, -dz);
        if (workspace.crossNormals.length < to.count) workspace.crossNormals = new WavePathGeometry.Point[Math.max(to.count, workspace.crossNormals.length * 2)];
        var normals = workspace.crossNormals;
        Arrays.fill(normals, 0, to.count, null);
        try {
            for (int u = 0; u < from.count && to.count != 0; u++) {
                if (Math.nextUp(unattenuated * MAX_COUPLED_TRANSMISSION) <= selection.minimumAmplitude()) break;
                int i = from.indices[u];
                var edge = first.edges[i];
                WavePathGeometry.Point n1 = null, start = null, end = null;
                for (int v = 0; v < to.count; v++) {
                    if (normals[v] == ZERO) continue;
                    int j = to.indices[v];
                    var other = second.edges[j];
                    if (second.inverse == null) {
                        if (!possibleShadow(other, localTo, first.starts[i], first.ends[i])) continue;
                        if (!possibleShadow(edge, localFrom, projection == null ? first.local(second.starts[j]) : projection.secondStarts[j], projection == null ? first.local(second.ends[j]) : projection.secondEnds[j])) continue;
                    } else {
                        if (!possibleShadow(edge, localFrom, projection == null ? first.local(second.starts[j]) : projection.secondStarts[j], projection == null ? first.local(second.ends[j]) : projection.secondEnds[j])) continue;
                        if (start == null) {
                            start = projection == null ? second.local(first.starts[i]) : projection.firstStarts[i];
                            end = projection == null ? second.local(first.ends[i]) : projection.firstEnds[i];
                        }
                        if (!possibleShadow(other, localTo, start, end)) continue;
                    }
                    if (n1 == null) {
                        n1 = first.normal(i, localFrom, firstTo, direct);
                        if (n1 == null) break;
                    }
                    var n2 = normals[v];
                    if (n2 == null) {
                        n2 = second.normal(j, secondFrom, localTo, direct);
                        if (n2 == null) {
                            normals[v] = ZERO;
                            continue;
                        }
                        normals[v] = n2;
                    }
                    workspace.candidates++;
                    solver.begin(2);
                    solver.setSpeed(0, speed);
                    solver.setSpeed(1, speed);
                    solver.setSpeed(2, speed);
                    solver.setDiffractionEdge(0, first.starts[i], first.ends[i]);
                    solver.setDiffractionEdge(1, second.starts[j], second.ends[j]);
                    if (!solver.solveInto(source, receiver, path)) continue;
                    var a = new WavePathGeometry.Point(path.x(0), path.y(0), path.z(0));
                    var b = new WavePathGeometry.Point(path.x(1), path.y(1), path.z(1));
                    var la = first.local(a);
                    var lb = second.local(b);
                    if (!WaveDiffractionPaths.shadow(edge, localFrom, first.local(b)) || !WaveDiffractionPaths.shadow(other, second.local(a), localTo)) continue;
                    double p = along(la, edge.axis()), q = along(lb, other.axis());
                    double d1 = source.distanceTo(a), d2 = a.distanceTo(b), d3 = b.distanceTo(receiver);
                    if (tx != null && !evaluation.motion(a, b, first.velocity(la), second.velocity(lb))) {
                        workspace.motionRejected++;
                        continue;
                    }
                    double wave = tx == null ? wavelength : workspace.threeLegMotion().fieldWavelength;
                    if (!interiorScreen(edge, p, wave, d1, d2) || !interiorScreen(other, q, wave, d2, d3)) continue;
                    long previous = workspace.offered;
                    evaluation.projectedField(a, b, n1, n2, d1, d2, d3, wave);
                    workspace.nonparallelOffered += workspace.offered - previous;
                }
            }
        } finally {
            evaluation.source = evaluation.receiver = null;
            evaluation.selection = null;
            evaluation.legs = null;
            evaluation.workspace = null;
            evaluation.worldSource = evaluation.worldReceiver = null;
            evaluation.frame = null;
            evaluation.tx = evaluation.rx = null;
            evaluation.matches = null;
        }
    }

    private static int screenSide(WaveMaterialGeometry.DiffractionEdge edge, double normalA, double normalB) {
        double a = (edge.solidQuadrant() & 1) == 0 ? -normalA : normalA;
        double b = (edge.solidQuadrant() & 2) == 0 ? -normalB : normalB;
        if (a < 0.0 && b < 0.0) return 1;
        if (a > 0.0 && b > 0.0) return -1;
        return 0;
    }

    private static boolean interiorScreen(WaveMaterialGeometry.DiffractionEdge edge, double position, double wavelength, double incoming, double outgoing) {
        double radius = Math.sqrt(wavelength * (incoming / (incoming + outgoing)) * outgoing);
        return position - edge.along() >= radius && (double) edge.along() + edge.length() - position >= radius;
    }

    private static final class CoupledEvaluation implements Candidate {
        private final double[] field = new double[3];
        private WavePathGeometry.Point worldSource, worldReceiver;
        private WaveDiffractionPaths.Frame frame;
        private FrequencyMotionSnapshot tx, rx;
        private DoublePredicate matches;
        private WavePathGeometry.Point source, receiver;
        private double wavelength, frequency, speed, direct, amplitude, phase;
        private WaveArrivalSelection selection;
        private WaveDiffractionPaths.AirLeg legs;
        private Workspace workspace;

        @Override
        public void accept(WaveMaterialGeometry.DiffractionEdge first, WaveMaterialGeometry.DiffractionEdge second, double p, double q) {
            workspace.candidates++;
            if (Math.nextUp(amplitude * MAX_COUPLED_TRANSMISSION) <= selection.minimumAmplitude()) return;
            if (first.axis() != second.axis()) {
                projected(first, second, p, q);
                return;
            }
            int axis = first.axis();
            double dx = along(receiver, (axis + 1) % 3) - along(source, (axis + 1) % 3), dy = along(receiver, (axis + 2) % 3) - along(source, (axis + 2) % 3);
            double transverse = transverseDistance(dx, dy);
            if (!(transverse > 0.0 && Double.isFinite(transverse))) return;
            double ux = dx / transverse, uy = dy / transverse;
            int firstSide = screenSide(first, -uy, ux), secondSide = screenSide(second, -uy, ux);
            if (firstSide == 0 || secondSide == 0) return;
            double ax = -acrossA(source, first), ay = -acrossB(source, first), bx = (double) second.acrossA() - first.acrossA(), by = (double) second.acrossB() - first.acrossB(), cx = acrossA(receiver, second), cy = acrossB(receiver, second);
            double a = Math.fma(ax, ux, ay * uy), b = Math.fma(bx, ux, by * uy), c = Math.fma(cx, ux, cy * uy);
            double h1 = Math.fma(-ax, uy, ay * ux), middleHeight = Math.fma(-bx, uy, by * ux), h2 = h1 + middleHeight, lastHeight = Math.fma(-cx, uy, cy * ux);
            if (!(a > 0.0 && b > 0.0 && c > 0.0 && Math.abs(h1) <= MAX_PARAXIAL_SLOPE * a && Math.abs(middleHeight) <= MAX_PARAXIAL_SLOPE * b && Math.abs(lastHeight) <= MAX_PARAXIAL_SLOPE * c)) return;
            double stretch = direct / transverse;
            a *= stretch;
            b *= stretch;
            c *= stretch;
            double firstAlong = p - along(source, axis), middleAlong = q - p, lastAlong = along(receiver, axis) - q;
            double d1 = Math.sqrt(Math.fma(firstAlong, firstAlong, Math.fma(ax, ax, ay * ay))), d2 = Math.sqrt(Math.fma(middleAlong, middleAlong, Math.fma(bx, bx, by * by))), d3 = Math.sqrt(Math.fma(lastAlong, lastAlong, Math.fma(cx, cx, cy * cy))), distance = d1 + d2 + d3;
            if (!(d1 > 0.0 && d2 > 0.0 && d3 > 0.0 && Double.isFinite(distance)) || !interiorScreen(first, p, wavelength, d1, d2) || !interiorScreen(second, q, wavelength, d2, d3)) return;
            double excess = 0.5 * (h1 * h1 / a + middleHeight * middleHeight / b + h2 * h2 / c);
            double correction = 2.0 * Math.PI * ((distance - direct - excess) / wavelength);
            if (!(Math.abs(correction) <= MAX_PARAXIAL_PHASE_CORRECTION)) return;
            if (tx != null) {
                var firstPoint = first.point(p);
                var secondPoint = second.point(q);
                if (!motion(firstPoint, secondPoint)) {
                    workspace.motionRejected++;
                    return;
                }
                if (!interiorScreen(first, p, workspace.threeLegMotion().fieldWavelength, d1, d2) || !interiorScreen(second, q, workspace.threeLegMotion().fieldWavelength, d2, d3)) return;
                if (!WaveDoubleKnifeEdge.evaluateParaxialProfile(a, b, c, h1, h2, firstSide, secondSide, workspace.threeLegMotion().fieldWavelength, selection.minimumAmplitude() / amplitude, field)) return;
                offer(firstPoint, secondPoint, excess, true);
                return;
            }
            if (!WaveDoubleKnifeEdge.evaluateParaxialProfile(a, b, c, h1, h2, firstSide, secondSide, wavelength, selection.minimumAmplitude() / amplitude, field)) return;
            workspace.supported++;
            double unattenuated = amplitude * Math.hypot(field[0], field[1]);
            if (!(unattenuated > selection.minimumAmplitude())) { workspace.amplitudeRejected++; return; }
            var firstPoint = first.point(p);
            var secondPoint = second.point(q);
            d1 = source.distanceTo(firstPoint);
            d2 = firstPoint.distanceTo(secondPoint);
            d3 = secondPoint.distanceTo(receiver);
            double loss = frame == null ? validatedLoss(legs, source, firstPoint, secondPoint, receiver, d1, d2, d3) : validatedLoss(legs, worldSource, frame.worldPoint(firstPoint), frame.worldPoint(secondPoint), worldReceiver, d1, d2, d3);
            if (!Double.isFinite(loss)) { workspace.materialRejected++; return; }
            workspace.validated++;
            double received = unattenuated * MaterialAttenuationMath.amplitudeFactor(loss);
            distance = d1 + d2 + d3;
            correction = 2.0 * Math.PI * ((distance - direct - excess) / wavelength);
            if (!(Math.abs(correction) <= MAX_PARAXIAL_PHASE_CORRECTION)) return;
            double delay = FrequencyPropagation.travelTimeSeconds(distance, speed), offset = phase + Math.atan2(field[1], field[0]) + correction;
            if (!(received > selection.minimumAmplitude() && Double.isFinite(received) && Double.isFinite(frequency * delay) && Double.isFinite(offset))) { if (Double.isFinite(received) && received <= selection.minimumAmplitude()) workspace.amplitudeRejected++; return; }
            selection.acceptPair(selection.carrierFrequency(), received, delay, offset, firstPoint, secondPoint, frame);
            workspace.offered++;
        }

        private void projected(WaveMaterialGeometry.DiffractionEdge first, WaveMaterialGeometry.DiffractionEdge second, double p, double q) {
            var a = first.point(p);
            var b = second.point(q);
            double dx = (receiver.x() - source.x()) / direct, dy = (receiver.y() - source.y()) / direct, dz = (receiver.z() - source.z()) / direct;
            var n1 = projectedNormal(first, dx, dy, dz);
            var n2 = projectedNormal(second, dx, dy, dz);
            if (n1 == null || n2 == null) return;
            double d1 = source.distanceTo(a), d2 = a.distanceTo(b), d3 = b.distanceTo(receiver);
            if (tx != null && !motion(a, b)) {
                workspace.motionRejected++;
                return;
            }
            double wave = tx == null ? wavelength : workspace.threeLegMotion().fieldWavelength;
            if (!interiorScreen(first, p, wave, d1, d2) || !interiorScreen(second, q, wave, d2, d3)) return;
            long previous = workspace.offered;
            projectedField(a, b, n1, n2, d1, d2, d3, wave);
            workspace.nonparallelOffered += workspace.offered - previous;
        }

        private void projectedField(WavePathGeometry.Point a, WavePathGeometry.Point b, WavePathGeometry.Point n1, WavePathGeometry.Point n2, double d1, double d2, double d3, double wave) {
            double dx = (receiver.x() - source.x()) / direct, dy = (receiver.y() - source.y()) / direct, dz = (receiver.z() - source.z()) / direct;
            double x = a.x() - source.x(), y = a.y() - source.y(), z = a.z() - source.z();
            double l1 = Math.fma(x, dx, Math.fma(y, dy, z * dz));
            double h1 = Math.fma(x, n1.x(), Math.fma(y, n1.y(), z * n1.z()));
            x = b.x() - a.x(); y = b.y() - a.y(); z = b.z() - a.z();
            double l2 = Math.fma(x, dx, Math.fma(y, dy, z * dz));
            x = b.x() - source.x(); y = b.y() - source.y(); z = b.z() - source.z();
            double h2 = Math.fma(x, n2.x(), Math.fma(y, n2.y(), z * n2.z()));
            double l3 = direct - l1 - l2;
            if (!paraxialLeg(l1, d1) || !paraxialLeg(l2, d2) || !paraxialLeg(l3, d3)) return;
            double dot = Math.fma(n1.x(), n2.x(), Math.fma(n1.y(), n2.y(), n1.z() * n2.z()));
            if (!WaveDoubleKnifeEdge.evaluateProjectedProfile(l1, l2, l3, h1, h2, Math.max(-1.0, Math.min(1.0, dot)), wave, selection.minimumAmplitude() / amplitude, field)) return;
            offer(a, b, field[2], tx != null);
        }

        private boolean motion(WavePathGeometry.Point a, WavePathGeometry.Point b) {
            var wa = frame == null ? a : frame.worldPoint(a);
            var wb = frame == null ? b : frame.worldPoint(b);
            var av = frame == null ? ZERO : frame.velocityAt(a);
            var bv = frame == null ? ZERO : frame.velocityAt(b);
            return motion(wa, wb, av == null ? ZERO : av, bv == null ? ZERO : bv);
        }

        private boolean motion(WavePathGeometry.Point wa, WavePathGeometry.Point wb, WavePathGeometry.Point av, WavePathGeometry.Point bv) {
            return workspace.threeLegMotion().evaluate(frequency, speed, worldSource, wa, wb, worldReceiver, tx, rx, av, bv, matches, false);
        }

        private void offer(WavePathGeometry.Point a, WavePathGeometry.Point b, double excess, boolean moving) {
            double d1 = source.distanceTo(a), d2 = a.distanceTo(b), d3 = b.distanceTo(receiver), distance = d1 + d2 + d3;
            var motion = moving ? workspace.threeLegMotion() : null;
            double wave = moving ? motion.fieldWavelength : wavelength;
            double correction = 2.0 * Math.PI * ((distance - direct - excess) / wave);
            if (!(Math.abs(correction) <= MAX_PARAXIAL_PHASE_CORRECTION)) return;
            workspace.supported++;
            double unattenuated = amplitude * Math.hypot(field[0], field[1]);
            if (!(unattenuated > selection.minimumAmplitude())) { workspace.amplitudeRejected++; return; }
            var wa = frame == null ? a : frame.worldPoint(a);
            var wb = frame == null ? b : frame.worldPoint(b);
            double loss = moving ? WaveDiffractionPaths.validatedSpectralLoss(legs, worldSource, wa, wb, worldReceiver, d1, d2, d3, motion) : validatedLoss(legs, worldSource, wa, wb, worldReceiver, d1, d2, d3);
            if (!Double.isFinite(loss)) { workspace.materialRejected++; return; }
            workspace.validated++;
            double received = unattenuated * MaterialAttenuationMath.amplitudeFactor(loss);
            double time = moving ? motion.delay : FrequencyPropagation.travelTimeSeconds(distance, speed), offset = phase + Math.atan2(field[1], field[0]) + correction;
            if (!(received > selection.minimumAmplitude() && Double.isFinite(received) && Double.isFinite(frequency * time) && Double.isFinite(offset))) { if (Double.isFinite(received) && received <= selection.minimumAmplitude()) workspace.amplitudeRejected++; return; }
            selection.acceptPair(moving ? motion.shifted : selection.carrierFrequency(), received, time, offset, wa, wb, null);
            workspace.offered++;
        }
    }

    private static boolean possibleParaxialSegment(WavePathGeometry.Point origin, WavePathGeometry.Point start, WavePathGeometry.Point end, double dx, double dy, double dz) {
        double ax = start.x() - origin.x(), ay = start.y() - origin.y(), az = start.z() - origin.z();
        double bx = end.x() - origin.x(), by = end.y() - origin.y(), bz = end.z() - origin.z();
        double a = Math.fma(ax, dx, Math.fma(ay, dy, az * dz)), b = Math.fma(bx, dx, Math.fma(by, dy, bz * dz));
        double margin = 0.0001 + 1.0e-6 * Math.max(Math.abs(ax) + Math.abs(ay) + Math.abs(az), Math.abs(bx) + Math.abs(by) + Math.abs(bz));
        double maximum = Math.max(a, b) + margin;
        if (maximum <= 0.0) return false;
        double bound = MAX_PARAXIAL_SLOPE * maximum + margin;
        double x = minimumMagnitude(Math.fma(ay, dz, -az * dy), Math.fma(by, dz, -bz * dy));
        double y = minimumMagnitude(Math.fma(az, dx, -ax * dz), Math.fma(bz, dx, -bx * dz));
        double z = minimumMagnitude(Math.fma(ax, dy, -ay * dx), Math.fma(bx, dy, -by * dx));
        return !(Math.fma(x, x, Math.fma(y, y, z * z)) > bound * bound);
    }

    private static double minimumMagnitude(double a, double b) {
        return a > 0.0 && b > 0.0 ? Math.min(a, b) : a < 0.0 && b < 0.0 ? -Math.max(a, b) : 0.0;
    }

    private static boolean paraxialLeg(double axial, double length) {
        return axial > 0.0 && length > 0.0 && length <= axial * Math.sqrt(1.0 + MAX_PARAXIAL_SLOPE * MAX_PARAXIAL_SLOPE);
    }

    private static WavePathGeometry.Point projectedNormal(WaveMaterialGeometry.DiffractionEdge edge, double dx, double dy, double dz) {
        double x = 0.0, y = 0.0, z = 0.0;
        switch (edge.axis()) {
            case 0 -> { y = -dz; z = dy; }
            case 1 -> { z = -dx; x = dz; }
            default -> { x = -dy; y = dx; }
        }
        double a = edge.axis() == 0 ? y : edge.axis() == 1 ? z : x;
        double b = edge.axis() == 0 ? z : edge.axis() == 1 ? x : y;
        int side = screenSide(edge, a, b);
        if (side == 0) return null;
        double length = transverseDistance(a, b);
        if (!(length > 0.0 && Double.isFinite(length))) return null;
        double scale = side / length;
        return new WavePathGeometry.Point(x * scale, y * scale, z * scale);
    }

    void visitPerpendicularPaths(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, WaveDiffractionPaths.AirLeg legs) {
        workspace.resetProfile();
        visitPerpendicular(source, receiver, workspace, (first, second, p, q) -> {
            workspace.candidates++;
            var a = first.point(p);
            var b = second.point(q);
            double d1 = source.distanceTo(a), d2 = a.distanceTo(b), d3 = b.distanceTo(receiver);
            if (!(d1 > 0.0 && d2 > 0.0 && d3 > 0.0 && Double.isFinite(d1 + d2 + d3))) return;
            if (Double.isFinite(validatedLoss(legs, source, a, b, receiver, d1, d2, d3))) workspace.validated++;
        });
    }

    private void visitPerpendicular(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, Candidate candidate) {
        if (!mixedAxes) return;
        if (workspace.eligible.length < edges.length) workspace.eligible = new int[edges.length];
        int count = 0;
        for (int i = 0; i < edges.length; i++) if (openEndpoint(edges[i], receiver)) workspace.eligible[count++] = i;
        for (int i = 0; i < edges.length; i++) {
            var first = edges[i];
            if (!openEndpoint(first, source)) continue;
            var firstStart = starts[i];
            for (int k = 0; k < count; k++) {
                int j = workspace.eligible[k];
                var second = edges[j];
                if (first.axis() == second.axis()) continue;
                double firstOrigin = first.axis() == (second.axis() + 1) % 3 ? second.acrossA() : second.acrossB();
                double secondOrigin = second.axis() == (first.axis() + 1) % 3 ? first.acrossA() : first.acrossB();
                double start = along(source, first.axis()), end = along(receiver, second.axis());
                if (first.along() >= Math.max(start, firstOrigin) || (double) first.along() + first.length() <= Math.min(start, firstOrigin) || second.along() >= Math.max(end, secondOrigin) || (double) second.along() + second.length() <= Math.min(end, secondOrigin)) continue;
                if (!possibleShadow(first, source, second) || !possibleShadow(second, receiver, first)) continue;
                if (!WavePathGeometry.perpendicularDiffractionPositions(source, receiver, firstStart, first.axis(), first.length(), starts[j], second.axis(), second.length(), workspace.positions)) continue;
                var a = first.point(workspace.positions[0]);
                var b = second.point(workspace.positions[1]);
                if (!WaveDiffractionPaths.shadow(first, source, b) || !WaveDiffractionPaths.shadow(second, a, receiver)) continue;
                candidate.accept(first, second, workspace.positions[0], workspace.positions[1]);
            }
        }
    }

    private static final class EndpointEdges {
        private final Object[] geometries = new Object[16];
        private final WavePathGeometry.Point[] points = new WavePathGeometry.Point[16];
        private final int[] counts = new int[16];
        private final long[][] masks = new long[16][], sides = new long[16][];
        private int next;

        private static boolean same(double a, double b) {
            return a == b || Math.floor(a) == Math.floor(b) && Math.ceil(a) == Math.ceil(b);
        }

        int select(Object identity, WaveMaterialGeometry.DiffractionEdge[] edges, WavePathGeometry.Point point, int protectedSlot) {
            for (int i = 0; i < points.length; i++) {
                if (geometries[i] != identity) continue;
                var other = points[i];
                if (same(point.x(), other.x()) && same(point.y(), other.y()) && same(point.z(), other.z())) return i;
            }
            if (next == protectedSlot) next = (next + 1) % points.length;
            int slot = next;
            next = (next + 1) % points.length;
            int words = (edges.length + 63) >>> 6;
            long[] mask = masks[slot];
            if (mask == null || mask.length < words) {
                masks[slot] = mask = new long[words];
                sides[slot] = new long[words];
            }
            long[] side = sides[slot];
            int count = 0;
            for (int word = 0; word < words; word++) {
                long bits = 0L, positive = 0L;
                int end = Math.min(edges.length, (word + 1) << 6);
                for (int i = word << 6; i < end; i++) if (openEndpoint(edges[i], point)) {
                    bits |= 1L << i;
                    if (acrossA(point, edges[i]) > 0.0) positive |= 1L << i;
                }
                side[word] = positive;
                mask[word] = bits;
                count += Long.bitCount(bits);
            }
            geometries[slot] = identity;
            points[slot] = point;
            counts[slot] = count;
            return slot;
        }

        long retainedArrayBytes() {
            long bytes = points.length * (4L * Long.BYTES + Integer.BYTES);
            for (var mask : masks) if (mask != null) bytes += 2L * mask.length * Long.BYTES;
            return bytes;
        }
    }

    private long prepareEndpoint(WavePathGeometry.Point point, EndpointEdges cache, double dx, double dy, double dz, int[] output) {
        int slot = cache.select(edgeIdentity, edges, point, -1);
        var mask = cache.masks[slot];
        int count = 0;
        for (int word = 0; (word << 6) < edges.length; word++) {
            for (long bits = mask[word]; bits != 0L; bits &= bits - 1) {
                int i = (word << 6) + Long.numberOfTrailingZeros(bits);
                var edge = edges[i];
                if (possibleParaxialSegment(point, starts[i], edge.end(), dx, dy, dz) && projectedNormal(edge, dx, dy, dz) != null) output[count++] = i;
            }
        }
        return ((long) cache.counts[slot] << 32) | count;
    }

    private long prepareParaxialReceivers(WavePathGeometry.Point receiver, Workspace workspace, EndpointEdges cache, double dx, double dy, double dz) {
        if (workspace.eligible.length < edges.length) workspace.eligible = new int[edges.length];
        return prepareEndpoint(receiver, cache, -dx, -dy, -dz, workspace.eligible);
    }

    private long prepareParaxialSources(WavePathGeometry.Point source, Workspace workspace, EndpointEdges cache, double dx, double dy, double dz) {
        if (workspace.paraxialSources.length < edges.length) workspace.paraxialSources = new int[edges.length];
        return prepareEndpoint(source, cache, dx, dy, dz, workspace.paraxialSources);
    }

    private void visitParaxialPerpendicular(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, Candidate candidate, double direct) {
        double dx = (receiver.x() - source.x()) / direct, dy = (receiver.y() - source.y()) / direct, dz = (receiver.z() - source.z()) / direct;
        long receivers = prepareParaxialReceivers(receiver, workspace, workspace.endpoints(), dx, dy, dz);
        int count = (int) receivers, receiverOpen = (int) (receivers >>> 32);
        if (count == 0) return;
        long sources = prepareParaxialSources(source, workspace, workspace.endpoints(), dx, dy, dz);
        int sourceCount = (int) sources, sourceOpen = (int) (sources >>> 32);
        if (sourceCount == 0) return;
        if (!workspace.boundedCoupled && (long) sourceCount * count > 0.75 * ((long) sourceOpen * receiverOpen)) {
            visitPerpendicular(source, receiver, workspace, candidate);
            return;
        }
        if (workspace.boundedCoupled) {
            visitBoundedPerpendicular(source, receiver, workspace, candidate, count, sourceCount, direct * 0.05);
            return;
        }
        for (int n = 0; n < sourceCount; n++) {
            int i = workspace.paraxialSources[n];
            visitPerpendicularFrom(source, receiver, edges[i], starts[i], workspace, candidate, count);
        }
    }

    private void visitBoundedPerpendicular(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, Candidate candidate, int count, int sourceCount, double threshold) {
        if (workspace.tightReceivers.length < count) {
            workspace.tightReceivers = new int[count];
            workspace.looseReceivers = new int[count];
            workspace.filteredReceivers = new int[count];
        }
        int tight = 0, loose = 0, index = 0;
        double maximumTightReach = 0.0;
        var original = workspace.eligible;
        for (int axis = 0; axis < 3; axis++) {
            workspace.tightOffsets[axis] = tight;
            workspace.looseOffsets[axis] = loose;
            while (index < count && edges[original[index]].axis() == axis) {
                int j = original[index++];
                double reach = workspace.receiverReach[j];
                if (reach <= threshold) {
                    workspace.tightReceivers[tight++] = j;
                    maximumTightReach = Math.max(maximumTightReach, reach);
                } else workspace.looseReceivers[loose++] = j;
            }
        }
        workspace.tightOffsets[3] = tight;
        workspace.looseOffsets[3] = loose;
        if (tight >= 1024 && workspace.tightGrid == null) workspace.tightGrid = new TightGrid();
        boolean grid = tight >= 1024 && workspace.tightGrid.prepare(edges, workspace.tightReceivers, tight);
        workspace.eligible = workspace.filteredReceivers;
        try {
            for (int n = 0; n < sourceCount; n++) {
                int i = workspace.paraxialSources[n], size = 0;
                var first = edges[i];
                double reach = workspace.sourceReach[i];
                double tightReach = Math.min(reach, maximumTightReach);
                int gridCount = grid ? workspace.tightGrid.collect(first, tightReach, edges, workspace.receiverReach, source, receiver) : -1;
                int gridStart = 0;
                for (int axis = 0; axis < 3; axis++) {
                    if (axis == first.axis()) continue;
                    int a = workspace.tightOffsets[axis], aEnd = workspace.tightOffsets[axis + 1];
                    int b = workspace.looseOffsets[axis], bEnd = workspace.looseOffsets[axis + 1];
                    int other = (axis + 1) % 3;
                    double min = coordinateMin(first, other), max = coordinateMax(first, other);
                    int[] tightIndices = workspace.tightReceivers;
                    if (gridCount >= 0) {
                        a = gridStart;
                        while (gridStart < gridCount && edges[workspace.tightGrid.candidates[gridStart]].axis() == axis) gridStart++;
                        aEnd = gridStart;
                        tightIndices = workspace.tightGrid.candidates;
                    } else {
                        a = reachBound(edges, workspace.tightReceivers, a, aEnd, min - tightReach, false);
                        aEnd = reachBound(edges, workspace.tightReceivers, a, aEnd, max + tightReach, true);
                    }
                    if (Double.isFinite(reach)) {
                        b = reachBound(edges, workspace.looseReceivers, b, bEnd, min - reach, false);
                        bEnd = reachBound(edges, workspace.looseReceivers, b, bEnd, max + reach, true);
                    }
                    while (a < aEnd || b < bEnd) {
                        boolean fromTight = b >= bEnd || a < aEnd && tightIndices[a] < workspace.looseReceivers[b];
                        int j = fromTight ? tightIndices[a++] : workspace.looseReceivers[b++];
                        if (fromTight && gridCount >= 0 || (gridCount < 0 || perpendicularOverlap(first, edges[j], source, receiver)) && withinCoupledReach(first, edges[j], Math.min(reach, workspace.receiverReach[j]))) workspace.eligible[size++] = j;
                    }
                }
                if (size > 0) visitPerpendicularFrom(source, receiver, first, starts[i], workspace, candidate, size);
            }
        } finally {
            workspace.eligible = original;
        }
    }

    private boolean prepareBoundedPerpendicular(Workspace workspace, int count, double threshold, double[] receiverReach) {
        if (workspace.tightReceivers.length < count) {
            workspace.tightReceivers = new int[count];
            workspace.looseReceivers = new int[count];
        }
        int tight = 0, loose = 0, index = 0;
        double maximumTightReach = 0.0;
        var original = workspace.eligible;
        for (int axis = 0; axis < 3; axis++) {
            workspace.tightOffsets[axis] = tight;
            workspace.looseOffsets[axis] = loose;
            while (index < count && edges[original[index]].axis() == axis) {
                int j = original[index++];
                double reach = receiverReach[j];
                if (reach <= threshold) {
                    workspace.tightReceivers[tight++] = j;
                    maximumTightReach = Math.max(maximumTightReach, reach);
                } else workspace.looseReceivers[loose++] = j;
            }
        }
        workspace.tightOffsets[3] = tight;
        workspace.looseOffsets[3] = loose;
        if (tight >= 1024 && workspace.tightGrid == null) workspace.tightGrid = new TightGrid();
        workspace.maximumTightReach = maximumTightReach;
        return tight >= 1024 && workspace.tightGrid.prepare(edges, workspace.tightReceivers, tight);
    }

    private void visitBoundedPerpendicularRange(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, Workspace scratch, Candidate candidate, int count, boolean grid, double[] sourceReach, double[] receiverReach, int from, int to) {
        if (scratch.filteredReceivers.length < count) scratch.filteredReceivers = new int[count];
        int[] gridCandidates = null;
        if (grid) {
            if (workspace == scratch) gridCandidates = workspace.tightGrid.candidates;
            else {
                int tight = workspace.tightOffsets[3];
                if (scratch.gridCandidates.length < tight) scratch.gridCandidates = new int[tight];
                gridCandidates = scratch.gridCandidates;
            }
        }
        for (int n = from; n < to; n++) {
            int i = workspace.paraxialSources[n], size = 0;
            var first = edges[i];
            double reach = sourceReach[i];
            double tightReach = Math.min(reach, workspace.maximumTightReach);
            int gridCount = grid ? workspace.tightGrid.collect(first, tightReach, edges, receiverReach, source, receiver, gridCandidates) : -1;
            int gridStart = 0;
            for (int axis = 0; axis < 3; axis++) {
                if (axis == first.axis()) continue;
                int a = workspace.tightOffsets[axis], aEnd = workspace.tightOffsets[axis + 1];
                int b = workspace.looseOffsets[axis], bEnd = workspace.looseOffsets[axis + 1];
                int other = (axis + 1) % 3;
                double min = coordinateMin(first, other), max = coordinateMax(first, other);
                int[] tightIndices = workspace.tightReceivers;
                if (gridCount >= 0) {
                    a = gridStart;
                    while (gridStart < gridCount && edges[gridCandidates[gridStart]].axis() == axis) gridStart++;
                    aEnd = gridStart;
                    tightIndices = gridCandidates;
                } else {
                    a = reachBound(edges, workspace.tightReceivers, a, aEnd, min - tightReach, false);
                    aEnd = reachBound(edges, workspace.tightReceivers, a, aEnd, max + tightReach, true);
                }
                if (Double.isFinite(reach)) {
                    b = reachBound(edges, workspace.looseReceivers, b, bEnd, min - reach, false);
                    bEnd = reachBound(edges, workspace.looseReceivers, b, bEnd, max + reach, true);
                }
                while (a < aEnd || b < bEnd) {
                    boolean fromTight = b >= bEnd || a < aEnd && tightIndices[a] < workspace.looseReceivers[b];
                    int j = fromTight ? tightIndices[a++] : workspace.looseReceivers[b++];
                    if (fromTight && gridCount >= 0 || (gridCount < 0 || perpendicularOverlap(first, edges[j], source, receiver)) && withinCoupledReach(first, edges[j], Math.min(reach, receiverReach[j]))) scratch.filteredReceivers[size++] = j;
                }
            }
            if (size > 0) visitPerpendicularFrom(source, receiver, first, starts[i], scratch.filteredReceivers, scratch.positions, candidate, size);
        }
    }

    private void visitPerpendicularFrom(WavePathGeometry.Point source, WavePathGeometry.Point receiver, WaveMaterialGeometry.DiffractionEdge first, WavePathGeometry.Point firstStart, Workspace workspace, Candidate candidate, int count) {
        int axis = first.axis(), axisA = (axis + 1) % 3, axisB = (axis + 2) % 3;
        double start = along(source, axis), firstMin = first.along(), firstMax = firstMin + first.length();
        for (int k = 0; k < count; k++) {
            int j = workspace.eligible[k];
            var second = edges[j];
            int secondAxis = second.axis();
            if (axis == secondAxis) continue;
            double firstOrigin = secondAxis == axisB ? second.acrossA() : second.acrossB();
            double secondOrigin = secondAxis == axisA ? first.acrossA() : first.acrossB();
            double end = along(receiver, secondAxis), secondMin = second.along();
            if (firstMin >= Math.max(start, firstOrigin) || firstMax <= Math.min(start, firstOrigin) || secondMin >= Math.max(end, secondOrigin) || secondMin + second.length() <= Math.min(end, secondOrigin)) continue;
            if (!possibleShadow(first, source, second) || !possibleShadow(second, receiver, first)) continue;
            if (!WavePathGeometry.perpendicularDiffractionPositions(source, receiver, firstStart, axis, first.length(), starts[j], secondAxis, second.length(), workspace.positions)) continue;
            var a = first.point(workspace.positions[0]);
            var b = second.point(workspace.positions[1]);
            if (!WaveDiffractionPaths.shadow(first, source, b) || !WaveDiffractionPaths.shadow(second, a, receiver)) continue;
            candidate.accept(first, second, workspace.positions[0], workspace.positions[1]);
        }
    }

    private void visitPerpendicularFrom(WavePathGeometry.Point source, WavePathGeometry.Point receiver, WaveMaterialGeometry.DiffractionEdge first, WavePathGeometry.Point firstStart, int[] eligible, double[] positions, Candidate candidate, int count) {
        int axis = first.axis(), axisA = (axis + 1) % 3, axisB = (axis + 2) % 3;
        double start = along(source, axis), firstMin = first.along(), firstMax = firstMin + first.length();
        for (int k = 0; k < count; k++) {
            int j = eligible[k];
            var second = edges[j];
            int secondAxis = second.axis();
            if (axis == secondAxis) continue;
            double firstOrigin = secondAxis == axisB ? second.acrossA() : second.acrossB();
            double secondOrigin = secondAxis == axisA ? first.acrossA() : first.acrossB();
            double end = along(receiver, secondAxis), secondMin = second.along();
            if (firstMin >= Math.max(start, firstOrigin) || firstMax <= Math.min(start, firstOrigin) || secondMin >= Math.max(end, secondOrigin) || secondMin + second.length() <= Math.min(end, secondOrigin)) continue;
            if (!possibleShadow(first, source, second) || !possibleShadow(second, receiver, first)) continue;
            if (!WavePathGeometry.perpendicularDiffractionPositions(source, receiver, firstStart, axis, first.length(), starts[j], secondAxis, second.length(), positions)) continue;
            var a = first.point(positions[0]);
            var b = second.point(positions[1]);
            if (!WaveDiffractionPaths.shadow(first, source, b) || !WaveDiffractionPaths.shadow(second, a, receiver)) continue;
            candidate.accept(first, second, positions[0], positions[1]);
        }
    }

    private static boolean possibleShadow(WaveMaterialGeometry.DiffractionEdge edge, WavePathGeometry.Point endpoint, WaveMaterialGeometry.DiffractionEdge other) {
        int axisA = (edge.axis() + 1) % 3, axisB = (edge.axis() + 2) % 3;
        double a = acrossA(endpoint, edge), b = acrossB(endpoint, edge);
        double c = (double) (axisA == 0 ? other.x() : axisA == 1 ? other.y() : other.z()) - edge.acrossA();
        double d = (double) (axisB == 0 ? other.x() : axisB == 1 ? other.y() : other.z()) - edge.acrossB();
        double cEnd = c + (other.axis() == axisA ? other.length() : 0), dEnd = d + (other.axis() == axisB ? other.length() : 0);
        if ((edge.solidQuadrant() & 1) == 0) { a = -a; c = -c; cEnd = -cEnd; }
        if ((edge.solidQuadrant() & 2) == 0) { b = -b; d = -d; dEnd = -dEnd; }
        if (a > 0.0 && b < 0.0) return Math.min(c, cEnd) < 0.0 && Math.max(d, dEnd) > 0.0 && a * Math.max(d, dEnd) > b * Math.max(c, cEnd);
        return a < 0.0 && b > 0.0 && Math.max(c, cEnd) > 0.0 && Math.min(d, dEnd) < 0.0 && b * Math.max(c, cEnd) > a * Math.max(d, dEnd);
    }

    private static boolean possibleShadow(WaveMaterialGeometry.DiffractionEdge edge, WavePathGeometry.Point endpoint, WavePathGeometry.Point start, WavePathGeometry.Point end) {
        double a = acrossA(endpoint, edge), b = acrossB(endpoint, edge), c = acrossA(start, edge), d = acrossB(start, edge), cEnd = acrossA(end, edge), dEnd = acrossB(end, edge);
        if ((edge.solidQuadrant() & 1) == 0) { a = -a; c = -c; cEnd = -cEnd; }
        if ((edge.solidQuadrant() & 2) == 0) { b = -b; d = -d; dEnd = -dEnd; }
        if (a > 0.0 && b < 0.0) return Math.min(c, cEnd) < 0.0 && Math.max(d, dEnd) > 0.0 && a * Math.max(d, dEnd) > b * Math.max(c, cEnd);
        return a < 0.0 && b > 0.0 && Math.max(c, cEnd) > 0.0 && Math.min(d, dEnd) < 0.0 && b * Math.max(c, cEnd) > a * Math.max(d, dEnd);
    }

    private static boolean openEndpoint(WaveMaterialGeometry.DiffractionEdge edge, WavePathGeometry.Point endpoint) {
        double a = acrossA(endpoint, edge), b = acrossB(endpoint, edge);
        if (a == 0.0 || b == 0.0) return false;
        int quadrant = (a > 0.0 ? 1 : 0) | (b > 0.0 ? 2 : 0);
        int sides = quadrant ^ edge.solidQuadrant();
        return sides == 1 || sides == 2;
    }

    private void visit(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, Candidate candidate, double limit) {
        int eligible = prepareSameAxis(source, receiver, workspace, limit);
        visitSameAxisRange(source, receiver, workspace, workspace, candidate, 0, eligible);
    }

    private int prepareSameAxis(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, double limit) {
        int size = edges.length;
        if (size < 2) return 0;
        workspace.prepare(size, source, receiver);
        int eligible = 0;
        boolean indexed = mixedAxes && size >= 512;
        var cache = indexed ? workspace.endpoints() : null;
        int firstSlot = indexed ? cache.select(edgeIdentity, edges, source, -1) : -1;
        int lastSlot = indexed ? cache.select(edgeIdentity, edges, receiver, firstSlot) : -1;
        int next = 0;
        long bits = 0L;
        while (next < size || bits != 0L) {
            int i;
            if (indexed) {
                if (bits == 0L) {
                    int word = next >>> 6;
                    bits = cache.masks[firstSlot][word] & cache.masks[lastSlot][word] & (cache.sides[firstSlot][word] ^ cache.sides[lastSlot][word]);
                    next += 64;
                    if (bits == 0L) continue;
                }
                i = next - 64 + Long.numberOfTrailingZeros(bits);
                bits &= bits - 1;
            } else i = next++;
            var edge = edges[i];
            int axis = edge.axis(), axisA = (axis + 1) % 3, axisB = (axis + 2) % 3;
            int a = edge.acrossA(), b = edge.acrossB();
            if (!(a > workspace.minimum[axisA] && a < workspace.maximum[axisA] && b > workspace.minimum[axisB] && b < workspace.maximum[axisB])) continue;
            int direction = workspace.directions[axis];
            int sides = direction ^ edge.solidQuadrant();
            if ((sides != 1 && sides != 2) || !inRange(edge, workspace)) continue;
            double ra = acrossA(receiver, edge), rb = acrossB(receiver, edge);
            double last = transverseDistance(ra, rb);
            double first = transverseDistance(acrossA(source, edge), acrossB(source, edge));
            if (limit < Double.POSITIVE_INFINITY) {
                double lower = transverseDistance(first + last, along(receiver, axis) - along(source, axis));
                if (Double.isFinite(lower) && lower > limit) continue;
            }
            if (!workspace.boundedCoupled || workspace.receiverReach[i] >= Math.sqrt(2.0)) workspace.add(axis, i);
            if (!workspace.boundedCoupled || workspace.sourceReach[i] >= Math.sqrt(2.0)) workspace.eligible[eligible++] = i;
            workspace.receiverDistances[i] = last;
            workspace.sourceDistances[i] = first;
            double sign = (direction & 1) == (edge.solidQuadrant() & 1) ? 1.0 : -1.0;
            workspace.receiverWeightA[i] = sign * Math.abs(ra);
            workspace.receiverWeightB[i] = sign * Math.abs(rb);
        }

        return eligible;
    }

    private void visitSameAxisRange(WavePathGeometry.Point source, WavePathGeometry.Point receiver, Workspace workspace, Workspace scratch, Candidate candidate, int from, int to) {
        for (int n = from; n < to; n++) {
            int i = workspace.eligible[n];
            var first = edges[i];
            int group = first.axis();
            int count = workspace.counts[group];
            if (count == 0) continue;
            double a = acrossA(source, first), b = acrossB(source, first);
            int direction = workspace.directions[group] ^ 3;
            int[] indices = workspace.groups[group];
            int low = 0, high = count;
            if (ordered) {
                if ((direction & 1) == 0) low = bound(edges, indices, count, first.acrossA(), true);
                else high = bound(edges, indices, count, first.acrossA(), false);
            }
            if (workspace.boundedCoupled) {
                double reach = workspace.sourceReach[i];
                if (Double.isFinite(reach)) {
                    low = reachBound(edges, indices, low, high, first.acrossA() - reach, false);
                    high = reachBound(edges, indices, low, high, first.acrossA() + reach, true);
                }
                if (scratch.paraxialSources.length < count) scratch.paraxialSources = new int[count];
                int filtered = 0;
                for (int k = low; k < high; k++) {
                    int j = indices[k];
                    var second = edges[j];
                    double delta = (double) second.acrossB() - first.acrossB();
                    if ((direction & 2) == 0 ? delta <= 0.0 : delta >= 0.0) continue;
                    double limit = Math.min(reach, workspace.receiverReach[j]);
                    if (Math.abs(delta) <= limit && withinCoupledReach(first, second, limit)) scratch.paraxialSources[filtered++] = j;
                }
                indices = scratch.paraxialSources;
                low = 0;
                high = filtered;
            }
            if (low == high) continue;
            double firstDistance = workspace.sourceDistances[i];
            double sign = (direction & 1) == (first.solidQuadrant() & 1) ? 1.0 : -1.0;
            double weightA = sign * Math.abs(a), weightB = sign * Math.abs(b);
            int firstA = first.acrossA(), firstB = first.acrossB();
            boolean positiveA = (direction & 1) == 0, positiveB = (direction & 2) == 0;
            double start = along(source, first.axis()), end = along(receiver, first.axis());
            double firstMin = first.along(), firstMax = firstMin + first.length();
            for (int k = low; k < high; k++) {
                int j = indices[k];
                var second = edges[j];
                double da = (double) second.acrossA() - firstA, db = (double) second.acrossB() - firstB;
                if (!(positiveA ? da > 0.0 : da < 0.0) || !(positiveB ? db > 0.0 : db < 0.0)) continue;
                double absA = Math.abs(da), absB = Math.abs(db);
                if (!(weightA * absB > weightB * absA && workspace.receiverWeightA[j] * absB > workspace.receiverWeightB[j] * absA)) continue;
                double middle = transverseDistance(da, db);
                double secondMin = second.along();
                if (WavePathGeometry.parallelDiffractionPositions(start, end, firstDistance, middle, workspace.receiverDistances[j], firstMin, firstMax, secondMin, secondMin + second.length(), scratch.positions)) candidate.accept(first, second, scratch.positions[0], scratch.positions[1]);
            }
        }
    }
}