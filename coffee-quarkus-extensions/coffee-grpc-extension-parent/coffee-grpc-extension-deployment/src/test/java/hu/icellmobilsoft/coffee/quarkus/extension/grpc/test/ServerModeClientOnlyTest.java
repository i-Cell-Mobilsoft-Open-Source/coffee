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

import jakarta.inject.Inject;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.grpc.BindableService;
import io.grpc.Channel;
import io.quarkus.arc.Arc;
import io.quarkus.grpc.GrpcClient;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A client-only application (no gRPC service) is not rejected, even with an explicit separate-server value: no gRPC server is started.
 *
 * @author Coffee
 * @since 4.0.0
 */
class ServerModeClientOnlyTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(ServerModeAssert.class))
            .overrideConfigKey(ServerModeAssert.USE_SEPARATE_SERVER, "true")
            .overrideConfigKey("quarkus.grpc.server.test-port", String.valueOf(EchoGrpc.PORT))
            .overrideConfigKey("quarkus.http.test-port", String.valueOf(EchoGrpc.HTTP_PORT))
            .overrideConfigKey("quarkus.grpc.clients.echo.host", "localhost")
            .overrideConfigKey("quarkus.grpc.clients.echo.test-port", String.valueOf(EchoGrpc.HTTP_PORT));

    @Inject
    @GrpcClient("echo")
    Channel channel;

    @Test
    void clientOnlyApplicationStarts() {
        Assertions.assertNotNull(channel);
        Assertions.assertTrue(Arc.container().select(BindableService.class).isUnsatisfied(), "client-only fixture has a gRPC service");
        ServerModeAssert.assertEffectiveUseSeparateServer(true);
        ServerModeAssert.assertNotListening(EchoGrpc.PORT);
        ServerModeAssert.assertNotListening(ServerModeAssert.DEFAULT_SEPARATE_TEST_PORT);
    }
}
