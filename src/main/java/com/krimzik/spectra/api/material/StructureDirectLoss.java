package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.MaterialAttenuationMath;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.propagation.geometry.SegmentAabbClip;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

final class StructureDirectLoss implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
    private static final ThreadLocal<StructureDirectLoss> WORKSPACES = ThreadLocal.withInitial(StructureDirectLoss::new);
    private final SegmentAabbClip.Interval interval = new SegmentAabbClip.Interval();
    private FrequencyMaterialRules.FrequencyLossLookup lookup;
    private double baseline, distance, loss;
    private boolean busy;

    static double factor(List<StructureWaveCapture> structures, Point start, Point end, double meters, double frequencyHz, double airLoss) {
        var workspace = WORKSPACES.get();
        if (workspace.busy) workspace = new StructureDirectLoss();
        workspace.busy = true;
        try {
            workspace.lookup = FrequencyMaterialRules.frequencyLossLookup(frequencyHz);
            if (workspace.lookup == null) workspace.lookup = FrequencyMaterialRules.activeFrequencyLookup();
            workspace.baseline = workspace.lookup == null ? airLoss : workspace.lookup.airLoss(airLoss);
            workspace.loss = 0.0;
            for (var structure : structures) if (!workspace.collect(structure, start, end, meters)) return Double.NaN;
            return Double.isFinite(workspace.loss) ? FrequencyMaterialRules.relativeAmplitudeFactor(workspace.loss) : workspace.loss == Double.POSITIVE_INFINITY ? 0.0 : Double.NaN;
        } finally {
            workspace.lookup = null;
            workspace.busy = false;
        }
    }

    private boolean collect(StructureWaveCapture structure, Point start, Point end, double meters) {
        var coverage = structure.coverage();
        var snapshot = coverage.snapshot();
        var bounds = coverage.bounds();
        if (!snapshot.currentRules()) return false;
        var a = structure.frame().toLocal(start);
        var b = structure.frame().toLocal(end);
        double ax = a.x(), ay = a.y(), az = a.z(), bx = b.x(), by = b.y(), bz = b.z();
        if (!(Double.isFinite(ax) && Double.isFinite(ay) && Double.isFinite(az) && Double.isFinite(bx) && Double.isFinite(by) && Double.isFinite(bz))) return false;
        if (ax == bx && ay == by && az == bz) return true;
        double maxX = (double) bounds.maxX() + 1.0, maxY = (double) bounds.maxY() + 1.0, maxZ = (double) bounds.maxZ() + 1.0;
        if (ax == bx && ax == maxX || ay == by && ay == maxY || az == bz && az == maxZ) return true;
        if (!SegmentAabbClip.clip(ax, ay, az, bx, by, bz, bounds.minX(), bounds.minY(), bounds.minZ(), maxX, maxY, maxZ, interval)) return true;
        double enter = interval.enter(), exit = interval.exit();
        distance = meters * (exit - enter);
        double dx = bx - ax, dy = by - ay, dz = bz - az;
        double sx = CapturedMaterialTraversal.snap(Math.fma(dx, enter, ax)), sy = CapturedMaterialTraversal.snap(Math.fma(dy, enter, ay)), sz = CapturedMaterialTraversal.snap(Math.fma(dz, enter, az));
        double ex = CapturedMaterialTraversal.snap(Math.fma(dx, exit, ax)), ey = CapturedMaterialTraversal.snap(Math.fma(dy, exit, ay)), ez = CapturedMaterialTraversal.snap(Math.fma(dz, exit, az));
        return StructureMaterialTraversal.collectLocal(snapshot, sx, sy, sz, ex, ey, ez, this);
    }

    @Override
    public void accept(ResourceLocation material, double from, double to, int axes) {
        throw new IllegalStateException("Missing exact material attenuation");
    }

    @Override
    public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double decibelsPerMeter) {
        double coefficient = lookup == null ? decibelsPerMeter : lookup.loss(material, decibelsPerMeter);
        loss = MaterialAttenuationMath.accumulateLoss(loss, coefficient - baseline, distance * (to - from));
    }
}
