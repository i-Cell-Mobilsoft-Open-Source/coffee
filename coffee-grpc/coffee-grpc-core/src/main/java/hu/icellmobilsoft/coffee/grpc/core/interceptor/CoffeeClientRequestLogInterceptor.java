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
import java.util.function.ToIntFunction;

import jakarta.enterprise.inject.spi.Prioritized;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import hu.icellmobilsoft.coffee.grpc.core.log.PayloadLogBuffer;
import hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifier;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.MethodDescriptor;

/**
 * Client request log interceptor ({@link GrpcInterceptorOrder#REQUEST_LOG}): logs every request message the client sends, within the size budget
 * of the call.
 * <p>
 * The size is given by the runtime integration as a function of the {@link CallOptions} (the legacy WildFly client resolves it from its per-key
 * configuration). It is evaluated once per call: {@code 0} hidden (nothing is logged and the message is never converted to
 * a string), positive truncated, {@code -1} unlimited. A failing function means hidden. A logging failure never changes the call. There is no
 * separate trace-level payload log.
 * <p>
 * Not a CDI bean: the runtime integration creates it.
 *
 * @author Coffee
 * @since 4.0.0
 */
public class CoffeeClientRequestLogInterceptor implements ClientInterceptor, Prioritized {

    private static final Logger LOG = Logger.getLogger(CoffeeClientRequestLogInterceptor.class);

    private final ToIntFunction<CallOptions> sizeSupplier;

    /**
     * Creates the interceptor.
     *
     * @param sizeSupplier
     *            request payload size of a call, not null
     */
    public CoffeeClientRequestLogInterceptor(ToIntFunction<CallOptions> sizeSupplier) {
        this.sizeSupplier = Objects.requireNonNull(sizeSupplier, "sizeSupplier");
    }

    @Override
    public int getPriority() {
        return GrpcInterceptorOrder.REQUEST_LOG;
    }

    @Override
    public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method, CallOptions callOptions, Channel next) {
        PayloadLogBuffer buffer = PayloadLogBuffer.fragmentsOnly(size(callOptions));
        return new ForwardingClientCall.SimpleForwardingClientCall<>(next.newCall(method, callOptions)) {

            @Override
            public void sendMessage(ReqT message) {
                try {
                    String part = buffer.append(message);
                    if (part != null) {
                        LOG.info("Sending request message part [{0}]: [{1}]", buffer.count(), part);
                    }
                } catch (VirtualMachineError e) {
                    throw e;
                } catch (Throwable e) {
                    LOG.warn("gRPC client request logging failed, the call continues", e);
                }
                super.sendMessage(message);
            }
        };
    }

    private int size(CallOptions callOptions) {
        try {
            return sizeSupplier.applyAsInt(callOptions);
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            LOG.warn("gRPC client request log size is not available, the payload stays hidden", e);
            return LogSpecifier.NO_LOG;
        }
    }
}
