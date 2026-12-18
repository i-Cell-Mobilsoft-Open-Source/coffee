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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import hu.icellmobilsoft.coffee.grpc.core.interceptor.PrioritizedOrdering;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.Context;

/**
 * Applies a set of {@link GrpcContextPropagator}s to the current thread and returns one composite {@link Scope}.
 * <ul>
 * <li>Propagators attach in descending priority order ({@link PrioritizedOrdering}); the composite scope closes them in reverse order.</li>
 * <li>A failing {@code attach} is logged and skipped; the other propagators still attach. The attacher cannot roll back the partial change of a
 * failing propagator (it receives no scope from it): that is the propagator's own contract.</li>
 * <li>Every {@code close} is isolated: a failing close is logged, the others still close, nothing is rethrown.</li>
 * <li>Fatal JVM errors ({@link VirtualMachineError}) are not swallowed: already opened scopes are closed, then the error is rethrown.</li>
 * </ul>
 * The attacher never throws for a non-fatal failure of a propagator.
 *
 * @author Coffee
 * @since 4.0.0
 */
public final class GrpcContextAttacher {

    private static final Logger LOG = Logger.getLogger(GrpcContextAttacher.class);

    private GrpcContextAttacher() {
        super();
    }

    /**
     * Attaches every propagator with the given context.
     *
     * @param propagators
     *            propagators, may be {@code null} or empty
     * @param ctx
     *            captured call context
     * @return composite scope restoring the previous state, never {@code null}
     */
    public static Scope attach(Collection<? extends GrpcContextPropagator> propagators, Context ctx) {
        if (propagators == null || propagators.isEmpty()) {
            return Scope.NOOP;
        }
        List<GrpcContextPropagator> ordered = PrioritizedOrdering.sortDescending(propagators);
        List<Scope> opened = new ArrayList<>(ordered.size());
        for (GrpcContextPropagator propagator : ordered) {
            Scope scope;
            try {
                scope = propagator.attach(ctx);
            } catch (VirtualMachineError fatal) {
                closeAll(opened);
                throw fatal;
            } catch (Throwable e) {
                LOG.warn("gRPC context propagator [" + propagator.getClass().getName() + "] attach failed, skipped", e);
                continue;
            }
            if (scope != null) {
                opened.add(scope);
            }
        }
        if (opened.isEmpty()) {
            return Scope.NOOP;
        }
        return () -> closeAll(opened);
    }

    private static void closeAll(List<Scope> opened) {
        VirtualMachineError fatal = null;
        for (int i = opened.size() - 1; i >= 0; i--) {
            Scope scope = opened.get(i);
            try {
                scope.close();
            } catch (VirtualMachineError e) {
                if (fatal == null) {
                    fatal = e;
                }
            } catch (Throwable e) {
                LOG.warn("gRPC context scope [" + scope.getClass().getName() + "] close failed, ignored", e);
            }
        }
        if (fatal != null) {
            throw fatal;
        }
    }
}
