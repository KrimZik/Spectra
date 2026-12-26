package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencyEngine.VisualPath;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class VisualWaveArrivalSelectionTest {
    @Test
    void visualSelectionPreservesNumericRankingAndPointOrder() {
        record Component(double frequency, double amplitude, double delay, double phase) {}
        var numeric = new WaveArrivalSelection();
        var visual = new VisualWaveArrivalSelection();
        var first = new Point(1, 2, 3);
        var second = new Point(4, 5, 6);
        var frame = new WaveDiffractionPaths.Frame() {
            @Override
            public Point worldPoint(Point local) { return new Point(local.x() + 10, local.y(), local.z() - 20); }

            @Override
            public Point velocityAt(Point local) { return new Point(0, 0, 0); }
        };
        for (int limit = 1; limit <= 8; limit++) {
            numeric.reset(limit, 915000000.0);
            visual.reset(limit, 915000000.0);
            var random = new Random(123);
            for (int i = 0; i < 100; i++) {
                double frequency = 915000000.0 + i, amplitude = random.nextDouble(), delay = i * 1.0e-9, phase = i * 0.02;
                if (i % 3 == 0) {
                    numeric.acceptEdge(frequency, amplitude, delay, phase, first);
                    visual.acceptEdge(frequency, amplitude, delay, phase, first);
                } else if (i % 3 == 1) {
                    numeric.acceptPair(frequency, amplitude, delay, phase, first, second, frame);
                    visual.acceptPair(frequency, amplitude, delay, phase, first, second, frame);
                } else {
                    numeric.acceptMixed(frequency, amplitude, delay, phase, first, second, true);
                    visual.acceptMixed(frequency, amplitude, delay, phase, first, second, true);
                }
            }
            var expected = new ArrayList<Component>();
            var actual = new ArrayList<Component>();
            numeric.forEachSpectral((f, a, d, p) -> expected.add(new Component(f, a, d, p)));
            visual.forEachVisual((points, interactions, f, a, d, p) -> {
                actual.add(new Component(f, a, d, p));
                switch ((int) (f - 915000000.0) % 3) {
                    case 0 -> {
                        assertEquals(VisualPath.DIFFRACTION, interactions);
                        assertEquals(List.of(new Vec3(1, 2, 3)), points);
                    }
                    case 1 -> {
                        assertEquals(VisualPath.DIFFRACTION, interactions);
                        assertEquals(List.of(new Vec3(11, 2, -17), new Vec3(14, 5, -14)), points);
                    }
                    case 2 -> {
                        assertEquals(VisualPath.REFLECTION | VisualPath.DIFFRACTION, interactions);
                        assertEquals(List.of(new Vec3(4, 5, 6), new Vec3(1, 2, 3)), points);
                    }
                }
            });
            assertEquals(expected, actual);
        }
    }
}