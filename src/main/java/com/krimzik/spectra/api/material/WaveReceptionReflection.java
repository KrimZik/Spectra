package com.krimzik.spectra.api.material;

import org.jetbrains.annotations.ApiStatus;

import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.RawWaveTrace;
import com.krimzik.spectra.api.ReceptionPairDiagnostics;
import com.krimzik.spectra.api.FrequencySimulationTime;
import com.krimzik.spectra.api.FrequencySpectralReception;
import com.krimzik.spectra.api.FrequencyDopplerReception;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.FrequencyDoppler;
import com.krimzik.spectra.math.FrequencyMath;
import dev.ryanhcode.sable.companion.SableCompanion;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WaveMultipathMath;
import com.krimzik.spectra.math.WavePathSolver;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import com.krimzik.spectra.compat.sable.SableStructureAccess;
import net.minecraft.server.level.ServerLevel;
import org.joml.Vector3d;

import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.IdentityHashMap;

@ApiStatus.Internal
public final class WaveReceptionReflection {
    private static final long MAX_SHIP_CELLS = 262144;
    private static final ThreadLocal<CombinedTransmission> TRANSMISSION = ThreadLocal.withInitial(CombinedTransmission::new);
    private static final ThreadLocal<MinecraftJointWavePath> JOINT_RECEPTION = ThreadLocal.withInitial(MinecraftJointWavePath::new);
    private static final ThreadLocal<MinecraftJointWavePath.Result> DIRECT_REFRACTION = ThreadLocal.withInitial(MinecraftJointWavePath.Result::new);

    private static final ThreadLocal<WaveArrivalSelection> DIFFRACTION_SELECTION = ThreadLocal.withInitial(WaveArrivalSelection::new);
    private static final ThreadLocal<DiffractionBatchWorkspace> DIFFRACTION_BATCH = ThreadLocal.withInitial(DiffractionBatchWorkspace::new);

    private static final class DiffractionBatchWorkspace {
        final WaveArrivalSelection[] selections = new WaveArrivalSelection[MinecraftJointWavePath.RECEPTION_BATCH_SIZE];
        final WaveArrivalSelection[] active = new WaveArrivalSelection[selections.length];
        final StationaryJointPathCache.Key[] missed = new StationaryJointPathCache.Key[selections.length];
        final boolean[] complete = new boolean[selections.length];
        private WaveDiffractionPairs.Workspace diffractionWorkspace;
        boolean busy;

        DiffractionBatchWorkspace() {
            for (int i = 0; i < selections.length; i++) selections[i] = new WaveArrivalSelection();
        }

        WaveDiffractionPairs.Workspace workspace() {
            if (diffractionWorkspace == null) diffractionWorkspace = new WaveDiffractionPairs.Workspace();
            diffractionWorkspace.resetProfile();
            return diffractionWorkspace;
        }

        void clear() {
            java.util.Arrays.fill(active, null);
            java.util.Arrays.fill(missed, null);
            busy = false;
        }
    }

    private WaveReceptionReflection() {}

    public static WaveMaterialGeometryCache.Bounds bounds(ServerLevel level, List<FrequencySableReceptionSnapshot.BatchInput> inputs) {
        return WaveReflectionCoverage.select(inputs, level.getMinBuildHeight(), level.getMaxBuildHeight(), bounds -> loaded(level, bounds));
    }

    public record CoverageRegion(WaveMaterialGeometryCache.Bounds bounds, List<Vec3> sources) {}

    public static final class CoverageSession {
        private final WaveReflectionCoverage.Session session;

        private CoverageSession(ServerLevel level) {
            session = new WaveReflectionCoverage.Session(level.getMinBuildHeight(), level.getMaxBuildHeight(), bounds -> loaded(level, bounds));
        }

        public WaveMaterialGeometryCache.Bounds bounds(FrequencySableReceptionSnapshot.BatchInput input) {
            return session.select(input);
        }

        public List<CoverageRegion> split(FrequencySableReceptionSnapshot.BatchInput input, java.util.function.Predicate<WaveMaterialGeometryCache.Bounds> capturable) {
            return session.split(input, capturable).stream().map(region -> new CoverageRegion(region.bounds(), region.sources())).toList();
        }
    }

    public static CoverageSession coverageSession(ServerLevel level) {
        return new CoverageSession(level);
    }

    private static boolean loaded(ServerLevel level, WaveMaterialGeometryCache.Bounds bounds) {
        var chunks = level.getChunkSource();
        if (chunks == null) return false;
        for (int z = bounds.minZ() >> 4; z <= bounds.maxZ() >> 4; z++) {
            for (int x = bounds.minX() >> 4; x <= bounds.maxX() >> 4; x++) {
                if (chunks.getChunkNow(x, z) == null) return false;
            }
        }
        return true;
    }

    private record LocalPlane(int axis, double offset) {}
    private record FaceBasis(WavePathGeometry.Point normal, WavePathGeometry.Point u, WavePathGeometry.Point v) {}
    private record LocalFace(WavePathSolver.Surface surface, int basis) {}
    private record TransformedBasis(WavePathGeometry.Point normal, WavePathGeometry.Point u, WavePathGeometry.Point v, double width, double height) {}

    static final class LocalGeometry {
        private final List<List<LocalFace>> groups;
        private final List<FaceBasis> bases;
        private final WavePathSolver.RigidVisibility rigidVisibility;
        private PreparedLocal lastPrepared;

        private record PreparedLocal(Object state, int firstIndex, WavePathSolver.PreparedCoplanarGroups geometry) {}

        LocalGeometry(List<WavePathSolver.Surface> surfaces) {
            var planes = new LinkedHashMap<LocalPlane, List<LocalFace>>();
            var indices = new LinkedHashMap<FaceBasis, Integer>();
            for (var surface : surfaces) {
                var n = surface.normal();
                var c = surface.center();
                int axis = n.x() != 0.0 ? 0 : n.y() != 0.0 ? 1 : 2;
                double offset = axis == 0 ? c.x() : axis == 1 ? c.y() : c.z();
                var basis = new FaceBasis(n, surface.axisU(), surface.axisV());
                int index = indices.computeIfAbsent(basis, unused -> indices.size());
                planes.computeIfAbsent(new LocalPlane(axis, offset), unused -> new ArrayList<>()).add(new LocalFace(surface, index));
            }
            groups = planes.values().stream().map(List::copyOf).toList();
            bases = List.copyOf(indices.keySet());
            rigidVisibility = WavePathSolver.compileRigidVisibility(groups.stream().map(group -> group.stream().map(LocalFace::surface).toList()).toList());
        }

        synchronized WavePathSolver.PreparedCoplanarGroups prepared(Object state, Pose3dc pose, int firstIndex, WaveMaterialGeometryCache.ShipPreparationStats stats) {
            if (lastPrepared != null && lastPrepared.firstIndex() == firstIndex && lastPrepared.state().equals(state)) {
                stats.shipPlaneHits.increment();
                return lastPrepared.geometry();
            }
            stats.shipPlaneBuilds.increment();
            var geometry = WavePathSolver.prepareCoplanarGroups(transform(pose), firstIndex, rigidVisibility);
            lastPrepared = new PreparedLocal(state, firstIndex, geometry);
            return geometry;
        }

        List<List<WavePathSolver.Surface>> transform(Pose3dc pose) {
            var transformed = new TransformedBasis[bases.size()];
            for (int i = 0; i < transformed.length; i++) transformed[i] = transformBasis(bases.get(i), pose);
            var result = new ArrayList<List<WavePathSolver.Surface>>(groups.size());
            for (var group : groups) {
                var faces = new ArrayList<WavePathSolver.Surface>(group.size());
                for (var face : group) faces.add(transformSurface(face.surface(), pose, transformed[face.basis()]));
                result.add(faces);
            }
            return result;
        }
    }

    static record PreparedShipGeometry(WavePathSolver.PreparedSurfaces surfaces, int[] shipSurfaceEnds) {}

    record Ship(Object source, Pose3d pose, WaveMaterialGeometryCache.Bounds bounds, WaveMaterialGeometryCache.Entry geometry, StructureMotionField motion) implements WaveDiffractionPaths.Frame {
        @Override
        public WavePathGeometry.Point worldPoint(WavePathGeometry.Point local) {
            return point(pose.transformPosition(vec(local)));
        }

        @Override
        public WavePathGeometry.Point velocityAt(WavePathGeometry.Point local) {
            return motion == null || motion.stationary() ? null : motion.velocityAt(local);
        }

        boolean rigidDiffractionGeometry() {
            var scale = pose.scale();
            return scale.x() == 1.0 && scale.y() == 1.0 && scale.z() == 1.0;
        }
    }

    static Capture captureStructures(WaveMaterialGeometryCache.Entry world, WaveMaterialGeometryCache.Bounds bounds, List<Ship> nativeShips, StructureWaveScope.Snapshot dependencies, long motionTick, MinecraftWaveMediumResolver resolver) {
        var structures = dependencies.structures();
        if (!dependencies.latest() || !dependencies.currentGeometry()) throw new IllegalArgumentException("Stale structure capture");
        if (world == null || world.snapshot() == null || !world.geometryRevisionCurrent() || !dependencies.matches(world, bounds)) throw new IllegalArgumentException("Missing current world geometry");
        var owners = new IdentityHashMap<Object, Boolean>();
        var ships = new ArrayList<Ship>(nativeShips.size() + structures.size());
        for (var ship : nativeShips) {
            if (ship.geometry().structureCoverage() != null || owners.put(ship.source(), Boolean.TRUE) != null) throw new IllegalArgumentException("Duplicate or invalid native structure owner");
            ships.add(ship);
        }
        for (var structure : structures) {
            if (owners.put(structure.owner(), Boolean.TRUE) != null) throw new IllegalArgumentException("Duplicate structure owner");
            ships.add(structure.ship(resolver));
        }
        return new Capture(world, bounds, ships, motionTick, resolver, dependencies, nativeShips.size());
    }

    private record ShipState(ShipCaptureIdentity identity, double px, double py, double pz, double qx, double qy, double qz, double qw, double rx, double ry, double rz, double sx, double sy, double sz, WaveMaterialGeometryCache.Bounds bounds) {
        static ShipState of(Ship ship) {
            var pose = ship.pose();
            var p = pose.position(); var q = pose.orientation(); var r = pose.rotationPoint(); var s = pose.scale();
            return new ShipState(new ShipCaptureIdentity(ship.source(), ship.geometry().captureIdentity()), p.x(), p.y(), p.z(), q.x(), q.y(), q.z(), q.w(), r.x(), r.y(), r.z(), s.x(), s.y(), s.z(), ship.bounds());
        }
    }

    private record ShipScope(WaveMaterialGeometryCache.Bounds bounds, List<ShipState> states) {
        static ShipScope of(WaveMaterialGeometryCache.Bounds bounds, List<Ship> ships) {
            return new ShipScope(bounds, ships.stream().map(ShipState::of).toList());
        }
    }

    public static FrequencyDopplerReception directDoppler(long capturedTick, FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal signal, double amplitude, double delay, boolean completeWithinSearch) {
        if (signal.bandwidthHz() != 0.0) throw new IllegalArgumentException("Doppler arrivals require a narrowband signal");
        var accumulator = new WaveMultipathMath.Accumulator();
        accumulator.add(amplitude, signal.frequencyHz(), delay, signal.phaseRadians());
        var wave = accumulator.result();
        if (amplitude == 0.0) return new FrequencyDopplerReception(capturedTick, wave.amplitude(), wave.phaseRadians(), wave.power(), List.of(), completeWithinSearch);
        double shifted = FrequencyDoppler.receivedFrequencyHz(signal.frequencyHz(), signal.propagationSpeed(), transmitter, receiver);
        double phase = FrequencyMath.phaseAtTick(signal.frequencyHz(), capturedTick, signal.phaseRadians(), delay);
        return new FrequencyDopplerReception(capturedTick, wave.amplitude(), phase, wave.power(), List.of(new FrequencyDopplerReception.Component(shifted, amplitude, delay, phase)), completeWithinSearch);
    }

    private static WavePathGeometry.Point pointVelocity(ServerLevel level, SubLevelAccess ship, double x, double y, double z) {
        Vector3d result = SableCompanion.INSTANCE.getVelocity(level, ship, new Vector3d(x, y, z), new Vector3d(0, 0, 0));
        return new WavePathGeometry.Point(result.x(), result.y(), result.z());
    }

    private static StructureMotionField captureMotion(ServerLevel level, SubLevelAccess ship, WaveMaterialGeometryCache.Bounds bounds) {
        double x = ((double) bounds.minX() + bounds.maxX() + 1.0) * 0.5;
        double y = ((double) bounds.minY() + bounds.maxY() + 1.0) * 0.5;
        double z = ((double) bounds.minZ() + bounds.maxZ() + 1.0) * 0.5;
        return StructureMotionField.fromSamples(new WavePathGeometry.Point(x, y, z), pointVelocity(level, ship, x, y, z), pointVelocity(level, ship, x + 1.0, y, z), pointVelocity(level, ship, x, y + 1.0, z), pointVelocity(level, ship, x, y, z + 1.0));
    }

