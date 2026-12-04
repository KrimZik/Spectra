package com.krimzik.spectra.api;

import java.util.function.IntSupplier;
import java.util.function.LongConsumer;

final class FrequencyReceptionPump {
    private static final long DISPATCH_SLICE_NS = 2_500_000L;
    private static final long MIN_DELIVERY_RESERVE_NS = 100_000L;
    private static final long MAX_DELIVERY_RESERVE_NS = 1_000_000L;
    private static final long INITIAL_DELIVERY_ESTIMATE_NS = 2_500L;
    private static final long MAX_DELIVERY_ESTIMATE_NS = 100_000L;

    private final LongConsumer collect;
    private final LongConsumer dispatch;
    private final LongConsumer synchronous;
    private final IntSupplier inFlight;
    private final IntSupplier queued;
    private long deliveryEstimate = INITIAL_DELIVERY_ESTIMATE_NS;

    FrequencyReceptionPump(LongConsumer collect, LongConsumer dispatch, LongConsumer synchronous, IntSupplier inFlight, IntSupplier queued) {
        this.collect = collect;
        this.dispatch = dispatch;
        this.synchronous = synchronous;
        this.inFlight = inFlight;
        this.queued = queued;
    }

    void recordDelivery(long elapsed, long delivered) {
        if (elapsed < 0L || delivered <= 0L) return;
        long sample = Math.max(1L, Math.min(MAX_DELIVERY_ESTIMATE_NS, elapsed / delivered));
        deliveryEstimate = (deliveryEstimate * 7L + sample) / 8L;
    }

    long deliveryEstimateNanos() {
        return deliveryEstimate;
    }

    private long reserve(long receivers) {
        if (receivers <= 0) return 0L;
        return Math.max(MIN_DELIVERY_RESERVE_NS, Math.min(MAX_DELIVERY_RESERVE_NS, deliveryEstimate * Math.min(receivers, 10_000L)));
    }

    boolean process(long started, long deadline, boolean asynchronous) {
        collect.accept(deadline);
        long captureDeadline = asynchronous ? deadline - reserve((long) inFlight.getAsInt() + queued.getAsInt()) : deadline;
        dispatch.accept(Math.min(captureDeadline, started + DISPATCH_SLICE_NS));
        collect.accept(deadline);
        synchronous.accept(deadline);
        dispatch.accept(asynchronous ? deadline - reserve(inFlight.getAsInt()) : deadline);
        int before = queued.getAsInt();
        collect.accept(deadline);
        return queued.getAsInt() > before;
    }
}