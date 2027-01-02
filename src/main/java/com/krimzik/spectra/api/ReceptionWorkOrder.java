package com.krimzik.spectra.api;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.IntFunction;

final class ReceptionWorkOrder {
    private static final int MIN_SOURCE_MAJOR_RECEIVERS = 16;
    private static final int MIN_PATHS_PER_WORKER = 2048;
    private static final int MIN_REFLECTION_PATHS_PER_TASK = 1024;
    private static final int MIN_SHIP_WAVE_PATHS_PER_TASK = 64;
    private static final int MIN_CONTINUOUS_PATHS_PER_TASK = 256;
    private static final long EXPENSIVE_MOTION_WORK_NANOS = 150_000_000L, MOTION_WORK_SAMPLE_TICKS = 40L;
    static final long INITIAL_CONTINUOUS_PAIR_NANOS = 50_000L;
    private static final long CONTINUOUS_BATCH_TARGET_NANOS = 40_000_000L;

    static int continuousPairLimit(int workers, long pairNanos, int maximum) {
        long target = CONTINUOUS_BATCH_TARGET_NANOS * Math.max(1, workers) / Math.max(1L, pairNanos);
        return (int) Math.min(maximum, Math.max(1024L, target));
    }

    static int continuousWeightedPairs(int pairs, int sharedPairs) {
        int shared = Math.max(0, Math.min(pairs, sharedPairs));
        return pairs - shared + (int) ((shared + 7L) / 8L);
    }

    static boolean continuousCanAdmit(int total, int count, int shared, int nextShared, int weightedLimit, int maximum) {
        if (total == 0) return true;
        if ((long) total + count > maximum) return false;
        int nextWeight = continuousWeightedPairs(total + count, nextShared);
        if (nextWeight <= weightedLimit) return true;
        int representative = total - shared;
        return nextShared - shared == count && representative == count && nextWeight <= representative + (representative + 3L) / 4L;
    }

    static long updateContinuousPairNanos(long previous, long workerNanos, int paths) {
        if (paths <= 0 || workerNanos <= 0L) return previous;
        long measured = Math.max(1L, workerNanos / paths);
        if (measured >= previous) return measured;
        return previous - (previous - measured) / 4L;
    }

    static int continuousTaskCount(int paths, int workers) {
        return Math.min(workers * 2, Math.max(1, (int) (((long) paths + MIN_CONTINUOUS_PATHS_PER_TASK - 1) / MIN_CONTINUOUS_PATHS_PER_TASK)));
    }

