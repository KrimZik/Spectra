package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.function.BiPredicate;

import static org.junit.jupiter.api.Assertions.*;

class ReceptionWorkOrderTest {
    @Test
    void groupsOnlyEqualLengthCompatibleConsecutiveReceivers() {
        int[] offsets = {0, 4, 8, 12, 15, 18, 19, 20, 24, 28};
        int[] captures = {1, 1, 2, 3, 3, 4, 4, 1, 1};
        var order = ReceptionWorkOrder.create(offsets, (a, b) -> captures[a] == captures[b]);
        assertEquals(List.of(new ReceptionWorkOrder.Tile(0, 2, 0, 8), new ReceptionWorkOrder.Tile(2, 1, 8, 12), new ReceptionWorkOrder.Tile(3, 2, 12, 18), new ReceptionWorkOrder.Tile(5, 1, 18, 19), new ReceptionWorkOrder.Tile(6, 1, 19, 20), new ReceptionWorkOrder.Tile(7, 2, 20, 28)), order.tiles());
        assertTrue(order.tiles().stream().noneMatch(ReceptionWorkOrder.Tile::sourceMajorEligible));
    }

    @Test
    void incompatibleRowsKeepOriginalOrder() {
        int[] offsets = {0, 4, 8, 12};
        var order = ReceptionWorkOrder.create(offsets, (a, b) -> false);
        assertTrue(order.tiles().stream().noneMatch(ReceptionWorkOrder.Tile::sourceMajorEligible));
        assertEquals(3, order.tiles().size());
        for (int i = 0; i < 3; i++) assertEquals(new ReceptionWorkOrder.Tile(i, 1, offsets[i], offsets[i + 1]), order.tiles().get(i));
    }

    @Test
    void groupsInterleavedCompatibleReceiversWithoutChangingResultSlots() {
        int[] offsets = new int[65];
        for (int i = 0; i < offsets.length; i++) offsets[i] = i * 8;
        var order = ReceptionWorkOrder.create(offsets, (a, b) -> (a & 1) == (b & 1));
        assertEquals(2, order.tiles().size());
        for (int i = 0; i < 2; i++) {
            var tile = order.tiles().get(i);
            assertTrue(tile.sourceMajorEligible());
            assertEquals(32, tile.receiverCount());
            for (int row = 0; row < 32; row++) assertEquals(row * 2 + i, tile.receiverAt(row));
        }
    }

    @Test
    void reflectionTasksProvideMoreWorkUnitsWithoutAddingThreads() {
        assertEquals(4, ReceptionWorkOrder.taskCount(8192, 6, false, false));
        assertEquals(8, ReceptionWorkOrder.taskCount(8192, 6, true, false));
        assertEquals(12, ReceptionWorkOrder.taskCount(16384, 6, true, false));
        assertEquals(1, ReceptionWorkOrder.taskCount(1, 6, true, false));
    }

    @Test
    void capturedShipWavesUseSmallerPartitionsWithoutChangingWorldGrains() {
        assertEquals(1, ReceptionWorkOrder.taskCount(1024, 6, true, false));
        assertEquals(12, ReceptionWorkOrder.taskCount(1024, 6, true, true));
        assertEquals(12, ReceptionWorkOrder.taskCount(1024, 6, false, true));
        assertEquals(6, ReceptionWorkOrder.taskCount(384, 6, true, true));
        assertEquals(1, ReceptionWorkOrder.taskCount(64, 6, true, true));
        assertEquals(2, ReceptionWorkOrder.taskCount(65, 6, true, true));
        assertEquals(1, ReceptionWorkOrder.taskCount(1, 6, false, true));
        assertEquals(2, ReceptionWorkOrder.taskCount(1024, 1, true, true));
        assertEquals(12, ReceptionWorkOrder.taskCount(16384, 6, true, true));
    }

