package com.krimzik.spectra.api.material;

import com.krimzik.spectra.propagation.geometry.SegmentAabbClip;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Objects;

public final class FrequencyMaterialWorldSnapshot {
    private static final int MAX_CHUNKS = 1024;
    private static final int MAX_SECTIONS = 8192;

    static final class Section {
        private final WeakReference<LevelChunkSection> source;
        private final FrequencyMaterialSectionSnapshot snapshot;
        private final boolean onlyAir;

        Section(LevelChunkSection source, FrequencyMaterialSectionSnapshot snapshot, boolean onlyAir) {
            this.source = source == null ? null : new WeakReference<>(source);
            this.snapshot = snapshot;
            this.onlyAir = onlyAir;
        }

        FrequencyMaterialSectionSnapshot snapshot() { return snapshot; }
        boolean onlyAir() { return onlyAir; }

        boolean matches(LevelChunkSection current) {
            return source == null ? current == null : current != null && source.refersTo(current);
        }
    }

    static final class Chunk {
        private final WeakReference<LevelChunk> source;
        private final Section[] sections;

        private Chunk(LevelChunk source, Section[] sections) {
            this.source = source == null ? null : new WeakReference<>(source);
            this.sections = sections;
        }

        boolean loaded() {
            return source != null;
        }

        boolean matches(LevelChunk current) {
            return source == null ? current == null : current != null && source.refersTo(current);
        }

        private Section captured(int index) {
            if (index < 0 || index >= sections.length) {
                throw new IllegalStateException("Material section was not captured");
            }

            Section result = sections[index];
            if (result == null) {
                throw new IllegalStateException("Material section was not captured");
            }

            return result;
        }

        FrequencyMaterialSectionSnapshot section(int index) {
            return captured(index).snapshot();
        }

        boolean onlyAir(int index) {
            return captured(index).onlyAir();
        }
    }

    static final class ChunkWindow {
        private static final int MAX_SLOTS = 256;

        private final int minX;
        private final int minZ;
        private final int maxX;
        private final int maxZ;
        private final int height;
        private final Chunk[] entries;

        private ChunkWindow(int minX, int minZ, int maxX, int maxZ, int height, Chunk[] entries) {
            this.minX = minX;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxZ = maxZ;
            this.height = height;
            this.entries = entries;
        }

        static ChunkWindow create(Long2ObjectOpenHashMap<Chunk> chunks, int minX, int minZ, int maxX, int maxZ) {
            if (chunks.isEmpty()) return null;

            long width = (long) maxX - minX + 1L;
            long height = (long) maxZ - minZ + 1L;
            if (width > MAX_SLOTS || height > MAX_SLOTS || width * height > MAX_SLOTS) {
                return null;
            }

            int stride = (int) height;
            Chunk[] entries = new Chunk[(int) (width * height)];
            for (var entry : chunks.long2ObjectEntrySet()) {
                long key = entry.getLongKey();
                int x = ChunkPos.getX(key);
                int z = ChunkPos.getZ(key);
                entries[(x - minX) * stride + z - minZ] = entry.getValue();
            }

            return new ChunkWindow(minX, minZ, maxX, maxZ, stride, entries);
        }

        Chunk get(int x, int z) {
            if (x < minX || x > maxX || z < minZ || z > maxZ) {
                return null;
            }

            return entries[(x - minX) * height + z - minZ];
        }
    }

    private final ServerLevel level;
    private final MinecraftServer server;
    private final Long2ObjectOpenHashMap<Chunk> chunks;
    private final ChunkWindow chunkWindow;
    private final int minY;
    private final int maxY;
    private final long revision;
    private final boolean enabled;
    private final boolean skipAir;
    private final double airLoss;
    private final double effectiveAirLoss;
    private final FrequencyMaterialSectionSnapshot.Cell airCell;
    private volatile int airLegProof;

    private FrequencyMaterialWorldSnapshot(ServerLevel level, Long2ObjectOpenHashMap<Chunk> chunks, ChunkWindow chunkWindow, long revision, boolean enabled, boolean skipAir, double airLoss, double effectiveAirLoss) {
        this.level = level;
        this.server = level.getServer();
        this.chunks = chunks;
        this.chunkWindow = chunkWindow;
        this.minY = level.getMinBuildHeight();
        this.maxY = level.getMaxBuildHeight();
        this.revision = revision;
        this.enabled = enabled;
        this.skipAir = skipAir;
        this.airLoss = airLoss;
        this.effectiveAirLoss = effectiveAirLoss;
        airCell = new FrequencyMaterialSectionSnapshot.Cell(airLoss, FrequencyMaterialClassifier.AIR, -1);
    }

    public static Builder builder(ServerLevel level) {
        var profile = FrequencyMaterialCaptureProfile.current();
        long started = profile == null ? 0L : System.nanoTime();
        Builder builder = new Builder(level);
        if (profile != null) profile.builderSetupNanos += System.nanoTime() - started;
        return builder;
    }

    static void profileFreshCapture(ServerLevel level, Vec3 start, Vec3 end) {
        var builder = builder(level).freshSections();
        var profile = FrequencyMaterialCaptureProfile.current();
        long started = profile == null ? 0L : System.nanoTime();
        builder.includeBounds(start, end);
        if (profile != null) profile.coverageNanos += System.nanoTime() - started;
        builder.build();
    }

