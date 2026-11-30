package com.krimzik.spectra.math;

import java.util.List;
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

    private record Candidate(WavePathGeometry.Point bounce, double distance, double coefficient, double score) {}

    private static final class Profile {
        final int sampleMask;

        Profile(int sampleStride) {
            sampleMask = sampleStride - 1;
        }

        final LongAdder evaluations = new LongAdder();
        final LongAdder sampledEvaluations = new LongAdder();
        final LongAdder directOnly = new LongAdder();
        final LongAdder surfacesExamined = new LongAdder();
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
            return String.format(Locale.ROOT, "calls=%d sampled=%d directOnly=%d surfacesChecked=%d candidates=%d reflectedPaths=%d transmissionRejected=%d " + "avgTotalUs=%.3f avgCandidatesUs=%.3f avgSelectionUs=%.3f avgTransmissionUs=%.3f avgCombineUs=%.3f", evaluations.sum(), sampled, directOnly.sum(), surfacesExamined.sum(), candidatesAccepted.sum(), pathsAccepted.sum(), rejectedTransmission.sum(), totalNanos.sum() * scale, candidateNanos.sum() * scale, sortNanos.sum() * scale, transmissionNanos.sum() * scale, combineNanos.sum() * scale);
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
        if (maxPaths == 1 || surfaces.isEmpty() || sourceAmplitude == 0.0) {
            if (profile != null) profile.directOnly.increment();
            WaveMultipathMath.Result result = accumulator.result();
            if (sample) profile.totalNanos.add(System.nanoTime() - totalStarted);
            return new Result(result.amplitude(), result.phaseRadians(), result.power(), result.paths());
        }

        stageStarted = sample ? System.nanoTime() : 0L;
        Candidate[] candidates = new Candidate[surfaces.size()];
        int candidateCount = 0;
        double tx = transmitter.x(), ty = transmitter.y(), tz = transmitter.z();
        double rx = receiver.x(), ry = receiver.y(), rz = receiver.z();
        for (Surface surface : surfaces) {
            double coefficient = surface.reflectionCoefficient();
            if (coefficient == 0.0) {
                continue;
            }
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
            double dx = bx - center.x(), dy = by - center.y(), dz = bz - center.z();
            WavePathGeometry.Point uAxis = surface.axisU();
            double u = Math.fma(dx, uAxis.x(), Math.fma(dy, uAxis.y(), dz * uAxis.z()));
            if (Math.abs(u) > surface.halfWidth()) {
                continue;
            }
            WavePathGeometry.Point vAxis = surface.axisV();
            double v = Math.fma(dx, vAxis.x(), Math.fma(dy, vAxis.y(), dz * vAxis.z()));
            if (Math.abs(v) > surface.halfHeight()) {
                continue;
            }
            double firstDistance = Math.sqrt(Math.fma(tx - bx, tx - bx, Math.fma(ty - by, ty - by, (tz - bz) * (tz - bz))));
            double secondDistance = Math.sqrt(Math.fma(rx - bx, rx - bx, Math.fma(ry - by, ry - by, (rz - bz) * (rz - bz))));
            double distance = firstDistance + secondDistance;
            if (!(distance > 0.0) || !Double.isFinite(distance)) {
                continue;
            }
            double score = Math.abs(coefficient) / Math.max(1.0, distance);
            candidates[candidateCount++] = new Candidate(new WavePathGeometry.Point(bx, by, bz), distance, coefficient, score);
        }
        if (profile != null) {
            profile.surfacesExamined.add(surfaces.size());
            profile.candidatesAccepted.add(candidateCount);
            if (sample) profile.candidateNanos.add(System.nanoTime() - stageStarted);
        }
        int added = 0;
        while (candidateCount > 0 && added < maxPaths - 1) {
            stageStarted = sample ? System.nanoTime() : 0L;
            int bestIndex = 0;
            double bestScore = candidates[0].score();
            for (int i = 1; i < candidateCount; i++) {
                double score = candidates[i].score();
                if (score > bestScore) {
                    bestScore = score;
                    bestIndex = i;
                }
            }
            Candidate candidate = candidates[bestIndex];
            System.arraycopy(candidates, bestIndex + 1, candidates, bestIndex, candidateCount - bestIndex - 1);
            candidates[--candidateCount] = null;
            if (sample) profile.sortNanos.add(System.nanoTime() - stageStarted);
            stageStarted = sample ? System.nanoTime() : 0L;
            double first = transmission.factor(transmitter, candidate.bounce());
            double second = transmission.factor(candidate.bounce(), receiver);
            if (sample) profile.transmissionNanos.add(System.nanoTime() - stageStarted);
            if (!(Double.isFinite(first) && first >= 0.0 && first <= 1.0 && Double.isFinite(second) && second >= 0.0 && second <= 1.0)) {
                if (profile != null) profile.rejectedTransmission.increment();
                continue;
            }
            double amplitude = sourceAmplitude * first * second * Math.abs(candidate.coefficient()) / Math.max(1.0, candidate.distance());
            if (amplitude == 0.0) {
                continue;
            }
            double inversion = candidate.coefficient() < 0.0 ? Math.PI : 0.0;
            stageStarted = sample ? System.nanoTime() : 0L;
            accumulator.add(amplitude, frequencyHz, candidate.distance() / propagationSpeed, initialPhaseRadians + inversion);
            if (sample) profile.combineNanos.add(System.nanoTime() - stageStarted);
            added++;
        }
        if (profile != null) profile.pathsAccepted.add(added);
        WaveMultipathMath.Result result = accumulator.result();
        if (sample) profile.totalNanos.add(System.nanoTime() - totalStarted);
        return new Result(result.amplitude(), result.phaseRadians(), result.power(), result.paths());
    }
}
