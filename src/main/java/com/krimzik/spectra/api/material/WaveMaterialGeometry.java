package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveBoundaryMath;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
import net.minecraft.resources.ResourceLocation;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

final class WaveMaterialGeometry {
    private static final WavePathGeometry.Point X = new WavePathGeometry.Point(1.0, 0.0, 0.0);
    private static final WavePathGeometry.Point Y = new WavePathGeometry.Point(0.0, 1.0, 0.0);
    private static final WavePathGeometry.Point Z = new WavePathGeometry.Point(0.0, 0.0, 1.0);
    private static final int MAX_CELLS = 32_768;

    record ShipFrame(Object source, Pose3d pose) {
        boolean matches(Object source, Pose3dc pose) {
            return this.source == source && samePose(this.pose, pose);
        }
    }

    static boolean samePose(Pose3dc a, Pose3dc b) {
        return a != null && b != null && a.position().equals(b.position()) && a.orientation().equals(b.orientation()) && a.rotationPoint().equals(b.rotationPoint()) && a.scale().equals(b.scale());
    }

    static WavePathGeometry.Point transformedNormal(Pose3dc pose, WavePathGeometry.Point normal, Vector3d scratch) {
        var scale = pose.scale();
        if (!(Double.isFinite(scale.x()) && Double.isFinite(scale.y()) && Double.isFinite(scale.z()) && scale.x() != 0.0 && scale.y() != 0.0 && scale.z() != 0.0)) return null;
        if (Math.abs(normal.x()) + Math.abs(normal.y()) + Math.abs(normal.z()) == 1.0 && (Math.abs(normal.x()) == 1.0 || Math.abs(normal.y()) == 1.0 || Math.abs(normal.z()) == 1.0)) {
            scratch.set(normal.x() * Math.copySign(1.0, scale.x()), normal.y() * Math.copySign(1.0, scale.y()), normal.z() * Math.copySign(1.0, scale.z()));
        } else {
            scratch.set(normal.x() / scale.x(), normal.y() / scale.y(), normal.z() / scale.z());
        }
        pose.orientation().transform(scratch);
        double length = Math.sqrt(Math.fma(scratch.x, scratch.x, Math.fma(scratch.y, scratch.y, scratch.z * scratch.z)));
        if (!(length > 0.0 && Double.isFinite(length))) return null;
        return new WavePathGeometry.Point(scratch.x / length, scratch.y / length, scratch.z / length);
    }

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

    record CellGrid(Geometry geometry, ResourceLocation[] materials, Object[] identities, int reusedCells, int minX, int minY, int minZ, int width, int height, int depth, TileEdges units) {
        CellGrid(Geometry geometry, ResourceLocation[] materials, Object[] identities, int reusedCells, int minX, int minY, int minZ, int width, int height, int depth) {
            this(geometry, materials, identities, reusedCells, minX, minY, minZ, width, height, depth, new TileEdges());
        }

        boolean current(FrequencyMaterialWorldSnapshot snapshot) {
            if (geometry.missingCells() != 0 || minY < snapshot.minY() || minY + height > snapshot.maxY()) return false;
            for (int y = 0; y < height; y += 16 - ((minY + y) & 15)) for (int z = 0; z < depth; z += 16 - ((minZ + z) & 15)) for (int x = 0; x < width; x += 16 - ((minX + x) & 15)) {
                Object before = identities[(y * depth + z) * width + x];
                Object after = snapshot.sectionIdentityAt(minX + x, minY + y, minZ + z);
                if (after == null) return false;
                if (before == after) continue;
                if (!(before instanceof FrequencyMaterialWorldSnapshot.Section a && after instanceof FrequencyMaterialWorldSnapshot.Section b && (a.onlyAir() && b.onlyAir() || !a.onlyAir() && !b.onlyAir() && a.snapshot() != null && a.snapshot() == b.snapshot()))) return false;
            }
            return true;
        }

