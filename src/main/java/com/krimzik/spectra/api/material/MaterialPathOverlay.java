package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveInterfaceNormals;
import com.krimzik.spectra.math.WavePathGeometry;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import net.minecraft.resources.ResourceLocation;

import java.util.Arrays;
import java.util.Objects;

public final class MaterialPathOverlay implements FrequencyMaterialAttenuation.MaterialSegmentConsumer, FrequencySableMaterialAttenuation.ShipMaterialSegmentConsumer, FrequencySableMaterialAttenuation.ShipLossSegmentConsumer {
    private static final int MAX_SEGMENTS = 2048;

    private ResourceLocation[] materials = new ResourceLocation[16];
    private double[] starts = new double[16];
    private double[] ends = new double[16];
    private int[] axes = new int[16];
    private double[] losses = new double[16];
    private boolean[] ships = new boolean[16];

    private int[] startNext = new int[16];
    private int[] endNext = new int[16];
    private int[] activePrevious = new int[16];
    private int[] activeNext = new int[16];

    private double[] cuts = new double[34];
    private int[] startHeads = new int[34];
    private int[] endHeads = new int[34];

    private ResourceLocation[] resultMaterials = new ResourceLocation[16];
    private double[] resultStarts = new double[16];
    private double[] resultEnds = new double[16];
    private int[] resultAxes = new int[16];
    private double[] resultLosses = new double[16];

    private WavePathGeometry.Point[] shipEntries, shipExits, resultNormals;
    private WaveMaterialGeometry.ShipFrame[] shipOwners;
    private int[] shipEntryAxes, shipExitAxes, resultFaceSources;
    private double[] shipEntryPlanes, shipExitPlanes;
    private boolean[] resultWorldFaces, resultExterior;
    private boolean oriented, materialFrames;
    private int[] resultFrameSources;

    private int count;
    private int resultCount;
    private boolean overflow;

    public void reset() {
        if (oriented) {
            Arrays.fill(shipOwners, 0, count, null);
        }
        oriented = false;
        count = 0;
        resultCount = 0;
        overflow = false;
    }

    void resetWithNormals() {
        reset();
        oriented = true;
        if (shipEntries == null || shipEntries.length < materials.length) {
            shipEntries = new WavePathGeometry.Point[materials.length];
            shipExits = new WavePathGeometry.Point[materials.length];
            shipOwners = new WaveMaterialGeometry.ShipFrame[materials.length];
            shipEntryAxes = new int[materials.length];
            shipExitAxes = new int[materials.length];
            shipEntryPlanes = new double[materials.length];
            shipExitPlanes = new double[materials.length];
        }
        if (resultNormals == null || resultNormals.length < resultMaterials.length) {
            resultNormals = new WavePathGeometry.Point[resultMaterials.length];
            resultWorldFaces = new boolean[resultMaterials.length];
            resultFaceSources = new int[resultMaterials.length];
            resultExterior = new boolean[resultMaterials.length];
        }
    }

    int addOrientedShip(ResourceLocation material, double start, double end, double loss, WaveMaterialGeometry.ShipFrame owner, WavePathGeometry.Point entry, int signedAxis, double plane) {
        if (!oriented) throw new IllegalStateException("Missing oriented overlay");
        int index = count;
        addSnapshotShip(material, start, end, loss);
        if (count == index) return -1;
        shipEntries[index] = entry;
        shipOwners[index] = owner;
        shipEntryAxes[index] = signedAxis;
        shipEntryPlanes[index] = plane;
        return index;
    }

    void closeOrientedShip(int index, double fraction, WavePathGeometry.Point normal, int signedAxis, double plane) {
        if (index >= 0 && index < count && ends[index] == fraction) {
            shipExits[index] = normal;
            shipExitAxes[index] = signedAxis;
            shipExitPlanes[index] = plane;
        }
    }

    @Override
    public void accept(ResourceLocation material, double startFraction, double endFraction, int enteredAxes) {
        add(material, startFraction, endFraction, enteredAxes, false, Double.NaN);
    }

    @Override
    public void acceptWithLoss(ResourceLocation material, double startFraction, double endFraction, int enteredAxes, double decibelsPerMeter) {
        add(material, startFraction, endFraction, enteredAxes, false, decibelsPerMeter);
    }

    @Override
    public void accept(SubLevelAccess sublevel, ResourceLocation material, double startFraction, double endFraction, int enteredAxes) {
        Objects.requireNonNull(sublevel);

        if (!FrequencyMaterialClassifier.AIR.equals(material)) {
            add(material, startFraction, endFraction, 0, true, Double.NaN);
        }
    }

