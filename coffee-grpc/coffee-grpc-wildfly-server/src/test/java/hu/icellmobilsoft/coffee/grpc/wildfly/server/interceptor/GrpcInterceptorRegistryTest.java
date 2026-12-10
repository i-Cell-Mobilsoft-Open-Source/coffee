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

import java.util.List;

import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.environment.se.WeldContainer;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcPropagationConfig;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeContextServerInterceptor;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeErrorServerInterceptor;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeServerRequestLogInterceptor;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeServerResponseLogInterceptor;
import hu.icellmobilsoft.coffee.grpc.core.log.RegisteredServiceMethodLogPolicy;
import hu.icellmobilsoft.coffee.grpc.core.log.ServiceMethodLogPolicy;
import hu.icellmobilsoft.coffee.grpc.wildfly.server.interceptor.TestInterceptors.UserPlainInterceptor;
import hu.icellmobilsoft.coffee.grpc.wildfly.server.interceptor.TestInterceptors.UserPrioritizedInterceptor;
import hu.icellmobilsoft.coffee.grpc.wildfly.server.interceptor.TestInterceptors.UserReservedRangeInterceptor;
import io.grpc.ServerInterceptor;

/**
 * Order of the WildFly server interceptor registry: one ascending list for {@code ServerBuilder.intercept}.
 *
 * @since 4.0.0
 */
class GrpcInterceptorRegistryTest {

    private static final ServiceMethodLogPolicy POLICY = new RegisteredServiceMethodLogPolicy(() -> 0, () -> 0);

    private static WeldContainer start(Class<?>... beans) {
        Weld weld = new Weld().disableDiscovery().addBeanClasses(GrpcInterceptorRegistry.class, ExceptionHandler.class, GrpcPropagationConfig.class).addBeanClasses(beans);
        return weld.initialize();
    }

    @Test
    @DisplayName("ascending: error (-1000), user 0, user 5000, response log, request log, context; error interceptor innermost")
    void ascendingOrder() {
        try (WeldContainer container = start(UserPlainInterceptor.class, UserPrioritizedInterceptor.class)) {
            List<ServerInterceptor> list = container.select(GrpcInterceptorRegistry.class).get().serverInterceptors(POLICY);
            List<Class<?>> classes = list.stream().<Class<?>> map(Object::getClass).toList();
            Assertions.assertEquals(List.of(CoffeeErrorServerInterceptor.class, UserPlainInterceptor.class, UserPrioritizedInterceptor.class,
                    CoffeeServerResponseLogInterceptor.class, CoffeeServerRequestLogInterceptor.class, CoffeeContextServerInterceptor.class),
                    classes);
        }
    }

    @Test
    @DisplayName("without telemetry and user beans: error, response log, request log, context")
    void minimal() {
        try (WeldContainer container = start()) {
            List<Class<?>> classes = container.select(GrpcInterceptorRegistry.class).get().serverInterceptors(POLICY).stream()
                    .<Class<?>> map(Object::getClass).toList();
            Assertions.assertEquals(List.of(CoffeeErrorServerInterceptor.class, CoffeeServerResponseLogInterceptor.class,
                    CoffeeServerRequestLogInterceptor.class, CoffeeContextServerInterceptor.class),
                    classes);
        }
    }

    @Test
    @DisplayName("user @GrpcGlobalInterceptor in the reserved range fails the registration")
    void reservedRangeFails() {
        try (WeldContainer container = start(UserReservedRangeInterceptor.class)) {
            GrpcInterceptorRegistry registry = container.select(GrpcInterceptorRegistry.class).get();
            IllegalStateException e = Assertions.assertThrows(IllegalStateException.class, () -> registry.serverInterceptors(POLICY));
            Assertions.assertTrue(e.getMessage().contains(UserReservedRangeInterceptor.class.getName()), e.getMessage());
        }
    }
}
