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

import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcPropagationConfig;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextPropagator;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeErrorServerInterceptor;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.quarkus.grpc.GlobalInterceptor;

/**
 * Quarkus global server interceptor bean of the core {@link CoffeeErrorServerInterceptor}.
 * <p>
 * Its priority ({@code -1000}) is below every Quarkus built-in interceptor (Micrometer {@code 4000}, OpenTelemetry {@code 0}), so it runs right
 * around the service and the built-in metrics and tracing see the mapped status.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
@GlobalInterceptor
public class QuarkusCoffeeErrorServerInterceptor implements ServerInterceptor, Prioritized {

    @Inject
    private ExceptionHandler exceptionHandler;

    @Inject
    @Any
    private Instance<GrpcContextPropagator> propagators;

    @Inject
    private GrpcPropagationConfig propagationConfig;

    private CoffeeErrorServerInterceptor delegate;

    /**
     * Default constructor, constructs a new object.
     */
    public QuarkusCoffeeErrorServerInterceptor() {
        super();
    }

    @PostConstruct
    void init() {
        delegate = new CoffeeErrorServerInterceptor(exceptionHandler, propagationConfig.isEnabled() ? propagators.stream().toList() : List.of());
    }

    @Override
    public int getPriority() {
        return delegate.getPriority();
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        return delegate.interceptCall(call, headers, next);
    }
}
