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

import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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

    /** Echoes the language header it receives in the status message. */
    @ApplicationScoped
    public static class LanguageEchoMapper implements ExceptionMapper<LanguageEx> {
        @Override
        public Status toStatus(Metadata h, LanguageEx e) {
            return Status.newBuilder().setCode(Code.ABORTED.getNumber()).setMessage(String.valueOf(h.get(IGrpcHeader.HEADER_LANGUAGE))).build();
        }
    }

    private static void assertSanitizedInternal(StatusResponse r) {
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

    @Test
    @DisplayName("production, no mapper: INTERNAL with generic description, no message, no class name, no details")
    void noMapperSanitized() {
        assertSanitizedInternal(handler.handle(new Metadata(), new SecretUnmappedEx()));
    }

    @Test
    @DisplayName("production, mapper throws: INTERNAL sanitized")
    void mapperFailureSanitized() {
        assertSanitizedInternal(handler.handle(new Metadata(), new SecretThrowingEx()));
    }

    @Test
    @DisplayName("StatusException passes through with status and trailers (trusted pass-through, not sanitized)")
    void statusExceptionPassThrough() {
        Metadata trailers = new Metadata();
        Metadata.Key<String> key = Metadata.Key.of("x-test", Metadata.ASCII_STRING_MARSHALLER);
        trailers.put(key, "v");
        StatusResponse r = handler.handle(new Metadata(), new StatusException(io.grpc.Status.PERMISSION_DENIED.withDescription("d"), trailers));
        Assertions.assertEquals(io.grpc.Status.Code.PERMISSION_DENIED, r.getStatus().getCode());
        Assertions.assertEquals("d", r.getStatus().getDescription());
        Assertions.assertEquals("v", r.getMetadata().get(key));
    }

    @Test
    @DisplayName("language: captured CALL_CONTEXT language wins over the request header; without CALL_CONTEXT the captured request header is used")
    void capturedLanguage() {
        Metadata headers = new Metadata();
        headers.put(IGrpcHeader.HEADER_LANGUAGE, "en");
        Context callContext = Context.ROOT.withValue(GrpcContextKeys.LANGUAGE, "hu");
        Context captured = Context.ROOT.withValue(GrpcContextKeys.CALL_CONTEXT, callContext);

        Assertions.assertEquals("hu", handler.handle(captured, headers, new LanguageEx()).getStatus().getDescription());
        Assertions.assertEquals("en", headers.get(IGrpcHeader.HEADER_LANGUAGE), "the captured request headers are not modified");
        Assertions.assertEquals("en", handler.handle(Context.ROOT, headers, new LanguageEx()).getStatus().getDescription());
        Assertions.assertEquals("en", handler.handle(null, headers, new LanguageEx()).getStatus().getDescription());
        Assertions.assertEquals("hu", handler.handle(captured, null, new LanguageEx()).getStatus().getDescription());
    }

    @Test
    @DisplayName("pathological wrapper chains terminate: self-wrapping IBaseExceptionWrapper and a 1000-deep wrapper chain")
    void pathologicalWrappers() {
        assertSanitizedInternal(Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(5),
                () -> handler.handle(new Metadata(), new SelfWrappingEx())));

        Throwable deep = new StatusRuntimeException(io.grpc.Status.NOT_FOUND);
        for (int i = 0; i < 1000; i++) {
            deep = new GrpcRuntimeExceptionWrapper(deep);
        }
        Throwable chain = deep;
        StatusResponse r = Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> handler.handle(new Metadata(), chain));
        // deeper than the unwrap bound: the remaining wrapper is handled as an unmapped exception
        assertSanitizedInternal(r);
        Assertions.assertTrue(ExceptionHandler.MAX_UNWRAP_DEPTH < 1000);
    }
}
