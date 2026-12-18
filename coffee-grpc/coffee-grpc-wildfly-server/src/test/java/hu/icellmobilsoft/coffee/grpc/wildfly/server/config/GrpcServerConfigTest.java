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

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import org.eclipse.microprofile.config.Config;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.grpc.TlsServerCredentials.ClientAuth;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;

/**
 * Server configuration keys, defaults, units, legacy key rejection and TLS combinations.
 *
 * @since 4.0.0
 */
public class GrpcServerConfigTest {

    public static final String TLS_DIR = "src/test/resources/tls/";

    public static Config config(Map<String, String> properties) {
        return new SmallRyeConfigBuilder().addDefaultInterceptors().withSources(new PropertiesConfigSource(properties, "test", 500)).build();
    }

    private static IllegalStateException fails(Map<String, String> properties) {
        Config config = config(properties);
        return Assertions.assertThrows(IllegalStateException.class, () -> GrpcServerConfig.read(config));
    }

    @Test
    @DisplayName("defaults: port 8199, keepalive PT5M/PT20S, permit PT5M, unlimited age and idle, 4 MiB/8192, 100 calls per connection, plaintext")
    void defaults() {
        GrpcServerConfig c = GrpcServerConfig.read(config(Map.of()));
        Assertions.assertEquals(8199, c.getPort());
        Assertions.assertEquals(Duration.ofMinutes(5), c.getKeepAliveTime());
        Assertions.assertEquals(Duration.ofSeconds(20), c.getKeepAliveTimeout());
        Assertions.assertEquals(Duration.ofMinutes(5), c.getPermitKeepAliveTime());
        Assertions.assertFalse(c.isPermitKeepAliveWithoutCalls());
        Assertions.assertEquals(Optional.empty(), c.getMaxConnectionAge());
        Assertions.assertEquals(Optional.empty(), c.getMaxConnectionAgeGrace());
        Assertions.assertEquals(Optional.empty(), c.getMaxConnectionIdle());
        Assertions.assertEquals(4 * 1024 * 1024, c.getMaxInboundMessageSize());
        Assertions.assertEquals(8192, c.getMaxInboundMetadataSize());
        Assertions.assertEquals(100, c.getMaxConcurrentCallsPerConnection());
        Assertions.assertEquals(1000, c.getPendingWarningThreshold());
        Assertions.assertEquals(Optional.empty(), c.getTls());
    }

    @Test
    @DisplayName("kebab-case keys with ISO-8601 durations are read with their unit")
    void kebabCaseDurations() {
        GrpcServerConfig c = GrpcServerConfig.read(config(Map.ofEntries(Map.entry("coffee.grpc.server.port", "9000"),
                Map.entry("coffee.grpc.server.max-connection-age", "PT1H"), Map.entry("coffee.grpc.server.max-connection-age-grace", "PT30S"),
                Map.entry("coffee.grpc.server.max-connection-idle", "PT10M"), Map.entry("coffee.grpc.server.keep-alive-time", "PT2M"),
                Map.entry("coffee.grpc.server.keep-alive-timeout", "PT5S"), Map.entry("coffee.grpc.server.permit-keep-alive-time", "PT1M"),
                Map.entry("coffee.grpc.server.permit-keep-alive-without-calls", "true"),
                Map.entry("coffee.grpc.server.max-inbound-message-size", "1024"), Map.entry("coffee.grpc.server.max-inbound-metadata-size", "512"),
                Map.entry("coffee.grpc.server.max-concurrent-calls-per-connection", "7"),
                Map.entry("coffee.grpc.server.executor.pending-warning-threshold", "50"))));
        Assertions.assertEquals(9000, c.getPort());
        Assertions.assertEquals(Optional.of(Duration.ofHours(1)), c.getMaxConnectionAge());
        Assertions.assertEquals(Optional.of(Duration.ofSeconds(30)), c.getMaxConnectionAgeGrace());
        Assertions.assertEquals(Optional.of(Duration.ofMinutes(10)), c.getMaxConnectionIdle());
        Assertions.assertEquals(Duration.ofMinutes(2), c.getKeepAliveTime());
        Assertions.assertEquals(Duration.ofSeconds(5), c.getKeepAliveTimeout());
        Assertions.assertEquals(Duration.ofMinutes(1), c.getPermitKeepAliveTime());
        Assertions.assertTrue(c.isPermitKeepAliveWithoutCalls());
        Assertions.assertEquals(1024, c.getMaxInboundMessageSize());
        Assertions.assertEquals(512, c.getMaxInboundMetadataSize());
        Assertions.assertEquals(7, c.getMaxConcurrentCallsPerConnection());
        Assertions.assertEquals(50, c.getPendingWarningThreshold());
    }

