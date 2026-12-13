package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.MaterialAttenuationMath;
import com.krimzik.spectra.math.WaveParallelPathSolver;
import com.krimzik.spectra.propagation.WaveBoundaryAccumulator;
import com.krimzik.spectra.propagation.WaveMedium;
import com.krimzik.spectra.propagation.geometry.MaterialBoundaryScanner;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Objects;

public final class MinecraftCombinedWavePath implements FrequencyMaterialAttenuation.MaterialSegmentConsumer, MaterialBoundaryScanner.BoundaryConsumer<ResourceLocation> {
    private final MinecraftMaterialPropagation propagation;
    private final MinecraftWaveMediumResolver resolver;
    private final MaterialWaveAccumulator live = new MaterialWaveAccumulator();
    private final ThreadLocal<MinecraftRefractedWavePath> refractedWorkspaces = ThreadLocal.withInitial(MinecraftRefractedWavePath::new);
    private final ThreadLocal<SnapshotWorkspace> snapshotWorkspaces = ThreadLocal.withInitial(SnapshotWorkspace::new);

    private double attenuationFactor = Double.NaN;

    public MinecraftCombinedWavePath(MinecraftMaterialPropagation propagation, MinecraftWaveMediumResolver resolver) {
        this.propagation = Objects.requireNonNull(propagation);
        this.resolver = Objects.requireNonNull(resolver);

        if (resolver.hasStateSpecificRules()) {
            throw new IllegalArgumentException("Unified cached paths require named material properties");
        }
    }

    public double evaluate(Vec3 start, Vec3 end, List<? extends SubLevelAccess> candidates, double frequencyHz) {
        return evaluate(start, end, candidates, frequencyHz, FrequencyMaterialConfig.reflectionEnabled());
    }

    public double evaluate(Vec3 start, Vec3 end, List<? extends SubLevelAccess> candidates, double frequencyHz, boolean reflectionEnabled) {
        Objects.requireNonNull(start);
        Objects.requireNonNull(end);
        Objects.requireNonNull(candidates);

        if (!Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid frequency");
        }

        double distance = start.distanceTo(end);

        if (!Double.isFinite(distance)) {
            throw new IllegalArgumentException("Invalid path distance");
        }

        live.begin(resolver, frequencyHz, distance, FrequencyMaterialAttenuation.enabled(), reflectionEnabled, true);
        attenuationFactor = Double.NaN;
        try {
            if (candidates.isEmpty()) {
                double attenuation = propagation.factorWithWorldLossSegments(start, end, this);
                if (!Double.isFinite(attenuation)) return Double.NaN;
            } else if (!propagation.forEachCombinedMaterialLossSegment(start, end, candidates, this)) {
                return Double.NaN;
            }
            attenuationFactor = live.attenuationFactor();
            return attenuationFactor * live.boundaries.directAmplitudeFactor();
        } finally {
            live.end();
        }
    }

    @Override
    public void accept(ResourceLocation material, double startFraction, double endFraction, int enteredAxes) {
        live.accept(material, startFraction, endFraction, enteredAxes);
    }

    @Override
    public void acceptWithLoss(ResourceLocation material, double startFraction, double endFraction, int enteredAxes, double decibelsPerMeter) {
        live.acceptWithLoss(material, startFraction, endFraction, enteredAxes, decibelsPerMeter);
    }

    @Override
    public void onBoundary(ResourceLocation from, ResourceLocation to, double fraction, int crossedAxes) {
        live.cross(from, to);
    }

    private static final class SnapshotWorkspace implements FrequencyMaterialAttenuation.MaterialTransitionConsumer {
        final MaterialWaveAccumulator accumulation = new MaterialWaveAccumulator();
        PlanarWorkspace planar;
        MinecraftRefractionCandidate fallbackCandidate;
        MinecraftRefractionCandidate candidate;
        boolean busy;
        boolean profileBoundaries;
        long boundaryNanos;

        void begin(MinecraftWaveMediumResolver resolver, double frequencyHz) {
            busy = true;
            accumulation.beginBoundaries(resolver, frequencyHz, true, false);
            profileBoundaries = false;
            boundaryNanos = 0L;
        }

        void beginCombined(MinecraftWaveMediumResolver resolver, double distance, double frequencyHz, boolean attenuationEnabled) {
            busy = true;
            accumulation.begin(resolver, frequencyHz, distance, attenuationEnabled, true, false);
        }

        @Override
        public void accept(ResourceLocation material, double startFraction, double endFraction, int enteredAxes) {
            if (candidate != null) candidate.captureWorldTransition(material, startFraction, endFraction, enteredAxes);
            if (profileBoundaries && accumulation.hasTransition(material)) {
                long started = System.nanoTime();
                accumulation.transition(material);
                boundaryNanos += System.nanoTime() - started;
            } else {
                accumulation.transition(material);
            }
        }

