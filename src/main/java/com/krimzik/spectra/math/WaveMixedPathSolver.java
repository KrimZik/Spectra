package com.krimzik.spectra.math;

import org.jetbrains.annotations.ApiStatus;

import java.util.Arrays;
import java.util.Objects;

@ApiStatus.Internal
public final class WaveMixedPathSolver {
    private static final double TOLERANCE = 1.0e-13;
    private static final int MAX_ITERATIONS = 64;
    private static final int MAX_BACKTRACKS = 32;
    private final WaveParallelPathSolver parallelSolver = new WaveParallelPathSolver();
    private double[] inputNormals = new double[0];
    private double[] planes = new double[0], basis = new double[0], speeds = new double[0], weights = new double[0], offsets = new double[0];
    private boolean[] reflections = new boolean[0], configured = new boolean[0];
    private double[] edgeLengths;
    private boolean hasEdges;
    private double[] points = new double[0], trial = new double[0], gradient = new double[0], diagonal = new double[0], coupling = new double[0], basisCoupling = new double[0], inverse = new double[0], step = new double[0], coherentPoints = new double[0];
    private WavePathGeometry.Point parallelNormal;
    private int count, iterations;
    private boolean coherentValid, unfoldedLast, unfoldedOrderRejected;
    private int prepared;
    private boolean parallel, hasReflections, validWeights, reciprocalSpeeds, cardinalRunRejected;
    private int reducedCount, singleInterface;
    private WaveMixedPathSolver reduced;
    private WaveParallelPathSolver.Path reducedPath;
    private double[] frames = new double[0], unfoldedPlanes = new double[0];
    private double originX, originY, originZ;
    private double[] lengths = new double[0], residualScales = new double[0];
    private double residual;
    private double lastSX, lastSY, lastSZ, lastRX, lastRY, lastRZ;
    private double motionSX, motionSY, motionSZ, motionRX, motionRY, motionRZ;
    private double[] motionPoints = new double[0];
    private boolean motionValid;
    private boolean factorValid, retainFactor, reusedFactorLast, implicitLast, matrixValid;
    private int factorAge;
    private double lastScale, factorScale;
    private double[] solvedPoints = new double[0];
    private double firstX, firstY, firstZ, lastX, lastY, lastZ, firstH, lastH;
    private final boolean implicitEnabled;
    private double[] inverseSpeeds = new double[0], localPlaneOffsets = new double[0], normalizedIncident = new double[0], normalizedOutgoing = new double[0];
    private double[] sourceOffsets = new double[0];
    private double[] batchPolynomial = new double[0], batchInverseNormals = new double[0];
    private int[] batchAxes = new int[0];
    private final double[] batchKnots = new double[6], cachedAnchors = new double[18], cachedKnots = new double[6], knotInverses = new double[36];
    private final double[] anchorX = new double[6], anchorY = new double[6], anchorZ = new double[6];
    private boolean batchAxesPrepared, movingPrediction, matchingKnots;
    private final double[] anchorMotion = new double[21];
    private double[][] polynomialHistory;
    private int historySize, regularStreak, extrapolationAge;

    private int predictedAnchorHits;

    int predictedAnchorHits() { return predictedAnchorHits; }
    private boolean anchorCacheValid;
    private int cachedOrder, cachedAxis, batchAnchorHits;
    private double cachedSX, cachedSY, cachedSZ;

    int batchAnchorHits() { return batchAnchorHits; }
    void invalidateBatchAnchors() { anchorCacheValid = false; }
    private WaveParallelPathSolver.Path batchAnchor;
    private int batchPredictionHits, batchCorrectionLanes, batchAxis, batchOrder;
    private double batchStart, batchSpan;
    private WaveReceiverBatchMath batchMath;

    int batchPredictionHits() { return batchPredictionHits; }
    int batchCorrectionLanes() { return batchCorrectionLanes; }
    private boolean sharedSource, twoFirstFast;
    private double twoRatio, twoContrast;
    private double sharedLocalX, sharedLocalY, sharedLocalZ, sharedCrossingOffset, sharedVirtualX, sharedVirtualY, sharedVirtualZ, sharedOffsetMax;

    public WaveMixedPathSolver() { this(true); }

    WaveMixedPathSolver(boolean implicitEnabled) { this.implicitEnabled = implicitEnabled; }

    boolean reusedFactor() { return reusedFactorLast; }
    boolean usedImplicitPrediction() { return implicitLast; }

    public void begin(int count) {
        if (count < 0) throw new IllegalArgumentException("Invalid interface count");
        if (count >= speeds.length) {
            int capacity = Math.max(4, Math.max(count, configured.length << 1));
            planes = new double[capacity * 6];
            inputNormals = new double[capacity * 3];
            basis = new double[capacity * 6];
            speeds = new double[capacity + 1];
            weights = new double[capacity + 1];
            offsets = new double[capacity];
            reflections = new boolean[capacity];
            configured = new boolean[capacity];
            points = new double[(capacity + 2) * 3];
            trial = new double[points.length];
            solvedPoints = new double[capacity * 3];
            gradient = new double[capacity * 2];
            diagonal = new double[capacity * 3];
            coupling = new double[capacity * 4];
            basisCoupling = new double[capacity * 4];
            coherentPoints = new double[capacity * 3];
            motionPoints = new double[capacity * 3];
            inverse = new double[capacity * 3];
            step = new double[capacity * 2];
            lengths = new double[capacity + 1];
            residualScales = new double[capacity];
            sourceOffsets = new double[capacity];
            inverseSpeeds = new double[capacity + 1];
            localPlaneOffsets = new double[capacity];
            normalizedIncident = new double[capacity];
            normalizedOutgoing = new double[capacity];
        }
        this.count = count;
        hasEdges = false;
        if (edgeLengths != null) {
            if (edgeLengths.length < configured.length) edgeLengths = new double[configured.length];
            else Arrays.fill(edgeLengths, 0, count, 0.0);
        }
        coherentValid = false;
        factorValid = false;
        matrixValid = false;
        prepared = 0;
        anchorCacheValid = false;
        Arrays.fill(configured, 0, count, false);
        Arrays.fill(speeds, 0, count + 1, Double.NaN);
    }

    public boolean beginReconfiguration(int count) {
        if (count != this.count || speeds.length <= count) {
            begin(count);
            return false;
        }
        return prepared > 0;
    }

    public boolean setSpeedIfChanged(int segment, double speed) {
        Objects.checkIndex(segment, count + 1);
        if (speeds[segment] == speed && speed > 0.0 && Double.isFinite(speed)) return true;
        setSpeed(segment, speed);
        return false;
    }

    public boolean setInterfaceIfChanged(int index, double x, double y, double z, double nx, double ny, double nz, boolean reflection) {
        Objects.checkIndex(index, count);
        int p = index * 6;
        if (configured[index] && (edgeLengths == null || edgeLengths[index] == 0.0) && reflections[index] == reflection && planes[p] == x && planes[p + 1] == y && planes[p + 2] == z && inputNormals[index * 3] == nx && inputNormals[index * 3 + 1] == ny && inputNormals[index * 3 + 2] == nz) return true;
        setInterface(index, x, y, z, nx, ny, nz, reflection);
        return false;
    }

    public void setSpeed(int segment, double speed) {
        Objects.checkIndex(segment, count + 1);
        if (!(speed > 0.0 && Double.isFinite(speed))) throw new IllegalArgumentException("Invalid propagation speed");
        coherentValid = false;
        factorValid = false;
        matrixValid = false;
        prepared = 0;
        anchorCacheValid = false;
        speeds[segment] = speed;
    }

    public void setInterface(int index, WavePathGeometry.Point point, WavePathGeometry.Point normal, boolean reflection) {
        setInterface(index, point.x(), point.y(), point.z(), normal.x(), normal.y(), normal.z(), reflection);
    }

