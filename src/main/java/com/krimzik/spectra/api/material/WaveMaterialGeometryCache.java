package com.krimzik.spectra.api.material;

import org.jetbrains.annotations.ApiStatus;
import com.krimzik.spectra.api.ReceptionPairDiagnostics;

import com.krimzik.spectra.math.WavePathSolver;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.propagation.WaveMedium;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.resources.ResourceLocation;
import dev.ryanhcode.sable.companion.math.Pose3d;
import org.joml.Vector3d;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import com.krimzik.spectra.math.WaveLosslessRegion;
import com.krimzik.spectra.math.StationaryReflectionCache;

@ApiStatus.Internal
public final class WaveMaterialGeometryCache {
    static final MinecraftWaveMediumResolver DIAGNOSTIC_RESOLVER = new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), Map.of(FrequencyMaterialClassifier.STONE, new WaveMedium(3000.0, 3.0, 0.0), FrequencyMaterialClassifier.METAL, new WaveMedium(3000.0, 6.0, 0.0)), List.of());
    private static final double GEOMETRY_REFERENCE_FREQUENCY = 1.0;
    private static final int MAX_ENTRIES = 8;
    private static final int MAX_RETAINED_WORLDS = 8;
    private static final int LARGE_WORLD_CELLS = 65536;
    private static final int MAX_SMALL_WORLDS = 40;
    private static final int SMALL_WORLD_BUDGET = 1048576;
    private static final int MAX_RETAINED_INTERFACES = 65536;
    private static final int MAX_RETAINED_SURFACES = 32768;
    private static final int MAX_JOINT_SCOPES = 64;
    static final int MAX_COVERAGE_CELLS = 262144;
    private static final int TILE_EDGE = 31;
    private final Map<Key, Entry> cached = new LinkedHashMap<>(16, 0.75f, true);

    private final LinkedHashMap<Key, RetainedWorld> retainedWorlds = new LinkedHashMap<>();

    private final LinkedHashMap<Key, RetainedWorld> smallWorlds = new LinkedHashMap<>();
    private int smallWorldWeight;
    private final LinkedHashMap<Key, String> discardedWorlds = new LinkedHashMap<>();

    private final StationaryReflectionCache stationaryPaths = new StationaryReflectionCache();
    private final StationaryJointPathCache jointPaths = new StationaryJointPathCache();
    private final JointPathScopeIndex<Key> jointScopes = new JointPathScopeIndex<>(MAX_JOINT_SCOPES);
    private final ShipPreparationStats shipPreparation = new ShipPreparationStats();

    static final class ShipPreparationStats {
        final LongAdder localBuilds = new LongAdder(), localHits = new LongAdder();
        final LongAdder shipPlaneBuilds = new LongAdder(), shipPlaneHits = new LongAdder();
        final LongAdder combinedBuilds = new LongAdder(), combinedHits = new LongAdder();

        String summary() {
            return "localBuilds=" + localBuilds.sum() + " localHits=" + localHits.sum() + " shipPlaneBuilds=" + shipPlaneBuilds.sum() + " shipPlaneHits=" + shipPlaneHits.sum() + " combinedBuilds=" + combinedBuilds.sum() + " combinedHits=" + combinedHits.sum();
        }
    }

    public String shipPreparationSummary() { return shipPreparation.summary(); }

    public void useStationaryPaths(boolean enabled) {
        stationaryPaths.setEnabled(enabled);
        jointPaths.setEnabled(enabled);
    }

    public String jointPathSummary() { return jointPaths.summary() + " " + jointScopes.summary(); }

    public void useReflectionGeometryTrace(boolean enabled) { stationaryPaths.setGeometryEnabled(enabled); }

    public StationaryReflectionCache.Stats stationaryPathStats() { return stationaryPaths.stats(); }

    private final Map<ServerLevel, Scope> scopes = new WeakHashMap<>();

    private static final class Scope {
        volatile boolean active = true;
        private LinkedHashMap<Bounds, java.lang.ref.WeakReference<WaveMaterialGeometry.CellGrid>> tiles;
        private long tileRevision;

        synchronized WaveMaterialGeometry.CellGrid lookup(Bounds bounds, long revision) {
            if (tiles == null || tileRevision != revision) return null;
            var reference = tiles.get(bounds);
            return reference == null ? null : reference.get();
        }

        synchronized void remember(Bounds bounds, WaveMaterialGeometry.CellGrid grid, long revision) {
            if (tiles == null || tileRevision != revision) {
                tiles = new LinkedHashMap<>(32, 0.75f, true);
                tileRevision = revision;
            }
            tiles.put(bounds, new java.lang.ref.WeakReference<>(grid));
            if (tiles.size() > 128) tiles.pollFirstEntry();
        }
    }

    private record ShipLossKey(double frequency, Object lossKey) {}

    private record Key(ServerLevel level, Bounds geometry, Bounds capture, MinecraftWaveMediumResolver resolver, double frequency, Bounds owned) {}

    private record RetainedWorld(Object scope, long revision, Prepared prepared) {}

    public record Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public Bounds {
            long w = (long) maxX - minX + 1, h = (long) maxY - minY + 1, d = (long) maxZ - minZ + 1;
            if (w <= 0 || h <= 0 || d <= 0 || w > MAX_COVERAGE_CELLS || h > MAX_COVERAGE_CELLS || d > MAX_COVERAGE_CELLS || w * h > MAX_COVERAGE_CELLS || w * h * d > MAX_COVERAGE_CELLS || minX == Integer.MIN_VALUE || minY == Integer.MIN_VALUE || minZ == Integer.MIN_VALUE || maxX == Integer.MAX_VALUE || maxY == Integer.MAX_VALUE || maxZ == Integer.MAX_VALUE)
                throw new IllegalArgumentException("Invalid wave geometry bounds");
        }

        int cells() {
            return (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        }

        List<Bounds> tiles() {
            if (cells() <= 32768) return List.of(this);
            var result = new ArrayList<Bounds>();
            for (long y = minY; y <= maxY; y += TILE_EDGE)
                for (long z = minZ; z <= maxZ; z += TILE_EDGE)
                    for (long x = minX; x <= maxX; x += TILE_EDGE)
                        result.add(new Bounds((int) x, (int) y, (int) z, (int) Math.min(x + TILE_EDGE, maxX), (int) Math.min(y + TILE_EDGE, maxY), (int) Math.min(z + TILE_EDGE, maxZ)));
            return List.copyOf(result);
        }

        private static int tileEnd(int start, int min, int max) {
            if (max - min <= TILE_EDGE) return max;
            return (int) Math.min((long) max, (long) start + TILE_EDGE - Math.floorMod(start, TILE_EDGE));
        }

        List<Bounds> alignedTiles() {
            var result = new ArrayList<Bounds>();
            for (int y = minY, top; ; y = top) {
                top = tileEnd(y, minY, maxY);
                for (int z = minZ, back; ; z = back) {
                    back = tileEnd(z, minZ, maxZ);
                    for (int x = minX, right; ; x = right) {
                        right = tileEnd(x, minX, maxX);
                        result.add(new Bounds(x, y, z, right, top, back));
                        if (right == maxX) break;
                    }
                    if (back == maxZ) break;
                }
                if (top == maxY) break;
            }
            return result;
        }

        boolean containsCell(int x, int y, int z) {
            return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }

        boolean contains(Bounds other) {
            return minX <= other.minX && minY <= other.minY && minZ <= other.minZ && maxX >= other.maxX && maxY >= other.maxY && maxZ >= other.maxZ;
        }
    }

    record Access(Entry entry, String reason, int reusedSections, int refreshedSections) {
        boolean hit() { return reason.equals("hit"); }
    }

    record Prepared(WavePathSolver.PreparedSurfaces surfaces, int surfaceCount, int interfaces, int missingCells, int cells, WaveMaterialGeometry.CellGrid grid, List<WaveMaterialGeometry.CellGrid> tiles, List<WavePathSolver.Surface> rawSurfaces, WaveMaterialGeometry.DiffractionGeometry diffraction) {}

    public static final class Entry {
        private final StationaryReflectionCache stationaryPaths;
        private final StationaryJointPathCache jointPaths;
        private final ShipPreparationStats shipPreparation;
        private final Object stationaryPathScope;
        private final Object jointPathScope;
        private final Map<Object, Object> shipScopes = new LinkedHashMap<>(8, 0.75f, true);
        private final Map<Object, WaveReceptionReflection.PreparedShipGeometry> preparedShips = new LinkedHashMap<>(4, 0.75f, true);
        private volatile WaveReceptionReflection.LocalGeometry localReflectionGeometry;
        private final ServerLevel level;
        private final Bounds geometryBounds;
        private final Scope scope;
        private final Bounds owned;
        private final MinecraftWaveMediumResolver resolver;
        private final double frequency;
        private final long revision;
        private final FrequencyMaterialWorldSnapshot snapshot;
        private final StructureMaterialCoverage structureCoverage;
        private volatile Prepared prepared;
        private String worldOrigin = "NEW";
        private boolean restoredWorld, reusedMaterials;
        private volatile int refractionPresence;
        private Prepared priorPrepared;
        private volatile WaveMaterialLosslessIndex.Proof proof;
        private final AtomicInteger reflectionProofUses = new AtomicInteger();
        private volatile WaveLosslessRegion reflectionRegion;

        private Entry(StationaryReflectionCache stationaryPaths, StationaryJointPathCache jointPaths, ShipPreparationStats shipPreparation, ServerLevel level, Bounds geometryBounds, Scope scope, MinecraftWaveMediumResolver resolver, double frequency, long revision, FrequencyMaterialWorldSnapshot snapshot, Prepared priorPrepared, WaveMaterialLosslessIndex.Proof proof, Bounds owned, Object jointPathScope) {
            this(stationaryPaths, jointPaths, shipPreparation, level, geometryBounds, scope, resolver, frequency, revision, snapshot, priorPrepared, proof, owned, jointPathScope, null);
        }

        private Entry(StationaryReflectionCache stationaryPaths, StationaryJointPathCache jointPaths, ShipPreparationStats shipPreparation, ServerLevel level, Bounds geometryBounds, Scope scope, MinecraftWaveMediumResolver resolver, double frequency, long revision, FrequencyMaterialWorldSnapshot snapshot, Prepared priorPrepared, WaveMaterialLosslessIndex.Proof proof, Bounds owned, Object jointPathScope, StructureMaterialCoverage structureCoverage) {
            this.stationaryPaths = stationaryPaths;
            this.jointPaths = jointPaths;
            this.jointPathScope = jointPathScope;
            this.stationaryPathScope = jointPathScope == null ? new Object() : jointPathScope;
            this.shipPreparation = shipPreparation;
            this.level = level;
            this.geometryBounds = geometryBounds;
            this.scope = scope;
            this.owned = owned;
            this.resolver = resolver;
            this.frequency = frequency;
            this.revision = revision;
            this.snapshot = snapshot;
            this.structureCoverage = structureCoverage;
            this.priorPrepared = priorPrepared;
            this.proof = proof;
        }

        static Entry forStructure(StructureMaterialCoverage coverage, StructureMaterialGeometry geometry) {
            long revision = FrequencyMaterialRules.revision();
            coverage.snapshot().requireCurrentRules();
            var entry = new Entry(null, null, new ShipPreparationStats(), null, geometry.bounds(), new Scope(), geometry.resolver(), GEOMETRY_REFERENCE_FREQUENCY, revision, null, null, null, coverage.bounds(), null, coverage);
            entry.prepared = geometry.prepared();
            entry.requireRevision();
            return entry;
        }

        StructureMaterialCoverage structureCoverage() { return structureCoverage; }

        boolean belongsTo(ServerLevel level, Bounds bounds) { return this.level == level && owned == null && geometryBounds.equals(bounds); }

        public FrequencyMaterialWorldSnapshot snapshot() { return snapshot; }

        StationaryJointPathCache jointPaths(WavePathSolver.PreparedSurfaces surfaces, Bounds bounds) {
            var geometry = prepared;
            return jointPathScope != null && geometryRevisionCurrent() && owned == null && geometryBounds.equals(bounds) && geometry != null && geometry.missingCells() == 0 && surfaces == geometry.surfaces() ? jointPaths : null;
        }

        StationaryJointPathCache jointShipPaths(Bounds bounds) {
            var geometry = prepared;
            return jointPathScope != null && geometryRevisionCurrent() && owned == null && geometryBounds.equals(bounds) && geometry != null && geometry.missingCells() == 0 ? jointPaths : null;
        }

        Object jointPathScope() { return jointPathScope; }

        Object captureIdentity() { return stationaryPathScope; }

        StationaryReflectionCache.Paths stationaryPaths(WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point tx, WavePathGeometry.Point rx, double frequency, double amplitude, int maxPaths, int maxBounces) {
            var geometry = prepared;
            if (!stationaryPaths.enabled() || maxPaths < 2 || maxPaths > 8 || !(amplitude > 0.0) || !Double.isFinite(amplitude) || !scope.active || revision != FrequencyMaterialRules.revision() || geometry == null || geometry.missingCells() != 0 || surfaces != geometry.surfaces()) return null;
            Object lossKey = FrequencyMaterialRules.reflectionLossKey(frequency, snapshot.enabled());
            if (lossKey == null) return null;
            return stationaryPaths.resolve(stationaryPathScope, tx, rx, amplitude, maxPaths, maxBounces, lossKey, surfaces, () -> new SnapshotWaveTransmission(snapshot, frequency, reflectionRegion(tx, rx)), lossKey instanceof FrequencyMaterialRules.ReflectionLossKey);
        }

        Object stationaryShipScope(Object state) {
            synchronized (shipScopes) {
                Object token = shipScopes.get(state);
                if (token != null) return token;
                token = new Object();
                shipScopes.put(state, token);
                while (shipScopes.size() > 8) shipScopes.remove(shipScopes.keySet().iterator().next());
                return token;
            }
        }

        StationaryReflectionCache.Paths stationaryShipPaths(Object shipScope, WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point tx, WavePathGeometry.Point rx, double frequency, double amplitude, int maxPaths, int maxBounces, java.util.function.Supplier<WavePathSolver.PathTransmission> transmission) {
            if (!stationaryPaths.enabled() || shipScope == null || maxPaths < 2 || maxPaths > 8 || !(amplitude > 0.0) || !Double.isFinite(amplitude) || !scope.active || revision != FrequencyMaterialRules.revision() || prepared == null || prepared.missingCells() != 0) return null;
            Object lossKey = FrequencyMaterialRules.reflectionLossKey(frequency, snapshot.enabled());
            if (lossKey == null) return null;
            return stationaryPaths.resolve(shipScope, tx, rx, amplitude, maxPaths, maxBounces, new ShipLossKey(frequency, lossKey), surfaces, transmission, true);
        }

        WaveReceptionReflection.LocalGeometry localReflectionGeometry() {
            var geometry = localReflectionGeometry;
            if (geometry != null) {
                shipPreparation.localHits.increment();
                return geometry;
            }

            synchronized (this) {
                if (localReflectionGeometry == null) {
                    localReflectionGeometry = new WaveReceptionReflection.LocalGeometry(prepare().rawSurfaces());
                    shipPreparation.localBuilds.increment();
                } else shipPreparation.localHits.increment();
                return localReflectionGeometry;
            }
        }

        ShipPreparationStats shipPreparationStats() { return shipPreparation; }

        WaveReceptionReflection.PreparedShipGeometry preparedShipGeometry(Object state, java.util.function.Supplier<WaveReceptionReflection.PreparedShipGeometry> builder) {
            requireRevision();
            synchronized (preparedShips) {
                var existing = preparedShips.get(state);
                if (existing != null) {
                    shipPreparation.combinedHits.increment();
                    return existing;
                }
            }

            var built = builder.get();
            if (built == null) return null;
            shipPreparation.combinedBuilds.increment();
            requireRevision();
            synchronized (preparedShips) {
                var existing = preparedShips.get(state);
                if (existing != null) return existing;
                preparedShips.put(state, built);
                while (preparedShips.size() > 2) preparedShips.remove(preparedShips.keySet().iterator().next());
                return built;
            }
        }

        public WavePathSolver.PreparedSurfaces preparedSurfaces() { return prepare().surfaces(); }

        public List<WavePathSolver.Surface> rawSurfaces() { return prepare().rawSurfaces(); }

        public boolean completeGeometry() {
            var timing = ReceptionPairDiagnostics.current();
            if (timing == null || jointPathScope == null) return prepare().missingCells() == 0;
            long started = System.nanoTime();
            var stage = prepared == null ? ReceptionPairDiagnostics.Stage.WORLD_BUILD : restoredWorld ? ReceptionPairDiagnostics.Stage.WORLD_RESTORED : ReceptionPairDiagnostics.Stage.WORLD_HIT;
            var result = prepare();
            timing.record(stage == ReceptionPairDiagnostics.Stage.WORLD_BUILD && reusedMaterials ? ReceptionPairDiagnostics.Stage.WORLD_REFRESH : stage, started);
            timing.worldGeometry(worldOrigin, result.interfaces(), result.surfaceCount(), result.cells(), reusedMaterials);
            return result.missingCells() == 0;
        }

        List<WaveMaterialGeometry.DiffractionEdge> diffractionEdges() {
            requireRevision();
            var geometry = prepare();
            var edges = geometry.diffraction().edges(geometry.tiles());
            requireRevision();
            return edges;
        }

        WaveDiffractionPairs diffractionPairs() {
            requireRevision();
            var geometry = prepare();
            var pairs = geometry.diffraction().pairs(geometry.tiles());
            requireRevision();
            return pairs;
        }

        boolean mayRefract() {
            int presence = refractionPresence;
            if (presence != 0) return presence == 2;
            synchronized (this) {
                presence = refractionPresence;
                if (presence != 0) return presence == 2;
                requireRevision();
                var speeds = FrequencyMaterialRules.captureRefractionSpeeds();
                boolean configured = false;
                if (speeds.configured()) {
                    var geometry = prepare();
                    configured = geometry.missingCells() != 0;
                    if (!configured) {
                        for (var tile : geometry.tiles()) {
                            if (tileMayRefract(tile, speeds)) {
                                configured = true;
                                break;
                            }
                        }
                    }
                }

                requireRevision();
                refractionPresence = configured ? 2 : 1;
                return configured;
            }
        }

        private static boolean tileMayRefract(WaveMaterialGeometry.CellGrid tile, FrequencyMaterialRules.RefractionSpeeds speeds) {
            if (tile.geometry().missingCells() != 0) return true;
            var materials = tile.materials();
            var interfaces = tile.geometry().interfaces();
            if (interfaces.size() < materials.length / 2) {
                if (speeds.configured(materials[0])) return true;
                for (var face : interfaces) {
                    if (speeds.configured(face.negative()) || speeds.configured(face.positive())) return true;
                }

                return false;
            }

            ResourceLocation previous = null;
            for (ResourceLocation material : materials) {
                if (material == null) return true;
                if (material == previous) continue;
                if (speeds.configured(material)) return true;
                previous = material;
            }

            return false;
        }

        Bounds planarProofBounds(FrequencyMaterialWorldSnapshot source) {
            Prepared geometry = prepared;
            return source == snapshot && owned == null && geometry != null && geometry.grid() != null && geometry.missingCells() == 0 && geometryRevisionCurrent() ? geometryBounds : null;
        }

        public boolean matchesMaterialInterface(int axis, double plane, double x, double y, double z, ResourceLocation negative, ResourceLocation positive) {
            requireRevision();
            Prepared geometry = prepared;
            if (geometry == null) geometry = prepare();
            return WaveMaterialGeometry.matchesMaterialInterface(geometry.tiles(), axis, plane, x, y, z, negative, positive);
        }

        ResourceLocation materialAt(int x, int y, int z) {
            requireRevision();
            Prepared geometry = prepared;
            if (geometry == null) geometry = prepare();
            var tiles = geometry.tiles();
            for (int i = 0; i < tiles.size(); i++) {
                var material = tiles.get(i).materialAt(x, y, z);
                if (material != null) return material;
            }
            return null;
        }

        boolean matchesMaterialAt(double x, double y, double z, ResourceLocation material) {
            requireRevision();
            Prepared geometry = prepared;
            if (geometry == null) geometry = prepare();
            return WaveMaterialGeometry.matchesMaterialAt(geometry.tiles(), x, y, z, material);
        }

        boolean matchesShipInterface(Pose3d pose, Vector3d scratch, int signedAxis, double plane, double x, double y, double z, ResourceLocation before, ResourceLocation after) {
            requireRevision();
            if (owned == null) return false;
            Prepared geometry = prepared;
            if (geometry == null) geometry = prepare();
            return WaveMaterialGeometry.matchesShipInterface(geometry.tiles(), pose, scratch, signedAxis, plane, x, y, z, before, after);
        }

        boolean geometryRevisionCurrent() {
            return scope.active && revision == FrequencyMaterialRules.revision();
        }

        private void requireRevision() {
            if (!geometryRevisionCurrent()) throw new IllegalStateException("Material rules changed during geometry preparation");
        }

        Prepared prepare() {
            var result = prepared;
            if (result == null) return buildPrepared();
            requireRevision();
            return result;
        }

        private synchronized Prepared buildPrepared() {
            requireRevision();
            if (prepared != null) return prepared;
            boolean aligned = owned == null && geometryBounds.cells() >= LARGE_WORLD_CELLS && geometryBounds.maxX() - geometryBounds.minX() < 1024 && geometryBounds.maxY() - geometryBounds.minY() < 1024 && geometryBounds.maxZ() - geometryBounds.minZ() < 1024;
            var bounds = aligned ? geometryBounds.alignedTiles() : geometryBounds.tiles();
            var grids = new ArrayList<WaveMaterialGeometry.CellGrid>(bounds.size());
            boolean unchanged = priorPrepared != null;
            int missing = 0;
            for (int i = 0; i < bounds.size(); i++) {
                var tile = bounds.get(i);
                var previous = priorPrepared == null ? null : priorPrepared.tiles().get(i);
                var candidate = aligned && previous == null ? scope.lookup(tile, revision) : null;
                var grid = previous == null ? candidate != null && candidate.current(snapshot) ? candidate : WaveMaterialGeometry.refresh(snapshot, tile.minX(), tile.minY(), tile.minZ(), tile.maxX(), tile.maxY(), tile.maxZ(), null, owned) : refreshTile(tile, previous, aligned);
                if (aligned && grid != candidate) scope.remember(tile, grid, revision);
                grids.add(grid);
                unchanged &= previous != null && grid.geometry() == previous.geometry();
                if (grid.geometry().missingCells() != 0) {
                    int w = grid.width(), h = grid.height(), d = grid.depth();
                    int ownedW = (aligned ? tile.maxX() < geometryBounds.maxX() : (long) tile.minX() + TILE_EDGE <= geometryBounds.maxX()) ? w - 1 : w;
                    int ownedH = (aligned ? tile.maxY() < geometryBounds.maxY() : (long) tile.minY() + TILE_EDGE <= geometryBounds.maxY()) ? h - 1 : h;
                    int ownedD = (aligned ? tile.maxZ() < geometryBounds.maxZ() : (long) tile.minZ() + TILE_EDGE <= geometryBounds.maxZ()) ? d - 1 : d;
                    if (bounds.size() == 1) missing += grid.geometry().missingCells();
                    else for (int y = 0; y < ownedH; y++) for (int z = 0; z < ownedD; z++) for (int x = 0; x < ownedW; x++)
                        if (grid.materials()[(y * d + z) * w + x] == null) missing++;
                }
            }
            var frozen = List.copyOf(grids);
            var single = grids.size() == 1 ? grids.getFirst() : null;
            Prepared result;
            if (unchanged) {
                result = new Prepared(priorPrepared.surfaces(), priorPrepared.surfaceCount(), priorPrepared.interfaces(), priorPrepared.missingCells(), priorPrepared.cells(), single, frozen, priorPrepared.rawSurfaces(), priorPrepared.diffraction());
            } else {
                var geometry = aligned ? WaveMaterialGeometry.mergeAligned(grids, geometryBounds, missing) : WaveMaterialGeometry.mergeTiles(grids, geometryBounds, missing);
                var surfaces = geometry.reflectionSurfaces(resolver, frequency);
                result = new Prepared(WavePathSolver.prepareSurfaces(surfaces), surfaces.size(), geometry.interfaces().size(), geometry.missingCells(), geometry.cells(), single, frozen, surfaces, new WaveMaterialGeometry.DiffractionGeometry(aligned ? geometryBounds : null));
            }

            requireRevision();
            reusedMaterials = unchanged;
            prepared = result;
            priorPrepared = null;
            return result;
        }

        private WaveMaterialGeometry.CellGrid refreshTile(Bounds tile, WaveMaterialGeometry.CellGrid previous, boolean aligned) {
            if (owned == null && previous.current(snapshot)) return reusedTile(previous, previous.geometry());
            var candidate = aligned ? scope.lookup(tile, revision) : null;
            if (candidate != null && candidate.current(snapshot)) return reusedTile(candidate, java.util.Arrays.equals(previous.materials(), candidate.materials()) ? previous.geometry() : candidate.geometry());
            return WaveMaterialGeometry.refresh(snapshot, tile.minX(), tile.minY(), tile.minZ(), tile.maxX(), tile.maxY(), tile.maxZ(), previous, owned);
        }

        private static WaveMaterialGeometry.CellGrid reusedTile(WaveMaterialGeometry.CellGrid tile, WaveMaterialGeometry.Geometry geometry) {
            return new WaveMaterialGeometry.CellGrid(geometry, tile.materials(), tile.identities(), tile.materials().length, tile.minX(), tile.minY(), tile.minZ(), tile.width(), tile.height(), tile.depth(), tile.units());
        }

        WaveLosslessRegion reflectionRegion(WavePathGeometry.Point tx, WavePathGeometry.Point rx) {
            if (!snapshot.enabled() || FrequencyMaterialRules.hasFrequencyProfiles() || FrequencyMaterialRules.activeFrequencyLookup() != null) return null;
            var region = reflectionRegion;
            if (region != null || reflectionProofUses.get() >= 32 || level.getServer().isSameThread()) return region;
            if (reflectionProofUses.incrementAndGet() == 32) {
                if (!scope.active || revision != FrequencyMaterialRules.revision()) return null;
                region = WaveMaterialLosslessIndex.reflectionRegion(snapshot, frequency, new WavePathGeometry.Point[]{tx}, new WavePathGeometry.Point[]{rx});
                if (!scope.active || revision != FrequencyMaterialRules.revision()) return null;
                reflectionRegion = region;
            }

            return region;
        }

        synchronized WaveMaterialLosslessIndex.Access prove(WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx, boolean reflections) {
            requireRevision();
            var result = WaveMaterialLosslessIndex.acquire(snapshot, frequency, revision, tx, rx, reflections, proof);
            requireRevision();
            proof = result.proof();
            return result;
        }
    }

    synchronized Access acquire(ServerLevel level, int x, int y, int z, double frequency) {
        return acquire(level, new Bounds(x - 4, y - 2, z - 4, x + 4, y + 6, z + 4), new Bounds(x - 12, y - 3, z - 12, x + 12, y + 7, z + 12), DIAGNOSTIC_RESOLVER, frequency);
    }

    public Entry capture(ServerLevel level, Bounds geometryBounds, Bounds captureBounds, MinecraftWaveMediumResolver resolver, double frequency) {
        return acquire(level, geometryBounds, captureBounds, resolver, frequency).entry();
    }

    synchronized Access acquire(ServerLevel level, Bounds geometryBounds, Bounds captureBounds, MinecraftWaveMediumResolver resolver, double frequency) {
        return acquire(level, geometryBounds, captureBounds, resolver, frequency, null, null);
    }

    Entry captureReflection(ServerLevel level, Bounds bounds, MinecraftWaveMediumResolver resolver) {
        return captureReflection(level, bounds, resolver, null);
    }

    Entry captureReflection(ServerLevel level, Bounds bounds, MinecraftWaveMediumResolver resolver, FrequencyMaterialWorldSnapshot shared) {
        return acquire(level, bounds, bounds, resolver, GEOMETRY_REFERENCE_FREQUENCY, null, shared).entry();
    }

    Entry captureShip(ServerLevel level, Bounds owned, MinecraftWaveMediumResolver resolver) {
        return captureShip(level, owned, resolver, null);
    }

    Entry captureShip(ServerLevel level, Bounds owned, MinecraftWaveMediumResolver resolver, FrequencyMaterialWorldSnapshot shared) {
        var padded = new Bounds(Math.subtractExact(owned.minX(), 1), Math.subtractExact(owned.minY(), 1), Math.subtractExact(owned.minZ(), 1), Math.addExact(owned.maxX(), 1), Math.addExact(owned.maxY(), 1), Math.addExact(owned.maxZ(), 1));
        return acquire(level, padded, owned, resolver, GEOMETRY_REFERENCE_FREQUENCY, owned, shared).entry();
    }

    private synchronized Access acquire(ServerLevel level, Bounds geometryBounds, Bounds captureBounds, MinecraftWaveMediumResolver resolver, double frequency, Bounds owned, FrequencyMaterialWorldSnapshot shared) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Wave geometry cache requires the server thread");
        java.util.Objects.requireNonNull(resolver);
        if (owned == null && !captureBounds.contains(geometryBounds)) throw new IllegalArgumentException("Geometry outside material coverage");
        if (resolver.hasStateSpecificRules()) throw new IllegalArgumentException("Reflection geometry requires material-level rules");
        if (!Double.isFinite(frequency) || frequency <= 0.0) throw new IllegalArgumentException("Invalid wave frequency");
        var profile = FrequencyMaterialCaptureProfile.current();
        long revision = FrequencyMaterialRules.revision();
        var key = new Key(level, geometryBounds, captureBounds, resolver, frequency, owned);
        Entry entry = cached.get(key);
        if (entry != null && entry.revision == revision && validate(entry.snapshot, profile)) return new Access(entry, "hit", 0, 0);
        return captureEntry(key, entry, revision, shared, profile);
    }

    private Access captureEntry(Key key, Entry entry, long revision, FrequencyMaterialWorldSnapshot shared, FrequencyMaterialCaptureProfile profile) {
        var level = key.level();
        var geometryBounds = key.geometry();
        var captureBounds = key.capture();
        var owned = key.owned();
        String reason = entry != null ? "invalidated" : cached.isEmpty() ? "cold" : "bounds_or_frequency";
        boolean sameGeometry = entry != null && entry.revision == revision;
        var previousPrepared = sameGeometry ? entry.prepared : null;
        var previousProof = sameGeometry ? entry.proof : null;
        FrequencyMaterialWorldSnapshot snapshot;
        int reusedSections, refreshedSections;
        int exact = !sameGeometry && shared != null ? shared.exactCoverageSections(level, captureBounds.minX(), captureBounds.minY(), captureBounds.minZ(), captureBounds.maxX(), captureBounds.maxY(), captureBounds.maxZ()) : -1;
        if (exact >= 0 && validate(shared, profile)) {
            snapshot = shared;
            reusedSections = exact;
            refreshedSections = 0;
            if (profile != null) {
                profile.sharedSnapshotReuses++;
                profile.sharedSectionReuses += exact;
            }
        } else {
            var builder = FrequencyMaterialWorldSnapshot.builder(level).reuseSections(sameGeometry ? entry.snapshot : null);
            if (shared != null) builder.shareSections(shared);
            long started = profile == null ? 0L : System.nanoTime();
            builder.includeBounds(new Vec3(captureBounds.minX(), captureBounds.minY(), captureBounds.minZ()), new Vec3(captureBounds.maxX(), captureBounds.maxY(), captureBounds.maxZ()));
            if (profile != null) profile.coverageNanos += System.nanoTime() - started;
            snapshot = builder.build();
            if (!validate(snapshot, profile)) throw new IllegalStateException("Material snapshot changed during capture");
            reusedSections = builder.reusedSections();
            refreshedSections = builder.refreshedSections();
        }

        if (revision != FrequencyMaterialRules.revision()) throw new IllegalStateException("Material snapshot changed during capture");

        long started = profile == null ? 0L : System.nanoTime();
        Object jointPathScope = owned == null ? jointScopes.resolve(key, snapshot.jointPathStamp()) : null;
        if (profile != null) {
            profile.jointScopeNanos += System.nanoTime() - started;
            started = System.nanoTime();
        }
        entry = new Entry(stationaryPaths, jointPaths, shipPreparation, level, geometryBounds, scopes.computeIfAbsent(level, ignored -> new Scope()), key.resolver(), key.frequency(), revision, snapshot, previousPrepared, previousProof, owned, jointPathScope);
        if (jointPathScope != null) {
            if (sameGeometry) entry.worldOrigin = "ACTIVE_INVALIDATED_" + JointPathScopeIndex.reason(jointPathScope);
            else if (reason.equals("invalidated")) entry.worldOrigin = "RULES_CHANGED";
            else {
                var retained = takeRetained(key);
                if (retained == null) {
                    var discarded = discardedWorlds.remove(key);
                    if (discarded != null) entry.worldOrigin = discarded;
                } else if (retained.revision() != revision) entry.worldOrigin = "RULES_CHANGED";
                else if (retained.scope() == jointPathScope) {
                    entry.prepared = retained.prepared();
                    entry.restoredWorld = true;
                    entry.worldOrigin = "EXACT_RESTORE";
                } else {
                    entry.priorPrepared = retained.prepared();
                    entry.worldOrigin = "SCOPE_REFRESH_" + JointPathScopeIndex.reason(jointPathScope);
                }
            }
        }
        cached.put(key, entry);
        if (cached.size() > MAX_ENTRIES) {
            var oldest = cached.keySet().iterator().next();
            var removed = cached.remove(oldest);
            if (removed.jointPathScope != null && (removed.prepared != null || removed.geometryBounds.cells() >= LARGE_WORLD_CELLS)) retain(oldest, removed, revision);
        }
        if (profile != null) profile.geometryEntryNanos += System.nanoTime() - started;
        return new Access(entry, reason, reusedSections, refreshedSections);
    }

    private static int weight(Prepared prepared) {
        return Math.max(prepared.cells(), Math.max(4 * prepared.interfaces(), 8 * prepared.surfaceCount()));
    }

    private RetainedWorld takeRetained(Key key) {
        if (key.geometry().cells() >= LARGE_WORLD_CELLS) return retainedWorlds.remove(key);
        var retained = smallWorlds.remove(key);
        if (retained != null) smallWorldWeight -= weight(retained.prepared());
        return retained;
    }

    private void retain(Key key, Entry entry, long revision) {
        var prepared = entry.prepared;
        if (entry.revision != revision) discard(key, "RULES_CHANGED");
        else if (prepared == null) discard(key, "NOT_PREPARED");
        else if (prepared.missingCells() != 0) discard(key, "INCOMPLETE");
        else if (prepared.interfaces() > MAX_RETAINED_INTERFACES) discard(key, "INTERFACE_LIMIT");
        else if (prepared.surfaceCount() > MAX_RETAINED_SURFACES) discard(key, "SURFACE_LIMIT");
        else if (key.geometry().cells() < LARGE_WORLD_CELLS) {
            smallWorlds.put(key, new RetainedWorld(entry.jointPathScope, revision, prepared));
            smallWorldWeight += weight(prepared);
            while (smallWorlds.size() > MAX_SMALL_WORLDS || smallWorldWeight > SMALL_WORLD_BUDGET) {
                var oldest = smallWorlds.pollFirstEntry();
                smallWorldWeight -= weight(oldest.getValue().prepared());
                discard(oldest.getKey(), "CAPACITY");
            }
        } else {
            retainedWorlds.put(key, new RetainedWorld(entry.jointPathScope, revision, prepared));
            if (retainedWorlds.size() > MAX_RETAINED_WORLDS) discard(retainedWorlds.pollFirstEntry().getKey(), "CAPACITY");
        }
    }

    private void discard(Key key, String reason) {
        discardedWorlds.put(key, reason);
        if (discardedWorlds.size() > MAX_JOINT_SCOPES) discardedWorlds.pollFirstEntry();
    }

    private static boolean validate(FrequencyMaterialWorldSnapshot snapshot, FrequencyMaterialCaptureProfile profile) {
        long started = profile == null ? 0L : System.nanoTime();
        boolean valid = snapshot.currentOnServer();
        if (profile != null) profile.validationNanos += System.nanoTime() - started;
        return valid;
    }

    public synchronized boolean current(Entry entry) {
        if (entry.structureCoverage != null) return false;
        if (!entry.level.getServer().isSameThread()) throw new IllegalStateException("Wave geometry validation requires the server thread");
        return scopes.get(entry.level) == entry.scope && entry.scope.active && entry.revision == FrequencyMaterialRules.revision() && entry.snapshot.currentOnServer();
    }

    public synchronized void invalidate(ServerLevel level) {
        var scope = scopes.remove(level);
        if (scope != null) scope.active = false;
        cached.keySet().removeIf(key -> key.level() == level);
        discardedWorlds.keySet().removeIf(key -> key.level() == level);
        retainedWorlds.keySet().removeIf(key -> key.level() == level);
        smallWorlds.keySet().removeIf(key -> key.level() == level);
        smallWorldWeight = 0;
        for (var retained : smallWorlds.values()) smallWorldWeight += weight(retained.prepared());
        jointScopes.removeIf(key -> key.level() == level);
        stationaryPaths.clear();
        jointPaths.clear();
    }

    public synchronized void clear() {
        for (var scope : scopes.values()) scope.active = false;
        scopes.clear();
        cached.clear();
        retainedWorlds.clear();
        smallWorlds.clear();
        smallWorldWeight = 0;
        discardedWorlds.clear();
        jointScopes.clear();
        stationaryPaths.clear();
        jointPaths.clear();
    }
}