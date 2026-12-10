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

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.spi.DeploymentException;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcGlobalInterceptor;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A concrete {@code @GrpcGlobalInterceptor} class that Quarkus would never run (one that is not a server interceptor and not a client
 * interceptor) fails the build and is named in the error.
 *
 * @author Coffee
 * @since 4.0.0
 */
class UnregisteredGlobalInterceptorTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(NotAnInterceptor.class))
            .assertException(UnregisteredGlobalInterceptorTest::assertRejected);

    @Test
    void buildFails() {
        // QuarkusExtensionTest skips the test methods when the startup fails as expected: the assertions run in assertException
    }

    private static void assertRejected(Throwable thrown) {
        Throwable cause = thrown;
        while (cause != null && !(cause instanceof DeploymentException)) {
            cause = cause.getCause();
        }
        Assertions.assertNotNull(cause, () -> "no DeploymentException in " + thrown);
        String message = cause.getMessage();
        Assertions.assertTrue(message.contains(NotAnInterceptor.class.getName()), message);
    }

    /**
     * Qualified bean that is no gRPC interceptor at all.
     */
    @ApplicationScoped
    @GrpcGlobalInterceptor
    public static class NotAnInterceptor {
    }
}
