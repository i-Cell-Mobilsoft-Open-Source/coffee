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

import io.grpc.Context;
import io.grpc.Metadata;

/**
 * SPI of gRPC call context propagation (CDI bean).
 * <p>
 * Ordering: a propagator may implement {@code jakarta.enterprise.inject.spi.Prioritized}; a higher value attaches first and its scope closes last.
 * Without {@code Prioritized} the priority is {@code 0}; equal values are ordered by class name.
 * <p>
 * Contract of {@link #attach(Context)}: it is atomic, or it rolls back its own partial changes before it throws, because the caller receives no
 * {@link Scope} from a failing {@code attach} and therefore cannot restore anything for it. The returned {@link Scope} restores only the keys this
 * propagator owns.
 *
 * @author Coffee
 * @since 4.0.0
 */
public interface GrpcContextPropagator {

    /**
     * Server side: reads the incoming request headers into the call {@link Context}.
     *
     * @param incoming
     *            request headers
     * @param current
     *            the context built so far
     * @return the context extended with the values of this propagator (or {@code current} unchanged)
     */
    Context extract(Metadata incoming, Context current);

    /**
     * Server side: applies the call context to the current thread (for example MDC values).
     *
     * @param ctx
     *            the captured call context
     * @return scope that restores the previous state on {@link Scope#close()}
     */
    default Scope attach(Context ctx) {
        return Scope.NOOP;
    }

    /**
     * Client side: writes the current context into the outgoing headers. Writes a key only if it is not present yet.
     *
     * @param outgoing
     *            outgoing request headers
     */
    void inject(Metadata outgoing);
}