    @Override
    public void accept(SubLevelAccess sublevel, ResourceLocation material, double startFraction, double endFraction, int enteredAxes, double decibelsPerMeter) {
        Objects.requireNonNull(sublevel);

        if (!FrequencyMaterialClassifier.AIR.equals(material)) {
            add(material, startFraction, endFraction, 0, true, decibelsPerMeter);
        }
    }

    void addSnapshotShip(ResourceLocation material, double start, double end, double decibelsPerMeter) {
        if (!FrequencyMaterialClassifier.AIR.equals(material)) {
            add(material, start, end, 0, true, decibelsPerMeter);
        }
    }

    private void add(ResourceLocation material, double start, double end, int enteredAxes, boolean ship, double decibelsPerMeter) {
        Objects.requireNonNull(material);

        if (!Double.isNaN(decibelsPerMeter) && (!Double.isFinite(decibelsPerMeter) || decibelsPerMeter < 0.0)) {
            throw new IllegalArgumentException("Invalid material attenuation");
        }

        if (!Double.isFinite(start) || !Double.isFinite(end) || start < -1.0e-12 || end > 1.0 + 1.0e-12 || end < start) {
            throw new IllegalArgumentException("Invalid material interval");
        }

        start = Math.max(0.0, start);
        end = Math.min(1.0, end);

        if (end <= start || overflow) {
            return;
        }

        if (count == MAX_SEGMENTS) {
            overflow = true;
            return;
        }

        if (count == materials.length) {
            int capacity = materials.length << 1;

            materials = Arrays.copyOf(materials, capacity);
            starts = Arrays.copyOf(starts, capacity);
            ends = Arrays.copyOf(ends, capacity);
            axes = Arrays.copyOf(axes, capacity);
            losses = Arrays.copyOf(losses, capacity);
            ships = Arrays.copyOf(ships, capacity);
            startNext = Arrays.copyOf(startNext, capacity);
            endNext = Arrays.copyOf(endNext, capacity);
            activePrevious = Arrays.copyOf(activePrevious, capacity);
            activeNext = Arrays.copyOf(activeNext, capacity);
            if (oriented) {
                shipEntries = Arrays.copyOf(shipEntries, capacity);
                shipExits = Arrays.copyOf(shipExits, capacity);
                shipOwners = Arrays.copyOf(shipOwners, capacity);
                shipEntryAxes = Arrays.copyOf(shipEntryAxes, capacity);
                shipExitAxes = Arrays.copyOf(shipExitAxes, capacity);
                shipEntryPlanes = Arrays.copyOf(shipEntryPlanes, capacity);
                shipExitPlanes = Arrays.copyOf(shipExitPlanes, capacity);
            }
        }

        if (oriented) {
            shipEntries[count] = null;
            shipExits[count] = null;
            shipOwners[count] = null;
            shipEntryAxes[count] = shipExitAxes[count] = 0;
        }
        materials[count] = material;
        starts[count] = start;
        ends[count] = end;
        axes[count] = enteredAxes;
        ships[count] = ship;
        losses[count] = decibelsPerMeter;
        count++;
    }

    boolean hasStructureMaterials() { return count != 0 || overflow; }

    public boolean replayWithLoss(FrequencyMaterialAttenuation.MaterialSegmentConsumer consumer) {
        Objects.requireNonNull(consumer);

        if (!build()) {
            return false;
        }

        for (int i = 0; i < resultCount; i++) {
            if (!Double.isFinite(resultLosses[i])) {
                return false;
            }
        }

        if (oriented && consumer instanceof MinecraftRefractionCandidate candidate) {
            for (int i = 0; i < resultCount; i++) {
                int face = resultFaceSources[i];
                int source = Math.abs(face) - 1;
                candidate.acceptOriented(resultMaterials[i], resultStarts[i], resultEnds[i], resultAxes[i], resultLosses[i], resultNormals[i], resultWorldFaces[i], face == 0 ? null : shipOwners[source], face == 0 ? 0 : face > 0 ? shipEntryAxes[source] : shipExitAxes[source], face == 0 ? Double.NaN : face > 0 ? shipEntryPlanes[source] : shipExitPlanes[source], resultExterior[i] ? Integer.signum(face) : 0);
            }
        } else {
            for (int i = 0; i < resultCount; i++) {
                consumer.acceptWithLoss(resultMaterials[i], resultStarts[i], resultEnds[i], resultAxes[i], resultLosses[i]);
            }
        }

        return true;
    }

