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

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.spi.Prioritized;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcGlobalInterceptor;
import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextPropagator;
import io.grpc.Context;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;

/**
 * Failing application components for the containment tests, each triggered by its own request header.
 *
 * @author Coffee
 * @since 4.0.0
 */
public final class ThrowingInterceptors {

    /** Fails {@link UserInterceptor} ({@code USER_DEFAULT}, above the Coffee error interceptor). */
    public static final Metadata.Key<String> USER = Metadata.Key.of("x-fail-user", Metadata.ASCII_STRING_MARSHALLER);

    /** Fails {@link FailingPropagator#extract}. */
    public static final Metadata.Key<String> PROPAGATOR = Metadata.Key.of("x-fail-propagator", Metadata.ASCII_STRING_MARSHALLER);

    private ThrowingInterceptors() {
    }

    /** Application interceptor above the Coffee error interceptor, throwing in {@code interceptCall}. */
    @ApplicationScoped
    @GrpcGlobalInterceptor
    public static class UserInterceptor implements ServerInterceptor, Prioritized {

        @Override
        public int getPriority() {
            return GrpcInterceptorOrder.USER_DEFAULT;
        }

        @Override
        public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                ServerCallHandler<ReqT, RespT> next) {
            if (headers.containsKey(USER)) {
                throw new IllegalStateException("user interceptor failure");
            }
            return next.startCall(call, headers);
        }
    }

    /** Propagator failing in {@code extract}. */
    @ApplicationScoped
    public static class FailingPropagator implements GrpcContextPropagator {

        @Override
        public Context extract(Metadata incoming, Context current) {
            if (incoming.containsKey(PROPAGATOR)) {
                throw new IllegalStateException("propagator failure");
            }
            return current;
        }

        @Override
        public void inject(Metadata outgoing) {
            // nothing to propagate
        }
    }
}
