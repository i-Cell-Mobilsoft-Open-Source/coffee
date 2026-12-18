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
package hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor;

import java.util.List;

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.spi.Prioritized;
import jakarta.inject.Inject;

import hu.icellmobilsoft.coffee.grpc.core.config.GrpcPropagationConfig;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextPropagator;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeContextServerInterceptor;
import io.grpc.Context;
import io.grpc.Deadline;
import io.grpc.ForwardingServerCall;
import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.quarkus.grpc.GlobalInterceptor;
import io.vertx.core.Vertx;

/**
 * Quarkus global server interceptor bean of the core {@link CoffeeContextServerInterceptor}.
 * <p>
 * The core interceptor is not a CDI bean; this adapter creates it with the {@link GrpcContextPropagator} beans (none if
 * {@code coffee.grpc.propagation.enabled=false}) and delegates to it with the same priority. On the unified (Vert.x) server it also puts the
 * inbound deadline read by the {@link QuarkusInboundDeadlineServerInterceptor} into the call context.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
@GlobalInterceptor
public class QuarkusCoffeeContextServerInterceptor implements ServerInterceptor, Prioritized {

    @Inject
    @Any
    private Instance<GrpcContextPropagator> propagators;

    @Inject
    private GrpcPropagationConfig propagationConfig;

    @Inject
    private Vertx vertx;

    private CoffeeContextServerInterceptor delegate;

    /**
     * Default constructor, constructs a new object.
     */
    public QuarkusCoffeeContextServerInterceptor() {
        super();
    }

    @PostConstruct
    void init() {
        delegate = new CoffeeContextServerInterceptor(propagationConfig.isEnabled() ? propagators.stream().toList() : List.of());
    }

    @Override
    public int getPriority() {
        return delegate.getPriority();
    }

    /**
     * Delegates to the core interceptor. If the {@link QuarkusInboundDeadlineServerInterceptor} found an inbound deadline, the core interceptor
     * builds the call context on top of a context with that deadline (an earlier deadline of the current context is kept), so the service and
     * the client calls it makes see the remaining time. The deadline context is cancelled when the call ends (the server closes the call, or
     * {@code onComplete} or {@code onCancel}), which also releases its expiry timer, or at the latest by that timer when the deadline expires.
     * <p>
     * The scope is closed by detaching the call context (built on the deadline context) and not the bare deadline context. Quarkus stores the
     * {@code io.grpc.Context} of a call in its Vert.x duplicated context and ignores a restore to {@code ROOT} there, so the context that is
     * current at that point stays visible to the asynchronous continuations of the call (for example {@code runOnContext}, Mutiny
     * {@code emitOn}, a secured method after the identity is resolved). With this order that is the full call context (deadline and Coffee
     * keys), as on a call without a deadline; with the default thread-local storage the previous context is restored.
     */
    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        Deadline deadline = call.getAttributes().get(QuarkusInboundDeadlineServerInterceptor.INBOUND_DEADLINE);
        if (deadline == null) {
            return delegate.interceptCall(call, headers, next);
        }
        Context.CancellableContext deadlineContext = Context.current().withDeadline(deadline, vertx.nettyEventLoopGroup());
        CallContextCapture<ReqT, RespT> capture = new CallContextCapture<>(next, deadlineContext);
        Context previous = deadlineContext.attach();
        ServerCall.Listener<ReqT> listener;
        try {
            listener = delegate.interceptCall(new DeadlineContextCall<>(call, deadlineContext), headers, capture);
        } catch (RuntimeException | Error e) {
            deadlineContext.cancel(null);
            throw e;
        } finally {
            // the deadline context is current again after the core interceptor: swap in the call context built on it (the deadline context
            // itself if the chain was not started), then restore the previous one
            Context callContext = capture.callContext;
            callContext.attach();
            callContext.detach(previous);
        }
        return new DeadlineContextListener<>(listener, deadlineContext);
    }

    /**
     * Remembers the call context that the core interceptor attached when it starts the rest of the chain.
     */
    private static final class CallContextCapture<ReqT, RespT> implements ServerCallHandler<ReqT, RespT> {

        private final ServerCallHandler<ReqT, RespT> next;

        private Context callContext;

        CallContextCapture(ServerCallHandler<ReqT, RespT> next, Context initial) {
            this.next = next;
            this.callContext = initial;
        }

        @Override
        public ServerCall.Listener<ReqT> startCall(ServerCall<ReqT, RespT> call, Metadata headers) {
            callContext = Context.current();
            return next.startCall(call, headers);
        }
    }

    /**
     * Cancels the deadline context once the server has closed the call.
     */
    private static final class DeadlineContextCall<ReqT, RespT> extends ForwardingServerCall.SimpleForwardingServerCall<ReqT, RespT> {

        private final Context.CancellableContext deadlineContext;

        DeadlineContextCall(ServerCall<ReqT, RespT> delegate, Context.CancellableContext deadlineContext) {
            super(delegate);
            this.deadlineContext = deadlineContext;
        }

        @Override
        public void close(Status status, Metadata trailers) {
            try {
                super.close(status, trailers);
            } finally {
                deadlineContext.cancel(null);
            }
        }
    }

    /**
     * Cancels the deadline context after the terminal callback of the call.
     */
    private static final class DeadlineContextListener<ReqT> extends ForwardingServerCallListener.SimpleForwardingServerCallListener<ReqT> {

        private final Context.CancellableContext deadlineContext;

        DeadlineContextListener(ServerCall.Listener<ReqT> delegate, Context.CancellableContext deadlineContext) {
            super(delegate);
            this.deadlineContext = deadlineContext;
        }

        @Override
        public void onComplete() {
            try {
                super.onComplete();
            } finally {
                deadlineContext.cancel(null);
            }
        }

        @Override
        public void onCancel() {
            try {
                super.onCancel();
            } finally {
                deadlineContext.cancel(null);
            }
        }
    }
}
