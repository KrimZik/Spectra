package com.krimzik.spectra.math;

import java.util.Arrays;

final class WaveReceiverBatchMath {
    static final int LANES = 16;
    private int count;
    private final double[] sideMargin = new double[LANES], sideBound = new double[LANES], sideIncident = new double[LANES], sideOutgoing = new double[LANES], sideCrossing = new double[LANES];
    private final int capacity;
    private final double[][] points, unit, lengths, gradient, diagonal, coupling, inverse, step, projections, curvature;
    private final double[] fractions = new double[LANES], distance = new double[LANES], delay = new double[LANES], maximum = new double[LANES], residualX = new double[LANES], residualY = new double[LANES], residualZ = new double[LANES];

    WaveReceiverBatchMath(int count) {
        capacity = count;
        this.count = count;
        points = new double[(count + 2) * 3][LANES];
        unit = new double[(count + 1) * 3][LANES];
        lengths = new double[count + 1][LANES];
        curvature = new double[count + 1][LANES];
        projections = new double[count * 4][LANES];
        gradient = new double[count * 2][LANES];
        diagonal = new double[count * 3][LANES];
        coupling = new double[(count - 1) * 4][LANES];
        inverse = new double[count * 3][LANES];
        step = new double[count * 2][LANES];
    }

    int capacity() { return capacity; }

    void count(int count) { this.count = count; }

    void prepare(double sx, double sy, double sz, double[] x, double[] y, double[] z, double[] axis, double start, double span, int from, int to, double[] coefficients, double[] knots, int order, double[] planes, double[] offsets, int[] axes, double[] inverseNormals) {
        int size = to - from, width = count * 2, end = count * 3 + 3;
        for (int i = 0; i < LANES; i++) {
            double t = i < size ? (axis[from + i] - start) / span : Double.NaN;
            fractions[i] = t >= 0.0 && t <= 1.0 ? t : Double.NaN;
            points[end][i] = i < size ? x[from + i] - sx : Double.NaN;
            points[end + 1][i] = i < size ? y[from + i] - sy : Double.NaN;
            points[end + 2][i] = i < size ? z[from + i] - sz : Double.NaN;
        }
        for (int j = 0; j < count; j++) {
            int p = j * 3, n = j * 6 + 3;
            int k = axes[j];
            int u = (k + 1) % 3, v = (k + 2) % 3;
            interpolateCoordinate(points[p + u + 3], j * 2, width, coefficients, knots, order);
            interpolateCoordinate(points[p + v + 3], j * 2 + 1, width, coefficients, knots, order);
            reconstruct(points[p + k + 3], points[p + u + 3], points[p + v + 3], planes[n + u], planes[n + v], inverseNormals[j], offsets[j]);
        }
    }

    private void interpolateCoordinate(double[] output, int i, int width, double[] coefficients, double[] knots, int order) {
        if (order == 4) interpolate(output, fractions, coefficients[i], coefficients[width + i], coefficients[2 * width + i], coefficients[3 * width + i], knots[1], knots[2]);
        else if (order == 5) interpolateFive(output, fractions, coefficients[i], coefficients[width + i], coefficients[2 * width + i], coefficients[3 * width + i], coefficients[4 * width + i], knots[1], knots[2], knots[3]);
        else interpolateSix(output, fractions, coefficients[i], coefficients[width + i], coefficients[2 * width + i], coefficients[3 * width + i], coefficients[4 * width + i], coefficients[5 * width + i], knots[1], knots[2], knots[3], knots[4]);
    }

    private static void reconstruct(double[] x, double[] y, double[] z, double ny, double nz, double inverse, double offset) {
        for (int i = 0; i < LANES; i++) x[i] = (offset - (y[i] * ny + z[i] * nz)) * inverse;
    }

    private static void interpolate(double[] output, double[] t, double a, double b, double c, double d, double knot, double nextKnot) {
        for (int i = 0; i < LANES; i++) output[i] = a + t[i] * (b + (t[i] - knot) * (c + (t[i] - nextKnot) * d));
    }

    private static void interpolateFive(double[] output, double[] t, double a, double b, double c, double d, double e, double k1, double k2, double k3) {
        for (int i = 0; i < LANES; i++) output[i] = a + t[i] * (b + (t[i] - k1) * (c + (t[i] - k2) * (d + (t[i] - k3) * e)));
    }