    public static final class Capture {
        private final WaveMaterialGeometryCache.Entry world;
        private final WaveMaterialGeometryCache.Bounds bounds;
        private final List<Ship> ships;
        private WavePathSolver.PreparedSurfaces prepared;
        private boolean preparedOnce;
        private volatile MinecraftJointWavePath.Geometry jointGeometry;
        private volatile List<WaveDiffractionPairs.FramedEdges> crossFrameEdges;
        private volatile PartialDiffraction partialDiffraction;
        private final MinecraftWaveMediumResolver resolver;
        private final long motionTick;
        private final int maxBounces;
        private final boolean diffraction;
        private final int maxDiffractionEdges;
        private volatile int[] shipSurfaceEnds;
        private volatile int refractionPresence;
        private int worldSurfaceCount, worldPlaneCount;
        private final boolean stationaryShips;
        private final StructureWaveScope.Snapshot structureDependencies;
        private final int nativeShipCount;
        private final Object stationaryScope;
        private final ShipScope geometryScope;

        Capture(WaveMaterialGeometryCache.Entry world, WaveMaterialGeometryCache.Bounds bounds, List<Ship> ships, long motionTick, MinecraftWaveMediumResolver resolver) {
            this(world, bounds, ships, motionTick, resolver, null, ships.size());
        }

        Capture(WaveMaterialGeometryCache.Entry world, WaveMaterialGeometryCache.Bounds bounds, List<Ship> ships, long motionTick, MinecraftWaveMediumResolver resolver, StructureWaveScope.Snapshot structureDependencies, int nativeShipCount) {
            this.structureDependencies = structureDependencies;
            this.nativeShipCount = nativeShipCount;
            this.world = world;
            this.bounds = bounds;
            this.ships = List.copyOf(ships);
            this.motionTick = motionTick;
            this.resolver = resolver;
            this.maxBounces = FrequencyMaterialConfig.maxReflectionBounces();
            this.diffraction = FrequencyMaterialConfig.diffractionEnabled();
            this.maxDiffractionEdges = FrequencyMaterialConfig.maxDiffractionEdges();
            this.stationaryShips = ships.stream().allMatch(ship -> ship.motion() != null && ship.motion().stationary());
            this.geometryScope = ships.isEmpty() ? null : ShipScope.of(bounds, this.ships);
            this.stationaryScope = geometryScope != null && stationaryShips ? world.stationaryShipScope(geometryScope) : null;
        }

        public boolean diffractionEnabled() {
            return diffraction;
        }

        public boolean multiBounceEnabled() {
            return maxBounces >= 2;
        }

        public synchronized WavePathSolver.PreparedSurfaces preparedSurfaces() {
            if (preparedOnce) return prepared;
            if (world.completeGeometry()) {
                var base = world.preparedSurfaces();
                worldSurfaceCount = base.surfaceCount();
                worldPlaneCount = base.planeCount();
                if (ships.isEmpty()) {
                    prepared = base;
                } else {
                    var combined = world.preparedShipGeometry(geometryScope, () -> prepareShips(base));
                    if (combined != null) {
                        prepared = combined.surfaces();
                        shipSurfaceEnds = combined.shipSurfaceEnds();
                    }
                }
            }
            preparedOnce = true;
            return prepared;
        }

        private PreparedShipGeometry prepareShips(WavePathSolver.PreparedSurfaces base) {
            var groups = new ArrayList<WavePathSolver.PreparedCoplanarGroups>(ships.size());
            int[] ends = new int[ships.size()];
            int nextSurface = base.surfaceCount();
            for (int i = 0; i < ships.size(); i++) {
                Ship ship = ships.get(i);
                if (!ship.geometry().completeGeometry()) return null;
                var local = ship.geometry().localReflectionGeometry();
                var group = local.prepared(geometryScope.states().get(i), ship.pose(), nextSurface, world.shipPreparationStats());
                groups.add(group);
                nextSurface = group.endIndex();
                ends[i] = nextSurface;
            }
            return new PreparedShipGeometry(WavePathSolver.combinePreparedCoplanarGroups(base, groups), ends);
        }

        MinecraftJointWavePath.Geometry jointGeometry() {
            var geometry = jointGeometry;
            if (geometry != null && geometry.shipSurfaceEnds == shipSurfaceEnds) return geometry;
            synchronized (this) {
                if (jointGeometry == null || jointGeometry.shipSurfaceEnds != shipSurfaceEnds) {
                    var captured = new ArrayList<MinecraftJointWavePath.Ship>(ships.size());
                    for (Ship ship : ships) captured.add(new MinecraftJointWavePath.Ship(ship.source(), ship.pose(), ship.bounds(), ship.geometry(), ship.motion()));
                    if (nativeShipCount != ships.size()) jointGeometry = new MinecraftJointWavePath.StructureGeometry(world.snapshot(), world, bounds, captured, worldSurfaceCount, shipSurfaceEnds, prepared, motionTick >= 0 && stationaryShips ? stationaryScope : null);
                    else jointGeometry = new MinecraftJointWavePath.Geometry(world.snapshot(), world, bounds, captured, worldSurfaceCount, shipSurfaceEnds, ships.isEmpty() ? null : prepared, motionTick >= 0 && stationaryShips ? stationaryScope : null);
                }

                return jointGeometry;
            }
        }

        private List<WaveDiffractionPairs.FramedEdges> crossFrameEdges() {
            var result = crossFrameEdges;
            if (result != null) return result;
            synchronized (this) {
                if (crossFrameEdges == null) {
                    var frames = new ArrayList<WaveDiffractionPairs.FramedEdges>(ships.size() + 1);
                    if (!world.diffractionEdges().isEmpty()) frames.add(world.diffractionPairs().worldFrame());
                    for (var ship : ships) if (!ship.geometry().diffractionEdges().isEmpty()) frames.add(new WaveDiffractionPairs.FramedEdges(ship.geometry().diffractionPairs(), ship, local -> point(ship.pose().transformPositionInverse(vec(local)))));
                    crossFrameEdges = List.copyOf(frames);
                }
                return crossFrameEdges;
            }
        }

        private boolean mayRefract() {
            if (ships.isEmpty()) return world.mayRefract();
            int presence = refractionPresence;
            if (presence != 0) return presence == 2;
            boolean configured = world.mayRefract();
            for (int i = 0; i < ships.size() && !configured; i++) configured = ships.get(i).geometry().mayRefract();
            refractionPresence = configured ? 2 : 1;
            return configured;
        }

        public boolean supportsStationaryRefraction() {
            return stationaryShips;
        }

        public MinecraftJointWavePath.Result evaluateStationaryRefraction(Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double rangeMeters, boolean boundaryTransmission) {
            if (!supportsStationaryRefraction() || !FrequencyMaterialRules.captureRefractionSpeeds().configured() || !world.geometryRevisionCurrent()) return null;
            try {
                if (!mayRefract()) return null;
                var result = DIRECT_REFRACTION.get();
                return JOINT_RECEPTION.get().evaluateDirectInRange(jointGeometry(), resolver, transmitter, receiver, signal.frequencyHz(), signal.propagationSpeed(), rangeMeters, boundaryTransmission, result) ? result : null;
            } catch (IllegalStateException exception) {
                return null;
            }
        }

        public MinecraftJointWavePath.Result evaluateMovingRefraction(Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double rangeMeters, boolean boundaryTransmission, FrequencyMotionSnapshot transmitterMotion, FrequencyMotionSnapshot receiverMotion) {
            if (motionTick < 0 || transmitterMotion == null || receiverMotion == null || signal.bandwidthHz() != 0.0 || !FrequencyMaterialRules.captureRefractionSpeeds().configured() || !world.geometryRevisionCurrent()) return null;
            try {
                if (!mayRefract()) return null;
                var result = DIRECT_REFRACTION.get();
                return JOINT_RECEPTION.get().evaluateDirectPhysicsInRange(jointGeometry(), resolver, transmitter, receiver, signal.frequencyHz(), signal.propagationSpeed(), rangeMeters, boundaryTransmission, transmitterMotion, receiverMotion, result) ? result : null;
            } catch (IllegalStateException exception) {
                return null;
            }
        }

        boolean evaluateJointCandidate(MinecraftJointWavePath workspace, Vec3 transmitter, Vec3 receiver, FrequencySignal signal, List<WavePathSolver.Bounce> bounces, boolean boundaryTransmission, MinecraftJointWavePath.Result result) {
            result.clear();
            if (bounces.size() > maxBounces || !world.geometryRevisionCurrent()) return false;
            var surfaces = bounces.isEmpty() ? null : preparedSurfaces();
            if (!bounces.isEmpty() && surfaces == null) return false;
            return workspace.evaluate(jointGeometry(), resolver, surfaces, transmitter, receiver, bounces, signal.frequencyHz(), signal.propagationSpeed(), boundaryTransmission, result);
        }

        boolean evaluateJointPhysicalCandidate(MinecraftJointWavePath workspace, Vec3 transmitter, Vec3 receiver, FrequencySignal signal, List<WavePathSolver.Bounce> bounces, boolean boundaryTransmission, FrequencyMotionSnapshot transmitterMotion, FrequencyMotionSnapshot receiverMotion, MinecraftJointWavePath.Result result) {
            result.clear();
            if ((transmitterMotion == null) != (receiverMotion == null) || transmitterMotion != null && (motionTick < 0 || signal.bandwidthHz() != 0.0)) return false;
            if (bounces.size() > maxBounces || !world.geometryRevisionCurrent()) return false;
            var surfaces = bounces.isEmpty() ? null : preparedSurfaces();
            if (!bounces.isEmpty() && surfaces == null) return false;
            return workspace.evaluatePhysics(jointGeometry(), resolver, surfaces, transmitter, receiver, bounces, signal.frequencyHz(), signal.propagationSpeed(), boundaryTransmission, transmitterMotion, receiverMotion, result);
        }

        public boolean refractionGeometryCurrent(ServerLevel level, WaveMaterialGeometryCache cache, FrequencySableReceptionSnapshot direct) {
            return current(cache) && direct.capturedStateStillCurrent() && shipDependenciesCurrent(level, false);
        }

        public boolean hasCapturedShips() {
            return !ships.isEmpty();
        }

        public boolean intersectsWorldRegion(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return maxX >= (double) bounds.minX() - 1.0 && minX <= (double) bounds.maxX() + 2.0 && maxY >= (double) bounds.minY() - 1.0 && minY <= (double) bounds.maxY() + 2.0 && maxZ >= (double) bounds.minZ() - 1.0 && minZ <= (double) bounds.maxZ() + 2.0;
        }

        public boolean hasMovingReflectors() {
            return motionTick >= 0 && !stationaryShips;
        }

        public boolean supportsStationarySpectralComponents(WavePathSolver.PreparedSurfaces surfaces, FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver) {
            return motionTick >= 0 && stationaryShips && surfaces != null && (ships.isEmpty() ? surfaces.surfaceCount() == worldSurfaceCount : surfaces == prepared)
                    && !FrequencySpectralReception.moving(transmitter) && !FrequencySpectralReception.moving(receiver);
        }

        public boolean stationaryDependenciesCurrent(ServerLevel level) {
            return stationaryShips && shipDependenciesCurrent(level, true);
        }

        private boolean shipDependenciesCurrent(ServerLevel level, boolean requireStationary) {
            if (structureDependencies != null && !structureDependencies.currentPose(level, requireStationary)) return false;
            var center = new Vec3(((double) bounds.minX() + bounds.maxX() + 1.0) * 0.5, ((double) bounds.minY() + bounds.maxY() + 1.0) * 0.5, ((double) bounds.minZ() + bounds.maxZ() + 1.0) * 0.5);
            double range = Math.max((double) bounds.maxX() - bounds.minX() + 1.0, Math.max((double) bounds.maxY() - bounds.minY() + 1.0, (double) bounds.maxZ() - bounds.minZ() + 1.0)) * 0.5;
            int index = 0;
            for (var candidate : FrequencySableMaterialAttenuation.waveReceiverCandidates(level, center, range)) {
                var box = candidate.boundingBox();
                if (box == null) return false;
                if (box.maxX() < bounds.minX() || box.minX() > (double) bounds.maxX() + 1.0 || box.maxY() < bounds.minY() || box.minY() > (double) bounds.maxY() + 1.0 || box.maxZ() < bounds.minZ() || box.minZ() > (double) bounds.maxZ() + 1.0) continue;
                if (index >= nativeShipCount) return false;
                Ship ship = ships.get(index++);
                var source = (SubLevelAccess) ship.source();
                if (candidate != source || !ship.bounds().equals(plotBounds(source)) || !WaveMaterialGeometry.samePose(ship.pose(), source.logicalPose()) || requireStationary && !captureMotion(level, source, ship.bounds()).stationary()) return false;
            }
            return index == nativeShipCount;
        }

        public boolean current(WaveMaterialGeometryCache cache) {
            if (structureDependencies != null && !structureDependencies.currentGeometry()) return false;
            if (maxBounces != FrequencyMaterialConfig.maxReflectionBounces() || diffraction != FrequencyMaterialConfig.diffractionEnabled() || diffraction && maxDiffractionEdges != FrequencyMaterialConfig.maxDiffractionEdges() || !cache.current(world)) return false;
            for (int i = 0; i < nativeShipCount; i++) {
                var ship = ships.get(i);
                var source = (SubLevelAccess) ship.source();
                if (!ship.bounds().equals(plotBounds(source)) || !cache.current(ship.geometry())) return false;
            }
            return true;
        }

