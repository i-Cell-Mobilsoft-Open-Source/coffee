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

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;

/**
 * Without explicit configuration the extension makes the unified server the effective mode (Quarkus default: separate server). The
 * separate-server warning of Quarkus is never logged.
 *
 * @author Coffee
 * @since 4.0.0
 */
class ServerModeDefaultTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(EchoGrpc.SERVICE_CLASSES).addClasses(ServerModeAssert.class))
            .overrideConfigKey("quarkus.http.test-port", String.valueOf(EchoGrpc.HTTP_PORT))
            .setLogRecordPredicate(record -> record.getMessage() != null && record.getMessage().contains("separate HTTP server"))
            .assertLogRecords(records -> Assertions.assertEquals(0, records.size(), "separate server warning logged"));

    @Test
    void unifiedServerIsTheDefault() throws InterruptedException {
        ServerModeAssert.assertEffectiveUseSeparateServer(false);
        ServerModeAssert.assertUnifiedServerOnly();
    }
}