    public boolean replay(FrequencyMaterialAttenuation.MaterialSegmentConsumer consumer) {
        Objects.requireNonNull(consumer);

        if (!build()) return false;
        for (int i = 0; i < resultCount; i++) {
            consumer.accept(resultMaterials[i], resultStarts[i], resultEnds[i], resultAxes[i]);
        }

        return true;
    }

    @FunctionalInterface
    interface FrameLossConsumer {
        void accept(ResourceLocation material, double from, double to, double loss, WaveMaterialGeometry.ShipFrame owner);
    }

    boolean replayMaterialFrames(FrameLossConsumer consumer) {
        if (!oriented) throw new IllegalStateException("Missing material frames");
        materialFrames = true;
        if (resultFrameSources == null || resultFrameSources.length < resultMaterials.length) resultFrameSources = new int[resultMaterials.length];
        try {
            if (!build()) return false;
            for (int i = 0; i < resultCount; i++) {
                int source = resultFrameSources[i];
                if (!Double.isFinite(resultLosses[i]) || source < 0 || ships[source] && shipOwners[source] == null) return false;
                consumer.accept(resultMaterials[i], resultStarts[i], resultEnds[i], resultLosses[i], ships[source] ? shipOwners[source] : null);
            }
            return true;
        } finally {
            materialFrames = false;
        }
    }

    private boolean sameMaterialFrame(int first, int second) {
        return first >= 0 && second >= 0 && ships[first] == ships[second] && (!ships[first] || shipOwners[first] == shipOwners[second]);
    }

    private void singleResult(int result, int source, double from, double to, WavePathGeometry.Point normal) {
        if (materialFrames) resultFrameSources[result] = source;
        resultMaterials[result] = materials[source];
        resultStarts[result] = from;
        resultEnds[result] = to;
        resultAxes[result] = ships[source] ? 0 : axes[source];
        resultLosses[result] = losses[source];
        if (oriented) {
            resultNormals[result] = normal;
            resultWorldFaces[result] = false;
            resultFaceSources[result] = 0;
            resultExterior[result] = false;
        }
    }

    int collectedSegmentCount() { return count; }

    private void appendOrdered(int source, double from, double to) {
        if (!(to > from)) return;
        if (resultCount != 0 && resultMaterials[resultCount - 1].equals(materials[source]) && Double.compare(resultLosses[resultCount - 1], losses[source]) == 0) {
            resultEnds[resultCount - 1] = to;
        } else {
            singleResult(resultCount++, source, from, to, null);
        }
    }

    private boolean buildOrderedUniformWorld() {
        if (oriented || count < 2 || count * 2 - 1 > resultMaterials.length || ships[0] || starts[0] != 0.0 || ends[0] != 1.0 || !Double.isFinite(losses[0])) return false;
        ResourceLocation world = materials[0];
        boolean replaceable = world.equals(FrequencyMaterialClassifier.AIR) || world.equals(FrequencyMaterialClassifier.WATER);
        double cursor = 0.0;
        for (int i = 1; i < count; i++) {
            if (!ships[i] || starts[i] < cursor || !Double.isFinite(losses[i])) return false;
            if (world.equals(materials[i])) {
                if (Double.compare(losses[0], losses[i]) != 0) return false;
            } else if (!replaceable) return false;
            cursor = ends[i];
        }
        cursor = 0.0;
        resultCount = 0;
        for (int i = 1; i < count; i++) {
            appendOrdered(0, cursor, starts[i]);
            appendOrdered(i, starts[i], ends[i]);
            cursor = ends[i];
        }
        appendOrdered(0, cursor, 1.0);
        return true;
    }

    private boolean buildOrderedWorld() {
        if (count > resultMaterials.length || starts[0] != 0.0 || ends[count - 1] != 1.0) return false;
        double cursor = 0.0;
        for (int i = 0; i < count; i++) {
            if (ships[i] || starts[i] != cursor) return false;
            cursor = ends[i];
        }

        resultCount = 0;
        for (int i = 0; i < count; i++) {
            int previous = resultCount - 1;
            if (previous >= 0 && resultMaterials[previous].equals(materials[i]) && Double.compare(resultLosses[previous], losses[i]) == 0) {
                resultEnds[previous] = ends[i];
            } else {
                var normal = oriented && i != 0 ? WaveInterfaceNormals.cardinal(axes[i]) : null;
                singleResult(resultCount, i, starts[i], ends[i], normal);
                if (oriented) resultWorldFaces[resultCount] = normal != null;
                resultCount++;
            }
        }
        return true;
    }

