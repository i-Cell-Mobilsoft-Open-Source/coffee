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
package hu.icellmobilsoft.coffee.grpc.wildfly.server.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.microprofile.config.Config;

import io.grpc.TlsServerCredentials.ClientAuth;

/**
 * Validated WildFly gRPC server configuration, read once at startup from MicroProfile Config under {@value #PREFIX}.
 * <p>
 * Keys are kebab-case, time values are ISO-8601 {@link Duration}s ({@code PT30S}). The camelCase keys and the {@code threadPool.*} keys of
 * Coff:ee 2.x/3.x are not supported: their presence fails the startup with the name of the replacement, there is no fallback.
 *
 * @author Coffee
 * @since 4.0.0
 */
public final class GrpcServerConfig {

    /** Prefix of every server key. */
    public static final String PREFIX = "coffee.grpc.server.";
    /** Port, default 8199. */
    public static final String PORT = PREFIX + "port";
    /** {@code NettyServerBuilder.maxConnectionAge}, Duration, default: unlimited. */
    public static final String MAX_CONNECTION_AGE = PREFIX + "max-connection-age";
    /** {@code NettyServerBuilder.maxConnectionAgeGrace}, Duration, default: unlimited. */
    public static final String MAX_CONNECTION_AGE_GRACE = PREFIX + "max-connection-age-grace";
    /** {@code NettyServerBuilder.maxConnectionIdle}, Duration, default: unlimited. */
    public static final String MAX_CONNECTION_IDLE = PREFIX + "max-connection-idle";
    /** {@code NettyServerBuilder.keepAliveTime}, Duration, default {@code PT5M}. */
    public static final String KEEP_ALIVE_TIME = PREFIX + "keep-alive-time";
    /** {@code NettyServerBuilder.keepAliveTimeout}, Duration, default {@code PT20S}. */
    public static final String KEEP_ALIVE_TIMEOUT = PREFIX + "keep-alive-timeout";
    /** {@code NettyServerBuilder.permitKeepAliveTime}, Duration, default {@code PT5M}. */
    public static final String PERMIT_KEEP_ALIVE_TIME = PREFIX + "permit-keep-alive-time";
    /** {@code NettyServerBuilder.permitKeepAliveWithoutCalls}, default {@code false}. */
    public static final String PERMIT_KEEP_ALIVE_WITHOUT_CALLS = PREFIX + "permit-keep-alive-without-calls";
    /** {@code NettyServerBuilder.maxInboundMessageSize}, bytes, default 4 MiB. */
    public static final String MAX_INBOUND_MESSAGE_SIZE = PREFIX + "max-inbound-message-size";
    /** {@code NettyServerBuilder.maxInboundMetadataSize}, bytes, default 8192. */
    public static final String MAX_INBOUND_METADATA_SIZE = PREFIX + "max-inbound-metadata-size";
    /** {@code NettyServerBuilder.maxConcurrentCallsPerConnection}, default {@value #DEFAULT_MAX_CONCURRENT_CALLS_PER_CONNECTION}. */
    public static final String MAX_CONCURRENT_CALLS_PER_CONNECTION = PREFIX + "max-concurrent-calls-per-connection";
    /** Pending executor task count from which a rate-limited warning is logged, default {@value #DEFAULT_PENDING_WARNING_THRESHOLD}. */
    public static final String EXECUTOR_PENDING_WARNING_THRESHOLD = PREFIX + "executor.pending-warning-threshold";
    /** PEM certificate chain file of the server; together with {@link #TLS_PRIVATE_KEY} it switches TLS on. */
    public static final String TLS_CERT_CHAIN = PREFIX + "tls.cert-chain";
    /** PEM PKCS#8 private key file of the server. */
    public static final String TLS_PRIVATE_KEY = PREFIX + "tls.private-key";
    /** PEM file of the CAs trusted for client certificates; required for, and only allowed with, {@code OPTIONAL}/{@code REQUIRE}. */
    public static final String TLS_TRUST_CERT = PREFIX + "tls.trust-cert";
    /** Client certificate mode: {@code NONE} (default), {@code OPTIONAL}, {@code REQUIRE}. */
    public static final String TLS_CLIENT_AUTH = PREFIX + "tls.client-auth";

