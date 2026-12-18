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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import hu.icellmobilsoft.coffee.grpc.base.context.GrpcContextKeys;
import io.grpc.Context;
import io.grpc.Deadline;
import io.grpc.MethodDescriptor;

/**
 * Hand-written descriptors of the {@code coffee.test.Deadline} test service (string payload) and the deadline probe format.
 *
 * @author Coffee
 * @since 4.0.0
 */
public final class DeadlineGrpc {

    /** Proto service name. */
    public static final String SERVICE = "coffee.test.Deadline";

    /** Classes every test archive with the {@link DeadlineService} needs. */
    public static final Class<?>[] SERVICE_CLASSES = { DeadlineGrpc.class, DeadlineService.class, DeadlineGateInterceptor.class,
            EchoGrpc.StringMarshaller.class, EchoGrpc.PayloadStream.class };

    /** Unary probe on the event loop. */
    public static final MethodDescriptor<String, String> PROBE = method("Probe", MethodDescriptor.MethodType.UNARY);

    /** {@code @Blocking} unary probe. */
    public static final MethodDescriptor<String, String> BLOCKING_PROBE = method("BlockingProbe", MethodDescriptor.MethodType.UNARY);

    /** {@code @Blocking} unary probe held by the {@link DeadlineGateInterceptor} on the worker before the Coffee interceptors run. */
    public static final MethodDescriptor<String, String> QUEUED_PROBE = method("QueuedProbe", MethodDescriptor.MethodType.UNARY);

    /** Mutiny ({@code Uni}) unary probe. */
    public static final MethodDescriptor<String, String> MUTINY_PROBE = method("MutinyProbe", MethodDescriptor.MethodType.UNARY);

    /** {@code @Blocking} unary method calling {@link #PROBE} downstream through the Quarkus (Coffee intercepted) client. */
    public static final MethodDescriptor<String, String> CHAIN = method("Chain", MethodDescriptor.MethodType.UNARY);

    /** {@code @Blocking} unary method waiting for the cancellation of its {@code io.grpc.Context}; never answers. */
    public static final MethodDescriptor<String, String> WAIT = method("Await", MethodDescriptor.MethodType.UNARY);

    /** Event-loop unary method that hands its {@code io.grpc.Context} to the test and never answers. */
    public static final MethodDescriptor<String, String> WATCH = method("Watch", MethodDescriptor.MethodType.UNARY);

    /** {@code @Blocking} unary method that answers and then reports the state of its {@code io.grpc.Context}. */
    public static final MethodDescriptor<String, String> CLOSE_PROBE = method("CloseProbe", MethodDescriptor.MethodType.UNARY);

    private static final Pattern REMAINING = Pattern.compile("dl=(none|-?\\d+)");

    private DeadlineGrpc() {
    }

    private static MethodDescriptor<String, String> method(String name, MethodDescriptor.MethodType type) {
        return MethodDescriptor.<String, String> newBuilder()
                .setType(type)
                .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE, name))
                .setRequestMarshaller(EchoGrpc.StringMarshaller.INSTANCE)
                .setResponseMarshaller(EchoGrpc.StringMarshaller.INSTANCE)
                .build();
    }

    /**
     * Deadline probe of the current {@code io.grpc.Context}.
     *
     * @return {@code dl=<remaining nanoseconds>|none,cancelled=..,sid=..,thread=..}
     */
    public static String probe() {
        Context context = Context.current();
        Deadline deadline = context.getDeadline();
        return "dl=" + (deadline == null ? "none" : String.valueOf(deadline.timeRemaining(TimeUnit.NANOSECONDS))) + ",cancelled="
                + context.isCancelled() + ",sid=" + GrpcContextKeys.SESSION_ID.get() + ",thread=" + Thread.currentThread().getName();
    }

    /**
     * Remaining time of the first probe in a text.
     *
     * @param probe
     *            probe text
     * @return remaining milliseconds (rounded down), {@code null} if the probe saw no deadline
     */
    public static Long remainingMillis(String probe) {
        Long nanos = remainingNanos(probe);
        return nanos == null ? null : TimeUnit.NANOSECONDS.toMillis(nanos);
    }

    /**
     * Remaining time of the first probe in a text.
     *
     * @param probe
     *            probe text
     * @return remaining nanoseconds, {@code null} if the probe saw no deadline
     */
    public static Long remainingNanos(String probe) {
        Matcher matcher = REMAINING.matcher(probe);
        if (!matcher.find()) {
            throw new IllegalArgumentException("no deadline probe in: " + probe);
        }
        return "none".equals(matcher.group(1)) ? null : Long.valueOf(matcher.group(1));
    }
}