    Object sectionIdentityAt(int x, int y, int z) {
        if (y < minY || y >= maxY) return null;
        Chunk chunk = chunks.get(ChunkPos.asLong(x >> 4, z >> 4));
        if (chunk == null || !chunk.loaded()) return null;
        int index = (y >> 4) - (minY >> 4);
        return index >= 0 && index < chunk.sections.length ? chunk.sections[index] : null;
    }

    JointPathScopeIndex.Stamp jointPathStamp() {
        var layout = new LongArrayList();
        var dependencies = new ArrayList<Object>();
        layout.add(revision);
        layout.add(minY);
        layout.add(maxY);
        layout.add(enabled ? 1L : 0L);
        layout.add(skipAir ? 1L : 0L);
        layout.add(Double.doubleToLongBits(airLoss));
        layout.add(Double.doubleToLongBits(effectiveAirLoss));
        long[] keys = chunks.keySet().toLongArray();
        Arrays.sort(keys);
        layout.add(keys.length);
        for (long key : keys) {
            Chunk chunk = chunks.get(key);
            layout.add(key);
            layout.add(chunk.loaded() ? chunk.sections.length : -1L);
            if (!chunk.loaded()) continue;
            dependencies.add(requireSource(chunk.source));
            for (int i = 0; i < chunk.sections.length; i++) {
                Section section = chunk.sections[i];
                if (section == null) continue;
                layout.add(i);
                layout.add((section.onlyAir() ? 1L : 0L) | (section.source != null ? 2L : 0L) | (section.snapshot() != null ? 4L : 0L));
                if (section.source != null) dependencies.add(requireSource(section.source));
                if (section.snapshot() != null) dependencies.add(section.snapshot());
            }

            layout.add(-1L);
        }

        return new JointPathScopeIndex.Stamp(layout.toLongArray(), dependencies);
    }

    private static <T> T requireSource(WeakReference<T> source) {
        T value = source.get();
        if (value == null) throw new IllegalStateException("Captured material source is no longer available");
        return value;
    }

    private boolean currentSection(Section saved, LevelChunkSection section) {
        if (saved == null || !saved.matches(section)) return false;
        if (saved.snapshot() != null) {
            return section instanceof FrequencyMaterialSectionAccess access && access.spectra$materialSnapshotCurrent(server, saved.snapshot());
        }

        return section == null || saved.onlyAir() == section.hasOnlyAir();
    }

    Chunk chunk(int x, int z) {
        Chunk result = chunkWindow == null ? chunks.get(ChunkPos.asLong(x, z)) : chunkWindow.get(x, z);

        if (result == null) {
            throw new IllegalStateException("Material chunk was not captured");
        }

        return result;
    }

    Section sameSection(double startX, double startY, double startZ, double endX, double endY, double endZ) {
        if (!(startY >= minY && startY < maxY && endY >= minY && endY < maxY && startX >= Integer.MIN_VALUE && startX < Integer.MAX_VALUE && startZ >= Integer.MIN_VALUE && startZ < Integer.MAX_VALUE && endX >= Integer.MIN_VALUE && endX < Integer.MAX_VALUE && endZ >= Integer.MIN_VALUE && endZ < Integer.MAX_VALUE)) return null;
        return sameVoxelSection((int) Math.floor(startX), (int) Math.floor(startY), (int) Math.floor(startZ), (int) Math.floor(endX), (int) Math.floor(endY), (int) Math.floor(endZ));
    }

    private Section sameVoxelSection(int x, int y, int z, int ex, int ey, int ez) {
        if ((((x ^ ex) | (y ^ ey) | (z ^ ez)) >> 4) != 0) return null;
        x >>= 4;
        y >>= 4;
        z >>= 4;
        Chunk chunk = chunkWindow == null ? chunks.get(ChunkPos.asLong(x, z)) : chunkWindow.get(x, z);
        if (chunk == null || !chunk.loaded()) return null;
        int index = y - (minY >> 4);
        if (index < 0 || index >= chunk.sections.length) return null;
        return chunk.sections[index];
    }

    FrequencyMaterialSectionSnapshot.Cell uniformPathCell(double startX, double startY, double startZ, double endX, double endY, double endZ) {
        Section section = sameSection(startX, startY, startZ, endX, endY, endZ);
        return section != null ? uniformWithinSection(section, startX, startY, startZ, endX, endY, endZ) : uniformAcrossSections(startX, startY, startZ, endX, endY, endZ);
    }

    FrequencyMaterialSectionSnapshot.Cell uniformWithinSection(Section section, double startX, double startY, double startZ, double endX, double endY, double endZ) {
        var uniform = uniformCell(section);
        if (uniform != null || section.snapshot() == null) return uniform;
        return uniformRegion(section, (int) Math.floor(startX), (int) Math.floor(startY), (int) Math.floor(startZ), (int) Math.floor(endX), (int) Math.floor(endY), (int) Math.floor(endZ));
    }

    private FrequencyMaterialSectionSnapshot.Cell uniformWithinSection(Section section, int x, int y, int z, int ex, int ey, int ez) {
        var uniform = uniformCell(section);
        if (uniform != null || section.snapshot() == null) return uniform;
        return uniformRegion(section, x, y, z, ex, ey, ez);
    }

