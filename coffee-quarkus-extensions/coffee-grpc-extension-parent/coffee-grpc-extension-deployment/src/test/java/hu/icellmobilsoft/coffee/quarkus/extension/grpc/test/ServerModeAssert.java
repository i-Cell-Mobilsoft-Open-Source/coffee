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
package hu.icellmobilsoft.coffee.quarkus.extension.grpc.test;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.TimeUnit;

import org.eclipse.microprofile.config.ConfigProvider;
import org.eclipse.microprofile.config.ConfigValue;
import org.junit.jupiter.api.Assertions;

import io.grpc.ManagedChannel;

/**
 * Assertions of the supported gRPC server mode: the separate (grpc-netty) server is rejected before its listener is bound, the unified server
 * serves gRPC on the HTTP port.
 *
 * @author Coffee
 * @since 4.0.0
 */
final class ServerModeAssert {

    /** The Quarkus server mode property. */
    static final String USE_SEPARATE_SERVER = "quarkus.grpc.server.use-separate-server";

    /** The Quarkus xDS server property. */
    static final String XDS_ENABLED = "quarkus.grpc.server.xds.enabled";

    /** The Quarkus in-process server property. */
    static final String IN_PROCESS_ENABLED = "quarkus.grpc.server.in-process.enabled";

    /** Default test port of the Quarkus separate gRPC server. */
    static final int DEFAULT_SEPARATE_TEST_PORT = 9001;

    private static final String CONFIGURATION_EXCEPTION = "io.quarkus.runtime.configuration.ConfigurationException";

    private static ServerSocket occupied;

    private ServerModeAssert() {
    }

    /** Binds the separate server test port before the application starts. */
    static void occupySeparatePort() {
        try {
            occupied = new ServerSocket(EchoGrpc.PORT);
        } catch (IOException e) {
            throw new UncheckedIOException("port " + EchoGrpc.PORT + " is not free before the test", e);
        }
    }

    /** Releases the port bound by {@link #occupySeparatePort()}. */
    static void releaseSeparatePort() {
        try {
            if (occupied != null) {
                occupied.close();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            occupied = null;
        }
    }

    /** Asserts that the startup failed with the Coffee configuration error about the given key (and with no other cause, such as a bind error). */
    static void assertRejected(Throwable thrown, String key) {
        Throwable cause = thrown;
        while (cause != null && !CONFIGURATION_EXCEPTION.equals(cause.getClass().getName())) {
            cause = cause.getCause();
        }
        Assertions.assertNotNull(cause, () -> "no " + CONFIGURATION_EXCEPTION + " in " + stackTrace(thrown));
        String message = cause.getMessage();
        Assertions.assertTrue(message.contains(key), () -> "message does not name " + key + ": " + message);
        Assertions.assertTrue(message.contains(USE_SEPARATE_SERVER + "=false"), () -> "message does not name the supported mode: " + message);
        Assertions.assertTrue(message.contains("CVE-2026-47244"), () -> "message does not name the advisory: " + message);
        Assertions.assertTrue(occupied != null && !occupied.isClosed(), "the separate server port must stay bound by the test");
    }

    /** Asserts the effective value. */
    static void assertEffectiveUseSeparateServer(boolean expected) {
        ConfigValue value = ConfigProvider.getConfig().getConfigValue(USE_SEPARATE_SERVER);
        Assertions.assertEquals(String.valueOf(expected), value.getValue(),
                () -> "effective " + USE_SEPARATE_SERVER + " from " + value.getSourceName());
        Assertions.assertEquals(expected, ConfigProvider.getConfig().getValue(USE_SEPARATE_SERVER, Boolean.class));
    }

    /** Asserts that a gRPC call on the HTTP port is served (unified server) and that no separate gRPC listener is bound. */
    static void assertUnifiedServerOnly() throws InterruptedException {
        ManagedChannel channel = EchoGrpc.channel(EchoGrpc.HTTP_PORT);
        try {
            Assertions.assertNotNull(EchoGrpc.call(channel, EchoGrpc.CALL, "throw:ok", null));
        } finally {
            channel.shutdownNow();
            Assertions.assertTrue(channel.awaitTermination(10, TimeUnit.SECONDS));
        }
        assertNotListening(EchoGrpc.PORT);
        assertNotListening(DEFAULT_SEPARATE_TEST_PORT);
    }

    /** Asserts that nothing accepts connections on the given local port. */
    static void assertNotListening(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 1000);
            Assertions.fail("a listener accepts connections on port " + port);
        } catch (ConnectException expected) {
            // connection refused: no listener
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String stackTrace(Throwable thrown) {
        StringWriter writer = new StringWriter();
        thrown.printStackTrace(new PrintWriter(writer));
        return writer.toString();
    }
}
