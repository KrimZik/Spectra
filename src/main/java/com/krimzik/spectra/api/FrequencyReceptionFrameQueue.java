package com.krimzik.spectra.api;

import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

final class FrequencyReceptionFrameQueue {
    interface Frame {
        Object receiverKey();
        boolean latestOnly();
        long capturedTick();
        double[] compute(BooleanSupplier obsolete);
        int deliver(double[] values, int offset, long deadlineNanos);
    }

    private static final class State {
        volatile long lifecycle;
        volatile long requested;
        volatile long completed;
    }

    private static final class Work {
        final Frame frame;
        final State state;
        final long lifecycle;
        final long sequence;

        Work(Frame frame, State state) {
            this.frame = frame;
            this.state = state;
            lifecycle = state.lifecycle;
            sequence = frame.latestOnly() ? ++state.requested : 0L;
        }

        boolean invalidated() {
            return state.lifecycle != lifecycle;
        }

        boolean obsolete() {
            return invalidated() || (frame.latestOnly() && sequence < state.completed);
        }
    }

    private record Finished(Work work, double[] values, Throwable failure) {}

    private static final class Delivery {
        final Work work;
        final double[] values;
        int offset;

        Delivery(Work work, double[] values) {
            this.work = work;
            this.values = values;
        }
    }

    private final Thread serverThread;
    private final Predicate<Runnable> submitter;
    private final Consumer<Throwable> failureHandler;
    private final int maxInflight;
    private final int maxPending;
    private final IdentityHashMap<Object, State> states = new IdentityHashMap<>();
    private final ArrayDeque<Work> pendingOneShot = new ArrayDeque<>();
    private final LinkedHashMap<Object, Work> pendingLatest = new LinkedHashMap<>();
    private final ConcurrentLinkedQueue<Finished> finished = new ConcurrentLinkedQueue<>();
    private final ArrayDeque<Delivery> ready = new ArrayDeque<>();
    private int inflight;
    private boolean preferLatest;
    private volatile boolean stopped;

    FrequencyReceptionFrameQueue(Predicate<Runnable> submitter, Consumer<Throwable> failureHandler, int workers, int maxPending) {
        this.serverThread = Thread.currentThread();
        this.submitter = Objects.requireNonNull(submitter);
        this.failureHandler = Objects.requireNonNull(failureHandler);
        if (workers < 1 || maxPending < 1) {
            throw new IllegalArgumentException("Invalid reception queue limits");
        }
        this.maxInflight = Math.min(maxPending, Math.max(128, workers * 512));
        this.maxPending = maxPending;
    }

    boolean offer(Frame frame) {
        checkThread();
        Objects.requireNonNull(frame);
        Object key = Objects.requireNonNull(frame.receiverKey());
        if (stopped) {
            return false;
        }
        boolean replacement = frame.latestOnly() && pendingLatest.containsKey(key);
        if (!replacement && pendingCount() >= maxPending) {
            return false;
        }
        State state = states.computeIfAbsent(key, unused -> new State());
        Work work = new Work(frame, state);
        if (frame.latestOnly()) {
            pendingLatest.put(key, work);
        } else {
            pendingOneShot.addLast(work);
        }
        return true;
    }

    void invalidate(Object receiverKey) {
        checkThread();
        State state = states.remove(receiverKey);
        if (state != null) {
            state.lifecycle++;
        }
        pendingLatest.remove(receiverKey);
        pendingOneShot.removeIf(work -> work.frame.receiverKey() == receiverKey);
    }

    void process(long deadlineNanos) {
        checkThread();
        if (stopped) {
            return;
        }

        Finished result;
        while (System.nanoTime() < deadlineNanos && (result = finished.poll()) != null) {
            inflight--;
            Work work = result.work();
            if (work.invalidated()) {
                continue;
            }
            if (result.failure() != null) {
                failureHandler.accept(result.failure());
                continue;
            }
            if (result.values() != null) {
                if (work.frame.latestOnly() && work.sequence > work.state.completed) {
                    work.state.completed = work.sequence;
                }
                ready.addLast(new Delivery(work, result.values()));
            }
        }

        while (!ready.isEmpty() && System.nanoTime() < deadlineNanos) {
            Delivery current = ready.peekFirst();
            if (current.work.invalidated() || (current.offset == 0 && current.work.obsolete())) {
                ready.removeFirst();
                continue;
            }
            int next = current.work.frame.deliver(current.values, current.offset, deadlineNanos);
            if (next < current.offset || next > current.values.length) {
                throw new IllegalStateException("Invalid reception frame delivery cursor");
            }
            if (next == current.offset && next < current.values.length) {
                break;
            }
            current.offset = next;
            if (next == current.values.length) {
                ready.removeFirst();
            }
        }

        while (inflight < maxInflight && hasPending() && System.nanoTime() < deadlineNanos) {
            Work work = peekPending();
            if (work.invalidated()) {
                pollPending();
                continue;
            }
            if (!submitter.test(() -> execute(work))) {
                break;
            }
            pollPending();
            inflight++;
        }
    }

    private boolean hasPending() {
        return !pendingOneShot.isEmpty() || !pendingLatest.isEmpty();
    }

    private Work peekPending() {
        boolean latest = (preferLatest || pendingOneShot.isEmpty()) && !pendingLatest.isEmpty();
        return latest ? pendingLatest.firstEntry().getValue() : pendingOneShot.peekFirst();
    }

    private void pollPending() {
        boolean latest = (preferLatest || pendingOneShot.isEmpty()) && !pendingLatest.isEmpty();
        if (latest) {
            pendingLatest.pollFirstEntry();
        } else {
            pendingOneShot.removeFirst();
        }
        preferLatest = !latest;
    }

    private void execute(Work work) {
        double[] values = null;
        Throwable failure = null;
        try {
            if (!stopped && !work.obsolete()) {
                values = work.frame.compute(() -> stopped || work.obsolete());
            }
        } catch (Throwable exception) {
            failure = exception;
        } finally {
            if (!stopped) {
                finished.add(new Finished(work, values, failure));
            }
        }
    }

    int pendingCount() {
        checkThread();
        return pendingOneShot.size() + pendingLatest.size() + inflight + ready.size();
    }

    void shutdown() {
        checkThread();
        stopped = true;
        for (State state : states.values()) {
            state.lifecycle++;
        }
        states.clear();
        pendingOneShot.clear();
        pendingLatest.clear();
        ready.clear();
        finished.clear();
    }

    private void checkThread() {
        if (Thread.currentThread() != serverThread) {
            throw new IllegalStateException("Reception frame queue requires the server thread");
        }
    }
}