package com.krimzik.spectra.math;

import com.krimzik.spectra.propagation.geometry.MaterialBoundaryScanner;
import org.jetbrains.annotations.ApiStatus;

@ApiStatus.Internal
public final class WaveInterfaceNormals {
    private static final WavePathGeometry.Point X = new WavePathGeometry.Point(1.0, 0.0, 0.0);
    private static final WavePathGeometry.Point Y = new WavePathGeometry.Point(0.0, 1.0, 0.0);
    private static final WavePathGeometry.Point Z = new WavePathGeometry.Point(0.0, 0.0, 1.0);

    private WaveInterfaceNormals() {}

    public static WavePathGeometry.Point cardinal(int axes) {
        return switch (axes) {
            case MaterialBoundaryScanner.X_AXIS -> X;
            case MaterialBoundaryScanner.Y_AXIS -> Y;
            case MaterialBoundaryScanner.Z_AXIS -> Z;
            default -> null;
        };
    }

    public static boolean parallel(WavePathGeometry.Point first, WavePathGeometry.Point second) {
        return first != null && second != null && (first == second || (first.x() == second.x() && first.y() == second.y() && first.z() == second.z()) || (first.x() == -second.x() && first.y() == -second.y() && first.z() == -second.z()));
    }
}