    private static void interpolateSix(double[] output, double[] t, double a, double b, double c, double d, double e, double f, double k1, double k2, double k3, double k4) {
        for (int i = 0; i < LANES; i++) output[i] = a + t[i] * (b + (t[i] - k1) * (c + (t[i] - k2) * (d + (t[i] - k3) * (e + (t[i] - k4) * f))));
    }

    private void project(double[] planes, double[] offsets) {
        for (int i = 0; i < count; i++) {
            int p = (i + 1) * 3, n = i * 6 + 3;
            project(points[p], points[p + 1], points[p + 2], planes[n], planes[n + 1], planes[n + 2], offsets[i]);
        }
    }

    private static void project(double[] x, double[] y, double[] z, double nx, double ny, double nz, double offset) {
        for (int i = 0; i < LANES; i++) {
            double a = x[i], b = y[i], c = z[i];
            double shift = offset - (a * nx + b * ny + c * nz);
            x[i] = a + shift * nx;
            y[i] = b + shift * ny;
            z[i] = c + shift * nz;
        }
    }

    void segments(double[] speeds, double[] inverseSpeeds, boolean reciprocalSpeeds) {
        Arrays.fill(distance, 0.0);
        Arrays.fill(delay, 0.0);
        for (int j = 0; j <= count; j++) {
            int p = j * 3;
            segment(points[p], points[p + 1], points[p + 2], points[p + 3], points[p + 4], points[p + 5], lengths[j], unit[p], unit[p + 1], unit[p + 2]);
            if (reciprocalSpeeds) accumulate(lengths[j], distance, delay, inverseSpeeds[j]);
            else accumulateDivision(lengths[j], distance, delay, speeds[j]);
        }
    }

    private static void accumulate(double[] lengths, double[] distance, double[] delay, double inverse) {
        for (int i = 0; i < LANES; i++) {
            distance[i] += lengths[i];
            delay[i] += lengths[i] * inverse;
        }
    }

    private static void accumulateDivision(double[] lengths, double[] distance, double[] delay, double speed) {
        for (int i = 0; i < LANES; i++) {
            distance[i] += lengths[i];
            delay[i] += lengths[i] / speed;
        }
    }

    private static void segment(double[] ax, double[] ay, double[] az, double[] bx, double[] by, double[] bz, double[] length, double[] ux, double[] uy, double[] uz) {
        for (int i = 0; i < LANES; i++) {
            double x = bx[i] - ax[i], y = by[i] - ay[i], z = bz[i] - az[i];
            double l = Math.sqrt(x * x + y * y + z * z);
            length[i] = l;
            double inv = 1.0 / l;
            ux[i] = x * inv;
            uy[i] = y * inv;
            uz[i] = z * inv;
        }
    }

