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
import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;

/**
 * Application interceptor above the Coffee error interceptor: with the {@link #FAIL} header its listener throws the named fault in
 * {@code onHalfClose}, so the failure takes the Quarkus {@code ExceptionInterceptor} / {@code ExceptionHandlerProvider#createHandler} path.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
@GrpcGlobalInterceptor
public class ListenerFailureInterceptor implements ServerInterceptor, Prioritized {

    /** Fault kind header. */
    public static final Metadata.Key<String> FAIL = Metadata.Key.of("x-fail-listener", Metadata.ASCII_STRING_MARSHALLER);

    @Override
    public int getPriority() {
        return GrpcInterceptorOrder.USER_DEFAULT;
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        String kind = headers.get(FAIL);
        ServerCall.Listener<ReqT> listener = next.startCall(call, headers);
        if (kind == null) {
            return listener;
        }
        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(listener) {
            @Override
            public void onHalfClose() {
                Throwable fault = EchoService.fault(kind);
                if (fault instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                throw new hu.icellmobilsoft.coffee.grpc.base.exception.GrpcRuntimeExceptionWrapper(fault);
            }
        };
    }
}
