package com.krimzik.spectra.api;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.DoublePredicate;
import java.util.function.IntConsumer;

public final class ReceptionPairParallelism {
    private static final ThreadLocal<WorkerContext> WORKERS = new ThreadLocal<>();
    private static final int MAX_HELPERS = 3;
    private static final long ADMISSION_MICROS = 250L;

    public interface FrequencyMatch extends DoublePredicate {
        boolean parallelTest(double frequency);
    }

    public record Result(int partitions, int helpers, long helperNanos, long helperCpuNanos) {}

    private ReceptionPairParallelism() {}

    static final class WorkerContext {
        final ThreadPoolExecutor executor;
        final AtomicBoolean assisting = new AtomicBoolean();

        WorkerContext(ThreadPoolExecutor executor) { this.executor = Objects.requireNonNull(executor); }
    }

    static void bind(WorkerContext context) { WORKERS.set(Objects.requireNonNull(context)); }

    static void unbind() { WORKERS.remove(); }

    public static int available() {
        var context = WORKERS.get();
        return context == null || context.assisting.get() ? 0 : available(context.executor);
    }

    private static int available(ThreadPoolExecutor executor) {
        return executor.isShutdown() || !executor.getQueue().isEmpty() ? 0 : Math.min(MAX_HELPERS, Math.max(0, executor.getCorePoolSize() - executor.getActiveCount()));
    }

    public static Result run(int partitions, int maximumHelpers, boolean profile, IntConsumer operation) {
        var context = WORKERS.get();
        if (context == null || !context.assisting.compareAndSet(false, true)) return null;
        try {
            return run(context.executor, partitions, maximumHelpers, profile, operation);
        } finally {
            context.assisting.set(false);
        }
    }

    private static Result run(ThreadPoolExecutor executor, int partitions, int maximumHelpers, boolean profile, IntConsumer operation) {
        int helpers = Math.min(Math.min(available(executor), maximumHelpers), partitions - 1);
        if (helpers <= 0) return null;
        var work = new Work(partitions, profile, operation);
        int submitted = 0;
        for (int i = 0; i < helpers; i++) {
            try {
                executor.execute(work::assist);
                submitted++;
            } catch (RejectedExecutionException ignored) {
                break;
            }
        }
        if (submitted == 0) return null;
        boolean interrupted = false;
        try {
            try {
                work.admitted.await(ADMISSION_MICROS, TimeUnit.MICROSECONDS);
            } catch (InterruptedException exception) {
                interrupted = true;
            }
            if (work.admission.compareAndSet(0, -1)) return null;
            work.drain(false);
            while (true) {
                try {
                    work.finished.await();
                    break;
                } catch (InterruptedException exception) {
                    interrupted = true;
                }
            }
            var failure = work.failure.get();
            if (failure instanceof RuntimeException exception) throw exception;
            if (failure instanceof Error exception) throw exception;
            if (failure != null) throw new IllegalStateException("Reception partition failed", failure);
            return new Result(partitions, work.usedHelpers.get(), work.helperNanos.sum(), profile && work.cpuBean != null ? work.helperCpuNanos.sum() : -1L);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static final class Work {
        private final int partitions;
        private final IntConsumer operation;
        private final AtomicInteger admission = new AtomicInteger(), next = new AtomicInteger(), usedHelpers = new AtomicInteger();
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final CountDownLatch admitted = new CountDownLatch(1), finished;
        private final LongAdder helperNanos = new LongAdder(), helperCpuNanos = new LongAdder();
        private final ThreadMXBean cpuBean;

        Work(int partitions, boolean profile, IntConsumer operation) {
            this.partitions = partitions;
            this.operation = Objects.requireNonNull(operation);
            finished = new CountDownLatch(partitions);
            ThreadMXBean bean = profile ? ManagementFactory.getThreadMXBean() : null;
            cpuBean = bean != null && bean.isCurrentThreadCpuTimeSupported() && bean.isThreadCpuTimeEnabled() ? bean : null;
        }

        void assist() {
            if (admission.compareAndSet(0, 1)) admitted.countDown();
            else if (admission.get() != 1) return;
            drain(true);
        }

        void drain(boolean helper) {
            boolean counted = false;
            for (int index; (index = next.getAndIncrement()) < partitions;) {
                if (helper && !counted) {
                    usedHelpers.incrementAndGet();
                    counted = true;
                }
                long started = helper ? System.nanoTime() : 0L;
                long cpuStarted = helper && cpuBean != null ? cpuBean.getCurrentThreadCpuTime() : -1L;
                try {
                    if (failure.get() == null) operation.accept(index);
                } catch (Throwable exception) {
                    failure.compareAndSet(null, exception);
                } finally {
                    if (helper) {
                        helperNanos.add(System.nanoTime() - started);
                        if (cpuStarted >= 0L) {
                            long finishedCpu = cpuBean.getCurrentThreadCpuTime();
                            if (finishedCpu >= cpuStarted) helperCpuNanos.add(finishedCpu - cpuStarted);
                        }
                    }
                    finished.countDown();
                }
            }
        }
    }
}