        ResourceLocation materialAt(int x, int y, int z) {
            if (x < minX || y < minY || z < minZ || (long) x >= (long) minX + width || (long) y >= (long) minY + height || (long) z >= (long) minZ + depth) return null;
            int ix = x - minX, iy = y - minY, iz = z - minZ;
            return materials[(iy * depth + iz) * width + ix];
        }

        boolean matchesFace(int axis, int x, int y, int z, ResourceLocation negative, ResourceLocation positive) {
            return negative.equals(materialAt(x, y, z)) && positive.equals(materialAt(x + (axis == 1 ? 1 : 0), y + (axis == 2 ? 1 : 0), z + (axis == 4 ? 1 : 0)));
        }
    }

    record DiffractionEdge(int x, int y, int z, int axis, int length, int solidQuadrant, ResourceLocation material) {
        WavePathGeometry.Point start() {
            return new WavePathGeometry.Point(x, y, z);
        }

        WavePathGeometry.Point end() {
            return new WavePathGeometry.Point(x + (axis == 0 ? length : 0), y + (axis == 1 ? length : 0), z + (axis == 2 ? length : 0));
        }

        WavePathGeometry.Point point(WavePathGeometry.Point source, WavePathGeometry.Point receiver) {
            return WavePathGeometry.diffractionPoint(source, receiver, x, y, z, axis, length);
        }

        WavePathGeometry.Point point(double position) {
            return new WavePathGeometry.Point(axis == 0 ? position : x, axis == 1 ? position : y, axis == 2 ? position : z);
        }

        int along() { return axis == 0 ? x : axis == 1 ? y : z; }
        int acrossA() { return axis == 0 ? y : axis == 1 ? z : x; }
        int acrossB() { return axis == 0 ? z : axis == 1 ? x : y; }
    }

    private static final class TileEdges {
        private volatile List<DiffractionEdge> cached;

        List<DiffractionEdge> get(CellGrid grid) {
            var result = cached;
            if (result != null) return result;
            synchronized (this) {
                if (cached == null) {
                    var units = new ArrayList<DiffractionEdge>();
                    collectUnits(grid, units);
                    cached = List.copyOf(units);
                }
                return cached;
            }
        }
    }

    static final class DiffractionGeometry {
        private final WaveMaterialGeometryCache.Bounds bounds;

        DiffractionGeometry() { this(null); }

        DiffractionGeometry(WaveMaterialGeometryCache.Bounds bounds) { this.bounds = bounds; }

        private volatile List<DiffractionEdge> edges;
        private volatile WaveDiffractionPairs pairs;

        WaveDiffractionPairs pairs(List<CellGrid> tiles) {
            var result = pairs;
            if (result != null) return result;
            synchronized (this) {
                if (pairs == null) pairs = new WaveDiffractionPairs(edges(tiles));
                return pairs;
            }
        }

        List<DiffractionEdge> edges(List<CellGrid> tiles) {
            var result = edges;
            if (result != null) return result;
            synchronized (this) {
                if (edges == null) edges = bounds == null ? diffractionEdges(tiles) : indexedEdges(tiles, bounds);
                return edges;
            }
        }
    }

    static List<DiffractionEdge> diffractionEdges(List<CellGrid> tiles) {
        java.util.Collection<DiffractionEdge> units = tiles.size() == 1 ? new ArrayList<>() : new HashSet<>();
        for (var tile : tiles) collectUnits(tile, units);
        return mergeDiffractionEdges(units);
    }

