package com.krimzik.spectra.math;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;

import java.util.Objects;

public final class FrequencyDoppler {
    private FrequencyDoppler() {}

    public static double receivedFrequencyHz(double emittedFrequencyHz, double propagationSpeed, FrequencyMotionSnapshot emitter, FrequencyMotionSnapshot receiver) {
        Objects.requireNonNull(emitter);
        Objects.requireNonNull(receiver);

        if (!Double.isFinite(emittedFrequencyHz) || emittedFrequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid frequency");
        }

        if (!Double.isFinite(propagationSpeed) || propagationSpeed <= 0.0) {
            throw new IllegalArgumentException("Invalid propagation speed");
        }

        double dx = receiver.x() - emitter.x();
        double dy = receiver.y() - emitter.y();
        double dz = receiver.z() - emitter.z();

        double distance = Math.hypot(Math.hypot(dx, dy), dz);

        if (!Double.isFinite(distance)) {
            throw new IllegalArgumentException("Invalid distance");
        }

        if (distance == 0.0) {
            return emittedFrequencyHz;
        }

        return shiftedFrequency(emittedFrequencyHz, propagationSpeed, dx, dy, dz, distance, emitter.vx(), emitter.vy(), emitter.vz(), receiver.vx(), receiver.vy(), receiver.vz());
    }

    public static double receivedFrequencyHz(double emittedFrequencyHz, double propagationSpeed, double dx, double dy, double dz, double distance, double emitterVx, double emitterVy, double emitterVz, double receiverVx, double receiverVy, double receiverVz) {
        if (!(Double.isFinite(emittedFrequencyHz) && emittedFrequencyHz > 0.0 && Double.isFinite(propagationSpeed) && propagationSpeed > 0.0 && Double.isFinite(distance) && distance > 0.0)) throw new IllegalArgumentException("Invalid Doppler leg");
        return shiftedFrequency(emittedFrequencyHz, propagationSpeed, dx, dy, dz, distance, emitterVx, emitterVy, emitterVz, receiverVx, receiverVy, receiverVz);
    }

    private static double shiftedFrequency(double emittedFrequencyHz, double propagationSpeed, double dx, double dy, double dz, double distance, double emitterVx, double emitterVy, double emitterVz, double receiverVx, double receiverVy, double receiverVz) {
        double nx = dx / distance, ny = dy / distance, nz = dz / distance;
        double sourceRadial = emitterVx * nx + emitterVy * ny + emitterVz * nz;
        double receiverRadial = receiverVx * nx + receiverVy * ny + receiverVz * nz;
        if (!(Math.abs(sourceRadial) < propagationSpeed && Math.abs(receiverRadial) < propagationSpeed)) throw new IllegalArgumentException("Radial velocity exceeds supported propagation speed");
        double shifted = emittedFrequencyHz * ((propagationSpeed - receiverRadial) / (propagationSpeed - sourceRadial));
        if (!(Double.isFinite(shifted) && shifted > 0.0)) throw new IllegalArgumentException("Invalid Doppler result");
        return shifted;
    }

    public static double reflectedFrequencyHz(double emittedFrequencyHz, double propagationSpeed, FrequencyMotionSnapshot emitter, FrequencyMotionSnapshot reflector, FrequencyMotionSnapshot receiver) {
        double incident = receivedFrequencyHz(emittedFrequencyHz, propagationSpeed, emitter, reflector);
        return receivedFrequencyHz(incident, propagationSpeed, reflector, receiver);
    }
}