    @Test
    void expensiveSmallMotionBatchesSpreadWorkOnlyWithRecentMatchingCostAndIdleWorkers() {
        long slow = 620_000_000L;
        assertEquals(10, ReceptionWorkOrder.motionTaskCount(10, 6, slow, 10, 125, 124, true));
        assertEquals(12, ReceptionWorkOrder.motionTaskCount(64, 6, slow, 64, 125, 124, true));
        assertEquals(1, ReceptionWorkOrder.motionTaskCount(10, 6, 12_000_000L, 10, 125, 124, true));
        assertEquals(1, ReceptionWorkOrder.motionTaskCount(10, 6, slow, 9, 125, 124, true));
        assertEquals(1, ReceptionWorkOrder.motionTaskCount(10, 6, slow, 10, 125, 84, true));
        assertEquals(1, ReceptionWorkOrder.motionTaskCount(10, 6, slow, 10, 125, 126, true));
        assertEquals(1, ReceptionWorkOrder.motionTaskCount(10, 6, slow, 10, 125, Long.MIN_VALUE, true));
        assertEquals(1, ReceptionWorkOrder.motionTaskCount(10, 6, slow, 10, 125, 124, false));
        assertEquals(1, ReceptionWorkOrder.motionTaskCount(10, 1, slow, 10, 125, 124, true));
        assertEquals(1, ReceptionWorkOrder.motionTaskCount(1, 6, slow, 1, 125, 124, true));
        assertEquals(ReceptionWorkOrder.taskCount(1024, 6, true, true), ReceptionWorkOrder.motionTaskCount(1024, 6, slow, 1024, 125, 124, true));
        for (int count = 2; count <= 64; count++) for (int workers = 2; workers <= 8; workers++) {
            int parts = ReceptionWorkOrder.motionTaskCount(count, workers, slow, count, 125, 124, true);
            int[] writes = new int[count];
            for (int part = 0; part < parts; part++) for (int slot = count * part / parts; slot < count * (part + 1) / parts; slot++) writes[slot]++;
            for (int write : writes) assertEquals(1, write);
        }
    }

    @Test
    void everyWorkerPartitionWritesExactlyTheOriginalResultSlots() {
        var random = new Random(182L);
        for (int test = 0; test < 250; test++) {
            int rows = 1 + random.nextInt(64);
            int[] offsets = new int[rows + 1];
            int[] captures = new int[rows];
            int paths = 2 + random.nextInt(240);
            for (int i = 0; i < rows; i++) {
                offsets[i + 1] = offsets[i] + (test % 3 != 0 && random.nextInt(12) == 0 ? random.nextInt(8) : paths);
                captures[i] = test % 3 != 0 && random.nextInt(12) == 0 ? 1 : 0;
            }
            BiPredicate<Integer, Integer> compatible = (a, b) -> captures[a] == captures[b];
            var order = ReceptionWorkOrder.create(offsets, compatible);
            int total = offsets[rows];
            for (int workers = 1; workers <= 8; workers++) {
                int parts = ReceptionWorkOrder.taskCount(total, workers, test % 2 == 0, test % 3 == 0);
                int[] seen = new int[total];
                for (int part = 0; part < parts; part++) {
                    int start = total * part / parts, end = total * (part + 1) / parts;
                    for (var tile : order.tiles()) {
                        int from = Math.max(start, tile.firstSlot()), to = Math.min(end, tile.endSlot());
                        if (from >= to) continue;
                        int first = tile.firstReceiver();
                        if (!tile.sourceMajorEligible() || test % 2 == 0) {
                            int tilePaths = tile.paths();
                            for (int row = 0; row < tile.receiverCount(); row++) {
                                int logical = tile.firstSlot() + row * tilePaths;
                                int startRow = Math.max(from, logical), endRow = Math.min(to, logical + tilePaths);
                                int receiver = tile.receiverAt(row);
                                for (int work = startRow; work < endRow; work++) seen[offsets[receiver] + work - logical]++;
                            }
                        } else {
                            int path = tile.pathAt(from), row = tile.rowAt(from);
                            for (int work = from; work < to; work++) {
                                int receiver = tile.receiverAt(row);
                                assertTrue(compatible.test(first, receiver));
                                assertTrue(path < offsets[receiver + 1] - offsets[receiver]);
                                seen[offsets[receiver] + path]++;
                                if (++row == tile.receiverCount()) { row = 0; path++; }
                            }
                        }
                    }
                }
                assertTrue(Arrays.stream(seen).allMatch(count -> count == 1));
            }
        }
    }
}