    private FrequencyMaterialSectionSnapshot.Cell uniformRegion(Section section, int x, int y, int z, int ex, int ey, int ez) {
        if (((x ^ ex) | (y ^ ey) | (z ^ ez)) >> 3 != 0) return null;
        var grid = section.snapshot().grid();
        int region = grid.region(x & 15, y & 15, z & 15);
        if (region < 0) return null;
        int shift = 1 + (region >>> 12);
        return (((x ^ ex) | (y ^ ey) | (z ^ ez)) >> shift) == 0 ? grid.paletteCell(region & 0x0FFF) : null;
    }

    FrequencyMaterialSectionSnapshot.Cell uniformInteriorLeg(double startX, double startY, double startZ, double endX, double endY, double endZ) {
        double ax = interiorCoordinate(startX, endX), ay = interiorCoordinate(startY, endY), az = interiorCoordinate(startZ, endZ);
        double bx = interiorCoordinate(endX, startX), by = interiorCoordinate(endY, startY), bz = interiorCoordinate(endZ, startZ);
        var section = sameSection(ax, ay, az, bx, by, bz);
        if (section == null) return null;
        var uniform = uniformWithinSection(section, ax, ay, az, bx, by, bz);
        return uniform != null ? uniform : uniformInteriorLayer(layerRuns(section), startX, startY, startZ, endX, endY, endZ);
    }

    static FrequencyMaterialSectionSnapshot.Cell uniformInteriorLayer(FrequencyMaterialSectionSnapshot.LayerRuns layers, double ax, double ay, double az, double bx, double by, double bz) {
        if (layers == null) return null;
        int axis = layers.axis;
        double start = axis == 1 ? ax : axis == 2 ? ay : az;
        double end = axis == 1 ? bx : axis == 2 ? by : bz;
        int first = (int) Math.floor(interiorCoordinate(start, end)) & 15;
        int last = (int) Math.floor(interiorCoordinate(end, start)) & 15;
        return uniformInteriorLayer(layers, first, last);
    }

    private static FrequencyMaterialSectionSnapshot.Cell uniformInteriorLayer(FrequencyMaterialSectionSnapshot.LayerRuns layers, int first, int last) {
        return last >= layers.lower[first] && last < layers.upper[first] ? layers.cells[first] : null;
    }

    boolean supportsAirLegProof() {
        int state = airLegProof;
        if (state == 0) {
            synchronized (this) {
                state = airLegProof;
                if (state == 0) airLegProof = state = prepareAirLegProof() ? 1 : -1;
            }
        }
        return state > 0;
    }

    private boolean prepareAirLegProof() {
        int count = 0;
        for (var chunk : chunks.values()) {
            if (!chunk.loaded()) return false;
            for (var section : chunk.sections) {
                if (section == null) continue;
                if (++count > 32) return false;
                var cell = uniformCell(section);
                if (cell != null) {
                    if (!FrequencyMaterialClassifier.AIR.equals(cell.material())) return false;
                } else if (section.snapshot() == null || !section.snapshot().grid().supportsAirLegProof()) return false;
            }
        }
        return count > 0;
    }

    double provenAirLeg(double startX, double startY, double startZ, double endX, double endY, double endZ, SegmentAabbClip.Interval interval) {
        if (!(startY >= minY && startY <= maxY && endY >= minY && endY <= maxY && startX > Integer.MIN_VALUE && startX < Integer.MAX_VALUE && startZ > Integer.MIN_VALUE && startZ < Integer.MAX_VALUE && endX > Integer.MIN_VALUE && endX < Integer.MAX_VALUE && endZ > Integer.MIN_VALUE && endZ < Integer.MAX_VALUE)) return Double.NaN;
        int x = interiorVoxel(startX, endX), y = interiorVoxel(startY, endY), z = interiorVoxel(startZ, endZ);
        int ex = interiorVoxel(endX, startX), ey = interiorVoxel(endY, startY), ez = interiorVoxel(endZ, startZ);
        if (y < minY || y >= maxY || ey < minY || ey >= maxY) return Double.NaN;
        int lx = Math.min(x, ex), ly = Math.min(y, ey), lz = Math.min(z, ez), hx = Math.max(x, ex), hy = Math.max(y, ey), hz = Math.max(z, ez);
        int ax = lx >> 4, ay = ly >> 4, az = lz >> 4, bx = hx >> 4, by = hy >> 4, bz = hz >> 4;
        if ((bx - ax) + (by - ay) + (bz - az) > 2) return Double.NaN;
        double first = Double.NaN;
        for (int cx = ax; cx <= bx; cx++) for (int cz = az; cz <= bz; cz++) {
            Chunk chunk = chunkWindow == null ? chunks.get(ChunkPos.asLong(cx, cz)) : chunkWindow.get(cx, cz);
            if (chunk == null || !chunk.loaded()) return Double.NaN;
            for (int cy = ay; cy <= by; cy++) {
                int index = cy - (minY >> 4);
                if (index < 0 || index >= chunk.sections.length) return Double.NaN;
                var section = chunk.sections[index];
                if (section == null) return Double.NaN;
                var cell = uniformCell(section);
                double loss;
                if (cell != null) {
                    if (!FrequencyMaterialClassifier.AIR.equals(cell.material())) return Double.NaN;
                    loss = cell.lossDbPerMeter();
                } else {
                    if (section.snapshot() == null) return Double.NaN;
                    loss = section.snapshot().grid().airLeg(cx == ax ? lx & 15 : 0, cy == ay ? ly & 15 : 0, cz == az ? lz & 15 : 0, cx == bx ? hx & 15 : 15, cy == by ? hy & 15 : 15, cz == bz ? hz & 15 : 15, cx << 4, cy << 4, cz << 4, startX, startY, startZ, endX, endY, endZ, interval);
                }
                if (Double.isNaN(loss)) return Double.NaN;
                if (first == Double.POSITIVE_INFINITY || loss == Double.POSITIVE_INFINITY) first = Double.POSITIVE_INFINITY;
                else if (!Double.isNaN(first) && first != loss) return Double.NaN;
                else first = loss;
            }
        }
        return first;
    }

