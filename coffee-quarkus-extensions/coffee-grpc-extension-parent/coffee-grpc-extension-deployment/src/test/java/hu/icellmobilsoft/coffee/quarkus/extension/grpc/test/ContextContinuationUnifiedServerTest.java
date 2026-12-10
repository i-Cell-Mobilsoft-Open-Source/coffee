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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import hu.icellmobilsoft.coffee.grpc.api.metadata.IGrpcHeader;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptors;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.StreamObserver;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Coffee call context in asynchronous continuations on the unified server: code that runs on the duplicated context of the call after the
 * listener callback returned sees the full Coffee call context ({@code CALL_CONTEXT}, {@code SESSION_ID}) together with the remaining inbound
 * deadline, with and without a deadline; outbound calls made there carry the inbound {@code X-SID}. Every value is read inside the
 * continuation. Unary, server, client and bidirectional streaming calls are covered, and later calls do not see the context of earlier
 * successful, failed or cancelled calls. Only continuations on the duplicated context of the call are covered, not tasks submitted to
 * executors created by the application.
 *
 * @author Coffee
 * @since 4.0.0
 */
class ContextContinuationUnifiedServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(ContinuationService.SERVICE_CLASSES))
            .overrideConfigKey("quarkus.grpc.server.use-separate-server", "false")
            .overrideConfigKey("quarkus.http.test-port", String.valueOf(EchoGrpc.HTTP_PORT))
            .overrideConfigKey("quarkus.grpc.clients.continuation.host", "localhost")
            .overrideConfigKey("quarkus.grpc.clients.continuation.test-port", String.valueOf(EchoGrpc.HTTP_PORT));

    private static final long SECOND = TimeUnit.SECONDS.toMillis(1);

    private static final Long[] DEADLINES = { 10 * SECOND, null };

    private ManagedChannel channel;

    @BeforeEach
    void open() {
        ContinuationService.FAILURES.clear();
        ContinuationService.HELD.clear();
        ContinuationService.SYNC_SID_HEADERS.clear();
        channel = ManagedChannelBuilder.forAddress("localhost", EchoGrpc.HTTP_PORT).usePlaintext().build();
    }

    @AfterEach
    void close() throws InterruptedException {
        channel.shutdownNow();
        Assertions.assertTrue(channel.awaitTermination(10, TimeUnit.SECONDS));
    }

    private static Channel withSid(Channel base, String sid) {
        if (sid == null) {
            return base;
        }
        Metadata headers = new Metadata();
        headers.put(IGrpcHeader.HEADER_SID, sid);
        return ClientInterceptors.intercept(base, MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    private static CallOptions options(Long deadlineMillis) {
        return deadlineMillis == null ? CallOptions.DEFAULT : CallOptions.DEFAULT.withDeadlineAfter(deadlineMillis, TimeUnit.MILLISECONDS);
    }

    private String call(MethodDescriptor<String, String> method, String request, Long deadlineMillis, String sid) {
        return ClientCalls.blockingUnaryCall(withSid(channel, sid), method, options(deadlineMillis), request);
    }

    private static String part(String text, String key) {
        for (String part : text.split(";")) {
            if (part.startsWith(key + "=")) {
                return part.substring(key.length() + 1);
            }
        }
        throw new AssertionError("no " + key + " in " + text);
    }

    private static String sid(String probe) {
        for (String field : probe.split(",")) {
            if (field.startsWith("sid=")) {
                return field.substring("sid=".length());
            }
        }
        throw new AssertionError("no sid in " + probe);
    }

    /**
     * Asserts the Coffee call context and the deadline of one probe.
     *
     * @return remaining nanoseconds, {@code null} without a deadline
     */
    private static Long assertCallContext(String where, String probe, String expectedSid, Long deadlineMillis) {
        String message = where + ": " + probe;
        Assertions.assertTrue(probe.contains(",cc=present,"), "CALL_CONTEXT missing in " + message);
        if (expectedSid != null) {
            Assertions.assertEquals(expectedSid, sid(probe), message);
        } else {
            Assertions.assertNotEquals("null", sid(probe), message);
        }
        Long remaining = ContinuationService.remainingNanos(probe);
        if (deadlineMillis == null) {
            Assertions.assertNull(remaining, "deadline without inbound deadline in " + message);
        } else {
            Assertions.assertNotNull(remaining, "no deadline in " + message);
            long millis = TimeUnit.NANOSECONDS.toMillis(remaining);
            Assertions.assertTrue(millis <= deadlineMillis && millis >= deadlineMillis / 2, "remaining " + millis + " ms in " + message);
        }
        return remaining;
    }

    @Test
    void listenerCallbackSeesTheCallContext() {
        for (Long deadline : DEADLINES) {
            String result = call(ContinuationService.SYNC, "x", deadline, "ctx-sync");
            assertCallContext("handler, deadline=" + deadline, part(result, "h"), "ctx-sync", deadline);
        }
    }

    @Test
    void runOnContextContinuationSeesTheCallContext() {
        for (Long deadline : DEADLINES) {
            String result = call(ContinuationService.ROC, "none", deadline, "ctx-roc");
            Long handler = assertCallContext("handler, deadline=" + deadline, part(result, "h"), "ctx-roc", deadline);
            Long continuation = assertCallContext("continuation, deadline=" + deadline, part(result, "c"), "ctx-roc", deadline);
            if (deadline != null) {
                Assertions.assertTrue(continuation <= handler, "the continuation deadline was reset: " + result);
            }
        }
    }

    @Test
    void downstreamCallFromContinuationCarriesTheInboundSessionIdAndTheRemainingDeadline() {
        for (Long deadline : DEADLINES) {
            ContinuationService.SYNC_SID_HEADERS.clear();
            String result = call(ContinuationService.ROC, "inherit", deadline, "ctx-down");
            Long continuation = assertCallContext("continuation, deadline=" + deadline, part(result, "c"), "ctx-down", deadline);
            Long down = assertCallContext("downstream, deadline=" + deadline, part(result, "down"), "ctx-down", deadline);
            if (deadline != null) {
                Assertions.assertTrue(down <= continuation, "the downstream deadline is not the remaining one: " + result);
            }
            Assertions.assertEquals(List.of("ctx-down"), new ArrayList<>(ContinuationService.SYNC_SID_HEADERS), "X-SID headers of the downstream call");
        }
    }

    @Test
    void shorterExplicitDownstreamDeadlineFromContinuationWins() {
        String shorter = call(ContinuationService.ROC, "explicit:" + 2 * SECOND, 10 * SECOND, "ctx-explicit");
        assertCallContext("continuation", part(shorter, "c"), "ctx-explicit", 10 * SECOND);
        assertCallContext("downstream with own shorter deadline", part(shorter, "down"), "ctx-explicit", 2 * SECOND);
        // a longer own deadline cannot extend the inherited remaining deadline
        String longer = call(ContinuationService.ROC, "explicit:" + 60 * SECOND, 10 * SECOND, "ctx-explicit");
        assertCallContext("downstream with own longer deadline", part(longer, "down"), "ctx-explicit", 10 * SECOND);
        // without an inbound deadline only the own one applies
        String own = call(ContinuationService.ROC, "explicit:" + 2 * SECOND, null, "ctx-explicit");
        assertCallContext("continuation without inbound deadline", part(own, "c"), "ctx-explicit", null);
        assertCallContext("downstream with own deadline only", part(own, "down"), "ctx-explicit", 2 * SECOND);
    }

    @Test
    void explicitOutboundSessionIdMetadataTakesPrecedence() {
        for (Long deadline : DEADLINES) {
            ContinuationService.SYNC_SID_HEADERS.clear();
            String result = call(ContinuationService.ROC, "sid:ctx-explicit-out", deadline, "ctx-inbound");
            assertCallContext("continuation, deadline=" + deadline, part(result, "c"), "ctx-inbound", deadline);
            assertCallContext("downstream, deadline=" + deadline, part(result, "down"), "ctx-explicit-out", deadline);
            Assertions.assertEquals(List.of("ctx-explicit-out"), new ArrayList<>(ContinuationService.SYNC_SID_HEADERS),
                    "exactly one X-SID header, the explicit one");
        }
    }

    /** Sends the request messages on a client or bidirectional streaming call, half-closes and waits for all responses. */
    private List<String> streamingCall(MethodDescriptor<String, String> method, int messages, Long deadlineMillis, String sid) throws Exception {
        List<String> responses = new CopyOnWriteArrayList<>();
        CompletableFuture<List<String>> done = new CompletableFuture<>();
        StreamObserver<String> responseObserver = new StreamObserver<String>() {
            @Override
            public void onNext(String value) {
                responses.add(value);
            }

            @Override
            public void onError(Throwable t) {
                done.completeExceptionally(t);
            }

            @Override
            public void onCompleted() {
                done.complete(responses);
            }
        };
        ClientCall<String, String> clientCall = withSid(channel, sid).newCall(method, options(deadlineMillis));
        StreamObserver<String> requests = method.getType() == MethodDescriptor.MethodType.CLIENT_STREAMING
                ? ClientCalls.asyncClientStreamingCall(clientCall, responseObserver)
                : ClientCalls.asyncBidiStreamingCall(clientCall, responseObserver);
        for (int i = 0; i < messages; i++) {
            requests.onNext("m" + i);
        }
        requests.onCompleted();
        return done.get(30, TimeUnit.SECONDS);
    }

    @Test
    void concurrentCallsSeeTheirOwnSessionIdInTheContinuation() throws Exception {
        int calls = 16;
        ExecutorService executor = Executors.newFixedThreadPool(calls);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < calls; i++) {
                String sid = "ctx-par-" + i;
                Long deadline = i % 2 == 0 ? 10 * SECOND : null;
                MethodDescriptor<String, String> method = i % 3 == 0 ? ContinuationService.MUTINY_EMIT : ContinuationService.ROC;
                String request = method == ContinuationService.ROC ? "inherit" : "x";
                results.add(executor.submit(() -> sid + "|" + deadline + "|" + method.getBareMethodName() + "|" + call(method, request, deadline, sid)));
            }
            for (Future<String> future : results) {
                String[] result = future.get(30, TimeUnit.SECONDS).split("\\|", 4);
                Long deadline = "null".equals(result[1]) ? null : Long.valueOf(result[1]);
                assertCallContext(result[2] + " continuation " + result[0], part(result[3], "c"), result[0], deadline);
                if ("Roc".equals(result[2])) {
                    assertCallContext(result[2] + " downstream " + result[0], part(result[3], "down"), result[0], deadline);
                }
            }
        } finally {
            executor.shutdownNow();
            Assertions.assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void sequentialCallsDoNotSeeThePreviousCallContext() {
        Set<String> previous = new HashSet<>();
        for (int i = 0; i < 50; i++) {
            String sid = i % 3 == 0 ? null : "ctx-seq-" + i;
            Long deadline = i % 2 == 0 ? 10 * SECOND : null;
            MethodDescriptor<String, String> method = i % 5 == 4 ? ContinuationService.BLOCKING_ROC : ContinuationService.ROC;
            String request = method == ContinuationService.BLOCKING_ROC ? "inherit" : "none";
            String result = call(method, request, deadline, sid);
            String where = "call " + i + " " + method.getBareMethodName() + " sid=" + sid + " deadline=" + deadline;
            String handlerSid = sid(part(result, "h"));
            assertCallContext(where + " handler", part(result, "h"), sid, deadline);
            assertCallContext(where + " continuation", part(result, "c"), handlerSid, deadline);
            Assertions.assertFalse(previous.contains(handlerSid), where + ": session id of a previous call: " + result);
            previous.add(handlerSid);
        }
    }

    @Test
    void callsAfterFailedAndCancelledCallsDoNotSeeTheirCallContext() throws Exception {
        Set<String> previous = new HashSet<>();
        for (int round = 0; round < 4; round++) {
            Long deadline = round % 2 == 0 ? 10 * SECOND : null;
            // a call failed from its continuation
            String failedSid = "ctx-iso-fail-" + round;
            ContinuationService.FAILURES.clear();
            StatusRuntimeException e = Assertions.assertThrows(StatusRuntimeException.class,
                    () -> call(ContinuationService.FAIL, "x", deadline, failedSid));
            Assertions.assertEquals(Status.Code.FAILED_PRECONDITION, e.getStatus().getCode(), e.toString());
            Assertions.assertNotNull(ContinuationService.FAILURES.poll(10, TimeUnit.SECONDS), "the failing continuation did not run");
            previous.add(failedSid);
            // a call cancelled by the client while the server holds it
            String cancelledSid = "ctx-iso-cancel-" + round;
            ContinuationService.HELD.clear();
            ClientCall<String, String> held = withSid(channel, cancelledSid).newCall(ContinuationService.HOLD, options(deadline));
            CompletableFuture<Status> cancelled = new CompletableFuture<>();
            ClientCalls.asyncUnaryCall(held, "x", new StreamObserver<String>() {
                @Override
                public void onNext(String value) {
                    // never answered
                }

                @Override
                public void onError(Throwable t) {
                    cancelled.complete(Status.fromThrowable(t));
                }

                @Override
                public void onCompleted() {
                    cancelled.complete(Status.OK);
                }
            });
            ContinuationService.Held hold = ContinuationService.HELD.poll(10, TimeUnit.SECONDS);
            Assertions.assertNotNull(hold, "the hold handler did not run");
            held.cancel("client cancel", null);
            Assertions.assertTrue(hold.cancelled().await(10, TimeUnit.SECONDS), "no server cancellation");
            Assertions.assertEquals(Status.Code.CANCELLED, cancelled.get(10, TimeUnit.SECONDS).getCode());
            previous.add(cancelledSid);
            // later calls on the same channel, event loop and workers: without an inbound X-SID a new session id, never an earlier one
            for (MethodDescriptor<String, String> method : List.of(ContinuationService.ROC, ContinuationService.BLOCKING_ROC)) {
                String request = method == ContinuationService.BLOCKING_ROC ? "inherit" : "none";
                String result = call(method, request, deadline, null);
                String where = "round " + round + " " + method.getBareMethodName() + " after failed and cancelled calls, deadline=" + deadline;
                String handlerSid = sid(part(result, "h"));
                assertCallContext(where + " handler", part(result, "h"), null, deadline);
                assertCallContext(where + " continuation", part(result, "c"), handlerSid, deadline);
                Assertions.assertFalse(previous.contains(handlerSid), where + ": session id of an earlier call: " + result);
                previous.add(handlerSid);
            }
        }
    }
}
