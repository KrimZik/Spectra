package com.krimzik.spectra.api;

import com.krimzik.spectra.math.FrequencyMath;

import java.util.List;

public record FrequencyArrivalSnapshot(long referenceSimulationTick, double receivedAmplitude, boolean broadband, List<Arrival> arrivals) {
    public FrequencyArrivalSnapshot {
        if (referenceSimulationTick < 0) throw new IllegalArgumentException("Invalid simulation reference tick");
        arrivals = List.copyOf(arrivals);
    }

    public record Arrival(double frequencyHz, double bandwidthHz, double filteredCenterAmplitude, double delaySeconds, double phaseAtReferenceRadians) {
        public double sampleRepresentative(double elapsedSeconds) {
            return FrequencyMath.sampleSine(frequencyHz, filteredCenterAmplitude, phaseAtReferenceRadians, elapsedSeconds);
        }
    }

    public double sampleRepresentative(double elapsedSeconds) {
        if (!Double.isFinite(elapsedSeconds)) throw new IllegalArgumentException("Invalid elapsed time");
        if (!Double.isFinite(receivedAmplitude)) return Double.NaN;
        double sum = 0.0;
        for (var arrival : arrivals) sum += arrival.sampleRepresentative(elapsedSeconds);
        return sum;
    }

    public double meanSquare(double startElapsedSeconds, double durationSeconds) {
        if (broadband) throw new IllegalStateException("Broadband center components do not describe the full waveform");
        if (!Double.isFinite(startElapsedSeconds) || !Double.isFinite(durationSeconds) || durationSeconds <= 0.0) throw new IllegalArgumentException("Invalid observation window");
        if (!Double.isFinite(receivedAmplitude)) return Double.NaN;
        double center = startElapsedSeconds + durationSeconds * 0.5;
        if (!Double.isFinite(center)) throw new IllegalArgumentException("Invalid observation center");
        int count = arrivals.size();
        double[] real = new double[count], imaginary = new double[count];
        double total = 0.0;
        for (int i = 0; i < count; i++) {
            var arrival = arrivals.get(i);
            double frequency = arrival.frequencyHz();
            double phase = FrequencyMath.phaseAtTime(frequency, center, arrival.phaseAtReferenceRadians(), 0.0);
            real[i] = arrival.filteredCenterAmplitude() * Math.cos(phase);
            imaginary[i] = arrival.filteredCenterAmplitude() * Math.sin(phase);
            total += FrequencyMath.windowSelf(frequency, real[i], imaginary[i], durationSeconds);
            for (int j = 0; j < i; j++) total += FrequencyMath.windowCross(frequency, real[i], imaginary[i], arrivals.get(j).frequencyHz(), real[j], imaginary[j], durationSeconds);
        }
        if (!Double.isFinite(total)) return Double.NaN;
        return Math.max(0.0, total);
    }
}