    private static void collectUnits(CellGrid tile, java.util.Collection<DiffractionEdge> units) {
        for (var face : tile.geometry().interfaces()) {
            boolean negativeAir = FrequencyMaterialClassifier.AIR.equals(face.negative());
            boolean positiveAir = FrequencyMaterialClassifier.AIR.equals(face.positive());
            if (negativeAir == positiveAir) continue;
            int normal = face.axis();
            int sx = face.x() + (negativeAir && normal == 0 ? 1 : 0);
            int sy = face.y() + (negativeAir && normal == 1 ? 1 : 0);
            int sz = face.z() + (negativeAir && normal == 2 ? 1 : 0);
            int sign = negativeAir ? -1 : 1;
            ResourceLocation solid = negativeAir ? face.positive() : face.negative();
            for (int other = normal + 1; other < 3; other++) {
                for (int side = -1; side <= 1; side += 2) {
                    int ax = sx + (normal == 0 ? sign : 0), ay = sy + (normal == 1 ? sign : 0), az = sz + (normal == 2 ? sign : 0);
                    int bx = sx + (other == 0 ? side : 0), by = sy + (other == 1 ? side : 0), bz = sz + (other == 2 ? side : 0);
                    if (!FrequencyMaterialClassifier.AIR.equals(tile.materialAt(bx, by, bz))) continue;
                    if (!FrequencyMaterialClassifier.AIR.equals(tile.materialAt(ax + (bx - sx), ay + (by - sy), az + (bz - sz)))) continue;
                    int axis = 3 - normal - other;
                    int x = sx + (normal == 0 && sign > 0 || other == 0 && side > 0 ? 1 : 0);
                    int y = sy + (normal == 1 && sign > 0 || other == 1 && side > 0 ? 1 : 0);
                    int z = sz + (normal == 2 && sign > 0 || other == 2 && side > 0 ? 1 : 0);
                    int a = (axis + 1) % 3;
                    int quadrant = (a == normal ? sign < 0 : side < 0) ? 1 : 0;
                    if (a == normal ? side < 0 : sign < 0) quadrant |= 2;
                    units.add(new DiffractionEdge(x, y, z, axis, 1, quadrant, solid));
                }
            }
        }

    }

    static List<DiffractionEdge> indexedEdges(List<CellGrid> tiles, WaveMaterialGeometryCache.Bounds bounds) {
        int count = 0;
        for (var tile : tiles) count += tile.units().get(tile).size();
        if (count == 0) return List.of();
        int width = bounds.maxX() - bounds.minX() + 1, height = bounds.maxY() - bounds.minY() + 1, depth = bounds.maxZ() - bounds.minZ() + 1;
        int cells = bounds.cells();
        var ordered = new ArrayList<DiffractionEdge>(count);
        if (count < cells / 128) {
            for (var tile : tiles) ordered.addAll(tile.units().get(tile));
            return mergeDiffractionEdges(new HashSet<>(ordered));
        }
        var slots = new DiffractionEdge[3 * cells];
        var occupied = new long[(slots.length + 63) >>> 6];
        for (var tile : tiles) for (var edge : tile.units().get(tile)) {
            int x = edge.x() - bounds.minX(), y = edge.y() - bounds.minY(), z = edge.z() - bounds.minZ();
            int index = switch (edge.axis()) {
                case 0 -> (y * depth + z) * width + x;
                case 1 -> cells + (z * width + x) * height + y;
                default -> 2 * cells + (x * height + y) * depth + z;
            };
            slots[index] = edge;
            occupied[index >>> 6] |= 1L << index;
        }
        for (int i = 0; i < occupied.length; i++) for (long bits = occupied[i]; bits != 0L; bits &= bits - 1) ordered.add(slots[(i << 6) + Long.numberOfTrailingZeros(bits)]);
        return mergeOrdered(ordered);
    }

    static List<DiffractionEdge> mergeDiffractionEdges(java.util.Collection<DiffractionEdge> units) {
        if (units.isEmpty()) return List.of();
        var ordered = new ArrayList<>(units);
        ordered.sort(Comparator.comparingInt(DiffractionEdge::axis).thenComparingInt(DiffractionEdge::acrossA).thenComparingInt(DiffractionEdge::acrossB).thenComparingInt(DiffractionEdge::along));
        return mergeOrdered(ordered);
    }

