package com.krimzik.spectra.math;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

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

    private WavePathSolver() {}

    public static Result evaluate(WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double frequencyHz, double propagationSpeed, double sourceAmplitude, double initialPhaseRadians, int maxPaths, List<Surface> surfaces, PathTransmission transmission) {
        Objects.requireNonNull(transmitter);
        Objects.requireNonNull(receiver);
        Objects.requireNonNull(surfaces);
        Objects.requireNonNull(transmission);

        if (!(Double.isFinite(frequencyHz) && frequencyHz > 0.0 && Double.isFinite(propagationSpeed) && propagationSpeed > 0.0 && Double.isFinite(sourceAmplitude) && sourceAmplitude >= 0.0 && Double.isFinite(initialPhaseRadians) && maxPaths >= 1 && maxPaths <= 8)) {
            throw new IllegalArgumentException("Invalid wave path parameters");
        }

        double directDistance = transmitter.distanceTo(receiver);
        WaveMultipathMath.Accumulator accumulator = new WaveMultipathMath.Accumulator();
        double directTransmission = transmission.factor(transmitter, receiver);
        if (Double.isFinite(directTransmission) && directTransmission >= 0.0 && directTransmission <= 1.0) {
            double directAmplitude = sourceAmplitude * directTransmission / Math.max(1.0, directDistance);
            accumulator.add(directAmplitude, frequencyHz, directDistance / propagationSpeed, initialPhaseRadians);
        }

        if (maxPaths == 1 || surfaces.isEmpty() || sourceAmplitude == 0.0) {
            WaveMultipathMath.Result result = accumulator.result();
            return new Result(result.amplitude(), result.phaseRadians(), result.power(), result.paths());
        }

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
        candidates.sort(Comparator.comparingDouble(Candidate::score).reversed());
        int added = 0;
        for (Candidate candidate : candidates) {
            if (added >= maxPaths - 1) {
                break;
            }
            double first = transmission.factor(transmitter, candidate.bounce());
            double second = transmission.factor(candidate.bounce(), receiver);
            if (!(Double.isFinite(first) && first >= 0.0 && first <= 1.0 && Double.isFinite(second) && second >= 0.0 && second <= 1.0)) {
                continue;
            }

            double amplitude = sourceAmplitude * first * second * Math.abs(candidate.coefficient()) / Math.max(1.0, candidate.distance());
            if (amplitude == 0.0) {
                continue;
            }

            double inversion = candidate.coefficient() < 0.0 ? Math.PI : 0.0;
            accumulator.add(amplitude, frequencyHz, candidate.distance() / propagationSpeed, initialPhaseRadians + inversion);
            added++;
        }

        WaveMultipathMath.Result result = accumulator.result();
        return new Result(result.amplitude(), result.phaseRadians(), result.power(), result.paths());
    }
}