    boolean collectInteriorMaterials(double startX, double startY, double startZ, double endX, double endY, double endZ, FrequencyMaterialAttenuation.MaterialSegmentConsumer consumer) {
        if (!(startY >= minY && startY <= maxY && endY >= minY && endY <= maxY && startX >= Integer.MIN_VALUE && startX <= Integer.MAX_VALUE && startZ >= Integer.MIN_VALUE && startZ <= Integer.MAX_VALUE && endX >= Integer.MIN_VALUE && endX <= Integer.MAX_VALUE && endZ >= Integer.MIN_VALUE && endZ <= Integer.MAX_VALUE)) return false;
        int x = interiorVoxel(startX, endX), y = interiorVoxel(startY, endY), z = interiorVoxel(startZ, endZ);
        int ex = interiorVoxel(endX, startX), ey = interiorVoxel(endY, startY), ez = interiorVoxel(endZ, startZ);
        if (y < minY || y >= maxY || ey < minY || ey >= maxY || x == Integer.MAX_VALUE || z == Integer.MAX_VALUE || ex == Integer.MAX_VALUE || ez == Integer.MAX_VALUE) return false;
        var section = sameVoxelSection(x, y, z, ex, ey, ez);
        if (section == null) return false;
        var uniform = uniformWithinSection(section, x, y, z, ex, ey, ez);
        if (uniform != null) {
            consumer.acceptWithLoss(uniform.material(), 0.0, 1.0, 0, uniform.lossDbPerMeter());
            return true;
        }
        var layers = layerRuns(section);
        if (layers == null) return false;
        int first = (layers.axis == 1 ? x : layers.axis == 2 ? y : z) & 15;
        int last = (layers.axis == 1 ? ex : layers.axis == 2 ? ey : ez) & 15;
        uniform = uniformInteriorLayer(layers, first, last);
        if (uniform != null) {
            consumer.acceptWithLoss(uniform.material(), 0.0, 1.0, 0, uniform.lossDbPerMeter());
            return true;
        }
        return FrequencyMaterialAttenuation.collectProvenPlanarMaterials(layers, startX, startY, startZ, endX, endY, endZ, consumer);
    }

    private static int interiorVoxel(double coordinate, double other) {
        int voxel = (int) Math.floor(coordinate);
        return other < coordinate && coordinate == voxel ? voxel - 1 : voxel;
    }

    private static double interiorCoordinate(double coordinate, double other) {
        return other < coordinate && coordinate == Math.floor(coordinate) ? Math.nextDown(coordinate) : coordinate;
    }

    FrequencyMaterialSectionSnapshot.Cell uniformAcrossSections(double startX, double startY, double startZ, double endX, double endY, double endZ) {
        if (!(startY >= minY && startY < maxY && endY >= minY && endY < maxY && startX >= Integer.MIN_VALUE && startX < Integer.MAX_VALUE && startZ >= Integer.MIN_VALUE && startZ < Integer.MAX_VALUE && endX >= Integer.MIN_VALUE && endX < Integer.MAX_VALUE && endZ >= Integer.MIN_VALUE && endZ < Integer.MAX_VALUE)) return null;
        int x = (int) Math.floor(startX) >> 4, y = (int) Math.floor(startY) >> 4, z = (int) Math.floor(startZ) >> 4;
        int ex = (int) Math.floor(endX) >> 4, ey = (int) Math.floor(endY) >> 4, ez = (int) Math.floor(endZ) >> 4;
        int span = Math.abs(ex - x) + Math.abs(ey - y) + Math.abs(ez - z);
        if (span == 0 || span > 128) return null;
        double dx = endX - startX, dy = endY - startY, dz = endZ - startZ;
        int sx = Integer.compare(ex, x), sy = Integer.compare(ey, y), sz = Integer.compare(ez, z);
        boolean singleAxis = Math.abs(sx) + Math.abs(sy) + Math.abs(sz) == 1;
        double ix = singleAxis ? 0.0 : 1.0 / dx, iy = singleAxis ? 0.0 : 1.0 / dy, iz = singleAxis ? 0.0 : 1.0 / dz;
        int baseY = minY >> 4;
        FrequencyMaterialSectionSnapshot.Cell first = null;
        Chunk chunk = null;
        for (int i = 0; i <= span; i++) {
            if (chunk == null) chunk = chunkWindow == null ? chunks.get(ChunkPos.asLong(x, z)) : chunkWindow.get(x, z);
            if (chunk == null || !chunk.loaded()) return null;
            int index = y - baseY;
            if (index < 0 || index >= chunk.sections.length) return null;
            var cell = uniformCell(chunk.sections[index]);
            if (cell == null) return null;
            if (first == null) first = cell;
            else if (first != cell && !first.equals(cell)) return null;
            if (x == ex && y == ey && z == ez) return first;
            if (singleAxis) {
                x += sx;
                y += sy;
                z += sz;
                if (sx != 0 || sz != 0) chunk = null;
                continue;
            }

            double tx = x == ex ? Double.POSITIVE_INFINITY : (((double) x + (sx > 0 ? 1 : 0)) * 16.0 - startX) * ix;
            double ty = y == ey ? Double.POSITIVE_INFINITY : (((double) y + (sy > 0 ? 1 : 0)) * 16.0 - startY) * iy;
            double tz = z == ez ? Double.POSITIVE_INFINITY : (((double) z + (sz > 0 ? 1 : 0)) * 16.0 - startZ) * iz;
            double next = Math.min(tx, Math.min(ty, tz));
            if (!(next > 0.0 && next < 1.0)) return null;
            if (tx == next) {
                if (ty - next <= 1.0e-12 || tz - next <= 1.0e-12) return null;
                x += sx;
                chunk = null;
            } else if (ty == next) {
                if (tz - next <= 1.0e-12) return null;
                y += sy;
            } else {
                z += sz;
                chunk = null;
            }
        }
        return null;
    }

