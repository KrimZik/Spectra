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

        default boolean notifyWhenPublished() {
            return true;
        }

        default void failed(Throwable failure) {}
    }

    private static final class State {
        volatile long lifecycle;
        long requested;
        volatile long completed;
        long newestCapturedTick = Long.MIN_VALUE;
        boolean oneShotBusy;
        final ArrayDeque<Work> waitingOneShot = new ArrayDeque<>();
    }

    private static final class Work {
        final Frame frame;
        final Object receiverKey;
        final State state;
        final long lifecycle;
        final long sequence;
        final boolean latestOnly;

        Work(Frame frame, Object receiverKey, State state, boolean latestOnly) {
            this.frame = frame;
            this.receiverKey = receiverKey;
            this.state = state;
            this.lifecycle = state.lifecycle;
            this.latestOnly = latestOnly;
            this.sequence = latestOnly ? ++state.requested : 0L;
        }

        boolean invalidated() {
            return state.lifecycle != lifecycle;
        }

        boolean obsolete() {
            return invalidated() || (latestOnly && sequence < state.completed);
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
    private final Runnable completionSignal;
    private final int workers;
    private final int capacity;
    private final Object pendingLock = new Object();
    private final IdentityHashMap<Object, State> states = new IdentityHashMap<>();
    private final ArrayDeque<Work> pendingOneShot = new ArrayDeque<>();
    private final LinkedHashMap<Object, Work> pendingLatest = new LinkedHashMap<>();
    private final ConcurrentLinkedQueue<Finished> finished = new ConcurrentLinkedQueue<>();
    private final ArrayDeque<Delivery> ready = new ArrayDeque<>();
    private int activeDrainers;
    private int runningComputations;
    private int outstanding;
    private boolean preferLatest;
    private boolean admissionWaiting;
    private boolean profiling;
    private long measuredAtNanos;
    private long idleWithWorkSlotNanos;
    private int idleWithWorkSlots;
    private int peakRunnableDepth, peakComputing;
    private final IdentityHashMap<Thread, Long> workerComputationNanos = new IdentityHashMap<>();

    void enableWorkerDiagnostics() {
        checkThread();
        synchronized (pendingLock) {
            profiling = true;
            measuredAtNanos = System.nanoTime();
            idleWithWorkSlots = Math.min(pendingOneShot.size() + pendingLatest.size(), Math.max(0, workers - runningComputations));
            peakRunnableDepth = pendingOneShot.size() + pendingLatest.size();
            peakComputing = runningComputations;
            idleWithWorkSlotNanos = 0L;
            workerComputationNanos.clear();
        }
    }

    String workerDiagnostics() {
        checkThread();
        synchronized (pendingLock) {
            updateWorkerDiagnostics();
            long min = Long.MAX_VALUE;
            long max = 0L;
            long total = 0L;
            for (long nanos : workerComputationNanos.values()) {
                min = Math.min(min, nanos);
                max = Math.max(max, nanos);
                total += nanos;
            }
            return String.format(java.util.Locale.ROOT, "peakRunnableDepth=%d peakComputing=%d idleWithWorkSlotMs=%.3f measuredWorkerThreads=%d minWorkerComputeMs=%.3f maxWorkerComputeMs=%.3f totalWorkerComputeMs=%.3f currentRunnableDepth=%d currentComputing=%d", peakRunnableDepth, peakComputing, idleWithWorkSlotNanos * 1.0e-6, workerComputationNanos.size(), (min == Long.MAX_VALUE ? 0L : min) * 1.0e-6, max * 1.0e-6, total * 1.0e-6, pendingOneShot.size() + pendingLatest.size(), runningComputations);
        }
    }

    private void updateWorkerDiagnostics() {
        if (!profiling) return;
        long now = System.nanoTime();
        idleWithWorkSlotNanos += (now - measuredAtNanos) * idleWithWorkSlots;
        measuredAtNanos = now;
        int depth = pendingOneShot.size() + pendingLatest.size();
        peakRunnableDepth = Math.max(peakRunnableDepth, depth);
        peakComputing = Math.max(peakComputing, runningComputations);
        idleWithWorkSlots = Math.min(depth, Math.max(0, workers - runningComputations));
    }
    private volatile boolean stopped;

    FrequencyReceptionFrameQueue(Predicate<Runnable> submitter, Consumer<Throwable> failureHandler, Runnable completionSignal, int workers, int capacity) {
        this.serverThread = Thread.currentThread();
        this.submitter = Objects.requireNonNull(submitter);
        this.failureHandler = Objects.requireNonNull(failureHandler);
        this.completionSignal = Objects.requireNonNull(completionSignal);
        if (workers < 1 || capacity < 1) {
            throw new IllegalArgumentException("Invalid reception queue limits");
        }

        this.workers = workers;
        this.capacity = capacity;
    }

    boolean offer(Frame frame) {
        checkThread();
        Objects.requireNonNull(frame);
        Object key = Objects.requireNonNull(frame.receiverKey());
        boolean latest = frame.latestOnly();
        long capturedTick = frame.capturedTick();

        if (stopped) {
            return false;
        }

        State state = states.get(key);
        if (state != null && latest && capturedTick < state.newestCapturedTick) {
            return false;
        }

        synchronized (pendingLock) {
            boolean replacement = latest && pendingLatest.containsKey(key);
            if (!replacement && outstanding >= capacity) {
                return false;
            }

            if (state == null) {
                state = new State();
                states.put(key, state);
            }

            if (latest) {
                state.newestCapturedTick = capturedTick;
            }

            Work work = new Work(frame, key, state, latest);
            if (latest) {
                pendingLatest.put(key, work);
            } else if (state.oneShotBusy) {
                state.waitingOneShot.addLast(work);
            } else {
                state.oneShotBusy = true;
                pendingOneShot.addLast(work);
            }

            if (!replacement) {
                outstanding++;
            }
            updateWorkerDiagnostics();
        }

        startWorkers();
        return true;
    }

    boolean offerOneShotGroup(Frame[] frames) {
        checkThread();
        Objects.requireNonNull(frames);

        if (stopped) {
            return false;
        }

        if (frames.length == 0) {
            return true;
        }

        Object[] keys = new Object[frames.length];

        for (int i = 0; i < frames.length; i++) {
            Frame frame = Objects.requireNonNull(frames[i]);

            if (frame.latestOnly()) {
                throw new IllegalArgumentException("Grouped frames must be one-shot");
            }

            Object key = Objects.requireNonNull(frame.receiverKey());

            if (states.containsKey(key)) {
                throw new IllegalArgumentException("Frame key is already registered");
            }

            for (int j = 0; j < i; j++) {
                if (keys[j] == key) {
                    throw new IllegalArgumentException("Duplicate frame key");
                }
            }

            keys[i] = key;
        }

        synchronized (pendingLock) {
            if (frames.length > capacity - outstanding) {
                return false;
            }

            for (int i = 0; i < frames.length; i++) {
                State state = new State();
                state.oneShotBusy = true;

                states.put(keys[i], state);
                pendingOneShot.addLast(new Work(frames[i], keys[i], state, false));
            }

            outstanding += frames.length;
            updateWorkerDiagnostics();
        }

        startWorkers();
        return true;
    }

    void invalidate(Object receiverKey) {
        checkThread();
        State state = states.remove(receiverKey);

        if (state != null) {
            state.lifecycle++;
        }

        synchronized (pendingLock) {
            if (state != null) {
                outstanding -= state.waitingOneShot.size();
                state.waitingOneShot.clear();
                state.oneShotBusy = false;
            }

            if (pendingLatest.remove(receiverKey) != null) {
                outstanding--;
            }

            for (var iterator = pendingOneShot.iterator(); iterator.hasNext();) {
                if (iterator.next().receiverKey == receiverKey) {
                    iterator.remove();
                    outstanding--;
                }
            }
            updateWorkerDiagnostics();
        }

        for (var iterator = ready.iterator(); iterator.hasNext();) {
            if (iterator.next().work.receiverKey == receiverKey) {
                iterator.remove();
                decrementOutstanding();
            }
        }
    }

    void process(long deadlineNanos) {
        checkThread();

        if (stopped) {
            return;
        }

        Finished result;
        while (System.nanoTime() < deadlineNanos && (result = finished.poll()) != null) {
            Work work = result.work();

            if (work.obsolete()) {
                settle(work);
            } else if (result.failure() != null || result.values() == null) {
                Throwable failure = result.failure() != null ? result.failure() : new IllegalStateException("Reception frame returned no results");

                try {
                    work.frame.failed(failure);
                } catch (Throwable callbackFailure) {
                    failureHandler.accept(callbackFailure);
                } finally {
                    settle(work);
                }

                if (result.failure() != null) {
                    failureHandler.accept(result.failure());
                }
            } else {
                if (work.latestOnly && work.sequence > work.state.completed) {
                    work.state.completed = work.sequence;
                }
                ready.addLast(new Delivery(work, result.values()));
            }
        }

        while (!ready.isEmpty() && System.nanoTime() < deadlineNanos) {
            Delivery current = ready.removeFirst();
            if (current.work.obsolete()) {
                settle(current.work);
                continue;
            }

            int next;
            try {
                next = current.work.frame.deliver(current.values, current.offset, deadlineNanos);
                if (next < current.offset || next > current.values.length) {
                    throw new IllegalStateException("Invalid reception frame delivery cursor");
                }
            } catch (Throwable exception) {
                settle(current.work);
                failureHandler.accept(exception);
                continue;
            }

            if (current.work.obsolete() || next == current.values.length) {
                settle(current.work);
                continue;
            }

            boolean progressed = next > current.offset;
            current.offset = next;
            ready.addFirst(current);

            if (!progressed || System.nanoTime() >= deadlineNanos) {
                break;
            }
        }

        startWorkers();
    }

    boolean needsProcessing() {
        checkThread();
        if (hasPublishedWork()) return true;
        synchronized (pendingLock) {
            int available = pendingOneShot.size() + pendingLatest.size();
            return !stopped && available > 0 && activeDrainers < workers && activeDrainers < runningComputations + available;
        }
    }

    boolean hasPublishedWork() {
        checkThread();
        return !finished.isEmpty() || !ready.isEmpty();
    }

    boolean canAdmitGroup() {
        checkThread();
        synchronized (pendingLock) {
            if (stopped) return false;
            boolean available = admissionAvailable();
            admissionWaiting = !available;
            return available;
        }
    }

    private boolean admissionAvailable() {
        int queued = pendingOneShot.size() + pendingLatest.size();
        return runningComputations + queued <= workers;
    }

    int pendingCount() {
        checkThread();
        synchronized (pendingLock) {
            return outstanding;
        }
    }

    void shutdown() {
        checkThread();
        stopped = true;

        for (State state : states.values()) {
            state.lifecycle++;
        }

        states.clear();

        synchronized (pendingLock) {
            pendingOneShot.clear();
            pendingLatest.clear();
            outstanding = 0;
            updateWorkerDiagnostics();
        }

        ready.clear();
        finished.clear();
    }

    private void startWorkers() {
        synchronized (pendingLock) {
            if (stopped) {
                return;
            }

            int available = pendingOneShot.size() + pendingLatest.size();
            while (available > 0 && activeDrainers < workers && activeDrainers < runningComputations + available) {
                activeDrainers++;
                boolean scheduled;

                try {
                    scheduled = submitter.test(this::drain);
                } catch (RuntimeException exception) {
                    activeDrainers--;
                    throw exception;
                }

                if (!scheduled) {
                    activeDrainers--;
                    break;
                }

                available = pendingOneShot.size() + pendingLatest.size();
            }
        }
    }

    private void drain() {
        if (Thread.currentThread() == serverThread) {
            throw new IllegalStateException("Reception frame computation requires a worker thread");
        }

        while (true) {
            Work work;

            synchronized (pendingLock) {
                if (stopped || (pendingOneShot.isEmpty() && pendingLatest.isEmpty())) {
                    activeDrainers--;
                    return;
                }

                boolean latest = (preferLatest || pendingOneShot.isEmpty()) && !pendingLatest.isEmpty();
                work = latest ? pendingLatest.pollFirstEntry().getValue() : pendingOneShot.removeFirst();

                preferLatest = !latest;
                runningComputations++;
                updateWorkerDiagnostics();
            }

            long computationStarted = profiling ? System.nanoTime() : 0L;
            double[] values = null;
            Throwable failure = null;

            try {
                if (!stopped && !work.obsolete()) {
                    values = work.frame.compute(() -> stopped || work.obsolete());
                }
            } catch (Throwable exception) {
                failure = exception;
            } finally {
                boolean published = false;
                boolean admissionReady = false;

                synchronized (pendingLock) {
                    if (!stopped) {
                        finished.add(new Finished(work, values, failure));
                        published = true;
                    }

                    runningComputations--;
                    if (published && admissionWaiting && admissionAvailable()) {
                        admissionWaiting = false;
                        admissionReady = true;
                    }
                    if (profiling) {
                        workerComputationNanos.merge(Thread.currentThread(), System.nanoTime() - computationStarted, Long::sum);
                    }
                    updateWorkerDiagnostics();
                }

                if (published) {
                    try {
                        if (work.frame.notifyWhenPublished() || admissionReady) {
                            completionSignal.run();
                        }
                    } catch (RuntimeException exception) {
                        failureHandler.accept(exception);
                    }
                }
            }
        }
    }

    private void decrementOutstanding() {
        synchronized (pendingLock) {
            if (!stopped) {
                outstanding--;
            }
        }
    }

    private void settle(Work work) {
        synchronized (pendingLock) {
            if (stopped) {
                return;
            }

            outstanding--;

            if (!work.latestOnly && !work.invalidated()) {
                State state = work.state;
                Work next = state.waitingOneShot.pollFirst();

                if (next == null) {
                    state.oneShotBusy = false;

                    if (state.requested == 0L) {
                        states.remove(work.receiverKey);
                    }
                } else {
                    pendingOneShot.addLast(next);
                    updateWorkerDiagnostics();
                }
            }
        }
    }

    private void checkThread() {
        if (Thread.currentThread() != serverThread) {
            throw new IllegalStateException("Reception frame queue requires the server thread");
        }
    }
}