package com.krimzik.spectra.api.material;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FrequencySableRefractedReceptionTest {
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

    @Test
    void sharedSnapshotRejectsUnprovenCrossingsAndClearsReusableResult() {
        var start = new Vec3(0.5, 66.5, 0.3);
        var end = new Vec3(10.5, 66.5, 8.5);
        var wave = MinecraftRefractedWorldPathTest.wave();
        var valid = FrequencySableReceptionSnapshot.capture(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false), end, List.of(start), List.of());
        var hole = FrequencySableReceptionSnapshot.capture(MinecraftRefractedWorldPathTest.materialLevel(true, 4, 4, -1, -1, false, false), end, List.of(start), List.of());
        var result = new MinecraftRefractedWavePath.Result();
        double frequency = MinecraftRefractedWorldPathTest.FREQUENCY, speed = MinecraftRefractedWorldPathTest.SPEED;
        assertTrue(valid.evaluateRefractedWorld(0, 20.0, frequency, speed, true, wave, result));
        assertEquals(2, result.crossingCount());
        assertFalse(hole.evaluateRefractedWorld(0, 20.0, frequency, speed, true, wave, result));
        assertFalse(result.valid());
        assertEquals(0, result.crossingCount());
        assertTrue(valid.evaluateRefractedWorld(0, 20.0, frequency, speed, true, wave, result));
        assertFalse(valid.evaluateRefractedWorld(0, 1.0, frequency, speed, true, wave, result));
        assertFalse(result.valid());
        MinecraftRefractedWorldPathTest.configure(1.0, null);
        assertFalse(valid.evaluateRefractedWorld(0, 20.0, frequency, speed, true, wave, result));
        assertFalse(result.valid());
    }
}
