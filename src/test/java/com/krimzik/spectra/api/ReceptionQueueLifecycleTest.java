package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class ReceptionQueueLifecycleTest {
    private record Frame(Object receiverKey, CountDownLatch gate, AtomicInteger deliveries) implements FrequencyReceptionFrameQueue.Frame {
        @Override public boolean latestOnly() { return false; }
        @Override public long capturedTick() { return 0L; }
        @Override public double[] compute(BooleanSupplier obsolete) {
            try {
                if (!gate.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Worker gate timed out");
            } catch (InterruptedException exception) {
                throw new IllegalStateException(exception);
            }
            return obsolete.getAsBoolean() ? null : new double[]{1.0};
        }
        @Override public int deliver(double[] values, int offset, long deadlineNanos) {
            assertArrayEquals(new double[]{1.0}, values);
            deliveries.incrementAndGet();
            return values.length;
        }
    }

    @Test
    void repeatedFrameInvalidationAndShutdownLeaveNoQueuedResults() throws Exception {
        var failure = new AtomicReference<Throwable>();
        var deliveries = new AtomicInteger();
        try (var workers = Executors.newFixedThreadPool(6)) {
            var queue = new FrequencyReceptionFrameQueue(task -> {workers.execute(task);return true;}, failure::set, () -> {}, 6, 64);
            try {
                for (int round = 0; round < 128; round++) {
                    var gate = new CountDownLatch(1);
                    var frames = new Frame[24];
                    for (int i = 0; i < frames.length; i++) frames[i] = new Frame(new Object(), gate, deliveries);
                    try {
                        assertTrue(queue.offerOneShotGroup(frames));
                        for (int i = 0; i < frames.length; i += 2) queue.invalidate(frames[i].receiverKey());
                    } finally {
                        gate.countDown();
                    }
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    while (queue.pendingCount() != 0 && System.nanoTime() < deadline) {
                        queue.process(deadline);
                        Thread.yield();
                    }
                    assertEquals(0, queue.pendingCount());
                    assertEquals((round + 1) * 12, deliveries.get());
                    assertNull(failure.get());
                }
                var gate = new CountDownLatch(1);
                try {
                    var frames = new Frame[24];
                    for (int i = 0; i < frames.length; i++) frames[i] = new Frame(new Object(), gate, deliveries);
                    assertTrue(queue.offerOneShotGroup(frames));
                    queue.shutdown();
                } finally {
                    gate.countDown();
                }
                assertEquals(0, queue.pendingCount());
                queue.process(System.nanoTime() + TimeUnit.SECONDS.toNanos(1));
                assertEquals(1536, deliveries.get());
                assertNull(failure.get());
            } finally {
                queue.shutdown();
            }
        }
        assertNull(failure.get());
        assertEquals(1536, deliveries.get());
    }
}
