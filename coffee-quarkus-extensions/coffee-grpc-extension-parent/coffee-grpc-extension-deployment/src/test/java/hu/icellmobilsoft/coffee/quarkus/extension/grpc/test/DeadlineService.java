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
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import jakarta.inject.Inject;

import io.grpc.BindableService;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.Context;
import io.grpc.Deadline;
import io.grpc.ServerServiceDefinition;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;
import io.quarkus.grpc.GrpcClient;
import io.quarkus.grpc.GrpcService;
import io.smallrye.common.annotation.Blocking;
import io.smallrye.mutiny.Uni;

/**
 * Deadline test service: every method answers with {@link DeadlineGrpc#probe()} texts of the {@code io.grpc.Context} it runs in.
 *
 * @author Coffee
 * @since 4.0.0
 */
@GrpcService
public class DeadlineService implements BindableService {

    /** Results of the {@link DeadlineGrpc#WAIT} method, one per call. */
    public static final BlockingQueue<String> WAITS = new LinkedBlockingQueue<>();

    /** Contexts of the {@link DeadlineGrpc#WATCH} calls. */
    public static final BlockingQueue<Context> WATCHED = new LinkedBlockingQueue<>();

    /** Context states seen by the {@link DeadlineGrpc#CLOSE_PROBE} calls after the answer, one per call. */
    public static final BlockingQueue<String> CLOSED = new LinkedBlockingQueue<>();

    @Inject
    @GrpcClient("deadline")
    Channel downstream;

    @Override
    public ServerServiceDefinition bindService() {
        return ServerServiceDefinition.builder(DeadlineGrpc.SERVICE)
                .addMethod(DeadlineGrpc.PROBE, ServerCalls.asyncUnaryCall(this::probe))
                .addMethod(DeadlineGrpc.BLOCKING_PROBE, ServerCalls.asyncUnaryCall(this::blockingProbe))
                .addMethod(DeadlineGrpc.QUEUED_PROBE, ServerCalls.asyncUnaryCall(this::queuedProbe))
                .addMethod(DeadlineGrpc.MUTINY_PROBE,
                        ServerCalls.asyncUnaryCall((String request, StreamObserver<String> observer) -> io.quarkus.grpc.stubs.ServerCalls
                                .oneToOne(request, observer, null, this::mutinyProbe)))
                .addMethod(DeadlineGrpc.CHAIN, ServerCalls.asyncUnaryCall(this::chain))
                .addMethod(DeadlineGrpc.WAIT, ServerCalls.asyncUnaryCall(this::await))
                .addMethod(DeadlineGrpc.WATCH, ServerCalls.asyncUnaryCall(this::watch))
                .addMethod(DeadlineGrpc.CLOSE_PROBE, ServerCalls.asyncUnaryCall(this::closeProbe))
                .build();
    }

    /**
     * Event-loop probe.
     *
     * @param request
     *            ignored
     * @param observer
     *            response observer
     */
    public void probe(String request, StreamObserver<String> observer) {
        observer.onNext(DeadlineGrpc.probe());
        observer.onCompleted();
    }

    /**
     * Worker probe.
     *
     * @param request
     *            ignored
     * @param observer
     *            response observer
     */
    @Blocking
    public void blockingProbe(String request, StreamObserver<String> observer) {
        probe(request, observer);
    }

    /**
     * Worker probe, held on the worker by the {@link DeadlineGateInterceptor} before the Coffee interceptors.
     *
     * @param request
     *            ignored
     * @param observer
     *            response observer
     */
    @Blocking
    public void queuedProbe(String request, StreamObserver<String> observer) {
        probe(request, observer);
    }

    /**
     * Mutiny probe, evaluated in the method body.
     *
     * @param request
     *            ignored
     * @return probe
     */
    public Uni<String> mutinyProbe(String request) {
        return Uni.createFrom().item(DeadlineGrpc.probe());
    }

    /** Calls the downstream probe on the worker: request {@code inherit} (no own deadline) or {@code explicit:<ms>} (own call deadline). */
    @Blocking
    public void chain(String request, StreamObserver<String> observer) {
        String before = DeadlineGrpc.probe();
        CallOptions options = CallOptions.DEFAULT;
        if (request.startsWith("explicit:")) {
            options = options.withDeadline(Deadline.after(Long.parseLong(request.substring("explicit:".length())), TimeUnit.MILLISECONDS));
        }
        String down = ClientCalls.blockingUnaryCall(downstream, DeadlineGrpc.PROBE, options, "down");
        String after = DeadlineGrpc.probe();
        observer.onNext("r1=" + before + ";down=" + down + ";r2=" + after);
        observer.onCompleted();
    }

    /**
     * Waits (bounded) on the worker for the cancellation of the call {@code io.grpc.Context}, records what it saw and never answers.
     *
     * @param request
     *            ignored
     * @param observer
     *            response observer, not used
     */
    @Blocking
    public void await(String request, StreamObserver<String> observer) {
        Context context = Context.current();
        String start = DeadlineGrpc.probe();
        CountDownLatch cancelled = new CountDownLatch(1);
        context.addListener(c -> cancelled.countDown(), Runnable::run);
        boolean seen;
        try {
            seen = cancelled.await(20, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            seen = false;
        }
        Deadline deadline = context.getDeadline();
        Throwable cause = context.cancellationCause();
        WAITS.add("start=" + start + ";seen=" + seen + ";expired=" + (deadline == null ? "none" : deadline.isExpired()) + ";cause="
                + (cause == null ? "null" : cause.getClass().getName()) + ";thread=" + Thread.currentThread().getName());
    }

    /**
     * Hands the call {@code io.grpc.Context} to the test and never answers.
     *
     * @param request
     *            ignored
     * @param observer
     *            response observer, not used
     */
    public void watch(String request, StreamObserver<String> observer) {
        WATCHED.add(Context.current());
    }

    /**
     * Answers, then records whether the call {@code io.grpc.Context} is cancelled. On the worker the terminal listener callbacks wait for the
     * running handler, so only the close of the call can have cancelled it at that point.
     *
     * @param request
     *            ignored
     * @param observer
     *            response observer
     */
    @Blocking
    public void closeProbe(String request, StreamObserver<String> observer) {
        Context context = Context.current();
        observer.onNext("closed");
        observer.onCompleted();
        CLOSED.add("cancelled=" + context.isCancelled() + ",cause=" + context.cancellationCause());
    }
}
