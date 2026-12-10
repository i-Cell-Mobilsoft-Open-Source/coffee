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

import java.text.MessageFormat;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcGlobalInterceptor;
import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcPropagationConfig;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextPropagator;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeClientRequestLogInterceptor;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeClientResponseLogInterceptor;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeContextClientInterceptor;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.PrioritizedOrdering;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.config.GrpcClientConfig;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.Context;
import io.grpc.Deadline;
import io.grpc.MethodDescriptor;

/**
 * Builds the client interceptor chain of one channel: the Coffee context, payload log and default deadline interceptors plus every
 * {@link GrpcGlobalInterceptor} {@link ClientInterceptor} bean (Coffee metrics and tracing, user interceptors), ordered by
 * {@link jakarta.enterprise.inject.spi.Prioritized} (higher is outer).
 *
 * @since 4.0.0
 */
@ApplicationScoped
public class GrpcClientInterceptorRegistry {

    /**
     * Innermost slot: the default deadline is applied only after every other interceptor (the "caller") had the chance to set one.
     */
    static final int DEFAULT_DEADLINE = GrpcInterceptorOrder.ERROR + 1;

    /** Coffee global interceptors with a fixed priority. */
    static final Map<String, Integer> COFFEE_ALLOWLIST = Map.of(//
            "hu.icellmobilsoft.coffee.grpc.metrics.micrometer.client.ClientMetricsInterceptor", GrpcInterceptorOrder.WILDFLY_METRICS, //
            "hu.icellmobilsoft.coffee.grpc.traces.telemetry.GrpcClientTelemetryInterceptor", GrpcInterceptorOrder.WILDFLY_TRACING);

    @Inject
    private Logger log;

    @Inject
    private GrpcClientConfig clientConfig;

    @Inject
    @Any
    private Instance<GrpcContextPropagator> propagators;

    @Inject
    private GrpcPropagationConfig propagationConfig;

    @Inject
    @GrpcGlobalInterceptor
    private Instance<ClientInterceptor> globalInterceptors;

    /**
     * Default constructor, constructs a new object.
     */
    public GrpcClientInterceptorRegistry() {
        super();
    }

    /**
     * Interceptors of the channel of the given key in the order expected by
     * {@link io.grpc.ManagedChannelBuilder#intercept(List)}: ascending priority, the last one is called first.
     *
     * @param configKey
     *            client config key
     * @param defaultDeadline
     *            default deadline or {@code null}
     * @return ordered interceptors
     */
    public List<ClientInterceptor> interceptors(String configKey, Duration defaultDeadline) {
        List<Entry> entries = new ArrayList<>();
        List<GrpcContextPropagator> effectivePropagators = propagationConfig.isEnabled() ? propagators.stream().toList() : List.of();
        add(entries, new CoffeeClientResponseLogInterceptor(options -> clientConfig.responseLogSize(configKey)));
        add(entries, new CoffeeClientRequestLogInterceptor(options -> clientConfig.requestLogSize(configKey)));
        add(entries, new CoffeeContextClientInterceptor(effectivePropagators));
        if (defaultDeadline != null) {
            entries.add(new Entry(DefaultDeadlineInterceptor.class.getName(), DEFAULT_DEADLINE, new DefaultDeadlineInterceptor(defaultDeadline)));
        }
        for (Instance.Handle<ClientInterceptor> handle : globalInterceptors.handles()) {
            ClientInterceptor interceptor = handle.get();
            int priority = PrioritizedOrdering.priorityOf(interceptor);
            String name = handle.getBean().getBeanClass().getName();
            validate(name, priority);
            entries.add(new Entry(name, priority, interceptor));
        }
        entries.sort(PrioritizedOrdering.ascending(Entry::priority, Entry::name));
        log.info("gRPC client interceptors of [{0}] (outermost last): {1}", configKey, entries.stream().map(e -> e.name() + "=" + e.priority()).toList());
        return entries.stream().map(Entry::interceptor).toList();
    }

    private static void add(List<Entry> entries, ClientInterceptor interceptor) {
        entries.add(new Entry(interceptor.getClass().getName(), PrioritizedOrdering.priorityOf(interceptor), interceptor));
    }

    /**
     * A Coffee interceptor must keep its fixed priority, everything else must stay inside the open interval between the error slot and the
     * range reserved for Coffee and the platform.
     */
    static void validate(String beanClassName, int priority) {
        Integer fixed = COFFEE_ALLOWLIST.get(beanClassName);
        if (fixed != null) {
            if (fixed != priority) {
                throw new IllegalStateException(MessageFormat.format(
                        "gRPC global interceptor [{0}] has priority [{1}], allowed value for this Coffee interceptor is exactly [{2}]", beanClassName,
                        String.valueOf(priority), String.valueOf(fixed)));
            }
            return;
        }
        if (priority <= GrpcInterceptorOrder.ERROR || priority >= GrpcInterceptorOrder.RESERVED_MIN) {
            throw new IllegalStateException(MessageFormat.format(
                    "gRPC global interceptor [{0}] has priority [{1}], allowed range is the open interval ({2}, {3}); the rest is reserved for the platform and Coffee",
                    beanClassName, String.valueOf(priority), String.valueOf(GrpcInterceptorOrder.ERROR),
                    String.valueOf(GrpcInterceptorOrder.RESERVED_MIN)));
        }
    }

    private record Entry(String name, int priority, ClientInterceptor interceptor) {
    }

    /**
     * Sets the configured deadline only if neither the call options nor the current gRPC {@link Context} carry one: grpc-java applies the
     * earlier of the two, so a default can never extend the caller's deadline.
     */
    static final class DefaultDeadlineInterceptor implements ClientInterceptor {

        private final Duration deadline;

        DefaultDeadlineInterceptor(Duration deadline) {
            this.deadline = deadline;
        }

        @Override
        public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method, CallOptions callOptions, Channel next) {
            if (callOptions.getDeadline() == null && Context.current().getDeadline() == null) {
                callOptions = callOptions.withDeadline(Deadline.after(deadline.toNanos(), TimeUnit.NANOSECONDS));
            }
            return next.newCall(method, callOptions);
        }
    }
}
