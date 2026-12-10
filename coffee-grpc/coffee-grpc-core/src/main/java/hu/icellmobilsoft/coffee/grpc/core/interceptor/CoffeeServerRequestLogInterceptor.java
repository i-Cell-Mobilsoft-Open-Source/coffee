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
import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;

/**
 * Server request log interceptor ({@link GrpcInterceptorOrder#REQUEST_LOG}): logs the request messages of a call once, when the call completes or
 * is cancelled.
 * <p>
 * The payload size comes from the {@link ServiceMethodLogPolicy}; it is <b>hidden by default</b>, and also when the policy fails. Hidden messages are
 * only counted, never converted to strings. If the policy disables the request logging of the method ({@link ServiceMethodLogPolicy#LOG_DISABLED},
 * {@code LogSpecifier#noLog()}), no request entry is written at all. The log lines carry the MDC of the {@link CoffeeContextServerInterceptor} above (session id), this
 * interceptor has no context handling of its own. A logging failure is logged without the payload and never changes the call; the exceptions of the
 * downstream chain are not touched.
 * <p>
 * Not a CDI bean: the runtime integration creates it with the policy.
 *
 * @author Coffee
 * @since 4.0.0
 */
public class CoffeeServerRequestLogInterceptor implements ServerInterceptor, Prioritized {

    private static final Logger LOG = Logger.getLogger(CoffeeServerRequestLogInterceptor.class);

    private final ServiceMethodLogPolicy policy;

    /**
     * Creates the interceptor.
     *
     * @param policy
     *            log policy, not null
     */
    public CoffeeServerRequestLogInterceptor(ServiceMethodLogPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    @Override
    public int getPriority() {
        return GrpcInterceptorOrder.REQUEST_LOG;
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        MethodDescriptor<ReqT, RespT> method = call.getMethodDescriptor();
        int size = requestSize(method);
        if (size == ServiceMethodLogPolicy.LOG_DISABLED) {
            // noLog: no request entry at all (not even [hidden])
            return next.startCall(call, headers);
        }
        PayloadLogBuffer buffer = new PayloadLogBuffer(size);
        ServerCall.Listener<ReqT> listener = next.startCall(call, headers);
        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(listener) {

            @Override
            public void onMessage(ReqT message) {
                try {
                    buffer.append(message);
                } catch (VirtualMachineError e) {
                    throw e;
                } catch (Throwable e) {
                    LOG.warn("gRPC request logging failed, the call continues", e);
                }
                super.onMessage(message);
            }

            @Override
            public void onCancel() {
                try {
                    super.onCancel();
                } finally {
                    log("onCancel", method, buffer);
                }
            }

            @Override
            public void onComplete() {
                try {
                    super.onComplete();
                } finally {
                    log("onComplete", method, buffer);
                }
            }
        };
    }

    private int requestSize(MethodDescriptor<?, ?> method) {
        try {
            return policy.requestLogSize(method);
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            LOG.warn("gRPC request log policy failed, the payload stays hidden", e);
            return LogSpecifier.NO_LOG;
        }
    }

    private static void log(String phase, MethodDescriptor<?, ?> method, PayloadLogBuffer buffer) {
        try {
            LOG.info("Call [{0}].[{1}] request message {2} in [{3}] parts: [\n{4}]", method.getServiceName(), method.getBareMethodName(), phase,
                    buffer.count(), buffer.render());
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            LOG.warn("gRPC request logging failed", e);
        }
    }
}
