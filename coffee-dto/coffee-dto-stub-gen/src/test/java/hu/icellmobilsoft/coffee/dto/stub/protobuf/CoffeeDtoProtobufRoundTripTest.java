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
package hu.icellmobilsoft.coffee.dto.stub.protobuf;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.google.protobuf.Any;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Timestamp;
import com.google.rpc.Code;
import com.google.rpc.ErrorInfo;

import hu.icellmobilsoft.coffee.dto.common.commonservice.XsdProtoWrapper.BaseExceptionResultType;
import hu.icellmobilsoft.coffee.dto.common.commonservice.XsdProtoWrapper.BaseResultType;
import hu.icellmobilsoft.coffee.dto.common.commonservice.XsdProtoWrapper.ContextType;
import hu.icellmobilsoft.coffee.dto.common.commonservice.XsdProtoWrapper.FunctionCodeType;
import io.grpc.ManagedChannel;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerServiceDefinition;
import io.grpc.ServerCallHandler;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.protobuf.ProtoUtils;
import io.grpc.protobuf.StatusProto;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.ServerCalls;

/**
 * Real Coffee generated DTOs (protoc 3.25.5 gencode) against the protobuf-java runtime selected by coffee-bom-grpc.
 *
 * @since 4.0.0
 */
class CoffeeDtoProtobufRoundTripTest {

    private static BaseExceptionResultType sample() {
        ContextType ctx = ContextType.newBuilder()
                .setRequestId("req-1")
                .setTimestamp(Timestamp.newBuilder().setSeconds(1_700_000_000L).setNanos(123).build())
                .build();
        return BaseExceptionResultType.newBuilder()
                .setContext(ctx)
                .setFuncCode(FunctionCodeType.FUNCTION_CODE_TYPE_ERROR)
                .setMessage("hiba")
                .setFaultType("INVALID_REQUEST")
                .setCausedBy(BaseExceptionResultType.newBuilder().setMessage("ok").build())
                .build();
    }

    @Test
    @DisplayName("generated DTO serialize/parse round trip")
    void serializeDeserialize() throws InvalidProtocolBufferException {
        BaseExceptionResultType dto = sample();
        BaseExceptionResultType parsed = BaseExceptionResultType.parseFrom(dto.toByteArray());
        Assertions.assertEquals(dto, parsed);
        Assertions.assertEquals("req-1", parsed.getContext().getRequestId());
        Assertions.assertEquals(1_700_000_000L, parsed.getContext().getTimestamp().getSeconds());
        Assertions.assertEquals(FunctionCodeType.FUNCTION_CODE_TYPE_ERROR, parsed.getFuncCode());
        Assertions.assertEquals("ok", parsed.getCausedBy().getMessage());
    }

    @Test
    @DisplayName("generated DTO in google.rpc.Status details (Any pack/unpack, StatusProto)")
    void dtoInRichStatus() throws InvalidProtocolBufferException {
        com.google.rpc.Status status = com.google.rpc.Status.newBuilder()
                .setCode(Code.INVALID_ARGUMENT.getNumber())
                .setMessage("m")
                .addDetails(Any.pack(sample()))
                .addDetails(Any.pack(ErrorInfo.newBuilder().setReason("R").build()))
                .build();
        StatusRuntimeException sre = StatusProto.toStatusRuntimeException(status);
        com.google.rpc.Status back = StatusProto.fromThrowable(sre);
        Assertions.assertEquals(sample(), back.getDetails(0).unpack(BaseExceptionResultType.class));
        Assertions.assertEquals("R", back.getDetails(1).unpack(ErrorInfo.class).getReason());
    }

    @Test
    @DisplayName("generated DTOs in a real in-process gRPC unary round trip")
    void inProcessRoundTrip() throws Exception {
        MethodDescriptor<BaseExceptionResultType, BaseResultType> method = MethodDescriptor.<BaseExceptionResultType, BaseResultType> newBuilder()
                .setType(MethodDescriptor.MethodType.UNARY)
                .setFullMethodName(MethodDescriptor.generateFullMethodName("coffee.test.Echo", "Call"))
                .setRequestMarshaller(ProtoUtils.marshaller(BaseExceptionResultType.getDefaultInstance()))
                .setResponseMarshaller(ProtoUtils.marshaller(BaseResultType.getDefaultInstance()))
                .build();
        ServerCallHandler<BaseExceptionResultType, BaseResultType> handler = ServerCalls.asyncUnaryCall((req, obs) -> {
            obs.onNext(BaseResultType.newBuilder().setContext(req.getContext()).setFuncCode(FunctionCodeType.FUNCTION_CODE_TYPE_OK).setMessage(req.getMessage()).build());
            obs.onCompleted();
        });
        String name = "coffee-dto-roundtrip-" + System.nanoTime();
        Server server = InProcessServerBuilder.forName(name).directExecutor()
                .addService(ServerServiceDefinition.builder("coffee.test.Echo").addMethod(method, handler).build()).build().start();
        ManagedChannel channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        try {
            BaseResultType resp = ClientCalls.blockingUnaryCall(channel, method, io.grpc.CallOptions.DEFAULT, sample());
            Assertions.assertEquals("hiba", resp.getMessage());
            Assertions.assertEquals(FunctionCodeType.FUNCTION_CODE_TYPE_OK, resp.getFuncCode());
            Assertions.assertEquals("req-1", resp.getContext().getRequestId());
        } finally {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
            server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}