    FrequencyMaterialSectionSnapshot.Cell uniformCell(Section section) {
        if (section == null) return null;
        if (skipAir && section.onlyAir()) return airCell;
        return section.snapshot() == null ? null : section.snapshot().uniformCell();
    }

    FrequencyMaterialSectionSnapshot.LayerRuns layerRuns(Section section) {
        if (section == null || section.snapshot() == null || skipAir && section.onlyAir()) return null;
        return section.snapshot().grid().layers();
    }

    FrequencyMaterialSectionSnapshot.LayerRuns jointLayerRuns(Vec3 source, Vec3[] receivers) {
        var section = sameSection(source.x, source.y, source.z, source.x, source.y, source.z);
        if (section == null || uniformCell(section) != null || section.snapshot() == null) return null;
        int x = (int) Math.floor(source.x) & ~15, y = (int) Math.floor(source.y) & ~15, z = (int) Math.floor(source.z) & ~15;
        double lowY = Math.max(y, minY), highX = Math.min(x + 16.0, Integer.MAX_VALUE), highY = Math.min(y + 16.0, maxY), highZ = Math.min(z + 16.0, Integer.MAX_VALUE);
        var grid = section.snapshot().grid();
        var whole = grid.layers();
        if (whole != null) {
            for (var receiver : receivers) {
                if (!(receiver.x >= x && receiver.x < highX && receiver.y >= lowY && receiver.y < highY && receiver.z >= z && receiver.z < highZ)) return null;
            }
            return whole;
        }

        double halfX = x + 8.0, halfY = y + 8.0, halfZ = z + 8.0;
        int sx = source.x < halfX ? 0 : 1, sy = source.y < halfY ? 0 : 1, sz = source.z < halfZ ? 0 : 1;
        int shared = 7;
        for (var receiver : receivers) {
            if (!(receiver.x >= x && receiver.x < highX && receiver.y >= lowY && receiver.y < highY && receiver.z >= z && receiver.z < highZ)) return null;
            if ((receiver.x < halfX ? 0 : 1) != sx) shared &= ~1;
            if ((receiver.y < halfY ? 0 : 1) != sy) shared &= ~2;
            if ((receiver.z < halfZ ? 0 : 1) != sz) shared &= ~4;
            if ((shared & (shared - 1)) == 0) return null;
        }
        for (int axis = 1; axis <= 4; axis <<= 1) {
            int transverse = 7 ^ axis;
            if ((shared & transverse) != transverse) continue;
            int quadrant = axis == 1 ? sy | sz << 1 : axis == 2 ? sx | sz << 1 : sx | sy << 1;
            var region = grid.localLayers(axis, quadrant);
            if (region != null) return region;
        }
        return null;
    }

    int minY() {
        return minY;
    }

    int maxY() {
        return maxY;
    }

    boolean belongsTo(ServerLevel expected) { return level == expected; }

    boolean materialRulesCurrent() {
        return revision == FrequencyMaterialRules.revision();
    }

    boolean enabled() {
        return enabled;
    }

    boolean skipAir() {
        return skipAir;
    }

    double airLoss() {
        return airLoss;
    }

    double effectiveAirLoss() {
        return effectiveAirLoss;
    }

    int exactCoverageSections(ServerLevel expectedLevel, int fromX, int fromY, int fromZ, int toX, int toY, int toZ) {
        if (level != expectedLevel || revision != FrequencyMaterialRules.revision() || enabled != FrequencyMaterialAttenuation.enabled() || skipAir != FrequencyMaterialRules.canSkipAirSections()) return -1;
        int firstX = (fromX - 1) >> 4, lastX = (toX + 1) >> 4;
        int firstZ = (fromZ - 1) >> 4, lastZ = (toZ + 1) >> 4;
        long count = ((long) lastX - firstX + 1) * ((long) lastZ - firstZ + 1);
        if (count != chunks.size()) return -1;
        int firstY = ((fromY - 1) >> 4) - (minY >> 4), lastY = ((toY + 1) >> 4) - (minY >> 4);
        int captured = 0;
        for (var entry : chunks.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            int x = ChunkPos.getX(key), z = ChunkPos.getZ(key);
            if (x < firstX || x > lastX || z < firstZ || z > lastZ) return -1;
            Chunk chunk = entry.getValue();
            if (!chunk.loaded()) continue;
            for (int i = 0; i < chunk.sections.length; i++) {
                boolean required = i >= firstY && i <= lastY;
                if (required != (chunk.sections[i] != null)) return -1;
                if (required) captured++;
            }
        }

        return captured;
    }

