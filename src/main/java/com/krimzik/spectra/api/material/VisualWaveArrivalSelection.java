package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencyEngine.VisualPath;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.math.WavePathSolver;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class VisualWaveArrivalSelection extends WaveArrivalSelection {
    private final Arrival[] arrivals = new Arrival[7];

    private record Arrival(List<Vec3> points, int interactions, double frequency, double amplitude, double delay, double phase) {}

    @Override
    void reset(int maxPaths, double frequency) {
        super.reset(maxPaths, frequency);
        Arrays.fill(arrivals, null);
    }

    private void store(int slot, List<Vec3> points, int interactions, double frequency, double amplitude, double delay, double phase) {
        System.arraycopy(arrivals, slot, arrivals, slot + 1, size() - slot - 1);
        arrivals[slot] = new Arrival(points, interactions, frequency, amplitude, delay, phase);
    }

    private static Vec3 vec(Point point) { return new Vec3(point.x(), point.y(), point.z()); }

    @Override
    public void accept(Point edge, double amplitude, double delay, double phase) {
        acceptEdge(carrierFrequency(), amplitude, delay, phase, edge);
    }

    @Override
    void acceptEdge(double frequency, double amplitude, double delay, double phase, Point edge) {
        int slot = insert(frequency, amplitude, delay, phase);
        if (slot >= 0) store(slot, List.of(vec(edge)), VisualPath.DIFFRACTION, frequency, amplitude, delay, phase);
    }

    @Override
    void acceptPair(double frequency, double amplitude, double delay, double phase, Point first, Point second, WaveDiffractionPaths.Frame frame) {
        int slot = insert(frequency, amplitude, delay, phase);
        if (slot >= 0) store(slot, List.of(vec(frame == null ? first : frame.worldPoint(first)), vec(frame == null ? second : frame.worldPoint(second))), VisualPath.DIFFRACTION, frequency, amplitude, delay, phase);
    }

    @Override
    void acceptMixed(double frequency, double amplitude, double delay, double phase, Point bounce, Point edge, boolean reverse) {
        int slot = insert(frequency, amplitude, delay, phase);
        if (slot >= 0) store(slot, reverse ? List.of(vec(edge), vec(bounce)) : List.of(vec(bounce), vec(edge)), VisualPath.REFLECTION | VisualPath.DIFFRACTION, frequency, amplitude, delay, phase);
    }

    void acceptReflection(List<WavePathSolver.Bounce> bounces, double frequency, double amplitude, double delay, double phase) {
        int slot = insert(frequency, amplitude, delay, phase);
        if (slot >= 0) store(slot, bounces.stream().map(bounce -> vec(bounce.point())).toList(), VisualPath.REFLECTION, frequency, amplitude, delay, phase);
    }

    void acceptJoint(MinecraftJointWavePath.Result result, double frequency, double amplitude, double delay, double phase) {
        int slot = insert(frequency, amplitude, delay, phase);
        if (slot < 0) return;
        var points = new ArrayList<Vec3>(result.crossingCount());
        int interactions = 0;
        for (int i = 0; i < result.crossingCount(); i++) {
            points.add(new Vec3(result.x(i), result.y(i), result.z(i)));
            interactions |= result.reflection(i) ? VisualPath.REFLECTION : VisualPath.REFRACTION;
        }
        store(slot, List.copyOf(points), interactions, frequency, amplitude, delay, phase);
    }

    @Override
    void acceptSpectral(double frequency, double amplitude, double delay, double phase) {
        throw new IllegalStateException("Visual arrival requires interaction geometry");
    }

    void forEachVisual(WaveReceptionReflection.Capture.VisualComponent consumer) {
        for (int i = 0; i < size(); i++) {
            var arrival = arrivals[i];
            consumer.accept(arrival.points(), arrival.interactions(), arrival.frequency(), arrival.amplitude(), arrival.delay(), arrival.phase());
        }
    }
}