        @Override
        public void finishTraversal(double endFraction) {
            if (candidate != null) candidate.finishWorldTraversal(endFraction);
        }

        void end() {
            accumulation.end();
            candidate = null;
            busy = false;
        }
    }

    private static double snapshotDistance(Vec3 start, Vec3 end, double distance) {
        return distance > 0.0 && Double.isFinite(distance) ? distance : MaterialAttenuationMath.distanceMeters(end.x - start.x, end.y - start.y, end.z - start.z);
    }

    public double factorSnapshot(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double frequencyHz) {
        return factorSnapshot(snapshot, start, end, frequencyHz, Double.NaN);
    }

    public double factorSnapshot(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double frequencyHz, double distanceMeters) {
        FrequencyMaterialWorldSnapshot.Section section = null;
        if (frequencyHz > 0.0 && Double.isFinite(frequencyHz) && !FrequencyMaterialAttenuation.profilingSnapshotPath()) {
            section = snapshot.sameSection(start.x, start.y, start.z, end.x, end.y, end.z);
            var uniform = section == null ? snapshot.uniformAcrossSections(start.x, start.y, start.z, end.x, end.y, end.z) : snapshot.uniformWithinSection(section, start.x, start.y, start.z, end.x, end.y, end.z);
            if (uniform != null) {
                double distance = snapshotDistance(start, end, distanceMeters);
                if (distance > 0.0 && Double.isFinite(distance)) return FrequencyMaterialAttenuation.uniformWaveFactor(snapshot, uniform, frequencyHz, distance);
            }
        }

        SnapshotWorkspace workspace = snapshotWorkspaces.get();

        if (workspace.busy) {
            workspace = new SnapshotWorkspace();
        }

        if (section != null) {
            var layers = snapshot.layerRuns(section);
            if (layers != null) {
                double distance = snapshotDistance(start, end, distanceMeters);
                if (distance > 0.0 && Double.isFinite(distance)) {
                    if (workspace.planar == null) workspace.planar = new PlanarWorkspace();
                    double factor = workspace.planar.evaluate(snapshot, layers, resolver, start, end, frequencyHz, distance, 0.0, null, null, null);
                    if (!Double.isNaN(factor)) return factor;
                }
            }
        }

        workspace.begin(resolver, frequencyHz);

        try {
            double attenuation = section == null ? Double.NaN : FrequencyMaterialAttenuation.layeredWaveFactor(snapshot, section, start, end, frequencyHz, snapshotDistance(start, end, distanceMeters), workspace);
            if (Double.isNaN(attenuation)) attenuation = FrequencyMaterialAttenuation.factorSnapshotWithMaterials(snapshot, start, end, workspace, distanceMeters, frequencyHz);
            return Double.isFinite(attenuation) ? attenuation * workspace.accumulation.boundaries.directAmplitudeFactor() : Double.NaN;
        } finally {
            workspace.end();
        }
    }

    public boolean evaluateRefractedWorld(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double frequencyHz, double propagationSpeed, boolean boundaryTransmission, MinecraftRefractedWavePath.Result result) {
        Objects.requireNonNull(result).clear();
        if (!(validPhysicalPoint(start) && validPhysicalPoint(end) && frequencyHz > 0.0 && Double.isFinite(frequencyHz) && propagationSpeed > 0.0 && Double.isFinite(propagationSpeed))) return false;
        long revision = FrequencyMaterialRules.revision();
        if (!snapshot.materialRulesCurrent()) return false;
        double distance = start.distanceTo(end);
        if (!(distance > 0.0 && Double.isFinite(distance))) return false;
        boolean solved;
        try {
            FrequencyMaterialSectionSnapshot.LayerRuns layers = null;
            if (!FrequencyMaterialAttenuation.profilingSnapshotPath()) {
                var section = snapshot.sameSection(start.x, start.y, start.z, end.x, end.y, end.z);
                var uniform = section == null ? snapshot.uniformAcrossSections(start.x, start.y, start.z, end.x, end.y, end.z) : snapshot.uniformWithinSection(section, start.x, start.y, start.z, end.x, end.y, end.z);
                if (uniform != null) {
                    double speed = FrequencyMaterialRules.captureRefractionSpeeds().speed(uniform.material(), propagationSpeed);
                    if (!(speed > 0.0 && Double.isFinite(speed))) return false;
                    double loss = snapshot.enabled() && uniform.lossDbPerMeter() != 0.0 ? FrequencyMaterialAttenuation.uniformLoss(uniform, FrequencyMaterialRules.frequencyLossLookup(frequencyHz)) * distance : 0.0;
                    return finishPhysicalResult(snapshot, revision, result, result.complete(0, distance, distance / speed, loss, 1.0, 0, frequencyHz));
                }
                layers = snapshot.layerRuns(section);
            }
            MinecraftRefractedWavePath workspace = refractedWorkspaces.get();
            if (workspace.busy()) workspace = new MinecraftRefractedWavePath();
            solved = workspace.evaluateWorld(resolver, snapshot, layers, start, end, frequencyHz, propagationSpeed, distance, boundaryTransmission, result);
        } catch (IllegalStateException exception) {
            solved = false;
        }
        return finishPhysicalResult(snapshot, revision, result, solved);
    }

