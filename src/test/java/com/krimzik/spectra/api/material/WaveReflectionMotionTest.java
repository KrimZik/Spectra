package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.api.FrequencyDopplerReception;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WaveReflectionMotionTest {
    @Test
    void rigidBodyPointVelocityIncludesTranslationAndRotation() {
        var origin = new Point(20000000, 64, -20000000);
        var field = StructureMotionField.fromSamples(origin, new Point(10, 20, 30), new Point(10, 20, 28), new Point(10, 20, 30), new Point(12, 20, 30));
        assertEquals(new Point(18, 20, 24), field.velocityAt(new Point(20000003, 70, -19999996)));
        assertEquals(new Point(10, 20, 30), field.velocityAt(origin));
    }

    @Test
    void independentArrivalFrequenciesProduceBeating() {
        var first = new FrequencyDopplerReception.Component(100, 1, 0, 0);
        var second = new FrequencyDopplerReception.Component(101, 1, 0, 0);
        var result = new FrequencyDopplerReception(0, 2, 0, 4, java.util.List.of(first, second), true);
        assertEquals(0.0, result.sample(0.5), 1e-12);
        assertEquals(1.0, result.sample(0.25), 1e-12);
    }
}