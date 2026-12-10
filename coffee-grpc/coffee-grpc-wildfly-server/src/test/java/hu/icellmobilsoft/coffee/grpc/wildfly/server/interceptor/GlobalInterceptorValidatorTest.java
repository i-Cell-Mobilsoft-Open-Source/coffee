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

import java.util.Map;

import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcGlobalInterceptor;
import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.PrioritizedOrdering;
import hu.icellmobilsoft.coffee.grpc.wildfly.server.interceptor.TestInterceptors.AllowlistedTelemetryInterceptor;
import hu.icellmobilsoft.coffee.grpc.wildfly.server.interceptor.TestInterceptors.UserSubclassOfTelemetryInterceptor;
import io.grpc.ServerInterceptor;

/**
 * Allowlist key resolution with a real Weld-proxied {@code @ApplicationScoped} bean, plus the user range.
 *
 * @since 4.0.0
 */
@EnableWeld
class GlobalInterceptorValidatorTest {

    @WeldSetup
    WeldInitiator weld = WeldInitiator.from(AllowlistedTelemetryInterceptor.class, UserSubclassOfTelemetryInterceptor.class).build();

    @Inject
    @GrpcGlobalInterceptor
    Instance<ServerInterceptor> interceptors;

    private final GlobalInterceptorValidator validator = new GlobalInterceptorValidator(
            Map.of(AllowlistedTelemetryInterceptor.class.getName(), GrpcInterceptorOrder.WILDFLY_METRICS));

    private Instance.Handle<ServerInterceptor> handleOf(Class<?> beanClass) {
        return interceptors.handlesStream().filter(h -> h.getBean().getBeanClass() == beanClass).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("allowlisted @ApplicationScoped bean behind a Weld client proxy is accepted by its bean class")
    void allowlistedProxiedBeanAccepted() {
        Instance.Handle<ServerInterceptor> handle = handleOf(AllowlistedTelemetryInterceptor.class);
        ServerInterceptor instance = handle.get();
        // the instance is a client proxy: its class name is not the allowlisted name
        Assertions.assertNotEquals(AllowlistedTelemetryInterceptor.class, instance.getClass());
        Assertions.assertNotEquals(AllowlistedTelemetryInterceptor.class.getName(), instance.getClass().getName());
        int priority = PrioritizedOrdering.priorityOf(instance);
        Assertions.assertEquals(GrpcInterceptorOrder.WILDFLY_METRICS, priority);
        Assertions.assertDoesNotThrow(() -> validator.validate(handle.getBean(), priority));
        // an instance-class key would reject the telemetry bean
        Assertions.assertThrows(IllegalStateException.class, () -> validator.validate(instance.getClass().getName(), priority));
    }

    @Test
    @DisplayName("user subclass of the allowlisted class is rejected in the reserved range")
    void userSubclassRejected() {
        Instance.Handle<ServerInterceptor> handle = handleOf(UserSubclassOfTelemetryInterceptor.class);
        int priority = PrioritizedOrdering.priorityOf(handle.get());
        IllegalStateException e = Assertions.assertThrows(IllegalStateException.class, () -> validator.validate(handle.getBean(), priority));
        Assertions.assertTrue(e.getMessage().contains(UserSubclassOfTelemetryInterceptor.class.getName()), e.getMessage());
        Assertions.assertTrue(e.getMessage().contains(String.valueOf(priority)), e.getMessage());
    }

    @Test
    @DisplayName("allowlisted bean with any other value is rejected")
    void allowlistedWrongValueRejected() {
        String name = AllowlistedTelemetryInterceptor.class.getName();
        Assertions.assertThrows(IllegalStateException.class, () -> validator.validate(name, GrpcInterceptorOrder.WILDFLY_TRACING));
        Assertions.assertThrows(IllegalStateException.class, () -> validator.validate(name, 1000));
    }

    @ParameterizedTest
    @ValueSource(ints = { -999, 0, 1000, Integer.MAX_VALUE - 101 })
    @DisplayName("user bean inside the open range (-1000, MAX-100) is accepted")
    void userRangeAccepted(int priority) {
        Assertions.assertDoesNotThrow(() -> validator.validate("com.example.UserInterceptor", priority));
    }

    @ParameterizedTest
    @ValueSource(ints = { -1000, -1001, Integer.MIN_VALUE, Integer.MAX_VALUE - 100, Integer.MAX_VALUE - 10, Integer.MAX_VALUE })
    @DisplayName("user bean at -1000 or below, or in the reserved range [MAX-100, MAX], is rejected with class, value and range")
    void userRangeRejected(int priority) {
        IllegalStateException e = Assertions.assertThrows(IllegalStateException.class,
                () -> validator.validate("com.example.UserInterceptor", priority));
        Assertions.assertTrue(e.getMessage().contains("com.example.UserInterceptor"), e.getMessage());
        Assertions.assertTrue(e.getMessage().contains("[" + priority + "]"), e.getMessage());
        Assertions.assertTrue(e.getMessage().contains("(-1000, " + GrpcInterceptorOrder.RESERVED_MIN + ")"), e.getMessage());
    }

    @Test
    @DisplayName("Coffee allowlist: the micrometer server metrics interceptor at WILDFLY_METRICS, the tracing producer at WILDFLY_TRACING")
    void coffeeAllowlist() {
        Assertions.assertEquals(Map.of("hu.icellmobilsoft.coffee.grpc.metrics.micrometer.server.ServerMetricsInterceptor",
                GrpcInterceptorOrder.WILDFLY_METRICS, "hu.icellmobilsoft.coffee.grpc.traces.telemetry.GrpcServerTelemetryProducer",
                GrpcInterceptorOrder.WILDFLY_TRACING), GlobalInterceptorValidator.COFFEE_ALLOWLIST);
    }
}
