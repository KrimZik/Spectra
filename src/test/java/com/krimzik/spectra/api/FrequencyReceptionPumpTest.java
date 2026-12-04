package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyReceptionPumpTest {
    @Test
    void collectsBeforeCaptureAndAfterLastDispatch() {
        List<String> events = new ArrayList<>();
        var pump = new FrequencyReceptionPump(deadline -> events.add("collect:" + deadline), deadline -> events.add("dispatch:" + deadline), deadline -> events.add("sync:" + deadline), () -> 200, () -> 0);

        assertFalse(pump.process(1_000_000L, 4_500_000L, true));
        assertEquals(List.of("collect:4500000", "dispatch:3500000", "collect:4500000", "sync:4500000", "dispatch:4000000", "collect:4500000"), events);
    }

    @Test
    void leavesDeliveryReserveOnlyForAsynchronousCaptures() {
        List<Long> captures = new ArrayList<>();
        var pump = new FrequencyReceptionPump(deadline -> {}, captures::add, deadline -> {}, () -> 200, () -> 0);
        pump.process(1_000_000L, 2_000_000L, true);
        assertEquals(List.of(1_500_000L, 1_500_000L), captures);
        captures.clear();
        pump.process(1_000_000L, 2_000_000L, false);
        assertEquals(List.of(2_000_000L, 2_000_000L), captures);
    }

    @Test
    void idleWorkersDoNotReserveTailCaptureTime() {
        List<Long> captures = new ArrayList<>();
        var pump = new FrequencyReceptionPump(deadline -> {}, captures::add, deadline -> {}, () -> 0, () -> 200);
        pump.process(1_000_000L, 2_000_000L, true);
        assertEquals(List.of(1_500_000L, 2_000_000L), captures);
    }

    @Test
    void reserveAdaptsToMeasuredDeliveryCostAndRemainsBounded() {
        List<Long> captures = new ArrayList<>();
        var pump = new FrequencyReceptionPump(deadline -> {}, captures::add, deadline -> {}, () -> 256, () -> 0);
        pump.process(0L, 3_500_000L, true);
        assertEquals(2_860_000L, captures.getLast().longValue());
        for (int i = 0; i < 64; i++) pump.recordDelivery(256_000L, 256L);
        captures.clear();
        pump.process(0L, 3_500_000L, true);
        assertTrue(captures.getLast() > 3_200_000L);
        for (int i = 0; i < 64; i++) pump.recordDelivery(100_000_000L, 256L);
        captures.clear();
        pump.process(0L, 3_500_000L, true);
        assertEquals(2_500_000L, captures.getLast().longValue());
    }

    @Test
    void tailDeliveryRequestsContinuationOnlyWhenItAddsWork() {
        AtomicInteger collections = new AtomicInteger();
        AtomicInteger queued = new AtomicInteger();
        var pump = new FrequencyReceptionPump(deadline -> {
            if (collections.incrementAndGet() == 3) queued.incrementAndGet();
        }, deadline -> {}, deadline -> {}, () -> 200, queued::get);
        assertTrue(pump.process(0L, 3_500_000L, true));
        assertFalse(pump.process(0L, 3_500_000L, true));
    }

    @Test
    void framePublishedDuringTailDispatchIsDeliveredWithoutAnotherTick() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        var published = new CountDownLatch(1);
        var failure = new AtomicReference<Throwable>();
        var queue = new FrequencyReceptionFrameQueue(task -> { executor.execute(task); return true; }, failure::set, published::countDown, 1, 8);
        var dispatches = new AtomicInteger();
        var deliveries = new AtomicInteger();
        var ready = new AtomicReference<double[]>();
        var server = Thread.currentThread();
        var pump = new FrequencyReceptionPump(deadline -> {
            queue.process(deadline);
            var values = ready.getAndSet(null);
            if (values != null) {
                assertSame(server, Thread.currentThread());
                assertArrayEquals(new double[]{42.0}, values);
                deliveries.incrementAndGet();
            }
        }, deadline -> {
            if (dispatches.incrementAndGet() != 2) return;
            assertTrue(queue.offer(new FrequencyReceptionFrameQueue.Frame() {
                public Object receiverKey() { return this; }
                public boolean latestOnly() { return false; }
                public long capturedTick() { return 0L; }
                public double[] compute(BooleanSupplier obsolete) { return new double[]{42.0}; }
                public int deliver(double[] values, int offset, long deadlineNanos) {
                    ready.set(values);
                    return values.length;
                }
            }));
            try {
                assertTrue(published.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError(exception);
            }
            assertTrue(queue.hasPublishedWork());
        }, deadline -> {}, () -> 200, () -> 0);
        try {
            assertFalse(pump.process(System.nanoTime(), Long.MAX_VALUE, true));
            assertEquals(1, deliveries.get());
            assertEquals(0, queue.pendingCount());
            assertFalse(queue.hasPublishedWork());
            assertNull(failure.get());
        } finally {
            queue.shutdown();
            executor.shutdownNow();
        }
    }
}