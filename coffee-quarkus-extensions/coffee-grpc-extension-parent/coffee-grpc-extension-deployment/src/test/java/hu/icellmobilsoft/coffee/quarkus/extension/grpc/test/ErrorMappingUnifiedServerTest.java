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

import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;


import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.exception.CoffeeExceptionHandlerProvider;
import io.grpc.CallOptions;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status.Code;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.StreamObserver;
import io.quarkus.arc.Arc;
import io.quarkus.arc.ClientProxy;
import io.quarkus.grpc.ExceptionHandlerProvider;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Error mapping through the real extension: service failures (thrown, {@code onError}, Mutiny {@code Uni} failing on a worker thread) are mapped
 * by the Coffee error interceptor, failures above it (application interceptor listener) by the {@link CoffeeExceptionHandlerProvider}. Runs on
 * the unified (Vert.x HTTP) gRPC server.
 *
 * @author Coffee
 * @since 4.0.0
 */
class ErrorMappingUnifiedServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(EchoGrpc.SERVICE_CLASSES).addClasses(ListenerFailureInterceptor.class, StatusAssert.class))
            .overrideConfigKey("quarkus.grpc.server.use-separate-server", "false")
            .overrideConfigKey("quarkus.http.test-port", String.valueOf(EchoGrpc.HTTP_PORT));

    private static final List<String> PATHS = List.of("throw", "onerror", "mutiny");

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
    void coffeeProviderIsSelected() {
        Object provider = ClientProxy.unwrap(Arc.container().instance(ExceptionHandlerProvider.class).get());
        Assertions.assertEquals(CoffeeExceptionHandlerProvider.class, provider.getClass());
    }

    @Test
    void businessExceptionIsMappedWithTheRequestLanguage() {
        for (String path : PATHS) {
            StatusAssert failure = fail(path, "business").assertCode(Code.FAILED_PRECONDITION, path);
            Assertions.assertNotNull(failure.errorInfo(), path + " ErrorInfo");
            Assertions.assertNotNull(failure.localizedMessage(), path + " LocalizedMessage");
            Assertions.assertEquals("hu", failure.localizedMessage().getLocale(), path + " locale");
        }
    }

    @Test
    void statusExceptionKeepsOnlyTheCodeWhenNotInDevelopment() {
        for (String path : PATHS) {
            StatusAssert failure = fail(path, "sre").assertCode(Code.NOT_FOUND, path);
            Assertions.assertEquals(ExceptionHandler.GENERIC_STATUS_DESCRIPTION, failure.status().getDescription(), path);
            Assertions.assertNull(failure.trailers().get(EchoService.KEPT), path);
        }
    }

    @Test
    void securityExceptionsGetTheNativeCodesWithoutDescription() {
        for (String path : PATHS) {
            fail(path, "unauthorized").assertCode(Code.PERMISSION_DENIED, path).assertNoDescription(path);
            fail(path, "forbidden").assertCode(Code.PERMISSION_DENIED, path).assertNoDescription(path);
            fail(path, "authfailed").assertCode(Code.UNAUTHENTICATED, path).assertNoDescription(path);
            fail(path, "completion").assertCode(Code.UNAUTHENTICATED, path).assertNoDescription(path);
            fail(path, "redirect").assertCode(Code.UNAUTHENTICATED, path).assertNoDescription(path);
            fail(path, "security").assertCode(Code.INTERNAL, path);
        }
    }

    @Test
    void technicalAndDownstreamFailuresAreSanitized() {
        for (String path : PATHS) {
            fail(path, "technical").assertCode(Code.INTERNAL, path);
            StatusAssert downstream = fail(path, "client-response").assertCode(Code.INTERNAL, path);
            Assertions.assertNull(downstream.trailers().get(EchoService.KEPT), path + " downstream trailer leaked");
        }
    }

    @Test
    void streamingAndStartCallFailuresAreMapped() {
        Iterator<String> stream = ClientCalls.blockingServerStreamingCall(channel, EchoGrpc.STREAM,
                CallOptions.DEFAULT.withDeadlineAfter(10, TimeUnit.SECONDS), "business");
        Assertions.assertEquals("first", stream.next());
        StatusAssert streamFailure = StatusAssert.failure(stream::next).assertCode(Code.FAILED_PRECONDITION, "server stream");
        Assertions.assertNotNull(streamFailure.errorInfo());

        CompletableFuture<String> collected = new CompletableFuture<>();
        StreamObserver<String> requests = ClientCalls.asyncClientStreamingCall(
                channel.newCall(EchoGrpc.COLLECT, CallOptions.DEFAULT.withDeadlineAfter(10, TimeUnit.SECONDS)), new StreamObserver<>() {
                    @Override
                    public void onNext(String value) {
                        collected.complete(value);
                    }

                    @Override
                    public void onError(Throwable t) {
                        collected.completeExceptionally(t);
                    }

                    @Override
                    public void onCompleted() {
                        collected.complete(null);
                    }
                });
        requests.onNext("business");
        requests.onCompleted();
        StatusAssert.failure(() -> {
            try {
                collected.get(10, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                throw (RuntimeException) e.getCause();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).assertCode(Code.FAILED_PRECONDITION, "client stream callback");

        StatusAssert.failure(() -> EchoGrpc.call(channel, EchoGrpc.START_FAIL, "x", EchoGrpc.headers("sid-start", "hu")))
                .assertCode(Code.FAILED_PRECONDITION, "startCall");
    }

    @Test
    void failureAboveTheErrorInterceptorIsMappedByTheProvider() {
        StatusAssert business = failListener("business").assertCode(Code.FAILED_PRECONDITION, "listener");
        Assertions.assertEquals("hu", business.localizedMessage().getLocale());
        failListener("sre").assertCode(Code.NOT_FOUND, "listener");
        failListener("technical").assertCode(Code.INTERNAL, "listener");
        // native AuthExceptionHandlerProvider delegation (its description in test launch mode is the native behavior)
        Assertions.assertEquals(Code.PERMISSION_DENIED, StatusAssert.failure(() -> callListener("unauthorized")).status().getCode());
        Assertions.assertEquals(Code.UNAUTHENTICATED, StatusAssert.failure(() -> callListener("authfailed")).status().getCode());
    }

    private StatusAssert fail(String path, String kind) {
        MethodDescriptor<String, String> method = "mutiny".equals(path) || "sync".equals(path) ? EchoGrpc.MUTINY : EchoGrpc.CALL;
        return StatusAssert.failure(() -> EchoGrpc.call(channel, method, path + ":" + kind, EchoGrpc.headers("sid-err", "hu")));
    }

    private StatusAssert failListener(String kind) {
        return StatusAssert.failure(() -> callListener(kind));
    }

    private void callListener(String kind) {
        Metadata headers = EchoGrpc.headers("sid-listener", "hu");
        headers.put(ListenerFailureInterceptor.FAIL, kind);
        EchoGrpc.call(channel, EchoGrpc.CALL, "throw:ok", headers);
    }
}
