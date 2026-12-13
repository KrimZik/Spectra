package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class ReceptionAdmissionTest {
    @Test
    void admissionUsesComputingAndQueuedTasksInsteadOfUncollectedResults() throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        var firstStarted = new CountDownLatch(2);
        var nextStarted = new CountDownLatch(2);
        var releaseFirst = new CountDownLatch(1);
        var releaseNext = new CountDownLatch(1);
        var notified = new CountDownLatch(1);
        var remaining = new AtomicInteger(4);
        var delivered = new AtomicInteger();
        var failure = new AtomicReference<Throwable>();
        var queue = new FrequencyReceptionFrameQueue(task -> {executor.execute(task);return true;}, failure::set, notified::countDown, 2, 16);

        try {
            var frames = new FrequencyReceptionFrameQueue.Frame[4];
            for (int i = 0; i < frames.length; i++) {
                boolean first = i < 2;
                frames[i] = new FrequencyReceptionFrameQueue.Frame() {
                    @Override
                    public Object receiverKey() { return this; }

                    @Override
                    public boolean latestOnly() { return false; }

                    @Override
                    public long capturedTick() { return 100L; }

                    @Override
                    public boolean notifyWhenPublished() { return remaining.decrementAndGet() == 0; }

                    @Override
                    public double[] compute(BooleanSupplier obsolete) {
                        (first ? firstStarted : nextStarted).countDown();
                        try {
                            if (!(first ? releaseFirst : releaseNext).await(5, TimeUnit.SECONDS)) throw new AssertionError("Worker timed out");
                        } catch (InterruptedException exception) {
                            throw new IllegalStateException(exception);
                        }
                        return new double[]{1.0};
                    }

                    @Override
                    public int deliver(double[] values, int offset, long deadlineNanos) {
                        delivered.incrementAndGet();
                        return values.length;
                    }
                };
            }

            assertTrue(queue.canAdmitGroup());
            assertTrue(queue.offerOneShotGroup(frames));
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            assertFalse(queue.canAdmitGroup());
            releaseFirst.countDown();
            assertTrue(nextStarted.await(5, TimeUnit.SECONDS));
            assertTrue(notified.await(5, TimeUnit.SECONDS));
            assertTrue(queue.canAdmitGroup());
            assertEquals(4, queue.pendingCount());
            assertEquals(2, remaining.get());
            assertEquals(0, delivered.get());
            releaseNext.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (queue.pendingCount() != 0 && System.nanoTime() < deadline) {
                queue.process(deadline);
                Thread.sleep(1L);
            }
            assertEquals(0, queue.pendingCount());
            assertEquals(4, delivered.get());
            assertNull(failure.get());
        } finally {
            releaseFirst.countDown();
            releaseNext.countDown();
            queue.shutdown();
            executor.shutdownNow();
        }
    }

    @Test
    void expensiveContinuousBatchLimitsAdaptToMeasuredCost() {
        assertEquals(4800, ReceptionWorkOrder.continuousPairLimit(6, ReceptionWorkOrder.INITIAL_CONTINUOUS_PAIR_NANOS, 16384));
        assertEquals(4000, ReceptionWorkOrder.continuousPairLimit(6, 60000L, 16384));
        assertEquals(16384, ReceptionWorkOrder.continuousPairLimit(6, 1000L, 16384));
        assertEquals(1024, ReceptionWorkOrder.continuousPairLimit(6, Long.MAX_VALUE, 16384));
        assertEquals(60000L, ReceptionWorkOrder.updateContinuousPairNanos(50000L, 60000000L, 1000));
        assertEquals(45000L, ReceptionWorkOrder.updateContinuousPairNanos(50000L, 30000000L, 1000));
        assertEquals(50000L, ReceptionWorkOrder.updateContinuousPairNanos(50000L, 0L, 1000));
        assertEquals(12, ReceptionWorkOrder.continuousTaskCount(4800, 6));
        assertEquals(5, ReceptionWorkOrder.continuousTaskCount(1200, 6));
        assertEquals(1, ReceptionWorkOrder.continuousTaskCount(1, 6));
        assertEquals(12, ReceptionWorkOrder.continuousTaskCount(50000, 6));
    }
}