    boolean currentPathOnServer(Vec3 start, Vec3 end) {
        if (!server.isSameThread()) throw new IllegalStateException("Snapshot validation requires the server thread");
        if (revision != FrequencyMaterialRules.revision() || enabled != FrequencyMaterialAttenuation.enabled() || skipAir != FrequencyMaterialRules.canSkipAirSections()) return false;
        int minChunkX = ((int) Math.floor(Math.min(start.x, end.x)) - 1) >> 4, maxChunkX = ((int) Math.floor(Math.max(start.x, end.x)) + 1) >> 4;
        int minChunkZ = ((int) Math.floor(Math.min(start.z, end.z)) - 1) >> 4, maxChunkZ = ((int) Math.floor(Math.max(start.z, end.z)) + 1) >> 4;
        int baseSectionY = minY >> 4;
        int first = Math.max(0, (((int) Math.floor(Math.min(start.y, end.y)) - 1) >> 4) - baseSectionY);
        int last = (((int) Math.floor(Math.max(start.y, end.y)) + 1) >> 4) - baseSectionY;
        var source = level.getChunkSource();
        for (int x = minChunkX; x <= maxChunkX; x++) {
            for (int z = minChunkZ; z <= maxChunkZ; z++) {
                Chunk captured = chunks.get(ChunkPos.asLong(x, z));
                if (captured == null) continue;
                LevelChunk current = source.getChunkNow(x, z);
                if (!captured.matches(current) || current == null) return false;
                LevelChunkSection[] sections = current.getSections();
                for (int i = first; i <= last && i < captured.sections.length; i++) {
                    Section saved = captured.sections[i];
                    if (saved != null && (i >= sections.length || !currentSection(saved, sections[i]))) return false;
                }
            }
        }
        return true;
    }

    public boolean currentOnServer() {
        return currentOnServer(false);
    }

    boolean currentOnServer(boolean requireLoaded) {
        if (!server.isSameThread()) {
            throw new IllegalStateException("Snapshot validation requires the server thread");
        }

        if (revision != FrequencyMaterialRules.revision() || enabled != FrequencyMaterialAttenuation.enabled() || skipAir != FrequencyMaterialRules.canSkipAirSections()) {
            return false;
        }

        var source = level.getChunkSource();

        for (var entry : chunks.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            Chunk captured = entry.getValue();

            LevelChunk current = source.getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key));
            if (!captured.matches(current)) {
                return false;
            }

            if (current == null) {
                if (requireLoaded) return false;
                continue;
            }

            LevelChunkSection[] sections = current.getSections();

