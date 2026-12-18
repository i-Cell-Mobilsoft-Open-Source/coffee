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
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import jakarta.enterprise.inject.spi.Prioritized;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextPropagator;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;

/**
 * Coffee client context interceptor ({@link GrpcInterceptorOrder#CONTEXT}): writes the current context into the outgoing request headers.
 * <p>
 * The propagators run in {@code start} (the headers are not sent before), in descending priority order. A propagator writes only the keys that are
 * not present yet, so a header set explicitly by the caller (or by an earlier interceptor) is never overwritten and the Coffee interceptor never adds
 * a second value to a key. The source is the gRPC {@link io.grpc.Context} first and, where the propagator defines it, the MDC (see
 * {@link GrpcContextPropagator#inject}). A propagator that throws is logged and skipped; the keys it had already added are removed again, the
 * other headers stay untouched.
 * <p>
 * Not a CDI bean: the runtime integration creates it with the propagators ({@code null} or empty when the propagation is disabled).
 *
 * @author Coffee
 * @since 4.0.0
 */
public class CoffeeContextClientInterceptor implements ClientInterceptor, Prioritized {

    private static final Logger LOG = Logger.getLogger(CoffeeContextClientInterceptor.class);

    private final List<GrpcContextPropagator> propagators;

    /**
     * Creates the interceptor.
     *
     * @param propagators
     *            propagators, {@code null} or empty if the propagation is disabled
     */
    public CoffeeContextClientInterceptor(Collection<? extends GrpcContextPropagator> propagators) {
        this.propagators = propagators == null ? List.of() : List.copyOf(PrioritizedOrdering.sortDescending(propagators));
    }

    @Override
    public int getPriority() {
        return GrpcInterceptorOrder.CONTEXT;
    }

    @Override
    public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method, CallOptions callOptions, Channel next) {
        ClientCall<ReqT, RespT> call = next.newCall(method, callOptions);
        if (propagators.isEmpty()) {
            return call;
        }
        return new ForwardingClientCall.SimpleForwardingClientCall<>(call) {

            @Override
            public void start(Listener<RespT> responseListener, Metadata headers) {
                inject(headers);
                super.start(responseListener, headers);
            }
        };
    }

    private void inject(Metadata headers) {
        for (GrpcContextPropagator propagator : propagators) {
            Set<String> before = new HashSet<>(headers.keys());
            try {
                propagator.inject(headers);
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable e) {
                LOG.warn("gRPC context propagator [" + propagator.getClass().getName() + "] inject failed, skipped", e);
                removeAddedKeys(headers, before);
            }
        }
    }

    private static void removeAddedKeys(Metadata headers, Set<String> before) {
        for (String name : new HashSet<>(headers.keys())) {
            if (before.contains(name)) {
                continue;
            }
            if (name.endsWith(Metadata.BINARY_HEADER_SUFFIX)) {
                headers.discardAll(Metadata.Key.of(name, Metadata.BINARY_BYTE_MARSHALLER));
            } else {
                headers.discardAll(Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER));
            }
        }
    }
}
