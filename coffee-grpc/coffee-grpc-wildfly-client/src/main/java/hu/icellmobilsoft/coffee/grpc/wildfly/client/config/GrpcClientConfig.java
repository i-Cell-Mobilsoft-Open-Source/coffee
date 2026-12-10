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
package hu.icellmobilsoft.coffee.grpc.wildfly.client.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.apache.commons.lang3.StringUtils;
import org.eclipse.microprofile.config.Config;

import hu.icellmobilsoft.coffee.grpc.core.config.GrpcLogConfig;
import hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifier;

/**
 * Reads and validates the {@code coffee.grpc.client.<key>.*} MicroProfile Config keys of one gRPC client connection.
 * <p>
 * Supported keys (kebab-case, a legacy camelCase key makes the validation fail with the name of its replacement):
 * <ul>
 * <li>{@code host} (default {@code localhost}), {@code port} (default {@code 8199})</li>
 * <li>{@code max-inbound-metadata-size} (default {@code 8192})</li>
 * <li>{@code plain-text} (mandatory, no default: {@code true} plain text, {@code false} TLS with the system trust store or
 * {@code tls.trust-cert})</li>
 * <li>{@code tls.trust-cert} (PEM file of the trusted certificates, not allowed together with {@code plain-text=true})</li>
 * <li>{@code authority} (authority override, also used for the TLS host name check)</li>
 * <li>{@code deadline} (ISO-8601 duration, applied only when the caller has no deadline of its own)</li>
 * <li>{@code request-log-size}, {@code response-log-size} (override of the global {@code coffee.grpc.log.client.*-size})</li>
 * </ul>
 *
 * @since 4.0.0
 */
@ApplicationScoped
public class GrpcClientConfig {

    /** Prefix of the client keys. */
    public static final String GRPC_CLIENT_PREFIX = "coffee.grpc.client";
    /** Host key. */
    public static final String HOST = "host";
    /** Port key. */
    public static final String PORT = "port";
    /** Maximum inbound metadata size key. */
    public static final String MAX_INBOUND_METADATA_SIZE = "max-inbound-metadata-size";
    /** Plain text key. */
    public static final String PLAIN_TEXT = "plain-text";
    /** Trusted certificate file key. */
    public static final String TLS_TRUST_CERT = "tls.trust-cert";
    /** Authority key. */
    public static final String AUTHORITY = "authority";
    /** Default deadline key. */
    public static final String DEADLINE = "deadline";
    /** Request payload log size key. */
    public static final String REQUEST_LOG_SIZE = "request-log-size";
    /** Response payload log size key. */
    public static final String RESPONSE_LOG_SIZE = "response-log-size";

    private static final Map<String, String> LEGACY_KEYS = Map.of(//
            "maxInboundMetadataSize", MAX_INBOUND_METADATA_SIZE, //
            "requestLogSize", REQUEST_LOG_SIZE, //
            "responseLogSize", RESPONSE_LOG_SIZE);

    @Inject
    private Config config;

    @Inject
    private GrpcLogConfig logConfig;

    /**
     * Default constructor, constructs a new object.
     */
    public GrpcClientConfig() {
        super();
    }

    /**
     * Resolved connection settings of one client key.
     *
     * @param host
     *            target host
     * @param port
     *            target port
     * @param maxInboundMetadataSize
     *            maximum inbound metadata size in bytes
     * @param plainText
     *            explicit plain text connection
     * @param trustCert
     *            PEM file of the trusted certificates, {@code null} for the system trust store
     * @param authority
     *            authority override, {@code null} if not set
     * @param deadline
     *            default deadline, {@code null} if not set
     */
    public record Settings(String host, int port, int maxInboundMetadataSize, boolean plainText, Path trustCert, String authority, Duration deadline) {
    }

