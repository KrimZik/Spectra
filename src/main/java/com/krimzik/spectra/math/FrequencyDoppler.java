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
        return shiftedFrequency(emittedFrequencyHz, propagationSpeed, sourceRadial, receiverRadial);
    }

    private static double shiftedFrequency(double emittedFrequencyHz, double propagationSpeed, double sourceRadial, double receiverRadial) {
        if (!(Math.abs(sourceRadial) < propagationSpeed && Math.abs(receiverRadial) < propagationSpeed)) throw new IllegalArgumentException("Radial velocity exceeds supported propagation speed");
        double shifted = emittedFrequencyHz * ((propagationSpeed - receiverRadial) / (propagationSpeed - sourceRadial));
        if (!(Double.isFinite(shifted) && shifted > 0.0)) throw new IllegalArgumentException("Invalid Doppler result");
        return shifted;
    }

    public static double legFrequencies(double frequency, double speed, WavePathGeometry.Point from, WavePathGeometry.Point to, double distance, double emitterVx, double emitterVy, double emitterVz, double receiverVx, double receiverVy, double receiverVz, double[] airFrequencies, int index) {
        if (!(Double.isFinite(frequency) && frequency > 0.0 && Double.isFinite(speed) && speed > 0.0 && Double.isFinite(distance) && distance > 0.0)) throw new IllegalArgumentException("Invalid Doppler leg");
        double nx = (to.x() - from.x()) / distance, ny = (to.y() - from.y()) / distance, nz = (to.z() - from.z()) / distance;
        double sourceRadial = emitterVx * nx + emitterVy * ny + emitterVz * nz;
        double air = shiftedFrequency(frequency, speed, sourceRadial, 0.0);
        double receiverRadial = receiverVx * nx + receiverVy * ny + receiverVz * nz;
        double received = shiftedFrequency(frequency, speed, sourceRadial, receiverRadial);
        airFrequencies[index] = air;
        return received;
    }

    public static void interactionFrequencies(double frequency, double speed, FrequencyMotionSnapshot source, FrequencyMotionSnapshot receiver, WavePathGeometry.Point interaction, WavePathGeometry.Point velocity, double first, double second, double[] output) {
        if (!(Double.isFinite(frequency) && frequency > 0.0 && Double.isFinite(speed) && speed > 0.0 && Double.isFinite(first) && first > 0.0 && Double.isFinite(second) && second > 0.0)) throw new IllegalArgumentException("Invalid Doppler legs");
        double inv = 1.0 / first;
        double nx, ny, nz;
        if (Double.isFinite(inv)) {
            nx = (interaction.x() - source.x()) * inv; ny = (interaction.y() - source.y()) * inv; nz = (interaction.z() - source.z()) * inv;
        } else {
            nx = (interaction.x() - source.x()) / first; ny = (interaction.y() - source.y()) / first; nz = (interaction.z() - source.z()) / first;
        }
        double sourceRadial = source.vx() * nx + source.vy() * ny + source.vz() * nz;
        double edgeIncoming = velocity.x() * nx + velocity.y() * ny + velocity.z() * nz;
        inv = 1.0 / second;
        if (Double.isFinite(inv)) {
            nx = (receiver.x() - interaction.x()) * inv; ny = (receiver.y() - interaction.y()) * inv; nz = (receiver.z() - interaction.z()) * inv;
        } else {
            nx = (receiver.x() - interaction.x()) / second; ny = (receiver.y() - interaction.y()) / second; nz = (receiver.z() - interaction.z()) / second;
        }
        double edgeOutgoing = velocity.x() * nx + velocity.y() * ny + velocity.z() * nz;
        double receiverRadial = receiver.vx() * nx + receiver.vy() * ny + receiver.vz() * nz;
        double incomingAir = shiftedFrequency(frequency, speed, sourceRadial, 0.0);
        double incident = shiftedFrequency(frequency, speed, sourceRadial, edgeIncoming);
        double outgoingAir = shiftedFrequency(incident, speed, edgeOutgoing, 0.0);
        double received = shiftedFrequency(incident, speed, edgeOutgoing, receiverRadial);
        output[0] = incomingAir;
        output[1] = incident;
        output[2] = outgoingAir;
        output[3] = received;
    }

    public static double reflectedFrequencyHz(double emittedFrequencyHz, double propagationSpeed, FrequencyMotionSnapshot emitter, FrequencyMotionSnapshot reflector, FrequencyMotionSnapshot receiver) {
        double incident = receivedFrequencyHz(emittedFrequencyHz, propagationSpeed, emitter, reflector);
        return receivedFrequencyHz(incident, propagationSpeed, reflector, receiver);
    }
}