    private boolean build() {
        if (overflow) {
            return false;
        }

        if (count == 1 && !ships[0] && starts[0] == 0.0 && ends[0] == 1.0) {
            singleResult(0, 0, 0.0, 1.0, null);
            resultCount = 1;
            return true;
        }

        if (count == 2 && ships[0] != ships[1]) {
            int world = ships[0] ? 1 : 0, ship = world ^ 1;
            if (starts[world] == 0.0 && ends[world] == 1.0 && !materials[world].equals(materials[ship]) && (materials[world].equals(FrequencyMaterialClassifier.AIR) || materials[world].equals(FrequencyMaterialClassifier.WATER))) {
                int index = 0;
                boolean entering = starts[ship] > 0.0;
                if (entering) singleResult(index++, world, 0.0, starts[ship], null);
                singleResult(index, ship, starts[ship], ends[ship], oriented && entering ? shipEntries[ship] : null);
                if (oriented && entering) {
                    resultFaceSources[index] = ship + 1;
                    resultExterior[index] = true;
                }
                index++;
                if (ends[ship] < 1.0) {
                    singleResult(index, world, ends[ship], 1.0, oriented ? shipExits[ship] : null);
                    if (oriented) {
                        resultFaceSources[index] = -(ship + 1);
                        resultExterior[index] = true;
                    }
                    index++;
                }
                resultCount = index;
                return true;
            }
        }

        if (count > 1 && !ships[count - 1] && buildOrderedWorld()) return true;
        if (buildOrderedUniformWorld()) return true;

        int totalCuts = (count << 1) + 2;

        if (cuts.length < totalCuts) {
            cuts = new double[totalCuts];
            startHeads = new int[totalCuts];
            endHeads = new int[totalCuts];
        }

        cuts[0] = 0.0;
        cuts[1] = 1.0;

        for (int i = 0; i < count; i++) {
            cuts[2 + i * 2] = starts[i];
            cuts[3 + i * 2] = ends[i];
        }

        Arrays.sort(cuts, 0, totalCuts);

        int unique = 0;

        for (int i = 0; i < totalCuts; i++) {
            if (unique == 0 || cuts[i] > cuts[unique - 1]) {
                cuts[unique++] = cuts[i];
            }
        }

        Arrays.fill(startHeads, 0, unique, -1);
        Arrays.fill(endHeads, 0, unique, -1);

        for (int i = 0; i < count; i++) {
            int startIndex = Arrays.binarySearch(cuts, 0, unique, starts[i]);
            int endIndex = Arrays.binarySearch(cuts, 0, unique, ends[i]);

            startNext[i] = startHeads[startIndex];
            endNext[i] = endHeads[endIndex];

            startHeads[startIndex] = i;
            endHeads[endIndex] = i;
        }

        int worldHead = -1;
        int shipHead = -1;
        resultCount = 0;

        for (int i = 0; i < unique - 1; i++) {
            int oldWorld = worldHead, oldShip = shipHead;
            boolean oldShipOverlap = oriented && oldShip != -1 && activeNext[oldShip] != -1;
            int shipEvents = 0;
            for (int j = endHeads[i]; j != -1; j = endNext[j]) {
                if (oriented && ships[j]) shipEvents++;
                int previous = activePrevious[j];
                int next = activeNext[j];

                if (previous == -1) {
                    if (ships[j]) {
                        shipHead = next;
                    } else {
                        worldHead = next;
                    }
                } else {
                    activeNext[previous] = next;
                }

                if (next != -1) {
                    activePrevious[next] = previous;
                }
            }

            for (int j = startHeads[i]; j != -1; j = startNext[j]) {
                if (ships[j]) {
                    if (oriented) shipEvents++;
                    if (shipHead != -1 && (!materials[j].equals(materials[shipHead]) || (Double.isFinite(losses[j]) && Double.isFinite(losses[shipHead]) && Double.compare(losses[j], losses[shipHead]) != 0))) {
                        return false;
                    }

                    activePrevious[j] = -1;
                    activeNext[j] = shipHead;

                    if (shipHead != -1) {
                        activePrevious[shipHead] = j;
                    }

                    shipHead = j;
                } else {
                    if (worldHead != -1) {
                        return false;
                    }

                    activePrevious[j] = -1;
                    activeNext[j] = worldHead;
                    worldHead = j;
                }
            }

            ResourceLocation world = worldHead == -1 ? FrequencyMaterialClassifier.AIR : materials[worldHead];
            ResourceLocation ship = shipHead == -1 ? null : materials[shipHead];

            if (ship != null && !world.equals(FrequencyMaterialClassifier.AIR) && !world.equals(FrequencyMaterialClassifier.WATER) && !world.equals(ship)) {
                return false;
            }

            ResourceLocation material = ship != null ? ship : world;
            int entryAxes = ship != null ? 0 : worldHead == -1 ? 0 : axes[worldHead];
            double materialLoss = ship != null ? losses[shipHead] : worldHead == -1 ? Double.NaN : losses[worldHead];

            if (ship != null && worldHead != -1 && world.equals(ship) && Double.isFinite(losses[worldHead]) && Double.isFinite(losses[shipHead]) && Double.compare(losses[worldHead], losses[shipHead]) != 0) {
                return false;
            }

            int frameSource = shipHead != -1 ? shipHead : worldHead;
            if (materialFrames && shipHead != -1) {
                if (worldHead != -1 && world.equals(ship) && !world.equals(FrequencyMaterialClassifier.AIR) && !world.equals(FrequencyMaterialClassifier.WATER)) return false;
                for (int next = activeNext[shipHead]; next != -1; next = activeNext[next]) if (!sameMaterialFrame(shipHead, next)) return false;
            }
            double from = cuts[i];
            double to = cuts[i + 1];

            if (resultCount != 0 && resultMaterials[resultCount - 1].equals(material) && Double.compare(resultLosses[resultCount - 1], materialLoss) == 0 && (!materialFrames || sameMaterialFrame(resultFrameSources[resultCount - 1], frameSource))) {
                resultEnds[resultCount - 1] = to;
            } else {
                if (resultCount == resultMaterials.length) {
                    int capacity = resultMaterials.length << 1;

                    resultMaterials = Arrays.copyOf(resultMaterials, capacity);
                    resultStarts = Arrays.copyOf(resultStarts, capacity);
                    resultEnds = Arrays.copyOf(resultEnds, capacity);
                    resultAxes = Arrays.copyOf(resultAxes, capacity);
                    resultLosses = Arrays.copyOf(resultLosses, capacity);
                    if (materialFrames) resultFrameSources = Arrays.copyOf(resultFrameSources, capacity);
                    if (oriented) {
                        resultNormals = Arrays.copyOf(resultNormals, capacity);
                        resultWorldFaces = Arrays.copyOf(resultWorldFaces, capacity);
                        resultFaceSources = Arrays.copyOf(resultFaceSources, capacity);
                        resultExterior = Arrays.copyOf(resultExterior, capacity);
                    }
                }

                if (oriented) {
                    WavePathGeometry.Point normal = null;
                    boolean worldFace = false;
                    int faceSource = 0;
                    if (resultCount != 0) {
                        if (oldShip == -1 && shipHead == -1 && oldWorld != -1 && worldHead != -1 && starts[worldHead] == from && ends[oldWorld] == from && shipEvents == 0) {
                            normal = WaveInterfaceNormals.cardinal(axes[worldHead]);
                            worldFace = normal != null;
                        } else if (!oldShipOverlap && (shipHead == -1 || activeNext[shipHead] == -1) && oldWorld == worldHead) {
                            if (oldShip == -1 && shipHead != -1 && shipEvents == 1 && starts[shipHead] == from) {
                                normal = shipEntries[shipHead];
                                faceSource = shipHead + 1;
                            }
                            else if (oldShip != -1 && shipHead == -1 && shipEvents == 1 && ends[oldShip] == from) {
                                normal = shipExits[oldShip];
                                faceSource = -(oldShip + 1);
                            }
                            else if (oldShip != -1 && shipHead != -1 && shipEvents == 2 && ends[oldShip] == from && starts[shipHead] == from && shipOwners[oldShip] != null && shipOwners[oldShip] == shipOwners[shipHead] && WaveInterfaceNormals.parallel(shipExits[oldShip], shipEntries[shipHead])) {
                                normal = shipEntries[shipHead];
                                if (shipExitAxes[oldShip] == shipEntryAxes[shipHead] && shipExitPlanes[oldShip] == shipEntryPlanes[shipHead]) faceSource = shipHead + 1;
                            }
                        }
                    }
                    resultNormals[resultCount] = normal;
                    resultWorldFaces[resultCount] = worldFace;
                    resultFaceSources[resultCount] = faceSource;
                    resultExterior[resultCount] = faceSource != 0 && (oldShip == -1 || shipHead == -1);
                }
                if (materialFrames) resultFrameSources[resultCount] = frameSource;
                resultMaterials[resultCount] = material;
                resultStarts[resultCount] = from;
                resultEnds[resultCount] = to;
                resultAxes[resultCount] = entryAxes;
                resultLosses[resultCount] = materialLoss;
                resultCount++;
            }
        }

        return true;
    }
}