        public boolean supportsJointReceptionBatch(WavePathSolver.PreparedSurfaces surfaces, boolean allowDiffractionBatch) {
            return (!diffraction || allowDiffractionBatch && world.completeGeometry()) && ships.isEmpty() && surfaces != null && surfaces.surfaceCount() > 0 && FrequencyMaterialRules.captureRefractionSpeeds().configured() && world.geometryRevisionCurrent() && mayRefract();
        }

        public boolean supportsJointReceptionGroup(Vec3 source, Vec3[] receivers) {
            return world.snapshot().jointLayerRuns(source, receivers) != null;
        }

        public int evaluateJointReceptionBatch(WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3[] receivers, FrequencySignal signal, double[] directAmplitudes, double[] directDelays, int maxPaths, WavePathSolver.ReceiverGroup group, int firstRow, WavePathSolver.BatchOutput results) {
            if (diffraction) return evaluateJointDiffractionReceptionBatch(surfaces, source, receivers, signal, directAmplitudes, directDelays, maxPaths, group, firstRow, results);
            return JOINT_RECEPTION.get().evaluateCandidatesWithDirectBatch(jointGeometry(), resolver, surfaces, source, receivers, signal.frequencyHz(), signal.propagationSpeed(), signal.amplitude(), signal.phaseRadians(), true, maxPaths, maxBounces, directAmplitudes, directDelays, group, firstRow, results);
        }

        private int evaluateJointDiffractionReceptionBatch(WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3[] receivers, FrequencySignal signal, double[] directAmplitudes, double[] directDelays, int maxPaths, WavePathSolver.ReceiverGroup group, int firstRow, WavePathSolver.BatchOutput results) {
            results.clear();
            if (receivers.length != MinecraftJointWavePath.RECEPTION_BATCH_SIZE || directAmplitudes.length != receivers.length || directDelays.length != receivers.length || results.size() != receivers.length) throw new IllegalArgumentException("Mismatched joint reception buffers");
            if (!diffraction || !ships.isEmpty() || !world.completeGeometry() || !world.geometryRevisionCurrent() || surfaces == null || surfaces != preparedSurfaces() || surfaces.surfaceCount() == 0 || signal.bandwidthHz() != 0.0 || !(signal.amplitude() > 0.0) || maxPaths < 2 || maxPaths > 8 || FrequencyMaterialRules.collectingMovingBand()) return 0;
            var speeds = FrequencyMaterialRules.captureRefractionSpeeds();
            if (!speeds.configured() || !mayRefract()) return 0;
            var geometry = jointGeometry();
            if (!geometry.current() || !geometry.contains(source)) return 0;
            var batch = DIFFRACTION_BATCH.get();
            if (batch.busy) return 0;
            batch.busy = true;
            var rawGroup = RawWaveTrace.group();
            try {
                var cache = MinecraftJointWavePath.jointCache(geometry, surfaces);
                boolean includeCoupled = maxDiffractionEdges > 1;
                int mode = includeCoupled ? 2 : 1;
                int active = 0;
                for (int lane = 0; lane < receivers.length; lane++) {
                    var receiver = receivers[lane];
                    double amplitude = directAmplitudes[lane], delay = directDelays[lane];
                    if (!geometry.contains(receiver) || !Double.isFinite(amplitude) || amplitude < 0.0 || !Double.isFinite(delay) || delay < 0.0 || !Double.isFinite(signal.frequencyHz() * delay)) continue;
                    var selection = batch.selections[lane];
                    var raw = rawGroup == null ? null : rawGroup.trace(lane);
                    if (raw != null) { raw.beginSelection(); selection.observe(raw); }
                    selection.reset(maxPaths, signal.frequencyHz());
                    if (cache != null && cache.enabled()) {
                        var lookup = selection.diffractionLookup();
                        StationaryJointPathCache.Paths[] paths;
                        try (var ignored = rawGroup == null ? null : rawGroup.lane(lane)) {
                            paths = cache.lookupDiffraction(lookup, MinecraftJointWavePath.jointScope(geometry), source, receiver, signal.frequencyHz(), signal.propagationSpeed(), signal.amplitude(), signal.phaseRadians(), true, maxPaths, maxBounces, mode);
                        }
                        if (paths != null) {
                            try (var ignored = rawGroup == null ? null : rawGroup.lane(lane)) {
                                paths[0].restoreDiffraction(signal.frequencyHz(), selection);
                                selection.combine(signal.frequencyHz(), amplitude, delay, signal.phaseRadians(), results, lane);
                                if (raw != null) { raw.endSelection(); selection.publishRaw(); }
                            }
                            continue;
                        }
                        batch.missed[lane] = lookup.takeMissedKey();
                    }
                    batch.active[lane] = selection;
                    active++;
                }
                int reused = 0;
                if (active != 0) {
                    boolean shared = active >= 4 && supportsJointReceptionGroup(source, receivers);
                    if (shared) reused = JOINT_RECEPTION.get().visitStationarySpectralBatch(geometry, resolver, surfaces, source, receivers, signal.frequencyHz(), signal.propagationSpeed(), signal.amplitude(), signal.phaseRadians(), maxPaths, maxBounces, group, firstRow, batch.active, batch.complete);
                    for (int lane = 0; lane < receivers.length; lane++) {
                        var selection = batch.active[lane];
                        if (selection == null || !geometry.current()) continue;
                        if (group != null) group.select(firstRow + lane);
                        var receiver = receivers[lane];
                        var raw = rawGroup == null ? null : rawGroup.trace(lane);
                        try (var ignored = rawGroup == null ? null : rawGroup.lane(lane)) {
                            if (!shared || !batch.complete[lane]) {
                                if (shared) selection.reset(maxPaths, signal.frequencyHz());
                                if (!JOINT_RECEPTION.get().visitSpectralCandidates(geometry, resolver, surfaces, source, receiver, signal.frequencyHz(), signal.propagationSpeed(), signal.amplitude(), signal.phaseRadians(), maxPaths, maxBounces, null, null, false, MinecraftJointWavePath.ALL_FREQUENCIES, selection::acceptSpectral)) {
                                    if (!geometry.current()) continue;
                                    selection.reset(maxPaths, signal.frequencyHz());
                                    selection.profileJointFallback = true;
                                    collectNonJointReflection(surfaces, source, receiver, null, null, signal, maxPaths, false, MinecraftJointWavePath.ALL_FREQUENCIES, selection);
                                }
                            }
                            if (finishDiffractionComponents(source, receiver, null, null, signal, speeds.speed(FrequencyMaterialClassifier.AIR, signal.propagationSpeed()), MinecraftJointWavePath.ALL_FREQUENCIES, selection, false, true, includeCoupled, batch.workspace(), surfaces, geometry, cache, batch.missed[lane])) {
                                selection.combine(signal.frequencyHz(), directAmplitudes[lane], directDelays[lane], signal.phaseRadians(), results, lane);
                                if (raw != null) { raw.endSelection(); selection.publishRaw(); }
                            }
                        }
                    }
                }
                if (!geometry.current()) results.clear();
                return reused;
            } finally {
                if (rawGroup != null) for (int lane = 0; lane < receivers.length; lane++) {
                    var raw = rawGroup.trace(lane);
                    if (raw != null) { raw.endSelection(); batch.selections[lane].observe(null); }
                }
                batch.clear();
            }
        }

        public WavePathSolver.Result evaluateReception(WavePathSolver.PreparedSurfaces surfaces, Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths, boolean refraction) {
            if (diffraction && maxPaths > 1 && signal.bandwidthHz() == 0.0 && sourceAmplitude > 0.0 && Double.isFinite(directAmplitude) && directAmplitude >= 0.0 && Double.isFinite(directDelay) && directDelay >= 0.0) {
                var result = evaluateStationaryDiffractionReception(transmitter, receiver, signal, sourceAmplitude, directAmplitude, directDelay, maxPaths, refraction, true);
                if (result != null) return result;
            }

            if (refraction && (ships.isEmpty() || stationaryShips) && surfaces != null && surfaces.surfaceCount() > 0 && maxPaths > 1 && signal.bandwidthHz() == 0.0 && FrequencyMaterialRules.captureRefractionSpeeds().configured() && world.geometryRevisionCurrent() && mayRefract()) {
                var result = JOINT_RECEPTION.get().evaluateCandidatesWithDirect(jointGeometry(), resolver, surfaces, transmitter, receiver, signal.frequencyHz(), signal.propagationSpeed(), sourceAmplitude, signal.phaseRadians(), true, maxPaths, maxBounces, directAmplitude, directDelay);
                if (result != null) return result;
            }

            return evaluate(surfaces, transmitter, receiver, signal, sourceAmplitude, directAmplitude, directDelay, maxPaths);
        }

        public WavePathSolver.Result evaluate(WavePathSolver.PreparedSurfaces surfaces, Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths) {
            return evaluate(surfaces, transmitter, receiver, signal, sourceAmplitude, directAmplitude, directDelay, maxPaths, null);
        }

        private WavePathSolver.Result evaluate(WavePathSolver.PreparedSurfaces surfaces, Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths, WavePathSolver.PathArrivalConsumer arrivals) {
            return evaluate(surfaces, transmitter, receiver, signal, sourceAmplitude, directAmplitude, directDelay, maxPaths, arrivals, true);
        }

        private WavePathSolver.Result evaluate(WavePathSolver.PreparedSurfaces surfaces, Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths, WavePathSolver.PathArrivalConsumer arrivals, boolean combine) {
            if (ships.isEmpty()) {
                var from = point(transmitter);
                var to = point(receiver);
                if (combine && arrivals == null && Double.isFinite(directDelay) && directDelay >= 0.0 && (Double.isNaN(directAmplitude) || Double.isFinite(directAmplitude) && directAmplitude >= 0.0)) {
                    var cached = world.stationaryPaths(surfaces, from, to, signal.frequencyHz(), sourceAmplitude, maxPaths, maxBounces);
                    if (cached != null) return cached.combine(signal.frequencyHz(), signal.propagationSpeed(), signal.phaseRadians(), directAmplitude, directDelay);
                }

                var transmission = new SnapshotWaveTransmission(world.snapshot(), signal.frequencyHz(), world.reflectionRegion(from, to));
                return solve(surfaces, from, to, signal, sourceAmplitude, directAmplitude, directDelay, maxPaths, transmission, arrivals, combine);
            }
            var cached = TRANSMISSION.get();
            var transmission = cached.busy ? new CombinedTransmission() : cached;
            transmission.begin(jointGeometry(), signal.frequencyHz());
            try {
                return solve(surfaces, point(transmitter), point(receiver), signal, sourceAmplitude, directAmplitude, directDelay, maxPaths, transmission, arrivals, combine);
            } finally {
                transmission.end();
            }
        }

        private WavePathSolver.Result solve(WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point from, WavePathGeometry.Point to, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths, WavePathSolver.PathTransmission transmission, WavePathSolver.PathArrivalConsumer arrivals, boolean combine) {
            var raw = RawWaveTrace.current();
            if (raw != null && (arrivals == null || arrivals instanceof WavePathSolver.DepthArrivalConsumer)) arrivals = raw.observeReflection((WavePathSolver.DepthArrivalConsumer) arrivals, signal.frequencyHz());
            if (combine) return WavePathSolver.evaluatePreparedWithBounces(from, to, signal.frequencyHz(), signal.propagationSpeed(), sourceAmplitude, signal.phaseRadians(), maxPaths, maxBounces, surfaces, transmission, directAmplitude, directDelay, arrivals);
            WavePathSolver.visitPreparedWithBounces(from, to, signal.frequencyHz(), signal.propagationSpeed(), sourceAmplitude, signal.phaseRadians(), maxPaths, maxBounces, surfaces, transmission, directAmplitude, directDelay, arrivals);
            return null;
        }

        public FrequencyDopplerReception evaluateDoppler(FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths) {
            if (motionTick < 0) throw new IllegalStateException("Reflection motion was not captured");
            if (signal.bandwidthHz() != 0.0) throw new IllegalArgumentException("Doppler arrivals require a narrowband signal");
            var surfaces = preparedSurfaces();
            if (surfaces == null) throw new IllegalStateException("Incomplete reflection geometry");
            var arrivals = new ArrayList<FrequencyDopplerReception.Component>(maxPaths);
            var result = evaluate(surfaces, new Vec3(transmitter.x(), transmitter.y(), transmitter.z()), new Vec3(receiver.x(), receiver.y(), receiver.z()), signal, sourceAmplitude, directAmplitude, directDelay, maxPaths, (bounces, amplitude, delay, offset) -> {
                double frequency = pathFrequency(signal, transmitter, receiver, bounces);
                double phase = FrequencyMath.phaseAtTick(signal.frequencyHz(), motionTick, offset, delay);
                arrivals.add(new FrequencyDopplerReception.Component(frequency, amplitude, delay, phase));
            });
            double phase = result.amplitude() == 0.0 ? 0.0 : FrequencyMath.phaseAtTick(signal.frequencyHz(), motionTick, result.phaseRadians());
            return new FrequencyDopplerReception(motionTick, result.amplitude(), phase, result.power(), arrivals, true);
        }

        @FunctionalInterface
        public interface SpectralArrival {
            void accept(List<WavePathSolver.Bounce> bounces, double frequency, double amplitude, double delay, double phaseOffset);
        }

        @FunctionalInterface
        public interface SpectralComponent {
            void accept(double frequency, double amplitude, double delay, double phaseOffset);
        }

