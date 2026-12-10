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

import java.util.Objects;

import jakarta.enterprise.inject.spi.Prioritized;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import hu.icellmobilsoft.coffee.grpc.core.log.PayloadLogBuffer;
import hu.icellmobilsoft.coffee.grpc.core.log.ServiceMethodLogPolicy;
import hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifier;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.ForwardingServerCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;

/**
 * Server response log interceptor ({@link GrpcInterceptorOrder#RESPONSE_LOG}): logs the response messages of a call once, when the call closes.
 * It sits above the {@link CoffeeErrorServerInterceptor}, so it sees the mapped {@code close(status)}.
 * <p>
 * The payload size comes from the {@link ServiceMethodLogPolicy}; it is <b>hidden by default</b>, and also when the policy fails. Hidden messages are
 * only counted, never converted to strings. A successful close ({@link Status#isOk()}) logs the payload at INFO. A failed close logs only the status
 * code and description at ERROR: neither the payload nor the status cause is written. If the policy disables the response logging of the method
 * ({@link ServiceMethodLogPolicy#LOG_DISABLED}, {@code LogSpecifier#noLog()}), the INFO response entry is not written at all; the ERROR line of a
 * failed close is error diagnostics, not a payload entry, and stays. The SID and language of the log lines come from the MDC that
 * the {@link CoffeeErrorServerInterceptor} attaches around {@code sendMessage}/{@code close}, also when they are called from another thread. A
 * logging failure never changes the call, and the failures of the downstream chain are not touched.
 * <p>
 * Not a CDI bean: the runtime integration creates it with the policy.
 *
 * @author Coffee
 * @since 4.0.0
 */
public class CoffeeServerResponseLogInterceptor implements ServerInterceptor, Prioritized {

    private static final Logger LOG = Logger.getLogger(CoffeeServerResponseLogInterceptor.class);

    private final ServiceMethodLogPolicy policy;

    /**
     * Creates the interceptor.
     *
     * @param policy
     *            log policy, not null
     */
    public CoffeeServerResponseLogInterceptor(ServiceMethodLogPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    @Override
    public int getPriority() {
        return GrpcInterceptorOrder.RESPONSE_LOG;
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        MethodDescriptor<ReqT, RespT> method = call.getMethodDescriptor();
        int size = responseSize(method);
        // noLog: no response entry; the buffer treats LOG_DISABLED as hidden (count only, no string conversion)
        boolean disabled = size == ServiceMethodLogPolicy.LOG_DISABLED;
        PayloadLogBuffer buffer = new PayloadLogBuffer(size);
        ServerCall<ReqT, RespT> logging = new ForwardingServerCall.SimpleForwardingServerCall<>(call) {

            @Override
            public void sendMessage(RespT message) {
                try {
                    buffer.append(message);
                } catch (VirtualMachineError e) {
                    throw e;
                } catch (Throwable e) {
                    LOG.warn("gRPC response logging failed, the call continues", e);
                }
                super.sendMessage(message);
            }

            @Override
            public void close(Status status, Metadata trailers) {
                log(method, buffer, status, disabled);
                super.close(status, trailers);
            }
        };
        return next.startCall(logging, headers);
    }

    private int responseSize(MethodDescriptor<?, ?> method) {
        try {
            return policy.responseLogSize(method);
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            LOG.warn("gRPC response log policy failed, the payload stays hidden", e);
            return LogSpecifier.NO_LOG;
        }
    }

    private static void log(MethodDescriptor<?, ?> method, PayloadLogBuffer buffer, Status status, boolean disabled) {
        try {
            if (status.isOk()) {
                if (disabled) {
                    return;
                }
                LOG.info("Call [{0}].[{1}] response message close in [{2}] parts:[\n{3}]", method.getServiceName(), method.getBareMethodName(),
                        buffer.count(), buffer.render());
            } else {
                LOG.error("Error in processing GRPC call [{0}].[{1}], status code: [{2}], description: [{3}]", method.getServiceName(),
                        method.getBareMethodName(), status.getCode(), status.getDescription());
            }
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            LOG.warn("gRPC response logging failed", e);
        }
    }
}
