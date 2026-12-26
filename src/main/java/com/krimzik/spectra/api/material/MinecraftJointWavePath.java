package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.RawWaveTrace;

import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.FrequencyMath;
import com.krimzik.spectra.math.FrequencyDoppler;
import com.krimzik.spectra.math.WaveBoundaryMath;
import com.krimzik.spectra.math.WaveCapturedPathTiming;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.MaterialAttenuationMath;
import com.krimzik.spectra.math.WaveInterfaceNormals;
import com.krimzik.spectra.math.WaveMixedPathSolver;
import com.krimzik.spectra.math.WaveMultipathMath;
import com.krimzik.spectra.math.WaveParallelPathSolver;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
import dev.ryanhcode.sable.companion.math.Pose3d;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.ApiStatus;
import org.joml.Vector3d;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

@ApiStatus.Internal
public final class MinecraftJointWavePath implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
    static final class Ship {
        final WaveMaterialGeometry.ShipFrame frame;
        final WaveMaterialGeometryCache.Bounds bounds;
        final WaveMaterialGeometryCache.Entry geometry;
        final WavePathGeometry.Point[] normals;
        final StructureMotionField motion;
        final WaveDependencyBounds worldBounds;

        Ship(Object source, Pose3d pose, WaveMaterialGeometryCache.Bounds bounds, WaveMaterialGeometryCache.Entry geometry) {
            this(source, pose, bounds, geometry, null);
        }

        Ship(Object source, Pose3d pose, WaveMaterialGeometryCache.Bounds bounds, WaveMaterialGeometryCache.Entry geometry, StructureMotionField motion) {
            this.motion = motion;
            frame = new WaveMaterialGeometry.ShipFrame(source, pose);
            this.bounds = bounds;
            this.geometry = geometry;
            worldBounds = dependencyBounds(pose, bounds);
            var scratch = new Vector3d();
            normals = new WavePathGeometry.Point[3];
            for (int i = 0; i < 3; i++) normals[i] = WaveMaterialGeometry.transformedNormal(pose, WaveInterfaceNormals.cardinal(1 << i), scratch);
        }
    }

    static WaveDependencyBounds dependencyBounds(Pose3d pose, WaveMaterialGeometryCache.Bounds bounds) {
        var scale = pose.scale();
        var q = pose.orientation();
        var pivot = pose.rotationPoint();
        var position = pose.position();
        double norm = Math.fma(q.x(), q.x(), Math.fma(q.y(), q.y(), Math.fma(q.z(), q.z(), q.w() * q.w())));
        double normError = Math.abs(norm - 1.0);
        if (scale.x() != 1.0 || scale.y() != 1.0 || scale.z() != 1.0 || !(normError <= 1.0e-6)) return null;
        double magnitude = Math.max(Math.max(Math.abs(pivot.x()), Math.abs(pivot.y())), Math.abs(pivot.z()));
        magnitude = Math.max(magnitude, Math.max(Math.max(Math.abs(position.x()), Math.abs(position.y())), Math.abs(position.z())));
        double dx = Math.max(Math.abs(bounds.minX() - pivot.x()), Math.abs((double) bounds.maxX() + 1.0 - pivot.x()));
        double dy = Math.max(Math.abs(bounds.minY() - pivot.y()), Math.abs((double) bounds.maxY() + 1.0 - pivot.y()));
        double dz = Math.max(Math.abs(bounds.minZ() - pivot.z()), Math.abs((double) bounds.maxZ() + 1.0 - pivot.z()));
        if (!(dx <= 1.0e6 && dy <= 1.0e6 && dz <= 1.0e6 && magnitude <= 1.0e9)) return null;
        double driftMargin = 16.0 * normError * (dx + dy + dz);
        double roundTripTolerance = 0.0001 + driftMargin;
        var box = new WaveDependencyBounds.Builder();
        box.reset();
        var scratch = new Vector3d();
        for (int i = 0; i < 8; i++) {
            double x = (i & 1) == 0 ? bounds.minX() : (double) bounds.maxX() + 1.0;
            double y = (i & 2) == 0 ? bounds.minY() : (double) bounds.maxY() + 1.0;
            double z = (i & 4) == 0 ? bounds.minZ() : (double) bounds.maxZ() + 1.0;
            pose.transformPosition(scratch.set(x, y, z));
            magnitude = Math.max(magnitude, Math.max(Math.max(Math.abs(scratch.x), Math.abs(scratch.y)), Math.abs(scratch.z)));
            box.include(scratch.x, scratch.y, scratch.z);
            pose.transformPositionInverse(scratch);
            if (!(Math.abs(scratch.x - x) <= roundTripTolerance && Math.abs(scratch.y - y) <= roundTripTolerance && Math.abs(scratch.z - z) <= roundTripTolerance)) return null;
        }
        if (!(magnitude <= 1.0e9)) return null;
        return box.freeze(0.001 + driftMargin + 256.0 * Math.ulp(Math.max(1.0, magnitude)));
    }

    static class Geometry {
        final FrequencyMaterialWorldSnapshot snapshot;
        final WaveMaterialGeometryCache.Entry world;
        final WaveMaterialGeometryCache.Bounds bounds;
        final List<Ship> ships;
        final int worldSurfaceCount;
        final int[] shipSurfaceEnds;
        final WavePathSolver.PreparedSurfaces shipPreparedSurfaces;
        final Object shipJointScope;
        private final FrequencyMaterialWorldSnapshot.Section directSection;
        private final FrequencyMaterialSectionSnapshot.Cell directUniform;

        Geometry(FrequencyMaterialWorldSnapshot snapshot, WaveMaterialGeometryCache.Entry world, WaveMaterialGeometryCache.Bounds bounds, List<Ship> ships) {
            this(snapshot, world, bounds, ships, 0, null);
        }

        Geometry(FrequencyMaterialWorldSnapshot snapshot, WaveMaterialGeometryCache.Entry world, WaveMaterialGeometryCache.Bounds bounds, List<Ship> ships, int worldSurfaceCount, int[] shipSurfaceEnds) {
            this(snapshot, world, bounds, ships, worldSurfaceCount, shipSurfaceEnds, null, null);
        }

        Geometry(FrequencyMaterialWorldSnapshot snapshot, WaveMaterialGeometryCache.Entry world, WaveMaterialGeometryCache.Bounds bounds, List<Ship> ships, int worldSurfaceCount, int[] shipSurfaceEnds, WavePathSolver.PreparedSurfaces shipPreparedSurfaces, Object shipJointScope) {
            this.worldSurfaceCount = worldSurfaceCount;
            this.shipSurfaceEnds = shipSurfaceEnds;
            this.shipPreparedSurfaces = shipPreparedSurfaces;
            this.shipJointScope = shipJointScope;
            this.snapshot = snapshot;
            this.world = world;
            this.bounds = bounds;
            this.ships = List.copyOf(ships);
            directSection = this.ships.isEmpty() ? snapshot.sameSection(bounds.minX(), bounds.minY(), bounds.minZ(), Math.nextDown((double) bounds.maxX() + 1.0), Math.nextDown((double) bounds.maxY() + 1.0), Math.nextDown((double) bounds.maxZ() + 1.0)) : null;
            directUniform = snapshot.uniformCell(directSection);
        }

        private boolean containsInterior(Vec3 p) {
            return p.x < (double) bounds.maxX() + 1.0 && p.y < (double) bounds.maxY() + 1.0 && p.z < (double) bounds.maxZ() + 1.0;
        }

        boolean current() {
            if (!snapshot.materialRulesCurrent() || world != null && !world.geometryRevisionCurrent()) return false;
            for (int i = 0; i < ships.size(); i++) if (!ships.get(i).geometry.geometryRevisionCurrent()) return false;
            return true;
        }

        boolean contains(Vec3 p) { return contains(p.x, p.y, p.z); }

        boolean contains(double x, double y, double z) {
            return x >= bounds.minX() && x <= (double) bounds.maxX() + 1.0 && y >= bounds.minY() && y <= (double) bounds.maxY() + 1.0 && z >= bounds.minZ() && z <= (double) bounds.maxZ() + 1.0;
        }

        boolean collect(CapturedMaterialTraversal traversal, double ax, double ay, double az, double bx, double by, double bz, boolean oriented) {
            if (!contains(ax, ay, az) || !contains(bx, by, bz) || !traversal.collectWorld(snapshot, ax, ay, az, bx, by, bz)) return false;
            for (int i = 0; i < ships.size(); i++) {
                Ship ship = ships.get(i);
                if (ship.worldBounds != null && ship.worldBounds.excludesSegment(ax, ay, az, bx, by, bz)) continue;
                if (!traversal.collectClippedShip(ship.geometry.snapshot(), ship.frame.pose(), ship.bounds, ax, ay, az, bx, by, bz, oriented ? ship.frame : null, oriented ? ship.normals : null)) return false;
            }
            return true;
        }

        boolean matches(MinecraftRefractionCandidate candidate, int index, double x, double y, double z) {
            if (candidate.worldFace(index)) {
                if (world != null) return candidate.matchesWorldCrossing(world, x, y, z, index);
                var chain = candidate.chain();
                int axis = chain.enteredAxes(index);
                double direction = chain.cardinalDirection(axis);
                var before = candidate.materialBefore(index);
                var after = candidate.materialAfter(index);
                return direction != 0.0 && WaveMaterialGeometry.matchesMaterialInterface(snapshot, axis, chain.cardinalPlane(index), x, y, z, direction > 0.0 ? before : after, direction > 0.0 ? after : before);
            }
            var frame = candidate.shipFrame(index);
            if (frame == null || world == null) return false;
            Ship found = shipForFrame(frame);
            return found != null && candidate.matchesShipCrossing(world, found.geometry, found.frame.pose(), x, y, z, index);
        }

        Ship shipForFrame(WaveMaterialGeometry.ShipFrame frame) {
            Ship found = null;
            for (int i = 0; i < ships.size(); i++) {
                Ship ship = ships.get(i);
                if (frame.matches(ship.frame.source(), ship.frame.pose())) {
                    if (found != null) return null;
                    found = ship;
                }
            }
            return found;
        }

        Ship reflectionShip(int index) {
            if (index < worldSurfaceCount || shipSurfaceEnds == null) return null;
            for (int i = 0; i < ships.size(); i++) if (index < shipSurfaceEnds[i]) return ships.get(i);
            return null;
        }

    }

    static final class StructureGeometry extends Geometry {
        StructureGeometry(FrequencyMaterialWorldSnapshot snapshot, WaveMaterialGeometryCache.Entry world, WaveMaterialGeometryCache.Bounds bounds, List<Ship> ships, int worldSurfaceCount, int[] shipSurfaceEnds, WavePathSolver.PreparedSurfaces shipPreparedSurfaces, Object shipJointScope) {
            super(snapshot, world, bounds, ships, worldSurfaceCount, shipSurfaceEnds, shipPreparedSurfaces, shipJointScope);
        }

        @Override
        boolean collect(CapturedMaterialTraversal traversal, double ax, double ay, double az, double bx, double by, double bz, boolean oriented) {
            if (!contains(ax, ay, az) || !contains(bx, by, bz) || !traversal.collectWorld(snapshot, ax, ay, az, bx, by, bz)) return false;
            for (int i = 0; i < ships.size(); i++) {
                Ship ship = ships.get(i);
                if (ship.worldBounds != null && ship.worldBounds.excludesSegment(ax, ay, az, bx, by, bz)) continue;
                var coverage = ship.geometry.structureCoverage();
                if (coverage == null) {
                    if (!traversal.collectClippedShip(ship.geometry.snapshot(), ship.frame.pose(), ship.bounds, ax, ay, az, bx, by, bz, oriented ? ship.frame : null, oriented ? ship.normals : null)) return false;
                } else if (!traversal.collectClippedStructure(coverage, ship.frame.pose(), ax, ay, az, bx, by, bz, oriented ? ship.frame : null, oriented ? ship.normals : null)) return false;
            }
            return true;
        }
    }

    public static final class Result {
        private double[] coordinates = new double[0];
        private boolean[] reflections = new boolean[0];
        private int count, collections, provenLegs;
        private boolean preparedGeometryReused, planarTopologyReused;
        private double distance = Double.NaN, delay = Double.NaN, loss = Double.NaN, transmission = Double.NaN, reflection = Double.NaN;
        private double reflectionMagnitude = Double.NaN, reflectionPhase = Double.NaN, receivedFrequency = Double.NaN;
        private double preparedTransmissionRoot = Double.NaN;
        private int totalInternalReflections;

        public boolean valid() { return Double.isFinite(distance); }
        public int crossingCount() { return count; }
        public double x(int index) { return coordinates[Objects.checkIndex(index, count) * 3]; }
        public double y(int index) { return coordinates[Objects.checkIndex(index, count) * 3 + 1]; }
        public double z(int index) { return coordinates[Objects.checkIndex(index, count) * 3 + 2]; }
        public boolean reflection(int index) { return reflections[Objects.checkIndex(index, count)]; }
        public double distance() { return distance; }
        public double delaySeconds() { return delay; }
        public double attenuationDb() { return loss; }
        public double transmittedEnergyFraction() { return transmission; }
        public double reflectionCoefficient() { return reflection; }
        public double reflectionMagnitude() { return reflectionMagnitude; }
        public double reflectionImaginaryCoefficient() { return valid() ? reflectionPhase == 0.0 || reflectionPhase == Math.PI ? 0.0 : reflectionMagnitude * Math.sin(reflectionPhase) : Double.NaN; }
        public double reflectionPhaseRadians() { return reflectionPhase; }
        public double receivedFrequencyHz() { return receivedFrequency; }
        public int totalInternalReflections() { return totalInternalReflections; }
        public int materialCollections() { return collections; }
        public int provenLegs() { return provenLegs; }
        public boolean preparedGeometryReused() { return preparedGeometryReused; }
        public boolean planarTopologyReused() { return planarTopologyReused; }
        public double amplitudeFactor() {
            if (!valid()) return Double.NaN;
            if (loss == 0.0 && transmission == 1.0 && reflectionMagnitude == 1.0) return 1.0;
            return FrequencyMaterialRules.amplitudeFactor(loss) * Math.sqrt(transmission) * reflectionMagnitude;
        }
        public double amplitude(double sourceAmplitude) {
            if (!valid()) return Double.NaN;
            if (loss == 0.0 && transmission == 1.0 && reflectionMagnitude == 1.0) return sourceAmplitude / Math.max(1.0, distance);
            return sourceAmplitude * FrequencyMaterialRules.amplitudeFactor(loss) * (Double.isNaN(preparedTransmissionRoot) ? Math.sqrt(transmission) : preparedTransmissionRoot) * reflectionMagnitude / Math.max(1.0, distance);
        }
        public double phaseOffset(double initialPhase) { return initialPhase + reflectionPhase; }
        public double phaseRadians(double frequency, double initialPhase) { return valid() ? FrequencyMath.phaseAtTime(frequency, 0.0, phaseOffset(initialPhase), delay) : Double.NaN; }

        public double phaseAtTime(double emittedFrequency, double initialPhase, double elapsedSeconds) {
            return valid() && Double.isFinite(receivedFrequency) ? FrequencyMath.phaseAtTime(receivedFrequency, elapsedSeconds, phaseRadians(emittedFrequency, initialPhase), 0.0) : Double.NaN;
        }

        public void addTo(WaveMultipathMath.Accumulator accumulator, double sourceAmplitude, double frequency, double initialPhase) {
            if (!valid()) throw new IllegalStateException("Invalid joint path");
            accumulator.add(amplitude(sourceAmplitude), frequency, delay, phaseOffset(initialPhase));
        }

        public void clear() {
            count = collections = provenLegs = 0;
            preparedGeometryReused = planarTopologyReused = false;
            distance = delay = loss = transmission = reflection = Double.NaN;
            reflectionMagnitude = reflectionPhase = receivedFrequency = preparedTransmissionRoot = Double.NaN;
            totalInternalReflections = 0;
        }

        private void prepare(int count) {
            if (coordinates.length < count * 3) coordinates = new double[count * 3];
            if (reflections.length < count) reflections = new boolean[count];
        }

        private void copyFrom(Result other) {
            prepare(other.count);
            count = other.count;
            System.arraycopy(other.coordinates, 0, coordinates, 0, count * 3);
            System.arraycopy(other.reflections, 0, reflections, 0, count);
            collections = other.collections;
            provenLegs = other.provenLegs;
            preparedGeometryReused = other.preparedGeometryReused;
            planarTopologyReused = other.planarTopologyReused;
            distance = other.distance;
            delay = other.delay;
            loss = other.loss;
            transmission = other.transmission;
            reflection = other.reflection;
            reflectionMagnitude = other.reflectionMagnitude;
            reflectionPhase = other.reflectionPhase;
            receivedFrequency = other.receivedFrequency;
            preparedTransmissionRoot = other.preparedTransmissionRoot;
            totalInternalReflections = other.totalInternalReflections;
        }

        boolean sameGeometry(Result other) {
            if (count != other.count) return false;
            for (int i = 0; i < count; i++) {
                if (reflections[i] != other.reflections[i]) return false;
                int offset = i * 3;
                if (coordinates[offset] != other.coordinates[offset] || coordinates[offset + 1] != other.coordinates[offset + 1] || coordinates[offset + 2] != other.coordinates[offset + 2]) return false;
            }
            return true;
        }

        private boolean finishUniform(double distance, double delay, double loss) {
            if (!(delay >= 0.0 && Double.isFinite(delay) && loss >= 0.0 && Double.isFinite(loss))) return false;
            count = 0;
            provenLegs = 1;
            this.distance = distance;
            this.delay = delay;
            this.loss = loss;
            transmission = reflection = reflectionMagnitude = 1.0;
            reflectionPhase = 0.0;
            return true;
        }

        private boolean finish(int count, double distance, double delay, double loss, double transmission, double reflection) {
            if (!(distance > 0.0 && Double.isFinite(distance) && delay >= 0.0 && Double.isFinite(delay) && loss >= 0.0 && Double.isFinite(loss) && transmission >= 0.0 && transmission <= 1.0 && Double.isFinite(reflection) && Math.abs(reflection) <= 1.0)) return false;
            this.count = count;
            this.distance = distance;
            this.delay = delay;
            this.loss = loss;
            this.transmission = transmission;
            this.reflection = reflection;
            reflectionMagnitude = Math.abs(reflection);
            reflectionPhase = reflection < 0.0 ? Math.PI : 0.0;
            return true;
        }
    }

    enum RejectionStage { OTHER, SEED, PREPARATION, SLAB_BOUND, SOLVER, CROSSING, MATERIAL, FINAL, MOTION, UNFOLDED_ORDER }

    static final class Profile {
        long directNanos, seedNanos, preparationNanos, solverNanos, validationNanos, evaluationNanos;
        long planarPaths, collections, solverCalls, solverLanes, sharedLanes, accumulationNanos;

        final long[] rejectedByStage;
        long candidateAttempts, candidateRejected, candidateNanos, rejectedNanos, skippedAfterRejection, motionNanos, generalMixedIterations, earlySlabRejections, cardinalRunRejections, unfoldedOrderRejections;
        RejectionStage stage = RejectionStage.OTHER;
        String firstFailure, firstMixedSolverFailure;

        Profile() { this(false); }

        Profile(boolean traceRejections) { rejectedByStage = traceRejections ? new long[RejectionStage.values().length] : null; }

        void recordCandidate(boolean success, long started, Vec3 source, Vec3 receiver, List<WavePathSolver.Bounce> bounces) {
            candidateAttempts++;
            long elapsed = System.nanoTime() - started;
            candidateNanos += elapsed;
            if (success) return;
            candidateRejected++;
            rejectedNanos += elapsed;
            rejectedByStage[stage.ordinal()]++;
            if (firstFailure == null) firstFailure = "stage=" + stage + " tx=" + source + " rx=" + receiver + " bounces=" + bounces;
        }

        void reset() {
            candidateAttempts = candidateRejected = candidateNanos = rejectedNanos = skippedAfterRejection = motionNanos = generalMixedIterations = earlySlabRejections = cardinalRunRejections = unfoldedOrderRejections = 0L;
            stage = RejectionStage.OTHER;
            firstFailure = firstMixedSolverFailure = null;
            if (rejectedByStage != null) Arrays.fill(rejectedByStage, 0L);
            directNanos = seedNanos = preparationNanos = solverNanos = validationNanos = evaluationNanos = 0L;
            planarPaths = collections = solverCalls = solverLanes = sharedLanes = accumulationNanos = 0L;
        }

        void solving(int calls, int lanes, boolean shared) {
            solverCalls += calls;
            solverLanes += lanes;
            if (shared) sharedLanes += lanes;
        }
    }

    private Profile profile, receptionDetail;

    private boolean beginReceptionDetail(WavePathSolver.SearchProfile timing) {
        if (timing == null || profile != null || !timing.sampleJointDetail()) return false;
        if (receptionDetail == null) receptionDetail = new Profile();
        receptionDetail.reset();
        profile = receptionDetail;
        return true;
    }

    private void endReceptionDetail(WavePathSolver.SearchProfile timing, long started, long allocatedBefore, int candidates) {
        long nanos = System.nanoTime() - started;
        long allocatedAfter = timing.jointDetailAllocated();
        recordReceptionDetail(timing, nanos, allocatedBefore < 0L || allocatedAfter < allocatedBefore ? -1L : allocatedAfter - allocatedBefore, candidates);
    }

    private void recordReceptionDetail(WavePathSolver.SearchProfile timing, long nanos, long allocated, int candidates) {
        var detail = receptionDetail;
        profile = null;
        timing.recordJointDetail(candidates, nanos, detail.seedNanos, detail.preparationNanos, detail.solverNanos, detail.validationNanos, detail.evaluationNanos, detail.collections, detail.solverCalls, detail.solverLanes, detail.sharedLanes, detail.planarPaths, detail.accumulationNanos, allocated);
    }
    private boolean anglePhysics, angleTransmission;
    private FrequencyMotionSnapshot motionSource, motionReceiver;
    private MaterialWaveAccumulator.MediumPair physicsMedia;
    private WaveBoundaryMath.Reflection reflectionPhysics;
    private Vector3d physicsScratch;
    private double[] motionSpeeds = new double[0], motionVelocities = new double[0];
    private MovingMaterialLoss movingMaterialLoss;
    private final StationaryJointPathCache.SingleLookup singleLookup = new StationaryJointPathCache.SingleLookup();
    private ResourceLocation[] seedEndMaterials = new ResourceLocation[WavePathSolver.MAX_REFLECTION_BOUNCES + 1];
    private int[] solvedFaceIndices = new int[0];
    private MinecraftRefractionCandidate[] candidates = new MinecraftRefractionCandidate[WavePathSolver.MAX_REFLECTION_BOUNCES + 1];
    private int[] planes = new int[WavePathSolver.MAX_REFLECTION_BOUNCES];
    private int[] seedCounts = new int[WavePathSolver.MAX_REFLECTION_BOUNCES + 1];
    private double[] seedStartSpeeds = new double[WavePathSolver.MAX_REFLECTION_BOUNCES + 1], seedEndSpeeds = new double[WavePathSolver.MAX_REFLECTION_BOUNCES + 1];
    private final WaveMixedPathSolver mixed = new WaveMixedPathSolver();
    private MixedJointWorkspace[] mixedJointTopologies;
    private int mixedJointTopologyCount;
    private Pose3d lastMixedPose;
    private final WaveParallelPathSolver parallel = new WaveParallelPathSolver();
    private final WaveParallelPathSolver.Path path = new WaveParallelPathSolver.Path();
    private final MaterialWaveAccumulator accumulation = new MaterialWaveAccumulator();
    private MinecraftCombinedWavePath.PlanarWorkspace planar;
    private PlanarJointWorkspace planarJoint;
    private static final int MOVING_TOPOLOGY_CAPACITY = 16;
    private static final int MAX_CACHED_MIXED_INTERFACES = 32;
    private PlanarJointWorkspace[] movingTopologies;
    private int movingTopologyCount;
    private boolean movingReuseEnabled = true;
    private MovingSpectralScratch movingSpectralScratch;

    private static final class MixedJointWorkspace {
        private int topologyHash;
        private final WaveMixedPathSolver solver = new WaveMixedPathSolver();
        private Pose3d[] anchorPoses = new Pose3d[0];
        private Vec3[] anchors = new Vec3[0];
        private int[] anchorAxes = new int[0];
        private double[] anchorPlanes = new double[0];

        Vec3 shipAnchor(int index, MinecraftRefractionCandidate candidate, int boundary) {
            var frame = candidate.shipFrame(boundary);
            if (frame == null) return null;
            int axis = Math.abs(candidate.shipAxis(boundary));
            double plane = candidate.shipPlane(boundary);
            if ((axis != 1 && axis != 2 && axis != 4) || !Double.isFinite(plane)) return null;
            if (index >= anchors.length) {
                int capacity = Math.max(index + 1, Math.max(4, anchors.length << 1));
                anchorPoses = Arrays.copyOf(anchorPoses, capacity);
                anchors = Arrays.copyOf(anchors, capacity);
                anchorAxes = Arrays.copyOf(anchorAxes, capacity);
                anchorPlanes = Arrays.copyOf(anchorPlanes, capacity);
            }

            var pose = frame.pose();
            if (anchorPoses[index] == pose && anchorAxes[index] == axis && anchorPlanes[index] == plane) return anchors[index];
            var pivot = pose.rotationPoint();
            var anchor = pose.transformPosition(new Vec3(axis == 1 ? plane : pivot.x(), axis == 2 ? plane : pivot.y(), axis == 4 ? plane : pivot.z()));
            if (!Double.isFinite(anchor.x) || !Double.isFinite(anchor.y) || !Double.isFinite(anchor.z)) return null;
            anchorPoses[index] = pose;
            anchorAxes[index] = axis;
            anchorPlanes[index] = plane;
            anchors[index] = anchor;
            return anchor;
        }
    }

    private MixedJointWorkspace mixedJointTopology(Pose3d pose, int turns, int count) {
        if (lastMixedPose != pose) {
            lastMixedPose = pose;
            return null;
        }

        int hash = count;
        for (int i = 0; i <= turns; i++) {
            hash = 31 * hash + seedCounts[i];
            if (i < turns) hash = 31 * hash + planes[i];
            var candidate = candidates[i];
            for (int j = 0; j < seedCounts[i]; j++) {
                var frame = candidate.shipFrame(j);
                if (frame != null) {
                    hash = 31 * hash + System.identityHashCode(frame.source());
                    hash = 31 * hash + candidate.shipAxis(j);
                    hash = 31 * hash + Double.hashCode(candidate.shipPlane(j));
                } else {
                    var chain = candidate.chain();
                    hash = 31 * hash + chain.enteredAxes(j);
                    hash = 31 * hash + Double.hashCode(Math.rint(chain.cardinalPlane(j)));
                }
            }
        }

        if (mixedJointTopologies == null) mixedJointTopologies = new MixedJointWorkspace[MOVING_TOPOLOGY_CAPACITY];
        for (int i = 0; i < mixedJointTopologyCount; i++) {
            var workspace = mixedJointTopologies[i];
            if (workspace.topologyHash != hash) continue;
            if (i > 0) {
                System.arraycopy(mixedJointTopologies, 0, mixedJointTopologies, 1, i);
                mixedJointTopologies[0] = workspace;
            }
            return workspace;
        }

        boolean full = mixedJointTopologyCount == MOVING_TOPOLOGY_CAPACITY;
        var workspace = full ? mixedJointTopologies[mixedJointTopologyCount - 1] : new MixedJointWorkspace();
        workspace.topologyHash = hash;
        if (!full) mixedJointTopologyCount++;
        System.arraycopy(mixedJointTopologies, 0, mixedJointTopologies, 1, mixedJointTopologyCount - 1);
        mixedJointTopologies[0] = workspace;
        return workspace;
    }

    private static final class MovingSpectralScratch {
        private static final int CAPACITY = 16;
        private final Result[] results = new Result[CAPACITY];
        private final List<?>[] seeds = new List<?>[CAPACITY];
        private final Result[] selected = new Result[7];
        private Result probe = new Result();
        private int cursor;
        private boolean inUse;

        void remember(List<WavePathSolver.Bounce> bounces) {
            var previous = results[cursor];
            results[cursor] = probe;
            seeds[cursor] = bounces;
            probe = previous == null ? new Result() : previous;
            cursor = (cursor + 1) & (CAPACITY - 1);
        }

        Result selected(int index) {
            var result = selected[index];
            if (result == null) selected[index] = result = new Result();
            return result;
        }

        boolean restore(List<WavePathSolver.Bounce> bounces, Result result) {
            for (int i = 0; i < CAPACITY; i++) {
                if (!bounces.equals(seeds[i])) continue;
                result.copyFrom(results[i]);
                return true;
            }
            return false;
        }

        void clear() {
            Arrays.fill(seeds, null);
            cursor = 0;
            inUse = false;
        }
    }

    void useMovingReuse(boolean enabled) { movingReuseEnabled = enabled; }

    private boolean movingReuseAllowed(Geometry geometry, WavePathSolver.PreparedSurfaces surfaces) {
        if (!movingReuseEnabled || !geometry.ships.isEmpty() || FrequencyMaterialAttenuation.profilingSnapshotPath()) return false;
        if (geometry.world == null) return true;
        var cache = jointCache(geometry, surfaces);
        return cache != null && cache.enabled();
    }

    private static boolean moving(FrequencyMotionSnapshot motion) {
        return motion != null && (motion.vx() != 0.0 || motion.vy() != 0.0 || motion.vz() != 0.0);
    }

    private PlanarJointWorkspace movingTopology(PlanarJointWorkspace inspected, Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, double frequency, double speed, boolean transmission) {
        if (movingTopologies == null) movingTopologies = new PlanarJointWorkspace[MOVING_TOPOLOGY_CAPACITY];
        var statistics = jointCache(geometry, surfaces);
        int hash = inspected.topologyHash();
        for (int i = 0; i < movingTopologyCount; i++) {
            var candidate = movingTopologies[i];
            if (candidate.cachedTopologyHash != hash || !candidate.samePreparation(inspected) || !inspected.sameTopology(candidate.reflections, candidate.firstRuns, candidate.lastRuns, candidate.reflectionPlanes, candidate.references)) continue;
            if (!candidate.begin(geometry, resolver, source, frequency, speed, transmission, inspected.layers)) return null;
            if (!candidate.configured) return null;
            System.arraycopy(movingTopologies, 0, movingTopologies, 1, i);
            movingTopologies[0] = candidate;
            candidate.reused = candidate.mathReused = true;
            if (statistics != null) statistics.recordTopology(true, false);
            return candidate;
        }

        boolean eviction = movingTopologyCount == MOVING_TOPOLOGY_CAPACITY;
        var candidate = eviction ? movingTopologies[movingTopologyCount - 1] : new PlanarJointWorkspace(new WaveMixedPathSolver());
        candidate.configured = false;
        if (!candidate.begin(geometry, resolver, source, frequency, speed, transmission, inspected.layers)) return null;
        candidate.copyInspected(inspected);
        candidate.configure(surfaces);
        candidate.cachedTopologyHash = hash;
        if (!eviction) movingTopologyCount++;
        System.arraycopy(movingTopologies, 0, movingTopologies, 1, movingTopologyCount - 1);
        movingTopologies[0] = candidate;
        if (statistics != null) statistics.recordTopology(false, eviction);
        return candidate;
    }
    private boolean referenceEvaluation;
    private MinecraftRefractedWavePath.Result planarResult;
    private WavePathSolver.Surface[] solvedSurfaces = new WavePathSolver.Surface[0];
    private FrequencyMaterialSectionSnapshot.Cell localUniform;
    private FrequencyMaterialSectionSnapshot.LayerRuns localLayers;
    private int sectionX, sectionY, sectionZ;
    private FrequencyMaterialRules.FrequencyLossLookup lossLookup;
    private int[] candidateLegs = new int[0], boundaryIndices = new int[0];
    private double[] segmentSpeeds = new double[0];
    private ResourceLocation[] before = new ResourceLocation[0], after = new ResourceLocation[0];
    private ResourceLocation first, last;
    private FrequencyMaterialRules.RefractionSpeeds speeds;
    private double referenceSpeed, expectedSpeed, endFraction;
    private boolean validLeg, checkingSpeed, busy, slabProvenRejected;

    public static final int RECEPTION_BATCH_SIZE = 16;
    private ReceptionBatchWorkspace receptionBatch;
    private ReceptionSeed complexSeed;
    private ScalarReceptionConsumer scalarReception;
    private WaveMultipathMath.Accumulator arrivals;
    private Result[] accepted;
    private int acceptedCount;
    private boolean combining, rejectedCandidate;
    private static final WavePathSolver.CoordinateTransmission SEED_TRANSMISSION = (ax, ay, az, bx, by, bz, distance) -> 1.0;
    static final java.util.function.DoublePredicate ALL_FREQUENCIES = ignored -> true;
    private StationarySpectralConsumer stationarySpectral;

    WavePathSolver.Result evaluateCandidates(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, double sourceAmplitude, double phase, boolean boundaryTransmission, int maxPaths, int maxBounces) {
        return evaluateCandidates(geometry, resolver, surfaces, source, receiver, frequency, referenceSpeed, sourceAmplitude, phase, boundaryTransmission, maxPaths, maxBounces, Double.NaN, 0.0, null, null);
    }

    WavePathSolver.Result evaluateCandidatesWithDirect(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, double sourceAmplitude, double phase, boolean boundaryTransmission, int maxPaths, int maxBounces, double directAmplitude, double directDelay) {
        if (!(Double.isFinite(directAmplitude) && directAmplitude >= 0.0 && Double.isFinite(directDelay) && directDelay >= 0.0 && Double.isFinite(frequency * directDelay))) return null;
        var cache = jointCache(geometry, surfaces);
        return evaluateCandidates(geometry, resolver, surfaces, source, receiver, frequency, referenceSpeed, sourceAmplitude, phase, boundaryTransmission, maxPaths, maxBounces, directAmplitude, directDelay, cache, cache == null ? null : jointScope(geometry));
    }

    static StationaryJointPathCache jointCache(Geometry geometry, WavePathSolver.PreparedSurfaces surfaces) {
        if (geometry.world == null || geometry.snapshot != geometry.world.snapshot() || FrequencyMaterialAttenuation.profilingSnapshotPath()) return null;
        if (geometry.ships.isEmpty()) return geometry.world.jointPaths(surfaces, geometry.bounds);
        return geometry.shipJointScope == null ? null : movingShipCache(geometry, surfaces);
    }

    private static StationaryJointPathCache movingShipCache(Geometry geometry, WavePathSolver.PreparedSurfaces surfaces) {
        return geometry.world != null && geometry.snapshot == geometry.world.snapshot() && !geometry.ships.isEmpty() && surfaces != null && surfaces == geometry.shipPreparedSurfaces && geometry.shipSurfaceEnds != null && geometry.current() && !FrequencyMaterialAttenuation.profilingSnapshotPath() ? geometry.world.jointShipPaths(geometry.bounds) : null;
    }

    static Object jointScope(Geometry geometry) {
        return geometry.ships.isEmpty() ? geometry.world.jointPathScope() : geometry.shipJointScope;
    }

    WavePathSolver.Result evaluateCandidates(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, double sourceAmplitude, double phase, boolean boundaryTransmission, int maxPaths, int maxBounces, double directAmplitude, double directDelay, StationaryJointPathCache cache, Object scope) {
        if (busy || combining) throw new IllegalStateException("Joint path workspace is already in use");
        if (!(Double.isFinite(sourceAmplitude) && sourceAmplitude >= 0.0 && Double.isFinite(phase) && frequency > 0.0 && Double.isFinite(frequency) && referenceSpeed > 0.0 && Double.isFinite(referenceSpeed)) || maxPaths < 1 || maxPaths > 8 || maxBounces < 1 || maxBounces > WavePathSolver.MAX_REFLECTION_BOUNCES) throw new IllegalArgumentException("Invalid joint path parameters");
        if (!geometry.current() || !geometry.contains(source) || !geometry.contains(receiver)) return null;
        if (!Double.isNaN(directAmplitude) && !validDirect(frequency, directAmplitude, directDelay)) return null;
        if (sourceAmplitude == 0.0) return new WavePathSolver.Result(0.0, 0.0, 0.0, 0);
        var receptionTiming = WavePathSolver.currentSearchProfile();
        long receptionAllocated = receptionTiming == null ? -1L : receptionTiming.beginJointReceptionAllocation();
        if (arrivals == null) arrivals = new WaveMultipathMath.Accumulator();
        if (accepted == null) accepted = new Result[8];
        boolean reuseDirect = !Double.isNaN(directAmplitude);
        acceptedCount = 0;
        rejectedCandidate = false;
        arrivals.reset();
        var cached = cache == null || !reuseDirect ? null : cache.lookupSingle(singleLookup, scope, source, receiver, frequency, referenceSpeed, sourceAmplitude, boundaryTransmission, maxPaths, maxBounces, StationaryJointPathCache.Route.SCALAR);
        var key = singleLookup.takeMissedKey();
        if (cached != null) {
            arrivals.add(directAmplitude, frequency, directDelay, phase);
            cached[0].addTo(arrivals, frequency, phase);
            if (receptionAllocated >= 0L) receptionTiming.endJointReceptionAllocation(receptionAllocated, 1);
            return geometry.current() ? WavePathSolver.finishReception(arrivals) : null;
        }
        combining = true;
        try {
            if (reuseDirect) arrivals.add(directAmplitude, frequency, directDelay, phase);
            else acceptCandidate(geometry, resolver, surfaces, source, receiver, null, frequency, referenceSpeed, sourceAmplitude, phase, boundaryTransmission);
            if (maxPaths > 1 && surfaces != null && surfaces.surfaceCount() > 0) {
                if (scalarReception == null) scalarReception = new ScalarReceptionConsumer();
                scalarReception.begin(geometry, resolver, surfaces, source, receiver, frequency, referenceSpeed, sourceAmplitude, phase, boundaryTransmission, maxBounces > 1, receptionTiming);
                try {
                    visitReflectionSeeds(surfaces, source, receiver, frequency, referenceSpeed, sourceAmplitude, phase, maxPaths, maxBounces, scalarReception);
                } finally {
                    scalarReception.clear();
                }
            }

            if (!geometry.current() || reuseDirect && rejectedCandidate) return null;
            var raw = RawWaveTrace.current();
            if (raw != null && reuseDirect) for (int i = 0; i < acceptedCount; i++) {
                var path = accepted[i];
                raw.offer(RawWaveTrace.geometry(path.crossingCount(), path::x, path::y, path::z, path::reflection), frequency, path.amplitude(sourceAmplitude), path.delaySeconds(), path.phaseOffset(phase));
            }
            if (key != null) {
                double[] values = new double[acceptedCount * 3];
                for (int i = 0; i < acceptedCount; i++) recordArrival(values, i, accepted[i], sourceAmplitude);
                cache.put(key, new StationaryJointPathCache.Paths[]{StationaryJointPathCache.Paths.of(values, acceptedCount, rawGeometry(accepted, acceptedCount))});
            }
            return WavePathSolver.finishReception(arrivals);
        } finally {
            combining = false;
            for (int i = 0; i < acceptedCount; i++) accepted[i].clear();
            acceptedCount = 0;
            if (receptionAllocated >= 0L) receptionTiming.endJointReceptionAllocation(receptionAllocated, 1);
        }
    }

    boolean visitSpectralCandidates(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, double sourceAmplitude, double phase, int maxPaths, int maxBounces, FrequencyMotionSnapshot transmitterMotion, FrequencyMotionSnapshot receiverMotion, boolean moving, java.util.function.DoublePredicate matches, WaveReceptionReflection.Capture.SpectralComponent consumer) {
        return visitSpectralCandidates(geometry, resolver, surfaces, source, receiver, frequency, referenceSpeed, sourceAmplitude, phase, maxPaths, maxBounces, transmitterMotion, receiverMotion, moving, matches, consumer, null);
    }

    boolean visitProfiledSpectralCandidates(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, double sourceAmplitude, double phase, int maxPaths, int maxBounces, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, boolean moving, Profile trace) {
        if (busy || profile != null || trace.rejectedByStage == null) throw new IllegalStateException("Joint rejection profile is unavailable");
        profile = trace;
        try {
            return visitSpectralCandidates(geometry, resolver, surfaces, source, receiver, frequency, referenceSpeed, sourceAmplitude, phase, maxPaths, maxBounces, tx, rx, moving, ALL_FREQUENCIES, (hz, amplitude, delay, offset) -> {});
        } finally {
            profile = null;
        }
    }

    boolean visitStationaryBandCandidates(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, double sourceAmplitude, double phase, int maxPaths, int maxBounces, java.util.function.Consumer<Result> consumer) {
        return visitSpectralCandidates(geometry, resolver, surfaces, source, receiver, frequency, referenceSpeed, sourceAmplitude, phase, maxPaths, maxBounces, null, null, false, ignored -> true, null, consumer);
    }

    boolean visitPhysicalSpectralCandidates(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, double sourceAmplitude, double phase, int maxPaths, int maxBounces, FrequencyMotionSnapshot transmitterMotion, FrequencyMotionSnapshot receiverMotion, boolean moving, java.util.function.DoublePredicate matches, java.util.function.Consumer<Result> consumer) {
        return visitSpectralCandidates(geometry, resolver, surfaces, source, receiver, frequency, referenceSpeed, sourceAmplitude, phase, maxPaths, maxBounces, transmitterMotion, receiverMotion, moving, matches, null, consumer);
    }

    private boolean visitSpectralCandidates(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, double sourceAmplitude, double phase, int maxPaths, int maxBounces, FrequencyMotionSnapshot transmitterMotion, FrequencyMotionSnapshot receiverMotion, boolean moving, java.util.function.DoublePredicate matches, WaveReceptionReflection.Capture.SpectralComponent consumer, java.util.function.Consumer<Result> physical) {
        if (busy || combining || anglePhysics) throw new IllegalStateException("Joint path workspace is already in use");
        if (!geometry.current() || !geometry.contains(source) || !geometry.contains(receiver)) return false;
        if (maxPaths < 2 || maxPaths > 8 || maxBounces < 1 || maxBounces > WavePathSolver.MAX_REFLECTION_BOUNCES) return false;
        var cache = profile == null && !moving && physical == null && !FrequencyMaterialRules.collectingMovingBand() && (transmitterMotion != null && receiverMotion != null || transmitterMotion == null && receiverMotion == null && matches == ALL_FREQUENCIES) ? jointCache(geometry, surfaces) : null;
        var cached = cache == null || !matches.test(frequency) ? null : cache.lookupSingle(singleLookup, jointScope(geometry), source, receiver, frequency, referenceSpeed, sourceAmplitude, true, maxPaths, maxBounces, StationaryJointPathCache.Route.SPECTRAL);
        var key = singleLookup.takeMissedKey();
        if (cached != null) {
            if (!geometry.current() || StationaryJointPathCache.slabRejected(cached)) return false;
            cached[0].visit(frequency, phase, consumer);
            return true;
        }
        if (!moving && physical == null && profile == null && matches == ALL_FREQUENCIES) {
            if (stationarySpectral == null) stationarySpectral = new StationarySpectralConsumer();
            var selected = stationarySpectral.inUse ? new StationarySpectralConsumer() : stationarySpectral;
            selected.begin(geometry, resolver, surfaces, source, receiver, frequency, referenceSpeed, maxPaths - 1);
            try {
                visitReflectionSeeds(surfaces, source, receiver, frequency, referenceSpeed, sourceAmplitude, phase, maxPaths, maxBounces, selected);
                if (!geometry.current()) return false;
                if (selected.rejected) {
                    if (key != null && selected.slabRejected) cache.putSlabRejection(key);
                    return false;
                }
                if (key != null) {
                    double[] values = new double[selected.count * 3];
                    for (int i = 0; i < selected.count; i++) recordArrival(values, i, selected.results[i], sourceAmplitude);
                    cache.put(key, new StationaryJointPathCache.Paths[]{StationaryJointPathCache.Paths.of(values, selected.count, rawGeometry(selected.results, selected.count))});
                }
                for (int i = 0; i < selected.count; i++) {
                    var result = selected.results[i];
                    var raw = RawWaveTrace.current();
                    if (raw != null) raw.offer(RawWaveTrace.geometry(result.crossingCount(), result::x, result::y, result::z, result::reflection), frequency, result.amplitude(sourceAmplitude), result.delaySeconds(), result.phaseOffset(phase));
                    consumer.accept(frequency, result.amplitude(sourceAmplitude), result.delaySeconds(), result.phaseOffset(phase));
                }
                return true;
            } finally {
                selected.clear();
            }
        }

        var movingStatistics = moving && movingReuseEnabled ? geometry.ships.isEmpty() ? jointCache(geometry, surfaces) : movingShipCache(geometry, surfaces) : null;
        boolean reuseMoving = moving && movingReuseEnabled && !FrequencyMaterialAttenuation.profilingSnapshotPath() && (movingStatistics == null || movingStatistics.enabled());
        if (reuseMoving && movingSpectralScratch == null) movingSpectralScratch = new MovingSpectralScratch();
        var scratch = reuseMoving && !movingSpectralScratch.inUse ? movingSpectralScratch : null;
        if (scratch != null) scratch.inUse = true;
        class Selected implements WavePathSolver.AbortablePathArrivalConsumer {
            final Result[] results = scratch != null && physical == null ? scratch.selected : new Result[maxPaths - 1];
            final int limit = maxPaths - 1;
            int count;
            boolean rejected, slabRejected;

            private boolean solve(List<WavePathSolver.Bounce> bounces, Result result) {
                var trace = profile;
                boolean traced = trace != null && trace.rejectedByStage != null;
                long started = traced ? System.nanoTime() : 0L;
                if (traced) trace.stage = RejectionStage.OTHER;
                slabProvenRejected = false;
                boolean success = moving ? evaluatePhysics(geometry, resolver, surfaces, source, receiver, bounces, frequency, referenceSpeed, true, transmitterMotion, receiverMotion, result) : evaluate(geometry, resolver, surfaces, source, receiver, bounces, frequency, referenceSpeed, true, result);
                if (!success && !moving) slabRejected = slabProvenRejected;
                if (traced) trace.recordCandidate(success, started, source, receiver, bounces);
                return success;
            }

            private final Result probe = scratch == null ? new Result() : null;

            private boolean restore(List<WavePathSolver.Bounce> bounces, Result result) {
                if (scratch == null || !scratch.restore(bounces, result)) return false;
                if (movingStatistics != null) movingStatistics.recordSpectralReuse(!geometry.ships.isEmpty());
                return true;
            }

            @Override
            public boolean abortSearch() { return rejected && !FrequencyMaterialRules.collectingMovingBand(); }

            @Override
            public boolean include(List<WavePathSolver.Bounce> bounces) {
                if (rejected && !FrequencyMaterialRules.collectingMovingBand()) {
                    if (profile != null) profile.skippedAfterRejection++;
                    return false;
                }
                if (bounces.isEmpty()) return false;
                if (!moving) return matches.test(frequency);
                Result current = scratch == null ? probe : scratch.probe;
                if (!solve(bounces, current)) {
                    rejected = true;
                    return false;
                }

                boolean matched = matches.test(current.receivedFrequencyHz());
                if (matched && scratch != null) scratch.remember(bounces);
                return matched;
            }

            @Override
            public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double offset) {
                if (bounces.isEmpty() || rejected || count == limit) return;
                var result = scratch != null && physical == null ? scratch.selected(count) : new Result();
                if (!restore(bounces, result) && !solve(bounces, result)) {
                    rejected = true;
                    return;
                }

                for (int i = 0; i < count; i++) if (result.sameGeometry(results[i])) return;
                results[count++] = result;
            }
        }

        var selected = new Selected();
        try {
            visitReflectionSeeds(surfaces, source, receiver, frequency, referenceSpeed, sourceAmplitude, phase, maxPaths, maxBounces, selected);
            if (!geometry.current()) return false;
            if (selected.rejected) {
                if (key != null && selected.slabRejected) cache.putSlabRejection(key);
                return false;
            }
            if (key != null) {
                double[] values = new double[selected.count * 3];
                for (int i = 0; i < selected.count; i++) recordArrival(values, i, selected.results[i], sourceAmplitude);
                cache.put(key, new StationaryJointPathCache.Paths[]{StationaryJointPathCache.Paths.of(values, selected.count, rawGeometry(selected.results, selected.count))});
            }
            for (int i = 0; i < selected.count; i++) {
                var result = selected.results[i];
                double shifted = moving ? result.receivedFrequencyHz() : frequency;
                if (matches.test(shifted)) {
                    if (physical != null) physical.accept(result);
                    else {
                        var raw = RawWaveTrace.current();
                        if (raw != null) raw.offer(RawWaveTrace.geometry(result.crossingCount(), result::x, result::y, result::z, result::reflection), shifted, result.amplitude(sourceAmplitude), result.delaySeconds(), result.phaseOffset(phase));
                        consumer.accept(shifted, result.amplitude(sourceAmplitude), result.delaySeconds(), result.phaseOffset(phase));
                    }
                }
            }
            return true;
        } finally {
            if (scratch != null) scratch.clear();
        }
    }

    private static RawWaveTrace.Geometry[] rawGeometry(Result[] paths, int count) {
        if (RawWaveTrace.current() == null) return null;
        var geometry = new RawWaveTrace.Geometry[count];
        for (int i = 0; i < count; i++) {
            var path = paths[i];
            geometry[i] = RawWaveTrace.geometry(path.crossingCount(), path::x, path::y, path::z, path::reflection);
        }
        return geometry;
    }

    private static void visitReflectionSeeds(WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, double sourceAmplitude, double phase, int maxPaths, int maxBounces, WavePathSolver.PathArrivalConsumer consumer) {
        var from = new WavePathGeometry.Point(source.x, source.y, source.z);
        var to = new WavePathGeometry.Point(receiver.x, receiver.y, receiver.z);
        WavePathSolver.visitPreparedWithBounces(from, to, frequency, referenceSpeed, sourceAmplitude, phase, maxPaths, maxBounces, surfaces, SEED_TRANSMISSION, 0.0, 0.0, consumer);
    }

    private static final class ReceptionSeed {
        final int[] indices;
        final double[] points;
        InteractionSeed[] interactions;
        int depth;
        boolean selected, inspectionRejected;

        ReceptionSeed() { this(WavePathSolver.MAX_REFLECTION_BOUNCES); }

        ReceptionSeed(int capacity) {
            indices = new int[capacity];
            points = new double[capacity * 3];
        }

        InteractionSeed edge(int index) {
            if (interactions == null) return null;
            var interaction = interactions[index];
            return interaction.edge() == null ? null : interaction;
        }

        void load(List<WavePathSolver.Bounce> bounces) {
            depth = bounces.size();
            selected = false;
            inspectionRejected = false;
            for (int i = 0; i < depth; i++) {
                var bounce = bounces.get(i);
                indices[i] = bounce.surfaceIndex();
                var point = bounce.point();
                int offset = i * 3;
                points[offset] = point.x(); points[offset + 1] = point.y(); points[offset + 2] = point.z();
            }
        }

        void load(int depth, int[] indices, double[] points, int offset, boolean selected) {
            this.depth = depth;
            this.selected = selected;
            inspectionRejected = false;
            System.arraycopy(indices, offset, this.indices, 0, depth);
            System.arraycopy(points, offset * 3, this.points, 0, depth * 3);
        }

        void loadSingle(int index, double x, double y, double z) {
            depth = 1;
            selected = false;
            inspectionRejected = false;
            indices[0] = index;
            points[0] = x; points[1] = y; points[2] = z;
        }

        double x(int i) { return points[i * 3]; }
        double y(int i) { return points[i * 3 + 1]; }
        double z(int i) { return points[i * 3 + 2]; }

        int plane(WavePathSolver.PreparedSurfaces surfaces, int i) {
            return surfaces.jointPlaneIndex(indices[i], x(i), y(i), z(i), false);
        }
    }

    private final class StationarySpectralConsumer implements WavePathSolver.SelectedPathArrivalConsumer {
        private final ReceptionSeed seed = new ReceptionSeed();
        private final Result[] results = new Result[7];
        private Geometry geometry;
        private MinecraftWaveMediumResolver resolver;
        private WavePathSolver.PreparedSurfaces surfaces;
        private Vec3 source, receiver;
        private double frequency, referenceSpeed;
        private int count, limit;
        private boolean rejected, inUse, slabRejected;

        void begin(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, int limit) {
            this.geometry = geometry;
            this.resolver = resolver;
            this.surfaces = surfaces;
            this.source = source;
            this.receiver = receiver;
            this.frequency = frequency;
            this.referenceSpeed = referenceSpeed;
            this.limit = limit;
            count = 0;
            rejected = slabRejected = false;
            inUse = true;
        }

        @Override
        public void acceptSelected(int depth, int[] indices, double[] points, int offset, double amplitude, double delay, double phase) {
            if (depth == 0 || rejected || count == limit) return;
            seed.load(depth, indices, points, offset, false);
            acceptSeed();
        }

        @Override
        public void acceptSingle(int index, double x, double y, double z, double amplitude, double delay, double phase) {
            if (index < 0 || rejected || count == limit) return;
            seed.loadSingle(index, x, y, z);
            acceptSeed();
        }

        @Override
        public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {
            if (bounces.isEmpty() || rejected || count == limit) return;
            seed.load(bounces);
            acceptSeed();
        }

        private void acceptSeed() {
            var result = results[count];
            if (result == null) results[count] = result = new Result();
            result.clear();
            if (!geometry.current() || !geometry.contains(source) || !geometry.contains(receiver)) {
                rejected = true;
                return;
            }
            if (!evaluateComplex(geometry, resolver, surfaces, source, receiver, seed, frequency, referenceSpeed, true, result, false)) {
                rejected = true;
                slabRejected = slabProvenRejected;
                return;
            }

            for (int i = 0; i < count; i++) if (result.sameGeometry(results[i])) return;
            count++;
        }

        void clear() {
            geometry = null;
            resolver = null;
            surfaces = null;
            source = receiver = null;
            inUse = false;
        }
    }

    private final class ScalarReceptionConsumer implements WavePathSolver.SelectedPathArrivalConsumer {
        private final ReceptionSeed seed = new ReceptionSeed();
        private Geometry geometry;
        private MinecraftWaveMediumResolver resolver;
        private WavePathSolver.PreparedSurfaces surfaces;
        private Vec3 source, receiver;
        private double frequency, referenceSpeed, sourceAmplitude, phase;
        private boolean boundaryTransmission, insideCombine;
        private WavePathSolver.SearchProfile timing;

        void begin(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, double sourceAmplitude, double phase, boolean boundaryTransmission, boolean insideCombine, WavePathSolver.SearchProfile timing) {
            this.geometry = geometry;
            this.resolver = resolver;
            this.surfaces = surfaces;
            this.source = source;
            this.receiver = receiver;
            this.frequency = frequency;
            this.referenceSpeed = referenceSpeed;
            this.sourceAmplitude = sourceAmplitude;
            this.phase = phase;
            this.boundaryTransmission = boundaryTransmission;
            this.insideCombine = insideCombine;
            this.timing = timing;
        }

        @Override
        public void acceptSelected(int depth, int[] indices, double[] points, int offset, double amplitude, double delay, double phase) {
            if (depth == 0) return;
            seed.load(depth, indices, points, offset, true);
            acceptSeed();
        }

        @Override
        public void acceptSingle(int index, double x, double y, double z, double amplitude, double delay, double phase) {
            if (index < 0) return;
            seed.loadSingle(index, x, y, z);
            acceptSeed();
        }

        @Override
        public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {
            if (bounces.isEmpty()) return;
            seed.load(bounces);
            acceptSeed();
        }

        private void acceptSeed() {
            long started = timing == null ? 0L : System.nanoTime();
            boolean detail = beginReceptionDetail(timing);
            long allocated = detail ? timing.jointDetailAllocated() : -1L;
            long detailStarted = detail ? System.nanoTime() : 0L;
            try {
                acceptCandidate(geometry, resolver, surfaces, source, receiver, seed, frequency, referenceSpeed, sourceAmplitude, phase, boundaryTransmission);
            } finally {
                if (detail) endReceptionDetail(timing, detailStarted, allocated, 1);
            }
            if (timing != null) {
                timing.recordJointScalarCandidate();
                timing.recordJointPhysicalNanos(System.nanoTime() - started, insideCombine);
            }
        }

        void clear() {
            geometry = null;
            resolver = null;
            surfaces = null;
            source = receiver = null;
            timing = null;
        }
    }

    private final class ReceptionBatchWorkspace implements WavePathSolver.SelectedPathArrivalConsumer {
        final ReceptionSeed[][] seeds = new ReceptionSeed[8][RECEPTION_BATCH_SIZE];
        final int[] seedCounts = new int[RECEPTION_BATCH_SIZE];
        int lane;
        Geometry geometry;
        WavePathSolver.PreparedSurfaces surfaces;
        Vec3 source;
        Vec3[] receivers;
        WavePathSolver.SearchProfile timing;
        boolean topologyEnabled, insideCombine, spectral;
        long detailNanos, detailAllocated;

        void beginTopology(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3[] receivers, double frequency, double referenceSpeed, boolean boundaryTransmission, boolean insideCombine, WavePathSolver.SearchProfile timing) {
            this.geometry = geometry;
            this.surfaces = surfaces;
            this.source = source;
            this.receivers = receivers;
            this.timing = timing;
            this.insideCombine = insideCombine;
            detailNanos = detailAllocated = 0L;
            long started = timing == null ? 0L : System.nanoTime();
            long allocated = profile == null || timing == null ? -1L : timing.jointDetailAllocated();
            try {
                if (FrequencyMaterialAttenuation.profilingSnapshotPath()) return;
                if (planarJoint == null) planarJoint = new PlanarJointWorkspace();
                var layers = geometry.snapshot.jointLayerRuns(source, receivers);
                topologyEnabled = planarJoint.begin(geometry, resolver, source, frequency, referenceSpeed, boundaryTransmission, layers);
            } catch (IllegalStateException | IllegalArgumentException exception) {
                topologyEnabled = false;
            } finally {
                recordSeedTiming(started, allocated, false);
            }
        }

        private void prepareSeed(ReceptionSeed seed) {
            int order = seedCounts[lane] - 1;
            candidates[order][lane].clear();
            seed.inspectionRejected = false;
            if (!topologyEnabled) return;
            long started = timing == null ? 0L : System.nanoTime();
            long allocated = profile == null || timing == null ? -1L : timing.jointDetailAllocated();
            try {
                if (planarJoint.inspect(geometry, surfaces, source, receivers[lane], null, seed, true)) add(planarJoint, lane, order);
                else seed.inspectionRejected = planarJoint.layers.wholeSection();
            } catch (IllegalStateException | IllegalArgumentException exception) {
                topologyEnabled = false;
            } finally {
                recordSeedTiming(started, allocated, insideCombine);
            }
        }

        private void recordSeedTiming(long started, long allocated, boolean insideCombine) {
            if (timing == null) return;
            long elapsed = System.nanoTime() - started;
            timing.recordJointPhysicalNanos(elapsed, insideCombine);
            if (profile != null) {
                profile.seedNanos += elapsed;
                detailNanos += elapsed;
                long after = timing.jointDetailAllocated();
                detailAllocated = detailAllocated < 0L || allocated < 0L || after < allocated ? -1L : detailAllocated + after - allocated;
            }
        }

        @Override
        public void acceptSelected(int depth, int[] indices, double[] points, int offset, double amplitude, double delay, double phase) {
            if (depth <= 0 || seedCounts[lane] >= seeds.length) return;
            var seed = seeds[seedCounts[lane]++][lane];
            seed.load(depth, indices, points, offset, !spectral);
            prepareSeed(seed);
        }

        @Override
        public void acceptSingle(int index, double x, double y, double z, double amplitude, double delay, double phase) {
            if (index < 0 || seedCounts[lane] >= seeds.length) return;
            var seed = seeds[seedCounts[lane]++][lane];
            seed.loadSingle(index, x, y, z);
            prepareSeed(seed);
        }

        @Override
        public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {
            if (bounces.isEmpty() || seedCounts[lane] >= seeds.length) return;
            var seed = seeds[seedCounts[lane]++][lane];
            seed.load(bounces);
            prepareSeed(seed);
        }

        private static final int CAPACITY = RECEPTION_BATCH_SIZE * 8;
        final ReceptionTopology[] topologies = new ReceptionTopology[CAPACITY];
        final int[] table = new int[CAPACITY * 2], next = new int[CAPACITY];
        final Vec3[] groupedReceivers = new Vec3[CAPACITY];
        final Result[] groupedResults = new Result[CAPACITY];
        int topologyCount;
        final WaveMultipathMath.Accumulator[] sums = new WaveMultipathMath.Accumulator[RECEPTION_BATCH_SIZE];
        final Result[][] candidates = new Result[8][RECEPTION_BATCH_SIZE];
        final boolean[] rejected = new boolean[RECEPTION_BATCH_SIZE];
        final double[][] cachedArrivals = new double[RECEPTION_BATCH_SIZE][8 * 3];
        final int[] cachedCounts = new int[RECEPTION_BATCH_SIZE];
        final StationaryJointPathCache.Key[] spectralKeys = new StationaryJointPathCache.Key[RECEPTION_BATCH_SIZE];

        ReceptionBatchWorkspace() {
            for (int i = 0; i < RECEPTION_BATCH_SIZE; i++) {
                sums[i] = new WaveMultipathMath.Accumulator();
                for (int j = 0; j < candidates.length; j++) {
                    candidates[j][i] = new Result();
                    seeds[j][i] = new ReceptionSeed();
                }
            }
        }

        void clear() {
            for (int i = 0; i < RECEPTION_BATCH_SIZE; i++) {
                seedCounts[i] = cachedCounts[i] = 0;
                spectralKeys[i] = null;
                sums[i].reset();
                rejected[i] = false;
            }
            Arrays.fill(groupedReceivers, null);
            Arrays.fill(groupedResults, null);
            for (int i = 0; i < topologyCount; i++) Arrays.fill(topologies[i].references, null);
            Arrays.fill(table, 0);
            topologyCount = 0;
            topologyEnabled = spectral = false;
            geometry = null;
            surfaces = null;
            source = null;
            receivers = null;
            timing = null;
        }

        void add(PlanarJointWorkspace planar, int lane, int order) {
            int hash = planar.topologyHash();
            int slot = hash & (table.length - 1);
            ReceptionTopology topology;
            while (table[slot] != 0) {
                topology = topologies[table[slot] - 1];
                if (topology.hash == hash && planar.sameTopology(topology.reflections, topology.firstRuns, topology.lastRuns, topology.planes, topology.references)) {
                    append(topology, lane, order);
                    return;
                }
                slot = (slot + 1) & (table.length - 1);
            }
            int index = topologyCount++;
            topology = topologies[index];
            if (topology == null) topologies[index] = topology = new ReceptionTopology();
            topology.hash = hash;
            topology.reflections = planar.nextReflections;
            int legs = topology.reflections + 1;
            System.arraycopy(planar.nextFirstRuns, 0, topology.firstRuns, 0, legs);
            System.arraycopy(planar.nextLastRuns, 0, topology.lastRuns, 0, legs);
            System.arraycopy(planar.nextReflectionPlanes, 0, topology.planes, 0, topology.reflections);
            System.arraycopy(planar.nextReferences, 0, topology.references, 0, topology.reflections);
            topology.head = topology.tail = -1;
            table[slot] = index + 1;
            append(topology, lane, order);
        }

        private void append(ReceptionTopology topology, int lane, int order) {
            int index = order * RECEPTION_BATCH_SIZE + lane;
            next[index] = -1;
            if (topology.tail == -1) topology.head = index;
            else next[topology.tail] = index;
            topology.tail = index;
        }
    }

    private static final class ReceptionTopology {
        final int[] firstRuns = new int[WavePathSolver.MAX_REFLECTION_BOUNCES + 1], lastRuns = new int[WavePathSolver.MAX_REFLECTION_BOUNCES + 1], planes = new int[WavePathSolver.MAX_REFLECTION_BOUNCES];
        final WavePathSolver.Surface[] references = new WavePathSolver.Surface[WavePathSolver.MAX_REFLECTION_BOUNCES];
        int hash, reflections, head, tail;
    }

    int evaluateCandidatesWithDirectBatch(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3[] receivers, double frequency, double referenceSpeed, double sourceAmplitude, double phase, boolean boundaryTransmission, int maxPaths, int maxBounces, double[] directAmplitudes, double[] directDelays, WavePathSolver.ReceiverGroup group, int firstRow, WavePathSolver.BatchOutput outputs) {
        var cache = jointCache(geometry, surfaces);
        return evaluateCandidatesWithDirectBatch(geometry, resolver, surfaces, source, receivers, frequency, referenceSpeed, sourceAmplitude, phase, boundaryTransmission, maxPaths, maxBounces, directAmplitudes, directDelays, group, firstRow, outputs, cache, cache == null ? null : jointScope(geometry));
    }

    int evaluateCandidatesWithDirectBatch(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3[] receivers, double frequency, double referenceSpeed, double sourceAmplitude, double phase, boolean boundaryTransmission, int maxPaths, int maxBounces, double[] directAmplitudes, double[] directDelays, WavePathSolver.ReceiverGroup group, int firstRow, WavePathSolver.BatchOutput outputs, StationaryJointPathCache cache, Object scope) {
        return evaluateReceptionBatch(geometry, resolver, surfaces, source, receivers, frequency, referenceSpeed, sourceAmplitude, phase, boundaryTransmission, maxPaths, maxBounces, directAmplitudes, directDelays, group, firstRow, outputs, cache, scope, null, null);
    }

    int visitStationarySpectralBatch(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3[] receivers, double frequency, double referenceSpeed, double sourceAmplitude, double phase, int maxPaths, int maxBounces, WavePathSolver.ReceiverGroup group, int firstRow, WaveArrivalSelection[] selections, boolean[] complete) {
        var cache = profile == null && !FrequencyMaterialRules.collectingMovingBand() ? jointCache(geometry, surfaces) : null;
        return evaluateReceptionBatch(geometry, resolver, surfaces, source, receivers, frequency, referenceSpeed, sourceAmplitude, phase, true, maxPaths, maxBounces, null, null, group, firstRow, null, cache, cache == null ? null : jointScope(geometry), selections, complete);
    }

    private int evaluateReceptionBatch(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3[] receivers, double frequency, double referenceSpeed, double sourceAmplitude, double phase, boolean boundaryTransmission, int maxPaths, int maxBounces, double[] directAmplitudes, double[] directDelays, WavePathSolver.ReceiverGroup group, int firstRow, WavePathSolver.BatchOutput outputs, StationaryJointPathCache cache, Object scope, WaveArrivalSelection[] selections, boolean[] complete) {
        if (busy || combining || anglePhysics || referenceEvaluation) throw new IllegalStateException("Joint path workspace is already in use");
        boolean spectral = selections != null;
        if (receivers.length != RECEPTION_BATCH_SIZE || (spectral ? selections.length != receivers.length || complete.length != receivers.length : directAmplitudes.length != receivers.length || directDelays.length != receivers.length || outputs.size() != receivers.length)) throw new IllegalArgumentException("Mismatched joint reception buffers");
        if (spectral) Arrays.fill(complete, false);
        else outputs.clear();
        if (surfaces == null || surfaces.surfaceCount() == 0 || !geometry.ships.isEmpty() || !geometry.current() || !geometry.contains(source)) return 0;
        if (!(frequency > 0.0 && Double.isFinite(frequency) && referenceSpeed > 0.0 && Double.isFinite(referenceSpeed) && sourceAmplitude > 0.0 && Double.isFinite(sourceAmplitude) && Double.isFinite(phase)) || maxPaths < 2 || maxPaths > 8 || maxBounces < 1 || maxBounces > WavePathSolver.MAX_REFLECTION_BOUNCES) throw new IllegalArgumentException("Invalid joint path parameters");
        var rawGroup = RawWaveTrace.group();
        RawWaveTrace.Geometry[][] rawGeometry = rawGroup == null ? null : new RawWaveTrace.Geometry[receivers.length][];
        var timing = WavePathSolver.currentSearchProfile();
        long receptionAllocated = timing == null ? -1L : timing.beginJointReceptionAllocation();
        if (receptionBatch == null) receptionBatch = new ReceptionBatchWorkspace();
        var batch = receptionBatch;
        var key = spectral || cache == null ? null : cache.key(scope, source, Arrays.asList(receivers), frequency, referenceSpeed, sourceAmplitude, boundaryTransmission, maxPaths, maxBounces, group == null ? StationaryJointPathCache.Route.BATCH : StationaryJointPathCache.Route.GROUPED_BATCH);
        if (key != null) {
            for (int i = 0; i < receivers.length; i++) {
                if (!geometry.contains(receivers[i]) || !validDirect(frequency, directAmplitudes[i], directDelays[i])) {
                    key = null;
                    break;
                }
            }
        }
        var cached = key == null ? null : cache.get(key);
        if (cached != null) {
            try {
                for (int i = 0; i < receivers.length; i++) {
                    batch.sums[i].add(directAmplitudes[i], frequency, directDelays[i], phase);
                    try (var ignored = rawGroup == null ? null : rawGroup.lane(i)) {
                        cached[i].addTo(batch.sums[i], frequency, phase);
                    }
                    WavePathSolver.finishReception(batch.sums[i], outputs, i);
                }
                if (!geometry.current()) outputs.clear();
                return 0;
            } finally {
                batch.clear();
                if (receptionAllocated >= 0L) timing.endJointReceptionAllocation(receptionAllocated, receivers.length);
            }
        }
        int reused = 0;
        long physicalStarted = 0L, detailStarted = 0L, allocated = -1L;
        boolean detail = beginReceptionDetail(timing);
        int detailCandidates = 0;
        try {
            batch.spectral = spectral;
            batch.detailNanos = batch.detailAllocated = 0L;
            int unresolved = receivers.length;
            if (spectral) {
                for (int i = 0; i < receivers.length; i++) {
                    if (selections[i] == null || !geometry.contains(receivers[i])) {
                        batch.rejected[i] = true;
                        unresolved--;
                        continue;
                    }
                    if (cache == null) continue;
                    StationaryJointPathCache.Paths[] paths;
                    try (var ignored = rawGroup == null ? null : rawGroup.lane(i)) {
                        paths = cache.lookupSingle(singleLookup, scope, source, receivers[i], frequency, referenceSpeed, sourceAmplitude, true, maxPaths, maxBounces, StationaryJointPathCache.Route.SPECTRAL);
                    }
                    batch.spectralKeys[i] = singleLookup.takeMissedKey();
                    if (paths != null) {
                        batch.rejected[i] = true;
                        unresolved--;
                        if (!StationaryJointPathCache.slabRejected(paths)) {
                            try (var ignored = rawGroup == null ? null : rawGroup.lane(i)) {
                                paths[0].visit(frequency, phase, selections[i]::acceptSpectral);
                            }
                            complete[i] = true;
                        }
                    }
                }
                if (unresolved == 0) {
                    if (!geometry.current()) Arrays.fill(complete, false);
                    return 0;
                }
            }
            if (!spectral || unresolved >= 4) batch.beginTopology(geometry, resolver, surfaces, source, receivers, frequency, referenceSpeed, boundaryTransmission, maxBounces > 1, timing);
            var from = new WavePathGeometry.Point(source.x, source.y, source.z);
            for (int i = 0; i < receivers.length; i++) {
                if (batch.rejected[i]) continue;
                if (!geometry.contains(receivers[i]) || !spectral && !validDirect(frequency, directAmplitudes[i], directDelays[i])) {
                    batch.rejected[i] = true;
                    continue;
                }

                if (!spectral) batch.sums[i].add(directAmplitudes[i], frequency, directDelays[i], phase);
                batch.lane = i;
                var receiver = receivers[i];
                var to = group == null ? new WavePathGeometry.Point(receiver.x, receiver.y, receiver.z) : group.selectPosition(firstRow + i);
                if (to.x() != receiver.x || to.y() != receiver.y || to.z() != receiver.z) to = new WavePathGeometry.Point(receiver.x, receiver.y, receiver.z);
                WavePathSolver.visitPreparedWithBounces(from, to, frequency, referenceSpeed, sourceAmplitude, phase, maxPaths, maxBounces, surfaces, SEED_TRANSMISSION, 0.0, 0.0, batch);
            }

            physicalStarted = timing == null ? 0L : System.nanoTime();
            if (detail) {
                for (int i = 0; i < receivers.length; i++) detailCandidates += batch.seedCounts[i];
                allocated = timing.jointDetailAllocated();
                detailStarted = System.nanoTime();
            }
            evaluateReceptionTopologies(geometry, resolver, surfaces, source, receivers, frequency, batch, timing);
            for (int i = 0; i < receivers.length; i++) {
                if (batch.rejected[i]) continue;
                for (int round = 0; round < batch.seedCounts[i]; round++) {
                    var candidate = batch.candidates[round][i];
                    if (!candidate.valid()) {
                        if (timing != null) timing.recordJointScalarCandidate();
                        var seed = batch.seeds[round][i];
                        candidate.clear();
                        boolean valid = geometry.current() && evaluateComplex(geometry, resolver, surfaces, source, receivers[i], seed, frequency, referenceSpeed, boundaryTransmission, candidate, !spectral && seed.inspectionRejected && batch.topologyEnabled);
                        if (!valid) {
                            batch.rejected[i] = true;
                            if (spectral && batch.spectralKeys[i] != null && slabProvenRejected) cache.putSlabRejection(batch.spectralKeys[i]);
                            break;
                        }
                    }

                    long accumulationStarted = profile == null ? 0L : System.nanoTime();
                    if (candidate.planarTopologyReused()) reused++;
                    boolean duplicate = false;
                    for (int previous = 0; previous < round && !duplicate; previous++) {
                        var earlier = batch.candidates[previous][i];
                        duplicate = earlier.valid() && candidate.sameGeometry(earlier);
                    }

                    if (!duplicate) {
                        var raw = rawGroup == null ? null : rawGroup.trace(i);
                        RawWaveTrace.Geometry captured = raw == null ? null : RawWaveTrace.geometry(candidate.crossingCount(), candidate::x, candidate::y, candidate::z, candidate::reflection);
                        if (raw != null) raw.offer(captured, frequency, candidate.amplitude(sourceAmplitude), candidate.delaySeconds(), candidate.phaseOffset(phase));
                        if (spectral) selections[i].acceptSpectral(frequency, candidate.amplitude(sourceAmplitude), candidate.delaySeconds(), candidate.phaseOffset(phase));
                        else candidate.addTo(batch.sums[i], sourceAmplitude, frequency, phase);
                        if (key != null || spectral && batch.spectralKeys[i] != null) {
                            if (raw != null) {
                                if (rawGeometry[i] == null) rawGeometry[i] = new RawWaveTrace.Geometry[maxPaths - 1];
                                rawGeometry[i][batch.cachedCounts[i]] = captured;
                            }
                            recordArrival(batch.cachedArrivals[i], batch.cachedCounts[i]++, candidate, sourceAmplitude);
                        }
                    }
                    if (profile != null) profile.accumulationNanos += System.nanoTime() - accumulationStarted;
                }
            }

            if (!geometry.current()) {
                if (spectral) Arrays.fill(complete, false);
                return 0;
            }
            for (int i = 0; i < receivers.length; i++) {
                if (batch.rejected[i]) continue;
                if (spectral) {
                    complete[i] = true;
                    var spectralKey = batch.spectralKeys[i];
                    if (spectralKey != null) cache.put(spectralKey, new StationaryJointPathCache.Paths[]{StationaryJointPathCache.Paths.of(batch.cachedArrivals[i], batch.cachedCounts[i], rawGeometry == null ? null : rawGeometry[i])});
                } else WavePathSolver.finishReception(batch.sums[i], outputs, i);
            }
            if (key != null) {
                var paths = new StationaryJointPathCache.Paths[receivers.length];
                boolean allLanesComplete = true;
                for (int i = 0; i < receivers.length; i++) {
                    if (batch.rejected[i]) {
                        allLanesComplete = false;
                        break;
                    }
                }
                if (allLanesComplete) {
                    for (int i = 0; i < receivers.length; i++) paths[i] = StationaryJointPathCache.Paths.of(batch.cachedArrivals[i], batch.cachedCounts[i], rawGeometry == null ? null : rawGeometry[i]);
                    cache.put(key, paths);
                }
            }
            return reused;
        } finally {
            if (detail) {
                long after = timing.jointDetailAllocated();
                long bytes = allocated < 0L || after < allocated || batch.detailAllocated < 0L ? -1L : batch.detailAllocated + after - allocated;
                recordReceptionDetail(timing, batch.detailNanos + (detailStarted == 0L ? 0L : System.nanoTime() - detailStarted), bytes, detailCandidates);
            }
            if (physicalStarted != 0L) timing.recordJointPhysicalNanos(System.nanoTime() - physicalStarted, false);
            batch.clear();
            if (receptionAllocated >= 0L) timing.endJointReceptionAllocation(receptionAllocated, receivers.length);
        }
    }

    private static boolean validDirect(double frequency, double amplitude, double delay) {
        return Double.isFinite(amplitude) && amplitude >= 0.0 && Double.isFinite(delay) && delay >= 0.0 && Double.isFinite(frequency * delay);
    }

    private void evaluateReceptionTopologies(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3[] receivers, double frequency, ReceptionBatchWorkspace batch, WavePathSolver.SearchProfile timing) {
        if (!batch.topologyEnabled) return;
        busy = true;
        try {
            long started;
            for (int i = 0; i < batch.topologyCount; i++) {
                started = profile == null ? 0L : System.nanoTime();
                var topology = batch.topologies[i];
                planarJoint.nextReflections = topology.reflections;
                int legs = topology.reflections + 1;
                System.arraycopy(topology.firstRuns, 0, planarJoint.nextFirstRuns, 0, legs);
                System.arraycopy(topology.lastRuns, 0, planarJoint.nextLastRuns, 0, legs);
                System.arraycopy(topology.planes, 0, planarJoint.nextReflectionPlanes, 0, topology.reflections);
                System.arraycopy(topology.references, 0, planarJoint.nextReferences, 0, topology.reflections);
                planarJoint.configure(surfaces);
                int size = 0;
                for (int candidate = topology.head; candidate != -1; candidate = batch.next[candidate]) {
                    int lane = candidate % RECEPTION_BATCH_SIZE, order = candidate / RECEPTION_BATCH_SIZE;
                    batch.groupedReceivers[size] = receivers[lane];
                    batch.groupedResults[size++] = batch.candidates[order][lane];
                }
                if (profile != null) profile.preparationNanos += System.nanoTime() - started;
                planarJoint.solveBatch(geometry, resolver, surfaces, source, batch.groupedReceivers, 0, size, frequency, null, null, batch.groupedResults);
                if (timing != null) {
                    if (size > 1) timing.recordJointTopologyGroup(size);
                    else timing.recordJointScalarCandidate();
                }
            }
        } catch (IllegalStateException | IllegalArgumentException exception) {
            for (var row : batch.candidates) for (var candidate : row) candidate.clear();
            planarJoint.configured = false;
            batch.topologyEnabled = false;
        } finally {
            motionSource = motionReceiver = null;
            speeds = null;
            busy = false;
        }
    }

    private static void recordArrival(double[] values, int index, Result candidate, double sourceAmplitude) {
        int offset = index * 3;
        values[offset] = candidate.amplitude(sourceAmplitude);
        values[offset + 1] = candidate.delaySeconds();
        values[offset + 2] = candidate.reflectionPhaseRadians();
    }

    private void acceptCandidate(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, ReceptionSeed seed, double frequency, double referenceSpeed, double sourceAmplitude, double phase, boolean boundaryTransmission) {
        if (acceptedCount == accepted.length) return;
        Result candidate = accepted[acceptedCount];
        if (candidate == null) accepted[acceptedCount] = candidate = new Result();
        candidate.clear();
        boolean valid = seed == null ? evaluate(geometry, resolver, surfaces, source, receiver, List.of(), frequency, referenceSpeed, boundaryTransmission, candidate)
                : geometry.current() && evaluateComplex(geometry, resolver, surfaces, source, receiver, seed, frequency, referenceSpeed, boundaryTransmission, candidate, false);
        if (!valid) {
            rejectedCandidate = true;
            return;
        }

        long started = profile == null ? 0L : System.nanoTime();
        try {
            for (int i = 0; i < acceptedCount; i++) if (candidate.sameGeometry(accepted[i])) return;
            candidate.addTo(arrivals, sourceAmplitude, frequency, phase);
            acceptedCount++;
        } finally {
            if (profile != null) profile.accumulationNanos += System.nanoTime() - started;
        }
    }

    boolean evaluateProfiled(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, List<WavePathSolver.Bounce> bounces, double frequency, double referenceSpeed, boolean boundaryTransmission, Result result, Profile profile) {
        if (busy || this.profile != null) throw new IllegalStateException("Joint path workspace is already in use");
        this.profile = Objects.requireNonNull(profile);
        try {
            return evaluate(geometry, resolver, surfaces, source, receiver, bounces, frequency, referenceSpeed, boundaryTransmission, result);
        } finally {
            this.profile = null;
        }
    }

    record InteractionSeed(int surfaceIndex, WaveMaterialGeometry.DiffractionEdge edge, int shipIndex, WavePathGeometry.Point point) {
        static InteractionSeed reflection(int surfaceIndex, WavePathGeometry.Point worldPoint) { return new InteractionSeed(surfaceIndex, null, -1, worldPoint); }
        static InteractionSeed diffraction(WaveMaterialGeometry.DiffractionEdge edge, int shipIndex, WavePathGeometry.Point localPoint) { return new InteractionSeed(-1, edge, shipIndex, localPoint); }
    }

    static final class SequenceGeometryResult {
        private final Result geometry = new Result();
        private boolean[] diffraction = new boolean[0];

        void clear() { geometry.clear(); }
        boolean valid() { return geometry.valid(); }
        int crossingCount() { return geometry.crossingCount(); }
        double x(int index) { return geometry.x(index); }
        double y(int index) { return geometry.y(index); }
        double z(int index) { return geometry.z(index); }
        boolean reflection(int index) { return geometry.reflection(index); }
        boolean diffraction(int index) { return diffraction[Objects.checkIndex(index, geometry.count)]; }
        double distance() { return geometry.distance(); }
        double delaySeconds() { return geometry.delaySeconds(); }
        double receivedFrequencyHz() { return geometry.receivedFrequencyHz(); }
        double attenuationDb() { return geometry.attenuationDb(); }
        double transmittedEnergyFraction() { return geometry.transmittedEnergyFraction(); }
    }

    private static WavePathGeometry.Point interactionPoint(Geometry geometry, InteractionSeed interaction, WavePathGeometry.Point local) {
        if (interaction.shipIndex() < 0) return local;
        var pose = geometry.ships.get(interaction.shipIndex()).frame.pose();
        var world = pose.transformPosition(new Vec3(local.x(), local.y(), local.z()));
        return new WavePathGeometry.Point(world.x, world.y, world.z);
    }

    private static WavePathGeometry.Point localInteractionPoint(Geometry geometry, InteractionSeed interaction, WavePathGeometry.Point world) {
        if (interaction.shipIndex() < 0) return world;
        var pose = geometry.ships.get(interaction.shipIndex()).frame.pose();
        var local = pose.transformPositionInverse(new Vec3(world.x(), world.y(), world.z()));
        return new WavePathGeometry.Point(local.x, local.y, local.z);
    }

    private static double edgePosition(WaveMaterialGeometry.DiffractionEdge edge, WavePathGeometry.Point point) {
        return edge.axis() == 0 ? point.x() : edge.axis() == 1 ? point.y() : point.z();
    }

    private static boolean edgeInterior(WaveMaterialGeometry.DiffractionEdge edge, double position) {
        return position > edge.along() && position < (double) edge.along() + edge.length();
    }

    private static boolean capturedEdge(Geometry geometry, InteractionSeed interaction) {
        if (interaction.shipIndex() < -1 || interaction.shipIndex() >= geometry.ships.size() || interaction.surfaceIndex() != -1) return false;
        var edge = interaction.edge();
        WaveMaterialGeometryCache.Entry owner;
        if (interaction.shipIndex() == -1) owner = geometry.world;
        else {
            var ship = geometry.ships.get(interaction.shipIndex());
            var scale = ship.frame.pose().scale();
            if (scale.x() != 1.0 || scale.y() != 1.0 || scale.z() != 1.0 || ship.motion == null) return false;
            owner = ship.geometry;
        }
        if (owner == null || !owner.completeGeometry() || !owner.diffractionEdges().contains(edge)) return false;
        double position = edgePosition(edge, interaction.point());
        return edgeInterior(edge, position) && edge.point(position).equals(interaction.point());
    }

    private void prepareSequenceCapacity(int count) {
        if (planes.length >= count) return;
        planes = Arrays.copyOf(planes, count);
        candidates = Arrays.copyOf(candidates, count + 1);
        seedCounts = Arrays.copyOf(seedCounts, count + 1);
        seedStartSpeeds = Arrays.copyOf(seedStartSpeeds, count + 1);
        seedEndSpeeds = Arrays.copyOf(seedEndSpeeds, count + 1);
        seedEndMaterials = Arrays.copyOf(seedEndMaterials, count + 1);
    }

    boolean evaluateSequenceGeometry(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, List<InteractionSeed> sequence, double frequency, double referenceSpeed, boolean boundaryTransmission, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, SequenceGeometryResult output) {
        if (busy || combining || anglePhysics) throw new IllegalStateException("Joint path workspace is already in use");
        var result = output.geometry;
        result.clear();
        if (!(frequency > 0.0 && Double.isFinite(frequency) && referenceSpeed > 0.0 && Double.isFinite(referenceSpeed)) || sequence.isEmpty() || !geometry.current() || !geometry.contains(source) || !geometry.contains(receiver)) return false;
        if ((tx == null) != (rx == null) || tx != null && (!samePosition(source, tx) || !samePosition(receiver, rx))) return false;
        if (tx == null) for (var ship : geometry.ships) if (ship.motion == null || !ship.motion.stationary()) return false;
        var seed = new ReceptionSeed(sequence.size());
        seed.depth = sequence.size();
        seed.interactions = sequence.toArray(InteractionSeed[]::new);
        int reflections = 0, diffractions = 0;
        for (int i = 0; i < seed.depth; i++) {
            var interaction = seed.interactions[i];
            if (interaction == null || interaction.point() == null) return false;
            var point = interaction.point();
            if (interaction.edge() == null) {
                if (++reflections > WavePathSolver.MAX_REFLECTION_BOUNCES || surfaces == null || interaction.surfaceIndex() < 0 || interaction.surfaceIndex() >= surfaces.surfaceCount() || interaction.shipIndex() != -1 || surfaces.jointPlaneIndex(interaction.surfaceIndex(), point.x(), point.y(), point.z(), false) < 0) return false;
            } else {
                if (!capturedEdge(geometry, interaction)) return false;
                diffractions++;
                point = interactionPoint(geometry, interaction, point);
            }
            if (!geometry.contains(point.x(), point.y(), point.z())) return false;
            seed.indices[i] = interaction.surfaceIndex();
            int offset = i * 3;
            seed.points[offset] = point.x(); seed.points[offset + 1] = point.y(); seed.points[offset + 2] = point.z();
        }
        if (diffractions == 0) return false;
        prepareSequenceCapacity(seed.depth);
        anglePhysics = true;
        angleTransmission = boundaryTransmission;
        motionSource = tx;
        motionReceiver = rx;
        boolean success = false;
        try {
            if (!evaluateComplex(geometry, resolver, surfaces, source, receiver, seed, frequency, referenceSpeed, boundaryTransmission, result, true) || !finishMotion(geometry, source, receiver, frequency, result)) return false;
            if (output.diffraction.length < result.count) output.diffraction = new boolean[result.count];
            for (int i = 0; i < result.count; i++) output.diffraction[i] = boundaryIndices[i] == -2;
            success = true;
            return true;
        } catch (IllegalArgumentException exception) {
            return false;
        } finally {
            if (!success) result.clear();
            anglePhysics = angleTransmission = false;
            motionSource = motionReceiver = null;
            Arrays.fill(seedEndMaterials, null);
        }
    }

    boolean evaluatePhysics(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, List<WavePathSolver.Bounce> bounces, double frequency, double referenceSpeed, boolean boundaryTransmission, FrequencyMotionSnapshot transmitterMotion, FrequencyMotionSnapshot receiverMotion, Result result) {
        if (busy || combining || anglePhysics) throw new IllegalStateException("Joint path workspace is already in use");
        result.clear();
        if ((transmitterMotion == null) != (receiverMotion == null)) return false;
        if (transmitterMotion != null && (!samePosition(source, transmitterMotion) || !samePosition(receiver, receiverMotion))) return false;
        anglePhysics = true;
        angleTransmission = boundaryTransmission;
        motionSource = transmitterMotion;
        motionReceiver = receiverMotion;
        boolean success = false;
        try {
            if (!evaluate(geometry, resolver, surfaces, source, receiver, bounces, frequency, referenceSpeed, boundaryTransmission, result)) return false;
            long motionStarted = profile == null ? 0L : System.nanoTime();
            if (profile != null) profile.stage = RejectionStage.MOTION;
            try {
                success = finishMotion(geometry, source, receiver, frequency, result);
                return success;
            } finally {
                if (profile != null) profile.motionNanos += System.nanoTime() - motionStarted;
            }
        } catch (IllegalArgumentException exception) {
            return false;
        } finally {
            if (!success) result.clear();
            anglePhysics = angleTransmission = false;
            motionSource = motionReceiver = null;
            Arrays.fill(seedEndMaterials, null);
        }
    }

    private void preparePhysicsMedia(MinecraftWaveMediumResolver resolver) {
        if (physicsMedia == null) physicsMedia = new MaterialWaveAccumulator.MediumPair();
        physicsMedia.begin(resolver);
    }

    private static boolean samePosition(Vec3 position, FrequencyMotionSnapshot motion) {
        return position.x == motion.x() && position.y == motion.y() && position.z == motion.z();
    }

    private void prepareMotion(int count) {
        if (motionSource == null) return;
        if (motionSpeeds.length < count + 1) motionSpeeds = new double[count + 1];
        if (motionVelocities.length < count * 3) motionVelocities = new double[count * 3];
        Arrays.fill(motionVelocities, 0, count * 3, 0.0);
    }

    private boolean crossingMotion(Ship ship, int index, double x, double y, double z) {
        if (motionSource == null || ship == null) return true;
        var motion = ship.motion;
        if (motion == null) return false;
        if (motion.stationary()) return true;
        if (physicsScratch == null) physicsScratch = new Vector3d();
        physicsScratch.set(x, y, z);
        ship.frame.pose().transformPositionInverse(physicsScratch);
        motion.velocityAt(physicsScratch.x, physicsScratch.y, physicsScratch.z, motionVelocities, index * 3);
        return true;
    }

    private boolean finishMotion(Geometry geometry, Vec3 source, Vec3 receiver, double frequency, Result result) {
        result.receivedFrequency = motionSource == null ? frequency : shiftedFrequency(source, receiver, frequency, result, geometry.ships.isEmpty());
        if (!(result.receivedFrequency > 0.0 && Double.isFinite(result.receivedFrequency))) return false;
        if (motionSource == null) return true;
        boolean moving = motionSource.vx() != 0.0 || motionSource.vy() != 0.0 || motionSource.vz() != 0.0 || motionReceiver.vx() != 0.0 || motionReceiver.vy() != 0.0 || motionReceiver.vz() != 0.0;
        for (int i = 0; i < result.count * 3 && !moving; i++) moving = motionVelocities[i] != 0.0;
        if (geometry.snapshot.enabled() && FrequencyMaterialRules.hasFrequencyProfiles()) {
            boolean movingMaterials = moving;
            for (int i = 0; i < geometry.ships.size() && !movingMaterials; i++) {
                var motion = geometry.ships.get(i).motion;
                movingMaterials = motion == null || !motion.stationary();
            }
            if (movingMaterials) {
                if (movingMaterialLoss == null) movingMaterialLoss = new MovingMaterialLoss();
                double loss = movingMaterialLoss.evaluate(geometry, source, receiver, frequency, result);
                if (!(loss >= 0.0 && Double.isFinite(loss))) return false;
                result.loss = loss;
            }
        }
        if (!moving) return true;
        double age = 0.0;
        for (int i = result.count; i >= 0; i--) {
            int offset = i * 3;
            double ax = i == 0 ? source.x : result.coordinates[offset - 3], ay = i == 0 ? source.y : result.coordinates[offset - 2], az = i == 0 ? source.z : result.coordinates[offset - 1];
            double bx = i == result.count ? receiver.x : result.coordinates[offset], by = i == result.count ? receiver.y : result.coordinates[offset + 1], bz = i == result.count ? receiver.z : result.coordinates[offset + 2];
            double vx = i == 0 ? motionSource.vx() : motionVelocities[offset - 3], vy = i == 0 ? motionSource.vy() : motionVelocities[offset - 2], vz = i == 0 ? motionSource.vz() : motionVelocities[offset - 1];
            double wx = i == result.count ? motionReceiver.vx() : motionVelocities[offset], wy = i == result.count ? motionReceiver.vy() : motionVelocities[offset + 1], wz = i == result.count ? motionReceiver.vz() : motionVelocities[offset + 2];
            age = WaveCapturedPathTiming.previousEventAge(age, motionSpeeds[i], bx - ax, by - ay, bz - az, vx, vy, vz, wx, wy, wz);
            if (!Double.isFinite(age)) return false;
        }
        result.delay = age;
        return Double.isFinite(frequency * age) && geometry.current();
    }

    private final class MovingMaterialLoss implements FrequencyMaterialAttenuation.MaterialSegmentConsumer, MaterialPathOverlay.FrameLossConsumer, MovingMaterialTrace.Consumer {
        private Geometry geometry;
        private double emitted, worldFrequency, speed, ax, ay, az, dx, dy, dz, distance, end, loss;
        private final double[] velocity = new double[3];
        private final Vector3d local = new Vector3d();
        private boolean valid;
        private MovingMaterialTrace trace;
        private MovingMaterialTrace.Entry recording;
        private Vec3 traceSource, traceReceiver;

        double evaluate(Geometry geometry, Vec3 source, Vec3 receiver, double frequency, Result result) {
            this.geometry = geometry;
            emitted = frequency;
            loss = 0.0;
            ax = source.x; ay = source.y; az = source.z;
            double vx = motionSource.vx(), vy = motionSource.vy(), vz = motionSource.vz();
            boolean reuse = movingReuseEnabled && profile == null && !geometry.ships.isEmpty() && !FrequencyMaterialAttenuation.profilingSnapshotPath() && (FrequencyMaterialRules.collectingMovingBand() || trace != null && trace.matchesScope(geometry) && source.equals(traceSource) && receiver.equals(traceReceiver));
            if (reuse) {
                if (trace == null) trace = new MovingMaterialTrace();
                trace.begin(geometry);
                traceSource = source;
                traceReceiver = receiver;
            } else traceSource = traceReceiver = null;
            try {
                for (int i = 0; i <= result.count; i++) {
                    int offset = i * 3;
                    boolean last = i == result.count;
                    double bx = last ? receiver.x : result.coordinates[offset], by = last ? receiver.y : result.coordinates[offset + 1], bz = last ? receiver.z : result.coordinates[offset + 2];
                    double wx = last ? motionReceiver.vx() : motionVelocities[offset], wy = last ? motionReceiver.vy() : motionVelocities[offset + 1], wz = last ? motionReceiver.vz() : motionVelocities[offset + 2];
                    dx = bx - ax; dy = by - ay; dz = bz - az;
                    distance = MaterialAttenuationMath.distanceMeters(dx, dy, dz);
                    speed = motionSpeeds[i];
                    worldFrequency = FrequencyDoppler.receivedFrequencyHz(frequency, speed, dx, dy, dz, distance, vx, vy, vz, 0.0, 0.0, 0.0);
                    valid = true;
                    end = 0.0;
                    if (geometry.ships.isEmpty()) {
                        if (!FrequencyMaterialAttenuation.collectValidatedSnapshotMaterials(geometry.snapshot, ax, ay, az, bx, by, bz, this)) return Double.NaN;
                    } else {
                        var entry = reuse && distance >= 4.0 ? trace.find(ax, ay, az, bx, by, bz) : null;
                        if (entry != null && entry.ready()) entry.replay(this);
                        else {
                            var traversal = CapturedMaterialTraversal.acquire(true);
                            boolean complete = false;
                            recording = entry;
                            try {
                                traversal.requireCompleteCoverage();
                                complete = geometry.collect(traversal, ax, ay, az, bx, by, bz, true) && traversal.overlay.replayMaterialFrames(this);
                                if (!complete) return Double.NaN;
                            } finally {
                                recording = null;
                                if (entry != null) entry.finish(complete && valid && end == 1.0);
                                traversal.release();
                            }
                        }
                    }
                    if (!valid || end != 1.0) return Double.NaN;
                    frequency = FrequencyDoppler.receivedFrequencyHz(worldFrequency, speed, dx, dy, dz, distance, 0.0, 0.0, 0.0, wx, wy, wz);
                    ax = bx; ay = by; az = bz;
                    vx = wx; vy = wy; vz = wz;
                }
                return geometry.current() ? loss : Double.NaN;
            } finally {
                this.geometry = null;
            }
        }

        @Override
        public void accept(ResourceLocation material, double from, double to, int axes) { valid = false; }

        @Override
        public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double baseLoss) { accept(material, from, to, baseLoss, null); }

        @Override
        public void accept(ResourceLocation material, double from, double to, double baseLoss, WaveMaterialGeometry.ShipFrame owner) {
            if (!validSegment(material, from, to, baseLoss)) return;
            Ship ship = null;
            if (baseLoss != 0.0 && owner != null) {
                ship = geometry.shipForFrame(owner);
                if (ship == null || ship.motion == null) {
                    valid = false;
                    return;
                }
            }
            if (recording != null) recording.append(material, from, to, baseLoss, ship == null ? -1 : geometry.ships.indexOf(ship));
            apply(material, from, to, baseLoss, ship);
        }

        @Override
        public void accept(ResourceLocation material, double from, double to, double baseLoss, int ship) {
            if (validSegment(material, from, to, baseLoss)) apply(material, from, to, baseLoss, ship < 0 ? null : geometry.ships.get(ship));
        }

        private boolean validSegment(ResourceLocation material, double from, double to, double baseLoss) {
            if (!valid) return false;
            if (!(material != null && from == end && to > from && to <= 1.0 && baseLoss >= 0.0 && Double.isFinite(baseLoss))) {
                valid = false;
                return false;
            }
            return true;
        }

        private void apply(ResourceLocation material, double from, double to, double baseLoss, Ship ship) {
            end = to;
            if (baseLoss == 0.0) return;
            double localFrequency = worldFrequency;
            if (ship != null && !ship.motion.stationary()) {
                double middle = from + (to - from) * 0.5;
                local.set(Math.fma(dx, middle, ax), Math.fma(dy, middle, ay), Math.fma(dz, middle, az));
                ship.frame.pose().transformPositionInverse(local);
                ship.motion.velocityAt(local.x, local.y, local.z, velocity, 0);
                localFrequency = FrequencyDoppler.receivedFrequencyHz(worldFrequency, speed, dx, dy, dz, distance, 0.0, 0.0, 0.0, velocity[0], velocity[1], velocity[2]);
            }
            double coefficient = FrequencyMaterialRules.lossInMaterialFrame(material, baseLoss, emitted, localFrequency);
            loss = Math.fma(coefficient, distance * (to - from), loss);
        }
    }

    private double shiftedFrequency(Vec3 source, Vec3 receiver, double frequency, Result result, boolean stationaryInterfaces) {
        if (stationaryInterfaces && result.count != 0) {
            double vx = motionSource.vx(), vy = motionSource.vy(), vz = motionSource.vz();
            if (vx != 0.0 || vy != 0.0 || vz != 0.0) {
                double dx = result.coordinates[0] - source.x, dy = result.coordinates[1] - source.y, dz = result.coordinates[2] - source.z;
                frequency = FrequencyDoppler.receivedFrequencyHz(frequency, motionSpeeds[0], dx, dy, dz, MaterialAttenuationMath.distanceMeters(dx, dy, dz), vx, vy, vz, 0.0, 0.0, 0.0);
            }
            double wx = motionReceiver.vx(), wy = motionReceiver.vy(), wz = motionReceiver.vz();
            if (wx != 0.0 || wy != 0.0 || wz != 0.0) {
                int offset = (result.count - 1) * 3;
                double dx = receiver.x - result.coordinates[offset], dy = receiver.y - result.coordinates[offset + 1], dz = receiver.z - result.coordinates[offset + 2];
                frequency = FrequencyDoppler.receivedFrequencyHz(frequency, motionSpeeds[result.count], dx, dy, dz, MaterialAttenuationMath.distanceMeters(dx, dy, dz), 0.0, 0.0, 0.0, wx, wy, wz);
            }
            return frequency;
        }
        double ax = source.x, ay = source.y, az = source.z;
        double vx = motionSource.vx(), vy = motionSource.vy(), vz = motionSource.vz();
        for (int i = 0; i <= result.count; i++) {
            int offset = i * 3;
            boolean end = i == result.count;
            double bx = end ? receiver.x : result.coordinates[offset], by = end ? receiver.y : result.coordinates[offset + 1], bz = end ? receiver.z : result.coordinates[offset + 2];
            double wx = end ? motionReceiver.vx() : motionVelocities[offset], wy = end ? motionReceiver.vy() : motionVelocities[offset + 1], wz = end ? motionReceiver.vz() : motionVelocities[offset + 2];
            if (vx != 0.0 || vy != 0.0 || vz != 0.0 || wx != 0.0 || wy != 0.0 || wz != 0.0) {
                double dx = bx - ax, dy = by - ay, dz = bz - az;
                frequency = FrequencyDoppler.receivedFrequencyHz(frequency, motionSpeeds[i], dx, dy, dz, MaterialAttenuationMath.distanceMeters(dx, dy, dz), vx, vy, vz, wx, wy, wz);
            }
            ax = bx; ay = by; az = bz;
            vx = wx; vy = wy; vz = wz;
        }
        return frequency;
    }

    boolean evaluateDirectInRange(Geometry geometry, MinecraftWaveMediumResolver resolver, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, double rangeMeters, boolean boundaryTransmission, Result result) {
        if (!Double.isFinite(rangeMeters) || rangeMeters < 0.0) {
            result.clear();
            return false;
        }

        if (!evaluate(geometry, resolver, null, source, receiver, List.of(), frequency, referenceSpeed, boundaryTransmission, result)) return false;
        return directCrossingsInRange(receiver, rangeMeters, result);
    }

    boolean evaluateDirectPhysicsInRange(Geometry geometry, MinecraftWaveMediumResolver resolver, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, double rangeMeters, boolean boundaryTransmission, FrequencyMotionSnapshot transmitterMotion, FrequencyMotionSnapshot receiverMotion, Result result) {
        if (!Double.isFinite(rangeMeters) || rangeMeters < 0.0) {
            result.clear();
            return false;
        }

        if (!evaluatePhysics(geometry, resolver, null, source, receiver, List.of(), frequency, referenceSpeed, boundaryTransmission, transmitterMotion, receiverMotion, result)) return false;
        return directCrossingsInRange(receiver, rangeMeters, result);
    }

    private static boolean directCrossingsInRange(Vec3 receiver, double rangeMeters, Result result) {
        double minX = receiver.x - rangeMeters, maxX = receiver.x + rangeMeters;
        double minY = receiver.y - rangeMeters, maxY = receiver.y + rangeMeters;
        double minZ = receiver.z - rangeMeters, maxZ = receiver.z + rangeMeters;
        for (int i = 0; i < result.crossingCount(); i++) {
            double x = result.x(i), y = result.y(i), z = result.z(i);
            if (!(x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ)) {
                result.clear();
                return false;
            }
        }

        return true;
    }

    boolean evaluate(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, List<WavePathSolver.Bounce> bounces, double frequency, double referenceSpeed, boolean boundaryTransmission, Result result) {
        if (busy) throw new IllegalStateException("Joint path workspace is already in use");
        result.clear();
        if (!(frequency > 0.0 && Double.isFinite(frequency) && referenceSpeed > 0.0 && Double.isFinite(referenceSpeed)) || bounces.size() > WavePathSolver.MAX_REFLECTION_BOUNCES || !geometry.current() || !geometry.contains(source) || !geometry.contains(receiver)) return false;
        if (bounces.isEmpty() && geometry.ships.isEmpty() && !FrequencyMaterialAttenuation.profilingSnapshotPath()) return evaluateDirect(geometry, resolver, surfaces, source, receiver, bounces, frequency, referenceSpeed, boundaryTransmission, result);
        return evaluateComplex(geometry, resolver, surfaces, source, receiver, bounces, frequency, referenceSpeed, boundaryTransmission, result);
    }

    private boolean evaluateDirect(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, List<WavePathSolver.Bounce> bounces, double frequency, double referenceSpeed, boolean boundaryTransmission, Result result) {
        busy = true;
        boolean planarAttempted = false, success = false;
        try {
            long started = profile == null ? 0L : System.nanoTime();
            var snapshot = geometry.snapshot;
            double distance = MaterialAttenuationMath.distanceMeters(receiver.x - source.x, receiver.y - source.y, receiver.z - source.z);
            boolean solved = false;
            if (distance > 0.0 && Double.isFinite(distance)) {
                boolean cachedSection = geometry.directSection != null && geometry.containsInterior(source) && geometry.containsInterior(receiver);
                var section = cachedSection ? geometry.directSection : snapshot.sameSection(source.x, source.y, source.z, receiver.x, receiver.y, receiver.z);
                var uniform = cachedSection && geometry.directUniform != null ? geometry.directUniform : section == null ? snapshot.uniformAcrossSections(source.x, source.y, source.z, receiver.x, receiver.y, receiver.z) : snapshot.uniformWithinSection(section, source.x, source.y, source.z, receiver.x, receiver.y, receiver.z);
                if (uniform != null) {
                    solved = evaluateUniform(snapshot, uniform, distance, frequency, referenceSpeed, result);
                } else {
                    var layers = snapshot.layerRuns(section);
                    if (layers != null) {
                        planarAttempted = true;
                        solved = evaluatePlanarDirect(geometry, resolver, layers, source, receiver, distance, frequency, referenceSpeed, boundaryTransmission, result);
                    }
                }
            }
            if (profile != null) profile.directNanos += System.nanoTime() - started;
            if (solved) {
                success = geometry.current() && Double.isFinite(frequency * result.delaySeconds());
                return success;
            }
        } catch (IllegalStateException exception) {
            return false;
        } finally {
            if (!success) result.clear();
            if (planarAttempted) path.clear();
            busy = false;
        }
        return evaluateComplex(geometry, resolver, surfaces, source, receiver, bounces, frequency, referenceSpeed, boundaryTransmission, result);
    }

    private boolean evaluateComplex(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, List<WavePathSolver.Bounce> bounces, double frequency, double referenceSpeed, boolean boundaryTransmission, Result result) {
        if (complexSeed == null) complexSeed = new ReceptionSeed();
        complexSeed.load(bounces);
        return evaluateComplex(geometry, resolver, surfaces, source, receiver, complexSeed, frequency, referenceSpeed, boundaryTransmission, result, false);
    }

    private boolean evaluateComplex(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, ReceptionSeed seed, double frequency, double referenceSpeed, boolean boundaryTransmission, Result result, boolean skipPlanar) {
        busy = true;
        slabProvenRejected = false;
        boolean success = false;
        try {
            success = evaluateCandidate(geometry, resolver, surfaces, source, receiver, seed, frequency, referenceSpeed, boundaryTransmission, result, skipPlanar) && geometry.current() && Double.isFinite(frequency * result.delaySeconds());
            return success;
        } catch (IllegalStateException exception) {
            return false;
        } finally {
            if (!success) result.clear();
            speeds = null;
            localUniform = null;
            localLayers = null;
            path.clear();
            busy = false;
        }
    }

    private boolean evaluateCandidate(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, ReceptionSeed seed, double frequency, double referenceSpeed, boolean boundaryTransmission, Result result, boolean skipPlanar) {
        boolean localPrepared = false;
        if (seed.interactions == null && seed.depth != 0 && !referenceEvaluation && geometry.ships.isEmpty() && !FrequencyMaterialAttenuation.profilingSnapshotPath()) {
            prepareLocalSection(geometry, source, receiver);
            localPrepared = true;
            if (localUniform != null && !anglePhysics && fastUniformReflection(geometry, surfaces, source, receiver, seed, frequency, referenceSpeed, result)) return true;
            if (localLayers != null && !skipPlanar) {
                if (planarJoint == null) planarJoint = new PlanarJointWorkspace();
                if (planarJoint.evaluate(geometry, resolver, surfaces, source, receiver, seed, frequency, referenceSpeed, boundaryTransmission, result)) return true;
            }
        }
        return evaluateGeneral(geometry, resolver, surfaces, source, receiver, seed, frequency, referenceSpeed, boundaryTransmission, result, localPrepared);
    }

    private boolean evaluateGeneral(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, ReceptionSeed seed, double frequency, double referenceSpeed, boolean boundaryTransmission, Result result, boolean localPrepared) {
        result.clear();
        try {
            return solve(geometry, resolver, surfaces, source, receiver, seed, frequency, referenceSpeed, boundaryTransmission, result, localPrepared);
        } finally {
            for (int i = 0; i <= seed.depth; i++) {
                var candidate = candidates[i];
                if (candidate != null) {
                    candidate.abort();
                    candidate.clear();
                }
            }
            Arrays.fill(before, null);
            Arrays.fill(after, null);
            Arrays.fill(solvedSurfaces, null);
            first = last = null;
            lossLookup = null;
            accumulation.end();
        }
    }

    private boolean fastUniformReflection(Geometry geometry, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, ReceptionSeed seed, double frequency, double referenceSpeed, Result result) {
        if (surfaces == null) return false;
        long started = profile == null ? 0L : System.nanoTime();
        int count = seed.depth;
        double ax = source.x, ay = source.y, az = source.z;
        for (int i = 0; i < count; i++) {
            double bx = seed.x(i), by = seed.y(i), bz = seed.z(i);
            if (!geometry.contains(bx, by, bz) || !localLeg(ax, ay, az, bx, by, bz) || ax == bx && ay == by && az == bz) return false;
            if ((planes[i] = seed.plane(surfaces, i)) < 0) return false;
            ax = bx; ay = by; az = bz;
        }
        if (!localLeg(ax, ay, az, receiver.x, receiver.y, receiver.z) || ax == receiver.x && ay == receiver.y && az == receiver.z) return false;
        double speed = FrequencyMaterialRules.captureRefractionSpeeds().speed(localUniform.material(), referenceSpeed);
        if (!(speed > 0.0 && Double.isFinite(speed))) return false;
        if (profile != null) {
            long now = System.nanoTime();
            profile.seedNanos += now - started;
            started = now;
        }
        if (planarJoint != null) planarJoint.configured = false;
        boolean reused = mixed.beginReconfiguration(count);
        for (int i = 0; i < count; i++) {
            var surface = surfaces.jointPlaneReference(planes[i]);
            var c = surface.center();
            var n = surface.normal();
            reused &= mixed.setSpeedIfChanged(i, speed);
            reused &= mixed.setInterfaceIfChanged(i, c.x(), c.y(), c.z(), n.x(), n.y(), n.z(), true);
        }
        reused &= mixed.setSpeedIfChanged(count, speed);
        if (profile != null) {
            long now = System.nanoTime();
            profile.preparationNanos += now - started;
            started = now;
        }
        if (profile != null) profile.solving(1, 1, false);
        if (!mixed.solveInto(source.x, source.y, source.z, receiver.x, receiver.y, receiver.z, path) || path.count() != count) return false;
        if (profile != null) {
            long now = System.nanoTime();
            profile.solverNanos += now - started;
            started = now;
        }
        result.prepare(count);
        ax = source.x; ay = source.y; az = source.z;
        double distance = 0.0, coefficient = 1.0;
        for (int i = 0; i < count; i++) {
            double x = path.x(i), y = path.y(i), z = path.z(i);
            var face = surfaces.jointFaceAt(planes[i], x, y, z);
            if (face == null) return false;
            var surface = surfaces.jointPlaneReference(planes[i]);
            var c = surface.center();
            var n = surface.normal();
            if (Math.abs(n.x()) == 1.0) x = c.x();
            else if (Math.abs(n.y()) == 1.0) y = c.y();
            else if (Math.abs(n.z()) == 1.0) z = c.z();
            if (!geometry.contains(x, y, z) || !localLeg(ax, ay, az, x, y, z)) return false;
            double length = MaterialAttenuationMath.distanceMeters(x - ax, y - ay, z - az);
            if (!(length > 0.0 && Double.isFinite(length))) return false;
            distance += length;
            var actual = face.surface();
            var normal = actual.normal();
            var center = actual.center();
            double side = Math.fma(ax - center.x(), normal.x(), Math.fma(ay - center.y(), normal.y(), (az - center.z()) * normal.z()));
            coefficient *= actual.materialInterface() && side > 0.0 ? -actual.reflectionCoefficient() : actual.reflectionCoefficient();
            int offset = i * 3;
            result.coordinates[offset] = x;
            result.coordinates[offset + 1] = y;
            result.coordinates[offset + 2] = z;
            result.reflections[i] = true;
            ax = x; ay = y; az = z;
        }
        if (!localLeg(ax, ay, az, receiver.x, receiver.y, receiver.z)) return false;
        double length = MaterialAttenuationMath.distanceMeters(receiver.x - ax, receiver.y - ay, receiver.z - az);
        if (!(length > 0.0 && Double.isFinite(length))) return false;
        distance += length;
        if (profile != null) {
            long now = System.nanoTime();
            profile.validationNanos += now - started;
            started = now;
        }
        double loss = geometry.snapshot.enabled() && localUniform.lossDbPerMeter() != 0.0 ? FrequencyMaterialAttenuation.uniformLoss(localUniform, FrequencyMaterialRules.frequencyLossLookup(frequency)) * distance : 0.0;
        if (profile != null) profile.evaluationNanos += System.nanoTime() - started;
        result.provenLegs = count + 1;
        result.preparedGeometryReused = reused;
        return result.finish(count, distance, distance / speed, loss, 1.0, coefficient);
    }

    boolean evaluateReference(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, List<WavePathSolver.Bounce> bounces, double frequency, double referenceSpeed, boolean boundaryTransmission, Result result) {
        if (busy || referenceEvaluation) throw new IllegalStateException("Joint path workspace is already in use");
        referenceEvaluation = true;
        try {
            return evaluate(geometry, resolver, surfaces, source, receiver, bounces, frequency, referenceSpeed, boundaryTransmission, result);
        } finally {
            referenceEvaluation = false;
        }
    }

    boolean evaluatePhysicsReference(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, List<WavePathSolver.Bounce> bounces, double frequency, double referenceSpeed, boolean boundaryTransmission, FrequencyMotionSnapshot transmitterMotion, FrequencyMotionSnapshot receiverMotion, Result result) {
        if (busy || referenceEvaluation) throw new IllegalStateException("Joint path workspace is already in use");
        referenceEvaluation = true;
        try {
            return evaluatePhysics(geometry, resolver, surfaces, source, receiver, bounces, frequency, referenceSpeed, boundaryTransmission, transmitterMotion, receiverMotion, result);
        } finally {
            referenceEvaluation = false;
        }
    }

    int evaluateReceivers(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3[] receivers, List<? extends List<WavePathSolver.Bounce>> bounces, double frequency, double referenceSpeed, boolean boundaryTransmission, Result[] results) {
        return evaluateReceivers(geometry, resolver, surfaces, source, receivers, bounces, frequency, referenceSpeed, boundaryTransmission, WavePathSolver.MAX_REFLECTION_BOUNCES, false, null, null, results);
    }

    int evaluateReceivers(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3[] receivers, List<? extends List<WavePathSolver.Bounce>> bounces, double frequency, double referenceSpeed, boolean boundaryTransmission, int maxBounces, boolean physical, FrequencyMotionSnapshot transmitterMotion, FrequencyMotionSnapshot[] receiverMotions, Result[] results) {
        if (busy || combining || anglePhysics || referenceEvaluation) throw new IllegalStateException("Joint path workspace is already in use");
        if (receivers.length != bounces.size() || receivers.length != results.length || receiverMotions != null && receiverMotions.length != receivers.length) throw new IllegalArgumentException("Mismatched joint receiver buffers");
        for (var result : results) result.clear();
        if (!(frequency > 0.0 && Double.isFinite(frequency) && referenceSpeed > 0.0 && Double.isFinite(referenceSpeed)) || maxBounces < 0 || maxBounces > WavePathSolver.MAX_REFLECTION_BOUNCES || !geometry.current() || !geometry.contains(source)) return 0;
        if ((transmitterMotion == null) != (receiverMotions == null) || transmitterMotion != null && (!physical || !samePosition(source, transmitterMotion))) return 0;
        boolean groupable = surfaces != null && geometry.ships.isEmpty() && !FrequencyMaterialAttenuation.profilingSnapshotPath();
        int accepted = 0;
        int index = 0;
        while (index < receivers.length) {
            if (!validBatchLane(receivers, bounces, receiverMotions, index, maxBounces)) {
                index++;
                continue;
            }
            int end = index;
            if (groupable && !bounces.get(index).isEmpty()) {
                if (planarJoint == null) planarJoint = new PlanarJointWorkspace();
                busy = true;
                try {
                    if (planarJoint.begin(geometry, resolver, source, frequency, referenceSpeed, boundaryTransmission) && planarJoint.inspect(geometry, surfaces, source, receivers[index], bounces.get(index))) {
                        planarJoint.configure(surfaces);
                        end = index + 1;
                        int limit = Math.min(receivers.length, index + PlanarJointWorkspace.BATCH_SIZE);
                        while (end < limit && validBatchLane(receivers, bounces, receiverMotions, end, maxBounces) && planarJoint.inspect(geometry, surfaces, source, receivers[end], bounces.get(end)) && planarJoint.sameTopology()) end++;
                        anglePhysics = physical;
                        angleTransmission = physical && boundaryTransmission;
                        planarJoint.solveBatch(geometry, resolver, surfaces, source, receivers, index, end, frequency, transmitterMotion, receiverMotions, results);
                    }
                } catch (IllegalStateException | IllegalArgumentException exception) {
                    for (int i = index; i < end; i++) results[i].clear();
                    planarJoint.configured = false;
                } finally {
                    anglePhysics = angleTransmission = false;
                    motionSource = motionReceiver = null;
                    speeds = null;
                    busy = false;
                }
            }
            end = Math.max(index + 1, end);
            for (int i = index; i < end; i++) {
                if (!results[i].valid()) {
                    if (physical) evaluatePhysics(geometry, resolver, surfaces, source, receivers[i], bounces.get(i), frequency, referenceSpeed, boundaryTransmission, transmitterMotion, receiverMotions == null ? null : receiverMotions[i], results[i]);
                    else evaluate(geometry, resolver, surfaces, source, receivers[i], bounces.get(i), frequency, referenceSpeed, boundaryTransmission, results[i]);
                }
                if (results[i].valid()) accepted++;
            }
            index = end;
        }
        if (!geometry.current()) {
            for (var result : results) result.clear();
            return 0;
        }
        return accepted;
    }

    private static boolean validBatchLane(Vec3[] receivers, List<? extends List<WavePathSolver.Bounce>> bounces, FrequencyMotionSnapshot[] motions, int index, int maxBounces) {
        var lane = bounces.get(index);
        return lane != null && lane.size() <= maxBounces && (motions == null || motions[index] != null && samePosition(receivers[index], motions[index]));
    }

    private boolean evaluateUniform(FrequencyMaterialWorldSnapshot snapshot, FrequencyMaterialSectionSnapshot.Cell uniform, double distance, double frequency, double referenceSpeed, Result result) {
        double speed = FrequencyMaterialRules.captureRefractionSpeeds().speed(uniform.material(), referenceSpeed);
        if (!(speed > 0.0 && Double.isFinite(speed))) return false;
        double loss = snapshot.enabled() && uniform.lossDbPerMeter() != 0.0 ? FrequencyMaterialAttenuation.uniformLoss(uniform, FrequencyMaterialRules.frequencyLossLookup(frequency)) * distance : 0.0;
        if (motionSource != null) {
            prepareMotion(0);
            motionSpeeds[0] = speed;
        }
        return result.finishUniform(distance, distance / speed, loss);
    }

    private boolean evaluatePlanarDirect(Geometry geometry, MinecraftWaveMediumResolver resolver, FrequencyMaterialSectionSnapshot.LayerRuns layers, Vec3 source, Vec3 receiver, double distance, double frequency, double referenceSpeed, boolean boundaryTransmission, Result result) {
        var snapshot = geometry.snapshot;
        if (planar == null) planar = new MinecraftCombinedWavePath.PlanarWorkspace();
        if (planarResult == null) planarResult = new MinecraftRefractedWavePath.Result();
        if (!planar.evaluatePhysical(snapshot, layers, resolver, source, receiver, frequency, referenceSpeed, distance, boundaryTransmission && !anglePhysics, parallel, path, planarResult)) return false;
        int count = planarResult.crossingCount();
        result.prepare(count);
        if (geometry.world != null) {
            int axis = layers.axis;
            double from = axis == 1 ? source.x : axis == 2 ? source.y : source.z;
            int base = (int) Math.floor(from) & ~15;
            for (int i = 0; i < count; i++) {
                double x = planarResult.x(i), y = planarResult.y(i), z = planarResult.z(i);
                double plane = axis == 1 ? x : axis == 2 ? y : z;
                int edge = (int) Math.rint(plane) - base;
                if (edge <= 0 || edge >= 16 || !geometry.world.matchesMaterialInterface(axis, plane, x, y, z, layers.cells[edge - 1].material(), layers.cells[edge].material())) return false;
            }
        }
        for (int i = 0; i < count; i++) {
            double x = planarResult.x(i), y = planarResult.y(i), z = planarResult.z(i);
            int offset = i * 3;
            result.coordinates[offset] = x;
            result.coordinates[offset + 1] = y;
            result.coordinates[offset + 2] = z;
            result.reflections[i] = false;
        }
        result.provenLegs = count + 1;
        if (!result.finish(count, planarResult.distance(), planarResult.delaySeconds(), planarResult.attenuationDb(), planarResult.transmittedEnergyFraction(), 1.0)) return false;
        return !anglePhysics || (!boundaryTransmission && motionSource == null) || planarPhysics(layers, resolver, source, receiver, frequency, referenceSpeed, boundaryTransmission, result);
    }

    private boolean planarPhysics(FrequencyMaterialSectionSnapshot.LayerRuns layers, MinecraftWaveMediumResolver resolver, Vec3 source, Vec3 receiver, double frequency, double referenceSpeed, boolean boundaryTransmission, Result result) {
        var speeds = FrequencyMaterialRules.captureRefractionSpeeds();
        if (boundaryTransmission) preparePhysicsMedia(resolver);
        int axis = layers.axis;
        double from = axis == 1 ? source.x : axis == 2 ? source.y : source.z;
        double to = axis == 1 ? receiver.x : axis == 2 ? receiver.y : receiver.z;
        int voxel = (int) Math.floor(from), base = voxel & ~15;
        int first = voxel & 15, last = (int) Math.floor(to) - base;
        boolean forward = to >= from;
        int crossing = 0;
        double energy = 1.0;
        double speed = speeds.speed(layers.cells[first].material(), referenceSpeed);
        prepareMotion(result.count);
        if (motionSource != null) motionSpeeds[0] = speed;
        for (int i = first;;) {
            int edge = forward ? layers.upper[i] : layers.lower[i];
            if (forward ? edge > last : edge <= last) break;
            int following = forward ? edge : edge - 1;
            var a = layers.cells[i].material();
            var b = layers.cells[following].material();
            double nextSpeed = speeds.speed(b, referenceSpeed);
            boolean bends = nextSpeed != speed;
            if (bends && crossing >= result.count) return false;
            if (boundaryTransmission && !a.equals(b)) {
                double firstImpedance = physicsMedia.resolve(a, frequency).impedance(), secondImpedance = physicsMedia.resolve(b, frequency).impedance();
                if (bends) {
                    var normal = WaveInterfaceNormals.cardinal(axis);
                    energy *= crossingTransmission(result, source, receiver, crossing, normal, firstImpedance, secondImpedance);
                } else {
                    energy *= WaveBoundaryMath.transmittance(firstImpedance, secondImpedance);
                }
            }
            if (bends) {
                crossing++;
                if (motionSource != null) motionSpeeds[crossing] = nextSpeed;
            }
            speed = nextSpeed;
            i = following;
        }
        result.transmission = energy;
        return crossing == result.count && Double.isFinite(energy);
    }

    private static double cosine(double dx, double dy, double dz, double length, WavePathGeometry.Point normal) {
        return Math.min(1.0, Math.abs(Math.fma(dx, normal.x(), Math.fma(dy, normal.y(), dz * normal.z()))) / length);
    }

    private static double crossingTransmission(Result result, Vec3 source, Vec3 receiver, int index, WavePathGeometry.Point normal, double firstImpedance, double secondImpedance) {
        int offset = index * 3;
        double x = result.coordinates[offset], y = result.coordinates[offset + 1], z = result.coordinates[offset + 2];
        double dx = x - (index == 0 ? source.x : result.coordinates[offset - 3]), dy = y - (index == 0 ? source.y : result.coordinates[offset - 2]), dz = z - (index == 0 ? source.z : result.coordinates[offset - 1]);
        double ax = (index == result.count - 1 ? receiver.x : result.coordinates[offset + 3]) - x, ay = (index == result.count - 1 ? receiver.y : result.coordinates[offset + 4]) - y, az = (index == result.count - 1 ? receiver.z : result.coordinates[offset + 5]) - z;
        double incident = cosine(dx, dy, dz, MaterialAttenuationMath.distanceMeters(dx, dy, dz), normal);
        double transmitted = cosine(ax, ay, az, MaterialAttenuationMath.distanceMeters(ax, ay, az), normal);
        return WaveBoundaryMath.transmissionAtAngles(firstImpedance, secondImpedance, incident, transmitted);
    }

    private int slabRejection(WavePathSolver.PreparedSurfaces surfaces, int reflections, int count) {
        if (reflections < 2 || count != reflections + 2 || seedCounts[0] != 1 || seedCounts[reflections] != 1) return 0;
        var first = candidates[0];
        var last = candidates[reflections];
        if (!first.worldFace(0) || !last.worldFace(0)) return 0;
        return WaveMixedPathSolver.parallelSlabReflectionRejection(first.chain(), last.chain(), surfaces, planes, reflections, seedStartSpeeds, seedEndSpeeds);
    }

    private boolean solve(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, ReceptionSeed seed, double frequency, double referenceSpeed, boolean boundaryTransmission, Result result, boolean localPrepared) {
        long started = profile == null ? 0L : System.nanoTime();
        if (profile != null) profile.stage = RejectionStage.SEED;
        if (planarJoint != null) planarJoint.configured = false;
        this.referenceSpeed = referenceSpeed;
        speeds = FrequencyMaterialRules.captureRefractionSpeeds();
        lossLookup = geometry.snapshot.enabled() ? FrequencyMaterialRules.frequencyLossLookup(frequency) : null;
        if (!localPrepared) prepareLocalSection(geometry, source, receiver);
        boolean generalized = seed.interactions != null;
        int turns = seed.depth, count = turns;
        double seedLoss = 0.0, seedEnergy = 1.0, seedDistance = 0.0;
        double ax = source.x, ay = source.y, az = source.z;
        ResourceLocation previous = null;
        for (int i = 0; i <= turns; i++) {
            double bx = receiver.x, by = receiver.y, bz = receiver.z;
            if (i < turns) {
                if (generalized && seed.edge(i) != null) planes[i] = -1;
                else if (surfaces == null || (planes[i] = seed.plane(surfaces, i)) < 0) return false;
                bx = seed.x(i); by = seed.y(i); bz = seed.z(i);
            }
            double distance = MaterialAttenuationMath.distanceMeters(bx - ax, by - ay, bz - az);
            if (!(distance > 0.0 && Double.isFinite(distance))) return false;
            if (!geometry.contains(bx, by, bz)) return false;
            var uniform = provenCell(ax, ay, az, bx, by, bz);
            if (uniform != null) {
                ResourceLocation material = uniform.material();
                if (previous != null && !previous.equals(material)) return false;
                double speed = speeds.speed(material, referenceSpeed);
                if (!(speed > 0.0 && Double.isFinite(speed))) return false;
                seedCounts[i] = 0;
                seedStartSpeeds[i] = seedEndSpeeds[i] = speed;
                previous = material;
                if (geometry.snapshot.enabled()) seedLoss += FrequencyMaterialAttenuation.uniformLoss(uniform, lossLookup) * distance;
                result.provenLegs++;
            } else {
                var candidate = candidates[i];
                if (candidate == null) candidates[i] = candidate = new MinecraftRefractionCandidate();
                beginLeg(resolver, frequency, distance, geometry.snapshot.enabled(), boundaryTransmission, false, 0.0);
                var consumer = candidate.begin(ax, ay, az, bx, by, bz, referenceSpeed, this, true);
                boolean complete = collect(geometry, ax, ay, az, bx, by, bz, true, consumer, result);
                candidate.finish(complete && validLeg && endFraction == 1.0);
                if (!candidate.chain().complete() || previous != null && !previous.equals(first)) return false;
                previous = last;
                var chain = candidate.chain();
                seedCounts[i] = chain.boundaryCount();
                seedStartSpeeds[i] = chain.speed(0);
                seedEndSpeeds[i] = chain.speed(seedCounts[i]);
                count += seedCounts[i];
                seedLoss += accumulation.lossDb();
                seedEnergy *= accumulation.boundaries.transmittedEnergyFraction();
            }
            if (anglePhysics) seedEndMaterials[i] = previous;
            seedDistance += distance;
            ax = bx; ay = by; az = bz;
        }
        if (profile != null) {
            long now = System.nanoTime();
            profile.seedNanos += now - started;
            profile.stage = RejectionStage.PREPARATION;
            started = now;
        }
        if (count == 0) {
            if (motionSource != null) {
                prepareMotion(0);
                motionSpeeds[0] = seedStartSpeeds[0];
            }
            return result.finish(0, seedDistance, seedDistance / seedStartSpeeds[0], seedLoss, seedEnergy, 1.0);
        }
        int slab = !generalized && turns >= 2 && count == turns + 2 && geometry.ships.isEmpty() ? slabRejection(surfaces, turns, count) : 0;
        if (slab < 0) {
            slabProvenRejected = true;
            if (profile != null) {
                profile.preparationNanos += System.nanoTime() - started;
                profile.earlySlabRejections++;
                profile.stage = RejectionStage.SLAB_BOUND;
            }
            return false;
        }
        prepare(count, result);
        if (anglePhysics && (angleTransmission || turns != 0)) preparePhysicsMedia(resolver);
        if (turns == 0) {
            var chain = candidates[0].chain();
            for (int j = 0; j < count; j++) setBoundary(j, 0, j);
            segmentSpeeds[count] = chain.speed(count);
            if (profile != null) {
                long now = System.nanoTime();
                profile.preparationNanos += now - started;
                started = now;
            }
            if (profile != null) {
                profile.solving(1, 1, false);
                profile.stage = RejectionStage.SOLVER;
            }
            if (!chain.solveInto(parallel, mixed, path)) return false;
        } else {
            var workspace = movingReuseEnabled && !generalized && !geometry.ships.isEmpty() && count - turns >= 2 && count <= MAX_CACHED_MIXED_INTERFACES ? mixedJointTopology(geometry.ships.get(0).frame.pose(), turns, count) : null;
            var solver = workspace == null ? mixed : workspace.solver;
            boolean reused = solver.beginReconfiguration(count);
            int index = 0;
            ax = source.x; ay = source.y; az = source.z;
            for (int i = 0; i <= turns; i++) {
                double bx = receiver.x, by = receiver.y, bz = receiver.z;
                if (i < turns) {
                    bx = seed.x(i); by = seed.y(i); bz = seed.z(i);
                }
                for (int j = 0; j < seedCounts[i]; j++, index++) {
                    var candidate = candidates[i];
                    var chain = candidate.chain();
                    var n = chain.normal(j);
                    if (n == null) return false;
                    double f = chain.fraction(j);
                    setBoundary(index, i, j);
                    reused &= solver.setSpeedIfChanged(index, segmentSpeeds[index]);
                    double x = Math.fma(bx - ax, f, ax), y = Math.fma(by - ay, f, ay), z = Math.fma(bz - az, f, az);
                    if (candidate.worldFace(j)) {
                        int axis = chain.enteredAxes(j);
                        double plane = chain.cardinalPlane(j), rounded = Math.rint(plane);
                        if (Math.abs(plane - rounded) <= Math.max(1.0e-9, 8.0 * Math.ulp(rounded))) {
                            x = axis == 1 ? rounded : 0.0;
                            y = axis == 2 ? rounded : 0.0;
                            z = axis == 4 ? rounded : 0.0;
                        }
                    } else if (workspace != null) {
                        var anchor = workspace.shipAnchor(index, candidate, j);
                        if (anchor != null) {
                            x = anchor.x;
                            y = anchor.y;
                            z = anchor.z;
                        }
                    }
                    reused &= solver.setInterfaceIfChanged(index, x, y, z, n.x(), n.y(), n.z(), false);
                }
                segmentSpeeds[index] = seedEndSpeeds[i];
                reused &= solver.setSpeedIfChanged(index, segmentSpeeds[index]);
                if (i < turns) {
                    if (segmentSpeeds[index] != seedStartSpeeds[i + 1]) return false;
                    var edge = generalized ? seed.edge(i) : null;
                    if (edge != null) {
                        solver.setDiffractionEdge(index, interactionPoint(geometry, edge, edge.edge().start()), interactionPoint(geometry, edge, edge.edge().end()));
                        reused = false;
                    } else {
                        var surface = surfaces.jointPlaneReference(planes[i]);
                        var c = surface.center();
                        var n = surface.normal();
                        reused &= solver.setInterfaceIfChanged(index, c.x(), c.y(), c.z(), n.x(), n.y(), n.z(), true);
                    }
                    candidateLegs[index] = i;
                    boundaryIndices[index++] = edge == null ? -1 : -2;
                }
                ax = bx; ay = by; az = bz;
            }
            boolean runRejected = !generalized && slab == 0 && geometry.ships.isEmpty() && solver.impossibleCardinalReflectionRun();
            if (profile != null) {
                long now = System.nanoTime();
                profile.preparationNanos += now - started;
                started = now;
            }
            if (runRejected) {
                slabProvenRejected = true;
                if (profile != null) {
                    profile.cardinalRunRejections++;
                    profile.stage = RejectionStage.SLAB_BOUND;
                }
                return false;
            }
            if (profile != null) {
                profile.solving(1, 1, false);
                profile.stage = RejectionStage.SOLVER;
            }
            boolean solved = workspace != null && !solver.parallelInterfaces() ? solver.solveCoherentInto(source.x, source.y, source.z, receiver.x, receiver.y, receiver.z, path) : solver.solveInto(source.x, source.y, source.z, receiver.x, receiver.y, receiver.z, path);
            if (profile != null) {
                if (profile.rejectedByStage != null) profile.generalMixedIterations += solver.iterations();
                if (!solved) {
                    profile.solverNanos += System.nanoTime() - started;
                    if (solver.unfoldedOrderRejected()) {
                        profile.unfoldedOrderRejections++;
                        profile.stage = RejectionStage.UNFOLDED_ORDER;
                    } else if (profile.rejectedByStage != null && profile.firstMixedSolverFailure == null) profile.firstMixedSolverFailure = "tx=" + source + " rx=" + receiver + " reused=" + reused + " coherent=" + (workspace != null && !solver.parallelInterfaces()) + " iterations=" + solver.iterations() + " residual=" + solver.residual() + " " + solver.diagnosticConfiguration();
                }
            }
            if (!solved) return false;
            result.preparedGeometryReused = reused;
        }
        if (profile != null) {
            long now = System.nanoTime();
            profile.solverNanos += now - started;
            profile.stage = RejectionStage.CROSSING;
            started = now;
        }
        if (path.count() != count) return false;
        boolean unchangedSeed = !generalized;
        prepareMotion(count);
        if (motionSource != null) System.arraycopy(segmentSpeeds, 0, motionSpeeds, 0, count + 1);
        for (int i = 0; i < count; i++) {
            double x = path.x(i), y = path.y(i), z = path.z(i);
            int boundary = boundaryIndices[i];
            boolean reflection = boundary == -1;
            boolean diffraction = boundary == -2;
            if (diffraction) {
                var interaction = seed.edge(candidateLegs[i]);
                var edge = interaction.edge();
                var local = localInteractionPoint(geometry, interaction, new WavePathGeometry.Point(x, y, z));
                double position = edgePosition(edge, local);
                if (!edgeInterior(edge, position)) return false;
                var snapped = interactionPoint(geometry, interaction, edge.point(position));
                x = snapped.x(); y = snapped.y(); z = snapped.z();
            } else if (reflection) {
                var face = surfaces.jointFaceAt(planes[candidateLegs[i]], x, y, z);
                if (face == null) return false;
                solvedSurfaces[i] = face.surface();
                if (anglePhysics) solvedFaceIndices[i] = face.index();
                var surface = surfaces.jointPlaneReference(planes[candidateLegs[i]]);
                var normal = surface.normal();
                if (Math.abs(normal.x()) == 1.0) x = surface.center().x();
                else if (Math.abs(normal.y()) == 1.0) y = surface.center().y();
                else if (Math.abs(normal.z()) == 1.0) z = surface.center().z();
            } else {
                var candidate = candidates[candidateLegs[i]];
                if (!geometry.matches(candidate, boundary, x, y, z)) return false;
                if (candidate.worldFace(boundary)) {
                    var chain = candidate.chain();
                    int axis = chain.enteredAxes(boundary);
                    double plane = Math.rint(chain.cardinalPlane(boundary));
                    if (axis == 1) x = plane;
                    else if (axis == 2) y = plane;
                    else if (axis == 4) z = plane;
                }
            }
            if (!geometry.contains(x, y, z)) return false;
            if (motionSource != null) {
                Ship ship = null;
                if (diffraction) {
                    int owner = seed.edge(candidateLegs[i]).shipIndex();
                    if (owner >= 0) ship = geometry.ships.get(owner);
                } else if (reflection) {
                    if (!geometry.ships.isEmpty() && geometry.shipSurfaceEnds == null) return false;
                    ship = geometry.reflectionShip(solvedFaceIndices[i]);
                    if (!geometry.ships.isEmpty() && solvedFaceIndices[i] >= geometry.worldSurfaceCount && ship == null) return false;
                } else {
                    var frame = candidates[candidateLegs[i]].shipFrame(boundary);
                    if (frame != null && (ship = geometry.shipForFrame(frame)) == null) return false;
                }
                if (!crossingMotion(ship, i, x, y, z)) return false;
            }
            if (unchangedSeed) {
                int leg = candidateLegs[i];
                double ex = leg == turns ? receiver.x : seed.x(leg), ey = leg == turns ? receiver.y : seed.y(leg), ez = leg == turns ? receiver.z : seed.z(leg);
                if (reflection) unchangedSeed = x == ex && y == ey && z == ez;
                else {
                    double sx = leg == 0 ? source.x : seed.x(leg - 1), sy = leg == 0 ? source.y : seed.y(leg - 1), sz = leg == 0 ? source.z : seed.z(leg - 1);
                    double f = candidates[leg].chain().fraction(boundary);
                    unchangedSeed = x == Math.fma(ex - sx, f, sx) && y == Math.fma(ey - sy, f, sy) && z == Math.fma(ez - sz, f, sz);
                }
            }
            int offset = i * 3;
            result.coordinates[offset] = x;
            result.coordinates[offset + 1] = y;
            result.coordinates[offset + 2] = z;
            result.reflections[i] = reflection;
        }
        if (profile != null) {
            long now = System.nanoTime();
            profile.validationNanos += now - started;
            profile.stage = RejectionStage.MATERIAL;
            started = now;
        }
        if (generalized) for (int i = 0; i < count; i++) {
            if (boundaryIndices[i] != -2) continue;
            int offset = i * 3;
            var interaction = seed.edge(candidateLegs[i]);
            var previousPoint = i == 0 ? new WavePathGeometry.Point(source.x, source.y, source.z) : new WavePathGeometry.Point(result.coordinates[offset - 3], result.coordinates[offset - 2], result.coordinates[offset - 1]);
            var nextPoint = i == count - 1 ? new WavePathGeometry.Point(receiver.x, receiver.y, receiver.z) : new WavePathGeometry.Point(result.coordinates[offset + 3], result.coordinates[offset + 4], result.coordinates[offset + 5]);
            if (!WaveDiffractionPaths.shadow(interaction.edge(), localInteractionPoint(geometry, interaction, previousPoint), localInteractionPoint(geometry, interaction, nextPoint))) return false;
        }
        result.count = count;
        double distance = 0.0, delay = 0.0, loss = unchangedSeed ? seedLoss : 0.0, energy = unchangedSeed ? seedEnergy : 1.0, coefficient = 1.0, phase = 0.0;
        ax = source.x; ay = source.y; az = source.z;
        previous = null;
        for (int i = 0; i <= count; i++) {
            int offset = i * 3;
            double bx = i == count ? receiver.x : result.coordinates[offset], by = i == count ? receiver.y : result.coordinates[offset + 1], bz = i == count ? receiver.z : result.coordinates[offset + 2];
            double length = MaterialAttenuationMath.distanceMeters(bx - ax, by - ay, bz - az);
            if (!(length > 0.0 && Double.isFinite(length))) return false;
            if (!unchangedSeed) {
                var uniform = provenCell(ax, ay, az, bx, by, bz);
                if (uniform != null) {
                    first = last = uniform.material();
                    if (speeds.speed(first, referenceSpeed) != segmentSpeeds[i]) return false;
                    if (geometry.snapshot.enabled()) loss += FrequencyMaterialAttenuation.uniformLoss(uniform, lossLookup) * length;
                    accumulation.beginBoundaries(resolver, frequency, boundaryTransmission, false);
                    result.provenLegs++;
                } else {
                    beginLeg(resolver, frequency, length, geometry.snapshot.enabled(), boundaryTransmission, true, segmentSpeeds[i]);
                    if (!collect(geometry, ax, ay, az, bx, by, bz, false, this, result) || !validLeg || endFraction != 1.0) return false;
                    energy *= accumulation.boundaries.transmittedEnergyFraction();
                    loss += accumulation.lossDb();
                }
                if (i > 0) {
                    if (boundaryIndices[i - 1] < 0) {
                        if (!previous.equals(first) || boundaryIndices[i - 1] == -2 && !FrequencyMaterialClassifier.AIR.equals(first)) return false;
                    } else {
                        if (!after[i - 1].equals(first)) return false;
                        if (!anglePhysics) {
                            accumulation.boundaries.reset();
                            accumulation.cross(previous, first);
                            energy *= accumulation.boundaries.transmittedEnergyFraction();
                        }
                    }
                }
                previous = last;
            }
            if (i < count) {
                if (boundaryIndices[i] == -2) {
                    if (!FrequencyMaterialClassifier.AIR.equals(last)) return false;
                } else if (boundaryIndices[i] == -1) {
                    var surface = solvedSurfaces[i];
                    var n = surface.normal();
                    var c = surface.center();
                    double side = Math.fma(ax - c.x(), n.x(), Math.fma(ay - c.y(), n.y(), (az - c.z()) * n.z()));
                    if (anglePhysics) {
                        double amplitude = surface.materialInterface() && side > 0.0 ? -surface.reflectionCoefficient() : surface.reflectionCoefficient();
                        if (surface.materialInterface()) {
                            var incident = unchangedSeed ? seedEndMaterials[candidateLegs[i]] : last;
                            if (!evaluateReflection(geometry, surface, solvedFaceIndices[i], incident, side, bx, by, bz, cosine(bx - ax, by - ay, bz - az, length, n), frequency, segmentSpeeds[i])) return false;
                            coefficient *= reflectionPhysics.magnitude();
                            phase += reflectionPhysics.phaseRadians();
                            if (reflectionPhysics.totalInternalReflection()) result.totalInternalReflections++;
                        } else {
                            coefficient *= Math.abs(amplitude);
                            if (amplitude < 0.0) phase += Math.PI;
                        }
                    } else {
                        coefficient *= surface.materialInterface() && side > 0.0 ? -surface.reflectionCoefficient() : surface.reflectionCoefficient();
                    }
                } else {
                    if (!unchangedSeed && !before[i].equals(last)) return false;
                    if (angleTransmission) {
                        var normal = candidates[candidateLegs[i]].chain().normal(boundaryIndices[i]);
                        energy *= crossingTransmission(result, source, receiver, i, normal, physicsMedia.resolve(before[i], frequency).impedance(), physicsMedia.resolve(after[i], frequency).impedance());
                    }
                }
            }
            distance += length;
            delay += length / segmentSpeeds[i];
            ax = bx; ay = by; az = bz;
        }
        if (profile != null) {
            profile.evaluationNanos += System.nanoTime() - started;
            profile.stage = RejectionStage.FINAL;
        }
        if (!result.finish(count, distance, delay, loss, energy, coefficient)) return false;
        if (anglePhysics) {
            result.reflectionPhase = phase % (2.0 * Math.PI);
            result.reflection = result.reflectionPhase == 0.0 ? coefficient : result.reflectionPhase == Math.PI ? -coefficient : coefficient * Math.cos(result.reflectionPhase);
        }
        return true;
    }

    private boolean evaluateReflection(Geometry geometry, WavePathSolver.Surface surface, int index, ResourceLocation incident, double side, double crossingX, double crossingY, double crossingZ, double cosine, double frequency, double incidentSpeed) {
        if (incident == null || side == 0.0 || !geometry.ships.isEmpty() && geometry.shipSurfaceEnds == null) return false;
        Ship ship = geometry.reflectionShip(index);
        if (!geometry.ships.isEmpty() && index >= geometry.worldSurfaceCount && ship == null) return false;
        var center = surface.center();
        var normal = surface.normal();
        int axis = -1;
        boolean aligned = false;
        double x = center.x(), y = center.y(), z = center.z();
        if (ship == null) {
            if (Math.abs(normal.x()) == 1.0) { axis = 0; aligned = normal.x() > 0.0; }
            else if (Math.abs(normal.y()) == 1.0) { axis = 1; aligned = normal.y() > 0.0; }
            else if (Math.abs(normal.z()) == 1.0) { axis = 2; aligned = normal.z() > 0.0; }
        } else {
            if (physicsScratch == null) physicsScratch = new Vector3d();
            physicsScratch.set(x, y, z);
            ship.frame.pose().transformPositionInverse(physicsScratch);
            x = physicsScratch.x; y = physicsScratch.y; z = physicsScratch.z;
            for (int i = 0; i < 3; i++) {
                var n = ship.normals[i];
                if (n == null) return false;
                double dot = Math.fma(n.x(), normal.x(), Math.fma(n.y(), normal.y(), n.z() * normal.z()));
                if (Math.abs(dot) >= 1.0 - 1.0e-6) { axis = i; aligned = dot > 0.0; break; }
            }
        }
        if (axis < 0) return false;
        double plane = axis == 0 ? x : axis == 1 ? y : z;
        if (Math.abs(plane - Math.rint(plane)) > Math.max(1.0e-8, 8.0 * Math.ulp(plane))) return false;
        int px = axis == 0 ? (int) Math.rint(x) : (int) Math.floor(x), py = axis == 1 ? (int) Math.rint(y) : (int) Math.floor(y), pz = axis == 2 ? (int) Math.rint(z) : (int) Math.floor(z);
        int nx = px - (axis == 0 ? 1 : 0), ny = py - (axis == 1 ? 1 : 0), nz = pz - (axis == 2 ? 1 : 0);
        var entry = ship == null ? geometry.world : ship.geometry;
        var negative = entry == null ? WaveMaterialGeometry.material(geometry.snapshot, nx, ny, nz) : entry.materialAt(nx, ny, nz);
        var positive = entry == null ? WaveMaterialGeometry.material(geometry.snapshot, px, py, pz) : entry.materialAt(px, py, pz);
        if (negative == null || positive == null || negative.equals(positive)) return false;
        if (ship != null) {
            physicsScratch.set(crossingX, crossingY, crossingZ);
            ship.frame.pose().transformPositionInverse(physicsScratch);
            crossingX = physicsScratch.x; crossingY = physicsScratch.y; crossingZ = physicsScratch.z;
        }
        int axisMask = 1 << axis;
        if (!(entry == null ? WaveMaterialGeometry.matchesMaterialInterface(geometry.snapshot, axisMask, plane, crossingX, crossingY, crossingZ, negative, positive) : entry.matchesMaterialInterface(axisMask, plane, crossingX, crossingY, crossingZ, negative, positive))) return false;
        boolean positiveSide = (side > 0.0) == aligned;
        var from = positiveSide ? positive : negative;
        var to = positiveSide ? negative : positive;
        if (!incident.equals(from) || speeds.speed(from, referenceSpeed) != incidentSpeed) return false;
        if (reflectionPhysics == null) reflectionPhysics = new WaveBoundaryMath.Reflection();
        reflectionPhysics.evaluate(physicsMedia.resolve(from, frequency).impedance(), physicsMedia.resolve(to, frequency).impedance(), incidentSpeed, speeds.speed(to, referenceSpeed), cosine);
        return true;
    }

    private final class PlanarJointWorkspace {
        static final int BATCH_SIZE = 128;
        private static final int MAX_SEEDS = WavePathSolver.MAX_REFLECTION_BOUNCES + 1;
        private static final int MAX_CROSSINGS = MAX_SEEDS * 15 + MAX_SEEDS - 1;
        private final int[] firstRuns = new int[MAX_SEEDS], lastRuns = new int[MAX_SEEDS], reflectionPlanes = new int[MAX_SEEDS - 1];
        private final int[] nextFirstRuns = new int[MAX_SEEDS], nextLastRuns = new int[MAX_SEEDS], nextReflectionPlanes = new int[MAX_SEEDS - 1];
        private final WavePathSolver.Surface[] references = new WavePathSolver.Surface[MAX_SEEDS - 1], nextReferences = new WavePathSolver.Surface[MAX_SEEDS - 1];
        private final int[] runs = new int[MAX_CROSSINGS + 1], edges = new int[MAX_CROSSINGS], facePlanes = new int[MAX_CROSSINGS];
        private final double[] lower = new double[MAX_CROSSINGS + 1], upper = new double[MAX_CROSSINGS + 1], legSpeeds = new double[MAX_CROSSINGS + 1], legLosses = new double[MAX_CROSSINGS + 1];
        private final WavePathSolver.Surface[] faces = new WavePathSolver.Surface[MAX_CROSSINGS];
        private final int[] faceIndices = new int[MAX_CROSSINGS], snapAxes = new int[MAX_CROSSINGS];
        private final double[] snapCoordinates = new double[MAX_CROSSINGS], snapTolerances = new double[MAX_CROSSINGS];
        private FrequencyMaterialSectionSnapshot.LayerRuns layers;
        private FrequencyMaterialRules.RefractionSpeeds preparedSpeeds;
        private MinecraftWaveMediumResolver preparedResolver;
        private long revision;
        private double frequency, propagationSpeed, normalEnergy, normalEnergyRoot;
        private double minX, minY, minZ, maxX, maxY, maxZ;
        private double proofMinX, proofMinY, proofMinZ, proofMaxX, proofMaxY, proofMaxZ;
        private boolean materialProof;
        private WaveMaterialGeometryCache.Bounds materialProofBounds;
        private int equalSpeedEdges, materialEdges;
        private int baseX, baseY, baseZ, axis, base, count, reflections, nextReflections;
        private boolean boundaryTransmission, attenuation, configured, reused, mathReused;
        private double[] receiverX, receiverY, receiverZ;
        private WaveParallelPathSolver.Path[] batchPaths;
        private final WaveMixedPathSolver solver;
        private int cachedTopologyHash;

        PlanarJointWorkspace() { this(mixed); }

        PlanarJointWorkspace(WaveMixedPathSolver solver) { this.solver = solver; }

        boolean samePreparation(PlanarJointWorkspace other) {
            return configured && layers == other.layers && baseX == other.baseX && baseY == other.baseY && baseZ == other.baseZ && preparedSpeeds == other.preparedSpeeds && preparedResolver == other.preparedResolver && revision == other.revision && frequency == other.frequency && propagationSpeed == other.propagationSpeed && boundaryTransmission == other.boundaryTransmission && attenuation == other.attenuation;
        }

        void copyInspected(PlanarJointWorkspace other) {
            nextReflections = other.nextReflections;
            System.arraycopy(other.nextFirstRuns, 0, nextFirstRuns, 0, nextReflections + 1);
            System.arraycopy(other.nextLastRuns, 0, nextLastRuns, 0, nextReflections + 1);
            System.arraycopy(other.nextReflectionPlanes, 0, nextReflectionPlanes, 0, nextReflections);
            System.arraycopy(other.nextReferences, 0, nextReferences, 0, nextReflections);
        }

        boolean begin(Geometry geometry, MinecraftWaveMediumResolver resolver, Vec3 source, double frequency, double propagationSpeed, boolean boundaryTransmission) {
            var snapshot = geometry.snapshot;
            return begin(geometry, resolver, source, frequency, propagationSpeed, boundaryTransmission, snapshot.layerRuns(snapshot.sameSection(source.x, source.y, source.z, source.x, source.y, source.z)));
        }

        private boolean begin(Geometry geometry, MinecraftWaveMediumResolver resolver, Vec3 source, double frequency, double propagationSpeed, boolean boundaryTransmission, FrequencyMaterialSectionSnapshot.LayerRuns nextLayers) {
            var snapshot = geometry.snapshot;
            if (nextLayers == null) return false;
            int x = (int) Math.floor(source.x) & ~15, y = (int) Math.floor(source.y) & ~15, z = (int) Math.floor(source.z) & ~15;
            var speedProfile = FrequencyMaterialRules.captureRefractionSpeeds();
            long currentRevision = FrequencyMaterialRules.revision();
            boolean changed = layers != nextLayers || baseX != x || baseY != y || baseZ != z || preparedSpeeds != speedProfile || preparedResolver != resolver || revision != currentRevision || this.frequency != frequency || this.propagationSpeed != propagationSpeed || this.boundaryTransmission != boundaryTransmission || attenuation != snapshot.enabled();
            if (changed) {
                configured = false;
                layers = nextLayers;
                baseX = x; baseY = y; baseZ = z;
                minX = interiorMinimum(x + layers.minX); minY = interiorMinimum(y + layers.minY); minZ = interiorMinimum(z + layers.minZ);
                maxX = interiorMaximum(x + (layers.maxX - 16)); maxY = interiorMaximum(y + (layers.maxY - 16)); maxZ = interiorMaximum(z + (layers.maxZ - 16));
                axis = layers.axis;
                base = axis == 1 ? x : axis == 2 ? y : z;
                preparedSpeeds = speedProfile;
                preparedResolver = resolver;
                revision = currentRevision;
                this.frequency = frequency;
                this.propagationSpeed = propagationSpeed;
                this.boundaryTransmission = boundaryTransmission;
                attenuation = snapshot.enabled();
            }
            var proof = geometry.world == null ? null : geometry.world.planarProofBounds(snapshot);
            if (changed || materialProofBounds != proof) {
                materialProofBounds = proof;
                materialProof = false;
                if (proof != null) {
                    proofMinX = Math.max(minX, interiorMinimum(proof.minX()));
                    proofMinY = Math.max(minY, interiorMinimum(proof.minY()));
                    proofMinZ = Math.max(minZ, interiorMinimum(proof.minZ()));
                    proofMaxX = Math.min(maxX, proofMaximum(proof.maxX()));
                    proofMaxY = Math.min(maxY, proofMaximum(proof.maxY()));
                    proofMaxZ = Math.min(maxZ, proofMaximum(proof.maxZ()));
                    materialProof = proofMinX < proofMaxX && proofMinY < proofMaxY && proofMinZ < proofMaxZ;
                }
            }

            if (planar == null) planar = new MinecraftCombinedWavePath.PlanarWorkspace();
            if (!planar.prepare(layers, resolver, frequency, propagationSpeed, true, boundaryTransmission)) {
                layers = null;
                configured = false;
                return false;
            }

            if (changed) {
                equalSpeedEdges = materialEdges = 0;
                for (int edge = layers.upper[0]; edge < 16; edge = layers.upper[edge]) {
                    materialEdges |= 1 << edge;
                    if (planar.speedAt(edge - 1) == planar.speedAt(edge)) equalSpeedEdges |= 1 << edge;
                }
            }
            return true;
        }

        private boolean inside(double x, double y, double z) {
            return x > minX && x < maxX && y > minY && y < maxY && z > minZ && z < maxZ;
        }

        private static double interiorMinimum(int base) {
            return Math.max(Integer.MIN_VALUE + 1.0, base + Math.max(1.0e-9, 8.0 * Math.max(Math.ulp((double) base), Math.ulp((double) base + 16.0))));
        }

        private static double interiorMaximum(int base) {
            return Math.min(Integer.MAX_VALUE - 1.0, (double) base + 16.0 - Math.max(1.0e-9, 8.0 * Math.max(Math.ulp((double) base), Math.ulp((double) base + 16.0))));
        }

        private static double proofMaximum(int cell) {
            double edge = (double) cell + 1.0;
            return Math.min(Integer.MAX_VALUE - 1.0, edge - Math.max(1.0e-9, 8.0 * Math.ulp(edge)));
        }

        private boolean provesMaterialInterface(double plane, double x, double y, double z, int edge) {
            if (!materialProof || !Double.isFinite(coordinate(x, y, z)) || layers.cells[edge - 1].material().equals(layers.cells[edge].material())) return false;
            if (axis == 1) x = plane;
            else if (axis == 2) y = plane;
            else z = plane;
            return x > proofMinX && x < proofMaxX && y > proofMinY && y < proofMaxY && z > proofMinZ && z < proofMaxZ;
        }

        private double coordinate(double x, double y, double z) { return axis == 1 ? x : axis == 2 ? y : z; }

        private int interiorRun(double from, double to) {
            int voxel = (int) Math.floor(from);
            if (to < from && from == voxel) voxel--;
            return layers.lower[voxel - base];
        }

        boolean inspect(Geometry geometry, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, List<WavePathSolver.Bounce> bounces) {
            return inspect(geometry, surfaces, source, receiver, bounces, null, false);
        }

        boolean inspect(Geometry geometry, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, List<WavePathSolver.Bounce> bounces, ReceptionSeed seed, boolean trustSelectedFace) {
            nextReflections = seed == null ? bounces.size() : seed.depth;
            if (nextReflections == 0 || nextReflections >= MAX_SEEDS || surfaces == null || !inside(source.x, source.y, source.z) || !inside(receiver.x, receiver.y, receiver.z) || !geometry.contains(receiver)) return false;
            double ax = source.x, ay = source.y, az = source.z;
            int previous = -1;
            for (int leg = 0; leg <= nextReflections; leg++) {
                double bx = receiver.x, by = receiver.y, bz = receiver.z;
                if (leg < nextReflections) {
                    int plane;
                    if (seed == null) {
                        var bounce = bounces.get(leg);
                        var p = bounce.point();
                        bx = p.x(); by = p.y(); bz = p.z();
                        plane = surfaces.jointPlaneIndex(bounce);
                    } else {
                        int offset = leg * 3;
                        bx = seed.points[offset]; by = seed.points[offset + 1]; bz = seed.points[offset + 2];
                        plane = surfaces.jointPlaneIndex(seed.indices[leg], bx, by, bz, trustSelectedFace && seed.selected);
                    }
                    if (plane < 0 || !inside(bx, by, bz) || !geometry.contains(bx, by, bz)) return false;
                    nextReflectionPlanes[leg] = plane;
                    nextReferences[leg] = surfaces.jointPlaneReference(plane);
                }
                double dx = bx - ax, dy = by - ay, dz = bz - az;
                if (dx == 0.0 && dy == 0.0 && dz == 0.0) return false;
                double from = coordinate(ax, ay, az), to = coordinate(bx, by, bz), direction = to - from;
                int first = interiorRun(from, to), last = interiorRun(to, from);
                if (previous != -1 && previous != first) return false;
                nextFirstRuns[leg] = first;
                nextLastRuns[leg] = last;
                if (first != last) {
                    int low = Math.min(first, last), high = Math.max(first, last);
                    int crossings = materialEdges & ((1 << (high + 1)) - (1 << (low + 1)));
                    if ((crossings & equalSpeedEdges) != 0) return false;
                    double inverse = 1.0 / direction;
                    while (crossings != 0) {
                        int edge = direction > 0.0 ? Integer.numberOfTrailingZeros(crossings) : 31 - Integer.numberOfLeadingZeros(crossings);
                        double fraction = FrequencyMaterialAttenuation.boundaryTime(base + edge - from, direction, inverse);
                        if (!(fraction > 0.0 && fraction < 1.0) || (axis != 1 && FrequencyMaterialAttenuation.nearVoxelPlane(ax, dx, fraction)) || (axis != 2 && FrequencyMaterialAttenuation.nearVoxelPlane(ay, dy, fraction)) || (axis != 4 && FrequencyMaterialAttenuation.nearVoxelPlane(az, dz, fraction))) return false;
                        crossings &= ~(1 << edge);
                    }
                }
                previous = last;
                ax = bx; ay = by; az = bz;
            }
            return true;
        }

        int topologyHash() {
            int hash = nextReflections;
            for (int i = 0; i <= nextReflections; i++) {
                hash = 31 * hash + nextFirstRuns[i] * 16 + nextLastRuns[i];
                if (i < nextReflections) hash = 31 * hash + nextReflectionPlanes[i];
            }
            return hash ^ (hash >>> 16);
        }

        boolean sameTopology() {
            return configured && sameTopology(reflections, firstRuns, lastRuns, reflectionPlanes, references);
        }

        boolean sameTopology(int reflections, int[] firstRuns, int[] lastRuns, int[] reflectionPlanes, WavePathSolver.Surface[] references) {
            if (reflections != nextReflections) return false;
            for (int i = 0; i <= reflections; i++) {
                if (firstRuns[i] != nextFirstRuns[i] || lastRuns[i] != nextLastRuns[i]) return false;
                if (i < reflections && (reflectionPlanes[i] != nextReflectionPlanes[i] || !references[i].equals(nextReferences[i]))) return false;
            }
            return true;
        }

        void configure(WavePathSolver.PreparedSurfaces surfaces) {
            reused = sameTopology();
            if (reused) {
                mathReused = true;
                return;
            }

            configured = false;
            reflections = nextReflections;
            count = 0;
            normalEnergy = 1.0;
            for (int i = 0; i <= reflections; i++) {
                int run = firstRuns[i] = nextFirstRuns[i], last = lastRuns[i] = nextLastRuns[i];
                boolean forward = run < last;
                for (; run != last;) {
                    runs[count] = run;
                    int edge = forward ? layers.upper[run] : layers.lower[run];
                    edges[count] = edge;
                    facePlanes[count++] = -1;
                    if (boundaryTransmission) normalEnergy *= planar.transmissionAt(edge);
                    run = forward ? edge : layers.lower[edge - 1];
                }
                runs[count] = run;
                if (i < reflections) {
                    reflectionPlanes[i] = nextReflectionPlanes[i];
                    references[i] = nextReferences[i];
                    edges[count] = -1;
                    facePlanes[count++] = reflectionPlanes[i];
                }
            }
            normalEnergyRoot = Math.sqrt(normalEnergy);
            mathReused = solver.beginReconfiguration(count);
            for (int i = 0; i <= count; i++) {
                int run = runs[i];
                lower[i] = base + layers.lower[run];
                upper[i] = base + layers.upper[run];
                legSpeeds[i] = planar.speedAt(run);
                legLosses[i] = attenuation ? planar.lossAt(run) : 0.0;
                mathReused &= solver.setSpeedIfChanged(i, legSpeeds[i]);
                if (i == count) break;
                if (facePlanes[i] >= 0) {
                    var surface = surfaces.jointPlaneReference(facePlanes[i]);
                    var c = surface.center();
                    var n = surface.normal();
                    mathReused &= solver.setInterfaceIfChanged(i, c.x(), c.y(), c.z(), n.x(), n.y(), n.z(), true);
                    int snapAxis = Math.abs(n.x()) == 1.0 ? 1 : Math.abs(n.y()) == 1.0 ? 2 : Math.abs(n.z()) == 1.0 ? 4 : 0;
                    snapAxes[i] = snapAxis;
                    snapCoordinates[i] = snapAxis == 1 ? c.x() : snapAxis == 2 ? c.y() : c.z();
                } else {
                    double plane = base + edges[i];
                    snapAxes[i] = axis;
                    snapCoordinates[i] = plane;
                    snapTolerances[i] = Math.max(1.0e-9, 8.0 * Math.ulp(plane));
                    mathReused &= solver.setInterfaceIfChanged(i, axis == 1 ? plane : 0.0, axis == 2 ? plane : 0.0, axis == 4 ? plane : 0.0, axis == 1 ? 1.0 : 0.0, axis == 2 ? 1.0 : 0.0, axis == 4 ? 1.0 : 0.0, false);
                }
            }
            configured = true;
        }

        boolean evaluate(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, ReceptionSeed seed, double frequency, double propagationSpeed, boolean boundaryTransmission, Result result) {
            long started = profile == null ? 0L : System.nanoTime();
            if (!begin(geometry, resolver, source, frequency, propagationSpeed, boundaryTransmission, localLayers) || !inspect(geometry, surfaces, source, receiver, null, seed, false)) return false;
            if (profile != null) {
                long now = System.nanoTime();
                profile.seedNanos += now - started;
                started = now;
            }
            PlanarJointWorkspace prepared = this;
            if (anglePhysics && (moving(motionSource) || moving(motionReceiver)) && movingReuseAllowed(geometry, surfaces)) {
                var cached = movingTopology(this, geometry, resolver, surfaces, source, frequency, propagationSpeed, boundaryTransmission);
                if (cached != null) prepared = cached;
            }
            if (prepared == this) configure(surfaces);
            if (profile != null) {
                long now = System.nanoTime();
                profile.preparationNanos += now - started;
                started = now;
            }
            if (profile != null) profile.solving(1, 1, false);
            if (!prepared.solver.solveInto(source.x, source.y, source.z, receiver.x, receiver.y, receiver.z, path)) return false;
            if (profile != null) profile.solverNanos += System.nanoTime() - started;
            boolean success = prepared.finish(geometry, resolver, surfaces, source, receiver, path, frequency, result);
            if (success && profile != null) profile.planarPaths++;
            return success;
        }

        void solveBatch(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3[] receivers, int from, int to, double frequency, FrequencyMotionSnapshot transmitterMotion, FrequencyMotionSnapshot[] receiverMotions, Result[] results) {
            int size = to - from;
            if (size == 1) {
                var receiver = receivers[from];
                var result = results[from];
                long started = profile == null ? 0L : System.nanoTime();
                if (profile != null) profile.solving(1, 1, false);
                boolean solved = solver.solveInto(source.x, source.y, source.z, receiver.x, receiver.y, receiver.z, path);
                if (profile != null) profile.solverNanos += System.nanoTime() - started;
                motionSource = transmitterMotion;
                motionReceiver = receiverMotions == null ? null : receiverMotions[from];
                if (!solved || !finish(geometry, resolver, surfaces, source, receiver, path, frequency, result)) result.clear();
                else finishBatchLane(geometry, source, receiver, frequency, result, false);
                return;
            }

            long started = profile == null ? 0L : System.nanoTime();
            if (batchPaths == null) {
                receiverX = new double[BATCH_SIZE]; receiverY = new double[BATCH_SIZE]; receiverZ = new double[BATCH_SIZE];
                batchPaths = new WaveParallelPathSolver.Path[BATCH_SIZE];
                for (int i = 0; i < BATCH_SIZE; i++) batchPaths[i] = new WaveParallelPathSolver.Path();
            }
            for (int i = 0; i < size; i++) {
                var receiver = receivers[from + i];
                receiverX[i] = receiver.x; receiverY[i] = receiver.y; receiverZ[i] = receiver.z;
                batchPaths[i].clear();
            }
            boolean shared = size >= 12 || solver.parallelInterfaces();
            if (profile != null) {
                long now = System.nanoTime();
                profile.preparationNanos += now - started;
                started = now;
                profile.solving(shared ? 1 : size, size, shared);
            }
            if (shared) solver.solveReceiversInto(source.x, source.y, source.z, receiverX, receiverY, receiverZ, 0, size, batchPaths);
            else for (int i = 0; i < size; i++) solver.solveInto(source.x, source.y, source.z, receiverX[i], receiverY[i], receiverZ[i], batchPaths[i]);
            if (profile != null) profile.solverNanos += System.nanoTime() - started;
            for (int i = 0; i < size; i++) {
                var result = results[from + i];
                motionSource = transmitterMotion;
                motionReceiver = receiverMotions == null ? null : receiverMotions[from + i];
                if (!finish(geometry, resolver, surfaces, source, receivers[from + i], batchPaths[i], frequency, result)) result.clear();
                else finishBatchLane(geometry, source, receivers[from + i], frequency, result, i != 0);
            }
        }

        private void finishBatchLane(Geometry geometry, Vec3 source, Vec3 receiver, double frequency, Result result, boolean reusedLane) {
            if (!Double.isFinite(frequency * result.delaySeconds())) {
                result.clear();
                return;
            }
            if (anglePhysics) {
                try {
                    if (!finishMotion(geometry, source, receiver, frequency, result)) result.clear();
                } catch (IllegalArgumentException exception) {
                    result.clear();
                }
            }
            if (result.valid()) {
                if (profile != null) profile.planarPaths++;
                if (reusedLane) result.planarTopologyReused = result.preparedGeometryReused = true;
            }
        }

        private boolean finish(Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3 receiver, WaveParallelPathSolver.Path solved, double frequency, Result result) {
            if (solved.count() != count || !Double.isFinite(solved.distance())) return false;
            long started = profile == null ? 0L : System.nanoTime();
            result.prepare(count);
            for (int i = 0; i < count; i++) {
                double x = solved.x(i), y = solved.y(i), z = solved.z(i);
                boolean reflection = facePlanes[i] >= 0;
                if (reflection) {
                    var face = surfaces.jointFaceAt(facePlanes[i], x, y, z);
                    if (face == null) return false;
                    faces[i] = face.surface();
                    faceIndices[i] = face.index();
                } else {
                    int edge = edges[i];
                    double plane = snapCoordinates[i];
                    if (Math.abs(coordinate(x, y, z) - plane) > snapTolerances[i]) return false;
                    if (geometry.world != null && !provesMaterialInterface(plane, x, y, z, edge) && !geometry.world.matchesMaterialInterface(axis, plane, x, y, z, layers.cells[edge - 1].material(), layers.cells[edge].material())) return false;
                }
                int snapAxis = snapAxes[i];
                if (snapAxis == 1) x = snapCoordinates[i];
                else if (snapAxis == 2) y = snapCoordinates[i];
                else if (snapAxis == 4) z = snapCoordinates[i];
                if (!inside(x, y, z) || !geometry.contains(x, y, z)) return false;
                int offset = i * 3;
                result.coordinates[offset] = x; result.coordinates[offset + 1] = y; result.coordinates[offset + 2] = z;
                result.reflections[i] = reflection;
            }
            if (profile != null) {
                long now = System.nanoTime();
                profile.validationNanos += now - started;
                started = now;
            }
            result.count = count;
            double ax = source.x, ay = source.y, az = source.z, distance = 0.0, delay = 0.0, loss = 0.0, coefficient = 1.0, phase = 0.0;
            double energy = anglePhysics ? 1.0 : normalEnergy;
            if (anglePhysics) {
                MinecraftJointWavePath.this.speeds = preparedSpeeds;
                MinecraftJointWavePath.this.referenceSpeed = propagationSpeed;
                preparePhysicsMedia(resolver);
                prepareMotion(count);
                if (motionSource != null) System.arraycopy(legSpeeds, 0, motionSpeeds, 0, count + 1);
            }
            double a = coordinate(ax, ay, az);
            for (int i = 0; i <= count; i++) {
                int offset = i * 3;
                double bx = i == count ? receiver.x : result.coordinates[offset], by = i == count ? receiver.y : result.coordinates[offset + 1], bz = i == count ? receiver.z : result.coordinates[offset + 2];
                double b = coordinate(bx, by, bz);
                if (Math.min(a, b) < lower[i] || Math.max(a, b) > upper[i] || Math.min(a, b) >= upper[i]) return false;
                double length = MaterialAttenuationMath.distanceMeters(bx - ax, by - ay, bz - az);
                if (!(length > 0.0 && Double.isFinite(length))) return false;
                distance += length;
                delay += length / legSpeeds[i];
                loss += legLosses[i] * length;
                if (i < count) {
                    if (facePlanes[i] >= 0) {
                        var surface = faces[i];
                        var c = surface.center();
                        var n = surface.normal();
                        double side = Math.fma(ax - c.x(), n.x(), Math.fma(ay - c.y(), n.y(), (az - c.z()) * n.z()));
                        double amplitude = surface.materialInterface() && side > 0.0 ? -surface.reflectionCoefficient() : surface.reflectionCoefficient();
                        if (!anglePhysics) coefficient *= amplitude;
                        else if (surface.materialInterface()) {
                            if (!evaluateReflection(geometry, surface, faceIndices[i], layers.cells[runs[i]].material(), side, bx, by, bz, cosine(bx - ax, by - ay, bz - az, length, n), frequency, legSpeeds[i])) return false;
                            coefficient *= reflectionPhysics.magnitude();
                            phase += reflectionPhysics.phaseRadians();
                            if (reflectionPhysics.totalInternalReflection()) result.totalInternalReflections++;
                        } else {
                            coefficient *= Math.abs(amplitude);
                            if (amplitude < 0.0) phase += Math.PI;
                        }
                    } else if (angleTransmission) {
                        var normal = WaveInterfaceNormals.cardinal(axis);
                        energy *= crossingTransmission(result, source, receiver, i, normal, physicsMedia.resolve(layers.cells[runs[i]].material(), frequency).impedance(), physicsMedia.resolve(layers.cells[runs[i + 1]].material(), frequency).impedance());
                    }
                }
                ax = bx; ay = by; az = bz; a = b;
            }
            if (profile != null) profile.evaluationNanos += System.nanoTime() - started;
            if (!result.finish(count, distance, delay, loss, energy, coefficient)) return false;
            if (!anglePhysics) result.preparedTransmissionRoot = normalEnergyRoot;
            if (anglePhysics) {
                result.reflectionPhase = phase % (2.0 * Math.PI);
                result.reflection = result.reflectionPhase == 0.0 ? coefficient : result.reflectionPhase == Math.PI ? -coefficient : coefficient * Math.cos(result.reflectionPhase);
            }
            result.provenLegs = count + 1;
            result.planarTopologyReused = reused;
            result.preparedGeometryReused = mathReused;
            return Double.isFinite(frequency * delay);
        }
    }

    private void prepareLocalSection(Geometry geometry, Vec3 source, Vec3 receiver) {
        if (!geometry.ships.isEmpty() || FrequencyMaterialAttenuation.profilingSnapshotPath()) return;
        var snapshot = geometry.snapshot;
        var section = geometry.directSection != null && geometry.containsInterior(source) && geometry.containsInterior(receiver) ? geometry.directSection : snapshot.sameSection(source.x, source.y, source.z, receiver.x, receiver.y, receiver.z);
        if (section == null) return;
        localUniform = snapshot.uniformCell(section);
        localLayers = snapshot.layerRuns(section);
        sectionX = (int) Math.floor(source.x) & ~15;
        sectionY = (int) Math.floor(source.y) & ~15;
        sectionZ = (int) Math.floor(source.z) & ~15;
    }

    private static boolean sectionSpan(double a, double b, int base) {
        double upper = (double) base + 16.0;
        return a >= base && a <= upper && b >= base && b <= upper && (a < upper || b < upper);
    }

    private boolean localLeg(double ax, double ay, double az, double bx, double by, double bz) {
        return (localUniform != null || localLayers != null) && sectionSpan(ax, bx, sectionX) && sectionSpan(ay, by, sectionY) && sectionSpan(az, bz, sectionZ);
    }

    private FrequencyMaterialSectionSnapshot.Cell provenCell(double ax, double ay, double az, double bx, double by, double bz) {
        if (!localLeg(ax, ay, az, bx, by, bz)) return null;
        return localUniform != null ? localUniform : FrequencyMaterialWorldSnapshot.uniformInteriorLayer(localLayers, ax, ay, az, bx, by, bz);
    }

    private void prepare(int count, Result result) {
        if (candidateLegs.length < count) {
            candidateLegs = new int[count];
            boundaryIndices = new int[count];
            segmentSpeeds = new double[count + 1];
            before = new ResourceLocation[count];
            after = new ResourceLocation[count];
            solvedSurfaces = new WavePathSolver.Surface[count];
            solvedFaceIndices = new int[count];
        }
        result.prepare(count);
    }

    private void setBoundary(int index, int leg, int boundary) {
        var candidate = candidates[leg];
        candidateLegs[index] = leg;
        boundaryIndices[index] = boundary;
        segmentSpeeds[index] = candidate.chain().speed(boundary);
        before[index] = candidate.materialBefore(boundary);
        after[index] = candidate.materialAfter(boundary);
    }

    private void beginLeg(MinecraftWaveMediumResolver resolver, double frequency, double distance, boolean attenuation, boolean boundaryTransmission, boolean checkingSpeed, double expectedSpeed) {
        accumulation.begin(resolver, frequency, distance, attenuation, boundaryTransmission, false);
        first = last = null;
        endFraction = 0.0;
        validLeg = true;
        this.checkingSpeed = checkingSpeed;
        this.expectedSpeed = expectedSpeed;
    }

    private boolean collect(Geometry geometry, double ax, double ay, double az, double bx, double by, double bz, boolean oriented, FrequencyMaterialAttenuation.MaterialSegmentConsumer consumer, Result result) {
        result.collections++;
        if (profile != null) profile.collections++;
        if (geometry.ships.isEmpty()) {
            if (!geometry.contains(ax, ay, az) || !geometry.contains(bx, by, bz)) return false;
            if (localLayers != null && localLeg(ax, ay, az, bx, by, bz) && FrequencyMaterialAttenuation.collectProvenPlanarMaterials(localLayers, ax, ay, az, bx, by, bz, consumer)) return true;
            return FrequencyMaterialAttenuation.collectValidatedSnapshotMaterials(geometry.snapshot, ax, ay, az, bx, by, bz, consumer);
        }
        var traversal = CapturedMaterialTraversal.acquire(oriented);
        try {
            traversal.requireCompleteCoverage();
            return geometry.collect(traversal, ax, ay, az, bx, by, bz, oriented) && traversal.overlay.replayWithLoss(consumer);
        } finally {
            traversal.release();
        }
    }

    @Override
    public void accept(ResourceLocation material, double from, double to, int axes) { validLeg = false; }

    @Override
    public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
        if (!validLeg) return;
        if (!(material != null && from == endFraction && to > from && to <= 1.0 && Double.isFinite(loss) && loss >= 0.0)) {
            validLeg = false;
            return;
        }
        if (checkingSpeed && (last == null || !last.equals(material)) && speeds.speed(material, referenceSpeed) != expectedSpeed) {
            validLeg = false;
            return;
        }
        if (first == null) first = material;
        if (angleTransmission && !checkingSpeed && last != null && !last.equals(material) && speeds.speed(last, referenceSpeed) != speeds.speed(material, referenceSpeed)) {
            accumulation.acceptWithoutBoundary(material, from, to, axes, loss);
        } else {
            accumulation.acceptWithLoss(material, from, to, axes, loss);
        }
        last = material;
        endFraction = to;
    }
}
