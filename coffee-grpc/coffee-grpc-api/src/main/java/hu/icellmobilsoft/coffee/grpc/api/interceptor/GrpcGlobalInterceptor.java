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
package hu.icellmobilsoft.coffee.grpc.api.interceptor;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import jakarta.inject.Qualifier;

/**
 * CDI qualifier of a global gRPC interceptor bean ({@code io.grpc.ServerInterceptor} or {@code io.grpc.ClientInterceptor}).
 * <p>
 * The bean should also implement {@code jakarta.enterprise.inject.spi.Prioritized}: a higher {@code getPriority()} value runs further out
 * (closer to the transport), a lower value closer to the service. A bean that does not implement {@code Prioritized} has priority {@code 0}. See
 * {@link GrpcInterceptorOrder} for the values used by Coffee and the range reserved for the platform and Coffee.
 *
 * @author Coffee
 * @since 4.0.0
 */
@Qualifier
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.TYPE, ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER })
public @interface GrpcGlobalInterceptor {
}
