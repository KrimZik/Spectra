package com.krimzik.spectra.math;

import org.jetbrains.annotations.ApiStatus;

import java.util.Arrays;
import java.util.Objects;

@ApiStatus.Internal
public final class WaveParallelPathSolver {
    private static final int MAX_ITERATIONS = 64;
    private static final double RELATIVE_TOLERANCE = 1.0e-13;

    public static final class Path {
        private double[] coordinates = new double[0];
        private double distance = Double.NaN;
        private double delaySeconds = Double.NaN;
        private int count;

        public double distance() { return distance; }
        public double delaySeconds() { return delaySeconds; }
        public int count() { return count; }
        public double x(int index) { return coordinates[Objects.checkIndex(index, count) * 3]; }
        public double y(int index) { return coordinates[Objects.checkIndex(index, count) * 3 + 1]; }
        public double z(int index) { return coordinates[Objects.checkIndex(index, count) * 3 + 2]; }

        private void ensureCapacity(int count) {
            if (coordinates.length < count * 3) coordinates = new double[count * 3];
        }
    }

    public static final class PreparedMedia {
        private final double[] speeds;
        private final double[] ratios;
        private final double[] contrasts;
        private final int[] indices;
        private final double fastest;
        private final double slowest;
        private final boolean twoMedia;
        private final boolean slab;
        private final double speedRatio;

        private PreparedMedia(double[] segmentSpeeds) {
            speeds = segmentSpeeds.clone();
            if (speeds.length == 0) throw new IllegalArgumentException("Empty medium chain");
            double maximum = 0.0, minimum = Double.POSITIVE_INFINITY;
            for (double speed : speeds) {
                if (!(Double.isFinite(speed) && speed > 0.0)) throw new IllegalArgumentException("Invalid medium speed");
                if (speed > maximum) maximum = speed;
                if (speed < minimum) minimum = speed;
            }

            fastest = maximum;
            slowest = minimum;
            speedRatio = minimum / maximum;
            ratios = new double[speeds.length];
            indices = new int[speeds.length];
            double[] uniqueContrasts = new double[speeds.length];
            int count = 0;
            boolean two = true;
            for (int i = 0; i < speeds.length; i++) {
                double speed = speeds[i];
                if (speed != fastest && speed != slowest) two = false;
                double ratio = speed / fastest;
                ratios[i] = ratio;
                if (ratio == 1.0) {
                    indices[i] = -1;
                    continue;
                }

                double contrast = (1.0 - ratio) * (1.0 + ratio);
                int medium = 0;
                while (medium < count && uniqueContrasts[medium] != contrast) medium++;
                if (medium == count) uniqueContrasts[count++] = contrast;
                indices[i] = medium;
            }

            contrasts = Arrays.copyOf(uniqueContrasts, count);
            twoMedia = two;
            int last = speeds.length - 1;
            slab = (last == 2 || last == 3) && speeds[0] == speeds[last] && (last == 2 || speeds[1] == speeds[2]);
        }
    }

    public static PreparedMedia prepareMedia(double[] segmentSpeeds) {
        return new PreparedMedia(segmentSpeeds);
    }

    public static final class PreparedChain {
        private final PreparedMedia media;
        private final double normalDistance;
        private final double[] offsets;
        private final double[] weights;
        private final double[] groupedWeights;
        private final double[] groupedHeights;
        private final double[] groupedDelays;
        private final boolean groupedMetrics;
        private final double fastestHeight;
        private final double totalWeight;

        private PreparedChain(double normalDistance, double[] planeOffsetsFromSource, PreparedMedia media) {
            this.media = media;
            this.normalDistance = normalDistance;
            offsets = planeOffsetsFromSource.clone();
            int count = offsets.length;
            if (count == 0 || media.speeds.length != count + 1) throw new IllegalArgumentException("Invalid prepared chain buffers");
            if (!(media.speedRatio > 0.0)) throw new IllegalArgumentException("Invalid medium speed ratio");
            weights = new double[count + 1];
            groupedWeights = new double[media.contrasts.length];
            groupedHeights = new double[media.contrasts.length + 1];
            groupedDelays = new double[media.contrasts.length + 1];
            boolean metrics = true;
            double previous = 0.0, previousStep = 0.0, fast = 0.0, total = 0.0, weightSum = 0.0;
            for (int i = 0; i <= count; i++) {
                double next = i == count ? normalDistance : offsets[i];
                double step = next - previous;
                double height = Math.abs(step);
                if (!(Double.isFinite(height) && height > 0.0)) throw new IllegalArgumentException("Invalid interface distance");
                if (i > 0 && (step > 0.0) != (previousStep > 0.0) && media.speeds[i] != media.speeds[i - 1]) throw new IllegalArgumentException("Invalid reflected medium transition");

                double weight = height * media.ratios[i];
                weights[i] = weight;
                int medium = media.indices[i];
                if (medium < 0) fast += height;
                else groupedWeights[medium] += weight;
                double delay = height / media.speeds[i];
                if (!(delay >= Double.MIN_NORMAL && Double.isFinite(delay))) metrics = false;
                groupedHeights[medium + 1] += height;
                groupedDelays[medium + 1] += delay;
                total += height;
                weightSum += weight;
                previous = next;
                previousStep = step;
            }

            if (!(Double.isFinite(total) && weightSum > 0.0)) throw new IllegalArgumentException("Invalid prepared chain height");
            fastestHeight = fast;
            totalWeight = weightSum;
            for (double delay : groupedDelays) if (!Double.isFinite(delay)) metrics = false;
            groupedMetrics = metrics;
        }
    }

