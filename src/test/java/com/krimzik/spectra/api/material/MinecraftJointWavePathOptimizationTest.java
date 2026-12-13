package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
import com.krimzik.spectra.propagation.WaveMedium;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.FREQUENCY;
import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.SPEED;
import static org.junit.jupiter.api.Assertions.*;

class MinecraftJointWavePathOptimizationTest {
    private boolean enabled;

    @BeforeEach
    void setup() {
        enabled = FrequencyMaterialAttenuation.enabled();

        FrequencyMaterialAttenuation.setEnabled(true);
        FrequencyMaterialRules.replaceOverrides(List.of());
        MinecraftRefractedWorldPathTest.configure(0.5, null);
    }

    @AfterEach
    void cleanup() {
        FrequencyMaterialAttenuation.setEnabled(enabled);
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    private record Segment(ResourceLocation material, double from, double to, int axes, double loss) {}

    private static final class Segments implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
        final ArrayList<Segment> values = new ArrayList<>();

        @Override
        public void accept(ResourceLocation material, double from, double to, int axes) {
            throw new AssertionError("Missing raw material loss");
        }

        @Override
        public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
            if (!values.isEmpty()) {
                Segment last = values.getLast();
                if (last.material.equals(material) && last.loss == loss) {
                    assertEquals(last.to, from, 1.0e-12);
                    values.set(values.size() - 1, new Segment(material, last.from, to, last.axes, loss));
                    return;
                }
            }
            values.add(new Segment(material, from, to, axes, loss));
        }
    }

    private static boolean collect(FrequencyMaterialWorldSnapshot snapshot, Vec3 a, Vec3 b, Segments segments) {
        segments.values.clear();
        return FrequencyMaterialAttenuation.collectValidatedSnapshotMaterials(snapshot, a.x, a.y, a.z, b.x, b.y, b.z, segments);
    }

    @Test
    void strictPlanarCollectionMatchesScannerAtExactEndpoints() {
        var snapshot = MinecraftRefractedWorldPathTest.slab();
        var random = new Random(1371);
        var fast = new Segments();
        var reference = new Segments();
        double[] edges = {0, 4, 8, 16};
        for (int i = 0; i < 3000; i++) {
            double ax = i % 3 == 0 ? edges[random.nextInt(edges.length)] : random.nextDouble() * 16;
            double bx = i % 5 == 0 ? edges[random.nextInt(edges.length)] : random.nextDouble() * 16;
            var a = new Vec3(ax, i % 7 == 0 ? 64 : 64.125 + random.nextDouble() * 15.75, i % 11 == 0 ? 0 : random.nextDouble() * 16);
            var b = new Vec3(bx, i % 7 == 0 ? 80 : 64.125 + random.nextDouble() * 15.75, i % 11 == 0 ? 16 : random.nextDouble() * 16);
            for (int direction = 0; direction < 2; direction++) {
                boolean solved = collect(snapshot, a, b, fast);
                boolean expected;
                FrequencyMaterialAttenuation.beginTraversalStats();
                try {
                    expected = collect(snapshot, a, b, reference);
                } finally {
                    FrequencyMaterialAttenuation.endTraversalStats();
                }
                assertEquals(expected, solved);
                if (solved) {
                    assertEquals(reference.values.size(), fast.values.size());
                    for (int j = 0; j < fast.values.size(); j++) {
                        var first = reference.values.get(j);
                        var second = fast.values.get(j);
                        assertEquals(first.material, second.material);
                        assertEquals(first.from, second.from, 1.0e-12);
                        assertEquals(first.to, second.to, 1.0e-12);
                        assertEquals(first.loss, second.loss, 0.0);
                        if (j != 0) assertEquals(first.axes, second.axes);
                    }
                }
                var swap = a;
                a = b;
                b = swap;
            }
        }
    }

    private static MinecraftJointWavePath.Geometry geometry(FrequencyMaterialWorldSnapshot snapshot) {
        return new MinecraftJointWavePath.Geometry(snapshot, null, new WaveMaterialGeometryCache.Bounds(0, 64, 0, 15, 79, 15), List.of());
    }

    private static WavePathGeometry.Point point(double x, double y, double z) { return new WavePathGeometry.Point(x, y, z); }

    private static WavePathSolver.Surface face(double x) {
        return new WavePathSolver.Surface(point(x, 66.5, 7.0), point(1, 0, 0), point(0, 1, 0), point(0, 0, 1), 7, 8, -0.5, false);
    }

    private static List<WavePathSolver.Bounce> seed(Vec3 a, Vec3 b, WavePathSolver.Surface surface) {
        return List.of(new WavePathSolver.Bounce(0, WavePathGeometry.reflectionPoint(point(a.x, a.y, a.z), point(b.x, b.y, b.z), surface.center(), surface.normal())));
    }

    private static void compare(MinecraftJointWavePath.Result first, MinecraftJointWavePath.Result second) {
        assertEquals(first.crossingCount(), second.crossingCount());
        assertEquals(first.distance(), second.distance(), 1.0e-10);
        assertEquals(first.delaySeconds(), second.delaySeconds(), 1.0e-17);
        assertEquals(first.attenuationDb(), second.attenuationDb(), 1.0e-10);
        assertEquals(first.transmittedEnergyFraction(), second.transmittedEnergyFraction(), 1.0e-12);
        assertEquals(first.reflectionCoefficient(), second.reflectionCoefficient(), 1.0e-12);
        for (int i = 0; i < first.crossingCount(); i++) {
            assertEquals(first.reflection(i), second.reflection(i));
            assertEquals(first.x(i), second.x(i), 1.0e-9);
            assertEquals(first.y(i), second.y(i), 1.0e-9);
            assertEquals(first.z(i), second.z(i), 1.0e-9);
        }
    }

    @Test
    void preparedMixedPathsReuseGeometryAndReconfigureWhenPlanesOrSpeedsChange() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var reference = new MinecraftJointWavePath.Result();
        var source = new Vec3(2.25, 66.5, 2.25);
        int proven = 0;
        for (int i = 0; i < 128; i++) {
            var surface = face(i < 64 ? 12 : 13);
            var surfaces = WavePathSolver.prepareSurfaces(List.of(surface));
            var receiver = new Vec3(2.75, 66.5, 4.25 + i * 0.03);
            var bounces = seed(source, receiver, surface);
            assertTrue(work.evaluate(geometry, resolver, surfaces, source, receiver, bounces, FREQUENCY, SPEED, true, result));
            assertEquals(i != 0 && i != 64, result.preparedGeometryReused());
            assertTrue(result.materialCollections() <= 2);
            if (result.materialCollections() == 0) proven++;
            assertEquals(6, result.provenLegs());
            assertTrue(new MinecraftJointWavePath().evaluateReference(geometry, resolver, surfaces, source, receiver, bounces, FREQUENCY, SPEED, true, reference));
            compare(result, reference);
        }
        assertTrue(proven >= 120);
        var surface = face(13);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(surface));
        var receiver = new Vec3(2.75, 66.5, 5.25);
        var bounces = seed(source, receiver, surface);
        assertTrue(work.evaluate(geometry, resolver, surfaces, source, receiver, bounces, FREQUENCY, SPEED, false, result));
        assertTrue(result.preparedGeometryReused());
        assertEquals(1.0, result.transmittedEnergyFraction(), 0.0);
        MinecraftRefractedWorldPathTest.configure(0.65, null);
        assertFalse(work.evaluate(geometry, resolver, surfaces, source, receiver, bounces, FREQUENCY, SPEED, true, result));
        assertFalse(result.valid());
        geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        assertTrue(work.evaluate(geometry, resolver, surfaces, source, receiver, bounces, FREQUENCY, SPEED, true, result));
        assertFalse(result.preparedGeometryReused());
        assertTrue(new MinecraftJointWavePath().evaluateReference(geometry, resolver, surfaces, source, receiver, bounces, FREQUENCY, SPEED, true, reference));
        compare(result, reference);
    }

    @Test
    void directAndReflectedProofsRespectFrequencyResolverAndDisabledAttenuation() {
        var curve = new FrequencyMaterialFrequencyCurve(new double[]{1.0e8, 1.0e10}, new double[]{1.0, 4.0});
        MinecraftRefractedWorldPathTest.configure(0.5, curve);
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var alternate = new MinecraftWaveMediumResolver(new WaveMedium(343, 3, 0), Map.of(), List.of());
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var reference = new MinecraftJointWavePath.Result();
        var source = new Vec3(2.25, 66.5, 2.25);
        var direct = new Vec3(13.5, 66.5, 5.25);
        for (double frequency : new double[]{1.0e8, 1.0e10, 1.0e8}) {
            assertTrue(work.evaluate(geometry, resolver, null, source, direct, List.of(), frequency, SPEED, true, result));
            assertEquals(0, result.materialCollections());
            assertTrue(new MinecraftJointWavePath().evaluate(geometry, alternate, null, source, direct, List.of(), frequency, SPEED, true, reference));
            assertTrue(work.evaluate(geometry, alternate, null, source, direct, List.of(), frequency, SPEED, true, result));
            compare(result, reference);
            assertEquals(1.0, result.transmittedEnergyFraction(), 1.0e-12);
            var surface = face(12);
            var surfaces = WavePathSolver.prepareSurfaces(List.of(surface));
            var receiver = new Vec3(2.75, 66.5, 5.25);
            assertTrue(work.evaluate(geometry, resolver, surfaces, source, receiver, seed(source, receiver, surface), frequency, SPEED, true, result));
            double innerDistance = Math.hypot(result.x(1) - result.x(0), result.z(1) - result.z(0)) + Math.hypot(result.x(4) - result.x(3), result.z(4) - result.z(3));
            assertEquals(3.0 * curve.multiplier(frequency) * innerDistance, result.attenuationDb(), 1.0e-9);
        }
        FrequencyMaterialAttenuation.setEnabled(false);
        geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        assertTrue(work.evaluate(geometry, resolver, null, source, direct, List.of(), FREQUENCY, SPEED, true, result));
        assertEquals(0.0, result.attenuationDb(), 0.0);
        assertEquals(0, result.materialCollections());
    }
}
