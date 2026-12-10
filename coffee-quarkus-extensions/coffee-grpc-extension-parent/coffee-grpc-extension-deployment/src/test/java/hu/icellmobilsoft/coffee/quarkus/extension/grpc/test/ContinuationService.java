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
package hu.icellmobilsoft.coffee.quarkus.extension.grpc.test;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import hu.icellmobilsoft.coffee.grpc.api.metadata.IGrpcHeader;
import hu.icellmobilsoft.coffee.grpc.base.context.GrpcContextKeys;
import io.grpc.BindableService;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientInterceptors;
import io.grpc.Context;
import io.grpc.Deadline;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;
import io.quarkus.grpc.GlobalInterceptor;
import io.quarkus.grpc.GrpcClient;
import io.quarkus.grpc.GrpcService;
import io.smallrye.common.annotation.Blocking;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Vertx;

/**
 * Test service whose methods read the {@code io.grpc.Context} in the handler and again in an asynchronous continuation on the same Vert.x
 * duplicated context, outside any listener callback ({@code runOnContext}, Mutiny {@code emitOn}, a continuation scheduled from a
 * {@code @Blocking} worker), for unary calls. Only continuations on the duplicated context of the
 * call are covered: code submitted to an executor created by the application is outside what these fixtures show.
 *
 * @author Coffee
 * @since 4.0.0
 */
@GrpcService
public class ContinuationService implements BindableService {

    /** Proto service name. */
    public static final String SERVICE = "coffee.test.Continuation";

    /** Handler probe only (listener callback). Also the downstream target of the continuations. */
    public static final MethodDescriptor<String, String> SYNC = method("Sync", MethodDescriptor.MethodType.UNARY);

    /** Event-loop handler, then a {@code runOnContext} continuation; the request selects the downstream call (see {@link #roc}). */
    public static final MethodDescriptor<String, String> ROC = method("Roc", MethodDescriptor.MethodType.UNARY);

    /** Mutiny method body, then a continuation emitted through {@code runOnContext}. */
    public static final MethodDescriptor<String, String> MUTINY_EMIT = method("MutinyEmit", MethodDescriptor.MethodType.UNARY);

    /** {@code @Blocking} handler, then a {@code runOnContext} continuation with a downstream call. */
    public static final MethodDescriptor<String, String> BLOCKING_ROC = method("BlockingRoc", MethodDescriptor.MethodType.UNARY);

    /** The continuation records its probe in {@link #FAILURES} and ends the call with {@code FAILED_PRECONDITION}. */
    public static final MethodDescriptor<String, String> FAIL = method("Fail", MethodDescriptor.MethodType.UNARY);

    /** The handler hands its Vert.x context to the test in {@link #HELD} and never answers. */
    public static final MethodDescriptor<String, String> HOLD = method("Hold", MethodDescriptor.MethodType.UNARY);

    /** Classes every test archive with this service needs. */
    public static final Class<?>[] SERVICE_CLASSES = { ContinuationService.class, ContinuationService.Held.class, ContinuationService.SidHeaders.class,
            EchoGrpc.StringMarshaller.class, EchoGrpc.PayloadStream.class };

    /** Continuation probes of the {@link #FAIL} calls. */
    public static final BlockingQueue<String> FAILURES = new LinkedBlockingQueue<>();

    /** Calls of the {@link #HOLD} method. */
    public static final BlockingQueue<Held> HELD = new LinkedBlockingQueue<>();

    /** {@code X-SID} header values received by the {@link #SYNC} method, one entry per call: the values joined with {@code |}. */
    public static final BlockingQueue<String> SYNC_SID_HEADERS = new LinkedBlockingQueue<>();

    @Inject
    @GrpcClient("continuation")
    Channel downstream;

