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
package hu.icellmobilsoft.coffee.grpc.core.interceptor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import jakarta.enterprise.inject.spi.Prioritized;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder;
import hu.icellmobilsoft.coffee.grpc.base.context.GrpcContextKeys;
import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import hu.icellmobilsoft.coffee.grpc.base.exception.StatusResponse;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextPropagator;
import hu.icellmobilsoft.coffee.grpc.core.context.LanguagePropagator;
import hu.icellmobilsoft.coffee.grpc.core.context.Scope;
import hu.icellmobilsoft.coffee.grpc.core.context.SessionIdPropagator;
import hu.icellmobilsoft.coffee.grpc.core.exception.CoffeeUnmappedException;
import hu.icellmobilsoft.coffee.grpc.core.log.RegisteredServiceMethodLogPolicy;
import io.grpc.Attributes;
import io.grpc.Context;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.Status;

/**
 * Unit tests of {@link CoffeeErrorServerInterceptor} with a fake {@link ServerCall}: terminal ownership with deterministic barriers (no sleeps),
 * cancellation, at-most-once {@code startCall}, handler failure, marker unwrapping and Context/Scope restoration.
 *
 * @since 4.0.0
 */
class CoffeeErrorServerInterceptorTest {

    private static ExecutorService pool;

    @BeforeAll
    static void startPool() {
        pool = Executors.newFixedThreadPool(2);
    }

