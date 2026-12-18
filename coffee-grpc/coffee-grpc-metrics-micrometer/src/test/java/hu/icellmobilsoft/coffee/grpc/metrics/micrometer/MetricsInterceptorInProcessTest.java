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
package hu.icellmobilsoft.coffee.grpc.metrics.micrometer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.inject.Singleton;

import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.environment.se.WeldContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcGlobalInterceptor;
import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import hu.icellmobilsoft.coffee.grpc.metrics.api.constants.IGrpcMetricConstant.Client;
import hu.icellmobilsoft.coffee.grpc.metrics.api.constants.IGrpcMetricConstant.Server;
import hu.icellmobilsoft.coffee.grpc.metrics.micrometer.client.ClientMetricsInterceptor;
import hu.icellmobilsoft.coffee.grpc.metrics.micrometer.server.ServerMetricsInterceptor;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptors;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.MethodDescriptor.MethodType;
import io.grpc.ServerInterceptors;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;
import io.micrometer.core.instrument.Clock;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * Current metric semantics of the server and client metrics interceptors, CDI-managed (Weld) and on a real {@link SimpleMeterRegistry}: one timer
 * per call tagged with the final status, request and response counters per message on both sides (the server response counter counts messages
 * since 4.0.0, earlier closed calls).
 *
 * @since 4.0.0
 */
class MetricsInterceptorInProcessTest {

    private static final String SERVICE = "test.Metrics";
    private static final MethodDescriptor<String, String> OK = method("Ok", MethodType.UNARY);
    private static final MethodDescriptor<String, String> FAIL = method("Fail", MethodType.UNARY);
    private static final MethodDescriptor<String, String> HANG = method("Hang", MethodType.UNARY);
    private static final MethodDescriptor<String, String> CHAT = method("Chat", MethodType.BIDI_STREAMING);
    /** Server streaming: 2 responses, then ABORTED. */
    private static final MethodDescriptor<String, String> PARTIAL = method("Partial", MethodType.SERVER_STREAMING);

    private final AtomicInteger served = new AtomicInteger();
    private final CountDownLatch hanging = new CountDownLatch(1);
    private final CountDownLatch serverCancelled = new CountDownLatch(1);
    private final CountDownLatch okClosed = new CountDownLatch(1);
    private WeldContainer container;
    private io.grpc.Server server;
    private ManagedChannel channel;
    private Channel client;
    private MeterRegistry registry;
    private StepClock clock;

    /** Service time of the Ok method on the registry clock. */
    private static final Duration OK_TIME = Duration.ofMillis(120);
    /** Service time of the Fail method on the registry clock. */
    private static final Duration FAIL_TIME = Duration.ofMillis(70);
    /** Time the Hang call stays open before the client cancels it, on the registry clock. */
    private static final Duration HANG_TIME = Duration.ofMillis(250);

    @AfterEach
    void close() {
        // start() may fail before assigning all three: do not hide its failure behind a NullPointerException
        if (channel != null) {
            channel.shutdownNow();
        }
        if (server != null) {
            server.shutdownNow();
        }
        if (container != null) {
            container.close();
        }
    }

    @Test
    @DisplayName("successful unary call: one OK timer, one message per counter on both sides")
    void unaryOk() throws Exception {
        start(true, true, true);
        Assertions.assertEquals("ok", ClientCalls.blockingUnaryCall(client, OK, opts(), "x"));

        Assertions.assertEquals(1, timer(Server.METADATA_NAME_TIMER, "Ok", Status.Code.OK).count());
        Assertions.assertEquals(1, timer(Client.METADATA_NAME_TIMER, "Ok", Status.Code.OK).count());
        Assertions.assertEquals(1, count(Server.METADATA_NAME_REQUEST_RECEIVED, "Ok"));
        Assertions.assertEquals(1, count(Server.METADATA_NAME_RESPONSE_SENT, "Ok"));
        Assertions.assertEquals(1, count(Client.METADATA_NAME_REQUEST_SENT, "Ok"));
        Assertions.assertEquals(1, count(Client.METADATA_NAME_RESPONSE_RECEIVED, "Ok"));
        // the duration is the monotonic service time; the wall clock of the registry stepped back meanwhile
        assertDuration(OK_TIME, timer(Server.METADATA_NAME_TIMER, "Ok", Status.Code.OK));
        assertDuration(OK_TIME, timer(Client.METADATA_NAME_TIMER, "Ok", Status.Code.OK));
        // all meters carry method, methodType and service
        registry.get(Server.METADATA_NAME_REQUEST_RECEIVED).tags("method", "Ok", "methodType", "UNARY", "service", SERVICE).counter();
        registry.get(Client.METADATA_NAME_TIMER).tags("method", "Ok", "methodType", "UNARY", "service", SERVICE, "status", "OK").timer();
        // the metrics listener passes the call completion on to the application's close handler
        Assertions.assertTrue(okClosed.await(5, TimeUnit.SECONDS), "the application's onCloseHandler did not run");
    }

