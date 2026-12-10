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

import java.text.MessageFormat;
import java.util.Map;
import java.util.Objects;

import jakarta.enterprise.inject.spi.Bean;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;

/**
 * Startup validation of the {@code @GrpcGlobalInterceptor} bean priorities on WildFly.
 * <ul>
 * <li>The range {@code [MAX-100, MAX]} is reserved for the platform and Coffee. A user bean must be in the open range
 * {@code (GrpcInterceptorOrder.ERROR, GrpcInterceptorOrder.RESERVED_MIN)}; -1000 belongs to the Coffee error interceptor.</li>
 * <li>Coffee's own telemetry interceptor beans are on a private, hard-coded allowlist (class name to its fixed constant) and are accepted only
 * with exactly that value.</li>
 * <li>The allowlist key is the CDI bean class, {@link Bean#getBeanClass()}, never the instance {@code getClass()}: on Weld the instance of an
 * {@code @ApplicationScoped} bean is a client proxy with a different class name. A user subclass of an allowlisted class has its own bean class
 * and is checked against the user range.</li>
 * </ul>
 * Trust model: the allowlist trusts the application classpath (a class placed under a Coffee package name can impersonate an allowlisted one),
 * as any CDI bean can. A violation fails the startup with an {@link IllegalStateException} naming the class, the value and the allowed range.
 *
 * @author Coffee
 * @since 4.0.0
 */
public final class GlobalInterceptorValidator {

    /**
     * Coffee telemetry interceptor bean classes allowed in the reserved range, with their fixed value. Class names, so there is no compile
     * dependency on the optional telemetry modules. The tracing interceptor is a producer method, so its bean class is the producer class.
     */
    static final Map<String, Integer> COFFEE_ALLOWLIST = Map.of(//
            "hu.icellmobilsoft.coffee.grpc.metrics.micrometer.server.ServerMetricsInterceptor", GrpcInterceptorOrder.WILDFLY_METRICS, //
            "hu.icellmobilsoft.coffee.grpc.traces.telemetry.GrpcServerTelemetryProducer", GrpcInterceptorOrder.WILDFLY_TRACING);

    private final Map<String, Integer> allowlist;

    /**
     * Validator with the Coffee allowlist.
     */
    public GlobalInterceptorValidator() {
        this(COFFEE_ALLOWLIST);
    }

    /**
     * Validator with an explicit allowlist (tests).
     *
     * @param allowlist
     *            bean class name to its only accepted priority
     */
    GlobalInterceptorValidator(Map<String, Integer> allowlist) {
        this.allowlist = Map.copyOf(Objects.requireNonNull(allowlist, "allowlist"));
    }

    /**
     * Validates the priority of one {@code @GrpcGlobalInterceptor} bean.
     *
     * @param bean
     *            the CDI bean, its {@link Bean#getBeanClass()} is the key
     * @param priority
     *            effective priority of the bean instance ({@code Prioritized#getPriority()}, otherwise 0)
     * @throws IllegalStateException
     *             if the value is not allowed for the bean
     */
    public void validate(Bean<?> bean, int priority) {
        validate(Objects.requireNonNull(bean, "bean").getBeanClass().getName(), priority);
    }

    /**
     * Validates the priority of a bean class name.
     *
     * @param beanClassName
     *            CDI bean class name
     * @param priority
     *            effective priority
     * @throws IllegalStateException
     *             if the value is not allowed
     */
    void validate(String beanClassName, int priority) {
        Integer fixed = allowlist.get(beanClassName);
        if (fixed != null) {
            if (fixed.intValue() != priority) {
                throw new IllegalStateException(MessageFormat.format(
                        "gRPC global interceptor [{0}] has priority [{1}], allowed value for this Coffee interceptor is exactly [{2}]",
                        beanClassName, String.valueOf(priority), String.valueOf(fixed)));
            }
            return;
        }
        if (priority <= GrpcInterceptorOrder.ERROR || priority >= GrpcInterceptorOrder.RESERVED_MIN) {
            throw new IllegalStateException(MessageFormat.format(
                    "gRPC global interceptor [{0}] has priority [{1}], allowed range is the open interval ({2}, {3}); [{3}, {4}] is reserved for the platform and Coffee, [{2}] is the Coffee error interceptor",
                    beanClassName, String.valueOf(priority), String.valueOf(GrpcInterceptorOrder.ERROR),
                    String.valueOf(GrpcInterceptorOrder.RESERVED_MIN), String.valueOf(Integer.MAX_VALUE)));
        }
    }
}
