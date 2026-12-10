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

import java.nio.file.Path;
import java.time.Duration;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import jakarta.inject.Inject;

import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import hu.icellmobilsoft.coffee.grpc.wildfly.client.TestSupport;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.extension.ClientTestConfigSource;

@EnableWeld
class GrpcClientConfigTest {

    private static final String TRUST = "src/test/resources/tls/server.crt";

    @WeldSetup
    WeldInitiator weld = WeldInitiator.of(TestSupport.weld(false));

    @Inject
    GrpcClientConfig config;

    @AfterEach
    void tearDown() {
        ClientTestConfigSource.clear();
    }

    private static void set(String key, String name, String value) {
        ClientTestConfigSource.set(String.join(".", GrpcClientConfig.GRPC_CLIENT_PREFIX, key, name), value);
    }

    private String problem(String key) {
        return Assertions.assertThrows(IllegalStateException.class, () -> config.settings(key)).getMessage();
    }

    @Test
    @DisplayName("defaults: localhost:8199, system trust store with plain-text=false, no authority, no deadline")
    void defaults() {
        set("a", GrpcClientConfig.PLAIN_TEXT, "false");
        GrpcClientConfig.Settings s = config.settings("a");
        Assertions.assertEquals(new GrpcClientConfig.Settings("localhost", 8199, 8192, false, null, null, null), s);
    }

    static Stream<Arguments> validEdgeValues() {
        return Stream.of(//
                edge(GrpcClientConfig.PLAIN_TEXT, "true", (c, k) -> c.settings(k).plainText(), true),
                edge(GrpcClientConfig.PLAIN_TEXT, "false", (c, k) -> c.settings(k).plainText(), false),
                edge(GrpcClientConfig.PORT, "1", (c, k) -> c.settings(k).port(), 1),
                edge(GrpcClientConfig.PORT, "65535", (c, k) -> c.settings(k).port(), 65535),
                edge(GrpcClientConfig.MAX_INBOUND_METADATA_SIZE, "1", (c, k) -> c.settings(k).maxInboundMetadataSize(), 1),
                edge(GrpcClientConfig.DEADLINE, "PT0.001S", (c, k) -> c.settings(k).deadline(), Duration.ofMillis(1)),
                edge(GrpcClientConfig.AUTHORITY, "svc.example.org", (c, k) -> c.settings(k).authority(), "svc.example.org"),
                edge(GrpcClientConfig.REQUEST_LOG_SIZE, "-1", (c, k) -> c.requestLogSize(k), -1),
                edge(GrpcClientConfig.REQUEST_LOG_SIZE, "0", (c, k) -> c.requestLogSize(k), 0),
                edge(GrpcClientConfig.RESPONSE_LOG_SIZE, "-1", (c, k) -> c.responseLogSize(k), -1),
                edge(GrpcClientConfig.RESPONSE_LOG_SIZE, "0", (c, k) -> c.responseLogSize(k), 0));
    }

    private static Arguments edge(String name, String value, BiFunction<GrpcClientConfig, String, Object> read, Object expected) {
        return Arguments.of(name, value, read, expected);
    }

    @ParameterizedTest(name = "{0}={1}")
    @MethodSource("validEdgeValues")
    @DisplayName("plain-text is explicit (true and false both pass), the boundary values of every other key are accepted and read back")
    void validEdgeValues(String name, String value, BiFunction<GrpcClientConfig, String, Object> read, Object expected) {
        if (!GrpcClientConfig.PLAIN_TEXT.equals(name)) {
            set("a", GrpcClientConfig.PLAIN_TEXT, "false");
        }
        set("a", name, value);
        Assertions.assertEquals(expected, read.apply(config, "a"));
    }

    @Test
    @DisplayName("every supported key is read")
    void allKeys() {
        set("a", GrpcClientConfig.HOST, "example.org");
        set("a", GrpcClientConfig.PORT, "9443");
        set("a", GrpcClientConfig.MAX_INBOUND_METADATA_SIZE, "16384");
        set("a", GrpcClientConfig.PLAIN_TEXT, "false");
        set("a", GrpcClientConfig.TLS_TRUST_CERT, TRUST);
        set("a", GrpcClientConfig.AUTHORITY, "svc.example.org");
        set("a", GrpcClientConfig.DEADLINE, "PT2.5S");
        Assertions.assertEquals(
                new GrpcClientConfig.Settings("example.org", 9443, 16384, false, Path.of(TRUST), "svc.example.org", Duration.ofMillis(2500)),
                config.settings("a"));
        set("b", GrpcClientConfig.PLAIN_TEXT, "true");
        Assertions.assertTrue(config.settings("b").plainText());
    }

    @Test
    @DisplayName("legacy camelCase keys fail explicitly and name their replacement, there is no fallback")
    void legacyKeys() {
        set("a", "maxInboundMetadataSize", "100");
        set("a", "requestLogSize", "10");
        set("a", "responseLogSize", "10");
        String message = problem("a");
        Assertions.assertTrue(message.contains("[coffee.grpc.client.a.maxInboundMetadataSize] is not supported, use [coffee.grpc.client.a.max-inbound-metadata-size]"), message);
        Assertions.assertTrue(message.contains("use [coffee.grpc.client.a.request-log-size]"), message);
        Assertions.assertTrue(message.contains("use [coffee.grpc.client.a.response-log-size]"), message);
    }

