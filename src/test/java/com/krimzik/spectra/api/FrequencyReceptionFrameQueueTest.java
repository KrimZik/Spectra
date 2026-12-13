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

    @Test
    void groupedFramesNotifyOnlyAfterEveryPartFinishes() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);

        AtomicInteger remaining = new AtomicInteger(2);
        AtomicInteger notifications = new AtomicInteger();
        AtomicInteger deliveries = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        CountDownLatch notified = new CountDownLatch(1);

        FrequencyReceptionFrameQueue queue = new FrequencyReceptionFrameQueue(task -> {executor.execute(task);return true;}, failure::set, () -> {notifications.incrementAndGet();notified.countDown();}, 2, 2);

        try {
            FrequencyReceptionFrameQueue.Frame[] frames = new FrequencyReceptionFrameQueue.Frame[2];

            for (int i = 0; i < frames.length; i++) {
                Object key = new Object();

                frames[i] = new FrequencyReceptionFrameQueue.Frame() {
                    @Override
                    public Object receiverKey() {
                        return key;
                    }

                    @Override
                    public boolean latestOnly() {
                        return false;
                    }

                    @Override
                    public long capturedTick() {
                        return 0L;
                    }

                    @Override
                    public double[] compute(BooleanSupplier obsolete) {
                        return new double[]{1.0};
                    }

                    @Override
                    public boolean notifyWhenPublished() {
                        return remaining.decrementAndGet() == 0;
                    }

                    @Override
                    public int deliver(double[] values, int offset, long deadlineNanos) {
                        deliveries.incrementAndGet();
                        return values.length;
                    }
                };
            }

            assertTrue(queue.offerOneShotGroup(frames));
            assertTrue(notified.await(5, TimeUnit.SECONDS));

            assertEquals(1, notifications.get());
            assertEquals(0, deliveries.get());

            queue.process(System.nanoTime() + TimeUnit.SECONDS.toNanos(2));

            assertEquals(2, deliveries.get());
            assertEquals(0, queue.pendingCount());
            assertNull(failure.get());
        } finally {
            queue.shutdown();
            executor.shutdownNow();
        }
    }
    @Test
    void shipWavePartitionsUseAllSixWorkersAndPublishEveryPair() throws Exception {
        int paths = 1024, workers = 6;
        int parts = ReceptionWorkOrder.taskCount(paths, workers, true, true);
        var executor = Executors.newFixedThreadPool(workers);
        var started = new CountDownLatch(workers);
        var release = new CountDownLatch(1);
        var published = new CountDownLatch(1);
        var remaining = new AtomicInteger(parts);
        var deliveries = new AtomicInteger();
        var failure = new AtomicReference<Throwable>();
        var queue = new FrequencyReceptionFrameQueue(task -> {executor.execute(task);return true;}, failure::set, published::countDown, workers, parts);
        var counts = new java.util.concurrent.atomic.AtomicIntegerArray(paths);
        try {
            queue.enableWorkerDiagnostics();
            var frames = new FrequencyReceptionFrameQueue.Frame[parts];
            for (int part = 0; part < parts; part++) {
                int from = (int) ((long) paths * part / parts), to = (int) ((long) paths * (part + 1) / parts);
                frames[part] = new FrequencyReceptionFrameQueue.Frame() {
                    public Object receiverKey() { return this; }
                    public boolean latestOnly() { return false; }
                    public long capturedTick() { return 0L; }
                    public boolean notifyWhenPublished() { return remaining.decrementAndGet() == 0; }
                    public double[] compute(BooleanSupplier obsolete) {
                        started.countDown();
                        try {
                            if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out");
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(exception);
                        }
                        for (int i = from; i < to; i++) counts.incrementAndGet(i);
                        return new double[]{to - from};
                    }
                    public int deliver(double[] values, int offset, long deadlineNanos) {
                        deliveries.addAndGet((int) values[0]);
                        return values.length;
                    }
                };
            }
            assertTrue(queue.offerOneShotGroup(frames));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertTrue(queue.workerDiagnostics().contains("peakComputing=6"));
            assertEquals(0, deliveries.get());
            release.countDown();
            assertTrue(published.await(5, TimeUnit.SECONDS));
            queue.process(Long.MAX_VALUE);
            assertEquals(paths, deliveries.get());
            for (int i = 0; i < paths; i++) assertEquals(1, counts.get(i));
            assertEquals(0, queue.pendingCount());
            assertNull(failure.get());
        } finally {
            release.countDown();
            queue.shutdown();
            executor.shutdownNow();
        }
    }

    @Test
    void workerDiagnosticsMeasureRunnableDepthAndWorkerTime() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(4);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        FrequencyReceptionFrameQueue queue = new FrequencyReceptionFrameQueue(task -> {executor.execute(task);return true;}, failure::set, finished::countDown, 2, 8);

        try {
            queue.enableWorkerDiagnostics();
            for (int i = 0; i < 4; i++) {
                Object key = new Object();
                assertTrue(queue.offer(new FrequencyReceptionFrameQueue.Frame() {
                    public Object receiverKey() { return key; }
                    public boolean latestOnly() { return false; }
                    public long capturedTick() { return 0L; }
                    public double[] compute(BooleanSupplier obsolete) {
                        started.countDown();
                        try {
                            if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out");
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(exception);
                        }
                        return new double[]{1.0};
                    }
                    public int deliver(double[] values, int offset, long deadlineNanos) { return values.length; }
                }));
            }
            assertTrue(started.await(5, TimeUnit.SECONDS));
            String busy = queue.workerDiagnostics();
            assertTrue(busy.contains("peakRunnableDepth="));
            assertTrue(busy.contains("peakComputing=2"), busy);
            assertTrue(busy.contains("currentRunnableDepth=2"), busy);
            release.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
            queue.process(System.nanoTime() + TimeUnit.SECONDS.toNanos(2));
            String summary = queue.workerDiagnostics();
            assertTrue(summary.contains("measuredWorkerThreads=2"), summary);
            assertTrue(summary.contains("currentRunnableDepth=0"), summary);
            assertTrue(summary.contains("peakComputing=2"), summary);
            queue.enableWorkerDiagnostics();
            assertTrue(queue.workerDiagnostics().contains("peakComputing=0"));
            assertEquals(0, queue.pendingCount());
            assertNull(failure.get());
        } finally {
            release.countDown();
            queue.shutdown();
            executor.shutdownNow();
        }
    }

    @Test
    void idleQueueSkipsProcessingButRejectedSubmissionRemainsRetryable() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        var attempts = new AtomicInteger();
        var failure = new AtomicReference<Throwable>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var published = new CountDownLatch(1);
        var deliveries = new AtomicInteger();
        var queue = new FrequencyReceptionFrameQueue(task -> {
            if (attempts.incrementAndGet() == 1) return false;
            executor.execute(task);
            return true;
        }, failure::set, published::countDown, 1, 8);
        try {
            assertFalse(queue.needsProcessing());
            assertTrue(queue.offer(new FrequencyReceptionFrameQueue.Frame() {
                public Object receiverKey() { return this; }
                public boolean latestOnly() { return false; }
                public long capturedTick() { return 0L; }
                public double[] compute(BooleanSupplier obsolete) {
                    started.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out");
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(exception);
                    }
                    return new double[]{42.0};
                }
                public int deliver(double[] values, int offset, long deadlineNanos) {
                    assertArrayEquals(new double[]{42.0}, values);
                    deliveries.incrementAndGet();
                    return values.length;
                }
            }));
            assertTrue(queue.needsProcessing());
            queue.process(Long.MAX_VALUE);
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertFalse(queue.needsProcessing());
            release.countDown();
            assertTrue(published.await(5, TimeUnit.SECONDS));
            assertTrue(queue.needsProcessing());
            queue.process(Long.MAX_VALUE);
            assertEquals(1, deliveries.get());
            assertEquals(0, queue.pendingCount());
            assertFalse(queue.needsProcessing());
            assertNull(failure.get());
        } finally {
            release.countDown();
            queue.shutdown();
            executor.shutdownNow();
        }
    }

}