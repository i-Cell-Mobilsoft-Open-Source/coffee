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
package hu.icellmobilsoft.coffee.quarkus.extension.grpc.server;

import java.util.Set;

import io.quarkus.grpc.runtime.config.GrpcConfiguration;
import io.quarkus.grpc.runtime.config.GrpcServerConfiguration;
import io.quarkus.runtime.RuntimeValue;
import io.quarkus.runtime.annotations.Recorder;
import io.quarkus.runtime.configuration.ConfigurationException;

/**
 * Rejects the gRPC server modes that start a grpc-java Netty server ({@code NettyServerHandler}): the separate server and the xDS server. With
 * the Quarkus platform of this Coffee release (grpc-java 1.81.0) that transport is affected by the grpc-java part of CVE-2026-47244, so the only
 * supported mode is the unified server ({@code quarkus.grpc.server.use-separate-server=false}, gRPC on the Vert.x HTTP server).
 * <p>
 * Runs at runtime init before the Quarkus gRPC server initialization, on the effective runtime configuration (profiles, environment variables,
 * system properties), so the separate listener is never bound. An explicit separate setting is not overridden: the start fails.
 * <p>
 * Quarkus 3.40.2 starts the xDS and the in-process server only in separate server mode and ignores their keys on the unified server. Coffee
 * rejects an explicit {@code quarkus.grpc.server.xds.enabled=true} (grpc-java Netty server) and {@code quarkus.grpc.server.in-process.enabled=true}
 * (both default {@code false}) instead of letting them be ignored silently.
 *
 * @author Coffee
 * @since 4.0.0
 */
@Recorder
public class GrpcServerModeRecorder {

    private static final String USE_SEPARATE_SERVER = "quarkus.grpc.server.use-separate-server";

    private static final String XDS_ENABLED = "quarkus.grpc.server.xds.enabled";

    private static final String IN_PROCESS_ENABLED = "quarkus.grpc.server.in-process.enabled";

    private static final String REASON = "the grpc-java Netty server transport of the Quarkus platform (grpc-java 1.81.0) is affected by"
            + " CVE-2026-47244. Coffee supports only the unified gRPC server: set " + USE_SEPARATE_SERVER + "=false";

    private final RuntimeValue<GrpcConfiguration> grpcConfiguration;

    /**
     * Recorder with the Quarkus gRPC runtime configuration.
     *
     * @param grpcConfiguration
     *            Quarkus gRPC runtime configuration
     */
    public GrpcServerModeRecorder(RuntimeValue<GrpcConfiguration> grpcConfiguration) {
        this.grpcConfiguration = grpcConfiguration;
    }

    /**
     * Fails the start if the effective configuration selects a grpc-java Netty server.
     *
     * @throws ConfigurationException
     *             if {@code quarkus.grpc.server.use-separate-server}, {@code quarkus.grpc.server.xds.enabled} or
     *             {@code quarkus.grpc.server.in-process.enabled} is {@code true}
     */
    public void rejectNettyServer() {
        GrpcServerConfiguration server = grpcConfiguration.getValue().server();
        if (server.useSeparateServer()) {
            throw new ConfigurationException("Coffee gRPC: " + USE_SEPARATE_SERVER + "=true is not supported: " + REASON + ".",
                    Set.of(USE_SEPARATE_SERVER));
        }
        if (server.xds().enabled()) {
            throw new ConfigurationException("Coffee gRPC: " + XDS_ENABLED + "=true is not supported (the xDS server is a grpc-java Netty server): "
                    + REASON + " and " + XDS_ENABLED + "=false.", Set.of(XDS_ENABLED));
        }
        if (server.inProcess().enabled()) {
            throw new ConfigurationException("Coffee gRPC: " + IN_PROCESS_ENABLED
                    + "=true is not supported: Quarkus starts the in-process server only with " + USE_SEPARATE_SERVER
                    + "=true, which Coffee rejects (CVE-2026-47244); with " + USE_SEPARATE_SERVER + "=false the in-process server would not start. Set " + IN_PROCESS_ENABLED + "=false.", Set.of(IN_PROCESS_ENABLED));
        }
    }
}
