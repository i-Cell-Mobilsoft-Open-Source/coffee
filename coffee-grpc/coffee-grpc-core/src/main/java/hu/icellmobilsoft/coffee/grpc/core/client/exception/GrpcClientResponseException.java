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
package hu.icellmobilsoft.coffee.grpc.core.client.exception;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;

import com.google.protobuf.Any;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.rpc.DebugInfo;
import com.google.rpc.ErrorInfo;
import com.google.rpc.LocalizedMessage;

import hu.icellmobilsoft.coffee.dto.exception.enums.CoffeeFaultType;
import hu.icellmobilsoft.coffee.se.api.exception.BaseException;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.StatusRuntimeException;
import io.grpc.protobuf.StatusProto;

/**
 * gRPC client call response exception (checked, {@link BaseException} with fault type {@link CoffeeFaultType#REST_CLIENT_EXCEPTION}).
 * <p>
 * The downstream {@link Status} and trailers are kept in explicit fields ({@link #getDownstreamStatus()}, {@link #getDownstreamTrailers()}), not in
 * the cause chain: the exception has no cause. Therefore passing it to a server {@code StreamObserver.onError} does not forward the downstream
 * status or trailers through {@code io.grpc.Status.fromThrowable}; the Coffee error handling maps it like any other {@link BaseException}. The rich
 * error details of the downstream response (ErrorInfo, DebugInfo, LocalizedMessages) are parsed into fields as well.
 * <p>
 * Replaces the misspelled {@code GrpcClienResponseException} of earlier versions (no alias).
 *
 * @author Imre Scheffer
 * @since 4.0.0
 */
public class GrpcClientResponseException extends BaseException {

    private static final long serialVersionUID = 1L;

    /**
     * Status of the downstream response, without its cause
     */
    private final transient Status downstreamStatus;

    /**
     * Trailers of the downstream response, {@code null} only after Java deserialization
     */
    private final transient Metadata downstreamTrailers;

    /**
     * Error information of exception
     */
    private ErrorInfo errorInfo;

    /**
     * Debug information of exception
     */
    private DebugInfo debugInfo;

    /**
     * Localized messages of exception
     */
    private List<LocalizedMessage> responseLocalizedMessages = new ArrayList<LocalizedMessage>();

    private GrpcClientResponseException(Enum<?> faultTypeEnum, String message, Status downstreamStatus, Metadata downstreamTrailers) {
        super(faultTypeEnum, message);
        this.downstreamStatus = downstreamStatus == null ? Status.UNKNOWN : downstreamStatus.withCause(null);
        this.downstreamTrailers = downstreamTrailers == null ? new Metadata() : downstreamTrailers;
    }

    /**
     * Create, extract and parse all known relevant information from Grpc response call exception. This may include localized error messages,
     * application error code, debugging informations and more.
     *
     * @param statusRuntimeException
     *            Grpc call exception
     * @return Extracted data from Grpc call response exception, {@code null} if the parameter is {@code null}
     */
    public static GrpcClientResponseException fromGrpcResponseException(StatusRuntimeException statusRuntimeException) {
        if (statusRuntimeException == null) {
            return null;
        }
        return create(statusRuntimeException.getStatus(), statusRuntimeException.getTrailers(), statusRuntimeException.getLocalizedMessage());
    }

    /**
     * Same as {@link #fromGrpcResponseException(StatusRuntimeException)} for a checked {@link StatusException}.
     *
     * @param statusException
     *            Grpc call exception
     * @return Extracted data from Grpc call response exception, {@code null} if the parameter is {@code null}
     */
    public static GrpcClientResponseException fromGrpcResponseException(StatusException statusException) {
        if (statusException == null) {
            return null;
        }
        return create(statusException.getStatus(), statusException.getTrailers(), statusException.getLocalizedMessage());
    }

    private static GrpcClientResponseException create(Status status, Metadata trailers, String downstreamMessage) {
        GrpcClientResponseException result = new GrpcClientResponseException(CoffeeFaultType.REST_CLIENT_EXCEPTION,
                MessageFormat.format("GRPC client response exception occured: [{0}]", downstreamMessage), status, trailers);
        if (status == null) {
            return result;
        }
        com.google.rpc.Status statusProto;
        try {
            statusProto = StatusProto.fromStatusAndTrailers(status, trailers);
        } catch (IllegalArgumentException e) {
            // details code does not match the status code: keep the status, skip the details
            Logger.getLogger(GrpcClientResponseException.class).warn("Invalid grpc-status-details-bin in downstream trailers, details ignored", e);
            return result;
        }
        for (Any any : statusProto.getDetailsList()) {
            if (any.is(ErrorInfo.class)) {
                result.setErrorInfo(anyUnpack(any, ErrorInfo.class));
                continue;
            }
            if (any.is(DebugInfo.class)) {
                result.setDebugInfo(anyUnpack(any, DebugInfo.class));
                continue;
            }
            if (any.is(LocalizedMessage.class)) {
                result.getResponseLocalizedMessages().add(anyUnpack(any, LocalizedMessage.class));
                continue;
            }
        }
        return result;
    }

    /**
     * Helper method to unpack custom any header without exception throwing
     *
     * @param <T>
     *            Message object type
     * @param any
     *            Google protobuf Any object
     * @param clazz
     *            Unpack class type from Any
     * @return Unpacked Object from Any
     */
    public static <T extends com.google.protobuf.Message> T anyUnpack(Any any, java.lang.Class<T> clazz) {
        try {
            return any.unpack(clazz);
        } catch (InvalidProtocolBufferException e) {
            Logger.getLogger(GrpcClientResponseException.class)
                    .warn(MessageFormat.format("Exception occured on unpack Grpc Any: [{0}]", e.getLocalizedMessage()), e);
        }
        return null;
    }

    /**
     * Status of the downstream response (without its cause).
     *
     * @return downstream status, never {@code null}; {@link Status#UNKNOWN} after Java deserialization (the status is not serialized)
     */
    public Status getDownstreamStatus() {
        return downstreamStatus == null ? Status.UNKNOWN : downstreamStatus;
    }

    /**
     * Trailers of the downstream response.
     *
     * @return downstream trailers, never {@code null}; empty after Java deserialization (the trailers are not serialized)
     */
    public Metadata getDownstreamTrailers() {
        return downstreamTrailers == null ? new Metadata() : downstreamTrailers;
    }

    /**
     * Get Error specific data of exception
     *
     * @return Error information
     */
    public ErrorInfo getErrorInfo() {
        return errorInfo;
    }

    /**
     * Set Error specific data of exception
     *
     * @param errorInfo
     *            Error information
     */
    public void setErrorInfo(ErrorInfo errorInfo) {
        this.errorInfo = errorInfo;
    }

    /**
     * Get Debug specific data of exception
     *
     * @return Debug information
     */
    public DebugInfo getDebugInfo() {
        return debugInfo;
    }

    /**
     * Set Debug specific data of exception
     *
     * @param debugInfo
     *            Debug information
     */
    public void setDebugInfo(DebugInfo debugInfo) {
        this.debugInfo = debugInfo;
    }

    /**
     * Get Localization specific data of exception
     *
     * @return Localized messages
     */
    public List<LocalizedMessage> getResponseLocalizedMessages() {
        return responseLocalizedMessages;
    }

    /**
     * Set Localization specific data of exception
     *
     * @param responseLocalizedMessages
     *            Localized messages
     */
    public void setResponseLocalizedMessages(List<LocalizedMessage> responseLocalizedMessages) {
        this.responseLocalizedMessages = responseLocalizedMessages;
    }
}
