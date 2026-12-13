package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveRefractionChain;
import com.krimzik.spectra.math.WaveInterfaceNormals;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WaveParallelPathSolver;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.ApiStatus;
import org.joml.Vector3d;
import dev.ryanhcode.sable.companion.math.Pose3d;

import java.util.Arrays;
import java.util.Objects;

@ApiStatus.Internal
public final class MinecraftRefractionCandidate implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
    private final WaveRefractionChain chain = new WaveRefractionChain();
    private FrequencyMaterialRules.RefractionSpeeds speeds;
    private FrequencyMaterialAttenuation.MaterialSegmentConsumer delegate;
    private ResourceLocation previous;
    private double previousSpeed;
    private double referenceSpeed;
    private boolean worldAxes;
    private boolean active;
    private ResourceLocation[] before = new ResourceLocation[4], after = new ResourceLocation[4];
    private boolean[] worldFaces = new boolean[4];
    private WaveMaterialGeometry.ShipFrame[] shipFrames = new WaveMaterialGeometry.ShipFrame[4];
    private int[] shipAxes = new int[4];
    private byte[] shipExterior = new byte[4];
    private double[] shipPlanes = new double[4];
    private long revision;
    private Vector3d crossingScratch;
    private int count;
    private double runStart, runEnd;
    private int runAxes;
    private WavePathGeometry.Point runNormal;
    private boolean captureValid;

    void uniform(Vec3 start, Vec3 end, double referenceSpeed, double speed) {
        if (active) throw new IllegalStateException("Refraction candidate is already in use");
        clearFaces();
        revision = FrequencyMaterialRules.revision();
        chain.setUniform(start.x, start.y, start.z, end.x, end.y, end.z, referenceSpeed, speed);
    }

    boolean planarSlab(Vec3 start, Vec3 end, int axis, double first, double second, double outerSpeed, double innerSpeed, ResourceLocation outer, ResourceLocation inner) {
        if (active) throw new IllegalStateException("Refraction candidate is already in use");
        clearFaces();
        revision = FrequencyMaterialRules.revision();
        if (!chain.setCardinalSlab(start.x, start.y, start.z, end.x, end.y, end.z, axis, first, second, outerSpeed, innerSpeed)) return false;
        before[0] = after[1] = outer;
        after[0] = before[1] = inner;
        worldFaces[0] = worldFaces[1] = true;
        count = 2;
        return true;
    }

    boolean planar(Vec3 start, Vec3 end, int axis, double[] fractions, double[] speeds, ResourceLocation[] materialsBefore, ResourceLocation[] materialsAfter, int count) {
        if (active) throw new IllegalStateException("Refraction candidate is already in use");
        clearFaces();
        revision = FrequencyMaterialRules.revision();
        if (!chain.setCardinal(start.x, start.y, start.z, end.x, end.y, end.z, axis, fractions, speeds, count)) return false;
        if (count > before.length) {
            int capacity = Math.max(count, before.length << 1);
            before = Arrays.copyOf(before, capacity);
            after = Arrays.copyOf(after, capacity);
            worldFaces = Arrays.copyOf(worldFaces, capacity);
            shipFrames = Arrays.copyOf(shipFrames, capacity);
            shipAxes = Arrays.copyOf(shipAxes, capacity);
            shipExterior = Arrays.copyOf(shipExterior, capacity);
            shipPlanes = Arrays.copyOf(shipPlanes, capacity);
        }
        System.arraycopy(materialsBefore, 0, before, 0, count);
        System.arraycopy(materialsAfter, 0, after, 0, count);
        Arrays.fill(worldFaces, 0, count, true);
        this.count = count;
        return true;
    }

    FrequencyMaterialAttenuation.MaterialSegmentConsumer begin(Vec3 start, Vec3 end, double referenceSpeed, FrequencyMaterialAttenuation.MaterialSegmentConsumer delegate, boolean worldAxes) {
        return begin(start.x, start.y, start.z, end.x, end.y, end.z, referenceSpeed, delegate, worldAxes);
    }

    FrequencyMaterialAttenuation.MaterialSegmentConsumer begin(double startX, double startY, double startZ, double endX, double endY, double endZ, double referenceSpeed, FrequencyMaterialAttenuation.MaterialSegmentConsumer delegate, boolean worldAxes) {
        if (active) throw new IllegalStateException("Refraction candidate is already in use");
        chain.begin(startX, startY, startZ, endX, endY, endZ, referenceSpeed);
        clearFaces();
        revision = FrequencyMaterialRules.revision();
        runStart = runEnd = 0.0;
        runAxes = 0;
        runNormal = null;
        captureValid = true;
        this.referenceSpeed = referenceSpeed;
        this.delegate = delegate;
        this.worldAxes = worldAxes;
        speeds = FrequencyMaterialRules.captureRefractionSpeeds();
        previous = null;
        active = true;
        return speeds.configured() ? this : delegate;
    }

    @Override
    public void accept(ResourceLocation material, double from, double to, int axes) {
        delegate.accept(material, from, to, axes);
        capture(material, from, to, worldAxes ? axes : 0, null, worldAxes, null, 0, Double.NaN, 0);
    }

    @Override
    public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
        delegate.acceptWithLoss(material, from, to, axes, loss);
        capture(material, from, to, worldAxes ? axes : 0, null, worldAxes, null, 0, Double.NaN, 0);
    }

    void acceptOriented(ResourceLocation material, double from, double to, int axes, double loss, WavePathGeometry.Point normal, boolean worldFace, WaveMaterialGeometry.ShipFrame owner, int signedAxis, double plane, int exterior) {
        delegate.acceptWithLoss(material, from, to, axes, loss);
        capture(material, from, to, worldFace ? axes : 0, normal, worldFace, owner, signedAxis, plane, exterior);
    }

    void captureWorldTransition(ResourceLocation material, double from, double to, int axes) {
        if (previous != null && from >= runEnd && from <= 1.0) runEnd = from;
        capture(material, from, to, axes, null, true, null, 0, Double.NaN, 0);
    }

    void finishWorldTraversal(double end) {
        if (previous != null && end >= runEnd && end <= 1.0) runEnd = end;
    }

    private void capture(ResourceLocation material, double from, double to, int axes, WavePathGeometry.Point normal, boolean worldFace, WaveMaterialGeometry.ShipFrame frame, int signedAxis, double plane, int exterior) {
        if (!captureValid) return;
        if (!(from == runEnd && to >= from && to <= 1.0)) {
            captureValid = false;
            return;
        }

        if (from == to) return;
        if (previous != material && (previous == null || !previous.equals(material))) {
            double speed = speeds.speed(material, referenceSpeed);
            if (!(speed > 0.0 && Double.isFinite(speed))) {
                captureValid = false;
                return;
            }

            if (previous != null && speed != previousSpeed) {
                chain.accept(previousSpeed, runStart, from, runAxes, runNormal);
                if (count == before.length) {
                    int capacity = count << 1;
                    before = Arrays.copyOf(before, capacity);
                    after = Arrays.copyOf(after, capacity);
                    worldFaces = Arrays.copyOf(worldFaces, capacity);
                    shipFrames = Arrays.copyOf(shipFrames, capacity);
                    shipAxes = Arrays.copyOf(shipAxes, capacity);
                    shipExterior = Arrays.copyOf(shipExterior, capacity);
                    shipPlanes = Arrays.copyOf(shipPlanes, capacity);
                }
                runStart = from;
                runAxes = axes;
                runNormal = worldFace ? WaveInterfaceNormals.cardinal(axes) : normal;
                before[count] = previous;
                after[count] = material;
                worldFaces[count] = worldFace && runNormal != null;
                shipFrames[count] = !worldFace && normal != null && signedAxis != 0 && Double.isFinite(plane) ? frame : null;
                shipAxes[count] = signedAxis;
                shipPlanes[count] = plane;
                shipExterior[count] = (byte) exterior;
                count++;
            }
            previousSpeed = speed;
            previous = material;
        }

        runEnd = to;
    }

    public ResourceLocation materialBefore(int index) { return before[Objects.checkIndex(index, chain.boundaryCount())]; }
    public ResourceLocation materialAfter(int index) { return after[Objects.checkIndex(index, chain.boundaryCount())]; }
    public boolean worldFace(int index) { return worldFaces[Objects.checkIndex(index, chain.boundaryCount())]; }

    WaveMaterialGeometry.ShipFrame shipFrame(int index) { return shipFrames[Objects.checkIndex(index, chain.boundaryCount())]; }
    int shipAxis(int index) { return shipAxes[Objects.checkIndex(index, chain.boundaryCount())]; }
    double shipPlane(int index) { return shipPlanes[Objects.checkIndex(index, chain.boundaryCount())]; }

    boolean matchesPath(WaveParallelPathSolver.Path path) {
        return revision == FrequencyMaterialRules.revision() && chain.complete() && count == chain.boundaryCount() && path.count() == count && Double.isFinite(path.distance());
    }

    boolean matchesWorldCrossing(WaveMaterialGeometryCache.Entry geometry, double x, double y, double z, int i) {
        if (!worldFaces[i]) return false;
        int axes = chain.enteredAxes(i);
        double direction = chain.cardinalDirection(axes);
        return direction != 0.0 && geometry.matchesMaterialInterface(axes, chain.cardinalPlane(i), x, y, z, direction > 0.0 ? before[i] : after[i], direction > 0.0 ? after[i] : before[i]);
    }

    boolean matchesShipCrossing(WaveMaterialGeometryCache.Entry world, WaveMaterialGeometryCache.Entry geometry, Pose3d pose, double x, double y, double z, int i) {
        if (shipFrames[i] == null || !geometry.geometryRevisionCurrent()) return false;
        if (crossingScratch == null) crossingScratch = new Vector3d();
        int exterior = shipExterior[i];
        ResourceLocation localBefore = exterior > 0 ? FrequencyMaterialClassifier.AIR : before[i], localAfter = exterior < 0 ? FrequencyMaterialClassifier.AIR : after[i];
        if (exterior != 0 && !world.matchesMaterialAt(x, y, z, exterior > 0 ? before[i] : after[i])) return false;
        return geometry.matchesShipInterface(pose, crossingScratch, shipAxes[i], shipPlanes[i], x, y, z, localBefore, localAfter);
    }

    void clear() {
        if (active) throw new IllegalStateException("Refraction candidate is already in use");
        chain.clear();
        clearFaces();
    }

    private void clearFaces() {
        if (count != 0) Arrays.fill(shipFrames, 0, count, null);
        count = 0;
    }

    void finish(boolean success) {
        if (success && captureValid && revision == FrequencyMaterialRules.revision()) {
            if (!speeds.configured()) chain.finishUniform(referenceSpeed);
            else if (count == 0 && previous != null && runEnd == 1.0) chain.finishUniform(previousSpeed);
            else {
                if (previous != null) chain.accept(previousSpeed, runStart, runEnd, runAxes, runNormal);
                if (chain.finish() && chain.boundaryCount() != count) chain.clear();
            }
        } else {
            chain.clear();
        }

        if (!chain.complete()) clearFaces();
        release();
    }

    void abort() {
        if (active) {
            chain.clear();
            clearFaces();
            release();
        }
    }

    private void release() {
        active = false;
        speeds = null;
        delegate = null;
        previous = null;
    }

    public WaveRefractionChain chain() {
        return chain;
    }
}