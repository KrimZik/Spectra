package com.krimzik.spectra.api.material;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;

import java.util.*;
import java.lang.ref.WeakReference;

public final class FrequencyMaterialSectionSnapshot {
    public static final int MAX_INCREMENTAL_CHANGES = 32;
    private static final int MAX_INCREMENTAL_PALETTE = 64;

    public record Cell(double lossDbPerMeter, ResourceLocation material, int profileIndex) {}

    static final class MaterialGrid {
        private final short[] voxels;
        private final Cell[] palette;
        private final short[] regions;
        private volatile LayerRuns layers;
        private volatile LayerRuns[] localLayers;

        MaterialGrid(short[] voxels, Cell[] palette, short[] regions) {
            this.voxels = voxels;
            this.palette = palette;
            this.regions = regions;
        }

        MaterialGrid update(FrequencyMaterialSectionSnapshot snapshot, BitSet changes) {
            if (palette.length > MAX_INCREMENTAL_PALETTE) return null;
            short[] updated = voxels.clone();
            short[] summaries = regions.clone();
            Cell[] expanded = palette;
            int dirtyOctants = 0;
            for (int index = changes.nextSetBit(0); index >= 0; index = changes.nextSetBit(index + 1)) {
                int x = index & 15, y = index >> 8, z = (index >> 4) & 15;
                Cell cell = snapshot.cells.get(snapshot.states.get(x, y, z));
                int id = 0;
                while (id < expanded.length && !expanded[id].equals(cell)) id++;
                if (id == expanded.length) {
                    if (id == MAX_INCREMENTAL_PALETTE) return null;
                    expanded = Arrays.copyOf(expanded, id + 1);
                    expanded[id] = cell;
                }

                if (updated[index] == id) continue;
                updated[index] = (short) id;
                dirtyOctants |= 1 << (((y >> 3) << 2) | ((z >> 3) << 1) | (x >> 3));
            }

            if (dirtyOctants == 0) return this;
            for (int octant = 0; octant < 8; octant++) {
                if ((dirtyOctants & (1 << octant)) == 0) continue;
                int bx = (octant & 1) * 8, by = (octant >> 2) * 8, bz = ((octant >> 1) & 1) * 8;
                short first = updated[(by << 8) | (bz << 4) | bx];
                boolean uniformEight = true;
                for (int y = by; y < by + 8; y += 4) for (int z = bz; z < bz + 8; z += 4) for (int x = bx; x < bx + 8; x += 4) {
                    short firstFour = updated[(y << 8) | (z << 4) | x];
                    boolean uniformFour = true;
                    for (int dy = 0; dy < 4; dy += 2) for (int dz = 0; dz < 4; dz += 2) for (int dx = 0; dx < 4; dx += 2) {
                        int vx = x + dx, vy = y + dy, vz = z + dz;
                        int origin = (vy << 8) | (vz << 4) | vx;
                        short id = updated[origin];
                        boolean uniform = updated[origin + 1] == id && updated[origin + 16] == id && updated[origin + 17] == id && updated[origin + 256] == id && updated[origin + 257] == id && updated[origin + 272] == id && updated[origin + 273] == id;
                        summaries[((vy >> 1) << 6) | ((vz >> 1) << 3) | (vx >> 1)] = uniform ? id : -1;
                        uniformFour &= uniform && id == firstFour;
                    }

                    uniformEight &= uniformFour && firstFour == first;
                    if (uniformFour) fillRegion(summaries, x, y, z, 4, (short) (0x1000 | firstFour));
                }

                if (uniformEight) fillRegion(summaries, bx, by, bz, 8, (short) (0x2000 | first));
            }

            MaterialGrid result = new MaterialGrid(updated, expanded, summaries);
            LayerRuns[] priorLayers = localLayers;
            if (priorLayers != null) {
                LayerRuns[] retained = priorLayers.clone();
                for (int octant = 0; octant < 8; octant++) {
                    if ((dirtyOctants & (1 << octant)) == 0) continue;
                    int x = octant & 1, y = octant >> 2, z = (octant >> 1) & 1;
                    retained[y | (z << 1)] = null;
                    retained[4 + (x | (z << 1))] = null;
                    retained[8 + (x | (y << 1))] = null;
                }

                result.localLayers = retained;
            }

            return result;
        }

