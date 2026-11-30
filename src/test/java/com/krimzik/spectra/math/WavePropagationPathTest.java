package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WavePropagationPathTest {
    @Test
    void reflectionUsesSpecularImageGeometry() {
        var source = new WavePathGeometry.Point(-4.0, 2.0, 0.0);
        var receiver = new WavePathGeometry.Point(4.0, 2.0, 0.0);
        var reflection = WavePathGeometry.reflectionPoint(source, receiver, new WavePathGeometry.Point(0.0, 0.0, 0.0), new WavePathGeometry.Point(0.0, 1.0, 0.0));

        assertNotNull(reflection);
        assertEquals(0.0, reflection.x(), 1.0e-12);
        assertEquals(0.0, reflection.y(), 1.0e-12);
        assertEquals(0.0, reflection.z(), 1.0e-12);
        assertEquals(Math.sqrt(20.0) * 2.0, source.distanceTo(reflection) + receiver.distanceTo(reflection), 1.0e-12);
    }

    @Test
    void reflectionRejectsOppositeSidesOfSurface() {
        assertNull(WavePathGeometry.reflectionPoint(new WavePathGeometry.Point(0, 2, 0), new WavePathGeometry.Point(0, -2, 0), new WavePathGeometry.Point(0, 0, 0), new WavePathGeometry.Point(0, 1, 0)));
    }

    @Test
    void refractionFollowsSnellsLaw() {
        double a = Math.PI / 6.0;
        var direction = WavePathGeometry.refractedDirection(new WavePathGeometry.Point(Math.sin(a), Math.cos(a), 0), new WavePathGeometry.Point(0, 1, 0), 2.0, 1.0);
        assertNotNull(direction);
        assertEquals(0.25, direction.x(), 1.0e-12);
        assertEquals(Math.sqrt(1.0 - 0.25 * 0.25), direction.y(), 1.0e-12);
    }

    @Test
    void refractionDetectsTotalInternalReflection() {
        assertNull(WavePathGeometry.refractedDirection(new WavePathGeometry.Point(Math.sqrt(3.0) / 2.0, 0.5, 0), new WavePathGeometry.Point(0, 1, 0), 1.0, 2.0));
    }

    @Test
    void knifeEdgeLossIncreasesWithObstacleHeight() {
        double clear = WavePathGeometry.knifeEdgeLossDb(1.0, 10.0, 10.0, -4.0);
        double grazing = WavePathGeometry.knifeEdgeLossDb(1.0, 10.0, 10.0, 0.0);
        double blocked = WavePathGeometry.knifeEdgeLossDb(1.0, 10.0, 10.0, 4.0);
        assertEquals(0.0, clear);
        assertTrue(grazing > clear);
        assertTrue(blocked > grazing);
    }

    @Test
    void multipathAddsCoherentlyAndCancelsWithOppositePhase() {
        var waves = new WaveMultipathMath.Accumulator();
        waves.add(1.0, 1.0e6, 0.0, 0.0);
        waves.add(1.0, 1.0e6, 0.0, 0.0);
        assertEquals(2.0, waves.amplitude(), 1.0e-12);
        assertEquals(4.0, waves.power(), 1.0e-12);
        waves.reset();
        waves.add(1.0, 1.0e6, 0.0, 0.0);
        waves.add(1.0, 1.0e6, 0.0, Math.PI);
        assertEquals(0.0, waves.amplitude(), 1.0e-12);
        assertEquals(2, waves.result().paths());
    }
}