            for (int i = 0; i < captured.sections.length; i++) {
                Section saved = captured.sections[i];
                if (saved == null) {
                    continue;
                }

                if (i >= sections.length || !currentSection(saved, sections[i])) return false;
            }
        }

        return true;
    }

    public static final class Builder {
        private final ServerLevel level;
        private final MinecraftServer server;
        private final long revision;
        private final boolean enabled;
        private final boolean skipAir;
        private final double airLoss;
        private final double effectiveAirLoss;
        private final Long2ObjectOpenHashMap<Chunk> chunks = new Long2ObjectOpenHashMap<>();
        private boolean freshSections;
        private int minChunkX = Integer.MAX_VALUE, minChunkZ = Integer.MAX_VALUE, maxChunkX = Integer.MIN_VALUE, maxChunkZ = Integer.MIN_VALUE;
        private final FrequencyMaterialCaptureProfile profile = FrequencyMaterialCaptureProfile.current();
        private int capturedSections;
        private int reusedSections;
        private int refreshedSections;
        private FrequencyMaterialWorldSnapshot previous;
        private FrequencyMaterialWorldSnapshot shared;
        private boolean built;

        private Builder(ServerLevel level) {
            this.level = Objects.requireNonNull(level);
            this.server = level.getServer();
            this.revision = FrequencyMaterialRules.revision();
            this.enabled = FrequencyMaterialAttenuation.enabled();
            this.skipAir = FrequencyMaterialRules.canSkipAirSections();
            this.airLoss = FrequencyMaterialRules.airLossDbPerMeter();
            this.effectiveAirLoss = FrequencyMaterialRules.decibelsPerMeter(Blocks.AIR.defaultBlockState());
            requireServerThread();
        }

        private void requireServerThread() {
            if (!server.isSameThread() || built) {
                throw new IllegalStateException("Invalid material snapshot builder access");
            }
        }

        private Builder freshSections() {
            requireServerThread();
            freshSections = true;
            return this;
        }

        Builder reuseSections(FrequencyMaterialWorldSnapshot snapshot) {
            requireServerThread();
            if (!chunks.isEmpty()) throw new IllegalStateException("Set reuse source before capture");
            if (compatible(snapshot)) previous = snapshot;
            return this;
        }

        Builder shareSections(FrequencyMaterialWorldSnapshot snapshot) {
            requireServerThread();
            if (!chunks.isEmpty()) throw new IllegalStateException("Set shared source before capture");
            if (compatible(snapshot) && snapshot != previous) shared = snapshot;
            return this;
        }

        private boolean compatible(FrequencyMaterialWorldSnapshot snapshot) {
            return snapshot != null && snapshot.level == level && snapshot.revision == revision && snapshot.enabled == enabled && snapshot.skipAir == skipAir;
        }

        int reusedSections() { return reusedSections; }
        int refreshedSections() { return refreshedSections; }

        Builder includeBounds(Vec3 start, Vec3 end) {
            requireServerThread();
            Objects.requireNonNull(start);
            Objects.requireNonNull(end);

            if (!Double.isFinite(start.x) || !Double.isFinite(start.y) || !Double.isFinite(start.z) || !Double.isFinite(end.x) || !Double.isFinite(end.y) || !Double.isFinite(end.z)) {
                throw new IllegalArgumentException("Nonfinite material path");
            }

            int minX = (int) Math.floor(Math.min(start.x, end.x));
            int maxX = (int) Math.floor(Math.max(start.x, end.x));
            int minZ = (int) Math.floor(Math.min(start.z, end.z));
            int maxZ = (int) Math.floor(Math.max(start.z, end.z));

            int minChunkX = (minX - 1) >> 4;
            int maxChunkX = (maxX + 1) >> 4;
            int minChunkZ = (minZ - 1) >> 4;
            int maxChunkZ = (maxZ + 1) >> 4;

            long count = ((long) maxChunkX - minChunkX + 1) * ((long) maxChunkZ - minChunkZ + 1);
            if (count > MAX_CHUNKS) {
                throw new IllegalArgumentException("Material snapshot coverage too large");
            }

            int minSectionY = ((int) Math.floor(Math.min(start.y, end.y)) - 1) >> 4;
            int maxSectionY = ((int) Math.floor(Math.max(start.y, end.y)) + 1) >> 4;
            int baseSectionY = level.getMinBuildHeight() >> 4;

            for (int cx = minChunkX; cx <= maxChunkX; cx++) {
                for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                    captureChunk(cx, cz, minSectionY, maxSectionY, baseSectionY);
                }
            }

            return this;
        }

        private void captureChunk(int cx, int cz, int minSectionY, int maxSectionY, int baseSectionY) {
            long key = ChunkPos.asLong(cx, cz);
            Chunk chunk = chunks.get(key);
            LevelChunk loaded = null;
            LevelChunkSection[] sections = null;

            if (chunk == null) {
                if (chunks.size() >= MAX_CHUNKS) {
                    throw new IllegalArgumentException("Material snapshot chunk limit exceeded");
                }

                long started = profile == null ? 0L : System.nanoTime();
                loaded = level.getChunkSource().getChunkNow(cx, cz);
                if (profile != null) {
                    profile.chunkLookups++;
                    if (loaded == null) profile.missingChunks++;
                    profile.chunkLookupNanos += System.nanoTime() - started;
                }
                if (loaded != null) sections = loaded.getSections();
                chunk = new Chunk(loaded, new Section[sections == null ? 0 : sections.length]);
                chunks.put(key, chunk);
                minChunkX = Math.min(minChunkX, cx);
                minChunkZ = Math.min(minChunkZ, cz);
                maxChunkX = Math.max(maxChunkX, cx);
                maxChunkZ = Math.max(maxChunkZ, cz);
            }

            if (!chunk.loaded()) return;
            int first = Math.max(0, minSectionY - baseSectionY);
            int last = Math.min(chunk.sections.length - 1, maxSectionY - baseSectionY);
            while (first <= last && chunk.sections[first] != null) first++;
            if (first > last) return;
            if (loaded == null) loaded = requireSource(chunk.source);
            if (sections == null) sections = loaded.getSections();
            if (sections.length != chunk.sections.length) throw new IllegalStateException("Material chunk changed during capture");

            Chunk prior = previous == null ? null : previous.chunks.get(key);
            if (prior != null && !prior.matches(loaded)) prior = null;
            Chunk sharedChunk = shared == null ? null : shared.chunks.get(key);
            if (sharedChunk != null && !sharedChunk.matches(loaded)) sharedChunk = null;

            for (int i = first; i <= last; i++) {
                if (chunk.sections[i] != null) {
                    continue;
                }

                LevelChunkSection section = sections[i];
                if (section != null && ++capturedSections > MAX_SECTIONS) {
                    throw new IllegalArgumentException("Material snapshot section limit exceeded");
                }

                Section saved = prior == null || i >= prior.sections.length ? null : prior.sections[i];
                if (saved != null && previous.currentSection(saved, section)) {
                    chunk.sections[i] = saved;
                    reusedSections++;
                    continue;
                }

                Section sharedSection = sharedChunk == null || i >= sharedChunk.sections.length ? null : sharedChunk.sections[i];
                if (sharedSection != null && sharedSection != saved && shared.currentSection(sharedSection, section)) {
                    chunk.sections[i] = sharedSection;
                    reusedSections++;
                    if (profile != null) profile.sharedSectionReuses++;
                    continue;
                }

                refreshedSections++;

                if (section == null) {
                    if (profile != null) profile.airSections++;
                    chunk.sections[i] = new Section(null, null, true);
                    continue;
                }

                boolean onlyAir = section.hasOnlyAir();
                FrequencyMaterialSectionSnapshot snapshot = null;

                if (!onlyAir || !skipAir) {
                    if (!(section instanceof FrequencyMaterialSectionAccess access)) {
                        throw new IllegalStateException("Material snapshot Mixin unavailable");
                    }

                    long started = profile == null ? 0L : System.nanoTime();
                    snapshot = freshSections ? FrequencyMaterialSectionSnapshot.capture(section) : access.spectra$materialSnapshot(server);
                    if (profile != null) {
                        profile.sectionRequests++;
                        profile.sectionAccessNanos += System.nanoTime() - started;
                    }
                } else if (profile != null) {
                    profile.airSections++;
                }

                chunk.sections[i] = new Section(section, snapshot, onlyAir);
            }
        }

        public Builder includePath(Vec3 start, Vec3 end) {
            requireServerThread();
            Objects.requireNonNull(start);
            Objects.requireNonNull(end);

            if (!Double.isFinite(start.x) || !Double.isFinite(start.y) || !Double.isFinite(start.z) || !Double.isFinite(end.x) || !Double.isFinite(end.y) || !Double.isFinite(end.z)) {
                throw new IllegalArgumentException("Nonfinite material path");
            }

            double dx = end.x - start.x;
            double dz = end.z - start.z;

            if (!Double.isFinite(dx) || !Double.isFinite(dz)) {
                throw new IllegalArgumentException("Invalid material path");
            }

            int minX = (int) Math.floor(Math.min(start.x, end.x));
            int maxX = (int) Math.floor(Math.max(start.x, end.x));
            int minZ = (int) Math.floor(Math.min(start.z, end.z));
            int maxZ = (int) Math.floor(Math.max(start.z, end.z));

            int minChunkX = (minX - 1) >> 4;
            int maxChunkX = (maxX + 1) >> 4;
            int minChunkZ = (minZ - 1) >> 4;
            int maxChunkZ = (maxZ + 1) >> 4;

            int minSectionY = ((int) Math.floor(Math.min(start.y, end.y)) - 1) >> 4;
            int maxSectionY = ((int) Math.floor(Math.max(start.y, end.y)) + 1) >> 4;
            int baseSectionY = level.getMinBuildHeight() >> 4;

            int cx = ((int) Math.floor(start.x)) >> 4;
            int cz = ((int) Math.floor(start.z)) >> 4;

            int endCx = ((int) Math.floor(end.x)) >> 4;
            int endCz = ((int) Math.floor(end.z)) >> 4;

            if (maxChunkX - minChunkX <= 1 && maxChunkZ - minChunkZ <= 1) {
                for (int x = minChunkX; x <= maxChunkX; x++) for (int z = minChunkZ; z <= maxChunkZ; z++) captureChunk(x, z, minSectionY, maxSectionY, baseSectionY);
                return this;
            }

            int stepX = Double.compare(dx, 0.0);
            int stepZ = Double.compare(dz, 0.0);

            double nextX = stepX > 0 ? (((long) cx + 1L) * 16.0 - start.x) / dx : stepX < 0 ? ((long) cx * 16.0 - start.x) / dx : Double.POSITIVE_INFINITY;
            double nextZ = stepZ > 0 ? (((long) cz + 1L) * 16.0 - start.z) / dz : stepZ < 0 ? ((long) cz * 16.0 - start.z) / dz : Double.POSITIVE_INFINITY;

            double deltaX = stepX == 0 ? Double.POSITIVE_INFINITY : 16.0 / Math.abs(dx);
            double deltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : 16.0 / Math.abs(dz);

            while (true) {
                captureNearby(cx, cz, minChunkX, maxChunkX, minChunkZ, maxChunkZ, minSectionY, maxSectionY, baseSectionY);

                double next = Math.min(nextX, nextZ);
                if (!(next < 1.0)) {
                    break;
                }

                if (nextX <= next) {
                    cx += stepX;
                    nextX += deltaX;
                }

                if (nextZ <= next) {
                    cz += stepZ;
                    nextZ += deltaZ;
                }
            }

            captureNearby(endCx, endCz, minChunkX, maxChunkX, minChunkZ, maxChunkZ, minSectionY, maxSectionY, baseSectionY);
            return this;
        }

        private void captureNearby(int cx, int cz, int minChunkX, int maxChunkX, int minChunkZ, int maxChunkZ, int minSectionY, int maxSectionY, int baseSectionY) {
            int firstX = Math.max(minChunkX, cx - 1);
            int lastX = Math.min(maxChunkX, cx + 1);
            int firstZ = Math.max(minChunkZ, cz - 1);
            int lastZ = Math.min(maxChunkZ, cz + 1);

            for (int x = firstX; x <= lastX; x++) {
                for (int z = firstZ; z <= lastZ; z++) {
                    captureChunk(x, z, minSectionY, maxSectionY, baseSectionY);
                }
            }
        }

        public FrequencyMaterialWorldSnapshot build() {
            requireServerThread();
            built = true;

            if (revision != FrequencyMaterialRules.revision() || enabled != FrequencyMaterialAttenuation.enabled() || skipAir != FrequencyMaterialRules.canSkipAirSections()) {
                throw new IllegalStateException("Material rules changed during capture");
            }

            long started = profile == null ? 0L : System.nanoTime();
            var result = new FrequencyMaterialWorldSnapshot(level, chunks, ChunkWindow.create(chunks, minChunkX, minChunkZ, maxChunkX, maxChunkZ), revision, enabled, skipAir, airLoss, effectiveAirLoss);
            previous = null;
            shared = null;
            if (profile != null) profile.freezeNanos += System.nanoTime() - started;
            return result;
        }
    }
}