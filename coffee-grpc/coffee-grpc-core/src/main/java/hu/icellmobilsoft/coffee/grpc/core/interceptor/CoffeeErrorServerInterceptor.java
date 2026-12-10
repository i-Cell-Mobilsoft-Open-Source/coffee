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

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.enterprise.inject.spi.Prioritized;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import hu.icellmobilsoft.coffee.grpc.base.context.GrpcContextKeys;
import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import hu.icellmobilsoft.coffee.grpc.base.exception.StatusResponse;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextAttacher;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextPropagator;
import hu.icellmobilsoft.coffee.grpc.core.context.Scope;
import hu.icellmobilsoft.coffee.grpc.core.exception.CoffeeUnmappedException;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.Context;
import io.grpc.ForwardingServerCall;
import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.StatusRuntimeException;

/**
 * Coffee error interceptor: the innermost server interceptor ({@link GrpcInterceptorOrder#ERROR}); it maps every exception of the service to a gRPC
 * status with the {@link ExceptionHandler}.
 * <p>
 * Covered paths: an exception of {@code next.startCall}, of the listener callbacks ({@code onMessage}, {@code onHalfClose}, {@code onReady}), and
 * {@code ServerCall.close} with a non-status failure: an {@code UNKNOWN} status without description whose cause is not a status exception (this is
 * what {@code StreamObserver.onError(e)} produces for a non-status {@code e}). A {@link CoffeeUnmappedException} cause is unwrapped and its original
 * exception is mapped. Any other non-{@code OK} close (for example the status of a {@link StatusException}/{@link StatusRuntimeException} that
 * {@code onError} found in the cause chain, or an {@code UNKNOWN} without cause) is not mapped: it goes through
 * {@link ExceptionHandler#passThrough(Status, Metadata)}, the same rule a thrown status exception gets (in production: code kept, generic
 * description, no trailers). An {@code OK} close is forwarded unchanged.
 * <p>
 * Terminal ownership: every terminal path acquires the ownership of the call with one atomic compare-and-set before any mapping. Consequently at
 * most one mapping side effect and at most one delegate close happen per call. A cancellation observed before the claim ({@code onCancel} or
 * {@code isCancelled()}) suppresses mapping: a later failure is neither mapped nor closed, but the first later close of the service is still
 * forwarded once (with the pass-through rule), so the interceptors above this one observe it. A transport cancellation that arrives after the
 * claim is not synchronized: the owner then maps once and closes an already cancelled call. If the {@link ExceptionHandler} fails, the call is closed with a plain {@code INTERNAL} without
 * description. When {@code next.startCall} fails, it is not retried, the call is closed (unless the downstream already closed it) and a no-op
 * listener is returned.
 * <p>
 * Context: the full {@link Context#current()} and the request {@link Metadata} are captured in {@code interceptCall} (they include the keys of
 * intermediate interceptors). Mapping, {@code sendMessage} and the delegate {@code close} run with the captured context attached and, if a
 * {@link GrpcContextKeys#CALL_CONTEXT} is present, inside the {@link Scope} of the {@link GrpcContextPropagator}s (context attach encloses the
 * propagator scope; both are restored in {@code finally}). Without {@code CALL_CONTEXT} no propagator is attached
 * and the {@link ExceptionHandler} reads the language from the captured request metadata. The ambient MDC is never used as a source.
 * <p>
 * Not a CDI bean: the runtime integration (WildFly interceptor registry, Quarkus adapter) creates it with its dependencies.
 *
 * @author Coffee
 * @since 4.0.0
 */
public class CoffeeErrorServerInterceptor implements ServerInterceptor, Prioritized {

    private static final Logger LOG = Logger.getLogger(CoffeeErrorServerInterceptor.class);

    private static final int OPEN = 0;
    private static final int OWNED = 1;
    private static final int CANCELLED = 2;
    private static final int CANCELLED_CLOSED = 3;

    private final ExceptionHandler exceptionHandler;
    private final List<GrpcContextPropagator> propagators;

    /**
     * Creates the interceptor.
     *
     * @param exceptionHandler
     *            exception handler, not null
     * @param propagators
     *            context propagators applied on the outbound path when a {@link GrpcContextKeys#CALL_CONTEXT} is present; may be {@code null}
     */
    public CoffeeErrorServerInterceptor(ExceptionHandler exceptionHandler, Collection<? extends GrpcContextPropagator> propagators) {
        this.exceptionHandler = Objects.requireNonNull(exceptionHandler, "exceptionHandler");
        this.propagators = propagators == null ? List.of() : List.copyOf(PrioritizedOrdering.sortDescending(propagators));
    }

    @Override
    public int getPriority() {
        return GrpcInterceptorOrder.ERROR;
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        GuardedCall<ReqT, RespT> guarded;
        try {
            guarded = new GuardedCall<>(call, headers, Context.current());
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable prepFailure) {
            // own preparation failure: continue once without the captured call context
            LOG.warn("Coffee gRPC error interceptor preparation failed, the call continues without captured context", prepFailure);
            guarded = new GuardedCall<>(call, headers, null);
        }
        ServerCall.Listener<ReqT> listener;
        try {
            listener = next.startCall(guarded, headers);
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable startFailure) {
            // downstream invocation failure: never retried; closed (unless the downstream already closed), no-op listener
            guarded.terminate(startFailure);
            return new ServerCall.Listener<>() {
            };
        }
        return new GuardedListener<>(listener, guarded);
    }

