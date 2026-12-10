/*-
 * #%L
 * Coffee
 * %%
 * Copyright (C) 2020 - 2024 i-Cell Mobilsoft Zrt.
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
package hu.icellmobilsoft.coffee.grpc.traces.telemetry;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.Prioritized;
import jakarta.inject.Inject;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcGlobalInterceptor;
import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.grpc.v1_6.GrpcTelemetry;

/**
 * Produces the gRPC telemetry server interceptor as a {@code @GrpcGlobalInterceptor} with the fixed WildFly tracing priority
 * ({@link GrpcInterceptorOrder#WILDFLY_TRACING}, outermost). The client side is produced by {@link GrpcClientTelemetryInterceptor}.
 *
 * @author czenczl
 * @since 2.5.0
 *
 */
@ApplicationScoped
public class GrpcServerTelemetryProducer {

    @Inject
    private OpenTelemetry openTelemetry;

    /**
     * Default constructor, constructs a new object.
     */
    public GrpcServerTelemetryProducer() {
        super();
    }

    /**
     * Returns a new {@link ServerInterceptor} to instrument gRPC calls
     * 
     * @return the server interceptor
     */
    @Produces
    @Dependent
    @GrpcGlobalInterceptor
    public ServerInterceptor produceServerInterceptor() {
        GrpcTelemetry grpcTelemetry = GrpcTelemetry.create(openTelemetry);
        return new TracingServerInterceptor(grpcTelemetry.newServerInterceptor());
    }

    /**
     * The OpenTelemetry interceptor with the priority the WildFly server registry reads through {@link Prioritized}.
     */
    private static final class TracingServerInterceptor implements ServerInterceptor, Prioritized {

        private final ServerInterceptor delegate;

        private TracingServerInterceptor(ServerInterceptor delegate) {
            this.delegate = delegate;
        }

        @Override
        public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                ServerCallHandler<ReqT, RespT> next) {
            return delegate.interceptCall(call, headers, next);
        }

        @Override
        public int getPriority() {
            return GrpcInterceptorOrder.WILDFLY_TRACING;
        }
    }
}
