package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveLosslessRegion;
import com.krimzik.spectra.math.WavePathGeometry;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.SectionPos;

import java.util.ArrayList;
import java.util.List;

final class WaveMaterialLosslessIndex {
    private record Bounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        static Bounds of(WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx) {
            double minX = Double.POSITIVE_INFINITY, minY = minX, minZ = minX;
            double maxX = Double.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
            for (var endpoints : new WavePathGeometry.Point[][]{tx, rx}) for (var point : endpoints) {
                minX = Math.min(minX, point.x()); minY = Math.min(minY, point.y()); minZ = Math.min(minZ, point.z());
                maxX = Math.max(maxX, point.x()); maxY = Math.max(maxY, point.y()); maxZ = Math.max(maxZ, point.z());
            }
            return new Bounds(minX, minY, minZ, maxX, maxY, maxZ);
        }

        boolean valid() {
            return Double.isFinite(minX) && Double.isFinite(minY) && Double.isFinite(minZ) && Double.isFinite(maxX) && Double.isFinite(maxY) && Double.isFinite(maxZ) && minX <= maxX && minY <= maxY && minZ <= maxZ && Math.max(Math.abs(minX), Math.abs(maxX)) <= 30_000_000.0 && Math.max(Math.abs(minY), Math.abs(maxY)) <= 30_000_000.0 && Math.max(Math.abs(minZ), Math.abs(maxZ)) <= 30_000_000.0;
        }
    }

    private record SectionPosition(int x, int y, int z) {}
    private record Dependency(SectionPosition position, Object identity) {}
    private record Key(Bounds bounds, boolean reflections, double frequency, long revision, boolean skipAir, double airLoss, double effectiveAirLoss, int minY, int maxY) {}

    static final class Proof {
        private final Key key;
        private final List<Dependency> dependencies;
        private final boolean zeroDirectLoss;
        private final WaveLosslessRegion region;

        private Proof(Key key, List<Dependency> dependencies, boolean zeroDirectLoss, WaveLosslessRegion region) {
            this.key = key;
            this.dependencies = List.copyOf(dependencies);
            this.zeroDirectLoss = zeroDirectLoss;
            this.region = region;
        }

        boolean zeroDirectLoss() { return zeroDirectLoss; }
        WaveLosslessRegion region() { return region; }
        int dependencyCount() { return dependencies.size(); }

        private boolean matches(FrequencyMaterialWorldSnapshot snapshot, Key key) {
            if (!this.key.equals(key)) return false;
            for (Dependency dependency : dependencies) {
                SectionPosition p = dependency.position();
                if (snapshot.sectionIdentityAt(p.x(), p.y(), p.z()) != dependency.identity()) return false;
            }

            return true;
        }
    }

    record Access(Proof proof, boolean hit) {}

    private WaveMaterialLosslessIndex() {}

    static Access acquire(FrequencyMaterialWorldSnapshot snapshot, double frequency, long revision, WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx, boolean reflections, Proof previous) {
        Bounds bounds = Bounds.of(tx, rx);
        Key key = new Key(bounds, reflections, frequency, revision, snapshot.skipAir(), snapshot.airLoss(), snapshot.effectiveAirLoss(), snapshot.minY(), snapshot.maxY());
        if (previous != null && previous.matches(snapshot, key)) return new Access(previous, true);
        var lookup = FrequencyMaterialRules.frequencyLossLookup(frequency);
        Long2ObjectOpenHashMap<Dependency> dependencies = new Long2ObjectOpenHashMap<>();

        WaveLosslessRegion.Cells reader = (x, y, z) -> {
            long sectionKey = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
            if (!dependencies.containsKey(sectionKey)) {
                var position = new SectionPosition(x & ~15, y & ~15, z & ~15);
                dependencies.put(sectionKey, new Dependency(position, snapshot.sectionIdentityAt(x, y, z)));
            }

            return state(snapshot, lookup, x, y, z);
        };

        boolean direct = bounds.valid() && airZero(snapshot, lookup) && zeroLossBounds(snapshot, bounds, reader);
        WaveLosslessRegion region = direct && reflections ? WaveLosslessRegion.expand(tx, rx, reader) : null;
        return new Access(new Proof(key, new ArrayList<>(dependencies.values()), direct, region), false);
    }

    static WaveLosslessRegion reflectionRegion(FrequencyMaterialWorldSnapshot snapshot, double frequency, WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx) {
        var lookup = FrequencyMaterialRules.frequencyLossLookup(frequency);
        if (!airZero(snapshot, lookup)) return null;
        return WaveLosslessRegion.expand(tx, rx, (x, y, z) -> state(snapshot, lookup, x, y, z));
    }

    private static boolean airZero(FrequencyMaterialWorldSnapshot snapshot, FrequencyMaterialRules.FrequencyLossLookup lookup) {
        return (lookup == null ? snapshot.airLoss() : lookup.airLoss(snapshot.airLoss())) == 0.0 && (lookup == null ? snapshot.effectiveAirLoss() : lookup.airLoss(snapshot.effectiveAirLoss())) == 0.0;
    }

    private static boolean zeroLossBounds(FrequencyMaterialWorldSnapshot snapshot, Bounds b, WaveLosslessRegion.Cells reader) {
        int x0 = (int) Math.floor(Math.nextDown(b.minX())), x1 = (int) Math.floor(Math.nextUp(b.maxX()));
        int y0 = (int) Math.floor(Math.nextDown(b.minY())), y1 = (int) Math.floor(Math.nextUp(b.maxY()));
        int z0 = (int) Math.floor(Math.nextDown(b.minZ())), z1 = (int) Math.floor(Math.nextUp(b.maxZ()));
        if (y0 < snapshot.minY() || y1 >= snapshot.maxY()) return false;
        if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 8192L) return false;
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) for (int y = y0; y <= y1; y++) {
            if (reader.state(x, y, z) != 0) return false;
        }

        return true;
    }

    private static int state(FrequencyMaterialWorldSnapshot snapshot, FrequencyMaterialRules.FrequencyLossLookup lookup, int x, int y, int z) {
        if (y < snapshot.minY() || y >= snapshot.maxY()) return -1;
        try {
            var chunk = snapshot.chunk(x >> 4, z >> 4);
            if (!chunk.loaded()) return -1;
            int index = (y >> 4) - (snapshot.minY() >> 4);
            if (snapshot.skipAir() && chunk.onlyAir(index)) return 0;
            var section = chunk.section(index);
            if (section == null) return -1;
            var cell = section.cell(x & 15, y & 15, z & 15);
            if (cell == null) return -1;
            double loss = lookup == null ? cell.lossDbPerMeter() : lookup.loss(cell.profileIndex(), cell.lossDbPerMeter());
            return loss == 0.0 ? 0 : Double.isFinite(loss) && loss > 0.0 ? 1 : -1;
        } catch (IllegalStateException exception) {
            return -1;
        }
    }
}