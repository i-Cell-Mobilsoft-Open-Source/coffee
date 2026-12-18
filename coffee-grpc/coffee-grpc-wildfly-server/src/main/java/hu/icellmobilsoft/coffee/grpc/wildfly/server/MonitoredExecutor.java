/*-
 * #%L
 * Coffee
 * %%
 * Copyright (C) 2020 - 2026 i-Cell Mobilsoft Zrt.
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * #L%
 */
package hu.icellmobilsoft.coffee.grpc.wildfly.server;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import hu.icellmobilsoft.coffee.se.logging.DefaultLogger;
import hu.icellmobilsoft.coffee.se.logging.Logger;

/**
 * Counting wrapper between the gRPC server and its executor. The application-defined managed executor has no native metrics and no queue
 * limit, so this is the only view of the backlog. It never queues, retries or runs tasks itself.
 * <p>
 * Counters are internal executor tasks, not RPCs (grpc-java submits a few tasks per call). {@code pending} is submitted and not yet started as
 * seen by this wrapper: it is not the container queue depth, and a task the container drops without running (for example on shutdown) stays
 * pending. When {@code pending} reaches the threshold a warning is logged, at most once per second.
 *
 * @since 4.0.0
 */
final class MonitoredExecutor implements Executor {

    private static final Logger LOGGER = DefaultLogger.getLogger(MonitoredExecutor.class);
    private static final long WARNING_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(1);

    private final Executor delegate;
    private final int pendingWarningThreshold;
    private final LongSupplier nanoTime;

    private final AtomicLong submitted = new AtomicLong();
    private final AtomicLong pending = new AtomicLong();
    private final AtomicLong running = new AtomicLong();
    private final AtomicLong completed = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong warnings = new AtomicLong();
    private final AtomicLong lastWarningNanos;

    MonitoredExecutor(Executor delegate, int pendingWarningThreshold) {
        this(delegate, pendingWarningThreshold, System::nanoTime);
    }

    MonitoredExecutor(Executor delegate, int pendingWarningThreshold, LongSupplier nanoTime) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.pendingWarningThreshold = pendingWarningThreshold;
        this.nanoTime = nanoTime;
        this.lastWarningNanos = new AtomicLong(nanoTime.getAsLong() - WARNING_INTERVAL_NANOS);
    }

    @Override
    public void execute(Runnable command) {
        Objects.requireNonNull(command, "command");
        long nowPending = pending.incrementAndGet();
        submitted.incrementAndGet();
        try {
            delegate.execute(() -> run(command));
        } catch (RejectedExecutionException e) {
            pending.decrementAndGet();
            submitted.decrementAndGet();
            rejected.incrementAndGet();
            throw e;
        }
        if (nowPending >= pendingWarningThreshold) {
            warn(nowPending);
        }
    }

    private void run(Runnable command) {
        pending.decrementAndGet();
        running.incrementAndGet();
        try {
            command.run();
        } finally {
            running.decrementAndGet();
            completed.incrementAndGet();
        }
    }

    private void warn(long nowPending) {
        long now = nanoTime.getAsLong();
        long last = lastWarningNanos.get();
        if (now - last >= WARNING_INTERVAL_NANOS && lastWarningNanos.compareAndSet(last, now)) {
            warnings.incrementAndGet();
            LOGGER.warn("gRPC server executor backlog: pending tasks [{0}] reached the warning threshold [{1}]; {2}", nowPending,
                    pendingWarningThreshold, statistics());
        }
    }

    /**
     * Returns the one-line summary of the counters.
     *
     * @return one-line summary of the counters
     */
    String statistics() {
        return "submitted=" + submitted.get() + " pending=" + pending.get() + " running=" + running.get() + " completed=" + completed.get()
                + " rejected=" + rejected.get();
    }

    long submitted() {
        return submitted.get();
    }

    long pending() {
        return pending.get();
    }

    long running() {
        return running.get();
    }

    long completed() {
        return completed.get();
    }

    long rejected() {
        return rejected.get();
    }

    long warnings() {
        return warnings.get();
    }
}
