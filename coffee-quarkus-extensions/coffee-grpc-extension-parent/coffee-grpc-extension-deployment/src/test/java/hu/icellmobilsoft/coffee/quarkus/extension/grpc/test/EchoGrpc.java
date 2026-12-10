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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import hu.icellmobilsoft.coffee.grpc.api.metadata.IGrpcHeader;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientInterceptors;
import io.grpc.Drainable;
import io.grpc.KnownLength;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.MetadataUtils;

/**
 * Hand-written descriptors of the {@code coffee.test.Echo} test service (string payload), so the extension tests need no generated stubs.
 *
 * @author Coffee
 * @since 4.0.0
 */
public final class EchoGrpc {

    /** Proto service name. */
    public static final String SERVICE = "coffee.test.Echo";

    /** Classes every test archive with the {@link EchoService} needs. */
    public static final Class<?>[] SERVICE_CLASSES = { EchoGrpc.class, StringMarshaller.class, PayloadStream.class, EchoService.class,
            InterceptorFrames.class, ContextProbeException.class };

    /** Test port of the separate gRPC server: that mode is not supported, the server mode tests assert that it is never bound. */
    public static final int PORT = 9201;

    /** HTTP test port, also the gRPC port of the unified server. */
    public static final int HTTP_PORT = 8201;

    /** Classic {@code StreamObserver} unary method. */
    public static final MethodDescriptor<String, String> CALL = unary("Call");

    /** Mutiny ({@code Uni}) unary method. */
    public static final MethodDescriptor<String, String> MUTINY = unary("Mutiny");

    /** {@code @Blocking} unary method. */
    public static final MethodDescriptor<String, String> BLOCKING = unary("Blocking");

    /** Mutiny server-streaming method: one item, then the failure on a worker thread. */
    public static final MethodDescriptor<String, String> STREAM = method("Stream", MethodDescriptor.MethodType.SERVER_STREAMING);

    /** Client-streaming method failing in the request callback ({@code onNext}). */
    public static final MethodDescriptor<String, String> COLLECT = method("Collect", MethodDescriptor.MethodType.CLIENT_STREAMING);

    /** Unary method whose call handler fails in {@code startCall}. */
    public static final MethodDescriptor<String, String> START_FAIL = unary("StartFail");

    /** Method without a Java method of the same name on the service class: its log size is unresolved. */
    public static final MethodDescriptor<String, String> UNRESOLVED = unary("Unresolved");

    private EchoGrpc() {
    }

    private static MethodDescriptor<String, String> unary(String name) {
        return method(name, MethodDescriptor.MethodType.UNARY);
    }

    private static MethodDescriptor<String, String> method(String name, MethodDescriptor.MethodType type) {
        return MethodDescriptor.<String, String> newBuilder()
                .setType(type)
                .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE, name))
                .setRequestMarshaller(StringMarshaller.INSTANCE)
                .setResponseMarshaller(StringMarshaller.INSTANCE)
                .build();
    }

    /** Opens a plain-text channel to a local port. */
    public static ManagedChannel channel(int port) {
        return ManagedChannelBuilder.forAddress("localhost", port).usePlaintext().build();
    }

    /**
     * Blocking unary call with a 10 second deadline.
     *
     * @param channel
     *            channel
     * @param method
     *            method
     * @param request
     *            request
     * @param headers
     *            request headers, may be {@code null}
     * @return response
     */
    public static String call(Channel channel, MethodDescriptor<String, String> method, String request, Metadata headers) {
        return call(channel, method, request, headers, 10_000);
    }

    /**
     * Blocking unary call with a deadline.
     *
     * @param channel
     *            channel
     * @param method
     *            method
     * @param request
     *            request
     * @param headers
     *            request headers, may be {@code null}
     * @param deadlineMillis
     *            deadline in milliseconds
     * @return response
     */
    public static String call(Channel channel, MethodDescriptor<String, String> method, String request, Metadata headers, long deadlineMillis) {
        Channel effective = headers == null ? channel : ClientInterceptors.intercept(channel, MetadataUtils.newAttachHeadersInterceptor(headers));
        CallOptions options = CallOptions.DEFAULT.withDeadlineAfter(deadlineMillis, TimeUnit.MILLISECONDS);
        return ClientCalls.blockingUnaryCall(effective.newCall(method, options), request);
    }

    /** Request headers with the Coffee session id and language. */
    public static Metadata headers(String sid, String language) {
        Metadata headers = new Metadata();
        headers.put(IGrpcHeader.HEADER_SID, sid);
        headers.put(IGrpcHeader.HEADER_LANGUAGE, language);
        return headers;
    }

    /** UTF-8 string marshaller. */
    public enum StringMarshaller implements MethodDescriptor.Marshaller<String> {
        /** Instance. */
        INSTANCE;

        @Override
        public InputStream stream(String value) {
            return new PayloadStream(value.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String parse(InputStream stream) {
            try {
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /** Payload stream; the Vert.x (unified) gRPC server drains it, like the protobuf marshaller streams. */
    static final class PayloadStream extends ByteArrayInputStream implements Drainable, KnownLength {

        PayloadStream(byte[] payload) {
            super(payload);
        }

        @Override
        public int drainTo(OutputStream target) throws IOException {
            int length = available();
            transferTo(target);
            return length;
        }
    }
}
