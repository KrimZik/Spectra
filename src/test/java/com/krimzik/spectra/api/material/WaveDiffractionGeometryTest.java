package com.krimzik.spectra.api.material;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WaveDiffractionGeometryTest {
    private static final ResourceLocation AIR = FrequencyMaterialClassifier.AIR;
    private static final ResourceLocation STONE = FrequencyMaterialClassifier.STONE;
    private static final ResourceLocation METAL = FrequencyMaterialClassifier.METAL;

    private static WaveMaterialGeometry.CellGrid grid(WaveMaterialGeometry.MaterialReader reader, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        int w = maxX - minX + 1, h = maxY - minY + 1, d = maxZ - minZ + 1;
        var cells = new ResourceLocation[w * h * d];
        for (int y = 0; y < h; y++) for (int z = 0; z < d; z++) for (int x = 0; x < w; x++) cells[(y * d + z) * w + x] = reader.material(x + minX, y + minY, z + minZ);
        return new WaveMaterialGeometry.CellGrid(WaveMaterialGeometry.capture(reader, minX, minY, minZ, maxX, maxY, maxZ), cells, new Object[cells.length], 0, minX, minY, minZ, w, h, d);
    }

    @Test
    void mergesTiledEdgesOfRectangularObstacle() {
        WaveMaterialGeometry.MaterialReader reader = (x, y, z) -> x >= 1 && x <= 4 && y >= 1 && y <= 2 && z >= 1 && z <= 3 ? STONE : AIR;
        var full = grid(reader, 0, 0, 0, 5, 3, 4);
        var expected = WaveMaterialGeometry.diffractionEdges(List.of(full));
        assertEquals(12, expected.size());
        assertEquals(36, expected.stream().mapToInt(WaveMaterialGeometry.DiffractionEdge::length).sum());
        assertEquals(expected, WaveMaterialGeometry.diffractionEdges(List.of(grid(reader, 0, 0, 0, 2, 3, 4), grid(reader, 2, 0, 0, 5, 3, 4))));
        var prepared = new WaveMaterialGeometry.DiffractionGeometry();
        assertSame(prepared.edges(List.of(full)), prepared.edges(List.of(full)));
    }

    @Test
    void flatInterfacesAndUnknownNeighborsDoNotCreateEdges() {
        var flat = grid((x, y, z) -> x == 1 ? STONE : AIR, 0, 0, 0, 2, 2, 2);
        assertTrue(WaveMaterialGeometry.diffractionEdges(List.of(flat)).isEmpty());
        var unknown = grid((x, y, z) -> x == 1 && y == 1 && z == 1 ? STONE : null, 0, 0, 0, 2, 2, 2);
        assertTrue(WaveMaterialGeometry.diffractionEdges(List.of(unknown)).isEmpty());
    }

    private static Set<WaveMaterialGeometry.DiffractionEdge> brute(WaveMaterialGeometry.CellGrid grid) {
        var result = new HashSet<WaveMaterialGeometry.DiffractionEdge>();
        for (int axis = 0; axis < 3; axis++) for (int x = grid.minX(); x < grid.minX() + grid.width(); x++) for (int y = grid.minY(); y < grid.minY() + grid.height(); y++) for (int z = grid.minZ(); z < grid.minZ() + grid.depth(); z++) {
            int a = (axis + 1) % 3, b = (axis + 2) % 3, solid = -1;
            ResourceLocation material = null;
            boolean valid = true;
            for (int q = 0; q < 4; q++) {
                int[] coords = {x, y, z};
                coords[a] -= (q & 1) == 0 ? 1 : 0;
                coords[b] -= (q & 2) == 0 ? 1 : 0;
                var cell = grid.materialAt(coords[0], coords[1], coords[2]);
                if (cell == null) { valid = false; break; }
                if (!AIR.equals(cell)) {
                    if (solid >= 0) { valid = false; break; }
                    solid = q;
                    material = cell;
                }
            }

            if (valid && solid >= 0) result.add(new WaveMaterialGeometry.DiffractionEdge(x, y, z, axis, 1, solid, material));
        }
        return result;
    }

    private static Set<WaveMaterialGeometry.DiffractionEdge> expand(List<WaveMaterialGeometry.DiffractionEdge> edges) {
        var result = new HashSet<WaveMaterialGeometry.DiffractionEdge>();
        for (var edge : edges) for (int i = 0; i < edge.length(); i++) assertTrue(result.add(new WaveMaterialGeometry.DiffractionEdge(edge.x() + (edge.axis() == 0 ? i : 0), edge.y() + (edge.axis() == 1 ? i : 0), edge.z() + (edge.axis() == 2 ? i : 0), edge.axis(), 1, edge.solidQuadrant(), edge.material())));
        return result;
    }

    @Test
    void matchesFourCellReferenceAcrossRandomMaterialsAndOverlappingTiles() {
        var random = new Random(154);
        var choices = new ResourceLocation[]{AIR, AIR, AIR, STONE, METAL, null};
        for (int run = 0; run < 300; run++) {
            var cells = new ResourceLocation[8 * 7 * 6];
            for (int i = 0; i < cells.length; i++) cells[i] = choices[random.nextInt(choices.length)];
            WaveMaterialGeometry.MaterialReader reader = (x, y, z) -> cells[((y + 3) * 6 + z + 2) * 8 + x + 4];
            var full = grid(reader, -4, -3, -2, 3, 3, 3);
            var expected = brute(full);
            assertEquals(expected, expand(WaveMaterialGeometry.diffractionEdges(List.of(full))));
            assertEquals(expected, expand(WaveMaterialGeometry.diffractionEdges(List.of(grid(reader, -4, -3, -2, 0, 0, 3), grid(reader, 0, -3, -2, 3, 0, 3), grid(reader, -4, 0, -2, 0, 3, 3), grid(reader, 0, 0, -2, 3, 3, 3)))));
        }
    }
}