    void correct(double[] planes, double[] offsets, double[] basis, double[] weights, double[] basisCoupling, double[] speeds, double[] inverseSpeeds, boolean reciprocalSpeeds) {
        for (int j = 0; j <= count; j++) curvature(curvature[j], lengths[j], weights[j]);
        for (int j = 0; j < count; j++) {
            int p = j * 3, b = j * 6, g = j * 2, k = j * 4;
            tangents(unit[p], unit[p + 1], unit[p + 2], projections[k], projections[k + 1], basis[b], basis[b + 1], basis[b + 2], basis[b + 3], basis[b + 4], basis[b + 5]);
            tangents(unit[p + 3], unit[p + 4], unit[p + 5], projections[k + 2], projections[k + 3], basis[b], basis[b + 1], basis[b + 2], basis[b + 3], basis[b + 4], basis[b + 5]);
            derivatives(projections[k], projections[k + 1], projections[k + 2], projections[k + 3], gradient[g], gradient[g + 1], weights[j], weights[j + 1]);
            hessian(projections[k], projections[k + 1], projections[k + 2], projections[k + 3], curvature[j], curvature[j + 1], diagonal[p], diagonal[p + 1], diagonal[p + 2]);
            if (j > 0) coupling(projections[k - 2], projections[k - 1], projections[k], projections[k + 1], curvature[j], coupling[k - 4], coupling[k - 3], coupling[k - 2], coupling[k - 1], basisCoupling[k - 4], basisCoupling[k - 3], basisCoupling[k - 2], basisCoupling[k - 1]);
        }
        if (count == 2) directionTwo(diagonal[0], diagonal[1], diagonal[2], diagonal[3], diagonal[4], diagonal[5], coupling[0], coupling[1], coupling[2], coupling[3], gradient[0], gradient[1], gradient[2], gradient[3], step[0], step[1], step[2], step[3]);
        else {
            invert(diagonal[0], diagonal[1], diagonal[2], inverse[0], inverse[1], inverse[2]);
            multiply(inverse[0], inverse[1], inverse[2], gradient[0], gradient[1], step[0], step[1]);
            for (int j = 1; j < count; j++) {
                int p = j * 3, k = (j - 1) * 4, g = j * 2;
                eliminate(diagonal[p], diagonal[p + 1], diagonal[p + 2], coupling[k], coupling[k + 1], coupling[k + 2], coupling[k + 3], inverse[p - 3], inverse[p - 2], inverse[p - 1], gradient[g], gradient[g + 1], step[g - 2], step[g - 1], inverse[p], inverse[p + 1], inverse[p + 2], step[g], step[g + 1]);
            }
            for (int j = count - 2; j >= 0; j--) {
                int p = j * 3, k = j * 4, g = j * 2;
                substitute(inverse[p], inverse[p + 1], inverse[p + 2], coupling[k], coupling[k + 1], coupling[k + 2], coupling[k + 3], step[g], step[g + 1], step[g + 2], step[g + 3]);
            }
        }
        for (int j = 0; j < count; j++) {
            int p = (j + 1) * 3, b = j * 6, g = j * 2;
            advance(points[p], points[p + 1], points[p + 2], step[g], step[g + 1], basis[b], basis[b + 1], basis[b + 2], basis[b + 3], basis[b + 4], basis[b + 5]);
        }
        project(planes, offsets);
        segments(speeds, inverseSpeeds, reciprocalSpeeds);
    }

    private static void curvature(double[] output, double[] length, double weight) {
        for (int i = 0; i < LANES; i++) output[i] = weight / length[i];
    }

    private static void tangents(double[] x, double[] y, double[] z, double[] a, double[] b, double ux, double uy, double uz, double vx, double vy, double vz) {
        for (int i = 0; i < LANES; i++) {
            a[i] = x[i] * ux + y[i] * uy + z[i] * uz;
            b[i] = x[i] * vx + y[i] * vy + z[i] * vz;
        }
    }

    private static void derivatives(double[] a, double[] b, double[] c, double[] d, double[] gu, double[] gv, double w0, double w1) {
        for (int i = 0; i < LANES; i++) {
            gu[i] = w0 * a[i] - w1 * c[i];
            gv[i] = w0 * b[i] - w1 * d[i];
        }
    }

    private static void hessian(double[] a, double[] b, double[] c, double[] d, double[] h0, double[] h1, double[] aa, double[] ab, double[] bb) {
        for (int i = 0; i < LANES; i++) {
            aa[i] = h0[i] * (1.0 - a[i] * a[i]) + h1[i] * (1.0 - c[i] * c[i]);
            ab[i] = -h0[i] * a[i] * b[i] - h1[i] * c[i] * d[i];
            bb[i] = h0[i] * (1.0 - b[i] * b[i]) + h1[i] * (1.0 - d[i] * d[i]);
        }
    }

    private static void coupling(double[] a, double[] b, double[] c, double[] d, double[] h, double[] aa, double[] ab, double[] ba, double[] bb, double ca, double cb, double cc, double cd) {
        for (int i = 0; i < LANES; i++) {
            aa[i] = h[i] * (a[i] * c[i] - ca);
            ab[i] = h[i] * (a[i] * d[i] - cb);
            ba[i] = h[i] * (b[i] * c[i] - cc);
            bb[i] = h[i] * (b[i] * d[i] - cd);
        }
    }