    @Test
    @DisplayName("metric names are the documented literals, not only the constants")
    void literalMetricNames() {
        start(true, true, true);
        Assertions.assertEquals("ok", ClientCalls.blockingUnaryCall(client, OK, opts(), "x"));

        registry.get("coffee_grpc_server_requests_received_messages").counter();
        registry.get("coffee_grpc_server_responses_sent_messages").counter();
        registry.get("coffee_grpc_server_processing_duration_seconds").timer();
        registry.get("coffee_grpc_client_requests_sent_messages").counter();
        registry.get("coffee_grpc_client_responses_received_messages").counter();
        registry.get("coffee_grpc_client_processing_duration_seconds").timer();
    }

    @Test
    @DisplayName("both interceptors run at the documented WILDFLY_METRICS priority")
    void priority() {
        start(true, true, true);
        Assertions.assertEquals(GrpcInterceptorOrder.WILDFLY_METRICS, container.select(ServerMetricsInterceptor.class, Global.INSTANCE).get().getPriority());
        Assertions.assertEquals(GrpcInterceptorOrder.WILDFLY_METRICS, container.select(ClientMetricsInterceptor.class, Global.INSTANCE).get().getPriority());
    }

    @Test
    @DisplayName("cancelled call: CANCELLED timer on both sides with the elapsed time, no server response counted")
    void cancelled() throws Exception {
        start(true, true, true);
        CompletableFuture<Status> clientClosed = new CompletableFuture<>();
        ClientCall<String, String> call = client.newCall(HANG, opts());
        call.start(new ClientCall.Listener<String>() {
            @Override
            public void onClose(Status status, Metadata trailers) {
                clientClosed.complete(status);
            }
        }, new Metadata());
        call.sendMessage("x");
        call.halfClose();
        Assertions.assertTrue(hanging.await(5, TimeUnit.SECONDS));
        // the call stays open for at least 50 ms: the bounded wait for its close must time out
        Assertions.assertThrows(TimeoutException.class, () -> clientClosed.get(50, TimeUnit.MILLISECONDS));
        clock.advance(HANG_TIME);
        call.cancel("cancelled by the test", null);

        // both metrics listeners record the timer before they pass the cancellation on
        Assertions.assertTrue(serverCancelled.await(5, TimeUnit.SECONDS));
        Assertions.assertEquals(Status.Code.CANCELLED, clientClosed.get(5, TimeUnit.SECONDS).getCode());
        // the open time of the call on the monotonic registry clock, exactly; the real 50 ms wait is not part of it
        assertDuration(HANG_TIME, timer(Server.METADATA_NAME_TIMER, "Hang", Status.Code.CANCELLED));
        assertDuration(HANG_TIME, timer(Client.METADATA_NAME_TIMER, "Hang", Status.Code.CANCELLED));
        Assertions.assertEquals(0, count(Server.METADATA_NAME_RESPONSE_SENT, "Hang"));
    }

    @Test
    @DisplayName("bidi stream of 2+2 messages: requests and responses per message on both sides")
    void bidiStream() throws Exception {
        start(true, true, true);
        CompletableFuture<Integer> done = new CompletableFuture<>();
        StreamObserver<String> requests = ClientCalls.asyncBidiStreamingCall(client.newCall(CHAT, opts()), new StreamObserver<String>() {
            private int received;

            @Override
            public void onNext(String value) {
                received++;
            }

            @Override
            public void onError(Throwable t) {
                done.completeExceptionally(t);
            }

            @Override
            public void onCompleted() {
                done.complete(received);
            }
        });
        requests.onNext("a");
        requests.onNext("b");
        requests.onCompleted();
        Assertions.assertEquals(2, done.get(5, TimeUnit.SECONDS));

        Assertions.assertEquals(2, count(Server.METADATA_NAME_REQUEST_RECEIVED, "Chat"));
        Assertions.assertEquals(2, count(Client.METADATA_NAME_REQUEST_SENT, "Chat"));
        Assertions.assertEquals(2, count(Client.METADATA_NAME_RESPONSE_RECEIVED, "Chat"));
        Assertions.assertEquals(2, count(Server.METADATA_NAME_RESPONSE_SENT, "Chat"), "server response counter counts the messages, not the close");
        Assertions.assertEquals(1, timer(Server.METADATA_NAME_TIMER, "Chat", Status.Code.OK).count());
        Assertions.assertEquals(1, timer(Client.METADATA_NAME_TIMER, "Chat", Status.Code.OK).count());
        // the registry clock did not move: zero, not a negative or wall-clock duration
        assertDuration(Duration.ZERO, timer(Server.METADATA_NAME_TIMER, "Chat", Status.Code.OK));
        assertDuration(Duration.ZERO, timer(Client.METADATA_NAME_TIMER, "Chat", Status.Code.OK));
        registry.get(Server.METADATA_NAME_TIMER).tags("method", "Chat", "methodType", "BIDI_STREAMING").timer();
    }

