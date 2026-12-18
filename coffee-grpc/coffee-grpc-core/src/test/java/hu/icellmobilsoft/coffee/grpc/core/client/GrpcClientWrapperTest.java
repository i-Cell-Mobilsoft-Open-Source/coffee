/*-
 * #%L
 * Coffee
 * %%
 * Copyright (C) 2020 - 2025 i-Cell Mobilsoft Zrt.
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
package hu.icellmobilsoft.coffee.grpc.core.client;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.google.protobuf.Any;
import com.google.rpc.Code;
import com.google.rpc.DebugInfo;
import com.google.rpc.ErrorInfo;
import com.google.rpc.LocalizedMessage;
import com.google.rpc.Status;

import hu.icellmobilsoft.coffee.dto.exception.TechnicalException;
import hu.icellmobilsoft.coffee.dto.exception.enums.CoffeeFaultType;
import hu.icellmobilsoft.coffee.grpc.core.client.exception.GrpcClientResponseException;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.protobuf.StatusProto;

/**
 * {@link GrpcClientWrapper} and {@link GrpcClientResponseException}.
 *
 * @since 4.0.0
 */
class GrpcClientWrapperTest {

    static final Metadata.Key<byte[]> STATUS_DETAILS_KEY = Metadata.Key.of("grpc-status-details-bin", Metadata.BINARY_BYTE_MARSHALLER);

    @Test
    @DisplayName("downstream secret status and rich-error trailer stay in fields: no cause, Status.fromThrowable does not find the downstream status")
    void noDownstreamLeakThroughCauseChain() {
        String secret = "downstream-secret";
        Status richStatus = Status.newBuilder()
                .setCode(Code.NOT_FOUND.getNumber())
                .setMessage(secret)
                .addDetails(Any.pack(ErrorInfo.newBuilder().setReason("DOWNSTREAM_REASON").setDomain(secret).build()))
                .build();
        StatusRuntimeException sre = StatusProto.toStatusRuntimeException(richStatus);

        GrpcClientResponseException e = Assertions.assertThrows(GrpcClientResponseException.class, () -> GrpcClientWrapper.call(r -> {
            throw sre;
        }, "req"));

        Assertions.assertNull(e.getCause());
        Assertions.assertNull(e.getDownstreamStatus().getCause());
        Assertions.assertEquals(io.grpc.Status.Code.NOT_FOUND, e.getDownstreamStatus().getCode());
        Assertions.assertEquals("DOWNSTREAM_REASON", e.getErrorInfo().getReason());

        // what a server StreamObserver.onError(e) would send without Coffee mapping
        io.grpc.Status seen = io.grpc.Status.fromThrowable(e);
        Assertions.assertEquals(io.grpc.Status.Code.UNKNOWN, seen.getCode());
        Assertions.assertNull(seen.getDescription());
        Assertions.assertSame(e, seen.getCause());
        Assertions.assertNull(io.grpc.Status.trailersFromThrowable(e), "no downstream trailers reachable from the exception");

        // the same through a non-status wrapper chain (e.g. a service wrapping it)
        RuntimeException wrapped = new RuntimeException(e);
        Assertions.assertEquals(io.grpc.Status.Code.UNKNOWN, io.grpc.Status.fromThrowable(wrapped).getCode());
        Assertions.assertNull(io.grpc.Status.trailersFromThrowable(wrapped));
    }

    @Test
    @DisplayName("successful call returns the stub response")
    void success() throws Exception {
        Assertions.assertEquals("resp-req", GrpcClientWrapper.call(r -> "resp-" + r, "req"));
    }

    @Test
    @DisplayName("StatusRuntimeException with rich details -> GrpcClientResponseException with ErrorInfo, DebugInfo and LocalizedMessages")
    void richDetailsUnpacked() {
        Status status = Status.newBuilder()
                .setCode(Code.FAILED_PRECONDITION.getNumber())
                .setMessage("m")
                .addDetails(Any.pack(LocalizedMessage.newBuilder().setLocale("hu").setMessage("uzenet").build()))
                .addDetails(Any.pack(ErrorInfo.newBuilder().setReason("R").setDomain("D").build()))
                .addDetails(Any.pack(DebugInfo.newBuilder().setDetail("dbg").build()))
                .build();
        StatusRuntimeException sre = StatusProto.toStatusRuntimeException(status);

        GrpcClientResponseException e = Assertions.assertThrows(GrpcClientResponseException.class, () -> GrpcClientWrapper.call(r -> {
            throw sre;
        }, "req"));

        // the downstream status lives in fields, not in the cause chain
        Assertions.assertNull(e.getCause());
        Assertions.assertEquals(io.grpc.Status.Code.FAILED_PRECONDITION, e.getDownstreamStatus().getCode());
        Assertions.assertEquals("m", e.getDownstreamStatus().getDescription());
        Assertions.assertNotNull(e.getDownstreamTrailers().get(STATUS_DETAILS_KEY));
        Assertions.assertEquals(CoffeeFaultType.REST_CLIENT_EXCEPTION, e.getFaultTypeEnum());
        Assertions.assertEquals("R", e.getErrorInfo().getReason());
        Assertions.assertEquals("D", e.getErrorInfo().getDomain());
        Assertions.assertEquals("dbg", e.getDebugInfo().getDetail());
        Assertions.assertEquals(1, e.getResponseLocalizedMessages().size());
        Assertions.assertEquals("uzenet", e.getResponseLocalizedMessages().get(0).getMessage());
    }

    @Test
    @DisplayName("Java serialization round trip: the transient downstream status and trailers come back as UNKNOWN and empty, never null")
    void serializationRoundTrip() throws Exception {
        Status status = Status.newBuilder()
                .setCode(Code.NOT_FOUND.getNumber())
                .setMessage("m")
                .addDetails(Any.pack(ErrorInfo.newBuilder().setReason("R").build()))
                .build();
        GrpcClientResponseException original = GrpcClientResponseException.fromGrpcResponseException(StatusProto.toStatusRuntimeException(status));

        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.io.ObjectOutputStream out = new java.io.ObjectOutputStream(bytes)) {
            out.writeObject(original);
        }
        GrpcClientResponseException copy;
        try (java.io.ObjectInputStream in = new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()))) {
            copy = (GrpcClientResponseException) in.readObject();
        }

        Assertions.assertEquals(io.grpc.Status.Code.UNKNOWN, copy.getDownstreamStatus().getCode());
        Assertions.assertNotNull(copy.getDownstreamTrailers());
        Assertions.assertTrue(copy.getDownstreamTrailers().keys().isEmpty());
        Assertions.assertEquals("R", copy.getErrorInfo().getReason());
    }

    @Test
    @DisplayName("any other exception -> TechnicalException(OPERATION_FAILED) with cause")
    void otherExceptionBecomesTechnical() {
        IllegalStateException cause = new IllegalStateException("bad");
        TechnicalException e = Assertions.assertThrows(TechnicalException.class, () -> GrpcClientWrapper.call(r -> {
            throw cause;
        }, "req"));
        Assertions.assertEquals(CoffeeFaultType.OPERATION_FAILED, e.getFaultTypeEnum());
        Assertions.assertSame(cause, e.getCause());
        Assertions.assertTrue(e.getMessage().contains("bad"));
    }
}
