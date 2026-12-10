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

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.spi.Prioritized;

import io.grpc.ForwardingServerCall;
import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.quarkus.grpc.GlobalInterceptor;

/**
 * Test interceptor between the Quarkus blocking dispatch ({@code Integer.MAX_VALUE - 60}) and the Coffee context interceptor
 * ({@code Integer.MAX_VALUE - 62}): on a {@code @Blocking} method it runs on the worker. It holds {@link DeadlineGrpc#QUEUED_PROBE} calls until
 * released (a stand-in for a worker queue wait) and counts the terminal callbacks of every {@link DeadlineGrpc} call.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
@GlobalInterceptor
public class DeadlineGateInterceptor implements ServerInterceptor, Prioritized {

    /** Counted down when a queued probe reached the gate on the worker. */
    public static volatile CountDownLatch reached = new CountDownLatch(1);

    /** Releases the held queued probe. */
    public static volatile CountDownLatch release = new CountDownLatch(1);

    /** Nanoseconds the last queued probe was held. */
    public static final AtomicLong HELD_NANOS = new AtomicLong();

    /** Counted down on the terminal listener callback of an {@link DeadlineGrpc#WAIT} or {@link DeadlineGrpc#WATCH} call. */
    public static volatile CountDownLatch awaitTerminal = new CountDownLatch(1);

    /** Per full method name: {@code close} calls, {@code onComplete} and {@code onCancel} callbacks. */
    public static final Map<String, AtomicInteger[]> TERMINALS = new ConcurrentHashMap<>();

    /** Resets the gate and the counters. */
    public static void reset() {
        reached = new CountDownLatch(1);
        release = new CountDownLatch(1);
        awaitTerminal = new CountDownLatch(1);
        HELD_NANOS.set(0);
        TERMINALS.clear();
    }

    /**
     * Terminal counters of a method.
     *
     * @param method
     *            full method name
     * @return {@code close}, {@code onComplete}, {@code onCancel} counts
     */
    public static int[] terminals(String method) {
        AtomicInteger[] counters = TERMINALS.get(method);
        return counters == null ? new int[3] : new int[] { counters[0].get(), counters[1].get(), counters[2].get() };
    }

    @Override
    public int getPriority() {
        return Integer.MAX_VALUE - 61;
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        String method = call.getMethodDescriptor().getFullMethodName();
        if (!method.startsWith(DeadlineGrpc.SERVICE + "/")) {
            return next.startCall(call, headers);
        }
        if (method.equals(DeadlineGrpc.QUEUED_PROBE.getFullMethodName())) {
            long start = System.nanoTime();
            reached.countDown();
            try {
                release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            HELD_NANOS.set(System.nanoTime() - start);
        }
        AtomicInteger[] counters = TERMINALS.computeIfAbsent(method, m -> new AtomicInteger[] { new AtomicInteger(), new AtomicInteger(), new AtomicInteger() });
        boolean await = method.equals(DeadlineGrpc.WAIT.getFullMethodName()) || method.equals(DeadlineGrpc.WATCH.getFullMethodName());
        ServerCall<ReqT, RespT> counting = new ForwardingServerCall.SimpleForwardingServerCall<>(call) {
            @Override
            public void close(Status status, Metadata trailers) {
                counters[0].incrementAndGet();
                super.close(status, trailers);
            }
        };
        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(next.startCall(counting, headers)) {
            @Override
            public void onComplete() {
                counters[1].incrementAndGet();
                try {
                    super.onComplete();
                } finally {
                    if (await) {
                        awaitTerminal.countDown();
                    }
                }
            }

            @Override
            public void onCancel() {
                counters[2].incrementAndGet();
                try {
                    super.onCancel();
                } finally {
                    if (await) {
                        awaitTerminal.countDown();
                    }
                }
            }
        };
    }
}
