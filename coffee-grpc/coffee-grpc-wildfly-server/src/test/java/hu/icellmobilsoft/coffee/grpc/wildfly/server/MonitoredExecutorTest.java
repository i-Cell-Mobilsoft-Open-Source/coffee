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

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Counter semantics of {@link MonitoredExecutor} under concurrency, rejection, failing tasks and the warning rate limit.
 *
 * @since 4.0.0
 */
@Timeout(60)
class MonitoredExecutorTest {

    @Test
    @DisplayName("8 threads x 20000 concurrent submissions to a 4-thread pool: submitted = completed, pending 0, running 0")
    void concurrentSubmissions() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        ExecutorService submitters = Executors.newFixedThreadPool(8);
        try {
            MonitoredExecutor executor = new MonitoredExecutor(pool, Integer.MAX_VALUE);
            CountDownLatch done = new CountDownLatch(8 * 20000);
            for (int s = 0; s < 8; s++) {
                submitters.execute(() -> {
                    for (int i = 0; i < 20000; i++) {
                        executor.execute(done::countDown);
                    }
                });
            }
            Assertions.assertTrue(done.await(30, TimeUnit.SECONDS));
            pool.shutdown();
            Assertions.assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
            Assertions.assertEquals(160000, executor.submitted());
            Assertions.assertEquals(160000, executor.completed());
            Assertions.assertEquals(0, executor.pending());
            Assertions.assertEquals(0, executor.running());
            Assertions.assertEquals(0, executor.rejected());
        } finally {
            submitters.shutdownNow();
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("pending and running while blocked, recovery to 0 after release")
    void pendingWhileBlocked() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            MonitoredExecutor executor = new MonitoredExecutor(pool, Integer.MAX_VALUE);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch started = new CountDownLatch(2);
            for (int i = 0; i < 10; i++) {
                executor.execute(() -> {
                    started.countDown();
                    await(release);
                });
            }
            Assertions.assertTrue(started.await(10, TimeUnit.SECONDS));
            Assertions.assertEquals(2, executor.running());
            Assertions.assertEquals(8, executor.pending());
            release.countDown();
            pool.shutdown();
            Assertions.assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
            Assertions.assertEquals(0, executor.pending());
            Assertions.assertEquals(0, executor.running());
            Assertions.assertEquals(10, executor.completed());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("rejection by the delegate rolls back submitted and pending, counts rejected and rethrows")
    void rejectionRollback() throws Exception {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(2));
        try {
            MonitoredExecutor executor = new MonitoredExecutor(pool, Integer.MAX_VALUE);
            CountDownLatch release = new CountDownLatch(1);
            int rejectedCalls = 0;
            for (int i = 0; i < 10; i++) {
                try {
                    executor.execute(() -> await(release));
                } catch (RejectedExecutionException e) {
                    rejectedCalls++;
                }
            }
            Assertions.assertEquals(7, rejectedCalls);
            Assertions.assertEquals(7, executor.rejected());
            Assertions.assertEquals(3, executor.submitted());
            Assertions.assertTrue(executor.pending() >= 2 && executor.pending() <= 3, executor.statistics());
            release.countDown();
            pool.shutdown();
            Assertions.assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
            Assertions.assertEquals(0, executor.pending());
            Assertions.assertEquals(3, executor.completed());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("warning at the threshold, at most once per second")
    void warningRateLimit() {
        AtomicLong clock = new AtomicLong(0);
        CountDownLatch never = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            MonitoredExecutor executor = new MonitoredExecutor(pool, 5, clock::get);
            for (int i = 0; i < 100; i++) {
                executor.execute(() -> await(never));
            }
            Assertions.assertEquals(1, executor.warnings());
            clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(999));
            executor.execute(() -> await(never));
            Assertions.assertEquals(1, executor.warnings());
            clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));
            executor.execute(() -> await(never));
            Assertions.assertEquals(2, executor.warnings());
        } finally {
            never.countDown();
            pool.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
