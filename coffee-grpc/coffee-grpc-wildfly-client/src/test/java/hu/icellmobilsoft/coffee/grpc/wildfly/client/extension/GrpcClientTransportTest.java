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

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.inject.Inject;

import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import hu.icellmobilsoft.coffee.grpc.wildfly.client.TestSupport;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.TestSupport.EchoGrpc;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.TestSupport.EchoGrpc.EchoBlockingStub;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.config.GrpcClientConfig;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.interceptor.RecordingInterceptors;
import io.grpc.Context;
import io.grpc.Deadline;
import io.grpc.Grpc;
import io.grpc.ManagedChannel;
import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.TlsServerCredentials;

/**
 * TLS, plain text and deadline behaviour of the channels over a real Netty transport.
 */
@EnableWeld
class GrpcClientTransportTest {

    private static final File CERT = new File("src/test/resources/tls/server.crt");
    private static final File KEY = new File("src/test/resources/tls/server.key");
    private static final String OTHER_CERT = "src/test/resources/tls/other.crt";

    @WeldSetup
    WeldInitiator weld = WeldInitiator.of(TestSupport.weld(false, RecordingInterceptors.Inner.class));

    @Inject
    ManagedChannelProducer producer;

    /** Deadline the server derived from the grpc-timeout header of the last call: what was really sent. */
    private final AtomicReference<Deadline> wireDeadline = new AtomicReference<>();
    private Server plain;
    private Server tls;
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch slowStarted = new CountDownLatch(1);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

    @BeforeEach
    void startServers() throws IOException {
        ServerServiceDefinition service = TestSupport.echoService(request -> {
            wireDeadline.set(Context.current().getDeadline());
            if (request.equals("hang")) {
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            } else if (request.equals("slow")) {
                slowStarted.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return "echo:" + request;
        });
        plain = Grpc.newServerBuilderForPort(0, InsecureServerCredentials.create()).addService(service).build().start();
        tls = Grpc.newServerBuilderForPort(0, TlsServerCredentials.create(CERT, KEY)).addService(service).build().start();
        RecordingInterceptors.reset();
    }

    @AfterEach
    void stopServers() {
        release.countDown();
        scheduler.shutdownNow();
        plain.shutdownNow();
        tls.shutdownNow();
        ClientTestConfigSource.clear();
    }

    private static void set(String key, String name, String value) {
        ClientTestConfigSource.set(String.join(".", GrpcClientConfig.GRPC_CLIENT_PREFIX, key, name), value);
    }

    private EchoBlockingStub stub(String key, Server server, String... nameValues) {
        set(key, GrpcClientConfig.HOST, "127.0.0.1");
        set(key, GrpcClientConfig.PORT, String.valueOf(server.getPort()));
        for (int i = 0; i < nameValues.length; i += 2) {
            set(key, nameValues[i], nameValues[i + 1]);
        }
        return EchoGrpc.newBlockingStub(producer.channel(key));
    }

    private static Status.Code failure(Runnable call) {
        return Assertions.assertThrows(StatusRuntimeException.class, call::run).getStatus().getCode();
    }

    @Test
    @DisplayName("explicit plain-text=true talks to a plain text server")
    void explicitPlainText() {
        Assertions.assertEquals("echo:x", stub("p", plain, GrpcClientConfig.PLAIN_TEXT, "true").say("x"));
    }

    @Test
    @DisplayName("TLS with an explicit trusted certificate works, the authority override is the host name checked against the certificate")
    void trustedTls() {
        Assertions.assertEquals("echo:x", stub("t", tls, GrpcClientConfig.PLAIN_TEXT, "false", GrpcClientConfig.TLS_TRUST_CERT, CERT.getPath(), GrpcClientConfig.AUTHORITY, "localhost").say("x"));
    }

    @Test
    @DisplayName("a certificate that is not trusted, the system trust store for a self signed server and a wrong authority are all rejected")
    void tlsRejections() {
        Assertions.assertEquals(Status.Code.UNAVAILABLE,
                failure(() -> stub("untrusted", tls, GrpcClientConfig.PLAIN_TEXT, "false", GrpcClientConfig.TLS_TRUST_CERT, OTHER_CERT, GrpcClientConfig.AUTHORITY, "localhost").say("x")));
        Assertions.assertEquals(Status.Code.UNAVAILABLE, failure(() -> stub("system", tls, GrpcClientConfig.PLAIN_TEXT, "false", GrpcClientConfig.AUTHORITY, "localhost").say("x")),
                "plain-text=false without a trusted certificate uses the system trust store, not trusting a self signed certificate");
        Assertions.assertEquals(Status.Code.UNAVAILABLE,
                failure(() -> stub("host", tls, GrpcClientConfig.PLAIN_TEXT, "false", GrpcClientConfig.TLS_TRUST_CERT, CERT.getPath(), GrpcClientConfig.AUTHORITY, "wrong.example").say("x")));
    }

    @Test
    @DisplayName("no downgrade: a TLS (plain-text=false) client does not talk to a plain text server and plain text does not talk to a TLS server")
    void noDowngrade() {
        Assertions.assertEquals(Status.Code.UNAVAILABLE,
                failure(() -> stub("tlsToPlain", plain, GrpcClientConfig.PLAIN_TEXT, "false", GrpcClientConfig.TLS_TRUST_CERT, CERT.getPath(), GrpcClientConfig.AUTHORITY, "localhost").say("x")));
        Assertions.assertEquals(Status.Code.UNAVAILABLE, failure(() -> stub("plainToTls", tls, GrpcClientConfig.PLAIN_TEXT, "true").say("x")));
    }

    @Test
    @DisplayName("default deadline: set only when the caller has none, reaches the wire, a delayed RPC ends with DEADLINE_EXCEEDED in bounded time")
    void defaultDeadline() {
        EchoBlockingStub stub = stub("d", plain, GrpcClientConfig.PLAIN_TEXT, "true", GrpcClientConfig.DEADLINE, "PT0.3S");
        Assertions.assertEquals("echo:x", stub.say("x"));
        Deadline seen = wireDeadline.get();
        Assertions.assertNotNull(seen, "default deadline reaches the wire");
        Assertions.assertTrue(seen.timeRemaining(TimeUnit.MILLISECONDS) <= 300);
        long start = System.nanoTime();
        Assertions.assertEquals(Status.Code.DEADLINE_EXCEEDED, failure(() -> stub.say("hang")));
        Assertions.assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 5, "bounded wait");
    }

