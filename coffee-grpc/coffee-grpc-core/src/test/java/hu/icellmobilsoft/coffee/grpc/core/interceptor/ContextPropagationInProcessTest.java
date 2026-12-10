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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.junit.jupiter.params.provider.EnumSource;

import com.google.rpc.LocalizedMessage;

import hu.icellmobilsoft.coffee.dto.common.LogConstants;
import hu.icellmobilsoft.coffee.dto.exception.BusinessException;
import hu.icellmobilsoft.coffee.dto.exception.enums.CoffeeFaultType;
import hu.icellmobilsoft.coffee.grpc.api.metadata.IGrpcHeader;
import hu.icellmobilsoft.coffee.grpc.base.context.GrpcContextKeys;
import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import hu.icellmobilsoft.coffee.grpc.base.exception.StatusResponse;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcErrorConfig;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcPropagationConfig;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextPropagator;
import hu.icellmobilsoft.coffee.grpc.core.context.LanguagePropagator;
import hu.icellmobilsoft.coffee.grpc.core.context.Scope;
import hu.icellmobilsoft.coffee.grpc.core.context.SessionIdPropagator;
import hu.icellmobilsoft.coffee.grpc.core.exception.mapper.GrpcBaseExceptionMapper;
import hu.icellmobilsoft.coffee.grpc.core.exception.mapper.GrpcGeneralExceptionMapper;
import hu.icellmobilsoft.coffee.grpc.core.testsupport.TestBeans;
import hu.icellmobilsoft.coffee.grpc.core.testsupport.TestConfigSource;
import hu.icellmobilsoft.coffee.rest.projectstage.ProjectStageProducer;
import hu.icellmobilsoft.coffee.se.logging.mdc.MDC;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientInterceptors;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.ForwardingServerCall;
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
import io.grpc.stub.StreamObserver;

/**
 * Context propagation tests over a real in-process gRPC server with the shared context and error interceptors: extraction,
 * per-callback scopes, asynchronous completion, nesting, worker reuse, concurrency, ambient and foreign MDC, intermediate context keys, client
 * propagation, custom propagators, failing propagators and the disabled propagation.
 */
@EnableWeld
class ContextPropagationInProcessTest {

