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

import java.util.List;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;

/**
 * A {@code @GrpcGlobalInterceptor} client interceptor without {@code @GlobalInterceptor} does not fail the build: it is named in one warning.
 *
 * @author Coffee
 * @since 4.0.0
 */
class UnregisteredClientInterceptorWarningTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(QualifierOnlyClientInterceptor.class, InterceptorFrames.class))
            .setLogRecordPredicate(record -> record.getLevel().intValue() >= Level.WARNING.intValue() && record.getMessage() != null
                    && record.getMessage().contains("@GrpcGlobalInterceptor does not register client interceptors"))
            .assertLogRecords(UnregisteredClientInterceptorWarningTest::assertWarning);

    @Test
    void buildSucceeds() {
        // the assertions run on the build log records
    }

    private static void assertWarning(List<LogRecord> records) {
        Assertions.assertEquals(1, records.size(), () -> String.valueOf(records));
        Object[] parameters = records.get(0).getParameters();
        Assertions.assertNotNull(parameters);
        Assertions.assertTrue(String.valueOf(parameters[0]).contains(QualifierOnlyClientInterceptor.class.getName()), String.valueOf(parameters[0]));
    }
}
