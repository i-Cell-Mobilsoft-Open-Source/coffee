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

import org.eclipse.microprofile.config.Config;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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

    @Test
    @DisplayName("TLS: cert chain and key switch it on, client-auth NONE by default")
    void tlsServerOnly() {
        GrpcServerConfig c = GrpcServerConfig.read(
                config(Map.of("coffee.grpc.server.tls.cert-chain", TLS_DIR + "server.pem", "coffee.grpc.server.tls.private-key", TLS_DIR + "server.key")));
        GrpcServerConfig.Tls tls = c.getTls().orElseThrow();
        Assertions.assertEquals(Path.of(TLS_DIR + "server.pem"), tls.certChain());
        Assertions.assertEquals(ClientAuth.NONE, tls.clientAuth());
        Assertions.assertEquals(Optional.empty(), tls.trustCert());
    }

    @ParameterizedTest
    @ValueSource(strings = { "OPTIONAL", "REQUIRE" })
    @DisplayName("TLS: OPTIONAL and REQUIRE with a trust cert")
    void tlsClientAuth(String mode) {
        GrpcServerConfig c = GrpcServerConfig.read(config(Map.of("coffee.grpc.server.tls.cert-chain", TLS_DIR + "server.pem",
                "coffee.grpc.server.tls.private-key", TLS_DIR + "server.key", "coffee.grpc.server.tls.trust-cert", TLS_DIR + "ca.pem",
                "coffee.grpc.server.tls.client-auth", mode)));
        Assertions.assertEquals(ClientAuth.valueOf(mode), c.getTls().orElseThrow().clientAuth());
        Assertions.assertEquals(Optional.of(Path.of(TLS_DIR + "ca.pem")), c.getTls().orElseThrow().trustCert());
    }

    @Test
    @DisplayName("TLS: cert chain without key fails")
    void tlsUnpaired() {
        Assertions.assertTrue(fails(Map.of("coffee.grpc.server.tls.cert-chain", TLS_DIR + "server.pem")).getMessage().contains("together"));
        Assertions.assertTrue(fails(Map.of("coffee.grpc.server.tls.private-key", TLS_DIR + "server.key")).getMessage().contains("together"));
    }

    @Test
    @DisplayName("TLS: trust cert or client-auth without server TLS fails, no silent plaintext")
    void tlsSettingsWithoutServerTls() {
        fails(Map.of("coffee.grpc.server.tls.trust-cert", TLS_DIR + "ca.pem"));
        fails(Map.of("coffee.grpc.server.tls.client-auth", "REQUIRE"));
    }
}
