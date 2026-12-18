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

import java.util.ArrayList;
import java.util.List;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcGlobalInterceptor;
import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcPropagationConfig;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextPropagator;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeContextServerInterceptor;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeErrorServerInterceptor;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeServerRequestLogInterceptor;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeServerResponseLogInterceptor;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.PrioritizedOrdering;
import hu.icellmobilsoft.coffee.grpc.core.log.ServiceMethodLogPolicy;
import hu.icellmobilsoft.coffee.se.logging.DefaultLogger;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.ServerInterceptor;

/**
 * WildFly server interceptor registry.
 * <p>
 * Builds one list of the gRPC server interceptors, sorted by ascending priority, which is the order {@code ServerBuilder.intercept(...)} expects
 * (grpc-java runs the last added first, so the highest value is the outermost):
 * <ul>
 * <li>the Coffee error interceptor ({@link CoffeeErrorServerInterceptor}, {@link GrpcInterceptorOrder#ERROR}), created here, not a bean;</li>
 * <li>the shared request and response log interceptors ({@link CoffeeServerRequestLogInterceptor}, {@link CoffeeServerResponseLogInterceptor},
 * {@link GrpcInterceptorOrder#REQUEST_LOG}, {@link GrpcInterceptorOrder#RESPONSE_LOG}), created here with the {@link ServiceMethodLogPolicy} of the
 * caller;</li>
 * <li>the shared context interceptor ({@link CoffeeContextServerInterceptor}, {@link GrpcInterceptorOrder#CONTEXT}), above the log interceptors;</li>
 * <li>every {@code @GrpcGlobalInterceptor ServerInterceptor} bean, validated by {@link GlobalInterceptorValidator}; the Coffee server metrics
 * ({@link GrpcInterceptorOrder#WILDFLY_METRICS}) and tracing ({@link GrpcInterceptorOrder#WILDFLY_TRACING}) interceptors are such beans.</li>
 * </ul>
 * Equal priorities are ordered by class name (bean class name for beans), so the order is deterministic.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
public class GrpcInterceptorRegistry {

    private static final Logger LOGGER = DefaultLogger.getLogger(GrpcInterceptorRegistry.class);

    @Inject
    private ExceptionHandler exceptionHandler;

    @Inject
    @Any
    private Instance<GrpcContextPropagator> propagators;

    @Inject
    private GrpcPropagationConfig propagationConfig;

    @Inject
    @GrpcGlobalInterceptor
    private Instance<ServerInterceptor> globalInterceptors;

    private final GlobalInterceptorValidator validator = new GlobalInterceptorValidator();

    /**
     * Default constructor, constructs a new object.
     */
    public GrpcInterceptorRegistry() {
        super();
    }

    /**
     * Server interceptors in ascending priority order, ready for {@code serverBuilder::intercept}.
     * <p>
     * With {@code coffee.grpc.propagation.enabled=false} the context and error interceptors get no propagators: the {@code CALL_CONTEXT} is still
     * created, nothing is extracted or attached.
     *
     * @param logPolicy
     *            payload log policy shared by the request and response log interceptors; the caller passes the same instance to its service
     *            registration
     * @return new list, ascending
     * @throws IllegalStateException
     *             if a {@code @GrpcGlobalInterceptor} bean has a priority that is not allowed
     */
    public List<ServerInterceptor> serverInterceptors(ServiceMethodLogPolicy logPolicy) {
        List<Entry> entries = new ArrayList<>();
        List<GrpcContextPropagator> effectivePropagators = propagationConfig.isEnabled() ? propagators.stream().toList() : List.of();
        CoffeeErrorServerInterceptor error = new CoffeeErrorServerInterceptor(exceptionHandler, effectivePropagators);
        entries.add(new Entry(error.getClass().getName(), error.getPriority(), error));
        CoffeeServerResponseLogInterceptor responseLog = new CoffeeServerResponseLogInterceptor(logPolicy);
        entries.add(new Entry(responseLog.getClass().getName(), responseLog.getPriority(), responseLog));
        CoffeeServerRequestLogInterceptor requestLog = new CoffeeServerRequestLogInterceptor(logPolicy);
        entries.add(new Entry(requestLog.getClass().getName(), requestLog.getPriority(), requestLog));
        CoffeeContextServerInterceptor context = new CoffeeContextServerInterceptor(effectivePropagators);
        entries.add(new Entry(context.getClass().getName(), context.getPriority(), context));

        for (Instance.Handle<ServerInterceptor> handle : globalInterceptors.handles()) {
            ServerInterceptor interceptor = handle.get();
            int priority = PrioritizedOrdering.priorityOf(interceptor);
            validator.validate(handle.getBean(), priority);
            entries.add(new Entry(handle.getBean().getBeanClass().getName(), priority, interceptor));
        }

        entries.sort(PrioritizedOrdering.ascending(Entry::priority, Entry::name));
        LOGGER.info("gRPC server interceptors (outermost last): {0}", entries.stream().map(e -> e.name() + "=" + e.priority()).toList());
        return entries.stream().map(Entry::interceptor).toList();
    }

    private record Entry(String name, int priority, ServerInterceptor interceptor) {
    }
}