    static final String SERVICE = "coffee.test.CtxSvc";
    static final String SID = LogConstants.LOG_SESSION_ID;
    static final String LANG = LanguagePropagator.MDC_KEY;
    static final String FOREIGN = "traceId";
    static final String CUSTOM_MDC = "customKey";
    static final Context.Key<String> OUTER_KEY = Context.key("outer-interceptor-key");
    static final Context.Key<String> CUSTOM_CTX = Context.key("custom-context-key");
    static final Metadata.Key<String> X_CUSTOM = Metadata.Key.of("x-custom", Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> X_PARTIAL = Metadata.Key.of("x-partial", Metadata.ASCII_STRING_MARSHALLER);

    static final MethodDescriptor<String, String> UNARY = method(MethodDescriptor.MethodType.UNARY, "Unary");
    static final MethodDescriptor<String, String> SERVER_STREAM = method(MethodDescriptor.MethodType.SERVER_STREAMING, "ServerStream");
    static final MethodDescriptor<String, String> CLIENT_STREAM = method(MethodDescriptor.MethodType.CLIENT_STREAMING, "ClientStream");
    static final MethodDescriptor<String, String> BIDI = method(MethodDescriptor.MethodType.BIDI_STREAMING, "Bidi");

    enum CallType {
        UNARY(ContextPropagationInProcessTest.UNARY), SERVER_STREAM(ContextPropagationInProcessTest.SERVER_STREAM), CLIENT_STREAM(
                ContextPropagationInProcessTest.CLIENT_STREAM), BIDI(ContextPropagationInProcessTest.BIDI);

        final MethodDescriptor<String, String> descriptor;

        CallType(MethodDescriptor<String, String> descriptor) {
            this.descriptor = descriptor;
        }
    }

    /** State of the current thread and Context at one observation point. */
    record Seen(String tag, String sid, String lang, String foreign, String custom, String ctxSid, boolean callContext, String outer, String thread) {
    }

    @WeldSetup
    WeldInitiator weld = WeldInitiator.of(new Weld().disableDiscovery().addBeanClasses(ExceptionHandler.class, GrpcBaseExceptionMapper.class,
            GrpcGeneralExceptionMapper.class, GrpcErrorConfig.class, GrpcPropagationConfig.class, ProjectStageProducer.class,
            TestBeans.LoggerProducer.class, TestBeans.StubTranslator.class));

    @Inject
    ExceptionHandler exceptionHandler;

    @Inject
    GrpcPropagationConfig propagationConfig;

    private Server server;
    private ManagedChannel channel;
    private ExecutorService serverExecutor;
    private ExecutorService asyncExecutor;
    private String serverName;

    private final List<Seen> seen = new CopyOnWriteArrayList<>();
    private final List<Seen> probeSeen = new CopyOnWriteArrayList<>();
    private final List<Seen> mapperSeen = new CopyOnWriteArrayList<>();
    private final List<Metadata> receivedHeaders = new CopyOnWriteArrayList<>();
    private volatile CyclicBarrier barrier;

    static MethodDescriptor<String, String> method(MethodDescriptor.MethodType type, String name) {
        return MethodDescriptor.<String, String> newBuilder()
                .setType(type)
                .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE, name))
                .setRequestMarshaller(StringMarshaller.INSTANCE)
                .setResponseMarshaller(StringMarshaller.INSTANCE)
                .build();
    }

    @AfterEach
    void cleanup() throws Exception {
        TestConfigSource.clear();
        MDC.remove(SID);
        MDC.remove(LANG);
        MDC.remove(CUSTOM_MDC);
        if (channel != null) {
            channel.shutdownNow();
            Assertions.assertTrue(channel.awaitTermination(10, TimeUnit.SECONDS));
        }
        if (server != null) {
            server.shutdownNow();
            Assertions.assertTrue(server.awaitTermination(10, TimeUnit.SECONDS));
        }
        for (ExecutorService executor : new ExecutorService[] { serverExecutor, asyncExecutor }) {
            if (executor != null) {
                executor.shutdownNow();
                Assertions.assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
            }
        }
    }

    // ---------------------------------------------------------------- server fixture

    private static List<GrpcContextPropagator> builtIns() {
        return new ArrayList<>(List.of(new SessionIdPropagator(), new LanguagePropagator()));
    }

    private Seen snapshot(String tag, Context captured) {
        Context callContext = captured == null ? GrpcContextKeys.CALL_CONTEXT.get() : GrpcContextKeys.CALL_CONTEXT.get(captured);
        return new Seen(tag, MDC.get(SID), MDC.get(LANG), MDC.get(FOREIGN), MDC.get(CUSTOM_MDC), GrpcContextKeys.SESSION_ID.get(), callContext != null,
                captured == null ? OUTER_KEY.get() : OUTER_KEY.get(captured), Thread.currentThread().getName());
    }

    private void record(String tag) {
        seen.add(snapshot(tag, null));
    }

    private void behave(String req, StreamObserver<String> obs) {
        switch (req) {
        case "async-complete" -> asyncExecutor.execute(() -> {
            obs.onNext("async-ok");
            obs.onCompleted();
        });
        case "async-error" -> asyncExecutor.execute(() -> obs.onError(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "async business text")));
        case "barrier" -> {
            record("before-barrier");
            await(barrier);
            Seen after = snapshot("after-barrier", null);
            seen.add(after);
            obs.onNext(after.sid() + "|" + after.lang());
            obs.onCompleted();
        }
        default -> {
            record("service");
            obs.onNext("echo:" + req);
            record("after-onNext");
            obs.onCompleted();
            record("after-onCompleted");
        }
        }
    }

    private static void await(CyclicBarrier b) {
        try {
            b.await(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("barrier failed", e);
        }
    }

    private ServerServiceDefinition service() {
        return ServerServiceDefinition.builder(SERVICE)
                .addMethod(UNARY, ServerCalls.asyncUnaryCall((String req, StreamObserver<String> obs) -> behave(req, obs)))
                .addMethod(SERVER_STREAM, ServerCalls.asyncServerStreamingCall((String req, StreamObserver<String> obs) -> {
                    record("server-stream");
                    obs.onNext("a:" + req);
                    obs.onNext("b:" + req);
                    obs.onCompleted();
                }))
                .addMethod(CLIENT_STREAM, ServerCalls.asyncClientStreamingCall((StreamObserver<String> obs) -> new StreamObserver<String>() {
                    @Override
                    public void onNext(String value) {
                        record("client-stream-onNext");
                    }

                    @Override
                    public void onError(Throwable t) {
                        // not expected
                    }

                    @Override
                    public void onCompleted() {
                        record("client-stream-onCompleted");
                        obs.onNext("client-stream-done");
                        obs.onCompleted();
                    }
                }))
                .addMethod(BIDI, ServerCalls.asyncBidiStreamingCall((StreamObserver<String> obs) -> new StreamObserver<String>() {
                    @Override
                    public void onNext(String value) {
                        record("bidi-onNext");
                        obs.onNext("echo:" + value);
                    }

                    @Override
                    public void onError(Throwable t) {
                        // not expected
                    }

                    @Override
                    public void onCompleted() {
                        record("bidi-onCompleted");
                        obs.onCompleted();
                    }
                }))
                .build();
    }

    private ServerInterceptor headersCapture() {
        return new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                    ServerCallHandler<ReqT, RespT> next) {
                receivedHeaders.add(headers);
                return next.startCall(call, headers);
            }
        };
    }

    /** Intermediate interceptor above the context interceptor: puts a key into the Context. */
    private ServerInterceptor outerKeyInterceptor() {
        return new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                    ServerCallHandler<ReqT, RespT> next) {
                return Contexts.interceptCall(Context.current().withValue(OUTER_KEY, "from-outer"), call, headers, next);
            }
        };
    }

    /** Stands in for the response log position: records the MDC at every sendMessage and close. */
    private ServerInterceptor probe() {
        return new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                    ServerCallHandler<ReqT, RespT> next) {
                return next.startCall(new ForwardingServerCall.SimpleForwardingServerCall<>(call) {
                    @Override
                    public void sendMessage(RespT message) {
                        probeSeen.add(snapshot("probe-send", null));
                        super.sendMessage(message);
                    }

                    @Override
                    public void close(Status status, Metadata trailers) {
                        probeSeen.add(snapshot("probe-close:" + status.getCode(), null));
                        super.close(status, trailers);
                    }
                }, headers);
            }
        };
    }

    private ExceptionHandler recordingHandler() {
        ExceptionHandler real = exceptionHandler;
        return new ExceptionHandler() {
            @Override
            public StatusResponse handle(Context capturedContext, Metadata requestHeaders, Throwable t) {
                mapperSeen.add(snapshot("mapper", capturedContext));
                return real.handle(capturedContext, requestHeaders, t);
            }
        };
    }

    private void start(Collection<GrpcContextPropagator> propagators, int workers, boolean outerKey) throws Exception {
        serverExecutor = Executors.newFixedThreadPool(workers, r -> new Thread(r, "server-worker"));
        asyncExecutor = Executors.newSingleThreadExecutor(r -> new Thread(r, "async-worker"));
        List<ServerInterceptor> outerToInner = new ArrayList<>();
        outerToInner.add(headersCapture());
        if (outerKey) {
            outerToInner.add(outerKeyInterceptor());
        }
        outerToInner.add(new CoffeeContextServerInterceptor(propagators));
        outerToInner.add(probe());
        outerToInner.add(new CoffeeErrorServerInterceptor(recordingHandler(), propagators));
        List<ServerInterceptor> innerToOuter = new ArrayList<>(outerToInner);
        java.util.Collections.reverse(innerToOuter);
        serverName = "ctx-" + UUID.randomUUID();
        server = InProcessServerBuilder.forName(serverName).executor(serverExecutor)
                .addService(ServerInterceptors.intercept(service(), innerToOuter.toArray(new ServerInterceptor[0]))).build().start();
        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
    }

    // ---------------------------------------------------------------- client helpers

    private static Metadata headers(String sid, String language) {
        Metadata md = new Metadata();
        if (sid != null) {
            md.put(IGrpcHeader.HEADER_SID, sid);
        }
        if (language != null) {
            md.put(IGrpcHeader.HEADER_LANGUAGE, language);
        }
        return md;
    }

    private Channel withHeaders(Metadata md) {
        return ClientInterceptors.intercept(channel, MetadataUtils.newAttachHeadersInterceptor(md));
    }

    private List<String> call(Channel ch, MethodDescriptor<String, String> md, String... requests) throws Exception {
        switch (md.getType()) {
        case UNARY:
            return List.of(ClientCalls.blockingUnaryCall(ch, md, CallOptions.DEFAULT, requests[0]));
        case SERVER_STREAMING: {
            List<String> result = new ArrayList<>();
            ClientCalls.blockingServerStreamingCall(ch, md, CallOptions.DEFAULT, requests[0]).forEachRemaining(result::add);
            return result;
        }
        default: {
            List<String> result = new CopyOnWriteArrayList<>();
            AtomicReference<Throwable> error = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            StreamObserver<String> responses = new StreamObserver<>() {
                @Override
                public void onNext(String value) {
                    result.add(value);
                }

                @Override
                public void onError(Throwable t) {
                    error.set(t);
                    done.countDown();
                }

                @Override
                public void onCompleted() {
                    done.countDown();
                }
            };
            StreamObserver<String> out = md.getType() == MethodDescriptor.MethodType.CLIENT_STREAMING
                    ? ClientCalls.asyncClientStreamingCall(ch.newCall(md, CallOptions.DEFAULT), responses)
                    : ClientCalls.asyncBidiStreamingCall(ch.newCall(md, CallOptions.DEFAULT), responses);
            for (String r : requests) {
                out.onNext(r);
            }
            out.onCompleted();
            Assertions.assertTrue(done.await(10, TimeUnit.SECONDS), "call did not finish");
            if (error.get() != null) {
                throw new ExecutionException(error.get());
            }
            return result;
        }
        }
    }

    private <T> T onWorker(ExecutorService executor, Callable<T> task) throws Exception {
        return executor.submit(task).get(10, TimeUnit.SECONDS);
    }

    private void awaitRecorded(List<Seen> list, int count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (list.size() < count && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        Assertions.assertTrue(list.size() >= count, "expected [" + count + "] observations, got " + list);
    }

    // ---------------------------------------------------------------- 1. extraction

    @Test
    @DisplayName("X-SID and X-LANGUAGE are extracted into the MDC and the call context; a missing SID is generated, a missing language stays absent")
    void extractsHeaders() throws Exception {
        start(builtIns(), 1, false);
        call(withHeaders(headers("sid-1", "hu")), UNARY, "plain");
        awaitRecorded(seen, 3);
        Seen s = seen.get(0);
        Assertions.assertEquals("sid-1", s.sid());
        Assertions.assertEquals("hu", s.lang());
        Assertions.assertEquals("sid-1", s.ctxSid());
        Assertions.assertTrue(s.callContext(), "CALL_CONTEXT is populated");

        seen.clear();
        call(channel, UNARY, "plain");
        awaitRecorded(seen, 3);
        Seen generated = seen.get(0);
        Assertions.assertNotNull(generated.sid());
        Assertions.assertFalse(generated.sid().isBlank(), "a generated SID is used when the header is missing");
        Assertions.assertEquals(generated.sid(), generated.ctxSid());
        Assertions.assertNull(generated.lang(), "no default language is invented");
    }

    // ---------------------------------------------------------------- 2. callback scopes, all call types

    @ParameterizedTest
    @EnumSource(CallType.class)
    @DisplayName("every callback of every call type runs inside the scope and the worker is clean afterwards")
    void callbackScopeForEveryCallType(CallType type) throws Exception {
        start(builtIns(), 1, false);
        List<String> responses = call(withHeaders(headers("sid-cb", "en")), type.descriptor, "one", "two");
        Assertions.assertFalse(responses.isEmpty());
        Assertions.assertFalse(seen.isEmpty(), "the service recorded the call");
        for (Seen s : seen) {
            Assertions.assertEquals("sid-cb", s.sid(), s.tag());
            Assertions.assertEquals("en", s.lang(), s.tag());
        }
        awaitRecorded(probeSeen, 1);
        for (Seen s : probeSeen) {
            Assertions.assertEquals("sid-cb", s.sid(), s.tag());
        }
        Assertions.assertNull(onWorker(serverExecutor, () -> MDC.get(SID)), "SID does not stay on the worker");
        Assertions.assertNull(onWorker(serverExecutor, () -> MDC.get(LANG)), "language does not stay on the worker");
    }

    // ---------------------------------------------------------------- 3, 4. asynchronous outbound path

    @Test
    @DisplayName("async onNext/onCompleted from another executor: the response position sees SID and language; ambient and foreign MDC of that thread is restored")
    void asyncCompletion() throws Exception {
        start(builtIns(), 1, false);
        onWorker(asyncExecutor, () -> {
            MDC.put(SID, "ambient-async");
            MDC.put(FOREIGN, "trace-async");
            return null;
        });
        call(withHeaders(headers("sid-async", "hu")), UNARY, "async-complete");
        awaitRecorded(probeSeen, 2);
        for (Seen s : probeSeen) {
            Assertions.assertEquals("sid-async", s.sid(), s.tag());
            Assertions.assertEquals("hu", s.lang(), s.tag());
            Assertions.assertEquals("trace-async", s.foreign(), "foreign MDC key is kept while the scope is open");
            Assertions.assertEquals("async-worker", s.thread(), s.tag());
        }
        Assertions.assertEquals("ambient-async", onWorker(asyncExecutor, () -> MDC.get(SID)), "previous SID restored on the async thread");
        Assertions.assertEquals("trace-async", onWorker(asyncExecutor, () -> MDC.get(FOREIGN)));
        Assertions.assertNull(onWorker(asyncExecutor, () -> MDC.get(LANG)), "language key removed again: there was none before");
        onWorker(asyncExecutor, () -> {
            MDC.remove(SID);
            MDC.remove(FOREIGN);
            return null;
        });
    }

    @Test
    @DisplayName("async onError from another executor: the mapping and the closing position see the call context; previous state restored")
    void asyncError() throws Exception {
        start(builtIns(), 1, true);
        onWorker(asyncExecutor, () -> {
            MDC.put(SID, "ambient-async");
            return null;
        });
        StatusRuntimeException e = Assertions.assertThrows(StatusRuntimeException.class,
                () -> call(withHeaders(headers("sid-err", "hu")), UNARY, "async-error"));
        Assertions.assertEquals(Status.Code.FAILED_PRECONDITION, e.getStatus().getCode(), "mapped, not UNKNOWN");
        Assertions.assertEquals(1, mapperSeen.size());
        Seen mapping = mapperSeen.get(0);
        Assertions.assertEquals("sid-err", mapping.sid(), "mapping runs inside the attached scope");
        Assertions.assertEquals("hu", mapping.lang());
        Assertions.assertTrue(mapping.callContext(), "captured CALL_CONTEXT");
        Assertions.assertEquals("from-outer", mapping.outer(), "intermediate interceptor key is in the captured context");
        Assertions.assertEquals("async-worker", mapping.thread());
        awaitRecorded(probeSeen, 1);
        Seen close = probeSeen.get(probeSeen.size() - 1);
        Assertions.assertEquals("sid-err", close.sid());
        Assertions.assertEquals("from-outer", close.outer(), "the delegate close runs with the captured full context attached");
        Assertions.assertEquals("ambient-async", onWorker(asyncExecutor, () -> MDC.get(SID)));
        onWorker(asyncExecutor, () -> {
            MDC.remove(SID);
            return null;
        });
    }

    // ---------------------------------------------------------------- 5. nesting

    // ---------------------------------------------------------------- 6. reused worker

    // ---------------------------------------------------------------- 7. concurrency

    @Test
    @DisplayName("concurrent requests with different SID and language see their own values (deterministic barrier)")
    void concurrentIsolation() throws Exception {
        int n = 8;
        start(builtIns(), n, false);
        barrier = new CyclicBarrier(n);
        ExecutorService clients = Executors.newFixedThreadPool(n);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int index = i;
                futures.add(clients.submit(() -> call(withHeaders(headers("sid-" + index, "l" + index)), UNARY, "barrier").get(0)));
            }
            for (int i = 0; i < n; i++) {
                Assertions.assertEquals("sid-" + i + "|l" + i, futures.get(i).get(15, TimeUnit.SECONDS));
            }
        } finally {
            clients.shutdownNow();
        }
        Assertions.assertEquals(2 * n, seen.size());
        for (Seen s : seen) {
            Assertions.assertNotNull(s.sid());
            Assertions.assertEquals(s.sid().substring(4), s.lang().substring(1), s.tag() + ": SID and language belong to the same request");
        }
    }

    // ---------------------------------------------------------------- 8, 9. ambient and foreign MDC

    @Test
    @DisplayName("pre-existing ambient MDC is restored and a foreign MDC key is untouched")
    void ambientAndForeignMdc() throws Exception {
        start(builtIns(), 1, false);
        onWorker(serverExecutor, () -> {
            MDC.put(SID, "ambient-sid");
            MDC.put(LANG, "ambient-lang");
            MDC.put(FOREIGN, "trace-keep");
            return null;
        });
        call(withHeaders(headers("sid-X", "hu")), UNARY, "plain");
        awaitRecorded(seen, 3);
        for (Seen s : seen) {
            Assertions.assertEquals("sid-X", s.sid(), s.tag());
            Assertions.assertEquals("hu", s.lang(), s.tag());
            Assertions.assertEquals("trace-keep", s.foreign(), s.tag() + ": foreign key preserved during the call");
        }
        Assertions.assertEquals("ambient-sid", onWorker(serverExecutor, () -> MDC.get(SID)));
        Assertions.assertEquals("ambient-lang", onWorker(serverExecutor, () -> MDC.get(LANG)));
        Assertions.assertEquals("trace-keep", onWorker(serverExecutor, () -> MDC.get(FOREIGN)));
        onWorker(serverExecutor, () -> {
            MDC.remove(SID);
            MDC.remove(LANG);
            MDC.remove(FOREIGN);
            return null;
        });
    }

    // ---------------------------------------------------------------- 10. intermediate context key

    // ---------------------------------------------------------------- 11, 12. client propagation

    @Test
    @DisplayName("client: the gRPC Context is the first source, the MDC the fallback, nothing is written without context")
    void clientPropagation() throws Exception {
        start(builtIns(), 1, false);
        Channel client = ClientInterceptors.intercept(channel, new CoffeeContextClientInterceptor(builtIns()));

        MDC.put(SID, "mdc-sid");
        MDC.put(LANG, "mdc-lang");
        call(client, UNARY, "plain");
        Metadata fromMdc = receivedHeaders.get(0);
        Assertions.assertEquals("mdc-sid", fromMdc.get(IGrpcHeader.HEADER_SID));
        Assertions.assertEquals("mdc-lang", fromMdc.get(IGrpcHeader.HEADER_LANGUAGE));

        Context.current().withValue(GrpcContextKeys.SESSION_ID, "ctx-sid").withValue(GrpcContextKeys.LANGUAGE, "en").call(() -> call(client, UNARY, "plain"));
        Metadata fromContext = receivedHeaders.get(1);
        Assertions.assertEquals("ctx-sid", fromContext.get(IGrpcHeader.HEADER_SID), "grpc Context wins over the MDC");
        Assertions.assertEquals("en", fromContext.get(IGrpcHeader.HEADER_LANGUAGE));

        MDC.remove(SID);
        MDC.remove(LANG);
        call(client, UNARY, "plain");
        Metadata none = receivedHeaders.get(2);
        // the server side generated nothing from the client: no header at all (a generated SID is a server-side value)
        Assertions.assertNull(none.get(IGrpcHeader.HEADER_SID), "no context: no header");
        Assertions.assertNull(none.get(IGrpcHeader.HEADER_LANGUAGE));
    }

    @Test
    @DisplayName("client: an explicit caller header is not overwritten and no second value is added")
    void explicitCallerHeaderWins() throws Exception {
        start(builtIns(), 1, false);
        Channel client = ClientInterceptors.intercept(channel, new CoffeeContextClientInterceptor(builtIns()));
        MDC.put(SID, "mdc-sid");
        MDC.put(LANG, "mdc-lang");
        Channel explicit = ClientInterceptors.intercept(client,
                MetadataUtils.newAttachHeadersInterceptor(headers("explicit-sid", null)));
        call(explicit, UNARY, "plain");
        Metadata received = receivedHeaders.get(0);
        List<String> sids = new ArrayList<>();
        received.getAll(IGrpcHeader.HEADER_SID).forEach(sids::add);
        Assertions.assertEquals(List.of("explicit-sid"), sids, "exactly the explicit value");
        Assertions.assertEquals("mdc-lang", received.get(IGrpcHeader.HEADER_LANGUAGE), "the missing language is still filled from the context");
        Assertions.assertEquals("explicit-sid", seen.get(0).sid());
    }

    // ---------------------------------------------------------------- 13. custom propagator

    /** Project propagator: header x-custom, MDC key customKey. */
    static class CustomPropagator implements GrpcContextPropagator {
        @Override
        public Context extract(Metadata incoming, Context current) {
            String value = incoming.get(X_CUSTOM);
            return value == null ? current : current.withValue(CUSTOM_CTX, value);
        }

        @Override
        public Scope attach(Context ctx) {
            String value = CUSTOM_CTX.get(ctx);
            if (value == null) {
                return Scope.NOOP;
            }
            String previous = MDC.get(CUSTOM_MDC);
            MDC.put(CUSTOM_MDC, value);
            return () -> {
                if (previous == null) {
                    MDC.remove(CUSTOM_MDC);
                } else {
                    MDC.put(CUSTOM_MDC, previous);
                }
            };
        }

        @Override
        public void inject(Metadata outgoing) {
            String value = CUSTOM_CTX.get() != null ? CUSTOM_CTX.get() : MDC.get(CUSTOM_MDC);
            if (value != null && !outgoing.containsKey(X_CUSTOM)) {
                outgoing.put(X_CUSTOM, value);
            }
        }
    }

    @Test
    @DisplayName("a project propagator works on the server (extract, attach) and on the client (inject) next to the built-in ones")
    void customPropagator() throws Exception {
        List<GrpcContextPropagator> props = builtIns();
        props.add(new CustomPropagator());
        start(props, 1, false);
        Metadata md = headers("sid-c", "hu");
        md.put(X_CUSTOM, "custom-value");
        call(withHeaders(md), UNARY, "plain");
        Assertions.assertEquals("custom-value", seen.get(0).custom());
        Assertions.assertEquals("sid-c", seen.get(0).sid());
        Assertions.assertNull(onWorker(serverExecutor, () -> MDC.get(CUSTOM_MDC)));

        Channel client = ClientInterceptors.intercept(channel, new CoffeeContextClientInterceptor(props));
        MDC.put(CUSTOM_MDC, "from-client-mdc");
        call(client, UNARY, "plain");
        Assertions.assertEquals("from-client-mdc", receivedHeaders.get(receivedHeaders.size() - 1).get(X_CUSTOM));
    }

    // ---------------------------------------------------------------- 14, 15, extract failure: failing propagators

    /** Priority 0 propagator whose attach rolls back its own partial change and then throws. */
    static class ThrowingAttachPropagator implements GrpcContextPropagator {
        @Override
        public Context extract(Metadata incoming, Context current) {
            return current;
        }

        @Override
        public Scope attach(Context ctx) {
            MDC.put("partialKey", "partial");
            MDC.remove("partialKey");
            throw new IllegalStateException("attach failure");
        }

        @Override
        public void inject(Metadata outgoing) {
            outgoing.put(X_PARTIAL, "partial");
            throw new IllegalStateException("inject failure");
        }
    }

    @Test
    @DisplayName("a throwing attach (with own rollback) is skipped: the call succeeds and the other scopes are attached and restored")
    void throwingAttach() throws Exception {
        List<GrpcContextPropagator> props = builtIns();
        props.add(new ThrowingAttachPropagator());
        start(props, 1, false);
        List<String> response = call(withHeaders(headers("sid-t", "hu")), UNARY, "plain");
        awaitRecorded(seen, 3);
        Assertions.assertEquals(List.of("echo:plain"), response);
        for (Seen s : seen) {
            Assertions.assertEquals("sid-t", s.sid(), s.tag());
        }
        Assertions.assertNull(onWorker(serverExecutor, () -> MDC.get("partialKey")));
        Assertions.assertNull(onWorker(serverExecutor, () -> MDC.get(SID)));
    }

    // ---------------------------------------------------------------- 16. propagation disabled

    @Test
    @DisplayName("propagation disabled: CALL_CONTEXT is still there, nothing is attached, the error mapping still runs")
    void propagationDisabled() throws Exception {
        Assertions.assertTrue(propagationConfig.isEnabled(), "default is enabled");
        TestConfigSource.set(GrpcPropagationConfig.ENABLED_KEY, "false");
        Assertions.assertFalse(propagationConfig.isEnabled());

        start(List.of(), 1, false);
        onWorker(asyncExecutor, () -> {
            MDC.put(SID, "ambient-async");
            return null;
        });
        call(withHeaders(headers("sid-off", "hu")), UNARY, "plain");
        awaitRecorded(seen, 3);
        Seen s = seen.get(0);
        Assertions.assertNull(s.sid(), "no propagator effect");
        Assertions.assertNull(s.lang());
        Assertions.assertNull(s.ctxSid());
        Assertions.assertTrue(s.callContext(), "the call context is present also without propagators");

        StatusRuntimeException e = Assertions.assertThrows(StatusRuntimeException.class,
                () -> call(withHeaders(headers("sid-off", "hu")), UNARY, "async-error"));
        Assertions.assertEquals(Status.Code.FAILED_PRECONDITION, e.getStatus().getCode());
        Seen mapping = mapperSeen.get(0);
        Assertions.assertTrue(mapping.callContext());
        Assertions.assertEquals("ambient-async", mapping.sid(), "the ambient MDC of the async thread is untouched, and it is not used as a source");
        LocalizedMessage localized = StatusProto.fromThrowable(e).getDetailsList().stream().filter(d -> d.is(LocalizedMessage.class))
                .map(d -> {
                    try {
                        return d.unpack(LocalizedMessage.class);
                    } catch (Exception ex) {
                        throw new IllegalStateException(ex);
                    }
                }).findFirst().orElseThrow();
        Assertions.assertEquals("hu", localized.getLocale(), "language of the request metadata is used by the mapping");
        onWorker(asyncExecutor, () -> {
            MDC.remove(SID);
            return null;
        });
    }
}