    private static MethodDescriptor<String, String> method(String name, MethodDescriptor.MethodType type) {
        return MethodDescriptor.<String, String> newBuilder()
                .setType(type)
                .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE, name))
                .setRequestMarshaller(EchoGrpc.StringMarshaller.INSTANCE)
                .setResponseMarshaller(EchoGrpc.StringMarshaller.INSTANCE)
                .build();
    }

    /**
     * Probe of the current {@code io.grpc.Context}.
     *
     * @return {@code dl=<remaining nanoseconds>|none,cc=present|none,sid=..,cancelled=..}
     */
    public static String probe() {
        Context context = Context.current();
        Deadline deadline = context.getDeadline();
        return "dl=" + (deadline == null ? "none" : String.valueOf(deadline.timeRemaining(TimeUnit.NANOSECONDS))) + ",cc="
                + (GrpcContextKeys.CALL_CONTEXT.get() == null ? "none" : "present") + ",sid=" + GrpcContextKeys.SESSION_ID.get() + ",cancelled="
                + context.isCancelled();
    }

    /**
     * Remaining time of a {@link #probe()} text.
     *
     * @param probe
     *            probe text
     * @return remaining nanoseconds, {@code null} if the probe saw no deadline
     */
    public static Long remainingNanos(String probe) {
        for (String field : probe.split(",")) {
            if (field.startsWith("dl=")) {
                String value = field.substring("dl=".length());
                return "none".equals(value) ? null : Long.valueOf(value);
            }
        }
        throw new IllegalArgumentException("no deadline probe in: " + probe);
    }

    @Override
    public ServerServiceDefinition bindService() {
        return ServerServiceDefinition.builder(SERVICE)
                .addMethod(SYNC, ServerCalls.asyncUnaryCall(this::sync))
                .addMethod(ROC, ServerCalls.asyncUnaryCall(this::roc))
                .addMethod(MUTINY_EMIT,
                        ServerCalls.asyncUnaryCall((String request, StreamObserver<String> observer) -> io.quarkus.grpc.stubs.ServerCalls
                                .oneToOne(request, observer, null, this::mutinyEmit)))
                .addMethod(BLOCKING_ROC, ServerCalls.asyncUnaryCall(this::blockingRoc))
                .addMethod(FAIL, ServerCalls.asyncUnaryCall(this::fail))
                .addMethod(HOLD, ServerCalls.asyncUnaryCall(this::hold))
                .build();
    }

    /**
     * Handler probe.
     *
     * @param request
     *            ignored
     * @param observer
     *            response observer
     */
    public void sync(String request, StreamObserver<String> observer) {
        observer.onNext("h=" + probe());
        observer.onCompleted();
    }

    /**
     * Handler probe, then a {@code runOnContext} continuation that probes and, unless the request is {@code none}, calls {@link #SYNC} downstream
     * asynchronously: {@code inherit} (no own deadline), {@code explicit:<ms>} (own call deadline) or {@code sid:<value>} (explicit {@code X-SID}
     * metadata on the downstream call).
     */
    public void roc(String request, StreamObserver<String> observer) {
        String h = probe();
        Vertx.currentContext().runOnContext(v -> continueAsync(h, request, observer));
    }

    /** Worker probe, then a {@code runOnContext} continuation (see {@link #roc}). */
    @Blocking
    public void blockingRoc(String request, StreamObserver<String> observer) {
        String h = probe() + ",worker=" + !Thread.currentThread().getName().contains("eventloop");
        Vertx.currentContext().runOnContext(v -> continueAsync(h, request, observer));
    }

    private void continueAsync(String h, String request, StreamObserver<String> observer) {
        String c = probe();
        if ("none".equals(request)) {
            observer.onNext("h=" + h + ";c=" + c);
            observer.onCompleted();
            return;
        }
        CallOptions options = CallOptions.DEFAULT;
        Channel channel = downstream;
        if (request.startsWith("explicit:")) {
            options = options.withDeadline(Deadline.after(Long.parseLong(request.substring("explicit:".length())), TimeUnit.MILLISECONDS));
        } else if (request.startsWith("sid:")) {
            Metadata metadata = new Metadata();
            metadata.put(IGrpcHeader.HEADER_SID, request.substring("sid:".length()));
            channel = ClientInterceptors.intercept(downstream, MetadataUtils.newAttachHeadersInterceptor(metadata));
        }
        ClientCalls.asyncUnaryCall(channel.newCall(SYNC, options), "down", new StreamObserver<String>() {

            private String down;

            @Override
            public void onNext(String value) {
                down = value;
            }

            @Override
            public void onError(Throwable t) {
                observer.onError(t);
            }

            @Override
            public void onCompleted() {
                observer.onNext("h=" + h + ";c=" + c + ";down=" + down.substring("h=".length()));
                observer.onCompleted();
            }
        });
    }

    /**
     * Mutiny method body probe, then a continuation emitted through {@code runOnContext} on the same duplicated context (the executor
     * pattern of the Quarkus gRPC security interceptor).
     *
     * @param request
     *            ignored
     * @return probes
     */
    public Uni<String> mutinyEmit(String request) {
        String h = probe();
        io.vertx.core.Context vertxContext = Vertx.currentContext();
        Executor onContext = command -> vertxContext.runOnContext(v -> command.run());
        return Uni.createFrom().item(request).emitOn(onContext).map(x -> "h=" + h + ";c=" + probe());
    }

    /**
     * Client streaming: handler probe; the request messages are only consumed; after the client half-closed, a {@code runOnContext}

    /**
     * Records the continuation probe and fails the call from the continuation.
     *
     * @param request
     *            ignored
     * @param observer
     *            response observer
     */
    public void fail(String request, StreamObserver<String> observer) {
        Vertx.currentContext().runOnContext(v -> {
            FAILURES.add(probe());
            observer.onError(Status.FAILED_PRECONDITION.withDescription("continuation failure").asRuntimeException());
        });
    }

    /**
     * Hands the Vert.x context of the call to the test and never answers.
     *
     * @param request
     *            ignored
     * @param observer
     *            response observer, not used
     */
    public void hold(String request, StreamObserver<String> observer) {
        CountDownLatch cancelled = new CountDownLatch(1);
        ((ServerCallStreamObserver<String>) observer).setOnCancelHandler(cancelled::countDown);
        HELD.add(new Held(Vertx.currentContext(), cancelled));
    }

    /**
     * A {@link #HOLD} call.
     *
     * @param vertxContext
     *            Vert.x (duplicated) context of the call
     * @param cancelled
     *            counted down by the cancel handler of the call
     */
    public record Held(io.vertx.core.Context vertxContext, CountDownLatch cancelled) {
    }

    /**
     * Records the {@code X-SID} headers the {@link #SYNC} method receives.
     */
    @ApplicationScoped
    @GlobalInterceptor
    public static class SidHeaders implements ServerInterceptor {

        @Override
        public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
            if (SYNC.getFullMethodName().equals(call.getMethodDescriptor().getFullMethodName())) {
                Iterable<String> values = headers.getAll(IGrpcHeader.HEADER_SID);
                SYNC_SID_HEADERS.add(values == null ? "" : String.join("|", values));
            }
            return next.startCall(call, headers);
        }
    }
}