    /** Default {@link #MAX_CONCURRENT_CALLS_PER_CONNECTION}. */
    public static final int DEFAULT_MAX_CONCURRENT_CALLS_PER_CONNECTION = 100;
    /** Default {@link #EXECUTOR_PENDING_WARNING_THRESHOLD}. */
    public static final int DEFAULT_PENDING_WARNING_THRESHOLD = 1000;

    private static final String LEGACY_THREAD_POOL_MESSAGE = "the gRPC server runs on the application-defined managed executor "
            + "[java:app/concurrent/coffeeGrpcServer]; size it with <managed-executor><name>java:app/concurrent/coffeeGrpcServer</name>"
            + "<max-async>n</max-async></managed-executor> in web.xml";

    /** Coff:ee 2.x/3.x key (after {@link #PREFIX}) to its replacement. */
    private static final Map<String, String> LEGACY_KEYS = Map.of(//
            "maxConnectionAge", MAX_CONNECTION_AGE + " (Duration, e.g. PT1H; the old value was in seconds)", //
            "maxConnectionAgeGrace", MAX_CONNECTION_AGE_GRACE + " (Duration; the old value was in seconds)", //
            "maxConnectionIdle", MAX_CONNECTION_IDLE + " (Duration; the old value was in seconds)", //
            "keepAliveTime", KEEP_ALIVE_TIME + " (Duration, e.g. PT5M; the old value was in minutes)", //
            "keepAliveTimeout", KEEP_ALIVE_TIMEOUT + " (Duration, e.g. PT20S; the old value was in seconds)", //
            "permitKeepAliveTime", PERMIT_KEEP_ALIVE_TIME + " (Duration, e.g. PT5M; the old value was in minutes)", //
            "permitKeepAliveWithoutCalls", PERMIT_KEEP_ALIVE_WITHOUT_CALLS, //
            "maxInboundMessageSize", MAX_INBOUND_MESSAGE_SIZE, //
            "maxInboundMetadataSize", MAX_INBOUND_METADATA_SIZE);

    private final int listenPort;
    private final Optional<Duration> maxConnectionAge;
    private final Optional<Duration> maxConnectionAgeGrace;
    private final Optional<Duration> maxConnectionIdle;
    private final Duration keepAliveTime;
    private final Duration keepAliveTimeout;
    private final Duration permitKeepAliveTime;
    private final boolean permitKeepAliveWithoutCalls;
    private final int maxInboundMessageSize;
    private final int maxInboundMetadataSize;
    private final int maxConcurrentCallsPerConnection;
    private final int pendingWarningThreshold;
    private final Optional<Tls> tls;

    /**
     * Server TLS settings.
     *
     * @param certChain
     *            PEM certificate chain file
     * @param privateKey
     *            PEM PKCS#8 private key file
     * @param trustCert
     *            PEM file of the trusted client CAs, present exactly when {@code clientAuth} is not {@code NONE}
     * @param clientAuth
     *            client certificate mode
     */
    public record Tls(Path certChain, Path privateKey, Optional<Path> trustCert, ClientAuth clientAuth) {
    }

    private GrpcServerConfig(Config config) {
        listenPort = intValue(config, PORT, 8199, 0);
        if (listenPort > 65535) {
            throw invalid(PORT, listenPort, "must be between 0 and 65535");
        }
        maxConnectionAge = positiveDuration(config, MAX_CONNECTION_AGE);
        maxConnectionAgeGrace = nonNegativeDuration(config, MAX_CONNECTION_AGE_GRACE);
        maxConnectionIdle = positiveDuration(config, MAX_CONNECTION_IDLE);
        keepAliveTime = positiveDuration(config, KEEP_ALIVE_TIME).orElse(Duration.ofMinutes(5));
        keepAliveTimeout = positiveDuration(config, KEEP_ALIVE_TIMEOUT).orElse(Duration.ofSeconds(20));
        permitKeepAliveTime = nonNegativeDuration(config, PERMIT_KEEP_ALIVE_TIME).orElse(Duration.ofMinutes(5));
        permitKeepAliveWithoutCalls = config.getOptionalValue(PERMIT_KEEP_ALIVE_WITHOUT_CALLS, Boolean.class).orElse(Boolean.FALSE);
        maxInboundMessageSize = intValue(config, MAX_INBOUND_MESSAGE_SIZE, 4 * 1024 * 1024, 1);
        maxInboundMetadataSize = intValue(config, MAX_INBOUND_METADATA_SIZE, 8192, 1);
        maxConcurrentCallsPerConnection = intValue(config, MAX_CONCURRENT_CALLS_PER_CONNECTION, DEFAULT_MAX_CONCURRENT_CALLS_PER_CONNECTION, 1);
        pendingWarningThreshold = intValue(config, EXECUTOR_PENDING_WARNING_THRESHOLD, DEFAULT_PENDING_WARNING_THRESHOLD, 1);
        tls = readTls(config);
    }

