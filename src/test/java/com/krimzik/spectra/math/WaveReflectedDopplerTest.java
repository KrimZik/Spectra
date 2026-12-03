package com.krimzik.spectra.math;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WaveReflectedDopplerTest {
    @Test
    void movingReflectorDoublesFirstOrderShift() {
        var endpoint = new FrequencyMotionSnapshot(10, 0, 0, 0, 0, 0);
        var approaching = new FrequencyMotionSnapshot(0, 0, 0, 10, 0, 0);
        var receding = new FrequencyMotionSnapshot(0, 0, 0, -10, 0, 0);
        assertEquals(1000.0 * 353 / 333, FrequencyDoppler.reflectedFrequencyHz(1000, 343, endpoint, approaching, endpoint), 1e-12);
        assertEquals(1000.0 * 333 / 353, FrequencyDoppler.reflectedFrequencyHz(1000, 343, endpoint, receding, endpoint), 1e-12);
    }

    @Test
    void stationaryReflectorAndCommonMotion() {
        var tx = new FrequencyMotionSnapshot(2, 1, 0, 0, 0, 0);
        var bounce = new FrequencyMotionSnapshot(0, 0, 0, 0, 0, 0);
        var rx = new FrequencyMotionSnapshot(2, -1, 0, 0, 0, 0);
        assertEquals(1000.0, FrequencyDoppler.reflectedFrequencyHz(1000, 343, tx, bounce, rx), 0.0);
        tx = new FrequencyMotionSnapshot(2, 1, 0, 4, 6, 7);
        bounce = new FrequencyMotionSnapshot(0, 0, 0, 4, 6, 7);
        rx = new FrequencyMotionSnapshot(2, -1, 0, 4, 6, 7);
        assertEquals(1000.0, FrequencyDoppler.reflectedFrequencyHz(1000, 343, tx, bounce, rx), 0.0);
    }

    @Test
    void tangentialReflectorMotionDoesNotShiftSpecularReturn() {
        var tx = new FrequencyMotionSnapshot(2, 1, 0, 0, 0, 0);
        var bounce = new FrequencyMotionSnapshot(0, 0, 0, 0, 10, 0);
        var rx = new FrequencyMotionSnapshot(2, -1, 0, 0, 0, 0);
        assertEquals(1000.0, FrequencyDoppler.reflectedFrequencyHz(1000, 343, tx, bounce, rx), 1e-12);
    }

    @Test
    void observerReportsOnlyAcceptedArrivalsWithoutChangingResult() {
        var tx = new WavePathGeometry.Point(2, 1, 0);
        var rx = new WavePathGeometry.Point(2, -1, 0);
        var surface = new WavePathSolver.Surface(new WavePathGeometry.Point(0, 0, 0), new WavePathGeometry.Point(1, 0, 0), new WavePathGeometry.Point(0, 1, 0), new WavePathGeometry.Point(0, 0, 1), 4, 4, -0.75);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(surface));
        var ids = new ArrayList<Integer>();
        var accumulator = new WaveMultipathMath.Accumulator();
        var observed = WavePathSolver.evaluatePreparedWithDirectArrival(tx, rx, 1000, 343, 1, 0.2, 4, surfaces,
                (a,b) -> 1.0, 0.5, 2.0/343, (index,x,y,z,amplitude,delay,offset) -> {
                    ids.add(index);
                    if (index >= 0) {
                        assertEquals(0.0, x, 1e-12);
                        assertEquals(0.0, y, 1e-12);
                        assertEquals(0.0, z, 1e-12);
                        assertEquals(Math.sqrt(20)/343, delay, 1e-12);
                    }
                    accumulator.add(amplitude, 1000, delay, offset);
                });
        var original = WavePathSolver.evaluatePreparedWithDirectArrival(tx, rx, 1000, 343, 1, 0.2, 4, surfaces, (a,b) -> 1.0, 0.5, 2.0/343);
        assertEquals(original, observed);
        assertEquals(List.of(-1, 0), ids);
        assertEquals(observed.amplitude(), accumulator.amplitude(), 0.0);
        ids.clear();
        var rejected = WavePathSolver.evaluatePreparedWithDirectArrival(tx, rx, 1000, 343, 1, 0.2, 4, surfaces, (a,b) -> Double.NaN, 0.5, 2.0/343, (index,x,y,z,amplitude,delay,offset) -> ids.add(index));
        assertEquals(1, rejected.paths());
        assertEquals(List.of(-1), ids);
    }
}