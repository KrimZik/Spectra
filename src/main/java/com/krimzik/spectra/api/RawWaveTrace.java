package com.krimzik.spectra.api;

import com.krimzik.spectra.api.FrequencyEngine.VisualPath;
import com.krimzik.spectra.api.material.FrequencySableReceptionSnapshot;
import com.krimzik.spectra.api.material.WaveMaterialGeometryCache;
import com.krimzik.spectra.api.material.WaveReceptionReflection;
import com.krimzik.spectra.math.FrequencyMath;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.math.WavePathSolver;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@org.jetbrains.annotations.ApiStatus.Internal
public final class RawWaveTrace implements AutoCloseable {
    private static final ThreadLocal<RawWaveTrace> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<Group> GROUP = new ThreadLocal<>();
    private static final java.util.concurrent.atomic.AtomicInteger ACTIVE = new java.util.concurrent.atomic.AtomicInteger();
    private final FrequencySignal signal;
    private final long tick;
    private final double center, bandwidth, skirt;
    private final RawWaveTrace previous;
    private final ArrayList<VisualPath> paths = new ArrayList<>(8);
    private Arrival pending;
    private ArrayList<Geometry> cacheGeometry;
    private boolean sourceFiltered;
    private double sampleHz;
    private boolean selecting;
    private boolean sampled;
    private boolean enabled = true;
    private int enginePaths = -1;
    private String capture = "not observed";
    private Dependency dependency;

    public record Geometry(List<Vec3> points, int interactions) {
        public Geometry { points = List.copyOf(points); }
    }

    public record Arrival(Geometry geometry, double frequency, double amplitude, double delay, double phase) {}

    public RawWaveTrace(FrequencySignal signal, long tick, double center, double bandwidth, double skirt) {
        this(signal, tick, center, bandwidth, skirt, true);
    }

    private RawWaveTrace(FrequencySignal signal, long tick, double center, double bandwidth, double skirt, boolean bind) {
        this.signal = signal;
        sampleHz = signal.frequencyHz();
        this.tick = tick;
        this.center = center;
        this.bandwidth = bandwidth;
        this.skirt = skirt;
        previous = bind ? CURRENT.get() : null;
        if (bind) {
            CURRENT.set(this);
            ACTIVE.incrementAndGet();
        }
    }

    public static Group group() { return ACTIVE.get() == 0 ? null : GROUP.get(); }

    public static final class Group implements AutoCloseable {
        private final Group previous = GROUP.get();
        private final RawWaveTrace[] lanes;

        public Group(int count) {
            lanes = new RawWaveTrace[count];
            GROUP.set(this);
            ACTIVE.incrementAndGet();
        }

        public void observe(int lane, FrequencySignal signal, long tick, double center, double bandwidth, double skirt) {
            lanes[lane] = new RawWaveTrace(signal, tick, center, bandwidth, skirt, false);
            lanes[lane].sourceFiltered();
        }

        public RawWaveTrace trace(int lane) { return lanes[lane]; }

        public Lane lane(int lane) { return new Lane(lanes[lane]); }

        @Override
        public void close() {
            if (previous == null) GROUP.remove();
            else GROUP.set(previous);
            ACTIVE.decrementAndGet();
        }
    }

    public static final class Lane implements AutoCloseable {
        private final RawWaveTrace previous = CURRENT.get();

        private Lane(RawWaveTrace raw) { if (raw == null) CURRENT.remove(); else CURRENT.set(raw); }

        @Override
        public void close() {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }

    public void clear() {
        paths.clear();
        endSelection();
    }

    public static RawWaveTrace current() {
        var trace = present();
        return trace == null || !trace.enabled ? null : trace;
    }

    public static RawWaveTrace present() { return ACTIVE.get() == 0 ? null : CURRENT.get(); }

    public void sample(double hz) {
        sampleHz = hz;
        enabled = !sampled && hz == signal.frequencyHz();
        if (enabled) sampled = true;
    }

    public static Geometry straight() { return new Geometry(List.of(), 0); }

    public static Geometry geometry(int count, java.util.function.IntToDoubleFunction x, java.util.function.IntToDoubleFunction y, java.util.function.IntToDoubleFunction z, java.util.function.IntPredicate reflection) {
        if (count > VisualPath.MAX_POINTS) return null;
        var points = new ArrayList<Vec3>(count);
        int kinds = 0;
        for (int i = 0; i < count; i++) {
            points.add(new Vec3(x.applyAsDouble(i), y.applyAsDouble(i), z.applyAsDouble(i)));
            kinds |= reflection.test(i) ? VisualPath.REFLECTION : VisualPath.REFRACTION;
        }
        return new Geometry(points, kinds);
    }

    public static Geometry reflection(List<WavePathSolver.Bounce> bounces) {
        var points = new ArrayList<Vec3>(bounces.size());
        for (var bounce : bounces) points.add(vec(bounce.point()));
        return new Geometry(points, VisualPath.REFLECTION);
    }

    public static Vec3 vec(Point p) { return new Vec3(p.x(), p.y(), p.z()); }

    public boolean beginSelection() {
        if (selecting) return false;
        selecting = true;
        pending = null;
        return true;
    }

    public void endSelection() {
        selecting = false;
        pending = null;
    }

    public WavePathSolver.DepthArrivalConsumer observeReflection(WavePathSolver.DepthArrivalConsumer delegate, double hz) {
        return new ReflectionObserver(delegate, hz);
    }

    private final class ReflectionObserver implements WavePathSolver.DepthArrivalConsumer, WavePathSolver.SelectedPathArrivalConsumer {
        private final WavePathSolver.DepthArrivalConsumer delegate;
        private final double hz;

        private ReflectionObserver(WavePathSolver.DepthArrivalConsumer delegate, double hz) {
            this.delegate = delegate;
            this.hz = hz;
        }

