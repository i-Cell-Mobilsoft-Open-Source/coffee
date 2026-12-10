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
package hu.icellmobilsoft.coffee.grpc.wildfly.server.interceptor;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.spi.Prioritized;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcGlobalInterceptor;
import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;

/**
 * Interceptor beans of the registry and validator tests.
 *
 * @since 4.0.0
 */
final class TestInterceptors {

    private TestInterceptors() {
    }

    /** Pass-through base. */
    abstract static class PassThrough implements ServerInterceptor {
        @Override
        public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                ServerCallHandler<ReqT, RespT> next) {
            return next.startCall(call, headers);
        }
    }

    /** Stand-in for a Coffee telemetry interceptor: allowlisted (in the test allowlist) at WILDFLY_METRICS, Weld client proxy. */
    @ApplicationScoped
    @GrpcGlobalInterceptor
    public static class AllowlistedTelemetryInterceptor extends PassThrough implements Prioritized {
        @Override
        public int getPriority() {
            return GrpcInterceptorOrder.WILDFLY_METRICS;
        }
    }

    /** User subclass of the allowlisted class: its own bean class, so it must be rejected in the reserved range. */
    @ApplicationScoped
    @GrpcGlobalInterceptor
    public static class UserSubclassOfTelemetryInterceptor extends AllowlistedTelemetryInterceptor {
    }

    /** User bean with an explicit priority. */
    @Dependent
    @GrpcGlobalInterceptor
    public static class UserPrioritizedInterceptor extends PassThrough implements Prioritized {
        @Override
        public int getPriority() {
            return 5000;
        }
    }

    /** User bean without Prioritized: priority 0. */
    @Dependent
    @GrpcGlobalInterceptor
    public static class UserPlainInterceptor extends PassThrough {
    }

    /** User bean in the reserved range: startup failure. */
    @Dependent
    @GrpcGlobalInterceptor
    public static class UserReservedRangeInterceptor extends PassThrough implements Prioritized {
        @Override
        public int getPriority() {
            return Integer.MAX_VALUE - 50;
        }
    }
}
