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

import jakarta.enterprise.inject.spi.Prioritized;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import hu.icellmobilsoft.coffee.grpc.base.context.GrpcContextKeys;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextAttacher;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextPropagator;
import hu.icellmobilsoft.coffee.grpc.core.context.Scope;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;

/**
 * Coffee context interceptor ({@link GrpcInterceptorOrder#CONTEXT}): above the log interceptors and the error interceptor, so the call context is
 * active while they run.
 * <p>
 * In {@code interceptCall} every {@link GrpcContextPropagator#extract} builds the call {@link Context} (in descending priority order; a failing
 * propagator is logged and skipped). The result is stored under {@link GrpcContextKeys#CALL_CONTEXT} <b>always</b>, also with an empty propagator
 * list ({@code coffee.grpc.propagation.enabled=false}): the {@link CoffeeErrorServerInterceptor} needs it. The downstream chain is invoked exactly
 * once, with the call context attached ({@link Contexts#interceptCall}), inside the {@link Scope} of the propagators; the same
 * {@link GrpcContextAttacher} scope surrounds every listener callback ({@code onMessage}, {@code onHalfClose}, {@code onReady}, {@code onCancel},
 * {@code onComplete}). Each scope is closed in {@code finally}, so the previous MDC values of the owned keys and the previous {@link Context} are
 * restored; nothing is cached between requests.
 * <p>
 * The outbound direction (asynchronous {@code sendMessage}/{@code close} from another thread) is not handled here: the {@link CoffeeErrorServerInterceptor}
 * captures the full {@link Context#current()} (including the {@link GrpcContextKeys#CALL_CONTEXT} of this interceptor) and attaches it around those
 * calls.
 * <p>
 * Not a CDI bean: the runtime integration creates it with the propagators.
 *
 * @author Coffee
 * @since 4.0.0
 */
public class CoffeeContextServerInterceptor implements ServerInterceptor, Prioritized {

    private static final Logger LOG = Logger.getLogger(CoffeeContextServerInterceptor.class);

    private final List<GrpcContextPropagator> propagators;

    /**
     * Creates the interceptor.
     *
     * @param propagators
     *            propagators, {@code null} or empty if the propagation is disabled
     */
    public CoffeeContextServerInterceptor(Collection<? extends GrpcContextPropagator> propagators) {
        this.propagators = propagators == null ? List.of() : List.copyOf(PrioritizedOrdering.sortDescending(propagators));
    }

    @Override
    public int getPriority() {
        return GrpcInterceptorOrder.CONTEXT;
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        Context callContext = extract(headers);
        Context context = callContext.withValue(GrpcContextKeys.CALL_CONTEXT, callContext);
        ServerCallHandler<ReqT, RespT> scoped = (c, h) -> {
            try (Scope scope = GrpcContextAttacher.attach(propagators, context)) {
                return next.startCall(c, h);
            }
        };
        ServerCall.Listener<ReqT> listener = Contexts.interceptCall(context, call, headers, scoped);
        return new ScopedListener<>(listener, propagators, context);
    }

    private Context extract(Metadata headers) {
        Context result = Context.current();
        for (GrpcContextPropagator propagator : propagators) {
            try {
                Context extended = propagator.extract(headers, result);
                if (extended != null) {
                    result = extended;
                }
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable e) {
                LOG.warn("gRPC context propagator [" + propagator.getClass().getName() + "] extract failed, skipped", e);
            }
        }
        return result;
    }

    /**
     * Listener wrapper: every callback runs inside the propagator scope of the call.
     */
    static final class ScopedListener<ReqT> extends ForwardingServerCallListener.SimpleForwardingServerCallListener<ReqT> {

        private final List<GrpcContextPropagator> propagators;
        private final Context context;

        ScopedListener(ServerCall.Listener<ReqT> delegate, List<GrpcContextPropagator> propagators, Context context) {
            super(delegate);
            this.propagators = propagators;
            this.context = context;
        }

        @Override
        public void onMessage(ReqT message) {
            try (Scope scope = GrpcContextAttacher.attach(propagators, context)) {
                super.onMessage(message);
            }
        }

        @Override
        public void onHalfClose() {
            try (Scope scope = GrpcContextAttacher.attach(propagators, context)) {
                super.onHalfClose();
            }
        }

        @Override
        public void onReady() {
            try (Scope scope = GrpcContextAttacher.attach(propagators, context)) {
                super.onReady();
            }
        }

        @Override
        public void onCancel() {
            try (Scope scope = GrpcContextAttacher.attach(propagators, context)) {
                super.onCancel();
            }
        }

        @Override
        public void onComplete() {
            try (Scope scope = GrpcContextAttacher.attach(propagators, context)) {
                super.onComplete();
            }
        }
    }
}