    private static List<DiffractionEdge> mergeOrdered(List<DiffractionEdge> ordered) {
        var merged = new ArrayList<DiffractionEdge>();
        DiffractionEdge previous = ordered.getFirst();
        int length = previous.length();
        for (int i = 1; i < ordered.size(); i++) {
            var edge = ordered.get(i);
            if (previous.axis() == edge.axis() && previous.acrossA() == edge.acrossA() && previous.acrossB() == edge.acrossB() && previous.along() + length == edge.along() && previous.solidQuadrant() == edge.solidQuadrant() && previous.material().equals(edge.material())) {
                length++;
            } else {
                merged.add(length == previous.length() ? previous : new DiffractionEdge(previous.x(), previous.y(), previous.z(), previous.axis(), length, previous.solidQuadrant(), previous.material()));
                previous = edge;
                length = edge.length();
            }
        }

        merged.add(length == previous.length() ? previous : new DiffractionEdge(previous.x(), previous.y(), previous.z(), previous.axis(), length, previous.solidQuadrant(), previous.material()));
        return List.copyOf(merged);
    }

    static boolean matchesMaterialInterface(List<CellGrid> tiles, int axis, double plane, double x, double y, double z, ResourceLocation negative, ResourceLocation positive) {
        return matchesMaterialInterface(tiles, null, axis, plane, x, y, z, negative, positive);
    }

    static boolean matchesMaterialInterface(FrequencyMaterialWorldSnapshot snapshot, int axis, double plane, double x, double y, double z, ResourceLocation negative, ResourceLocation positive) {
        return matchesMaterialInterface(null, snapshot, axis, plane, x, y, z, negative, positive);
    }