    static Stream<Arguments> invalidSingleSetting() {
        String plain = GrpcClientConfig.PLAIN_TEXT;
        return Stream.of(//
                bad("[coffee.grpc.client.a.plain-text] must be set explicitly", new String[0]),
                bad("contradicts", plain, "true", GrpcClientConfig.TLS_TRUST_CERT, TRUST),
                bad("not a readable file", plain, "false", GrpcClientConfig.TLS_TRUST_CERT, "does/not/exist.pem"),
                bad("not a readable file", plain, "false", GrpcClientConfig.TLS_TRUST_CERT, "src/test/resources/tls"),
                bad("coffee.grpc.client.a.tls.trust-cert", plain, "false", GrpcClientConfig.TLS_TRUST_CERT, "pom.xml"),
                bad("must be between 1 and 65535", plain, "false", GrpcClientConfig.PORT, "0"),
                bad("must be between 1 and 65535", plain, "false", GrpcClientConfig.PORT, "65536"),
                bad("coffee.grpc.client.a.port", plain, "false", GrpcClientConfig.PORT, "not-a-number"),
                bad("must be positive", plain, "false", GrpcClientConfig.MAX_INBOUND_METADATA_SIZE, "0"),
                bad("must not be blank", plain, "false", GrpcClientConfig.HOST, " "),
                bad("must not be blank", plain, "false", GrpcClientConfig.AUTHORITY, " "),
                bad("must be a positive duration", plain, "false", GrpcClientConfig.DEADLINE, "PT0S"),
                bad("must be a positive duration", plain, "false", GrpcClientConfig.DEADLINE, "-PT1S"),
                bad("coffee.grpc.client.a.deadline", plain, "false", GrpcClientConfig.DEADLINE, "soon"),
                bad("must be -1 (unlimited), 0 (hidden) or positive", plain, "false", GrpcClientConfig.REQUEST_LOG_SIZE, "-2"),
                bad("must be -1 (unlimited), 0 (hidden) or positive", plain, "false", GrpcClientConfig.RESPONSE_LOG_SIZE, "-2"));
    }

    private static Arguments bad(String expectedFragment, String... nameValuePairs) {
        return Arguments.of(expectedFragment, nameValuePairs);
    }

    @ParameterizedTest(name = "{0} <- {1}")
    @MethodSource("invalidSingleSetting")
    @DisplayName("a single invalid or contradicting setting (missing plain-text, plain-text with a TLS setting, missing or unusable trust file, out of range values) is rejected with the matching message")
    void invalidSingleSetting(String expectedFragment, String[] nameValuePairs) {
        for (int i = 0; i < nameValuePairs.length; i += 2) {
            set("a", nameValuePairs[i], nameValuePairs[i + 1]);
        }
        String message = problem("a");
        Assertions.assertTrue(message.contains(expectedFragment), message);
    }

    @Test
    @DisplayName("invalid values are all reported at once")
    void invalidValues() {
        set("a", GrpcClientConfig.PORT, "70000");
        set("a", GrpcClientConfig.DEADLINE, "PT0S");
        set("a", GrpcClientConfig.MAX_INBOUND_METADATA_SIZE, "0");
        set("a", GrpcClientConfig.REQUEST_LOG_SIZE, "-2");
        set("a", GrpcClientConfig.AUTHORITY, " ");
        String message = problem("a");
        for (String key : new String[] { "port", "deadline", "max-inbound-metadata-size", "request-log-size", "authority" }) {
            Assertions.assertTrue(message.contains("coffee.grpc.client.a." + key), key + ": " + message);
        }
        set("b", GrpcClientConfig.PORT, "not-a-number");
        Assertions.assertTrue(problem("b").contains("coffee.grpc.client.b.port"));
        set("c", GrpcClientConfig.DEADLINE, "soon");
        Assertions.assertTrue(problem("c").contains("coffee.grpc.client.c.deadline"));
        Assertions.assertTrue(Assertions.assertThrows(IllegalStateException.class, () -> config.settings(" ")).getMessage().contains("required"));
    }

    @Test
    @DisplayName("log size: hidden by default, global value, per key override wins, -1 unlimited")
    void logSizePrecedence() {
        Assertions.assertEquals(0, config.requestLogSize("a"));
        Assertions.assertEquals(0, config.responseLogSize("a"));
        ClientTestConfigSource.set("coffee.grpc.log.client.request-size", "40");
        ClientTestConfigSource.set("coffee.grpc.log.client.response-size", "-1");
        Assertions.assertEquals(40, config.requestLogSize("a"));
        Assertions.assertEquals(-1, config.responseLogSize("a"));
        set("a", GrpcClientConfig.REQUEST_LOG_SIZE, "7");
        set("a", GrpcClientConfig.RESPONSE_LOG_SIZE, "0");
        Assertions.assertEquals(7, config.requestLogSize("a"));
        Assertions.assertEquals(0, config.responseLogSize("a"));
        Assertions.assertEquals(40, config.requestLogSize("b"));
    }
}
