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
package hu.icellmobilsoft.coffee.grpc.wildfly.client.interceptor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.spi.Prioritized;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcGlobalInterceptor;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.MethodDescriptor;

/**
 * Test user interceptors: they record the call order and the call options that reach them.
 */
public final class RecordingInterceptors {

    /** Names of the interceptors in call order (outermost first) of the last call. */
    public static final List<String> CALLS = Collections.synchronizedList(new ArrayList<>());
    /** Call options seen by the innermost user interceptor. */
    public static final AtomicReference<CallOptions> INNER_OPTIONS = new AtomicReference<>();

    private RecordingInterceptors() {
    }

    /** Resets the recordings. */
    public static void reset() {
        CALLS.clear();
        INNER_OPTIONS.set(null);
    }

    /** Outer user interceptor. */
    @GrpcGlobalInterceptor
    @Dependent
    public static class Outer implements ClientInterceptor, Prioritized {
        @Override
        public int getPriority() {
            return 5000;
        }

        @Override
        public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method, CallOptions callOptions, Channel next) {
            CALLS.add("outer");
            return next.newCall(method, callOptions);
        }
    }

    /** Inner user interceptor, below every Coffee one except the default deadline. */
    @GrpcGlobalInterceptor
    @Dependent
    public static class Inner implements ClientInterceptor, Prioritized {
        @Override
        public int getPriority() {
            return -998;
        }

        @Override
        public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method, CallOptions callOptions, Channel next) {
            CALLS.add("inner");
            INNER_OPTIONS.set(callOptions);
            return next.newCall(method, callOptions);
        }
    }

    /** Interceptor in the range reserved for Coffee. */
    @GrpcGlobalInterceptor
    @Dependent
    public static class Reserved implements ClientInterceptor, Prioritized {
        @Override
        public int getPriority() {
            return Integer.MAX_VALUE - 30;
        }

        @Override
        public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method, CallOptions callOptions, Channel next) {
            return next.newCall(method, callOptions);
        }
    }
}
