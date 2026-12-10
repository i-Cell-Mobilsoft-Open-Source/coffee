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
package hu.icellmobilsoft.coffee.grpc.core.log;

import io.grpc.MethodDescriptor;

/**
 * Decides how much of the request and the response payload of a service method the server log interceptors may log.
 * <p>
 * The result has the semantics of {@link hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifier#maxEntityLogSize()}: {@code 0} hidden, a positive
 * value the maximum number of logged characters (truncated), {@code -1} unlimited; or {@link #LOG_DISABLED}: no log entry at all for that direction
 * ({@code LogSpecifier#noLog()}, as in the REST loggers). Hidden and disabled are distinct: a hidden payload keeps the log entry with
 * {@code [hidden]}. An implementation never returns {@code -1} (or a positive value) just because the method could not be resolved: the unresolved
 * case is hidden.
 * <p>
 * Not a CDI bean in the core: the runtime integration (WildFly server manager, Quarkus adapter) creates one instance and passes the same instance
 * to the interceptor registration and to the service registration.
 *
 * @author Coffee
 * @since 4.0.0
 */
public interface ServiceMethodLogPolicy {

    /**
     * Logging of the direction is disabled ({@code LogSpecifier#noLog()}): the server log interceptor writes no request / response entry for it.
     * Any other value below {@code -1} means hidden.
     */
    int LOG_DISABLED = Integer.MIN_VALUE;

    /**
     * Request payload log size of the method.
     *
     * @param method
     *            method descriptor of the call
     * @return {@code 0} hidden, positive truncated, {@code -1} unlimited, {@link #LOG_DISABLED} no request entry
     */
    int requestLogSize(MethodDescriptor<?, ?> method);

    /**
     * Response payload log size of the method.
     *
     * @param method
     *            method descriptor of the call
     * @return {@code 0} hidden, positive truncated, {@code -1} unlimited, {@link #LOG_DISABLED} no response entry
     */
    int responseLogSize(MethodDescriptor<?, ?> method);
}