    private static void directionTwo(double[] d0, double[] d1, double[] d2, double[] d3, double[] d4, double[] d5, double[] c0, double[] c1, double[] c2, double[] c3, double[] g0, double[] g1, double[] g2, double[] g3, double[] s0, double[] s1, double[] s2, double[] s3) {
        for (int i = 0; i < LANES; i++) {
            double a = d0[i], b = d1[i], c = d2[i];
            double r = 1.0 / (a * c - b * b);
            double ia = c * r, ib = -b * r, ic = a * r;
            double e = c0[i], f = c1[i], h = c2[i], j = c3[i];
            double ae = ia * e + ib * h, ah = ib * e + ic * h, af = ia * f + ib * j, aj = ib * f + ic * j;
            a = d3[i] - e * ae - h * ah;
            b = d4[i] - e * af - h * aj;
            c = d5[i] - f * af - j * aj;
            r = 1.0 / (a * c - b * b);
            double ja = c * r, jb = -b * r, jc = a * r;
            double x = -g0[i], y = -g1[i];
            double u = ia * x + ib * y, v = ib * x + ic * y;
            x = -g2[i] - e * u - h * v;
            y = -g3[i] - f * u - j * v;
            double m = ja * x + jb * y, n = jb * x + jc * y;
            s0[i] = u - ae * m - af * n;
            s1[i] = v - ah * m - aj * n;
            s2[i] = m;
            s3[i] = n;
        }
    }

    private static void invert(double[] a, double[] b, double[] c, double[] ia, double[] ib, double[] ic) {
        for (int i = 0; i < LANES; i++) {
            double r = 1.0 / (a[i] * c[i] - b[i] * b[i]);
            ia[i] = c[i] * r;
            ib[i] = -b[i] * r;
            ic[i] = a[i] * r;
        }
    }

    private static void multiply(double[] a, double[] b, double[] c, double[] x, double[] y, double[] u, double[] v) {
        for (int i = 0; i < LANES; i++) {
            u[i] = -a[i] * x[i] - b[i] * y[i];
            v[i] = -b[i] * x[i] - c[i] * y[i];
        }
    }

    private static void eliminate(double[] aa, double[] ab, double[] bb, double[] ea, double[] eb, double[] ec, double[] ed, double[] pa, double[] pb, double[] pc, double[] gu, double[] gv, double[] pu, double[] pv, double[] ia, double[] ib, double[] ic, double[] u, double[] v) {
        for (int i = 0; i < LANES; i++) {
            double a = pa[i], b = pb[i], c = pc[i], e = ea[i], f = eb[i], h = ec[i], j = ed[i];
            double ae = a * e + b * h, ah = b * e + c * h, af = a * f + b * j, aj = b * f + c * j;
            double x = aa[i] - e * ae - h * ah, y = ab[i] - e * af - h * aj, z = bb[i] - f * af - j * aj;
            double r = 1.0 / (x * z - y * y);
            a = z * r;
            b = -y * r;
            c = x * r;
            ia[i] = a;
            ib[i] = b;
            ic[i] = c;
            x = -gu[i] - e * pu[i] - h * pv[i];
            y = -gv[i] - f * pu[i] - j * pv[i];
            u[i] = a * x + b * y;
            v[i] = b * x + c * y;
        }
    }

    private static void substitute(double[] a, double[] b, double[] c, double[] e, double[] f, double[] h, double[] j, double[] u, double[] v, double[] m, double[] n) {
        for (int i = 0; i < LANES; i++) {
            double x = e[i] * m[i] + f[i] * n[i], y = h[i] * m[i] + j[i] * n[i];
            u[i] -= a[i] * x + b[i] * y;
            v[i] -= b[i] * x + c[i] * y;
        }
    }

    private static void advance(double[] x, double[] y, double[] z, double[] u, double[] v, double ax, double ay, double az, double bx, double by, double bz) {
        for (int i = 0; i < LANES; i++) {
            double a = u[i], b = v[i];
            x[i] += ax * a + bx * b;
            y[i] += ay * a + by * b;
            z[i] += az * a + bz * b;
        }
    }

    boolean evaluatePath(int size, double[] speeds, double[] inverseSpeeds, boolean reciprocalSpeeds, double[] basis, double[] normalizedIncident, double[] normalizedOutgoing, double tolerance) {
        Arrays.fill(distance, 0.0);
        Arrays.fill(delay, 0.0);
        Arrays.fill(maximum, 0.0);
        for (int j = 0; j <= count; j++) {
            int p = j * 3;
            segment(points[p], points[p + 1], points[p + 2], points[p + 3], points[p + 4], points[p + 5], lengths[j], unit[p], unit[p + 1], unit[p + 2]);
            if (reciprocalSpeeds) accumulate(lengths[j], distance, delay, inverseSpeeds[j]);
            else accumulateDivision(lengths[j], distance, delay, speeds[j]);
            if (j > 0) {
                int b = (j - 1) * 6;
                residuals(unit[p - 3], unit[p - 2], unit[p - 1], unit[p], unit[p + 1], unit[p + 2], maximum, basis[b], basis[b + 1], basis[b + 2], basis[b + 3], basis[b + 4], basis[b + 5], normalizedIncident[j - 1], normalizedOutgoing[j - 1]);
            }
        }
        double threshold = tolerance * tolerance;
        for (int i = 0; i < size; i++) if (maximum[i] > threshold) return true;
        return false;
    }