    /**
     * Whether a close status is a non-status failure that still has to be mapped.
     */
    static boolean isUnmappedFailure(Status status) {
        Throwable cause = status.getCause();
        return status.getCode() == Status.Code.UNKNOWN && status.getDescription() == null && cause != null && !(cause instanceof StatusException)
                && !(cause instanceof StatusRuntimeException);
    }

    /**
     * {@link ServerCall} wrapper owning the terminal state of one call.
     */
    final class GuardedCall<ReqT, RespT> extends ForwardingServerCall.SimpleForwardingServerCall<ReqT, RespT> {

        private final AtomicInteger state = new AtomicInteger(OPEN);
        private final Metadata headers;
        private final Context captured;
        private final boolean callContextPresent;

        GuardedCall(ServerCall<ReqT, RespT> delegate, Metadata headers, Context captured) {
            super(delegate);
            this.headers = headers;
            this.captured = captured;
            this.callContextPresent = captured != null && GrpcContextKeys.CALL_CONTEXT.get(captured) != null;
        }

        @Override
        public void close(Status status, Metadata trailers) {
            if (isUnmappedFailure(status)) {
                Throwable cause = status.getCause();
                Throwable original = cause instanceof CoffeeUnmappedException marker && marker.getOriginal() != null ? marker.getOriginal() : cause;
                terminate(original);
                return;
            }
            observeCancelIfCancelled();
            if (!claim() && !state.compareAndSet(CANCELLED, CANCELLED_CLOSED)) {
                LOG.debug("gRPC call already closed, close [{0}] ignored", status.getCode());
                return;
            }
            runInCallContext(() -> {
                StatusResponse response = passThrough(status, trailers);
                delegateClose(response.getStatus(), response.getMetadata());
            });
        }

        @Override
        public void sendMessage(RespT message) {
            runInCallContext(() -> super.sendMessage(message));
        }

        /**
         * Maps the failure and closes the call, if this attempt wins the terminal ownership.
         */
        void terminate(Throwable failure) {
            observeCancelIfCancelled();
            if (!claim()) {
                LOG.warn("Exception after the gRPC call was closed or cancelled, not mapped", failure);
                return;
            }
            runInCallContext(() -> {
                StatusResponse response = map(failure);
                delegateClose(response.getStatus(), response.getMetadata());
            });
        }

        void observeCancel() {
            state.compareAndSet(OPEN, CANCELLED);
        }

        private void observeCancelIfCancelled() {
            boolean cancelled;
            try {
                cancelled = delegate().isCancelled();
            } catch (RuntimeException e) {
                cancelled = false;
            }
            if (cancelled) {
                observeCancel();
            }
        }

        private boolean claim() {
            return state.compareAndSet(OPEN, OWNED);
        }

        private StatusResponse map(Throwable failure) {
            try {
                StatusResponse response = exceptionHandler.handle(captured, headers, failure);
                if (response != null) {
                    return response;
                }
                LOG.error("ExceptionHandler returned null, closing with INTERNAL", failure);
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable handlerFailure) {
                LOG.error("ExceptionHandler failed, closing with INTERNAL", handlerFailure);
            }
            return StatusResponse.of(Status.INTERNAL, new Metadata());
        }

        private StatusResponse passThrough(Status status, Metadata trailers) {
            if (status.isOk()) {
                return StatusResponse.of(status, trailers);
            }
            try {
                StatusResponse response = exceptionHandler.passThrough(status, trailers);
                if (response != null) {
                    return response;
                }
                LOG.error("ExceptionHandler pass-through returned null, closing with the bare status code [{0}]", status.getCode());
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable handlerFailure) {
                LOG.error("ExceptionHandler pass-through failed, closing with the bare status code", handlerFailure);
            }
            return StatusResponse.of(Status.fromCode(status.getCode()), new Metadata());
        }

        private void delegateClose(Status status, Metadata trailers) {
            try {
                delegate().close(status, trailers);
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable e) {
                // for example the transport or a downstream interceptor already closed the call
                LOG.debug("gRPC call close failed (already closed or cancelled)", e);
            }
        }

        private void runInCallContext(Runnable action) {
            Context previous = captured == null ? null : captured.attach();
            try (Scope scope = callContextPresent ? GrpcContextAttacher.attach(propagators, captured) : Scope.NOOP) {
                action.run();
            } finally {
                if (captured != null) {
                    captured.detach(previous);
                }
            }
        }
    }

    /**
     * Listener wrapper mapping the exceptions of the service callbacks.
     */
    static final class GuardedListener<ReqT> extends ForwardingServerCallListener.SimpleForwardingServerCallListener<ReqT> {

        private final CoffeeErrorServerInterceptor.GuardedCall<ReqT, ?> call;

        GuardedListener(ServerCall.Listener<ReqT> delegate, CoffeeErrorServerInterceptor.GuardedCall<ReqT, ?> call) {
            super(delegate);
            this.call = call;
        }

        @Override
        public void onMessage(ReqT message) {
            try {
                super.onMessage(message);
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable t) {
                call.terminate(t);
            }
        }

        @Override
        public void onHalfClose() {
            try {
                super.onHalfClose();
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable t) {
                call.terminate(t);
            }
        }

        @Override
        public void onReady() {
            try {
                super.onReady();
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable t) {
                call.terminate(t);
            }
        }

        @Override
        public void onCancel() {
            call.observeCancel();
            try {
                super.onCancel();
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable t) {
                LOG.warn("Exception in gRPC onCancel, ignored", t);
            }
        }

        @Override
        public void onComplete() {
            try {
                super.onComplete();
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable t) {
                LOG.warn("Exception in gRPC onComplete, ignored", t);
            }
        }
    }
}
