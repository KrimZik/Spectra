package com.krimzik.spectra.api.motion;

import com.krimzik.spectra.math.WavePathGeometry;

public record StructureMotionField(WavePathGeometry.Point origin, WavePathGeometry.Point velocity, WavePathGeometry.Point alongX, WavePathGeometry.Point alongY, WavePathGeometry.Point alongZ) {
    public boolean stationary() {
        return zero(velocity) && zero(alongX) && zero(alongY) && zero(alongZ);
    }

    public WavePathGeometry.Point velocityAt(WavePathGeometry.Point local) {
        double x = local.x() - origin.x(), y = local.y() - origin.y(), z = local.z() - origin.z();
        return new WavePathGeometry.Point(component(x, y, z, alongX.x(), alongY.x(), alongZ.x(), velocity.x()), component(x, y, z, alongX.y(), alongY.y(), alongZ.y(), velocity.y()), component(x, y, z, alongX.z(), alongY.z(), alongZ.z(), velocity.z()));
    }

    public void velocityAt(double localX, double localY, double localZ, double[] output, int offset) {
        double x = localX - origin.x(), y = localY - origin.y(), z = localZ - origin.z();
        output[offset] = component(x, y, z, alongX.x(), alongY.x(), alongZ.x(), velocity.x());
        output[offset + 1] = component(x, y, z, alongX.y(), alongY.y(), alongZ.y(), velocity.y());
        output[offset + 2] = component(x, y, z, alongX.z(), alongY.z(), alongZ.z(), velocity.z());
    }

    private static double component(double x, double y, double z, double alongX, double alongY, double alongZ, double velocity) {
        return Math.fma(x, alongX, Math.fma(y, alongY, Math.fma(z, alongZ, velocity)));
    }

    public static StructureMotionField fromSamples(WavePathGeometry.Point origin, WavePathGeometry.Point base, WavePathGeometry.Point x, WavePathGeometry.Point y, WavePathGeometry.Point z) {
        return new StructureMotionField(origin, base, difference(x, base), difference(y, base), difference(z, base));
    }

    private static boolean zero(WavePathGeometry.Point p) {
        return p.x() == 0.0 && p.y() == 0.0 && p.z() == 0.0;
    }

    private static WavePathGeometry.Point difference(WavePathGeometry.Point a, WavePathGeometry.Point b) {
        return new WavePathGeometry.Point(a.x() - b.x(), a.y() - b.y(), a.z() - b.z());
    }
}