    boolean evaluate(int size, double[] basis, double[] normalizedIncident, double[] normalizedOutgoing, double tolerance) {
        double threshold = tolerance * tolerance;
        Arrays.fill(maximum, 0.0);
        for (int j = 0; j < count; j++) {
            int p = j * 3, b = j * 6;
            residuals(unit[p], unit[p + 1], unit[p + 2], unit[p + 3], unit[p + 4], unit[p + 5], maximum, basis[b], basis[b + 1], basis[b + 2], basis[b + 3], basis[b + 4], basis[b + 5], normalizedIncident[j], normalizedOutgoing[j]);
        }
        for (int i = 0; i < size; i++) if (maximum[i] > threshold) return true;
        return false;
    }

    private void residuals(double[] ax, double[] ay, double[] az, double[] bx, double[] by, double[] bz, double[] output, double ux, double uy, double uz, double vx, double vy, double vz, double w, double v) {
        weightedDifference(ax, bx, residualX, w, v);
        weightedDifference(ay, by, residualY, w, v);
        weightedDifference(az, bz, residualZ, w, v);
        residualProjection(residualX, residualY, residualZ, gradient[0], ux, uy, uz);
        residualProjection(residualX, residualY, residualZ, gradient[1], vx, vy, vz);
        for (int i = 0; i < LANES; i++) output[i] = Math.max(output[i], gradient[0][i] * gradient[0][i] + gradient[1][i] * gradient[1][i]);
    }

    private static void weightedDifference(double[] a, double[] b, double[] output, double w, double v) {
        for (int i = 0; i < LANES; i++) output[i] = w * a[i] - v * b[i];
    }

    private static void residualProjection(double[] x, double[] y, double[] z, double[] output, double ux, double uy, double uz) {
        for (int i = 0; i < LANES; i++) output[i] = x[i] * ux + y[i] * uy + z[i] * uz;
    }

    void geometry(double[] planes, double[] offsets, boolean[] reflections, double maxOffset) {
        for (int i = 0; i < LANES; i++) {
            sideMargin[i] = lengths[count][i];
            sideBound[i] = (16.0 * distance[i] + maxOffset + 16.0) * 0x1.0p-49;
        }
        for (int j = 0; j < count; j++) {
            int p = j * 3, b = j * 6;
            double nx = planes[b + 3], ny = planes[b + 4], nz = planes[b + 5], offset = offsets[j];
            planeValues(points[p], points[p + 1], points[p + 2], sideIncident, nx, ny, nz, offset);
            planeValues(points[p + 6], points[p + 7], points[p + 8], sideOutgoing, nx, ny, nz, offset);
            crossingMargin(points[p + 3], points[p + 4], points[p + 5], sideCrossing, nx, ny, nz, offset);
            geometryMargin(sideMargin, sideIncident, sideOutgoing, sideCrossing, sideBound, lengths[j], reflections[j] ? 1.0 : -1.0);
        }
    }

    private static void planeValues(double[] x, double[] y, double[] z, double[] values, double nx, double ny, double nz, double offset) {
        for (int i = 0; i < LANES; i++) values[i] = x[i] * nx + y[i] * ny + z[i] * nz - offset;
    }

    private static void crossingMargin(double[] x, double[] y, double[] z, double[] values, double nx, double ny, double nz, double offset) {
        double absoluteOffset = Math.abs(offset);
        for (int i = 0; i < LANES; i++) {
            double a = x[i] * nx, b = y[i] * ny, c = z[i] * nz;
            double magnitude = Math.abs(a) + Math.abs(b) + Math.abs(c) + absoluteOffset;
            values[i] = magnitude * 0x1.0p-50 - Math.abs(a + b + c - offset);
        }
    }

