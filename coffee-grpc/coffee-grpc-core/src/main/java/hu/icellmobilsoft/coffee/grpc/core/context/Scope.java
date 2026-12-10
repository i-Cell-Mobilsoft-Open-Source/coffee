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
package hu.icellmobilsoft.coffee.grpc.core.context;

/**
 * Restoring scope of a {@link GrpcContextPropagator#attach(io.grpc.Context)} call.
 * <p>
 * The implementation saves the state it changes (for example the previous MDC values of its own keys) when it is created, and {@link #close()}
 * restores exactly that state. It restores only the keys it owns, so values of other owners (for example a {@code traceId} set by tracing) stay
 * untouched, and nested scopes restore the state of the enclosing scope. {@link #close()} does not throw checked exceptions.
 *
 * @author Coffee
 * @since 4.0.0
 */
@FunctionalInterface
public interface Scope extends AutoCloseable {

    /**
     * Scope that changed nothing and restores nothing.
     */
    Scope NOOP = () -> {
    };

    /**
     * Restores the state saved when the scope was opened.
     */
    @Override
    void close();
}
