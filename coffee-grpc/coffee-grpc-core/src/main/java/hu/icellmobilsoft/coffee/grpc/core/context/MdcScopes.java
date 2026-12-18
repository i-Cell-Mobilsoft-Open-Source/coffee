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

import hu.icellmobilsoft.coffee.se.logging.mdc.MDC;

/**
 * Helper of the built-in propagators: a {@link Scope} over one MDC key.
 *
 * @author Coffee
 * @since 4.0.0
 */
final class MdcScopes {

    private MdcScopes() {
        super();
    }

    /**
     * Sets one MDC key and returns the scope restoring the previous value of this key only. A single {@code MDC.put} is the only state change, so
     * the operation is atomic: if it throws, nothing is changed. The whole MDC is never cleared or replaced.
     *
     * @param key
     *            MDC key
     * @param value
     *            new value
     * @return scope restoring the previous value of the key, or removing the key if it had none
     */
    static Scope set(String key, String value) {
        String previous = MDC.get(key);
        MDC.put(key, value);
        return () -> {
            if (previous == null) {
                MDC.remove(key);
            } else {
                MDC.put(key, previous);
            }
        };
    }
}
