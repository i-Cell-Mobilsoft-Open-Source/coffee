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

import hu.icellmobilsoft.coffee.dto.common.LogConstants;
import hu.icellmobilsoft.coffee.dto.exception.BusinessException;
import hu.icellmobilsoft.coffee.dto.exception.enums.CoffeeFaultType;
import hu.icellmobilsoft.coffee.grpc.base.context.GrpcContextKeys;
import hu.icellmobilsoft.coffee.grpc.base.exception.GrpcRuntimeExceptionWrapper;
import hu.icellmobilsoft.coffee.grpc.core.client.exception.GrpcClientResponseException;
import hu.icellmobilsoft.coffee.grpc.core.exception.CoffeeUnmappedException;
import hu.icellmobilsoft.coffee.grpc.core.context.LanguagePropagator;
import hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifier;
import hu.icellmobilsoft.coffee.se.logging.mdc.MDC;
import io.grpc.BindableService;
import io.grpc.Metadata;
import io.grpc.ServerCallHandler;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;
import io.quarkus.grpc.GrpcService;
import io.quarkus.security.AuthenticationCompletionException;
import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.AuthenticationRedirectException;
import io.quarkus.security.ForbiddenException;
import io.quarkus.security.UnauthorizedException;
import io.smallrye.common.annotation.Blocking;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;

/**
 * Test service. The request is {@code <path>:<kind>}: path {@code throw} (thrown), {@code onerror} ({@code StreamObserver.onError}); in the
 * {@code Mutiny} method the {@code Uni} fails on a worker thread ({@code emitOn}), or synchronously with path {@code sync}. Kind {@code ok}
 * answers with the observed call context, {@code sleep} too after 1.5 s.
 *
 * @author Coffee
 * @since 4.0.0
 */
@GrpcService
public class EchoService implements BindableService {

    /** Trailer key of the passed-through status exception. */
    public static final Metadata.Key<String> KEPT = Metadata.Key.of("x-kept", Metadata.ASCII_STRING_MARSHALLER);

    /** Sentinel embedded in technical and downstream exception texts: never visible to the client. */
    public static final String SECRET = "secret-sentinel-7f3a";

    @Override
    public ServerServiceDefinition bindService() {
        return ServerServiceDefinition.builder(EchoGrpc.SERVICE)
                .addMethod(EchoGrpc.CALL, capturingStack(ServerCalls.asyncUnaryCall(this::call)))
                .addMethod(EchoGrpc.MUTINY,
                        ServerCalls.asyncUnaryCall((String request, StreamObserver<String> observer) -> io.quarkus.grpc.stubs.ServerCalls
                                .oneToOne(request, observer, null, this::mutiny)))
                .addMethod(EchoGrpc.BLOCKING, ServerCalls.asyncUnaryCall(this::blocking))
                .addMethod(EchoGrpc.UNRESOLVED, ServerCalls.asyncUnaryCall(EchoService::respond))
                .addMethod(EchoGrpc.STREAM,
                        ServerCalls.asyncServerStreamingCall((String request, StreamObserver<String> observer) -> io.quarkus.grpc.stubs.ServerCalls
                                .oneToMany(request, observer, null, this::stream)))
                .addMethod(EchoGrpc.COLLECT, ServerCalls.asyncClientStreamingCall(EchoService::collect))
                .addMethod(EchoGrpc.START_FAIL, (call, headers) -> {
                    throw new GrpcRuntimeExceptionWrapper(fault("business"));
                })
                .build();
    }

    private static ServerCallHandler<String, String> capturingStack(ServerCallHandler<String, String> handler) {
        return (call, headers) -> {
            InterceptorFrames.captureStack();
            return handler.startCall(call, headers);
        };
    }

    /** Classic unary method, request and response payload logged unlimited. */
    @LogSpecifier(maxEntityLogSize = LogSpecifier.UNLIMIT)
    public void call(String request, StreamObserver<String> observer) {
        respond(request, observer);
    }

    /** Mutiny unary method; a failure is emitted on a worker thread. */
    public Uni<String> mutiny(String request) {
        String kind = request.substring(request.indexOf(':') + 1);
        if ("ok".equals(kind)) {
            InterceptorFrames.count("service");
            return Uni.createFrom().item(context());
        }
        if (request.startsWith("sync:")) {
            return Uni.createFrom().failure(fault(kind));
        }
        return Uni.createFrom().item(kind).emitOn(Infrastructure.getDefaultWorkerPool()).onItem().failWith(EchoService::fault);
    }