    private static boolean validPhysicalPoint(Vec3 point) {
        return point != null && point.x > Integer.MIN_VALUE && point.x < Integer.MAX_VALUE && point.y > Integer.MIN_VALUE && point.y < Integer.MAX_VALUE && point.z > Integer.MIN_VALUE && point.z < Integer.MAX_VALUE;
    }

    private static boolean finishPhysicalResult(FrequencyMaterialWorldSnapshot snapshot, long revision, MinecraftRefractedWavePath.Result result, boolean solved) {
        if (solved && revision == FrequencyMaterialRules.revision() && snapshot.materialRulesCurrent()) return true;
        result.clear();
        return false;
    }

    public double factorSnapshotWithRefractionCandidate(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double frequencyHz, double distanceMeters, double propagationSpeed, MinecraftRefractionCandidate candidate) {
        FrequencyMaterialWorldSnapshot.Section section = null;
        if (frequencyHz > 0.0 && Double.isFinite(frequencyHz) && propagationSpeed > 0.0 && Double.isFinite(propagationSpeed) && !FrequencyMaterialAttenuation.profilingSnapshotPath()) {
            section = snapshot.sameSection(start.x, start.y, start.z, end.x, end.y, end.z);
            var uniform = section == null ? snapshot.uniformAcrossSections(start.x, start.y, start.z, end.x, end.y, end.z) : snapshot.uniformWithinSection(section, start.x, start.y, start.z, end.x, end.y, end.z);
            if (uniform != null) {
                double distance = snapshotDistance(start, end, distanceMeters);
                if (distance > 0.0 && Double.isFinite(distance)) {
                    double speed = FrequencyMaterialRules.captureRefractionSpeeds().speed(uniform.material(), propagationSpeed);
                    candidate.uniform(start, end, propagationSpeed, speed);
                    try {
                        return FrequencyMaterialAttenuation.uniformWaveFactor(snapshot, uniform, frequencyHz, distance);
                    } catch (RuntimeException exception) {
                        candidate.clear();
                        throw exception;
                    }
                }
            }
        }

        SnapshotWorkspace workspace = snapshotWorkspaces.get();
        if (workspace.busy) workspace = new SnapshotWorkspace();
        if (section != null) {
            var layers = snapshot.layerRuns(section);
            if (layers != null) {
                double distance = snapshotDistance(start, end, distanceMeters);
                if (distance > 0.0 && Double.isFinite(distance)) {
                    if (workspace.planar == null) workspace.planar = new PlanarWorkspace();
                    double factor = workspace.planar.evaluate(snapshot, layers, resolver, start, end, frequencyHz, distance, propagationSpeed, candidate, null, null);
                    if (!Double.isNaN(factor)) return factor;
                }
            }
        }

        workspace.begin(resolver, frequencyHz);

        boolean capturing = false;
        try {
            var consumer = candidate.begin(start, end, propagationSpeed, workspace, true);
            capturing = true;
            if (consumer == candidate) workspace.candidate = candidate;
            double attenuation = section == null ? Double.NaN : FrequencyMaterialAttenuation.layeredWaveFactor(snapshot, section, start, end, frequencyHz, snapshotDistance(start, end, distanceMeters), workspace);
            if (Double.isNaN(attenuation)) attenuation = FrequencyMaterialAttenuation.factorSnapshotWithMaterials(snapshot, start, end, workspace, distanceMeters, frequencyHz);
            boolean complete = Double.isFinite(attenuation);
            candidate.finish(complete);
            return complete ? attenuation * workspace.accumulation.boundaries.directAmplitudeFactor() : Double.NaN;
        } finally {
            if (capturing) candidate.abort();
            workspace.end();
        }
    }

