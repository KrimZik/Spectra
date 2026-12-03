package com.krimzik.spectra.api.material;

import org.jetbrains.annotations.ApiStatus;

import com.krimzik.spectra.api.FrequencySignal;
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
        return WaveReflectionCoverage.select(inputs, level.getMinBuildHeight(), level.getMaxBuildHeight(), bounds -> {
            var chunks = level.getChunkSource();
            if (chunks == null) return false;
            for (int z = bounds.minZ() >> 4; z <= bounds.maxZ() >> 4; z++) {
                for (int x = bounds.minX() >> 4; x <= bounds.maxX() >> 4; x++) {
                    if (chunks.getChunkNow(x, z) == null) return false;
                }
            }
            return true;
        });
    }

    private record LocalPlane(int axis, double offset) {}

    private record Ship(SubLevel source, Pose3d pose, WaveMaterialGeometryCache.Bounds bounds, WaveMaterialGeometryCache.Entry geometry, MotionField motion) {}

    static record MotionField(WavePathGeometry.Point origin, WavePathGeometry.Point velocity, WavePathGeometry.Point alongX, WavePathGeometry.Point alongY, WavePathGeometry.Point alongZ) {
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
        private int[] shipSurfaceEnds;
        private int worldSurfaceCount;

        private Capture(WaveMaterialGeometryCache.Entry world, WaveMaterialGeometryCache.Bounds bounds, List<Ship> ships, long motionTick) {
            this.world = world;
            this.bounds = bounds;
            this.ships = List.copyOf(ships);
            this.motionTick = motionTick;
        }

        public synchronized WavePathSolver.PreparedSurfaces preparedSurfaces() {
            if (preparedOnce) return prepared;
            if (world.completeGeometry()) {
                var base = world.preparedSurfaces();
                worldSurfaceCount = base.surfaceCount();
                if (ships.isEmpty()) {
                    prepared = base;
                } else {
                    var groups = new ArrayList<List<WavePathSolver.Surface>>();
                    boolean complete = true;
                    int nextSurface = worldSurfaceCount;
                    if (motionTick >= 0) shipSurfaceEnds = new int[ships.size()];
                    for (int shipIndex = 0; shipIndex < ships.size(); shipIndex++) {
                        Ship ship = ships.get(shipIndex);
                        if (!ship.geometry().completeGeometry()) {
                            complete = false;
                            break;
                        }
                        var planes = new LinkedHashMap<LocalPlane, List<WavePathSolver.Surface>>();
                        for (var surface : ship.geometry().rawSurfaces()) {
                            var n = surface.normal();
                            var c = surface.center();
                            int axis = n.x() != 0.0 ? 0 : n.y() != 0.0 ? 1 : 2;
                            double offset = axis == 0 ? c.x() : axis == 1 ? c.y() : c.z();
                            planes.computeIfAbsent(new LocalPlane(axis, offset), unused -> new ArrayList<>()).add(transformSurface(surface, ship.pose()));
                        }
                        groups.addAll(planes.values());
                        if (shipSurfaceEnds != null) {
                            for (var group : planes.values()) nextSurface = Math.addExact(nextSurface, group.size());
                            shipSurfaceEnds[shipIndex] = nextSurface;
                        }
                    }
                    if (complete) prepared = WavePathSolver.prepareSurfacesWithCoplanarGroups(base, groups);
                }
            }
            preparedOnce = true;
            return prepared;
        }

        public boolean hasCapturedShips() {
            return !ships.isEmpty();
        }

        public boolean current(WaveMaterialGeometryCache cache) {
            if (!cache.current(world)) return false;
            for (Ship ship : ships) {
                if (ship.source().isRemoved() || !ship.bounds().equals(plotBounds(ship.source())) || !cache.current(ship.geometry())) return false;
            }
            return true;
        }

        public WavePathSolver.Result evaluate(WavePathSolver.PreparedSurfaces surfaces, Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths) {
            return evaluate(surfaces, transmitter, receiver, signal, sourceAmplitude, directAmplitude, directDelay, maxPaths, null);
        }

        private WavePathSolver.Result evaluate(WavePathSolver.PreparedSurfaces surfaces, Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths, WavePathSolver.ArrivalConsumer arrivals) {
            if (ships.isEmpty()) return WaveReceptionReflection.evaluate(world.snapshot(), surfaces, transmitter, receiver, signal, sourceAmplitude, directAmplitude, directDelay, maxPaths, arrivals);
            var cached = TRANSMISSION.get();
            var transmission = cached.busy ? new CombinedTransmission() : cached;
            transmission.begin(world.snapshot(), bounds, ships, signal.frequencyHz());
            try {
                return WavePathSolver.evaluatePreparedWithDirectArrival(point(transmitter), point(receiver), signal.frequencyHz(), signal.propagationSpeed(), sourceAmplitude, signal.phaseRadians(), maxPaths, surfaces, transmission, directAmplitude, directDelay, arrivals);
            } finally {
                transmission.end();
            }
        }

        public FrequencyDopplerReception evaluateDoppler(FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths) {
            if (motionTick < 0) throw new IllegalStateException("Reflection motion was not captured");
            if (signal.bandwidthHz() != 0.0) throw new IllegalArgumentException("Doppler arrivals require a narrowband signal");
            var surfaces = preparedSurfaces();
            if (surfaces == null) throw new IllegalStateException("Incomplete reflection geometry");
            var arrivals = new ArrayList<FrequencyDopplerReception.Component>(maxPaths);
            var result = evaluate(surfaces, new Vec3(transmitter.x(), transmitter.y(), transmitter.z()), new Vec3(receiver.x(), receiver.y(), receiver.z()), signal, sourceAmplitude, directAmplitude, directDelay, maxPaths, (surfaceIndex, x, y, z, amplitude, delay, offset) -> {
                WavePathGeometry.Point bounce = surfaceIndex < 0 ? null : new WavePathGeometry.Point(x, y, z);
                double frequency = bounce == null ? FrequencyDoppler.receivedFrequencyHz(signal.frequencyHz(), signal.propagationSpeed(), transmitter, receiver) : FrequencyDoppler.reflectedFrequencyHz(signal.frequencyHz(), signal.propagationSpeed(), transmitter, reflectorMotion(surfaceIndex, bounce), receiver);
                double phase = FrequencyMath.phaseAtTick(signal.frequencyHz(), motionTick, offset, delay);
                arrivals.add(new FrequencyDopplerReception.Component(frequency, amplitude, delay, phase));
            });
            return new FrequencyDopplerReception(motionTick, result.amplitude(), result.phaseRadians(), result.power(), arrivals, true);
        }

        @FunctionalInterface
        public interface SpectralArrival {
            void accept(double x, double y, double z, double frequency, double amplitude, double delay, double phaseOffset);
        }

        public void forEachSpectralReflection(WavePathSolver.PreparedSurfaces surfaces, FrequencyMotionSnapshot transmitter, FrequencyMotionSnapshot receiver, FrequencySignal signal, int maxPaths, java.util.function.DoublePredicate matches, SpectralArrival consumer) {
            if (motionTick < 0) throw new IllegalStateException("Reflection motion was not captured");
            evaluate(surfaces, new Vec3(transmitter.x(), transmitter.y(), transmitter.z()),
                    new Vec3(receiver.x(), receiver.y(), receiver.z()), signal, signal.amplitude(), 0.0, 0.0, maxPaths,
                    new WavePathSolver.ArrivalConsumer() {
                        private double frequency;

                        @Override
                        public boolean include(int surfaceIndex, double x, double y, double z) {
                            try {
                                frequency = FrequencyDoppler.reflectedFrequencyHz(signal.frequencyHz(), signal.propagationSpeed(), transmitter, reflectorMotion(surfaceIndex, new WavePathGeometry.Point(x, y, z)), receiver);
                            } catch (IllegalArgumentException exception) {
                                return false;
                            }
                            return matches.test(frequency);
                        }

                        @Override
                        public void accept(int surfaceIndex, double x, double y, double z, double amplitude, double delay, double phaseOffset) {
                            if (surfaceIndex >= 0) consumer.accept(x, y, z, frequency, amplitude, delay, phaseOffset);
                        }
                    });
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
        var scale = pose.scale();
        var u = surface.axisU();
        var v = surface.axisV();
        var n = surface.normal();
        var worldU = pose.orientation().transform(new Vector3d(u.x() * scale.x(), u.y() * scale.y(), u.z() * scale.z()));
        var worldV = pose.orientation().transform(new Vector3d(v.x() * scale.x(), v.y() * scale.y(), v.z() * scale.z()));
        var worldN = pose.orientation().transform(new Vector3d(n.x() / scale.x(), n.y() / scale.y(), n.z() / scale.z()));
        double width = worldU.length(), height = worldV.length();
        worldU.normalize();
        worldV.normalize();
        worldN.normalize();
        return new WavePathSolver.Surface(point(pose.transformPosition(vec(surface.center()))), new WavePathGeometry.Point(worldN.x(), worldN.y(), worldN.z()), new WavePathGeometry.Point(worldU.x(), worldU.y(), worldU.z()), new WavePathGeometry.Point(worldV.x(), worldV.y(), worldV.z()), surface.halfWidth() * width, surface.halfHeight() * height, surface.reflectionCoefficient(), surface.materialInterface());
    }

    private static Vec3 vec(WavePathGeometry.Point p) {
        return new Vec3(p.x(), p.y(), p.z());
    }

    private static final class CombinedTransmission implements WavePathSolver.PathTransmission, FrequencyMaterialAttenuation.MaterialSegmentConsumer {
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

        private boolean contains(WavePathGeometry.Point p) {
            return p.x() >= bounds.minX() && p.x() <= (double) bounds.maxX() + 1.0 && p.y() >= bounds.minY() && p.y() <= (double) bounds.maxY() + 1.0 && p.z() >= bounds.minZ() && p.z() <= (double) bounds.maxZ() + 1.0;
        }

        @Override
        public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) {
            if (!contains(from) || !contains(to)) return Double.NaN;
            if (!world.enabled() || from.equals(to)) return 1.0;
            try {
                overlay.reset();
                replaying = false;
                Vec3 start = vec(from), end = vec(to);
                if (!Double.isFinite(FrequencyMaterialAttenuation.factorSnapshotWithMaterials(world, start, end, overlay))) return Double.NaN;
                for (Ship ship : ships) {
                    Vec3 a = ship.pose().transformPositionInverse(start), b = ship.pose().transformPositionInverse(end);
                    var box = ship.bounds();
                    if (a.x == b.x && a.x == (double) box.maxX() + 1.0 || a.y == b.y && a.y == (double) box.maxY() + 1.0 || a.z == b.z && a.z == (double) box.maxZ() + 1.0) continue;
                    if (!SegmentAabbClip.clip(a.x, a.y, a.z, b.x, b.y, b.z, box.minX(), box.minY(), box.minZ(), (double) box.maxX() + 1.0, (double) box.maxY() + 1.0, (double) box.maxZ() + 1.0, interval)) continue;
                    enter = interval.enter();
                    span = interval.exit() - enter;
                    if (!(span > 0.0)) continue;
                    Vec3 localStart = interpolate(a, b, enter), localEnd = interpolate(a, b, interval.exit());
                    if (!Double.isFinite(FrequencyMaterialAttenuation.factorSnapshotRelativeToAirWithMaterials(ship.geometry().snapshot(), localStart, localEnd, this))) return Double.NaN;
                }
                meters = start.distanceTo(end);
                lossDb = 0.0;
                replaying = true;
                return overlay.replayWithLoss(this) ? FrequencyMaterialAttenuation.waveAmplitudeFactor(lossDb) : Double.NaN;
            } catch (IllegalStateException exception) {
                return Double.NaN;
            }
        }

        private static Vec3 interpolate(Vec3 from, Vec3 to, double fraction) {
            return new Vec3(Math.fma(to.x - from.x, fraction, from.x), Math.fma(to.y - from.y, fraction, from.y), Math.fma(to.z - from.z, fraction, from.z));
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
        return evaluate(snapshot, surfaces, transmitter, receiver, signal, sourceAmplitude, directAmplitude, directDelay, maxPaths, null);
    }

    private static WavePathSolver.Result evaluate(FrequencyMaterialWorldSnapshot snapshot, WavePathSolver.PreparedSurfaces surfaces, Vec3 transmitter, Vec3 receiver, FrequencySignal signal, double sourceAmplitude, double directAmplitude, double directDelay, int maxPaths, WavePathSolver.ArrivalConsumer arrivals) {
        var loss = FrequencyMaterialRules.frequencyLossLookup(signal.frequencyHz());
        return WavePathSolver.evaluatePreparedWithDirectArrival(point(transmitter), point(receiver), signal.frequencyHz(), signal.propagationSpeed(), sourceAmplitude, signal.phaseRadians(), maxPaths, surfaces, new WavePathSolver.PathTransmission() {
            @Override
            public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) {
                return FrequencyMaterialAttenuation.waveAmplitudeFactor(FrequencyMaterialAttenuation.snapshotWaveLossDb(snapshot, from.x(), from.y(), from.z(), to.x(), to.y(), to.z(), Double.NaN, loss, false));
            }

            @Override
            public double reflectedFactor(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to, double first, double second) {
                return FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, from.x(), from.y(), from.z(), x, y, z, to.x(), to.y(), to.z(), first, second, loss, false);
            }
         }, directAmplitude, directDelay, arrivals);
    }

    private static WavePathGeometry.Point point(Vec3 p) {
        return new WavePathGeometry.Point(p.x, p.y, p.z);
    }
}