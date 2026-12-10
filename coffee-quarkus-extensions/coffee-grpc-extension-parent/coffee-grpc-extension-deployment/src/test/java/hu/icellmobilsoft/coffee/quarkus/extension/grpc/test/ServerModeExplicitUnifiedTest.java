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
 * Explicit unified mode is accepted; a separate-server value of another profile ({@code %prod}) does not affect the active ({@code test})
 * profile.
 *
 * @author Coffee
 * @since 4.0.0
 */
class ServerModeExplicitUnifiedTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(EchoGrpc.SERVICE_CLASSES).addClasses(ServerModeAssert.class))
            .overrideConfigKey(ServerModeAssert.USE_SEPARATE_SERVER, "false")
            .overrideConfigKey("%prod." + ServerModeAssert.USE_SEPARATE_SERVER, "true")
            .overrideConfigKey("quarkus.grpc.server.test-port", String.valueOf(EchoGrpc.PORT))
            .overrideConfigKey("quarkus.http.test-port", String.valueOf(EchoGrpc.HTTP_PORT));

    @Test
    void explicitUnifiedServerIsAccepted() throws InterruptedException {
        ServerModeAssert.assertEffectiveUseSeparateServer(false);
        ServerModeAssert.assertUnifiedServerOnly();
    }
}
