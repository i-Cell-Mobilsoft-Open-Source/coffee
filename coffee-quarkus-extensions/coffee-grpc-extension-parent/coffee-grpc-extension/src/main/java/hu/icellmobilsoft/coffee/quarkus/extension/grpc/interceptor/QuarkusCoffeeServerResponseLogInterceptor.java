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
import jakarta.enterprise.inject.spi.Prioritized;
import jakarta.inject.Inject;

import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeServerResponseLogInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.log.QuarkusServiceMethodLogPolicy;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.quarkus.grpc.GlobalInterceptor;

/**
 * Quarkus global server interceptor bean of the core {@link CoffeeServerResponseLogInterceptor}, with the {@link QuarkusServiceMethodLogPolicy}.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
@GlobalInterceptor
public class QuarkusCoffeeServerResponseLogInterceptor implements ServerInterceptor, Prioritized {

    @Inject
    private QuarkusServiceMethodLogPolicy logPolicy;

    private CoffeeServerResponseLogInterceptor delegate;

    /**
     * Default constructor, constructs a new object.
     */
    public QuarkusCoffeeServerResponseLogInterceptor() {
        super();
    }

    @PostConstruct
    void init() {
        delegate = new CoffeeServerResponseLogInterceptor(logPolicy);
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
