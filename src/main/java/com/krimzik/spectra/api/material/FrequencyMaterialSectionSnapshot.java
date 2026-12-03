package com.krimzik.spectra.api.material;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;

import java.util.*;

public final class FrequencyMaterialSectionSnapshot {
    public record Cell(double lossDbPerMeter, ResourceLocation material, int profileIndex) {}

    static final class MaterialGrid {
        private final short[] voxels;
        private final Cell[] palette;
        private final short[] regions;

        MaterialGrid(short[] voxels, Cell[] palette, short[] regions) {
            this.voxels = voxels;
            this.palette = palette;
            this.regions = regions;
        }

        Cell cell(int x, int y, int z) {
            int index = (y << 8) | (z << 4) | x;
            return palette[Short.toUnsignedInt(voxels[index])];
        }

        Cell paletteCell(int id) {
            return palette[id];
        }

        int region(int x, int y, int z) {
            int index = ((y >> 1) << 6) | ((z >> 1) << 3) | (x >> 1);
            return regions[index];
        }
    }

    private final PalettedContainer<BlockState> states;
    private final IdentityHashMap<BlockState, Cell> cells;
    private final long materialRevision;
    private final double sectionLoss;
    private final ResourceLocation sectionMaterial;
    private final int sectionProfileIndex;
    private volatile MaterialGrid materialGrid;

    private FrequencyMaterialSectionSnapshot(PalettedContainer<BlockState> states, IdentityHashMap<BlockState, Cell> cells, long materialRevision,
                                             double sectionLoss, ResourceLocation sectionMaterial, int sectionProfileIndex) {
        this.states = states;
        this.cells = cells;
        this.materialRevision = materialRevision;
        this.sectionLoss = sectionLoss;
        this.sectionMaterial = sectionMaterial;
        this.sectionProfileIndex = sectionProfileIndex;
    }

    public static FrequencyMaterialSectionSnapshot capture(LevelChunkSection section) {
        Objects.requireNonNull(section);

        var profile = FrequencyMaterialCaptureProfile.current();
        long revision = FrequencyMaterialRules.revision();
        long started = profile == null ? 0L : System.nanoTime();
        PalettedContainer<BlockState> states = section.getStates().copy();
        if (profile != null) {
            profile.freshSnapshots++;
            profile.copyNanos += System.nanoTime() - started;
            started = System.nanoTime();
        }
        IdentityHashMap<BlockState, Cell> cells = new IdentityHashMap<>();
        BlockState firstState = states.get(0, 0, 0);

        if (!states.maybeHas(state -> state != firstState)) {
            cells.put(firstState, classify(firstState, profile));
            if (profile != null) profile.uniformSnapshots++;
        } else {
            states.getAll(state -> cells.computeIfAbsent(state, key -> classify(key, profile)));
        }

        if (profile != null) {
            profile.paletteNanos += System.nanoTime() - started;
            started = System.nanoTime();
        }
        Cell first = cells.values().iterator().next();
        double loss = first.lossDbPerMeter();
        ResourceLocation material = first.material();
        int profileIndex = first.profileIndex();

        for (Cell cell : cells.values()) {
            if (loss != cell.lossDbPerMeter()) {
                loss = Double.NaN;
            }

            if (material != null && !material.equals(cell.material())) {
                material = null;
            }

            if (profileIndex != cell.profileIndex()) {
                profileIndex = -1;
            }
        }

        var result = new FrequencyMaterialSectionSnapshot(states, cells, revision, loss, material, profileIndex);
        if (profile != null) profile.summaryNanos += System.nanoTime() - started;
        return result;
    }

    private static Cell classify(BlockState state, FrequencyMaterialCaptureProfile profile) {
        long started = profile == null ? 0L : System.nanoTime();
        ResourceLocation material = FrequencyMaterialClassifier.classify(state);
        Cell result = new Cell(FrequencyMaterialRules.decibelsPerMeter(state), material,
                FrequencyMaterialRules.materialProfileIndex(material));
        if (profile != null) {
            profile.classifiedStates++;
            profile.classificationNanos += System.nanoTime() - started;
        }
        return result;
    }

