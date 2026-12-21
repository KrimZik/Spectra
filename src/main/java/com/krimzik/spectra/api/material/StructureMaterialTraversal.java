package com.krimzik.spectra.api.material;

import com.krimzik.spectra.propagation.geometry.MaterialBoundaryScanner;

final class StructureMaterialTraversal implements MaterialBoundaryScanner.MaterialSampler<FrequencyMaterialSectionSnapshot.Cell>, MaterialBoundaryScanner.BoundaryConsumer<FrequencyMaterialSectionSnapshot.Cell> {
    private static final ThreadLocal<StructureMaterialTraversal> WORKSPACES = ThreadLocal.withInitial(StructureMaterialTraversal::new);

    private StructureMaterialSnapshot snapshot;
    private boolean busy;
    private FrequencyMaterialAttenuation.MaterialSegmentConsumer consumer;
    private FrequencyMaterialSectionSnapshot section;
    private FrequencyMaterialSectionSnapshot.Cell uniform, last;
    private FrequencyMaterialSectionSnapshot.MaterialGrid grid;
    private int sectionX, sectionY, sectionZ, enteredAxes;
    private double from;

    static boolean collectLocal(StructureMaterialSnapshot snapshot, double startX, double startY, double startZ, double endX, double endY, double endZ, FrequencyMaterialAttenuation.MaterialSegmentConsumer consumer) {
        var workspace = WORKSPACES.get();
        if (workspace.busy) workspace = new StructureMaterialTraversal();
        workspace.busy = true;
        try {
            return workspace.collect(snapshot, startX, startY, startZ, endX, endY, endZ, consumer);
        } finally {
            workspace.busy = false;
        }
    }

    private boolean collect(StructureMaterialSnapshot snapshot, double startX, double startY, double startZ, double endX, double endY, double endZ, FrequencyMaterialAttenuation.MaterialSegmentConsumer consumer) {
        if (!snapshot.currentRules() || !valid(startX) || !valid(startY) || !valid(startZ) || !valid(endX) || !valid(endY) || !valid(endZ)) return false;
        if (startX == endX && startY == endY && startZ == endZ) return true;
        int x = interiorVoxel(startX, endX), y = interiorVoxel(startY, endY), z = interiorVoxel(startZ, endZ);
        int ex = interiorVoxel(endX, startX), ey = interiorVoxel(endY, startY), ez = interiorVoxel(endZ, startZ);
        if ((((x ^ ex) | (y ^ ey) | (z ^ ez)) >> 4) == 0) {
            var local = snapshot.section(x >> 4, y >> 4, z >> 4);
            var cell = local.uniformCell();
            if (cell == null) {
                var materialGrid = local.grid();
                int region = materialGrid.region(x & 15, y & 15, z & 15);
                if (region >= 0 && (((x ^ ex) | (y ^ ey) | (z ^ ez)) >> (1 + (region >>> 12))) == 0) cell = materialGrid.paletteCell(region & 0x0FFF);
            }

            if (cell != null) {
                consumer.acceptWithLoss(cell.material(), 0.0, 1.0, 0, cell.lossDbPerMeter());
                return snapshot.currentRules();
            }

            var layers = local.grid().layers();
            if (layers != null && FrequencyMaterialAttenuation.collectProvenPlanarMaterials(layers, startX, startY, startZ, endX, endY, endZ, consumer)) return snapshot.currentRules();
        }

        this.snapshot = snapshot;
        this.consumer = consumer;
        from = 0.0;
        enteredAxes = 0;
        try {
            int boundaries = MaterialBoundaryScanner.scan(startX + 0.0, startY + 0.0, startZ + 0.0, endX + 0.0, endY + 0.0, endZ + 0.0, this, this);
            if (boundaries < 0 || last == null) return false;
            emit(last, 1.0);
            return snapshot.currentRules();
        } finally {
            this.snapshot = null;
            this.consumer = null;
            section = null;
            uniform = last = null;
            grid = null;
        }
    }

    private static boolean valid(double coordinate) {
        return coordinate > Integer.MIN_VALUE && coordinate < Integer.MAX_VALUE;
    }

    private static int interiorVoxel(double coordinate, double other) {
        int voxel = (int) Math.floor(coordinate);
        return other < coordinate && coordinate == voxel ? voxel - 1 : voxel;
    }

    @Override
    public FrequencyMaterialSectionSnapshot.Cell materialAt(int x, int y, int z) {
        int sx = x >> 4, sy = y >> 4, sz = z >> 4;
        if (section == null || sx != sectionX || sy != sectionY || sz != sectionZ) {
            section = snapshot.section(sx, sy, sz);
            sectionX = sx; sectionY = sy; sectionZ = sz;
            uniform = section.uniformCell();
            grid = uniform == null ? section.grid() : null;
        }

        return last = uniform != null ? uniform : grid.cell(x & 15, y & 15, z & 15);
    }

    @Override
    public void onBoundary(FrequencyMaterialSectionSnapshot.Cell previous, FrequencyMaterialSectionSnapshot.Cell current, double fraction, int axes) {
        emit(previous, fraction);
        enteredAxes = fraction == 0.0 ? 0 : axes;
    }

    private void emit(FrequencyMaterialSectionSnapshot.Cell cell, double to) {
        if (to > from) {
            consumer.acceptWithLoss(cell.material(), from, to, enteredAxes, cell.lossDbPerMeter());
            from = to;
        }
    }
}