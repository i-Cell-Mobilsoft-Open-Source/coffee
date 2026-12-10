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
package hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor;

import java.util.concurrent.TimeUnit;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.spi.Prioritized;

import io.grpc.Attributes;
import io.grpc.Deadline;
import io.grpc.ForwardingServerCall;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.quarkus.grpc.GlobalInterceptor;

/**
 * Reads the inbound {@code grpc-timeout} on the Quarkus unified (Vert.x) gRPC server, which does not set the deadline of the service
 * {@code io.grpc.Context} itself.
 * <p>
 * Framework-internal Quarkus adapter, not a supported extension point. It runs on the event loop when the call reaches the gRPC interceptor
 * chain, outside the Quarkus {@code @Blocking} dispatch, so the absolute deadline (receipt time + timeout) is fixed before any worker queue wait.
 * The deadline is handed to the {@link QuarkusCoffeeContextServerInterceptor} as a call attribute; that interceptor puts it into the call
 * context. Nothing else changes: the call is not closed, cancelled or timed here.
 * <p>
 * A timeout longer than {@link #MAX_TIMEOUT_NANOS} is treated as no deadline: the header allows up to 99999999 hours, and every deadline holds an
 * event-loop timer for the lifetime of the call. Such a call still ends when the client gives up, the client enforces its own deadline and
 * cancels the call.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
@GlobalInterceptor
public class QuarkusInboundDeadlineServerInterceptor implements ServerInterceptor, Prioritized {

    /**
     * Just outside the Quarkus blocking dispatch ({@code Integer.MAX_VALUE - 60}), inside the Quarkus duplicated context, request context and
     * routing context interceptors.
     */
    static final int PRIORITY = Integer.MAX_VALUE - 59;

    /** Call attribute of the inbound deadline. */
    static final Attributes.Key<Deadline> INBOUND_DEADLINE = Attributes.Key.create("coffee-inbound-deadline");

    /** Longest inbound timeout turned into a deadline: 24 hours. */
    static final long MAX_TIMEOUT_NANOS = TimeUnit.HOURS.toNanos(24);

    private static final Metadata.Key<String> TIMEOUT_HEADER = Metadata.Key.of("grpc-timeout", Metadata.ASCII_STRING_MARSHALLER);

    /**
     * Default constructor, constructs a new object.
     */
    public QuarkusInboundDeadlineServerInterceptor() {
        super();
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        Long timeoutNanos = timeoutNanos(headers.get(TIMEOUT_HEADER));
        if (timeoutNanos == null || timeoutNanos > MAX_TIMEOUT_NANOS) {
            return next.startCall(call, headers);
        }
        return next.startCall(new DeadlineCall<>(call, Deadline.after(timeoutNanos, TimeUnit.NANOSECONDS)), headers);
    }

    /**
     * Parses a {@code grpc-timeout} value (gRPC over HTTP/2: 1 to 8 ASCII digits and a unit {@code H M S m u n}).
     *
     * @param value
     *            header value, may be {@code null}
     * @return timeout in nanoseconds, {@code null} if absent or not valid
     */
    static Long timeoutNanos(String value) {
        if (value == null || value.length() < 2 || value.length() > 9) {
            return null;
        }
        long amount = 0;
        for (int i = 0; i < value.length() - 1; i++) {
            char digit = value.charAt(i);
            if (digit < '0' || digit > '9') {
                return null;
            }
            amount = amount * 10 + (digit - '0');
        }
        TimeUnit unit = switch (value.charAt(value.length() - 1)) {
        case 'H' -> TimeUnit.HOURS;
        case 'M' -> TimeUnit.MINUTES;
        case 'S' -> TimeUnit.SECONDS;
        case 'm' -> TimeUnit.MILLISECONDS;
        case 'u' -> TimeUnit.MICROSECONDS;
        case 'n' -> TimeUnit.NANOSECONDS;
        default -> null;
        };
        return unit == null ? null : unit.toNanos(amount);
    }

    /**
     * The call with the inbound deadline among its attributes.
     */
    private static final class DeadlineCall<ReqT, RespT> extends ForwardingServerCall.SimpleForwardingServerCall<ReqT, RespT> {

        private final Attributes attributes;

        DeadlineCall(ServerCall<ReqT, RespT> delegate, Deadline deadline) {
            super(delegate);
            attributes = delegate.getAttributes().toBuilder().set(INBOUND_DEADLINE, deadline).build();
        }

        @Override
        public Attributes getAttributes() {
            return attributes;
        }
    }
}