    /**
     * Reads and validates the settings of the given key.
     *
     * @param configKey
     *            client config key
     * @return validated settings
     * @throws IllegalStateException
     *             with every problem found, if the configuration is invalid
     */
    public Settings settings(String configKey) {
        if (StringUtils.isBlank(configKey)) {
            throw new IllegalStateException("gRPC client configKey is required");
        }
        List<String> problems = new ArrayList<>();
        LEGACY_KEYS.forEach((legacy, replacement) -> {
            if (config.getOptionalValue(name(configKey, legacy), String.class).isPresent()) {
                problems.add("legacy key [" + name(configKey, legacy) + "] is not supported, use [" + name(configKey, replacement) + "]");
            }
        });
        String host = read(configKey, HOST, String.class, problems).orElse("localhost");
        if (StringUtils.isBlank(host)) {
            problems.add("[" + name(configKey, HOST) + "] must not be blank");
        }
        int port = read(configKey, PORT, Integer.class, problems).orElse(8199);
        if (port < 1 || port > 65535) {
            problems.add("[" + name(configKey, PORT) + "] must be between 1 and 65535, but is [" + port + "]");
        }
        int maxMetadata = read(configKey, MAX_INBOUND_METADATA_SIZE, Integer.class, problems).orElse(8192);
        if (maxMetadata < 1) {
            problems.add("[" + name(configKey, MAX_INBOUND_METADATA_SIZE) + "] must be positive, but is [" + maxMetadata + "]");
        }
        int problemCount = problems.size();
        Optional<Boolean> plainTextValue = read(configKey, PLAIN_TEXT, Boolean.class, problems);
        if (plainTextValue.isEmpty() && problems.size() == problemCount) {
            problems.add("[" + name(configKey, PLAIN_TEXT) + "] must be set explicitly: true for a plain text connection, false for TLS");
        }
        boolean plainText = plainTextValue.orElse(false);
        Path trustCert = read(configKey, TLS_TRUST_CERT, String.class, problems).map(Path::of).orElse(null);
        if (trustCert != null) {
            if (plainText) {
                problems.add("[" + name(configKey, PLAIN_TEXT) + "=true] contradicts [" + name(configKey, TLS_TRUST_CERT) + "]");
            } else if (!Files.isRegularFile(trustCert) || !Files.isReadable(trustCert)) {
                problems.add("[" + name(configKey, TLS_TRUST_CERT) + "] is not a readable file: [" + trustCert + "]");
            } else {
                checkCertificates(configKey, trustCert, problems);
            }
        }
        String authority = read(configKey, AUTHORITY, String.class, problems).orElse(null);
        if (authority != null && StringUtils.isBlank(authority)) {
            problems.add("[" + name(configKey, AUTHORITY) + "] must not be blank");
        }
        Duration deadline = read(configKey, DEADLINE, Duration.class, problems).orElse(null);
        if (deadline != null && (deadline.isZero() || deadline.isNegative())) {
            problems.add("[" + name(configKey, DEADLINE) + "] must be a positive duration, but is [" + deadline + "]");
        }
        checkLogSize(configKey, REQUEST_LOG_SIZE, problems);
        checkLogSize(configKey, RESPONSE_LOG_SIZE, problems);
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Invalid gRPC client configuration of key [" + configKey + "]: " + String.join("; ", problems));
        }
        return new Settings(host, port, maxMetadata, plainText, trustCert, authority, deadline);
    }

    /**
     * Request payload log size of the client key: the per key {@code request-log-size} wins over the global
     * {@code coffee.grpc.log.client.request-size}, otherwise the payload stays hidden.
     *
     * @param configKey
     *            client config key
     * @return {@code 0} hidden, {@code -1} unlimited, positive truncation limit
     */
    public int requestLogSize(String configKey) {
        return config.getOptionalValue(name(configKey, REQUEST_LOG_SIZE), Integer.class).orElseGet(logConfig::clientRequestSize);
    }

    /**
     * Response payload log size of the client key, same rules as {@link #requestLogSize(String)}.
     *
     * @param configKey
     *            client config key
     * @return {@code 0} hidden, {@code -1} unlimited, positive truncation limit
     */
    public int responseLogSize(String configKey) {
        return config.getOptionalValue(name(configKey, RESPONSE_LOG_SIZE), Integer.class).orElseGet(logConfig::clientResponseSize);
    }

    private static void checkCertificates(String configKey, Path trustCert, List<String> problems) {
        try (InputStream in = Files.newInputStream(trustCert)) {
            if (CertificateFactory.getInstance("X.509").generateCertificates(in).isEmpty()) {
                problems.add("[" + name(configKey, TLS_TRUST_CERT) + "] contains no certificate: [" + trustCert + "]");
            }
        } catch (IOException | GeneralSecurityException e) {
            problems.add("[" + name(configKey, TLS_TRUST_CERT) + "] does not contain usable PEM certificates: [" + trustCert + "]");
        }
    }

    private void checkLogSize(String configKey, String key, List<String> problems) {
        read(configKey, key, Integer.class, problems).filter(size -> size < LogSpecifier.UNLIMIT)
                .ifPresent(size -> problems.add("[" + name(configKey, key) + "] must be -1 (unlimited), 0 (hidden) or positive, but is [" + size + "]"));
    }

    private <T> Optional<T> read(String configKey, String key, Class<T> type, List<String> problems) {
        try {
            return config.getOptionalValue(name(configKey, key), type);
        } catch (RuntimeException e) {
            problems.add("[" + name(configKey, key) + "] is not a valid " + type.getSimpleName() + ": " + e.getMessage());
            return Optional.empty();
        }
    }

    private static String name(String configKey, String key) {
        return String.join(".", GRPC_CLIENT_PREFIX, configKey, key);
    }
}