    /**
     * Reads and validates the server configuration.
     *
     * @param config
     *            MicroProfile Config
     * @return validated configuration
     * @throws IllegalStateException
     *             if a legacy key is present or a value is invalid or contradictory; the message names the key
     */
    public static GrpcServerConfig read(Config config) {
        rejectLegacyKeys(config);
        return new GrpcServerConfig(config);
    }

    private static void rejectLegacyKeys(Config config) {
        List<String> problems = new ArrayList<>();
        for (String name : config.getPropertyNames()) {
            if (!name.startsWith(PREFIX)) {
                continue;
            }
            String key = name.substring(PREFIX.length());
            if (key.startsWith("threadPool.") || key.startsWith("threadpool.")) {
                problems.add("[" + name + "] is not supported: " + LEGACY_THREAD_POOL_MESSAGE);
            } else if (LEGACY_KEYS.containsKey(key)) {
                problems.add("[" + name + "] is not supported, use [" + LEGACY_KEYS.get(key) + "]");
            }
        }
        if (!problems.isEmpty()) {
            problems.sort(null);
            throw new IllegalStateException("Unsupported Coff:ee 3.x gRPC server configuration: " + String.join("; ", problems));
        }
    }

    private static Optional<Tls> readTls(Config config) {
        Optional<Path> certChain = config.getOptionalValue(TLS_CERT_CHAIN, String.class).map(Path::of);
        Optional<Path> privateKey = config.getOptionalValue(TLS_PRIVATE_KEY, String.class).map(Path::of);
        Optional<Path> trustCert = config.getOptionalValue(TLS_TRUST_CERT, String.class).map(Path::of);
        Optional<String> clientAuthValue = config.getOptionalValue(TLS_CLIENT_AUTH, String.class);
        if (certChain.isEmpty() && privateKey.isEmpty()) {
            if (trustCert.isPresent() || clientAuthValue.isPresent()) {
                throw new IllegalStateException("[" + TLS_TRUST_CERT + "] and [" + TLS_CLIENT_AUTH + "] need server TLS: set [" + TLS_CERT_CHAIN
                        + "] and [" + TLS_PRIVATE_KEY + "]");
            }
            return Optional.empty();
        }
        if (certChain.isEmpty() || privateKey.isEmpty()) {
            throw new IllegalStateException("[" + TLS_CERT_CHAIN + "] and [" + TLS_PRIVATE_KEY + "] must be set together");
        }
        ClientAuth clientAuth = clientAuthValue.map(GrpcServerConfig::clientAuth).orElse(ClientAuth.NONE);
        if (clientAuth == ClientAuth.NONE && trustCert.isPresent()) {
            throw new IllegalStateException("[" + TLS_TRUST_CERT + "] is only used with [" + TLS_CLIENT_AUTH + "] OPTIONAL or REQUIRE");
        }
        if (clientAuth != ClientAuth.NONE && trustCert.isEmpty()) {
            throw new IllegalStateException("[" + TLS_CLIENT_AUTH + "=" + clientAuth + "] needs [" + TLS_TRUST_CERT + "]");
        }
        readable(TLS_CERT_CHAIN, certChain.get());
        readable(TLS_PRIVATE_KEY, privateKey.get());
        trustCert.ifPresent(p -> readable(TLS_TRUST_CERT, p));
        return Optional.of(new Tls(certChain.get(), privateKey.get(), trustCert, clientAuth));
    }