    private static void geometryMargin(double[] margin, double[] incident, double[] outgoing, double[] crossing, double[] bound, double[] length, double sign) {
        for (int i = 0; i < LANES; i++) {
            double a = incident[i], b = outgoing[i];
            double sides = Math.min(Math.abs(a), Math.abs(b)) - bound[i];
            margin[i] = Math.min(margin[i], Math.min(Math.min(sides, a * b * sign), Math.min(crossing[i], length[i])));
        }
    }

    double validate(int lane, double sx, double sy, double sz, double[] planes, double[] offsets, boolean[] reflections, double maxOffset, double tolerance, WaveParallelPathSolver.Path path) {
        double error = maximum[lane], length = distance[lane], time = delay[lane];
        if (!(error <= tolerance * tolerance && Double.isFinite(length) && Double.isFinite(time) && lengths[count][lane] > 0.0)) return Double.NaN;
        double bound = (16.0 * length + maxOffset + 16.0) * 0x1.0p-49;
        double[] output = path.prepareCoordinates(count);
        if (sideMargin[lane] > 0.0) {
            if (count == 4) {
                if (!(writeFour(lane, sx, sy, sz, output, 0))) return Double.NaN;
            } else if (count == 8) {
                if (!(writeFour(lane, sx, sy, sz, output, 0) && writeFour(lane, sx, sy, sz, output, 12))) return Double.NaN;
            } else {
                for (int j = 0; j < count; j++) if (!writePoint(j * 3, lane, sx, sy, sz, output)) return Double.NaN;
            }
        } else {
            for (int j = 0; j < count; j++) {
                if (!(lengths[j][lane] > 0.0)) return Double.NaN;
                int p = j * 3, b = j * 6;
                double nx = planes[b + 3], ny = planes[b + 4], nz = planes[b + 5], offset = offsets[j];
                double incident = side(p, lane, nx, ny, nz, offset, bound), outgoing = side(p + 6, lane, nx, ny, nz, offset, bound);
                if (incident == 0.0 || outgoing == 0.0 || ((incident > 0.0) == (outgoing > 0.0)) != reflections[j] || side(p + 3, lane, nx, ny, nz, offset) != 0.0) return Double.NaN;
                if (!writePoint(p, lane, sx, sy, sz, output)) return Double.NaN;
            }
        }
        path.commitCoordinates(count, length, time);
        return Math.sqrt(error);
    }

    private boolean writeFour(int lane, double sx, double sy, double sz, double[] output, int p) {
        return writePoint(p, lane, sx, sy, sz, output) && writePoint(p + 3, lane, sx, sy, sz, output) && writePoint(p + 6, lane, sx, sy, sz, output) && writePoint(p + 9, lane, sx, sy, sz, output);
    }

    private boolean writePoint(int p, int lane, double sx, double sy, double sz, double[] output) {
        double qx = points[p + 3][lane] + sx, qy = points[p + 4][lane] + sy, qz = points[p + 5][lane] + sz;
        if (!(Double.isFinite(qx) && Double.isFinite(qy) && Double.isFinite(qz))) return false;
        output[p] = qx;
        output[p + 1] = qy;
        output[p + 2] = qz;
        return true;
    }

    private double side(int p, int lane, double nx, double ny, double nz, double offset, double bound) {
        double x = points[p][lane] * nx, y = points[p + 1][lane] * ny, z = points[p + 2][lane] * nz;
        double value = x + y + z - offset;
        if (Math.abs(value) > bound) return value;
        return checkedSide(x, y, z, offset, value);
    }

    private double side(int p, int lane, double nx, double ny, double nz, double offset) {
        double x = points[p][lane] * nx, y = points[p + 1][lane] * ny, z = points[p + 2][lane] * nz;
        double value = x + y + z - offset;
        return checkedSide(x, y, z, offset, value);
    }

    private static double checkedSide(double x, double y, double z, double offset, double value) {
        double magnitude = Math.abs(x) + Math.abs(y) + Math.abs(z) + Math.abs(offset);
        double absolute = Math.abs(value);
        if (magnitude >= Double.MIN_NORMAL) {
            if (absolute > magnitude * 0x1.0p-49) return value;
            if (absolute <= magnitude * 0x1.0p-50) return 0.0;
        }
        return absolute > 8.0 * Math.ulp(magnitude) ? value : 0.0;
    }
}