    /** Mutiny server-streaming method: emits {@code first}, then fails with the fault of the request kind on a worker thread. */
    public Multi<String> stream(String kind) {
        Multi<String> failure = Multi.createFrom().<String> failure(() -> fault(kind)).emitOn(Infrastructure.getDefaultWorkerPool());
        return Multi.createBy().concatenating().streams(Multi.createFrom().item("first"), failure);
    }

    private static StreamObserver<String> collect(StreamObserver<String> observer) {
        return new StreamObserver<>() {
            @Override
            public void onNext(String kind) {
                Throwable fault = fault(kind);
                throw fault instanceof RuntimeException runtimeException ? runtimeException : new GrpcRuntimeExceptionWrapper(fault);
            }

            @Override
            public void onError(Throwable t) {
                // client cancelled
            }

            @Override
            public void onCompleted() {
                observer.onNext("collected");
                observer.onCompleted();
            }
        };
    }

    /** Blocking unary method, payload logged truncated to 10 characters. */
    @Blocking
    @LogSpecifier(maxEntityLogSize = 10)
    public void blocking(String request, StreamObserver<String> observer) {
        respond(request, observer);
    }

    private static void respond(String request, StreamObserver<String> observer) {
        int separator = request.indexOf(':');
        String path = request.substring(0, separator);
        String kind = request.substring(separator + 1);
        if ("ok".equals(kind) || "sleep".equals(kind)) {
            InterceptorFrames.count("service");
            if ("sleep".equals(kind)) {
                sleep();
            }
            observer.onNext(context());
            observer.onCompleted();
            return;
        }
        Throwable fault = fault(kind);
        if ("onerror".equals(path)) {
            observer.onError(fault);
            return;
        }
        if (fault instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        throw new GrpcRuntimeExceptionWrapper(fault);
    }

    private static void sleep() {
        try {
            Thread.sleep(1500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Observed call context on the service thread.
     *
     * @return {@code sid=..,lang=..,ctxsid=..,thread=..}
     */
    static String context() {
        return "sid=" + MDC.get(LogConstants.LOG_SESSION_ID) + ",lang=" + MDC.get(LanguagePropagator.MDC_KEY) + ",ctxsid="
                + GrpcContextKeys.SESSION_ID.get() + ",thread=" + Thread.currentThread().getName();
    }

    /** Exception of a fault kind. */
    static Throwable fault(String kind) {
        return switch (kind) {
        case "business" -> new BusinessException(CoffeeFaultType.OPERATION_FAILED, "business text");
        case "sre" -> {
            Metadata trailers = new Metadata();
            trailers.put(KEPT, "yes");
            yield Status.NOT_FOUND.withDescription("kept").asRuntimeException(trailers);
        }
        case "unauthorized" -> new UnauthorizedException("anonymous " + SECRET);
        case "forbidden" -> new ForbiddenException("forbidden " + SECRET);
        case "authfailed" -> new AuthenticationFailedException("failed " + SECRET);
        case "completion" -> new AuthenticationCompletionException("completion " + SECRET);
        case "redirect" -> new AuthenticationRedirectException(302, "https://login.example/" + SECRET);
        case "security" -> new SecurityException("plain " + SECRET);
        case "context-probe" -> new ContextProbeException();
        case "marker-sre" -> new CoffeeUnmappedException(fault("sre"));
        case "marker-nested" -> new CoffeeUnmappedException(nestedDownstream());
        case "nested-sre" -> nestedDownstream();
        case "client-response" -> GrpcClientResponseException
                .fromGrpcResponseException(Status.NOT_FOUND.withDescription("downstream " + SECRET).asRuntimeException(downstreamTrailers()));
        default -> new IllegalStateException("technical " + SECRET);
        };
    }

    private static RuntimeException nestedDownstream() {
        return new IllegalStateException("wrapper",
                Status.NOT_FOUND.withDescription("downstream " + SECRET).asRuntimeException(downstreamTrailers()));
    }

    private static Metadata downstreamTrailers() {
        Metadata trailers = new Metadata();
        trailers.put(KEPT, "downstream");
        return trailers;
    }
}
