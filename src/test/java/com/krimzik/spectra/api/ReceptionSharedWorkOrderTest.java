package com.krimzik.spectra.api;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ReceptionSharedWorkOrderTest {
    private static final FrequencySignal SIGNAL = new FrequencySignal(915e6, 1.0, 0.2, 299792458.0, 4000.0);

    private static ReceptionPairReuse.Plan plan(int count, int unique) {
        var reuse = new ReceptionPairReuse();
        return reuse.plan(count, path -> {
            double x = path % unique;
            return reuse.firstSlot(x, 0.0, 0.0, SIGNAL, null, x * x, path);
        });
    }

    @Test
    void groupsNonconsecutiveEquivalentReceiversWithoutPlanningUnmatchedRows() {
        int[] offsets = {0, 128, 256, 384, 512, 544, 576};
        int[] groups = {0, 1, 0, 2, 3, 3};
        AtomicInteger planned = new AtomicInteger();
        var order = ReceptionWorkOrder.receiverMajorShared(offsets, (first, next) -> groups[first] == groups[next], first -> {
            assertEquals(0, first);
            planned.incrementAndGet();
            return plan(128, 16);
        });
        assertEquals(1, planned.get());
        assertEquals(16 + 128 + 128 + 32 + 32, order.workCount());
        assertEquals(5, order.tiles().size());
        var shared = order.tiles().getFirst();
        assertEquals(0, shared.firstReceiver());
        assertTrue(Arrays.equals(new int[]{2}, shared.receiverCopies()));
        assertEquals(16, shared.paths());
        for (var tile : order.tiles().subList(1, order.tiles().size())) {
            assertNull(tile.receiverCopies());
            assertNull(tile.pairPlan());
        }
    }

    @Test
    void exactPairPlansDoNotMergeDifferentSignalOrMotionInputs() {
        var reuse = new ReceptionPairReuse();
        var motion = new FrequencyMotionSnapshot(1.0, 2.0, 3.0, 4.0, 5.0, 6.0);
        var changedMotion = new FrequencyMotionSnapshot(1.0, 2.0, 3.0, 4.0, 5.0, Math.nextUp(6.0));
        var changedSignal = new FrequencySignal(SIGNAL.frequencyHz(), SIGNAL.amplitude(), Math.nextUp(SIGNAL.phaseRadians()), SIGNAL.propagationSpeed(), SIGNAL.bandwidthHz());
        var plan = reuse.plan(128, path -> reuse.firstSlot(1.0, 2.0, 3.0, path % 4 == 1 ? changedSignal : SIGNAL, path % 4 == 2 ? changedMotion : motion, path % 4 == 3 ? Math.nextUp(14.0) : 14.0, path));
        assertTrue(Arrays.equals(new int[]{0, 1, 2, 3}, plan.paths()));
        int[] seen = new int[128];
        for (int first : plan.paths()) {
            for (int path = first; path >= 0; path = plan.next()[path]) {
                assertEquals(first, path % 4);
                seen[path]++;
            }
        }
        assertTrue(Arrays.stream(seen).allMatch(count -> count == 1));
    }

    @Test
    void unproductivePlansPreserveTheExistingWorkOrder() {
        assertNull(plan(1200, 1200));
        var order = ReceptionWorkOrder.receiverMajorShared(new int[]{0, 1200, 2400}, (a, b) -> false, a -> { throw new AssertionError(); });
        assertEquals(2400, order.workCount());
        assertEquals(ReceptionWorkOrder.receiverMajor(new int[]{0, 1200, 2400}).tiles(), order.tiles());
        var shared = ReceptionWorkOrder.receiverMajorShared(new int[]{0, 1200, 2400}, (a, b) -> true, a -> plan(1200, 1200));
        assertEquals(1200, shared.workCount());
        assertNull(shared.tiles().getFirst().pairPlan());
        assertTrue(Arrays.equals(new int[]{1}, shared.tiles().getFirst().receiverCopies()));
    }

    @Test
    void everyCompressedWorkerPartitionOwnsEachOriginalResultExactlyOnce() {
        var random = new Random(829L);
        for (int test = 0; test < 250; test++) {
            int rows = 1 + random.nextInt(32);
            int[] offsets = new int[rows + 1], groups = new int[rows];
            int[] paths = {32, 64, 129, 256, 513};
            int[] unique = {8, 8, 129, 32, 513};
            for (int row = 0; row < rows; row++) {
                int group = random.nextInt(paths.length);
                groups[row] = group;
                offsets[row + 1] = offsets[row] + paths[group];
            }
            int total = offsets[rows];
            var order = ReceptionWorkOrder.receiverMajorShared(offsets, (a, b) -> groups[a] == groups[b], a -> plan(paths[groups[a]], unique[groups[a]]));
            int workCount = order.workCount();
            for (int workers = 1; workers <= 8; workers++) {
                int parts = ReceptionWorkOrder.continuousTaskCount(total, workers);
                int[] seen = new int[total];
                for (int part = 0; part < parts; part++) {
                    int start = (int) ((long) total * part / parts), end = (int) ((long) total * (part + 1) / parts);
                    int workStart = (int) ((long) workCount * start / total), workEnd = (int) ((long) workCount * end / total);
                    for (var tile : order.tiles()) {
                        int from = Math.max(workStart, tile.firstSlot()), to = Math.min(workEnd, tile.endSlot());
                        int row = tile.firstReceiver();
                        var plan = tile.pairPlan();
                        for (int work = from; work < to; work++) {
                            int path = plan == null ? work - tile.firstSlot() : plan.paths()[work - tile.firstSlot()];
                            for (int target = path; target >= 0; target = plan == null ? -1 : plan.next()[target]) {
                                assertEquals(path % unique[groups[row]], target % unique[groups[row]]);
                                seen[offsets[row] + target]++;
                                if (tile.receiverCopies() != null) {
                                    for (int copy : tile.receiverCopies()) {
                                        assertEquals(groups[row], groups[copy]);
                                        seen[offsets[copy] + target]++;
                                    }
                                }
                            }
                        }
                    }
                }
                assertTrue(Arrays.stream(seen).allMatch(count -> count == 1));
            }
        }
    }

    @Test
    void sourceMajorTilesAndEquivalentReceiversShareOneWorkOrder() {
        int[] offsets = new int[65], positions = new int[64];
        for (int i = 0; i < positions.length; i++) {
            offsets[i + 1] = offsets[i] + 128;
            positions[i] = i < 32 ? i % 4 : i;
        }

        var order = ReceptionWorkOrder.createShared(offsets, (a, b) -> true, (a, b) -> positions[a] == positions[b], a -> plan(128, 16));
        assertEquals(4 * 16 + 32 * 128, order.workCount());
        assertEquals(5, order.tiles().size());
        for (int i = 0; i < 4; i++) {
            var tile = order.tiles().get(i);
            assertEquals(i, tile.firstReceiver());
            assertEquals(7, tile.receiverCopies().length);
            assertEquals(16, tile.paths());
            assertFalse(tile.sourceMajorEligible());
        }
        var tile = order.tiles().getLast();
        assertTrue(tile.sourceMajorEligible());
        assertEquals(32, tile.firstReceiver());
        assertEquals(32, tile.receiverCount());
        assertEquals(4 * 16, tile.firstSlot());
    }

    @Test
    void noEquivalentReceiversPreserveSourceMajorOrder() {
        int[] offsets = new int[65];
        for (int i = 0; i < 64; i++) offsets[i + 1] = offsets[i] + 128;
        var order = ReceptionWorkOrder.createShared(offsets, (a, b) -> true, (a, b) -> false, a -> { throw new AssertionError(); });
        assertEquals(ReceptionWorkOrder.create(offsets, (a, b) -> true).tiles(), order.tiles());
    }

    @Test
    void smallSavingsPreserveSourceMajorOrder() {
        int[] offsets = new int[65];
        for (int i = 0; i < 64; i++) offsets[i + 1] = offsets[i] + 128;
        var order = ReceptionWorkOrder.createShared(offsets, (a, b) -> true, (a, b) -> a == 0 && b == 1, a -> null);
        assertEquals(ReceptionWorkOrder.create(offsets, (a, b) -> true).tiles(), order.tiles());
    }

    @Test
    void hybridWorkerPartitionsCoverEveryOriginalSlotOnce() {
        var random = new Random(2189L);
        for (int test = 0; test < 150; test++) {
            int rows = 16 + random.nextInt(49);
            int[] offsets = new int[rows + 1], positions = new int[rows], captures = new int[rows];
            int[] paths = {64, 129, 256};
            for (int row = 0; row < rows; row++) {
                captures[row] = random.nextInt(3);
                positions[row] = random.nextInt(test % 3 == 0 ? 4 : rows);
                offsets[row + 1] = offsets[row] + paths[captures[row]];
            }

            var order = ReceptionWorkOrder.createShared(offsets, (a, b) -> captures[a] == captures[b], (a, b) -> captures[a] == captures[b] && positions[a] == positions[b], a -> plan(paths[captures[a]], 16));
            int total = offsets[rows], count = order.workCount();
            for (int parts = 1; parts <= 12; parts++) {
                int[] seen = new int[total];
                for (int part = 0; part < parts; part++) {
                    int start = (int) ((long) count * part / parts), end = (int) ((long) count * (part + 1) / parts);
                    for (var tile : order.tiles()) {
                        int from = Math.max(start, tile.firstSlot()), to = Math.min(end, tile.endSlot());
                        for (int work = from; work < to; work++) {
                            int row = tile.sourceMajorEligible() ? tile.receiverAt(tile.rowAt(work)) : tile.receiverAt((work - tile.firstSlot()) / tile.paths());
                            int path = tile.sourceMajorEligible() ? tile.pathAt(work) : (work - tile.firstSlot()) % tile.paths();
                            var plan = tile.pairPlan();
                            if (plan != null) path = plan.paths()[path];
                            for (int target = path; target >= 0; target = plan == null ? -1 : plan.next()[target]) {
                                assertEquals(captures[tile.firstReceiver()], captures[row]);
                                if (plan != null) assertEquals(path % 16, target % 16);
                                seen[offsets[row] + target]++;
                                if (tile.receiverCopies() != null) {
                                    for (int copy : tile.receiverCopies()) {
                                        assertEquals(captures[row], captures[copy]);
                                        assertEquals(positions[row], positions[copy]);
                                        seen[offsets[copy] + target]++;
                                    }
                                }
                            }
                        }
                    }
                }
                assertTrue(Arrays.stream(seen).allMatch(value -> value == 1));
            }
        }
    }

}
