package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

public class ReceptionPairParallelismTest {
    public static <T> T withWorkers(int workers, Supplier<T> operation) throws Exception {
        var holder = new ReceptionPairParallelism.WorkerContext[1];
        var executor = (ThreadPoolExecutor) Executors.newFixedThreadPool(workers, operationTask -> new Thread(() -> {
            ReceptionPairParallelism.bind(holder[0]);
            try {
                operationTask.run();
            } finally {
                ReceptionPairParallelism.unbind();
            }
        }));
        holder[0] = new ReceptionPairParallelism.WorkerContext(executor);
        executor.prestartAllCoreThreads();
        try {
            return executor.submit(operation::get).get(30, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    public static ReceptionPairDiagnostics.Timing beginTiming(ReceptionPairDiagnostics diagnostics, int tick, double frequency) {
        return diagnostics.begin(tick, 0, 1, null, null, null, frequency, 0.0);
    }

    @Test
    void allPartitionsRunExactlyOnceAndHelpersAreCounted() throws Exception {
        var result = withWorkers(6, () -> {
            for (int attempt = 0; attempt < 20; attempt++) {
                var seen = new AtomicIntegerArray(8);
                var run = ReceptionPairParallelism.run(8, 3, true, index -> {
                    seen.incrementAndGet(index);
                    LockSupport.parkNanos(2_000_000L);
                });
                if (run == null) {
                    for (int i = 0; i < seen.length(); i++) assertEquals(0, seen.get(i));
                    continue;
                }
                for (int i = 0; i < seen.length(); i++) assertEquals(1, seen.get(i));
                return run;
            }
            return null;
        });
        assertNotNull(result);
        assertEquals(8, result.partitions());
        assertTrue(result.helpers() > 0 && result.helpers() <= 3);
        assertTrue(result.helperNanos() > 0L);
    }

    @Test
    void saturatedAndUnboundWorkersNeverWaitForHelpers() throws Exception {
        assertEquals(0, ReceptionPairParallelism.available());
        assertNull(ReceptionPairParallelism.run(4, 3, false, index -> fail("Unbound worker ran a partition")));
        assertEquals(0, withWorkers(1, () -> ReceptionPairParallelism.available()).intValue());
        var executor = (ThreadPoolExecutor) Executors.newFixedThreadPool(4);
        var context = new ReceptionPairParallelism.WorkerContext(executor);
        var ready = new CountDownLatch(4);
        var start = new CountDownLatch(1);
        var checked = new CountDownLatch(4);
        try {
            var results = new java.util.ArrayList<java.util.concurrent.Future<ReceptionPairParallelism.Result>>();
            for (int i = 0; i < 4; i++) results.add(executor.submit(() -> {
                ReceptionPairParallelism.bind(context);
                ready.countDown();
                try {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    assertEquals(0, ReceptionPairParallelism.available());
                    return ReceptionPairParallelism.run(4, 3, false, index -> fail("Saturated worker ran a partition"));
                } finally {
                    checked.countDown();
                    assertTrue(checked.await(5, TimeUnit.SECONDS));
                    ReceptionPairParallelism.unbind();
                }
            }));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            for (var result : results) assertNull(result.get(5, TimeUnit.SECONDS));
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void singleActiveGroupAndFailureReleaseAdmission() throws Exception {
        assertTrue(withWorkers(6, () -> {
            for (int attempt = 0; attempt < 20; attempt++) {
                try {
                    var result = ReceptionPairParallelism.run(4, 3, false, index -> {
                        assertEquals(0, ReceptionPairParallelism.available());
                        if (index == 0) throw new IllegalArgumentException("partition");
                    });
                    if (result == null) continue;
                    fail("Failure was not propagated");
                } catch (IllegalArgumentException exception) {
                    assertEquals("partition", exception.getMessage());
                    return true;
                }
            }
            return false;
        }));
    }
}