        WavePathSolver.Result evaluateStationaryDiffractionReception(Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths, boolean refraction) {
            return evaluateStationaryDiffractionReception(transmitter, receiver, signal, sourceAmplitude, directAmplitude, directDelay, maxPaths, refraction, false);
        }

        private WavePathSolver.Result evaluateStationaryDiffractionReception(Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths, boolean refraction, boolean production) {
            if (!Double.isFinite(sourceAmplitude) || sourceAmplitude < 0.0 || !Double.isFinite(directDelay) || directDelay < 0.0 || !Double.isFinite(directAmplitude) || directAmplitude < 0.0) throw new IllegalArgumentException("Invalid diffraction reception parameters");
            var carrier = sourceAmplitude == signal.amplitude() ? signal : new FrequencySignal(signal.frequencyHz(), sourceAmplitude, signal.phaseRadians(), signal.propagationSpeed(), signal.bandwidthHz());
            var raw = RawWaveTrace.current();
            boolean observed = raw != null && raw.beginSelection();
            var selection = DIFFRACTION_SELECTION.get();
            if (selection.busy) selection = new WaveArrivalSelection();
            selection.busy = true;
            if (observed) selection.observe(raw);
            try {
                if (!collectDiffractionComponents(transmitter, receiver, null, null, carrier, maxPaths, refraction, MinecraftJointWavePath.ALL_FREQUENCIES, selection, true, production, production && maxDiffractionEdges > 1)) return null;
                var result = selection.combine(signal.frequencyHz(), directAmplitude, directDelay, signal.phaseRadians());
                if (observed) { raw.endSelection(); selection.publishRaw(); }
                return result;
            } finally {
                selection.busy = false;
                if (observed) { selection.observe(null); raw.endSelection(); }
            }
        }

        boolean forEachDiffractionBandComponent(Vec3 transmitter, Vec3 receiver, FrequencySignal carrier, int maxPaths, boolean refraction, SpectralComponent consumer) {
            return forEachDiffractionComponent(transmitter, receiver, null, null, carrier, maxPaths, refraction, MinecraftJointWavePath.ALL_FREQUENCIES, consumer);
        }

        boolean forEachDiffractionSpectralComponent(FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal carrier, int maxPaths, boolean refraction, java.util.function.DoublePredicate matches, SpectralComponent consumer) {
            if (motionTick < 0 || transmitter == null || receiver == null) return false;
            return forEachDiffractionComponent(new Vec3(transmitter.x(), transmitter.y(), transmitter.z()), new Vec3(receiver.x(), receiver.y(), receiver.z()), transmitter, receiver, carrier, maxPaths, refraction, matches, consumer);
        }

        public boolean mayHaveStationaryDiffraction(Vec3 transmitter, Vec3 receiver, double frequency) {
            return stationaryShips && mayHaveMovingDiffraction(transmitter, receiver, null, frequency);
        }

        public boolean mayHaveMovingDiffraction(Vec3 transmitter, Vec3 receiver, FrequencyMotionSnapshot motion, double frequency) {
            if (!diffraction || !world.geometryRevisionCurrent() || !world.completeGeometry() || !diffractionShipsSupported(motion)) return false;
            var geometry = jointGeometry();
            if (!geometry.current() || !geometry.contains(transmitter) || !geometry.contains(receiver)) return false;
            var legs = ships.isEmpty() ? SnapshotDiffractionLegs.acquire(world.snapshot(), frequency) : SnapshotDiffractionLegs.acquire(geometry, frequency);
            try {
                if (legs.obstruction(point(transmitter), point(receiver)) <= 0) return false;
                if (!world.diffractionEdges().isEmpty()) return geometry.current();
                for (var ship : ships) if (!ship.geometry().diffractionEdges().isEmpty()) return geometry.current();
                return false;
            } finally {
                legs.release();
            }
        }

        public boolean forEachReceptionDiffractionBandComponent(Vec3 transmitter, Vec3 receiver, FrequencySignal carrier, int maxPaths, boolean refraction, SpectralComponent consumer) {
            if (!diffraction || !stationaryShips || maxPaths <= 1 || carrier.bandwidthHz() != 0.0) return false;
            return forEachDiffractionComponent(transmitter, receiver, null, null, carrier, maxPaths, refraction, MinecraftJointWavePath.ALL_FREQUENCIES, consumer, true);
        }

        public boolean forEachReceptionDiffractionComponent(FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal carrier, int maxPaths, boolean refraction, java.util.function.DoublePredicate matches, SpectralComponent consumer) {
            if (!diffraction || motionTick < 0 || transmitter == null || receiver == null || maxPaths <= 1 || carrier.bandwidthHz() != 0.0) return false;
            return forEachDiffractionComponent(new Vec3(transmitter.x(), transmitter.y(), transmitter.z()), new Vec3(receiver.x(), receiver.y(), receiver.z()), transmitter, receiver, carrier, maxPaths, refraction, matches, consumer, true);
        }

        @FunctionalInterface
        public interface VisualComponent {
            void accept(List<Vec3> points, int interactions, double frequency, double amplitude, double delay, double phaseOffset);
        }

        public boolean forEachVisualDiffractionComponent(FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal carrier, int maxPaths, boolean refraction, java.util.function.DoublePredicate matches, VisualComponent consumer) {
            if (!diffraction || motionTick < 0 || transmitter == null || receiver == null || maxPaths <= 1 || carrier.bandwidthHz() != 0.0) return false;
            var selection = new VisualWaveArrivalSelection();
            if (!collectDiffractionComponents(new Vec3(transmitter.x(), transmitter.y(), transmitter.z()), new Vec3(receiver.x(), receiver.y(), receiver.z()), transmitter, receiver, carrier, maxPaths, refraction, matches, selection, true, true, maxDiffractionEdges > 1)) return false;
            selection.forEachVisual(consumer);
            return true;
        }

        private boolean forEachDiffractionComponent(Vec3 transmitter, Vec3 receiver, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, FrequencySignal carrier, int maxPaths, boolean refraction, java.util.function.DoublePredicate matches, SpectralComponent consumer) {
            return forEachDiffractionComponent(transmitter, receiver, tx, rx, carrier, maxPaths, refraction, matches, consumer, false);
        }

        private boolean forEachDiffractionComponent(Vec3 transmitter, Vec3 receiver, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, FrequencySignal carrier, int maxPaths, boolean refraction, java.util.function.DoublePredicate matches, SpectralComponent consumer, boolean production) {
            var raw = RawWaveTrace.current();
            boolean observed = raw != null && raw.beginSelection();
            var selection = DIFFRACTION_SELECTION.get();
            if (selection.busy) selection = new WaveArrivalSelection();
            selection.busy = true;
            if (observed) selection.observe(raw);
            try {
                if (!collectDiffractionComponents(transmitter, receiver, tx, rx, carrier, maxPaths, refraction, matches, selection, true, production, production && maxDiffractionEdges > 1)) return false;
                selection.forEachSpectral(consumer);
                if (observed) { raw.endSelection(); selection.publishRaw(); }
                return true;
            } finally {
                selection.busy = false;
                if (observed) { selection.observe(null); raw.endSelection(); }
            }
        }

        private boolean collectDiffractionComponents(Vec3 transmitter, Vec3 receiver, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, FrequencySignal carrier, int maxPaths, boolean refraction, java.util.function.DoublePredicate matches, WaveArrivalSelection selection, boolean includeDiffraction, boolean allowJointFallback, boolean includeCoupled) {
            return collectDiffractionComponents(transmitter, receiver, tx, rx, carrier, maxPaths, refraction, matches, selection, includeDiffraction, allowJointFallback, includeCoupled, null);
        }

        private boolean collectDiffractionComponents(Vec3 transmitter, Vec3 receiver, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, FrequencySignal carrier, int maxPaths, boolean refraction, java.util.function.DoublePredicate matches, WaveArrivalSelection selection, boolean includeDiffraction, boolean allowJointFallback, boolean includeCoupled, WaveDiffractionPairs.Workspace suppliedWorkspace) {
            if (carrier.bandwidthHz() != 0.0 || !world.geometryRevisionCurrent() || !world.completeGeometry() || !diffractionShipsSupported(tx)) return false;
            selection.reset(maxPaths, carrier.frequencyHz());
            if (maxPaths == 1 || carrier.amplitude() == 0.0) return world.geometryRevisionCurrent();
            boolean moving = !stationaryShips || FrequencySpectralReception.moving(tx) || FrequencySpectralReception.moving(rx);
            if (!moving && !matches.test(carrier.frequencyHz())) return world.geometryRevisionCurrent();
            var timing = ReceptionPairDiagnostics.current();
            long stageStarted = timing == null ? 0L : System.nanoTime();
            var surfaces = preparedSurfaces();
            if (surfaces == null) return false;
            var geometry = jointGeometry();
            if (!geometry.current() || !geometry.contains(transmitter) || !geometry.contains(receiver)) return false;
            if (timing != null) {
                timing.geometry(surfaces.surfaceCount(), surfaces.planeCount(), ships.size());
                timing.record(ReceptionPairDiagnostics.Stage.GEOMETRY, stageStarted);
            }
            StationaryJointPathCache cache = !(selection instanceof VisualWaveArrivalSelection) && !moving && includeDiffraction && allowJointFallback && !FrequencyMaterialRules.collectingMovingBand() ? MinecraftJointWavePath.jointCache(geometry, surfaces) : null;
            StationaryJointPathCache.Key missed = null;
            if (cache != null && cache.enabled()) {
                var lookup = selection.diffractionLookup();
                int mode = (includeCoupled ? 2 : 1) | (tx == null ? 0 : 4);
                var cached = cache.lookupDiffraction(lookup, MinecraftJointWavePath.jointScope(geometry), transmitter, receiver, carrier.frequencyHz(), carrier.propagationSpeed(), carrier.amplitude(), carrier.phaseRadians(), refraction, maxPaths, maxBounces, mode);
                if (cached != null) {
                    cached[0].restoreDiffraction(carrier.frequencyHz(), selection);
                    selection.profileDiffractionCacheHit = true;
                    if (timing != null) timing.diffractionCacheReplay();
                    return geometry.current();
                }
                missed = lookup.takeMissedKey();
            }
            var speeds = FrequencyMaterialRules.captureRefractionSpeeds();
            boolean joint = refraction && speeds.configured() && mayRefract();
            if (surfaces.surfaceCount() > 0) {
                stageStarted = timing == null ? 0L : System.nanoTime();
                if (joint && !(selection instanceof VisualWaveArrivalSelection visual ? JOINT_RECEPTION.get().visitPhysicalSpectralCandidates(geometry, resolver, surfaces, transmitter, receiver, carrier.frequencyHz(), carrier.propagationSpeed(), carrier.amplitude(), carrier.phaseRadians(), maxPaths, maxBounces, tx, rx, moving, matches, result -> visual.acceptJoint(result, moving ? result.receivedFrequencyHz() : carrier.frequencyHz(), result.amplitude(carrier.amplitude()), result.delaySeconds(), result.phaseOffset(carrier.phaseRadians()))) : JOINT_RECEPTION.get().visitSpectralCandidates(geometry, resolver, surfaces, transmitter, receiver, carrier.frequencyHz(), carrier.propagationSpeed(), carrier.amplitude(), carrier.phaseRadians(), maxPaths, maxBounces, tx, rx, moving, matches, selection::acceptSpectral))) {
                    if (!allowJointFallback || !geometry.current()) return false;
                    selection.reset(maxPaths, carrier.frequencyHz());
                    selection.profileJointFallback = true;
                    if (timing != null) timing.jointFallback();
                    joint = false;
                }

                if (timing != null) timing.record(ReceptionPairDiagnostics.Stage.JOINT_REFLECTION, stageStarted);
                if (!joint) {
                    stageStarted = timing == null ? 0L : System.nanoTime();
                    collectNonJointReflection(surfaces, transmitter, receiver, tx, rx, carrier, maxPaths, moving, matches, selection);
                    if (timing != null) timing.record(ReceptionPairDiagnostics.Stage.REFLECTION, stageStarted);
                }
            }

            if (!includeDiffraction) return geometry.current();
            double speed = refraction ? speeds.speed(FrequencyMaterialClassifier.AIR, carrier.propagationSpeed()) : carrier.propagationSpeed();
            stageStarted = timing == null ? 0L : System.nanoTime();
            try {
                return finishDiffractionComponents(transmitter, receiver, tx, rx, carrier, speed, matches, selection, moving, allowJointFallback, includeCoupled, suppliedWorkspace, surfaces, geometry, cache, missed);
            } finally {
                if (timing != null) timing.record(ReceptionPairDiagnostics.Stage.DIFFRACTION, stageStarted);
            }
        }

        private void collectNonJointReflection(WavePathSolver.PreparedSurfaces surfaces, Vec3 transmitter, Vec3 receiver, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, FrequencySignal carrier, int maxPaths, boolean moving, java.util.function.DoublePredicate matches, WaveArrivalSelection selection) {
            if (selection instanceof VisualWaveArrivalSelection visual) {
                forEachSpectralReflection(surfaces, tx, rx, carrier, maxPaths, matches, visual::acceptReflection);
            } else if (moving) {
                forEachSpectralComponent(surfaces, tx, rx, carrier, maxPaths, matches, selection::acceptSpectral);
            } else if (!ships.isEmpty()) {
                if (tx != null) forEachStationarySpectralComponent(surfaces, tx, rx, carrier, maxPaths, selection::acceptSpectral);
                else forEachStationaryBandComponent(surfaces, transmitter, receiver, carrier, maxPaths, false, selection::acceptSpectral);
            } else {
                var cached = world.stationaryPaths(surfaces, point(transmitter), point(receiver), carrier.frequencyHz(), carrier.amplitude(), maxPaths, maxBounces);
                if (cached != null) cached.forEach(carrier.propagationSpeed(), carrier.phaseRadians(), selection);
                else evaluate(surfaces, transmitter, receiver, carrier, carrier.amplitude(), 0.0, 0.0, maxPaths, selection, false);
            }
        }