    private static ClientAuth clientAuth(String value) {
        try {
            return ClientAuth.valueOf(value.trim());
        } catch (IllegalArgumentException e) {
            throw invalid(TLS_CLIENT_AUTH, value, "allowed values: NONE, OPTIONAL, REQUIRE");
        }
    }

    private static void readable(String key, Path path) {
        if (!Files.isReadable(path)) {
            throw invalid(key, path, "file is not readable");
        }
    }

    private static int intValue(Config config, String key, int defaultValue, int min) {
        int value = config.getOptionalValue(key, Integer.class).orElse(defaultValue);
        if (value < min) {
            throw invalid(key, value, "must be at least " + min);
        }
        return value;
    }

    private static Optional<Duration> positiveDuration(Config config, String key) {
        Optional<Duration> value = config.getOptionalValue(key, Duration.class);
        if (value.isPresent() && (value.get().isNegative() || value.get().isZero())) {
            throw invalid(key, value.get(), "must be positive");
        }
        return value;
    }

    private static Optional<Duration> nonNegativeDuration(Config config, String key) {
        Optional<Duration> value = config.getOptionalValue(key, Duration.class);
        if (value.isPresent() && value.get().isNegative()) {
            throw invalid(key, value.get(), "must not be negative");
        }
        return value;
    }

    private static IllegalStateException invalid(String key, Object value, String reason) {
        return new IllegalStateException("Invalid gRPC server configuration [" + key + "=" + value + "]: " + reason);
    }

    /**
     * Returns the listen port.
     *
     * @return listen port, 0 binds an ephemeral port
     */
    public int getPort() {
        return listenPort;
    }

    /**
     * Returns the maximum connection age.
     *
     * @return maximum connection age, empty: unlimited
     */
    public Optional<Duration> getMaxConnectionAge() {
        return maxConnectionAge;
    }

    /**
     * Returns the grace time after the maximum connection age.
     *
     * @return grace time after the maximum connection age, empty: unlimited
     */
    public Optional<Duration> getMaxConnectionAgeGrace() {
        return maxConnectionAgeGrace;
    }

    /**
     * Returns the maximum idle time of a connection.
     *
     * @return maximum idle time of a connection, empty: unlimited
     */
    public Optional<Duration> getMaxConnectionIdle() {
        return maxConnectionIdle;
    }

    /**
     * Returns the server keepalive ping interval.
     *
     * @return server keepalive ping interval
     */
    public Duration getKeepAliveTime() {
        return keepAliveTime;
    }

    /**
     * Returns the server keepalive ping timeout.
     *
     * @return server keepalive ping timeout
     */
    public Duration getKeepAliveTimeout() {
        return keepAliveTimeout;
    }

    /**
     * Returns the the most aggressive client keepalive interval the server permits.
     *
     * @return the most aggressive client keepalive interval the server permits
     */
    public Duration getPermitKeepAliveTime() {
        return permitKeepAliveTime;
    }

    /**
     * Returns the whether client keepalive pings are permitted without active calls.
     *
     * @return whether client keepalive pings are permitted without active calls
     */
    public boolean isPermitKeepAliveWithoutCalls() {
        return permitKeepAliveWithoutCalls;
    }

    /**
     * Returns the maximum inbound message size in bytes.
     *
     * @return maximum inbound message size in bytes
     */
    public int getMaxInboundMessageSize() {
        return maxInboundMessageSize;
    }

    /**
     * Returns the maximum inbound metadata size in bytes.
     *
     * @return maximum inbound metadata size in bytes
     */
    public int getMaxInboundMetadataSize() {
        return maxInboundMetadataSize;
    }

    /**
     * Returns the maximum concurrent calls per connection.
     *
     * @return maximum concurrent calls per connection; further calls of that connection wait in the client
     */
    public int getMaxConcurrentCallsPerConnection() {
        return maxConcurrentCallsPerConnection;
    }

    /**
     * Returns the pending executor task count from which a warning is logged.
     *
     * @return pending executor task count from which a warning is logged
     */
    public int getPendingWarningThreshold() {
        return pendingWarningThreshold;
    }

    /**
     * Returns the TLS settings.
     *
     * @return TLS settings, empty: plaintext
     */
    public Optional<Tls> getTls() {
        return tls;
    }
}