        private static void fillRegion(short[] summaries, int x, int y, int z, int size, short value) {
            for (int dy = 0; dy < size; dy += 2) for (int dz = 0; dz < size; dz += 2) for (int dx = 0; dx < size; dx += 2) summaries[(((y + dy) >> 1) << 6) | (((z + dz) >> 1) << 3) | ((x + dx) >> 1)] = value;
        }

        LayerRuns layers() {
            LayerRuns result = layers;
            if (result == null) {
                synchronized (this) {
                    result = layers;
                    if (result == null) {
                        result = LayerRuns.create(voxels, palette);
                        if (result == null) result = LayerRuns.NONE;
                        layers = result;
                    }
                }
            }
            return result == LayerRuns.NONE ? null : result;
        }

        LayerRuns localLayers(int axis, int quadrant) {
            int index = (axis == 1 ? 0 : axis == 2 ? 4 : 8) + quadrant;
            var cached = localLayers;
            LayerRuns result = cached == null ? null : cached[index];
            if (result == null) {
                synchronized (this) {
                    cached = localLayers;
                    result = cached == null ? null : cached[index];
                    if (result == null) {
                        int a = (quadrant & 1) * 8, b = (quadrant >>> 1) * 8;
                        result = LayerRuns.createRegion(voxels, palette, axis, axis == 1 ? 0 : a, axis == 1 ? a : axis == 2 ? 0 : b, axis == 4 ? 0 : b);
                        if (result == null) result = LayerRuns.NONE;
                        var next = cached == null ? new LayerRuns[12] : cached.clone();
                        next[index] = result;
                        localLayers = next;
                    }
                }
            }
            return result == LayerRuns.NONE ? null : result;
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

    static final class LayerRuns {
        private static final LayerRuns NONE = new LayerRuns(0, null, null, null);

        final int axis;
        final int minX, minY, minZ, maxX, maxY, maxZ;
        final Cell[] cells;
        final byte[] lower;
        final byte[] upper;

        private LayerRuns(int axis, Cell[] cells, byte[] lower, byte[] upper) {
            this(axis, cells, lower, upper, 0, 0, 0, 16, 16, 16);
        }

        private LayerRuns(int axis, Cell[] cells, byte[] lower, byte[] upper, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            this.axis = axis;
            this.minX = minX; this.minY = minY; this.minZ = minZ;
            this.maxX = maxX; this.maxY = maxY; this.maxZ = maxZ;
            this.cells = cells;
            this.lower = lower;
            this.upper = upper;
        }

        boolean wholeSection() { return minX == 0 && minY == 0 && minZ == 0 && maxX == 16 && maxY == 16 && maxZ == 16; }

        static LayerRuns create(short[] voxels, Cell[] palette) {
            int axis = 0, stride = 0;
            short first = voxels[0];
            for (int i = 1; i < 16; i++) {
                if (voxels[i] != first) { axis = 1; stride = 1; break; }
                if (voxels[i << 8] != first) { axis = 2; stride = 256; break; }
                if (voxels[i << 4] != first) { axis = 4; stride = 16; break; }
            }
            if (axis == 0) return null;
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                int layer = axis == 1 ? x : axis == 2 ? y : z;
                if (voxels[(y << 8) | (z << 4) | x] != voxels[layer * stride]) return null;
            }

            return createRuns(voxels, palette, axis, stride, 0, 0, 0, 16, 16, 16);
        }

        static LayerRuns createRegion(short[] voxels, Cell[] palette, int axis, int minX, int minY, int minZ) {
            int maxX = axis == 1 ? 16 : minX + 8, maxY = axis == 2 ? 16 : minY + 8, maxZ = axis == 4 ? 16 : minZ + 8;
            int stride = axis == 1 ? 1 : axis == 2 ? 256 : 16;
            int origin = (minY << 8) | (minZ << 4) | minX;
            boolean mixed = false;
            for (int i = 1; i < 16; i++) mixed |= voxels[origin + i * stride] != voxels[origin];
            if (!mixed) return null;
            for (int y = minY; y < maxY; y++) for (int z = minZ; z < maxZ; z++) for (int x = minX; x < maxX; x++) {
                int layer = axis == 1 ? x : axis == 2 ? y : z;
                if (voxels[(y << 8) | (z << 4) | x] != voxels[origin + layer * stride]) return null;
            }
            return createRuns(voxels, palette, axis, stride, minX, minY, minZ, maxX, maxY, maxZ);
        }

        private static LayerRuns createRuns(short[] voxels, Cell[] palette, int axis, int stride, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            int origin = (minY << 8) | (minZ << 4) | minX;
            Cell[] cells = new Cell[16];
            byte[] lower = new byte[16], upper = new byte[16];
            for (int i = 0; i < 16;) {
                short id = voxels[origin + i * stride];
                int next = i + 1;
                while (next < 16 && voxels[origin + next * stride] == id) next++;
                Cell cell = palette[Short.toUnsignedInt(id)];
                for (int j = i; j < next; j++) {
                    cells[j] = cell;
                    lower[j] = (byte) i;
                    upper[j] = (byte) next;
                }
                i = next;
            }
            return new LayerRuns(axis, cells, lower, upper, minX, minY, minZ, maxX, maxY, maxZ);
        }
    }