    public double factorSnapshotWithParallelRefraction(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double frequencyHz, double distanceMeters, double propagationSpeed, WaveParallelPathSolver solver, WaveParallelPathSolver.Path path) {
        path.clear();
        if (!(frequencyHz > 0.0 && Double.isFinite(frequencyHz) && propagationSpeed > 0.0 && Double.isFinite(propagationSpeed))) throw new IllegalArgumentException("Invalid snapshot refraction path");
        if (!FrequencyMaterialAttenuation.profilingSnapshotPath()) {
            var section = snapshot.sameSection(start.x, start.y, start.z, end.x, end.y, end.z);
            var uniform = section == null ? snapshot.uniformAcrossSections(start.x, start.y, start.z, end.x, end.y, end.z) : snapshot.uniformWithinSection(section, start.x, start.y, start.z, end.x, end.y, end.z);
            double distance = snapshotDistance(start, end, distanceMeters);
            if (distance > 0.0 && Double.isFinite(distance)) {
                if (uniform != null) {
                    double speed = FrequencyMaterialRules.captureRefractionSpeeds().speed(uniform.material(), propagationSpeed);
                    if (!WaveParallelPathSolver.solveUniformInto(end.x - start.x, end.y - start.y, end.z - start.z, speed, path)) return Double.NaN;
                    try {
                        return FrequencyMaterialAttenuation.uniformWaveFactor(snapshot, uniform, frequencyHz, distance);
                    } catch (RuntimeException exception) {
                        path.clear();
                        throw exception;
                    }
                }

                var layers = snapshot.layerRuns(section);
                if (layers != null) {
                    SnapshotWorkspace workspace = snapshotWorkspaces.get();
                    if (workspace.busy) workspace = new SnapshotWorkspace();
                    if (workspace.planar == null) workspace.planar = new PlanarWorkspace();
                    double factor = workspace.planar.evaluate(snapshot, layers, resolver, start, end, frequencyHz, distance, propagationSpeed, null, solver, path);
                    if (!Double.isNaN(factor)) return factor;
                }
            }
        }

        SnapshotWorkspace workspace = snapshotWorkspaces.get();
        if (workspace.busy) workspace = new SnapshotWorkspace();
        if (workspace.fallbackCandidate == null) workspace.fallbackCandidate = new MinecraftRefractionCandidate();
        double factor = factorSnapshotWithRefractionCandidate(snapshot, start, end, frequencyHz, distanceMeters, propagationSpeed, workspace.fallbackCandidate);
        if (Double.isFinite(factor) && workspace.fallbackCandidate.chain().solveParallelInto(solver, path)) return factor;
        path.clear();
        return Double.NaN;
    }

    static final class PlanarWorkspace {
        private final double[] losses = new double[16];
        private final double[] speeds = new double[16];
        private final double[] transmissions = new double[16];
        private final double[] offsets = new double[15];
        private final double[] fractions = new double[15];
        private final ResourceLocation[] materialsBefore = new ResourceLocation[15], materialsAfter = new ResourceLocation[15];
        private final double[] segmentSpeeds = new double[16];
        private final WaveBoundaryAccumulator boundary = new WaveBoundaryAccumulator();
        private final MaterialWaveAccumulator.MediumPair media = new MaterialWaveAccumulator.MediumPair();
        private boolean transmissionsReady;
        private FrequencyMaterialSectionSnapshot.LayerRuns prepared;
        private MinecraftWaveMediumResolver preparedResolver;
        private FrequencyMaterialRules.RefractionSpeeds profile;
        private long revision;
        private double frequency, referenceSpeed;
        private int slabFirst, slabLast;
        private double slabTransmission;

        boolean prepare(FrequencyMaterialSectionSnapshot.LayerRuns layers, MinecraftWaveMediumResolver resolver, double frequencyHz, double propagationSpeed, boolean refraction, boolean boundaryTransmission) {
            var current = FrequencyMaterialRules.captureRefractionSpeeds();
            long currentRevision = FrequencyMaterialRules.revision();
            if (prepared != layers || preparedResolver != resolver || profile != current || revision != currentRevision || frequency != frequencyHz || boundaryTransmission && !transmissionsReady) {
                if (!refresh(layers, resolver, frequencyHz, boundaryTransmission, current, currentRevision)) return false;
            }

            if (!refraction || referenceSpeed == propagationSpeed) return true;
            referenceSpeed = Double.NaN;
            for (int i = 0; i < 16;) {
                double speed = current.speed(layers.cells[i].material(), propagationSpeed);
                if (!(speed > 0.0 && Double.isFinite(speed))) return false;
                int next = layers.upper[i];
                for (int j = i; j < next; j++) speeds[j] = speed;
                i = next;
            }
            referenceSpeed = propagationSpeed;
            return true;
        }

