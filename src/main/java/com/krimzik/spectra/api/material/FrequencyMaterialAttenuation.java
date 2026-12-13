package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.MaterialAttenuationMath;
import com.krimzik.spectra.propagation.geometry.MaterialBoundaryScanner;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.DoubleSupplier;

public final class FrequencyMaterialAttenuation {
    private static volatile boolean enabled;

    private static final ThreadLocal<TraversalStats> ACTIVE_STATS = new ThreadLocal<>();
    private static final ThreadLocal<BlockPos.MutableBlockPos> BLOCK_LOOKUP_POS = ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

    private static final int CHUNK_CACHE_SIZE = 64;
    private static final ThreadLocal<ChunkLookupBatch> ACTIVE_CHUNK_BATCH = new ThreadLocal<>();

    private static final class ChunkLookupBatch {
        final long[] keys = new long[CHUNK_CACHE_SIZE];
        final LevelChunk[] chunks = new LevelChunk[CHUNK_CACHE_SIZE];

        ServerLevel level;
        int depth;

        LevelChunk get(ServerChunkCache source, int x, int z) {
            long key = ChunkPos.asLong(x, z);
            long hash = key * 0x9E3779B97F4A7C15L;
            int slot = (int) (hash ^ (hash >>> 32)) & (CHUNK_CACHE_SIZE - 1);

            LevelChunk chunk = chunks[slot];
            if (chunk != null && keys[slot] == key) {
                return chunk;
            }

            chunk = source.getChunkNow(x, z);
            keys[slot] = key;
            chunks[slot] = chunk;
            return chunk;
        }
    }

    static void beginChunkBatch(ServerLevel level) {
        Objects.requireNonNull(level);
        ChunkLookupBatch batch = ACTIVE_CHUNK_BATCH.get();
        if (batch == null) {
            batch = new ChunkLookupBatch();
            ACTIVE_CHUNK_BATCH.set(batch);
        }

        if (batch.depth == 0) {
            batch.level = level;
        }

        batch.depth++;
    }

    static void endChunkBatch() {
        ChunkLookupBatch batch = ACTIVE_CHUNK_BATCH.get();
        if (batch == null || batch.depth == 0) {
            throw new IllegalStateException("No active reception chunk batch");
        }

        if (--batch.depth == 0) {
            Arrays.fill(batch.chunks, null);
            batch.level = null;
        }
    }

    public static final class TraversalStats {
        long paths;
        long unloadedChunks;
        long sections;
        long uniformSections;
        long uniformEightRegions;
        long uniformRegions;
        long blockReads;
        long sameSectionPaths;
        long sameRegionPaths;
        long steps;
        long regionChecks;
        long regionFallbacks;
        long adaptiveRegionBypasses;
        long materialSegments;
        long twoBlockChecks;
        long twoBlockSkips;
        long twoBlockBuilds;
        long twoBlockBuildReads;
        long chunkSectionNanos;
        long gridPreparationNanos;
        long gridLookupNanos;
        long boundaryNanos;
        long attenuationNanos;
        long scannerNanos;
        MaterialProbe probe;

        @Override
        public String toString() {
            return "paths=" + paths + " unloadedChunks=" + unloadedChunks + " sections=" + sections + " uniformSections=" + uniformSections + " uniformRegions=" + uniformRegions + " blockReads=" + blockReads + " sameSectionPaths=" + sameSectionPaths + " sameRegionPaths=" + sameRegionPaths + " steps=" + steps + " regionChecks=" + regionChecks + " regionFallbacks=" + regionFallbacks + " adaptiveRegionBypasses=" + adaptiveRegionBypasses + " materialSegments=" + materialSegments + " twoBlockChecks=" + twoBlockChecks + " twoBlockSkips=" + twoBlockSkips + " twoBlockBuilds=" + twoBlockBuilds + " twoBlockBuildReads=" + twoBlockBuildReads + " uniformEightRegions=" + uniformEightRegions;
        }
    }

    private static final class MaterialProbe implements MaterialSegmentConsumer {
        MaterialSegmentConsumer delegate;
        ResourceLocation firstMaterial;
        double firstLoss;
        long segments;
        long callbackNanos;
        boolean mixed;

        @Override
        public void accept(ResourceLocation material, double from, double to, int axes) {
            delegate.accept(material, from, to, axes);
        }

        @Override
        public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
            if (segments == 0L) {
                firstMaterial = material;
                firstLoss = loss;
            } else if (!firstMaterial.equals(material) || Double.compare(firstLoss, loss) != 0) {
                mixed = true;
            }

            segments++;
            long started = System.nanoTime();