        @Override
        public boolean includeDepth(int depth) { return delegate == null || delegate.includeDepth(depth); }

        @Override
        public boolean includeSingle(int index, double x, double y, double z) { return includeDepth(1); }

        @Override
        public boolean include(int index, double x, double y, double z) { return includeDepth(1); }

        @Override
        public void acceptDepth(int depth, double amplitude, double delay, double phase) {
            if (delegate != null) delegate.acceptDepth(depth, amplitude, delay, phase);
        }

        @Override
        public void acceptSingle(int index, double x, double y, double z, double amplitude, double delay, double phase) {
            if (index >= 0) offer(new Geometry(List.of(new Vec3(x, y, z)), VisualPath.REFLECTION), hz, amplitude, delay, phase);
            acceptDepth(index < 0 ? 0 : 1, amplitude, delay, phase);
        }

        @Override
        public void accept(int index, double x, double y, double z, double amplitude, double delay, double phase) {
            acceptSingle(index, x, y, z, amplitude, delay, phase);
        }

        @Override
        public void acceptSelected(int depth, int[] indices, double[] coordinates, int offset, double amplitude, double delay, double phase) {
            var points = new ArrayList<Vec3>(depth);
            for (int i = 0; i < depth; i++) {
                int at = (offset + i) * 3;
                points.add(new Vec3(coordinates[at], coordinates[at + 1], coordinates[at + 2]));
            }
            offer(new Geometry(points, VisualPath.REFLECTION), hz, amplitude, delay, phase);
            acceptDepth(depth, amplitude, delay, phase);
        }
    }

    public void offer(Geometry geometry, double hz, double amplitude, double delay, double phase) {
        if (geometry == null) return;
        if (cacheGeometry != null) cacheGeometry.add(geometry);
        else if (selecting) pending = new Arrival(geometry, hz, amplitude, delay, phase);
        else add(geometry, hz, amplitude, delay, phase, sourceFiltered);
    }

    public Geometry take(double hz, double amplitude, double delay, double phase) {
        var arrival = pending;
        pending = null;
        return arrival != null && arrival.frequency() == hz && arrival.amplitude() == amplitude && arrival.delay() == delay && arrival.phase() == phase ? arrival.geometry() : null;
    }

    public double sampleHz() { return sampleHz; }

    public void sourceFiltered() { sourceFiltered = true; }

    public boolean beginCacheGeometry() {
        if (cacheGeometry != null) return false;
        cacheGeometry = new ArrayList<>(7);
        return true;
    }

    public Geometry[] endCacheGeometry() {
        var result = cacheGeometry.toArray(Geometry[]::new);
        cacheGeometry = null;
        return result;
    }

    public void add(Geometry geometry, double hz, double amplitude, double delay, double phase, boolean filtered) {
        if (geometry == null || tick < 0 || paths.size() >= 8 || geometry.points().size() > VisualPath.MAX_POINTS || geometry.points().isEmpty() != (geometry.interactions() == 0) || !(hz > 0.0 && Double.isFinite(hz) && amplitude > 0.0 && Double.isFinite(amplitude) && delay >= 0.0 && Double.isFinite(delay) && Double.isFinite(phase))) return;
        double gain = filtered ? 1.0 : FrequencySpectralReception.powerFraction(signal, hz, center, bandwidth, skirt);
        if (!(gain > 0.0)) return;
        for (Vec3 point : geometry.points()) if (!Double.isFinite(point.x) || !Double.isFinite(point.y) || !Double.isFinite(point.z)) return;
        if (!Double.isFinite(signal.frequencyHz() * delay)) return;
        double base = FrequencyMath.phaseAtTime(signal.frequencyHz(), 0.0, phase, delay);
        if (!Double.isFinite(base)) return;
        double angle = FrequencyMath.phaseAtTick(signal.frequencyHz(), tick, base);
        if (Double.isFinite(angle)) paths.add(new VisualPath(geometry.points(), amplitude * Math.sqrt(gain), hz, delay, angle, geometry.interactions()));
    }

    public record Dependency(FrequencySableReceptionSnapshot direct, int path, boolean fullDirect, WaveReceptionReflection.Capture reflection, WaveMaterialGeometryCache cache, boolean missingCapture) {
        public boolean mayUseStructure(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return missingCapture || fullDirect || direct.hasRegisteredStructureCapture() || reflection != null && reflection.intersectsWorldRegion(minX, minY, minZ, maxX, maxY, maxZ) || direct.pathIntersectsWorldRegion(path, minX, minY, minZ, maxX, maxY, maxZ);
        }

        public boolean current(Map<Object, Boolean> checked) {
            if (missingCapture) return false;
            if (reflection != null && !checked.computeIfAbsent(reflection, unused -> reflection.current(cache))) return false;
            if (checked.computeIfAbsent(direct, unused -> direct.capturedStateStillCurrent())) return true;
            return !fullDirect && !direct.hasRegisteredStructureCapture() && direct.capturedPathStillCurrent(path);
        }
    }

    public record Snapshot(List<VisualPath> paths, int enginePaths, String capture, Dependency dependency) {
        public Snapshot(List<VisualPath> paths, int enginePaths, String capture) {
            this(paths, enginePaths, capture, null);
        }

        public Snapshot {
            paths = List.copyOf(paths);
        }
    }

    public void enginePaths(int count) { enginePaths = count; }

    public void capture(String value) { capture = value; }

    public void dependency(Dependency value) { dependency = value; }

    public Snapshot snapshot() { return new Snapshot(paths, enginePaths, capture, dependency); }

    public List<VisualPath> paths() { return List.copyOf(paths); }

    @Override
    public void close() {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
        ACTIVE.decrementAndGet();
    }
}
