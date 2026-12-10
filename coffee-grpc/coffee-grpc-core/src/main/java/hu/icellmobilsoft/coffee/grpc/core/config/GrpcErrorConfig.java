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
import jakarta.inject.Inject;

import org.eclipse.microprofile.config.ConfigProvider;

import hu.icellmobilsoft.coffee.rest.projectstage.ProjectStage;
import hu.icellmobilsoft.coffee.se.logging.Logger;

/**
 * Error handling configuration of the Coffee gRPC core (MicroProfile Config).
 * <p>
 * {@value #DEBUG_INFO_KEY} (default {@code false}): if {@code true}, the Coffee mappers add a {@code com.google.rpc.DebugInfo} (stack trace and
 * message) to the error status, but only outside the {@code PRODUCTION} project stage. In {@code PRODUCTION} (also when
 * {@code coffee.app.projectStage} is not set) the option is ignored and DebugInfo is never emitted.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
public class GrpcErrorConfig {

    /**
     * Opt-in of {@code DebugInfo} in error responses outside production.
     */
    public static final String DEBUG_INFO_KEY = "coffee.grpc.error.debug-info";

    private static final Logger LOG = Logger.getLogger(GrpcErrorConfig.class);

    @Inject
    private ProjectStage projectStage;

    /**
     * Default constructor, constructs a new object.
     */
    public GrpcErrorConfig() {
        super();
    }

    /**
     * Whether the {@value #DEBUG_INFO_KEY} option is set to {@code true}. A missing or unreadable value means {@code false}.
     *
     * @return the configured opt-in
     */
    public boolean isDebugInfoRequested() {
        try {
            return ConfigProvider.getConfig().getOptionalValue(DEBUG_INFO_KEY, Boolean.class).orElse(Boolean.FALSE);
        } catch (RuntimeException e) {
            LOG.warn("Could not read [" + DEBUG_INFO_KEY + "], DebugInfo stays disabled", e);
            return false;
        }
    }

    /**
     * Whether the project stage is {@code PRODUCTION}. A missing stage counts as production (fail closed).
     *
     * @return {@code true} in production
     */
    public boolean isProductionStage() {
        return projectStage == null || projectStage.isProductionStage();
    }

    /**
     * Effective DebugInfo policy: {@link #isDebugInfoRequested()} and not {@link #isProductionStage()}.
     *
     * @return {@code true} if DebugInfo may be added to an error status
     */
    public boolean isDebugInfoEnabled() {
        return !isProductionStage() && isDebugInfoRequested();
    }
}