        private boolean refresh(FrequencyMaterialSectionSnapshot.LayerRuns layers, MinecraftWaveMediumResolver resolver, double frequencyHz, boolean boundaryTransmission, FrequencyMaterialRules.RefractionSpeeds current, long currentRevision) {
            boolean structureChanged = prepared != layers || preparedResolver != resolver || profile != current || revision != currentRevision;
            boolean frequencyChanged = frequency != frequencyHz;
            boolean refreshTransmission = boundaryTransmission && (structureChanged || !transmissionsReady);
            boolean refreshLoss = structureChanged || frequencyChanged && FrequencyMaterialRules.hasFrequencyProfiles();
            if (structureChanged) {
                referenceSpeed = Double.NaN;
                transmissionsReady = false;
            }

            if (boundaryTransmission && !(frequencyHz > 0.0 && Double.isFinite(frequencyHz))) throw new IllegalArgumentException("Invalid frequency");
            prepared = null;
            var cells = layers.cells;
            if (refreshLoss || refreshTransmission) {
                var frequencyLoss = refreshLoss ? FrequencyMaterialRules.frequencyLossLookup(frequencyHz) : null;
                WaveMedium previous = null;
                if (refreshTransmission) media.begin(resolver);
                for (int i = 0; i < 16;) {
                    var cell = cells[i];
                    int next = layers.upper[i];
                    if (refreshLoss) {
                        double loss = FrequencyMaterialAttenuation.uniformLoss(cell, frequencyLoss);
                        for (int j = i; j < next; j++) losses[j] = loss;
                    }
                    if (refreshTransmission) {
                        WaveMedium medium = media.resolve(cell.material(), frequencyHz);
                        if (i != 0) {
                            if (cells[i - 1].material().equals(cell.material())) transmissions[i] = 1.0;
                            else {
                                boundary.reset();
                                boundary.crossTransmission(previous, medium);
                                transmissions[i] = boundary.transmittedEnergyFraction();
                            }
                        }
                        previous = medium;
                    }
                    i = next;
                }
            }
            if (structureChanged) {
                slabFirst = layers.upper[0];
                slabLast = slabFirst < 16 ? layers.upper[slabFirst] : 16;
                if (slabLast >= 16 || layers.upper[slabLast] != 16 || !cells[0].equals(cells[slabLast])) slabFirst = slabLast = 0;
            }
            if (refreshTransmission) {
                if (slabFirst != 0) slabTransmission = Math.sqrt(transmissions[slabFirst] * transmissions[slabLast]);
                transmissionsReady = true;
            }
            if (currentRevision != FrequencyMaterialRules.revision()) return false;
            revision = currentRevision;
            profile = current;
            frequency = frequencyHz;
            prepared = layers;
            preparedResolver = resolver;
            return true;
        }

        double lossAt(int layer) { return losses[layer]; }
        double speedAt(int layer) { return speeds[layer]; }
        double transmissionAt(int edge) { return transmissions[edge]; }

        double evaluate(FrequencyMaterialWorldSnapshot snapshot, FrequencyMaterialSectionSnapshot.LayerRuns layers, MinecraftWaveMediumResolver resolver, Vec3 start, Vec3 end, double frequencyHz, double distance, double propagationSpeed, MinecraftRefractionCandidate candidate, WaveParallelPathSolver solver, WaveParallelPathSolver.Path path) {
            boolean refraction = candidate != null || solver != null;
            if (!prepare(layers, resolver, frequencyHz, propagationSpeed, refraction, true)) return Double.NaN;
            int axis = layers.axis;
            double dx = end.x - start.x, dy = end.y - start.y, dz = end.z - start.z;
            double from = axis == 1 ? start.x : axis == 2 ? start.y : start.z;
            double to = axis == 1 ? end.x : axis == 2 ? end.y : end.z;
            double direction = to - from;
            int voxel = (int) Math.floor(from), base = voxel & ~15;
            int first = voxel & 15, last = (int) Math.floor(to) - base;
            if (last < 0 || last >= 16 || (direction < 0.0 && from == voxel)) return Double.NaN;
            boolean forward = direction >= 0.0;
            double inverse = 1.0 / direction;
            if (slabFirst != 0 && (forward ? first < slabFirst && last >= slabLast : first >= slabLast && last < slabFirst)) {
                int entry = forward ? slabFirst : slabLast, exit = forward ? slabLast : slabFirst;
                double t1 = FrequencyMaterialAttenuation.boundaryTime(base + entry - from, direction, inverse);
                double t2 = FrequencyMaterialAttenuation.boundaryTime(base + exit - from, direction, inverse);
                if (!(t1 > 0.0 && t2 > t1 && t2 < 1.0) || ambiguousBoundary(axis, start, dx, dy, dz, t1) || ambiguousBoundary(axis, start, dx, dy, dz, t2)) return Double.NaN;
                double loss = 0.0;
                if (snapshot.enabled()) {
                    double inner = distance * (t2 - t1);
                    loss = Math.fma(losses[0], distance - inner, losses[slabFirst] * inner);
                }
                double factor = FrequencyMaterialRules.amplitudeFactor(loss) * slabTransmission;
                if (!refraction) return factor;
                if (speeds[0] == speeds[slabFirst]) {
                    if (candidate != null) {
                        candidate.uniform(start, end, propagationSpeed, speeds[0]);
                        return factor;
                    }
                    return WaveParallelPathSolver.solveUniformInto(dx, dy, dz, speeds[0], path) ? factor : Double.NaN;
                }
                if (candidate != null) return candidate.planarSlab(start, end, axis, t1, t2, speeds[0], speeds[slabFirst], layers.cells[0].material(), layers.cells[slabFirst].material()) ? factor : Double.NaN;
                return solver.solveCardinalSlabInto(start.x, start.y, start.z, end.x, end.y, end.z, axis, t1 * direction, t2 * direction, speeds[0], speeds[slabFirst], path) ? factor : Double.NaN;
            }

            boolean attenuation = snapshot.enabled();
            double loss = 0.0, energy = 1.0, t = 0.0;
            int count = 0;
            if (refraction) segmentSpeeds[0] = speeds[first];
            for (int i = first;;) {
                int edge = forward ? layers.upper[i] : layers.lower[i];
                boolean done = forward ? edge > last : edge <= last;
                double offset = base + edge - from;
                double next = done ? 1.0 : FrequencyMaterialAttenuation.boundaryTime(offset, direction, inverse);
                if (!(next > t && next <= 1.0)) return Double.NaN;
                if (attenuation) loss = Math.fma(losses[i], distance * (next - t), loss);
                if (done) break;
                if (next >= 1.0 || ambiguousBoundary(axis, start, dx, dy, dz, next)) return Double.NaN;
                energy *= transmissions[edge];
                int following = forward ? edge : edge - 1;
                double speed = refraction ? speeds[following] : 0.0;
                if (refraction && speed != segmentSpeeds[count]) {
                    if (candidate == null) offsets[count] = next * direction;
                    else {
                        fractions[count] = next;
                        materialsBefore[count] = layers.cells[i].material();
                        materialsAfter[count] = layers.cells[following].material();
                    }
                    segmentSpeeds[++count] = speed;
                }
                i = following;
                t = next;
            }
            double factor = (attenuation ? FrequencyMaterialRules.amplitudeFactor(loss) : 1.0) * Math.sqrt(energy);
            if (!refraction) return factor;
            if (candidate != null) return candidate.planar(start, end, axis, fractions, segmentSpeeds, materialsBefore, materialsAfter, count) ? factor : Double.NaN;
            boolean solved = count == 0 ? WaveParallelPathSolver.solveUniformInto(dx, dy, dz, segmentSpeeds[0], path) : solver.solveCardinalInto(start.x, start.y, start.z, end.x, end.y, end.z, axis, offsets, segmentSpeeds, count, path);
            return solved ? factor : Double.NaN;
        }

