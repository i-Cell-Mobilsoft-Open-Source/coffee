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
package hu.icellmobilsoft.coffee.grpc.wildfly.client.extension;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import jakarta.inject.Inject;

import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import hu.icellmobilsoft.coffee.grpc.wildfly.client.TestSupport;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.config.GrpcClientConfig;
import io.grpc.ManagedChannel;

/**
 * Channel cache lifecycle: single published channel per key, no poisoned cache, bounded close, no channel after close. Channels are lazy, so no
 * server is needed.
 */
@EnableWeld
class ManagedChannelProducerTest {

    @WeldSetup
    WeldInitiator weld = WeldInitiator.of(TestSupport.weld(false));

    @Inject
    ManagedChannelProducer producer;

    @AfterEach
    void tearDown() {
        ClientTestConfigSource.clear();
    }

    private static void plain(String key) {
        ClientTestConfigSource.set("coffee.grpc.client." + key + "." + GrpcClientConfig.PLAIN_TEXT, "true");
    }

    @Test
    @DisplayName("one channel per key, different keys get different channels")
    void identity() {
        plain("a");
        plain("b");
        Assertions.assertSame(producer.channel("a"), producer.channel("a"));
        Assertions.assertNotSame(producer.channel("a"), producer.channel("b"));
    }

    @Test
    @DisplayName("concurrent first creation publishes exactly one channel")
    void concurrentFirstCreation() throws Exception {
        plain("race");
        int threads = 16;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<ManagedChannel>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return producer.channel("race");
                }));
            }
            ManagedChannel first = futures.get(0).get(10, TimeUnit.SECONDS);
            for (Future<ManagedChannel> future : futures) {
                Assertions.assertSame(first, future.get(10, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("failed creation leaves no channel behind and the retry succeeds (invalid value, unusable trust file, no TLS to plain text downgrade)")
    void failedCreationIsNotCached(@TempDir Path dir) throws Exception {
        String key = "retry";
        ClientTestConfigSource.set("coffee.grpc.client.retry.port", "0");
        Assertions.assertThrows(IllegalStateException.class, () -> producer.channel(key));
        Path garbage = Files.writeString(dir.resolve("trust.pem"), "not a certificate");
        ClientTestConfigSource.set("coffee.grpc.client.retry.port", "9");
        ClientTestConfigSource.set("coffee.grpc.client.retry." + GrpcClientConfig.PLAIN_TEXT, "false");
        ClientTestConfigSource.set("coffee.grpc.client.retry." + GrpcClientConfig.TLS_TRUST_CERT, garbage.toString());
        Assertions.assertThrows(IllegalStateException.class, () -> producer.channel(key), "unusable trust file must not downgrade to plain text");
        ClientTestConfigSource.set("coffee.grpc.client.retry." + GrpcClientConfig.TLS_TRUST_CERT, Path.of("src/test/resources/tls/server.crt").toString());
        ManagedChannel channel = producer.channel(key);
        Assertions.assertFalse(channel.isShutdown());
        Assertions.assertSame(channel, producer.channel(key));
    }

    @Test
    @DisplayName("close shuts down every owned channel, is repeatable and no channel is created afterwards")
    void closeIsFinalAndRepeatable() {
        plain("a");
        plain("b");
        ManagedChannel a = producer.channel("a");
        ManagedChannel b = producer.channel("b");
        a.getState(true);
        awaitClientThreads(true);
        producer.close();
        Assertions.assertTrue(a.isTerminated() && b.isTerminated());
        Assertions.assertFalse(Thread.currentThread().isInterrupted(), "a clean close must not leave the interrupt flag set");
        awaitClientThreads(false);
        producer.close();
        IllegalStateException e = Assertions.assertThrows(IllegalStateException.class, () -> producer.channel("a"));
        Assertions.assertTrue(e.getMessage().contains("closed"));
    }

    /** Waits until at least one (or no) {@code coffee-grpc-client} event loop thread is alive. */
    private static void awaitClientThreads(boolean alive) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (clientThreadAlive() != alive && System.nanoTime() < end) {
            Thread.onSpinWait();
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        Assertions.assertEquals(alive, clientThreadAlive(), alive ? "the event loop thread never started" : "the event loop threads leak after close");
    }

    private static boolean clientThreadAlive() {
        return Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.isAlive() && t.getName().startsWith("coffee-grpc-client"));
    }

    @Test
    @DisplayName("close called on an interrupted thread still shuts everything down and keeps the interrupt flag set")
    void closeWhenInterruptedPreservesInterrupt() throws Exception {
        plain("a");
        ManagedChannel channel = producer.channel("a");
        channel.getState(true);
        awaitClientThreads(true);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            boolean interruptedAfter = pool.submit(() -> {
                Thread.currentThread().interrupt();
                producer.close();
                return Thread.currentThread().isInterrupted();
            }).get(30, TimeUnit.SECONDS);
            Assertions.assertTrue(interruptedAfter, "the interrupt flag must be restored");
        } finally {
            pool.shutdownNow();
        }
        Assertions.assertTrue(channel.isShutdown(), "the channel is shut down even if the wait was interrupted");
        awaitClientThreads(false);
        Assertions.assertThrows(IllegalStateException.class, () -> producer.channel("a"));
    }

    @Test
    @DisplayName("close racing creation: every channel that was handed out is shut down, the rest of the callers are refused")
    void closeRacingCreation() throws Exception {
        int threads = 8;
        for (int i = 0; i < 64; i++) {
            plain("k" + i);
        }
        List<ManagedChannel> handedOut = Collections.synchronizedList(new ArrayList<>());
        CyclicBarrier barrier = new CyclicBarrier(threads + 1);
        ExecutorService pool = Executors.newFixedThreadPool(threads + 1);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int offset = t;
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    for (int i = 0; i < 64; i++) {
                        try {
                            handedOut.add(producer.channel("k" + ((i + offset) % 64)));
                        } catch (IllegalStateException refused) {
                            Assertions.assertTrue(refused.getMessage().contains("closed"));
                        }
                    }
                    return null;
                }));
            }
            futures.add(pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                producer.close();
                return null;
            }));
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        Assertions.assertTrue(handedOut.stream().allMatch(ManagedChannel::isShutdown), "a channel escaped the shutdown");
        Assertions.assertThrows(IllegalStateException.class, () -> producer.channel("k0"));
    }
}
