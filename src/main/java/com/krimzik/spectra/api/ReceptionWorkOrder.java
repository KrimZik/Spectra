package com.krimzik.spectra.api;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiPredicate;

final class ReceptionWorkOrder {
    private static final int MIN_SOURCE_MAJOR_RECEIVERS = 16;
    private static final int MIN_PATHS_PER_WORKER = 2048;
    private static final int MIN_REFLECTION_PATHS_PER_TASK = 1024;

    record Tile(int firstReceiver, int receiverCount, int firstSlot, int endSlot, int[] receiverIndices) {
        Tile(int firstReceiver, int receiverCount, int firstSlot, int endSlot) {
            this(firstReceiver, receiverCount, firstSlot, endSlot, null);
        }
        boolean sourceMajorEligible() { return eligibleReceiverCount(receiverCount); }
        int receiverAt(int row) { return receiverIndices == null ? firstReceiver + row : receiverIndices[row]; }
        int paths() { return (endSlot - firstSlot) / receiverCount; }
        int pathAt(int work) { return (work - firstSlot) / receiverCount; }
        int rowAt(int work) { return (work - firstSlot) % receiverCount; }
    }

    private final List<Tile> tiles;

    private ReceptionWorkOrder(List<Tile> tiles) {
        this.tiles = List.copyOf(tiles);
    }

    static int taskCount(int paths, int workers, boolean heavyReflection) {
        int grain = heavyReflection ? MIN_REFLECTION_PATHS_PER_TASK : MIN_PATHS_PER_WORKER;
        return Math.min(heavyReflection ? workers * 2 : workers, Math.max(1, (int) (((long) paths + grain - 1) / grain)));
    }

    static boolean eligibleReceiverCount(int count) { return count >= MIN_SOURCE_MAJOR_RECEIVERS; }

    static ReceptionWorkOrder receiverMajor(int[] offsets) {
        var tiles = new ArrayList<Tile>(offsets.length - 1);
        for (int i = 0; i + 1 < offsets.length; i++) tiles.add(new Tile(i, 1, offsets[i], offsets[i + 1]));
        return new ReceptionWorkOrder(tiles);
    }

    static ReceptionWorkOrder create(int[] offsets, BiPredicate<Integer, Integer> compatible) {
        var tiles = new ArrayList<Tile>();
        int rows = offsets.length - 1;
        boolean[] assigned = new boolean[rows];
        int[] matching = new int[rows];
        int slot = 0;
        for (int first = 0; first < rows; first++) {
            if (assigned[first]) continue;
            int paths = offsets[first + 1] - offsets[first];
            matching[0] = first;
            int count = 1;
            if (paths > 1) {
                for (int next = first + 1; next < rows; next++) {
                    if (!assigned[next] && offsets[next + 1] - offsets[next] == paths && compatible.test(first, next)) matching[count++] = next;
                }
            }
            if (!eligibleReceiverCount(count)) {
                int consecutive = 1;
                while (consecutive < count && matching[consecutive] == first + consecutive) consecutive++;
                count = consecutive;
            }
            boolean contiguous = matching[count - 1] == first + count - 1;
            int end = slot + count * paths;
            tiles.add(new Tile(first, count, slot, end, contiguous ? null : Arrays.copyOf(matching, count)));
            for (int i = 0; i < count; i++) assigned[matching[i]] = true;
            slot = end;
        }
        return new ReceptionWorkOrder(tiles);
    }

    List<Tile> tiles() { return tiles; }
}