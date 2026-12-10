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
package hu.icellmobilsoft.coffee.grpc.core.config;

import jakarta.enterprise.context.ApplicationScoped;

import org.eclipse.microprofile.config.ConfigProvider;

import hu.icellmobilsoft.coffee.se.logging.Logger;

/**
 * Reads the {@value #ENABLED_KEY} switch of the context propagation.
 * <p>
 * When the propagation is disabled the runtime integration builds the context and client interceptors with an empty propagator list: the
 * {@code CALL_CONTEXT} is still created (the error handling needs it), but no propagator extracts, attaches or injects anything.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
public class GrpcPropagationConfig {

    /**
     * Config key of the propagation switch, default {@code true}.
     */
    public static final String ENABLED_KEY = "coffee.grpc.propagation.enabled";

    private static final Logger LOG = Logger.getLogger(GrpcPropagationConfig.class);

    /**
     * Default constructor, constructs a new object.
     */
    public GrpcPropagationConfig() {
        super();
    }

    /**
     * Whether the context propagation is enabled.
     *
     * @return {@code true} unless {@value #ENABLED_KEY} is explicitly {@code false}; an unreadable value keeps the default {@code true}
     */
    public boolean isEnabled() {
        try {
            return ConfigProvider.getConfig().getOptionalValue(ENABLED_KEY, Boolean.class).orElse(Boolean.TRUE);
        } catch (RuntimeException e) {
            LOG.warn("Could not read [" + ENABLED_KEY + "], the propagation stays enabled", e);
            return true;
        }
    }
}
