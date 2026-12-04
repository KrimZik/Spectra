package com.krimzik.spectra.api.material;

import org.jetbrains.annotations.ApiStatus;

import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.FrequencySpectralReception;
import com.krimzik.spectra.api.FrequencyDopplerReception;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.FrequencyDoppler;
import com.krimzik.spectra.math.FrequencyMath;
import dev.ryanhcode.sable.companion.SableCompanion;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WaveMultipathMath;
import com.krimzik.spectra.math.WavePathSolver;
import com.krimzik.spectra.propagation.geometry.SegmentAabbClip;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.server.level.ServerLevel;
import org.joml.Vector3d;

import net.minecraft.world.phys.Vec3;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;

@ApiStatus.Internal
public final class WaveReceptionReflection {
    private static final long MAX_SHIP_CELLS = 262144;
    private static final ThreadLocal<CombinedTransmission> TRANSMISSION = ThreadLocal.withInitial(CombinedTransmission::new);

    private WaveReceptionReflection() {}

    public static WaveMaterialGeometryCache.Bounds bounds(ServerLevel level, List<FrequencySableReceptionSnapshot.BatchInput> inputs) {
        return WaveReflectionCoverage.select(inputs, level.getMinBuildHeight(), level.getMaxBuildHeight(), bounds -> loaded(level, bounds));
    }

    public static final class CoverageSession {
        private final WaveReflectionCoverage.Session session;

        private CoverageSession(ServerLevel level) {
            session = new WaveReflectionCoverage.Session(level.getMinBuildHeight(), level.getMaxBuildHeight(), bounds -> loaded(level, bounds));
        }

