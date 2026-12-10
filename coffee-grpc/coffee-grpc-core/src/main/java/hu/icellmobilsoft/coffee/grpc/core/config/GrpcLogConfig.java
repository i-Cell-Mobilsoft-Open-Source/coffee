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

import hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifier;
import hu.icellmobilsoft.coffee.se.logging.Logger;

/**
 * Global payload log sizes of the shared gRPC log interceptors.
 * <p>
 * Value semantics (the same as {@link LogSpecifier#maxEntityLogSize()}): {@code 0} the payload is hidden, a positive value is the maximum number
 * of logged characters (truncated), {@code -1} ({@link LogSpecifier#UNLIMIT}) the payload is logged unlimited. The default is hidden: a missing,
 * unreadable or invalid value never opens the payload.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
public class GrpcLogConfig {

    /**
     * Server request payload size, default hidden.
     */
    public static final String SERVER_REQUEST_SIZE_KEY = "coffee.grpc.log.server.request-size";

    /**
     * Server response payload size, default hidden.
     */
    public static final String SERVER_RESPONSE_SIZE_KEY = "coffee.grpc.log.server.response-size";

    /**
     * Client request payload size, default hidden.
     */
    public static final String CLIENT_REQUEST_SIZE_KEY = "coffee.grpc.log.client.request-size";

    /**
     * Client response payload size, default hidden.
     */
    public static final String CLIENT_RESPONSE_SIZE_KEY = "coffee.grpc.log.client.response-size";

    private static final Logger LOG = Logger.getLogger(GrpcLogConfig.class);

    /**
     * Default constructor, constructs a new object.
     */
    public GrpcLogConfig() {
        super();
    }

    /**
     * Global server request payload size.
     *
     * @return {@code 0} (hidden), positive (truncated) or {@code -1} (unlimited)
     */
    public int serverRequestSize() {
        return read(SERVER_REQUEST_SIZE_KEY);
    }

    /**
     * Global server response payload size.
     *
     * @return {@code 0} (hidden), positive (truncated) or {@code -1} (unlimited)
     */
    public int serverResponseSize() {
        return read(SERVER_RESPONSE_SIZE_KEY);
    }

    /**
     * Global client request payload size.
     *
     * @return {@code 0} (hidden), positive (truncated) or {@code -1} (unlimited)
     */
    public int clientRequestSize() {
        return read(CLIENT_REQUEST_SIZE_KEY);
    }

    /**
     * Global client response payload size.
     *
     * @return {@code 0} (hidden), positive (truncated) or {@code -1} (unlimited)
     */
    public int clientResponseSize() {
        return read(CLIENT_RESPONSE_SIZE_KEY);
    }

    private int read(String key) {
        try {
            int value = ConfigProvider.getConfig().getOptionalValue(key, Integer.class).orElse(LogSpecifier.NO_LOG);
            if (value < LogSpecifier.UNLIMIT) {
                LOG.warn("Invalid value of [" + key + "], the payload stays hidden");
                return LogSpecifier.NO_LOG;
            }
            return value;
        } catch (RuntimeException e) {
            LOG.warn("Could not read [" + key + "], the payload stays hidden", e);
            return LogSpecifier.NO_LOG;
        }
    }
}
