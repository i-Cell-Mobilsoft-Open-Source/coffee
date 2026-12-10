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

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import hu.icellmobilsoft.coffee.grpc.wildfly.server.config.GrpcServerConfig;
import hu.icellmobilsoft.coffee.grpc.wildfly.server.config.GrpcServerConfigTest;
import io.grpc.CallOptions;
import io.grpc.ChannelCredentials;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.TlsChannelCredentials;
import io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.ServerCalls;

/**
 * Real Netty server lifecycle: start, actual interceptor execution order, bounded stop with idle, active unary and streaming calls, failed
 * start cleanup, repeated start/stop, interrupt handling and TLS client-auth modes with independent clients.
 *
 * @since 4.0.0
 */
@Timeout(120)
class OwnedNettyServerTest {

    private static final MethodDescriptor.Marshaller<String> STRING = new MethodDescriptor.Marshaller<>() {
        @Override
        public InputStream stream(String value) {
            return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String parse(InputStream stream) {
            try {
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    };
    private static final MethodDescriptor<String, String> UNARY = MethodDescriptor.<String, String> newBuilder()
            .setType(MethodDescriptor.MethodType.UNARY).setFullMethodName("test.Svc/Unary").setRequestMarshaller(STRING)
            .setResponseMarshaller(STRING).build();
    private static final MethodDescriptor<String, String> STREAM = MethodDescriptor.<String, String> newBuilder()
            .setType(MethodDescriptor.MethodType.SERVER_STREAMING).setFullMethodName("test.Svc/Stream").setRequestMarshaller(STRING)
            .setResponseMarshaller(STRING).build();

    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<ManagedChannel> channels = new ArrayList<>();
    private final List<OwnedNettyServer> servers = new ArrayList<>();
    private volatile CountDownLatch block = new CountDownLatch(0);
    private final CountDownLatch blockedStarted = new CountDownLatch(1);

    @AfterEach
    void cleanup() {
        block.countDown();
        channels.forEach(ManagedChannel::shutdownNow);
        servers.forEach(OwnedNettyServer::stop);
        executor.shutdownNow();
    }

    private ServerServiceDefinition service() {
        return ServerServiceDefinition.builder("test.Svc").addMethod(UNARY, ServerCalls.asyncUnaryCall((request, observer) -> {
            if ("block".equals(request)) {
                blockedStarted.countDown();
                try {
                    // ignores cancellation on purpose: a handler that does not observe it
                    block.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            observer.onNext("echo:" + request);
            observer.onCompleted();
        })).addMethod(STREAM, ServerCalls.asyncServerStreamingCall((request, observer) -> {
            for (int i = 0; i < 3; i++) {
                observer.onNext(request + i);
            }
            blockedStarted.countDown();
            try {
                block.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            observer.onCompleted();
        })).build();
    }

    private static GrpcServerConfig config(Map<String, String> properties) {
        Map<String, String> all = new HashMap<>(properties);
        all.putIfAbsent("coffee.grpc.server.port", "0");
        return GrpcServerConfig.read(GrpcServerConfigTest.config(all));
    }

    private OwnedNettyServer start(Map<String, String> properties, List<ServerInterceptor> interceptors) throws IOException {
        OwnedNettyServer server = new OwnedNettyServer(config(properties), executor, List.of(service()), interceptors);
        servers.add(server);
        server.start();
        return server;
    }

    private ManagedChannel channel(int port, ChannelCredentials credentials) {
        ManagedChannel channel = NettyChannelBuilder.forAddress("localhost", port, credentials).build();
        channels.add(channel);
        return channel;
    }

    private static String unary(ManagedChannel channel, String request) {
        return ClientCalls.blockingUnaryCall(channel, UNARY, CallOptions.DEFAULT.withDeadlineAfter(10, TimeUnit.SECONDS), request);
    }

    private static List<String> coffeeTransportThreads() {
        List<String> names = new ArrayList<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.isAlive() && t.getName().startsWith("coffee-grpc-")) {
                names.add(t.getName());
            }
        }
        return names;
    }

    private static ServerInterceptor recording(String name, List<String> calls) {
        return new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                    ServerCallHandler<ReqT, RespT> next) {
                calls.add(name);
                return next.startCall(call, headers);
            }
        };
    }

    @Test
    @DisplayName("ascending interceptor list: the last one runs first (outermost), the first one is next to the service")
    void actualInterceptorOrder() throws IOException {
        List<String> calls = Collections.synchronizedList(new ArrayList<>());
        OwnedNettyServer server = start(Map.of(),
                List.of(recording("error(-1000)", calls), recording("user(0)", calls), recording("context(MAX-62)", calls),
                        recording("metrics(MAX-20)", calls), recording("tracing(MAX-10)", calls)));
        Assertions.assertEquals("echo:x", unary(channel(server.getPort(), InsecureChannelCredentials.create()), "x"));
        Assertions.assertEquals(List.of("tracing(MAX-10)", "metrics(MAX-20)", "context(MAX-62)", "user(0)", "error(-1000)"), calls);
    }

    @Test
    @DisplayName("idle stop: port released, no coffee-grpc transport thread left")
    void idleStop() throws IOException {
        OwnedNettyServer server = start(Map.of(), List.of());
        int port = server.getPort();
        Assertions.assertEquals("echo:a", unary(channel(port, InsecureChannelCredentials.create()), "a"));
        Assertions.assertTrue(server.isRunning());
        server.stop();
        Assertions.assertFalse(server.isRunning());
        Assertions.assertEquals(List.of(), coffeeTransportThreads());
        try (ServerSocket rebind = new ServerSocket(port)) {
            Assertions.assertEquals(port, rebind.getLocalPort());
        }
    }

    @Test
    @DisplayName("stop with an active unary call that ignores cancellation: bounded (grace + forced), client gets a terminal status")
    void stopWithBlockedUnary() throws Exception {
        block = new CountDownLatch(1);
        OwnedNettyServer server = start(Map.of(), List.of());
        ManagedChannel channel = channel(server.getPort(), InsecureChannelCredentials.create());
        AtomicReference<Throwable> clientResult = new AtomicReference<>();
        Thread client = new Thread(() -> {
            try {
                unary(channel, "block");
            } catch (Throwable t) {
                clientResult.set(t);
            }
        });
        client.start();
        Assertions.assertTrue(blockedStarted.await(10, TimeUnit.SECONDS));
        long t0 = System.nanoTime();
        server.stop();
        long stopMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        client.join(10_000);
        Assertions.assertTrue(stopMillis >= OwnedNettyServer.GRACE.toMillis(), "graceful phase waited: " + stopMillis);
        Assertions.assertTrue(stopMillis < OwnedNettyServer.GRACE.toMillis() + 4 * OwnedNettyServer.FORCED_WAIT.toMillis(), "bounded: " + stopMillis);
        Assertions.assertInstanceOf(StatusRuntimeException.class, clientResult.get());
        Assertions.assertEquals(List.of(), coffeeTransportThreads());
    }

    @Test
    @DisplayName("stop with an open server stream: client stream ends with a status, transport released")
    void stopWithOpenStream() throws Exception {
        block = new CountDownLatch(1);
        OwnedNettyServer server = start(Map.of(), List.of());
        ManagedChannel channel = channel(server.getPort(), InsecureChannelCredentials.create());
        Iterator<String> responses = ClientCalls.blockingServerStreamingCall(channel, STREAM,
                CallOptions.DEFAULT.withDeadlineAfter(30, TimeUnit.SECONDS), "s");
        Assertions.assertEquals("s0", responses.next());
        Assertions.assertTrue(blockedStarted.await(10, TimeUnit.SECONDS));
        server.stop();
        StatusRuntimeException e = Assertions.assertThrows(StatusRuntimeException.class, () -> {
            while (responses.hasNext()) {
                responses.next();
            }
        });
        Assertions.assertNotEquals(Status.Code.OK, e.getStatus().getCode());
        Assertions.assertEquals(List.of(), coffeeTransportThreads());
    }

    @Test
    @DisplayName("failed start (port in use): IOException, every allocated event loop released, no listener")
    void failedStartReleases() throws IOException {
        try (ServerSocket occupied = new ServerSocket(0)) {
            OwnedNettyServer server = new OwnedNettyServer(config(Map.of("coffee.grpc.server.port", String.valueOf(occupied.getLocalPort()))),
                    executor, List.of(service()), List.of());
            servers.add(server);
            Assertions.assertThrows(IOException.class, server::start);
            Assertions.assertFalse(server.isRunning());
            Assertions.assertEquals(List.of(), coffeeTransportThreads());
            server.stop();
        }
    }

    @Test
    @DisplayName("failed start (unreadable TLS key content): released, no downgrade to plaintext")
    void failedTlsStartReleases() throws IOException {
        File bogus = File.createTempFile("coffee-grpc-test", ".key");
        bogus.deleteOnExit();
        java.nio.file.Files.writeString(bogus.toPath(), "not a key");
        OwnedNettyServer server = new OwnedNettyServer(config(Map.of("coffee.grpc.server.tls.cert-chain",
                GrpcServerConfigTest.TLS_DIR + "server.pem", "coffee.grpc.server.tls.private-key", bogus.getPath())), executor, List.of(service()),
                List.of());
        servers.add(server);
        Assertions.assertThrows(Exception.class, server::start);
        Assertions.assertFalse(server.isRunning());
        Assertions.assertEquals(List.of(), coffeeTransportThreads());
    }

    private ChannelCredentials tlsClient(String certPrefix) throws IOException {
        TlsChannelCredentials.Builder builder = TlsChannelCredentials.newBuilder().trustManager(new File(GrpcServerConfigTest.TLS_DIR + "ca.pem"));
        if (certPrefix != null) {
            builder.keyManager(new File(GrpcServerConfigTest.TLS_DIR + certPrefix + ".pem"), new File(GrpcServerConfigTest.TLS_DIR + certPrefix + ".key"));
        }
        return builder.build();
    }

    private Map<String, String> tlsProperties(String clientAuth) {
        Map<String, String> p = new HashMap<>();
        p.put("coffee.grpc.server.tls.cert-chain", GrpcServerConfigTest.TLS_DIR + "server.pem");
        p.put("coffee.grpc.server.tls.private-key", GrpcServerConfigTest.TLS_DIR + "server.key");
        if (!"NONE".equals(clientAuth)) {
            p.put("coffee.grpc.server.tls.trust-cert", GrpcServerConfigTest.TLS_DIR + "ca.pem");
            p.put("coffee.grpc.server.tls.client-auth", clientAuth);
        }
        return p;
    }

    /** Records the client certificate subject the server saw on the call, or "anonymous". */
    private static ServerInterceptor peerRecorder(AtomicReference<String> peer) {
        return new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                    ServerCallHandler<ReqT, RespT> next) {
                SSLSession session = call.getAttributes().get(Grpc.TRANSPORT_ATTR_SSL_SESSION);
                try {
                    peer.set(session.getPeerPrincipal().getName());
                } catch (SSLPeerUnverifiedException e) {
                    peer.set("anonymous");
                }
                return next.startCall(call, headers);
            }
        };
    }