        boolean evaluatePhysical(FrequencyMaterialWorldSnapshot snapshot, FrequencyMaterialSectionSnapshot.LayerRuns layers, MinecraftWaveMediumResolver resolver, Vec3 start, Vec3 end, double frequencyHz, double propagationSpeed, double distance, boolean boundaryTransmission, WaveParallelPathSolver solver, WaveParallelPathSolver.Path path, MinecraftRefractedWavePath.Result result) {
            if (!prepare(layers, resolver, frequencyHz, propagationSpeed, true, boundaryTransmission)) return false;
            int axis = layers.axis;
            double from = axis == 1 ? start.x : axis == 2 ? start.y : start.z;
            double to = axis == 1 ? end.x : axis == 2 ? end.y : end.z;
            double direction = to - from;
            int voxel = (int) Math.floor(from), base = voxel & ~15;
            int first = voxel & 15, last = (int) Math.floor(to) - base;
            if (last < 0 || last >= 16 || direction < 0.0 && from == voxel) return false;
            boolean forward = direction >= 0.0;
            if (first == last || forward && layers.upper[first] > last || !forward && layers.lower[first] <= last) {
                return result.complete(0, distance, distance / speeds[first], snapshot.enabled() ? losses[first] * distance : 0.0, 1.0, 0, frequencyHz);
            }
            if ((axis != 1 && !interiorSectionSpan(start.x, end.x)) || (axis != 2 && !interiorSectionSpan(start.y, end.y)) || (axis != 4 && !interiorSectionSpan(start.z, end.z))) return false;
            if (slabFirst != 0 && (forward ? first < slabFirst && last >= slabLast : first >= slabLast && last < slabFirst)) {
                double entry = base + (forward ? slabFirst : slabLast), exit = base + (forward ? slabLast : slabFirst);
                if (!(forward ? entry > from && exit < to : entry < from && exit > to)) return false;
                double outerSpeed = speeds[0], innerSpeed = speeds[slabFirst];
                double energy = boundaryTransmission ? transmissions[slabFirst] * transmissions[slabLast] : 1.0;
                int boundaryCount = layers.cells[0].material().equals(layers.cells[slabFirst].material()) ? 0 : 2;
                if (outerSpeed == innerSpeed) {
                    double inner = distance * ((exit - entry) / direction);
                    double loss = snapshot.enabled() ? Math.fma(losses[0], distance - inner, losses[slabFirst] * inner) : 0.0;
                    return result.complete(0, distance, distance / outerSpeed, loss, energy, boundaryCount, frequencyHz);
                }
                if (!solver.solveCardinalSlabInto(start.x, start.y, start.z, end.x, end.y, end.z, axis, entry - from, exit - from, outerSpeed, innerSpeed, path)) return false;
                double ax = axis == 1 ? entry : path.x(0), ay = axis == 2 ? entry : path.y(0), az = axis == 4 ? entry : path.z(0);
                double bx = axis == 1 ? exit : path.x(1), by = axis == 2 ? exit : path.y(1), bz = axis == 4 ? exit : path.z(1);
                if (!withinSpan(ax, start.x, end.x) || !withinSpan(ay, start.y, end.y) || !withinSpan(az, start.z, end.z) || !withinSpan(bx, start.x, end.x) || !withinSpan(by, start.y, end.y) || !withinSpan(bz, start.z, end.z)) return false;
                if (!(forward ? entry < exit : entry > exit)) return false;
                double inner = path.slabInnerLength(), outer = path.slabOuterLength();
                if (!Double.isFinite(inner) || !Double.isFinite(outer)) {
                    inner = MaterialAttenuationMath.distanceMeters(bx - ax, by - ay, bz - az);
                    outer = MaterialAttenuationMath.distanceMeters(ax - start.x, ay - start.y, az - start.z) + MaterialAttenuationMath.distanceMeters(end.x - bx, end.y - by, end.z - bz);
                }
                double loss = snapshot.enabled() ? Math.fma(losses[0], outer, losses[slabFirst] * inner) : 0.0;
                result.ensureCapacity(2);
                result.crossing(0, ax, ay, az);
                result.crossing(1, bx, by, bz);
                return result.complete(2, outer + inner, outer / outerSpeed + inner / innerSpeed, loss, energy, boundaryCount, frequencyHz);
            }
            return evaluatePhysicalLayers(snapshot, layers, start, end, frequencyHz, distance, boundaryTransmission, solver, path, result, axis, from, to, direction, base, first, last, forward);
        }