        private boolean finishDiffractionComponents(Vec3 transmitter, Vec3 receiver, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, FrequencySignal carrier, double speed, java.util.function.DoublePredicate matches, WaveArrivalSelection selection, boolean moving, boolean allowJointFallback, boolean includeCoupled, WaveDiffractionPairs.Workspace suppliedWorkspace, WavePathSolver.PreparedSurfaces surfaces, MinecraftJointWavePath.Geometry geometry, StationaryJointPathCache cache, StationaryJointPathCache.Key missed) {
            var workspace = suppliedWorkspace != null ? suppliedWorkspace : includeCoupled || allowJointFallback ? selection.coupledWorkspace() : null;
            var timing = ReceptionPairDiagnostics.current();
            if (timing != null) timing.workspaceStart();
            boolean complete = visitDiffractionCandidates(transmitter, receiver, carrier, speed, selection, moving ? tx : null, moving ? rx : null, matches, true, includeCoupled ? workspace : null, allowJointFallback ? workspace : null, surfaces) && geometry.current();
            if (missed != null) {
                if (!complete) cache.recordDiffractionIncomplete();
                else if (selection.profileJointFallback && !cache.admitDiffractionFallback(missed)) cache.recordDiffractionFallback();
                else {
                    var paths = selection.stationaryPaths(carrier.frequencyHz());
                    if (paths != null) cache.putDiffraction(missed, paths);
                    else cache.recordDiffractionUnrepresentable();
                }
            }
            return complete;
        }

        record DiffractionProfileGeometry(int worldEdges, int shipEdges, int ships, boolean moving) {}

        List<String> profileShipMotion() {
            var result = new ArrayList<String>(ships.size());
            for (int i = 0; i < ships.size(); i++) {
                var ship = ships.get(i);
                var motion = ship.motion();
                if (motion == null) continue;
                result.add("index=" + i + " originWorld=" + ship.worldPoint(motion.origin()) + " velocity=" + motion.velocity() + " gradientX=" + motion.alongX() + " gradientY=" + motion.alongY() + " gradientZ=" + motion.alongZ() + " stationary=" + motion.stationary() + " localBounds=" + ship.bounds() + " dependencyBounds=" + MinecraftJointWavePath.dependencyBounds(ship.pose(), ship.bounds()) + " orientationNormSquared=" + ship.pose().orientation().lengthSquared() + " scale=" + ship.pose().scale());
            }
            return result;
        }

        List<String> profileShipPoses() {
            var result = new ArrayList<String>(ships.size());
            for (int i = 0; i < ships.size(); i++) {
                var ship = ships.get(i);
                var pose = ship.pose();
                var p = pose.position(); var q = pose.orientation(); var r = pose.rotationPoint(); var scale = pose.scale();
                result.add("index=" + i + " position=(" + p.x() + "," + p.y() + "," + p.z() + ") rotation=(" + q.x() + "," + q.y() + "," + q.z() + "," + q.w() + ") pivot=(" + r.x() + "," + r.y() + "," + r.z() + ") scale=(" + scale.x() + "," + scale.y() + "," + scale.z() + ") bounds=" + ship.bounds());
            }
            return result;
        }

        DiffractionProfileGeometry prepareDiffractionProfile() {
            if (preparedSurfaces() == null || !world.geometryRevisionCurrent()) return null;
            for (var ship : ships) if (!ship.rigidDiffractionGeometry() || ship.motion() == null || !ship.geometry().geometryRevisionCurrent() || !ship.geometry().completeGeometry()) return null;
            int worldEdges = world.diffractionEdges().size(), shipEdges = 0;
            for (var ship : ships) {
                shipEdges += ship.geometry().diffractionEdges().size();
                ship.geometry().diffractionPairs();
            }
            world.diffractionPairs();
            if (diffraction && !ships.isEmpty()) crossFrameEdges();
            return new DiffractionProfileGeometry(worldEdges, shipEdges, ships.size(), !stationaryShips);
        }

        boolean profileJointRejections(Vec3 transmitter, Vec3 receiver, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, FrequencySignal carrier, int maxPaths, MinecraftJointWavePath.Profile trace) {
            var surfaces = preparedSurfaces();
            boolean moving = !stationaryShips || FrequencySpectralReception.moving(tx) || FrequencySpectralReception.moving(rx);
            if (surfaces == null || moving && (tx == null || rx == null || motionTick < 0)) return false;
            if (!FrequencyMaterialRules.captureRefractionSpeeds().configured() || !mayRefract()) return true;
            return JOINT_RECEPTION.get().visitProfiledSpectralCandidates(jointGeometry(), resolver, surfaces, transmitter, receiver, carrier.frequencyHz(), carrier.propagationSpeed(), carrier.amplitude(), carrier.phaseRadians(), maxPaths, maxBounces, tx, rx, moving, trace);
        }

        boolean profileDiffraction(Vec3 transmitter, Vec3 receiver, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, FrequencySignal carrier, int maxPaths, boolean refraction, boolean seed, boolean single, boolean doubled, WaveArrivalSelection selection, WaveDiffractionPairs.Workspace workspace, WaveDiffractionPairs.IsolatedArrival doubleArrival) {
            return profileDiffraction(transmitter, receiver, tx, rx, carrier, maxPaths, refraction, seed, single, doubled, selection, workspace, doubleArrival, WaveDiffractionPairs.Model.ISOLATED);
        }

        boolean profileDiffraction(Vec3 transmitter, Vec3 receiver, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, FrequencySignal carrier, int maxPaths, boolean refraction, boolean seed, boolean single, boolean doubled, WaveArrivalSelection selection, WaveDiffractionPairs.Workspace workspace, WaveDiffractionPairs.IsolatedArrival doubleArrival, WaveDiffractionPairs.Model model) {
            workspace.resetProfile();
            boolean moving = !stationaryShips || FrequencySpectralReception.moving(tx) || FrequencySpectralReception.moving(rx);
            if (moving && (tx == null || rx == null || motionTick < 0)) return false;
            if (model == WaveDiffractionPairs.Model.PRODUCTION) return collectDiffractionComponents(transmitter, receiver, tx, rx, carrier, maxPaths, refraction, MinecraftJointWavePath.ALL_FREQUENCIES, selection, diffraction, true, diffraction && maxDiffractionEdges > 1, workspace);
            if (doubled && model != WaveDiffractionPairs.Model.COUPLED && (!ships.isEmpty() || moving)) return false;
            if (seed) {
                if (!collectDiffractionComponents(transmitter, receiver, tx, rx, carrier, maxPaths, refraction, MinecraftJointWavePath.ALL_FREQUENCIES, selection, false, true, false)) return false;
            } else {
                selection.reset(maxPaths, carrier.frequencyHz());
            }

            double speed = refraction ? FrequencyMaterialRules.captureRefractionSpeeds().speed(FrequencyMaterialClassifier.AIR, carrier.propagationSpeed()) : carrier.propagationSpeed();
            if (model == WaveDiffractionPairs.Model.REFLECTED) {
                if (moving || !ships.isEmpty() || carrier.bandwidthHz() != 0.0 || !world.geometryRevisionCurrent() || !world.completeGeometry()) return false;
                var surfaces = preparedSurfaces();
                if (surfaces == null) return false;
                if (maxBounces > 0) {
                    var legs = SnapshotDiffractionLegs.acquire(world.snapshot(), carrier.frequencyHz());
                    try {
                        WaveDiffractionPaths.visitReflected(world.diffractionEdges(), surfaces, point(transmitter), point(receiver), carrier.frequencyHz(), speed, carrier.amplitude(), carrier.phaseRadians(), legs, selection, workspace);
                    } finally {
                        legs.release();
                    }
                }
                return jointGeometry().current();
            }
            if (ships.isEmpty() && (!moving || model == WaveDiffractionPairs.Model.COUPLED) && (single || doubled)) {
                if (!visitWorldDiffractionCandidates(transmitter, receiver, carrier, speed, selection, moving ? tx : null, moving ? rx : null, moving ? MinecraftJointWavePath.ALL_FREQUENCIES : null, single, doubled, workspace, doubleArrival, model)) return false;
            } else {
                if ((single || doubled) && !visitDiffractionCandidates(transmitter, receiver, carrier, speed, selection, moving ? tx : null, moving ? rx : null, MinecraftJointWavePath.ALL_FREQUENCIES, single, doubled ? workspace : null)) return false;
            }
            return jointGeometry().current();
        }

        boolean evaluateSequenceGeometry(Vec3 transmitter, Vec3 receiver, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, FrequencySignal carrier, List<MinecraftJointWavePath.InteractionSeed> sequence, MinecraftJointWavePath.SequenceGeometryResult output) {
            output.clear();
            if (carrier.bandwidthHz() != 0.0 || !world.completeGeometry() || !diffractionShipsSupported(tx)) return false;
            var surfaces = preparedSurfaces();
            return JOINT_RECEPTION.get().evaluateSequenceGeometry(jointGeometry(), resolver, surfaces, transmitter, receiver, sequence, carrier.frequencyHz(), carrier.propagationSpeed(), true, tx, rx, output);
        }

        boolean visitStationaryDiffractionCandidates(Vec3 transmitter, Vec3 receiver, FrequencySignal signal, WaveDiffractionPaths.Arrival consumer) {
            double speed = FrequencyMaterialRules.captureRefractionSpeeds().speed(FrequencyMaterialClassifier.AIR, signal.propagationSpeed());
            return visitDiffractionCandidates(transmitter, receiver, signal, speed, consumer, null, null, null);
        }

        private boolean diffractionShipsSupported(FrequencyMotionSnapshot tx) {
            for (var ship : ships) {
                if (!ship.rigidDiffractionGeometry() || ship.motion() == null || tx == null && !ship.motion().stationary() || !ship.geometry().geometryRevisionCurrent() || !ship.geometry().completeGeometry()) return false;
            }
            return true;
        }

        private boolean visitWorldDiffractionCandidates(Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double speed, WaveDiffractionPaths.Arrival consumer, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, java.util.function.DoublePredicate matches) {
            return visitWorldDiffractionCandidates(transmitter, receiver, signal, speed, consumer, tx, rx, matches, true, false, null, null, WaveDiffractionPairs.Model.ISOLATED);
        }

