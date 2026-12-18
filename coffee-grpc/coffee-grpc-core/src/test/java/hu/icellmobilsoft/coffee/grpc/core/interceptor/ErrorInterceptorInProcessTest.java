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
package hu.icellmobilsoft.coffee.grpc.core.interceptor;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.inject.Inject;

import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.protobuf.Any;
import com.google.rpc.DebugInfo;
import com.google.rpc.ErrorInfo;
import com.google.rpc.LocalizedMessage;

import hu.icellmobilsoft.coffee.dto.exception.BusinessException;
import hu.icellmobilsoft.coffee.dto.exception.TechnicalException;
import hu.icellmobilsoft.coffee.dto.exception.enums.CoffeeFaultType;
import hu.icellmobilsoft.coffee.grpc.api.metadata.IGrpcHeader;
import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import hu.icellmobilsoft.coffee.grpc.base.exception.GrpcRuntimeExceptionWrapper;
import hu.icellmobilsoft.coffee.grpc.base.exception.StatusResponse;
import hu.icellmobilsoft.coffee.grpc.core.client.exception.GrpcClientResponseException;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcErrorConfig;
import hu.icellmobilsoft.coffee.grpc.core.exception.mapper.GrpcBaseExceptionMapper;
import hu.icellmobilsoft.coffee.grpc.core.exception.mapper.GrpcGeneralExceptionMapper;
import hu.icellmobilsoft.coffee.grpc.core.testsupport.TestBeans;
import hu.icellmobilsoft.coffee.grpc.core.testsupport.TestConfigSource;
import hu.icellmobilsoft.coffee.rest.projectstage.ProjectStageProducer;
import io.grpc.CallOptions;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.protobuf.StatusProto;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;

/**
 * {@link CoffeeErrorServerInterceptor} on a real in-process gRPC server, with the real {@link ExceptionHandler}, the real
 * Coffee mappers, the real project stage producer and MicroProfile Config (stage unset = PRODUCTION unless a test sets it).
 *
 * @since 4.0.0
 */
@EnableWeld
class ErrorInterceptorInProcessTest {

    /** Distinct sentinels, one per leak source, so a leak can be attributed to its origin. */
    static final String SECRET_MSG = "SENTINEL-exception-message-7f3a";
    static final String SECRET_DESC = "SENTINEL-downstream-description-91bc";
    static final String SECRET_TRAILER = "SENTINEL-downstream-trailer-c4d2";
    static final String SECRET_DETAIL = "SENTINEL-downstream-errorinfo-domain-18e5";
    static final String SECRET_DEBUG = "SENTINEL-downstream-debuginfo-5b90";
    static final String SECRET_HANDLER = "SENTINEL-handler-failure-a07d";
    static final String SECRET_CLASS = "SentinelClassNameLeakException";
    static final List<String> ALL_SENTINELS = List.of(SECRET_MSG, SECRET_DESC, SECRET_TRAILER, SECRET_DETAIL, SECRET_DEBUG, SECRET_HANDLER, SECRET_CLASS);

