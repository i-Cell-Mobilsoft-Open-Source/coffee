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

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.spi.Prioritized;
import jakarta.inject.Inject;

import hu.icellmobilsoft.coffee.grpc.core.config.GrpcPropagationConfig;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextPropagator;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeContextClientInterceptor;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.MethodDescriptor;
import io.quarkus.grpc.GlobalInterceptor;

/**
 * Quarkus global client interceptor bean of the core {@link CoffeeContextClientInterceptor}: puts the context headers on every outgoing call of
 * every Quarkus gRPC client (none if {@code coffee.grpc.propagation.enabled=false}).
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
@GlobalInterceptor
public class QuarkusCoffeeContextClientInterceptor implements ClientInterceptor, Prioritized {

    @Inject
    @Any
    private Instance<GrpcContextPropagator> propagators;

    @Inject
    private GrpcPropagationConfig propagationConfig;

    private CoffeeContextClientInterceptor delegate;

    /**
     * Default constructor, constructs a new object.
     */
    public QuarkusCoffeeContextClientInterceptor() {
        super();
    }

    @PostConstruct
    void init() {
        delegate = new CoffeeContextClientInterceptor(propagationConfig.isEnabled() ? propagators.stream().toList() : null);
    }

    @Override
    public int getPriority() {
        return delegate.getPriority();
    }

    @Override
    public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method, CallOptions callOptions, Channel next) {
        return delegate.interceptCall(method, callOptions, next);
    }
}