    public static PreparedChain prepareChain(double normalDistance, double[] planeOffsetsFromSource, PreparedMedia media) {
        return new PreparedChain(normalDistance, planeOffsetsFromSource, media);
    }

    public static final class WarmStart {
        private PreparedChain chain;
        private double tangent;
        private double lateral;
        private double inverseDerivative;
        private int iterations;

        public int iterations() { return iterations; }

        public void reset() {
            chain = null;
            tangent = 0.0;
            lateral = 0.0;
            inverseDerivative = 0.0;
            iterations = 0;
        }
    }

    private WarmStart activeWarm;
    private double solvedInverse;
    private double[] heights = new double[0];
    private int[] mediumIndices = new int[0];
    private double[] slowInverses = new double[0];
    private double[] weights = new double[0];
    private double[] slowContrasts = new double[0];
    private double[] slowWeights = new double[0];

    public boolean solveInto(WavePathGeometry.Point source, WavePathGeometry.Point receiver, WavePathGeometry.Point normal, double[] planeOffsetsFromSource, double[] segmentSpeeds, Path path) {
        return solve(source, receiver, normal, planeOffsetsFromSource, segmentSpeeds, null, null, path);
    }

    public boolean solvePreparedInto(WavePathGeometry.Point source, WavePathGeometry.Point receiver, WavePathGeometry.Point normal, double[] planeOffsetsFromSource, PreparedMedia media, Path path) {
        return solve(source, receiver, normal, planeOffsetsFromSource, media.speeds, media, null, path);
    }

    public boolean solvePreparedChainInto(WavePathGeometry.Point source, WavePathGeometry.Point receiver, WavePathGeometry.Point normal, PreparedChain chain, Path path) {
        return solve(source, receiver, normal, chain.offsets, chain.media.speeds, chain.media, chain, path);
    }

    public boolean solveCoherentInto(WavePathGeometry.Point source, WavePathGeometry.Point receiver, WavePathGeometry.Point normal, PreparedChain chain, WarmStart warmStart, Path path) {
        Objects.requireNonNull(warmStart);
        if (warmStart.chain != chain) warmStart.reset();
        warmStart.iterations = 0;
        activeWarm = warmStart;
        try {
            if (!solvePreparedChainInto(source, receiver, normal, chain, path)) {
                warmStart.reset();
                activeWarm = null;
                return solvePreparedChainInto(source, receiver, normal, chain, path);
            }

            if (warmStart.iterations > 0) warmStart.chain = chain;
            else warmStart.reset();
            return true;
        } catch (RuntimeException exception) {
            warmStart.reset();
            throw exception;
        } finally {
            activeWarm = null;
        }
    }

