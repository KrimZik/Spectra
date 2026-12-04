package com.krimzik.spectra.api.material;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

import java.util.Objects;

public final class FrequencyMaterialWorldSnapshot {
    private static final int MAX_CHUNKS = 1024;
    private static final int MAX_SECTIONS = 8192;

    private record Section(LevelChunkSection source, FrequencyMaterialSectionSnapshot snapshot, boolean onlyAir) {}

    static final class Chunk {
        private final LevelChunk source;
        private final Section[] sections;

        private Chunk(LevelChunk source, Section[] sections) {
            this.source = source;
            this.sections = sections;
        }

        boolean loaded() {
            return source != null;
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

        static ChunkWindow create(Long2ObjectOpenHashMap<Chunk> chunks) {
            if (chunks.isEmpty()) {
                return null;
            }

            int minX = Integer.MAX_VALUE;
            int minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int maxZ = Integer.MIN_VALUE;

            for (var entry : chunks.long2ObjectEntrySet()) {
                long key = entry.getLongKey();
                int x = ChunkPos.getX(key);
                int z = ChunkPos.getZ(key);
                minX = Math.min(minX, x);
                minZ = Math.min(minZ, z);
                maxX = Math.max(maxX, x);
                maxZ = Math.max(maxZ, z);
            }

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

    private FrequencyMaterialWorldSnapshot(ServerLevel level, Long2ObjectOpenHashMap<Chunk> chunks, long revision, boolean enabled, boolean skipAir, double airLoss, double effectiveAirLoss) {
        this.level = level;
        this.server = level.getServer();
        this.chunks = chunks;
        this.chunkWindow = ChunkWindow.create(chunks);
        this.minY = level.getMinBuildHeight();
        this.maxY = level.getMaxBuildHeight();
        this.revision = revision;
        this.enabled = enabled;
        this.skipAir = skipAir;
        this.airLoss = airLoss;
        this.effectiveAirLoss = effectiveAirLoss;
    }

    public static Builder builder(ServerLevel level) {
        var profile = FrequencyMaterialCaptureProfile.current();
        long started = profile == null ? 0L : System.nanoTime();
        Builder builder = new Builder(level);
        if (profile != null) profile.builderSetupNanos += System.nanoTime() - started;
        return builder;
    }

    Object sectionIdentityAt(int x, int y, int z) {
        if (y < minY || y >= maxY) return null;
        Chunk chunk = chunks.get(ChunkPos.asLong(x >> 4, z >> 4));
        if (chunk == null || !chunk.loaded()) return null;
        int index = (y >> 4) - (minY >> 4);
        return index >= 0 && index < chunk.sections.length ? chunk.sections[index] : null;
    }

    private boolean currentSection(Section saved, LevelChunkSection section) {
        if (saved == null || saved.source() != section) return false;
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

    int minY() {
        return minY;
    }

    int maxY() {
        return maxY;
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
            if (current != captured.source) {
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
        private final Long2ObjectOpenHashMap<MutableChunk> chunks = new Long2ObjectOpenHashMap<>();
        private final FrequencyMaterialCaptureProfile profile = FrequencyMaterialCaptureProfile.current();
        private int capturedSections;
        private int reusedSections;
        private int refreshedSections;
        private FrequencyMaterialWorldSnapshot previous;
        private boolean built;

        private static final class MutableChunk {
            final LevelChunk source;
            final LevelChunkSection[] sections;
            final Section[] captured;

            MutableChunk(LevelChunk source) {
                this.source = source;
                this.sections = source == null ? new LevelChunkSection[0] : source.getSections();
                this.captured = new Section[sections.length];
            }

            Chunk freeze() {
                return new Chunk(source, captured.clone());
            }
        }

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

        Builder reuseSections(FrequencyMaterialWorldSnapshot snapshot) {
            requireServerThread();
            if (!chunks.isEmpty()) throw new IllegalStateException("Set reuse source before capture");
            if (snapshot != null && snapshot.level == level && snapshot.revision == revision && snapshot.enabled == enabled && snapshot.skipAir == skipAir) previous = snapshot;
            return this;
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
            MutableChunk chunk = chunks.get(key);

            if (chunk == null) {
                if (chunks.size() >= MAX_CHUNKS) {
                    throw new IllegalArgumentException("Material snapshot chunk limit exceeded");
                }

                long started = profile == null ? 0L : System.nanoTime();
                LevelChunk loaded = level.getChunkSource().getChunkNow(cx, cz);
                if (profile != null) {
                    profile.chunkLookups++;
                    if (loaded == null) profile.missingChunks++;
                    profile.chunkLookupNanos += System.nanoTime() - started;
                }
                chunk = new MutableChunk(loaded);
                chunks.put(key, chunk);
            }

            if (chunk.source == null) {
                return;
            }

            Chunk prior = previous == null ? null : previous.chunks.get(key);
            if (prior != null && prior.source != chunk.source) prior = null;
            int first = Math.max(0, minSectionY - baseSectionY);
            int last = Math.min(chunk.sections.length - 1, maxSectionY - baseSectionY);

            for (int i = first; i <= last; i++) {
                if (chunk.captured[i] != null) {
                    continue;
                }

                LevelChunkSection section = chunk.sections[i];
                if (section != null && ++capturedSections > MAX_SECTIONS) {
                    throw new IllegalArgumentException("Material snapshot section limit exceeded");
                }

                Section saved = prior == null || i >= prior.sections.length ? null : prior.sections[i];
                if (saved != null && previous.currentSection(saved, section)) {
                    chunk.captured[i] = saved;
                    reusedSections++;
                    continue;
                }

                refreshedSections++;

                if (section == null) {
                    if (profile != null) profile.airSections++;
                    chunk.captured[i] = new Section(null, null, true);
                    continue;
                }

                boolean onlyAir = section.hasOnlyAir();
                FrequencyMaterialSectionSnapshot snapshot = null;

                if (!onlyAir || !skipAir) {
                    if (!(section instanceof FrequencyMaterialSectionAccess access)) {
                        throw new IllegalStateException("Material snapshot Mixin unavailable");
                    }

                    long started = profile == null ? 0L : System.nanoTime();
                    snapshot = access.spectra$materialSnapshot(server);
                    if (profile != null) {
                        profile.sectionRequests++;
                        profile.sectionAccessNanos += System.nanoTime() - started;
                    }
                } else if (profile != null) {
                    profile.airSections++;
                }

                chunk.captured[i] = new Section(section, snapshot, onlyAir);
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
            Long2ObjectOpenHashMap<Chunk> frozen = new Long2ObjectOpenHashMap<>(chunks.size());
            for (var entry : chunks.long2ObjectEntrySet()) {
                frozen.put(entry.getLongKey(), entry.getValue().freeze());
            }

            var result = new FrequencyMaterialWorldSnapshot(level, frozen, revision, enabled, skipAir, airLoss, effectiveAirLoss);
            if (profile != null) profile.freezeNanos += System.nanoTime() - started;
            return result;
        }
    }
}