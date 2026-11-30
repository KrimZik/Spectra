package com.krimzik.spectra.math;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;

public final class WavePathSolver {
    public record Surface(WavePathGeometry.Point center, WavePathGeometry.Point normal,
                          WavePathGeometry.Point axisU, WavePathGeometry.Point axisV,
                          double halfWidth, double halfHeight, double reflectionCoefficient) {
        public Surface {
            Objects.requireNonNull(center);
            Objects.requireNonNull(normal);
            Objects.requireNonNull(axisU);
            Objects.requireNonNull(axisV);
            if (!(Double.isFinite(halfWidth) && halfWidth > 0.0
                    && Double.isFinite(halfHeight) && halfHeight > 0.0
                    && Double.isFinite(reflectionCoefficient) && Math.abs(reflectionCoefficient) <= 1.0)) {
                throw new IllegalArgumentException("Invalid reflection surface");
            }
            double nx = normal.x(), ny = normal.y(), nz = normal.z();
            double ux = axisU.x(), uy = axisU.y(), uz = axisU.z();
            double vx = axisV.x(), vy = axisV.y(), vz = axisV.z();
            double n2 = Math.fma(nx, nx, Math.fma(ny, ny, nz * nz));
            double u2 = Math.fma(ux, ux, Math.fma(uy, uy, uz * uz));
            double v2 = Math.fma(vx, vx, Math.fma(vy, vy, vz * vz));
            if (Math.abs(n2 - 1.0) > 1.0e-6 || Math.abs(u2 - 1.0) > 1.0e-6
                    || Math.abs(v2 - 1.0) > 1.0e-6
                    || Math.abs(Math.fma(nx, ux, Math.fma(ny, uy, nz * uz))) > 1.0e-6
                    || Math.abs(Math.fma(nx, vx, Math.fma(ny, vy, nz * vz))) > 1.0e-6
                    || Math.abs(Math.fma(ux, vx, Math.fma(uy, vy, uz * vz))) > 1.0e-6) {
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
            return String.format(Locale.ROOT,
                    "calls=%d sampled=%d directOnly=%d surfacesChecked=%d candidates=%d reflectedPaths=%d transmissionRejected=%d "
                            + "avgTotalUs=%.3f avgCandidatesUs=%.3f avgSortUs=%.3f avgTransmissionUs=%.3f avgCombineUs=%.3f",
                    evaluations.sum(), sampled, directOnly.sum(), surfacesExamined.sum(), candidatesAccepted.sum(),
                    pathsAccepted.sum(), rejectedTransmission.sum(), totalNanos.sum() * scale,
                    candidateNanos.sum() * scale, sortNanos.sum() * scale,
                    transmissionNanos.sum() * scale, combineNanos.sum() * scale);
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

    public static Result evaluate(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver,
                                  double frequencyHz, double propagationSpeed, double sourceAmplitude,
                                  double initialPhaseRadians, int maxPaths, List<Surface> surfaces,
                                  PathTransmission transmission) {
        Objects.requireNonNull(transmitter);
        Objects.requireNonNull(receiver);
        Objects.requireNonNull(surfaces);
        Objects.requireNonNull(transmission);
        if (!(Double.isFinite(frequencyHz) && frequencyHz > 0.0
                && Double.isFinite(propagationSpeed) && propagationSpeed > 0.0
                && Double.isFinite(sourceAmplitude) && sourceAmplitude >= 0.0
                && Double.isFinite(initialPhaseRadians) && maxPaths >= 1 && maxPaths <= 8)) {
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
        ArrayList<Candidate> candidates = new ArrayList<>(Math.min(64, surfaces.size()));
        for (Surface surface : surfaces) {
            if (surface.reflectionCoefficient() == 0.0) {
                continue;
            }
            WavePathGeometry.Point bounce = WavePathGeometry.reflectionPoint(transmitter, receiver, surface.center(), surface.normal());
            if (bounce == null) {
                continue;
            }
            double dx = bounce.x() - surface.center().x();
            double dy = bounce.y() - surface.center().y();
            double dz = bounce.z() - surface.center().z();
            double u = Math.fma(dx, surface.axisU().x(), Math.fma(dy, surface.axisU().y(), dz * surface.axisU().z()));
            double v = Math.fma(dx, surface.axisV().x(), Math.fma(dy, surface.axisV().y(), dz * surface.axisV().z()));
            if (Math.abs(u) > surface.halfWidth() || Math.abs(v) > surface.halfHeight()) {
                continue;
            }
            double distance = transmitter.distanceTo(bounce) + bounce.distanceTo(receiver);
            if (!(distance > 0.0) || !Double.isFinite(distance)) {
                continue;
            }
            double score = Math.abs(surface.reflectionCoefficient()) / Math.max(1.0, distance);
            candidates.add(new Candidate(bounce, distance, surface.reflectionCoefficient(), score));
        }
        if (profile != null) {
            profile.surfacesExamined.add(surfaces.size());
            profile.candidatesAccepted.add(candidates.size());
            if (sample) profile.candidateNanos.add(System.nanoTime() - stageStarted);
        }
        stageStarted = sample ? System.nanoTime() : 0L;
        candidates.sort(Comparator.comparingDouble(Candidate::score).reversed());
        if (sample) profile.sortNanos.add(System.nanoTime() - stageStarted);
        int added = 0;
        for (Candidate candidate : candidates) {
            if (added >= maxPaths - 1) {
                break;
            }
            stageStarted = sample ? System.nanoTime() : 0L;
            double first = transmission.factor(transmitter, candidate.bounce());
            double second = transmission.factor(candidate.bounce(), receiver);
            if (sample) profile.transmissionNanos.add(System.nanoTime() - stageStarted);
            if (!(Double.isFinite(first) && first >= 0.0 && first <= 1.0
                    && Double.isFinite(second) && second >= 0.0 && second <= 1.0)) {
                if (profile != null) profile.rejectedTransmission.increment();
                continue;
            }
            double amplitude = sourceAmplitude * first * second
                    * Math.abs(candidate.coefficient()) / Math.max(1.0, candidate.distance());
            if (amplitude == 0.0) {
                continue;
            }
            double inversion = candidate.coefficient() < 0.0 ? Math.PI : 0.0;
            stageStarted = sample ? System.nanoTime() : 0L;
            accumulator.add(amplitude, frequencyHz, candidate.distance() / propagationSpeed,
                    initialPhaseRadians + inversion);
            if (sample) profile.combineNanos.add(System.nanoTime() - stageStarted);
            added++;
        }
        if (profile != null) profile.pathsAccepted.add(added);
        WaveMultipathMath.Result result = accumulator.result();
        if (sample) profile.totalNanos.add(System.nanoTime() - totalStarted);
        return new Result(result.amplitude(), result.phaseRadians(), result.power(), result.paths());
    }
}