    record Tile(int firstReceiver, int receiverCount, int firstSlot, int endSlot, int[] receiverIndices, int[] receiverCopies, ReceptionPairReuse.Plan pairPlan) {
        Tile(int firstReceiver, int receiverCount, int firstSlot, int endSlot) {
            this(firstReceiver, receiverCount, firstSlot, endSlot, null, null, null);
        }
        Tile(int firstReceiver, int receiverCount, int firstSlot, int endSlot, int[] receiverIndices) {
            this(firstReceiver, receiverCount, firstSlot, endSlot, receiverIndices, null, null);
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

    static int taskCount(int paths, int workers, boolean heavyReflection, boolean shipWave) {
        int grain = shipWave ? MIN_SHIP_WAVE_PATHS_PER_TASK : heavyReflection ? MIN_REFLECTION_PATHS_PER_TASK : MIN_PATHS_PER_WORKER;
        return Math.min(heavyReflection || shipWave ? workers * 2 : workers, Math.max(1, (int) (((long) paths + grain - 1) / grain)));
    }

    static boolean adaptiveMotionBatch(int paths, int workers) {
        return workers > 1 && paths > 1 && paths <= MIN_SHIP_WAVE_PATHS_PER_TASK;
    }

    static int motionTaskCount(int paths, int workers, long previousWorkNanos, int previousPaths, long currentTick, long measuredTick, boolean idle) {
        int normal = taskCount(paths, workers, true, true);
        if (!idle || !adaptiveMotionBatch(paths, workers) || previousPaths != paths || previousWorkNanos < EXPENSIVE_MOTION_WORK_NANOS || measuredTick == Long.MIN_VALUE || currentTick < measuredTick || currentTick - measuredTick > MOTION_WORK_SAMPLE_TICKS) return normal;
        return Math.max(normal, Math.min(paths, workers * 2));
    }

    static final class MotionBalance {
        private long tick = Long.MIN_VALUE, serialNanos, retryTick;
        private int slowBatches;
        private long[] costs;

        void record(long[] pairNanos, int tasks, long elapsed, long currentTick) {
            if (costs == null || costs.length != pairNanos.length || currentTick < tick || currentTick - tick > MOTION_WORK_SAMPLE_TICKS) {
                serialNanos = retryTick = 0L;
                slowBatches = 0;
            }
            costs = pairNanos;
            tick = currentTick;
            if (tasks == 1) {
                serialNanos = elapsed;
                slowBatches = 0;
            } else if (elapsed >= serialNanos) {
                if (++slowBatches >= 3) retryTick = currentTick + MOTION_WORK_SAMPLE_TICKS;
            } else slowBatches = 0;
        }

        int tasks(int paths, int workers, long currentTick, boolean idle) {
            if (!idle || !adaptiveMotionBatch(paths, workers) || costs == null || costs.length != paths || currentTick < tick || currentTick < retryTick || currentTick - tick > MOTION_WORK_SAMPLE_TICKS || serialNanos < 6_000_000L) return 1;
            int parts = Math.min(5, Math.min(workers, paths / 2));
            if (parts < 2) return 1;
            long total = 0L, longest = 0L;
            for (int i = 0; i < parts; i++) {
                long range = 0L;
                for (int j = paths * i / parts; j < paths * (i + 1) / parts; j++) {
                    if (costs[j] <= 0L) return 1;
                    range += costs[j];
                }
                total += range;
                longest = Math.max(longest, range);
            }
            return total >= 6_000_000L && longest <= total - total / 3 ? parts : 1;
        }
    }

    static boolean eligibleReceiverCount(int count) { return count >= MIN_SOURCE_MAJOR_RECEIVERS; }

    static ReceptionWorkOrder receiverMajor(int[] offsets) {
        var tiles = new ArrayList<Tile>(offsets.length - 1);
        for (int i = 0; i + 1 < offsets.length; i++) tiles.add(new Tile(i, 1, offsets[i], offsets[i + 1]));
        return new ReceptionWorkOrder(tiles);
    }

    static ReceptionWorkOrder receiverMajorShared(int[] offsets, BiPredicate<Integer, Integer> equivalent, IntFunction<ReceptionPairReuse.Plan> plans) {
        var tiles = new ArrayList<Tile>();
        int rows = offsets.length - 1;
        boolean[] assigned = new boolean[rows];
        int[] matching = new int[rows];
        int slot = 0;
        for (int first = 0; first < rows; first++) {
            if (assigned[first]) continue;
            int paths = offsets[first + 1] - offsets[first];
            int count = 0;
            if (paths >= 64) {
                for (int next = first + 1; next < rows; next++) {
                    if (!assigned[next] && offsets[next + 1] - offsets[next] == paths && equivalent.test(first, next)) {
                        matching[count++] = next;
                        assigned[next] = true;
                    }
                }
            }

            var plan = count == 0 ? null : plans.apply(first);
            int end = slot + (plan == null ? paths : plan.paths().length);
            tiles.add(new Tile(first, 1, slot, end, null, count == 0 ? null : Arrays.copyOf(matching, count), plan));
            slot = end;
        }
        return new ReceptionWorkOrder(tiles);
    }

    int workCount() { return tiles.isEmpty() ? 0 : tiles.getLast().endSlot(); }

    static ReceptionWorkOrder createShared(int[] offsets, BiPredicate<Integer, Integer> compatible, BiPredicate<Integer, Integer> equivalent, IntFunction<ReceptionPairReuse.Plan> plans) {
        var shared = receiverMajorShared(offsets, equivalent, plans);
        int total = offsets[offsets.length - 1];
        if (shared.workCount() >= total || total - shared.workCount() < (total + 7L) / 8L) return create(offsets, compatible);
        return create(offsets, compatible, shared.tiles);
    }

    static ReceptionWorkOrder create(int[] offsets, BiPredicate<Integer, Integer> compatible) {
        return create(offsets, compatible, null);
    }

    private static ReceptionWorkOrder create(int[] offsets, BiPredicate<Integer, Integer> compatible, List<Tile> shared) {
        var tiles = new ArrayList<Tile>();
        int rows = offsets.length - 1;
        boolean[] assigned = new boolean[rows];
        Tile[] representatives = shared == null ? null : new Tile[rows];
        if (shared != null) {
            for (var tile : shared) {
                if (tile.receiverCopies() == null) continue;
                representatives[tile.firstReceiver()] = tile;
                for (int copy : tile.receiverCopies()) assigned[copy] = true;
            }
        }

        int[] matching = new int[rows];
        int slot = 0;
        for (int first = 0; first < rows; first++) {
            if (assigned[first]) continue;
            var representative = representatives == null ? null : representatives[first];
            if (representative != null) {
                int end = slot + representative.paths();
                tiles.add(new Tile(first, 1, slot, end, null, representative.receiverCopies(), representative.pairPlan()));
                slot = end;
                continue;
            }

            int paths = offsets[first + 1] - offsets[first];
            matching[0] = first;
            int count = 1;
            if (paths > 1) {
                for (int next = first + 1; next < rows; next++) {
                    if (!assigned[next] && (representatives == null || representatives[next] == null) && offsets[next + 1] - offsets[next] == paths && compatible.test(first, next)) matching[count++] = next;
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