    private boolean solve(WavePathGeometry.Point source, WavePathGeometry.Point receiver, WavePathGeometry.Point normal, double[] planeOffsetsFromSource, double[] segmentSpeeds, PreparedMedia media, PreparedChain chain, Path path) {
        path.count = 0;
        path.distance = Double.NaN;
        path.delaySeconds = Double.NaN;
        int count = planeOffsetsFromSource.length;
        if (segmentSpeeds.length != count + 1) {
            throw new IllegalArgumentException("Invalid parallel path buffers");
        }

        double nx = normal.x(), ny = normal.y(), nz = normal.z();
        boolean xAxis = Math.abs(nx) == 1.0 && ny == 0.0 && nz == 0.0;
        boolean yAxis = Math.abs(ny) == 1.0 && nx == 0.0 && nz == 0.0;
        boolean zAxis = Math.abs(nz) == 1.0 && nx == 0.0 && ny == 0.0;
        if (!(xAxis || yAxis || zAxis) && Math.abs(dot(nx, ny, nz, nx, ny, nz) - 1.0) > 1.0e-12) throw new IllegalArgumentException("Expected unit plane normal");

        double fastest = 0.0, slowest = Double.POSITIVE_INFINITY;
        if (media != null) {
            fastest = media.fastest;
            slowest = media.slowest;
        } else {
            for (double speed : segmentSpeeds) {
                if (!(Double.isFinite(speed) && speed > 0.0)) throw new IllegalArgumentException("Invalid medium speed");
                if (speed > fastest) fastest = speed;
                if (speed < slowest) slowest = speed;
            }
        }

        if (count == 0) {
            double dx = receiver.x() - source.x(), dy = receiver.y() - source.y(), dz = receiver.z() - source.z();
            double squared = dot(dx, dy, dz, dx, dy, dz);
            double distance = squared >= Double.MIN_NORMAL && Double.isFinite(squared) ? Math.sqrt(squared) : Math.hypot(Math.hypot(dx, dy), dz);
            double delay = distance / fastest;
            if (!Double.isFinite(delay)) return false;
            path.distance = distance;
            path.delaySeconds = delay;
            return true;
        }

        double dx = receiver.x() - source.x(), dy = receiver.y() - source.y(), dz = receiver.z() - source.z();
        double normalDistance, tx, ty, tz;
        if (xAxis) {
            normalDistance = nx * dx;
            tx = 0.0;
            ty = dy;
            tz = dz;
        } else if (yAxis) {
            normalDistance = ny * dy;
            tx = dx;
            ty = 0.0;
            tz = dz;
        } else if (zAxis) {
            normalDistance = nz * dz;
            tx = dx;
            ty = dy;
            tz = 0.0;
        } else {
            normalDistance = dot(dx, dy, dz, nx, ny, nz);
            tx = Math.fma(-normalDistance, nx, dx);
            ty = Math.fma(-normalDistance, ny, dy);
            tz = Math.fma(-normalDistance, nz, dz);
        }

        double lateralSquared = dot(tx, ty, tz, tx, ty, tz);
        double lateral = lateralSquared == 0.0 && tx == 0.0 && ty == 0.0 && tz == 0.0 ? 0.0 : lateralSquared >= Double.MIN_NORMAL && Double.isFinite(lateralSquared) ? Math.sqrt(lateralSquared) : Math.hypot(Math.hypot(tx, ty), tz);
        if (!Double.isFinite(lateral)) return false;

        if (!((media == null ? slowest / fastest : media.speedRatio) > 0.0)) return false;

        boolean uniformSpeed = fastest == slowest;
        if (uniformSpeed || lateral == 0.0) return solveStraight(source, nx, ny, nz, normalDistance, tx, ty, tz, lateral, planeOffsetsFromSource, segmentSpeeds, uniformSpeed, path);
        if (chain != null && normalDistance == chain.normalDistance && chain.groupedMetrics) return solveFixedChain(source, nx, ny, nz, tx, ty, tz, lateral, chain, path);
        boolean slab = media != null ? media.slab : (count == 2 || count == 3) && segmentSpeeds[0] == segmentSpeeds[count] && (count == 2 || segmentSpeeds[1] == segmentSpeeds[2]);
        if (slab) return solveSlab(source, nx, ny, nz, normalDistance, tx, ty, tz, lateral, planeOffsetsFromSource, segmentSpeeds[0], segmentSpeeds[1], path);
        boolean twoMedia = true;
        if (media != null) {
            twoMedia = media.twoMedia;
        } else {
            for (double speed : segmentSpeeds) {
                if (speed != fastest && speed != slowest) {
                    twoMedia = false;
                    break;
                }
            }
        }

        if (twoMedia) return solveTwoMedia(source, nx, ny, nz, normalDistance, tx, ty, tz, lateral, planeOffsetsFromSource, segmentSpeeds, fastest, slowest, path);

        ensureCapacity(count + 1);
        double previous = 0.0, previousStep = 0.0, fastestHeight = 0.0, totalHeight = 0.0, totalWeight = 0.0, delay = 0.0;
        int slowCount = 0;
        if (media != null) {
            slowCount = media.contrasts.length;
            Arrays.fill(slowWeights, 0, slowCount, 0.0);
            for (int i = 0; i <= count; i++) {
                double next = i == count ? normalDistance : planeOffsetsFromSource[i];
                double step = next - previous;
                double height = Math.abs(step);
                if (!(Double.isFinite(height) && height > 0.0)) return false;
                if (i > 0 && (step > 0.0) != (previousStep > 0.0) && segmentSpeeds[i] != segmentSpeeds[i - 1]) return false;

                heights[i] = height;
                totalHeight += height;
                previous = next;
                previousStep = step;
                double weight = height * media.ratios[i];
                weights[i] = weight;
                totalWeight += weight;
                int medium = media.indices[i];
                mediumIndices[i] = medium;
                if (medium < 0) fastestHeight += height;
                else slowWeights[medium] += weight;
            }
        } else {
            double previousSpeed = 0.0, ratio = 0.0, contrast = 0.0;
            for (int i = 0; i <= count; i++) {
                double next = i == count ? normalDistance : planeOffsetsFromSource[i];
                double step = next - previous;
                double height = Math.abs(step);
                if (!(Double.isFinite(height) && height > 0.0)) return false;
                if (i > 0 && (step > 0.0) != (previousStep > 0.0) && segmentSpeeds[i] != segmentSpeeds[i - 1]) return false;

                heights[i] = height;
                totalHeight += height;
                previous = next;
                previousStep = step;
                if (segmentSpeeds[i] != previousSpeed) {
                    previousSpeed = segmentSpeeds[i];
                    ratio = previousSpeed / fastest;
                    contrast = (1.0 - ratio) * (1.0 + ratio);
                }

                double weight = height * ratio;
                weights[i] = weight;
                totalWeight += weight;
                if (contrast == 0.0) {
                    fastestHeight += height;
                    mediumIndices[i] = -1;
                } else {
                    int medium = count >= 9 && slowCount <= 8 ? 0 : Math.max(0, slowCount - 1);
                    while (medium < slowCount && slowContrasts[medium] != contrast) medium++;
                    mediumIndices[i] = medium;
                    if (medium == slowCount) {
                        slowContrasts[slowCount] = contrast;
                        slowWeights[slowCount++] = weight;
                    } else {
                        slowWeights[medium] += weight;
                    }
                }
            }

        }

        if (!Double.isFinite(totalHeight)) return false;
        if (!(totalWeight > 0.0)) return false;
        double[] activeContrasts = media == null ? slowContrasts : media.contrasts;
        double tangent = slowCount == 1 ? solveSingleMedium(lateral, fastestHeight, slowWeights[0], activeContrasts[0]) : solveTangent(slowCount, lateral, totalWeight, fastestHeight, activeContrasts, slowWeights);
        if (!Double.isFinite(tangent)) return false;

        double pathScale = length(1.0, tangent);
        double distance = 0.0;
        if (slowCount == 1) slowInverses[0] = solvedInverse;
        for (int i = 0; i <= count; i++) {
            int medium = mediumIndices[i];
            double inverse = medium < 0 ? 1.0 : slowInverses[medium];
            double horizontal = weights[i] * (tangent * inverse);
            double length = heights[i] * (pathScale * inverse);
            weights[i] = horizontal;
            distance += length;
            delay += length / segmentSpeeds[i];
        }

        double inverseLateral = 1.0 / lateral;
        if (Double.isFinite(inverseLateral)) {
            tx *= inverseLateral;
            ty *= inverseLateral;
            tz *= inverseLateral;
        } else {
            tx /= lateral;
            ty /= lateral;
            tz /= lateral;
        }

        if (!(Double.isFinite(distance) && Double.isFinite(delay))) return false;
        path.ensureCapacity(count);
        double horizontal = 0.0;
        for (int i = 0; i < count; i++) {
            horizontal += weights[i];
            double offset = planeOffsetsFromSource[i];
            if (!writeCrossing(path, i, source, nx, ny, nz, tx, ty, tz, offset, horizontal)) return false;
        }

        path.count = count;
        path.distance = distance;
        path.delaySeconds = delay;
        return true;
    }

