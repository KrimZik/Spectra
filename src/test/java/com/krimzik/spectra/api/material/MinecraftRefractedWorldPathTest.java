package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.FrequencyMath;
import com.krimzik.spectra.math.WaveParallelPathSolver;
import com.krimzik.spectra.math.WaveMixedPathSolver;
import com.krimzik.spectra.propagation.WaveMedium;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MinecraftRefractedWorldPathTest {
    static final double FREQUENCY = 915_000_000.0;
    static final double SPEED = 299_792_458.0;
    private boolean enabled;

    @BeforeEach
    void setup() {
        enabled = FrequencyMaterialAttenuation.enabled();

        FrequencyMaterialAttenuation.setEnabled(true);
        FrequencyMaterialRules.replaceOverrides(List.of());
        configure(0.5, null);
    }

    @AfterEach
    void cleanup() {
        FrequencyMaterialAttenuation.setEnabled(enabled);
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    static void configure(double speedFactor, FrequencyMaterialFrequencyCurve curve) {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(3.0, null, 3.0, curve, speedFactor)));
    }

    static MinecraftCombinedWavePath wave() {
        var resolver = new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), Map.of(FrequencyMaterialClassifier.STONE, new WaveMedium(3000.0, 3.0, 0.0)), List.of());
        return new MinecraftCombinedWavePath(new MinecraftMaterialPropagation(mock(ServerLevel.class)), resolver);
    }

    static FrequencyMaterialWorldSnapshot snapshot(boolean slab, int holeX, int holeZ, int obstacleX, int obstacleZ) {
        return snapshot(slab, holeX, holeZ, obstacleX, obstacleZ, false);
    }

    private static FrequencyMaterialWorldSnapshot snapshot(boolean slab, int holeX, int holeZ, int obstacleX, int obstacleZ, boolean box) {
        return snapshot(slab, holeX, holeZ, obstacleX, obstacleZ, box, false);
    }

    private static FrequencyMaterialWorldSnapshot snapshot(boolean slab, int holeX, int holeZ, int obstacleX, int obstacleZ, boolean box, boolean extraLayer) {
        var level = materialLevel(slab, holeX, holeZ, obstacleX, obstacleZ, box, extraLayer);
        return FrequencyMaterialWorldSnapshot.builder(level).includePath(new Vec3(0.25, 64.25, 0.25), new Vec3(15.75, 79.75, 15.75)).build();
    }

    static ServerLevel materialLevel(boolean slab, int holeX, int holeZ, int obstacleX, int obstacleZ, boolean box, boolean extraLayer) {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var source = mock(ServerChunkCache.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        var states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            if ((slab && x >= 4 && x < 8 && (!box || z >= 4 && z < 8) && !(x == holeX && z == holeZ)) || (x == obstacleX && z == obstacleZ)) states.set(x, y, z, Blocks.STONE.defaultBlockState());
            else if (extraLayer && x >= 8 && x < 10) states.set(x, y, z, Blocks.GLASS.defaultBlockState());
        }
        var section = mock(LevelChunkSection.class, withSettings().extraInterfaces(FrequencyMaterialSectionAccess.class));
        when(section.getStates()).thenReturn(states);
        when(section.hasOnlyAir()).thenReturn(!slab && obstacleX < 0);
        var captured = FrequencyMaterialSectionSnapshot.capture(section);
        when(((FrequencyMaterialSectionAccess) section).spectra$materialSnapshot(server)).thenReturn(captured);
        when(((FrequencyMaterialSectionAccess) section).spectra$materialSnapshotCurrent(server, captured)).thenReturn(true);
        var chunk = mock(LevelChunk.class);
        var sections = new LevelChunkSection[24];
        sections[8] = section;
        when(chunk.getSections()).thenReturn(sections);
        when(source.getChunkNow(0, 0)).thenReturn(chunk);
        return level;
    }

    static FrequencyMaterialWorldSnapshot slab() {
        return snapshot(true, -1, -1, -1, -1);
    }

    @Test
    void straightBandFactorMatchesCapturedTraversalAcrossFrequencies() {
        configure(0.5, new FrequencyMaterialFrequencyCurve(new double[]{FREQUENCY * 0.8, FREQUENCY, FREQUENCY * 1.2}, new double[]{0.7, 1.0, 1.3}));
        var snapshot = slab();
        var a = new Vec3(2.25, 66.5, 2.5);
        var b = new Vec3(12.75, 66.5, 9.5);
        for (int direction = 0; direction < 2; direction++) {
            var source = direction == 0 ? a : b;
            var receiver = direction == 0 ? b : a;
            double distance = source.distanceTo(receiver);
            double expected = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, source, receiver, FREQUENCY, distance);
            var band = StationaryBandPath.prepareStraight(snapshot, source, receiver, distance, FREQUENCY, expected);
            assertNotNull(band);
            for (int i = 0; i <= 32; i++) {
                double hz = FREQUENCY * (0.8 + 0.0125 * i);
                double factor = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, source, receiver, hz, distance);
                assertEquals(factor, band.amplitudeAt(hz), factor * 1.0e-12);
            }
        }

        double distance = a.distanceTo(b);
        double expected = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, a, b, FREQUENCY, distance);
        assertNull(StationaryBandPath.prepareStraight(snapshot, a, b, distance, FREQUENCY, expected * 0.5));
        configure(0.5, null);
        assertNull(StationaryBandPath.prepareStraight(snapshot, a, b, distance, FREQUENCY, expected));
    }

    @Test
    void bentSlabUsesActualLegLengthsForLossDelayAndPhase() {
        var snapshot = slab();
        var wave = wave();
        var start = new Vec3(0.5, 66.5, 1.5);
        var end = new Vec3(12.5, 66.5, 11.5);
        var result = new MinecraftRefractedWavePath.Result();
        assertTrue(wave.evaluateRefractedWorld(snapshot, start, end, FREQUENCY, SPEED, true, result));
        assertEquals(2, result.crossingCount());
        assertEquals(4.0, result.x(0), 0.0);
        assertEquals(8.0, result.x(1), 0.0);
        double firstZ = result.z(0), secondZ = result.z(1);
        double outer = Math.hypot(3.5, firstZ - start.z) + Math.hypot(4.5, end.z - secondZ);
        double inner = Math.hypot(4.0, secondZ - firstZ);
        double distance = outer + inner, delay = (outer + 2.0 * inner) / SPEED;
        assertEquals(distance, result.distance(), 1.0e-12);
        assertEquals(delay, result.delaySeconds(), 1.0e-20);
        assertEquals(3.0 * inner, result.attenuationDb(), 1.0e-12);
        assertEquals(0.5625, result.transmittedEnergyFraction(), 1.0e-15);
        assertEquals(2, result.boundaryCount());
        assertEquals(Math.pow(10.0, -3.0 * inner / 20.0) * 0.75, result.amplitudeFactor(), 1.0e-15);
        assertEquals(FrequencyMath.phaseAtTime(FREQUENCY, 0.0, 0.0, delay), result.phaseRadians(), 1.0e-10);
        assertTrue(Math.abs(inner - 4.0 * start.distanceTo(end) / (end.x - start.x)) > 0.1);
        assertTrue(wave.evaluateRefractedWorld(snapshot, end, start, FREQUENCY, SPEED, true, result));
        assertEquals(secondZ, result.z(0), 1.0e-12);
        assertEquals(firstZ, result.z(1), 1.0e-12);
        assertEquals(distance, result.distance(), 1.0e-12);
        assertEquals(delay, result.delaySeconds(), 1.0e-20);
        assertEquals(3.0 * inner, result.attenuationDb(), 1.0e-12);
        assertTrue(wave.evaluateRefractedWorld(snapshot, start, end, FREQUENCY, SPEED, false, result));
        assertEquals(1.0, result.transmittedEnergyFraction(), 0.0);
        assertEquals(2, result.boundaryCount());
    }

    @Test
    void finiteCrossingRejectsHoleOutsideStraightCapture() {
        var wave = wave();
        var start = new Vec3(0.5, 66.5, 0.3);
        var end = new Vec3(10.5, 66.5, 8.5);
        var result = new MinecraftRefractedWavePath.Result();
        assertTrue(wave.evaluateRefractedWorld(slab(), start, end, FREQUENCY, SPEED, true, result));
        assertEquals(4, (int) Math.floor(result.z(0)));
        var hole = snapshot(true, 4, 4, -1, -1);
        var candidate = new MinecraftRefractionCandidate();
        assertTrue(Double.isFinite(wave.factorSnapshotWithRefractionCandidate(hole, start, end, FREQUENCY, start.distanceTo(end), SPEED, candidate)));
        assertEquals(2, candidate.chain().boundaryCount());
        assertTrue(candidate.chain().solveParallelInto(new WaveParallelPathSolver(), new WaveParallelPathSolver.Path()));
        assertFalse(wave.evaluateRefractedWorld(hole, start, end, FREQUENCY, SPEED, true, result));
        assertFalse(result.valid());
        assertEquals(0, result.crossingCount());
        assertTrue(Double.isNaN(result.amplitudeFactor()));
    }

    @Test
    void actualBentLegRejectsAnAdditionalSpeedBoundary() {
        var wave = wave();
        var start = new Vec3(0.5, 66.5, 0.3);
        var end = new Vec3(9.5, 66.5, 8.2);
        var result = new MinecraftRefractedWavePath.Result();
        assertTrue(wave.evaluateRefractedWorld(slab(), start, end, FREQUENCY, SPEED, true, result));
        var obstacle = snapshot(true, -1, -1, 1, 2);
        var candidate = new MinecraftRefractionCandidate();
        assertTrue(Double.isFinite(wave.factorSnapshotWithRefractionCandidate(obstacle, start, end, FREQUENCY, start.distanceTo(end), SPEED, candidate)));
        assertEquals(2, candidate.chain().boundaryCount());
        var path = new WaveParallelPathSolver.Path();
        assertTrue(candidate.chain().solveParallelInto(new WaveParallelPathSolver(), path));
        for (int i = 0; i < path.count(); i++) assertTrue(WaveMaterialGeometry.matchesMaterialInterface(obstacle, 1, candidate.chain().cardinalPlane(i), path.x(i), path.y(i), path.z(i), candidate.materialBefore(i), candidate.materialAfter(i)));
        assertFalse(wave.evaluateRefractedWorld(obstacle, start, end, FREQUENCY, SPEED, true, result));
        assertFalse(result.valid());
    }

    @Test
    void continuousFaceSeamsRemainValidButExposedEdgesDoNot() {
        var air = FrequencyMaterialClassifier.AIR;
        var stone = FrequencyMaterialClassifier.STONE;
        var full = slab();
        var hole = snapshot(true, 4, 4, -1, -1);
        assertTrue(WaveMaterialGeometry.matchesMaterialInterface(full, 1, 4.0, 4.0, 66.5, 4.0, air, stone));
        assertTrue(WaveMaterialGeometry.matchesMaterialInterface(full, 1, 4.0, 4.0, 66.0, 4.0, air, stone));
        assertFalse(WaveMaterialGeometry.matchesMaterialInterface(hole, 1, 4.0, 4.0, 66.5, 4.0, air, stone));
        assertFalse(WaveMaterialGeometry.matchesMaterialInterface(full, 1, 4.0, 4.0, 66.5, 3.5, stone, air));
        assertFalse(WaveMaterialGeometry.matchesMaterialInterface(full, 1, 4.0, 4.01, 66.5, 3.5, air, stone));
        var result = new MinecraftRefractedWavePath.Result();
        assertTrue(wave().evaluateRefractedWorld(full, new Vec3(8.0, 66.5, 2.5), new Vec3(0.5, 66.5, 1.5), FREQUENCY, SPEED, true, result));
        assertEquals(1, result.crossingCount());
    }

    @Test
    void sameSpeedMaterialsStillContributeLossAndImpedance() {
        configure(1.0, new FrequencyMaterialFrequencyCurve(new double[]{1.0e8, 1.0e10}, new double[]{2.0, 2.0}));
        var snapshot = slab();
        var wave = wave();
        var start = new Vec3(0.5, 66.5, 1.5);
        var end = new Vec3(12.5, 66.5, 11.5);
        var result = new MinecraftRefractedWavePath.Result();
        assertTrue(wave.evaluateRefractedWorld(snapshot, start, end, FREQUENCY, SPEED, true, result));
        assertEquals(0, result.crossingCount());
        assertEquals(2, result.boundaryCount());
        assertEquals(start.distanceTo(end), result.distance(), 1.0e-12);
        assertEquals(result.distance() / SPEED, result.delaySeconds(), 1.0e-20);
        assertEquals(6.0 * result.distance() / 3.0, result.attenuationDb(), 1.0e-12);
        assertEquals(0.5625, result.transmittedEnergyFraction(), 1.0e-15);
        FrequencyMaterialAttenuation.setEnabled(false);
        assertTrue(wave.evaluateRefractedWorld(slab(), start, end, FREQUENCY, SPEED, true, result));
        assertEquals(0.0, result.attenuationDb(), 0.0);
        assertEquals(0.5625, result.transmittedEnergyFraction(), 1.0e-15);
    }

    @Test
    void nonparallelWorldFacesAreSolvedAndReplayedTogether() {
        configure(0.85, null);
        var snapshot = snapshot(true, -1, -1, -1, -1, true);
        var wave = wave();
        var start = new Vec3(1.5, 66.5, 4.3);
        var end = new Vec3(5.5, 66.5, 8.5);
        var result = new MinecraftRefractedWavePath.Result();
        assertTrue(wave.evaluateRefractedWorld(snapshot, start, end, FREQUENCY, SPEED, true, result));
        assertEquals(2, result.crossingCount());
        assertEquals(4.0, result.x(0), 0.0);
        assertEquals(8.0, result.z(1), 0.0);
        double crossingZ = result.z(0), crossingX = result.x(1);
        double inner = Math.hypot(crossingX - 4.0, 8.0 - crossingZ);
        double outer = Math.hypot(4.0 - start.x, crossingZ - start.z) + Math.hypot(end.x - crossingX, end.z - 8.0);
        assertEquals(3.0 * inner, result.attenuationDb(), 1.0e-12);
        assertEquals((outer + inner / 0.85) / SPEED, result.delaySeconds(), 1.0e-20);
        assertTrue(wave.evaluateRefractedWorld(snapshot, end, start, FREQUENCY, SPEED, true, result));
        assertEquals(crossingX, result.x(0), 1.0e-10);
        assertEquals(crossingZ, result.z(1), 1.0e-10);
    }

    @Test
    void exactLegEndpointsNeverInventAnExtraMaterialSegment() {
        var snapshot = slab();
        var wave = wave();
        var candidate = new MinecraftRefractionCandidate();
        var parallel = new WaveParallelPathSolver();
        var mixed = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var result = new MinecraftRefractedWavePath.Result();
        var start = new Vec3(0.7939144827243656, 77.6486159903268, 8.773517081304792);
        var end = new Vec3(9.05710874289299, 72.05457089715428, 2.331557640917083);
        assertTrue(wave.evaluateRefractedWorld(snapshot, start, end, FREQUENCY, SPEED, true, result));
        assertTrue(wave.evaluateRefractedWorld(snapshot, end, start, FREQUENCY, SPEED, true, result));
        var random = new Random(7810);
        for (int i = 0; i < 128; i++) {
            start = new Vec3(0.25 + random.nextDouble() * 3.5, 64.5 + random.nextDouble() * 14.0, 0.25 + random.nextDouble() * 15.0);
            end = new Vec3(8.25 + random.nextDouble() * 7.5, 64.5 + random.nextDouble() * 14.0, 0.25 + random.nextDouble() * 15.0);
            for (int direction = 0; direction < 2; direction++) {
                assertTrue(Double.isFinite(wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, start.distanceTo(end), SPEED, candidate)));
                assertTrue(candidate.chain().solveInto(parallel, mixed, path));
                assertTrue(wave.evaluateRefractedWorld(snapshot, start, end, FREQUENCY, SPEED, true, result));
                assertEquals(path.distance(), result.distance(), 1.0e-10);
                assertEquals(path.delaySeconds(), result.delaySeconds(), 1.0e-18);
                Vec3 swap = start;
                start = end;
                end = swap;
            }
        }
    }

    @Test
    void provenLayersAndUniformPathsAvoidTraversalWhileUnprovenPathsReplayOnlyWhenBent() {
        var wave = wave();
        var full = slab();
        var irregular = snapshot(true, 4, 15, -1, -1);
        var air = snapshot(false, -1, -1, -1, -1);
        var start = new Vec3(0.5, 66.5, 1.5);
        var end = new Vec3(12.5, 67.5, 11.5);
        var result = new MinecraftRefractedWavePath.Result();
        var reference = new MinecraftRefractedWavePath.Result();
        assertTrue(wave.evaluateRefractedWorld(air, start, end, FREQUENCY, SPEED, true, result));
        assertEquals(0, result.materialTraversals());
        assertTrue(wave.evaluateRefractedWorld(full, start, end, FREQUENCY, SPEED, true, result));
        assertEquals(0, result.materialTraversals());
        assertTrue(wave.evaluateRefractedWorld(irregular, start, end, FREQUENCY, SPEED, true, reference));
        assertTrue(reference.materialTraversals() >= 1 && reference.materialTraversals() <= 4);
        assertEquals(reference.distance(), result.distance(), 1.0e-10);
        assertEquals(reference.delaySeconds(), result.delaySeconds(), 1.0e-18);
        assertEquals(reference.attenuationDb(), result.attenuationDb(), 1.0e-10);
        assertEquals(reference.transmittedEnergyFraction(), result.transmittedEnergyFraction(), 1.0e-15);
        for (int i = 0; i < reference.crossingCount(); i++) {
            assertEquals(reference.x(i), result.x(i), 1.0e-10);
            assertEquals(reference.y(i), result.y(i), 1.0e-10);
            assertEquals(reference.z(i), result.z(i), 1.0e-10);
        }
        configure(1.0, new FrequencyMaterialFrequencyCurve(new double[]{1.0e8, 1.0e10}, new double[]{2.0, 2.0}));
        full = slab();
        irregular = snapshot(true, 4, 15, -1, -1);
        assertTrue(wave.evaluateRefractedWorld(full, start, end, FREQUENCY, SPEED, true, result));
        assertEquals(0, result.materialTraversals());
        assertTrue(wave.evaluateRefractedWorld(irregular, start, end, FREQUENCY, SPEED, true, reference));
        assertEquals(1, reference.materialTraversals());
        assertEquals(0, reference.crossingCount());
        assertEquals(result.attenuationDb(), reference.attenuationDb(), 1.0e-10);
        assertEquals(result.transmittedEnergyFraction(), reference.transmittedEnergyFraction(), 1.0e-15);
        assertEquals(result.distance(), reference.distance(), 1.0e-12);
        assertEquals(result.delaySeconds(), reference.delaySeconds(), 1.0e-20);
    }

    @Test
    void partialPlanarRunsAgreeWithUnprovenGeometryInBothDirections() {
        var wave = wave();
        var full = slab();
        var irregular = snapshot(true, 4, 15, -1, -1);
        var result = new MinecraftRefractedWavePath.Result();
        var reference = new MinecraftRefractedWavePath.Result();
        var random = new Random(19371);
        for (int i = 0; i < 96; i++) {
            var start = new Vec3(0.25 + random.nextDouble() * 15.0, 64.5 + random.nextDouble() * 14.0, 0.25 + random.nextDouble() * 13.0);
            var end = new Vec3(0.25 + random.nextDouble() * 15.0, 64.5 + random.nextDouble() * 14.0, 0.25 + random.nextDouble() * 13.0);
            for (int direction = 0; direction < 2; direction++) {
                assertTrue(wave.evaluateRefractedWorld(full, start, end, FREQUENCY, SPEED, true, result));
                assertEquals(0, result.materialTraversals());
                assertTrue(wave.evaluateRefractedWorld(irregular, start, end, FREQUENCY, SPEED, true, reference));
                assertEquals(result.crossingCount(), reference.crossingCount());
                assertEquals(result.boundaryCount(), reference.boundaryCount());
                assertEquals(result.distance(), reference.distance(), 1.0e-10);
                assertEquals(result.delaySeconds(), reference.delaySeconds(), 1.0e-18);
                assertEquals(result.attenuationDb(), reference.attenuationDb(), 1.0e-10);
                assertEquals(result.transmittedEnergyFraction(), reference.transmittedEnergyFraction(), 1.0e-15);
                var swap = start;
                start = end;
                end = swap;
            }
        }
    }

    @Test
    void analyticalLayersPreserveMaterialTransitionsWithinOneSpeedRun() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(3.0, null, 3.0, null, 0.5), FrequencyMaterialClassifier.GLASS, new FrequencyMaterialRules.Properties(7.0, null, 2.0, null, 0.5)));
        var full = snapshot(true, -1, -1, -1, -1, false, true);
        var irregular = snapshot(true, 4, 15, -1, -1, false, true);
        var wave = wave();
        var result = new MinecraftRefractedWavePath.Result();
        var reference = new MinecraftRefractedWavePath.Result();
        var start = new Vec3(0.5, 66.5, 1.5);
        var end = new Vec3(12.5, 67.5, 11.5);
        for (int direction = 0; direction < 2; direction++) {
            assertTrue(wave.evaluateRefractedWorld(full, start, end, FREQUENCY, SPEED, true, result));
            assertEquals(0, result.materialTraversals());
            assertEquals(2, result.crossingCount());
            assertEquals(3, result.boundaryCount());
            assertTrue(wave.evaluateRefractedWorld(irregular, start, end, FREQUENCY, SPEED, true, reference));
            assertTrue(reference.materialTraversals() >= 1 && reference.materialTraversals() <= 4);
            assertEquals(result.crossingCount(), reference.crossingCount());
            assertEquals(result.boundaryCount(), reference.boundaryCount());
            assertEquals(result.distance(), reference.distance(), 1.0e-10);
            assertEquals(result.delaySeconds(), reference.delaySeconds(), 1.0e-18);
            assertEquals(result.attenuationDb(), reference.attenuationDb(), 1.0e-10);
            assertEquals(result.transmittedEnergyFraction(), reference.transmittedEnergyFraction(), 1.0e-15);
            var swap = start;
            start = end;
            end = swap;
        }
    }

    @Test
    void unconfiguredRefractionUsesStraightLossAndBoundaries() {
        FrequencyMaterialRules.replaceOverrides(List.of());
        var snapshot = snapshot(true, 4, 15, -1, -1);
        var wave = wave();
        var start = new Vec3(0.5, 66.5, 1.5);
        var end = new Vec3(12.5, 67.5, 11.5);
        var result = new MinecraftRefractedWavePath.Result();
        assertTrue(wave.evaluateRefractedWorld(snapshot, start, end, FREQUENCY, SPEED, true, result));
        assertEquals(0, result.crossingCount());
        assertEquals(1, result.materialTraversals());
        assertEquals(start.distanceTo(end) / SPEED, result.delaySeconds(), 1.0e-20);
        assertEquals(wave.factorSnapshot(snapshot, start, end, FREQUENCY), result.amplitudeFactor(), 1.0e-12);
        assertFalse(wave.evaluateRefractedWorld(snapshot, start, new Vec3(20.5, 67.5, 11.5), FREQUENCY, SPEED, true, result));
        assertFalse(result.valid());
    }

    @Test
    void sharedRegionalProofsPreserveExactMaterialAndStrictEndpointOwnership() {
        var irregular = snapshot(true, 4, 15, -1, -1);
        var wave = wave();
        var result = new MinecraftRefractedWavePath.Result();
        var a = new Vec3(4.25, 66.25, 1.25);
        var b = new Vec3(7.75, 67.75, 2.75);
        var cell = irregular.uniformPathCell(a.x, a.y, a.z, b.x, b.y, b.z);
        assertNotNull(cell);
        assertEquals(FrequencyMaterialClassifier.STONE, cell.material());
        assertTrue(wave.evaluateRefractedWorld(irregular, a, b, FREQUENCY, SPEED, true, result));
        assertEquals(0, result.materialTraversals());
        assertEquals(a.distanceTo(b) * 3.0, result.attenuationDb(), 1.0e-10);
        assertEquals(a.distanceTo(b) / (SPEED * 0.5), result.delaySeconds(), 1.0e-18);
        var inward = irregular.uniformInteriorLeg(4.0, 66.25, 1.25, 8.0, 67.75, 2.75);
        assertNotNull(inward);
        assertEquals(FrequencyMaterialClassifier.STONE, inward.material());
        assertEquals(inward, irregular.uniformInteriorLeg(8.0, 67.75, 2.75, 4.0, 66.25, 1.25));
        assertNull(irregular.uniformPathCell(3.75, 66.25, 1.25, 4.25, 66.25, 1.25));
        assertNull(irregular.uniformInteriorLeg(4.25, 66.25, 14.75, 4.25, 66.25, 15.75));
    }

    private record MaterialSegment(ResourceLocation material, double from, double to, int axes, double loss) {}

    private static final class SegmentCollector implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
        final ArrayList<MaterialSegment> segments = new ArrayList<>();

        @Override
        public void accept(ResourceLocation material, double from, double to, int axes) {
            throw new AssertionError("Missing material loss");
        }

        @Override
        public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
            segments.add(new MaterialSegment(material, from, to, axes, loss));
        }
    }

    private static double interior(double coordinate, double other) {
        return other < coordinate && coordinate == Math.floor(coordinate) ? Math.nextDown(coordinate) : coordinate;
    }

    private static boolean referenceCollection(FrequencyMaterialWorldSnapshot world, Vec3 a, Vec3 b, SegmentCollector consumer) {
        if (a.equals(b)) return true;
        var uniform = world.uniformInteriorLeg(a.x, a.y, a.z, b.x, b.y, b.z);
        if (uniform != null) {
            consumer.acceptWithLoss(uniform.material(), 0.0, 1.0, 0, uniform.lossDbPerMeter());
            return true;
        }
        var section = world.sameSection(interior(a.x, b.x), interior(a.y, b.y), interior(a.z, b.z), interior(b.x, a.x), interior(b.y, a.y), interior(b.z, a.z));
        var layers = world.layerRuns(section);
        if (layers != null && FrequencyMaterialAttenuation.collectProvenPlanarMaterials(layers, a.x, a.y, a.z, b.x, b.y, b.z, consumer)) return true;
        FrequencyMaterialAttenuation.beginTraversalStats();
        try {
            return FrequencyMaterialAttenuation.collectValidatedSnapshotMaterials(world, a.x, a.y, a.z, b.x, b.y, b.z, consumer);
        } finally {
            FrequencyMaterialAttenuation.endTraversalStats();
        }
    }

    @Test
    void fusedInteriorCollectionMatchesPreviousShortcutsAndStrictTraversal() {
        var worlds = List.of(snapshot(false, -1, -1, -1, -1), slab(), snapshot(true, 4, 15, -1, -1), snapshot(true, -1, -1, 11, 8, true), snapshot(true, -1, -1, -1, -1, false, true));
        var random = new Random(1574L);
        var expected = new SegmentCollector();
        var actual = new SegmentCollector();
        for (var world : worlds) for (int i = 0; i < 2048; i++) {
            double ax = random.nextDouble() * 16.0, ay = 64.0 + random.nextDouble() * 16.0, az = random.nextDouble() * 16.0;
            double bx = random.nextDouble() * 16.0, by = 64.0 + random.nextDouble() * 16.0, bz = random.nextDouble() * 16.0;
            if (i % 4 == 0) { ax = Math.floor(ax); bx = Math.ceil(bx); }
            if (i % 7 == 0) { ay = 64.0; by = 80.0; }
            if (i % 11 == 0) { az = Math.floor(az); bz = Math.ceil(bz); }
            if (i % 13 == 0) bx = 20.5;
            var a = new Vec3(ax, ay, az);
            var b = new Vec3(bx, by, bz);
            for (int direction = 0; direction < 2; direction++) {
                expected.segments.clear();
                actual.segments.clear();
                assertEquals(referenceCollection(world, a, b, expected), FrequencyMaterialAttenuation.collectValidatedSnapshotMaterials(world, a.x, a.y, a.z, b.x, b.y, b.z, actual));
                assertEquals(expected.segments, actual.segments);
                var swap = a;
                a = b;
                b = swap;
            }
        }
    }

    @Test
    void missingCoverageAndRuleChangesInvalidateReusedOutput() {
        var snapshot = snapshot(false, -1, -1, -1, -1);
        var wave = wave();
        var start = new Vec3(0.5, 66.5, 1.5);
        var end = new Vec3(12.5, 66.5, 11.5);
        var result = new MinecraftRefractedWavePath.Result();
        assertTrue(wave.evaluateRefractedWorld(snapshot, start, end, FREQUENCY, SPEED, true, result));
        assertEquals(0, result.crossingCount());
        assertEquals(1.0, result.amplitudeFactor(), 0.0);
        assertFalse(wave.evaluateRefractedWorld(snapshot, start, new Vec3(20.5, 66.5, 11.5), FREQUENCY, SPEED, true, result));
        assertFalse(result.valid());
        assertTrue(Double.isNaN(result.delaySeconds()));
        assertTrue(wave.evaluateRefractedWorld(snapshot, start, end, FREQUENCY, SPEED, true, result));
        configure(0.75, null);
        assertFalse(wave.evaluateRefractedWorld(snapshot, start, end, FREQUENCY, SPEED, true, result));
        assertFalse(result.valid());
        assertTrue(wave.evaluateRefractedWorld(slab(), start, end, FREQUENCY, SPEED, true, result));
    }
}
