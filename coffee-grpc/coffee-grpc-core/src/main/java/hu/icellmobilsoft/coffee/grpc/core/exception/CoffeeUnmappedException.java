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
package hu.icellmobilsoft.coffee.grpc.core.exception;

/**
 * Marker of an exception that still has to be mapped by the Coffee error handling.
 * <p>
 * It is cause-free: the original exception is kept in a field ({@link #getOriginal()}) and is not reachable through {@link #getCause()}. Therefore
 * {@code io.grpc.Status.fromThrowable} does not find a status exception (for example a downstream {@code StatusRuntimeException}) inside it, and the
 * downstream status and trailers are not forwarded.
 * <p>
 * Usage: a service that reports an error through {@code StreamObserver.onError} should wrap a non-status exception:
 *
 * <pre>
 * responseObserver.onError(io.grpc.Status.UNKNOWN.withCause(new CoffeeUnmappedException(e)).asRuntimeException());
 * </pre>
 *
 * The Coffee error interceptor recognises an {@code UNKNOWN} status without description whose cause is this marker, unwraps it and maps the original
 * exception. Only the error mapping path unwraps it.
 *
 * @author Coffee
 * @since 4.0.0
 */
public final class CoffeeUnmappedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient Throwable original;

    /**
     * Creates the marker.
     *
     * @param original
     *            the exception to be mapped, kept in a field and not as cause
     */
    public CoffeeUnmappedException(Throwable original) {
        super(null, null, false, false);
        this.original = original;
    }

    /**
     * Returns the exception to be mapped.
     *
     * @return the original exception, may be {@code null}
     */
    public Throwable getOriginal() {
        return original;
    }
}