    private boolean solveFixedChain(WavePathGeometry.Point source, double nx, double ny, double nz, double tx, double ty, double tz, double lateral, PreparedChain chain, Path path) {
        PreparedMedia media = chain.media;
        int count = chain.offsets.length;
        int slowCount = media.contrasts.length;
        if (slowCount == 1) return solveFixedTwoMedia(source, nx, ny, nz, tx, ty, tz, lateral, chain, path);
        ensureCapacity(count + 1);
        double tangent = activeWarm == null ? solveTangent(slowCount, lateral, chain.totalWeight, chain.fastestHeight, media.contrasts, chain.groupedWeights) : solveCoherentTangent(slowCount, lateral, chain, activeWarm);
        if (!Double.isFinite(tangent)) return false;

        double scale = length(1.0, tangent);
        double inverseLateral = 1.0 / lateral;
        if (Double.isFinite(inverseLateral)) {
            tx *= inverseLateral;
            ty *= inverseLateral;
            tz *= inverseLateral;
        } else {
            tx /= lateral;
            ty /= lateral;
            tz /= lateral;
        }

        path.ensureCapacity(count);
        double distance = chain.fastestHeight * scale;
        double delay = chain.groupedDelays[0] * scale;
        for (int i = 0; i < slowCount; i++) {
            double factor = scale * slowInverses[i];
            distance += chain.groupedHeights[i + 1] * factor;
            delay += chain.groupedDelays[i + 1] * factor;
        }

        if (!(Double.isFinite(distance) && Double.isFinite(delay))) return false;
        double horizontal = 0.0;
        for (int i = 0; i < count; i++) {
            int medium = media.indices[i];
            double inverse = medium < 0 ? 1.0 : slowInverses[medium];
            horizontal += chain.weights[i] * (tangent * inverse);
            if (!writeCrossing(path, i, source, nx, ny, nz, tx, ty, tz, chain.offsets[i], horizontal)) return false;
        }

        path.count = count;
        path.distance = distance;
        path.delaySeconds = delay;
        return true;
    }

