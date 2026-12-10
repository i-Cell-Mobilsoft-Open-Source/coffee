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

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Status.Code;
import io.quarkus.arc.Arc;
import io.quarkus.arc.ClientProxy;
import io.quarkus.grpc.ExceptionHandlerProvider;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * An application {@link ExceptionHandlerProvider} wins over the Coffee default provider; the service path is still mapped by the Coffee error
 * interceptor (no security bypass), the provider-owned paths are the application's responsibility.
 *
 * @author Coffee
 * @since 4.0.0
 */
class ProviderOverrideTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(EchoGrpc.SERVICE_CLASSES)
                    .addClasses(ListenerFailureInterceptor.class, ConsumerExceptionHandlerProvider.class, StatusAssert.class))
            .overrideConfigKey("quarkus.grpc.server.use-separate-server", "false")
            .overrideConfigKey("quarkus.http.test-port", String.valueOf(EchoGrpc.HTTP_PORT));

    private ManagedChannel channel;

    @BeforeEach
    void open() {
        channel = EchoGrpc.channel(EchoGrpc.HTTP_PORT);
    }

    @AfterEach
    void close() throws InterruptedException {
        channel.shutdownNow();
        Assertions.assertTrue(channel.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void applicationProviderIsSelected() {
        Object provider = ClientProxy.unwrap(Arc.container().instance(ExceptionHandlerProvider.class).get());
        Assertions.assertEquals(ConsumerExceptionHandlerProvider.class, provider.getClass());
    }

    @Test
    void servicePathStaysMappedByCoffee() {
        StatusAssert.failure(() -> call("throw:business")).assertCode(Code.FAILED_PRECONDITION, "business");
        StatusAssert.failure(() -> call("throw:unauthorized")).assertCode(Code.PERMISSION_DENIED, "unauthorized");
        StatusAssert.failure(() -> call("throw:technical")).assertCode(Code.INTERNAL, "technical");
    }

    @Test
    void providerPathsAreTheApplicationsResponsibility() {
        Metadata headers = EchoGrpc.headers("sid-override", "hu");
        headers.put(ListenerFailureInterceptor.FAIL, "business");
        Assertions.assertEquals(Code.ABORTED,
                StatusAssert.failure(() -> EchoGrpc.call(channel, EchoGrpc.CALL, "throw:ok", headers)).status().getCode());
        // native transform: UNKNOWN with "<class>: <message>" description; the Coffee error interceptor sanitizes it outside development
        StatusAssert mutiny = StatusAssert
                .failure(() -> EchoGrpc.call(channel, EchoGrpc.MUTINY, "mutiny:business", EchoGrpc.headers("sid-override", "hu")));
        Assertions.assertEquals(Code.UNKNOWN, mutiny.status().getCode());
        Assertions.assertEquals(ExceptionHandler.GENERIC_STATUS_DESCRIPTION, mutiny.status().getDescription(), mutiny.status().toString());
    }

    private String call(String request) {
        return EchoGrpc.call(channel, EchoGrpc.CALL, request, EchoGrpc.headers("sid-override", "hu"));
    }
}