    @AfterAll
    static void stopPool() throws InterruptedException {
        pool.shutdownNow();
        Assertions.assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "test pool did not stop");
    }

    static final MethodDescriptor<String, String> METHOD = MethodDescriptor.<String, String> newBuilder()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName("test.Svc/Unary")
            .setRequestMarshaller(StringMarshaller.INSTANCE)
            .setResponseMarshaller(StringMarshaller.INSTANCE)
            .build();

    /** Fake transport call: records closes and messages, can report cancellation. */
    static class FakeCall extends ServerCall<String, String> {
        final List<Status> closes = Collections.synchronizedList(new ArrayList<>());
        final List<Metadata> closedTrailers = Collections.synchronizedList(new ArrayList<>());
        final List<String> sent = Collections.synchronizedList(new ArrayList<>());
        volatile boolean cancelled;
        volatile Runnable onClose = () -> {
        };
        volatile Runnable onSend = () -> {
        };

        @Override
        public void request(int numMessages) {
        }

        @Override
        public void sendHeaders(Metadata headers) {
        }

        @Override
        public void sendMessage(String message) {
            onSend.run();
            sent.add(message);
        }

        @Override
        public void close(Status status, Metadata trailers) {
            onClose.run();
            closes.add(status);
            closedTrailers.add(trailers);
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public MethodDescriptor<String, String> getMethodDescriptor() {
            return METHOD;
        }

        @Override
        public Attributes getAttributes() {
            return Attributes.EMPTY;
        }
    }

    /** Handler whose mapping can be held at a barrier; counts calls. */
    static class ControlledHandler extends ExceptionHandler {
        final AtomicInteger calls = new AtomicInteger();
        volatile CountDownLatch entered = new CountDownLatch(0);
        volatile CountDownLatch release = new CountDownLatch(0);
        volatile RuntimeException failWith;
        final AtomicReference<Throwable> lastMapped = new AtomicReference<>();
        final AtomicReference<Context> contextAtMap = new AtomicReference<>();

        @Override
        public StatusResponse handle(Context capturedContext, Metadata requestHeaders, Throwable t) {
            calls.incrementAndGet();
            lastMapped.set(t);
            contextAtMap.set(Context.current());
            entered.countDown();
            await(release);
            if (failWith != null) {
                throw failWith;
            }
            return StatusResponse.of(Status.FAILED_PRECONDITION.withDescription("mapped"), new Metadata());
        }
    }

    static void await(CountDownLatch latch) {
        try {
            Assertions.assertTrue(latch.await(10, TimeUnit.SECONDS), "barrier timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Result of starting a call through the interceptor. */
    static final class Started {
        FakeCall transport;
        ServerCall<String, String> guarded;
        ServerCall.Listener<String> listener;
        AtomicInteger startCalls = new AtomicInteger();
    }

    private static Started start(CoffeeErrorServerInterceptor interceptor, ServerCall.Listener<String> serviceListener) {
        Started s = new Started();
        s.transport = new FakeCall();
        ServerCallHandler<String, String> next = (call, headers) -> {
            s.startCalls.incrementAndGet();
            s.guarded = call;
            return serviceListener;
        };
        s.listener = interceptor.interceptCall(s.transport, new Metadata(), next);
        return s;
    }

    private static ServerCall.Listener<String> throwingOnHalfClose(RuntimeException e) {
        return new ServerCall.Listener<>() {
            @Override
            public void onHalfClose() {
                throw e;
            }
        };
    }

    static Stream<Arguments> priorities() {
        return Stream.of(
                Arguments.of("error server", new CoffeeErrorServerInterceptor(new ControlledHandler(), null), GrpcInterceptorOrder.ERROR),
                Arguments.of("context server", new CoffeeContextServerInterceptor(List.of()), GrpcInterceptorOrder.CONTEXT),
                Arguments.of("context client", new CoffeeContextClientInterceptor(List.of()), GrpcInterceptorOrder.CONTEXT),
                Arguments.of("server request log", new CoffeeServerRequestLogInterceptor(new RegisteredServiceMethodLogPolicy(() -> 0, () -> 0)), GrpcInterceptorOrder.REQUEST_LOG),
                Arguments.of("server response log", new CoffeeServerResponseLogInterceptor(new RegisteredServiceMethodLogPolicy(() -> 0, () -> 0)), GrpcInterceptorOrder.RESPONSE_LOG),
                Arguments.of("client request log", new CoffeeClientRequestLogInterceptor(o -> 0), GrpcInterceptorOrder.REQUEST_LOG),
                Arguments.of("client response log", new CoffeeClientResponseLogInterceptor(o -> 0), GrpcInterceptorOrder.RESPONSE_LOG),
                Arguments.of("session id propagator", new SessionIdPropagator(), Integer.MAX_VALUE - 90),
                Arguments.of("language propagator", new LanguagePropagator(), Integer.MAX_VALUE - 91));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("priorities")
    @DisplayName("priority is the documented GrpcInterceptorOrder constant (the interceptor order contract)")
    void priority(String name, Prioritized component, int expected) {
        Assertions.assertEquals(expected, component.getPriority());
    }

    @Test
    @DisplayName("listener exception owns the call: pass-through close attempted while mapping is held loses, exactly one delegate close")
    void mappingOwnerWinsOverConcurrentPassThrough() throws Exception {
        ControlledHandler handler = new ControlledHandler();
        handler.entered = new CountDownLatch(1);
        handler.release = new CountDownLatch(1);
        Started s = start(new CoffeeErrorServerInterceptor(handler, null), throwingOnHalfClose(new IllegalStateException("boom")));

        Future<?> failing = pool.submit(() -> s.listener.onHalfClose());
        // owner claimed and is mapping
        await(handler.entered);
        // concurrent terminal attempt from the service
        s.guarded.close(Status.OK, new Metadata());
        Assertions.assertEquals(0, s.transport.closes.size(), "pass-through must not close while the owner maps");
        handler.release.countDown();
        failing.get(10, TimeUnit.SECONDS);

        Assertions.assertEquals(1, handler.calls.get());
        Assertions.assertEquals(List.of(Status.Code.FAILED_PRECONDITION), s.transport.closes.stream().map(Status::getCode).toList());
    }

    enum Entry {
        /** The service closes through the guarded call after the listener started, then the listener throws. */
        LISTENER_CLOSE,
        /** startCall closes the call (e.g. security denial) and then throws. */
        START_CALL_CLOSE
    }

    @ParameterizedTest
    @EnumSource(Entry.class)
    @DisplayName("a close owns the call: a later throw (listener callback or startCall) is not mapped and does not close again; the first close wins")
    void closeWinsOverLaterThrow(Entry entry) {
        ControlledHandler handler = new ControlledHandler();
        FakeCall transport;
        Status.Code expected;
        if (entry == Entry.LISTENER_CLOSE) {
            Started s = start(new CoffeeErrorServerInterceptor(handler, null), throwingOnHalfClose(new IllegalStateException("late")));
            // service completed
            s.guarded.close(Status.OK, new Metadata());
            // then throws
            s.listener.onHalfClose();
            transport = s.transport;
            expected = Status.Code.OK;
        } else {
            transport = new FakeCall();
            ServerCallHandler<String, String> next = (call, headers) -> {
                call.close(Status.PERMISSION_DENIED, new Metadata());
                throw new IllegalStateException("after close");
            };
            new CoffeeErrorServerInterceptor(handler, null).interceptCall(transport, new Metadata(), next);
            expected = Status.Code.PERMISSION_DENIED;
        }
        Assertions.assertEquals(0, handler.calls.get());
        Assertions.assertEquals(List.of(expected), transport.closes.stream().map(Status::getCode).toList());
    }

    @Test
    @DisplayName("concurrent terminal attempts released by one barrier: always exactly one delegate close and at most one mapping (200 rounds)")
    void concurrentTerminalAttempts() throws Exception {
        int rounds = 200;
        for (int round = 0; round < rounds; round++) {
            ControlledHandler handler = new ControlledHandler();
            Started s = start(new CoffeeErrorServerInterceptor(handler, null), throwingOnHalfClose(new IllegalStateException("x")));
            CyclicBarrier barrier = new CyclicBarrier(2);
            Future<?> a = pool.submit(() -> {
                awaitBarrier(barrier);
                s.listener.onHalfClose();
            });
            Future<?> b = pool.submit(() -> {
                awaitBarrier(barrier);
                s.guarded.close(Status.OK, new Metadata());
            });
            a.get(10, TimeUnit.SECONDS);
            b.get(10, TimeUnit.SECONDS);
            Assertions.assertEquals(1, s.transport.closes.size(), "round " + round);
            Assertions.assertTrue(handler.calls.get() <= 1, "round " + round);
            Status.Code closed = s.transport.closes.get(0).getCode();
            Assertions.assertEquals(handler.calls.get() == 1 ? Status.Code.FAILED_PRECONDITION : Status.Code.OK, closed, "round " + round);
        }
    }

    private static void awaitBarrier(CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("cancel observed before the failure: no mapping and no close for the failure")
    void cancelThenLateFailure() {
        ControlledHandler handler = new ControlledHandler();
        Started s = start(new CoffeeErrorServerInterceptor(handler, null), throwingOnHalfClose(new IllegalStateException("late")));
        s.listener.onCancel();
        s.listener.onHalfClose();
        Assertions.assertEquals(0, handler.calls.get());
        Assertions.assertTrue(s.transport.closes.isEmpty());
    }

    @Test
    @DisplayName("close after an observed cancel: forwarded exactly once so the interceptors above see it; a later close or failure is dropped")
    void cancelThenCloseForwardedOnce() {
        ControlledHandler handler = new ControlledHandler();
        Started s = start(new CoffeeErrorServerInterceptor(handler, null), throwingOnHalfClose(new IllegalStateException("late")));
        s.listener.onCancel();
        s.guarded.close(Status.OK, new Metadata());
        s.guarded.close(Status.OK, new Metadata());
        s.listener.onHalfClose();
        Assertions.assertEquals(0, handler.calls.get());
        Assertions.assertEquals(List.of(Status.Code.OK), s.transport.closes.stream().map(Status::getCode).toList());

        Started c = start(new CoffeeErrorServerInterceptor(new ControlledHandler(), null), new ServerCall.Listener<>() {
        });
        c.transport.cancelled = true;
        c.guarded.close(Status.CANCELLED.withDescription("secret"), new Metadata());
        Assertions.assertEquals(List.of(Status.Code.CANCELLED), c.transport.closes.stream().map(Status::getCode).toList());
        Assertions.assertEquals(ExceptionHandler.GENERIC_STATUS_DESCRIPTION, c.transport.closes.get(0).getDescription());
    }

    @Test
    @DisplayName("handler failure: plain INTERNAL without description, one close")
    void handlerFailure() {
        ControlledHandler handler = new ControlledHandler();
        handler.failWith = new IllegalStateException("handler broken SECRET");
        Started s = start(new CoffeeErrorServerInterceptor(handler, null), throwingOnHalfClose(new IllegalStateException("x")));
        s.listener.onHalfClose();
        Assertions.assertEquals(1, s.transport.closes.size());
        Assertions.assertEquals(Status.Code.INTERNAL, s.transport.closes.get(0).getCode());
        Assertions.assertNull(s.transport.closes.get(0).getDescription());
    }

    @Test
    @DisplayName("delegate close throws after a mapped failure: swallowed (no escape), one close attempt, no second mapping or close")
    void delegateCloseFailureAfterMappingSwallowed() {
        ControlledHandler handler = new ControlledHandler();
        Started s = start(new CoffeeErrorServerInterceptor(handler, null), throwingOnHalfClose(new IllegalStateException("boom")));
        AtomicInteger closeAttempts = new AtomicInteger();
        s.transport.onClose = () -> {
            closeAttempts.incrementAndGet();
            throw new IllegalStateException("transport close failed");
        };
        Assertions.assertDoesNotThrow(() -> s.listener.onHalfClose());
        Assertions.assertEquals(1, closeAttempts.get());
        Assertions.assertEquals(1, handler.calls.get());
        // the call is terminal: neither a later failure nor a later service close retries
        Assertions.assertDoesNotThrow(() -> s.listener.onHalfClose());
        Assertions.assertDoesNotThrow(() -> s.guarded.close(Status.OK, new Metadata()));
        Assertions.assertEquals(1, closeAttempts.get());
        Assertions.assertEquals(1, handler.calls.get());
        Assertions.assertTrue(s.transport.closes.isEmpty());
    }

    @Test
    @DisplayName("startCall throws after partial execution: called once, never retried, mapped close, no-op listener")
    void startCallFailureAtMostOnce() {
        ControlledHandler handler = new ControlledHandler();
        FakeCall transport = new FakeCall();
        AtomicInteger startCalls = new AtomicInteger();
        ServerCallHandler<String, String> next = (call, headers) -> {
            // partial execution
            startCalls.incrementAndGet();
            throw new IllegalArgumentException("start failure");
        };
        ServerCall.Listener<String> listener = new CoffeeErrorServerInterceptor(handler, null).interceptCall(transport, new Metadata(), next);
        Assertions.assertEquals(1, startCalls.get());
        Assertions.assertEquals(1, handler.calls.get());
        Assertions.assertEquals(List.of(Status.Code.FAILED_PRECONDITION), transport.closes.stream().map(Status::getCode).toList());
        // no-op listener: callbacks do nothing, no second close
        listener.onMessage("m");
        listener.onHalfClose();
        listener.onCancel();
        listener.onComplete();
        Assertions.assertEquals(1, transport.closes.size());
        Assertions.assertEquals(1, startCalls.get());
    }

    @Test
    @DisplayName("close(UNKNOWN, cause marker) unwraps CoffeeUnmappedException and maps the original; UNKNOWN without cause passes through")
    void markerAndNullCause() {
        ControlledHandler handler = new ControlledHandler();
        Started s = start(new CoffeeErrorServerInterceptor(handler, null), new ServerCall.Listener<>() {
        });
        IllegalStateException original = new IllegalStateException("original");
        s.guarded.close(Status.UNKNOWN.withCause(new CoffeeUnmappedException(original)), new Metadata());
        Assertions.assertSame(original, handler.lastMapped.get());
        Assertions.assertEquals(List.of(Status.Code.FAILED_PRECONDITION), s.transport.closes.stream().map(Status::getCode).toList());

        ControlledHandler handler2 = new ControlledHandler();
        Started s2 = start(new CoffeeErrorServerInterceptor(handler2, null), new ServerCall.Listener<>() {
        });
        s2.guarded.close(Status.UNKNOWN, new Metadata());
        Assertions.assertEquals(0, handler2.calls.get());
        Assertions.assertEquals(List.of(Status.Code.UNKNOWN), s2.transport.closes.stream().map(Status::getCode).toList());
    }

    // ---- context / scope ----

    static final Context.Key<String> OUTER_KEY = Context.key("outer-interceptor-key");
    static final ThreadLocal<Map<String, String>> MDC = ThreadLocal.withInitial(HashMap::new);

    static class MdcPropagator implements GrpcContextPropagator {
        final AtomicInteger attaches = new AtomicInteger();

        @Override
        public Context extract(Metadata incoming, Context current) {
            return current;
        }

        @Override
        public Scope attach(Context ctx) {
            attaches.incrementAndGet();
            Map<String, String> mdc = MDC.get();
            String previous = mdc.get("sid");
            Context callContext = GrpcContextKeys.CALL_CONTEXT.get(ctx);
            mdc.put("sid", GrpcContextKeys.SESSION_ID.get(callContext));
            return () -> {
                if (previous == null) {
                    mdc.remove("sid");
                } else {
                    mdc.put("sid", previous);
                }
            };
        }

        @Override
        public void inject(Metadata outgoing) {
        }
    }

    @Test
    @DisplayName("async outbound: sendMessage/close/mapping on another thread run in the captured Context and propagator scope; restored after")
    void capturedContextAndScopeOnAsyncPath() throws Exception {
        ControlledHandler handler = new ControlledHandler();
        MdcPropagator propagator = new MdcPropagator();
        CoffeeErrorServerInterceptor interceptor = new CoffeeErrorServerInterceptor(handler, List.of(propagator));
        Context callContext = Context.ROOT.withValue(GrpcContextKeys.SESSION_ID, "sid-1");
        Context callCtx = Context.ROOT.withValue(OUTER_KEY, "from-outer").withValue(GrpcContextKeys.CALL_CONTEXT, callContext);

        AtomicReference<Started> started = new AtomicReference<>();
        callCtx.run(() -> started.set(start(interceptor, new ServerCall.Listener<>() {
        })));
        Started s = started.get();
        AtomicReference<String> keyAtSend = new AtomicReference<>();
        AtomicReference<String> sidAtSend = new AtomicReference<>();
        AtomicReference<String> sidAtClose = new AtomicReference<>();
        s.transport.onSend = () -> {
            keyAtSend.set(OUTER_KEY.get());
            sidAtSend.set(MDC.get().get("sid"));
        };
        s.transport.onClose = () -> sidAtClose.set(MDC.get().get("sid"));

        AtomicReference<String> restoredSid = new AtomicReference<>();
        AtomicReference<Context> contextAfter = new AtomicReference<>();
        pool.submit(() -> {
            MDC.get().put("sid", "async-thread-own");
            s.guarded.sendMessage("r");
            s.guarded.close(Status.UNKNOWN.withCause(new IllegalStateException("async failure")), new Metadata());
            restoredSid.set(MDC.get().get("sid"));
            contextAfter.set(Context.current());
            MDC.remove();
        }).get(10, TimeUnit.SECONDS);

        Assertions.assertEquals("from-outer", keyAtSend.get(), "intermediate interceptor key of the captured Context");
        Assertions.assertEquals("sid-1", sidAtSend.get());
        Assertions.assertEquals("sid-1", sidAtClose.get());
        Assertions.assertEquals("from-outer", OUTER_KEY.get(handler.contextAtMap.get()), "mapping runs in the captured Context");
        Assertions.assertEquals("async-thread-own", restoredSid.get(), "thread's own MDC value restored");
        Assertions.assertSame(Context.ROOT, contextAfter.get(), "previous gRPC Context restored");
        Assertions.assertEquals(2, propagator.attaches.get());
    }
}