    private boolean solveFixedTwoMedia(WavePathGeometry.Point source, double nx, double ny, double nz, double tx, double ty, double tz, double lateral, PreparedChain chain, Path path) {
        double tangent;
        if (activeWarm == null) {
            tangent = solveSingleMedium(lateral, chain.fastestHeight, chain.groupedWeights[0], chain.media.contrasts[0]);
        } else {
            ensureCapacity(chain.offsets.length + 1);
            tangent = solveCoherentTangent(1, lateral, chain, activeWarm);
            solvedInverse = slowInverses[0];
        }

        if (!Double.isFinite(tangent)) return false;
        double inverse = solvedInverse;
        double scale = length(1.0, tangent);
        double slowScale = scale * inverse;
        double distance = chain.fastestHeight * scale + chain.groupedHeights[1] * slowScale;
        double delay = chain.groupedDelays[0] * scale + chain.groupedDelays[1] * slowScale;
        if (!(Double.isFinite(distance) && Double.isFinite(delay))) return false;

        double inverseLateral = 1.0 / lateral;
        if (Double.isFinite(inverseLateral)) {
            tx *= inverseLateral;
            ty *= inverseLateral;
            tz *= inverseLateral;
        } else {
            tx /= lateral;
            ty /= lateral;
            tz /= lateral;
        }

        int count = chain.offsets.length;
        path.ensureCapacity(count);
        double horizontal = 0.0, slowTangent = tangent * inverse;
        for (int i = 0; i < count; i++) {
            horizontal += chain.weights[i] * (chain.media.indices[i] < 0 ? tangent : slowTangent);
            if (!writeCrossing(path, i, source, nx, ny, nz, tx, ty, tz, chain.offsets[i], horizontal)) return false;
        }

        path.count = count;
        path.distance = distance;
        path.delaySeconds = delay;
        return true;
    }

    private static boolean solveStraight(WavePathGeometry.Point source, double nx, double ny, double nz, double normalDistance, double tx, double ty, double tz, double lateral, double[] offsets, double[] speeds, boolean uniformSpeed, Path path) {
        int count = offsets.length;
        double previous = 0.0, previousStep = 0.0, totalHeight = 0.0, delay = 0.0;
        for (int i = 0; i <= count; i++) {
            double next = i == count ? normalDistance : offsets[i];
            double step = next - previous;
            double height = Math.abs(step);
            if (!(Double.isFinite(height) && height > 0.0)) return false;
            if (i > 0 && (step > 0.0) != (previousStep > 0.0) && speeds[i] != speeds[i - 1]) return false;
            totalHeight += height;
            if (!uniformSpeed) delay += height / speeds[i];
            previous = next;
            previousStep = step;
        }

        double distance = lateral == 0.0 ? totalHeight : length(totalHeight, lateral);
        if (uniformSpeed) delay = distance / speeds[0];
        if (!(Double.isFinite(distance) && Double.isFinite(delay))) return false;
        path.ensureCapacity(count);
        double inverseHeight = lateral == 0.0 ? 0.0 : 1.0 / totalHeight;
        double horizontal = 0.0;
        previous = 0.0;
        for (int i = 0; i < count; i++) {
            double offset = offsets[i];
            horizontal += Math.abs(offset - previous);
            double fraction = Double.isFinite(inverseHeight) ? horizontal * inverseHeight : horizontal / totalHeight;
            if (!writeCrossing(path, i, source, nx, ny, nz, tx, ty, tz, offset, fraction)) return false;
            previous = offset;
        }

        path.count = count;
        path.distance = distance;
        path.delaySeconds = delay;
        return true;
    }

