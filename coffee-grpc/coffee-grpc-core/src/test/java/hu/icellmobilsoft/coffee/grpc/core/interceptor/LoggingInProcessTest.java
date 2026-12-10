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

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import jakarta.inject.Inject;

import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import hu.icellmobilsoft.coffee.dto.common.LogConstants;
import hu.icellmobilsoft.coffee.dto.exception.BusinessException;
import hu.icellmobilsoft.coffee.dto.exception.enums.CoffeeFaultType;
import hu.icellmobilsoft.coffee.grpc.api.metadata.IGrpcHeader;
import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import hu.icellmobilsoft.coffee.grpc.base.exception.GrpcRuntimeExceptionWrapper;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcErrorConfig;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcLogConfig;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcPropagationConfig;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextPropagator;
import hu.icellmobilsoft.coffee.grpc.core.context.LanguagePropagator;
import hu.icellmobilsoft.coffee.grpc.core.context.SessionIdPropagator;
import hu.icellmobilsoft.coffee.grpc.core.exception.mapper.GrpcBaseExceptionMapper;
import hu.icellmobilsoft.coffee.grpc.core.exception.mapper.GrpcGeneralExceptionMapper;
import hu.icellmobilsoft.coffee.grpc.core.log.RegisteredServiceMethodLogPolicy;
import hu.icellmobilsoft.coffee.grpc.core.log.ServiceMethodLogPolicy;
import hu.icellmobilsoft.coffee.grpc.core.testsupport.TestBeans;
import hu.icellmobilsoft.coffee.grpc.core.testsupport.TestConfigSource;
import hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifier;
import hu.icellmobilsoft.coffee.rest.log.annotation.enumeration.LogSpecifierTarget;
import hu.icellmobilsoft.coffee.rest.projectstage.ProjectStageProducer;
import hu.icellmobilsoft.coffee.se.logging.mdc.MDC;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientInterceptors;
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
import io.grpc.stub.ClientCalls;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;

/**
 * Request/response logging tests over a real in-process server, with the shared log interceptors, the
 * real log policy and the log output captured from the actual loggers. Synthetic sentinel payloads prove what is (not) written.
 */
@EnableWeld
class LoggingInProcessTest {

    static final String PROTO_SERVICE = "other.proto.pkg.LogService";
    static final String REQ = "REQ-SENTINEL-7c1d-";
    static final String RESP = "RESP-SENTINEL-93ab-";
    static final String REQ_TAIL = "r".repeat(60);
    static final String RESP_TAIL = "p".repeat(60);

    /** Java service bean: the proto package of {@link #PROTO_SERVICE} has nothing to do with this Java package. */
    public static class LogSvc {

        public void plain() {
        }

        @LogSpecifier(maxEntityLogSize = LogSpecifier.UNLIMIT)
        public void open() {
        }

        @LogSpecifier(maxEntityLogSize = 30)
        public void truncated() {
        }

        @LogSpecifier(target = LogSpecifierTarget.RESPONSE, maxEntityLogSize = LogSpecifier.NO_LOG)
        public void hideResponse() {
        }

        public void async() {
        }

        public void fail() {
        }

        @LogSpecifier(maxEntityLogSize = LogSpecifier.UNLIMIT)
        public void okDesc() {
        }

        // noLog = true with the default (unlimited) maxEntityLogSize
        @LogSpecifier(noLog = true)
        public void noLog() {
        }

        @LogSpecifier(noLog = true)
        public void noLogFail() {
        }

        @LogSpecifier(noLog = true)
        public void noLogStream() {
        }

    }

    /** Message that counts its string conversions and can fail on conversion. */
    static final class Msg {
        static final AtomicInteger CONVERSIONS = new AtomicInteger();
        final String value;

        Msg(String value) {
            this.value = value;
        }

        @Override
        public String toString() {
            CONVERSIONS.incrementAndGet();
            if (value.startsWith("BOOM")) {
                throw new IllegalStateException("toString failure");
            }
            return value;
        }
    }