    static Stream<Arguments> nonOkCalls() {
        return Stream.of(
                Arguments.of(FAIL, 0, Status.Code.FAILED_PRECONDITION, FAIL_TIME),
                Arguments.of(PARTIAL, 2, Status.Code.ABORTED, Duration.ZERO));
    }

    @ParameterizedTest(name = "{2} after {1} messages")
    @MethodSource("nonOkCalls")
    @DisplayName("non-OK final status: the messages sent before it are counted, the close is not a message, the status is only on the timer (once)")
    void nonOkClose(MethodDescriptor<String, String> descriptor, int messages, Status.Code code, Duration time) {
        start(true, true, true);
        String method = descriptor.getBareMethodName();
        AtomicInteger received = new AtomicInteger();
        StatusRuntimeException e = Assertions.assertThrows(StatusRuntimeException.class, () -> {
            if (descriptor.getType() == MethodType.UNARY) {
                ClientCalls.blockingUnaryCall(client, descriptor, opts(), "x");
            } else {
                ClientCalls.blockingServerStreamingCall(client, descriptor, opts(), "x").forEachRemaining(m -> received.incrementAndGet());
            }
        });
        Assertions.assertEquals(code, e.getStatus().getCode());
        Assertions.assertEquals(messages, received.get());

        Assertions.assertEquals(messages, count(Server.METADATA_NAME_RESPONSE_SENT, method));
        Assertions.assertEquals(messages, count(Client.METADATA_NAME_RESPONSE_RECEIVED, method));
        // the counter is one series without a status tag: nothing is re-tagged at close
        Assertions.assertEquals(1, registry.find(Server.METADATA_NAME_RESPONSE_SENT).tag("method", method).counters().size());
        Assertions.assertNull(registry.get(Server.METADATA_NAME_RESPONSE_SENT).tag("method", method).counter().getId().getTag("status"));
        // the final status is on the timer, once
        assertOnlyTimer(Server.METADATA_NAME_TIMER, method, code);
        assertOnlyTimer(Client.METADATA_NAME_TIMER, method, code);
        Assertions.assertTrue(registry.find(Server.METADATA_NAME_TIMER).tag("status", "OK").timers().isEmpty());
        assertDuration(time, timer(Server.METADATA_NAME_TIMER, method, code));
        assertDuration(time, timer(Client.METADATA_NAME_TIMER, method, code));
    }

    @Test
    @DisplayName("server interceptor without a MeterRegistry bean: the call fails with UNKNOWN, the service is not invoked")
    void serverWithoutRegistry() {
        start(false, true, false);
        StatusRuntimeException e = Assertions.assertThrows(StatusRuntimeException.class,
                () -> ClientCalls.blockingUnaryCall(client, OK, opts(), "x"));
        Assertions.assertEquals(Status.Code.UNKNOWN, e.getStatus().getCode());
        Assertions.assertEquals(0, served.get());
    }

    /** A deadline on every call: a regression that never completes a call fails fast instead of waiting forever. */
    private static CallOptions opts() {
        return CallOptions.DEFAULT.withDeadlineAfter(5, TimeUnit.SECONDS);
    }

