package com.krimzik.spectra.api.motion;

import com.krimzik.spectra.math.WavePathGeometry.Point;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StructureMotionFieldTest {
    @Test
    void packedAndPointEvaluationAgreeAtLargeCoordinates() {
        var origin = new Point(20000000, 64, -20000000);
        var field = StructureMotionField.fromSamples(origin, new Point(10, 20, 30), new Point(10, 20, 28), new Point(10, 20, 30), new Point(12, 20, 30));
        var local = new Point(20000003, 70, -19999996);
        var output = new double[6];
        field.velocityAt(local.x(), local.y(), local.z(), output, 3);
        assertEquals(new Point(18, 20, 24), field.velocityAt(local));
        assertEquals(new Point(output[3], output[4], output[5]), field.velocityAt(local));
        assertEquals(new Point(10, 20, 30), field.velocityAt(origin));
        assertFalse(field.stationary());
    }

    @Test
    void stationaryAndRotationOnlyFieldsRemainDistinct() {
        var zero = new Point(0, 0, 0);
        assertTrue(StructureMotionField.fromSamples(zero, zero, zero, zero, zero).stationary());
        var rotating = StructureMotionField.fromSamples(zero, zero, new Point(0, 0, -2), zero, new Point(2, 0, 0));
        assertFalse(rotating.stationary());
        assertEquals(new Point(6, 0, -4), rotating.velocityAt(new Point(2, 0, 3)));
    }
}