    enum MsgMarshaller implements MethodDescriptor.Marshaller<Msg> {
        INSTANCE;

        @Override
        public InputStream stream(Msg value) {
            return new ByteArrayInputStream(value.value.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public Msg parse(InputStream stream) {
            try {
                return new Msg(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
    }

    static MethodDescriptor<Msg, Msg> method(String service, String name) {
        return method(service, name, MethodDescriptor.MethodType.UNARY);
    }

    static MethodDescriptor<Msg, Msg> method(String service, String name, MethodDescriptor.MethodType type) {
        return MethodDescriptor.<Msg, Msg> newBuilder()
                .setType(type)
                .setFullMethodName(MethodDescriptor.generateFullMethodName(service, name))
                .setRequestMarshaller(MsgMarshaller.INSTANCE)
                .setResponseMarshaller(MsgMarshaller.INSTANCE)
                .build();
    }

    record Rec(Level level, String text, String sid, String lang, String thread) {
    }

    /** Captures the log output of the Coffee interceptors; reads the MDC at publish time on the logging thread. */
    static final class Capture extends Handler {
        final List<Rec> records = new CopyOnWriteArrayList<>();

        @Override
        public void publish(LogRecord r) {
            String text = r.getMessage();
            if (r.getParameters() != null && r.getParameters().length > 0) {
                text = MessageFormat.format(text, r.getParameters());
            }
            if (r.getThrown() != null) {
                text += " | " + r.getThrown();
            }
            records.add(new Rec(r.getLevel(), text, MDC.get(LogConstants.LOG_SESSION_ID), MDC.get(LanguagePropagator.MDC_KEY),
                    Thread.currentThread().getName()));
        }

        @Override
        public void flush() {
            // nothing
        }

        @Override
        public void close() {
            // nothing
        }

        List<Rec> matching(String fragment) {
            return records.stream().filter(r -> r.text().contains(fragment)).toList();
        }

        String all() {
            StringBuilder sb = new StringBuilder();
            records.forEach(r -> sb.append(r.level()).append(' ').append(r.text()).append('\n'));
            return sb.toString();
        }
    }

    private static final String INTERCEPTOR_PACKAGE = "hu.icellmobilsoft.coffee.grpc.core.interceptor";

    @WeldSetup
    WeldInitiator weld = WeldInitiator.of(new Weld().disableDiscovery().addBeanClasses(ExceptionHandler.class, GrpcBaseExceptionMapper.class,
            GrpcGeneralExceptionMapper.class, GrpcErrorConfig.class, GrpcPropagationConfig.class, GrpcLogConfig.class, ProjectStageProducer.class,
            TestBeans.LoggerProducer.class, TestBeans.StubTranslator.class));

    @Inject
    ExceptionHandler exceptionHandler;

    @Inject
    GrpcLogConfig logConfig;

    private final Capture capture = new Capture();
    private Logger julLogger;
    private Level previousLevel;
    private Server server;
    private ManagedChannel channel;
    private ExecutorService serverExecutor;
    private ExecutorService asyncExecutor;

    @BeforeEach
    void installCapture() {
        julLogger = Logger.getLogger(INTERCEPTOR_PACKAGE);
        previousLevel = julLogger.getLevel();
        julLogger.setLevel(Level.ALL);
        capture.setLevel(Level.ALL);
        julLogger.addHandler(capture);
        Msg.CONVERSIONS.set(0);
    }

    @AfterEach
    void cleanup() throws Exception {
        TestConfigSource.clear();
        julLogger.removeHandler(capture);
        julLogger.setLevel(previousLevel);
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

    // ---------------------------------------------------------------- fixture

    private static RegisteredServiceMethodLogPolicy policy(int defaultRequest, int defaultResponse) {
        RegisteredServiceMethodLogPolicy policy = new RegisteredServiceMethodLogPolicy(() -> defaultRequest, () -> defaultResponse);
        policy.register(PROTO_SERVICE, LogSvc.class);
        return policy;
    }

    private ServerServiceDefinition definition(String serviceName) {
        ServerServiceDefinition.Builder builder = ServerServiceDefinition.builder(serviceName);
        for (String name : List.of("Plain", "Open", "Truncated", "HideResponse", "NoLog")) {
            builder.addMethod(method(serviceName, name),
                    ServerCalls.asyncUnaryCall((Msg req, StreamObserver<Msg> obs) -> {
                        obs.onNext(new Msg(RESP + RESP_TAIL));
                        obs.onCompleted();
                    }));
        }
        builder.addMethod(method(serviceName, "Async"), ServerCalls.asyncUnaryCall((Msg req, StreamObserver<Msg> obs) -> asyncExecutor.execute(() -> {
            obs.onNext(new Msg(RESP + RESP_TAIL));
            obs.onCompleted();
        })));
        for (String name : List.of("Fail", "NoLogFail")) {
            builder.addMethod(method(serviceName, name), ServerCalls.asyncUnaryCall((Msg req, StreamObserver<Msg> obs) -> {
                throw new GrpcRuntimeExceptionWrapper(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "business text"));
            }));
        }
        for (String name : List.of("NoLogStream", "Stream")) {
            builder.addMethod(method(serviceName, name, MethodDescriptor.MethodType.BIDI_STREAMING),
                    ServerCalls.asyncBidiStreamingCall(obs -> new StreamObserver<Msg>() {
                        @Override
                        public void onNext(Msg value) {
                            obs.onNext(new Msg(RESP + RESP_TAIL));
                        }

                        @Override
                        public void onError(Throwable t) {
                            // the client cancelled
                        }

                        @Override
                        public void onCompleted() {
                            obs.onCompleted();
                        }
                    }));
        }
        builder.addMethod(method(serviceName, "OkDesc"), new ServerCallHandler<Msg, Msg>() {
            @Override
            public ServerCall.Listener<Msg> startCall(ServerCall<Msg, Msg> call, Metadata headers) {
                call.request(1);
                return new ServerCall.Listener<>() {
                    @Override
                    public void onHalfClose() {
                        call.sendHeaders(new Metadata());
                        call.sendMessage(new Msg(RESP + RESP_TAIL));
                        call.close(Status.OK.withDescription("ok with a description"), new Metadata());
                    }
                };
            }
        });
        return builder.build();
    }

    private void start(ServiceMethodLogPolicy policy, boolean serverLogging) throws Exception {
        serverExecutor = Executors.newFixedThreadPool(2, r -> new Thread(r, "server-worker"));
        asyncExecutor = Executors.newSingleThreadExecutor(r -> new Thread(r, "async-worker"));
        List<GrpcContextPropagator> props = List.of(new SessionIdPropagator(), new LanguagePropagator());
        List<ServerInterceptor> outerToInner = new ArrayList<>();
        outerToInner.add(new CoffeeContextServerInterceptor(props));
        if (serverLogging) {
            outerToInner.add(new CoffeeServerRequestLogInterceptor(policy));
            outerToInner.add(new CoffeeServerResponseLogInterceptor(policy));
        }
        outerToInner.add(new CoffeeErrorServerInterceptor(exceptionHandler, props));
        java.util.Collections.reverse(outerToInner);
        ServerServiceDefinition[] services = { definition(PROTO_SERVICE) };
        String name = "log-" + UUID.randomUUID();
        InProcessServerBuilder builder = InProcessServerBuilder.forName(name).executor(serverExecutor);
        for (ServerServiceDefinition service : services) {
            builder.addService(ServerInterceptors.intercept(service, outerToInner.toArray(new ServerInterceptor[0])));
        }
        server = builder.build().start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
    }

    private Channel channelWith(String sid, String language) {
        Metadata md = new Metadata();
        md.put(IGrpcHeader.HEADER_SID, sid);
        md.put(IGrpcHeader.HEADER_LANGUAGE, language);
        return ClientInterceptors.intercept(channel, MetadataUtils.newAttachHeadersInterceptor(md));
    }

    private Msg call(Channel ch, String service, String method, String payload) {
        return ClientCalls.blockingUnaryCall(ch, method(service, method), CallOptions.DEFAULT, new Msg(payload));
    }

    private void awaitLogged(String fragment, int count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (capture.matching(fragment).size() < count && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        Assertions.assertTrue(capture.matching(fragment).size() >= count, "log line [" + fragment + "] missing in:\n" + capture.all());
    }

    // ---------------------------------------------------------------- server

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> payloadPolicyCases() {
        return java.util.stream.Stream.of(
                // truncated: the beginning of the payload is written, the rest is cut and marked
                org.junit.jupiter.params.provider.Arguments.of("Truncated", 0, 0, List.of("REQ-SENTINEL-", "RESP-SENTINEL-", PayloadLogBufferMarker.TRUNCATED),
                        List.of(REQ_TAIL, RESP_TAIL), false),
                // annotation override: it hides one direction although the global default is unlimited, the global configuration opens the other
                org.junit.jupiter.params.provider.Arguments.of("HideResponse", LogSpecifier.UNLIMIT, LogSpecifier.UNLIMIT, List.of(REQ + REQ_TAIL),
                        List.of(RESP), true));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("payloadPolicyCases")
    @DisplayName("log policy on the wire: truncation and per-direction annotation override")
    void payloadPolicy(String method, int defaultRequest, int defaultResponse, List<String> mustContain, List<String> mustNotContain,
            boolean responseHidden) throws Exception {
        start(policy(defaultRequest, defaultResponse), true);
        call(channel, PROTO_SERVICE, method, REQ + REQ_TAIL);
        awaitLogged("request message", 1);
        awaitLogged("response message", 1);
        String all = capture.all();
        for (String text : mustContain) {
            Assertions.assertTrue(all.contains(text), text + " missing in: " + all);
        }
        for (String text : mustNotContain) {
            Assertions.assertFalse(all.contains(text), text + " must not be logged: " + all);
        }
        if (responseHidden) {
            Assertions.assertTrue(capture.matching("response message").get(0).text().contains("[hidden]"));
        }
    }

    @Test
    @DisplayName("status handling: success is decided by isOk (also with a description), a failure logs code and description but no payload")
    void statusHandling() throws Exception {
        start(policy(LogSpecifier.UNLIMIT, LogSpecifier.UNLIMIT), true);
        Msg ok = call(channel, PROTO_SERVICE, "OkDesc", REQ + REQ_TAIL);
        Assertions.assertEquals(RESP + RESP_TAIL, ok.value);
        awaitLogged("response message close", 1);
        Rec okRecord = capture.matching("response message close").get(0);
        Assertions.assertEquals(Level.INFO, okRecord.level(), "OK with a description is a success, not an error");
        Assertions.assertTrue(okRecord.text().contains(RESP + RESP_TAIL));
        Assertions.assertTrue(capture.records.stream().noneMatch(r -> r.level().intValue() >= Level.SEVERE.intValue()), capture.all());

        capture.records.clear();
        StatusRuntimeException e = Assertions.assertThrows(StatusRuntimeException.class, () -> call(channel, PROTO_SERVICE, "Fail", REQ + REQ_TAIL));
        Assertions.assertEquals(Status.Code.FAILED_PRECONDITION, e.getStatus().getCode());
        awaitLogged("Error in processing GRPC call", 1);
        Rec failure = capture.matching("Error in processing GRPC call").get(0);
        Assertions.assertEquals(Level.SEVERE, failure.level());
        Assertions.assertTrue(failure.text().contains("FAILED_PRECONDITION"));
        Assertions.assertFalse(capture.matching("response message close").stream().anyMatch(r -> r.text().contains(RESP)), "no payload on the error path");
    }

    @Test
    @DisplayName("async response: the response log line sees the SID and language of the call, also when it runs on another executor")
    void asyncResponseContext() throws Exception {
        start(policy(LogSpecifier.UNLIMIT, LogSpecifier.UNLIMIT), true);
        call(channelWith("sid-log", "hu"), PROTO_SERVICE, "Async", REQ + REQ_TAIL);
        awaitLogged("response message close", 1);
        Rec response = capture.matching("response message close").get(0);
        Assertions.assertEquals("async-worker", response.thread());
        Assertions.assertEquals("sid-log", response.sid());
        Assertions.assertEquals("hu", response.lang());
        awaitLogged("request message", 1);
        Rec request = capture.matching("request message").get(0);
        Assertions.assertEquals("sid-log", request.sid(), "the request line carries the SID too");
        Assertions.assertNull(asyncExecutor.submit(() -> MDC.get(LogConstants.LOG_SESSION_ID)).get(10, TimeUnit.SECONDS));
    }

    @Test
    @DisplayName("a logging failure (policy or message conversion) does not change the RPC result")
    void loggingFailureDoesNotBreakTheCall() throws Exception {
        ServiceMethodLogPolicy failing = new ServiceMethodLogPolicy() {
            @Override
            public int requestLogSize(MethodDescriptor<?, ?> method) {
                throw new IllegalStateException("policy failure");
            }

            @Override
            public int responseLogSize(MethodDescriptor<?, ?> method) {
                throw new IllegalStateException("policy failure");
            }
        };
        start(failing, true);
        Msg response = call(channel, PROTO_SERVICE, "Plain", REQ + REQ_TAIL);
        Assertions.assertEquals(RESP + RESP_TAIL, response.value, "policy failure: the call succeeds, the payload stays hidden");
        awaitLogged("request message", 1);
        Assertions.assertFalse(capture.matching("request message").get(0).text().contains(REQ));
        cleanupServer();

        capture.records.clear();
        start(policy(0, 0), true);
        Msg open = call(channel, PROTO_SERVICE, "Open", "BOOM " + REQ_TAIL);
        Assertions.assertEquals(RESP + RESP_TAIL, open.value, "message conversion failure: the call still succeeds");
        awaitLogged("request logging failed", 1);
        Assertions.assertFalse(capture.all().contains(REQ_TAIL), "the failure log carries no payload");
    }

    // ---------------------------------------------------------------- server: LogSpecifier.noLog

    // Contract (as the REST loggers): noLog = true disables the request / response log entry of its target direction completely; this is
    // not the same as the hidden payload (maxEntityLogSize = 0), which keeps the entry with [hidden]. The ERROR status line of a failed
    // call is not a payload entry and stays (independent error diagnostics).
    //
    // The request entry is written in the server listener's onComplete, which may run after the client got its answer. An absence is
    // therefore asserted only after drain(): the server and its executors are shut down and terminated, so every queued listener
    // callback has run. A positive-control call on the same server shows that the entries written in those callbacks are captured.

    private static final String CONTROL = "CTRL-PAYLOAD-5e0f";

    private void controlCall() {
        Assertions.assertEquals(RESP + RESP_TAIL, call(channel, PROTO_SERVICE, "Plain", CONTROL).value);
    }

    private void drain() throws InterruptedException {
        channel.shutdown();
        server.shutdown();
        Assertions.assertTrue(server.awaitTermination(10, TimeUnit.SECONDS));
        for (ExecutorService executor : new ExecutorService[] { serverExecutor, asyncExecutor }) {
            executor.shutdown();
            Assertions.assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private List<Rec> entries(String bareMethod, String direction) {
        return capture.matching("].[" + bareMethod + "] " + direction + " message");
    }

    /** The control call's entries are there (the capture sees the callbacks), with the payload or [hidden] as the global default says. */
    private void assertControlLogged(boolean open) {
        String all = capture.all();
        Assertions.assertEquals(1, entries("Plain", "request").size(), all);
        Assertions.assertEquals(1, entries("Plain", "response").size(), all);
        Assertions.assertTrue(entries("Plain", "request").get(0).text().contains(open ? CONTROL : "[hidden]"), all);
        Assertions.assertTrue(entries("Plain", "response").get(0).text().contains(open ? RESP + RESP_TAIL : "[hidden]"), all);
    }

    /** No request and no response entry of the method, and no payload text of a noLog call anywhere in the captured log. */
    private void assertNoEntries(String bareMethod) {
        String all = capture.all();
        Assertions.assertEquals(List.of(), entries(bareMethod, "request"), all);
        Assertions.assertEquals(List.of(), entries(bareMethod, "response"), all);
        // Coffee logs at its own JulLevel instances: compare the level value, not the Level instance
        Assertions.assertTrue(capture.records.stream()
                .noneMatch(r -> r.text().contains("].[" + bareMethod + "]") && r.level().intValue() == Level.INFO.intValue()), all);
        assertNoNoLogPayload();
    }

    /** The noLog calls send REQ; RESP may only appear in the entries of the positive-control call. */
    private void assertNoNoLogPayload() {
        String all = capture.all();
        Assertions.assertFalse(all.contains(REQ), all);
        Assertions.assertFalse(all.contains(REQ_TAIL), all);
        Assertions.assertFalse(all.contains(PayloadLogBufferMarker.TRUNCATED), all);
        Assertions.assertTrue(capture.records.stream().filter(r -> r.text().contains(RESP)).allMatch(r -> r.text().contains("].[Plain] response message")),
                all);
    }

    @Test
    @DisplayName("noLog = true on the error path: no request entry, no response entry; the ERROR status line (code, description, no payload) stays")
    void noLogErrorPath() throws Exception {
        start(policy(LogSpecifier.UNLIMIT, LogSpecifier.UNLIMIT), true);
        StatusRuntimeException e = Assertions.assertThrows(StatusRuntimeException.class,
                () -> call(channel, PROTO_SERVICE, "NoLogFail", REQ + REQ_TAIL));
        Assertions.assertEquals(Status.Code.FAILED_PRECONDITION, e.getStatus().getCode());
        controlCall();
        drain();
        assertControlLogged(true);
        String all = capture.all();
        Assertions.assertEquals(List.of(), entries("NoLogFail", "request"), all);
        Assertions.assertEquals(List.of(), entries("NoLogFail", "response"), all);
        List<Rec> errors = capture.matching("Error in processing GRPC call [" + PROTO_SERVICE + "].[NoLogFail]");
        Assertions.assertEquals(1, errors.size(), "independent error diagnostics stay: " + all);
        Assertions.assertEquals(Level.SEVERE, errors.get(0).level());
        Assertions.assertTrue(errors.get(0).text().contains("FAILED_PRECONDITION"), all);
        assertNoNoLogPayload();
    }

    @Test
    @DisplayName("noLog = true with the real MicroProfile configuration: hidden with the keys absent, and with explicit nonzero global sizes")
    void noLogWithRealConfiguration() throws Exception {
        RegisteredServiceMethodLogPolicy configured = new RegisteredServiceMethodLogPolicy(logConfig::serverRequestSize, logConfig::serverResponseSize);
        configured.register(PROTO_SERVICE, LogSvc.class);
        start(configured, true);

        // no configuration key: the hidden global default
        call(channel, PROTO_SERVICE, "NoLog", REQ + REQ_TAIL);
        controlCall();
        awaitLogged("].[Plain] request message", 1);
        awaitLogged("].[Plain] response message", 1);
        Assertions.assertEquals(0, Msg.CONVERSIONS.get(), "neither noLog nor hidden converts the payload to a string");

        // explicit global sizes: positive (100) for the request, unlimited for the response
        TestConfigSource.set(GrpcLogConfig.SERVER_REQUEST_SIZE_KEY, "100");
        TestConfigSource.set(GrpcLogConfig.SERVER_RESPONSE_SIZE_KEY, "-1");
        call(channel, PROTO_SERVICE, "NoLog", REQ + REQ_TAIL);
        controlCall();
        drain();

        String all = capture.all();
        List<Rec> controlRequests = entries("Plain", "request");
        List<Rec> controlResponses = entries("Plain", "response");
        Assertions.assertEquals(2, controlRequests.size(), all);
        Assertions.assertEquals(2, controlResponses.size(), all);
        Assertions.assertTrue(controlRequests.stream().anyMatch(r -> r.text().contains("[hidden]")), "control without keys: hidden: " + all);
        Assertions.assertTrue(controlRequests.stream().anyMatch(r -> r.text().contains(CONTROL)), "control: the configuration is read: " + all);
        Assertions.assertTrue(controlResponses.stream().anyMatch(r -> r.text().contains(RESP + RESP_TAIL)), all);
        assertNoEntries("NoLog");
    }

    @Test
    @DisplayName("client cancel of a bidi call: the request entry is written on onCancel (hidden payload, one part), none for the noLog method")
    void clientCancelLogsRequestEntry() throws Exception {
        start(policy(LogSpecifier.UNLIMIT, LogSpecifier.UNLIMIT), true);
        for (String name : List.of("Stream", "NoLogStream")) {
            java.util.concurrent.CountDownLatch received = new java.util.concurrent.CountDownLatch(1);
            io.grpc.ClientCall<Msg, Msg> clientCall = channel.newCall(method(PROTO_SERVICE, name, MethodDescriptor.MethodType.BIDI_STREAMING),
                    CallOptions.DEFAULT);
            clientCall.start(new io.grpc.ClientCall.Listener<Msg>() {
                @Override
                public void onMessage(Msg message) {
                    received.countDown();
                }
            }, new Metadata());
            clientCall.request(1);
            clientCall.sendMessage(new Msg(REQ + REQ_TAIL));
            Assertions.assertTrue(received.await(10, TimeUnit.SECONDS));
            clientCall.cancel("test cancel", null);
        }
        awaitLogged("].[Stream] request message onCancel", 1);
        drain();
        String all = capture.all();
        Assertions.assertEquals(1, capture.matching("].[Stream] request message onCancel").size(), all);
        Assertions.assertTrue(capture.matching("].[Stream] request message onCancel").get(0).text().contains("in [1] parts"), all);
        Assertions.assertEquals(List.of(), capture.matching("].[NoLogStream] request message"), all);
    }

    private void cleanupServer() throws InterruptedException {
        channel.shutdownNow();
        server.shutdownNow();
        Assertions.assertTrue(server.awaitTermination(10, TimeUnit.SECONDS));
        serverExecutor.shutdownNow();
        asyncExecutor.shutdownNow();
    }

    // ---------------------------------------------------------------- client

    private Channel clientChannel(IntSupplier requestSize, IntSupplier responseSize) {
        return ClientInterceptors.intercept(channel, new CoffeeClientResponseLogInterceptor(o -> responseSize.getAsInt()),
                new CoffeeClientRequestLogInterceptor(o -> requestSize.getAsInt()));
    }

    @Test
    @DisplayName("client with a positive size: the payload is logged truncated, the response arrives intact (listener forwarding), the close status is logged")
    void clientTruncated() throws Exception {
        start(policy(0, 0), false);
        Msg response = call(clientChannel(() -> 30, () -> 30), PROTO_SERVICE, "Plain", REQ + REQ_TAIL);
        Assertions.assertEquals(RESP + RESP_TAIL, response.value);
        String all = capture.all();
        Assertions.assertTrue(all.contains("REQ-SENTINEL-"), all);
        Assertions.assertTrue(all.contains("RESP-SENTINEL-"), all);
        Assertions.assertFalse(all.contains(REQ_TAIL), "request text beyond the limit is cut: " + all);
        Assertions.assertFalse(all.contains(RESP_TAIL), "response text beyond the limit is cut: " + all);
        Assertions.assertEquals(1, capture.matching("Received status on close").size(), all);
        Assertions.assertTrue(capture.matching("Received status on close").get(0).text().contains("OK"), all);
    }

    /** Local alias of the suffix constant, to keep the assertion readable. */
    private static final class PayloadLogBufferMarker {
        static final String TRUNCATED = hu.icellmobilsoft.coffee.grpc.core.log.PayloadLogBuffer.TRUNCATED;
    }
}