    public Cell cell(int x, int y, int z) {
        MaterialGrid grid = materialGrid;
        return grid == null ? cells.get(states.get(x, y, z)) : grid.cell(x, y, z);
    }

    double sectionLoss() {
        return sectionLoss;
    }

    ResourceLocation sectionMaterial() {
        return sectionMaterial;
    }

    int sectionProfileIndex() {
        return sectionProfileIndex;
    }

    public boolean currentRules() {
        return materialRevision == FrequencyMaterialRules.revision();
    }

    MaterialGrid grid() {
        MaterialGrid result = materialGrid;

        if (result == null) {
            synchronized (this) {
                result = materialGrid;

                if (result == null) {
                    short[] voxels = new short[4096];
                    short[] twoRegions = new short[512];
                    short[] fourRegions = new short[64];
                    short[] eightRegions = new short[8];

                    Arrays.fill(twoRegions, (short) -1);
                    Arrays.fill(fourRegions, (short) -1);
                    Arrays.fill(eightRegions, (short) -1);

                    HashMap<Cell, Short> indices = new HashMap<>();
                    ArrayList<Cell> palette = new ArrayList<>();

                    long mixedFourMask = 0L;
                    int mixedEightMask = 0;

                    for (int y = 0; y < 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                Cell cell = Objects.requireNonNull(cells.get(states.get(x, y, z)));
                                Short id = indices.get(cell);

                                if (id == null) {
                                    id = (short) palette.size();
                                    indices.put(cell, id);
                                    palette.add(cell);
                                }

                                voxels[(y << 8) | (z << 4) | x] = id;

                                int twoIndex = ((y >> 1) << 6) | ((z >> 1) << 3) | (x >> 1);
                                if (twoRegions[twoIndex] == -1) {
                                    twoRegions[twoIndex] = id;
                                } else if (twoRegions[twoIndex] != id) {
                                    twoRegions[twoIndex] = -2;
                                }

                                int fourIndex = ((y >> 2) << 4) | ((z >> 2) << 2) | (x >> 2);
                                if (fourRegions[fourIndex] == -1) {
                                    fourRegions[fourIndex] = id;
                                } else if (fourRegions[fourIndex] != id) {
                                    mixedFourMask |= 1L << fourIndex;
                                }

                                int eightIndex = ((y >> 3) << 2) | ((z >> 3) << 1) | (x >> 3);
                                if (eightRegions[eightIndex] == -1) {
                                    eightRegions[eightIndex] = id;
                                } else if (eightRegions[eightIndex] != id) {
                                    mixedEightMask |= 1 << eightIndex;
                                }
                            }
                        }
                    }

                    for (int y = 0; y < 8; y++) {
                        for (int z = 0; z < 8; z++) {
                            for (int x = 0; x < 8; x++) {
                                int index = (y << 6) | (z << 3) | x;
                                int fourIndex = ((y >> 1) << 4) | ((z >> 1) << 2) | (x >> 1);
                                int eightIndex = ((y >> 2) << 2) | ((z >> 2) << 1) | (x >> 2);

                                if ((mixedEightMask & (1 << eightIndex)) == 0) {
                                    twoRegions[index] = (short) (0x2000 | Short.toUnsignedInt(eightRegions[eightIndex]));
                                } else if ((mixedFourMask & (1L << fourIndex)) == 0) {
                                    twoRegions[index] = (short) (0x1000 | Short.toUnsignedInt(fourRegions[fourIndex]));
                                } else if (twoRegions[index] < 0) {
                                    twoRegions[index] = -1;
                                }
                            }
                        }
                    }

                    result = new MaterialGrid(voxels, palette.toArray(Cell[]::new), twoRegions);
                    materialGrid = result;
                }
            }
        }

        return result;
    }
}