            try {
                delegate.acceptWithLoss(material, from, to, axes, loss);
            } finally {
                callbackNanos += System.nanoTime() - started;
            }
        }
    }

    public record SnapshotPathSample(double factor, boolean complete, boolean uniform, long segments, long steps, long sections, long regionChecks, long uniformSections, long uniformEightRegions, long uniformRegions, long blockReads, long totalNanos, long chunkSectionNanos, long gridPreparationNanos, long gridLookupNanos, long boundaryNanos, long attenuationNanos, long callbackNanos, long scannerNanos) {}

    public static TraversalStats beginTraversalStats() {
        if (ACTIVE_STATS.get() != null) {
            throw new IllegalStateException("Material traversal profiling already active");
        }

        TraversalStats stats = new TraversalStats();
        ACTIVE_STATS.set(stats);
        return stats;
    }

    public static void endTraversalStats() {
        ACTIVE_STATS.remove();
    }

    public static SnapshotPathSample sampleSnapshotPath(DoubleSupplier calculation) {
        Objects.requireNonNull(calculation);

        TraversalStats stats = beginTraversalStats();
        stats.probe = new MaterialProbe();

        try {
            long started = System.nanoTime();
            double factor = calculation.getAsDouble();
            long totalNanos = System.nanoTime() - started;

            MaterialProbe probe = stats.probe;

            return new SnapshotPathSample(factor, Double.isFinite(factor) && probe.segments > 0, probe.segments > 0 && !probe.mixed, probe.segments, stats.steps, stats.sections, stats.regionChecks, stats.uniformSections, stats.uniformEightRegions, stats.uniformRegions, stats.blockReads, totalNanos, stats.chunkSectionNanos, stats.gridPreparationNanos, stats.gridLookupNanos, stats.boundaryNanos, stats.attenuationNanos, probe.callbackNanos, stats.scannerNanos);
        } finally {
            endTraversalStats();
        }
    }

    private FrequencyMaterialAttenuation() {}

    @FunctionalInterface
    public interface MaterialSegmentConsumer {
        void accept(ResourceLocation material, double startFraction, double endFraction, int enteredAxes);

        default void acceptWithLoss(ResourceLocation material, double startFraction, double endFraction, int enteredAxes, double decibelsPerMeter) {
            accept(material, startFraction, endFraction, enteredAxes);
        }
    }

    @FunctionalInterface
    interface MaterialTransitionConsumer extends MaterialSegmentConsumer {
        default void finishTraversal(double endFraction) {}
    }

    static double boundaryTime(double offset, double direction, double inverseDirection) {
        return Double.isFinite(inverseDirection) ? offset * inverseDirection : offset / direction;
    }

    public static boolean enabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
    }

    public static double factor(ServerLevel level, Vec3 start, Vec3 end) {
        Objects.requireNonNull(start);
        Objects.requireNonNull(end);

        return factor(level, start.x, start.y, start.z, end.x, end.y, end.z);
    }

    static double factor(ServerLevel level, double startX, double startY, double startZ, double endX, double endY, double endZ) {
        return factor(level, startX, startY, startZ, endX, endY, endZ, false);
    }

    static double factorRelativeToAir(ServerLevel level, double startX, double startY, double startZ, double endX, double endY, double endZ) {
        return factor(level, startX, startY, startZ, endX, endY, endZ, true);
    }

    static double factorRelativeToAirWithMaterials(ServerLevel level, double startX, double startY, double startZ, double endX, double endY, double endZ, MaterialSegmentConsumer consumer) {
        Objects.requireNonNull(consumer);
        return factor(level, startX, startY, startZ, endX, endY, endZ, true, null, consumer);
    }

    static double factorWithTrace(ServerLevel level, Vec3 start, Vec3 end, FrequencyMaterialPathCache.Trace trace) {
        return factor(level, start.x, start.y, start.z, end.x, end.y, end.z, false, trace);
    }

    public static double factorWithMaterials(ServerLevel level, Vec3 start, Vec3 end, MaterialSegmentConsumer consumer) {
        Objects.requireNonNull(start);
        Objects.requireNonNull(end);
        Objects.requireNonNull(consumer);

        return factor(level, start.x, start.y, start.z, end.x, end.y, end.z, false, null, consumer);
    }

    public static double factorSnapshot(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end) {
        Objects.requireNonNull(snapshot);
        Objects.requireNonNull(start);
        Objects.requireNonNull(end);

        return scanSnapshot(snapshot, start.x, start.y, start.z, end.x, end.y, end.z, false, null);
    }

    static double factorSnapshotFrequency(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double frequencyHz, double distanceMeters) {
        if (!profilingSnapshotPath() && frequencyHz > 0.0 && Double.isFinite(frequencyHz)) {
            if (!snapshot.enabled()) return 1.0;
            var uniform = snapshot.uniformPathCell(start.x, start.y, start.z, end.x, end.y, end.z);
            if (uniform != null) {
                double distance = distanceMeters > 0.0 && Double.isFinite(distanceMeters) ? distanceMeters : MaterialAttenuationMath.distanceMeters(end.x - start.x, end.y - start.y, end.z - start.z);
                if (distance > 0.0 && Double.isFinite(distance)) {
                    if (uniform.lossDbPerMeter() == 0.0) return 1.0;
                    var lookup = FrequencyMaterialRules.frequencyLossLookup(frequencyHz);
                    if (lookup == null) lookup = FrequencyMaterialRules.activeFrequencyLookup();
                    return FrequencyMaterialRules.amplitudeFactor(uniformLoss(uniform, lookup) * distance);
                }
            }
        }

        return scanSnapshot(snapshot, start.x, start.y, start.z, end.x, end.y, end.z, false, null, distanceMeters, FrequencyMaterialRules.frequencyLossLookup(frequencyHz));
    }

    static double factorSnapshotFrequency(FrequencyMaterialWorldSnapshot snapshot, double startX, double startY, double startZ, double endX, double endY, double endZ, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss) {
        return scanSnapshot(snapshot, startX, startY, startZ, endX, endY, endZ, false, null, Double.NaN, frequencyLoss);
    }

    static double snapshotWaveLossDb(FrequencyMaterialWorldSnapshot snapshot, double startX, double startY, double startZ, double endX, double endY, double endZ, double distance, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss) {
        return snapshotWaveLossDb(snapshot, startX, startY, startZ, endX, endY, endZ, distance, frequencyLoss, false);
    }

    static double snapshotWaveLossDb(FrequencyMaterialWorldSnapshot snapshot, double startX, double startY, double startZ, double endX, double endY, double endZ, double distance, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss, boolean adaptiveRegions) {
        try {
            return scanSnapshot(snapshot, startX, startY, startZ, endX, endY, endZ, false, null, distance, frequencyLoss, true, adaptiveRegions);
        } catch (IllegalStateException exception) {
            return Double.NaN;
        }
    }

    static double waveAmplitudeFactor(double lossDb) {
        return Double.isNaN(lossDb) || lossDb < 0.0 ? Double.NaN : lossDb == Double.POSITIVE_INFINITY ? 0.0 : FrequencyMaterialRules.amplitudeFactor(lossDb);
    }

    static double factorSnapshotWavePath(FrequencyMaterialWorldSnapshot snapshot, double startX, double startY, double startZ, double bendX, double bendY, double bendZ, double endX, double endY, double endZ, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss) {
        return factorSnapshotWavePath(snapshot, startX, startY, startZ, bendX, bendY, bendZ, endX, endY, endZ, Double.NaN, Double.NaN, frequencyLoss);
    }

    static double factorSnapshotWavePath(FrequencyMaterialWorldSnapshot snapshot, double startX, double startY, double startZ, double bendX, double bendY, double bendZ, double endX, double endY, double endZ, double firstDistance, double secondDistance, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss) {
        return factorSnapshotWavePath(snapshot, startX, startY, startZ, bendX, bendY, bendZ, endX, endY, endZ, firstDistance, secondDistance, frequencyLoss, false);
    }

    static double factorSnapshotWavePath(FrequencyMaterialWorldSnapshot snapshot, double startX, double startY, double startZ, double bendX, double bendY, double bendZ, double endX, double endY, double endZ, double firstDistance, double secondDistance, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss, boolean adaptiveRegions) {
        if (!snapshot.enabled()) return 1.0;
        if (frequencyLoss == null) frequencyLoss = FrequencyMaterialRules.activeFrequencyLookup();
        double first = snapshotWaveLossDb(snapshot, startX, startY, startZ, bendX, bendY, bendZ, firstDistance, frequencyLoss, adaptiveRegions);
        if (Double.isNaN(first) || first < 0.0) return Double.NaN;
        double second = snapshotWaveLossDb(snapshot, bendX, bendY, bendZ, endX, endY, endZ, secondDistance, frequencyLoss, adaptiveRegions);
        if (Double.isNaN(second) || second < 0.0) return Double.NaN;
        return waveAmplitudeFactor(first + second);
    }

    static double factorSnapshotRelativeToAirFrequency(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double frequencyHz) {
        return scanSnapshot(snapshot, start.x, start.y, start.z, end.x, end.y, end.z, true, null, Double.NaN, FrequencyMaterialRules.frequencyLossLookup(frequencyHz));
    }

    static double factorSnapshotRelativeToAirWithMaterials(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, MaterialSegmentConsumer consumer) {
        Objects.requireNonNull(snapshot);
        Objects.requireNonNull(start);
        Objects.requireNonNull(end);
        Objects.requireNonNull(consumer);

        return scanSnapshot(snapshot, start.x, start.y, start.z, end.x, end.y, end.z, true, consumer);
    }

    public static double factorSnapshotWithMaterials(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, MaterialSegmentConsumer consumer) {
        Objects.requireNonNull(snapshot);
        Objects.requireNonNull(start);
        Objects.requireNonNull(end);
        Objects.requireNonNull(consumer);

        return scanSnapshot(snapshot, start.x, start.y, start.z, end.x, end.y, end.z, false, consumer);
    }

    static double factorSnapshotWithMaterials(FrequencyMaterialWorldSnapshot snapshot, double startX, double startY, double startZ, double endX, double endY, double endZ, boolean relativeToAir, MaterialSegmentConsumer consumer) {
        Objects.requireNonNull(snapshot);
        Objects.requireNonNull(consumer);
        return scanSnapshot(snapshot, startX, startY, startZ, endX, endY, endZ, relativeToAir, consumer);
    }

    static boolean collectSnapshotMaterials(FrequencyMaterialWorldSnapshot snapshot, double startX, double startY, double startZ, double endX, double endY, double endZ, boolean relativeToAir, MaterialSegmentConsumer consumer) {
        if (!profilingSnapshotPath()) {
            if (startX == endX && startY == endY && startZ == endZ) return true;
            var section = snapshot.sameSection(startX, startY, startZ, endX, endY, endZ);
            var uniform = section == null ? snapshot.uniformAcrossSections(startX, startY, startZ, endX, endY, endZ) : snapshot.uniformWithinSection(section, startX, startY, startZ, endX, endY, endZ);
            if (uniform != null) {
                consumer.acceptWithLoss(uniform.material(), 0.0, 1.0, 0, uniform.lossDbPerMeter());
                return true;
            }
            var layers = snapshot.layerRuns(section);
            if (layers != null && !Double.isNaN(layeredSnapshotFactor(layers, startX, startY, startZ, endX, endY, endZ, endX - startX, endY - startY, endZ - startZ, 0.0, false, relativeToAir, 0.0, consumer, null, true))) return true;
        }

        return Double.isFinite(scanSnapshot(snapshot, startX, startY, startZ, endX, endY, endZ, relativeToAir, consumer, Double.NaN, null, true));
    }

    static boolean collectValidatedSnapshotMaterials(FrequencyMaterialWorldSnapshot snapshot, double startX, double startY, double startZ, double endX, double endY, double endZ, MaterialSegmentConsumer consumer) {
        if (startX == endX && startY == endY && startZ == endZ) return true;
        if (!profilingSnapshotPath()) {
            var uniform = snapshot.uniformInteriorLeg(startX, startY, startZ, endX, endY, endZ);
            if (uniform != null) {
                consumer.acceptWithLoss(uniform.material(), 0.0, 1.0, 0, uniform.lossDbPerMeter());
                return true;
            }
            var layers = snapshot.layerRuns(snapshot.sameInteriorSection(startX, startY, startZ, endX, endY, endZ));
            if (layers != null && collectProvenPlanarMaterials(layers, startX, startY, startZ, endX, endY, endZ, consumer)) return true;
        }

        return Double.isFinite(scanSnapshot(snapshot, startX, startY, startZ, endX, endY, endZ, false, consumer, Double.NaN, null, true, false, true));
    }

    static boolean collectProvenPlanarMaterials(FrequencyMaterialSectionSnapshot.LayerRuns layers, double startX, double startY, double startZ, double endX, double endY, double endZ, MaterialSegmentConsumer consumer) {
        return !Double.isNaN(layeredSnapshotFactor(layers, startX, startY, startZ, endX, endY, endZ, endX - startX, endY - startY, endZ - startZ, 0.0, false, false, 0.0, consumer, null, true, true));
    }

    static double validatedSnapshotLegLoss(FrequencyMaterialWorldSnapshot snapshot, double startX, double startY, double startZ, double endX, double endY, double endZ, double distance, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss, MaterialSegmentConsumer consumer) {
        try {
            return scanSnapshot(snapshot, startX, startY, startZ, endX, endY, endZ, false, consumer, distance, frequencyLoss, true, false, true);
        } catch (IllegalStateException exception) {
            return Double.NaN;
        }
    }

    static double factorWithTraceAndMaterials(ServerLevel level, Vec3 start, Vec3 end, FrequencyMaterialPathCache.Trace trace, MaterialSegmentConsumer consumer) {
        Objects.requireNonNull(start);
        Objects.requireNonNull(end);
        Objects.requireNonNull(consumer);

        return factor(level, start.x, start.y, start.z, end.x, end.y, end.z, false, trace, consumer);
    }

    static double factorSnapshotWithMaterials(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, MaterialSegmentConsumer consumer, double distanceMeters) {
        return scanSnapshot(snapshot, start.x, start.y, start.z, end.x, end.y, end.z, false, consumer, distanceMeters);
    }

    static double factorSnapshotWithMaterials(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, MaterialSegmentConsumer consumer, double distanceMeters, double frequencyHz) {
        return scanSnapshot(snapshot, start.x, start.y, start.z, end.x, end.y, end.z, false, consumer, distanceMeters, FrequencyMaterialRules.frequencyLossLookup(frequencyHz));
    }

    private static double factor(ServerLevel level, double startX, double startY, double startZ, double endX, double endY, double endZ, boolean relativeToAir) {
        return factor(level, startX, startY, startZ, endX, endY, endZ, relativeToAir, null);
    }

    private static double factor(ServerLevel level, double startX, double startY, double startZ, double endX, double endY, double endZ, boolean relativeToAir, FrequencyMaterialPathCache.Trace trace) {
        return factor(level, startX, startY, startZ, endX, endY, endZ, relativeToAir, trace, null);
    }

    private static double factor(ServerLevel level, double startX, double startY, double startZ, double endX, double endY, double endZ, boolean relativeToAir, FrequencyMaterialPathCache.Trace trace, MaterialSegmentConsumer consumer) {
        return scan(level, null, startX, startY, startZ, endX, endY, endZ, relativeToAir, trace, consumer);
    }

    static boolean profilingSnapshotPath() {
        return ACTIVE_STATS.get() != null;
    }

    static double uniformLoss(FrequencyMaterialSectionSnapshot.Cell cell, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss) {
        double loss = cell.lossDbPerMeter();
        if (frequencyLoss == null || loss == 0.0) return loss;
        return cell.profileIndex() < 0 ? frequencyLoss.airLoss(loss) : frequencyLoss.loss(cell.profileIndex(), loss);
    }

    static double uniformWaveFactor(FrequencyMaterialWorldSnapshot snapshot, FrequencyMaterialSectionSnapshot.Cell cell, double frequencyHz, double distance) {
        if (!snapshot.enabled() || cell.lossDbPerMeter() == 0.0) return 1.0;
        return FrequencyMaterialRules.amplitudeFactor(uniformLoss(cell, FrequencyMaterialRules.frequencyLossLookup(frequencyHz)) * distance);
    }

    static double layeredWaveFactor(FrequencyMaterialWorldSnapshot snapshot, FrequencyMaterialWorldSnapshot.Section section, Vec3 start, Vec3 end, double frequencyHz, double distance, MaterialTransitionConsumer consumer) {
        var layers = snapshot.layerRuns(section);
        if (layers == null || !(distance > 0.0 && Double.isFinite(distance))) return Double.NaN;
        return layeredSnapshotFactor(layers, start.x, start.y, start.z, end.x, end.y, end.z, end.x - start.x, end.y - start.y, end.z - start.z, distance, snapshot.enabled(), false, 0.0, consumer, FrequencyMaterialRules.frequencyLossLookup(frequencyHz), false);
    }

    static boolean nearVoxelPlane(double start, double direction, double fraction) {
        if (direction == 0.0) return false;
        double position = Math.fma(direction, fraction, start);
        return Math.abs(position - Math.rint(position)) <= 1.0e-6;
    }

    private static double layeredSnapshotFactor(FrequencyMaterialSectionSnapshot.LayerRuns layers, double startX, double startY, double startZ, double endX, double endY, double endZ, double dx, double dy, double dz, double distance, boolean active, boolean relativeToAir, double airBaseline, MaterialSegmentConsumer consumer, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss, boolean lossOnly) {
        return layeredSnapshotFactor(layers, startX, startY, startZ, endX, endY, endZ, dx, dy, dz, distance, active, relativeToAir, airBaseline, consumer, frequencyLoss, lossOnly, false);
    }

    private static double layeredSnapshotFactor(FrequencyMaterialSectionSnapshot.LayerRuns layers, double startX, double startY, double startZ, double endX, double endY, double endZ, double dx, double dy, double dz, double distance, boolean active, boolean relativeToAir, double airBaseline, MaterialSegmentConsumer consumer, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss, boolean lossOnly, boolean strict) {
        int axis = layers.axis;
        double start = axis == 1 ? startX : axis == 2 ? startY : startZ;
        double direction = axis == 1 ? dx : axis == 2 ? dy : dz;
        int voxel = (int) Math.floor(start);
        if (strict && direction < 0.0 && start == voxel) voxel--;
        int base = voxel & ~15;
        int first = voxel & 15;
        double end = axis == 1 ? endX : axis == 2 ? endY : endZ;
        int lastVoxel = (int) Math.floor(end);
        if (strict && direction > 0.0 && end == lastVoxel) lastVoxel--;
        int last = lastVoxel - base;
        if (last < 0 || last >= 16 || (!strict && direction < 0.0 && start == voxel)) return Double.NaN;
        boolean forward = direction >= 0.0;
        double inverse = 1.0 / direction;
        if (consumer != null && first != last) {
            for (int i = first; forward ? layers.upper[i] <= last : layers.lower[i] > last;) {
                int boundary = forward ? layers.upper[i] : layers.lower[i];
                double fraction = boundaryTime(base + boundary - start, direction, inverse);
                if (!(fraction > 0.0 && fraction < 1.0)) return Double.NaN;
                if ((axis != 1 && nearVoxelPlane(startX, dx, fraction)) || (axis != 2 && nearVoxelPlane(startY, dy, fraction)) || (axis != 4 && nearVoxelPlane(startZ, dz, fraction))) return Double.NaN;
                i = forward ? boundary : boundary - 1;
            }
        }

        double loss = 0.0, t = 0.0;
        ResourceLocation previous = null;
        int enteredAxes = 0;
        for (int i = first;;) {
            var cell = layers.cells[i];
            int boundary = forward ? layers.upper[i] : layers.lower[i];
            boolean done = forward ? boundary > last : boundary <= last;
            double next = done ? 1.0 : Math.min(1.0, boundaryTime(base + boundary - start, direction, inverse));
            double materialLoss = uniformLoss(cell, frequencyLoss);
            if (next > t) {
                if (active) loss = MaterialAttenuationMath.accumulateLoss(loss, materialLoss - airBaseline, distance * (next - t));
                if (consumer != null && (!(consumer instanceof MaterialTransitionConsumer) || previous == null || !previous.equals(cell.material()))) {
                    consumer.acceptWithLoss(cell.material(), t, next, enteredAxes, materialLoss);
                    previous = cell.material();
                }
            }

            if (done || next >= 1.0) break;
            i = forward ? boundary : boundary - 1;
            t = next;
            enteredAxes = axis;
        }

        if (consumer instanceof MaterialTransitionConsumer transitions) transitions.finishTraversal(1.0);
        return !active ? lossOnly ? 0.0 : 1.0 : lossOnly ? loss : relativeToAir ? FrequencyMaterialRules.relativeAmplitudeFactor(loss) : FrequencyMaterialRules.amplitudeFactor(loss);
    }

    private static double snapshotBoundaryTime(double offset, double direction, double inverse, boolean strict) {
        return strict && offset == direction ? 1.0 : boundaryTime(offset, direction, inverse);
    }

    private static double scanSnapshot(FrequencyMaterialWorldSnapshot world, double startX, double startY, double startZ, double endX, double endY, double endZ, boolean relativeToAir, MaterialSegmentConsumer consumer) {
        return scanSnapshot(world, startX, startY, startZ, endX, endY, endZ, relativeToAir, consumer, Double.NaN);
    }

    private static double scanSnapshot(FrequencyMaterialWorldSnapshot world, double startX, double startY, double startZ, double endX, double endY, double endZ, boolean relativeToAir, MaterialSegmentConsumer consumer, double precomputedDistance) {
        return scanSnapshot(world, startX, startY, startZ, endX, endY, endZ, relativeToAir, consumer, precomputedDistance, null);
    }

    private static double scanSnapshot(FrequencyMaterialWorldSnapshot world, double startX, double startY, double startZ, double endX, double endY, double endZ, boolean relativeToAir, MaterialSegmentConsumer consumer, double precomputedDistance, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss) {
        return scanSnapshot(world, startX, startY, startZ, endX, endY, endZ, relativeToAir, consumer, precomputedDistance, frequencyLoss, false);
    }

    private static double scanSnapshot(FrequencyMaterialWorldSnapshot world, double startX, double startY, double startZ, double endX, double endY, double endZ, boolean relativeToAir, MaterialSegmentConsumer consumer, double precomputedDistance, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss, boolean lossOnly) {
        return scanSnapshot(world, startX, startY, startZ, endX, endY, endZ, relativeToAir, consumer, precomputedDistance, frequencyLoss, lossOnly, false);
    }

    private static double scanSnapshot(FrequencyMaterialWorldSnapshot world, double startX, double startY, double startZ, double endX, double endY, double endZ, boolean relativeToAir, MaterialSegmentConsumer consumer, double precomputedDistance, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss, boolean lossOnly, boolean adaptiveRegions) {
        return scanSnapshot(world, startX, startY, startZ, endX, endY, endZ, relativeToAir, consumer, precomputedDistance, frequencyLoss, lossOnly, adaptiveRegions, false);
    }

    private static double scanSnapshot(FrequencyMaterialWorldSnapshot world, double startX, double startY, double startZ, double endX, double endY, double endZ, boolean relativeToAir, MaterialSegmentConsumer consumer, double precomputedDistance, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss, boolean lossOnly, boolean adaptiveRegions, boolean strict) {
        MaterialTransitionConsumer transitionConsumer = consumer instanceof MaterialTransitionConsumer transitions ? transitions : null;
        TraversalStats stats = ACTIVE_STATS.get();
        long scannerStarted = stats == null ? 0L : System.nanoTime();

        try {
            boolean active = world.enabled();
            double airLoss = world.airLoss();

            if (stats != null) {
                stats.paths++;
                if (stats.probe != null && consumer != null) {
                    stats.probe.delegate = consumer;
                    consumer = stats.probe;
                }
            }

            boolean transitionsOnly = consumer instanceof MaterialTransitionConsumer;
            if (frequencyLoss == null && consumer == null) {
                frequencyLoss = FrequencyMaterialRules.activeFrequencyLookup();
            }
            boolean needsMaterial = consumer != null;
            ResourceLocation lastMaterial = null;

            if (!active && consumer == null) {
                return lossOnly ? 0.0 : 1.0;
            }

            double dx = endX - startX;
            double dy = endY - startY;
            double dz = endZ - startZ;

            double distance = precomputedDistance > 0.0 && Double.isFinite(precomputedDistance) ? precomputedDistance : MaterialAttenuationMath.distanceMeters(dx, dy, dz);
            if (!(distance > 0.0) || !Double.isFinite(distance)) {
                return lossOnly ? 0.0 : 1.0;
            }

            if (stats == null && (consumer == null || transitionsOnly)) {
                var singleSection = world.sameSection(startX, startY, startZ, endX, endY, endZ);
                double baseline = relativeToAir ? frequencyLoss == null ? world.effectiveAirLoss() : frequencyLoss.airLoss(world.effectiveAirLoss()) : 0.0;
                var uniform = singleSection == null ? world.uniformAcrossSections(startX, startY, startZ, endX, endY, endZ) : world.uniformWithinSection(singleSection, startX, startY, startZ, endX, endY, endZ);
                if (uniform != null) {
                    double materialLoss = uniformLoss(uniform, frequencyLoss);
                    if (transitionConsumer != null) {
                        transitionConsumer.acceptWithLoss(uniform.material(), 0.0, 1.0, 0, materialLoss);
                        transitionConsumer.finishTraversal(1.0);
                    }

                    double totalLoss = active ? (materialLoss - baseline) * distance : 0.0;
                    return lossOnly ? totalLoss : relativeToAir ? FrequencyMaterialRules.relativeAmplitudeFactor(totalLoss) : FrequencyMaterialRules.amplitudeFactor(totalLoss);
                }

                if (singleSection != null) {
                    var sectionSnapshot = singleSection.snapshot();
                    if (consumer == null && sectionSnapshot != null && Double.isFinite(sectionSnapshot.sectionLoss()) && (frequencyLoss == null || sectionSnapshot.sectionProfileIndex() >= 0)) {
                        double materialLoss = frequencyLoss == null ? sectionSnapshot.sectionLoss() : frequencyLoss.loss(sectionSnapshot.sectionProfileIndex(), sectionSnapshot.sectionLoss());
                        double totalLoss = (materialLoss - baseline) * distance;
                        return lossOnly ? totalLoss : relativeToAir ? FrequencyMaterialRules.relativeAmplitudeFactor(totalLoss) : FrequencyMaterialRules.amplitudeFactor(totalLoss);
                    }

                    var layers = world.layerRuns(singleSection);
                    if (layers != null) {
                        double layered = layeredSnapshotFactor(layers, startX, startY, startZ, endX, endY, endZ, dx, dy, dz, distance, active, relativeToAir, baseline, transitionConsumer, frequencyLoss, lossOnly);
                        if (!Double.isNaN(layered)) return layered;
                    }
                }
            }

            boolean shortVoxelPath = adaptiveRegions && lossOnly && consumer == null && distance <= 8.0;
            int sx = Double.compare(dx, 0.0);
            int sy = Double.compare(dy, 0.0);
            int sz = Double.compare(dz, 0.0);

            double inverseX = 1.0 / dx;
            double inverseY = 1.0 / dy;
            double inverseZ = 1.0 / dz;

            int x = (int) Math.floor(startX);
            int y = (int) Math.floor(startY);
            int z = (int) Math.floor(startZ);
            if (strict) {
                if (dx < 0.0 && startX == x) x--;
                if (dy < 0.0 && startY == y) y--;
                if (dz < 0.0 && startZ == z) z--;
            }

            int endVoxelX = (int) Math.floor(endX);
            int endVoxelY = (int) Math.floor(endY);
            int endVoxelZ = (int) Math.floor(endZ);

            int cachedChunkX = Integer.MIN_VALUE;
            int cachedChunkZ = Integer.MIN_VALUE;
            int cachedSectionY = Integer.MIN_VALUE;

            FrequencyMaterialWorldSnapshot.Chunk chunk = null;
            FrequencyMaterialSectionSnapshot section = null;
            FrequencyMaterialSectionSnapshot.MaterialGrid grid = null;

            boolean chunkAvailable = false;
            boolean emptySection = false;
            double uniformSectionLoss = Double.NaN;
            ResourceLocation uniformSectionMaterial = null;

            int uniformSectionProfileIndex = 0;
            int lastPaletteId = -1;
            double lastPaletteLoss = Double.NaN;
            ResourceLocation lastPaletteMaterial = null;
            int minY = world.minY();
            int maxY = world.maxY();
            int baseSectionY = minY >> 4;

            double effectiveAirLoss = frequencyLoss == null ? world.effectiveAirLoss() : frequencyLoss.airLoss(world.effectiveAirLoss());
            double scaledAirLoss = frequencyLoss == null ? airLoss : frequencyLoss.airLoss(airLoss);
            double airBaseline = relativeToAir ? effectiveAirLoss : 0.0;
            double t = 0.0;
            double loss = 0.0;
            int enteredAxes = 0;

            while (t < 1.0) {
                if (stats != null) {
                    stats.steps++;
                }

                int chunkX = x >> 4;
                int chunkZ = z >> 4;

                if (chunkX != cachedChunkX || chunkZ != cachedChunkZ) {
                    long lookupStarted = stats == null ? 0L : System.nanoTime();

                    cachedChunkX = chunkX;
                    cachedChunkZ = chunkZ;

                    if (lossOnly) {
                        try {
                            chunk = world.chunk(chunkX, chunkZ);
                        } catch (IllegalStateException exception) {
                            return Double.NaN;
                        }
                    } else {
                        chunk = world.chunk(chunkX, chunkZ);
                    }

                    chunkAvailable = chunk.loaded();

                    section = null;
                    grid = null;
                    cachedSectionY = Integer.MIN_VALUE;
                    emptySection = false;
                    uniformSectionLoss = Double.NaN;
                    uniformSectionMaterial = null;
                    uniformSectionProfileIndex = 0;
                    lastPaletteId = -1;

                    if (stats != null) {
                        stats.chunkSectionNanos += System.nanoTime() - lookupStarted;
                    }
                }

                if (!chunkAvailable) {
                    if (stats != null) {
                        stats.unloadedChunks++;
                    }

                    if (lossOnly || consumer != null) {
                        return Double.NaN;
                    }

                    double tx = sx > 0 ? boundaryTime(((long) chunkX + 1L) * 16.0 - startX, dx, inverseX) : sx < 0 ? boundaryTime((long) chunkX * 16.0 - startX, dx, inverseX) : Double.POSITIVE_INFINITY;
                    double tz = sz > 0 ? boundaryTime(((long) chunkZ + 1L) * 16.0 - startZ, dz, inverseZ) : sz < 0 ? boundaryTime((long) chunkZ * 16.0 - startZ, dz, inverseZ) : Double.POSITIVE_INFINITY;

                    double next = Math.min(1.0, Math.min(tx, tz));
                    if (next >= 1.0 || next < t || !Double.isFinite(next)) {
                        break;
                    }

                    boolean crossX = tx <= tz;
                    boolean crossZ = tz <= tx;

                    if (crossX) {
                        x = sx > 0 ? (chunkX + 1) << 4 : (chunkX << 4) - 1;
                    } else if (sx != 0) {
                        double px = Math.fma(dx, next, startX);
                        x = (int) Math.floor(Math.nextAfter(px, sx > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY));
                    }

                    if (crossZ) {
                        z = sz > 0 ? (chunkZ + 1) << 4 : (chunkZ << 4) - 1;
                    } else if (sz != 0) {
                        double pz = Math.fma(dz, next, startZ);
                        z = (int) Math.floor(Math.nextAfter(pz, sz > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY));
                    }

                    if (sy != 0) {
                        double py = Math.fma(dy, next, startY);
                        y = (int) Math.floor(Math.nextAfter(py, sy > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY));
                    }

                    t = next;
                    if ((x >> 4) == chunkX && (z >> 4) == chunkZ) {
                        break;
                    }

                    continue;
                }

                if (y >= minY && y < maxY && (y >> 4) != cachedSectionY) {
                    long sectionStarted = stats == null ? 0L : System.nanoTime();
                    if (stats != null) {
                        stats.sections++;
                    }

                    cachedSectionY = y >> 4;
                    int index = cachedSectionY - baseSectionY;

                    section = chunk.section(index);
                    if (strict && section == null && !chunk.onlyAir(index)) return Double.NaN;
                    emptySection = world.skipAir() && chunk.onlyAir(index);
                    grid = null;
                    lastPaletteId = -1;

                    uniformSectionLoss = emptySection ? airLoss : section == null ? Double.NaN : section.sectionLoss();
                    uniformSectionMaterial = !needsMaterial ? null : emptySection ? FrequencyMaterialClassifier.AIR : section == null ? null : section.sectionMaterial();
                    uniformSectionProfileIndex = emptySection || section == null ? 0 : section.sectionProfileIndex();

                    if (frequencyLoss != null && uniformSectionProfileIndex >= 0) {
                        uniformSectionLoss = emptySection ? scaledAirLoss : frequencyLoss.loss(uniformSectionProfileIndex, uniformSectionLoss);
                    }

                    if (section != null && (Double.isNaN(section.sectionLoss()) || (needsMaterial && section.sectionMaterial() == null) || (frequencyLoss != null && uniformSectionProfileIndex < 0))) {
                        long gridStarted = stats == null ? 0L : System.nanoTime();

                        grid = section.grid();

                        if (stats != null) {
                            stats.gridPreparationNanos += System.nanoTime() - gridStarted;
                        }
                    }

                    if (stats != null) {
                        stats.chunkSectionNanos += System.nanoTime() - sectionStarted;
                    }

                    if (t == 0.0 && (endVoxelX >> 4) == chunkX && (endVoxelY >> 4) == cachedSectionY && (endVoxelZ >> 4) == chunkZ) {
                        double sectionLoss = uniformSectionLoss;

                        if (Double.isFinite(sectionLoss) && (!needsMaterial || uniformSectionMaterial != null) && (frequencyLoss == null || uniformSectionProfileIndex >= 0)) {
                            if (stats != null) {
                                stats.sameSectionPaths++;
                            }

                            if (consumer != null) {
                                if (stats != null) {
                                    stats.materialSegments++;
                                }

                                consumer.acceptWithLoss(uniformSectionMaterial, 0.0, 1.0, 0, sectionLoss);
                                if (transitionConsumer != null) transitionConsumer.finishTraversal(1.0);
                            }

                            if (!active) {
                                return lossOnly ? 0.0 : 1.0;
                            }

                            long attenuationStarted = stats == null ? 0L : System.nanoTime();

                            double totalLoss = (sectionLoss - airBaseline) * distance;
                            double factor = lossOnly ? totalLoss : relativeToAir ? FrequencyMaterialRules.relativeAmplitudeFactor(totalLoss) : FrequencyMaterialRules.amplitudeFactor(totalLoss);

                            if (stats != null) {
                                stats.attenuationNanos += System.nanoTime() - attenuationStarted;
                            }

                            return factor;
                        }

                    }
                }

                if (y >= minY && y < maxY) {
                    if (stats != null) {
                        stats.regionChecks++;
                    }

                    int shift = 4;
                    double regionLoss = uniformSectionLoss;
                    ResourceLocation regionMaterial = needsMaterial ? uniformSectionMaterial : null;

                    if (grid != null && (!(regionLoss >= 0.0) || (needsMaterial && regionMaterial == null) || (frequencyLoss != null && uniformSectionProfileIndex < 0))) {
                        long gridLookupStarted = stats == null ? 0L : System.nanoTime();

                        int region;
                        if (shortVoxelPath) {
                            region = -1;
                            if (stats != null) stats.adaptiveRegionBypasses++;
                        } else {
                            region = grid.region(x & 15, y & 15, z & 15);
                            if (stats != null && region < 0x1000) stats.twoBlockChecks++;
                        }

                        if (region >= 0) {
                            int id = region & 0x0FFF;
                            shift = 1 + (region >>> 12);

                            if (id != lastPaletteId) {
                                FrequencyMaterialSectionSnapshot.Cell cell = grid.paletteCell(id);
                                lastPaletteLoss = frequencyLoss == null ? cell.lossDbPerMeter()
                                        : frequencyLoss.loss(cell.profileIndex(), cell.lossDbPerMeter());
                                lastPaletteMaterial = needsMaterial ? cell.material() : null;
                                lastPaletteId = id;
                            }

                            regionLoss = lastPaletteLoss;
                            regionMaterial = needsMaterial ? lastPaletteMaterial : null;
                        } else {
                            regionLoss = Double.NaN;
                            regionMaterial = null;
                        }

                        if (stats != null) {
                            stats.gridLookupNanos += System.nanoTime() - gridLookupStarted;
                        }
                    }

                    if (regionLoss >= 0.0 && (!needsMaterial || regionMaterial != null)) {
                        int regionX = x >> shift;
                        int regionY = y >> shift;
                        int regionZ = z >> shift;
                        int size = 1 << shift;

                        long boundaryStarted = stats == null ? 0L : System.nanoTime();

                        boolean endsInRegion = t == 0.0 && (endVoxelX >> shift) == regionX && (endVoxelY >> shift) == regionY && (endVoxelZ >> shift) == regionZ;
                        double exitX = Double.POSITIVE_INFINITY;
                        double exitY = Double.POSITIVE_INFINITY;
                        double exitZ = Double.POSITIVE_INFINITY;
                        double exit = 1.0;

                        if (endsInRegion) {
                            if (stats != null) {
                                stats.sameRegionPaths++;
                            }
                        } else {
                            exitX = sx > 0 ? snapshotBoundaryTime(((long) regionX + 1L) * size - startX, dx, inverseX, strict) : sx < 0 ? snapshotBoundaryTime((long) regionX * size - startX, dx, inverseX, strict) : Double.POSITIVE_INFINITY;
                            exitY = sy > 0 ? snapshotBoundaryTime(((long) regionY + 1L) * size - startY, dy, inverseY, strict) : sy < 0 ? snapshotBoundaryTime((long) regionY * size - startY, dy, inverseY, strict) : Double.POSITIVE_INFINITY;
                            exitZ = sz > 0 ? snapshotBoundaryTime(((long) regionZ + 1L) * size - startZ, dz, inverseZ, strict) : sz < 0 ? snapshotBoundaryTime((long) regionZ * size - startZ, dz, inverseZ, strict) : Double.POSITIVE_INFINITY;
                            exit = Math.min(1.0, Math.min(exitX, Math.min(exitY, exitZ)));
                        }

                        if (stats != null) {
                            stats.boundaryNanos += System.nanoTime() - boundaryStarted;
                        }

                        if (exit > t && Double.isFinite(exit)) {
                            if (stats != null) {
                                if (shift == 4) {
                                    stats.uniformSections++;
                                } else if (shift == 3) {
                                    stats.uniformEightRegions++;
                                } else if (shift == 2) {
                                    stats.uniformRegions++;
                                } else {
                                    stats.twoBlockSkips++;
                                }
                            }

                            long attenuationStarted = stats == null ? 0L : System.nanoTime();
                            loss = MaterialAttenuationMath.accumulateLoss(loss, regionLoss - airBaseline, distance * (exit - t));

                            if (stats != null) {
                                stats.attenuationNanos += System.nanoTime() - attenuationStarted;
                            }

                            if (consumer != null) {
                                if (stats != null) {
                                    stats.materialSegments++;
                                }

                                if (!transitionsOnly || lastMaterial == null || !lastMaterial.equals(regionMaterial)) {
                                    consumer.acceptWithLoss(regionMaterial, t, exit, enteredAxes, regionLoss);
                                    lastMaterial = regionMaterial;
                                }
                            }

                            if (exit >= 1.0) {
                                t = 1.0;
                                break;
                            }

                            long advanceStarted = stats == null ? 0L : System.nanoTime();

                            if (sx != 0) {
                                if (exitX <= exit) {
                                    x = sx > 0 ? (regionX + 1) << shift : (regionX << shift) - 1;
                                } else {
                                    double px = Math.fma(dx, exit, startX);
                                    x = (int) Math.floor(Math.nextAfter(px, sx > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY));
                                }
                            }

                            if (sy != 0) {
                                if (exitY <= exit) {
                                    y = sy > 0 ? (regionY + 1) << shift : (regionY << shift) - 1;
                                } else {
                                    double py = Math.fma(dy, exit, startY);
                                    y = (int) Math.floor(Math.nextAfter(py, sy > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY));
                                }
                            }

                            if (sz != 0) {
                                if (exitZ <= exit) {
                                    z = sz > 0 ? (regionZ + 1) << shift : (regionZ << shift) - 1;
                                } else {
                                    double pz = Math.fma(dz, exit, startZ);
                                    z = (int) Math.floor(Math.nextAfter(pz, sz > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY));
                                }
                            }

                            enteredAxes = (exitX <= exit ? MaterialBoundaryScanner.X_AXIS : 0) | (exitY <= exit ? MaterialBoundaryScanner.Y_AXIS : 0) | (exitZ <= exit ? MaterialBoundaryScanner.Z_AXIS : 0);

                            if (stats != null) {
                                stats.boundaryNanos += System.nanoTime() - advanceStarted;
                            }

                            t = exit;
                            continue;
                        }
                    }
                }

                if (stats != null && y >= minY && y < maxY) {
                    stats.regionFallbacks++;
                }

                long fallbackBoundaryStarted = stats == null ? 0L : System.nanoTime();

                double tx = sx > 0 ? snapshotBoundaryTime(x + 1.0 - startX, dx, inverseX, strict) : sx < 0 ? snapshotBoundaryTime(x - startX, dx, inverseX, strict) : Double.POSITIVE_INFINITY;
                double ty = sy > 0 ? snapshotBoundaryTime(y + 1.0 - startY, dy, inverseY, strict) : sy < 0 ? snapshotBoundaryTime(y - startY, dy, inverseY, strict) : Double.POSITIVE_INFINITY;
                double tz = sz > 0 ? snapshotBoundaryTime(z + 1.0 - startZ, dz, inverseZ, strict) : sz < 0 ? snapshotBoundaryTime(z - startZ, dz, inverseZ, strict) : Double.POSITIVE_INFINITY;

                double next = Math.min(1.0, Math.min(tx, Math.min(ty, tz)));

                if (stats != null) {
                    stats.boundaryNanos += System.nanoTime() - fallbackBoundaryStarted;
                }

                if (next < t || !Double.isFinite(next)) {
                    if (lossOnly || strict) return Double.NaN;
                    break;
                }

                if (y >= minY && y < maxY && next > t) {
                    double length = distance * (next - t);

                    if (emptySection) {
                        long attenuationStarted = stats == null ? 0L : System.nanoTime();

                        loss = MaterialAttenuationMath.accumulateLoss(loss, scaledAirLoss - airBaseline, length);

                        if (stats != null) {
                            stats.attenuationNanos += System.nanoTime() - attenuationStarted;
                        }

                        if (consumer != null) {
                            if (stats != null) {
                                stats.materialSegments++;
                            }

                            if (!transitionsOnly || lastMaterial != FrequencyMaterialClassifier.AIR) {
                                consumer.acceptWithLoss(FrequencyMaterialClassifier.AIR, t, next, enteredAxes, scaledAirLoss);
                                lastMaterial = FrequencyMaterialClassifier.AIR;
                            }
                        }
                    } else {
                        if (stats != null) {
                            stats.blockReads++;
                        }

                        long blockLookupStarted = stats == null ? 0L : System.nanoTime();
                        FrequencyMaterialSectionSnapshot.Cell cell = grid != null ? grid.cell(x & 15, y & 15, z & 15)
                                : section == null ? null : section.cell(x & 15, y & 15, z & 15);
                        if (strict && cell == null && (section != null || !chunk.onlyAir(cachedSectionY - baseSectionY))) return Double.NaN;
                        double lossPerMeter = cell == null ? effectiveAirLoss : cell.lossDbPerMeter();
                        ResourceLocation material = cell == null ? FrequencyMaterialClassifier.AIR : cell.material();
                        if (frequencyLoss != null && cell != null) {
                            lossPerMeter = frequencyLoss.loss(cell.profileIndex(), lossPerMeter);
                        }

                        if (stats != null) {
                            stats.gridLookupNanos += System.nanoTime() - blockLookupStarted;
                        }

                        long attenuationStarted = stats == null ? 0L : System.nanoTime();

                        loss = MaterialAttenuationMath.accumulateLoss(loss, lossPerMeter - airBaseline, length);

                        if (stats != null) {
                            stats.attenuationNanos += System.nanoTime() - attenuationStarted;
                        }

                        if (consumer != null) {
                            if (stats != null) {
                                stats.materialSegments++;
                            }

                            if (!transitionsOnly || lastMaterial == null || !lastMaterial.equals(material)) {
                                consumer.acceptWithLoss(material, t, next, enteredAxes, lossPerMeter);
                                lastMaterial = material;
                            }
                        }
                    }
                }

                if (consumer != null && next > t && (y < minY || y >= maxY)) {
                    if (!transitionsOnly || lastMaterial != FrequencyMaterialClassifier.AIR) {
                        consumer.acceptWithLoss(FrequencyMaterialClassifier.AIR, t, next, enteredAxes, scaledAirLoss);
                        lastMaterial = FrequencyMaterialClassifier.AIR;
                    }
                }

                t = next;
                if (t >= 1.0) {
                    break;
                }

                enteredAxes = 0;
                if (tx <= next) {
                    x += sx;
                    enteredAxes |= MaterialBoundaryScanner.X_AXIS;
                }

                if (ty <= next) {
                    y += sy;
                    enteredAxes |= MaterialBoundaryScanner.Y_AXIS;
                }

                if (tz <= next) {
                    z += sz;
                    enteredAxes |= MaterialBoundaryScanner.Z_AXIS;
                }
            }

            if (strict && t != 1.0) return Double.NaN;
            if (transitionConsumer != null) transitionConsumer.finishTraversal(t);
            if (!active) {
                return lossOnly ? 0.0 : 1.0;
            }

            long attenuationStarted = stats == null ? 0L : System.nanoTime();
            double factor = lossOnly ? loss : relativeToAir ? FrequencyMaterialRules.relativeAmplitudeFactor(loss) : FrequencyMaterialRules.amplitudeFactor(loss);

            if (stats != null) {
                stats.attenuationNanos += System.nanoTime() - attenuationStarted;
            }

            return factor;
        } finally {
            if (stats != null) {
                stats.scannerNanos += System.nanoTime() - scannerStarted;
            }
        }
    }

    private static double scan(ServerLevel level, FrequencyMaterialWorldSnapshot world, double startX, double startY, double startZ, double endX, double endY, double endZ, boolean relativeToAir, FrequencyMaterialPathCache.Trace trace, MaterialSegmentConsumer consumer) {
        if (world == null) {
            Objects.requireNonNull(level);
        }

        boolean active = world == null ? enabled : world.enabled();
        double airLoss = world == null ? FrequencyMaterialRules.airLossDbPerMeter() : world.airLoss();

        TraversalStats stats = ACTIVE_STATS.get();
        if (stats != null) {
            stats.paths++;

            if (stats.probe != null && consumer != null) {
                stats.probe.delegate = consumer;
                consumer = stats.probe;
            }
        }

        if (!active && consumer == null) {
            return 1.0;
        }

        double dx = endX - startX;
        double dy = endY - startY;
        double dz = endZ - startZ;
        double distance = MaterialAttenuationMath.distanceMeters(dx, dy, dz);

        if (!(distance > 0.0) || !Double.isFinite(distance)) {
            return 1.0;
        }

        int sx = Double.compare(dx, 0.0);
        int sy = Double.compare(dy, 0.0);
        int sz = Double.compare(dz, 0.0);

        double inverseX = 1.0 / dx;
        double inverseY = 1.0 / dy;
        double inverseZ = 1.0 / dz;

        int x = (int) Math.floor(startX);
        int y = (int) Math.floor(startY);
        int z = (int) Math.floor(startZ);

        int cachedChunkX = Integer.MIN_VALUE;
        int cachedChunkZ = Integer.MIN_VALUE;

        ServerChunkCache chunkSource = world == null ? level.getChunkSource() : null;
        ChunkLookupBatch chunkBatch = world == null ? ACTIVE_CHUNK_BATCH.get() : null;
        if (chunkBatch != null && (chunkBatch.depth == 0 || chunkBatch.level != level)) {
            chunkBatch = null;
        }

        LevelChunk chunk = null;
        LevelChunkSection[] sections = null;
        LevelChunkSection section = null;
        FrequencyMaterialWorldSnapshot.Chunk snapshotChunk = null;
        FrequencyMaterialSectionSnapshot snapshotSection = null;
        FrequencyMaterialSectionCache materialCache = null;
        FrequencyMaterialSectionSnapshot.MaterialGrid materialGrid = null;
        boolean chunkAvailable = false;

        int cachedSectionY = Integer.MIN_VALUE;
        boolean emptySection = false;
        double uniformSectionLoss = Double.NaN;
        ResourceLocation uniformSectionMaterial = null;
        boolean skipAirSections = world == null ? FrequencyMaterialRules.canSkipAirSections() : world.skipAir();

        double t = 0.0;
        double loss = 0.0;
        int enteredAxes = 0;
        double airBaseline = !relativeToAir ? 0.0 : world == null ? FrequencyMaterialRules.decibelsPerMeter(Blocks.AIR.defaultBlockState()) : world.effectiveAirLoss();

        int minY = world == null ? level.getMinBuildHeight() : world.minY();
        int maxY = world == null ? level.getMaxBuildHeight() : world.maxY();

        BlockPos.MutableBlockPos pos = null;

        while (t < 1.0) {
            if (stats != null) {
                stats.steps++;
            }

            int chunkX = x >> 4;
            int chunkZ = z >> 4;

            if (chunkX != cachedChunkX || chunkZ != cachedChunkZ) {
                cachedChunkX = chunkX;
                cachedChunkZ = chunkZ;
                if (world == null) {
                    chunk = chunkBatch == null ? chunkSource.getChunkNow(chunkX, chunkZ) : chunkBatch.get(chunkSource, chunkX, chunkZ);
                    sections = chunk == null ? null : chunk.getSections();
                    chunkAvailable = chunk != null;
                } else {
                    snapshotChunk = world.chunk(chunkX, chunkZ);
                    chunkAvailable = snapshotChunk.loaded();
                }

                section = null;
                snapshotSection = null;
                materialCache = null;
                materialGrid = null;
                cachedSectionY = Integer.MIN_VALUE;
                emptySection = false;
                uniformSectionLoss = Double.NaN;
                uniformSectionMaterial = null;
            }

            if (!chunkAvailable) {
                if (stats != null) {
                    stats.unloadedChunks++;
                }

                if (trace != null) {
                    trace.missing();
                }

                if (consumer != null) {
                    return Double.NaN;
                }

                double tx = sx > 0 ? boundaryTime(((long) chunkX + 1L) * 16.0 - startX, dx, inverseX) : sx < 0 ? boundaryTime((long) chunkX * 16.0 - startX, dx, inverseX) : Double.POSITIVE_INFINITY;
                double tz = sz > 0 ? boundaryTime(((long) chunkZ + 1L) * 16.0 - startZ, dz, inverseZ) : sz < 0 ? boundaryTime((long) chunkZ * 16.0 - startZ, dz, inverseZ) : Double.POSITIVE_INFINITY;

                double next = Math.min(1.0, Math.min(tx, tz));
                if (next >= 1.0) {
                    break;
                }

                if (next < t || !Double.isFinite(next)) {
                    break;
                }

                boolean crossX = tx <= tz;
                boolean crossZ = tz <= tx;

                if (crossX) {
                    x = sx > 0 ? (chunkX + 1) << 4 : (chunkX << 4) - 1;
                } else if (sx != 0) {
                    double px = Math.fma(dx, next, startX);
                    x = (int) Math.floor(Math.nextAfter(px, sx > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY));
                }

                if (crossZ) {
                    z = sz > 0 ? (chunkZ + 1) << 4 : (chunkZ << 4) - 1;
                } else if (sz != 0) {
                    double pz = Math.fma(dz, next, startZ);
                    z = (int) Math.floor(Math.nextAfter(pz, sz > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY));
                }

                if (sy != 0) {
                    double py = Math.fma(dy, next, startY);
                    y = (int) Math.floor(Math.nextAfter(py, sy > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY));
                }

                t = next;
                if (x >> 4 == chunkX && z >> 4 == chunkZ) {
                    break;
                }

                continue;
            }

            if (y >= minY && y < maxY && (y >> 4) != cachedSectionY) {
                if (stats != null) {
                    stats.sections++;
                }

                cachedSectionY = y >> 4;
                int index = cachedSectionY - (minY >> 4);
                if (world == null) {
                    section = sections != null && index >= 0 && index < sections.length ? sections[index] : null;
                    emptySection = skipAirSections && section != null && section.hasOnlyAir();
                    materialCache = !emptySection && section instanceof FrequencyMaterialSectionAccess access ? access.spectra$materialSummary() : null;

                    snapshotSection = null;
                    materialGrid = null;
                } else {
                    snapshotSection = snapshotChunk.section(index);
                    emptySection = skipAirSections && snapshotChunk.onlyAir(index);
                    materialCache = null;
                    materialGrid = null;

                    if (snapshotSection != null && (Double.isNaN(snapshotSection.sectionLoss()) || (consumer != null && snapshotSection.sectionMaterial() == null))) {
                        materialGrid = snapshotSection.grid();
                    }
                }

                uniformSectionLoss = emptySection ? airLoss : world == null ? (materialCache == null ? Double.NaN : materialCache.sectionLoss()) : (snapshotSection == null ? Double.NaN : snapshotSection.sectionLoss());
                uniformSectionMaterial = consumer == null ? null : emptySection ? FrequencyMaterialClassifier.AIR : world == null ? (materialCache == null ? null : materialCache.sectionMaterial()) : (snapshotSection == null ? null : snapshotSection.sectionMaterial());

                if (trace != null) {
                    trace.observe(section, materialCache);
                }

                if (t == 0.0 && (((int) Math.floor(endX)) >> 4) == chunkX && (((int) Math.floor(endY)) >> 4) == cachedSectionY && (((int) Math.floor(endZ)) >> 4) == chunkZ) {
                    double sectionLoss = uniformSectionLoss;
                    if (Double.isFinite(sectionLoss)) {
                        ResourceLocation material = consumer == null ? null : uniformSectionMaterial;
                        if (consumer == null || material != null) {
                            if (stats != null) {
                                stats.sameSectionPaths++;
                            }

                            if (consumer != null) {
                                if (stats != null) {
                                    stats.materialSegments++;
                                }

                                consumer.acceptWithLoss(material, 0.0, 1.0, 0, sectionLoss);
                            }

                            if (!active) {
                                return 1.0;
                            }

                            double totalLoss = (sectionLoss - airBaseline) * distance;
                            return relativeToAir ? FrequencyMaterialRules.relativeAmplitudeFactor(totalLoss) : FrequencyMaterialRules.amplitudeFactor(totalLoss);
                        }
                    }
                }
            }

            if (y >= minY && y < maxY) {
                if (stats != null) {
                    stats.regionChecks++;
                }

                int shift = 4;
                double regionLoss = uniformSectionLoss;
                ResourceLocation regionMaterial = consumer == null ? null : uniformSectionMaterial;

                if ((materialGrid != null || materialCache != null) && (!(regionLoss >= 0.0) || (consumer != null && regionMaterial == null))) {
                    if (materialGrid != null) {
                        int region = materialGrid.region(x & 15, y & 15, z & 15);

                        if (stats != null && (region < 0 || region < 0x1000)) {
                            stats.twoBlockChecks++;
                        }

                        if (region >= 0) {
                            int id = region & 0x0FFF;
                            shift = 1 + (region >>> 12);

                            FrequencyMaterialSectionSnapshot.Cell cell = materialGrid.paletteCell(id);

                            regionLoss = cell.lossDbPerMeter();
                            regionMaterial = cell.material();
                        } else {
                            regionLoss = Double.NaN;
                            regionMaterial = null;
                        }
                    } else {
                        FrequencyMaterialSectionCache.Region8 large = materialCache.region8(x & 15, y & 15, z & 15);

                        if (large != null) {
                            shift = 3;
                            regionLoss = large.loss();
                            regionMaterial = large.material();
                        } else {
                            shift = 2;
                            regionLoss = materialCache.regionLoss(x & 15, y & 15, z & 15);

                            if (consumer != null && regionLoss >= 0.0) {
                                regionMaterial = materialCache.regionMaterial(x & 15, y & 15, z & 15);
                            }
                        }
                    }
                }

                if (materialCache != null && (!(regionLoss >= 0.0) || (consumer != null && regionMaterial == null))) {
                    if (stats != null) {
                        stats.twoBlockChecks++;
                    }

                    double smallerLoss = materialCache.twoBlockLoss(x & 15, y & 15, z & 15, stats);
                    if (smallerLoss >= 0.0) {
                        ResourceLocation smallerMaterial = consumer == null ? null : materialCache.twoBlockMaterial(x & 15, y & 15, z & 15);

                        if (consumer == null || smallerMaterial != null) {
                            shift = 1;
                            regionLoss = smallerLoss;
                            regionMaterial = smallerMaterial;
                        }
                    }
                }

                if (regionLoss >= 0.0 && (consumer == null || regionMaterial != null)) {
                    int regionX = x >> shift;
                    int regionY = y >> shift;
                    int regionZ = z >> shift;

                    double exitX = sx > 0 ? boundaryTime(((long) regionX + 1L) * (1 << shift) - startX, dx, inverseX) : sx < 0 ? boundaryTime((long) regionX * (1 << shift) - startX, dx, inverseX) : Double.POSITIVE_INFINITY;
                    double exitY = sy > 0 ? boundaryTime(((long) regionY + 1L) * (1 << shift) - startY, dy, inverseY) : sy < 0 ? boundaryTime((long) regionY * (1 << shift) - startY, dy, inverseY) : Double.POSITIVE_INFINITY;
                    double exitZ = sz > 0 ? boundaryTime(((long) regionZ + 1L) * (1 << shift) - startZ, dz, inverseZ) : sz < 0 ? boundaryTime((long) regionZ * (1 << shift) - startZ, dz, inverseZ) : Double.POSITIVE_INFINITY;
                    double exit = Math.min(1.0, Math.min(exitX, Math.min(exitY, exitZ)));

                    if (exit > t && Double.isFinite(exit)) {
                        if (stats != null) {
                            if (shift == 4) {
                                stats.uniformSections++;
                            } else if (shift == 3) {
                                stats.uniformEightRegions++;
                            } else if (shift == 2) {
                                stats.uniformRegions++;
                            } else {
                                stats.twoBlockSkips++;
                            }
                        }

                        loss = MaterialAttenuationMath.accumulateLoss(loss, regionLoss - airBaseline, distance * (exit - t));
                        if (consumer != null) {
                            if (stats != null) {
                                stats.materialSegments++;
                            }

                            consumer.acceptWithLoss(regionMaterial, t, exit, enteredAxes, regionLoss);
                        }

                        if (exit >= 1.0) {
                            break;
                        }

                        if (sx != 0) {
                            if (exitX <= exit) {
                                x = sx > 0 ? (regionX + 1) << shift : (regionX << shift) - 1;
                            } else {
                                double px = Math.fma(dx, exit, startX);
                                x = (int) Math.floor(Math.nextAfter(px, sx > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY));
                            }
                        }

                        if (sy != 0) {
                            if (exitY <= exit) {
                                y = sy > 0 ? (regionY + 1) << shift : (regionY << shift) - 1;
                            } else {
                                double py = Math.fma(dy, exit, startY);
                                y = (int) Math.floor(Math.nextAfter(py, sy > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY));
                            }
                        }

                        if (sz != 0) {
                            if (exitZ <= exit) {
                                z = sz > 0 ? (regionZ + 1) << shift : (regionZ << shift) - 1;
                            } else {
                                double pz = Math.fma(dz, exit, startZ);
                                z = (int) Math.floor(Math.nextAfter(pz, sz > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY));
                            }
                        }

                        enteredAxes = (exitX <= exit ? MaterialBoundaryScanner.X_AXIS : 0) | (exitY <= exit ? MaterialBoundaryScanner.Y_AXIS : 0) | (exitZ <= exit ? MaterialBoundaryScanner.Z_AXIS : 0);

                        t = exit;
                        continue;
                    }
                }
            }

            if (stats != null && y >= minY && y < maxY) {
                stats.regionFallbacks++;
            }

            double tx = sx > 0 ? boundaryTime(x + 1.0 - startX, dx, inverseX) : sx < 0 ? boundaryTime(x - startX, dx, inverseX) : Double.POSITIVE_INFINITY;
            double ty = sy > 0 ? boundaryTime(y + 1.0 - startY, dy, inverseY) : sy < 0 ? boundaryTime(y - startY, dy, inverseY) : Double.POSITIVE_INFINITY;
            double tz = sz > 0 ? boundaryTime(z + 1.0 - startZ, dz, inverseZ) : sz < 0 ? boundaryTime(z - startZ, dz, inverseZ) : Double.POSITIVE_INFINITY;

            double next = Math.min(1.0, Math.min(tx, Math.min(ty, tz)));
            if (next < t || !Double.isFinite(next)) {
                break;
            }

            if (y >= minY && y < maxY && next > t) {
                double length = distance * (next - t);
                if (emptySection) {
                    loss = MaterialAttenuationMath.accumulateLoss(loss, airLoss - airBaseline, length);

                    if (consumer != null) {
                        if (stats != null) {
                            stats.materialSegments++;
                        }

                        consumer.acceptWithLoss(FrequencyMaterialClassifier.AIR, t, next, enteredAxes, airLoss);
                    }
                } else {
                    if (stats != null) {
                        stats.blockReads++;
                    }

                    double lossPerMeter;
                    ResourceLocation material = null;

                    if (world != null) {
                        FrequencyMaterialSectionSnapshot.Cell cell = snapshotSection == null ? null : snapshotSection.cell(x & 15, y & 15, z & 15);

                        lossPerMeter = cell == null ? world.effectiveAirLoss() : cell.lossDbPerMeter();
                        if (consumer != null) {
                            material = cell == null ? FrequencyMaterialClassifier.AIR : cell.material();
                        }
                    } else {
                        BlockState state;

                        if (section != null) {
                            state = section.getBlockState(x & 15, y & 15, z & 15);
                        } else {
                            if (pos == null) {
                                pos = BLOCK_LOOKUP_POS.get();
                            }

                            pos.set(x, y, z);
                            state = chunk.getBlockState(pos);
                        }

                        lossPerMeter = FrequencyMaterialRules.decibelsPerMeter(state);

                        if (consumer != null) {
                            material = FrequencyMaterialClassifier.classify(state);
                        }
                    }

                    loss = MaterialAttenuationMath.accumulateLoss(loss, lossPerMeter - airBaseline, length);
                    if (consumer != null) {
                        if (stats != null) {
                            stats.materialSegments++;
                        }

                        consumer.acceptWithLoss(material, t, next, enteredAxes, lossPerMeter);
                    }
                }
            }

            if (consumer != null && next > t && (y < minY || y >= maxY)) {
                consumer.acceptWithLoss(FrequencyMaterialClassifier.AIR, t, next, enteredAxes, airLoss);
            }

            t = next;
            if (t >= 1.0) {
                break;
            }

            enteredAxes = 0;
            if (tx <= next) {
                x += sx;
                enteredAxes |= MaterialBoundaryScanner.X_AXIS;
            }

            if (ty <= next) {
                y += sy;
                enteredAxes |= MaterialBoundaryScanner.Y_AXIS;
            }

            if (tz <= next) {
                z += sz;
                enteredAxes |= MaterialBoundaryScanner.Z_AXIS;
            }
        }

        if (!active) {
            return 1.0;
        }

        return relativeToAir ? FrequencyMaterialRules.relativeAmplitudeFactor(loss) : FrequencyMaterialRules.amplitudeFactor(loss);
    }
}