package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.FrequencyMath;
import com.krimzik.spectra.math.MaterialAttenuationMath;
import com.krimzik.spectra.math.WaveMixedPathSolver;
import com.krimzik.spectra.math.WaveParallelPathSolver;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.ApiStatus;

import java.util.Arrays;
import java.util.Objects;

@ApiStatus.Internal
public final class MinecraftRefractedWavePath implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
    public static final class Result {
        private double[] coordinates = new double[0];
        private int count;
        private double distance = Double.NaN, delay = Double.NaN, loss = Double.NaN, transmission = Double.NaN, frequency = Double.NaN;
        private int boundaries, materialTraversals;

        public boolean valid() { return Double.isFinite(distance); }
        public int crossingCount() { return count; }
        public double x(int index) { return coordinates[3 * Objects.checkIndex(index, count)]; }
        public double y(int index) { return coordinates[3 * Objects.checkIndex(index, count) + 1]; }
        public double z(int index) { return coordinates[3 * Objects.checkIndex(index, count) + 2]; }
        public double distance() { return distance; }
        public double delaySeconds() { return delay; }
        public double attenuationDb() { return loss; }
        public double transmittedEnergyFraction() { return transmission; }
        public double amplitudeFactor() {
            if (!valid()) return Double.NaN;
            if (loss == 0.0 && transmission == 1.0) return 1.0;
            return FrequencyMaterialRules.amplitudeFactor(loss) * Math.sqrt(transmission);
        }
        public double phaseRadians() { return valid() ? FrequencyMath.phaseAtTime(frequency, 0.0, 0.0, delay) : Double.NaN; }
        public int boundaryCount() { return boundaries; }
        int materialTraversals() { return materialTraversals; }

        public void clear() {
            count = boundaries = materialTraversals = 0;
            distance = delay = loss = transmission = frequency = Double.NaN;
        }

        boolean complete(int count, double distance, double delay, double loss, double transmission, int boundaries, double frequency) {
            if (!(distance > 0.0 && Double.isFinite(distance) && delay >= 0.0 && Double.isFinite(delay) && loss >= 0.0 && Double.isFinite(loss) && transmission >= 0.0 && transmission <= 1.0 && frequency > 0.0 && Double.isFinite(frequency * delay))) return false;
            this.count = count;
            this.distance = distance;
            this.delay = delay;
            this.loss = loss;
            this.transmission = transmission;
            this.boundaries = boundaries;
            this.frequency = frequency;
            return true;
        }

        void crossing(int index, double x, double y, double z) {
            int offset = index * 3;
            coordinates[offset] = x;
            coordinates[offset + 1] = y;
            coordinates[offset + 2] = z;
        }

        void ensureCapacity(int count) {
            if (coordinates.length < count * 3) coordinates = Arrays.copyOf(coordinates, count * 3);
        }
    }

    private final MinecraftRefractionCandidate candidate = new MinecraftRefractionCandidate();
    private final WaveParallelPathSolver parallel = new WaveParallelPathSolver();
    private final WaveMixedPathSolver mixed = new WaveMixedPathSolver();
    private final WaveParallelPathSolver.Path path = new WaveParallelPathSolver.Path();
    private final MaterialWaveAccumulator accumulation = new MaterialWaveAccumulator();
    private MinecraftCombinedWavePath.PlanarWorkspace planar;
    private FrequencyMaterialRules.RefractionSpeeds speeds;
    private ResourceLocation previous, first, last;
    private double referenceSpeed, expectedSpeed, endFraction;
    private boolean validLeg, busy, capturing, sameSpeed;

    boolean busy() { return busy; }

    boolean evaluateWorld(MinecraftWaveMediumResolver resolver, FrequencyMaterialWorldSnapshot snapshot, FrequencyMaterialSectionSnapshot.LayerRuns layers, Vec3 start, Vec3 end, double frequency, double referenceSpeed, double distance, boolean boundaryTransmission, Result result) {
        if (busy) throw new IllegalStateException("Refracted path workspace is already in use");
        busy = true;
        try {
            if (layers != null) {
                if (planar == null) planar = new MinecraftCombinedWavePath.PlanarWorkspace();
                if (planar.evaluatePhysical(snapshot, layers, resolver, start, end, frequency, referenceSpeed, distance, boundaryTransmission, parallel, path, result)) return true;
            }

            result.clear();
            try {
                return captureAndEvaluate(resolver, snapshot, start, end, frequency, referenceSpeed, distance, boundaryTransmission, result);
            } finally {
                candidate.abort();
                candidate.clear();
                capturing = false;
                speeds = null;
                previous = first = last = null;
                accumulation.end();
            }
        } finally {
            path.clear();
            busy = false;
        }
    }

    private boolean captureAndEvaluate(MinecraftWaveMediumResolver resolver, FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double frequency, double referenceSpeed, double distance, boolean boundaryTransmission, Result result) {
        this.speeds = FrequencyMaterialRules.captureRefractionSpeeds();
        this.referenceSpeed = referenceSpeed;
        previous = first = last = null;
        accumulation.beginBoundaries(resolver, frequency, boundaryTransmission, false);
        endFraction = 0.0;
        validLeg = sameSpeed = capturing = true;
        double loss;
        if (!speeds.configured()) {
            result.materialTraversals++;
            loss = FrequencyMaterialAttenuation.validatedSnapshotLegLoss(snapshot, start.x, start.y, start.z, end.x, end.y, end.z, distance, FrequencyMaterialRules.frequencyLossLookup(frequency), this);
            capturing = false;
            return Double.isFinite(loss) && validLeg && endFraction == 1.0 && result.complete(0, distance, distance / referenceSpeed, loss, accumulation.boundaries.transmittedEnergyFraction(), accumulation.boundaries.boundaryCount(), frequency);
        }
        try {
            var consumer = candidate.begin(start, end, referenceSpeed, this, true);
            result.materialTraversals++;
            loss = FrequencyMaterialAttenuation.validatedSnapshotLegLoss(snapshot, start.x, start.y, start.z, end.x, end.y, end.z, distance, FrequencyMaterialRules.frequencyLossLookup(frequency), consumer);
            candidate.finish(Double.isFinite(loss) && validLeg && endFraction == 1.0);
        } finally {
            capturing = false;
            candidate.abort();
        }
        if (!candidate.chain().complete()) return false;
        if (sameSpeed && candidate.chain().boundaryCount() == 0) return result.complete(0, distance, distance / candidate.chain().speed(0), loss, accumulation.boundaries.transmittedEnergyFraction(), accumulation.boundaries.boundaryCount(), frequency);
        if (!candidate.chain().solveInto(parallel, mixed, path)) return false;
        return evaluateSolvedWorld(resolver, snapshot, start, end, frequency, referenceSpeed, boundaryTransmission, candidate, path, result);
    }

    private boolean evaluateSolvedWorld(MinecraftWaveMediumResolver resolver, FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double frequency, double referenceSpeed, boolean boundaryTransmission, MinecraftRefractionCandidate candidate, WaveParallelPathSolver.Path path, Result result) {
        var chain = candidate.chain();
        int count = path.count();
        if (!chain.complete() || count != chain.boundaryCount() || !Double.isFinite(path.distance()) || !Double.isFinite(path.delaySeconds())) return false;
        result.ensureCapacity(count);
        for (int i = 0; i < count; i++) {
            if (!candidate.worldFace(i)) return false;
            int axis = chain.enteredAxes(i);
            double direction = chain.cardinalDirection(axis), plane = chain.cardinalPlane(i);
            double x = path.x(i), y = path.y(i), z = path.z(i);
            if (direction == 0.0) return false;
            ResourceLocation before = candidate.materialBefore(i), after = candidate.materialAfter(i);
            if (!WaveMaterialGeometry.matchesMaterialInterface(snapshot, axis, plane, x, y, z, direction > 0.0 ? before : after, direction > 0.0 ? after : before)) return false;
            int offset = i * 3;
            result.coordinates[offset] = axis == 1 ? Math.rint(plane) : x;
            result.coordinates[offset + 1] = axis == 2 ? Math.rint(plane) : y;
            result.coordinates[offset + 2] = axis == 4 ? Math.rint(plane) : z;
        }

        speeds = FrequencyMaterialRules.captureRefractionSpeeds();
        var frequencyLoss = FrequencyMaterialRules.frequencyLossLookup(frequency);
        this.referenceSpeed = referenceSpeed;
        previous = null;
        accumulation.beginBoundaries(resolver, frequency, boundaryTransmission, false);
        double x = start.x, y = start.y, z = start.z, distance = 0.0, delay = 0.0, loss = 0.0;
        for (int i = 0; i <= count; i++) {
            int offset = i * 3;
            double nextX = i == count ? end.x : result.coordinates[offset], nextY = i == count ? end.y : result.coordinates[offset + 1], nextZ = i == count ? end.z : result.coordinates[offset + 2];
            double legDistance = MaterialAttenuationMath.distanceMeters(nextX - x, nextY - y, nextZ - z);
            if (!(legDistance > 0.0 && Double.isFinite(legDistance))) return false;
            expectedSpeed = chain.speed(i);
            first = last = null;
            endFraction = 0.0;
            validLeg = true;
            double legLoss;
            var uniform = FrequencyMaterialAttenuation.profilingSnapshotPath() ? null : snapshot.uniformInteriorLeg(x, y, z, nextX, nextY, nextZ);
            if (uniform != null) {
                double materialLoss = FrequencyMaterialAttenuation.uniformLoss(uniform, frequencyLoss);
                acceptWithLoss(uniform.material(), 0.0, 1.0, 0, materialLoss);
                legLoss = snapshot.enabled() ? materialLoss * legDistance : 0.0;
            } else {
                result.materialTraversals++;
                legLoss = FrequencyMaterialAttenuation.validatedSnapshotLegLoss(snapshot, x, y, z, nextX, nextY, nextZ, legDistance, frequencyLoss, this);
            }
            if (!Double.isFinite(legLoss) || legLoss < 0.0 || !validLeg || endFraction != 1.0) return false;
            if ((i > 0 && !candidate.materialAfter(i - 1).equals(first)) || (i < count && !candidate.materialBefore(i).equals(last))) return false;
            loss += legLoss;
            distance += legDistance;
            delay += legDistance / expectedSpeed;
            x = nextX;
            y = nextY;
            z = nextZ;
        }
        return result.complete(count, distance, delay, loss, accumulation.boundaries.transmittedEnergyFraction(), accumulation.boundaries.boundaryCount(), frequency);
    }

    @Override
    public void accept(ResourceLocation material, double from, double to, int axes) {
        validLeg = false;
    }

    @Override
    public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double lossPerMeter) {
        if (!validLeg) return;
        if (!(material != null && from == endFraction && to > from && to <= 1.0 && Double.isFinite(lossPerMeter) && lossPerMeter >= 0.0)) {
            validLeg = false;
            return;
        }
        boolean firstSegment = first == null;
        boolean changed = previous != material && (previous == null || !previous.equals(material));
        if (firstSegment || changed) {
            double speed = speeds.speed(material, referenceSpeed);
            if (!(speed > 0.0 && Double.isFinite(speed)) || !capturing && speed != expectedSpeed) {
                validLeg = false;
                return;
            }
            if (firstSegment && capturing) expectedSpeed = speed;
            if (capturing && speed != expectedSpeed) sameSpeed = false;
        }
        if (firstSegment) first = material;
        last = material;
        if (changed) {
            if (!capturing || sameSpeed) accumulation.transition(material);
            previous = material;
        }
        endFraction = to;
    }
}