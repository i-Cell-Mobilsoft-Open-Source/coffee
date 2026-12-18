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
package hu.icellmobilsoft.coffee.grpc.base.exception;

import java.util.Base64;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.google.rpc.Code;
import com.google.rpc.Status;

import hu.icellmobilsoft.coffee.grpc.api.metadata.IGrpcHeader;
import hu.icellmobilsoft.coffee.grpc.base.context.GrpcContextKeys;
import hu.icellmobilsoft.coffee.se.api.exception.BaseException;
import hu.icellmobilsoft.coffee.se.api.exception.wrapper.IBaseExceptionWrapper;
import io.grpc.Context;
import io.grpc.Metadata;
import io.grpc.StatusException;
import io.grpc.StatusRuntimeException;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * {@link ExceptionHandler} in the production stage: no {@code ProjectStage} bean is available here, so the stage is {@code PRODUCTION} (fail
 * closed, like an unset {@code coffee.app.projectStage}). Covers the sanitized INTERNAL fallback paths (no mapper, mapper failure, null message),
 * {@link StatusException} pass-through, captured-language handling and pathological wrapper chains.
 *
 * @since 4.0.0
 */
@EnableWeld
class ExceptionHandlerProductionTest {

    static final String SECRET = "SECRET-db-password-42";

    @WeldSetup
    WeldInitiator weld = WeldInitiator.of(new Weld().disableDiscovery().addBeanClasses(ExceptionHandler.class, ThrowingMapper.class,
            LanguageEchoMapper.class));

    @Inject
    ExceptionHandler handler;

    static class SecretUnmappedEx extends RuntimeException {
        private static final long serialVersionUID = 1L;

        SecretUnmappedEx() {
            super(SECRET);
        }
    }

    static class SecretThrowingEx extends RuntimeException {
        private static final long serialVersionUID = 1L;

        SecretThrowingEx() {
            super(SECRET);
        }
    }

    static class NullMessageEx extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    static class LanguageEx extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    enum Fault {
        X
    }

    /** A BaseException that claims to wrap itself (cycle). */
    static class SelfWrappingEx extends BaseException implements IBaseExceptionWrapper<SelfWrappingEx> {
        private static final long serialVersionUID = 1L;

        SelfWrappingEx() {
            super(Fault.X, SECRET);
        }

        @Override
        public SelfWrappingEx getWrappedBaseException() {
            return this;
        }
    }

    @ApplicationScoped
    public static class ThrowingMapper implements ExceptionMapper<SecretThrowingEx> {
        @Override
        public Status toStatus(Metadata h, SecretThrowingEx e) {
            throw new IllegalStateException("mapper failure " + SECRET);
        }
    }

    static final Metadata.Key<String> CUSTOM = Metadata.Key.of("x-custom", Metadata.ASCII_STRING_MARSHALLER);

    /** Echoes into the status message: the language header it receives, a custom header, and the number of language header values. */
    @ApplicationScoped
    public static class LanguageEchoMapper implements ExceptionMapper<LanguageEx> {
        @Override
        public Status toStatus(Metadata h, LanguageEx e) {
            int languageCount = 0;
            for (String ignored : h.getAll(IGrpcHeader.HEADER_LANGUAGE)) {
                languageCount++;
            }
            return Status.newBuilder()
                    .setCode(Code.ABORTED.getNumber())
                    .setMessage(h.get(IGrpcHeader.HEADER_LANGUAGE) + "|" + h.get(CUSTOM) + "|" + languageCount)
                    .build();
        }
    }

    static void assertSanitizedInternal(StatusResponse r) {
        Assertions.assertEquals(io.grpc.Status.Code.INTERNAL, r.getStatus().getCode());
        Assertions.assertEquals(ExceptionHandler.GENERIC_INTERNAL_DESCRIPTION, r.getStatus().getDescription());
        String visible = r.getStatus().getDescription() + "|" + trailerText(r.getMetadata());
        Assertions.assertFalse(visible.contains(SECRET), visible);
        Assertions.assertFalse(visible.contains("Ex"), "no exception class name expected: " + visible);
        Status proto = io.grpc.protobuf.StatusProto.fromStatusAndTrailers(r.getStatus(), r.getMetadata());
        Assertions.assertEquals(0, proto.getDetailsCount(), "no ErrorInfo/DebugInfo detail in production");
    }

    /** All trailer values as text (binary values base64 and decoded raw), to search for leaked strings. */
    static String trailerText(Metadata trailers) {
        StringBuilder sb = new StringBuilder();
        for (String key : trailers.keys()) {
            if (key.endsWith(Metadata.BINARY_HEADER_SUFFIX)) {
                for (byte[] v : trailers.getAll(Metadata.Key.of(key, Metadata.BINARY_BYTE_MARSHALLER))) {
                    sb.append(key).append('=').append(new String(v, java.nio.charset.StandardCharsets.ISO_8859_1)).append(Base64.getEncoder().encodeToString(v));
                }
            } else {
                for (String v : trailers.getAll(Metadata.Key.of(key, Metadata.ASCII_STRING_MARSHALLER))) {
                    sb.append(key).append('=').append(v);
                }
            }
        }
        return sb.toString();
    }