    private void start(boolean withRegistry, boolean serverMetrics, boolean clientMetrics) {
        Weld weld = new Weld().disableDiscovery().addBeanClasses(ServerMetricsInterceptor.class, ClientMetricsInterceptor.class);
        if (withRegistry) {
            weld.addBeanClass(RegistryProducer.class);
        }
        container = weld.initialize();
        registry = withRegistry ? container.select(MeterRegistry.class).get() : null;
        clock = withRegistry ? container.select(StepClock.class).get() : null;
        ServerServiceDefinition service = ServerServiceDefinition.builder(SERVICE)
                .addMethod(OK, ServerCalls.asyncUnaryCall((String request, StreamObserver<String> response) -> {
                    served.incrementAndGet();
                    ((ServerCallStreamObserver<String>) response).setOnCloseHandler(okClosed::countDown);
                    clock.advance(OK_TIME);
                    response.onNext("ok");
                    response.onCompleted();
                }))
                .addMethod(FAIL, ServerCalls.asyncUnaryCall((String request, StreamObserver<String> response) -> {
                    clock.advance(FAIL_TIME);
                    response.onError(Status.FAILED_PRECONDITION.asRuntimeException());
                }))
                .addMethod(HANG, ServerCalls.asyncUnaryCall((String request, StreamObserver<String> response) -> {
                    ((ServerCallStreamObserver<String>) response).setOnCancelHandler(serverCancelled::countDown);
                    hanging.countDown();
                }))
                .addMethod(PARTIAL, ServerCalls.asyncServerStreamingCall((String request, StreamObserver<String> response) -> {
                    response.onNext("a");
                    response.onNext("b");
                    response.onError(Status.ABORTED.asRuntimeException());
                }))
                .addMethod(CHAT,ServerCalls.asyncBidiStreamingCall(response -> new StreamObserver<String>() {
                    @Override
                    public void onNext(String value) {
                        response.onNext(value);
                    }

                    @Override
                    public void onError(Throwable t) {
                        // client side failure, nothing to answer
                    }

                    @Override
                    public void onCompleted() {
                        response.onCompleted();
                    }
                }))
                .build();
        String name = "metrics-" + UUID.randomUUID();
        try {
            server = InProcessServerBuilder.forName(name).directExecutor()
                    .addService(serverMetrics ? ServerInterceptors.intercept(service, container.select(ServerMetricsInterceptor.class, Global.INSTANCE).get())
                            : service)
                    .build().start();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        client = clientMetrics ? ClientInterceptors.intercept(channel, container.select(ClientMetricsInterceptor.class, Global.INSTANCE).get()) : channel;
    }

    /** Exactly one call recorded for the method, on the timer of the given status: no duplicate or second terminal record. */
    private void assertOnlyTimer(String name, String method, Status.Code code) {
        Assertions.assertEquals(1, timer(name, method, code).count());
        Assertions.assertEquals(1, registry.find(name).tag("method", method).timers().stream().mapToLong(Timer::count).sum());
    }

    /** One recorded call whose duration is exactly {@code expected}. */
    private static void assertDuration(Duration expected, Timer timer) {
        Assertions.assertEquals(1, timer.count());
        Assertions.assertEquals(expected.toNanos(), (long) timer.totalTime(TimeUnit.NANOSECONDS), timer.getId().toString());
    }

    private double count(String name, String method) {
        return registry.get(name).tag("method", method).counter().count();
    }

    private Timer timer(String name, String method, Status.Code code) {
        return registry.get(name).tags("method", method, "status", code.name()).timer();
    }

    private static MethodDescriptor<String, String> method(String name, MethodType type) {
        return MethodDescriptor.<String, String> newBuilder().setType(type).setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE, name))
                .setRequestMarshaller(Utf8.INSTANCE).setResponseMarshaller(Utf8.INSTANCE).build();
    }

    /** The registry the container would provide, on a test clock. */
    @ApplicationScoped
    public static class RegistryProducer {
        @Produces
        @Singleton
        StepClock clock() {
            return new StepClock();
        }

        @Produces
        @Singleton
        MeterRegistry registry(StepClock clock) {
            return new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
        }
    }

    /**
     * Registry clock moved only by the test. Every advance moves the monotonic time forward and steps the wall-clock time one hour back, like an
     * NTP correction: a duration taken from the wall clock would be negative.
     */
    public static final class StepClock implements Clock {
        private final AtomicLong monotonicNanos = new AtomicLong();
        private final AtomicLong wallMillis = new AtomicLong(TimeUnit.DAYS.toMillis(1));

        void advance(Duration elapsed) {
            monotonicNanos.addAndGet(elapsed.toNanos());
            wallMillis.addAndGet(-TimeUnit.HOURS.toMillis(1));
        }

        @Override
        public long wallTime() {
            return wallMillis.get();
        }

        @Override
        public long monotonicTime() {
            return monotonicNanos.get();
        }
    }

    private static final class Global extends AnnotationLiteral<GrpcGlobalInterceptor> implements GrpcGlobalInterceptor {
        static final Global INSTANCE = new Global();
    }

    private enum Utf8 implements MethodDescriptor.Marshaller<String> {
        INSTANCE;

        @Override
        public InputStream stream(String value) {
            return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String parse(InputStream stream) {
            try {
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
