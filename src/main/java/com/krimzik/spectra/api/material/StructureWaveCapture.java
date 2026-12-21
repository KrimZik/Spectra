package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.api.motion.StructureMotionField;

import java.util.Objects;

record StructureWaveCapture(Object owner, StructureMaterialCoverage coverage, StructureCoordinateFrame frame, StructureMotionField motion) {
    StructureWaveCapture {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(coverage);
        Objects.requireNonNull(frame);
        Objects.requireNonNull(motion);
    }

    WaveReceptionReflection.Ship ship(MinecraftWaveMediumResolver resolver) {
        var pose = StructureWaveFrame.pose(frame);
        var geometry = coverage.prepareGeometry(resolver).geometryEntry();
        return new WaveReceptionReflection.Ship(owner, pose, coverage.bounds(), geometry, motion);
    }
}