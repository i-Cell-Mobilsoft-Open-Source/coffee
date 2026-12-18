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
package hu.icellmobilsoft.coffee.quarkus.extension.grpc.exception;

import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import hu.icellmobilsoft.coffee.grpc.base.exception.StatusResponse;
import hu.icellmobilsoft.coffee.grpc.core.exception.CoffeeUnmappedException;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.StatusRuntimeException;
import io.quarkus.arc.DefaultBean;
import io.quarkus.grpc.ExceptionHandler;
import io.quarkus.grpc.ExceptionHandlerProvider;
import io.quarkus.grpc.auth.AuthExceptionHandlerProvider;

/**
 * Coffee {@link ExceptionHandlerProvider}: replaces the Quarkus default provider, an application provider bean still overrides it
 * ({@link DefaultBean}).
 * <p>
 * {@link #transform(Throwable)} (Mutiny service errors, also on another thread, where neither the request language nor the MDC is available) passes
 * status exceptions through with the native semantics and wraps every other exception into {@link Status#UNKNOWN} with a cause-free
 * {@link CoffeeUnmappedException} marker cause: the Coffee error interceptor maps the original exception when the call is closed, with the
 * captured request context.
 * <p>
 * {@link #createHandler} backs the Quarkus {@code ExceptionInterceptor} ({@code Integer.MAX_VALUE - 70}): it handles what fails inside that
 * interceptor and above the Coffee error interceptor, that is the interceptors with a lower priority (for example application global
 * interceptors in the user range) and their listener callbacks. Exceptions the {@link AuthExceptionHandlerProvider} handles are delegated to it
 * (native security handling), status exceptions pass through with their trailers, everything else is mapped by the Coffee
 * {@link hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler} with the request metadata of the call.
 * <p>
 * Interceptors with a higher priority run outside the {@code ExceptionInterceptor}, so what they or their listener callbacks throw never
 * reaches this provider: the Quarkus duplicated context, request context, routing context and blocking dispatch interceptors, the Coffee
 * inbound deadline ({@code Integer.MAX_VALUE - 59}), context ({@code Integer.MAX_VALUE - 62}), request log ({@code Integer.MAX_VALUE - 64}) and
 * response log ({@code Integer.MAX_VALUE - 65}) interceptors, and any application interceptor above {@code Integer.MAX_VALUE - 70}.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
@DefaultBean
@Priority(1)
public class CoffeeExceptionHandlerProvider implements ExceptionHandlerProvider {

    private static final Logger LOG = Logger.getLogger(CoffeeExceptionHandlerProvider.class);

    @Inject
    private hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler exceptionHandler;

    @Inject
    private Instance<AuthExceptionHandlerProvider> authExceptionHandlerProvider;

    /**
     * Default constructor, constructs a new object.
     */
    public CoffeeExceptionHandlerProvider() {
        super();
    }

    @Override
    public <ReqT, RespT> ExceptionHandler<ReqT, RespT> createHandler(ServerCall.Listener<ReqT> listener, ServerCall<ReqT, RespT> call,
            Metadata metadata) {
        return new ExceptionHandler<>(listener, call, metadata) {
            @Override
            protected void handleException(Throwable t, ServerCall<ReqT, RespT> serverCall, Metadata requestHeaders) {
                close(serverCall, toStatusException(t, requestHeaders));
            }
        };
    }

    @Override
    public Throwable transform(Throwable t) {
        if (t instanceof StatusException || t instanceof StatusRuntimeException) {
            return ExceptionHandlerProvider.toStatusException(t, false);
        }
        return Status.UNKNOWN.withCause(new CoffeeUnmappedException(t)).asException();
    }

    private StatusException toStatusException(Throwable t, Metadata requestHeaders) {
        AuthExceptionHandlerProvider authProvider = authExceptionHandlerProvider.isResolvable() ? authExceptionHandlerProvider.get() : null;
        if (authProvider != null && authProvider.handlesException(t)) {
            return authProvider.transformToStatusException(t);
        }
        StatusResponse response = exceptionHandler.handle(requestHeaders, t);
        return response.getStatus().asException(response.getMetadata());
    }

    private static void close(ServerCall<?, ?> serverCall, StatusException statusException) {
        Metadata trailers = statusException.getTrailers() == null ? new Metadata() : statusException.getTrailers();
        try {
            serverCall.close(statusException.getStatus(), trailers);
        } catch (IllegalStateException e) {
            // the call is already closed: the first close wins
            LOG.debug("gRPC call already closed, status [{0}] dropped", statusException.getStatus().getCode());
        }
    }
}