        private boolean evaluatePhysicalLayers(FrequencyMaterialWorldSnapshot snapshot, FrequencyMaterialSectionSnapshot.LayerRuns layers, Vec3 start, Vec3 end, double frequencyHz, double distance, boolean boundaryTransmission, WaveParallelPathSolver solver, WaveParallelPathSolver.Path path, MinecraftRefractedWavePath.Result result, int axis, double from, double to, double direction, int base, int first, int last, boolean forward) {
            int count = 0, boundaryCount = 0;
            double energy = 1.0;
            segmentSpeeds[0] = speeds[first];
            for (int i = first;;) {
                int edge = forward ? layers.upper[i] : layers.lower[i];
                if (forward ? edge > last : edge <= last) break;
                double offset = base + edge - from;
                if (!(forward ? offset > 0.0 && offset < direction : offset < 0.0 && offset > direction)) return false;
                int following = forward ? edge : edge - 1;
                if (!layers.cells[i].material().equals(layers.cells[following].material())) {
                    boundaryCount++;
                    if (boundaryTransmission) energy *= transmissions[edge];
                }
                if (speeds[following] != segmentSpeeds[count]) {
                    offsets[count] = offset;
                    fractions[count] = base + edge;
                    segmentSpeeds[++count] = speeds[following];
                }
                i = following;
            }
            boolean solved = count == 0 || (count == 2 && segmentSpeeds[0] == segmentSpeeds[2] ? solver.solveCardinalSlabInto(start.x, start.y, start.z, end.x, end.y, end.z, axis, offsets, segmentSpeeds, path) : solver.solveCardinalInto(start.x, start.y, start.z, end.x, end.y, end.z, axis, offsets, segmentSpeeds, count, path));
            if (!solved) return false;
            result.ensureCapacity(count);
            double x = start.x, y = start.y, z = start.z, position = from, loss = 0.0, length = 0.0, delay = 0.0;
            int layer = first;
            boolean attenuation = snapshot.enabled();
            for (int i = 0; i <= count; i++) {
                double nextPosition = i == count ? to : fractions[i];
                double nx = i == count ? end.x : axis == 1 ? nextPosition : path.x(i);
                double ny = i == count ? end.y : axis == 2 ? nextPosition : path.y(i);
                double nz = i == count ? end.z : axis == 4 ? nextPosition : path.z(i);
                if (i < count) {
                    if (!withinSpan(nx, start.x, end.x) || !withinSpan(ny, start.y, end.y) || !withinSpan(nz, start.z, end.z)) return false;
                    result.crossing(i, nx, ny, nz);
                }
                double leg = count == 0 ? distance : MaterialAttenuationMath.distanceMeters(nx - x, ny - y, nz - z);
                if (!(leg > 0.0 && Double.isFinite(leg))) return false;
                length += leg;
                delay += leg / segmentSpeeds[i];
                if (attenuation) {
                    double cursor = position, span = nextPosition - position;
                    for (;;) {
                        int edge = forward ? layers.upper[layer] : layers.lower[layer];
                        double edgePosition = base + edge;
                        boolean done = forward ? edgePosition >= nextPosition : edgePosition <= nextPosition;
                        double finish = done ? nextPosition : edgePosition;
                        if (speeds[layer] != segmentSpeeds[i]) return false;
                        double part = cursor == position && done ? leg : leg * ((finish - cursor) / span);
                        loss = Math.fma(losses[layer], part, loss);
                        if (done) {
                            if (i < count && finish == edgePosition) layer = forward ? edge : edge - 1;
                            break;
                        }
                        layer = forward ? edge : edge - 1;
                        cursor = finish;
                    }
                }
                x = nx;
                y = ny;
                z = nz;
                position = nextPosition;
            }
            return result.complete(count, length, delay, loss, energy, boundaryCount, frequencyHz);
        }