    @Test
    @DisplayName("an explicit caller deadline is kept untouched, even if it is longer than the default (never extended, never replaced)")
    void explicitCallOptionsDeadlineWins() {
        EchoBlockingStub stub = stub("e", plain, GrpcClientConfig.PLAIN_TEXT, "true", GrpcClientConfig.DEADLINE, "PT0.3S");
        EchoBlockingStub longer = stub.withDeadlineAfter(30, TimeUnit.SECONDS);
        Deadline explicit = longer.getCallOptions().getDeadline();
        Timer.releaseAfter(release, 800);
        Assertions.assertEquals("echo:slow", longer.say("slow"), "the 0.3 s default must not cut a call with its own 30 s deadline");
        Assertions.assertSame(explicit, RecordingInterceptors.INNER_OPTIONS.get().getDeadline());
        Assertions.assertTrue(wireDeadline.get().timeRemaining(TimeUnit.SECONDS) > 20, "the caller's 30 s deadline is what was sent");
    }

    @Test
    @DisplayName("an inherited gRPC Context deadline counts as the caller's: the default does not replace it and a shorter context deadline is not extended")
    void contextDeadline() throws Exception {
        EchoBlockingStub stub = stub("c", plain, GrpcClientConfig.PLAIN_TEXT, "true", GrpcClientConfig.DEADLINE, "PT0.3S");
        Timer.releaseAfter(release, 800);
        try (Context.CancellableContext longer = Context.current().withDeadlineAfter(30, TimeUnit.SECONDS, scheduler)) {
            Assertions.assertEquals("echo:slow", longer.call(() -> stub.say("slow")));
            Assertions.assertTrue(wireDeadline.get().timeRemaining(TimeUnit.SECONDS) > 20, "the context's 30 s deadline is what was sent, not the 0.3 s default");
        }
        EchoBlockingStub shortStub = stub("c2", plain, GrpcClientConfig.PLAIN_TEXT, "true", GrpcClientConfig.DEADLINE, "PT20S");
        try (Context.CancellableContext shorter = Context.current().withDeadlineAfter(300, TimeUnit.MILLISECONDS,
                scheduler)) {
            long start = System.nanoTime();
            Assertions.assertEquals(Status.Code.DEADLINE_EXCEEDED, failure(() -> shorter.run(() -> shortStub.say("hang"))));
            Assertions.assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 5, "the 20 s default did not extend the 0.3 s context deadline");
        }
    }

    @Test
    @DisplayName("close is graceful: an in-flight call finishes with its answer, the channel stays open until then and terminates after it")
    void gracefulCloseLetsInFlightCallFinish() throws Exception {
        EchoBlockingStub stub = stub("g", plain, GrpcClientConfig.PLAIN_TEXT, "true");
        ManagedChannel channel = (ManagedChannel) stub.getChannel();
        CompletableFuture<String> call = CompletableFuture.supplyAsync(() -> stub.say("slow"));
        Assertions.assertTrue(slowStarted.await(10, TimeUnit.SECONDS), "the call reached the server");
        CompletableFuture<Void> close = CompletableFuture.runAsync(producer::close);
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!channel.isShutdown() && System.nanoTime() < end) {
            Thread.sleep(10);
        }
        Assertions.assertTrue(channel.isShutdown(), "close started the shutdown");
        Assertions.assertFalse(channel.isTerminated(), "the in-flight call keeps the channel alive");
        Assertions.assertFalse(close.isDone(), "close waits for the in-flight call");
        release.countDown();
        Assertions.assertEquals("echo:slow", call.get(10, TimeUnit.SECONDS), "the in-flight call was not cut");
        close.get(10, TimeUnit.SECONDS);
        Assertions.assertTrue(channel.isTerminated());
    }

    /** Releases the slow server calls after a delay, so a delayed answer is deterministic enough for a bounded test. */
    private static final class Timer {
        static void releaseAfter(CountDownLatch latch, long millis) {
            Thread thread = new Thread(() -> {
                try {
                    Thread.sleep(millis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                latch.countDown();
            }, "release-after");
            thread.setDaemon(true);
            thread.start();
        }
    }
}