    public void setInterface(int index, double x, double y, double z, double nx, double ny, double nz, boolean reflection) {
        Objects.checkIndex(index, count);
        coherentValid = false;
        factorValid = false;
        matrixValid = false;
        prepared = 0;
        anchorCacheValid = false;
        configured[index] = false;
        if (edgeLengths != null) edgeLengths[index] = 0.0;
        double maximum = Math.max(Math.abs(nx), Math.max(Math.abs(ny), Math.abs(nz)));
        if (!(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) && maximum > 0.0 && Double.isFinite(maximum))) throw new IllegalArgumentException("Invalid interface plane");
        int n = index * 3;
        inputNormals[n] = nx;
        inputNormals[n + 1] = ny;
        inputNormals[n + 2] = nz;
        nx /= maximum;
        ny /= maximum;
        nz /= maximum;
        double scale = 1.0 / Math.sqrt(nx * nx + ny * ny + nz * nz);
        nx *= scale;
        ny *= scale;
        nz *= scale;
        int p = index * 6;
        planes[p] = x;
        planes[p + 1] = y;
        planes[p + 2] = z;
        planes[p + 3] = nx;
        planes[p + 4] = ny;
        planes[p + 5] = nz;
        double ux, uy, uz;
        if (Math.abs(nx) <= Math.abs(ny) && Math.abs(nx) <= Math.abs(nz)) {
            ux = 0.0;
            uy = -nz;
            uz = ny;
        } else if (Math.abs(ny) <= Math.abs(nz)) {
            ux = nz;
            uy = 0.0;
            uz = -nx;
        } else {
            ux = -ny;
            uy = nx;
            uz = 0.0;
        }
        scale = 1.0 / Math.sqrt(ux * ux + uy * uy + uz * uz);
        ux *= scale;
        uy *= scale;
        uz *= scale;
        basis[p] = ux;
        basis[p + 1] = uy;
        basis[p + 2] = uz;
        basis[p + 3] = ny * uz - nz * uy;
        basis[p + 4] = nz * ux - nx * uz;
        basis[p + 5] = nx * uy - ny * ux;
        reflections[index] = reflection;
        configured[index] = true;
        if (index > 0 && configured[index - 1]) prepareCoupling(index - 1);
        if (index + 1 < count && configured[index + 1]) prepareCoupling(index);
    }

    public void setDiffractionEdge(int index, WavePathGeometry.Point start, WavePathGeometry.Point end) {
        Objects.checkIndex(index, count);
        double dx = end.x() - start.x(), dy = end.y() - start.y(), dz = end.z() - start.z();
        double length = Math.hypot(Math.hypot(dx, dy), dz);
        if (!(length > 0.0 && Double.isFinite(length) && Double.isFinite(start.x()) && Double.isFinite(start.y()) && Double.isFinite(start.z()))) throw new IllegalArgumentException("Invalid diffraction edge");
        if (edgeLengths == null) edgeLengths = new double[configured.length];
        int p = index * 6;
        planes[p] = start.x();
        planes[p + 1] = start.y();
        planes[p + 2] = start.z();
        planes[p + 3] = planes[p + 4] = planes[p + 5] = 0.0;
        basis[p] = dx / length;
        basis[p + 1] = dy / length;
        basis[p + 2] = dz / length;
        basis[p + 3] = basis[p + 4] = basis[p + 5] = 0.0;
        edgeLengths[index] = length;
        configured[index] = true;
        reflections[index] = false;
        hasEdges = true;
        coherentValid = factorValid = matrixValid = anchorCacheValid = false;
        prepared = 0;
        if (index > 0 && configured[index - 1]) prepareCoupling(index - 1);
        if (index + 1 < count && configured[index + 1]) prepareCoupling(index);
    }

    public boolean parallelInterfaces() {
        if (prepared == 0 && speeds.length != 0) prepare();
        return prepared > 0 && parallel;
    }

    public int iterations() { return iterations; }
    public double residual() { return residual; }
    public boolean unfoldedOrderRejected() { return unfoldedOrderRejected; }

    public String diagnosticConfiguration() {
        if (count > 64) return "count=" + count + " configuration=omitted";
        var description = new StringBuilder().append("count=").append(count).append(" speeds=").append(Arrays.toString(Arrays.copyOf(speeds, count + 1))).append(" interfaces=[");
        for (int i = 0; i < count; i++) {
            if (i != 0) description.append(',');
            int p = i * 6, n = i * 3;
            description.append('(').append(planes[p]).append(',').append(planes[p + 1]).append(',').append(planes[p + 2]).append(';');
            if (edgeLengths != null && edgeLengths[i] != 0.0) {
                description.append("edge,").append(basis[p]).append(',').append(basis[p + 1]).append(',').append(basis[p + 2]).append(',').append(edgeLengths[i]);
            } else {
                description.append(inputNormals[n]).append(',').append(inputNormals[n + 1]).append(',').append(inputNormals[n + 2]).append(',').append(reflections[i]);
            }
            description.append(')');
        }
        return description.append(']').toString();
    }

    public boolean solveInto(WavePathGeometry.Point source, WavePathGeometry.Point receiver, WaveParallelPathSolver.Path path) {
        return solveInto(source.x(), source.y(), source.z(), receiver.x(), receiver.y(), receiver.z(), path);
    }

    public boolean solveInto(double sx, double sy, double sz, double rx, double ry, double rz, WaveParallelPathSolver.Path path) {
        coherentValid = false;
        factorValid = false;
        matrixValid = false;
        retainFactor = false;
        return solve(sx, sy, sz, rx, ry, rz, false, path);
    }

    public boolean solveCoherentInto(WavePathGeometry.Point source, WavePathGeometry.Point receiver, WaveParallelPathSolver.Path path) {
        return solveCoherentInto(source.x(), source.y(), source.z(), receiver.x(), receiver.y(), receiver.z(), path);
    }

    public boolean solveCoherentInto(double sx, double sy, double sz, double rx, double ry, double rz, WaveParallelPathSolver.Path path) {
        if (hasEdges) return solveInto(sx, sy, sz, rx, ry, rz, path);
        boolean reuse = coherentValid, wasUnfolded = unfoldedLast;
        retainFactor = implicitEnabled;
        if (!reuse) factorValid = false;
        coherentValid = false;
        if (!solve(sx, sy, sz, rx, ry, rz, reuse, path)) return false;
        if (unfoldedLast) coherentValid = true;
        else remember(path, sx, sy, sz, rx, ry, rz, reuse && !wasUnfolded);
        return true;
    }

    public int solveReceiversInto(double sx, double sy, double sz, double[] receiverX, double[] receiverY, double[] receiverZ, int from, int to, WaveParallelPathSolver.Path[] paths) {
        return solveReceivers(sx, sy, sz, receiverX, receiverY, receiverZ, from, to, paths, true);
    }

    int solveReceiversScalarInto(double sx, double sy, double sz, double[] receiverX, double[] receiverY, double[] receiverZ, int from, int to, WaveParallelPathSolver.Path[] paths) {
        return solveReceivers(sx, sy, sz, receiverX, receiverY, receiverZ, from, to, paths, false);
    }

    private int solveReceivers(double sx, double sy, double sz, double[] receiverX, double[] receiverY, double[] receiverZ, int from, int to, WaveParallelPathSolver.Path[] paths, boolean vectorBatch) {
        Objects.checkFromToIndex(from, to, receiverX.length);
        Objects.checkFromToIndex(from, to, receiverY.length);
        Objects.checkFromToIndex(from, to, receiverZ.length);
        Objects.checkFromToIndex(from, to, paths.length);
        batchPredictionHits = batchCorrectionLanes = batchAnchorHits = predictedAnchorHits = 0;
        movingPrediction = false;
        if (from == to) return 0;
        if (prepared == 0 && speeds.length != 0) prepare();
        int solved = 0;
        if (hasEdges) {
            for (int i = from; i < to; i++) if (solveInto(sx, sy, sz, receiverX[i], receiverY[i], receiverZ[i], paths[i])) solved++;
            return solved;
        }
        try {
            if (prepared > 0 && Double.isFinite(sx) && Double.isFinite(sy) && Double.isFinite(sz)) prepareSource(sx, sy, sz);
            if (vectorBatch && sharedSource && !parallel && validWeights && count >= 2 && count <= 16 && !(count == 2 && reducedCount == 1 && hasReflections) && to - from >= (count <= 4 ? 32 : 12) && prepareBatchPolynomial(sx, sy, sz, receiverX, receiverY, receiverZ, from, to)) {
                int result = solvePredictedBatch(sx, sy, sz, receiverX, receiverY, receiverZ, from, to, paths);
                if (movingPrediction) updateMovingAnchors(sx, sy, sz, from, to, paths);
                return result;
            } else if (parallel) {
                for (int i = from; i < to; i++) if (solveInto(sx, sy, sz, receiverX[i], receiverY[i], receiverZ[i], paths[i])) solved++;
            } else if (sharedSource && hasReflections && !parallel && validWeights && count == 2 && reducedCount == 1) {
                for (int i = from; i < to; i++) {
                    double rx = receiverX[i], ry = receiverY[i], rz = receiverZ[i];
                    var path = paths[i];
                    if (Double.isFinite(rx - sx) && Double.isFinite(ry - sy) && Double.isFinite(rz - sz) && solveTwoMixed(sx, sy, sz, rx, ry, rz, path)) {
                        iterations = 0;
                        reusedFactorLast = implicitLast = matrixValid = factorValid = false;
                        unfoldedLast = coherentValid = true;
                        solved++;
                    } else if (solveCoherentInto(sx, sy, sz, rx, ry, rz, path)) solved++;
                }
            } else {
                for (int i = from; i < to; i++) {
                    if (solveCoherentInto(sx, sy, sz, receiverX[i], receiverY[i], receiverZ[i], paths[i])) solved++;
                }
            }
            return solved;
        } finally {
            clearSharedSource();
        }
    }

    private boolean prepareBatchPolynomial(double sx, double sy, double sz, double[] receiverX, double[] receiverY, double[] receiverZ, int from, int to) {
        batchOrder = to - from >= 32 ? count == 2 ? 6 : 5 : 4;
        int end = to - 1;
        double dx = receiverX[end] - receiverX[from], dy = receiverY[end] - receiverY[from], dz = receiverZ[end] - receiverZ[from];
        batchAxis = Math.abs(dx) >= Math.abs(dy) && Math.abs(dx) >= Math.abs(dz) ? 0 : Math.abs(dy) >= Math.abs(dz) ? 1 : 2;
        double[] axis = batchAxis == 0 ? receiverX : batchAxis == 1 ? receiverY : receiverZ;
        batchStart = axis[from];
        batchSpan = axis[end] - batchStart;
        double range = Math.max(sharedOffsetMax, Math.max(Math.abs(receiverX[from] - sx), Math.max(Math.abs(receiverY[from] - sy), Math.abs(receiverZ[from] - sz))));
        if (!(range >= 1.0e-4 && range <= 1.0e4 && Math.max(Math.ulp(sx), Math.max(Math.ulp(sy), Math.ulp(sz))) <= range * 1.0e-12 && Math.abs(batchSpan) > range * 1.0e-10 && Math.abs(batchSpan) <= range * 0.02)) return false;
        if (!(Math.abs(dx) <= range * 0.02 && Math.abs(dy) <= range * 0.02 && Math.abs(dz) <= range * 0.02)) return false;
        double invSpan = 1.0 / batchSpan, limit = range * 1.0e-6;
        int aligned = 0;
        double x0 = receiverX[from], y0 = receiverY[from], z0 = receiverZ[from];
        for (int i = from; i < to; i++) {
            double t = (axis[i] - batchStart) * invSpan;
            if (t >= 0.0 && t <= 1.0 && Math.abs(receiverX[i] - x0 - t * dx) <= limit && Math.abs(receiverY[i] - y0 - t * dy) <= limit && Math.abs(receiverZ[i] - z0 - t * dz) <= limit) aligned++;
        }
        if (aligned < (to - from) - (to - from) / 8) return false;
        for (int j = 0; j < batchOrder; j++) {
            int i = from + (int) ((long) j * (end - from) / (batchOrder - 1));
            double t = (axis[i] - batchStart) / batchSpan;
            if (!Double.isFinite(t) || j > 0 && t - batchKnots[j - 1] < 0.1) return false;
            batchKnots[j] = t;
        }
        boolean matching = anchorCacheValid && cachedOrder == batchOrder && cachedAxis == batchAxis;
        double movement = matching ? Math.max(Math.abs(sx - cachedSX), Math.max(Math.abs(sy - cachedSY), Math.abs(sz - cachedSZ))) : Double.POSITIVE_INFINITY;
        for (int j = 0; j < batchOrder; j++) {
            int i = from + (int) ((long) j * (end - from) / (batchOrder - 1));
            int k = j * 3;
            anchorX[j] = receiverX[i];
            anchorY[j] = receiverY[i];
            anchorZ[j] = receiverZ[i];
            if (matching) movement = Math.max(movement, Math.max(Math.abs(cachedAnchors[k] - anchorX[j]), Math.max(Math.abs(cachedAnchors[k + 1] - anchorY[j]), Math.abs(cachedAnchors[k + 2] - anchorZ[j]))));
        }
        if (movement == 0.0) {
            System.arraycopy(cachedKnots, 0, batchKnots, 0, batchOrder);
            batchAnchorHits = batchOrder;
            return true;
        }
        anchorCacheValid = false;
        boolean regular = matching && movement <= range * 0.001;
        double motionTolerance = range * 1.0e-12;
        for (int j = 0; j < batchOrder; j++) {
            int k = j * 3;
            regular &= recordAnchorMotion(k, anchorX[j] - cachedAnchors[k], anchorY[j] - cachedAnchors[k + 1], anchorZ[j] - cachedAnchors[k + 2], motionTolerance);
        }
        regular &= recordAnchorMotion(18, sx - cachedSX, sy - cachedSY, sz - cachedSZ, motionTolerance);
        for (int j = 0; j < batchOrder; j++) regular &= Math.abs(cachedKnots[j] - batchKnots[j]) <= 1.0e-12;
        if (!matching || !regular && extrapolationAge > 0) historySize = extrapolationAge = 0;
        regularStreak = regular ? Math.min(regularStreak + 1, 3) : 0;
        int width = count * 2;
        if (batchAxes.length < count) {
            batchAxes = new int[count];
            batchInverseNormals = new double[count];
        }
        if (!batchAxesPrepared) {
            for (int j = 0; j < count; j++) {
                int n = j * 6 + 3;
                double ax = Math.abs(planes[n]), ay = Math.abs(planes[n + 1]), az = Math.abs(planes[n + 2]);
                int k = ax >= ay && ax >= az ? 0 : ay >= az ? 1 : 2;
                batchAxes[j] = k;
                batchInverseNormals[j] = 1.0 / planes[n + k];
            }
            batchAxesPrepared = true;
        }
        if (batchPolynomial.length < width * batchOrder) batchPolynomial = new double[width * batchOrder];
        if (batchAnchor == null) batchAnchor = new WaveParallelPathSolver.Path();
        matchingKnots = matching;
        for (int j = 0; j < batchOrder; j++) matchingKnots &= cachedKnots[j] == batchKnots[j];
        if (historySize >= 4 && regularStreak >= 3 && extrapolationAge < 3) {
            double[] a = polynomialHistory[0], b = polynomialHistory[1], c = polynomialHistory[2], d = polynomialHistory[3];
            for (int j = 0, length = width * batchOrder; j < length; j++) {
                double first = a[j] - b[j], second = b[j] - c[j];
                batchPolynomial[j] = a[j] + first + (first - second) + (first - 2.0 * second + (c[j] - d[j]));
            }
            movingPrediction = true;
            return true;
        }
        if (extrapolationAge >= 3) historySize = 0;
        extrapolationAge = 0;
        for (int j = 0; j < batchOrder; j++) {
            if (!solveCoherentInto(sx, sy, sz, anchorX[j], anchorY[j], anchorZ[j], batchAnchor)) return false;
            storeAnchor(j, sx, sy, sz, batchAnchor);
        }
        completeAnchorPolynomial(sx, sy, sz);
        return true;
    }

    private void storeAnchor(int j, double sx, double sy, double sz, WaveParallelPathSolver.Path anchor) {
        int a = j * 3, width = count * 2;
        cachedAnchors[a] = anchorX[j];
        cachedAnchors[a + 1] = anchorY[j];
        cachedAnchors[a + 2] = anchorZ[j];
        for (int k = 0; k < count; k++) {
            int p = j * width + k * 2;
            int axisIndex = batchAxes[k];
            if (axisIndex == 0) {
                batchPolynomial[p] = anchor.y(k) - sy;
                batchPolynomial[p + 1] = anchor.z(k) - sz;
            } else if (axisIndex == 1) {
                batchPolynomial[p] = anchor.z(k) - sz;
                batchPolynomial[p + 1] = anchor.x(k) - sx;
            } else {
                batchPolynomial[p] = anchor.x(k) - sx;
                batchPolynomial[p + 1] = anchor.y(k) - sy;
            }
        }
    }

    private void completeAnchorPolynomial(double sx, double sy, double sz) {
        int width = count * 2;
        for (int order = 1; order < batchOrder; order++) {
            for (int j = batchOrder - 1; j >= order; j--) {
                int index = order * 6 + j;
                double inverse = matchingKnots ? knotInverses[index] : (knotInverses[index] = 1.0 / (batchKnots[j] - batchKnots[j - order]));
                int p = j * width, q = p - width;
                for (int k = 0; k < width; k++) batchPolynomial[p + k] = (batchPolynomial[p + k] - batchPolynomial[q + k]) * inverse;
            }
        }
        System.arraycopy(batchKnots, 0, cachedKnots, 0, batchOrder);
        rememberAnchorPolynomial(sx, sy, sz);
    }

    private void rememberAnchorPolynomial(double sx, double sy, double sz) {
        int length = count * 2 * batchOrder;
        if (polynomialHistory == null || polynomialHistory[0].length < length) {
            polynomialHistory = new double[4][length];
            historySize = 0;
        }
        double[] history = polynomialHistory[3];
        for (int j = 3; j > 0; j--) polynomialHistory[j] = polynomialHistory[j - 1];
        polynomialHistory[0] = history;
        System.arraycopy(batchPolynomial, 0, history, 0, length);
        historySize = Math.min(4, historySize + 1);
        cachedOrder = batchOrder;
        cachedAxis = batchAxis;
        cachedSX = sx;
        cachedSY = sy;
        cachedSZ = sz;
        anchorCacheValid = true;
        coherentValid = factorValid = matrixValid = false;
        if (reduced != null) reduced.coherentValid = false;
    }

    private boolean recordAnchorMotion(int index, double x, double y, double z, double tolerance) {
        boolean regular = Math.abs(anchorMotion[index] - x) <= tolerance && Math.abs(anchorMotion[index + 1] - y) <= tolerance && Math.abs(anchorMotion[index + 2] - z) <= tolerance;
        anchorMotion[index] = x;
        anchorMotion[index + 1] = y;
        anchorMotion[index + 2] = z;
        return regular;
    }

    private void updateMovingAnchors(double sx, double sy, double sz, int from, int to, WaveParallelPathSolver.Path[] paths) {
        boolean unchanged = batchCorrectionLanes == 0 && batchPredictionHits == to - from;
        for (int j = 0; j < batchOrder; j++) {
            int i = from + (int) ((long) j * (to - 1 - from) / (batchOrder - 1));
            if (paths[i].count() != count || !Double.isFinite(paths[i].distance())) {
                historySize = regularStreak = extrapolationAge = 0;
                return;
            }
            if (unchanged) {
                int a = j * 3;
                cachedAnchors[a] = anchorX[j];
                cachedAnchors[a + 1] = anchorY[j];
                cachedAnchors[a + 2] = anchorZ[j];
            } else storeAnchor(j, sx, sy, sz, paths[i]);
        }
        predictedAnchorHits = batchOrder;
        if (unchanged) {
            extrapolationAge++;
            rememberAnchorPolynomial(sx, sy, sz);
        } else {
            historySize = extrapolationAge = 0;
            completeAnchorPolynomial(sx, sy, sz);
        }
    }

    private int solvePredictedBatch(double sx, double sy, double sz, double[] receiverX, double[] receiverY, double[] receiverZ, int from, int to, WaveParallelPathSolver.Path[] paths) {
        if (batchMath == null || batchMath.capacity() < count) batchMath = new WaveReceiverBatchMath(count);
        batchMath.count(count);
        int solved = 0;
        double[] axis = batchAxis == 0 ? receiverX : batchAxis == 1 ? receiverY : receiverZ;
        for (int start = from; start < to;) {
            int end = start + Math.min(to - start, WaveReceiverBatchMath.LANES);
            batchMath.prepare(sx, sy, sz, receiverX, receiverY, receiverZ, axis, batchStart, batchSpan, start, end, batchPolynomial, movingPrediction ? cachedKnots : batchKnots, batchOrder, planes, sourceOffsets, batchAxes, batchInverseNormals);
            boolean corrected = batchMath.evaluatePath(end - start, speeds, inverseSpeeds, reciprocalSpeeds, basis, normalizedIncident, normalizedOutgoing, TOLERANCE);
            if (corrected) {
                batchCorrectionLanes += end - start;
                batchMath.correct(planes, sourceOffsets, basis, weights, basisCoupling, speeds, inverseSpeeds, reciprocalSpeeds);
                batchMath.evaluate(end - start, basis, normalizedIncident, normalizedOutgoing, TOLERANCE);
            }
            batchMath.geometry(planes, sourceOffsets, reflections, sharedOffsetMax);
            for (int i = start; i < end; i++) {
                WaveParallelPathSolver.Path path = paths[i];
                path.clear();
                double error = batchMath.validate(i - start, sx, sy, sz, planes, sourceOffsets, reflections, sharedOffsetMax, TOLERANCE, path);
                if (Double.isFinite(error)) {
                    residual = error;
                    iterations = corrected ? 1 : 0;
                    reusedFactorLast = implicitLast = unfoldedLast = coherentValid = factorValid = matrixValid = false;
                    batchPredictionHits++;
                    solved++;
                } else if (solveCoherentInto(sx, sy, sz, receiverX[i], receiverY[i], receiverZ[i], path)) solved++;
            }
            start = end;
        }
        return solved;
    }

    private void clearSharedSource() {
        sharedSource = false;
        if (reduced != null) reduced.clearSharedSource();
    }

    private void prepareSource(double sx, double sy, double sz) {
        sharedOffsetMax = 0.0;
        for (int i = 0; i < count; i++) {
            int p = i * 6;
            double offset = Math.fma(planes[p] - sx, planes[p + 3], Math.fma(planes[p + 1] - sy, planes[p + 4], (planes[p + 2] - sz) * planes[p + 5]));
            if (!Double.isFinite(offset)) return;
            sourceOffsets[i] = offset;
            sharedOffsetMax = Math.max(sharedOffsetMax, Math.abs(offset));
        }
        sharedLocalX = sx - originX;
        sharedLocalY = sy - originY;
        sharedLocalZ = sz - originZ;
        if (hasReflections && !parallel && count == 2 && reducedCount == 1) {
            if (reflections[0]) {
                double nx = planes[3], ny = planes[4], nz = planes[5];
                double shift = 2.0 * (localPlaneOffsets[0] - dot(sharedLocalX, sharedLocalY, sharedLocalZ, nx, ny, nz));
                sharedVirtualX = sharedLocalX + shift * nx;
                sharedVirtualY = sharedLocalY + shift * ny;
                sharedVirtualZ = sharedLocalZ + shift * nz;
            } else sharedCrossingOffset = localPlaneOffsets[0] - dot(sharedLocalX, sharedLocalY, sharedLocalZ, planes[3], planes[4], planes[5]);
        }
        sharedSource = true;
        if (hasReflections && !parallel && reducedCount > 1 && reduced != null) {
            if (reduced.prepared == 0) reduced.prepare();
            if (reduced.prepared > 0) reduced.prepareSource(sharedLocalX, sharedLocalY, sharedLocalZ);
        }
    }

    private boolean solve(double sx, double sy, double sz, double rx, double ry, double rz, boolean reuse, WaveParallelPathSolver.Path path) {
        path.clear();
        boolean wasUnfolded = unfoldedLast;
        unfoldedLast = false;
        unfoldedOrderRejected = false;
        reusedFactorLast = false;
        implicitLast = false;
        iterations = 0;
        residual = Double.NaN;
        double dx = rx - sx, dy = ry - sy, dz = rz - sz;
        if (!(Double.isFinite(sx) && Double.isFinite(sy) && Double.isFinite(sz) && Double.isFinite(dx) && Double.isFinite(dy) && Double.isFinite(dz)) || speeds.length == 0) return false;
        if (prepared == 0) prepare();
        if (prepared < 0) return false;
        if (count == 0) return WaveParallelPathSolver.solveUniformInto(dx, dy, dz, speeds[0], path);
        if (hasEdges) return solveEdgeSequence(sx, sy, sz, dx, dy, dz, path);
        if (count == 1 && !reflections[0]) {
            double nx = planes[3], ny = planes[4], nz = planes[5];
            double offset = dot(planes[0] - sx, planes[1] - sy, planes[2] - sz, nx, ny, nz);
            if (parallelSolver.solveSingleInterfaceInto(sx, sy, sz, rx, ry, rz, nx, ny, nz, offset, speeds[0], speeds[1], path)) return true;
        }
        if (hasReflections && !parallel && validWeights) {
            if (count == 2 && reducedCount == 1) {
                if (solveTwoMixed(sx, sy, sz, rx, ry, rz, path)) {
                    unfoldedLast = true;
                    matrixValid = false;
                    factorValid = false;
                    return true;
                }
            } else if (solveUnfolded(sx, sy, sz, rx, ry, rz, reuse && wasUnfolded, path)) {
                unfoldedLast = true;
                matrixValid = false;
                factorValid = false;
                return true;
            }
        }
        if (unfoldedOrderRejected) return false;
        iterations = 0;
        residual = Double.NaN;
        boolean useImplicit = retainFactor && reuse && !wasUnfolded && matrixValid && needsImplicit(sx, sy, sz, rx, ry, rz);
        if (useImplicit) {
            factorValid = false;
            if (Double.isFinite(evaluate(points))) saveFactor(lastScale);
            useImplicit = factorValid;
        }
        matrixValid = false;
        double scale = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
        double nx = planes[3], ny = planes[4], nz = planes[5];
        if (sharedSource) {
            scale = Math.max(scale, sharedOffsetMax);
            if (parallel) System.arraycopy(sourceOffsets, 0, offsets, 0, count);
        } else {
            for (int i = 0; i < count; i++) {
                int p = i * 6;
                double px = planes[p] - sx, py = planes[p + 1] - sy, pz = planes[p + 2] - sz;
                double a = planes[p + 3], b = planes[p + 4], c = planes[p + 5];
                double offset = Math.fma(px, a, Math.fma(py, b, pz * c));
                if (!Double.isFinite(offset)) return false;
                offsets[i] = offset;
                scale = Math.max(scale, Math.abs(offset));
            }
        }
        if (!(scale > 0.0 && Double.isFinite(scale))) return false;
        if (parallel) {
            double previous = 0.0, previousStep = 0.0;
            for (int i = 0; i <= count; i++) {
                double next;
                if (i == count) next = Math.fma(dx, nx, Math.fma(dy, ny, dz * nz));
                else {
                    int p = i * 6;
                    if (nx != planes[p + 3] || ny != planes[p + 4] || nz != planes[p + 5]) offsets[i] = -offsets[i];
                    next = offsets[i];
                }
                double delta = next - previous;
                if (delta == 0.0 || i > 0 && ((delta > 0.0) != (previousStep > 0.0)) != reflections[i - 1]) return false;
                previous = next;
                previousStep = delta;
            }
            if (parallelNormal == null || nx != parallelNormal.x() || ny != parallelNormal.y() || nz != parallelNormal.z()) parallelNormal = new WavePathGeometry.Point(nx, ny, nz);
            return parallelSolver.solveValidatedInto(sx, sy, sz, rx, ry, rz, parallelNormal, offsets, speeds, count, path);
        }
        if (!validWeights) return false;
        dx /= scale;
        dy /= scale;
        dz /= scale;
        points[0] = points[1] = points[2] = 0.0;
        int end = (count + 1) * 3;
        points[end] = dx;
        points[end + 1] = dy;
        points[end + 2] = dz;
        if (sharedSource) {
            for (int i = 0; i < count; i++) offsets[i] = sourceOffsets[i] / scale;
        } else {
            for (int i = 0; i < count; i++) offsets[i] /= scale;
        }

        if (reuse && !wasUnfolded) {
            if (useImplicit && implicitPredict(sx, sy, sz, rx, ry, rz, scale)) {
                if (correctWithSavedFactor(sx, sy, sz, scale, path)) {
                    implicitLast = true;
                    return true;
                }
                factorValid = false;
                if (iterate(sx, sy, sz, dx, dy, dz, scale, end, path)) {
                    implicitLast = true;
                    return true;
                }
            }
            double prediction = predict(sx, sy, sz, rx, ry, rz);
            double inverseScale = 1.0 / scale;
            for (int i = 0; i < count; i++) {
                int p = i * 3;
                seed(i, (coherentPoints[p] - sx + prediction * motionPoints[p]) * inverseScale, (coherentPoints[p + 1] - sy + prediction * motionPoints[p + 1]) * inverseScale, (coherentPoints[p + 2] - sz + prediction * motionPoints[p + 2]) * inverseScale);
            }
            if (count > 2 && retainFactor && factorValid && factorAge < 3 && tinyMotion(sx, sy, sz, rx, ry, rz, scale) && tryCachedStep(sx, sy, sz, scale, end, path)) return true;
            factorValid = false;
            if (tryCoherentStep(sx, sy, sz, scale, end, path)) return true;
            if (iterate(sx, sy, sz, dx, dy, dz, scale, end, path)) return true;
        }
        factorValid = false;
        if (!hasReflections && seedStraight(dx, dy, dz) && iterate(sx, sy, sz, dx, dy, dz, scale, end, path)) return true;
        for (int i = 0; i < count; i++) {
            double fraction = (i + 1.0) / (count + 1.0);
            seed(i, dx * fraction, dy * fraction, dz * fraction);
        }
        if (iterate(sx, sy, sz, dx, dy, dz, scale, end, path)) return true;
        for (int i = 0; i < count; i++) {
            int p = i * 6;
            seed(i, (planes[p] - sx) / scale, (planes[p + 1] - sy) / scale, (planes[p + 2] - sz) / scale);
        }
        return iterate(sx, sy, sz, dx, dy, dz, scale, end, path);
    }

    private boolean solveEdgeSequence(double sx, double sy, double sz, double dx, double dy, double dz, WaveParallelPathSolver.Path path) {
        if (!validWeights) return false;
        double scale = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
        for (int i = 0; i < count; i++) {
            int p = i * 6;
            scale = Math.max(scale, Math.max(Math.abs(planes[p] - sx), Math.max(Math.abs(planes[p + 1] - sy), Math.abs(planes[p + 2] - sz))));
        }

        if (!(scale > 0.0 && Double.isFinite(scale))) return false;
        dx /= scale;
        dy /= scale;
        dz /= scale;
        points[0] = points[1] = points[2] = 0.0;
        int end = (count + 1) * 3;
        points[end] = dx;
        points[end + 1] = dy;
        points[end + 2] = dz;
        for (int i = 0; i < count; i++) {
            int p = i * 6, q = (i + 1) * 3;
            double x = (planes[p] - sx) / scale, y = (planes[p + 1] - sy) / scale, z = (planes[p + 2] - sz) / scale;
            double fraction = (i + 1.0) / (count + 1.0);
            if (edgeLengths[i] > 0.0) {
                offsets[i] = 0.0;
                double u = dot(dx * fraction - x, dy * fraction - y, dz * fraction - z, basis[p], basis[p + 1], basis[p + 2]);
                points[q] = Math.fma(u, basis[p], x);
                points[q + 1] = Math.fma(u, basis[p + 1], y);
                points[q + 2] = Math.fma(u, basis[p + 2], z);
            } else {
                offsets[i] = dot(x, y, z, planes[p + 3], planes[p + 4], planes[p + 5]);
                seed(i, dx * fraction, dy * fraction, dz * fraction);
            }
        }

        if (iterate(sx, sy, sz, dx, dy, dz, scale, end, path)) return true;
        for (int i = 0; i < count; i++) {
            int p = i * 6, q = (i + 1) * 3;
            double x = (planes[p] - sx) / scale, y = (planes[p + 1] - sy) / scale, z = (planes[p + 2] - sz) / scale;
            if (edgeLengths[i] > 0.0) {
                double u = 0.5 * (edgeLengths[i] / scale);
                points[q] = Math.fma(u, basis[p], x);
                points[q + 1] = Math.fma(u, basis[p + 1], y);
                points[q + 2] = Math.fma(u, basis[p + 2], z);
            } else seed(i, x, y, z);
        }
        return iterate(sx, sy, sz, dx, dy, dz, scale, end, path);
    }

    private void prepare() {
        prepared = -1;
        cardinalRunRejected = false;
        batchAxesPrepared = false;
        double minimum = Double.POSITIVE_INFINITY;
        parallel = true;
        hasReflections = false;
        hasEdges = false;
        reducedCount = 0;
        for (int i = 0; i <= count; i++) {
            double speed = speeds[i];
            if (!(speed > 0.0 && Double.isFinite(speed))) return;
            minimum = Math.min(minimum, speed);
            if (i == count) continue;
            boolean edge = edgeLengths != null && edgeLengths[i] > 0.0;
            if (!configured[i] || (reflections[i] || edge) && speed != speeds[i + 1]) return;
            hasEdges |= edge;
            hasReflections |= reflections[i];
            if (!reflections[i]) reducedCount++;
            int p = i * 6;
            double nx = planes[p + 3], ny = planes[p + 4], nz = planes[p + 5];
            parallel &= nx == planes[3] && ny == planes[4] && nz == planes[5] || nx == -planes[3] && ny == -planes[4] && nz == -planes[5];
        }
        validWeights = true;
        reciprocalSpeeds = true;
        for (int i = 0; i <= count; i++) {
            weights[i] = minimum / speeds[i];
            inverseSpeeds[i] = 1.0 / speeds[i];
            reciprocalSpeeds &= inverseSpeeds[i] >= Double.MIN_NORMAL && Double.isFinite(inverseSpeeds[i]);
            validWeights &= weights[i] >= Double.MIN_NORMAL;
        }
        for (int i = 0; i < count; i++) {
            residualScales[i] = 1.0 / Math.max(weights[i], weights[i + 1]);
            normalizedIncident[i] = weights[i] * residualScales[i];
            normalizedOutgoing[i] = weights[i + 1] * residualScales[i];
        }
        if (hasEdges) parallel = false;
        if (hasReflections && !parallel && !hasEdges) {
            cardinalRunRejected = rejectCardinalReflectionRun() || rejectCardinalSlowness();
            if (cardinalRunRejected || rejectAngularTransmissionRun()) return;
            originX = planes[0];
            originY = planes[1];
            originZ = planes[2];
            for (int i = 0; i < count; i++) {
                int p = i * 6;
                localPlaneOffsets[i] = dot(planes[p] - originX, planes[p + 1] - originY, planes[p + 2] - originZ, planes[p + 3], planes[p + 4], planes[p + 5]);
            }
            if (count != 2 || reducedCount != 1) prepareUnfolding();
            else {
                if (reducedPath == null) reducedPath = new WaveParallelPathSolver.Path();
                double first = speeds[reflections[0] ? 2 : 0], second = speeds[1];
                twoFirstFast = first >= second;
                twoRatio = twoFirstFast ? second / first : first / second;
                twoContrast = (1.0 - twoRatio) * (1.0 + twoRatio);
            }
        }
        prepared = 1;
    }

    private boolean solveTwoMixed(double sx, double sy, double sz, double rx, double ry, double rz, WaveParallelPathSolver.Path path) {
        boolean reverse = reflections[0];
        int t = reverse ? 6 : 0, r = reverse ? 0 : 6;
        double x = sharedSource && !reverse ? sharedLocalX : (reverse ? rx : sx) - originX, y = sharedSource && !reverse ? sharedLocalY : (reverse ? ry : sy) - originY, z = sharedSource && !reverse ? sharedLocalZ : (reverse ? rz : sz) - originZ;
        double ex = sharedSource && reverse ? sharedLocalX : (reverse ? sx : rx) - originX, ey = sharedSource && reverse ? sharedLocalY : (reverse ? sy : ry) - originY, ez = sharedSource && reverse ? sharedLocalZ : (reverse ? sz : rz) - originZ;
        double nx = planes[r + 3], ny = planes[r + 4], nz = planes[r + 5];
        double offset = localPlaneOffsets[r / 6];
        double vx, vy, vz;
        if (sharedSource && reverse) {
            vx = sharedVirtualX;
            vy = sharedVirtualY;
            vz = sharedVirtualZ;
        } else {
            double shift = 2.0 * (offset - dot(ex, ey, ez, nx, ny, nz));
            vx = ex + shift * nx;
            vy = ey + shift * ny;
            vz = ez + shift * nz;
        }
        double tx = planes[t + 3], ty = planes[t + 4], tz = planes[t + 5];
        double crossingOffset = sharedSource && !reverse ? sharedCrossingOffset : localPlaneOffsets[t / 6] - dot(x, y, z, tx, ty, tz);
        if (!parallelSolver.solveSingleInterfacePreparedInto(x, y, z, vx, vy, vz, tx, ty, tz, crossingOffset, speeds[reverse ? 2 : 0], speeds[1], twoFirstFast, twoRatio, twoContrast, reducedPath)) return false;
        double qx = reducedPath.x(0), qy = reducedPath.y(0), qz = reducedPath.z(0);
        double dx = vx - qx, dy = vy - qy, dz = vz - qz;
        double fraction = (offset - dot(qx, qy, qz, nx, ny, nz)) / dot(dx, dy, dz, nx, ny, nz);
        if (!(fraction > 0.0 && fraction < 1.0)) return false;
        double bx = qx + fraction * dx, by = qy + fraction * dy, bz = qz + fraction * dz;
        double ax = qx - x, ay = qy - y, az = qz - z;
        double cx = ex - bx, cy = ey - by, cz = ez - bz;
        double firstLength = Math.sqrt(ax * ax + ay * ay + az * az);
        double lastLength = Math.sqrt(cx * cx + cy * cy + cz * cz);
        double middleX = bx - qx, middleY = by - qy, middleZ = bz - qz;
        double middleLength = Math.sqrt(middleX * middleX + middleY * middleY + middleZ * middleZ);
        if (!(firstLength > 0.0 && middleLength > 0.0 && lastLength > 0.0 && Double.isFinite(firstLength + middleLength + lastLength))) return false;
        double aInv = 1.0 / firstLength, bInv = 1.0 / middleLength, cInv = 1.0 / lastLength;
        ax *= aInv;
        ay *= aInv;
        az *= aInv;
        middleX *= bInv;
        middleY *= bInv;
        middleZ *= bInv;
        cx *= cInv;
        cy *= cInv;
        cz *= cInv;
        double incident = dot(ax, ay, az, tx, ty, tz), outgoing = dot(middleX, middleY, middleZ, tx, ty, tz);
        if (!(Math.abs(incident) > 1e-14 && Math.abs(outgoing) > 1e-14 && (incident > 0.0) == (outgoing > 0.0))) return false;
        incident = dot(middleX, middleY, middleZ, nx, ny, nz);
        outgoing = dot(cx, cy, cz, nx, ny, nz);
        if (!(Math.abs(incident) > 1e-14 && Math.abs(outgoing) > 1e-14 && (incident > 0.0) != (outgoing > 0.0))) return false;
        int ti = t / 6;
        double w = reverse ? normalizedOutgoing[ti] : normalizedIncident[ti], v = reverse ? normalizedIncident[ti] : normalizedOutgoing[ti];
        double error1 = tangentResidualSquared(t, w * ax - v * middleX, w * ay - v * middleY, w * az - v * middleZ);
        double error2 = tangentResidualSquared(r, middleX - cx, middleY - cy, middleZ - cz);
        residual = Math.sqrt(Math.max(error1, error2));
        if (!(residual <= TOLERANCE && onUnfoldedPlane(t, qx, qy, qz, reverse ? firstLength : middleLength) && onUnfoldedPlane(r, bx, by, bz, reverse ? middleLength : lastLength))) return false;
        double distance = firstLength + middleLength + lastLength;
        double delay = reciprocalSpeeds ? firstLength * inverseSpeeds[reverse ? 2 : 0] + (middleLength + lastLength) * inverseSpeeds[1] : firstLength / speeds[reverse ? 2 : 0] + middleLength / speeds[1] + lastLength / speeds[1];
        if (!Double.isFinite(delay)) return false;
        qx += originX;
        qy += originY;
        qz += originZ;
        bx += originX;
        by += originY;
        bz += originZ;
        if (!(Double.isFinite(qx) && Double.isFinite(qy) && Double.isFinite(qz) && Double.isFinite(bx) && Double.isFinite(by) && Double.isFinite(bz))) return false;
        if (reverse) path.setSolvedTwo(bx, by, bz, qx, qy, qz, distance, delay);
        else path.setSolvedTwo(qx, qy, qz, bx, by, bz, distance, delay);
        return true;
    }

    public boolean impossibleCardinalReflectionRun() {
        if (prepared == 0 && speeds.length != 0) prepare();
        return prepared < 0 && cardinalRunRejected;
    }

    private boolean rejectCardinalReflectionRun() {
        for (int i = 1; i < count - 1; i++) {
            if (!reflections[i] || reflections[i - 1]) continue;
            int first = i, last = i;
            while (last + 1 < count && reflections[last + 1]) last++;
            i = last;
            if (last + 1 == count || !configured[first - 1] || !configured[last + 1]) continue;
            int entry = (first - 1) * 6, exit = (last + 1) * 6;
            int axis = cardinalAxis(entry), exitAxis = cardinalAxis(exit);
            if (axis < 0 || exitAxis < 0) continue;
            double speed = speeds[first], before = speeds[first - 1], after = speeds[last + 2];
            if (!(speed >= Double.MIN_NORMAL && Double.isFinite(speed) && before >= Double.MIN_NORMAL && Double.isFinite(before) && after >= Double.MIN_NORMAL && Double.isFinite(after))) continue;
            boolean cardinal = true, crossesNormal = false;
            double x = 0.0, y = 0.0, z = 0.0, previousX = 0.0, previousY = 0.0, previousZ = 0.0;
            int seen = 0;
            for (int j = first; j <= last; j++) {
                int p = j * 6, side = cardinalAxis(p);
                if (!configured[j] || side < 0 || speeds[j] != speed || speeds[j + 1] != speed) {
                    cardinal = false;
                    break;
                }
                crossesNormal |= side == axis;
                int bit = 1 << side;
                boolean repeated = (seen & bit) != 0;
                if (side == 0) {
                    if (repeated) x += Math.abs(planes[p] - previousX);
                    previousX = planes[p];
                } else if (side == 1) {
                    if (repeated) y += Math.abs(planes[p + 1] - previousY);
                    previousY = planes[p + 1];
                } else {
                    if (repeated) z += Math.abs(planes[p + 2] - previousZ);
                    previousZ = planes[p + 2];
                }
                seen |= bit;
            }
            if (!cardinal) continue;
            if (axis != exitAxis) {
                if (speed < before && speed < after) {
                    double a = speed / before, b = speed / after;
                    if (a * a + b * b < 1.0 - 1.0e-12 * (last - first + 3)) return true;
                }
            } else if (!crossesNormal) {
                double a = axis == 0 ? y : x, b = axis == 2 ? y : z;
                double separation = a == 0.0 ? b : b == 0.0 ? a : Math.hypot(a, b);
                if (impossibleParallelSlabReflection(speed, Math.max(before, after), Math.abs(planes[exit + axis] - planes[entry + axis]), separation, last - first + 3)) return true;
            }
        }
        return false;
    }

    private boolean rejectAngularTransmissionRun() {
        if (reducedCount < 2 || !validWeights) return false;
        for (int first = 0; first < count - 1; first++) {
            if (reflections[first] || !(speeds[first + 1] < speeds[first])) continue;
            int last = first + 1;
            while (last < count && reflections[last]) last++;
            if (last == count) break;
            double speed = speeds[first + 1];
            if (speed < speeds[last + 1]) {
                double a = speed / speeds[first], b = speed / speeds[last + 1];
                double limit = 1.0 - a * a - b * b - 1.0e-12 * (last - first + 2);
                if (limit > 0.0) {
                    int p = first * 6, q = last * 6;
                    double x = planes[p + 3], y = planes[p + 4], z = planes[p + 5];
                    for (int j = first + 1; j < last; j++) {
                        int r = j * 6;
                        double nx = planes[r + 3], ny = planes[r + 4], nz = planes[r + 5];
                        double projection = 2.0 * dot(x, y, z, nx, ny, nz);
                        x -= projection * nx;
                        y -= projection * ny;
                        z -= projection * nz;
                    }
                    double cosine = Math.abs(dot(x, y, z, planes[q + 3], planes[q + 4], planes[q + 5]));
                    if (cosine * (cosine + 2.0 * a * b) < limit) return true;
                }
            }
            first = last - 1;
        }
        return false;
    }

    private boolean rejectCardinalSlowness() {
        double x = 0.0, y = 0.0, z = 0.0, minX = 0.0, minY = 0.0, minZ = 0.0;
        double previous = weights[0] * weights[0], initial = previous;
        for (int i = 0; i < count; i++) {
            int axis = cardinalAxis(i * 6);
            if (axis < 0) return false;
            double next = weights[i + 1] * weights[i + 1], delta = next - previous;
            switch (axis) {
                case 0 -> { x += delta; minX = Math.min(minX, x); }
                case 1 -> { y += delta; minY = Math.min(minY, y); }
                default -> { z += delta; minZ = Math.min(minZ, z); }
            }
            previous = next;
        }
        return -(minX + minY + minZ) > initial + 1.0e-12 * (count + 1);
    }

    private static boolean impossibleParallelSlabReflection(double speed, double maximum, double thickness, double separation, int count) {
        if (!(count >= 4 && maximum >= Double.MIN_NORMAL && Double.isFinite(maximum) && speed > 0.0 && speed < maximum && thickness >= Double.MIN_NORMAL && Double.isFinite(thickness) && separation > 0.0 && Double.isFinite(separation))) return false;
        if (speed <= maximum * 0.5 && separation >= thickness) return true;
        double scale = Math.max(thickness, separation);
        double normal = thickness / scale, tangent = separation / scale, ratio = speed / maximum;
        double tangentSquared = tangent * tangent;
        return tangentSquared >= Double.MIN_NORMAL && tangentSquared > ratio * ratio * (normal * normal + tangentSquared) * (1.0 + 1.0e-12 * count);
    }

    public static int parallelSlabReflectionRejection(WaveRefractionChain entry, WaveRefractionChain exit, WavePathSolver.PreparedSurfaces surfaces, int[] planes, int reflections, double[] seedStartSpeeds, double[] seedEndSpeeds) {
        if (reflections < 2 || entry.boundaryCount() != 1 || exit.boundaryCount() != 1) return 0;
        int axis = entry.enteredAxes(0);
        if (axis != exit.enteredAxes(0)) return 0;
        var normal = WaveInterfaceNormals.cardinal(axis);
        if (normal == null || !WaveInterfaceNormals.parallel(normal, entry.normal(0)) || !WaveInterfaceNormals.parallel(normal, exit.normal(0))) return 0;
        double speed = seedEndSpeeds[0];
        for (int i = 1; i <= reflections; i++) if (seedStartSpeeds[i] != speed || i < reflections && seedEndSpeeds[i] != speed) return 0;
        double entryPlane = entry.cardinalPlane(0), exitPlane = exit.cardinalPlane(0);
        double a = Math.rint(entryPlane), b = Math.rint(exitPlane);
        if (!(Math.abs(entryPlane - a) <= Math.max(1.0e-9, 8.0 * Math.ulp(a)) && Math.abs(exitPlane - b) <= Math.max(1.0e-9, 8.0 * Math.ulp(b)))) return 0;
        var surface = surfaces.jointPlaneReference(planes[0]);
        var side = surface.normal();
        int sideAxis = cardinalAxis(side.x(), side.y(), side.z());
        sideAxis = sideAxis < 0 ? 0 : 1 << sideAxis;
        if (sideAxis == 0 || sideAxis == axis) return 0;
        var center = surface.center();
        double previous = sideAxis == 1 ? center.x() : sideAxis == 2 ? center.y() : center.z();
        double separation = 0.0;
        for (int i = 1; i < reflections; i++) {
            surface = surfaces.jointPlaneReference(planes[i]);
            if (!WaveInterfaceNormals.parallel(side, surface.normal())) return 0;
            center = surface.center();
            double next = sideAxis == 1 ? center.x() : sideAxis == 2 ? center.y() : center.z();
            separation += Math.abs(next - previous);
            previous = next;
        }
        return impossibleParallelSlabReflection(speed, Math.max(seedStartSpeeds[0], seedEndSpeeds[reflections]), Math.abs(b - a), separation, reflections + 2) ? -1 : 1;
    }

    private int cardinalAxis(int p) {
        return cardinalAxis(planes[p + 3], planes[p + 4], planes[p + 5]);
    }

    private static int cardinalAxis(double x, double y, double z) {
        if (Math.abs(x) == 1.0 && y == 0.0 && z == 0.0) return 0;
        if (x == 0.0 && Math.abs(y) == 1.0 && z == 0.0) return 1;
        if (x == 0.0 && y == 0.0 && Math.abs(z) == 1.0) return 2;
        return -1;
    }

    private double tangentResidualSquared(int p, double x, double y, double z) {
        double u = dot(x, y, z, basis[p], basis[p + 1], basis[p + 2]);
        double v = dot(x, y, z, basis[p + 3], basis[p + 4], basis[p + 5]);
        return u * u + v * v;
    }

    private boolean onUnfoldedPlane(int p, double x, double y, double z, double length) {
        double error = dot(x - (planes[p] - originX), y - (planes[p + 1] - originY), z - (planes[p + 2] - originZ), planes[p + 3], planes[p + 4], planes[p + 5]);
        return Math.abs(error) <= 1e-12 * Math.max(length, Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z))));
    }

    private void prepareUnfolding() {
        if (reducedPath == null) reducedPath = new WaveParallelPathSolver.Path();
        if (reducedCount > 1 && reduced == null) reduced = new WaveMixedPathSolver(implicitEnabled);
        if (frames.length < (count + 1) * 12) {
            frames = new double[(configured.length + 1) * 12];
            unfoldedPlanes = new double[configured.length * 4];
        }
        Arrays.fill(frames, 0, 12, 0.0);
        frames[0] = frames[4] = frames[8] = 1.0;
        if (reducedCount > 1) reduced.begin(reducedCount);
        int j = 0;
        for (int i = 0; i < count; i++) {
            int f = i * 12, next = f + 12, p = i * 6, u = i * 4;
            double x = planes[p] - originX, y = planes[p + 1] - originY, z = planes[p + 2] - originZ;
            double nx = planes[p + 3], ny = planes[p + 4], nz = planes[p + 5];
            double a = transform(f, x, y, z), b = transform(f + 3, x, y, z), c = transform(f + 6, x, y, z);
            a += frames[f + 9];
            b += frames[f + 10];
            c += frames[f + 11];
            double na = transform(f, nx, ny, nz), nb = transform(f + 3, nx, ny, nz), nc = transform(f + 6, nx, ny, nz);
            unfoldedPlanes[u] = na;
            unfoldedPlanes[u + 1] = nb;
            unfoldedPlanes[u + 2] = nc;
            unfoldedPlanes[u + 3] = dot(a, b, c, na, nb, nc);
            System.arraycopy(frames, f, frames, next, 12);
            if (!reflections[i]) {
                if (!(Double.isFinite(a) && Double.isFinite(b) && Double.isFinite(c) && Double.isFinite(na) && Double.isFinite(nb) && Double.isFinite(nc))) {
                    if (reducedCount > 1) reduced.begin(reducedCount);
                    singleInterface = -1;
                    return;
                }
                if (reducedCount > 1) {
                    reduced.setInterface(j, a, b, c, na, nb, nc, false);
                    reduced.setSpeed(j++, speeds[i]);
                } else singleInterface = i;
                continue;
            }
            double distance = 2.0 * dot(x, y, z, nx, ny, nz);
            for (int row = 0; row < 3; row++) {
                int r = row * 3;
                double normal = row == 0 ? na : row == 1 ? nb : nc;
                double twice = 2.0 * normal;
                frames[next + r] -= twice * nx;
                frames[next + r + 1] -= twice * ny;
                frames[next + r + 2] -= twice * nz;
                frames[next + 9 + row] += distance * normal;
            }
        }
        if (reducedCount > 1) reduced.setSpeed(reducedCount, speeds[count]);
    }

    private double transform(int f, double x, double y, double z) {
        return dot(x, y, z, frames[f], frames[f + 1], frames[f + 2]);
    }

    private boolean solveUnfolded(double sx, double sy, double sz, double rx, double ry, double rz, boolean reuse, WaveParallelPathSolver.Path path) {
        double x = sharedSource ? sharedLocalX : sx - originX, y = sharedSource ? sharedLocalY : sy - originY, z = sharedSource ? sharedLocalZ : sz - originZ;
        double ex = rx - originX, ey = ry - originY, ez = rz - originZ;
        int f = count * 12;
        double a = transform(f, ex, ey, ez) + frames[f + 9], b = transform(f + 3, ex, ey, ez) + frames[f + 10], c = transform(f + 6, ex, ey, ez) + frames[f + 11];
        if (reducedCount == 0) {
            if (!WaveParallelPathSolver.solveUniformInto(a - x, b - y, c - z, speeds[0], reducedPath)) return false;
        } else if (reducedCount == 1) {
            if (singleInterface < 0) return false;
            int u = singleInterface * 4;
            double nx = unfoldedPlanes[u], ny = unfoldedPlanes[u + 1], nz = unfoldedPlanes[u + 2];
            double offset = unfoldedPlanes[u + 3] - dot(x, y, z, nx, ny, nz);
            if (!parallelSolver.solveSingleInterfaceInto(x, y, z, a, b, c, nx, ny, nz, offset, speeds[0], speeds[count], reducedPath)) return false;
        } else {
            boolean reducedReuse = reuse && reduced.coherentValid;
            reduced.retainFactor = retainFactor;
            if (!reducedReuse) reduced.factorValid = false;
            if (!reduced.solve(x, y, z, a, b, c, reducedReuse, reducedPath)) {
                reduced.coherentValid = false;
                return false;
            }
            if (!reduced.parallel) reduced.remember(reducedPath, x, y, z, a, b, c, reducedReuse);
        }
        int j = 0;
        double tx = j < reducedCount ? reducedPath.x(j) : a, ty = j < reducedCount ? reducedPath.y(j) : b, tz = j < reducedCount ? reducedPath.z(j) : c;
        double previous = 0.0, distance = 0.0, delay = 0.0, maximum = 0.0;
        double px = x, py = y, pz = z, ax = 0.0, ay = 0.0, az = 0.0;
        for (int i = 0; i <= count; i++) {
            double qx, qy, qz;
            if (i == count) {
                qx = ex;
                qy = ey;
                qz = ez;
            } else {
                double ux, uy, uz;
                if (reflections[i]) {
                    int u = i * 4;
                    double nx = unfoldedPlanes[u], ny = unfoldedPlanes[u + 1], nz = unfoldedPlanes[u + 2];
                    double dx = tx - x, dy = ty - y, dz = tz - z;
                    double fraction = (unfoldedPlanes[u + 3] - dot(x, y, z, nx, ny, nz)) / dot(dx, dy, dz, nx, ny, nz);
                    if (!(fraction > previous && fraction < 1.0)) {
                        if (reducedCount > 1 && (fraction < 0.0 || fraction > 1.0) && certifyUnfoldedOrder(sx - originX, sy - originY, sz - originZ, a, b, c, j, u)) {
                            unfoldedOrderRejected = true;
                            iterations = reduced.iterations;
                            residual = reduced.residual;
                        }
                        return false;
                    }
                    previous = fraction;
                    ux = x + fraction * dx;
                    uy = y + fraction * dy;
                    uz = z + fraction * dz;
                } else {
                    ux = x = tx;
                    uy = y = ty;
                    uz = z = tz;
                    j++;
                    tx = j < reducedCount ? reducedPath.x(j) : a;
                    ty = j < reducedCount ? reducedPath.y(j) : b;
                    tz = j < reducedCount ? reducedPath.z(j) : c;
                    previous = 0.0;
                }
                f = i * 12;
                ux -= frames[f + 9];
                uy -= frames[f + 10];
                uz -= frames[f + 11];
                qx = dot(ux, uy, uz, frames[f], frames[f + 3], frames[f + 6]);
                qy = dot(ux, uy, uz, frames[f + 1], frames[f + 4], frames[f + 7]);
                qz = dot(ux, uy, uz, frames[f + 2], frames[f + 5], frames[f + 8]);
            }
            double dx = qx - px, dy = qy - py, dz = qz - pz;
            double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (!(length > 0.0 && Double.isFinite(length))) return false;
            distance += length;
            delay += reciprocalSpeeds ? length * inverseSpeeds[i] : length / speeds[i];
            double inv = 1.0 / length;
            double bx = dx * inv, by = dy * inv, bz = dz * inv;
            if (i > 0) {
                int p = (i - 1) * 6;
                double nx = planes[p + 3], ny = planes[p + 4], nz = planes[p + 5];
                double incident = dot(ax, ay, az, nx, ny, nz), outgoing = dot(bx, by, bz, nx, ny, nz);
                if (Math.abs(incident) <= 1e-14 || Math.abs(outgoing) <= 1e-14 || ((incident > 0.0) != (outgoing > 0.0)) != reflections[i - 1]) return false;
                double w = normalizedIncident[i - 1], v = normalizedOutgoing[i - 1];
                maximum = Math.max(maximum, tangentResidualSquared(p, w * ax - v * bx, w * ay - v * by, w * az - v * bz));
                if (!onUnfoldedPlane(p, px, py, pz, length)) return false;
                int k = (i - 1) * 3;
                trial[k] = px + originX;
                trial[k + 1] = py + originY;
                trial[k + 2] = pz + originZ;
                if (!(Double.isFinite(trial[k]) && Double.isFinite(trial[k + 1]) && Double.isFinite(trial[k + 2]))) return false;
            }
            px = qx;
            py = qy;
            pz = qz;
            ax = bx;
            ay = by;
            az = bz;
        }
        residual = Math.sqrt(maximum);
        if (!(residual <= TOLERANCE && Double.isFinite(distance) && Double.isFinite(delay))) return false;
        path.setSolved(trial, count, distance, delay);
        iterations = reducedCount > 1 ? reduced.iterations : 0;
        reusedFactorLast = reducedCount > 1 && reduced.reusedFactorLast;
        implicitLast = reducedCount > 1 && reduced.implicitLast;
        return true;
    }

    private boolean certifyUnfoldedOrder(double sx, double sy, double sz, double rx, double ry, double rz, int leg, int reflection) {
        if (count > 16 || reducedPath.count() != reducedCount || !(reduced.residual <= TOLERANCE)) return false;
        double coordinateScale = Math.max(1.0, Math.max(Math.abs(sx), Math.max(Math.abs(sy), Math.abs(sz))));
        coordinateScale = Math.max(coordinateScale, Math.max(Math.abs(rx), Math.max(Math.abs(ry), Math.abs(rz))));
        coordinateScale = Math.max(coordinateScale, Math.max(Math.abs(originX), Math.max(Math.abs(originY), Math.abs(originZ))));
        for (int i = 0; i < count; i++) {
            int p = i * 6, f = (i + 1) * 12;
            coordinateScale = Math.max(coordinateScale, Math.max(Math.abs(planes[p]), Math.max(Math.abs(planes[p + 1]), Math.abs(planes[p + 2]))));
            coordinateScale = Math.max(coordinateScale, Math.max(Math.abs(frames[f + 9]), Math.max(Math.abs(frames[f + 10]), Math.abs(frames[f + 11]))));
            coordinateScale = Math.max(coordinateScale, Math.abs(unfoldedPlanes[i * 4 + 3]));
        }
        double minimumWeight = 1.0, cost = 0.0, shortest = Double.POSITIVE_INFINITY;
        double px = sx, py = sy, pz = sz;
        int index = 0;
        for (int i = 0; i <= reducedCount; i++) {
            double x = i == reducedCount ? rx : reducedPath.x(i), y = i == reducedCount ? ry : reducedPath.y(i), z = i == reducedCount ? rz : reducedPath.z(i);
            coordinateScale = Math.max(coordinateScale, Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z))));
            double dx = x - px, dy = y - py, dz = z - pz, length = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (!(length > 0.0 && Double.isFinite(length))) return false;
            int p = i * 3;
            trial[p] = dx / length;
            trial[p + 1] = dy / length;
            trial[p + 2] = dz / length;
            shortest = Math.min(shortest, length);
            double weight = weights[index];
            minimumWeight = Math.min(minimumWeight, weight);
            cost += weight * length;
            while (index < count && reflections[index]) index++;
            index++;
            px = x;
            py = y;
            pz = z;
        }

        double epsilon = 128.0 * (count + 1) * Math.ulp(coordinateScale);
        if (!(minimumWeight >= 1.0e-4 && shortest > 1024.0 * epsilon && Double.isFinite(cost))) return false;
        double travel = (cost + 4.0 * (count + 1) * epsilon) / minimumWeight;
        double error = 0.0;
        index = 0;
        for (int i = 0; i < count; i++) {
            if (reflections[i]) continue;
            int u = i * 4, p = index * 3;
            double nx = unfoldedPlanes[u], ny = unfoldedPlanes[u + 1], nz = unfoldedPlanes[u + 2];
            double planeError = Math.abs(dot(reducedPath.x(index), reducedPath.y(index), reducedPath.z(index), nx, ny, nz) - unfoldedPlanes[u + 3]);
            if (!(planeError <= epsilon)) return false;
            double gx = weights[i] * trial[p] - weights[i + 1] * trial[p + 3], gy = weights[i] * trial[p + 1] - weights[i + 1] * trial[p + 4], gz = weights[i] * trial[p + 2] - weights[i + 1] * trial[p + 5];
            double normal = dot(gx, gy, gz, nx, ny, nz);
            gx -= normal * nx;
            gy -= normal * ny;
            gz -= normal * nz;
            double tangent = Math.sqrt(gx * gx + gy * gy + gz * gz);
            if (!(tangent <= 1.0e-10)) return false;
            error += tangent;
            index++;
        }

        double budget = 4.0 * travel * (error + (count + 1) * epsilon / shortest) + 16.0 * (count + 1) * epsilon;
        double perpendicular = Math.sqrt(2.0 * travel * budget / minimumWeight);
        if (!(perpendicular < shortest * 0.125)) return false;
        lengths[0] = 0.0;
        index = 0;
        for (int i = 0; i < count; i++) {
            if (reflections[i]) continue;
            int u = i * 4, p = index * 3;
            double cosine = Math.abs(dot(trial[p], trial[p + 1], trial[p + 2], unfoldedPlanes[u], unfoldedPlanes[u + 1], unfoldedPlanes[u + 2]));
            if (!(cosine > 0.125)) return false;
            lengths[index + 1] = (lengths[index] + perpendicular + epsilon) / cosine;
            index++;
        }

        lengths[reducedCount + 1] = 0.0;
        double reverseRadius = 0.0;
        index = reducedCount;
        for (int i = count - 1; i >= 0; i--) {
            if (reflections[i]) continue;
            int u = i * 4, p = index * 3;
            double cosine = Math.abs(dot(trial[p], trial[p + 1], trial[p + 2], unfoldedPlanes[u], unfoldedPlanes[u + 1], unfoldedPlanes[u + 2]));
            if (!(cosine > 0.125)) return false;
            reverseRadius = (reverseRadius + perpendicular + epsilon) / cosine;
            lengths[index] = Math.min(lengths[index], reverseRadius);
            index--;
        }

        double ax = leg == 0 ? sx : reducedPath.x(leg - 1), ay = leg == 0 ? sy : reducedPath.y(leg - 1), az = leg == 0 ? sz : reducedPath.z(leg - 1);
        double bx = leg == reducedCount ? rx : reducedPath.x(leg), by = leg == reducedCount ? ry : reducedPath.y(leg), bz = leg == reducedCount ? rz : reducedPath.z(leg);
        double nx = unfoldedPlanes[reflection], ny = unfoldedPlanes[reflection + 1], nz = unfoldedPlanes[reflection + 2], offset = unfoldedPlanes[reflection + 3];
        double first = dot(ax, ay, az, nx, ny, nz) - offset, second = dot(bx, by, bz, nx, ny, nz) - offset;
        double firstRadius = lengths[leg] + epsilon, secondRadius = lengths[leg + 1] + epsilon;
        return first > firstRadius && second > secondRadius || first < -firstRadius && second < -secondRadius;
    }

    private double predict(double sx, double sy, double sz, double rx, double ry, double rz) {
        if (!motionValid) return 0.0;
        double dx = sx - lastSX, dy = sy - lastSY, dz = sz - lastSZ;
        double ex = rx - lastRX, ey = ry - lastRY, ez = rz - lastRZ;
        double length = dot(motionSX, motionSY, motionSZ, motionSX, motionSY, motionSZ) + dot(motionRX, motionRY, motionRZ, motionRX, motionRY, motionRZ);
        double projection = dot(dx, dy, dz, motionSX, motionSY, motionSZ) + dot(ex, ey, ez, motionRX, motionRY, motionRZ);
        double fraction = projection / length;
        return fraction >= -1.0 && fraction <= 2.0 ? fraction : 0.0;
    }

    private void remember(WaveParallelPathSolver.Path path, double sx, double sy, double sz, double rx, double ry, double rz, boolean reuse) {
        motionValid = reuse;
        motionSX = sx - lastSX;
        motionSY = sy - lastSY;
        motionSZ = sz - lastSZ;
        motionRX = rx - lastRX;
        motionRY = ry - lastRY;
        motionRZ = rz - lastRZ;
        lastSX = sx;
        lastSY = sy;
        lastSZ = sz;
        lastRX = rx;
        lastRY = ry;
        lastRZ = rz;
        for (int i = 0; i < count; i++) {
            int p = i * 3;
            double x = matrixValid ? solvedPoints[p] : path.x(i), y = matrixValid ? solvedPoints[p + 1] : path.y(i), z = matrixValid ? solvedPoints[p + 2] : path.z(i);
            motionPoints[p] = reuse ? x - coherentPoints[p] : 0.0;
            motionPoints[p + 1] = reuse ? y - coherentPoints[p + 1] : 0.0;
            motionPoints[p + 2] = reuse ? z - coherentPoints[p + 2] : 0.0;
            coherentPoints[p] = x;
            coherentPoints[p + 1] = y;
            coherentPoints[p + 2] = z;
        }
        coherentValid = true;
    }

    private boolean seedStraight(double dx, double dy, double dz) {
        double previous = 0.0;
        for (int i = 0; i < count; i++) {
            int p = i * 6;
            double fraction = offsets[i] / dot(dx, dy, dz, planes[p + 3], planes[p + 4], planes[p + 5]);
            if (!(fraction > previous && fraction < 1.0)) return false;
            seed(i, dx * fraction, dy * fraction, dz * fraction);
            previous = fraction;
        }
        return true;
    }

    private void seed(int i, double x, double y, double z) {
        int p = i * 6, q = (i + 1) * 3;
        double a = planes[p + 3], b = planes[p + 4], c = planes[p + 5];
        double shift = offsets[i] - dot(x, y, z, a, b, c);
        points[q] = x + shift * a;
        points[q + 1] = y + shift * b;
        points[q + 2] = z + shift * c;
    }

    private boolean tryCoherentStep(double sx, double sy, double sz, double scale, int end, WaveParallelPathSolver.Path path) {
        factorValid = false;
        double objective = evaluate(points);
        if (!Double.isFinite(objective)) return false;
        if (residual <= TOLERANCE) {
            if (!finish(sx, sy, sz, scale, path)) return false;
            matrixValid = true;
            lastScale = scale;
            return true;
        }

        if (!direction(0.0)) return false;
        if (acceptStep(sx, sy, sz, scale, end, 1.0, objective, path)) {
            if (retainFactor) {
                factorValid = true;
                factorScale = scale;
                factorAge = 0;
            }
            return true;
        }
        return false;
    }

    private boolean tinyMotion(double sx, double sy, double sz, double rx, double ry, double rz, double scale) {
        double dx = sx - lastSX, dy = sy - lastSY, dz = sz - lastSZ;
        double ex = rx - lastRX, ey = ry - lastRY, ez = rz - lastRZ;
        double maximum = Math.max(Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))), Math.max(Math.abs(ex), Math.max(Math.abs(ey), Math.abs(ez))));
        return maximum <= scale * 2.0e-5;
    }

    private boolean tryCachedStep(double sx, double sy, double sz, double scale, int end, WaveParallelPathSolver.Path path) {
        if (!evaluateResidualAndGeometry()) return false;
        if (residual <= TOLERANCE) {
            if (!finishValidated(sx, sy, sz, scale, path)) return false;
            matrixValid = true;
            lastScale = scale;
            factorAge++;
            return true;
        }
        if (!(residual < 1.0e-7)) return false;
        applySavedFactor();
        if (!acceptStep(sx, sy, sz, scale, end, factorScale / scale, Double.NaN, path)) return false;
        factorAge++;
        reusedFactorLast = true;
        return true;
    }

    private boolean acceptStep(double sx, double sy, double sz, double scale, int end, double ratio, double objective, WaveParallelPathSolver.Path path) {
        trial[0] = trial[1] = trial[2] = 0.0;
        trial[end] = points[end];
        trial[end + 1] = points[end + 1];
        trial[end + 2] = points[end + 2];
        for (int i = 0; i < count; i++) {
            int p = i * 6, q = (i + 1) * 3, g = i * 2;
            double u = ratio * step[g], v = ratio * step[g + 1];
            double x = points[q] + basis[p] * u + basis[p + 3] * v;
            double y = points[q + 1] + basis[p + 1] * u + basis[p + 4] * v;
            double z = points[q + 2] + basis[p + 2] * u + basis[p + 5] * v;
            double a = planes[p + 3], b = planes[p + 4], c = planes[p + 5];
            double shift = offsets[i] - dot(x, y, z, a, b, c);
            trial[q] = x + shift * a;
            trial[q + 1] = y + shift * b;
            trial[q + 2] = z + shift * c;
        }
        double[] swap = points;
        points = trial;
        trial = swap;
        if (evaluateResidualAndGeometry()) {
            if (residual <= TOLERANCE && finishValidated(sx, sy, sz, scale, path)) {
                iterations++;
                matrixValid = true;
                lastScale = scale;
                return true;
            }
            if (Double.isFinite(objective)) {
                double next = 0.0;
                for (int i = 0; i <= count; i++) next += weights[i] * lengths[i];
                if (next <= objective + 4.0 * Math.ulp(objective)) {
                    iterations++;
                    return false;
                }
            }
        }

        swap = points;
        points = trial;
        trial = swap;
        return false;
    }

    private boolean iterate(double sx, double sy, double sz, double dx, double dy, double dz, double scale, int end, WaveParallelPathSolver.Path path) {
        factorValid = false;
        double objective = evaluate(points);
        for (int iteration = 0; iteration <= MAX_ITERATIONS; iteration++) {
            if (iteration > 0) iterations++;
            if (!Double.isFinite(objective)) return false;
            if (residual <= TOLERANCE) {
                if (!finish(sx, sy, sz, scale, path)) return false;
                matrixValid = true;
                lastScale = scale;
                factorValid = false;
                return true;
            }
            if (iteration == MAX_ITERATIONS) return false;
            double slope = Double.NaN;
            for (int attempt = 0; attempt < 5; attempt++) {
                double damping = switch (attempt) {
                    case 0 -> 0.0;
                    case 1 -> 1.0e-12;
                    case 2 -> 1.0e-9;
                    case 3 -> 1.0e-6;
                    default -> 1.0e-3;
                };
                if (direction(damping)) {
                    slope = 0.0;
                    for (int i = 0; i < count * 2; i++) slope += gradient[i] * step[i];
                    if (slope < 0.0 && Double.isFinite(slope)) break;
                }
            }
            if (!(slope < 0.0 && Double.isFinite(slope))) return false;
            boolean accepted = false;
            double alpha = 1.0;
            for (int backtrack = 0; backtrack < MAX_BACKTRACKS; backtrack++, alpha *= 0.5) {
                trial[0] = trial[1] = trial[2] = 0.0;
                trial[end] = dx;
                trial[end + 1] = dy;
                trial[end + 2] = dz;
                for (int i = 0; i < count; i++) {
                    int p = i * 6, q = (i + 1) * 3, g = i * 2;
                    double u = alpha * step[g], v = alpha * step[g + 1];
                    double x = points[q] + basis[p] * u + basis[p + 3] * v;
                    double y = points[q + 1] + basis[p + 1] * u + basis[p + 4] * v;
                    double z = points[q + 2] + basis[p + 2] * u + basis[p + 5] * v;
                    double a = planes[p + 3], b = planes[p + 4], c = planes[p + 5];
                    double shift = offsets[i] - dot(x, y, z, a, b, c);
                    trial[q] = x + shift * a;
                    trial[q + 1] = y + shift * b;
                    trial[q + 2] = z + shift * c;
                }
                double value = backtrack == 0 ? evaluate(trial) : evaluateObjective(trial);
                if (Double.isFinite(value) && value <= objective + Math.min(0.0, alpha * slope * 1.0e-4) + 4.0 * Math.ulp(objective)) {
                    if (backtrack != 0) evaluate(trial);
                    double[] swap = points;
                    points = trial;
                    trial = swap;
                    objective = value;
                    accepted = true;
                    break;
                }
            }
            if (!accepted) {
                evaluate(trial);
                return false;
            }
        }
        return false;
    }

    private double evaluateObjective(double[] coordinates) {
        double value = 0.0;
        for (int i = 0; i <= count; i++) {
            int p = i * 3;
            double x = coordinates[p + 3] - coordinates[p], y = coordinates[p + 4] - coordinates[p + 1], z = coordinates[p + 5] - coordinates[p + 2];
            double length = Math.sqrt(x * x + y * y + z * z);
            if (!(length > 0.0 && Double.isFinite(length))) return Double.NaN;
            value += weights[i] * length;
        }
        return value;
    }

    private double evaluate(double[] coordinates) {
        if (count == 2) return evaluateTwo(coordinates);
        double x = coordinates[3] - coordinates[0], y = coordinates[4] - coordinates[1], z = coordinates[5] - coordinates[2];
        double length = Math.sqrt(x * x + y * y + z * z);
        if (!(length > 0.0 && Double.isFinite(length))) return Double.NaN;
        lengths[0] = length;
        double w = weights[0], inverseLength = 1.0 / length, h = w * inverseLength;
        double value = w * length;
        x *= inverseLength;
        y *= inverseLength;
        z *= inverseLength;
        double u = dot(x, y, z, basis[0], basis[1], basis[2]);
        double v = dot(x, y, z, basis[3], basis[4], basis[5]);
        double maximum = 0.0;
        for (int i = 0; i < count; i++) {
            int p = (i + 1) * 3, b = i * 6, g = i * 2, d = i * 3;
            x = coordinates[p + 3] - coordinates[p];
            y = coordinates[p + 4] - coordinates[p + 1];
            z = coordinates[p + 5] - coordinates[p + 2];
            length = Math.sqrt(x * x + y * y + z * z);
            if (!(length > 0.0 && Double.isFinite(length))) return Double.NaN;
            lengths[i + 1] = length;
            double nextWeight = weights[i + 1];
            inverseLength = 1.0 / length;
            double nextH = nextWeight * inverseLength;
            value += nextWeight * length;
            x *= inverseLength;
            y *= inverseLength;
            z *= inverseLength;
            double lu = dot(x, y, z, basis[b], basis[b + 1], basis[b + 2]);
            double lv = dot(x, y, z, basis[b + 3], basis[b + 4], basis[b + 5]);
            double gu = w * u - nextWeight * lu, gv = w * v - nextWeight * lv;
            gradient[g] = gu;
            gradient[g + 1] = gv;
            diagonal[d] = h * (1.0 - u * u) + nextH * (1.0 - lu * lu);
            diagonal[d + 1] = -h * u * v - nextH * lu * lv;
            diagonal[d + 2] = h * (1.0 - v * v) + nextH * (1.0 - lv * lv);
            double scale = residualScales[i];
            double a = gu * scale, c = gv * scale;
            maximum = Math.max(maximum, a * a + c * c);
            if (i + 1 < count) {
                u = dot(x, y, z, basis[b + 6], basis[b + 7], basis[b + 8]);
                v = dot(x, y, z, basis[b + 9], basis[b + 10], basis[b + 11]);
                int k = i * 4;
                coupling[k] = nextH * (lu * u - basisCoupling[k]);
                coupling[k + 1] = nextH * (lu * v - basisCoupling[k + 1]);
                coupling[k + 2] = nextH * (lv * u - basisCoupling[k + 2]);
                coupling[k + 3] = nextH * (lv * v - basisCoupling[k + 3]);
            }
            h = nextH;
            w = nextWeight;
        }
        residual = Math.sqrt(maximum);
        return value;
    }

    private double evaluateTwo(double[] q) {
        double ax = q[3] - q[0], ay = q[4] - q[1], az = q[5] - q[2];
        double bx = q[6] - q[3], by = q[7] - q[4], bz = q[8] - q[5];
        double cx = q[9] - q[6], cy = q[10] - q[7], cz = q[11] - q[8];
        double l0 = Math.sqrt(ax * ax + ay * ay + az * az), l1 = Math.sqrt(bx * bx + by * by + bz * bz), l2 = Math.sqrt(cx * cx + cy * cy + cz * cz);
        if (!(l0 > 0.0 && l1 > 0.0 && l2 > 0.0 && Double.isFinite(l0) && Double.isFinite(l1) && Double.isFinite(l2))) return Double.NaN;
        lengths[0] = l0;
        lengths[1] = l1;
        lengths[2] = l2;
        double w0 = weights[0], w1 = weights[1], w2 = weights[2];
        double inv0 = 1.0 / l0, inv1 = 1.0 / l1, inv2 = 1.0 / l2;
        double h0 = w0 * inv0, h1 = w1 * inv1, h2 = w2 * inv2;
        ax *= inv0;
        ay *= inv0;
        az *= inv0;
        bx *= inv1;
        by *= inv1;
        bz *= inv1;
        cx *= inv2;
        cy *= inv2;
        cz *= inv2;
        double u0 = dot(ax, ay, az, basis[0], basis[1], basis[2]), v0 = dot(ax, ay, az, basis[3], basis[4], basis[5]);
        double u1 = dot(bx, by, bz, basis[0], basis[1], basis[2]), v1 = dot(bx, by, bz, basis[3], basis[4], basis[5]);
        double u2 = dot(bx, by, bz, basis[6], basis[7], basis[8]), v2 = dot(bx, by, bz, basis[9], basis[10], basis[11]);
        double u3 = dot(cx, cy, cz, basis[6], basis[7], basis[8]), v3 = dot(cx, cy, cz, basis[9], basis[10], basis[11]);
        double gu = w0 * u0 - w1 * u1, gv = w0 * v0 - w1 * v1;
        double hu = w1 * u2 - w2 * u3, hv = w1 * v2 - w2 * v3;
        gradient[0] = gu;
        gradient[1] = gv;
        gradient[2] = hu;
        gradient[3] = hv;
        double a = gu * residualScales[0], b = gv * residualScales[0], c = hu * residualScales[1], d = hv * residualScales[1];
        residual = Math.sqrt(Math.max(a * a + b * b, c * c + d * d));
        diagonal[0] = h0 * (1.0 - u0 * u0) + h1 * (1.0 - u1 * u1);
        diagonal[1] = -h0 * u0 * v0 - h1 * u1 * v1;
        diagonal[2] = h0 * (1.0 - v0 * v0) + h1 * (1.0 - v1 * v1);
        diagonal[3] = h1 * (1.0 - u2 * u2) + h2 * (1.0 - u3 * u3);
        diagonal[4] = -h1 * u2 * v2 - h2 * u3 * v3;
        diagonal[5] = h1 * (1.0 - v2 * v2) + h2 * (1.0 - v3 * v3);
        coupling[0] = h1 * (u1 * u2 - basisCoupling[0]);
        coupling[1] = h1 * (u1 * v2 - basisCoupling[1]);
        coupling[2] = h1 * (v1 * u2 - basisCoupling[2]);
        coupling[3] = h1 * (v1 * v2 - basisCoupling[3]);
        return w0 * l0 + w1 * l1 + w2 * l2;
    }

    private boolean direction(double damping) {
        if (count == 2) return directionTwo(damping);
        for (int i = 0; i < count; i++) {
            int d = i * 3, g = i * 2;
            double a = diagonal[d], b = diagonal[d + 1], c = diagonal[d + 2];
            double regularizer = damping * Math.max(a, c);
            a += regularizer;
            c += regularizer;
            double x = -gradient[g], y = -gradient[g + 1];
            if (i > 0) {
                int k = (i - 1) * 4;
                double e = coupling[k], f = coupling[k + 1], h = coupling[k + 2], j = coupling[k + 3];
                double ia = inverse[d - 3], ib = inverse[d - 2], ic = inverse[d - 1];
                double ae = ia * e + ib * h, ah = ib * e + ic * h;
                double af = ia * f + ib * j, aj = ib * f + ic * j;
                a -= e * ae + h * ah;
                b -= e * af + h * aj;
                c -= f * af + j * aj;
                x -= e * step[g - 2] + h * step[g - 1];
                y -= f * step[g - 2] + j * step[g - 1];
            }
            double det = a * c - b * b;
            if (!(a > 0.0 && c > 0.0 && det > 0.0 && Double.isFinite(det))) return false;
            double inv = 1.0 / det;
            double ia = Double.isFinite(inv) ? c * inv : c / det;
            double ib = Double.isFinite(inv) ? -b * inv : -b / det;
            double ic = Double.isFinite(inv) ? a * inv : a / det;
            inverse[d] = ia;
            inverse[d + 1] = ib;
            inverse[d + 2] = ic;
            step[g] = ia * x + ib * y;
            step[g + 1] = ib * x + ic * y;
        }
        for (int i = count - 2; i >= 0; i--) {
            int k = i * 4, d = i * 3, g = i * 2;
            double x = coupling[k] * step[g + 2] + coupling[k + 1] * step[g + 3];
            double y = coupling[k + 2] * step[g + 2] + coupling[k + 3] * step[g + 3];
            step[g] -= inverse[d] * x + inverse[d + 1] * y;
            step[g + 1] -= inverse[d + 1] * x + inverse[d + 2] * y;
        }
        return true;
    }

    private boolean directionTwo(double damping) {
        double a = diagonal[0], b = diagonal[1], c = diagonal[2];
        double regularizer = damping * Math.max(a, c);
        a += regularizer;
        c += regularizer;
        double det = a * c - b * b;
        if (!(a > 0.0 && c > 0.0 && det > 0.0 && Double.isFinite(det))) return false;
        double reciprocal = 1.0 / det;
        double ia = Double.isFinite(reciprocal) ? c * reciprocal : c / det;
        double ib = Double.isFinite(reciprocal) ? -b * reciprocal : -b / det;
        double ic = Double.isFinite(reciprocal) ? a * reciprocal : a / det;
        double e = coupling[0], f = coupling[1], h = coupling[2], j = coupling[3];
        double ae = ia * e + ib * h, ah = ib * e + ic * h;
        double af = ia * f + ib * j, aj = ib * f + ic * j;
        a = diagonal[3];
        b = diagonal[4];
        c = diagonal[5];
        regularizer = damping * Math.max(a, c);
        a += regularizer - e * ae - h * ah;
        b -= e * af + h * aj;
        c += regularizer - f * af - j * aj;
        det = a * c - b * b;
        if (!(a > 0.0 && c > 0.0 && det > 0.0 && Double.isFinite(det))) return false;
        reciprocal = 1.0 / det;
        double ja = Double.isFinite(reciprocal) ? c * reciprocal : c / det;
        double jb = Double.isFinite(reciprocal) ? -b * reciprocal : -b / det;
        double jc = Double.isFinite(reciprocal) ? a * reciprocal : a / det;
        inverse[0] = ia;
        inverse[1] = ib;
        inverse[2] = ic;
        inverse[3] = ja;
        inverse[4] = jb;
        inverse[5] = jc;
        double x = -gradient[0], y = -gradient[1];
        double u = ia * x + ib * y, v = ib * x + ic * y;
        x = -gradient[2] - e * u - h * v;
        y = -gradient[3] - f * u - j * v;
        double m = ja * x + jb * y, n = jb * x + jc * y;
        step[0] = u - ae * m - af * n;
        step[1] = v - ah * m - aj * n;
        step[2] = m;
        step[3] = n;
        return true;
    }

    private void saveFactor(double scale) {
        factorValid = false;
        if (!direction(0.0)) return;
        int end = (count + 1) * 3;
        double firstInv = 1.0 / lengths[0], lastInv = 1.0 / lengths[count];
        firstX = (points[3] - points[0]) * firstInv;
        firstY = (points[4] - points[1]) * firstInv;
        firstZ = (points[5] - points[2]) * firstInv;
        lastX = (points[end] - points[end - 3]) * lastInv;
        lastY = (points[end + 1] - points[end - 2]) * lastInv;
        lastZ = (points[end + 2] - points[end - 1]) * lastInv;
        firstH = weights[0] * firstInv;
        lastH = weights[count] * lastInv;
        factorScale = scale;
        factorValid = true;
        factorAge = 0;
    }

    private void applySavedFactor() {
        if (count == 2) {
            double a = inverse[0], b = inverse[1], c = inverse[2];
            double e = coupling[0], f = coupling[1], h = coupling[2], j = coupling[3];
            double x = -gradient[0], y = -gradient[1];
            double u = a * x + b * y, v = b * x + c * y;
            x = -gradient[2] - e * u - h * v;
            y = -gradient[3] - f * u - j * v;
            double m = inverse[3] * x + inverse[4] * y, n = inverse[4] * x + inverse[5] * y;
            x = e * m + f * n;
            y = h * m + j * n;
            step[0] = u - a * x - b * y;
            step[1] = v - b * x - c * y;
            step[2] = m;
            step[3] = n;
            return;
        }
        for (int i = 0; i < count; i++) {
            int d = i * 3, g = i * 2;
            double x = -gradient[g], y = -gradient[g + 1];
            if (i > 0) {
                int k = (i - 1) * 4;
                x -= coupling[k] * step[g - 2] + coupling[k + 2] * step[g - 1];
                y -= coupling[k + 1] * step[g - 2] + coupling[k + 3] * step[g - 1];
            }
            step[g] = inverse[d] * x + inverse[d + 1] * y;
            step[g + 1] = inverse[d + 1] * x + inverse[d + 2] * y;
        }
        for (int i = count - 2; i >= 0; i--) {
            int k = i * 4, d = i * 3, g = i * 2;
            double x = coupling[k] * step[g + 2] + coupling[k + 1] * step[g + 3];
            double y = coupling[k + 2] * step[g + 2] + coupling[k + 3] * step[g + 3];
            step[g] -= inverse[d] * x + inverse[d + 1] * y;
            step[g + 1] -= inverse[d + 1] * x + inverse[d + 2] * y;
        }
    }

    private void endpointDerivative(int i, double dx, double dy, double dz, double nx, double ny, double nz, double h) {
        double projection = dot(dx, dy, dz, nx, ny, nz);
        dx = h * (dx - projection * nx);
        dy = h * (dy - projection * ny);
        dz = h * (dz - projection * nz);
        int b = i * 6, g = i * 2;
        gradient[g] -= dot(dx, dy, dz, basis[b], basis[b + 1], basis[b + 2]);
        gradient[g + 1] -= dot(dx, dy, dz, basis[b + 3], basis[b + 4], basis[b + 5]);
    }

    private boolean needsImplicit(double sx, double sy, double sz, double rx, double ry, double rz) {
        double dx = sx - lastSX, dy = sy - lastSY, dz = sz - lastSZ;
        double ex = rx - lastRX, ey = ry - lastRY, ez = rz - lastRZ;
        double length = dot(dx, dy, dz, dx, dy, dz) + dot(ex, ey, ez, ex, ey, ez);
        if (!(length > 0.0 && length <= lastScale * lastScale * 1e-4)) return false;
        if (!motionValid) return true;
        double previous = dot(motionSX, motionSY, motionSZ, motionSX, motionSY, motionSZ) + dot(motionRX, motionRY, motionRZ, motionRX, motionRY, motionRZ);
        if (!(previous > 0.0 && length >= previous * 0.25 && length <= previous * 4.0)) return false;
        double projection = dot(dx, dy, dz, motionSX, motionSY, motionSZ) + dot(ex, ey, ez, motionRX, motionRY, motionRZ);
        return projection * projection < 0.999 * length * previous;
    }

    private boolean implicitPredict(double sx, double sy, double sz, double rx, double ry, double rz, double scale) {
        double dx = sx - lastSX, dy = sy - lastSY, dz = sz - lastSZ;
        double ex = rx - lastRX, ey = ry - lastRY, ez = rz - lastRZ;
        double maximum = Math.max(Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))), Math.max(Math.abs(ex), Math.max(Math.abs(ey), Math.abs(ez))));
        if (!(maximum <= scale * 0.01)) return false;
        Arrays.fill(gradient, 0, count * 2, 0.0);
        endpointDerivative(0, dx, dy, dz, firstX, firstY, firstZ, firstH);
        endpointDerivative(count - 1, ex, ey, ez, lastX, lastY, lastZ, lastH);
        applySavedFactor();
        double inv = 1.0 / scale;
        for (int i = 0; i < count; i++) {
            int q = i * 3, b = i * 6, g = i * 2;
            double u = step[g], v = step[g + 1];
            seed(i, (coherentPoints[q] - sx + basis[b] * u + basis[b + 3] * v) * inv, (coherentPoints[q + 1] - sy + basis[b + 1] * u + basis[b + 4] * v) * inv, (coherentPoints[q + 2] - sz + basis[b + 2] * u + basis[b + 5] * v) * inv);
        }
        return true;
    }

    private boolean correctWithSavedFactor(double sx, double sy, double sz, double scale, WaveParallelPathSolver.Path path) {
        double previous = Double.POSITIVE_INFINITY;
        for (int iteration = 0; iteration < 3; iteration++) {
            if (!evaluateResidualAndGeometry()) return false;
            if (residual <= TOLERANCE) {
                if (!finishValidated(sx, sy, sz, scale, path)) return false;
                matrixValid = true;
                lastScale = scale;
                factorAge++;
                return true;
            }
            if (!(residual < previous) || iteration == 2) return false;
            previous = residual;
            applySavedFactor();
            double ratio = factorScale / scale;
            for (int i = 0; i < count; i++) {
                int q = (i + 1) * 3, b = i * 6, g = i * 2;
                double u = step[g] * ratio, v = step[g + 1] * ratio;
                seed(i, points[q] + basis[b] * u + basis[b + 3] * v, points[q + 1] + basis[b + 1] * u + basis[b + 4] * v, points[q + 2] + basis[b + 2] * u + basis[b + 5] * v);
            }
            iterations++;
        }
        return false;
    }

    private boolean evaluateResidualAndGeometry() {
        double ax = 0.0, ay = 0.0, az = 0.0, maximum = 0.0;
        for (int i = 0; i <= count; i++) {
            int q = i * 3;
            double x = points[q + 3] - points[q], y = points[q + 4] - points[q + 1], z = points[q + 5] - points[q + 2];
            double length = Math.sqrt(x * x + y * y + z * z);
            if (!(length > 0.0 && Double.isFinite(length))) return false;
            lengths[i] = length;
            double w = weights[i] / length;
            x *= w;
            y *= w;
            z *= w;
            if (i > 0) {
                int b = (i - 1) * 6, g = (i - 1) * 2;
                double nx = planes[b + 3], ny = planes[b + 4], nz = planes[b + 5];
                double incident = side(q - 3, nx, ny, nz, offsets[i - 1]), outgoing = side(q + 3, nx, ny, nz, offsets[i - 1]);
                if (incident == 0.0 || outgoing == 0.0 || ((incident > 0.0) == (outgoing > 0.0)) != reflections[i - 1]) return false;
                double u = dot(ax - x, ay - y, az - z, basis[b], basis[b + 1], basis[b + 2]);
                double v = dot(ax - x, ay - y, az - z, basis[b + 3], basis[b + 4], basis[b + 5]);
                gradient[g] = u;
                gradient[g + 1] = v;
                u *= residualScales[i - 1];
                v *= residualScales[i - 1];
                maximum = Math.max(maximum, u * u + v * v);
            }
            ax = x;
            ay = y;
            az = z;
        }
        residual = Math.sqrt(maximum);
        return Double.isFinite(residual);
    }

    private boolean finish(double sx, double sy, double sz, double scale, WaveParallelPathSolver.Path path) {
        return finish(sx, sy, sz, scale, path, false);
    }

    private boolean finishValidated(double sx, double sy, double sz, double scale, WaveParallelPathSolver.Path path) {
        return finish(sx, sy, sz, scale, path, true);
    }

    private boolean finish(double sx, double sy, double sz, double scale, WaveParallelPathSolver.Path path, boolean geometryValidated) {
        double distance = 0.0, delay = 0.0;
        for (int i = 0; i <= count; i++) {
            int p = i * 3;
            double length = lengths[i] * scale;
            if (!(length > 0.0 && Double.isFinite(length))) return false;
            distance += length;
            delay += reciprocalSpeeds ? length * inverseSpeeds[i] : length / speeds[i];
            if (i < count) {
                if (hasEdges && edgeLengths[i] > 0.0) {
                    int b = i * 6;
                    double x = points[p + 3] * scale - (planes[b] - sx), y = points[p + 4] * scale - (planes[b + 1] - sy), z = points[p + 5] * scale - (planes[b + 2] - sz);
                    double u = dot(x, y, z, basis[b], basis[b + 1], basis[b + 2]);
                    if (!(u > 0.0 && u < edgeLengths[i])) return false;
                } else if (!geometryValidated) {
                    int b = i * 6;
                    double nx = planes[b + 3], ny = planes[b + 4], nz = planes[b + 5];
                    double incident = side(p, nx, ny, nz, offsets[i]);
                    double outgoing = side(p + 6, nx, ny, nz, offsets[i]);
                    if (incident == 0.0 || outgoing == 0.0 || ((incident > 0.0) == (outgoing > 0.0)) != reflections[i]) return false;
                }
                solvedPoints[p] = Math.fma(points[p + 3], scale, sx);
                solvedPoints[p + 1] = Math.fma(points[p + 4], scale, sy);
                solvedPoints[p + 2] = Math.fma(points[p + 5], scale, sz);
                if (!(Double.isFinite(solvedPoints[p]) && Double.isFinite(solvedPoints[p + 1]) && Double.isFinite(solvedPoints[p + 2]))) return false;
            }
        }
        if (!(Double.isFinite(distance) && Double.isFinite(delay))) return false;
        path.setSolved(solvedPoints, count, distance, delay);
        return true;
    }

    private double side(int p, double nx, double ny, double nz, double offset) {
        double x = points[p] * nx, y = points[p + 1] * ny, z = points[p + 2] * nz;
        double value = x + y + z - offset;
        double magnitude = Math.abs(x) + Math.abs(y) + Math.abs(z) + Math.abs(offset);
        double absolute = Math.abs(value);
        if (magnitude >= Double.MIN_NORMAL && absolute > magnitude * 0x1.0p-49) return value;
        return absolute > 8.0 * Math.ulp(magnitude) ? value : 0.0;
    }

    private void prepareCoupling(int index) {
        int b = index * 6, c = index * 4;
        basisCoupling[c] = basisDot(b, b + 6);
        basisCoupling[c + 1] = basisDot(b, b + 9);
        basisCoupling[c + 2] = basisDot(b + 3, b + 6);
        basisCoupling[c + 3] = basisDot(b + 3, b + 9);
    }

    private double basisDot(int a, int b) {
        return dot(basis[a], basis[a + 1], basis[a + 2], basis[b], basis[b + 1], basis[b + 2]);
    }

    private static double dot(double x, double y, double z, double a, double b, double c) {
        return x * a + y * b + z * c;
    }
}
