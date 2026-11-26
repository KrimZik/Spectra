package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyReceptionFrameQueueTest {

    @Test
    void completedFramesNotifyWorkersButDeliverOnServerThread() throws Exception {
        Thread serverThread = Thread.currentThread();

        AtomicReference<Thread> computationThread = new AtomicReference<>();
        AtomicReference<Thread> notificationThread = new AtomicReference<>();
        AtomicReference<Thread> deliveryThread = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        AtomicInteger deliveries = new AtomicInteger();
        CountDownLatch notified = new CountDownLatch(1);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        FrequencyReceptionFrameQueue queue = new FrequencyReceptionFrameQueue(task -> {executor.execute(task);return true;}, failure::set, () -> {notificationThread.set(Thread.currentThread());notified.countDown();}, 1, 8);

        try {
            Object receiverKey = new Object();

            assertTrue(queue.offer(new FrequencyReceptionFrameQueue.Frame() {
                @Override
                public Object receiverKey() {
                    return receiverKey;
                }

                @Override
                public boolean latestOnly() {
                    return false;
                }

                @Override
                public long capturedTick() {
                    return 100L;
                }

                @Override
                public double[] compute(BooleanSupplier obsolete) {
                    computationThread.set(Thread.currentThread());
                    return new double[]{1.5, 2.5};
                }

                @Override
                public int deliver(double[] values, int offset, long deadlineNanos) {
                    deliveryThread.set(Thread.currentThread());

                    assertEquals(0, offset);
                    assertArrayEquals(new double[]{1.5, 2.5}, values);

                    deliveries.incrementAndGet();
                    return values.length;
                }
            }));

            assertTrue(notified.await(5, TimeUnit.SECONDS));

            assertNotSame(serverThread, computationThread.get());
            assertNotSame(serverThread, notificationThread.get());

            assertEquals(0, deliveries.get());
            assertNull(failure.get());

            queue.process(System.nanoTime() + TimeUnit.SECONDS.toNanos(2));

            assertEquals(1, deliveries.get());
            assertSame(serverThread, deliveryThread.get());
            assertEquals(0, queue.pendingCount());
            assertNull(failure.get());
        } finally {
            queue.shutdown();
            executor.shutdownNow();
        }
    }
}