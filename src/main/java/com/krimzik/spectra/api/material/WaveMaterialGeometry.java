package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveBoundaryMath;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class WaveMaterialGeometry {
    private static final WavePathGeometry.Point X = new WavePathGeometry.Point(1.0, 0.0, 0.0);
    private static final WavePathGeometry.Point Y = new WavePathGeometry.Point(0.0, 1.0, 0.0);
    private static final WavePathGeometry.Point Z = new WavePathGeometry.Point(0.0, 0.0, 1.0);
    private static final int MAX_CELLS = 32_768;

    record Interface(int x, int y, int z, int axis, ResourceLocation negative, ResourceLocation positive) {}
    record Geometry(List<Interface> interfaces, int cells, int missingCells) {
        Geometry {
            interfaces = List.copyOf(interfaces);
        }

        List<WavePathSolver.Surface> reflectionSurfaces(MinecraftWaveMediumResolver resolver, double frequencyHz) {
            Map<ResourceLocation, Double> impedances = new HashMap<>();
            List<WavePathSolver.Surface> surfaces = new ArrayList<>(interfaces.size());
            for (Interface face : interfaces) {
                double negative = impedances.computeIfAbsent(face.negative(), material -> resolver.resolveMaterial(material, frequencyHz).impedance());
                double positive = impedances.computeIfAbsent(face.positive(), material -> resolver.resolveMaterial(material, frequencyHz).impedance());
                double coefficient = WaveBoundaryMath.reflectionCoefficient(negative, positive);
                if (coefficient == 0.0) continue;
                int axis = face.axis();
                var center = new WavePathGeometry.Point(face.x() + (axis == 0 ? 1.0 : 0.5), face.y() + (axis == 1 ? 1.0 : 0.5), face.z() + (axis == 2 ? 1.0 : 0.5));
                surfaces.add(new WavePathSolver.Surface(center, axis == 0 ? X : axis == 1 ? Y : Z, axis == 0 ? Y : X, axis == 2 ? Y : Z, 0.5, 0.5, coefficient, true));
            }
            return List.copyOf(surfaces);
        }
    }

    record CellGrid(Geometry geometry, ResourceLocation[] materials, Object[] identities, int reusedCells, int minX, int minY, int minZ, int width, int height, int depth) {}

    static CellGrid refresh(FrequencyMaterialWorldSnapshot snapshot, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, CellGrid previous) {
        return refresh(snapshot, minX, minY, minZ, maxX, maxY, maxZ, previous, null);
    }

    private static final Object OUTSIDE_PLOT = new Object();

    static CellGrid refresh(FrequencyMaterialWorldSnapshot snapshot, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, CellGrid previous, WaveMaterialGeometryCache.Bounds owned) {
        long width = (long) maxX - minX + 1, height = (long) maxY - minY + 1, depth = (long) maxZ - minZ + 1;
        if (width <= 0 || height <= 0 || depth <= 0 || width > MAX_CELLS || height > MAX_CELLS || depth > MAX_CELLS || width * height * depth > MAX_CELLS) throw new IllegalArgumentException("Invalid wave geometry bounds");
        int w = (int) width, h = (int) height, d = (int) depth;
        if (previous != null && (previous.minX != minX || previous.minY != minY || previous.minZ != minZ || previous.width != w || previous.height != h || previous.depth != d)) previous = null;
        int count = w * h * d;
        ResourceLocation[] materials = new ResourceLocation[count];
        Object[] identities = new Object[count];
        int reused = 0, missing = 0;
        for (int y = 0; y < h; y++) for (int z = 0; z < d; z++) for (int x = 0; x < w; x++) {
            int index = (y * d + z) * w + x;
            int bx = minX + x, by = minY + y, bz = minZ + z;
            boolean outside = owned != null && !owned.containsCell(bx, by, bz);
            Object identity = outside ? OUTSIDE_PLOT : snapshot.sectionIdentityAt(bx, by, bz);
            identities[index] = identity;
            if (previous != null && previous.materials.length == count && identity != null && identity == previous.identities[index]) {
                materials[index] = previous.materials[index];
                reused++;
            } else {
                materials[index] = outside ? FrequencyMaterialClassifier.AIR : material(snapshot, bx, by, bz);
            }
            if (materials[index] == null) missing++;
        }
        return new CellGrid(reused == count ? previous.geometry : interfaces(materials, w, h, d, minX, minY, minZ, missing), materials, identities, reused, minX, minY, minZ, w, h, d);
    }

    @FunctionalInterface
    interface MaterialReader {
        ResourceLocation material(int x, int y, int z);
    }

    private WaveMaterialGeometry() {}

    static Geometry capture(FrequencyMaterialWorldSnapshot snapshot, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return capture((x, y, z) -> material(snapshot, x, y, z), minX, minY, minZ, maxX, maxY, maxZ);
    }

    static Geometry capture(MaterialReader reader, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        long width = (long) maxX - minX + 1, height = (long) maxY - minY + 1, depth = (long) maxZ - minZ + 1;
        if (width <= 0 || height <= 0 || depth <= 0 || width > MAX_CELLS || height > MAX_CELLS || depth > MAX_CELLS || width * height * depth > MAX_CELLS) throw new IllegalArgumentException("Invalid wave geometry bounds");
        int w = (int) width, h = (int) height, d = (int) depth;
        ResourceLocation[] cells = new ResourceLocation[w * h * d];
        int missing = 0;
        for (int y = 0; y < h; y++) {
            for (int z = 0; z < d; z++) {
                for (int x = 0; x < w; x++) {
                    ResourceLocation material = reader.material(minX + x, minY + y, minZ + z);
                    cells[(y * d + z) * w + x] = material;
                    if (material == null) missing++;
                }
            }
        }
        return interfaces(cells, w, h, d, minX, minY, minZ, missing);
    }

    private static Geometry interfaces(ResourceLocation[] cells, int w, int h, int d, int minX, int minY, int minZ, int missing) {
        List<Interface> interfaces = new ArrayList<>();
        for (int y = 0; y < h; y++) {
            for (int z = 0; z < d; z++) {
                for (int x = 0; x < w; x++) {
                    int index = (y * d + z) * w + x;
                    ResourceLocation first = cells[index];
                    if (first == null) continue;
                    if (x + 1 < w) add(interfaces, first, cells[index + 1], minX + x, minY + y, minZ + z, 0);
                    if (y + 1 < h) add(interfaces, first, cells[index + w * d], minX + x, minY + y, minZ + z, 1);
                    if (z + 1 < d) add(interfaces, first, cells[index + w], minX + x, minY + y, minZ + z, 2);
                }
            }
        }
        return new Geometry(interfaces, cells.length, missing);
    }

    private static void add(List<Interface> interfaces, ResourceLocation first, ResourceLocation second, int x, int y, int z, int axis) {
        if (second != null && !first.equals(second)) interfaces.add(new Interface(x, y, z, axis, first, second));
    }

    private static ResourceLocation material(FrequencyMaterialWorldSnapshot snapshot, int x, int y, int z) {
        if (y < snapshot.minY() || y >= snapshot.maxY()) return null;
        try {
            var chunk = snapshot.chunk(x >> 4, z >> 4);
            if (!chunk.loaded()) return null;
            int index = (y >> 4) - (snapshot.minY() >> 4);
            if (chunk.onlyAir(index)) return FrequencyMaterialClassifier.AIR;
            var section = chunk.section(index);
            if (section == null) return null;
            ResourceLocation uniform = section.sectionMaterial();
            if (uniform != null) return uniform;
            var cell = section.cell(x & 15, y & 15, z & 15);
            return cell == null ? null : cell.material();
        } catch (IllegalStateException exception) {
            return null;
        }
    }
}