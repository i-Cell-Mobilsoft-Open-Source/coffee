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

/**
 * Interceptor priority values ({@code jakarta.enterprise.inject.spi.Prioritized#getPriority()}) used by Coffee. A higher value means an interceptor
 * further out (it runs first on an incoming call), a lower value means closer to the service.
 * <p>
 * The range [{@link #RESERVED_MIN}, {@link Integer#MAX_VALUE}] is reserved for the platform and Coffee. A user {@link GrpcGlobalInterceptor} bean
 * should use a value in the open range ({@link #ERROR}, {@link #RESERVED_MIN}); on WildFly the interceptor registry rejects other values at start
 * up. {@link #ERROR} is reserved for the Coffee error interceptor, which is always the innermost one.
 *
 * @author Coffee
 * @since 4.0.0
 */
public final class GrpcInterceptorOrder {

    /**
     * Lower bound (inclusive) of the range reserved for the platform and Coffee: {@code Integer.MAX_VALUE - 100}.
     */
    public static final int RESERVED_MIN = Integer.MAX_VALUE - 100;

    /**
     * Coffee tracing interceptor on WildFly (outermost).
     */
    public static final int WILDFLY_TRACING = Integer.MAX_VALUE - 10;

    /**
     * Coffee metrics interceptor on WildFly.
     */
    public static final int WILDFLY_METRICS = Integer.MAX_VALUE - 20;

    /**
     * Coffee context interceptor.
     */
    public static final int CONTEXT = Integer.MAX_VALUE - 62;

    /**
     * Coffee request log interceptor.
     */
    public static final int REQUEST_LOG = Integer.MAX_VALUE - 64;

    /**
     * Coffee response log interceptor.
     */
    public static final int RESPONSE_LOG = Integer.MAX_VALUE - 65;

    /**
     * Recommended priority of a user interceptor bean implementing {@code Prioritized}.
     */
    public static final int USER_DEFAULT = 1000;

    /**
     * Coffee error interceptor (innermost). Reserved: a user bean must have a priority greater than this value.
     */
    public static final int ERROR = -1000;

    private GrpcInterceptorOrder() {
        super();
    }
}
