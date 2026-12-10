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

import jakarta.inject.Inject;

import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
    @DisplayName("defaults: localhost:8199, TLS with the system trust store, no authority, no deadline")
    void defaults() {
        GrpcClientConfig.Settings s = config.settings("a");
        Assertions.assertEquals(new GrpcClientConfig.Settings("localhost", 8199, 8192, false, null, null, null), s);
    }

    @Test
    @DisplayName("every supported key is read")
    void allKeys() {
        set("a", GrpcClientConfig.HOST, "example.org");
        set("a", GrpcClientConfig.PORT, "9443");
        set("a", GrpcClientConfig.MAX_INBOUND_METADATA_SIZE, "16384");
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

    @Test
    @DisplayName("plain-text=true together with a TLS setting is rejected, a missing trust file too")
    void contradictionsAndMissingFile() {
        set("a", GrpcClientConfig.PLAIN_TEXT, "true");
        set("a", GrpcClientConfig.TLS_TRUST_CERT, TRUST);
        Assertions.assertTrue(problem("a").contains("contradicts"));
        ClientTestConfigSource.clear();
        set("a", GrpcClientConfig.TLS_TRUST_CERT, "does/not/exist.pem");
        Assertions.assertTrue(problem("a").contains("not a readable file"));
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
