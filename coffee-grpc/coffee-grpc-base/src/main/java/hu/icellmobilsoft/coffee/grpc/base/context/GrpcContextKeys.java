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
package hu.icellmobilsoft.coffee.grpc.base.context;

import io.grpc.Context;

/**
 * {@link Context} keys of the Coffee gRPC call context.
 * <p>
 * The keys live in {@code coffee-grpc-base} so that the {@code ExceptionHandler} can read them. They are filled on the server by the Coffee context
 * interceptor and the context propagators ({@code coffee-grpc-core}). The error handling reads the language and the session id only from the
 * {@link #CALL_CONTEXT} value captured at call start (or from the captured request metadata), never from the ambient MDC of the current thread.
 *
 * @author Coffee
 * @since 4.0.0
 */
public final class GrpcContextKeys {

    /**
     * Language of the call (for example {@code hu}), as extracted from the request.
     */
    public static final Context.Key<String> LANGUAGE = Context.key("coffee-grpc-language");

    /**
     * Session id of the call, as extracted from the request.
     */
    public static final Context.Key<String> SESSION_ID = Context.key("coffee-grpc-session-id");

    /**
     * The call context extracted from the request at call start: a {@link Context} that holds the values of {@link #LANGUAGE},
     * {@link #SESSION_ID} and the keys of project propagators. It is the single source of the call context on asynchronous outbound paths. If it
     * is absent (the context interceptor did not run), the error handling reads the request metadata instead.
     */
    public static final Context.Key<Context> CALL_CONTEXT = Context.key("coffee-grpc-call-context");

    private GrpcContextKeys() {
        super();
    }
}