    private final PalettedContainer<BlockState> states;
    private final IdentityHashMap<BlockState, Cell> cells;
    private final long materialRevision;
    private final double sectionLoss;
    private final ResourceLocation sectionMaterial;
    private final int sectionProfileIndex;
    private final Cell uniformCell;
    private volatile MaterialGrid materialGrid;
    private MaterialGrid priorGrid;
    private BitSet changedCells;
    private WeakReference<FrequencyMaterialSectionSnapshot> predecessor;

    public static FrequencyMaterialSectionSnapshot refresh(LevelChunkSection section, FrequencyMaterialSectionSnapshot previous, BitSet changes) {
        FrequencyMaterialSectionSnapshot result = capture(section);
        if (previous == null || changes == null || changes.isEmpty() || changes.length() > 4096 || changes.cardinality() > MAX_INCREMENTAL_CHANGES || previous.materialRevision != result.materialRevision) return result;
        result.changedCells = (BitSet) changes.clone();
        result.predecessor = new WeakReference<>(previous);
        result.priorGrid = previous.materialGrid;
        return result;
    }

    boolean unchangedFrom(Object previous, int x, int y, int z) {
        return predecessor != null && predecessor.get() == previous && previous != null && !changedCells.get((y << 8) | (z << 4) | x);
    }

    private FrequencyMaterialSectionSnapshot(PalettedContainer<BlockState> states, IdentityHashMap<BlockState, Cell> cells, long materialRevision, double sectionLoss, ResourceLocation sectionMaterial, int sectionProfileIndex, Cell uniformCell) {
        this.states = states;
        this.cells = cells;
        this.materialRevision = materialRevision;
        this.sectionLoss = sectionLoss;
        this.sectionMaterial = sectionMaterial;
        this.sectionProfileIndex = sectionProfileIndex;
        this.uniformCell = uniformCell;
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

        Cell uniform = Double.isFinite(loss) && material != null && profileIndex >= 0 ? first : null;
        var result = new FrequencyMaterialSectionSnapshot(states, cells, revision, loss, material, profileIndex, uniform);
        if (profile != null) profile.summaryNanos += System.nanoTime() - started;
        return result;
    }

    private static Cell classify(BlockState state, FrequencyMaterialCaptureProfile profile) {
        long started = profile == null ? 0L : System.nanoTime();
        ResourceLocation material = FrequencyMaterialClassifier.classify(state);
        Cell result = new Cell(FrequencyMaterialRules.decibelsPerMeter(state), material, FrequencyMaterialRules.materialProfileIndex(material));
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

    Cell uniformCell() {
        return uniformCell;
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

                if (result == null && priorGrid != null) {
                    result = priorGrid.update(this, changedCells);
                    priorGrid = null;
                    if (result != null) materialGrid = result;
                }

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