    private static boolean matchesMaterialInterface(List<CellGrid> tiles, FrequencyMaterialWorldSnapshot snapshot, int axis, double plane, double x, double y, double z, ResourceLocation negative, ResourceLocation positive) {
        if (negative.equals(positive) || !(axis == 1 || axis == 2 || axis == 4) || !(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) && Double.isFinite(plane))) return false;
        double rounded = Math.rint(plane);
        double coordinate = axis == 1 ? x : axis == 2 ? y : z;
        double tolerance = Math.max(1.0e-9, 8.0 * Math.ulp(rounded));
        if (Math.abs(plane - rounded) > tolerance || Math.abs(coordinate - rounded) > tolerance || rounded <= Integer.MIN_VALUE || rounded >= Integer.MAX_VALUE || x <= Integer.MIN_VALUE || x >= Integer.MAX_VALUE || y <= Integer.MIN_VALUE || y >= Integer.MAX_VALUE || z <= Integer.MIN_VALUE || z >= Integer.MAX_VALUE) return false;
        int bx = axis == 1 ? (int) rounded - 1 : (int) Math.floor(x);
        int by = axis == 2 ? (int) rounded - 1 : (int) Math.floor(y);
        int bz = axis == 4 ? (int) rounded - 1 : (int) Math.floor(z);
        if (x <= Integer.MIN_VALUE + 1.0 || y <= Integer.MIN_VALUE + 1.0 || z <= Integer.MIN_VALUE + 1.0 || x >= Integer.MAX_VALUE - 1.0 || y >= Integer.MAX_VALUE - 1.0 || z >= Integer.MAX_VALUE - 1.0) return false;
        int adjacentX = axis == 1 ? bx : seamNeighbor(x, bx), adjacentY = axis == 2 ? by : seamNeighbor(y, by), adjacentZ = axis == 4 ? bz : seamNeighbor(z, bz);
        int minX = Math.min(bx, adjacentX), maxX = Math.max(bx, adjacentX);
        int minY = Math.min(by, adjacentY), maxY = Math.max(by, adjacentY);
        int minZ = Math.min(bz, adjacentZ), maxZ = Math.max(bz, adjacentZ);
        int dx = axis == 1 ? 1 : 0, dy = axis == 2 ? 1 : 0, dz = axis == 4 ? 1 : 0;
        for (int ix = minX; ix <= maxX; ix++) for (int iy = minY; iy <= maxY; iy++) for (int iz = minZ; iz <= maxZ; iz++) {
            if (snapshot != null) {
                if (!negative.equals(material(snapshot, ix, iy, iz)) || !positive.equals(material(snapshot, ix + dx, iy + dy, iz + dz))) return false;
            } else {
                boolean found = false;
                for (int i = 0; i < tiles.size(); i++) {
                    if (tiles.get(i).matchesFace(axis, ix, iy, iz, negative, positive)) {
                        found = true;
                        break;
                    }
                }
                if (!found) return false;
            }
        }
        return true;
    }

    static boolean matchesMaterialAt(List<CellGrid> tiles, double x, double y, double z, ResourceLocation material) {
        if (!(x > Integer.MIN_VALUE + 1.0 && x < Integer.MAX_VALUE - 1.0 && y > Integer.MIN_VALUE + 1.0 && y < Integer.MAX_VALUE - 1.0 && z > Integer.MIN_VALUE + 1.0 && z < Integer.MAX_VALUE - 1.0)) return false;
        int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
        int ax = seamNeighbor(x, bx), ay = seamNeighbor(y, by), az = seamNeighbor(z, bz);
        for (int ix = Math.min(bx, ax); ix <= Math.max(bx, ax); ix++) for (int iy = Math.min(by, ay); iy <= Math.max(by, ay); iy++) for (int iz = Math.min(bz, az); iz <= Math.max(bz, az); iz++) {
            boolean found = false;
            for (int i = 0; i < tiles.size(); i++) {
                if (material.equals(tiles.get(i).materialAt(ix, iy, iz))) {
                    found = true;
                    break;
                }
            }
            if (!found) return false;
        }
        return true;
    }

    static boolean matchesShipInterface(List<CellGrid> tiles, Pose3d pose, Vector3d scratch, int signedAxis, double plane, double x, double y, double z, ResourceLocation before, ResourceLocation after) {
        if (signedAxis == 0) return false;
        scratch.set(x, y, z);
        pose.transformPositionInverse(scratch);
        return matchesMaterialInterface(tiles, Math.abs(signedAxis), plane, scratch.x(), scratch.y(), scratch.z(), signedAxis > 0 ? before : after, signedAxis > 0 ? after : before);
    }

    private static int seamNeighbor(double coordinate, int floor) {
        double rounded = Math.rint(coordinate);
        if (Math.abs(coordinate - rounded) > Math.max(1.0e-9, 8.0 * Math.ulp(rounded))) return floor;
        return floor < rounded ? (int) rounded : (int) rounded - 1;
    }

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
        boolean sameMaterials = previous != null;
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
                if (previous != null && identity instanceof FrequencyMaterialWorldSnapshot.Section section && previous.identities[index] instanceof FrequencyMaterialWorldSnapshot.Section prior && !section.onlyAir() && !prior.onlyAir() && section.snapshot() != null && section.snapshot().unchangedFrom(prior.snapshot(), bx & 15, by & 15, bz & 15)) {
                    materials[index] = previous.materials[index];
                } else {
                    materials[index] = outside ? FrequencyMaterialClassifier.AIR : material(snapshot, bx, by, bz);
                }

                sameMaterials &= previous != null && java.util.Objects.equals(materials[index], previous.materials[index]);
            }
            if (materials[index] == null) missing++;
        }
        if (sameMaterials) return new CellGrid(previous.geometry, materials, identities, reused, minX, minY, minZ, w, h, d, previous.units());
        return new CellGrid(interfaces(materials, w, h, d, minX, minY, minZ, missing), materials, identities, reused, minX, minY, minZ, w, h, d);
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
        int count = captureCellCount(minX, minY, minZ, maxX, maxY, maxZ);
        int w = maxX - minX + 1, h = maxY - minY + 1, d = maxZ - minZ + 1;
        var cells = new ResourceLocation[count];
        int missing = readMaterials(reader, cells, minX, minY, minZ, w, h, d);
        return interfaces(cells, w, h, d, minX, minY, minZ, missing);
    }

    static CellGrid captureGrid(MaterialReader reader, WaveMaterialGeometryCache.Bounds bounds) {
        int minX = bounds.minX(), minY = bounds.minY(), minZ = bounds.minZ();
        int count = captureCellCount(minX, minY, minZ, bounds.maxX(), bounds.maxY(), bounds.maxZ());
        int w = bounds.maxX() - minX + 1, h = bounds.maxY() - minY + 1, d = bounds.maxZ() - minZ + 1;
        var cells = new ResourceLocation[count];
        int missing = readMaterials(reader, cells, minX, minY, minZ, w, h, d);
        return new CellGrid(interfaces(cells, w, h, d, minX, minY, minZ, missing), cells, new Object[count], 0, minX, minY, minZ, w, h, d);
    }

    private static int captureCellCount(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        long width = (long) maxX - minX + 1, height = (long) maxY - minY + 1, depth = (long) maxZ - minZ + 1;
        if (width <= 0 || height <= 0 || depth <= 0 || width > MAX_CELLS || height > MAX_CELLS || depth > MAX_CELLS || width * height * depth > MAX_CELLS) throw new IllegalArgumentException("Invalid wave geometry bounds");
        return (int) (width * height * depth);
    }

    private static int readMaterials(MaterialReader reader, ResourceLocation[] cells, int minX, int minY, int minZ, int w, int h, int d) {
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
        return missing;
    }

    static Geometry mergeAligned(List<CellGrid> grids, WaveMaterialGeometryCache.Bounds bounds, int missing) {
        int depth = bounds.maxZ() - bounds.minZ() + 1;
        int[] rows = new int[depth * (bounds.maxY() - bounds.minY() + 1)];
        int size = 0;
        for (var grid : grids) {
            int right = grid.minX() + grid.width() - 1;
            int top = grid.minY() + grid.height() - 1, back = grid.minZ() + grid.depth() - 1;
            if (right == bounds.maxX()) right++;
            if (top == bounds.maxY()) top++;
            if (back == bounds.maxZ()) back++;
            for (var face : grid.geometry().interfaces()) {
                if (face.x() >= right || face.y() >= top || face.z() >= back) continue;
                rows[(face.y() - bounds.minY()) * depth + face.z() - bounds.minZ()]++;
                size++;
            }
        }
        for (int i = 0, offset = 0; i < rows.length; i++) {
            int count = rows[i];
            rows[i] = offset;
            offset += count;
        }
        var faces = new Interface[size];
        for (var grid : grids) {
            int right = grid.minX() + grid.width() - 1, top = grid.minY() + grid.height() - 1, back = grid.minZ() + grid.depth() - 1;
            if (right == bounds.maxX()) right++;
            if (top == bounds.maxY()) top++;
            if (back == bounds.maxZ()) back++;
            for (var face : grid.geometry().interfaces()) {
                if (face.x() >= right || face.y() >= top || face.z() >= back) continue;
                faces[rows[(face.y() - bounds.minY()) * depth + face.z() - bounds.minZ()]++] = face;
            }
        }
        return new Geometry(java.util.Arrays.asList(faces), bounds.cells(), missing);
    }

    static Geometry mergeTiles(List<CellGrid> grids, WaveMaterialGeometryCache.Bounds bounds, int missing) {
        if (grids.size() == 1) return grids.getFirst().geometry();
        var faces = new HashSet<Interface>();
        for (var grid : grids) faces.addAll(grid.geometry().interfaces());
        var ordered = new ArrayList<>(faces);
        ordered.sort(Comparator.comparingInt(Interface::y).thenComparingInt(Interface::z).thenComparingInt(Interface::x).thenComparingInt(Interface::axis));
        return new Geometry(ordered, bounds.cells(), missing);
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

    static ResourceLocation material(FrequencyMaterialWorldSnapshot snapshot, int x, int y, int z) {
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