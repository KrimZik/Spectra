package com.krimzik.spectra.api.material;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class MaterialOrderedReplayTest {
    private static final ResourceLocation[] MATERIALS = {FrequencyMaterialClassifier.AIR, FrequencyMaterialClassifier.WATER, FrequencyMaterialClassifier.STONE, FrequencyMaterialClassifier.METAL};

    private record Segment(ResourceLocation material, double from, double to, int axes, double loss) {}

    private static List<Segment> replay(MaterialPathOverlay overlay) {
        var result = new ArrayList<Segment>();
        assertTrue(overlay.replayWithLoss(new FrequencyMaterialAttenuation.MaterialSegmentConsumer() {
            @Override
            public void accept(ResourceLocation material, double from, double to, int axes) {
                throw new AssertionError("Missing material loss");
            }

            @Override
            public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
                result.add(new Segment(material, from, to, axes, loss));
            }
        }));
        return result;
    }

    private static List<Segment> frames(MaterialPathOverlay overlay) {
        var result = new ArrayList<Segment>();
        assertTrue(overlay.replayMaterialFrames((material, from, to, loss, owner) -> {
            assertNull(owner);
            result.add(new Segment(material, from, to, 0, loss));
        }));
        return result;
    }

    @Test
    void orderedReplayMatchesGeneralSweep() {
        var random = new Random(739204L);
        var ordered = new MaterialPathOverlay();
        var reversed = new MaterialPathOverlay();
        for (int trial = 0; trial < 4096; trial++) {
            int count = 1 + random.nextInt(80);
            var segments = new Segment[count];
            double from = 0.0;
            for (int i = 0; i < count; i++) {
                double to = i + 1 == count ? 1.0 : (i + 0.25 + random.nextDouble() * 0.5) / count;
                segments[i] = new Segment(MATERIALS[random.nextInt(MATERIALS.length)], from, to, random.nextInt(8), random.nextInt(4));
                from = to;
            }

            boolean oriented = (trial & 1) != 0;
            if (oriented) {
                ordered.resetWithNormals();
                reversed.resetWithNormals();
            } else {
                ordered.reset();
                reversed.reset();
            }

            for (int i = 0; i < count; i++) {
                var first = segments[i];
                var next = segments[count - i - 1];
                ordered.acceptWithLoss(first.material(), first.from(), first.to(), first.axes(), first.loss());
                reversed.acceptWithLoss(next.material(), next.from(), next.to(), next.axes(), next.loss());
            }

            assertEquals(replay(reversed), replay(ordered));
            if (oriented) assertEquals(frames(reversed), frames(ordered));
        }
    }

    @Test
    void unknownLossStillRejectsBeforeReplay() {
        var overlay = new MaterialPathOverlay();
        overlay.accept(FrequencyMaterialClassifier.AIR, 0.0, 0.5, 0);
        overlay.acceptWithLoss(FrequencyMaterialClassifier.STONE, 0.5, 1.0, 1, 2.0);
        assertFalse(overlay.replayWithLoss((material, from, to, axes) -> { throw new AssertionError("Partial result"); }));
        var result = new ArrayList<ResourceLocation>();
        assertTrue(overlay.replay((material, from, to, axes) -> result.add(material)));
        assertEquals(List.of(FrequencyMaterialClassifier.AIR, FrequencyMaterialClassifier.STONE), result);
    }

    @Test
    void gapsAndOverlapUseGeneralSweep() {
        var overlay = new MaterialPathOverlay();
        overlay.acceptWithLoss(FrequencyMaterialClassifier.STONE, 0.0, 0.25, 0, 1.0);
        overlay.acceptWithLoss(FrequencyMaterialClassifier.METAL, 0.75, 1.0, 1, 2.0);
        var result = new ArrayList<ResourceLocation>();
        assertTrue(overlay.replay((material, from, to, axes) -> result.add(material)));
        assertEquals(List.of(FrequencyMaterialClassifier.STONE, FrequencyMaterialClassifier.AIR, FrequencyMaterialClassifier.METAL), result);
        overlay.acceptWithLoss(FrequencyMaterialClassifier.WATER, 0.1, 0.2, 1, 0.0);
        assertFalse(overlay.replay((material, from, to, axes) -> { throw new AssertionError("Partial result"); }));
    }
}
