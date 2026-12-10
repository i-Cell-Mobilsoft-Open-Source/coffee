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

import java.util.List;

import jakarta.inject.Inject;

import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.environment.se.WeldContainer;
import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeClientRequestLogInterceptor;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeClientResponseLogInterceptor;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeContextClientInterceptor;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.TestSupport;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.interceptor.RecordingInterceptors.Inner;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.interceptor.RecordingInterceptors.Outer;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.interceptor.RecordingInterceptors.Reserved;
import io.grpc.ClientInterceptor;

@EnableWeld
class GrpcClientInterceptorRegistryTest {

    @WeldSetup
    WeldInitiator weld = WeldInitiator.of(TestSupport.weld(false, Outer.class, Inner.class));

    @Inject
    GrpcClientInterceptorRegistry registry;

    @Test
    @DisplayName("chain order is ascending priority (grpc-java calls the last one first): deadline slot, user interceptors by priority, response log, request log, context; every interceptor once")
    void orderAndIdentity() {
        List<ClientInterceptor> chain = registry.interceptors("a", java.time.Duration.ofSeconds(1));
        Assertions.assertEquals(6, chain.size());
        Assertions.assertEquals(6, chain.stream().map(System::identityHashCode).distinct().count(), "an interceptor is registered twice");
        Assertions.assertTrue(chain.get(0) instanceof GrpcClientInterceptorRegistry.DefaultDeadlineInterceptor, "-999 innermost");
        Assertions.assertTrue(chain.get(1) instanceof Inner, "-998 user interceptor");
        Assertions.assertTrue(chain.get(2) instanceof Outer, "5000: user interceptors always stay inside the reserved Coffee range");
        Assertions.assertTrue(chain.get(3) instanceof CoffeeClientResponseLogInterceptor, "RESPONSE_LOG MAX-65");
        Assertions.assertTrue(chain.get(4) instanceof CoffeeClientRequestLogInterceptor, "REQUEST_LOG MAX-64");
        Assertions.assertTrue(chain.get(5) instanceof CoffeeContextClientInterceptor, "CONTEXT MAX-62, outermost without telemetry beans");
    }

    @Test
    @DisplayName("a user interceptor in the Coffee reserved range is rejected")
    void reservedRangeIsRejected() {
        try (WeldContainer container = new Weld().disableDiscovery().addBeanClasses(Reserved.class).addBeanClasses(registryBeans()).initialize()) {
            GrpcClientInterceptorRegistry reserved = container.select(GrpcClientInterceptorRegistry.class).get();
            IllegalStateException e = Assertions.assertThrows(IllegalStateException.class, () -> reserved.interceptors("a", null));
            Assertions.assertTrue(e.getMessage().contains(Reserved.class.getName()), e.getMessage());
        }
    }

    @Test
    @DisplayName("Coffee metrics and tracing interceptors must keep their fixed priority, everything else the open interval")
    void validation() {
        String metrics = "hu.icellmobilsoft.coffee.grpc.metrics.micrometer.client.ClientMetricsInterceptor";
        GrpcClientInterceptorRegistry.validate(metrics, GrpcInterceptorOrder.WILDFLY_METRICS);
        Assertions.assertThrows(IllegalStateException.class, () -> GrpcClientInterceptorRegistry.validate(metrics, 0));
        String tracing = "hu.icellmobilsoft.coffee.grpc.traces.telemetry.GrpcClientTelemetryInterceptor";
        GrpcClientInterceptorRegistry.validate(tracing, GrpcInterceptorOrder.WILDFLY_TRACING);
        Assertions.assertThrows(IllegalStateException.class, () -> GrpcClientInterceptorRegistry.validate(tracing, 1));
        GrpcClientInterceptorRegistry.validate("user", 0);
        Assertions.assertThrows(IllegalStateException.class, () -> GrpcClientInterceptorRegistry.validate("user", GrpcInterceptorOrder.ERROR));
        Assertions.assertThrows(IllegalStateException.class, () -> GrpcClientInterceptorRegistry.validate("user", GrpcInterceptorOrder.RESERVED_MIN));
    }

    private static Class<?>[] registryBeans() {
        return new Class<?>[] { GrpcClientInterceptorRegistry.class, hu.icellmobilsoft.coffee.grpc.wildfly.client.config.GrpcClientConfig.class,
                hu.icellmobilsoft.coffee.grpc.core.config.GrpcPropagationConfig.class, hu.icellmobilsoft.coffee.grpc.core.config.GrpcLogConfig.class,
                TestSupport.LoggerProducer.class, TestSupport.ConfigBean.class };
    }
}
