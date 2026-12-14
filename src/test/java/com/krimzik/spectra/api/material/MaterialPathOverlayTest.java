package com.krimzik.spectra.api.material;

import dev.ryanhcode.sable.companion.SubLevelAccess;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class MaterialPathOverlayTest {
    private static final ResourceLocation AIR = FrequencyMaterialClassifier.AIR;
    private static final ResourceLocation WATER = FrequencyMaterialClassifier.WATER;
    private static final ResourceLocation STONE = FrequencyMaterialClassifier.STONE;
    private static final ResourceLocation METAL = FrequencyMaterialClassifier.METAL;

    private record Segment(ResourceLocation material, double start, double end) {}

    private static List<Segment> merged(MaterialPathOverlay overlay) {
        List<Segment> result = new ArrayList<>();
        assertTrue(overlay.replay((material, start, end, axes) -> result.add(new Segment(material, start, end))));

        return result;
    }

    @Test
    void shipMaterialReplacesWorldAir() {
        MaterialPathOverlay overlay = new MaterialPathOverlay();
        SubLevelAccess ship = mock(SubLevelAccess.class);

        overlay.accept(AIR, 0.0, 1.0, 0);
        overlay.accept(ship, METAL, 0.25, 0.75, 1);

        assertEquals(List.of(new Segment(AIR, 0.0, 0.25), new Segment(METAL, 0.25, 0.75), new Segment(AIR, 0.75, 1.0)), merged(overlay));
    }

    @Test
    void shipMaterialCanDisplaceWater() {
        MaterialPathOverlay overlay = new MaterialPathOverlay();
        SubLevelAccess ship = mock(SubLevelAccess.class);

        overlay.accept(WATER, 0.0, 1.0, 0);
        overlay.accept(ship, METAL, 0.25, 0.75, 1);

        assertEquals(List.of(new Segment(WATER, 0.0, 0.25), new Segment(METAL, 0.25, 0.75), new Segment(WATER, 0.75, 1.0)), merged(overlay));
    }

    @Test
    void identicalOverlappingMaterialsAreMerged() {
        MaterialPathOverlay overlay = new MaterialPathOverlay();
        SubLevelAccess ship = mock(SubLevelAccess.class);

        overlay.accept(AIR, 0.0, 0.25, 0);
        overlay.accept(STONE, 0.25, 0.75, 1);
        overlay.accept(AIR, 0.75, 1.0, 1);
        overlay.accept(ship, STONE, 0.40, 0.60, 1);

        assertEquals(List.of(new Segment(AIR, 0.0, 0.25), new Segment(STONE, 0.25, 0.75), new Segment(AIR, 0.75, 1.0)), merged(overlay));
    }

    @Test
    void conflictingSolidOverlapFailsWithoutCallbacks() {
        MaterialPathOverlay overlay = new MaterialPathOverlay();
        SubLevelAccess ship = mock(SubLevelAccess.class);

        overlay.accept(AIR, 0.0, 0.25, 0);
        overlay.accept(STONE, 0.25, 0.75, 1);
        overlay.accept(AIR, 0.75, 1.0, 1);
        overlay.accept(ship, METAL, 0.40, 0.60, 1);

        List<Segment> result = new ArrayList<>();

        assertFalse(overlay.replay((material, start, end, axes) -> result.add(new Segment(material, start, end))));

        assertTrue(result.isEmpty());
    }

    @Test
    void overlappingDifferentShipsAreRejected() {
        MaterialPathOverlay overlay = new MaterialPathOverlay();

        SubLevelAccess first = mock(SubLevelAccess.class);
        SubLevelAccess second = mock(SubLevelAccess.class);

        overlay.accept(AIR, 0.0, 1.0, 0);
        overlay.accept(first, STONE, 0.2, 0.7, 1);
        overlay.accept(second, METAL, 0.5, 0.9, 1);

        assertFalse(overlay.replay((material, start, end, axes) -> fail("Unexpected partial result")));
    }

    @Test
    void workspaceResetDiscardsPreviousShipGeometry() {
        MaterialPathOverlay overlay = new MaterialPathOverlay();
        SubLevelAccess ship = mock(SubLevelAccess.class);

        overlay.accept(AIR, 0.0, 1.0, 0);
        overlay.accept(ship, METAL, 0.25, 0.75, 1);
        assertEquals(3, merged(overlay).size());

        overlay.reset();
        overlay.accept(AIR, 0.0, 1.0, 0);

        assertEquals(List.of(new Segment(AIR, 0.0, 1.0)), merged(overlay));
    }

    @Test
    void mergedShipUsesExactAttenuationInsteadOfWorldAir() {
        MaterialPathOverlay overlay = new MaterialPathOverlay();
        SubLevelAccess ship = mock(SubLevelAccess.class);

        overlay.acceptWithLoss(AIR, 0.0, 1.0, 0, 0.0);
        overlay.accept(ship, METAL, 0.25, 0.75, 1, 10.0);

        List<Double> losses = new ArrayList<>();

        FrequencyMaterialAttenuation.MaterialSegmentConsumer consumer =
                new FrequencyMaterialAttenuation.MaterialSegmentConsumer() {
                    @Override
                    public void accept(ResourceLocation material, double start, double end, int axes) {
                        fail("Missing attenuation");
                    }

                    @Override
                    public void acceptWithLoss(ResourceLocation material, double start, double end, int axes, double dbPerMeter) {
                        losses.add(dbPerMeter);
                    }
                };

        assertTrue(overlay.replayWithLoss(consumer));
        assertEquals(List.of(0.0, 10.0, 0.0), losses);
    }

    @Test
    void differentAttenuationWithinSameMaterialRemainsSeparate() {
        MaterialPathOverlay overlay = new MaterialPathOverlay();

        overlay.acceptWithLoss(STONE, 0.0, 0.5, 0, 3.0);
        overlay.acceptWithLoss(STONE, 0.5, 1.0, 1, 10.0);

        List<Double> losses = new ArrayList<>();

        FrequencyMaterialAttenuation.MaterialSegmentConsumer consumer =
                new FrequencyMaterialAttenuation.MaterialSegmentConsumer() {
                    @Override
                    public void accept(ResourceLocation material, double start, double end, int axes) {
                        fail("Missing attenuation");
                    }

                    @Override
                    public void acceptWithLoss(ResourceLocation material, double start, double end, int axes, double dbPerMeter) {
                        losses.add(dbPerMeter);
                    }
                };

        assertTrue(overlay.replayWithLoss(consumer));
        assertEquals(List.of(3.0, 10.0), losses);
    }

    @Test
    void localFrequencyReplayKeepsAdjacentIdenticalMaterialsInTheirOwnFrames() {
        var overlay = new MaterialPathOverlay();
        var first = new WaveMaterialGeometry.ShipFrame(new Object(), new dev.ryanhcode.sable.companion.math.Pose3d());
        var second = new WaveMaterialGeometry.ShipFrame(new Object(), new dev.ryanhcode.sable.companion.math.Pose3d());
        overlay.resetWithNormals();
        overlay.acceptWithLoss(AIR, 0, 1, 0, 0);
        overlay.addOrientedShip(STONE, 0.25, 0.5, 3, first, null, 0, Double.NaN);
        overlay.addOrientedShip(STONE, 0.5, 0.75, 3, second, null, 0, Double.NaN);
        var owners = new ArrayList<WaveMaterialGeometry.ShipFrame>();
        var lengths = new ArrayList<Double>();
        assertTrue(overlay.replayMaterialFrames((material, from, to, loss, owner) -> {
            owners.add(owner);
            lengths.add(to - from);
        }));
        assertEquals(4, owners.size());
        assertNull(owners.get(0));
        assertSame(first, owners.get(1));
        assertSame(second, owners.get(2));
        assertNull(owners.get(3));
        assertEquals(List.of(0.25, 0.25, 0.25, 0.25), lengths);
        assertEquals(3, merged(overlay).size());
        overlay.addOrientedShip(STONE, 0.4, 0.6, 3, second, null, 0, Double.NaN);
        assertFalse(overlay.replayMaterialFrames((material, from, to, loss, owner) -> fail("Ambiguous frame")));
    }

    @Test
    void endpointClippedShipIntervalsKeepExactMaterialsAndFrames() {
        var overlay = new MaterialPathOverlay();
        var frame = new WaveMaterialGeometry.ShipFrame(new Object(), new dev.ryanhcode.sable.companion.math.Pose3d());
        var normal = new com.krimzik.spectra.math.WavePathGeometry.Point(1, 0, 0);
        for (var bounds : new double[][]{{0.0, 0.75}, {0.25, 1.0}, {0.0, 1.0}, {0.25, 0.75}}) {
            double start = bounds[0], end = bounds[1];
            for (var world : List.of(AIR, WATER)) {
                overlay.resetWithNormals();
                overlay.acceptWithLoss(world, 0.0, 1.0, 0, 0.5);
                int index = overlay.addOrientedShip(STONE, start, end, 3.0, frame, normal, 1, 4.0);
                overlay.closeOrientedShip(index, end, normal, 1, 8.0);
                var expected = new ArrayList<Segment>();
                var expectedOwners = new ArrayList<WaveMaterialGeometry.ShipFrame>();
                var expectedLosses = new ArrayList<Double>();
                if (start > 0.0) {
                    expected.add(new Segment(world, 0.0, start));
                    expectedOwners.add(null);
                    expectedLosses.add(0.5);
                }
                expected.add(new Segment(STONE, start, end));
                expectedOwners.add(frame);
                expectedLosses.add(3.0);
                if (end < 1.0) {
                    expected.add(new Segment(world, end, 1.0));
                    expectedOwners.add(null);
                    expectedLosses.add(0.5);
                }
                var actual = new ArrayList<Segment>();
                var owners = new ArrayList<WaveMaterialGeometry.ShipFrame>();
                var losses = new ArrayList<Double>();
                assertTrue(overlay.replayMaterialFrames((material, from, to, loss, owner) -> {
                    actual.add(new Segment(material, from, to));
                    owners.add(owner);
                    losses.add(loss);
                }));
                assertEquals(expected, actual);
                assertEquals(expectedOwners, owners);
                assertEquals(expectedLosses, losses);
                assertEquals(expected, merged(overlay));
            }
        }
    }
}