package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WaveLosslessRegionTest {
    @Test
    void rejectsMissingCellsAndWallEdges() {
        var from = p(1.5, 1.5, 1.5);
        var to = p(2.5, 2.5, 2.5);
        var region = WaveLosslessRegion.expand(new WavePathGeometry.Point[]{from}, new WavePathGeometry.Point[]{to}, (x, y, z) -> x >= 0 && x < 4 && y >= 0 && y < 4 && z >= 0 && z < 4 ? 0 : 1);
        assertNotNull(region);
        assertTrue(region.containsReflection(from, 4, 2.25, 2.25, to));
        assertTrue(region.containsReflection(from, 0, 2.25, 2.25, to));
        assertTrue(region.containsReflection(from, 2.25, 4, 2.25, to));
        assertTrue(region.containsReflection(from, 2.25, 2.25, 4, to));
        assertFalse(region.containsReflection(from, 4, 4, 2.25, to));
        assertFalse(region.containsReflection(from, 4, 2, 2.25, to));
        assertFalse(region.containsReflection(from, Math.nextUp(4.0), 2.25, 2.25, to));
        assertFalse(region.containsReflection(from, 5, 2.25, 2.25, to));
        var missing = WaveLosslessRegion.expand(new WavePathGeometry.Point[]{from}, new WavePathGeometry.Point[]{to}, (x, y, z) -> x >= 0 && x < 4 && y >= 0 && y < 4 && z >= 0 && z < 4 ? 0 : -1);
        assertNotNull(missing);
        assertFalse(missing.containsReflection(from, 4, 2.25, 2.25, to));
        assertNull(WaveLosslessRegion.expand(new WavePathGeometry.Point[]{from}, new WavePathGeometry.Point[]{to}, (x, y, z) -> -1));
        assertNull(WaveLosslessRegion.expand(new WavePathGeometry.Point[]{from}, new WavePathGeometry.Point[]{to}, (x, y, z) -> 1));
    }

    @Test
    void benchmarkExercisesLosslessAndFallbackReflections() throws Exception {
        var tx = new WavePathGeometry.Point[65];
        var rx = new WavePathGeometry.Point[65];
        for (int i = 0; i < tx.length; i++) {
            tx[i] = p(1.5, 1.25 + 0.001 * i, 1.5);
            rx[i] = p(2.5, 2.25 + 0.001 * i, 2.5);
        }
        var region = WaveLosslessRegion.expand(tx, rx, (x, y, z) -> x >= 0 && x < 4 && y >= 0 && y < 4 && z >= 0 && z < 4 ? 0 : 1);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(p(4, 2, 2), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 4, 4, 0.8), new WavePathSolver.Surface(p(5, 2, 2), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 4, 4, 0.7)));
        var lines = new ArrayList<String>();
        WavePathMaterialBatchBenchmark.run(surfaces, tx, rx, 915e6, 299_792_458.0, 4, 6,
                () -> new WavePathSolver.PathTransmission() {
                    @Override
                    public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) { return 1.0; }
                    @Override
                    public double reflectedFactor(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to, double first, double second) {
                        return x > 4.5 ? 0.5 : 1.0;
                    }
                }, true, region, lines::add);
        var accelerated = lines.stream().filter(line -> line.contains("mode=reflectedAir") || line.contains("mode=sharedGeometry")).toList();
        assertEquals(6, accelerated.size());
        assertTrue(accelerated.stream().allMatch(line -> line.contains("mismatches=0") && !line.contains("reflectedBypasses=0 ") && !line.contains("reflectedFallbacks=0 ")));
    }

    private static WavePathGeometry.Point p(double x, double y, double z) {
        return new WavePathGeometry.Point(x, y, z);
    }
}