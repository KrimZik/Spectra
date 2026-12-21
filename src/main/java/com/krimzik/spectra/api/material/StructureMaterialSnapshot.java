package com.krimzik.spectra.api.material;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;

import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class StructureMaterialSnapshot {
    private final Long2ObjectOpenHashMap<FrequencyMaterialSectionSnapshot> sections;
    private final FrequencyMaterialSectionSnapshot empty;
    private final long geometryRevision;
    private final long materialRevision;

    private StructureMaterialSnapshot(Long2ObjectOpenHashMap<FrequencyMaterialSectionSnapshot> sections, FrequencyMaterialSectionSnapshot empty, long geometryRevision, long materialRevision) {
        this.sections = sections;
        this.empty = empty;
        this.geometryRevision = geometryRevision;
        this.materialRevision = materialRevision;
    }

    static <T> StructureMaterialSnapshot captureComplete(Map<BlockPos, T> blocks, Function<? super T, BlockState> stateOf, long geometryRevision) {
        Objects.requireNonNull(blocks);
        Objects.requireNonNull(stateOf);
        long materialRevision = FrequencyMaterialRules.revision();
        var air = Blocks.AIR.defaultBlockState();
        var palettes = new Long2ObjectOpenHashMap<PalettedContainer<BlockState>>();
        for (var entry : blocks.entrySet()) {
            var pos = Objects.requireNonNull(entry.getKey());
            var state = Objects.requireNonNull(stateOf.apply(entry.getValue()));
            int x = pos.getX(), y = pos.getY(), z = pos.getZ();
            if (!validSection(x >> 4, y >> 4, z >> 4)) throw new IllegalArgumentException("Structure material position exceeds section key range");
            if (state == air) continue;
            long key = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
            var palette = palettes.get(key);
            if (palette == null) {
                palette = newPalette(air);
                palettes.put(key, palette);
            }
            palette.set(x & 15, y & 15, z & 15, state);
        }

        var sections = new Long2ObjectOpenHashMap<FrequencyMaterialSectionSnapshot>(palettes.size());
        for (var entry : palettes.long2ObjectEntrySet()) {
            sections.put(entry.getLongKey(), FrequencyMaterialSectionSnapshot.captureOwnedPalette(entry.getValue()));
        }

        var empty = FrequencyMaterialSectionSnapshot.captureOwnedPalette(newPalette(air));
        if (materialRevision != FrequencyMaterialRules.revision()) throw new IllegalStateException("Material rules changed during structure capture");
        return new StructureMaterialSnapshot(sections, empty, geometryRevision, materialRevision);
    }

    private static PalettedContainer<BlockState> newPalette(BlockState air) {
        return new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, air, PalettedContainer.Strategy.SECTION_STATES);
    }

    private static boolean validSection(int x, int y, int z) {
        return x >= -2097152 && x < 2097152 && y >= -524288 && y < 524288 && z >= -2097152 && z < 2097152;
    }

    FrequencyMaterialSectionSnapshot section(int x, int y, int z) {
        if (!validSection(x, y, z)) return empty;
        var section = sections.get(SectionPos.asLong(x, y, z));
        return section == null ? empty : section;
    }

    FrequencyMaterialSectionSnapshot.Cell cell(int x, int y, int z) {
        return section(x >> 4, y >> 4, z >> 4).cell(x & 15, y & 15, z & 15);
    }

    ResourceLocation material(int x, int y, int z) {
        var section = section(x >> 4, y >> 4, z >> 4);
        var material = section.sectionMaterial();
        return material != null ? material : section.cell(x & 15, y & 15, z & 15).material();
    }

    long geometryRevision() {
        return geometryRevision;
    }

    boolean currentRules() {
        return materialRevision == FrequencyMaterialRules.revision();
    }

    int sectionCount() {
        return sections.size();
    }

    StructureMaterialCoverage coverage(WaveMaterialGeometryCache.Bounds bounds) {
        Objects.requireNonNull(bounds);
        requireCurrentRules();
        for (var entry : sections.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            int bx = SectionPos.x(key) << 4, by = SectionPos.y(key) << 4, bz = SectionPos.z(key) << 4;
            if (bounds.containsCell(bx, by, bz) && bounds.containsCell(bx + 15, by + 15, bz + 15)) continue;
            var section = entry.getValue();
            var material = section.sectionMaterial();
            if (FrequencyMaterialClassifier.AIR.equals(material)) continue;
            if (material != null) throw new IllegalArgumentException("Structure bounds omit captured materials");
            var grid = section.grid();
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                if (!bounds.containsCell(bx + x, by + y, bz + z) && !FrequencyMaterialClassifier.AIR.equals(grid.cell(x, y, z).material())) throw new IllegalArgumentException("Structure bounds omit captured materials");
            }
        }

        requireCurrentRules();
        return new StructureMaterialCoverage(this, bounds);
    }

    void requireCurrentRules() {
        if (!currentRules()) throw new IllegalStateException("Material rules changed during structure preparation");
    }

    WaveMaterialGeometry.Geometry geometry(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return WaveMaterialGeometry.capture(this::material, minX, minY, minZ, maxX, maxY, maxZ);
    }
}