    @ParameterizedTest
    @ValueSource(strings = { "maxConnectionAge", "maxConnectionAgeGrace", "maxConnectionIdle", "keepAliveTime", "keepAliveTimeout",
            "permitKeepAliveTime", "permitKeepAliveWithoutCalls", "maxInboundMessageSize", "maxInboundMetadataSize" })
    @DisplayName("every Coff:ee 3.x camelCase server key fails the startup and names its kebab-case replacement")
    void legacyCamelCaseKeyFails(String legacyKey) {
        IllegalStateException e = fails(Map.of("coffee.grpc.server." + legacyKey, "5"));
        String kebab = legacyKey.replaceAll("([A-Z])", "-$1").toLowerCase();
        Assertions.assertTrue(e.getMessage().contains("[coffee.grpc.server." + legacyKey + "] is not supported"), e.getMessage());
        Assertions.assertTrue(e.getMessage().contains("coffee.grpc.server." + kebab), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = { "coffee.grpc.server.port=-1", "coffee.grpc.server.port=65536", "coffee.grpc.server.keep-alive-time=PT0S",
            "coffee.grpc.server.keep-alive-timeout=-PT1S", "coffee.grpc.server.max-connection-age=PT0S",
            "coffee.grpc.server.permit-keep-alive-time=-PT1S", "coffee.grpc.server.max-concurrent-calls-per-connection=0",
            "coffee.grpc.server.max-inbound-message-size=0", "coffee.grpc.server.executor.pending-warning-threshold=0" })
    @DisplayName("out of range values fail with the key name")
    void invalidValues(String property) {
        String[] kv = property.split("=", 2);
        IllegalStateException e = fails(Map.of(kv[0], kv[1]));
        Assertions.assertTrue(e.getMessage().contains(kv[0]), e.getMessage());
    }

    static Stream<Arguments> tlsValid() {
        return Stream.of(Arguments.of(null, false, ClientAuth.NONE), Arguments.of("OPTIONAL", true, ClientAuth.OPTIONAL),
                Arguments.of("REQUIRE", true, ClientAuth.REQUIRE));
    }

    @ParameterizedTest(name = "client-auth={0}, trust cert={1}")
    @MethodSource("tlsValid")
    @DisplayName("TLS: cert chain and key switch it on, client-auth NONE by default without trust cert, OPTIONAL and REQUIRE with a trust cert")
    void tlsValid(String clientAuthValue, boolean withTrust, ClientAuth expectedClientAuth) {
        Map<String, String> properties = new java.util.HashMap<>(Map.of("coffee.grpc.server.tls.cert-chain", TLS_DIR + "server.pem",
                "coffee.grpc.server.tls.private-key", TLS_DIR + "server.key"));
        if (withTrust) {
            properties.put("coffee.grpc.server.tls.trust-cert", TLS_DIR + "ca.pem");
        }
        if (clientAuthValue != null) {
            properties.put("coffee.grpc.server.tls.client-auth", clientAuthValue);
        }
        GrpcServerConfig.Tls tls = GrpcServerConfig.read(config(properties)).getTls().orElseThrow();
        Assertions.assertEquals(Path.of(TLS_DIR + "server.pem"), tls.certChain());
        Assertions.assertEquals(Path.of(TLS_DIR + "server.key"), tls.privateKey());
        Assertions.assertEquals(expectedClientAuth, tls.clientAuth());
        Assertions.assertEquals(withTrust ? Optional.of(Path.of(TLS_DIR + "ca.pem")) : Optional.empty(), tls.trustCert());
    }

    static Stream<Arguments> tlsInvalid() {
        String cert = "coffee.grpc.server.tls.cert-chain";
        String key = "coffee.grpc.server.tls.private-key";
        String trust = "coffee.grpc.server.tls.trust-cert";
        String auth = "coffee.grpc.server.tls.client-auth";
        String server = TLS_DIR + "server.pem";
        String serverKey = TLS_DIR + "server.key";
        String ca = TLS_DIR + "ca.pem";
        return Stream.of(//
                Arguments.of(Map.of(cert, server), "together"), //
                Arguments.of(Map.of(key, serverKey), "together"), //
                Arguments.of(Map.of(trust, ca), "need server TLS"), //
                Arguments.of(Map.of(auth, "REQUIRE"), "need server TLS"), //
                Arguments.of(Map.of(cert, TLS_DIR + "missing.pem", key, serverKey), "[" + cert + "=" + shown(TLS_DIR + "missing.pem") + "]: file is not readable"), //
                Arguments.of(Map.of(cert, server, key, TLS_DIR + "missing.key"), "[" + key + "=" + shown(TLS_DIR + "missing.key") + "]: file is not readable"), //
                Arguments.of(Map.of(cert, server, key, serverKey, auth, "REQUIRE", trust, TLS_DIR + "missing-ca.pem"),
                        "[" + trust + "=" + shown(TLS_DIR + "missing-ca.pem") + "]: file is not readable"), //
                Arguments.of(Map.of(cert, server, key, serverKey, auth, "SOMETIMES", trust, ca), "allowed values: NONE, OPTIONAL, REQUIRE"), //
                Arguments.of(Map.of(cert, server, key, serverKey, auth, "NONE", trust, ca), "is only used with"), //
                Arguments.of(Map.of(cert, server, key, serverKey, auth, "OPTIONAL"), "[" + auth + "=OPTIONAL] needs [" + trust + "]"), //
                Arguments.of(Map.of(cert, server, key, serverKey, auth, "REQUIRE"), "[" + auth + "=REQUIRE] needs [" + trust + "]"));
    }

    // the config message prints the Path, which uses the platform separator
    private static String shown(String path) {
        return Path.of(path).toString();
    }

    @ParameterizedTest
    @MethodSource("tlsInvalid")
    @DisplayName("TLS: unpaired cert chain or key, trust cert or client-auth without server TLS (no silent plaintext), unreadable files, unknown, NONE with trust and trustless OPTIONAL/REQUIRE client-auth fail")
    void tlsInvalid(Map<String, String> properties, String expectedFragment) {
        String message = fails(properties).getMessage();
        Assertions.assertTrue(message.contains(expectedFragment), message);
    }

    @ParameterizedTest
    @ValueSource(strings = { "threadPool.coreSize", "threadPool.maxSize", "threadpool.maxSize" })
    @DisplayName("Coff:ee 3.x threadPool.* keys fail the startup and point at the managed executor")
    void legacyThreadPoolKeyFails(String legacyKey) {
        IllegalStateException e = fails(Map.of("coffee.grpc.server." + legacyKey, "5"));
        Assertions.assertTrue(e.getMessage().contains("[coffee.grpc.server." + legacyKey + "] is not supported"), e.getMessage());
        Assertions.assertTrue(e.getMessage().contains("java:app/concurrent/coffeeGrpcServer"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 65535 })
    @DisplayName("the port boundaries 0 (ephemeral) and 65535 are accepted")
    void portBoundaries(int port) {
        Assertions.assertEquals(port, GrpcServerConfig.read(config(Map.of("coffee.grpc.server.port", String.valueOf(port)))).getPort());
    }
}
