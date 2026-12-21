package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathSolver;

import java.util.ArrayList;
import java.util.List;

final class StructureMaterialGeometry {
    private final StructureMaterialSnapshot snapshot;
    private final StructureMaterialCoverage coverage;
    private volatile WaveMaterialGeometryCache.Entry geometryEntry;
    private final MinecraftWaveMediumResolver resolver;
    private final WaveMaterialGeometryCache.Bounds bounds;
    private final WaveMaterialGeometryCache.Prepared prepared;

    private StructureMaterialGeometry(StructureMaterialCoverage coverage, MinecraftWaveMediumResolver resolver, WaveMaterialGeometryCache.Bounds bounds, WaveMaterialGeometryCache.Prepared prepared) {
        this.coverage = coverage;
        this.snapshot = coverage.snapshot();
        this.resolver = resolver;
        this.bounds = bounds;
        this.prepared = prepared;
    }

    static StructureMaterialGeometry prepare(StructureMaterialCoverage coverage, MinecraftWaveMediumResolver resolver) {
        var snapshot = coverage.snapshot();
        var owned = coverage.bounds();
        snapshot.requireCurrentRules();
        if (resolver.hasStateSpecificRules()) throw new IllegalArgumentException("Reflection geometry requires material-level rules");
        var bounds = new WaveMaterialGeometryCache.Bounds(Math.subtractExact(owned.minX(), 1), Math.subtractExact(owned.minY(), 1), Math.subtractExact(owned.minZ(), 1), Math.addExact(owned.maxX(), 1), Math.addExact(owned.maxY(), 1), Math.addExact(owned.maxZ(), 1));
        var tiles = bounds.tiles();
        var grids = new ArrayList<WaveMaterialGeometry.CellGrid>(tiles.size());
        for (var tile : tiles) grids.add(WaveMaterialGeometry.captureGrid(snapshot::material, tile));
        var geometry = WaveMaterialGeometry.mergeTiles(grids, bounds, 0);
        var surfaces = geometry.reflectionSurfaces(resolver, 1.0);
        var prepared = new WaveMaterialGeometryCache.Prepared(WavePathSolver.prepareSurfaces(surfaces), surfaces.size(), geometry.interfaces().size(), geometry.missingCells(), geometry.cells(), grids.size() == 1 ? grids.getFirst() : null, List.copyOf(grids), surfaces, new WaveMaterialGeometry.DiffractionGeometry());
        snapshot.requireCurrentRules();
        return new StructureMaterialGeometry(coverage, resolver, bounds, prepared);
    }

    WaveMaterialGeometryCache.Entry geometryEntry() {
        snapshot.requireCurrentRules();
        var entry = geometryEntry;
        if (entry != null) return entry;
        synchronized (this) {
            entry = geometryEntry;
            if (entry == null) geometryEntry = entry = WaveMaterialGeometryCache.Entry.forStructure(coverage, this);
            return entry;
        }
    }

    MinecraftWaveMediumResolver resolver() { return resolver; }
    WaveMaterialGeometryCache.Bounds bounds() { return bounds; }
    long geometryRevision() { return snapshot.geometryRevision(); }

    WaveMaterialGeometryCache.Prepared prepared() {
        snapshot.requireCurrentRules();
        return prepared;
    }

    List<WaveMaterialGeometry.DiffractionEdge> diffractionEdges() {
        snapshot.requireCurrentRules();
        var result = prepared.diffraction().edges(prepared.tiles());
        snapshot.requireCurrentRules();
        return result;
    }

    WaveDiffractionPairs diffractionPairs() {
        snapshot.requireCurrentRules();
        var result = prepared.diffraction().pairs(prepared.tiles());
        snapshot.requireCurrentRules();
        return result;
    }
}