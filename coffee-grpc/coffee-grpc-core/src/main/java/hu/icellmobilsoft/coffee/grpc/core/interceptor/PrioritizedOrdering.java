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
package hu.icellmobilsoft.coffee.grpc.core.interceptor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToIntFunction;

import jakarta.enterprise.inject.spi.Prioritized;

/**
 * Static helper of the single {@link Prioritized} ordering rule of Coffee gRPC interceptors and context propagators.
 * <p>
 * A higher {@link Prioritized#getPriority()} value means further out (an interceptor runs earlier on an incoming call, a propagator attaches earlier
 * and closes later). An object that does not implement {@link Prioritized} has priority {@code 0}. Equal values are ordered by class name, so the
 * order is deterministic.
 * <p>
 * This rule is separate from the exception mapper rule of the {@code ExceptionHandler} (hierarchy level first, then ascending {@code @Priority}).
 *
 * @author Coffee
 * @since 4.0.0
 */
public final class PrioritizedOrdering {

    private PrioritizedOrdering() {
        super();
    }

    /**
     * Priority of an object: {@link Prioritized#getPriority()} if it implements {@link Prioritized}, otherwise {@code 0}.
     *
     * @param object
     *            interceptor or propagator
     * @return priority value
     */
    public static int priorityOf(Object object) {
        return object instanceof Prioritized p ? p.getPriority() : 0;
    }

    /**
     * Comparator by ascending priority, then by name.
     *
     * @param <T>
     *            element type
     * @param priority
     *            priority of an element
     * @param name
     *            stable name of an element (for example a class name), tie breaker
     * @return comparator, ascending
     */
    public static <T> Comparator<T> ascending(ToIntFunction<? super T> priority, Function<? super T, String> name) {
        Comparator<T> byPriority = Comparator.comparingInt(priority);
        return byPriority.thenComparing(name, Comparator.nullsLast(Comparator.naturalOrder()));
    }

    /**
     * Returns a new list sorted by descending {@link #priorityOf(Object)} (outermost first); equal values by class name.
     *
     * @param <T>
     *            element type
     * @param items
     *            elements, not modified
     * @return new list, descending
     */
    public static <T> List<T> sortDescending(Collection<? extends T> items) {
        List<T> result = new ArrayList<>(items);
        Comparator<T> byPriorityDesc = Comparator.comparingInt((T o) -> priorityOf(o)).reversed();
        result.sort(byPriorityDesc.thenComparing(o -> o.getClass().getName()));
        return result;
    }
}