        private boolean visitWorldDiffractionCandidates(Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double speed, WaveDiffractionPaths.Arrival consumer, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, java.util.function.DoublePredicate matches, boolean single, boolean doubled, WaveDiffractionPairs.Workspace workspace, WaveDiffractionPairs.IsolatedArrival doubleArrival, WaveDiffractionPairs.Model model) {
            if (!ships.isEmpty() || !world.geometryRevisionCurrent() || !world.completeGeometry()) return false;
            if (single && (signal.bandwidthHz() != 0.0 || signal.amplitude() <= 0.0)) return false;
            var from = point(transmitter);
            var to = point(receiver);
            double cutoff = consumer.minimumAmplitude();
            boolean visitSingle = single && !WaveDiffractionPaths.cannotDisplace(from, to, signal.amplitude(), cutoff);
            if (!visitSingle && (!doubled || cutoff == Double.POSITIVE_INFINITY)) return world.geometryRevisionCurrent();
            var timing = ReceptionPairDiagnostics.current();
            long stageStarted = timing == null ? 0L : System.nanoTime();
            var legs = SnapshotDiffractionLegs.acquire(world.snapshot(), signal.frequencyHz());
            try {
                int obstruction = legs.obstruction(from, to);
                if (timing != null) {
                    timing.obstruction(obstruction);
                    timing.record(ReceptionPairDiagnostics.Stage.OBSTRUCTION, stageStarted);
                }
                if (obstruction <= 0) return obstruction == 0 && world.geometryRevisionCurrent();
                if (visitSingle) {
                    stageStarted = timing == null ? 0L : System.nanoTime();
                    var edges = world.diffractionEdges();
                    if (timing != null) timing.worldEdges(edges.size());
                    if (!edges.isEmpty()) {
                        if (tx == null) WaveDiffractionPaths.visit(edges, from, to, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), legs, consumer);
                        else WaveDiffractionPaths.visitSpectral(edges, from, to, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), legs, tx, rx, matches, (WaveArrivalSelection) consumer);
                    }
                }
                if (timing != null && visitSingle) timing.record(ReceptionPairDiagnostics.Stage.SINGLE_EDGE, stageStarted);
                if (doubled && consumer.minimumAmplitude() != Double.POSITIVE_INFINITY) {
                    if (!world.geometryRevisionCurrent()) return false;
                    stageStarted = timing == null ? 0L : System.nanoTime();
                    var pairs = world.diffractionPairs();
                    switch (model) {
                        case ISOLATED -> pairs.visitIsolatedPaths(from, to, workspace, signal.frequencyHz(), speed, signal.amplitude(), (WaveArrivalSelection) consumer, legs, doubleArrival);
                        case COUPLED -> {
                            if (tx == null) pairs.visitCoupledPaths(from, to, workspace, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), (WaveArrivalSelection) consumer, legs);
                            else pairs.visitCoupledPathsInFrame(from, to, from, to, null, workspace, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), (WaveArrivalSelection) consumer, legs, tx, rx, matches);
                        }
                        case PERPENDICULAR -> pairs.visitPerpendicularPaths(from, to, workspace, legs);
                    }
                    if (timing != null && model == WaveDiffractionPairs.Model.COUPLED) {
                        timing.record(ReceptionPairDiagnostics.Stage.COUPLED_EDGE, stageStarted);
                        workspace.recordDiffraction(timing, ReceptionPairDiagnostics.DiffractionStage.COUPLED);
                    }
                }
                return world.geometryRevisionCurrent();
            } finally {
                legs.release();
            }
        }

        private boolean visitDiffractionCandidates(Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double speed, WaveDiffractionPaths.Arrival consumer, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, java.util.function.DoublePredicate matches) {
            return visitDiffractionCandidates(transmitter, receiver, signal, speed, consumer, tx, rx, matches, true, null);
        }

        private boolean visitDiffractionCandidates(Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double speed, WaveDiffractionPaths.Arrival consumer, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, java.util.function.DoublePredicate matches, boolean single, WaveDiffractionPairs.Workspace coupled) {
            return visitDiffractionCandidates(transmitter, receiver, signal, speed, consumer, tx, rx, matches, single, coupled, null, null);
        }

        private record PartialDiffraction(StationaryJointPathCache cache, MinecraftJointWavePath.Geometry geometry, Object[] scopes) {
            boolean independentEndpoints(WavePathGeometry.Point from, WavePathGeometry.Point to, int shipIndex) {
                for (int i = 0; i < geometry.ships.size(); i++) {
                    if (i == shipIndex) continue;
                    var box = geometry.ships.get(i).worldBounds;
                    if (box == null || !box.excludesSegment(from.x(), from.y(), from.z(), to.x(), to.y(), to.z()) && (!box.excludesPoint(from.x(), from.y(), from.z()) || !box.excludesPoint(to.x(), to.y(), to.z()))) return false;
                }
                return true;
            }

            boolean independent(WaveDependencyBounds dependency, int shipIndex) {
                if (dependency == null) return false;
                for (int i = 0; i < geometry.ships.size(); i++) {
                    if (i == shipIndex) continue;
                    if (!dependency.separated(geometry.ships.get(i).worldBounds)) return false;
                }
                return true;
            }
        }

        private PartialDiffraction partialDiffraction(MinecraftJointWavePath.Geometry geometry) {
            var value = partialDiffraction;
            if (value != null && value.geometry() == geometry) return value.cache().enabled() ? value : null;
            var cache = world.jointShipPaths(bounds);
            if (cache == null || !cache.enabled()) return null;
            synchronized (this) {
                if (partialDiffraction == null || partialDiffraction.geometry() != geometry) {
                    var scopes = new Object[ships.size() + 1];
                    scopes[0] = world.jointPathScope();
                    for (int i = 0; i < ships.size(); i++) if (ships.get(i).motion().stationary()) scopes[i + 1] = world.stationaryShipScope(geometryScope.states().get(i));
                    partialDiffraction = new PartialDiffraction(cache, geometry, scopes);
                }
                return partialDiffraction;
            }
        }

        private boolean visitPartialGroup(PartialDiffraction partial, int shipIndex, int mode, Vec3 transmitter, Vec3 receiver, WavePathGeometry.Point from, WavePathGeometry.Point to, WavePathGeometry.Point localFrom, WavePathGeometry.Point localTo, FrequencySignal signal, double speed, SnapshotDiffractionLegs legs, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, java.util.function.DoublePredicate matches, WaveArrivalSelection selection, WaveDiffractionPairs.Workspace workspace, WavePathSolver.PreparedSurfaces surfaces, WaveDiffractionPaths.ReflectorMotion reflectionMotion) {
            if (partial == null) return false;
            if (partial.scopes()[shipIndex + 1] == null) {
                if (selection.profilingPartialDiffraction) selection.profilePartialScopeRejected++;
                return false;
            }
            if (!partial.independentEndpoints(from, to, shipIndex)) {
                if (selection.profilingPartialDiffraction) selection.profilePartialEndpointRejected++;
                return false;
            }
            if (mode == 3 && worldPlaneCount == 0) return false;

            var ship = shipIndex < 0 ? null : ships.get(shipIndex);
            var entry = ship == null ? world : ship.geometry();
            if (mode == 1 && entry.diffractionEdges().size() < 4) {
                if (selection.profilingPartialDiffraction) selection.profilePartialCheapSkipped++;
                return false;
            }
            if (mode == 2 && !entry.diffractionPairs().possibleCoupledEndpoints(localFrom, localTo)) {
                if (selection.profilingPartialDiffraction) selection.profilePartialCheapSkipped++;
                return true;
            }

            var cache = partial.cache();
            var lookup = selection.partialLookup();
            if (selection.profilingPartialDiffraction) selection.profilePartialLookups++;
            var cached = cache.lookupPartialDiffraction(lookup, partial.scopes()[shipIndex + 1], transmitter, receiver, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), selection.maxPaths(), mode);
            if (cached != null) {
                if (!partial.independent(cached[0].dependency, shipIndex)) {
                    if (selection.profilingPartialDiffraction) selection.profilePartialDependencyRejected++;
                    return false;
                }

                cached[0].replay(signal.frequencyHz(), selection);
                cache.recordPartialReplay();
                selection.profilePartialDiffractionReplays++;
                var timing = ReceptionPairDiagnostics.current();
                if (timing != null) timing.diffractionCacheReplay();
                return true;
            }
            var missed = lookup.takeMissedKey();
            if (missed == null) {
                if (selection.profilingPartialDiffraction) selection.profilePartialAdmissionDeferred++;
                return false;
            }

            var scratch = selection.partialSelection();
            legs.beginDependency(from, to);
            WaveDependencyBounds dependency;
            try {
                if (mode == 1) {
                    if (ship == null) WaveDiffractionPaths.visitSpectral(entry.diffractionEdges(), from, to, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), legs, tx, rx, matches, scratch);
                    else WaveDiffractionPaths.visitInFrame(entry.diffractionEdges(), localFrom, localTo, from, to, ship, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), legs, scratch, tx, rx, matches);
                } else if (mode == 2) {
                    entry.diffractionPairs().visitCoupledPathsInFrame(localFrom, localTo, from, to, ship, workspace, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), scratch, legs, tx, rx, matches);
                } else {
                    WaveDiffractionPaths.visitReflected(world.diffractionEdges(), surfaces, from, to, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), legs, scratch, workspace, null, tx, rx, matches, reflectionMotion, 0, worldPlaneCount);
                }
            } finally {
                dependency = legs.finishDependency(shipIndex);
            }
            scratch.replayInto(selection);
            if (dependency != null && partial.geometry().current()) {
                var paths = scratch.stationaryPaths(signal.frequencyHz(), dependency);
                if (paths != null) cache.put(missed, new StationaryJointPathCache.Paths[]{paths});
            } else if (selection.profilingPartialDiffraction) selection.profilePartialDependencyRejected++;
            return true;
        }

        private boolean visitDiffractionCandidates(Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double speed, WaveDiffractionPaths.Arrival consumer, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, java.util.function.DoublePredicate matches, boolean single, WaveDiffractionPairs.Workspace coupled, WaveDiffractionPairs.Workspace mixed, WavePathSolver.PreparedSurfaces surfaces) {
            if (ships.isEmpty() && mixed == null) return visitWorldDiffractionCandidates(transmitter, receiver, signal, speed, consumer, tx, rx, matches, single, coupled != null, coupled, null, WaveDiffractionPairs.Model.COUPLED);
            if (signal.bandwidthHz() != 0.0 || signal.amplitude() <= 0.0 || !world.geometryRevisionCurrent() || !diffractionShipsSupported(tx)) return false;
            if (!world.completeGeometry()) return false;
            var from = point(transmitter);
            var to = point(receiver);
            double cutoff = consumer.minimumAmplitude();
            var geometry = jointGeometry();
            if (!geometry.current() || !geometry.contains(transmitter) || !geometry.contains(receiver)) return false;
            boolean visitSingle = single && !WaveDiffractionPaths.cannotDisplace(from, to, signal.amplitude(), cutoff);
            if (!visitSingle && (coupled == null || cutoff == Double.POSITIVE_INFINITY)) return geometry.current();
            var timing = ReceptionPairDiagnostics.current();
            long stageStarted = timing == null ? 0L : System.nanoTime();
            var legs = ships.isEmpty() ? SnapshotDiffractionLegs.acquire(world.snapshot(), signal.frequencyHz()) : SnapshotDiffractionLegs.acquire(geometry, signal.frequencyHz());
            try {
                int obstruction = legs.obstruction(from, to);
                if (timing != null) {
                    timing.obstruction(obstruction);
                    timing.record(ReceptionPairDiagnostics.Stage.OBSTRUCTION, stageStarted);
                }
                if (obstruction <= 0) return obstruction == 0 && geometry.current();
                var frames = mixed == null || ships.isEmpty() ? null : crossFrameEdges();
                boolean partialEligible = !(consumer instanceof VisualWaveArrivalSelection) && mixed != null && !stationaryShips && tx != null && rx != null && !FrequencySpectralReception.moving(tx) && !FrequencySpectralReception.moving(rx) && tx.x() == from.x() && tx.y() == from.y() && tx.z() == from.z() && rx.x() == to.x() && rx.y() == to.y() && rx.z() == to.z() && !FrequencyMaterialRules.collectingMovingBand() && !FrequencyMaterialAttenuation.profilingSnapshotPath() && matches.test(signal.frequencyHz());
                PartialDiffraction partial = partialEligible ? partialDiffraction(geometry) : null;
                if (mixed != null && !stationaryShips && consumer instanceof WaveArrivalSelection selection && selection.profilingPartialDiffraction) {
                    selection.profilePartialConsidered++;
                    if (partial != null) selection.profilePartialEligible++;
                    else if (partialEligible) selection.profilePartialUnavailable++;
                }
                if (visitSingle) {
                    stageStarted = timing == null ? 0L : System.nanoTime();
                    var edges = world.diffractionEdges();
                    if (timing != null) timing.worldEdges(edges.size());
                    if (!edges.isEmpty()) {
                        if (tx == null) WaveDiffractionPaths.visit(edges, from, to, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), legs, consumer);
                        else if (!visitPartialGroup(partial, -1, 1, transmitter, receiver, from, to, from, to, signal, speed, legs, tx, rx, matches, (WaveArrivalSelection) consumer, mixed, null, null)) WaveDiffractionPaths.visitSpectral(edges, from, to, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), legs, tx, rx, matches, (WaveArrivalSelection) consumer);
                    }
                    for (int shipIndex = 0; shipIndex < ships.size(); shipIndex++) {
                        var ship = ships.get(shipIndex);
                        if (WaveDiffractionPaths.cannotDisplace(from, to, signal.amplitude(), consumer.minimumAmplitude())) break;
                        var localEdges = ship.geometry().diffractionEdges();
                        if (timing != null) timing.localEdges(localEdges.size());
                        if (localEdges.isEmpty()) continue;
                        var frame = frames == null ? null : diffractionFrame(frames, ship);
                        var localFrom = frame == null ? point(ship.pose().transformPositionInverse(transmitter)) : mixed.local(frame, from);
                        var localTo = frame == null ? point(ship.pose().transformPositionInverse(receiver)) : mixed.local(frame, to);
                        if (partial == null || !visitPartialGroup(partial, shipIndex, 1, transmitter, receiver, from, to, localFrom, localTo, signal, speed, legs, tx, rx, matches, (WaveArrivalSelection) consumer, mixed, null, null)) WaveDiffractionPaths.visitInFrame(localEdges, localFrom, localTo, from, to, ship, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), legs, consumer, tx, rx, matches);
                    }
                }
                if (timing != null && visitSingle) timing.record(ReceptionPairDiagnostics.Stage.SINGLE_EDGE, stageStarted);
                if (coupled != null) {
                    stageStarted = timing == null ? 0L : System.nanoTime();
                    var selection = (WaveArrivalSelection) consumer;
                    if (!world.diffractionEdges().isEmpty() && !visitPartialGroup(partial, -1, 2, transmitter, receiver, from, to, from, to, signal, speed, legs, tx, rx, matches, selection, coupled, null, null)) world.diffractionPairs().visitCoupledPathsInFrame(from, to, from, to, null, coupled, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), selection, legs, tx, rx, matches);
                    for (int shipIndex = 0; shipIndex < ships.size(); shipIndex++) {
                        var ship = ships.get(shipIndex);
                        if (ship.geometry().diffractionEdges().isEmpty()) continue;
                        var frame = frames == null ? null : diffractionFrame(frames, ship);
                        var localFrom = frame == null ? point(ship.pose().transformPositionInverse(transmitter)) : mixed.local(frame, from);
                        var localTo = frame == null ? point(ship.pose().transformPositionInverse(receiver)) : mixed.local(frame, to);
                        if (!visitPartialGroup(partial, shipIndex, 2, transmitter, receiver, from, to, localFrom, localTo, signal, speed, legs, tx, rx, matches, selection, coupled, null, null)) ship.geometry().diffractionPairs().visitCoupledPathsInFrame(localFrom, localTo, from, to, ship, coupled, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), selection, legs, tx, rx, matches);
                    }
                }
                if (timing != null && coupled != null) {
                    timing.record(ReceptionPairDiagnostics.Stage.COUPLED_EDGE, stageStarted);
                    coupled.recordDiffraction(timing, ReceptionPairDiagnostics.DiffractionStage.COUPLED);
                }
                if (mixed != null) {
                    var selection = (WaveArrivalSelection) consumer;
                    if (coupled != null && !ships.isEmpty()) {
                        stageStarted = timing == null ? 0L : System.nanoTime();
                        for (int i = 0; i < frames.size(); i++) for (int j = 0; j < frames.size(); j++) if (i != j) WaveDiffractionPairs.visitCrossFrame(frames.get(i), frames.get(j), from, to, coupled, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), selection, legs, tx, rx, matches);
                    }
                    if (timing != null && coupled != null && !ships.isEmpty()) {
                        timing.record(ReceptionPairDiagnostics.Stage.CROSS_FRAME, stageStarted);
                        coupled.recordDiffraction(timing, ReceptionPairDiagnostics.DiffractionStage.CROSS_FRAME);
                    }
                    if (maxBounces > 0 && surfaces != null && surfaces.planeCount() > 0 && !WaveDiffractionPaths.cannotDisplace(from, to, signal.amplitude(), selection.minimumAmplitude())) {
                        stageStarted = timing == null ? 0L : System.nanoTime();
                        WaveDiffractionPaths.ReflectorMotion reflectionMotion = tx == null ? null : this::reflectorMotion;
                        int firstPlane = visitPartialGroup(partial, -1, 3, transmitter, receiver, from, to, from, to, signal, speed, legs, tx, rx, matches, selection, mixed, surfaces, reflectionMotion) ? worldPlaneCount : 0;
                        WaveDiffractionPaths.visitReflected(world.diffractionEdges(), surfaces, from, to, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), legs, selection, mixed, null, tx, rx, matches, reflectionMotion, firstPlane, surfaces.planeCount());
                        if (frames != null) for (var frame : frames) {
                            if (frame.frame == null) continue;
                            WaveDiffractionPaths.visitReflected(frame.edgeList, surfaces, from, to, signal.frequencyHz(), speed, signal.amplitude(), signal.phaseRadians(), legs, selection, mixed, frame, tx, rx, matches, reflectionMotion);
                        }
                        if (timing != null) {
                            timing.record(ReceptionPairDiagnostics.Stage.REFLECTED_EDGE, stageStarted);
                            mixed.recordDiffraction(timing, ReceptionPairDiagnostics.DiffractionStage.REFLECTED);
                        }
                    }
                }
                return geometry.current();
            } finally {
                legs.release();
            }
        }

        private static WaveDiffractionPairs.FramedEdges diffractionFrame(List<WaveDiffractionPairs.FramedEdges> frames, Ship ship) {
            for (int i = 0; i < frames.size(); i++) if (frames.get(i).frame == ship) return frames.get(i);
            return null;
        }

        public boolean forEachJointSpectralComponent(WavePathSolver.PreparedSurfaces surfaces, FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal signal, int maxPaths, java.util.function.DoublePredicate matches, SpectralComponent consumer) {
            if (motionTick < 0 || surfaces == null || surfaces.surfaceCount() == 0 || maxPaths < 2 || signal.bandwidthHz() != 0.0 || signal.amplitude() <= 0.0 || !FrequencyMaterialRules.captureRefractionSpeeds().configured() || !world.geometryRevisionCurrent() || !mayRefract()) return false;
            var from = new Vec3(transmitter.x(), transmitter.y(), transmitter.z());
            var to = new Vec3(receiver.x(), receiver.y(), receiver.z());
            boolean moving = !stationaryShips || FrequencySpectralReception.moving(transmitter) || FrequencySpectralReception.moving(receiver);
            return JOINT_RECEPTION.get().visitSpectralCandidates(jointGeometry(), resolver, surfaces, from, to, signal.frequencyHz(), signal.propagationSpeed(), signal.amplitude(), signal.phaseRadians(), maxPaths, maxBounces, transmitter, receiver, moving, matches, consumer);
        }

        public boolean forEachJointVisualPath(WavePathSolver.PreparedSurfaces surfaces, FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal signal, int maxPaths, java.util.function.DoublePredicate matches, java.util.function.Consumer<MinecraftJointWavePath.Result> consumer) {
            if (motionTick < 0 || surfaces == null || surfaces.surfaceCount() == 0 || maxPaths < 2 || signal.bandwidthHz() != 0.0 || signal.amplitude() <= 0.0 || !FrequencyMaterialRules.captureRefractionSpeeds().configured() || !world.geometryRevisionCurrent() || !mayRefract()) return false;
            var from = new Vec3(transmitter.x(), transmitter.y(), transmitter.z());
            var to = new Vec3(receiver.x(), receiver.y(), receiver.z());
            boolean moving = !stationaryShips || FrequencySpectralReception.moving(transmitter) || FrequencySpectralReception.moving(receiver);
            return JOINT_RECEPTION.get().visitPhysicalSpectralCandidates(jointGeometry(), resolver, surfaces, from, to, signal.frequencyHz(), signal.propagationSpeed(), signal.amplitude(), signal.phaseRadians(), maxPaths, maxBounces, transmitter, receiver, moving, matches, consumer);
        }

        public StationaryBandPath prepareStationaryBandDirect(Vec3 transmitter, Vec3 receiver, FrequencySignal carrier, MinecraftJointWavePath.Result result) {
            return stationaryShips && world.geometryRevisionCurrent() ? StationaryBandPath.prepare(jointGeometry(), transmitter, receiver, result, carrier) : null;
        }

        public List<StationaryBandPath> prepareStationaryBandComponents(WavePathSolver.PreparedSurfaces surfaces, Vec3 transmitter, Vec3 receiver, FrequencySignal carrier, int maxPaths) {
            if (!stationaryShips || surfaces == null || surfaces.surfaceCount() == 0 || maxPaths < 2 || carrier.amplitude() <= 0.0 || !FrequencyMaterialRules.captureRefractionSpeeds().configured() || !world.geometryRevisionCurrent() || !mayRefract()) return null;
            var geometry = jointGeometry();
            var paths = new ArrayList<StationaryBandPath>(maxPaths - 1);
            boolean complete = JOINT_RECEPTION.get().visitStationaryBandCandidates(geometry, resolver, surfaces, transmitter, receiver, carrier.frequencyHz(), carrier.propagationSpeed(), carrier.amplitude(), carrier.phaseRadians(), maxPaths, maxBounces, result -> paths.add(StationaryBandPath.prepare(geometry, transmitter, receiver, result, carrier)));
            if (!complete || paths.contains(null) || !geometry.current()) return null;
            return paths;
        }

        public void forEachStationaryBandComponent(WavePathSolver.PreparedSurfaces surfaces, Vec3 transmitter, Vec3 receiver, FrequencySignal carrier, int maxPaths, boolean refraction, SpectralComponent consumer) {
            if (!stationaryShips || surfaces == null || surfaces.surfaceCount() == 0 || maxPaths < 2 || carrier.amplitude() <= 0.0) return;
            if (refraction && FrequencyMaterialRules.captureRefractionSpeeds().configured() && world.geometryRevisionCurrent() && mayRefract()) {
                if (JOINT_RECEPTION.get().visitSpectralCandidates(jointGeometry(), resolver, surfaces, transmitter, receiver, carrier.frequencyHz(), carrier.propagationSpeed(), carrier.amplitude(), carrier.phaseRadians(), maxPaths, maxBounces, null, null, false, MinecraftJointWavePath.ALL_FREQUENCIES, consumer)) return;
            }
            if (!FrequencyMaterialRules.collectingMovingBand() && !FrequencyMaterialAttenuation.profilingSnapshotPath() && (ships.isEmpty() || supportsStationarySpectralComponents(surfaces, null, null)) && visitCachedStationaryComponents(surfaces, point(transmitter), point(receiver), carrier, maxPaths, consumer)) return;
            evaluate(surfaces, transmitter, receiver, carrier, carrier.amplitude(), 0.0, 0.0, maxPaths, (WavePathSolver.DepthArrivalConsumer) (depth, amplitude, delay, phase) -> {
                if (depth != 0) consumer.accept(carrier.frequencyHz(), amplitude, delay, phase);
            }, false);
        }

        public void forEachStationarySpectralComponent(WavePathSolver.PreparedSurfaces surfaces, FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal signal, int maxPaths, SpectralComponent consumer) {
            if (supportsStationarySpectralComponents(surfaces, transmitter, receiver)) {
                var from = new WavePathGeometry.Point(transmitter.x(), transmitter.y(), transmitter.z());
                var to = new WavePathGeometry.Point(receiver.x(), receiver.y(), receiver.z());
                if (visitCachedStationaryComponents(surfaces, from, to, signal, maxPaths, consumer)) return;
            }
            forEachSpectralComponent(surfaces, transmitter, receiver, signal, maxPaths, ignored -> true, consumer);
        }

        private boolean visitCachedStationaryComponents(WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point from, WavePathGeometry.Point to, FrequencySignal signal, int maxPaths, SpectralComponent consumer) {
            com.krimzik.spectra.math.StationaryReflectionCache.Paths cached;
            if (ships.isEmpty()) {
                cached = world.stationaryPaths(surfaces, from, to, signal.frequencyHz(), signal.amplitude(), maxPaths, maxBounces);
            } else {
                var local = TRANSMISSION.get();
                var transmission = local.busy ? new CombinedTransmission() : local;
                try {
                    cached = world.stationaryShipPaths(stationaryScope, surfaces, from, to, signal.frequencyHz(), signal.amplitude(), maxPaths, maxBounces, () -> {
                        transmission.begin(jointGeometry(), signal.frequencyHz());
                        return transmission;
                    });
                } finally {
                    if (transmission.busy) transmission.end();
                }
            }
            if (cached == null) return false;
            cached.forEach(signal.propagationSpeed(), signal.phaseRadians(), (amplitude, delay, phase) -> consumer.accept(signal.frequencyHz(), amplitude, delay, phase));
            return true;
        }

        public void forEachSpectralComponent(WavePathSolver.PreparedSurfaces surfaces, FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal signal, int maxPaths, java.util.function.DoublePredicate matches, SpectralComponent consumer) {
            forEachSpectralReflection(surfaces, transmitter, receiver, signal, maxPaths, matches, null, consumer);
        }

        public void forEachSpectralReflection(WavePathSolver.PreparedSurfaces surfaces, FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal signal, int maxPaths, java.util.function.DoublePredicate matches, SpectralArrival consumer) {
            forEachSpectralReflection(surfaces, transmitter, receiver, signal, maxPaths, matches, consumer, null);
        }

        private void forEachSpectralReflection(WavePathSolver.PreparedSurfaces surfaces, FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal signal, int maxPaths, java.util.function.DoublePredicate matches, SpectralArrival consumer, SpectralComponent component) {
            if (motionTick < 0) throw new IllegalStateException("Reflection motion was not captured");
            boolean stationaryWorld = supportsStationarySpectralComponents(surfaces, transmitter, receiver);
            if (stationaryWorld && component != null) {
                double frequency = signal.frequencyHz();
                evaluate(surfaces, new Vec3(transmitter.x(), transmitter.y(), transmitter.z()),
                        new Vec3(receiver.x(), receiver.y(), receiver.z()), signal, signal.amplitude(), 0.0, 0.0, maxPaths,
                        new WavePathSolver.DepthArrivalConsumer() {
                            @Override
                            public boolean includeDepth(int depth) { return matches.test(frequency); }

                            @Override
                            public void acceptDepth(int depth, double amplitude, double delay, double phaseOffset) {
                                if (depth != 0) component.accept(frequency, amplitude, delay, phaseOffset);
                            }
                        }, false);
                return;
            }

            evaluate(surfaces, new Vec3(transmitter.x(), transmitter.y(), transmitter.z()),
                    new Vec3(receiver.x(), receiver.y(), receiver.z()), signal, signal.amplitude(), 0.0, 0.0, maxPaths,
                    new WavePathSolver.PathArrivalConsumer() {
                        private double frequency;

                        @Override
                        public boolean includeSingle(int index, double x, double y, double z) {
                            if (stationaryWorld) {
                                frequency = signal.frequencyHz();
                                return matches.test(frequency);
                            }
                            try {
                                frequency = FrequencyDoppler.reflectedFrequencyHz(signal.frequencyHz(), signal.propagationSpeed(), transmitter, reflectorMotion(index, new WavePathGeometry.Point(x, y, z)), receiver);
                            } catch (IllegalArgumentException exception) {
                                return false;
                            }
                            return matches.test(frequency);
                        }

                        @Override
                        public void acceptSingle(int index, double x, double y, double z, double amplitude, double delay, double phaseOffset) {
                            if (index < 0) return;
                            if (component != null) {
                                var raw = RawWaveTrace.current();
                                if (raw != null) raw.offer(new RawWaveTrace.Geometry(List.of(new Vec3(x, y, z)), com.krimzik.spectra.api.FrequencyEngine.VisualPath.REFLECTION), frequency, amplitude, delay, phaseOffset);
                                component.accept(frequency, amplitude, delay, phaseOffset);
                            } else consumer.accept(List.of(new WavePathSolver.Bounce(index, new WavePathGeometry.Point(x, y, z))), frequency, amplitude, delay, phaseOffset);
                        }

                        @Override
                        public double includeTag(List<WavePathSolver.Bounce> bounces) {
                            if (stationaryWorld) return matches.test(signal.frequencyHz()) ? signal.frequencyHz() : Double.NaN;
                            try {
                                double shifted = pathFrequency(signal, transmitter, receiver, bounces);
                                return matches.test(shifted) ? shifted : Double.NaN;
                            } catch (IllegalArgumentException exception) {
                                return Double.NaN;
                            }
                        }

                        @Override
                        public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phaseOffset) {}

                        @Override
                        public void acceptTagged(List<WavePathSolver.Bounce> bounces, double shifted, double amplitude, double delay, double phaseOffset) {
                            if (bounces.isEmpty()) return;
                            if (component != null) {
                                var raw = RawWaveTrace.current();
                                if (raw != null) raw.offer(RawWaveTrace.reflection(bounces), shifted, amplitude, delay, phaseOffset);
                                component.accept(shifted, amplitude, delay, phaseOffset);
                            } else consumer.accept(bounces, shifted, amplitude, delay, phaseOffset);
                        }
                    }, false);
        }

        private double pathFrequency(FrequencySignal signal, FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, List<WavePathSolver.Bounce> bounces) {
            double frequency = signal.frequencyHz();
            var previous = transmitter;
            for (var bounce : bounces) {
                var next = reflectorMotion(bounce.surfaceIndex(), bounce.point());
                frequency = FrequencyDoppler.receivedFrequencyHz(frequency, signal.propagationSpeed(), previous, next);
                previous = next;
            }
            return FrequencyDoppler.receivedFrequencyHz(frequency, signal.propagationSpeed(), previous, receiver);
        }

        private FrequencyMotionSnapshot reflectorMotion(int surfaceIndex, WavePathGeometry.Point bounce) {
            if (surfaceIndex < worldSurfaceCount) return new FrequencyMotionSnapshot(bounce.x(), bounce.y(), bounce.z(), 0, 0, 0);
            for (int i = 0; i < ships.size(); i++) {
                if (surfaceIndex < shipSurfaceEnds[i]) {
                    var ship = ships.get(i);
                    var local = point(ship.pose().transformPositionInverse(vec(bounce)));
                    var velocity = ship.motion().velocityAt(local);
                    return new FrequencyMotionSnapshot(bounce.x(), bounce.y(), bounce.z(), velocity.x(), velocity.y(), velocity.z());
                }
            }
            throw new IllegalStateException("Unknown reflective surface");
        }
    }

    public static Capture capture(ServerLevel level, WaveMaterialGeometryCache cache, WaveMaterialGeometryCache.Bounds bounds, MinecraftWaveMediumResolver resolver) {
        return capture(level, cache, bounds, resolver, false, null);
    }

    public static Capture captureWithMotion(ServerLevel level, WaveMaterialGeometryCache cache, WaveMaterialGeometryCache.Bounds bounds, MinecraftWaveMediumResolver resolver) {
        return capture(level, cache, bounds, resolver, true, null);
    }

    public static Capture captureForReception(ServerLevel level, WaveMaterialGeometryCache cache, WaveMaterialGeometryCache.Bounds bounds, MinecraftWaveMediumResolver resolver, boolean motion, FrequencySableReceptionSnapshot direct) {
        return capture(level, cache, bounds, resolver, motion, direct.materialSnapshot());
    }

    static Capture captureRegisteredStructures(ServerLevel level, WaveMaterialGeometryCache cache, WaveMaterialGeometryCache.Bounds bounds, MinecraftWaveMediumResolver resolver, FrequencySableReceptionSnapshot direct, StructureWaveScope.Snapshot dependencies) {
        long cells = 0L;
        for (var structure : dependencies.structures()) {
            cells += paddedStructureCells(structure.coverage().bounds());
            if (cells > MAX_SHIP_CELLS) return null;
        }

        var nativeCapture = capture(level, cache, bounds, resolver, true, direct == null ? null : direct.materialSnapshot());
        if (nativeCapture == null) return null;
        for (var ship : nativeCapture.ships) {
            cells += paddedStructureCells(ship.bounds());
            if (cells > MAX_SHIP_CELLS) return null;
        }

        return captureStructures(nativeCapture.world, bounds, nativeCapture.ships, dependencies, nativeCapture.motionTick, resolver);
    }

    private static long paddedStructureCells(WaveMaterialGeometryCache.Bounds bounds) {
        return ((long) bounds.maxX() - bounds.minX() + 3) * ((long) bounds.maxY() - bounds.minY() + 3) * ((long) bounds.maxZ() - bounds.minZ() + 3);
    }

    private static Capture capture(ServerLevel level, WaveMaterialGeometryCache cache, WaveMaterialGeometryCache.Bounds bounds, MinecraftWaveMediumResolver resolver, boolean motion, FrequencyMaterialWorldSnapshot shared) {
        if (motion && !level.getServer().isSameThread()) throw new IllegalStateException("Reflection motion must be captured on the server thread");
        long motionTick = motion ? FrequencySimulationTime.ticks(level) : -1L;
        var center = new Vec3(((double) bounds.minX() + bounds.maxX() + 1.0) * 0.5, ((double) bounds.minY() + bounds.maxY() + 1.0) * 0.5, ((double) bounds.minZ() + bounds.maxZ() + 1.0) * 0.5);
        double range = Math.max((double) bounds.maxX() - bounds.minX() + 1.0, Math.max((double) bounds.maxY() - bounds.minY() + 1.0, (double) bounds.maxZ() - bounds.minZ() + 1.0)) * 0.5;
        var profile = FrequencyMaterialCaptureProfile.current();
        long started = profile == null ? 0L : System.nanoTime();
        var world = cache.captureReflection(level, bounds, resolver, shared);
        if (profile != null) {
            profile.worldCaptureNanos += System.nanoTime() - started;
            started = System.nanoTime();
        }
        var ships = new ArrayList<Ship>();
        long shipCells = 0;
        var candidates = FrequencySableMaterialAttenuation.waveReceiverCandidates(level, center, range);
        if (profile != null) profile.shipDiscoveryNanos += System.nanoTime() - started;
        for (var source : candidates) {
            var box = source.boundingBox();
            if (box.maxX() < bounds.minX() || box.minX() > (double) bounds.maxX() + 1.0 || box.maxY() < bounds.minY() || box.minY() > (double) bounds.maxY() + 1.0 || box.maxZ() < bounds.minZ() || box.minZ() > (double) bounds.maxZ() + 1.0) continue;
            if (!SableStructureAccess.isLiveNativeSublevel(source)) return null;
            var pose = new Pose3d(source.logicalPose());
            if (!validScale(pose)) return null;
            var local = plotBounds(source);
            if (local == null) return null;
            shipCells += ((long) local.maxX() - local.minX() + 3) * ((long) local.maxY() - local.minY() + 3) * ((long) local.maxZ() - local.minZ() + 3);
            if (shipCells > MAX_SHIP_CELLS) return null;
            started = profile == null ? 0L : System.nanoTime();
            var entry = cache.captureShip(level, local, resolver, shared);
            if (profile != null) {
                profile.shipCaptureNanos += System.nanoTime() - started;
                started = System.nanoTime();
            }
            var field = motion ? captureMotion(level, source, local) : null;
            if (profile != null) profile.shipMotionNanos += System.nanoTime() - started;
            ships.add(new Ship(source, pose, local, entry, field));
        }
        started = profile == null ? 0L : System.nanoTime();
        var result = new Capture(world, bounds, ships, motionTick, resolver);
        if (profile != null) profile.assemblyNanos += System.nanoTime() - started;
        return result;
    }

    private static WaveMaterialGeometryCache.Bounds plotBounds(SubLevelAccess ship) {
        var bounds = SableStructureAccess.plotBoundsOrNull(ship);
        return bounds == null ? null : new WaveMaterialGeometryCache.Bounds(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ());
    }

    private static boolean validScale(Pose3dc pose) {
        var scale = pose.scale();
        return Double.isFinite(scale.x()) && Double.isFinite(scale.y()) && Double.isFinite(scale.z()) && scale.x() > 0.0 && scale.y() > 0.0 && scale.z() > 0.0;
    }

    static WavePathSolver.Surface transformSurface(WavePathSolver.Surface surface, Pose3dc pose) {
        return transformSurface(surface, pose, transformBasis(new FaceBasis(surface.normal(), surface.axisU(), surface.axisV()), pose));
    }

    private static TransformedBasis transformBasis(FaceBasis basis, Pose3dc pose) {
        var scale = pose.scale();
        var u = basis.u();
        var v = basis.v();
        var n = basis.normal();
        var worldU = pose.orientation().transform(new Vector3d(u.x() * scale.x(), u.y() * scale.y(), u.z() * scale.z()));
        var worldV = pose.orientation().transform(new Vector3d(v.x() * scale.x(), v.y() * scale.y(), v.z() * scale.z()));
        var worldN = WaveMaterialGeometry.transformedNormal(pose, n, new Vector3d());
        if (worldN == null) throw new IllegalArgumentException("Invalid transformed surface normal");
        double width = worldU.length(), height = worldV.length();
        worldU.normalize();
        worldV.normalize();
        return new TransformedBasis(worldN, new WavePathGeometry.Point(worldU.x(), worldU.y(), worldU.z()), new WavePathGeometry.Point(worldV.x(), worldV.y(), worldV.z()), width, height);
    }

    private static WavePathSolver.Surface transformSurface(WavePathSolver.Surface surface, Pose3dc pose, TransformedBasis basis) {
        return new WavePathSolver.Surface(point(pose.transformPosition(vec(surface.center()))), basis.normal(), basis.u(), basis.v(), surface.halfWidth() * basis.width(), surface.halfHeight() * basis.height(), surface.reflectionCoefficient(), surface.materialInterface());
    }

    private static Vec3 vec(WavePathGeometry.Point p) {
        return new Vec3(p.x(), p.y(), p.z());
    }

    private static final class CombinedTransmission implements WavePathSolver.CoordinateTransmission {
        private MinecraftJointWavePath.Geometry geometry;
        private FrequencyMaterialRules.FrequencyLossLookup lookup;
        private final MaterialLossAccumulator accumulation = new MaterialLossAccumulator();
        private boolean busy;

        private void begin(MinecraftJointWavePath.Geometry geometry, double frequency) {
            this.geometry = geometry;
            this.lookup = FrequencyMaterialRules.frequencyLossLookup(frequency);
            busy = true;
        }

        private void end() {
            geometry = null;
            lookup = null;
            accumulation.end();
            busy = false;
        }

        @Override
        public double factorCoordinates(double fromX, double fromY, double fromZ, double toX, double toY, double toZ, double distance) {
            if (!geometry.contains(fromX, fromY, fromZ) || !geometry.contains(toX, toY, toZ)) return Double.NaN;
            if (!geometry.snapshot.enabled() || Double.compare(fromX, toX) == 0 && Double.compare(fromY, toY) == 0 && Double.compare(fromZ, toZ) == 0) return 1.0;
            var workspace = CapturedMaterialTraversal.acquire(false);
            try {
                if (!geometry.collect(workspace, fromX, fromY, fromZ, toX, toY, toZ, false)) return Double.NaN;
                double dx = toX - fromX, dy = toY - fromY, dz = toZ - fromZ;
                accumulation.beginLossOnly(lookup, Math.sqrt(dx * dx + dy * dy + dz * dz));
                return workspace.overlay.replayWithLoss(accumulation) ? FrequencyMaterialAttenuation.waveAmplitudeFactor(accumulation.lossDb()) : Double.NaN;
            } catch (IllegalStateException exception) {
                return Double.NaN;
            } finally {
                workspace.release();
            }
        }

        @Override
        public double reflectedFactor(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to, double firstDistance, double secondDistance) {
            double first = factorCoordinates(from.x(), from.y(), from.z(), x, y, z, firstDistance);
            double second = factorCoordinates(x, y, z, to.x(), to.y(), to.z(), secondDistance);
            if (!(Double.isFinite(first) && first >= 0.0 && first <= 1.0 && Double.isFinite(second) && second >= 0.0 && second <= 1.0)) return Double.NaN;
            return first * second;
        }
    }

    public static WavePathSolver.Result evaluate(FrequencyMaterialWorldSnapshot snapshot, WavePathSolver.PreparedSurfaces surfaces, Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths) {
        return evaluate(snapshot, surfaces, transmitter, receiver, signal, sourceAmplitude, directAmplitude, directDelay, maxPaths, 1, null);
    }

    private static WavePathSolver.Result evaluate(FrequencyMaterialWorldSnapshot snapshot, WavePathSolver.PreparedSurfaces surfaces, Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths, int maxBounces, WavePathSolver.PathArrivalConsumer arrivals) {
        return WavePathSolver.evaluatePreparedWithBounces(point(transmitter), point(receiver), signal.frequencyHz(), signal.propagationSpeed(), sourceAmplitude, signal.phaseRadians(), maxPaths, maxBounces, surfaces, new SnapshotWaveTransmission(snapshot, signal.frequencyHz(), null), directAmplitude, directDelay, arrivals);
    }

    private static WavePathGeometry.Point point(Vec3 p) {
        return new WavePathGeometry.Point(p.x, p.y, p.z);
    }
}
