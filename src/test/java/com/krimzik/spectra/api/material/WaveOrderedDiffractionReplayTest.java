package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathSolver;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WaveOrderedDiffractionReplayTest {
    private record Arrival(double frequency, double amplitude, double delay, double phase) {}

    private static List<Arrival> arrivals(WaveArrivalSelection selection) {
        var result = new ArrayList<Arrival>();
        selection.forEachSpectral((f, a, d, p) -> result.add(new Arrival(f, a, d, p)));
        return result;
    }

    @Test
    void completeCacheReplayPreservesExactArrivalOrderAndPathLimits() {
        var random = new Random(41862);
        var captured = new WaveArrivalSelection();
        var expected = new WaveArrivalSelection();
        var actual = new WaveArrivalSelection();
        for (int iteration = 0; iteration < 4096; iteration++) {
            double frequency = 900e6 + random.nextDouble() * 30e6;
            captured.reset(1 + random.nextInt(8), frequency);
            for (int i = 0, size = random.nextInt(17); i < size; i++) captured.accept(random.nextInt(8) * 0.01, random.nextDouble() * 1e-6, i % 3 == 0 ? -0.0 : random.nextDouble());
            var paths = captured.stationaryPaths(frequency);
            for (int maxPaths = 1; maxPaths <= 8; maxPaths++) {
                expected.reset(maxPaths, frequency);
                actual.reset(maxPaths, frequency);
                paths.replay(frequency, expected);
                paths.restoreDiffraction(frequency, actual);
                assertEquals(arrivals(expected), arrivals(actual));
                assertEquals(expected.minimumAmplitude(), actual.minimumAmplitude());
                assertEquals(expected.combine(frequency, 0.1, 2e-7, 0.2), actual.combine(frequency, 0.1, 2e-7, 0.2));
            }
        }
    }

    @Test
    void restoredArrivalsStillCompeteWithLaterGroups() {
        double frequency = 915e6;
        var first = new WaveArrivalSelection();
        var second = new WaveArrivalSelection();
        var expected = new WaveArrivalSelection();
        var actual = new WaveArrivalSelection();
        first.reset(8, frequency);
        second.reset(8, frequency);
        expected.reset(8, frequency);
        actual.reset(8, frequency);
        for (int i = 0; i < 7; i++) {
            first.accept(0.1 * (i / 2 + 1), i * 1e-7, -i);
            second.accept(0.1 * (i / 2 + 1), i * 1e-7, i + 1);
        }
        var paths = first.stationaryPaths(frequency);
        paths.replay(frequency, expected);
        paths.restoreDiffraction(frequency, actual);
        second.replayInto(expected);
        second.stationaryPaths(frequency).replay(frequency, actual);
        assertEquals(arrivals(expected), arrivals(actual));
    }
    @Test
    void batchOutputPreservesScalarCombinationExactly() {
        var random = new Random(19941);
        var selection = new WaveArrivalSelection();
        var output = new WavePathSolver.BatchOutput(16);
        for (int i = 0; i < 16384; i++) {
            double frequency = 915e6 + random.nextDouble() * 30e6;
            selection.reset(1 + random.nextInt(8), frequency);
            for (int j = 0, size = random.nextInt(17); j < size; j++) selection.accept(random.nextInt(8) * 0.01, random.nextDouble() * 1e-6, random.nextDouble() * 6.0);
            double amplitude = i % 2 == 0 ? 0.0 : random.nextDouble(), delay = random.nextDouble() * 1e-6, phase = random.nextDouble() * 6.0;
            var expected = selection.combine(frequency, amplitude, delay, phase);
            int lane = i & 15;
            selection.combine(frequency, amplitude, delay, phase, output, lane);
            assertEquals(expected.paths(), output.pathsAt(lane));
            assertEquals(expected.amplitude(), output.amplitudeAt(lane));
            assertEquals(expected.phaseRadians(), output.phaseAt(lane));
            assertEquals(expected.power(), output.powerAt(lane));
        }
    }

}