    /** Exception whose class name is a sentinel (must never reach the client). */
    static class SentinelClassNameLeakException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        SentinelClassNameLeakException(String message) {
            super(message);
        }
    }
    static final String SERVICE = "coffee.test.ErrorSvc";
    static final Metadata.Key<String> DOWNSTREAM_TRAILER = Metadata.Key.of("x-downstream", Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<byte[]> DETAILS_KEY = Metadata.Key.of("grpc-status-details-bin", Metadata.BINARY_BYTE_MARSHALLER);
    static final Context.Key<String> OUTER_KEY = Context.key("outer-interceptor-key");

    static final MethodDescriptor<String, String> UNARY = method(MethodDescriptor.MethodType.UNARY, "Unary");
    static final MethodDescriptor<String, String> BIDI = method(MethodDescriptor.MethodType.BIDI_STREAMING, "Bidi");

    @WeldSetup
    WeldInitiator weld = WeldInitiator.of(new Weld().disableDiscovery().addBeanClasses(ExceptionHandler.class, GrpcBaseExceptionMapper.class,
            GrpcGeneralExceptionMapper.class, GrpcErrorConfig.class, ProjectStageProducer.class, TestBeans.LoggerProducer.class,
            TestBeans.StubTranslator.class));

    @Inject
    ExceptionHandler exceptionHandler;

    private Server server;
    private ManagedChannel channel;
    private ExecutorService serverExecutor;
    private volatile boolean throwOnReady;
    private final AtomicInteger mappings = new AtomicInteger();
    private final AtomicReference<String> outerKeyAtMapping = new AtomicReference<>();

    static MethodDescriptor<String, String> method(MethodDescriptor.MethodType type, String name) {
        return MethodDescriptor.<String, String> newBuilder()
                .setType(type)
                .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE, name))
                .setRequestMarshaller(StringMarshaller.INSTANCE)
                .setResponseMarshaller(StringMarshaller.INSTANCE)
                .build();
    }

    @AfterEach
    void cleanup() throws InterruptedException {
        TestConfigSource.clear();
        if (channel != null) {
            channel.shutdownNow();
            Assertions.assertTrue(channel.awaitTermination(10, TimeUnit.SECONDS));
        }
        if (server != null) {
            server.shutdownNow();
            Assertions.assertTrue(server.awaitTermination(10, TimeUnit.SECONDS));
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
            Assertions.assertTrue(serverExecutor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    /** Handler used by the interceptor: counts mappings and records the captured Context, delegates to the real CDI handler. */
    private ExceptionHandler countingHandler() {
        ExceptionHandler real = exceptionHandler;
        return new ExceptionHandler() {
            @Override
            public StatusResponse handle(Context capturedContext, Metadata requestHeaders, Throwable t) {
                mappings.incrementAndGet();
                outerKeyAtMapping.set(OUTER_KEY.get());
                return real.handle(capturedContext, requestHeaders, t);
            }

            @Override
            public StatusResponse passThrough(Status status, Metadata trailers) {
                return real.passThrough(status, trailers);
            }
        };
    }

    private static StatusRuntimeException downstreamSre() {
        com.google.rpc.Status rich = com.google.rpc.Status.newBuilder()
                .setCode(Status.Code.NOT_FOUND.value())
                .setMessage(SECRET_DESC)
                .addDetails(Any.pack(ErrorInfo.newBuilder().setReason("DOWNSTREAM").setDomain(SECRET_DETAIL).build()))
                .addDetails(Any.pack(DebugInfo.newBuilder().addStackEntries(SECRET_DEBUG).build()))
                .build();
        Metadata trailers = new Metadata();
        trailers.put(DOWNSTREAM_TRAILER, SECRET_TRAILER);
        StatusRuntimeException sre = StatusProto.toStatusRuntimeException(rich, trailers);
        return sre;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void sneakyThrow(Throwable t) throws T {
        throw (T) t;
    }

    private void unaryBehaviour(String req, StreamObserver<String> obs) {
        switch (req) {
        case "business" -> throw new GrpcRuntimeExceptionWrapper(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "business text"));
        case "business-unwrapped" -> sneakyThrow(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "business text"));
        case "technical-secret" -> throw new GrpcRuntimeExceptionWrapper(new TechnicalException(CoffeeFaultType.OPERATION_FAILED, SECRET_MSG));
        case "runtime-secret" -> throw new IllegalStateException(SECRET_MSG);
        case "runtime-classname" -> throw new SentinelClassNameLeakException(SECRET_MSG);
        case "sre" -> throw downstreamSre();
        case "wrapped-sre" -> throw new GrpcRuntimeExceptionWrapper(downstreamSre());
        case "onerror-runtime" -> obs.onError(new IllegalStateException(SECRET_MSG));
        case "onerror-business" -> obs.onError(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "business text"));
        case "onerror-sre" -> obs.onError(downstreamSre());
        case "onerror-cause-sre" -> obs.onError(new RuntimeException(SECRET_MSG, downstreamSre()));
        case "onerror-technical-cause-sre" -> obs.onError(new TechnicalException(CoffeeFaultType.OPERATION_FAILED, SECRET_MSG, downstreamSre()));
        case "thrown-technical-cause-sre" -> throw new GrpcRuntimeExceptionWrapper(
                new TechnicalException(CoffeeFaultType.OPERATION_FAILED, SECRET_MSG, downstreamSre()));
        case "onerror-client-response" -> obs.onError(GrpcClientResponseException.fromGrpcResponseException(downstreamSre()));
        case "async-onerror" -> serverExecutor
                .execute(() -> obs.onError(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "async business text")));
        default -> {
            obs.onNext("echo:" + req);
            obs.onCompleted();
        }
        }
    }

    /** Outer interceptor (registered outside the error interceptor) putting a key into the Context. */
    private ServerInterceptor outerInterceptor() {
        return new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
                return Contexts.interceptCall(Context.current().withValue(OUTER_KEY, "from-outer"), call, headers, next);
            }
        };
    }

    private void startServer() throws Exception {
        serverExecutor = Executors.newFixedThreadPool(4);
        ServerServiceDefinition definition = ServerServiceDefinition.builder(SERVICE)
                .addMethod(UNARY, ServerCalls.asyncUnaryCall(this::unaryBehaviour))
                .addMethod(BIDI, ServerCalls.asyncBidiStreamingCall(obs -> {
                    ((ServerCallStreamObserver<String>) obs).setOnReadyHandler(() -> {
                        if (throwOnReady) {
                            throw new GrpcRuntimeExceptionWrapper(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "bidi business"));
                        }
                    });
                    return new StreamObserver<String>() {
                        @Override
                        public void onNext(String value) {
                            throw new GrpcRuntimeExceptionWrapper(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "bidi business"));
                        }

                        @Override
                        public void onError(Throwable t) {
                        }

                        @Override
                        public void onCompleted() {
                            obs.onCompleted();
                        }
                    };
                    }))
                .build();
        // ServerInterceptors.intercept: the last interceptor runs first, so the outer one is added last
        ServerServiceDefinition intercepted = ServerInterceptors.intercept(definition,
                new CoffeeErrorServerInterceptor(countingHandler(), List.of()), outerInterceptor());
        String name = "coffee-error-" + UUID.randomUUID();
        server = InProcessServerBuilder.forName(name).executor(serverExecutor).addService(intercepted).build().start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
    }

    private StatusRuntimeException callUnary(String req, String language) {
        Metadata headers = new Metadata();
        if (language != null) {
            headers.put(IGrpcHeader.HEADER_LANGUAGE, language);
        }
        io.grpc.Channel intercepted = io.grpc.ClientInterceptors.intercept(channel, MetadataUtils.newAttachHeadersInterceptor(headers));
        return Assertions.assertThrows(StatusRuntimeException.class,
                () -> ClientCalls.blockingUnaryCall(intercepted, UNARY, CallOptions.DEFAULT.withDeadlineAfter(10, TimeUnit.SECONDS), req), req);
    }

    private StatusRuntimeException callUnary(String req) {
        return callUnary(req, null);
    }

    private static com.google.rpc.Status details(StatusRuntimeException e) {
        return StatusProto.fromThrowable(e);
    }

    /** Everything the client can see: status description and every trailer value (binary as raw bytes). */
    private static String clientVisible(StatusRuntimeException e) {
        StringBuilder sb = new StringBuilder(String.valueOf(e.getStatus().getDescription()));
        Metadata trailers = e.getTrailers();
        if (trailers != null) {
            for (String key : trailers.keys()) {
                sb.append('|').append(key).append('=');
                if (key.endsWith(Metadata.BINARY_HEADER_SUFFIX)) {
                    for (byte[] v : trailers.getAll(Metadata.Key.of(key, Metadata.BINARY_BYTE_MARSHALLER))) {
                        sb.append(new String(v, StandardCharsets.ISO_8859_1));
                    }
                } else {
                    trailers.getAll(Metadata.Key.of(key, Metadata.ASCII_STRING_MARSHALLER)).forEach(sb::append);
                }
            }
        }
        return sb.toString();
    }

    private static void assertSanitizedInternal(StatusRuntimeException e) {
        Assertions.assertEquals(Status.Code.INTERNAL, e.getStatus().getCode());
        Assertions.assertEquals(ExceptionHandler.GENERIC_INTERNAL_DESCRIPTION, e.getStatus().getDescription());
        String visible = clientVisible(e);
        for (String sentinel : ALL_SENTINELS) {
            Assertions.assertFalse(visible.contains(sentinel), "leaked " + sentinel + ": " + visible);
        }
        Assertions.assertFalse(visible.contains("ErrorInterceptorInProcessTest"), "no stack frame: " + visible);
        Assertions.assertFalse(visible.contains("Exception:"), visible);
        Assertions.assertFalse(visible.contains("IllegalStateException"), visible);
        Assertions.assertFalse(visible.contains("TechnicalException"), visible);
        Assertions.assertFalse(visible.contains("at hu.icellmobilsoft"), "no stack trace: " + visible);
        Assertions.assertNull(e.getTrailers().get(DOWNSTREAM_TRAILER));
        Assertions.assertTrue(details(e).getDetailsList().stream().noneMatch(a -> a.is(DebugInfo.class)));
        Assertions.assertTrue(details(e).getDetailsList().stream().filter(a -> a.is(ErrorInfo.class)).noneMatch(a -> a.toString().contains("DOWNSTREAM")));
    }

    @ParameterizedTest
    @ValueSource(strings = { "business", "business-unwrapped", "onerror-business" })
    @DisplayName("BusinessException (generated-delegator wrapper, unwrapped thrown, onError): FAILED_PRECONDITION, business text, ErrorInfo; one mapping")
    void businessMapped(String req) throws Exception {
        startServer();
        StatusRuntimeException e = callUnary(req);
        Assertions.assertEquals(Status.Code.FAILED_PRECONDITION, e.getStatus().getCode());
        Assertions.assertEquals("business text", e.getStatus().getDescription());
        Assertions.assertTrue(details(e).getDetailsList().stream().anyMatch(a -> a.is(ErrorInfo.class)));
        Assertions.assertEquals(1, mappings.get());
    }

    @ParameterizedTest
    @ValueSource(strings = { "technical-secret", "runtime-secret", "runtime-classname", "onerror-runtime", "thrown-technical-cause-sre",
            "onerror-client-response" })
    @DisplayName("production technical INTERNAL: generic description, no secret, no class name, no stack trace or DebugInfo in status or trailers; "
            + "a downstream SRE cause or a GrpcClientResponseException is mapped, not passed through")
    void technicalInternalSanitized(String req) throws Exception {
        startServer();
        assertSanitizedInternal(callUnary(req));
    }

    /** Requests whose downstream SRE reaches the client as a pass-through: thrown, wrapped, onError(SRE) and onError with an SRE in the cause chain. */
    static final List<String> PASS_THROUGH_REQUESTS = List.of("sre", "wrapped-sre", "onerror-sre", "onerror-cause-sre", "onerror-technical-cause-sre");

    @Test
    @DisplayName("production: a passed-through downstream status keeps its code only: generic description, no trailer, no rich details, no sentinel")
    void statusPassThroughSanitizedInProduction() throws Exception {
        startServer();
        for (String req : PASS_THROUGH_REQUESTS) {
            StatusRuntimeException e = callUnary(req);
            Assertions.assertEquals(Status.Code.NOT_FOUND, e.getStatus().getCode(), req);
            Assertions.assertEquals(ExceptionHandler.GENERIC_STATUS_DESCRIPTION, e.getStatus().getDescription(), req);
            Assertions.assertNull(e.getTrailers().get(DOWNSTREAM_TRAILER), req);
            Assertions.assertNull(e.getTrailers().get(DETAILS_KEY), req);
            String visible = clientVisible(e);
            for (String sentinel : ALL_SENTINELS) {
                Assertions.assertFalse(visible.contains(sentinel), "leaked " + sentinel + " for " + req + ": " + visible);
            }
        }
    }

    @Test
    @DisplayName("outside production a downstream status passes through with description, trailers and rich details; the outer message is not forwarded")
    void statusPassThroughUnchangedOutsideProduction() throws Exception {
        TestConfigSource.set("coffee.app.projectStage", "Development");
        startServer();
        for (String req : PASS_THROUGH_REQUESTS) {
            StatusRuntimeException e = callUnary(req);
            Assertions.assertEquals(Status.Code.NOT_FOUND, e.getStatus().getCode(), req);
            Assertions.assertEquals(SECRET_DESC, e.getStatus().getDescription(), req);
            Assertions.assertEquals(SECRET_TRAILER, e.getTrailers().get(DOWNSTREAM_TRAILER), req);
            Assertions.assertEquals("DOWNSTREAM", details(e).getDetails(0).unpack(ErrorInfo.class).getReason(), req);
            Assertions.assertTrue(details(e).getDetailsList().stream().anyMatch(a -> a.is(DebugInfo.class)), req);
            Assertions.assertFalse(clientVisible(e).contains(SECRET_MSG), "the outer exception message is not forwarded: " + req);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    @DisplayName("listener callback exception (false: onMessage, true: onReady) is mapped once: FAILED_PRECONDITION, the call terminates")
    void listenerCallbackExceptionMapped(boolean onReady) throws Exception {
        throwOnReady = onReady;
        startServer();
        java.util.concurrent.CountDownLatch closed = new java.util.concurrent.CountDownLatch(1);
        AtomicReference<Status> closeStatus = new AtomicReference<>();
        io.grpc.ClientCall<String, String> clientCall = channel.newCall(BIDI, CallOptions.DEFAULT.withDeadlineAfter(10, TimeUnit.SECONDS));
        clientCall.start(new io.grpc.ClientCall.Listener<String>() {
            @Override
            public void onClose(Status status, Metadata trailers) {
                closeStatus.set(status);
                closed.countDown();
            }
        }, new Metadata());
        clientCall.request(1);
        if (!onReady) {
            clientCall.sendMessage("x");
        }
        Assertions.assertTrue(closed.await(10, TimeUnit.SECONDS), "call did not terminate");
        Assertions.assertEquals(Status.Code.FAILED_PRECONDITION, closeStatus.get().getCode());
        Assertions.assertEquals(1, mappings.get());
    }

    @Test
    @DisplayName("async onError from another thread: mapped in the captured Context (outer key) with the captured request language")
    void asyncOnErrorUsesCapturedContextAndLanguage() throws Exception {
        startServer();
        StatusRuntimeException e = callUnary("async-onerror", "hu");
        Assertions.assertEquals(Status.Code.FAILED_PRECONDITION, e.getStatus().getCode());
        Assertions.assertEquals("from-outer", outerKeyAtMapping.get());
        LocalizedMessage lm = details(e).getDetailsList().stream().filter(a -> a.is(LocalizedMessage.class)).findFirst().orElseThrow()
                .unpack(LocalizedMessage.class);
        Assertions.assertEquals("hu", lm.getLocale());
    }
}
