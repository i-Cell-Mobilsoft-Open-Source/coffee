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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;

/**
 * Explicit separate server mode fails the startup before the separate gRPC listener is bound.
 * <p>
 * The test binds the separate server port before the start. Without the enforcement Quarkus tries to bind its separate listener and only
 * logs {@code QuarkusBindException: Port already bound: 9201} (the start does not fail), so the expected configuration error proves the
 * rejection and the absence of that log line proves that no bind was attempted.
 *
 * @author Coffee
 * @since 4.0.0
 */
class ServerModeSeparateRejectedTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(EchoGrpc.SERVICE_CLASSES))
            .overrideConfigKey(ServerModeAssert.USE_SEPARATE_SERVER, "true")
            .overrideConfigKey("quarkus.grpc.server.test-port", String.valueOf(EchoGrpc.PORT))
            .overrideConfigKey("quarkus.http.test-port", String.valueOf(EchoGrpc.HTTP_PORT))
            .setBeforeAllCustomizer(ServerModeAssert::occupySeparatePort)
            .setAfterAllCustomizer(ServerModeAssert::releaseSeparatePort)
            .assertException(thrown -> ServerModeAssert.assertRejected(thrown, ServerModeAssert.USE_SEPARATE_SERVER));

    @Test
    void startupFails() {
        // QuarkusExtensionTest skips the test methods when the startup fails as expected: the assertions run in assertException
    }
}