    static Stream<Throwable> sanitizedCases() {
        return Stream.of(new SecretUnmappedEx(), new SecretThrowingEx(), new NullMessageEx());
    }

    @ParameterizedTest
    @MethodSource("sanitizedCases")
    @DisplayName("production, no mapper / mapper throws / null message: INTERNAL with generic description, no message, no class name, no details")
    void productionSanitized(Throwable t) {
        assertSanitizedInternal(handler.handle(new Metadata(), t));
    }

    @Test
    @DisplayName("production: StatusException and StatusRuntimeException keep their code, get the generic description and lose every trailer")
    void statusExceptionPassThroughSanitized() {
        Metadata trailers = new Metadata();
        Metadata.Key<String> key = Metadata.Key.of("x-test", Metadata.ASCII_STRING_MARSHALLER);
        trailers.put(key, SECRET);
        Status rich = Status.newBuilder()
                .setCode(Code.PERMISSION_DENIED.getNumber())
                .setMessage(SECRET)
                .addDetails(com.google.protobuf.Any.pack(com.google.rpc.DebugInfo.newBuilder().setDetail(SECRET).build()))
                .build();
        StatusRuntimeException sre = io.grpc.protobuf.StatusProto.toStatusRuntimeException(rich, trailers);
        for (Throwable t : java.util.List.of(sre, new StatusException(sre.getStatus(), sre.getTrailers()),
                new GrpcRuntimeExceptionWrapper(sre))) {
            StatusResponse r = handler.handle(new Metadata(), t);
            Assertions.assertEquals(io.grpc.Status.Code.PERMISSION_DENIED, r.getStatus().getCode());
            Assertions.assertEquals(ExceptionHandler.GENERIC_STATUS_DESCRIPTION, r.getStatus().getDescription());
            Assertions.assertTrue(r.getMetadata().keys().isEmpty(), "no trailer expected: " + r.getMetadata());
        }
    }

    @Test
    @DisplayName("production: an OK status is returned unchanged by passThrough")
    void okPassThroughUnchanged() {
        StatusResponse r = handler.passThrough(io.grpc.Status.OK, null);
        Assertions.assertSame(io.grpc.Status.OK, r.getStatus());
    }

    @Test
    @DisplayName("language: captured CALL_CONTEXT language wins over the request header; without CALL_CONTEXT the captured request header is used")
    void capturedLanguage() {
        Metadata headers = new Metadata();
        headers.put(IGrpcHeader.HEADER_LANGUAGE, "en");
        headers.put(CUSTOM, "v");
        Context callContext = Context.ROOT.withValue(GrpcContextKeys.LANGUAGE, "hu");
        Context captured = Context.ROOT.withValue(GrpcContextKeys.CALL_CONTEXT, callContext);

        // CALL_CONTEXT language: other request headers are kept, exactly one language value remains
        Assertions.assertEquals("hu|v|1", handler.handle(captured, headers, new LanguageEx()).getStatus().getDescription());
        Assertions.assertEquals("en", headers.get(IGrpcHeader.HEADER_LANGUAGE), "the captured request headers are not modified");
        Assertions.assertEquals("en|v|1", handler.handle(Context.ROOT, headers, new LanguageEx()).getStatus().getDescription());
        Assertions.assertEquals("en|v|1", handler.handle(null, headers, new LanguageEx()).getStatus().getDescription());
        Assertions.assertEquals("hu|null|1", handler.handle(captured, null, new LanguageEx()).getStatus().getDescription());
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("a self-wrapping IBaseExceptionWrapper terminates: sanitized INTERNAL")
    void selfWrappingTerminates() {
        assertSanitizedInternal(handler.handle(new Metadata(), new SelfWrappingEx()));
    }

    private static Throwable wrapperChain(int levels) {
        Throwable chain = new StatusRuntimeException(io.grpc.Status.NOT_FOUND);
        for (int i = 0; i < levels; i++) {
            chain = new GrpcRuntimeExceptionWrapper(chain);
        }
        return chain;
    }

    @Test
    @DisplayName("MAX_UNWRAP_DEPTH wrapper levels are unwrapped: the inner status is passed through (code kept, generic description)")
    void chainAtUnwrapDepthIsUnwrapped() {
        StatusResponse r = handler.handle(new Metadata(), wrapperChain(ExceptionHandler.MAX_UNWRAP_DEPTH));
        Assertions.assertEquals(io.grpc.Status.Code.NOT_FOUND, r.getStatus().getCode());
        Assertions.assertEquals(ExceptionHandler.GENERIC_STATUS_DESCRIPTION, r.getStatus().getDescription());
    }

    @Test
    @DisplayName("one level deeper than MAX_UNWRAP_DEPTH: the remaining wrapper is handled as unmapped, sanitized INTERNAL")
    void chainBeyondUnwrapDepthIsSanitizedInternal() {
        assertSanitizedInternal(handler.handle(new Metadata(), wrapperChain(ExceptionHandler.MAX_UNWRAP_DEPTH + 1)));
    }
}
