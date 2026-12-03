package com.krimzik.spectra.math;

import org.jetbrains.annotations.ApiStatus;

@ApiStatus.Internal
public final class WavePathGeometry {
    public record Point(double x, double y, double z) {
        public Point {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("Invalid point");
            }
        }

        public double distanceTo(Point other) {
            return Math.sqrt(Math.fma(x - other.x, x - other.x,
                    Math.fma(y - other.y, y - other.y, (z - other.z) * (z - other.z))));
        }
    }

    private WavePathGeometry() {}

    public static Point reflectionPoint(Point source, Point receiver, Point planePoint, Point planeNormal) {
        double nx = planeNormal.x();
        double ny = planeNormal.y();
        double nz = planeNormal.z();
        double normSquared = Math.fma(nx, nx, Math.fma(ny, ny, nz * nz));
        if (!(normSquared > 0.0)) {
            throw new IllegalArgumentException("Zero plane normal");
        }

        double inverseNorm = 1.0 / Math.sqrt(normSquared);
        nx *= inverseNorm;
        ny *= inverseNorm;
        nz *= inverseNorm;

        double sourceSide = Math.fma(source.x() - planePoint.x(), nx, Math.fma(source.y() - planePoint.y(), ny, (source.z() - planePoint.z()) * nz));
        double receiverSide = Math.fma(receiver.x() - planePoint.x(), nx, Math.fma(receiver.y() - planePoint.y(), ny, (receiver.z() - planePoint.z()) * nz));
        if (sourceSide * receiverSide <= 0.0) {
            return null;
        }

        double mirrorX = source.x() - 2.0 * sourceSide * nx;
        double mirrorY = source.y() - 2.0 * sourceSide * ny;
        double mirrorZ = source.z() - 2.0 * sourceSide * nz;

        double denominator = sourceSide + receiverSide;
        if (denominator == 0.0) {
            return null;
        }

        double t = sourceSide / denominator;
        return new Point(Math.fma(receiver.x() - mirrorX, t, mirrorX), Math.fma(receiver.y() - mirrorY, t, mirrorY), Math.fma(receiver.z() - mirrorZ, t, mirrorZ));
    }

    public static Point refractedDirection(Point incident, Point boundaryNormal, double speedBefore, double speedAfter) {
        if (!(Double.isFinite(speedBefore) && speedBefore > 0.0 && Double.isFinite(speedAfter) && speedAfter > 0.0)) {
            throw new IllegalArgumentException("Invalid medium speed");
        }

        double ix = incident.x();
        double iy = incident.y();
        double iz = incident.z();
        double nx = boundaryNormal.x();
        double ny = boundaryNormal.y();
        double nz = boundaryNormal.z();
        double incidentLength = Math.sqrt(Math.fma(ix, ix, Math.fma(iy, iy, iz * iz)));
        double normalLength = Math.sqrt(Math.fma(nx, nx, Math.fma(ny, ny, nz * nz)));
        if (!(incidentLength > 0.0 && normalLength > 0.0)) {
            throw new IllegalArgumentException("Zero direction");
        }

        ix /= incidentLength;
        iy /= incidentLength;
        iz /= incidentLength;
        nx /= normalLength;
        ny /= normalLength;
        nz /= normalLength;

        double cosine = Math.fma(ix, nx, Math.fma(iy, ny, iz * nz));
        if (cosine < 0.0) {
            throw new IllegalArgumentException("Normal must point into second medium");
        }
        double ratio = speedAfter / speedBefore;
        double tx = ratio * (ix - cosine * nx);
        double ty = ratio * (iy - cosine * ny);
        double tz = ratio * (iz - cosine * nz);
        double tangentialSquared = Math.fma(tx, tx, Math.fma(ty, ty, tz * tz));
        if (tangentialSquared > 1.0) {
            return null;
        }

        double normalComponent = Math.sqrt(Math.max(0.0, 1.0 - tangentialSquared));
        return new Point(Math.fma(normalComponent, nx, tx), Math.fma(normalComponent, ny, ty), Math.fma(normalComponent, nz, tz));
    }

    public static double knifeEdgeLossDb(double wavelength, double distanceToEdge, double distanceFromEdge, double obstructionHeight) {
        if (!(Double.isFinite(wavelength) && wavelength > 0.0 && Double.isFinite(distanceToEdge) && distanceToEdge > 0.0 && Double.isFinite(distanceFromEdge) && distanceFromEdge > 0.0 && Double.isFinite(obstructionHeight))) {
            throw new IllegalArgumentException("Invalid diffraction geometry");
        }

        double v = obstructionHeight * Math.sqrt(2.0 * (distanceToEdge + distanceFromEdge) / (wavelength * distanceToEdge * distanceFromEdge));
        if (v <= -0.78) {
            return 0.0;
        }
        double shifted = v - 0.1;
        return Math.max(0.0, 6.9 + 20.0 * Math.log10(Math.sqrt(shifted * shifted + 1.0) + shifted));
    }
}