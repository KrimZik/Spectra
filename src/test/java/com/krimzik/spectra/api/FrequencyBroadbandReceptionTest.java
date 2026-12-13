package com.krimzik.spectra.api;

import com.krimzik.spectra.math.FrequencyMath;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyBroadbandReceptionTest {
    @Test
    void constantPathMatchesExistingReceiverFilter() {
        var random = new Random(42919);
        for (int i = 0; i < 1000; i++) {
            double center = 100.0 + random.nextDouble() * 1000.0, width = 2.0 * center * random.nextDouble();
            double frequency = 100.0 + random.nextDouble() * 1000.0, bandwidth = 2.0 * frequency * random.nextDouble(), skirt = random.nextDouble() * 200.0;
            var signal = new FrequencySignal(center, 2.0, 0.7, 300.0, width);
            int[] samples = {0};
            var result = FrequencyBroadbandReception.evaluate(signal, frequency, bandwidth, skirt, null, (hz, paths) -> {
                samples[0]++;
                paths.add(0.8, 0.03, 0.7);
            });
            assertEquals(0.64 * FrequencySpectrum.receivedPowerFraction(center, width, frequency, bandwidth, skirt), result.amplitude() * result.amplitude(), 1.0e-12);
            assertEquals(1, samples[0]);
            assertEquals(0.03, result.delay(), 0.0);
        }
    }

    @Test
    void equalDelayArrivalsCancelOrCombineAndLongDelaysAverage() {
        var signal = new FrequencySignal(1.0e9, 2.0, 0.0, 3.0e8, 1.0e8);
        var constructive = FrequencyBroadbandReception.evaluate(signal, signal.frequencyHz(), signal.bandwidthHz(), 0.0, null, (hz, paths) -> {
            paths.add(1.0, 0.03, 0.0);
            paths.add(1.0, 0.03, 0.0);
        });
        var destructive = FrequencyBroadbandReception.evaluate(signal, signal.frequencyHz(), signal.bandwidthHz(), 0.0, null, (hz, paths) -> {
            paths.add(1.0, 0.03, 0.0);
            paths.add(1.0, 0.03, Math.PI);
        });
        var averaged = FrequencyBroadbandReception.evaluate(signal, signal.frequencyHz(), signal.bandwidthHz(), 0.0, null, (hz, paths) -> {
            paths.add(1.0, 0.0, 0.0);
            paths.add(1.0, 0.001, Math.PI);
        });
        assertEquals(2.0, constructive.amplitude(), 1.0e-12);
        assertEquals(0.0, destructive.amplitude(), 1.0e-12);
        assertEquals(2.0, averaged.amplitude() * averaged.amplitude(), 1.0e-12);
    }

    @Test
    void overlappingPathsMatchIndependentComplexIntegrationAcrossSkirts() {
        var random = new Random(913);
        for (int i = 0; i < 24; i++) {
            double center = 500.0 + random.nextDouble() * 500.0, width = 100.0 + random.nextDouble() * 200.0;
            double frequency = center + (random.nextDouble() - 0.5) * width, bandwidth = 10.0 + random.nextDouble() * 200.0, skirt = 1.0 + random.nextDouble() * 50.0;
            var signal = new FrequencySignal(center, 2.0, 0.0, 300.0, width);
            double[] amplitudes = new double[4], delays = new double[4], phases = new double[4];
            for (int j = 0; j < 4; j++) {
                amplitudes[j] = random.nextDouble();
                delays[j] = random.nextDouble() * 0.08;
                phases[j] = random.nextDouble() * 6.0;
            }
            var result = FrequencyBroadbandReception.evaluate(signal, frequency, bandwidth, skirt, null, (hz, paths) -> {
                for (int j = 0; j < 4; j++) paths.add(amplitudes[j], delays[j], phases[j]);
            });
            double reference = 0.0;
            int samples = 65536;
            for (int j = 0; j < samples; j++) {
                double hz = center - width * 0.5 + (j + 0.5) * width / samples, real = 0.0, imaginary = 0.0;
                for (int k = 0; k < 4; k++) {
                    double phase = phases[k] - 2.0 * Math.PI * hz * delays[k];
                    real += amplitudes[k] * Math.cos(phase);
                    imaginary += amplitudes[k] * Math.sin(phase);
                }
                reference += (real * real + imaginary * imaginary) * FrequencySpectrum.filterGain(hz - frequency, bandwidth, skirt);
            }
            assertEquals(reference / samples, result.amplitude() * result.amplitude(), 2.0e-6);
        }
    }

    @Test
    void varyingAmplitudeIntegratesPowerRatherThanCenterAmplitude() {
        var signal = new FrequencySignal(1000.0, 2.0, 0.0, 300.0, 200.0);
        int[] samples = {0};
        var result = FrequencyBroadbandReception.evaluate(signal, 1000.0, 200.0, 0.0, new double[]{1000.0}, (hz, paths) -> {
            samples[0]++;
            paths.add(hz / 1000.0, 0.03, 0.0);
        });
        assertEquals(1.0 + 1.0 / 300.0, result.amplitude() * result.amplitude(), 5.0e-5);
        assertTrue(samples[0] > 1 && samples[0] <= 513);
        assertTrue(Double.isNaN(FrequencyBroadbandReception.evaluate(signal, 1000.0, 200.0, 0.0, null, (hz, paths) -> paths.add(Double.NaN, 0.0, 0.0)).amplitude()));
    }
    @Test
    void movingBandMatchesScaledSpectrumAndRejectsOutsideBand() {
        var random = new Random(21853);
        for (int i = 0; i < 1000; i++) {
            double center = 100.0 + random.nextDouble() * 1000.0, width = 2.0 * center * random.nextDouble();
            double scale = 0.4 + random.nextDouble() * 1.8, frequency = center * (0.5 + random.nextDouble() * 2.0);
            double bandwidth = random.nextDouble() * frequency * 2.0, skirt = random.nextDouble() * 100.0;
            var signal = new FrequencySignal(center, 2.0, 0.7, 300.0, width);
            int[] samples = {0};
            var result = FrequencyBroadbandReception.evaluateMoving(signal, frequency, bandwidth, skirt, null, (hz, paths) -> {
                samples[0]++;
                paths.add(hz * scale, 0.8, 0.03, 0.7);
            });
            double gain = FrequencySpectrum.receivedPowerFraction(center * scale, width * scale, frequency, bandwidth, skirt);
            assertEquals(0.64 * gain, result.amplitude() * result.amplitude(), 2.0e-12);
            assertTrue(result.matched() == (gain > 0.0));
            assertEquals(1, samples[0]);
        }
    }

    @Test
    void differentScalesCombinePowerAndEqualScalesRetainCoherence() {
        var signal = new FrequencySignal(1000.0, 2.0, 0.0, 300.0, 200.0);
        var mixed = FrequencyBroadbandReception.evaluateMoving(signal, 1000.0, 500.0, 0.0, null, (hz, paths) -> {
            paths.add(hz * 0.9, 1.0, 0.03, 0.0);
            paths.add(hz * 0.9, 1.0, 0.03, Math.PI);
            paths.add(hz * 1.1, 0.7, 0.03, 0.0);
        });
        assertEquals(0.7, mixed.amplitude(), 1.0e-12);
        var independent = FrequencyBroadbandReception.evaluateMoving(signal, 1000.0, 500.0, 0.0, null, (hz, paths) -> {
            paths.add(hz * 0.9, 1.0, 0.03, 0.0);
            paths.add(hz * 1.1, 1.0, 0.03, Math.PI);
        });
        assertEquals(2.0, independent.amplitude() * independent.amplitude(), 1.0e-12);
        var reflectedOnly = FrequencyBroadbandReception.evaluateMoving(signal, 1100.0, 20.0, 0.0, null, (hz, paths) -> {
            paths.add(hz * 0.8, 2.0, 0.03, 0.0);
            paths.add(hz * 1.1, 1.0, 0.04, 0.0);
        });
        assertTrue(reflectedOnly.matched());
        assertEquals(Math.sqrt(20.0 / 220.0), reflectedOnly.amplitude(), 1.0e-12);
    }

    @Test
    void varyingMovingPathPowerMatchesIndependentIntegration() {
        var signal = new FrequencySignal(1000.0, 2.0, 0.0, 300.0, 200.0);
        var result = FrequencyBroadbandReception.evaluateMoving(signal, 1000.0, 120.0, 20.0, new double[]{1000.0}, (hz, paths) -> {
            paths.add(hz * 0.9, hz / 1000.0, 0.03, 0.0);
            paths.add(hz * 0.9, 0.7, 0.031, 0.4);
            paths.add(hz * 1.1, 0.4, 0.05, 0.0);
        });
        int samples = 65536;
        double reference = 0.0;
        for (int i = 0; i < samples; i++) {
            double hz = 900.0 + (i + 0.5) * 200.0 / samples;
            double a = hz / 1000.0;
            reference += (a * a + 0.49 + 1.4 * a * Math.cos(0.4 - 2.0 * Math.PI * hz * 0.001)) * FrequencySpectrum.filterGain(hz * 0.9 - 1000.0, 120.0, 20.0);
            reference += 0.16 * FrequencySpectrum.filterGain(hz * 1.1 - 1000.0, 120.0, 20.0);
        }
        assertEquals(reference / samples, result.amplitude() * result.amplitude(), 5.0e-5);
    }

    @Test
    void changedMovingTopologyDoesNotReuseIncompatibleDopplerScale() {
        var signal = new FrequencySignal(1000.0, 2.0, 0.0, 300.0, 200.0);
        var result = FrequencyBroadbandReception.evaluateMoving(signal, 1000.0, 200.0, 0.0, new double[]{1000.0}, (hz, paths) -> paths.add(hz * (hz == 1000.0 ? 1.0 : 0.9), 1.0, 0.03, 0.0));
        assertTrue(Double.isNaN(result.amplitude()));
    }

    @Test
    void transformedMaterialKnotsTriggerIntegrationEvenWhenEmittedBandIsFlat() {
        var signal = new FrequencySignal(1000, 1, 0, 300, 200);
        var result = FrequencyBroadbandReception.evaluateMoving(signal, 1000, 400, 0, null, (hz, paths) -> {
            double amplitude = hz <= 1040 || hz >= 1060 ? 1.0 : 1.0 - 0.8 * (1.0 - Math.abs(hz - 1050.0) / 10.0);
            if (hz == 1000) paths.materialBreakpoints(new double[]{1040, 1050, 1060});
            paths.add(hz, amplitude, 0.03, 0);
        });
        double expectedPower = (180.0 + 20.0 * (1.0 + 0.2 + 0.04) / 3.0) / 200.0;
        assertEquals(expectedPower, result.amplitude() * result.amplitude(), 5.0e-5);
    }

    @Test
    void individualPowerIsIndependentOfCoherentCancellation() {
        var signal = new FrequencySignal(1000.0, 2.0, 0.0, 300.0, 200.0);
        double[] power = new double[8];
        int[] samples = {0};
        var result = FrequencyBroadbandReception.evaluateMoving(signal, 1000.0, 500.0, 0.0, null, (hz, paths) -> {
            samples[0]++;
            paths.add(hz * 0.9, 1.0, 0.03, 0.0);
            paths.add(hz * 0.9, 1.0, 0.03, Math.PI);
            paths.add(hz * 1.1, 0.7, 0.03, 0.0);
        }, false, power);
        assertEquals(0.7, result.amplitude(), 1.0e-12);
        assertEquals(1.0, power[0], 1.0e-12);
        assertEquals(1.0, power[1], 1.0e-12);
        assertEquals(0.49, power[2], 1.0e-12);
        assertEquals(1, samples[0]);
    }

    @Test
    void individualMovingPowerIncludesFilterAndFrequencyDependentLoss() {
        var signal = new FrequencySignal(1000.0, 2.0, 0.0, 300.0, 200.0);
        double[] powers = new double[8], expected = new double[3];
        var result = FrequencyBroadbandReception.evaluateMoving(signal, 1000.0, 120.0, 20.0, new double[]{1000.0}, (hz, paths) -> {
            paths.add(hz * 0.9, hz / 1000.0, 0.03, 0.0);
            paths.add(hz * 0.9, 0.7, 0.031, 0.4);
            paths.add(hz * 1.1, 0.4, 0.05, 0.0);
        }, false, powers);
        assertTrue(Double.isFinite(result.amplitude()));
        int samples = 65536;
        for (int i = 0; i < samples; i++) {
            double hz = 900.0 + (i + 0.5) * 200.0 / samples;
            double gain = FrequencySpectrum.filterGain(hz * 0.9 - 1000.0, 120.0, 20.0);
            expected[0] += hz * hz / 1.0e6 * gain;
            expected[1] += 0.49 * gain;
            expected[2] += 0.16 * FrequencySpectrum.filterGain(hz * 1.1 - 1000.0, 120.0, 20.0);
        }
        for (int i = 0; i < expected.length; i++) assertEquals(expected[i] / samples, powers[i], 5.0e-5);
    }

    @Test
    void unfilteredRangePreservesPowerAcrossDopplerScaledBands() {
        var signal = new FrequencySignal(1000.0, 2.0, 0.0, 300.0, 200.0);
        var result = FrequencyBroadbandReception.evaluateMoving(signal, 1000.0, 200.0, 0.0, null, (hz, paths) -> {
            paths.add(hz * 0.2, 1.0, 0.03, 0.0);
            paths.add(hz * 3.0, 0.5, 0.03, 0.0);
        }, true, null);
        assertEquals(1.25, result.amplitude() * result.amplitude(), 1.0e-12);
    }

    @Test
    void constantMovingGroupsMatchIndividualPowerIntegrationExactly() {
        var random = new Random(28401);
        for (int test = 0; test < 4096; test++) {
            double carrier = 915_000_000.0 + random.nextDouble() * 20_000.0;
            double width = test % 2 == 0 ? 4_000.0 : 50_000.0;
            double frequency = carrier + (random.nextDouble() - 0.5) * width * 2.0;
            double bandwidth = random.nextDouble() * width, skirt = test % 3 == 0 ? 0.0 : 2_000.0;
            var signal = new FrequencySignal(carrier, 1.0, 0.0, 299_792_458.0, width);
            int count = 1 + random.nextInt(8), groups = 1 + random.nextInt(count);
            double[] scales = new double[groups], amplitudes = new double[count], delays = new double[count], phases = new double[count];
            for (int i = 0; i < groups; i++) scales[i] = 1.0 + (random.nextDouble() - 0.5) * 2.0e-6;
            for (int i = 0; i < count; i++) {
                amplitudes[i] = random.nextDouble();
                delays[i] = random.nextDouble() * 1.0e-6;
                phases[i] = random.nextDouble() * FrequencyMath.TWO_PI;
            }

            int[] samples = {0};
            FrequencyBroadbandReception.MovingPathSampler sampler = (hz, paths) -> {
                samples[0]++;
                for (int i = 0; i < count; i++) paths.add(hz * scales[i % groups], amplitudes[i], delays[i], phases[i]);
            };
            boolean unfiltered = test % 5 == 0;
            var expected = FrequencyBroadbandReception.evaluateMoving(signal, frequency, bandwidth, skirt, null, sampler, unfiltered, new double[8]);
            var actual = FrequencyBroadbandReception.evaluateMoving(signal, frequency, bandwidth, skirt, null, sampler, unfiltered, null);
            assertEquals(expected.matched(), actual.matched());
            assertEquals(Double.doubleToLongBits(expected.amplitude()), Double.doubleToLongBits(actual.amplitude()));
            assertEquals(Double.doubleToLongBits(expected.delay()), Double.doubleToLongBits(actual.delay()));
            assertEquals(2, samples[0]);
            assertEquals(expected.center().count(), actual.center().count());
            for (int i = 0; i < actual.center().count(); i++) {
                assertEquals(expected.center().frequency(i), actual.center().frequency(i), 0.0);
                assertEquals(expected.center().amplitude(i), actual.center().amplitude(i), 0.0);
                assertEquals(expected.center().delay(i), actual.center().delay(i), 0.0);
                assertEquals(expected.center().phase(i), actual.center().phase(i), 0.0);
            }
        }
    }

}
