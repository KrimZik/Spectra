package com.krimzik.spectra.api;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReceptionPairReuseTest {
    @Test
    void exactInputsReuseOnlyWithinTheSameScope() {
        var reuse = new ReceptionPairReuse();
        var signal = new FrequencySignal(915e6, 1.0, 0.2, 299792458.0, 4000.0);
        var motion = new FrequencyMotionSnapshot(1.0, 2.0, 3.0, 4.0, 5.0, 6.0);
        assertEquals(-1, reuse.firstSlot(1.0, 2.0, 3.0, signal, motion, 14.0, 10));
        assertEquals(10, reuse.firstSlot(1.0, 2.0, 3.0, new FrequencySignal(915e6, 1.0, 0.2, 299792458.0, 4000.0), new FrequencyMotionSnapshot(1.0, 2.0, 3.0, 4.0, 5.0, 6.0), 14.0, 11));
        assertEquals(10, reuse.firstSlot(1.0, 2.0, 3.0, signal, motion, 14.0, 12));
        assertEquals(-1, new ReceptionPairReuse().firstSlot(1.0, 2.0, 3.0, signal, motion, 14.0, 13));
    }

    @Test
    void everyPropagationInputParticipatesInMatching() {
        var reuse = new ReceptionPairReuse();
        var signal = new FrequencySignal(915e6, 1.0, 0.2, 299792458.0, 4000.0);
        var motion = new FrequencyMotionSnapshot(1.0, 2.0, 3.0, 4.0, 5.0, 6.0);
        assertEquals(-1, reuse.firstSlot(1.0, 2.0, 3.0, signal, motion, 14.0, 0));
        assertEquals(-1, reuse.firstSlot(Math.nextUp(1.0), 2.0, 3.0, signal, motion, 14.0, 1));
        assertEquals(-1, reuse.firstSlot(1.0, Math.nextUp(2.0), 3.0, signal, motion, 14.0, 2));
        assertEquals(-1, reuse.firstSlot(1.0, 2.0, Math.nextUp(3.0), signal, motion, 14.0, 3));
        assertEquals(-1, reuse.firstSlot(1.0, 2.0, 3.0, signal, motion, Math.nextUp(14.0), 4));
        assertEquals(-1, reuse.firstSlot(1.0, 2.0, 3.0, new FrequencySignal(915e6 + 1.0, 1.0, 0.2, 299792458.0, 4000.0), motion, 14.0, 5));
        assertEquals(-1, reuse.firstSlot(1.0, 2.0, 3.0, new FrequencySignal(915e6, 2.0, 0.2, 299792458.0, 4000.0), motion, 14.0, 6));
        assertEquals(-1, reuse.firstSlot(1.0, 2.0, 3.0, new FrequencySignal(915e6, 1.0, 0.3, 299792458.0, 4000.0), motion, 14.0, 7));
        assertEquals(-1, reuse.firstSlot(1.0, 2.0, 3.0, new FrequencySignal(915e6, 1.0, 0.2, 299792457.0, 4000.0), motion, 14.0, 8));
        assertEquals(-1, reuse.firstSlot(1.0, 2.0, 3.0, new FrequencySignal(915e6, 1.0, 0.2, 299792458.0, 0.0), motion, 14.0, 9));
        assertEquals(-1, reuse.firstSlot(1.0, 2.0, 3.0, signal, new FrequencyMotionSnapshot(1.0, 2.0, 3.0, 4.0, 5.0, 7.0), 14.0, 10));
        assertEquals(-1, reuse.firstSlot(1.0, 2.0, 3.0, signal, null, 14.0, 11));
        assertEquals(0, reuse.firstSlot(1.0, 2.0, 3.0, signal, motion, 14.0, 12));
    }

    @Test
    void disablesUnproductiveReuseWithoutChangingResults() {
        var reuse = new ReceptionPairReuse();
        var signal = new FrequencySignal(915e6, 1.0, 0.0, 299792458.0);
        for (int i = 0; i < 64; i++) assertEquals(-1, reuse.firstSlot(i, 0.0, 0.0, signal, null, i * i, i));
        assertEquals(-1, reuse.firstSlot(0.0, 0.0, 0.0, signal, null, 0.0, 64));
        var productive = new ReceptionPairReuse();
        assertEquals(-1, productive.firstSlot(0.0, 0.0, 0.0, signal, null, 0.0, 0));
        assertEquals(0, productive.firstSlot(0.0, 0.0, 0.0, signal, null, 0.0, 1));
        for (int i = 2; i < 128; i++) assertEquals(-1, productive.firstSlot(i, 0.0, 0.0, signal, null, i * i, i));
        assertEquals(0, productive.firstSlot(0.0, 0.0, 0.0, signal, null, 0.0, 128));
    }

    @Test
    void reusedReflectionResultsMatchIndependentEvaluation() {
        var floor = new WavePathSolver.Surface(new WavePathGeometry.Point(0.0, 0.0, 0.0), new WavePathGeometry.Point(0.0, 1.0, 0.0), new WavePathGeometry.Point(1.0, 0.0, 0.0), new WavePathGeometry.Point(0.0, 0.0, 1.0), 20.0, 20.0, 0.7);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(floor));
        var receiver = new WavePathGeometry.Point(0.0, 3.0, 0.0);
        var signal = new FrequencySignal(915e6, 1.0, 0.2, 299792458.0);
        var reuse = new ReceptionPairReuse();
        var results = new WavePathSolver.Result[256];
        int reused = 0;
        for (int i = 0; i < results.length; i++) {
            double x = 1.0 + (i & 15) * 0.1;
            var source = new WavePathGeometry.Point(x, 3.0, 0.0);
            var expected = WavePathSolver.evaluatePrepared(source, receiver, signal.frequencyHz(), signal.propagationSpeed(), signal.amplitude(), signal.phaseRadians(), 8, surfaces, (a, b) -> 1.0);
            int previous = reuse.firstSlot(x, 3.0, 0.0, signal, null, x * x, i);
            if (previous >= 0) {
                results[i] = results[previous];
                reused++;
            } else {
                results[i] = WavePathSolver.evaluatePrepared(source, receiver, signal.frequencyHz(), signal.propagationSpeed(), signal.amplitude(), signal.phaseRadians(), 8, surfaces, (a, b) -> 1.0);
            }

            assertEquals(expected.paths(), results[i].paths());
            assertEquals(expected.amplitude(), results[i].amplitude(), 0.0);
            assertEquals(expected.phaseRadians(), results[i].phaseRadians(), 0.0);
            assertEquals(expected.power(), results[i].power(), 0.0);
        }

        assertEquals(240, reused);
    }
}
