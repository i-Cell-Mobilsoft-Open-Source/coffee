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

import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status.Code;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Failures of application components around the Coffee interceptors: a failing propagator does not stop the call (the service runs exactly once);
 * an application interceptor throwing in {@code interceptCall} is not contained by Coffee (it is above the Coffee error interceptor): nothing
 * fails open, on the event loop Quarkus closes the call {@code UNKNOWN} without description, under {@code @Blocking} the call is not closed and
 * the client waits for its deadline (known limit: use a finite client deadline).
 *
 * @author Coffee
 * @since 4.0.0
 */
class ContainmentTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(EchoGrpc.SERVICE_CLASSES)
                    .addClasses(ThrowingInterceptors.class, ThrowingInterceptors.UserInterceptor.class, ThrowingInterceptors.FailingPropagator.class,
                            StatusAssert.class))
            .overrideConfigKey("quarkus.grpc.server.use-separate-server", "false")
            .overrideConfigKey("quarkus.http.test-port", String.valueOf(EchoGrpc.HTTP_PORT));

    private ManagedChannel channel;

    @BeforeEach
    void open() {
        InterceptorFrames.reset();
        channel = EchoGrpc.channel(EchoGrpc.HTTP_PORT);
    }

    @AfterEach
    void close() throws InterruptedException {
        channel.shutdownNow();
        Assertions.assertTrue(channel.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void failingPropagatorDoesNotStopTheCall() {
        for (MethodDescriptor<String, String> method : new MethodDescriptor[] { EchoGrpc.CALL, EchoGrpc.BLOCKING }) {
            InterceptorFrames.reset();
            String response = EchoGrpc.call(channel, method, "throw:ok", failing(ThrowingInterceptors.PROPAGATOR));
            Assertions.assertTrue(response.startsWith("sid="), response);
            Assertions.assertEquals(1, InterceptorFrames.invocations("service"), method.getFullMethodName());
        }
    }

    @Test
    void throwingApplicationInterceptorOnTheEventLoopIsClosedUnknown() {
        StatusAssert failure = StatusAssert
                .failure(() -> EchoGrpc.call(channel, EchoGrpc.CALL, "throw:ok", failing(ThrowingInterceptors.USER), 3000))
                .assertCode(Code.UNKNOWN, "event loop")
                .assertNoDescription("event loop");
        Assertions.assertEquals(0, InterceptorFrames.invocations("service"), "fail-open");
    }

    @Test
    void throwingApplicationInterceptorUnderBlockingWaitsForTheDeadline() {
        StatusAssert failure = StatusAssert
                .failure(() -> EchoGrpc.call(channel, EchoGrpc.BLOCKING, "throw:ok", failing(ThrowingInterceptors.USER), 1000));
        Assertions.assertEquals(Code.DEADLINE_EXCEEDED, failure.status().getCode());
        Assertions.assertEquals(0, InterceptorFrames.invocations("service"), "fail-open");
    }

    private static Metadata failing(Metadata.Key<String> key) {
        Metadata headers = EchoGrpc.headers("sid-contain", "hu");
        headers.put(key, "yes");
        return headers;
    }
}