    private static String call(ManagedChannel channel, AtomicReference<String> peer) {
        peer.set(null);
        try {
            unary(channel, "t");
            return peer.get();
        } catch (StatusRuntimeException e) {
            return "REJECTED";
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "NONE", "OPTIONAL", "REQUIRE" })
    @DisplayName("TLS client-auth modes with independent clients: plaintext never accepted; an untrusted client certificate never authenticates")
    void tlsModes(String clientAuth) throws IOException {
        AtomicReference<String> peer = new AtomicReference<>();
        OwnedNettyServer server = start(tlsProperties(clientAuth), List.of(peerRecorder(peer)));
        int port = server.getPort();
        Map<String, String> observed = new HashMap<>();
        observed.put("no client cert", call(channel(port, tlsClient(null)), peer));
        observed.put("trusted client cert", call(channel(port, tlsClient("client")), peer));
        observed.put("untrusted client cert", call(channel(port, tlsClient("untrusted-client")), peer));
        observed.put("plaintext", call(channel(port, InsecureChannelCredentials.create()), peer));
        String trusted = "CN=coffee-grpc-test-client";
        // the client key manager only offers a certificate issued by a CA the server's CertificateRequest names, so an untrusted
        // certificate is not sent: OPTIONAL serves the call as anonymous, REQUIRE rejects it
        Map<String, String> expected = switch (clientAuth) {
        case "NONE" -> Map.of("no client cert", "anonymous", "trusted client cert", "anonymous", "untrusted client cert", "anonymous", "plaintext",
                "REJECTED");
        case "OPTIONAL" -> Map.of("no client cert", "anonymous", "trusted client cert", trusted, "untrusted client cert", "anonymous", "plaintext",
                "REJECTED");
        default -> Map.of("no client cert", "REJECTED", "trusted client cert", trusted, "untrusted client cert", "REJECTED", "plaintext",
                "REJECTED");
        };
        Assertions.assertEquals(expected, observed);
    }
}