    private static boolean writeCrossing(Path path, int index, WavePathGeometry.Point source, double nx, double ny, double nz, double tx, double ty, double tz, double offset, double fraction) {
        double x = Math.fma(tx, fraction, Math.fma(nx, offset, source.x()));
        double y = Math.fma(ty, fraction, Math.fma(ny, offset, source.y()));
        double z = Math.fma(tz, fraction, Math.fma(nz, offset, source.z()));
        if (!(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z))) return false;
        int base = index * 3;
        path.coordinates[base] = x;
        path.coordinates[base + 1] = y;
        path.coordinates[base + 2] = z;
        return true;
    }

    private boolean solveSlab(WavePathGeometry.Point source, double nx, double ny, double nz, double normalDistance, double tx, double ty, double tz, double lateral, double[] offsets, double outerSpeed, double innerSpeed, Path path) {
        int count = offsets.length;
        double first = offsets[0], second = offsets[1], last = offsets[count - 1];
        double a = first, b = second - first, c = normalDistance - last;
        if (!(Double.isFinite(a) && Double.isFinite(b) && Double.isFinite(c) && a != 0.0 && b != 0.0 && c != 0.0)) return false;
        if ((a > 0.0) != (b > 0.0)) return false;
        double innerHeight = Math.abs(b);
        if (count == 3) {
            double d = last - second;
            if (!(Double.isFinite(d) && d != 0.0) || (d > 0.0) != (c > 0.0)) return false;
            innerHeight += Math.abs(d);
        } else if ((b > 0.0) != (c > 0.0)) return false;

        double outerHeight = Math.abs(a) + Math.abs(c);
        if (!Double.isFinite(outerHeight + innerHeight)) return false;
        boolean outerFast = outerSpeed > innerSpeed;
        double fastestHeight = outerFast ? outerHeight : innerHeight;
        double slowestHeight = outerFast ? innerHeight : outerHeight;
        double ratio = outerFast ? innerSpeed / outerSpeed : outerSpeed / innerSpeed;
        double contrast = (1.0 - ratio) * (1.0 + ratio);
        double tangent = solveSingleMedium(lateral, fastestHeight, slowestHeight * ratio, contrast);
        if (!Double.isFinite(tangent)) return false;

        double inverse = solvedInverse;
        double scale = length(1.0, tangent);
        double outerLength = outerHeight * (outerFast ? scale : scale * inverse);
        double innerLength = innerHeight * (outerFast ? scale * inverse : scale);
        double distance = outerLength + innerLength;
        double delay = outerLength / outerSpeed + innerLength / innerSpeed;
        if (!(Double.isFinite(distance) && Double.isFinite(delay))) return false;

        double slowTangent = ratio * (tangent * inverse);
        double outerTangent = outerFast ? tangent : slowTangent;
        double innerTangent = outerFast ? slowTangent : tangent;
        double inverseLateral = 1.0 / lateral;
        if (Double.isFinite(inverseLateral)) {
            tx *= inverseLateral;
            ty *= inverseLateral;
            tz *= inverseLateral;
        } else {
            tx /= lateral;
            ty /= lateral;
            tz /= lateral;
        }

        path.ensureCapacity(count);
        double horizontal = Math.abs(a) * outerTangent;
        if (!writeCrossing(path, 0, source, nx, ny, nz, tx, ty, tz, first, horizontal)) return false;
        horizontal += Math.abs(b) * innerTangent;
        if (!writeCrossing(path, 1, source, nx, ny, nz, tx, ty, tz, second, horizontal)) return false;
        if (count == 3 && !writeCrossing(path, 2, source, nx, ny, nz, tx, ty, tz, last, horizontal + Math.abs(last - second) * innerTangent)) return false;
        path.count = count;
        path.distance = distance;
        path.delaySeconds = delay;
        return true;
    }

    private boolean solveTwoMedia(WavePathGeometry.Point source, double nx, double ny, double nz, double normalDistance, double tx, double ty, double tz, double lateral, double[] offsets, double[] speeds, double fastest, double slowest, Path path) {
        int count = offsets.length;
        double previous = 0.0, previousStep = 0.0, fastestHeight = 0.0, slowestHeight = 0.0;
        for (int i = 0; i <= count; i++) {
            double next = i == count ? normalDistance : offsets[i];
            double step = next - previous;
            double height = Math.abs(step);
            if (!(Double.isFinite(height) && height > 0.0)) return false;
            if (i > 0 && (step > 0.0) != (previousStep > 0.0) && speeds[i] != speeds[i - 1]) return false;
            if (speeds[i] == fastest) fastestHeight += height;
            else slowestHeight += height;
            previous = next;
            previousStep = step;
        }

        if (!Double.isFinite(fastestHeight + slowestHeight)) return false;
        double ratio = slowest / fastest;
        double contrast = (1.0 - ratio) * (1.0 + ratio);
        double weight = slowestHeight * ratio;
        double tangent = solveSingleMedium(lateral, fastestHeight, weight, contrast);
        if (!Double.isFinite(tangent)) return false;

        double inverse = solvedInverse;
        double scale = length(1.0, tangent);
        double fastestLength = fastestHeight * scale;
        double slowestLength = slowestHeight * (scale * inverse);
        double distance = fastestLength + slowestLength;
        double delay = fastestLength / fastest + slowestLength / slowest;
        if (!(Double.isFinite(distance) && Double.isFinite(delay))) return false;

        double inverseLateral = 1.0 / lateral;
        if (Double.isFinite(inverseLateral)) {
            tx *= inverseLateral;
            ty *= inverseLateral;
            tz *= inverseLateral;
        } else {
            tx /= lateral;
            ty /= lateral;
            tz /= lateral;
        }

        path.ensureCapacity(count);
        double slowTangent = ratio * (tangent * inverse);
        double horizontal = 0.0;
        previous = 0.0;
        for (int i = 0; i < count; i++) {
            double offset = offsets[i];
            horizontal += Math.abs(offset - previous) * (speeds[i] == fastest ? tangent : slowTangent);
            if (!writeCrossing(path, i, source, nx, ny, nz, tx, ty, tz, offset, horizontal)) return false;
            previous = offset;
        }

        path.count = count;
        path.distance = distance;
        path.delaySeconds = delay;
        return true;
    }

    private double solveSingleMedium(double lateral, double fastestHeight, double weight, double contrast) {
        double lower = lateral / (fastestHeight + weight);
        double upper = lateral / fastestHeight;
        if (!Double.isFinite(upper)) return Double.NaN;
        double tangent = lower;
        if (upper > lower * 1.05) {
            double inverse = 1.0 / denominator(contrast, upper, upper * upper);
            double scaledWeight = weight * inverse;
            tangent = Math.max(lower, upper - (scaledWeight * upper) / Math.fma(scaledWeight, inverse * inverse, fastestHeight));
        }

        double tolerance = lateral * RELATIVE_TOLERANCE;
        for (int iteration = 0; iteration < MAX_ITERATIONS; iteration++) {
            double inverse = 1.0 / denominator(contrast, tangent, tangent * tangent);
            double scaledWeight = weight * inverse;
            double error = Math.fma(fastestHeight + scaledWeight, tangent, -lateral);
            if (Math.abs(error) <= tolerance) {
                solvedInverse = inverse;
                return tangent;
            }

            if (error < 0.0) lower = tangent;
            else upper = tangent;

            double derivative = Math.fma(scaledWeight, inverse * inverse, fastestHeight);
            double next = tangent - error / derivative;
            if (!(next > lower && next < upper)) next = lower + (upper - lower) * 0.5;
            if (next == tangent) return Double.NaN;
            tangent = next;
        }

        return Double.NaN;
    }

    private double solveTangent(int count, double lateral, double totalWeight, double fastestHeight, double[] activeContrasts, double[] activeWeights) {
        double lower = lateral / totalWeight;
        double upper = lateral / fastestHeight;
        if (!Double.isFinite(upper)) return Double.NaN;
        double tangent = lower;
        if (upper > lower * 1.05) {
            double upperSquared = upper * upper;
            double horizontal = 0.0, derivative = fastestHeight;
            for (int i = 0; i < count; i++) {
                double inverse = 1.0 / denominator(activeContrasts[i], upper, upperSquared);
                double weight = activeWeights[i] * inverse;
                horizontal += weight;
                derivative += weight * inverse * inverse;
            }

            tangent = Math.max(lower, upper - (horizontal * upper) / derivative);
        }

        double tolerance = lateral * RELATIVE_TOLERANCE;
        for (int iteration = 0; iteration < MAX_ITERATIONS; iteration++) {
            double tangentSquared = tangent * tangent;
            double horizontal = fastestHeight, derivative = fastestHeight;
            for (int i = 0; i < count; i++) {
                double inverse = 1.0 / denominator(activeContrasts[i], tangent, tangentSquared);
                slowInverses[i] = inverse;
                double weight = activeWeights[i] * inverse;
                horizontal += weight;
                derivative += weight * inverse * inverse;
            }

            double error = Math.fma(horizontal, tangent, -lateral);
            if (Math.abs(error) <= tolerance) return tangent;
            if (error < 0.0) lower = tangent;
            else upper = tangent;

            double next = tangent - error / derivative;
            if (!(next > lower && next < upper)) next = lower + (upper - lower) * 0.5;
            if (next == tangent) return Double.NaN;
            tangent = next;
        }

        return Double.NaN;
    }

    private double solveCoherentTangent(int count, double lateral, PreparedChain chain, WarmStart warm) {
        double fastestHeight = chain.fastestHeight;
        double[] activeContrasts = chain.media.contrasts, activeWeights = chain.groupedWeights;
        double lower = lateral / chain.totalWeight;
        double upper = lateral / fastestHeight;
        if (!Double.isFinite(upper)) return Double.NaN;
        double tangent = lower;
        double seed = warm.tangent == 0.0 ? 0.0 : Math.fma(lateral - warm.lateral, warm.inverseDerivative, warm.tangent);
        if (seed >= lower && seed <= upper && seed > 0.0) tangent = seed;
        else if (upper > lower * 1.05) {
            double upperSquared = upper * upper;
            double horizontal = 0.0, derivative = fastestHeight;
            for (int i = 0; i < count; i++) {
                double inverse = 1.0 / denominator(activeContrasts[i], upper, upperSquared);
                double weight = activeWeights[i] * inverse;
                horizontal += weight;
                derivative += weight * inverse * inverse;
            }

            tangent = Math.max(lower, upper - (horizontal * upper) / derivative);
        }

        double tolerance = lateral * RELATIVE_TOLERANCE;
        for (int iteration = 0; iteration < MAX_ITERATIONS; iteration++) {
            double tangentSquared = tangent * tangent;
            double horizontal = fastestHeight, derivative = fastestHeight;
            for (int i = 0; i < count; i++) {
                double inverse = 1.0 / denominator(activeContrasts[i], tangent, tangentSquared);
                slowInverses[i] = inverse;
                double weight = activeWeights[i] * inverse;
                horizontal += weight;
                derivative += weight * inverse * inverse;
            }

            double error = Math.fma(horizontal, tangent, -lateral);
            if (Math.abs(error) <= tolerance) {
                warm.tangent = tangent;
                warm.lateral = lateral;
                warm.inverseDerivative = 1.0 / derivative;
                warm.iterations = iteration + 1;
                return tangent;
            }

            if (error < 0.0) lower = tangent;
            else upper = tangent;

            double next = tangent - error / derivative;
            if (!(next > lower && next < upper)) next = lower + (upper - lower) * 0.5;
            if (next == tangent) return Double.NaN;
            tangent = next;
        }

        return Double.NaN;
    }

    private void ensureCapacity(int count) {
        if (heights.length >= count) return;
        heights = Arrays.copyOf(heights, count);
        mediumIndices = Arrays.copyOf(mediumIndices, count);
        slowInverses = Arrays.copyOf(slowInverses, count);
        weights = Arrays.copyOf(weights, count);
        slowContrasts = Arrays.copyOf(slowContrasts, count);
        slowWeights = Arrays.copyOf(slowWeights, count);
    }

    private static double denominator(double contrast, double tangent, double tangentSquared) {
        if (Double.isFinite(tangentSquared)) return Math.sqrt(Math.fma(contrast, tangentSquared, 1.0));
        if (contrast == 0.0) return 1.0;
        double squared = Math.fma(contrast * tangent, tangent, 1.0);
        return Double.isFinite(squared) ? Math.sqrt(squared) : Math.hypot(1.0, Math.sqrt(contrast) * tangent);
    }

    private static double length(double height, double horizontal) {
        double squared = Math.fma(height, height, horizontal * horizontal);
        return squared >= Double.MIN_NORMAL && Double.isFinite(squared) ? Math.sqrt(squared) : Math.hypot(height, horizontal);
    }

    private static double dot(double ax, double ay, double az, double bx, double by, double bz) {
        return Math.fma(ax, bx, Math.fma(ay, by, az * bz));
    }
}