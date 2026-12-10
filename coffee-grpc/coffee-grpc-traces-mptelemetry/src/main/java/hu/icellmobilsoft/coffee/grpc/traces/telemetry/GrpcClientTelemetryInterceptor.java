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
package hu.icellmobilsoft.coffee.grpc.traces.telemetry;

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.spi.Prioritized;
import jakarta.inject.Inject;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcGlobalInterceptor;
import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.MethodDescriptor;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.grpc.v1_6.GrpcTelemetry;

/**
 * OpenTelemetry gRPC client tracing as a {@link GrpcGlobalInterceptor}: the OpenTelemetry interceptor itself is not {@link Prioritized}, so
 * this class gives it the outermost WildFly tracing slot. The server side is {@link GrpcServerTelemetryProducer}.
 *
 * @since 4.0.0
 */
@GrpcGlobalInterceptor
@Dependent
public class GrpcClientTelemetryInterceptor implements ClientInterceptor, Prioritized {

    @Inject
    private OpenTelemetry openTelemetry;

    private ClientInterceptor delegate;

    /**
     * Default constructor, constructs a new object.
     */
    public GrpcClientTelemetryInterceptor() {
        super();
    }

    /**
     * Creates the OpenTelemetry client interceptor.
     */
    @PostConstruct
    void init() {
        delegate = GrpcTelemetry.create(openTelemetry).newClientInterceptor();
    }

    @Override
    public int getPriority() {
        return GrpcInterceptorOrder.WILDFLY_TRACING;
    }

    @Override
    public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method, CallOptions callOptions, Channel next) {
        return delegate.interceptCall(method, callOptions, next);
    }
}
