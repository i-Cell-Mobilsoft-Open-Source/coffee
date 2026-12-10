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
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.grpc.CallOptions;
import io.grpc.ClientCall;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.StreamObserver;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Inbound deadline ({@code grpc-timeout}) on the unified (Vert.x) Quarkus gRPC server: visibility in the service {@code io.grpc.Context}, the
 * remaining time measured from the receipt of the call, inheritance by downstream calls, expiry and cancellation, terminal callbacks, streaming
 * and isolation between calls.
 *
 * @author Coffee
 * @since 4.0.0
 */
class DeadlineUnifiedServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(DeadlineGrpc.SERVICE_CLASSES))
            .overrideConfigKey("quarkus.grpc.server.use-separate-server", "false")
            .overrideConfigKey("quarkus.http.test-port", String.valueOf(EchoGrpc.HTTP_PORT))
            .overrideConfigKey("quarkus.grpc.clients.deadline.host", "localhost")
            .overrideConfigKey("quarkus.grpc.clients.deadline.test-port", String.valueOf(EchoGrpc.HTTP_PORT));

    private static final long SECOND = TimeUnit.SECONDS.toMillis(1);

    private ManagedChannel channel;

    @BeforeEach
    void open() {
        DeadlineGateInterceptor.reset();
        DeadlineService.WAITS.clear();
        // not EchoGrpc.channel: its class initialization needs the EchoService, which is not in this archive
        channel = ManagedChannelBuilder.forAddress("localhost", EchoGrpc.HTTP_PORT).usePlaintext().build();
    }

    @AfterEach
    void close() throws InterruptedException {
        DeadlineGateInterceptor.release.countDown();
        channel.shutdownNow();
        Assertions.assertTrue(channel.awaitTermination(10, TimeUnit.SECONDS));
    }

    private String call(MethodDescriptor<String, String> method, String request, Long deadlineMillis) {
        CallOptions options = deadlineMillis == null ? CallOptions.DEFAULT : CallOptions.DEFAULT.withDeadlineAfter(deadlineMillis, TimeUnit.MILLISECONDS);
        return ClientCalls.blockingUnaryCall(channel, method, options, request);
    }

    private static String part(String text, String key) {
        for (String part : text.split(";")) {
            if (part.startsWith(key + "=")) {
                return part.substring(key.length() + 1);
            }
        }
        throw new AssertionError("no " + key + " in " + text);
    }

    private static long assertDeadline(String probe, long atMostMillis, long atLeastMillis) {
        Long remaining = DeadlineGrpc.remainingNanos(probe);
        Assertions.assertNotNull(remaining, "no deadline in the service io.grpc.Context: " + probe);
        long millis = TimeUnit.NANOSECONDS.toMillis(remaining);
        Assertions.assertTrue(millis <= atMostMillis && millis >= atLeastMillis,
                "remaining " + millis + " ms outside [" + atLeastMillis + ", " + atMostMillis + "]: " + probe);
        return remaining;
    }

    private static void assertNoDeadline(String probe) {
        Assertions.assertNull(DeadlineGrpc.remainingNanos(probe), probe);
        Assertions.assertTrue(probe.contains(",cancelled=false,"), probe);
    }

    @Test
    void inboundDeadlineVisibleOnEventLoopWorkerAndMutiny() {
        String eventLoop = call(DeadlineGrpc.PROBE, "x", 10 * SECOND);
        assertDeadline(eventLoop, 10 * SECOND, 5 * SECOND);
        Assertions.assertTrue(eventLoop.contains("thread=vert.x-eventloop"), eventLoop);
        Assertions.assertTrue(eventLoop.contains(",cancelled=false,"), eventLoop);
        String worker = call(DeadlineGrpc.BLOCKING_PROBE, "x", 10 * SECOND);
        assertDeadline(worker, 10 * SECOND, 5 * SECOND);
        Assertions.assertTrue(worker.contains("thread=executor-thread"), worker);
        assertDeadline(call(DeadlineGrpc.MUTINY_PROBE, "x", 10 * SECOND), 10 * SECOND, 5 * SECOND);
    }

    @Test
    void remainingIsMeasuredFromReceiptNotFromWorkerStart() throws Exception {
        long deadline = 5 * SECOND;
        CompletableFuture<String> result = CompletableFuture.supplyAsync(() -> call(DeadlineGrpc.QUEUED_PROBE, "x", deadline));
        Assertions.assertTrue(DeadlineGateInterceptor.reached.await(10, TimeUnit.SECONDS), "queued probe never reached the gate");
        // held on the worker before the Coffee interceptors: a stand-in for a worker queue wait, measured by the gate
        Assertions.assertFalse(DeadlineGateInterceptor.release.await(700, TimeUnit.MILLISECONDS));
        DeadlineGateInterceptor.release.countDown();
        String probe = result.get(10, TimeUnit.SECONDS);
        long remaining = assertDeadline(probe, deadline, 1);
        long held = DeadlineGateInterceptor.HELD_NANOS.get();
        Assertions.assertTrue(held >= TimeUnit.MILLISECONDS.toNanos(700), "held " + held);
        // the deadline was fixed at receipt, before the hold: a timeout restarted on the worker would leave about 'deadline' remaining
        Assertions.assertTrue(remaining + held <= TimeUnit.MILLISECONDS.toNanos(deadline),
                "remaining " + remaining + " ns + held " + held + " ns exceeds the client deadline " + deadline + " ms: " + probe);
    }

    @Test
    void remainingDecreasesAndDownstreamInheritsIt() {
        String chain = call(DeadlineGrpc.CHAIN, "inherit", 10 * SECOND);
        long r1 = assertDeadline(part(chain, "r1"), 10 * SECOND, 5 * SECOND);
        long down = assertDeadline(part(chain, "down"), 10 * SECOND, 1);
        long r2 = assertDeadline(part(chain, "r2"), 10 * SECOND, 1);
        Assertions.assertTrue(down < r1, "downstream " + down + " not below the handler's " + r1 + ": " + chain);
        Assertions.assertTrue(r2 < r1, "remaining did not decrease: " + chain);
        Assertions.assertTrue(part(chain, "down").contains("thread=vert.x-eventloop"), chain);
    }

    @Test
    void shorterExplicitDownstreamDeadlineWins() {
        String chain = call(DeadlineGrpc.CHAIN, "explicit:" + SECOND, 10 * SECOND);
        assertDeadline(part(chain, "r1"), 10 * SECOND, 5 * SECOND);
        assertDeadline(part(chain, "down"), SECOND, 1);
    }

    @Test
    void expiryCancelsTheContextWithoutAnExtraTerminalCallback() throws Exception {
        StatusRuntimeException failure = Assertions.assertThrows(StatusRuntimeException.class, () -> call(DeadlineGrpc.WAIT, "x", 500L));
        Assertions.assertEquals(Status.Code.DEADLINE_EXCEEDED, failure.getStatus().getCode());
        String seen = DeadlineService.WAITS.poll(20, TimeUnit.SECONDS);
        Assertions.assertNotNull(seen, "the waiting handler never finished");
        assertDeadline(part(seen, "start"), 500, 0);
        Assertions.assertEquals("true", part(seen, "seen"), seen);
        Assertions.assertEquals("true", part(seen, "expired"), seen);
        // on the @Blocking path the onCancel callback waits for the running handler: only the expiry can cancel the context here
        Assertions.assertEquals("java.util.concurrent.TimeoutException", part(seen, "cause"), seen);
        Assertions.assertTrue(DeadlineGateInterceptor.awaitTerminal.await(10, TimeUnit.SECONDS), "no terminal callback");
        int[] terminals = DeadlineGateInterceptor.terminals(DeadlineGrpc.WAIT.getFullMethodName());
        Assertions.assertArrayEquals(new int[] { 0, 0, 1 }, terminals, "close, onComplete, onCancel");
        assertNoDeadline(call(DeadlineGrpc.BLOCKING_PROBE, "x", null));
    }

    @Test
    void clientCancellationCancelsTheContextOnlyOfADeadlineCall() throws Exception {
        for (boolean withDeadline : new boolean[] { true, false }) {
            DeadlineGateInterceptor.reset();
            DeadlineService.WATCHED.clear();
            CallOptions options = withDeadline ? CallOptions.DEFAULT.withDeadlineAfter(30, TimeUnit.SECONDS) : CallOptions.DEFAULT;
            ClientCall<String, String> clientCall = channel.newCall(DeadlineGrpc.WATCH, options);
            ClientCalls.asyncUnaryCall(clientCall, "x", new StreamObserver<String>() {
                @Override
                public void onNext(String value) {
                    // never answered
                }

                @Override
                public void onError(Throwable t) {
                    // cancelled by the test
                }

                @Override
                public void onCompleted() {
                    // never answered
                }
            });
            io.grpc.Context watched = DeadlineService.WATCHED.poll(10, TimeUnit.SECONDS);
            Assertions.assertNotNull(watched, "the watch handler did not run");
            Assertions.assertFalse(watched.isCancelled());
            clientCall.cancel("client cancel", null);
            Assertions.assertTrue(DeadlineGateInterceptor.awaitTerminal.await(10, TimeUnit.SECONDS), "no terminal callback");
            Assertions.assertArrayEquals(new int[] { 0, 0, 1 }, DeadlineGateInterceptor.terminals(DeadlineGrpc.WATCH.getFullMethodName()),
                    "close, onComplete, onCancel");
            // with a deadline the context is cancellable and is cancelled when the call ends; without one it is the non-cancellable context of
            // the unified server
            Assertions.assertEquals(withDeadline, watched.isCancelled(), "deadline call: " + withDeadline);
            Assertions.assertNull(watched.cancellationCause());
            Assertions.assertEquals(withDeadline, watched.getDeadline() != null);
        }
    }

    @Test
    void closingTheCallCancelsTheDeadlineContext() throws Exception {
        DeadlineService.CLOSED.clear();
        Assertions.assertEquals("closed", call(DeadlineGrpc.CLOSE_PROBE, "x", 30 * SECOND));
        Assertions.assertEquals("cancelled=true,cause=null", DeadlineService.CLOSED.poll(10, TimeUnit.SECONDS));
        // without a deadline the context of the unified server is not cancellable
        Assertions.assertEquals("closed", call(DeadlineGrpc.CLOSE_PROBE, "x", null));
        Assertions.assertEquals("cancelled=false,cause=null", DeadlineService.CLOSED.poll(10, TimeUnit.SECONDS));
    }

    @Test
    void timeoutBeyondTheCapMeansNoDeadline() {
        assertNoDeadline(call(DeadlineGrpc.PROBE, "x", TimeUnit.HOURS.toMillis(25)));
        long below = TimeUnit.HOURS.toMillis(23);
        assertDeadline(call(DeadlineGrpc.PROBE, "x", below), below, below - 5 * SECOND);
    }

    private List<String> streamCall(MethodDescriptor<String, String> method, CallOptions options) throws Exception {
        List<String> responses = new ArrayList<>();
        CountDownLatch done = new CountDownLatch(1);
        Throwable[] error = new Throwable[1];
        StreamObserver<String> requests = ClientCalls.asyncBidiStreamingCall(channel.newCall(method, options), new StreamObserver<String>() {
            @Override
            public void onNext(String value) {
                synchronized (responses) {
                    responses.add(value);
                }
            }

            @Override
            public void onError(Throwable t) {
                error[0] = t;
                done.countDown();
            }

            @Override
            public void onCompleted() {
                done.countDown();
            }
        });
        for (int i = 0; i < 3; i++) {
            requests.onNext("m" + i);
        }
        requests.onCompleted();
        Assertions.assertTrue(done.await(10, TimeUnit.SECONDS), method.getFullMethodName() + " did not finish");
        Assertions.assertNull(error[0], String.valueOf(error[0]));
        synchronized (responses) {
            return new ArrayList<>(responses);
        }
    }

    @Test
    void concurrentAndSubsequentCallsKeepTheirOwnDeadline() throws Exception {
        ExecutorService clients = Executors.newFixedThreadPool(8);
        try {
            List<Callable<String>> calls = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                Long deadline = i % 3 == 0 ? null : 10 * SECOND + i * 3 * SECOND;
                MethodDescriptor<String, String> method = i % 2 == 0 ? DeadlineGrpc.BLOCKING_PROBE : DeadlineGrpc.PROBE;
                calls.add(() -> deadline + "|" + call(method, "x", deadline));
            }
            for (Future<String> result : clients.invokeAll(calls, 60, TimeUnit.SECONDS)) {
                String[] parts = result.get().split("\\|", 2);
                if ("null".equals(parts[0])) {
                    assertNoDeadline(parts[1]);
                } else {
                    long deadline = Long.parseLong(parts[0]);
                    // deadlines are 3 s apart: a probe within 2.5 s below its own deadline cannot be another call's
                    assertDeadline(parts[1], deadline, deadline - 2500);
                }
            }
        } finally {
            clients.shutdownNow();
            Assertions.assertTrue(clients.awaitTermination(10, TimeUnit.SECONDS));
        }
        for (int i = 0; i < 4; i++) {
            assertNoDeadline(call(DeadlineGrpc.PROBE, "x", null));
            assertNoDeadline(call(DeadlineGrpc.BLOCKING_PROBE, "x", null));
        }
    }
}