        public WaveMaterialGeometryCache.Bounds bounds(FrequencySableReceptionSnapshot.BatchInput input) {
            return session.select(input);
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

    private record Ship(SubLevel source, Pose3d pose, WaveMaterialGeometryCache.Bounds bounds, WaveMaterialGeometryCache.Entry geometry, MotionField motion) {}

    private static boolean samePose(Pose3dc a, Pose3dc b) {
        return b != null && a.position().equals(b.position()) && a.orientation().equals(b.orientation())
                && a.rotationPoint().equals(b.rotationPoint()) && a.scale().equals(b.scale());
    }

    private static boolean zero(WavePathGeometry.Point p) {
        return p.x() == 0.0 && p.y() == 0.0 && p.z() == 0.0;
    }

    private record ShipState(SubLevel source, double px, double py, double pz, double qx, double qy, double qz, double qw, double rx, double ry, double rz, double sx, double sy, double sz, WaveMaterialGeometryCache.Bounds bounds, WaveMaterialGeometryCache.Entry geometry) {
        static ShipState of(Ship ship) {
            var pose = ship.pose();
            var p = pose.position(); var q = pose.orientation(); var r = pose.rotationPoint(); var s = pose.scale();
            return new ShipState(ship.source(), p.x(), p.y(), p.z(), q.x(), q.y(), q.z(), q.w(), r.x(), r.y(), r.z(), s.x(), s.y(), s.z(), ship.bounds(), ship.geometry());
        }
    }

    private record ShipScope(WaveMaterialGeometryCache.Bounds bounds, List<ShipState> states) {
        static ShipScope of(WaveMaterialGeometryCache.Bounds bounds, List<Ship> ships) {
            return new ShipScope(bounds, ships.stream().map(ShipState::of).toList());
        }
    }

    static record MotionField(WavePathGeometry.Point origin, WavePathGeometry.Point velocity, WavePathGeometry.Point alongX, WavePathGeometry.Point alongY, WavePathGeometry.Point alongZ) {
        boolean stationary() {
            return zero(velocity) && zero(alongX) && zero(alongY) && zero(alongZ);
        }

        WavePathGeometry.Point velocityAt(WavePathGeometry.Point local) {
            double x = local.x() - origin.x(), y = local.y() - origin.y(), z = local.z() - origin.z();
            return new WavePathGeometry.Point(Math.fma(x, alongX.x(), Math.fma(y, alongY.x(), Math.fma(z, alongZ.x(), velocity.x()))), Math.fma(x, alongX.y(), Math.fma(y, alongY.y(), Math.fma(z, alongZ.y(), velocity.y()))), Math.fma(x, alongX.z(), Math.fma(y, alongY.z(), Math.fma(z, alongZ.z(), velocity.z()))));
        }

        static MotionField fromSamples(WavePathGeometry.Point origin, WavePathGeometry.Point base, WavePathGeometry.Point x, WavePathGeometry.Point y, WavePathGeometry.Point z) {
            return new MotionField(origin, base, difference(x, base), difference(y, base), difference(z, base));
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
        return new FrequencyDopplerReception(capturedTick, wave.amplitude(), wave.phaseRadians(), wave.power(), List.of(new FrequencyDopplerReception.Component(shifted, amplitude, delay, phase)), completeWithinSearch);
    }

    private static WavePathGeometry.Point difference(WavePathGeometry.Point a, WavePathGeometry.Point b) {
        return new WavePathGeometry.Point(a.x() - b.x(), a.y() - b.y(), a.z() - b.z());
    }

    private static WavePathGeometry.Point pointVelocity(ServerLevel level, SubLevel ship, double x, double y, double z) {
        Vector3d result = SableCompanion.INSTANCE.getVelocity(level, ship, new Vector3d(x, y, z), new Vector3d(0, 0, 0));
        return new WavePathGeometry.Point(result.x(), result.y(), result.z());
    }

    private static MotionField captureMotion(ServerLevel level, SubLevel ship, WaveMaterialGeometryCache.Bounds bounds) {
        double x = ((double) bounds.minX() + bounds.maxX() + 1.0) * 0.5;
        double y = ((double) bounds.minY() + bounds.maxY() + 1.0) * 0.5;
        double z = ((double) bounds.minZ() + bounds.maxZ() + 1.0) * 0.5;
        return MotionField.fromSamples(new WavePathGeometry.Point(x, y, z), pointVelocity(level, ship, x, y, z), pointVelocity(level, ship, x + 1.0, y, z), pointVelocity(level, ship, x, y + 1.0, z), pointVelocity(level, ship, x, y, z + 1.0));
    }

    public static final class Capture {
        private final WaveMaterialGeometryCache.Entry world;
        private final WaveMaterialGeometryCache.Bounds bounds;
        private final List<Ship> ships;
        private WavePathSolver.PreparedSurfaces prepared;
        private boolean preparedOnce;
        private final long motionTick;
        private final int maxBounces;
        private int[] shipSurfaceEnds;
        private int worldSurfaceCount;
        private final boolean stationaryShips;
        private final Object stationaryScope;
        private final ShipScope geometryScope;

        private Capture(WaveMaterialGeometryCache.Entry world, WaveMaterialGeometryCache.Bounds bounds, List<Ship> ships, long motionTick) {
            this.world = world;
            this.bounds = bounds;
            this.ships = List.copyOf(ships);
            this.motionTick = motionTick;
            this.maxBounces = FrequencyMaterialConfig.maxReflectionBounces();
            this.stationaryShips = ships.stream().allMatch(ship -> ship.motion() != null && ship.motion().stationary());
            this.geometryScope = ships.isEmpty() ? null : ShipScope.of(bounds, this.ships);
            this.stationaryScope = geometryScope != null && stationaryShips ? world.stationaryShipScope(geometryScope) : null;
        }

        public boolean multiBounceEnabled() {
            return maxBounces >= 2;
        }

        public synchronized WavePathSolver.PreparedSurfaces preparedSurfaces() {
            if (preparedOnce) return prepared;
            if (world.completeGeometry()) {
                var base = world.preparedSurfaces();
                worldSurfaceCount = base.surfaceCount();
                if (ships.isEmpty()) {
                    prepared = base;
                } else {
                    var combined = world.preparedShipGeometry(geometryScope, () -> prepareShips(base));
                    if (combined != null) {
                        prepared = combined.surfaces();
                        if (motionTick >= 0) shipSurfaceEnds = combined.shipSurfaceEnds();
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

        public boolean hasCapturedShips() {
            return !ships.isEmpty();
        }

        public boolean hasMovingReflectors() {
            return motionTick >= 0 && !stationaryShips;
        }

        public boolean supportsStationarySpectralComponents(WavePathSolver.PreparedSurfaces surfaces, FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver) {
            return motionTick >= 0 && stationaryShips && surfaces != null && (ships.isEmpty() ? surfaces.surfaceCount() == worldSurfaceCount : surfaces == prepared)
                    && !FrequencySpectralReception.moving(transmitter) && !FrequencySpectralReception.moving(receiver);
        }

        public boolean stationaryDependenciesCurrent(ServerLevel level) {
            if (!stationaryShips) return false;
            var center = new Vec3(((double) bounds.minX() + bounds.maxX() + 1.0) * 0.5, ((double) bounds.minY() + bounds.maxY() + 1.0) * 0.5, ((double) bounds.minZ() + bounds.maxZ() + 1.0) * 0.5);
            double range = Math.max((double) bounds.maxX() - bounds.minX() + 1.0, Math.max((double) bounds.maxY() - bounds.minY() + 1.0, (double) bounds.maxZ() - bounds.minZ() + 1.0)) * 0.5;
            int index = 0;
            for (var candidate : FrequencySableMaterialAttenuation.waveReceiverCandidates(level, center, range)) {
                var box = candidate.boundingBox();
                if (box == null) return false;
                if (box.maxX() < bounds.minX() || box.minX() > (double) bounds.maxX() + 1.0 || box.maxY() < bounds.minY() || box.minY() > (double) bounds.maxY() + 1.0 || box.maxZ() < bounds.minZ() || box.minZ() > (double) bounds.maxZ() + 1.0) continue;
                if (index >= ships.size()) return false;
                Ship ship = ships.get(index++);
                if (candidate != ship.source() || ship.source().isRemoved() || !ship.bounds().equals(plotBounds(ship.source())) || !samePose(ship.pose(), ship.source().logicalPose()) || !captureMotion(level, ship.source(), ship.bounds()).stationary()) return false;
            }
            return index == ships.size();
        }

        public boolean current(WaveMaterialGeometryCache cache) {
            if (maxBounces != FrequencyMaterialConfig.maxReflectionBounces() || !cache.current(world)) return false;
            for (Ship ship : ships) {
                if (ship.source().isRemoved() || !ship.bounds().equals(plotBounds(ship.source())) || !cache.current(ship.geometry())) return false;
            }
            return true;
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
            transmission.begin(world.snapshot(), bounds, ships, signal.frequencyHz());
            try {
                return solve(surfaces, point(transmitter), point(receiver), signal, sourceAmplitude, directAmplitude, directDelay, maxPaths, transmission, arrivals, combine);
            } finally {
                transmission.end();
            }
        }

        private WavePathSolver.Result solve(WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point from, WavePathGeometry.Point to, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths, WavePathSolver.PathTransmission transmission, WavePathSolver.PathArrivalConsumer arrivals, boolean combine) {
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
            return new FrequencyDopplerReception(motionTick, result.amplitude(), result.phaseRadians(), result.power(), arrivals, true);
        }

        @FunctionalInterface
        public interface SpectralArrival {
            void accept(List<WavePathSolver.Bounce> bounces, double frequency, double amplitude, double delay, double phaseOffset);
        }

        @FunctionalInterface
        public interface SpectralComponent {
            void accept(double frequency, double amplitude, double delay, double phaseOffset);
        }

        public void forEachStationarySpectralComponent(WavePathSolver.PreparedSurfaces surfaces, FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal signal, int maxPaths, SpectralComponent consumer) {
            if (supportsStationarySpectralComponents(surfaces, transmitter, receiver)) {
                var from = new WavePathGeometry.Point(transmitter.x(), transmitter.y(), transmitter.z());
                var to = new WavePathGeometry.Point(receiver.x(), receiver.y(), receiver.z());
                com.krimzik.spectra.math.StationaryReflectionCache.Paths cached;
                if (ships.isEmpty()) {
                    cached = world.stationaryPaths(surfaces, from, to, signal.frequencyHz(), signal.amplitude(), maxPaths, maxBounces);
                } else {
                    var local = TRANSMISSION.get();
                    var transmission = local.busy ? new CombinedTransmission() : local;
                    try {
                        cached = world.stationaryShipPaths(stationaryScope, surfaces, from, to, signal.frequencyHz(), signal.amplitude(), maxPaths, maxBounces, () -> {
                            transmission.begin(world.snapshot(), bounds, ships, signal.frequencyHz());
                            return transmission;
                        });
                    } finally {
                        if (transmission.busy) transmission.end();
                    }
                }
                if (cached != null) {
                    cached.forEach(signal.propagationSpeed(), signal.phaseRadians(), (amplitude, delay, phase) -> consumer.accept(signal.frequencyHz(), amplitude, delay, phase));
                    return;
                }
            }
            forEachSpectralComponent(surfaces, transmitter, receiver, signal, maxPaths, ignored -> true, consumer);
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
                            if (component != null) component.accept(frequency, amplitude, delay, phaseOffset);
                            else consumer.accept(List.of(new WavePathSolver.Bounce(index, new WavePathGeometry.Point(x, y, z))), frequency, amplitude, delay, phaseOffset);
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
                            if (component != null) component.accept(shifted, amplitude, delay, phaseOffset);
                            else consumer.accept(bounces, shifted, amplitude, delay, phaseOffset);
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
        return capture(level, cache, bounds, resolver, false);
    }

    public static Capture captureWithMotion(ServerLevel level, WaveMaterialGeometryCache cache, WaveMaterialGeometryCache.Bounds bounds, MinecraftWaveMediumResolver resolver) {
        return capture(level, cache, bounds, resolver, true);
    }

    private static Capture capture(ServerLevel level, WaveMaterialGeometryCache cache, WaveMaterialGeometryCache.Bounds bounds, MinecraftWaveMediumResolver resolver, boolean motion) {
        if (motion && !level.getServer().isSameThread()) throw new IllegalStateException("Reflection motion must be captured on the server thread");
        long motionTick = motion ? level.getGameTime() : -1L;
        var center = new Vec3(((double) bounds.minX() + bounds.maxX() + 1.0) * 0.5, ((double) bounds.minY() + bounds.maxY() + 1.0) * 0.5, ((double) bounds.minZ() + bounds.maxZ() + 1.0) * 0.5);
        double range = Math.max((double) bounds.maxX() - bounds.minX() + 1.0, Math.max((double) bounds.maxY() - bounds.minY() + 1.0, (double) bounds.maxZ() - bounds.minZ() + 1.0)) * 0.5;
        var world = cache.captureReflection(level, bounds, resolver);
        var ships = new ArrayList<Ship>();
        long shipCells = 0;
        for (var source : FrequencySableMaterialAttenuation.waveReceiverCandidates(level, center, range)) {
            var box = source.boundingBox();
            if (box.maxX() < bounds.minX() || box.minX() > (double) bounds.maxX() + 1.0 || box.maxY() < bounds.minY() || box.minY() > (double) bounds.maxY() + 1.0 || box.maxZ() < bounds.minZ() || box.minZ() > (double) bounds.maxZ() + 1.0) continue;
            if (!(source instanceof SubLevel ship) || ship.isRemoved()) return null;
            var pose = new Pose3d(ship.logicalPose());
            if (!validScale(pose)) return null;
            var local = plotBounds(ship);
            shipCells += ((long) local.maxX() - local.minX() + 3) * ((long) local.maxY() - local.minY() + 3) * ((long) local.maxZ() - local.minZ() + 3);
            if (shipCells > MAX_SHIP_CELLS) return null;
            var entry = cache.captureShip(level, local, resolver);
            ships.add(new Ship(ship, pose, local, entry, motion ? captureMotion(level, ship, local) : null));
        }
        return new Capture(world, bounds, ships, motionTick);
    }

    private static WaveMaterialGeometryCache.Bounds plotBounds(SubLevel ship) {
        var bounds = ship.getPlot().getBoundingBox();
        return new WaveMaterialGeometryCache.Bounds(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ());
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
        var worldN = pose.orientation().transform(new Vector3d(n.x() / scale.x(), n.y() / scale.y(), n.z() / scale.z()));
        double width = worldU.length(), height = worldV.length();
        worldU.normalize();
        worldV.normalize();
        worldN.normalize();
        return new TransformedBasis(new WavePathGeometry.Point(worldN.x(), worldN.y(), worldN.z()), new WavePathGeometry.Point(worldU.x(), worldU.y(), worldU.z()), new WavePathGeometry.Point(worldV.x(), worldV.y(), worldV.z()), width, height);
    }

    private static WavePathSolver.Surface transformSurface(WavePathSolver.Surface surface, Pose3dc pose, TransformedBasis basis) {
        return new WavePathSolver.Surface(point(pose.transformPosition(vec(surface.center()))), basis.normal(), basis.u(), basis.v(), surface.halfWidth() * basis.width(), surface.halfHeight() * basis.height(), surface.reflectionCoefficient(), surface.materialInterface());
    }

    private static Vec3 vec(WavePathGeometry.Point p) {
        return new Vec3(p.x(), p.y(), p.z());
    }

    private static final class CombinedTransmission implements WavePathSolver.CoordinateTransmission, FrequencyMaterialAttenuation.MaterialSegmentConsumer {
        private FrequencyMaterialWorldSnapshot world;
        private WaveMaterialGeometryCache.Bounds bounds;
        private List<Ship> ships;
        private FrequencyMaterialRules.FrequencyLossLookup lookup;
        private final MaterialPathOverlay overlay = new MaterialPathOverlay();
        private final SegmentAabbClip.Interval interval = new SegmentAabbClip.Interval();
        private double enter, span, lossDb, meters;
        private boolean replaying;
        private boolean busy;

        private void begin(FrequencyMaterialWorldSnapshot world, WaveMaterialGeometryCache.Bounds bounds, List<Ship> ships, double frequency) {
            this.world = world;
            this.bounds = bounds;
            this.ships = ships;
            this.lookup = FrequencyMaterialRules.frequencyLossLookup(frequency);
            busy = true;
        }

        private void end() {
            world = null;
            bounds = null;
            ships = null;
            lookup = null;
            busy = false;
        }

        private boolean contains(double x, double y, double z) {
            return x >= bounds.minX() && x <= (double) bounds.maxX() + 1.0 && y >= bounds.minY() && y <= (double) bounds.maxY() + 1.0 && z >= bounds.minZ() && z <= (double) bounds.maxZ() + 1.0;
        }

        @Override
        public double factorCoordinates(double fromX, double fromY, double fromZ, double toX, double toY, double toZ, double distance) {
            if (!contains(fromX, fromY, fromZ) || !contains(toX, toY, toZ)) return Double.NaN;
            if (!world.enabled() || Double.compare(fromX, toX) == 0 && Double.compare(fromY, toY) == 0 && Double.compare(fromZ, toZ) == 0) return 1.0;
            try {
                overlay.reset();
                replaying = false;
                if (!Double.isFinite(FrequencyMaterialAttenuation.factorSnapshotWithMaterials(world, fromX, fromY, fromZ, toX, toY, toZ, false, overlay))) return Double.NaN;
                Vec3 start = new Vec3(fromX, fromY, fromZ), end = new Vec3(toX, toY, toZ);
                for (Ship ship : ships) {
                    Vec3 a = ship.pose().transformPositionInverse(start), b = ship.pose().transformPositionInverse(end);
                    var box = ship.bounds();
                    if (a.x == b.x && a.x == (double) box.maxX() + 1.0 || a.y == b.y && a.y == (double) box.maxY() + 1.0 || a.z == b.z && a.z == (double) box.maxZ() + 1.0) continue;
                    if (!SegmentAabbClip.clip(a.x, a.y, a.z, b.x, b.y, b.z, box.minX(), box.minY(), box.minZ(), (double) box.maxX() + 1.0, (double) box.maxY() + 1.0, (double) box.maxZ() + 1.0, interval)) continue;
                    enter = interval.enter();
                    double exit = interval.exit();
                    span = exit - enter;
                    if (!(span > 0.0)) continue;
                    double dx = b.x - a.x, dy = b.y - a.y, dz = b.z - a.z;
                    if (!Double.isFinite(FrequencyMaterialAttenuation.factorSnapshotWithMaterials(ship.geometry().snapshot(), Math.fma(dx, enter, a.x), Math.fma(dy, enter, a.y), Math.fma(dz, enter, a.z), Math.fma(dx, exit, a.x), Math.fma(dy, exit, a.y), Math.fma(dz, exit, a.z), true, this))) return Double.NaN;
                }
                meters = start.distanceTo(end);
                lossDb = 0.0;
                replaying = true;
                return overlay.replayWithLoss(this) ? FrequencyMaterialAttenuation.waveAmplitudeFactor(lossDb) : Double.NaN;
            } catch (IllegalStateException exception) {
                return Double.NaN;
            }
        }

        @Override
        public double reflectedFactor(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to, double firstDistance, double secondDistance) {
            double first = factorCoordinates(from.x(), from.y(), from.z(), x, y, z, firstDistance);
            double second = factorCoordinates(x, y, z, to.x(), to.y(), to.z(), secondDistance);
            if (!(Double.isFinite(first) && first >= 0.0 && first <= 1.0 && Double.isFinite(second) && second >= 0.0 && second <= 1.0)) return Double.NaN;
            return first * second;
        }

        @Override
        public void accept(ResourceLocation material, double from, double to, int axes) {
            throw new IllegalStateException("Missing exact material attenuation");
        }

        @Override
        public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double decibelsPerMeter) {
            if (replaying) {
                double effective = lookup == null ? decibelsPerMeter : lookup.loss(material, decibelsPerMeter);
                lossDb = Math.fma(effective, meters * (to - from), lossDb);
            } else {
                overlay.addSnapshotShip(material, Math.fma(from, span, enter), Math.fma(to, span, enter), decibelsPerMeter);
            }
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