        private static boolean withinSpan(double value, double first, double last) {
            return value >= Math.min(first, last) && value <= Math.max(first, last);
        }

        private static boolean interiorSectionSpan(double first, double last) {
            double base = (int) Math.floor(first) & ~15;
            double margin = Math.max(1.0e-9, 8.0 * Math.max(Math.ulp(base), Math.ulp(base + 16.0)));
            return Math.min(first, last) > base + margin && Math.max(first, last) < base + 16.0 - margin;
        }

        private static boolean ambiguousBoundary(int axis, Vec3 start, double dx, double dy, double dz, double fraction) {
            return (axis != 1 && FrequencyMaterialAttenuation.nearVoxelPlane(start.x, dx, fraction)) || (axis != 2 && FrequencyMaterialAttenuation.nearVoxelPlane(start.y, dy, fraction)) || (axis != 4 && FrequencyMaterialAttenuation.nearVoxelPlane(start.z, dz, fraction));
        }
    }

    double factorSnapshotProfiled(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double frequencyHz, double distanceMeters, FrequencySableReceptionSnapshot.SampleTimings timings) {
        SnapshotWorkspace workspace = snapshotWorkspaces.get();

        if (workspace.busy) {
            workspace = new SnapshotWorkspace();
        }

        workspace.begin(resolver, frequencyHz);
        workspace.profileBoundaries = true;

        try {
            long worldStarted = System.nanoTime();

            double attenuation = FrequencyMaterialAttenuation.factorSnapshotWithMaterials(snapshot, start, end, workspace, distanceMeters, frequencyHz);

            timings.worldNanos += System.nanoTime() - worldStarted - workspace.boundaryNanos;
            timings.waveNanos += workspace.boundaryNanos;

            long waveStarted = System.nanoTime();
            double result = Double.isFinite(attenuation) ? attenuation * workspace.accumulation.boundaries.directAmplitudeFactor() : Double.NaN;

            timings.waveNanos += System.nanoTime() - waveStarted;

            return result;
        } finally {
            workspace.end();
        }
    }

    public double factorSnapshotCombined(MaterialPathOverlay overlay, double distance, double frequencyHz, boolean attenuationEnabled) {
        if (!Double.isFinite(distance) || distance < 0.0 || !Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid snapshot wave path");
        }

        SnapshotWorkspace workspace = snapshotWorkspaces.get();
        if (workspace.busy) workspace = new SnapshotWorkspace();
        workspace.beginCombined(resolver, distance, frequencyHz, attenuationEnabled);

        try {
            return overlay.replayWithLoss(workspace.accumulation) ? workspace.accumulation.factor() : Double.NaN;
        } finally {
            workspace.end();
        }
    }

    public double factorSnapshotCombinedWithRefractionCandidate(MaterialPathOverlay overlay, Vec3 start, Vec3 end, double frequencyHz, double propagationSpeed, boolean attenuationEnabled, MinecraftRefractionCandidate candidate) {
        double distance = start.distanceTo(end);
        if (!Double.isFinite(distance) || !Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid snapshot wave path");
        }

        SnapshotWorkspace workspace = snapshotWorkspaces.get();
        if (workspace.busy) workspace = new SnapshotWorkspace();
        workspace.beginCombined(resolver, distance, frequencyHz, attenuationEnabled);
        boolean capturing = false;
        try {
            var consumer = candidate.begin(start, end, propagationSpeed, workspace.accumulation, false);
            capturing = true;
            boolean complete = overlay.replayWithLoss(consumer);
            double result = complete ? workspace.accumulation.factor() : Double.NaN;
            candidate.finish(Double.isFinite(result));
            return result;
        } finally {
            if (capturing) candidate.abort();
            workspace.end();
        }
    }

    public double attenuationFactor() {
        return attenuationFactor;
    }

    public double transmissionAmplitudeFactor() {
        return live.boundaries.directAmplitudeFactor();
    }

    public double transmittedEnergyFraction() {
        return live.boundaries.transmittedEnergyFraction();
    }

    public double reflectedEnergyFraction() {
        return live.boundaries.reflectedEnergyFraction();
    }

    public int boundaryCount() {
        return live.boundaries.boundaryCount();
    }
}